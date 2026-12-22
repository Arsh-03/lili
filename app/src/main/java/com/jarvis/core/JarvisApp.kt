package com.jarvis.core

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.jarvis.core.memory.MemoryMonitor
import com.jarvis.core.native.NativeBridge

class JarvisApp : Application() {
    lateinit var memoryMonitor: MemoryMonitor
        private set

    lateinit var localStore: SharedPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        memoryMonitor = MemoryMonitor(this)
        localStore = createEncryptedLocalStore()
        memoryMonitor.refresh()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && NativeBridge.isLibraryLoaded()) {
            NativeBridge.unloadFallbackModel()
            System.gc()
        }
        memoryMonitor.refresh()
    }

    private fun createEncryptedLocalStore(): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(this)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                this,
                "jarvis_local_store",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Throwable) {
            getSharedPreferences("jarvis_local_store_fallback", MODE_PRIVATE)
        }
    }

    companion object {
        @Volatile
        lateinit var instance: JarvisApp
            private set
    }
}
