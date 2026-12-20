package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class TariffOrderTest {
    private val current = PlanOption("101", "Current", BigDecimal("800"), true)
    private val next = PlanOption("102", "Next", BigDecimal("650"), false)
    private val basic = ServiceOption("ip_tv", "ip_tv", "Basic", true, true, "100mb_usl")
    private val plus = ServiceOption("ip_tv_plus", "ip_tv_plus", "Plus", true, true, "iptvplus")
    private val sms = ServiceOption("sms_notif", "sms_notif", "SMS", false, true, "smssend")
    private val rent = ServiceOption("erent", "erent_gpon100", "Rent", true, false)
    private val options = PlanOptions(listOf(current, next), listOf(basic, plus, sms, rent))

    @Test fun onlyChangedFieldsAndServerNames() {
        assertEquals(mapOf("price" to "102", "100mb_usl" to "off", "iptvplus" to "off",
            "smssend" to "on", "enable_time" to "next-month"),
            tariffChangeFields(options, next, setOf("sms_notif", "erent"), true))
    }
    @Test fun serviceOnlyOrder() {
        assertEquals(mapOf("smssend" to "on"), tariffChangeFields(options, current,
            setOf("ip_tv", "ip_tv_plus", "sms_notif", "erent"), false))
    }
    @Test(expected = IllegalArgumentException::class) fun lockedServiceCannotBeChanged() {
        tariffChangeFields(options, next, setOf("ip_tv", "ip_tv_plus"), false)
    }
    @Test(expected = IllegalArgumentException::class) fun unchangedCannotSubmit() {
        tariffChangeFields(options, current, setOf("ip_tv", "ip_tv_plus", "erent"), false)
    }
    @Test(expected = IllegalArgumentException::class) fun pendingCannotSubmit() {
        tariffChangeFields(options.copy(pending = true), next, setOf("erent"), false)
    }
    @Test fun costNeedsEveryEnabledService() {
        assertNull(tariffTotal(options, current, setOf("erent"), emptyMap()))
        assertEquals(BigDecimal("850"), tariffTotal(options, current, setOf("erent"),
            mapOf("erent_gpon100" to BigDecimal("50"))))
    }
    @Test fun realFieldIsReadFromForm() {
        val html = """<select name="price"><option value="101:800" selected>Current</option></select>
            <div class="service_item"><b>TV</b><select class="service" name="ip_tv" data-value="" data-realtid="100mb_usl">
            <option value="off">off</option><option value="on" selected>on</option></select></div>"""
        val plan = parsePlanOptions(html)
        assertEquals("100mb_usl", plan.services.single().orderKey)
    }
    @Test fun pendingPage() {
        assertTrue(parsePlanOptions("""<div class="orders" id="serviceorder_1">Pending</div>""").pending)
    }
    @Test fun pendingOrderDetails() {
        val page = parsePlanOptions("""<ul>
            <li class="change_service orders" id="serviceorder_1"><a href="javascript:revokeOrder('1')">
                <span class="order_time">2026-12-20 12:00:00</span>
                <div class="order_description"><div class="order_name">Изменение тарифа</div>
                    <span class="order_advanced">Новый тариф</span>
                    <div class="change_date">Дата исполнения: 2026-12-21</div></div></a></li>
            <li class="enable_service orders" id="serviceorder_2"><div class="order_name">Подключение услуг</div>
                <span class="order_advanced">Пакет ТВ</span></li></ul>""")
        assertTrue(page.pending)
        assertTrue(page.plans.isEmpty())
        assertEquals(2, page.orders.size)
        assertEquals(PendingOrder("Изменение тарифа", "Новый тариф", "2026-12-20 12:00:00",
            "Дата исполнения: 2026-12-21"), page.orders.first())
        assertEquals("Пакет ТВ", page.orders[1].description)
    }
    @Test fun responseSchema() {
        assertEquals("0", ProviderXml.parse("<rss><error>0</error></rss>", "serviceorder")["error"])
    }
}
