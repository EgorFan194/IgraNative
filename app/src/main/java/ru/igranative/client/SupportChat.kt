package ru.igranative.client

import android.content.Context

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal data class SupportMessage(
    val id: String, val text: String, val own: Boolean, val name: String?,
    val time: String?, val delivered: Boolean = false
)
internal data class SupportHistory(val messages: List<SupportMessage>, val hasMore: Boolean)
internal data class SupportState(
    val connecting: Boolean = false, val connected: Boolean = false,
    val loading: Boolean = false, val historyReady: Boolean = false,
    val hasMore: Boolean = false, val messages: List<SupportMessage> = emptyList(),
    val sending: Boolean = false, val error: String? = null,
    val needsName: Boolean = false, val sendError: String? = null, val pushRegistration: PushRegistration? = null, val cabinetKeyStatus: String? = null
)

private val supportId = Regex("[A-Za-z0-9_-]{1,128}")
internal fun supportSameContract(cid: String, account: String): Boolean {
    val a = cid.trim()
    val b = account.trim()
    val digits = Regex("[0-9]{1,20}")
    return a.matches(digits) && b.matches(digits) && a.trimStart('0').isNotEmpty() &&
        a.trimStart('0') == b.trimStart('0')
}
internal fun supportPlainText(raw: String): String {
    val body = Jsoup.parseBodyFragment(raw).body()
    body.select("script,style,iframe,object").remove()
    body.select("img").forEach { it.after("[Изображение]"); it.remove() }
    return body.wholeText().trim().take(12000)
}
internal fun supportWireText(text: String): String = text.replace("&", "&amp;")
    .replace("<", "&lt;").replace(">", "&gt;").replace("\r\n", "\n").replace("\r", "\n")
    .replace("\n", "<br>")

internal fun parseSupportMessage(obj: JSONObject): SupportMessage? {
    if (obj.optInt("result", -1) != 0) return null
    val id = obj.optString("msg_id").takeIf { it.matches(supportId) } ?: return null
    val raw = obj.optString("message").takeIf { it.isNotBlank() && it.length <= 64000 } ?: return null
    val own = obj.optString("from") == "user"
    val body = supportPlainText(raw)
    if (body.isBlank()) return null
    return SupportMessage(id, body, own,
        obj.optString("name").takeIf { !own && it.isNotBlank() }?.take(160),
        obj.optString("time").takeIf { it.isNotBlank() }?.take(80),
        obj.optString("status").equals("delivered", true))
}
internal fun parseSupportHistory(raw: String): SupportHistory {
    val obj = JSONObject(raw)
    if (obj.optInt("result", -1) != 0) throw IOException("История недоступна")
    val rows = when (val value = obj.opt("messages")) {
        null, JSONObject.NULL -> emptyList()
        is JSONArray -> (0 until value.length()).mapNotNull { value.optJSONObject(it) }
        is JSONObject -> value.keys().asSequence().mapNotNull { value.optJSONObject(it) }.toList()
        else -> throw IOException("Неизвестный формат истории")
    }
    val messages = rows.mapNotNull(::parseSupportMessage)
    if (rows.isNotEmpty() && messages.isEmpty()) throw IOException("Неизвестный формат сообщений")
    return SupportHistory(messages.distinctBy { it.id }, rows.size >= 20)
}

/** Keep older cached messages and messages received while the latest page was loading.
 * The latest page's order is authoritative, and delivery status never regresses. */
internal fun mergeLatestSupportHistory(existing: List<SupportMessage>, latest: List<SupportMessage>,
                                       previousIds: Set<String>): List<SupportMessage> {
    val old = existing.associateBy { it.id }
    val fresh = latest.distinctBy { it.id }.map {
        it.copy(delivered = it.delivered || old[it.id]?.delivered == true)
    }
    val ids = fresh.map { it.id }.toSet()
    val prefix = existing.filter { it.id !in ids && it.id in previousIds }
    val tail = existing.filter { it.id !in ids && it.id !in previousIds }
    return (prefix + fresh + tail).distinctBy { it.id }.takeLast(1000)
}

