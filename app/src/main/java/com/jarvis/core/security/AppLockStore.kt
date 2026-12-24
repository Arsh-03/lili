package com.jarvis.core.security

import com.jarvis.core.agent.AliasKeyValueBackend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom

data class AppLockState(
    val enabled: Boolean = false,
    val hasPin: Boolean = false,
    val lockOnBackground: Boolean = true,
    val allowDeviceCredential: Boolean = true,
    val isLocked: Boolean = false,
    val failedAttempts: Int = 0,
    val lockoutUntilMs: Long = 0L
)

/**
 * Pure-Kotlin encrypted App Lock manager (4–6 digit PIN stored as salted SHA-256 hash).
 * Zero plaintext PIN storage, zero extra Android permissions, constant-time hash comparison.
 */
class AppLockStore(
    private val backend: AliasKeyValueBackend,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val random = SecureRandom()
    private val _state = MutableStateFlow(loadInitial())
    val state: StateFlow<AppLockState> = _state.asStateFlow()

    fun current(): AppLockState = _state.value

    fun isPinFormatValid(pin: String): Boolean = pin.length in 4..6 && pin.all { it in '0'..'9' }

    fun setPin(pin: String, autoEnable: Boolean = true): Boolean {
        if (!isPinFormatValid(pin)) return false
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val saltHex = salt.toHex()
        val hashHex = sha256Hex(salt, pin)
        backend.putString(KEY_PIN_SALT, saltHex)
        backend.putString(KEY_PIN_HASH, hashHex)
        if (autoEnable) {
            backend.putString(KEY_ENABLED, "true")
        }
        val next = _state.value.copy(
            enabled = if (autoEnable) true else _state.value.enabled,
            hasPin = true,
            isLocked = false,
            failedAttempts = 0,
            lockoutUntilMs = 0L
        )
        _state.value = next
        return true
    }

    fun verifyPinAndUnlock(pin: String): Boolean {
        val st = _state.value
        val now = nowMs()
        if (st.lockoutUntilMs > now) return false
        if (!st.hasPin) return false

        val ok = checkStoredPin(pin)
        if (ok) {
            _state.value = st.copy(isLocked = false, failedAttempts = 0, lockoutUntilMs = 0L)
            return true
        }
        val attempts = st.failedAttempts + 1
        val lockout = if (attempts >= MAX_ATTEMPTS) now + LOCKOUT_MS else 0L
        _state.value = st.copy(
            failedAttempts = if (lockout > 0L) 0 else attempts,
            lockoutUntilMs = lockout
        )
        return false
    }

    fun remainingLockoutSeconds(): Int {
        val diff = _state.value.lockoutUntilMs - nowMs()
        return if (diff > 0L) ((diff + 999L) / 1000L).toInt() else 0
    }

    fun unlockWithDeviceCredential() {
        _state.value = _state.value.copy(isLocked = false, failedAttempts = 0, lockoutUntilMs = 0L)
    }

    fun lockNow() {
        val st = _state.value
        if (st.enabled && (st.hasPin || st.allowDeviceCredential)) {
            _state.value = st.copy(isLocked = true)
        }
    }

    fun onAppBackgrounded() {
        val st = _state.value
        if (st.enabled && st.lockOnBackground && (st.hasPin || st.allowDeviceCredential)) {
            _state.value = st.copy(isLocked = true)
        }
    }

    fun setLockEnabled(enabled: Boolean): Boolean {
        val st = _state.value
        if (enabled && !st.hasPin && !st.allowDeviceCredential) return false
        backend.putString(KEY_ENABLED, if (enabled) "true" else "false")
        _state.value = st.copy(enabled = enabled, isLocked = if (!enabled) false else st.isLocked)
        return true
    }

    fun setLockOnBackground(enabled: Boolean) {
        backend.putString(KEY_LOCK_BG, if (enabled) "true" else "false")
        _state.value = _state.value.copy(lockOnBackground = enabled)
    }

    fun setAllowDeviceCredential(enabled: Boolean) {
        backend.putString(KEY_ALLOW_CRED, if (enabled) "true" else "false")
        _state.value = _state.value.copy(allowDeviceCredential = enabled)
    }

    fun clearLockAndPin() {
        backend.removeKey(KEY_PIN_SALT)
        backend.removeKey(KEY_PIN_HASH)
        backend.putString(KEY_ENABLED, "false")
        _state.value = _state.value.copy(
            enabled = false,
            hasPin = false,
            isLocked = false,
            failedAttempts = 0,
            lockoutUntilMs = 0L
        )
    }

    private fun checkStoredPin(pin: String): Boolean {
        val map = backend.getAllEntries()
        val saltHex = map[KEY_PIN_SALT] ?: return false
        val storedHex = map[KEY_PIN_HASH] ?: return false
        val salt = hexToBytes(saltHex) ?: return false
        val expected = hexToBytes(storedHex) ?: return false
        val actual = MessageDigest.getInstance("SHA-256").apply {
            update(salt)
            update(pin.toByteArray(Charsets.UTF_8))
        }.digest()
        return MessageDigest.isEqual(actual, expected)
    }

    private fun loadInitial(): AppLockState {
        val map = backend.getAllEntries()
        val hasPin = !map[KEY_PIN_SALT].isNullOrBlank() && !map[KEY_PIN_HASH].isNullOrBlank()
        val enabled = map[KEY_ENABLED] == "true" && (hasPin || map[KEY_ALLOW_CRED] != "false")
        val lockBg = map[KEY_LOCK_BG] != "false"
        val allowCred = map[KEY_ALLOW_CRED] != "false"
        return AppLockState(
            enabled = enabled,
            hasPin = hasPin,
            lockOnBackground = lockBg,
            allowDeviceCredential = allowCred,
            isLocked = enabled
        )
    }

    private fun sha256Hex(salt: ByteArray, pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(salt)
            update(pin.toByteArray(Charsets.UTF_8))
        }.digest()
        return digest.toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return try {
            ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        const val LOCKOUT_MS = 30_000L
        private const val KEY_ENABLED = "applock::enabled"
        private const val KEY_PIN_SALT = "applock::pin_salt"
        private const val KEY_PIN_HASH = "applock::pin_hash"
        private const val KEY_LOCK_BG = "applock::lock_on_bg"
        private const val KEY_ALLOW_CRED = "applock::allow_device_cred"
    }
}
