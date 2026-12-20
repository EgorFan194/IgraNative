package ru.igranative.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SupportChatTest {
    @Test fun equivalentContractFormatOnly() {
        assertTrue(supportSameContract("00123", "123"))
        assertTrue(supportSameContract("123", " 123 "))
        assertFalse(supportSameContract("124", "123"))
        assertFalse(supportSameContract("0", "000"))
        assertFalse(supportSameContract("abc", "abc"))
    }
    @Test fun emptyHistoryMatchesCapture() {
        val history = parseSupportHistory("""{"result":0}""")
        assertTrue(history.messages.isEmpty())
        assertFalse(history.hasMore)
    }
    @Test fun messageHistoryUsesTextNotHtml() {
        val history = parseSupportHistory("""{"result":0,"messages":[
          {"result":0,"msg_id":"test1","message":"Добрый день<br>Как помочь?","from":"operator","name":"Оператор","time":1700000000},
          {"result":0,"msg_id":"test2","message":"Спасибо","from":"user","status":"delivered"}
        ]}""")
        assertEquals(2, history.messages.size)
        assertFalse(history.messages[0].own)
        assertTrue(history.messages[0].text.contains("Как помочь?"))
        assertFalse(history.messages[0].text.contains("<br>"))
        assertTrue(history.messages[1].own)
        assertTrue(history.messages[1].delivered)
    }
    @Test fun escapeUserText() {
        assertEquals("&lt;test&gt; &amp;<br>строка", supportWireText("<test> &\nстрока"))
    }
    @Test fun attachmentAndScriptAreNotExecuted() {
        val text = supportPlainText("<script>bad()</script><img src='https://example.com/image'>")
        assertFalse(text.contains("bad()"))
        assertTrue(text.contains("[Изображение]"))
    }
    @Test fun invalidMessageIsNotDisplayed() {
        assertNull(parseSupportMessage(JSONObject("""{"result":0,"msg_id":"../bad","message":"text"}""")))
    }
    @Test(expected = IOException::class) fun serverErrorIsNotEmptyHistory() {
        parseSupportHistory("""{"result":1}""")
    }
    @Test fun reconnectPreservesCacheAndMergesNewMessages() {
        fun message(id: String, delivered: Boolean = false) =
            SupportMessage(id, id, true, null, null, delivered)
        val previous = listOf(message("old"), message("overlap", true), message("live"))
        val latest = listOf(message("overlap"), message("new"))
        val merged = mergeLatestSupportHistory(previous, latest, setOf("old", "overlap"))
        assertEquals(listOf("old", "overlap", "new", "live"), merged.map { it.id })
        assertTrue(merged[1].delivered)
    }
    @Test fun emptyResponseDoesNotEraseCachedMessages() {
        val cached = SupportMessage("old", "text", true, null, null)
        assertEquals(listOf(cached), mergeLatestSupportHistory(listOf(cached), emptyList(), setOf("old")))
    }
}