/** A foreground, account-scoped connection; all mutable state is accessed on the UI scope. */
internal class SupportChat(private val session: Session, private val scope: CoroutineScope, context: Context) {
    private val provider = ProviderRepository(context.applicationContext)
    var state by mutableStateOf(SupportState())
        private set
    private val root = "https://mybook.g-service.ru:12589/".toHttpUrl()
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var historyCall: Call? = null
    private var historyJob: Job? = null
    private var historyRecoveryAvailable = true
    private var connection: String? = null
    private var chatKey: String? = null
    private var authenticatedCid: String? = null
    private var authTimer: Job? = null
    private var prepareJob: Job? = null
    private var sendTimer: Job? = null
    private var pending: SupportMessage? = null
    private var generation = 0
    private var active = false
    private val random = SecureRandom()

    fun connect() {
        historyRecoveryAvailable = true
        startConnection(null)
    }

    fun saveName(name: String) {
        if (!state.needsName || state.connecting || !validChatName(name)) return
        historyRecoveryAvailable = true
        startConnection(name.trim())
    }

    private fun startConnection(nameToSave: String?) {
        disconnect()
        active = true
        val attempt = ++generation
        state = state.copy(connecting = true, connected = false, historyReady = false, error = null, needsName = nameToSave != null, pushRegistration = null, cabinetKeyStatus = null)
        prepareJob = scope.launch {
            try {
                val billing = BillingRepository(session)
                val issued = withContext(Dispatchers.IO) { billing.prepareSupport() }
                if (!active || generation != attempt) return@launch
                chatKey = issued
                state = state.copy(cabinetKeyStatus = if (issued == session.token)
                    "Ключ кабинета совпадает с ключом аккаунта" else "Получен отдельный ключ кабинета")
                val currentName = withContext(Dispatchers.IO) { billing.supportName(issued) }
                if (!active || generation != attempt) return@launch
                if (currentName.isBlank()) {
                    if (nameToSave == null) {
                        state = state.copy(connecting = false, needsName = true)
                        return@launch
                    }
                    withContext(Dispatchers.IO) { billing.saveInitialSupportName(issued, nameToSave) }
                    if (!active || generation != attempt) return@launch
                }
                state = state.copy(needsName = false)
                val push = withContext(Dispatchers.IO) { provider.prepareSupportPush(session) }
                if (!active || generation != attempt) return@launch
                state = state.copy(pushRegistration = push)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val detail = e.message?.takeIf { e is ApiFailure && it in setOf(
                    "Кабинет не выдал ключ для чата", "Договор в кабинете не совпадает с аккаунтом",
                    "Не удалось прочитать имя для чата", "Сервер не сохранил имя для чата",
                    "Не удалось подтвердить сохранение имени") }
                if (active && generation == attempt) fail(detail ?: if (nameToSave != null) "Не удалось подтвердить сохранение имени. Повторите подключение." else "Не удалось открыть кабинет перед подключением к чату.")
                return@launch
            }
            if (active && generation == attempt) openSocket(attempt)
        }
    }

    private fun openSocket(attempt: Int) {
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch {
                    if (active && generation == attempt && socket === webSocket) {
                        if (text.length <= 262144) {
                            try { receive(webSocket, JSONObject(text)) }
                            catch (_: Exception) { fail("Некорректный ответ техподдержки") }
                        } else fail("Слишком большой ответ техподдержки")
                    }
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scope.launch {
                    if (active && generation == attempt && socket === webSocket)
                        fail("Соединение с техподдержкой прервано")
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                scope.launch {
                    if (active && generation == attempt && socket === webSocket)
                        fail("Соединение с техподдержкой закрыто")
                }
            }
        }
        socket = client.newWebSocket(Request.Builder().url(root.newBuilder().addPathSegment("ws").build())
            .header("Origin", "https://my.g-service.ru").build(), listener)
        authTimer = scope.launch {
            delay(18000)
            if (active && generation == attempt && !state.connected) fail("Нет ответа от техподдержки")
        }
    }

