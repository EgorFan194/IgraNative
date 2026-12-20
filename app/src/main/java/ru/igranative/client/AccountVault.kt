package ru.igranative.client

import org.json.JSONArray
import org.json.JSONObject

/** All records are written as one authenticated, encrypted snapshot by SecureSession. */
internal data class AccountVault(val sessions: List<Session> = emptyList(), val active: String? = null) {
    fun activeSession() = sessions.firstOrNull { it.account == active }
    fun login(session: Session, remember: Boolean): AccountVault {
        val remaining = sessions.filterNot { it.account == session.account }
        return if (remember) AccountVault(listOf(session) + remaining, session.account)
        else AccountVault(remaining, null)
    }
    fun select(account: String): AccountVault {
        require(sessions.any { it.account == account })
        return copy(active = account)
    }
    fun remove(account: String) = AccountVault(sessions.filterNot { it.account == account },
        active.takeUnless { it == account })

    fun encode(): String = JSONObject().put("version", 2)
        .put("active", active ?: JSONObject.NULL)
        .put("accounts", JSONArray().apply {
            sessions.forEach { session ->
                put(JSONObject().put("token", session.token).put("name", session.name).put("account", session.account))
            }
        }).toString()

    companion object {
        fun decode(raw: String): AccountVault {
            val obj = JSONObject(raw)
            fun session(row: JSONObject): Session = Session(row.getString("token"),
                row.optString("name"), row.getString("account")).also {
                require(it.token.isNotBlank() && it.account.isNotBlank())
            }
            // Existing installations stored exactly one session with these three fields.
            if (!obj.has("version")) {
                val legacy = session(obj)
                return AccountVault(listOf(legacy), legacy.account)
            }
            require(obj.getInt("version") == 2)
            val rows = obj.getJSONArray("accounts")
            val sessions = (0 until rows.length()).map { session(rows.getJSONObject(it)) }
            require(sessions.map { it.account }.distinct().size == sessions.size)
            val active = if (obj.isNull("active")) null else obj.getString("active")
            require(active == null || sessions.any { it.account == active })
            return AccountVault(sessions, active)
        }
    }
}

internal data class ProfileSummary(val account: String, val name: String)
