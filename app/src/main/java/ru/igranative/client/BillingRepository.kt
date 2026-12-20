package ru.igranative.client

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.json.JSONObject
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Calendar
import java.io.IOException
import kotlin.random.Random

internal data class PlanOption(val id: String, val label: String, val price: BigDecimal, val current: Boolean, val editable: Boolean = true)
internal data class ServiceOption(val name: String, val costKey: String, val label: String, val active: Boolean, val editable: Boolean, val orderKey: String = name)
internal data class PendingOrder(val name: String, val description: String?, val submitted: String?, val execution: String?)
internal data class PlanOptions(val plans: List<PlanOption>, val services: List<ServiceOption>,
    val pending: Boolean = false, val orders: List<PendingOrder> = emptyList())
internal class PaymentFormInfo(val emailRequired: Boolean, val amountRequired: Boolean,
    val account: String, val paymentType: String, val uid: String)
internal data class PaymentDisplay(val width: Int, val height: Int, val utcOffset: Int)

internal fun parsePaymentLink(raw: String): HttpUrl {
    val result = try { JSONObject(raw) } catch (_: Exception) { throw ApiFailure("Некорректный ответ оплаты") }
    if (result.optInt("code", -1) != 0 || result.optString("type") != "payment")
        throw ApiFailure("Провайдер не создал счёт")
    val link = try { result.getString("url").toHttpUrl() } catch (_: Exception) {
        throw ApiFailure("Провайдер не вернул платёжную ссылку")
    }
    if (!link.isHttps || link.host != "payeko.ru" || link.port != 443 ||
        link.username.isNotEmpty() || link.password.isNotEmpty() ||
        link.encodedPath != "/new/pay_ru" || link.queryParameterNames != setOf("orderId") ||
        link.queryParameterValues("orderId").size != 1 || link.queryParameter("orderId").isNullOrBlank() ||
        link.fragment != null) throw ApiFailure("Неизвестный адрес платёжной системы")
    return link
}

internal fun parsePlanOptions(html: String): PlanOptions {
    val page = Jsoup.parseBodyFragment(html)
    val pending = page.select(".orders, [id^=serviceorder_]").isNotEmpty()
    val orders = page.select("li.orders[id^=serviceorder_]").mapNotNull { item ->
        fun field(selector: String) = item.selectFirst(selector)?.text()?.trim()?.takeIf { it.isNotBlank() }?.take(300)
        val name = field(".order_name") ?: return@mapNotNull null
        PendingOrder(name, field(".order_advanced"), field(".order_time"), field(".change_date"))
    }
    val priceSelect = page.selectFirst("select[name=price]")
    val plans = priceSelect?.select("option")?.mapNotNull { option ->
        val values = option.attr("value").split(':')
        if (values.size != 2 || !values[0].matches(Regex("[0-9]{1,12}"))) return@mapNotNull null
        val price = values[1].toBigDecimalOrNull()?.takeIf { it.signum() >= 0 } ?: return@mapNotNull null
        PlanOption(values[0], option.text().trim().removePrefix("*").trim(), price, option.hasAttr("selected"),
            !option.hasAttr("disabled") && priceSelect?.hasAttr("disabled") != true)
    }.orEmpty().distinctBy { it.id }
    val services = page.select("select.service[name]").mapNotNull { select ->
        val name = select.attr("name")
        val suffix = select.attr("data-value")
        val key = if (suffix.isBlank()) name else "${name}_${suffix}"
        val orderKey = select.attr("data-realtid").ifBlank { name }
        if (!key.matches(Regex("[a-z][a-z0-9_]{0,80}")) ||
            !orderKey.matches(Regex("[a-z0-9][a-z0-9_]{0,80}")) ||
            orderKey in setOf("authkey", "xyz", "price", "enable_time")) return@mapNotNull null
        val label = select.closest(".service_item")?.selectFirst("b")?.text()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val opts = select.select("option")
        if (opts.map { it.attr("value") }.toSet() != setOf("on", "off")) return@mapNotNull null
        ServiceOption(name, key, label, (opts.firstOrNull { it.hasAttr("selected") } ?: opts.firstOrNull())?.attr("value") == "on",
            !select.hasAttr("disabled"), orderKey)
    }
    // A partial/ambiguous form is never safe for constructing a service-change request.
    if (services.size != page.select("select.service[name]").size ||
        services.map { it.name }.distinct().size != services.size ||
        services.map { it.orderKey }.distinct().size != services.size)
        throw ApiFailure("Не удалось проверить список услуг")
    if (priceSelect != null && plans.size != priceSelect.select("option").size)
        throw ApiFailure("Не удалось проверить список тарифов")
    if (plans.isEmpty() && !pending) throw ApiFailure("Сервер не предоставил тарифы")
    return PlanOptions(plans, services, pending, orders)
}

