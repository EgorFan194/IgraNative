package ru.igranative.client

import org.jsoup.Jsoup

internal val notificationIdPattern = Regex("[0-9]{1,20}")
internal data class ProviderNotification(
    val id: String,
    val title: String,
    val text: String,
    val date: String,
    val category: String,
    val unread: Boolean
)
internal data class NotificationPage(val items: List<ProviderNotification>, val unreadCount: Int)

internal fun parseNotificationReadCount(raw: String): Int =
    raw.trim().toIntOrNull()?.takeIf { it >= 0 }
        ?: throw ApiFailure("Сервер не подтвердил отметку о прочтении")

/** Parse informational HTML as plain text; never execute links or scripts. */
internal fun parseNotifications(html: String): NotificationPage {
    val page = Jsoup.parseBodyFragment(html)
    val containers = page.select(".notificationsContainer")
    val counts = page.select(".categoryTitle .msg_counter[data-category=all]")
    if (containers.size != 1 || counts.size != 1)
        throw ApiFailure("Не удалось получить список уведомлений")
    val count = parseNotificationReadCount(counts.single().text())
    val rows = containers.single().select("li.notification_data")
    if (rows.size > 500) throw ApiFailure("Слишком большой список уведомлений")
    val items = rows.map { row ->
        val id = row.id().removePrefix("notification_")
        if (!row.id().startsWith("notification_") || !id.matches(notificationIdPattern) ||
            row.hasClass("delivered") == row.hasClass("read"))
            throw ApiFailure("Неизвестный формат уведомления")
        fun content(selector: String, limit: Int): String {
            val value = row.select(selector)
            if (value.size != 1) throw ApiFailure("Неполное уведомление")
            return supportPlainText(value.single().html()).take(limit)
        }
        ProviderNotification(id,
            content(".notification_title", 300),
            content(".notification_text", 12000),
            content(".change_date", 100),
            content(".notification_description", 100),
            row.hasClass("delivered"))
    }
    if (items.map { it.id }.distinct().size != items.size)
        throw ApiFailure("Повторяющиеся уведомления")
    if (items.isEmpty() && count > 0) throw ApiFailure("Сервер не предоставил новые уведомления")
    return NotificationPage(items, count)
}
