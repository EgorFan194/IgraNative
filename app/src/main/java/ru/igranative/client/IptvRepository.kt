package ru.igranative.client

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit
import kotlin.random.Random

internal data class TvChannel(
    val id: String, val number: String, val name: String,
    val program: String?, val start: Long?, val end: Long?, val stream: String?
)

internal fun providerStreamAllowed(value: String): Boolean {
    val url = runCatching { value.toHttpUrl() }.getOrNull() ?: return false
    return url.host == "itv.g-service.ru" &&
        url.port == (if (url.isHttps) 443 else 80) &&
        url.username.isEmpty() && url.password.isEmpty() && url.query == null &&
        url.encodedPath.startsWith("/live/") && url.encodedPath.endsWith(".m3u8")
}

internal fun joinTvCatalog(html: String, xml: String): List<TvChannel> {
    if (parseXml(xml, "programs")["error"]?.toIntOrNull() != 0)
        throw ApiFailure("Сервер не предоставил телепрограмму")
    val rows = ProviderXml.customerRows(xml, "programs").associateBy { it["program_id"] }
    val channels = Jsoup.parseBodyFragment(html).select("li.channels[id^=channel_]").mapNotNull { item ->
        val id = item.id().removePrefix("channel_")
        val name = item.selectFirst(".channel_name")?.text()?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        if (!id.matches(Regex("[0-9]{1,10}"))) return@mapNotNull null
        val row = rows[id]
        TvChannel(id, item.selectFirst(".channel_number")?.text().orEmpty(), name,
            row?.get("p_name"), row?.get("start_date")?.toLongOrNull(),
            row?.get("stop_date")?.toLongOrNull(), row?.get("live_url")?.takeIf(::providerStreamAllowed))
    }.distinctBy { it.id }
    if (channels.isEmpty()) throw ApiFailure("Сервер не вернул каталог каналов")
    return channels
}

/** Read-only catalog. HTML is parsed as text, never rendered or executed. */
internal class IptvRepository {
    fun load(session: Session, city: String): List<TvChannel> {
        val root = "https://my.g-service.ru/".toHttpUrl()
        // Isolated temporary cookies, never shared with the video player or saved to disk.
        val jar = object : CookieJar {
            private val cookies = mutableMapOf<String, Cookie>()
            override fun saveFromResponse(url: HttpUrl, values: List<Cookie>) {
                values.filter { it.name == "CGISESSID" && it.matches(url) }.forEach { cookies[it.name] = it }
            }
            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                cookies.values.filter { url.isHttps && url.host == root.host && it.matches(url) && it.expiresAt > System.currentTimeMillis() }
        }
        val client = OkHttpClient.Builder().cookieJar(jar).followRedirects(false)
            .followSslRedirects(false).connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()
        fun request(url: HttpUrl, form: FormBody? = null, ajax: Boolean = false): String {
            val builder = Request.Builder().url(url)
            if (ajax) builder.header("X-Requested-With", "XMLHttpRequest")
                .header("Origin", "https://my.g-service.ru").header("Referer", root.toString())
            if (form != null) builder.post(form)
            return client.newCall(builder.build()).execute().use { r ->
                if (!r.isSuccessful) throw ApiFailure("Ошибка IPTV (HTTP ${r.code})")
                val source = r.body?.source() ?: throw ApiFailure("Пустой ответ IPTV")
                if (source.request(2L * 1024 * 1024 + 1)) throw ApiFailure("Слишком большой каталог")
                source.readUtf8()
            }
        }
        // Observed login handshake is a GET with the current account key and a second GET.
        request(root.newBuilder().addQueryParameter("authkey", session.token).build())
        request(root)
        val html = request(root, FormBody.Builder().add("action", "iptv")
            .add("authkey", session.token).add("xyz", Random.nextDouble().toString()).build(), true)
        val url = root.newBuilder().addPathSegments("api/tvmiddleware/api/channels/program/")
            .addQueryParameter("authkey", session.token).addQueryParameter("city", city)
            .addQueryParameter("xyz", Random.nextDouble().toString()).build()
        return joinTvCatalog(html, request(url, ajax = true))
    }
}
