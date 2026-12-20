package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class XmlParserTest {
    @Test fun loginFields() {
        val xml = "<login><error>0</error><authkey>sample</authkey><firstname>Тест</firstname><contract_number>0123</contract_number></login>"
        val fields = parseXml(xml, "login")
        assertEquals("sample", fields["authkey"])
        assertEquals("0123", fields["contract_number"])
    }
    @Test fun notificationCounters() {
        val fields = parseXml("<counters><error>0</error><message_counter>2</message_counter></counters>", "counters")
        assertEquals("2", fields["message_counter"])
    }
    @Test(expected = ApiFailure::class) fun invalidRoot() { parseXml("<html/>", "login") }
    @Test(expected = ApiFailure::class) fun blockedDtd() {
        parseXml("<!DOCTYPE login [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><login><authkey>&x;</authkey></login>", "login")
    }
    @Test(expected = ApiFailure::class) fun duplicatedField() {
        parseXml("<login><authkey>a</authkey><authkey>b</authkey></login>", "login")
    }
    @Test fun differentRoot() {
        assertEquals("sample", parseXml("<response><error>0</error><authkey>sample</authkey></response>", "login")["authkey"])
    }
    @Test fun wrappedResponse() {
        assertEquals("3", parseXml("<response><counters><error>0</error><message_counter>3</message_counter></counters></response>", "counters")["message_counter"])
    }
    @Test fun attributes() {
        assertEquals("sample", parseXml("<response error='0' authkey='sample'/>", "login")["authkey"])
    }
    @Test(expected = ApiFailure::class) fun missingCode() {
        parseXml("<response><authkey>sample</authkey></response>", "login")
    }
    @Test(expected = ApiFailure::class) fun ambiguousEnvelope() {
        parseXml("<response error='0'><login><error>0</error></login></response>", "login")
    }
    @Test fun customerInfo() {
        val xml = """<rss><balance>-10.25</balance><monthly_payment>500</monthly_payment>
            <tariffs><item><name>Test</name><price>500</price><is_active>1</is_active></item>
            <item><name>Other</name><is_active>0</is_active></item></tariffs>
            <payments><item><datetime>2026-01-01</datetime><amount>500</amount></item></payments>
            <error>0</error></rss>"""
        assertEquals("-10.25", parseXml(xml, "customer")["balance"])
        assertEquals(2, ProviderXml.customerRows(xml, "tariffs").size)
        assertEquals("1", ProviderXml.customerRows(xml, "tariffs")[0]["is_active"])
        assertEquals("500", ProviderXml.customerRows(xml, "payments")[0]["amount"])
    }
    @Test(expected = java.io.IOException::class) fun duplicateCustomerRows() {
        ProviderXml.customerRows("<rss><tariffs/><tariffs/></rss>", "tariffs")
    }
    @Test fun iptvJoin() {
        val markup = """<ul><li id="channel_1" class="channels"><div class="channel_number">1</div>
            <div class="channel_name">Test &amp; TV</div></li>
            <li id="channel_2" class="channels"><div class="channel_name">Other</div></li></ul>"""
        val xml = """<rss><programs><item><program_id>1</program_id><p_name>Test show</p_name>
            <live_url>http://itv.g-service.ru/live/demo.m3u8</live_url></item></programs><error>0</error></rss>"""
        val rows = joinTvCatalog(markup, xml)
        assertEquals(2, rows.size)
        assertEquals("Test & TV", rows[0].name)
        assertEquals("Test show", rows[0].program)
        assertNotNull(rows[0].stream)
        assertNull(rows[1].stream)
        assertFalse(providerStreamAllowed("http://example.org/live/demo.m3u8"))
        assertFalse(providerStreamAllowed("http://itv.g-service.ru/live/demo.m3u8?secret=1"))
    }
    @Test fun subscriberDetails() {
        val cabinet = """<div class="data-mainset-expanded"><div class="address">Тестовый адрес</div>
            <a href="javascript:loadPage('info','title','123')">Контракт</a></div>"""
        val link = parseContractLink(cabinet, "123")
        assertEquals("123", link.id)
        assertEquals("Тестовый адрес", link.address)
        val info = """<div><div><strong>ФИО:</strong> Тестовый Абонент</div>
            <div><strong>Тип подключения:</strong> GPON</div>
            <div><strong>Доступ:</strong> <font><b>Открыт</b></font></div>
            <div><strong>IP-адрес:</strong> 192.0.2.1</div></div>
            <div class="custom-corners"><h3>GPON приставка</h3><div class="ui-body">
            <p>Тестовое состояние</p><a href="javascript:ignore()">Изменить</a></div></div>"""
        val result = parseSubscriber(info, link.address)
        assertEquals("Тестовый Абонент", result.fullName)
        assertEquals("GPON", result.connectionType)
        assertEquals("Открыт", result.access)
        assertEquals("192.0.2.1", result.ipAddress)
        assertEquals("Тестовое состояние", result.gpon)
    }
    @Test(expected = ApiFailure::class) fun subscriberDoesNotGuessContract() {
        parseContractLink("""<a href="javascript:loadPage('info','x','123')">1</a>
            <a href="javascript:loadPage('info','x','456')">2</a>""", "999")
    }
    @Test fun billingPlanOptions() {
        val html = """<div><select name="price"><option value="123:650" selected>Test | 650</option>
            <option value="124:870">Other | 870</option></select>
            <div class="service_item"><b>Rent</b><div><select class="service" name="erent" data-value="gpon100" disabled>
            <option value="off">off</option><option value="on" selected>on</option></select></div></div></div>"""
        val options = parsePlanOptions(html)
        assertEquals(2, options.plans.size)
        assertTrue(options.plans.first().current)
        assertEquals("650", options.plans[0].price.toPlainString())
        assertEquals("erent_gpon100", options.services.single().costKey)
        assertTrue(options.services.single().active)
        assertFalse(options.services.single().editable)
    }
    @Test fun readOnlyPriceQuote() {
        assertEquals("150.00", ProviderXml.serviceCosts("<rss><error>0</error><data><test>150.00</test></data></rss>")["test"])
    }
    @Test fun paymentFields() {
        val html = """<form id="payform_card"><input name="pay" type="number" required>
            <input name="email" type="email" required><input name="action" value="paybankcard">
            <input type="hidden" name="ls" value="123"><input type="hidden" name="payment_type" value="invoice">
            <input type="hidden" name="uid" value="sample"></form>"""
        assertTrue(parsePaymentForm(html).emailRequired)
        assertTrue(parsePaymentForm(html).amountRequired)
    }
    @Test fun emptyUidUsesObservedPlaceholder() {
        val html = """<form id="payform_card"><input name="pay" type="number" required>
            <input name="email" type="email" required><input name="action" value="paybankcard">
            <input type="hidden" name="ls" value="123"><input type="hidden" name="payment_type" value="invoice">
            <input type="HIDDEN" name="uid" value=""></form>"""
        assertEquals("0000000000000000", parsePaymentForm(html).uid)
    }
    @Test fun missingUidReportsItsName() {
        val html = """<form id="payform_card"><input name="pay" type="number" required>
            <input name="email" type="email" required><input name="action" value="paybankcard">
            <input type="hidden" name="ls" value="123"><input type="hidden" name="payment_type" value="invoice"></form>"""
        try { parsePaymentForm(html); fail("Missing field accepted") }
        catch (e: ApiFailure) { assertTrue(e.message!!.contains("uid")) }
    }
    @Test fun paymentLink() {
        val link = parsePaymentLink("""{"code":0,"type":"payment","url":"https://payeko.ru/new/pay_ru?orderId=sample"}""")
        assertEquals("payeko.ru", link.host)
        assertEquals("sample", link.queryParameter("orderId"))
    }
    @Test fun rejectsUnexpectedPaymentLinks() {
        listOf("http://payeko.ru/new/pay_ru?orderId=sample",
            "https://payeko.ru.example.org/new/pay_ru?orderId=sample",
            "https://user@payeko.ru/new/pay_ru?orderId=sample",
            "https://payeko.ru/new/pay_ru?orderId=sample&orderId=other",
            "https://payeko.ru/new/pay_ru?orderId=sample&authkey=secret",
            "https://payeko.ru/other?orderId=sample").forEach { url ->
            try {
                parsePaymentLink("""{"code":0,"type":"payment","url":"$url"}""")
                fail("Unexpected link accepted")
            } catch (_: ApiFailure) { }
        }
    }

}
