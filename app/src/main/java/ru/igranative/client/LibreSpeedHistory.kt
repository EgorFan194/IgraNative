package ru.igranative.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class LibreHistoryEntry(val time: Long, val server: String, val down: Double?, val up: Double?, val latency: Double?, val jitter: Double?)
internal class LibreSpeedHistory(context: Context) {
    private val store = context.getSharedPreferences("libre_speed_history", Context.MODE_PRIVATE)
    fun read(): List<LibreHistoryEntry> = runCatching {
        val array = JSONArray(store.getString("results", "[]") ?: "[]")
        (0 until minOf(array.length(), 30)).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val server = item.optString("server")
            // Keep historical measurements without making obsolete servers selectable.
            if (server !in setOf(LibreTarget.PROVIDER.name, "HOSTKEY", "SELECTEL")) return@mapNotNull null
            fun number(key: String) = item.optDouble(key, Double.NaN).takeIf { it.isFinite() && it >= 0 }
            LibreHistoryEntry(item.optLong("time"), server, number("down"), number("up"), number("latency"), number("jitter"))
        }
    }.getOrDefault(emptyList())
    fun add(value: LibreMeasurement) {
        val server = value.server ?: return
        if (value.down == null && value.up == null && value.latency == null) return
        val entries = (listOf(LibreHistoryEntry(System.currentTimeMillis(), server.name, value.down, value.up,
            value.latency?.ping, value.latency?.jitter)) + read()).take(30)
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().put("time", entry.time).put("server", entry.server)
                .put("down", entry.down ?: JSONObject.NULL).put("up", entry.up ?: JSONObject.NULL)
                .put("latency", entry.latency ?: JSONObject.NULL).put("jitter", entry.jitter ?: JSONObject.NULL))
        }
        store.edit().putString("results", array.toString()).apply()
    }
    fun clear() { store.edit().remove("results").apply() }
}
