package ru.igranative.client

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/** Only the provider's observed HTTPS speed-test origin is supported by this native protocol. */
internal fun speedTestOrigin(link: String?): HttpUrl? = link?.trim()?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.host == "itv.g-service.ru" && it.port == 8090 &&
        it.encodedPath == "/" && it.username.isEmpty() && it.password.isEmpty() &&
        it.query == null && it.fragment == null
}
internal data class SpeedNumbers(val ping: Double, val jitter: Double)
internal fun speedNumbers(samples: List<Double>): SpeedNumbers {
    require(samples.size >= 2 && samples.all { it.isFinite() && it >= 0 })
    return SpeedNumbers(samples.average(), samples.zipWithNext { a,b -> abs(a-b) }.average())
}
internal fun speedMbps(bytes: Long, elapsedSeconds: Double): Double {
    require(bytes >= 0 && elapsedSeconds.isFinite() && elapsedSeconds > 0)
    return bytes * 8.0 / elapsedSeconds / 1_000_000.0
}
internal data class SpeedResult(val latency: SpeedNumbers? = null, val download: Double? = null, val upload: Double? = null, val warnings: List<String> = emptyList())
internal enum class SpeedPhase(val title: String) {
    IDLE("Готов к измерению"), PING("Пинг и джиттер"), DOWNLOAD("Загрузка"), UPLOAD("Отдача"), COMPLETE("Измерение завершено"), PARTIAL("Часть измерений недоступна"), FAILED("Измерение не выполнено")
}
internal enum class SpeedServer(val title: String) {
    CLOUDFLARE("Cloudflare"), PROVIDER("Игра-Сервис · Красноярск")
}
internal class NativeSpeedTest(private val origin: HttpUrl, private val server: SpeedServer = SpeedServer.PROVIDER) {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS).writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS).build()
    companion object {
        const val MAX_PHASE_BYTES = 192L * 1024 * 1024
        private const val MAX_CHUNK = 8 * 1024 * 1024
    }
    suspend fun run(update: (SpeedPhase, SpeedResult) -> Unit): SpeedResult {
        var result = SpeedResult()
        suspend fun <T> step(phase: SpeedPhase, label: String, action: suspend () -> T): T? {
            update(phase, result)
            return try { action() }
            catch (_: TimeoutCancellationException) {
                result = result.copy(warnings = result.warnings + "$label: время ожидания истекло")
                null
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                result = result.copy(warnings = result.warnings + "$label: нет ответа или ошибка передачи")
                null
            }
        }
        val latency = step(SpeedPhase.PING, "Пинг") {
            if (server == SpeedServer.CLOUDFLARE) httpLatency() else ping()
        }
        result = result.copy(latency = latency)
        val down = step(SpeedPhase.DOWNLOAD, "Загрузка") { transfer(false) }
        result = result.copy(download = down)
        val up = step(SpeedPhase.UPLOAD, "Отдача") { transfer(true) }
        result = result.copy(upload = up)
        val phase = when {
            result.warnings.isEmpty() -> SpeedPhase.COMPLETE
            result.latency == null && result.download == null && result.upload == null -> SpeedPhase.FAILED
            else -> SpeedPhase.PARTIAL
        }
        update(phase, result)
        return result
    }
    private suspend fun httpLatency(): SpeedNumbers = withTimeout(12000) {
        val samples = mutableListOf<Double>()
        repeat(9) { index ->
            val start = System.nanoTime()
            try {
                requestTransfer(false, 1, null)
                if (index > 0) samples += (System.nanoTime() - start) / 1_000_000.0
            } catch (e: CancellationException) { throw e }
            catch (_: IOException) { if (samples.isEmpty() && index >= 2) throw IOException("Нет ответа на измерение задержки") }
        }
        speedNumbers(samples)
    }
    private suspend fun ping(): SpeedNumbers = withTimeout(12000) {
        suspendCancellableCoroutine { continuation ->
            val ended = AtomicBoolean(false)
            val samples = mutableListOf<Double>()
            var index = 0
            var sentAt = 0L
            val request = Request.Builder().url(origin.newBuilder().addPathSegment("ping").build())
                .header("Origin", origin.toString().removeSuffix("/")).build()
            val ws = client.newWebSocket(request, object : WebSocketListener() {
                private fun fail(socket: WebSocket) {
                    if (ended.compareAndSet(false, true)) {
                        socket.cancel()
                        continuation.resumeWithException(IOException("Сервер не ответил на пинг"))
                    }
                }
                private fun send(socket: WebSocket) {
                    sentAt = System.nanoTime()
                    if (!socket.send(JSONObject().put("action", "ping").put("index", index).toString())) fail(socket)
                }
                override fun onOpen(webSocket: WebSocket, response: Response) = send(webSocket)
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (ended.get()) return
                    val echoed = runCatching { JSONObject(text).optInt("index", -1) }.getOrDefault(-1)
                    if (echoed != index) return fail(webSocket)
                    if (index > 0) samples += (System.nanoTime() - sentAt) / 1_000_000.0
                    index++
                    if (index == 13) {
                        if (ended.compareAndSet(false, true)) {
                            webSocket.close(1000, null)
                            continuation.resume(speedNumbers(samples))
                        }
                    } else send(webSocket)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(webSocket)
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = fail(webSocket)
            })
            continuation.invokeOnCancellation { ended.set(true); ws.cancel() }
        }
    }

    /** Bounded multi-stream measurement; only completed, successful HTTP transfers count. */
    private suspend fun transfer(upload: Boolean): Double {
        val payload = if (upload) withContext(Dispatchers.Default) { ByteArray(MAX_CHUNK).also { SecureRandom().nextBytes(it) } } else null
        val reserved = AtomicLong(0)
        val completed = AtomicLong(0)
        val started = System.nanoTime()
        fun reserve(wanted: Int): Int {
            while (true) {
                val used = reserved.get()
                val remaining = MAX_PHASE_BYTES - used
                if (remaining <= 0) return 0
                val count = minOf(wanted.toLong(), remaining).toInt()
                if (reserved.compareAndSet(used, used + count)) return count
            }
        }
        // A short, adaptive test: four streams, at most seven seconds or 192 MiB per direction.
        withTimeoutOrNull(7000L) {
            supervisorScope {
                repeat(4) {
                    launch {
                        var wanted = 256 * 1024
                        while (isActive) {
                            val size = reserve(wanted)
                            if (size == 0) break
                            val before = System.nanoTime()
                            val count = try { requestTransfer(upload, size, payload) }
                            catch (e: CancellationException) { throw e }
                            catch (_: IOException) { break }
                            completed.addAndGet(count)
                            val seconds = ((System.nanoTime() - before) / 1_000_000_000.0).coerceAtLeast(.001)
                            wanted = (count / seconds * .45).toLong().coerceIn(256L * 1024, MAX_CHUNK.toLong()).toInt()
                        }
                    }
                }
            }
        }
        val seconds = (System.nanoTime() - started) / 1_000_000_000.0
        if (completed.get() == 0L) throw IOException("Не удалось измерить скорость")
        return speedMbps(completed.get(), seconds)
    }

    private suspend fun requestTransfer(upload: Boolean, size: Int, payload: ByteArray?): Long =
        suspendCancellableCoroutine { continuation ->
            val nonce = UUID.randomUUID().toString()
            val url = if (server == SpeedServer.CLOUDFLARE) {
                origin.newBuilder().addPathSegment(if (upload) "__up" else "__down")
                    .apply { if (!upload) addQueryParameter("bytes", size.toString()); addQueryParameter("nonce", nonce) }
                    .build()
            } else origin.newBuilder().addPathSegment(if (upload) "upload" else "download")
                .encodedQuery(nonce + if (upload) "" else "&size=$size").build()
            val builder = Request.Builder().url(url).header("Cache-Control", "no-cache")
                .header("Accept-Encoding", "identity")
            if (upload) builder.header("Content-Encoding", "identity")
                .post(requireNotNull(payload).toRequestBody("application/octet-stream".toMediaType(), 0, size))
            val call = client.newCall(builder.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("Ошибка связи с сервером измерений"))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val count = response.use {
                            if (!it.isSuccessful) throw IOException("Сервер измерений недоступен")
                            if (upload) size.toLong() else {
                                val input = it.body?.byteStream() ?: throw IOException("Пустой ответ сервера")
                                val buffer = ByteArray(65536)
                                var total = 0L
                                while (total < size) {
                                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), size - total).toInt())
                                    if (n < 0) break
                                    total += n
                                }
                                if (total != size.toLong() || input.read() != -1) throw IOException("Некорректный объём ответа")
                                total
                            }
                        }
                        if (continuation.isActive) continuation.resume(count)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(IOException("Не удалось завершить измерение"))
                    }
                }
            })
        }
}
