package ru.igranative.client

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit
import kotlin.random.Random

internal data class SubscriberInfo(
    val fullName: String?,
    val address: String?,
    val connectionType: String?,
    val registeredAt: String?,
    val login: String?,
    val ipAddress: String?,
    val access: String?,
    val tariff: String?,
    val balance: String?,
    val credit: String?,
    val gpon: String?
)

internal data class ContractLink(val id: String, val address: String?)

/** Only contract IDs listed by the authenticated cabinet; no arbitrary contract queries. */
internal fun parseContractLink(html: String, requested: String): ContractLink {
    val page = Jsoup.parseBodyFragment(html)
    val pattern = Regex("""^javascript:loadPage\(\s*'info'\s*,\s*'[^']*'\s*,\s*'([0-9]{1,20})'\s*\)\s*;?$""")
    val options = page.select("a[href]").mapNotNull { link ->
        val id = pattern.matchEntire(link.attr("href").trim())?.groupValues?.get(1) ?: return@mapNotNull null
        val address = link.closest(".data-mainset-expanded")?.selectFirst(".address")?.text()?.takeIf { it.isNotBlank() }
        ContractLink(id, address)
    }.distinctBy { it.id }
    return options.firstOrNull { it.id == requested.trim() }
        ?: options.singleOrNull()
        ?: throw ApiFailure("Не удалось сопоставить договор в личном кабинете")
}

/** Parses the server's informational HTML, never executes JavaScript or renders a page. */
internal fun parseSubscriber(html: String, address: String?): SubscriberInfo {
    val page = Jsoup.parseBodyFragment(html)
    val fields = linkedMapOf<String, String>()
    val labels = mapOf(
        "ФИО" to "name", "Тип подключения" to "type", "Дата регистрации" to "registered",
        "Логин" to "login", "IP-адрес" to "ip", "Доступ" to "access",
        "Тариф" to "tariff", "Баланс" to "balance", "Кредит" to "credit"
    )
    page.select("strong").forEach { label ->
        val key = labels[label.text().trim().removeSuffix(":").trim()] ?: return@forEach
        val row = label.parent() ?: return@forEach
        // The observed field is a dedicated DIV: its first child is the label,
        // followed by text or (for access) a colored FONT containing text.
        if (row.tagName() != "div" || row.children().firstOrNull() != label) return@forEach
        val value = row.clone().apply { select("strong, script, style, a, button, input").remove() }.text().trim()
        if (value.isNotBlank()) fields.putIfAbsent(key, value)
    }
    val gpon = page.select("h3").firstOrNull { it.text().trim().equals("GPON приставка", ignoreCase = true) }
        ?.closest(".custom-corners")?.select(".ui-body")?.joinToString("\n") { body ->
            val copy = body.clone()
            copy.select("script, style, a, button, input, select").remove()
            val paragraphs = copy.select("p").map { it.text().trim() }.filter { it.isNotBlank() }
            if (paragraphs.isEmpty()) copy.text().trim() else paragraphs.joinToString("\n")
        }?.trim()?.takeIf { it.isNotBlank() }
    if (fields.isEmpty()) throw ApiFailure("Сервер не вернул сведения абонента")
    return SubscriberInfo(fields["name"], address, fields["type"], fields["registered"],
        fields["login"], fields["ip"], fields["access"], fields["tariff"], fields["balance"],
        fields["credit"], gpon)
}

internal class SubscriberRepository {
    fun load(session: Session): SubscriberInfo {
        val root = "https://my.g-service.ru/".toHttpUrl()
        val jar = object : CookieJar {
            private val cookies = mutableMapOf<String, Cookie>()
            override fun saveFromResponse(url: HttpUrl, cookiesFromServer: List<Cookie>) {
                cookiesFromServer.filter { it.name == "CGISESSID" && it.matches(url) }
                    .forEach { cookies[it.name] = it }
            }
            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                cookies.values.filter { url.isHttps && url.host == root.host && it.matches(url) &&
                    it.expiresAt > System.currentTimeMillis() }
        }
        val client = OkHttpClient.Builder().cookieJar(jar).followRedirects(false)
            .followSslRedirects(false).connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()
        fun request(url: HttpUrl, form: FormBody? = null): String {
            val builder = Request.Builder().url(url)
            if (form != null) builder.post(form).header("X-Requested-With", "XMLHttpRequest")
                .header("Origin", root.toString().removeSuffix("/")).header("Referer", root.toString())
            return client.newCall(builder.build()).execute().use { r ->
                if (!r.isSuccessful) throw ApiFailure("Ошибка профиля (HTTP ${r.code})")
                val source = r.body?.source() ?: throw ApiFailure("Пустой ответ профиля")
                if (source.request(512L * 1024 + 1)) throw ApiFailure("Слишком большой ответ профиля")
                source.readUtf8()
            }
        }
        request(root.newBuilder().addQueryParameter("authkey", session.token).build())
        request(root)
        val cabinet = request(root, FormBody.Builder().add("action", "cabinet")
            .add("xyz", Random.nextDouble().toString()).build())
        val contract = parseContractLink(cabinet, session.account)
        val info = request(root, FormBody.Builder().add("action", "getinfo")
            .add("cid", contract.id).add("authkey", session.token)
            .add("xyz", Random.nextDouble().toString()).build())
        return parseSubscriber(info, contract.address)
    }
}
