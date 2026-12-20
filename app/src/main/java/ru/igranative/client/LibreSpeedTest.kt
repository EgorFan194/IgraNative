package ru.igranative.client

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** These two public LibreSpeed backends were verified over HTTPS. No account data is sent. */
internal enum class LibreTarget(val label: String, val base: String, val download: String, val empty: String) {
    HOSTKEY("HOSTKEY · Москва", "https://spd-rudp.hostkey.ru/", "garbage", "empty"),
    SELECTEL("Selectel · Россия", "https://speedtest.selectel.ru/", "garbage.php", "empty.php")
}
internal data class LibreSample(val phase: SpeedPhase, val mbps: Double)
internal data class LibreMeasurement(
    val server: LibreTarget? = null,
    val latency: SpeedNumbers? = null,
    val down: Double? = null,
    val up: Double? = null,
    val warnings: List<String> = emptyList()
)
internal data class LibreProgress(
    val phase: SpeedPhase = SpeedPhase.IDLE,
    val measurement: LibreMeasurement = LibreMeasurement(),
    val liveMbps: Double = 0.0,
    val progress: Float = 0f,
    val samples: List<LibreSample> = emptyList()
)

internal class LibreSpeedTest(private val streams: Int, private val highSpeed: Boolean = false) {
    init { require(streams in setOf(4, 8, 16)) }
    private val dispatcher = Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 16 }
    private val client = OkHttpClient.Builder().dispatcher(dispatcher)
        .connectionPool(ConnectionPool(16, 1, TimeUnit.MINUTES))
        .protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
    companion object {
        const val MIB = 1024L * 1024
        const val NORMAL_PHASE_BYTES = 1024L * MIB
        const val HIGH_PHASE_BYTES = 4096L * MIB
    }
    private val budget = if (highSpeed) HIGH_PHASE_BYTES else NORMAL_PHASE_BYTES
    private val duration = if (highSpeed) 10000L else 8000L

    suspend fun run(preferred: LibreTarget?, update: (LibreProgress) -> Unit): LibreMeasurement {
        var measurement = LibreMeasurement(server = preferred)
        var samples = emptyList<LibreSample>()
        fun emit(phase: SpeedPhase, rate: Double = 0.0, progress: Float = 0f) {
            update(LibreProgress(phase, measurement, rate, progress.coerceIn(0f,1f), samples))
        }
        emit(SpeedPhase.PING)
        val server = preferred ?: selectFastest()
        if (server == null) {
            measurement = measurement.copy(warnings = listOf("Оба сервера недоступны. Выберите сервер вручную или проверьте сеть."))
            emit(SpeedPhase.FAILED)
            return measurement
        }
        measurement = measurement.copy(server = server)
        emit(SpeedPhase.PING)
        val latency = withTimeoutOrNull(12000L) {
            try { latency(server, 8) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        measurement = measurement.copy(latency = latency,
            warnings = if (latency == null) measurement.warnings + "Не удалось измерить задержку" else measurement.warnings)
        suspend fun stage(upload: Boolean): Double? {
            val phase = if (upload) SpeedPhase.UPLOAD else SpeedPhase.DOWNLOAD
            emit(phase)
            return try {
                transfer(server, upload) { rate, progress ->
                    samples = (samples + LibreSample(phase, rate)).takeLast(160)
                    emit(phase, rate, progress)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                measurement = measurement.copy(warnings = measurement.warnings +
                    (if (upload) "Отдача недоступна" else "Загрузка недоступна"))
                null
            }
        }
        val down = stage(false)
        measurement = measurement.copy(down = down)
        val up = stage(true)
        measurement = measurement.copy(up = up)
        val end = when {
            measurement.warnings.isEmpty() -> SpeedPhase.COMPLETE
            latency == null && down == null && up == null -> SpeedPhase.FAILED
            else -> SpeedPhase.PARTIAL
        }
        emit(end, progress = 1f)
        return measurement
    }

    private suspend fun selectFastest(): LibreTarget? = coroutineScope {
        LibreTarget.entries.map { target ->
            async {
                val result = withTimeoutOrNull(7000L) {
                    try { latency(target, 3) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                }
                result?.let { target to it.ping }
            }
        }.awaitAll().filterNotNull().minByOrNull { it.second }?.first
    }

    private fun url(target: LibreTarget, endpoint: String, chunks: Int? = null): HttpUrl {
        return target.base.toHttpUrl().newBuilder().addPathSegment(endpoint)
            .addQueryParameter("r", UUID.randomUUID().toString()).apply {
                if (chunks != null) addQueryParameter("ckSize", chunks.toString())
            }.build()
    }
    private fun request(url: HttpUrl) = Request.Builder().url(url)
        .header("Accept-Encoding", "identity").header("Cache-Control", "no-cache")

    private suspend fun latency(target: LibreTarget, count: Int): SpeedNumbers {
        val samples = mutableListOf<Double>()
        repeat(count + 1) { index ->
            val start = System.nanoTime()
            val req = request(url(target, target.empty)).build()
            try {
                execute(req) { response ->
                    if (response.body?.byteStream()?.read() != -1) throw IOException("Неожиданный ответ")
                }
                if (index != 0) samples += (System.nanoTime() - start) / 1e6
            } catch (e: CancellationException) { throw e }
            catch (_: IOException) { if (index >= 2 && samples.isEmpty()) throw IOException("Сервер недоступен") }
        }
        if (samples.size < 2) throw IOException("Недостаточно замеров")
        return speedNumbers(samples)
    }

    /**
     * Download counts streamed bytes, including valid partial chunks. Upload final result
     * only includes complete HTTP requests; live upload rate is bytes written to the socket.
     */
    private suspend fun transfer(target: LibreTarget, upload: Boolean, update: (Double, Float) -> Unit): Double {
        val reserved = AtomicLong()
        val progress = AtomicLong()
        val confirmed = AtomicLong()
        val payload = if (upload) withContext(Dispatchers.Default) {
            ByteArray(16 * MIB.toInt()).also { SecureRandom().nextBytes(it) }
        } else null
        fun reserve(mib: Int): Int {
            while (true) {
                val current = reserved.get()
                val remaining = budget - current
                if (remaining < MIB) return 0
                val size = minOf(remaining / MIB, mib.toLong()).toInt()
                if (reserved.compareAndSet(current, current + size * MIB)) return size
            }
        }
        val started = System.nanoTime()
        withTimeoutOrNull(duration) {
            coroutineScope {
                val workers = List(streams) {
                    launch {
                        var wanted = 1
                        while (isActive) {
                            val chunks = reserve(wanted)
                            if (chunks == 0) break
                            val bytes = chunks * MIB
                            val start = System.nanoTime()
                            val completed = try {
                                if (upload) {
                                    val data = requireNotNull(payload)
                                    val body = object : RequestBody() {
                                        override fun contentType() = "application/octet-stream".toMediaType()
                                        override fun contentLength() = bytes
                                        override fun writeTo(sink: BufferedSink) {
                                            var offset = 0
                                            while (offset < bytes.toInt()) {
                                                val count = minOf(65536, bytes.toInt() - offset)
                                                sink.write(data, offset, count)
                                                progress.addAndGet(count.toLong())
                                                offset += count
                                            }
                                        }
                                    }
                                    execute(request(url(target, target.empty)).post(body).build()) { response ->
                                        val input = response.body?.byteStream() ?: throw IOException("Пустой ответ")
                                        if (input.read() != -1) throw IOException("Неожиданный ответ отдачи")
                                        confirmed.addAndGet(bytes)
                                    }
                                    bytes
                                } else {
                                    execute(request(url(target, target.download, chunks)).build()) { response ->
                                        val body = response.body ?: throw IOException("Пустой ответ")
                                        if (body.contentType()?.toString()?.contains("application/octet-stream") != true)
                                            throw IOException("Неожиданный тип ответа")
                                        val input = body.byteStream()
                                        val buffer = ByteArray(65536)
                                        var read = 0L
                                        while (read < bytes) {
                                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), bytes - read).toInt())
                                            if (n < 0) break
                                            read += n
                                            progress.addAndGet(n.toLong())
                                            confirmed.addAndGet(n.toLong())
                                        }
                                        if (read != bytes) throw IOException("Неполный ответ")
                                    }
                                    bytes
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: IOException) { break }
                            val seconds = ((System.nanoTime() - start) / 1e9).coerceAtLeast(.001)
                            wanted = (completed / seconds * .6 / MIB).toInt().coerceIn(1,16)
                        }
                    }
                }
                val reporter = launch {
                    var previous = 0L
                    var last = started
                    while (isActive) {
                        delay(250)
                        val now = System.nanoTime()
                        val count = progress.get()
                        val seconds = (now-last) / 1e9
                        val rate = speedMbps((count-previous).coerceAtLeast(0), seconds.coerceAtLeast(.001))
                        val fraction = maxOf((now-started) / (duration * 1e6), count.toDouble()/budget)
                        update(rate, fraction.toFloat())
                        previous = count; last = now
                    }
                }
                try { workers.joinAll() } finally { reporter.cancel() }
            }
        }
        val elapsed = (System.nanoTime() - started) / 1e9
        val received = confirmed.get()
        if (received == 0L) throw IOException("Нет подтверждённых данных")
        return speedMbps(received, elapsed)
    }

    private suspend fun <T> execute(request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (!it.isSuccessful) throw IOException("HTTP " + it.code)
                        read(it)
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("Ошибка передачи", e))
                }
            }
        })
    }
}
