package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class NotificationsTest {
    private fun list(body: String, count: Int = 1) =
        """<div class="categoryTitle"><div class="msg_counter" data-category="all">$count</div></div>
        <div class="notificationsContainer"><ul>$body</ul></div>"""
    private fun item(id: String, state: String) =
        """<li id="notification_$id" class="notification_data $state">
           <a href="javascript:alert(1)"><div class="notification_title">Платёж</div>
           <span class="notification_text">Сумма &amp; дата<script>bad()</script></span>
           <div class="change_date">21.12.2026</div><div class="notification_description payments">Оплата</div></a></li>"""

    @Test fun parsesItemsAndReadStatusWithoutScripts() {
        val page = parseNotifications(list(item("1", "delivered") + item("2", "read")))
        assertEquals(1, page.unreadCount)
        assertEquals(listOf(true, false), page.items.map { it.unread })
        assertEquals("Сумма & дата", page.items.first().text)
        assertEquals("Оплата", page.items.first().category)
    }
    @Test fun emptyListAndCount() {
        assertTrue(parseNotifications(list("", 0)).items.isEmpty())
        assertEquals(0, parseNotificationReadCount("0"))
    }
    @Test fun invalidShapesRejected() {
        assertThrows(ApiFailure::class.java) { parseNotifications("Login") }
        assertThrows(ApiFailure::class.java) { parseNotifications(list(item("x", "delivered"))) }
        assertThrows(ApiFailure::class.java) { parseNotifications(list(item("1", "read") + item("1", "delivered"))) }
        assertThrows(ApiFailure::class.java) { parseNotificationReadCount("ERROR") }
    }
}