internal data class TariffQuote(val current: BigDecimal, val proposed: BigDecimal, val nextMonth: Boolean)
internal class OrderRejected(val code: Int) : IOException("Провайдер отклонил заявку (код $code)")
internal class OrderChanged : IOException("Стоимость или доступность услуг изменилась. Откройте тарифы заново.")

internal fun tariffTotal(options: PlanOptions, plan: PlanOption, enabled: Set<String>,
                         prices: Map<String, BigDecimal>): BigDecimal? {
    if (enabled.any { id -> options.services.none { it.name == id } }) return null
    val rows = options.services.filter { it.name in enabled }
    if (rows.any { it.costKey !in prices }) return null
    return rows.fold(plan.price) { amount, row -> amount + prices.getValue(row.costKey) }
}

internal fun tariffChangeFields(options: PlanOptions, plan: PlanOption, enabled: Set<String>,
                                nextMonth: Boolean): Map<String, String> {
    require(!options.pending && options.plans.count { it.current } == 1 && plan in options.plans)
    require(enabled.all { id -> options.services.any { it.name == id } })
    val fields = linkedMapOf<String, String>()
    if (!plan.current) {
        require(plan.editable)
        fields["price"] = plan.id
    }
    for (service in options.services) {
        val active = service.name in enabled
        if (active == service.active) continue
        require(service.editable)
        require(service.orderKey.matches(Regex("[a-z0-9][a-z0-9_]{0,80}")))
        require(service.orderKey !in setOf("authkey", "xyz", "price", "enable_time"))
        require(fields.put(service.orderKey, if (active) "on" else "off") == null)
    }
    require(fields.isNotEmpty())
    if (nextMonth) fields["enable_time"] = "next-month"
    return fields
}

internal fun parsePaymentForm(html: String): PaymentFormInfo {
    val form = Jsoup.parseBodyFragment(html).selectFirst("form#payform_card")
        ?: throw ApiFailure("Сервер не вернул форму оплаты")
    val amount = form.selectFirst("input[name=pay][type=number]") ?: throw ApiFailure("Нет поля суммы")
    val email = form.selectFirst("input[name=email][type=email]") ?: throw ApiFailure("Нет поля email")
    if (form.selectFirst("input[name=action]")?.attr("value") != "paybankcard")
        throw ApiFailure("Неизвестная форма оплаты")
    fun field(name: String): String {
        val fields = form.select("input[name=$name]").toList().filter { it.attr("type").equals("hidden", ignoreCase = true) }
        if (fields.isEmpty()) throw ApiFailure("В форме оплаты отсутствует поле $name")
        val values = fields.map { it.attr("value").trim() }.distinct()
        if (values.size != 1) throw ApiFailure("В форме оплаты конфликт поля $name")
        val value = values.single()
        // An empty uid control uses the established sixteen-zero placeholder.
        // An explicitly empty uid control can use that observed placeholder, not a random identifier.
        if (name == "uid" && value.isEmpty()) return "0000000000000000"
        if (value.isBlank() || value.length > 512) throw ApiFailure("Некорректное поле оплаты: $name")
        return value
    }
    val type = field("payment_type")
    if (type != "invoice") throw ApiFailure("Неизвестный тип оплаты")
    return PaymentFormInfo(email.hasAttr("required"), amount.hasAttr("required"),
        field("ls"), type, field("uid"))
}

/** Read only the explicit key assignment emitted by the authenticated cabinet page.
 * Do not execute scripts, take keys from other pages, or accept ambiguous assignments. */
internal fun parseCabinetChatKey(html: String): String? {
    val pattern = Regex("""\bvar\s+authkey\s*=\s*["']([A-Za-z0-9._~-]{16,256})["']\s*;""")
    val matches = Jsoup.parse(html).select("script:not([src])").flatMap { element ->
        pattern.findAll(element.data()).map { it.groupValues[1] }.toList()
    }
    return matches.singleOrNull()
}

/** An absent settings control is not evidence that the chat name is empty. */
internal fun parseChatName(html: String): String {
    val controls = Jsoup.parseBodyFragment(html).select("textarea[name=name]")
    if (controls.size != 1) throw ApiFailure("Не удалось прочитать имя для чата")
    return controls.single().wholeText().trim()
}

internal fun validChatName(name: String): Boolean =
    name.trim().length in 1..80 && name.none { it.isISOControl() || it in "<>&" }

