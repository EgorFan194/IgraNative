package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class AccountVaultTest {
    private val first = Session("sample-token-a", "Test A", "101")
    private val second = Session("sample-token-b", "Test B", "202")

    @Test fun migratedSingleSession() {
        val legacy = """{"token":"sample-token-a","name":"Test A","account":"101"}"""
        val vault = AccountVault.decode(legacy)
        assertEquals(first, vault.activeSession())
        assertEquals(listOf(first), vault.sessions)
        assertEquals(vault, AccountVault.decode(vault.encode()))
    }
    @Test fun switchAndRestore() {
        val vault = AccountVault().login(first, true).login(second, true)
        val selected = vault.select(first.account)
        assertEquals(first, selected.activeSession())
        assertEquals(setOf(first, second), selected.sessions.toSet())
        assertEquals(selected, AccountVault.decode(selected.encode()))
    }
    @Test fun removeOnlySelectedAccount() {
        val vault = AccountVault().login(first, true).login(second, true)
        val remaining = vault.remove(second.account)
        assertNull(remaining.activeSession())
        assertEquals(listOf(first), remaining.sessions)
        assertEquals(first, remaining.select(first.account).activeSession())
        assertEquals(remaining, AccountVault.decode(remaining.encode()))
    }
    @Test fun replaceWithoutDuplicate() {
        val updated = first.copy(token = "new-sample-token")
        val vault = AccountVault().login(first, true).login(second, true).login(updated, true)
        assertEquals(2, vault.sessions.size)
        assertEquals(updated, vault.activeSession())
    }
    @Test fun unsavedLoginDoesNotSaveTokenOrEraseOtherAccount() {
        val result = AccountVault().login(first, true).login(second, true).login(second, false)
        assertNull(result.active)
        assertEquals(listOf(first), result.sessions)
        assertFalse(result.encode().contains(second.token))
    }
    @Test fun emptyVaultRoundTrip() {
        assertEquals(AccountVault(), AccountVault.decode(AccountVault().encode()))
    }
    @Test(expected = IllegalArgumentException::class) fun unknownAccountRejected() {
        AccountVault().select("999")
    }
}
