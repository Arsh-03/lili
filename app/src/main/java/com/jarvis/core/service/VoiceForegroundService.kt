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
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.core.MainActivity
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.WakeGateResult
import com.jarvis.core.agent.WakePhraseGate
import com.jarvis.core.audio.SileroVadEngine
import com.jarvis.core.audio.SpeakerVerifierEngine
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
    val vadMode: String = "RMS",
    val dspStatus: String = "clean",
    val dspBoostEnabled: Boolean = false,
    val focusRecording: Boolean = false,
    val wakeRequired: Boolean = true,
    val speakerStatus: String = "IDLE",
    val speakerLockEnabled: Boolean = false,
    val speakerEnrollRemaining: Int = 0,
    val ttsSpeaking: Boolean = false,
    val pocketLazyMode: Boolean = false,
    val mediaFocusMode: String = "PAUSE",
    val denoiserStatus: String = "OFF",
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
        const val ACTION_RESTART_DSP = "com.jarvis.core.action.VOICE_RESTART_DSP"

        const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_600 // 100 ms per frame at 16 kHz
        private const val FOCUS_MAX_SAMPLES = SAMPLE_RATE * 15 // 15s hold-to-talk cap
        private const val FOCUS_MIN_SAMPLES = SAMPLE_RATE / 6  // ~166 ms minimum clip

        private val _state = MutableStateFlow(VoiceServiceState())
        val state: StateFlow<VoiceServiceState> = _state.asStateFlow()

        /** Lightweight high-rate RMS flow (~8–10 Hz) consumed ONLY by the Home waveform visualizer. */
        private val _liveRms = MutableStateFlow(0.0)
        val liveRms: StateFlow<Double> = _liveRms.asStateFlow()

        /** Wired by Phase 4 ConfidenceRouter to handle real transcribed text. */
        @Volatile
        var onTranscript: ((String) -> Unit)? = null

        /** Wired by Feature 26 Pocket/Lazy Mode to inspect ambient speech for OWNER commitments. */
        @Volatile
        var onAmbientUtterance: ((String, com.jarvis.core.audio.SpeakerLabel) -> Unit)? = null

        /** Passive Pocket/Lazy Mode: ignores noise/commands unless wake-called, scans OWNER speech for commitments. */
        @Volatile
        var pocketLazyMode: Boolean = false
            private set

        fun setPocketLazyMode(enabled: Boolean) {
            pocketLazyMode = enabled
            _state.value = _state.value.copy(pocketLazyMode = enabled)
        }

        /** Optional higher-accuracy STT backend (e.g. sherpa-onnx Whisper). Return null to use Whistle. */
        @Volatile
        var customTranscriber: ((ShortArray, Int) -> Pair<String, String>?)? = null

        /** Optional local Belgaum Hindi / code-mix normalizer (zero-RAM rewrite before routing). */
        @Volatile
        var dialectNormalizer: DialectNormalizer = DialectNormalizer()

        /** Require saying "Lili" / "Hey Lili" before executing voice commands (stops false triggers). */
        @Volatile
        var requireWakePhrase: Boolean = true

        /** Ignore mic frames while Kokoro TTS is playing so Lili never hears herself. */
        @Volatile
        var ttsSpeaking: Boolean = false
            private set

        fun setTtsSpeaking(speaking: Boolean) {
            ttsSpeaking = speaking
            _state.value = _state.value.copy(ttsSpeaking = speaking)
        }

        /**
         * Off (Clean, default) uses VOICE_RECOGNITION without stacking Android NS/AGC/AEC,
         * preventing double-DSP slurring on fast conversational speech.
         * On (Boost) attaches NS+AGC+AEC for noisy outdoor environments.
         */
        @Volatile
        var dspBoostEnabled: Boolean = false

        fun setDspBoost(enabled: Boolean) {
            dspBoostEnabled = enabled
            _state.value = _state.value.copy(
                dspBoostEnabled = enabled,
                dspStatus = if (enabled) "boost" else "clean"
            )
        }

        // Single-mic Focus Mode buffer (shared with FloatingBubbleService, no dual AudioRecord).
        private val focusLock = Any()
        private var focusBuffer = ShortArray(FOCUS_MAX_SAMPLES)
        private var focusLength = 0
        private var focusTrimRemaining = 0

        @Volatile
        private var focusActive: Boolean = false

        @Volatile
        private var pendingFocusDispatch: Boolean = false

        /** Optional AudioFocus manager to pause/duck media apps during Focus Mode recording. */
        @Volatile
        var focusAudioManager: com.jarvis.core.audio.FocusAudioManager? = null

        @Volatile
        var mediaFocusMode: com.jarvis.core.storage.MediaFocusMode =
            com.jarvis.core.storage.MediaFocusMode.PAUSE
            private set

        fun setMediaFocusMode(mode: com.jarvis.core.storage.MediaFocusMode) {
            mediaFocusMode = mode
            _state.value = _state.value.copy(mediaFocusMode = mode.name)
        }

        /** Optional offline GTCRN neural speech denoiser applied before Whisper/Whistle. */
        @Volatile
        var gtcrnDenoiser: com.jarvis.core.audio.GtcrnDenoiserEngine? = null

        @Volatile
        var denoiserEnabled: Boolean = true
            private set

        fun setDenoiserEnabled(enabled: Boolean) {
            denoiserEnabled = enabled
            refreshDenoiserStatus()
        }

        fun refreshDenoiserStatus() {
            val engine = gtcrnDenoiser
            val status = when {
                !denoiserEnabled -> "OFF"
                engine == null || !engine.isModelPresent() -> "NO_MODEL"
                engine.isReady() -> "READY"
                else -> "STANDBY"
            }
            _state.value = _state.value.copy(denoiserStatus = status)
        }

        fun beginFocusCapture() {
            val mode = mediaFocusMode
            // Request transient AudioFocus BEFORE opening the focus clip so media apps pause/duck.
            focusAudioManager?.acquire(mode)
            val trim = com.jarvis.core.audio.FocusTailTrimmer.tailTrimSamples(SAMPLE_RATE, mode)
            synchronized(focusLock) {
                focusLength = 0
                focusTrimRemaining = trim
                pendingFocusDispatch = false
                focusActive = true
            }
            _state.value = _state.value.copy(
                focusRecording = true,
                status = "FOCUS_RECORDING",
                mediaFocusMode = mode.name
            )
        }

        fun endFocusCaptureAndDispatch() {
            synchronized(focusLock) {
                if (!focusActive) {
                    focusAudioManager?.release()
                    return
                }
                focusActive = false
                focusTrimRemaining = 0
                pendingFocusDispatch = true
            }
            // Abandon AudioFocus immediately so background music/YouTube resumes cleanly.
            focusAudioManager?.release()
            _state.value = _state.value.copy(focusRecording = false, status = "LISTENING")
        }

        /** Bypass wake word while answering a pending yes/no confirmation prompt. */
        @Volatile
        var isConfirmationPending: (() -> Boolean)? = null

        fun setWakeRequired(required: Boolean) {
            requireWakePhrase = required
            _state.value = _state.value.copy(wakeRequired = required)
        }

        /** Optional neural Silero VAD (falls back to RMS VadChunker if absent/unloaded). */
        @Volatile
        var sileroVadEngine: SileroVadEngine? = null

        /** Optional offline speaker verification ("only my voice executes commands"). */
        @Volatile
        var speakerVerifier: SpeakerVerifierEngine? = null

        fun refreshSpeakerStatus() {
            val verifier = speakerVerifier ?: return
            _state.value = _state.value.copy(
                speakerStatus = verifier.lastStatus,
                speakerLockEnabled = verifier.isLockActive(),
                speakerEnrollRemaining = verifier.enrollRemaining
            )
        }

        /** Optional future openWakeWord detector hook (null = direct VAD mode). */
        @Volatile
        var wakeWordDetector: WakeWordDetector? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null
    private val vadChunker = VadChunker(sampleRate = SAMPLE_RATE, maxClipMs = 8_000)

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
        if (intent?.action == ACTION_RESTART_DSP) {
            stopCapture()
            startForeground(NOTIFICATION_ID, buildNotification("Listening locally (16 kHz)"))
            startCapture()
            return START_STICKY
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

        // Only attach stacked NS+AGC+AEC when user explicitly enables DSP Boost (noisy outdoors).
        // Default Clean mode leaves VOICE_RECOGNITION unprocessed to preserve fast consonants.
        val activeEffects = mutableListOf<String>()
        val boost = dspBoostEnabled
        val sessionId = recorder.audioSessionId
        val ns = if (boost) {
            try {
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(sessionId)?.apply {
                        enabled = true
                        if (enabled) activeEffects.add("NS")
                    }
                } else null
            } catch (_: Throwable) {
                null
            }
        } else null
        val agc = if (boost) {
            try {
                if (AutomaticGainControl.isAvailable()) {
                    AutomaticGainControl.create(sessionId)?.apply {
                        enabled = true
                        if (enabled) activeEffects.add("AGC")
                    }
                } else null
            } catch (_: Throwable) {
                null
            }
        } else null
        val aec = if (boost) {
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(sessionId)?.apply {
                        enabled = true
                        if (enabled) activeEffects.add("AEC")
                    }
                } else null
            } catch (_: Throwable) {
                null
            }
        } else null
        val dspLabel = when {
            !boost -> "clean"
            activeEffects.isEmpty() -> "boost(none)"
            else -> activeEffects.joinToString("+")
        }

        val useSileroInitially = sileroVadEngine?.ensureLoaded() == true
        _state.value = VoiceServiceState(
            isRunning = true,
            status = if (focusActive) "FOCUS_RECORDING" else "LISTENING",
            vadMode = if (useSileroInitially) "SILERO" else "RMS",
            dspStatus = dspLabel,
            dspBoostEnabled = boost,
            focusRecording = focusActive,
            wakeRequired = requireWakePhrase
        )
        vadChunker.reset()
        sileroVadEngine?.reset()

        captureJob = scope.launch {
            val frame = ShortArray(FRAME_SAMPLES)
            var wakeArmed = (wakeWordDetector == null)
            var lastRmsUiUpdateMs = 0L
            try {
                recorder.startRecording()
                while (isActive) {
                    val readCount = recorder.read(frame, 0, frame.size)
                    if (readCount <= 0) continue

                    val frameRms = computeQuickRms(frame, readCount)
                    _liveRms.value = if (ttsSpeaking && !focusActive) 0.0 else frameRms

                    // Handle completed Focus Mode recording immediately (zero hangover wait).
                    val focusClipToRun = consumePendingFocusClip()
                    if (focusClipToRun != null) {
                        sileroVadEngine?.reset()
                        vadChunker.reset()
                        handleSpeechChunk(focusClipToRun, forceBypassWake = true)
                        continue
                    }

                    // While user holds/toggles the Focus Bubble, buffer continuously up to 15s
                    // ignoring VAD silence cutoffs so natural pauses are never clipped.
                    val nowMs = System.currentTimeMillis()
                    if (focusActive) {
                        if (nowMs - lastRmsUiUpdateMs >= 450L) {
                            lastRmsUiUpdateMs = nowMs
                            _state.value = _state.value.copy(
                                lastRms = frameRms,
                                focusRecording = true,
                                status = "FOCUS_RECORDING"
                            )
                        }
                        val autoFlushed = appendFocusFrame(frame, readCount)
                        if (autoFlushed != null) {
                            _state.value = _state.value.copy(focusRecording = false, status = "LISTENING")
                            sileroVadEngine?.reset()
                            vadChunker.reset()
                            handleSpeechChunk(autoFlushed, forceBypassWake = true)
                        }
                        continue
                    }

                    // Prevent Kokoro TTS playback from triggering Lili's own microphone.
                    if (ttsSpeaking && !focusActive) {
                        sileroVadEngine?.reset()
                        vadChunker.reset()
                        continue
                    }

                    if (!wakeArmed) {
                        val hit = wakeWordDetector?.detect(frame.copyOf(readCount)) == true
                        if (hit) {
                            wakeArmed = true
                            _state.value = _state.value.copy(status = "WAKE_ARMED")
                        } else {
                            continue
                        }
                    }

                    val silero = sileroVadEngine
                    val sileroActive = silero?.ensureLoaded() == true
                    if (sileroActive && silero != null) {
                        val chunks = silero.processFrame(frame, readCount)
                        if (nowMs - lastRmsUiUpdateMs >= 450L) {
                            lastRmsUiUpdateMs = nowMs
                            _state.value = _state.value.copy(
                                lastRms = frameRms,
                                vadMode = "SILERO"
                            )
                        }
                        for (chunk in chunks) {
                            handleSpeechChunk(chunk, forceBypassWake = false)
                            if (wakeWordDetector != null) {
                                wakeArmed = false
                            }
                        }
                    } else {
                        val chunk = vadChunker.processFrame(frame, readCount)
                        if (nowMs - lastRmsUiUpdateMs >= 450L) {
                            lastRmsUiUpdateMs = nowMs
                            _state.value = _state.value.copy(lastRms = vadChunker.lastRms, vadMode = "RMS")
                        }
                        if (chunk != null) {
                            handleSpeechChunk(chunk, forceBypassWake = false)
                            if (wakeWordDetector != null) {
                                wakeArmed = false
                            }
                        }
                    }
                }
            } finally {
                _liveRms.value = 0.0
                sileroVadEngine?.reset()
                try { ns?.release() } catch (_: Throwable) {}
                try { agc?.release() } catch (_: Throwable) {}
                try { aec?.release() } catch (_: Throwable) {}
                try {
                    recorder.stop()
                } catch (_: IllegalStateException) {
                    // Already stopped.
                }
                recorder.release()
                _state.value = _state.value.copy(isRunning = false, focusRecording = false, status = "STOPPED")
            }
        }
    }

    private fun appendFocusFrame(frame: ShortArray, count: Int): ShortArray? {
        var autoFlushed: ShortArray? = null
        synchronized(focusLock) {
            if (!focusActive) return null
            var offset = 0
            if (focusTrimRemaining > 0) {
                val skip = count.coerceAtMost(focusTrimRemaining)
                focusTrimRemaining -= skip
                offset += skip
            }
            val usable = count - offset
            if (usable > 0) {
                val remaining = FOCUS_MAX_SAMPLES - focusLength
                val toCopy = usable.coerceAtMost(remaining)
                if (toCopy > 0) {
                    System.arraycopy(frame, offset, focusBuffer, focusLength, toCopy)
                    focusLength += toCopy
                }
            }
            if (focusLength >= FOCUS_MAX_SAMPLES) {
                focusActive = false
                focusTrimRemaining = 0
                pendingFocusDispatch = false
                autoFlushed = focusBuffer.copyOf(focusLength)
                focusLength = 0
            }
        }
        if (autoFlushed != null) {
            focusAudioManager?.release()
        }
        return autoFlushed
    }

    private fun consumePendingFocusClip(): ShortArray? {
        synchronized(focusLock) {
            if (!pendingFocusDispatch) return null
            pendingFocusDispatch = false
            val len = focusLength
            focusLength = 0
            return if (len >= FOCUS_MIN_SAMPLES) focusBuffer.copyOf(len) else null
        }
    }

    private fun handleSpeechChunk(pcmChunk: ShortArray, forceBypassWake: Boolean = false) {
        val verifier = speakerVerifier
        if (verifier != null && verifier.consumeEnrollmentClip(pcmChunk, SAMPLE_RATE)) {
            refreshSpeakerStatus()
            return
        }

        // Run optional GTCRN denoiser on STT audio only; keep raw pcmChunk for speaker embedding accuracy.
        val sttChunk = if (denoiserEnabled) {
            val denoiser = gtcrnDenoiser
            if (denoiser != null && denoiser.isModelPresent()) {
                denoiser.denoise(pcmChunk, SAMPLE_RATE)
            } else {
                pcmChunk
            }
        } else {
            pcmChunk
        }

        val customResult = customTranscriber?.invoke(sttChunk, SAMPLE_RATE)
        if (customResult != null) {
            val (engineLabel, customText) = customResult
            dispatchRecognizedText(engineLabel, customText, pcmChunk, forceBypassWake)
            return
        }

        if (!NativeBridge.isLibraryLoaded()) {
            _state.value = _state.value.copy(
                status = "ENGINE_NOT_LOADED",
                lastError = "libjarvis_jni.so is not loaded."
            )
            return
        }

        val raw = NativeBridge.transcribeAudio(sttChunk, SAMPLE_RATE)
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
        dispatchRecognizedText("WHISTLE", text, pcmChunk, forceBypassWake)
    }

    private fun dispatchRecognizedText(
        engineLabel: String,
        rawText: String,
        pcmChunk: ShortArray,
        forceBypassWake: Boolean = false
    ) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty() || isNoiseHallucination(trimmed)) return

        val bypassWake = forceBypassWake || !requireWakePhrase || (isConfirmationPending?.invoke() == true)
        val commandText = if (bypassWake) {
            trimmed
        } else {
            when (val gate = WakePhraseGate.filter(trimmed)) {
                is WakeGateResult.WakeMatched -> gate.command
                WakeGateResult.WakeOnly -> {
                    _state.value = _state.value.copy(
                        status = "LISTENING",
                        activeEngine = engineLabel,
                        lastTranscript = trimmed,
                        lastNormalizedTranscript = "(wake heard — say your command)",
                        lastError = null
                    )
                    return
                }
                WakeGateResult.Ignored -> {
                    val label = if (pocketLazyMode) {
                        speakerVerifier?.classifyLabel(pcmChunk, SAMPLE_RATE)
                            ?: com.jarvis.core.audio.SpeakerLabel.UNENROLLED
                    } else {
                        com.jarvis.core.audio.SpeakerLabel.UNENROLLED
                    }
                    if (pocketLazyMode && label == com.jarvis.core.audio.SpeakerLabel.OWNER) {
                        onAmbientUtterance?.invoke(trimmed, label)
                    }
                    val note = when {
                        pocketLazyMode && label == com.jarvis.core.audio.SpeakerLabel.OWNER ->
                            "(pocket: checked OWNER for commitments)"
                        pocketLazyMode ->
                            "(pocket: ignored ${label.name})"
                        else -> "(ignored — say \"Lili\" first)"
                    }
                    _state.value = _state.value.copy(
                        status = "LISTENING",
                        activeEngine = engineLabel,
                        speakerStatus = if (pocketLazyMode) label.name else _state.value.speakerStatus,
                        lastTranscript = trimmed,
                        lastNormalizedTranscript = note,
                        lastError = null
                    )
                    return
                }
            }
        }

        // Enforce Speaker Verification (fail-closed when Voice Lock is enabled).
        val verifier = speakerVerifier
        var spkStatus = _state.value.speakerStatus
        if (verifier != null) {
            val verify = verifier.verify(pcmChunk, SAMPLE_RATE)
            spkStatus = verify.status
            if (!verify.allowed) {
                _state.value = _state.value.copy(
                    status = "LISTENING",
                    activeEngine = engineLabel,
                    speakerStatus = verify.status,
                    speakerLockEnabled = verifier.isLockActive(),
                    speakerEnrollRemaining = verifier.enrollRemaining,
                    lastTranscript = trimmed,
                    lastNormalizedTranscript = "(blocked — voice ${verify.status})",
                    lastError = null
                )
                return
            }
        }

        val normalized = dialectNormalizer.normalize(commandText).normalized
        _state.value = _state.value.copy(
            status = "LISTENING",
            activeEngine = engineLabel,
            speakerStatus = spkStatus,
            speakerLockEnabled = verifier?.isLockActive() == true,
            speakerEnrollRemaining = verifier?.enrollRemaining ?: 0,
            lastTranscript = trimmed,
            lastNormalizedTranscript = normalized,
            lastError = null
        )
        onTranscript?.invoke(normalized)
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

    private fun computeQuickRms(frame: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = frame[i].toDouble()
            sumSq += s * s
        }
        return kotlin.math.sqrt(sumSq / count.toDouble())
    }

    private fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
        synchronized(focusLock) {
            focusActive = false
            focusTrimRemaining = 0
        }
        focusAudioManager?.release()
        vadChunker.reset()
        _state.value = _state.value.copy(isRunning = false, focusRecording = false, status = "STOPPED")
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
        val dictateIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, com.jarvis.core.DictateActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Lili (Air-Gapped)")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_edit, "Dictate", dictateIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }
}