    private fun receive(ws: WebSocket, obj: JSONObject) {
        when (obj.optString("method")) {
            "auth_request" -> {
                if (state.connected || connection != null) return
                val id = obj.optString("connection_id").takeIf { it.matches(supportId) }
                    ?: return fail("Не удалось начать сеанс чата")
                connection = id
                val key = chatKey ?: return fail("Кабинет не выдал ключ для чата")
                if (!ws.send(JSONObject().put("method", "auth_response").put("type", "user")
                    .put("authkey", key).toString())) fail("Не удалось начать сеанс чата")
            }
            "auth" -> {
                if (state.connected) return
                val code = obj.optInt("result", -1)
                if (code != 0) {
                    val detail = supportPlainText(obj.optString("msg")).replace(session.token, "[скрыто]")
                        .let { msg -> chatKey?.let { msg.replace(it, "[скрыто]") } ?: msg }
                        .replace(Regex("[A-Za-z0-9_-]{20,}"), "[скрыто]").take(180)
                    return fail(if (code >= 0)
                        "Сервер отклонил вход в чат (код $code)." +
                            (if (detail.isNotBlank() && detail != "null") " Ответ: $detail." else "") +
                            (if (code == 1) " Ключ не принят сервисом чата."
                            else " Повторите вход в аккаунт.")
                        else "Сервер не предоставил код авторизации чата.")
                }
                if (connection == null) return fail("Сервер не подтвердил сеанс чата.")
                val cid = obj.optString("cid").trim()
                val expected = session.account.trim()
                // Accept only equivalent decimal representations (e.g. leading zeros), never another contract.
                if (!supportSameContract(cid, expected))
                    return fail("Договор чата не совпадает с выбранным аккаунтом. Повторите вход.")
                authenticatedCid = cid
                authTimer?.cancel()
                state = state.copy(connecting = false, connected = true, error = null)
                ws.send(JSONObject().put("method", "changeusermode").put("user_mode", 0).toString())
                loadHistory()
            }
            "message" -> if (state.connected) {
                parseSupportMessage(obj)?.let { incoming ->
                    merge(listOf(incoming))
                    acknowledge(listOf(incoming))
                }
            }
            "message_response" -> if (state.connected) {
                val sent = pending ?: return
                if (obj.optString("msg_id") != sent.id) return
                sendTimer?.cancel()
                pending = null
                state = state.copy(sending = false)
                if (obj.optInt("result", -1) == 0) {
                    merge(listOf(sent.copy(time = obj.optString("time").takeIf { it.isNotBlank() },
                        delivered = obj.optString("status").equals("delivered", true))))
                } else state = state.copy(sendError = "Сервер отклонил сообщение. Проверьте текст перед повторной отправкой.")
            }
            "message_status" -> if (state.connected) {
                val id = obj.optString("msg_id")
                state = state.copy(messages = state.messages.map { if (it.id == id) it.copy(delivered = true) else it })
            }
        }
    }

    private fun merge(messages: List<SupportMessage>, older: Boolean = false) {
        val existing = state.messages.associateBy { it.id }
        val fresh = messages.map { incoming ->
            incoming.copy(delivered = incoming.delivered || existing[incoming.id]?.delivered == true)
        }.associateBy { it.id }
        val ordered = if (older) messages.map { it.id } + state.messages.map { it.id }
            else state.messages.map { it.id } + messages.map { it.id }
        state = state.copy(messages = ordered.distinct().mapNotNull { fresh[it] ?: existing[it] }.takeLast(1000))
    }

    private fun acknowledge(messages: List<SupportMessage>) {
        val ids = messages.filter { !it.own && !it.delivered }.map { it.id }.distinct()
        if (state.connected && ids.isNotEmpty()) socket?.send(JSONObject().put("method", "accept_message")
            .put("msg_id", JSONArray(ids)).put("from", "user").toString())
    }