/** Provider cabinet actions; mutations require explicit UI confirmation. */
internal class BillingRepository(private val session: Session) {
    private val root = "https://my.g-service.ru/".toHttpUrl()
    private val jar = object : CookieJar {
        private val cookies = mutableMapOf<String, Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookiesFromServer: List<Cookie>) {
            cookiesFromServer.filter { it.name == "CGISESSID" && it.matches(url) }
                .forEach { cookies[it.name] = it }
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookies.values.filter { url.isHttps && url.host == root.host && it.matches(url) &&
                it.expiresAt > System.currentTimeMillis() }
    }
    private val client = OkHttpClient.Builder().cookieJar(jar).followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()
    private var contract: ContractLink? = null
    private fun request(url: HttpUrl, form: FormBody? = null, ajax: Boolean = false, mutation: Boolean = false): String {
        val builder = Request.Builder().url(url).header("Accept", "*/*").header("Accept-Language", "ru-RU,ru;q=0.9")
        if (ajax || form != null) builder.header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", root.toString().removeSuffix("/")).header("Referer", root.toString())
        if (form != null) builder.post(form)
        // The provider exposes a state-changing GET. Never resend it, even on a retryable HTTP response.
        val sender = if (mutation) {
            val sent = AtomicBoolean(false)
            builder.cacheControl(CacheControl.FORCE_NETWORK)
            client.newBuilder().addNetworkInterceptor { chain ->
                if (!sent.compareAndSet(false, true)) throw IOException("Повторная отправка заявки заблокирована")
                chain.proceed(chain.request())
            }.build()
        } else client
        return sender.newCall(builder.build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiFailure("Ответ кабинета: HTTP ${r.code}")
            val source = r.body?.source() ?: throw ApiFailure("Пустой ответ кабинета")
            if (source.request(512L * 1024 + 1)) throw ApiFailure("Слишком большой ответ кабинета")
            source.readUtf8()
        }
    }
    private fun openCabinet(): String {
        request(root.newBuilder().addQueryParameter("authkey", session.token).build())
        val page = request(root)
        contract = parseContractLink(request(root, FormBody.Builder().add("action", "cabinet")
            .add("xyz", Random.nextDouble().toString()).build()), session.account)
        return page
    }
    private fun ensureContract() {
        if (contract == null) openCabinet()
    }
    /** Use the key actually issued to the authenticated page, after verifying the contract. */
    @Synchronized fun prepareSupport(): String {
        val page = openCabinet()
        if (!supportSameContract(contract?.id.orEmpty(), session.account))
            throw ApiFailure("Договор в кабинете не совпадает с аккаунтом")
        return parseCabinetChatKey(page) ?: throw ApiFailure("Кабинет не выдал ключ для чата")
    }
    /** Both reads and the explicit name-only write use the verified cabinet session. */
    @Synchronized fun supportName(key: String): String {
        if (!supportSameContract(contract?.id.orEmpty(), session.account))
            throw ApiFailure("Договор в кабинете не совпадает с аккаунтом")
        return parseChatName(request(root, FormBody.Builder().add("action", "settings")
            .add("authkey", key).add("xyz", Random.nextDouble().toString()).build()))
    }

    @Synchronized fun saveInitialSupportName(key: String, name: String) {
        require(validChatName(name))
        // Do not change an existing chat name, notifications or delegated contract settings.
        if (supportName(key).isNotBlank()) return
        val form = FormBody.Builder().add("authkey", key).add("update_settings", "1")
            .add("xyz", Random.nextDouble().toString()).add("name", name.trim()).build()
        val url = root.newBuilder().addPathSegments("api/tvmiddleware/api/settings/save/").build()
        val response = request(url, form, mutation = true)
        if (parseXml(response, "settingssave")["error"]?.toIntOrNull() != 0)
            throw ApiFailure("Сервер не сохранил имя для чата")
        if (supportName(key).isBlank()) throw ApiFailure("Не удалось подтвердить сохранение имени")
    }

    private var notificationKey: String? = null

    /** Read the list using the authenticated cabinet cookie; do not mark items implicitly. */
    @Synchronized fun notifications(): NotificationPage {
        if (notificationKey == null) notificationKey = prepareSupport()
        val form = FormBody.Builder().add("action", "notifications")
            .add("category", "all").add("xyz", Random.nextDouble().toString()).build()
        return parseNotifications(request(root, form))
    }

