package com.jarvis.core.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.core.MainActivity
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.audio.VadChunker
import com.jarvis.core.audio.WakeWordDetector
import com.jarvis.core.native.NativeBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

data class VoiceServiceState(
    val isRunning: Boolean = false,
    val status: String = "STOPPED",
    val activeEngine: String = "WHISTLE",
    val lastRms: Double = 0.0,
    val lastTranscript: String = "",
    val lastNormalizedTranscript: String = "",
    val lastError: String? = null
)

/**
 * Continuous local 16 kHz mono PCM voice capture service.
 * Strictly offline: feeds VAD-chunked audio (<30s) to Whisper (if enabled & imported)
 * or falls back seamlessly to Whistle via JNI.
 */
class VoiceForegroundService : Service() {
    companion object {
        const val CHANNEL_ID = "jarvis_voice_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.jarvis.core.action.VOICE_START"
        const val ACTION_STOP = "com.jarvis.core.action.VOICE_STOP"

        const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_600 // 100 ms per frame at 16 kHz

        private val _state = MutableStateFlow(VoiceServiceState())
        val state: StateFlow<VoiceServiceState> = _state.asStateFlow()

        /** Wired by Phase 4 ConfidenceRouter to handle real transcribed text. */
        @Volatile
        var onTranscript: ((String) -> Unit)? = null

        /** Optional higher-accuracy STT backend (e.g. sherpa-onnx Whisper). Return null to use Whistle. */
        @Volatile
        var customTranscriber: ((ShortArray, Int) -> Pair<String, String>?)? = null

        /** Optional local Belgaum Hindi / code-mix normalizer (zero-RAM rewrite before routing). */
        @Volatile
        var dialectNormalizer: DialectNormalizer = DialectNormalizer()

        /** Optional future openWakeWord detector hook (null = direct VAD mode). */
        @Volatile
        var wakeWordDetector: WakeWordDetector? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null
    private val vadChunker = VadChunker(sampleRate = SAMPLE_RATE)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification("Listening locally (16 kHz)"))
        startCapture()
        return START_STICKY
    }

    override fun onDestroy() {
        stopCapture()
        scope.cancel()
        super.onDestroy()
    }

    private fun startCapture() {
        if (captureJob?.isActive == true) return

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPerm) {
            _state.value = VoiceServiceState(
                isRunning = false,
                status = "PERMISSION_DENIED",
                lastError = "RECORD_AUDIO permission not granted."
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            _state.value = VoiceServiceState(
                isRunning = false,
                status = "AUDIO_INIT_FAILED",
                lastError = "AudioRecord.getMinBufferSize returned $minBuffer"
            )
            stopSelf()
            return
        }

        val bufferBytes = maxOf(minBuffer, FRAME_SAMPLES * 2 * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        } catch (se: SecurityException) {
            _state.value = VoiceServiceState(
                isRunning = false,
                status = "PERMISSION_DENIED",
                lastError = se.message ?: "SecurityException opening microphone."
            )
            stopSelf()
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            _state.value = VoiceServiceState(
                isRunning = false,
                status = "AUDIO_INIT_FAILED",
                lastError = "AudioRecord failed to initialize."
            )
            stopSelf()
            return
        }

        _state.value = VoiceServiceState(isRunning = true, status = "LISTENING")
        vadChunker.reset()

        captureJob = scope.launch {
            val frame = ShortArray(FRAME_SAMPLES)
            var wakeArmed = (wakeWordDetector == null)
            try {
                recorder.startRecording()
                while (isActive) {
                    val readCount = recorder.read(frame, 0, frame.size)
                    if (readCount <= 0) continue

                    if (!wakeArmed) {
                        val hit = wakeWordDetector?.detect(frame.copyOf(readCount)) == true
                        if (hit) {
                            wakeArmed = true
                            _state.value = _state.value.copy(status = "WAKE_ARMED")
                        } else {
                            continue
                        }
                    }

                    val chunk = vadChunker.processFrame(frame, readCount)
                    _state.value = _state.value.copy(lastRms = vadChunker.lastRms)

                    if (chunk != null) {
                        handleSpeechChunk(chunk)
                        if (wakeWordDetector != null) {
                            wakeArmed = false
                        }
                    }
                }
            } finally {
                try {
                    recorder.stop()
                } catch (_: IllegalStateException) {
                    // Already stopped.
                }
                recorder.release()
                _state.value = _state.value.copy(isRunning = false, status = "STOPPED")
            }
        }
    }

    private fun handleSpeechChunk(pcmChunk: ShortArray) {
        val customResult = customTranscriber?.invoke(pcmChunk, SAMPLE_RATE)
        if (customResult != null) {
            val (engineLabel, customText) = customResult
            val trimmed = customText.trim()
            if (trimmed.isNotEmpty() && !isNoiseHallucination(trimmed)) {
                val normalized = dialectNormalizer.normalize(trimmed).normalized
                _state.value = _state.value.copy(
                    status = "LISTENING",
                    activeEngine = engineLabel,
                    lastTranscript = trimmed,
                    lastNormalizedTranscript = normalized,
                    lastError = null
                )
                onTranscript?.invoke(normalized)
            }
            return
        }

        if (!NativeBridge.isLibraryLoaded()) {
            _state.value = _state.value.copy(
                status = "ENGINE_NOT_LOADED",
                lastError = "libjarvis_jni.so is not loaded."
            )
            return
        }

        val raw = NativeBridge.transcribeAudio(pcmChunk, SAMPLE_RATE)
        val json = try {
            JSONObject(raw)
        } catch (_: Throwable) {
            _state.value = _state.value.copy(
                status = "TRANSCRIBE_PARSE_ERROR",
                lastError = raw
            )
            return
        }

        if (json.has("error_code")) {
            val code = json.optString("error_code", "UNKNOWN")
            val msg = json.optString("message", raw)
            _state.value = _state.value.copy(status = code, lastError = msg)
            return
        }

        val text = json.optString("text", "").trim()
        if (text.isNotEmpty() && !isNoiseHallucination(text)) {
            val normalized = dialectNormalizer.normalize(text).normalized
            _state.value = _state.value.copy(
                status = "LISTENING",
                activeEngine = "WHISTLE",
                lastTranscript = text,
                lastNormalizedTranscript = normalized,
                lastError = null
            )
            onTranscript?.invoke(normalized)
        }
    }

    private fun isNoiseHallucination(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (t.length <= 2) {
            return !(DialectNormalizer.isAffirmative(t) || DialectNormalizer.isNegative(t))
        }
        if ((t.startsWith("(") && t.endsWith(")")) || (t.startsWith("[") && t.endsWith("]"))) {
            return true
        }
        val lower = t.lowercase().trimEnd('.', '!', '?')
        return lower in setOf("you", "thank you", "thanks", "hmm", "uh", "um", "bye", "wow", "oh", "is")
    }

    private fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
        vadChunker.reset()
        _state.value = _state.value.copy(isRunning = false, status = "STOPPED")
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Lili Local Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent status notification while Lili listens locally."
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VoiceForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Lili (Air-Gapped)")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }
}
