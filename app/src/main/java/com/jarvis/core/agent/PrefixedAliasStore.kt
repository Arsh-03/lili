package com.jarvis.core.agent

import android.content.SharedPreferences

/**
 * Minimal key-value abstraction so [AliasStore] persistence logic is 100% JVM unit-testable
 * without Android Robolectric or mocking frameworks.
 */
interface AliasKeyValueBackend {
    fun getAllEntries(): Map<String, String>
    fun putString(key: String, value: String)
    fun removeKey(key: String)
}

/**
 * Android [AliasKeyValueBackend] backed by encrypted `EncryptedSharedPreferences`
 * (or the local private fallback store created in `JarvisApp`).
 */
class SharedPrefsKeyValueBackend(
    private val prefs: SharedPreferences
) : AliasKeyValueBackend {
    override fun getAllEntries(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        prefs.all.forEach { (k, v) ->
            if (v is String) out[k] = v
        }
        return out
    }

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun removeKey(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * Persistent [AliasStore] storing user-learned dialect aliases under a dedicated prefix
 * so unrelated app preferences remain untouched.
 */
class PrefixedAliasStore(
    private val backend: AliasKeyValueBackend,
    private val prefix: String = KEY_PREFIX
) : AliasStore {
    override fun loadAll(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        backend.getAllEntries().forEach { (rawKey, value) ->
            if (rawKey.startsWith(prefix)) {
                val phrase = rawKey.removePrefix(prefix)
                if (phrase.isNotEmpty() && value.isNotBlank()) {
                    out[phrase] = value
                }
            }
        }
        return out
    }

    override fun save(spokenPhrase: String, canonicalCommand: String) {
        backend.putString(prefix + spokenPhrase, canonicalCommand)
    }

    override fun remove(spokenPhrase: String) {
        backend.removeKey(prefix + spokenPhrase)
    }

    companion object {
        const val KEY_PREFIX = "dialect_alias::"
    }
}