    /** Mark only explicitly selected, still-unread entries of the verified account. */
    @Synchronized fun markNotificationsRead(ids: Set<String>): NotificationPage {
        require(ids.isNotEmpty() && ids.size <= 500 && ids.all { it.matches(notificationIdPattern) })
        val current = notifications()
        val selected = current.items.filter { it.unread && it.id in ids }.map { it.id }
        if (selected.isEmpty()) return current
        val key = notificationKey ?: throw ApiFailure("Не удалось открыть кабинет")
        val form = FormBody.Builder().add("action", "readnotifications")
            .add("ids", selected.joinToString(",")).add("authkey", key)
            .add("xyz", Random.nextDouble().toString()).build()
        parseNotificationReadCount(request(root, form, mutation = true))
        // Read back current status rather than assume the mutation marked every selected row.
        return notifications()
    }

    private fun readForm(action: String): String {
        require(action in setOf("getservices", "getinfo", "getpayform"))
        ensureContract()
        return request(root, FormBody.Builder().add("action", action)
            .add("cid", contract!!.id).add("authkey", session.token).add("xyz", Random.nextDouble().toString()).build())
    }
    fun plans(): PlanOptions = parsePlanOptions(readForm("getservices"))
    @Synchronized fun payment(): PaymentFormInfo {
        // The original cabinet requests contract details immediately before asking for the payment form.
        readForm("getinfo")
        return parsePaymentForm(readForm("getpayform")).also {
            if (it.account != session.account.trim()) throw ApiFailure("Номер договора в форме не совпадает")
        }
    }
    @Synchronized fun createPayment(amount: BigDecimal, email: String, display: PaymentDisplay): HttpUrl {
        require(amount.signum() > 0 && amount.scale() <= 2 && amount.precision() <= 12)
        require(email.length in 3..128 && email.contains('@') && email.none { it.isWhitespace() })
        // Refresh the form so the hidden uid and session cookie are current; never persist them.
        val form = payment()
        val body = FormBody.Builder().add("ls", form.account).add("payment_type", form.paymentType)
            .add("pay", amount.toPlainString()).add("email", email).add("uid", form.uid)
            .add("action", "paybankcard").add("language", "ru-RU").add("colorDepth", "24")
            .add("screenHeight", display.height.toString()).add("screenWidth", display.width.toString())
            .add("utcOffset", display.utcOffset.toString()).add("xyz", Random.nextDouble().toString()).build()
        return parsePaymentLink(request(root, body))
    }
    fun prices(options: PlanOptions, plan: PlanOption): Map<String, BigDecimal> {
        require(plan in options.plans)
        if (options.services.isEmpty()) return emptyMap()
        val keys = options.services.map { it.costKey }
        val url = root.newBuilder().addPathSegments("api/tvmiddleware/api/servicecost/")
            .addQueryParameter("services", keys.joinToString(","))
            .addQueryParameter("price", plan.id).addQueryParameter("xyz", Random.nextDouble().toString()).build()
        return ProviderXml.serviceCosts(request(url, ajax = true)).filterKeys { it in keys }
            .mapNotNull { (k, v) -> v.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }?.let { k to it } }.toMap()
    }
    /** Re-read state and prices before sending exactly the reviewed differences. */
    @Synchronized fun createTariffOrder(options: PlanOptions, plan: PlanOption, enabled: Set<String>,
                                        confirmed: TariffQuote) {
        val expected = tariffChangeFields(options, plan, enabled, confirmed.nextMonth)
        val fresh = plans()
        if (fresh != options || contract?.id != session.account.trim()) throw OrderChanged()
        val current = fresh.plans.singleOrNull { it.current } ?: throw OrderChanged()
        val active = fresh.services.filter { it.active }.map { it.name }.toSet()
        val currentTotal = tariffTotal(fresh, current, active, prices(fresh, current)) ?: throw OrderChanged()
        val proposed = tariffTotal(fresh, plan, enabled, prices(fresh, plan)) ?: throw OrderChanged()
        val nextMonth = proposed < currentTotal && Calendar.getInstance().get(Calendar.DAY_OF_MONTH) > 1
        if (currentTotal.compareTo(confirmed.current) != 0 || proposed.compareTo(confirmed.proposed) != 0 ||
            nextMonth != confirmed.nextMonth) throw OrderChanged()
        // The official JS sends authkey, changed fields (using data-realtid) and xyz; no cid.
        val url = root.newBuilder().addPathSegments("api/tvmiddleware/api/serviceorder/create/")
            .addQueryParameter("authkey", session.token).addQueryParameter("xyz", Random.nextDouble().toString())
        expected.forEach { (key, value) -> url.addQueryParameter(key, value) }
        val raw = request(url.build(), ajax = true, mutation = true)
        val code = ProviderXml.parse(raw, "serviceorder")["error"]?.toIntOrNull()
            ?: throw IOException("Не удалось подтвердить результат заявки")
        if (code != 0) throw OrderRejected(code)
    }

}
