package com.jarvis.core.memory

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import com.jarvis.core.native.NativeBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MemorySnapshot(
    val totalSystemMb: Long = 0L,
    val availableSystemMb: Long = 0L,
    val nativeRssMb: Double = 0.0,
    val nativeHeapMb: Double = 0.0,
    val javaHeapUsedMb: Double = 0.0,
    val isLowMemory: Boolean = false
) {
    /**
     * Conservative check before lazy-loading a ~1.2–2.2 GB int4 fallback LLM
     * on an 8 GB physical RAM device (keeps OS + foreground service safe from lmkd).
     */
    fun canLoadFallbackModel(minHeadroomMb: Long = 2200L): Boolean {
        if (isLowMemory) return false
        return availableSystemMb >= minHeadroomMb
    }
}

class MemoryMonitor(context: Context) {
    companion object {
        const val RESIDENT_TARGET_MB = 200.0
        const val SAFE_AI_CEILING_MB = 3500.0
    }

    private val activityManager =
        context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    private val _snapshot = MutableStateFlow(MemorySnapshot())
    val snapshot: StateFlow<MemorySnapshot> = _snapshot.asStateFlow()

    fun refresh(): MemorySnapshot {
        val info = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(info)

        val runtime = Runtime.getRuntime()
        val javaUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
        val nativeHeapMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)
        val nativeRssMb = if (NativeBridge.isLibraryLoaded()) {
            NativeBridge.getNativeMemoryMb()
        } else {
            -1.0
        }

        val current = MemorySnapshot(
            totalSystemMb = info.totalMem / (1024L * 1024L),
            availableSystemMb = info.availMem / (1024L * 1024L),
            nativeRssMb = nativeRssMb,
            nativeHeapMb = nativeHeapMb,
            javaHeapUsedMb = javaUsedMb,
            isLowMemory = info.lowMemory
        )
        _snapshot.value = current
        return current
    }
}
