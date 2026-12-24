package com.jarvis.core.security

import com.jarvis.core.agent.AliasKeyValueBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class LockFakeBackend : AliasKeyValueBackend {
    private val map = LinkedHashMap<String, String>()
    override fun getAllEntries(): Map<String, String> = map.toMap()
    override fun putString(key: String, value: String) { map[key] = value }
    override fun removeKey(key: String) { map.remove(key) }
}

class AppLockStoreTest {
    @Test
    fun pinIsStoredHashedAndUnlocksCorrectly() {
        val backend = LockFakeBackend()
        val store = AppLockStore(backend)
        assertFalse(store.current().enabled)
        assertFalse(store.setPin("12"))
        assertFalse(store.setPin("12ab"))

        assertTrue(store.setPin("2580"))
        assertTrue(store.current().enabled)
        assertTrue(store.current().hasPin)
        // Verify PIN is never stored in plaintext.
        assertFalse(backend.getAllEntries().values.any { it.contains("2580") })

        store.onAppBackgrounded()
        assertTrue(store.current().isLocked)
        assertFalse(store.verifyPinAndUnlock("0000"))
        assertTrue(store.current().isLocked)
        assertTrue(store.verifyPinAndUnlock("2580"))
        assertFalse(store.current().isLocked)
    }

    @Test
    fun enforcesLockoutAfterFiveFailedAttempts() {
        var clock = 1_000L
        val backend = LockFakeBackend()
        val store = AppLockStore(backend, nowMs = { clock })
        store.setPin("4321")
        store.lockNow()

        repeat(AppLockStore.MAX_ATTEMPTS) {
            assertFalse(store.verifyPinAndUnlock("9999"))
        }
        assertTrue(store.remainingLockoutSeconds() > 0)
        // Even correct PIN is blocked during cooldown.
        assertFalse(store.verifyPinAndUnlock("4321"))

        clock += AppLockStore.LOCKOUT_MS + 100L
        assertEquals(0, store.remainingLockoutSeconds())
        assertTrue(store.verifyPinAndUnlock("4321"))
        assertFalse(store.current().isLocked)
    }

    @Test
    fun respectsBackgroundToggleAndClearRemovesPin() {
        val backend = LockFakeBackend()
        val store = AppLockStore(backend)
        store.setPin("1357")
        store.setLockOnBackground(false)
        store.onAppBackgrounded()
        assertFalse(store.current().isLocked)

        store.clearLockAndPin()
        assertFalse(store.current().enabled)
        assertFalse(store.current().hasPin)
    }
}