    fun loadHistory(older: Boolean = false) {
        val id = connection ?: return
        val cid = authenticatedCid ?: return
        if (!state.connected || state.loading || state.sending || (older && !state.historyReady)) return
        val cursor = if (older) state.messages.firstOrNull()?.id ?: return else "0"
        val attempt = generation
        val previousIds = state.messages.map { it.id }.toSet()
        state = state.copy(loading = true, error = null,
            historyReady = if (older) state.historyReady else false)
        val url = root.newBuilder().addPathSegment("loadmsg").addPathSegment(id)
            .addPathSegment(cid).addPathSegment(cursor).addPathSegment("20").build()
        historyJob = scope.launch {
            // The chat server may not expose the new connection's history immediately after auth.
            // Retrying reads is safe; messages are never automatically sent again.
            var result: SupportHistory? = null
            for (wait in listOf(0L, 700L, 1800L)) {
                if (wait > 0) delay(wait)
                if (!active || generation != attempt || !state.connected) return@launch
                val call = client.newCall(Request.Builder().url(url)
                    .header("Origin", "https://my.g-service.ru").build())
                historyCall = call
                result = withContext(Dispatchers.IO) {
                    try {
                        call.execute().use { response ->
                            val source = response.body?.source()
                            if (!response.isSuccessful || source == null || source.request(524289L)) null
                            else parseSupportHistory(source.readUtf8())
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                }
                if (!active || generation != attempt || historyCall !== call) return@launch
                historyCall = null
                if (result != null) break
            }
            if (!active || generation != attempt) return@launch
            val history = result
            historyJob = null
            if (history == null) {
                state = state.copy(loading = false)
                if (!older && historyRecoveryAvailable && !state.sending) {
                    // One fresh authenticated socket per foreground/user connection attempt.
                    historyRecoveryAvailable = false
                    startConnection(null)
                } else {
                    state = state.copy(error = if (state.messages.isEmpty()) "Не удалось загрузить историю"
                        else "Не удалось обновить историю. Показаны предыдущие сообщения.")
                }
            } else {
                if (older) merge(history.messages.reversed(), true)
                else state = state.copy(messages = mergeLatestSupportHistory(
                    state.messages, history.messages, previousIds))
                state = state.copy(loading = false, historyReady = true, hasMore = history.hasMore)
                acknowledge(history.messages)
            }
        }
    }

    fun send(text: String): Boolean {
        val clean = text.trim()
        if (!state.connected || !state.historyReady || state.sending || clean.isBlank() || clean.length > 4000) return false
        val symbols = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val id = (1..10).map { symbols[random.nextInt(symbols.length)] }.joinToString("")
        val item = SupportMessage(id, clean, true, null, null)
        val payload = JSONObject().put("method", "message").put("from", "user")
            .put("message", supportWireText(clean)).put("msg_id", id).toString()
        if (socket?.send(payload) != true) {
            state = state.copy(sendError = "Сообщение не отправлено. Переподключитесь к чату.")
            return false
        }
        pending = item
        state = state.copy(sending = true, sendError = null)
        sendTimer = scope.launch {
            delay(20000)
            if (pending?.id == id) {
                pending = null
                state = state.copy(sending = false, historyReady = false, sendError = "Нет подтверждения отправки. Обновите историю перед повтором.")
            }
        }
        return true
    }

    private fun fail(message: String) {
        disconnect()
        state = state.copy(error = message)
    }
    fun disconnect() {
        active = false
        generation++
        prepareJob?.cancel()
        prepareJob = null
        authTimer?.cancel()
        sendTimer?.cancel()
        historyCall?.cancel()
        historyCall = null
        historyJob?.cancel()
        historyJob = null
        socket?.cancel()
        socket = null
        connection = null
        chatKey = null
        authenticatedCid = null
        val uncertain = pending != null
        pending = null
        state = state.copy(connecting = false, connected = false, loading = false, historyReady = false, sending = false,
            sendError = if (uncertain) "Отправка не подтверждена. Проверьте историю при подключении." else state.sendError)
    }
}
