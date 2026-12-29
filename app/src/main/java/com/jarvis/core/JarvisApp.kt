package com.jarvis.core

import android.Manifest
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.jarvis.core.agent.AgentLoopController
import com.jarvis.core.agent.AndroidToolActionHandler
import com.jarvis.core.agent.ConfidenceRouter
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.FallbackConfig
import com.jarvis.core.agent.FallbackLlmManager
import com.jarvis.core.agent.PrefixedAliasStore
import com.jarvis.core.agent.SharedPrefsKeyValueBackend
import com.jarvis.core.agent.ToolExecutionResult
import com.jarvis.core.agent.ToolExecutor
import com.jarvis.core.agent.ToolRegistry
import com.jarvis.core.audio.KokoroTtsEngine
import com.jarvis.core.audio.SttAvailability
import com.jarvis.core.audio.TtsAvailability
import com.jarvis.core.audio.WhisperMode
import com.jarvis.core.audio.WhisperSttEngine
import com.jarvis.core.memory.MemoryMonitor
import com.jarvis.core.native.NativeBridge
import com.jarvis.core.service.JarvisAccessibilityService
import com.jarvis.core.service.VoiceForegroundService
import com.jarvis.core.storage.ModelPaths
import com.jarvis.core.vision.MirageController
import com.jarvis.core.vision.RgbaFrameUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class JarvisApp : Application() {
    lateinit var memoryMonitor: MemoryMonitor
        private set

    lateinit var localStore: SharedPreferences
        private set

    lateinit var ttsEngine: KokoroTtsEngine
        private set

    lateinit var whisperEngine: WhisperSttEngine
        private set

    lateinit var sileroVadEngine: com.jarvis.core.audio.SileroVadEngine
        private set

    lateinit var gtcrnDenoiser: com.jarvis.core.audio.GtcrnDenoiserEngine
        private set

    lateinit var focusAudioManager: com.jarvis.core.audio.FocusAudioManager
        private set

    lateinit var speakerVerifier: com.jarvis.core.audio.SpeakerVerifierEngine
        private set

    lateinit var voiceprintStore: com.jarvis.core.audio.VoiceprintStore
        private set

    @Volatile
    var useWhisperWhenReady: Boolean = true

    lateinit var mirageController: MirageController
        private set

    lateinit var dialectNormalizer: DialectNormalizer
        private set

    lateinit var contactAliases: com.jarvis.core.agent.ContactNameMatcher.ContactAliasResolver
        private set

    lateinit var inboxStore: com.jarvis.core.notifications.NotificationInboxStore
        private set

    lateinit var assistantSettings: com.jarvis.core.storage.AssistantSettingsStore
        private set

    lateinit var notesStore: com.jarvis.core.vault.NotesStore
        private set

    lateinit var memoryStore: com.jarvis.core.vault.MemoryStore
        private set

    lateinit var commitmentStore: com.jarvis.core.vault.CommitmentStore
        private set

    lateinit var localMcpRegistry: com.jarvis.core.vault.LocalMcpRegistry
        private set

    lateinit var onlineConfig: com.jarvis.core.online.OnlineMcpConfigStore
        private set

    lateinit var onlineMcpClient: com.jarvis.core.online.OnlineMcpClient
        private set

    lateinit var appLockStore: com.jarvis.core.security.AppLockStore
        private set

    /** Hooks overridden by Feature 26 Vault stores; fallback persists safely in encrypted localStore. */
    @Volatile
    var onSaveDictatedNote: ((String) -> String)? = null

    @Volatile
    var onAddDictatedReminder: ((String) -> String)? = null

    lateinit var fallbackManager: FallbackLlmManager
        private set

    lateinit var liteRtEngine: com.jarvis.core.agent.LiteRtLmEngine
        private set

    lateinit var agentController: AgentLoopController
        private set

    val agentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        ModelPaths.ensureDirectories(filesDir)
        memoryMonitor = MemoryMonitor(this)
        localStore = createEncryptedLocalStore()
        memoryMonitor.refresh()

        val kvBackend = SharedPrefsKeyValueBackend(localStore)
        assistantSettings = com.jarvis.core.storage.AssistantSettingsStore(kvBackend)
        appLockStore = com.jarvis.core.security.AppLockStore(kvBackend)
        onlineConfig = com.jarvis.core.online.OnlineMcpConfigStore(kvBackend)
        onlineMcpClient = com.jarvis.core.online.OnlineMcpClient(onlineConfig)
        inboxStore = com.jarvis.core.notifications.NotificationInboxStore(kvBackend)
        notesStore = com.jarvis.core.vault.NotesStore(kvBackend)
        memoryStore = com.jarvis.core.vault.MemoryStore(kvBackend)
        commitmentStore = com.jarvis.core.vault.CommitmentStore(kvBackend)
        localMcpRegistry = com.jarvis.core.vault.LocalMcpRegistry(
            notesStore = notesStore,
            memoryStore = memoryStore,
            commitmentStore = commitmentStore,
            inboxStore = inboxStore,
            onCreateCalendarEvent = { title, startMs, desc ->
                com.jarvis.core.vault.AndroidCalendarHelper.openCalendarEvent(this, title, startMs, description = desc)
            },
            onSetAlarm = { hour, minute, msg ->
                com.jarvis.core.vault.AndroidCalendarHelper.openSetAlarm(this, hour, minute, msg)
            },
            onSetTimer = { seconds, msg ->
                com.jarvis.core.vault.AndroidCalendarHelper.openSetTimer(this, seconds, msg)
            },
            onSendInboxReply = { draftId, reply ->
                val ok = com.jarvis.core.notifications.ReplyHandleRegistry.sendReply(this, draftId, reply)
                if (ok) {
                    inboxStore.removeDraft(draftId, "Replied via MCP")
                    com.jarvis.core.service.ReplyNotificationHelper.dismissDraftNotification(this, draftId)
                    com.jarvis.core.service.ReplyNotificationHelper.dismissVipNotification(this, draftId)
                    com.jarvis.core.service.ReplyNotificationHelper.cancelVipReminder(this, draftId)
                    com.jarvis.core.widget.QuickReplyWidgetProvider.updateAllWidgets(this)
                }
                ok
            }
        )
        onSaveDictatedNote = { text ->
            val saved = notesStore.add(text)
            if (saved != null) "Saved note to Vault: \"${saved.title}\"" else "Nothing to save."
        }
        onAddDictatedReminder = { text ->
            val detected = com.jarvis.core.vault.CommitmentDetector.detect(text)
            val title = detected?.title ?: text.take(96)
            val due = detected?.dueEpochMs
            val saved = commitmentStore.add(title = title, sourceText = text, dueEpochMs = due, speakerLabel = "OWNER")
            if (saved != null) {
                val timeHint = if (due != null) " (time parsed)" else ""
                "Saved commitment$timeHint: \"${saved.title}\""
            } else {
                "Nothing to save."
            }
        }
        ttsEngine = KokoroTtsEngine(
            context = this,
            modelDir = ModelPaths.kokoroDir(filesDir),
            defaultSpeakerIdProvider = { assistantSettings.current().kokoroSpeakerId },
            defaultSpeedProvider = { assistantSettings.current().kokoroSpeed },
            onSpeakingChanged = { speaking -> VoiceForegroundService.setTtsSpeaking(speaking) }
        )
        whisperEngine = WhisperSttEngine(
            context = this,
            modelDir = ModelPaths.whisperDir(filesDir),
            availableMemoryProvider = {
                val snap = memoryMonitor.refresh()
                snap.availableSystemMb to snap.isLowMemory
            }
        )
        sileroVadEngine = com.jarvis.core.audio.SileroVadEngine(ModelPaths.vadDir(filesDir))
        gtcrnDenoiser = com.jarvis.core.audio.GtcrnDenoiserEngine(ModelPaths.denoiserDir(filesDir))
        focusAudioManager = com.jarvis.core.audio.FocusAudioManager(this)
        voiceprintStore = com.jarvis.core.audio.VoiceprintStore(kvBackend)
        speakerVerifier = com.jarvis.core.audio.SpeakerVerifierEngine(
            speakerDir = ModelPaths.speakerDir(filesDir),
            store = voiceprintStore
        )
        mirageController = MirageController(this)

        val aliasStore = PrefixedAliasStore(kvBackend)
        dialectNormalizer = DialectNormalizer(store = aliasStore)
        val contactAliasStore = PrefixedAliasStore(kvBackend, prefix = "contact_alias::")
        contactAliases = com.jarvis.core.agent.ContactNameMatcher.ContactAliasResolver(contactAliasStore)
        JarvisAccessibilityService.onContactAliasLearned = { spoken, actual ->
            contactAliases.learn(spoken, actual)
        }

        liteRtEngine = com.jarvis.core.agent.LiteRtLmEngine(
            litertDir = ModelPaths.litertDir(filesDir),
            cacheDir = java.io.File(cacheDir, "litertlm"),
            hasMemoryHeadroom = { memoryMonitor.refresh().canLoadFallbackModel() },
            personaPromptProvider = { assistantSettings.effectivePersonaPrompt() },
            memoryContextProvider = { query -> memoryStore.buildPromptContext(query, notesStore) }
        )
        val nativeFallbackRuntime = com.jarvis.core.agent.NativeFallbackRuntime()
        val compositeFallbackRuntime = object : com.jarvis.core.agent.FallbackRuntime {
            override fun load(config: FallbackConfig): Boolean {
                return if (liteRtEngine.hasModel()) {
                    liteRtEngine.load(config)
                } else {
                    nativeFallbackRuntime.load(config)
                }
            }

            override fun generate(prompt: String, maxTokens: Int): String {
                return if (liteRtEngine.hasModel()) {
                    liteRtEngine.generate(prompt, maxTokens)
                } else {
                    nativeFallbackRuntime.generate(prompt, maxTokens)
                }
            }

            override fun unload(): Boolean {
                val liteOk = liteRtEngine.unload()
                val nativeOk = nativeFallbackRuntime.unload()
                return liteOk && nativeOk
            }
        }

        fallbackManager = FallbackLlmManager(
            cameraController = mirageController,
            hasMemoryHeadroom = { memoryMonitor.refresh().canLoadFallbackModel() },
            runtime = compositeFallbackRuntime,
            config = FallbackConfig(modelPath = resolveFallbackModelPath()),
            scope = agentScope,
            dialectNormalizer = dialectNormalizer
        )

        val actionHandler = AndroidToolActionHandler(
            context = this,
            onInspectCamera = { query -> runMirageInspect(query) },
            onBeforeTorchToggle = {
                if (mirageController.isCameraActive()) {
                    runBlocking { mirageController.closeCameraSession() }
                }
            },
            contactAliases = contactAliases
        )
        agentController = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = dialectNormalizer,
            executor = ToolExecutor(actionHandler),
            routeWithModel = { transcript, screenJson, toolsJson ->
                if (!NativeBridge.isLibraryLoaded()) {
                    """{"ok":false,"error_code":"ENGINE_NOT_LINKED","message":"libjarvis_jni.so not loaded."}"""
                } else {
                    NativeBridge.routeCommand(transcript, screenJson, toolsJson)
                }
            },
            getScreenSnapshot = {
                val svc = JarvisAccessibilityService.instance
                if (svc != null) {
                    val pkg = svc.getCurrentPackage()
                    val screen = svc.captureAndPruneCurrentScreen(pkg)
                    pkg to """{"active_app":"$pkg","nodes":${screen.json}}"""
                } else {
                    val snapshot = JarvisAccessibilityService.state.value
                    snapshot.activePackage to """{"active_app":"${snapshot.activePackage}","nodes":${snapshot.screenJson}}"""
                }
            },
            onSpeakPrompt = { prompt ->
                agentScope.launch { ttsEngine.speak(prompt) }
            },
            onFallback = { _, normalized, _ ->
                runFallback(normalized)
            },
            waitBetweenSteps = { toolName ->
                val delayMs = when (toolName) {
                    ToolRegistry.LAUNCH_APP -> 150L
                    ToolRegistry.GLOBAL_ACTION -> 350L
                    ToolRegistry.CLICK_LABEL, ToolRegistry.CLICK_NODE -> 450L
                    ToolRegistry.SCROLL_SCREEN -> 250L
                    else -> 200L
                }
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    // Continue.
                }
            },
            onConfirmationChanged = { prompt ->
                if (prompt != null) {
                    com.jarvis.core.service.ConfirmNotificationHelper.show(this, prompt)
                    com.jarvis.core.service.FloatingBubbleService.showFeedbackPill("Confirm: ${prompt.take(44)}")
                } else {
                    com.jarvis.core.service.ConfirmNotificationHelper.dismiss(this)
                }
            }
        )

        VoiceForegroundService.dialectNormalizer = dialectNormalizer
        VoiceForegroundService.sileroVadEngine = sileroVadEngine
        VoiceForegroundService.gtcrnDenoiser = gtcrnDenoiser
        VoiceForegroundService.focusAudioManager = focusAudioManager
        VoiceForegroundService.speakerVerifier = speakerVerifier
        VoiceForegroundService.isConfirmationPending = {
            agentController.state.value.pendingPrompt != null
        }
        VoiceForegroundService.setWakeRequired(true)
        val loadedSettings = assistantSettings.current()
        VoiceForegroundService.setPocketLazyMode(loadedSettings.pocketLazyMode)
        VoiceForegroundService.setMediaFocusMode(loadedSettings.mediaFocusMode)
        VoiceForegroundService.setDenoiserEnabled(loadedSettings.denoiserEnabled)
        VoiceForegroundService.onAmbientUtterance = { text, label ->
            if (label == com.jarvis.core.audio.SpeakerLabel.OWNER) {
                val detected = com.jarvis.core.vault.CommitmentDetector.detect(text)
                if (detected != null) {
                    val saved = commitmentStore.add(
                        title = detected.title,
                        sourceText = detected.sourceText,
                        dueEpochMs = detected.dueEpochMs,
                        speakerLabel = label.name
                    )
                    if (saved != null) {
                        com.jarvis.core.service.FloatingBubbleService.showFeedbackPill(
                            "Commitment noted: ${saved.title.take(36)}"
                        )
                    }
                }
            }
        }
        VoiceForegroundService.customTranscriber = { pcm, sampleRate ->
            if (useWhisperWhenReady && whisperEngine.checkAvailability() == SttAvailability.READY) {
                val text = whisperEngine.transcribe(pcm, sampleRate)
                if (text != null) {
                    "WHISPER (${whisperEngine.mode.label})" to text
                } else {
                    null // fall back cleanly to Whistle
                }
            } else {
                null
            }
        }
        VoiceForegroundService.onTranscript = { normalized ->
            agentScope.launch {
                val st = agentController.processCommand(normalized, alreadyNormalized = true)
                val summary = st.lastActionResult.trim()
                if (summary.isNotEmpty() && st.pendingPrompt == null) {
                    com.jarvis.core.service.FloatingBubbleService.showFeedbackPill(summary.take(64))
                }
            }
        }
    }

    fun saveDictatedNote(text: String): String {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return "Nothing to save."
        val hook = onSaveDictatedNote
        if (hook != null) return hook(cleaned)
        val existing = localStore.getStringSet("quick_notes", emptySet())?.toMutableSet() ?: mutableSetOf()
        existing.add(cleaned)
        localStore.edit().putStringSet("quick_notes", existing).apply()
        return "Saved note offline (${existing.size} total)."
    }

    fun addDictatedReminder(text: String): String {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return "Nothing to save."
        val hook = onAddDictatedReminder
        if (hook != null) return hook(cleaned)
        val existing = localStore.getStringSet("quick_reminders", emptySet())?.toMutableSet() ?: mutableSetOf()
        existing.add(cleaned)
        localStore.edit().putStringSet("quick_reminders", existing).apply()
        return "Saved reminder offline (${existing.size} total)."
    }

    fun setWhisperMode(mode: WhisperMode) {
        whisperEngine.mode = mode
    }

    fun resolveFallbackModelPath(): String {
        val litert = ModelPaths.resolveLiteRtModelFile(ModelPaths.litertDir(filesDir))
        if (litert != null) return litert.absolutePath
        val dir = ModelPaths.fallbackDir(filesDir)
        val firstCact = dir.listFiles()
            ?.firstOrNull { it.isFile && it.name.endsWith(".cact", ignoreCase = true) }
        return (firstCact ?: ModelPaths.defaultFallbackModelFile(filesDir)).absolutePath
    }

    private fun runFallback(prompt: String): String {
        val raw = runBlocking {
            fallbackManager.generate(prompt)
        }
        if (liteRtEngine.hasModel() && ttsEngine.getAvailability() == TtsAvailability.READY) {
            val cleanReply = com.jarvis.core.agent.LiteRtPromptHelper.formatFallbackReply(raw)
            if (cleanReply.isNotBlank() && !cleanReply.contains("ERROR") && !cleanReply.contains("FAILED")) {
                agentScope.launch { ttsEngine.speak(cleanReply) }
            }
        }
        return raw
    }

    private fun runMirageInspect(query: String): ToolExecutionResult {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) {
            return ToolExecutionResult(
                false,
                ToolRegistry.INSPECT_CAMERA,
                "CAMERA permission not granted. Tap Grant Perms first."
            )
        }

        val rawJson = runBlocking {
            mirageController.inspectOnce(query)
        }
        val summary = RgbaFrameUtils.summarizeMirageJson(rawJson)
        val ok = !rawJson.contains("\"ok\":false") && !rawJson.contains("\"error_code\"")
        if (ok && summary.isNotBlank() && ttsEngine.getAvailability() == TtsAvailability.READY) {
            agentScope.launch { ttsEngine.speak(summary) }
        }
        return ToolExecutionResult(ok, ToolRegistry.INSPECT_CAMERA, summary)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            agentScope.launch { liteRtEngine.unloadAsync() }
            if (NativeBridge.isLibraryLoaded()) {
                NativeBridge.unloadFallbackModel()
            }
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
