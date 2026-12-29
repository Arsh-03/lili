package com.jarvis.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import com.jarvis.core.storage.MediaFocusMode

/**
 * Pure-Kotlin helper computing how many initial PCM samples to trim after requesting
 * AudioFocus so the speaker's tail bleed (YouTube/Reels/music fading out) never pollutes
 * a Focus Mode voice command.
 */
object FocusTailTrimmer {
    const val DEFAULT_TAIL_TRIM_MS = 120

    fun tailTrimSamples(
        sampleRate: Int,
        mode: MediaFocusMode,
        trimMs: Int = DEFAULT_TAIL_TRIM_MS
    ): Int {
        if (mode == MediaFocusMode.OFF || sampleRate <= 0 || trimMs <= 0) return 0
        return ((sampleRate.toLong() * trimMs.toLong()) / 1000L).toInt().coerceAtLeast(0)
    }
}

/**
 * Acquires transient Android AudioFocus while Focus Mode records so background media
 * (YouTube, Reels, Shorts, music players) cleanly pauses or ducks, then resumes automatically
 * when Focus Mode ends.
 */
class FocusAudioManager(context: Context) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val lock = Any()
    private var activeRequest: AudioFocusRequest? = null
    private var focusHeld: Boolean = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener {
        // Transient owner — no action required on external focus updates.
    }

    fun isFocusHeld(): Boolean = synchronized(lock) { focusHeld }

    fun acquire(mode: MediaFocusMode): Boolean {
        if (mode == MediaFocusMode.OFF) {
            release()
            return false
        }
        val am = audioManager ?: return false
        synchronized(lock) {
            releaseLocked(am)
            val focusGain = when (mode) {
                MediaFocusMode.PAUSE -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                MediaFocusMode.DUCK -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                MediaFocusMode.OFF -> return false
            }
            return try {
                val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val req = AudioFocusRequest.Builder(focusGain)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(false)
                        .setWillPauseWhenDucked(mode == MediaFocusMode.PAUSE)
                        .setOnAudioFocusChangeListener(focusChangeListener)
                        .build()
                    activeRequest = req
                    am.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    am.requestAudioFocus(focusChangeListener, AudioManager.STREAM_MUSIC, focusGain)
                }
                val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                focusHeld = granted
                if (!granted) activeRequest = null
                granted
            } catch (_: Throwable) {
                activeRequest = null
                focusHeld = false
                false
            }
        }
    }

    fun release() {
        val am = audioManager ?: return
        synchronized(lock) {
            releaseLocked(am)
        }
    }

    private fun releaseLocked(am: AudioManager) {
        if (!focusHeld && activeRequest == null) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusChangeListener)
            }
        } catch (_: Throwable) {
            // Safe cleanup.
        } finally {
            activeRequest = null
            focusHeld = false
        }
    }
}
