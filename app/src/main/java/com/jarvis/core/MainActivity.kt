package com.jarvis.core

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.jarvis.core.agent.AgentLoopController
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.FallbackLlmManager
import com.jarvis.core.audio.SttAvailability
import com.jarvis.core.audio.TtsAvailability
import com.jarvis.core.audio.WhisperMode
import com.jarvis.core.audio.WhisperSttEngine
import com.jarvis.core.native.NativeBridge
import com.jarvis.core.service.JarvisAccessibilityService
import com.jarvis.core.service.VoiceForegroundService
import com.jarvis.core.storage.ModelImporter
import com.jarvis.core.storage.ModelPaths
import com.jarvis.core.vision.MirageController
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val modelsDir: File by lazy {
        ModelPaths.ensureDirectories(filesDir)
    }

    private var onModelImported: ((String) -> Unit)? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Live status updates on re-check/start. */ }

    private val importModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            onModelImported?.invoke("Importing selected file...")
            JarvisApp.instance.agentScope.launch {
                val status = importUriIntoAppStorage(uri)
                runOnUiThread { onModelImported?.invoke(status) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = JarvisApp.instance
        val memoryMonitor = app.memoryMonitor
        val agentController = app.agentController
        val mirageController = app.mirageController
        val fallbackManager = app.fallbackManager
        val dialectNormalizer = app.dialectNormalizer
        val ttsEngine = app.ttsEngine
        val whisperEngine = app.whisperEngine

        mirageController.attachLifecycleOwner(this)

        setContent {
            MaterialTheme {
                Scaffold(modifier = Modifier.fillMaxSize().systemBarsPadding()) { innerPadding ->
                    Surface(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        DiagnosticsScreen(
                            modelsDirPath = modelsDir.absolutePath,
                            memoryMonitor = memoryMonitor,
                            agentController = agentController,
                            mirageController = mirageController,
                            fallbackManager = fallbackManager,
                            dialectNormalizer = dialectNormalizer,
                            whisperEngine = whisperEngine,
                            initialUseWhisper = app.useWhisperWhenReady,
                            onSetUseWhisper = { enabled ->
                                app.useWhisperWhenReady = enabled
                                if (!enabled) whisperEngine.release()
                            },
                            onSetWhisperMode = { mode -> app.setWhisperMode(mode) },
                            onUnloadWhisper = {
                                app.agentScope.launch {
                                    whisperEngine.release()
                                    memoryMonitor.refresh()
                                }
                            },
                            onUnloadFallback = {
                                app.agentScope.launch {
                                    fallbackManager.unloadNow()
                                    memoryMonitor.refresh()
                                }
                            },
                            ttsAvailabilityProvider = { ttsEngine.checkAvailability().name },
                            ttsMissingProvider = { ttsEngine.missingItems() },
                            ttsLastErrorProvider = { ttsEngine.lastError },
                            onTestSpeak = { onDone ->
                                onDone("Speaking test phrase offline...")
                                app.agentScope.launch {
                                    val ok = ttsEngine.speak("Hello, Lili is ready offline.")
                                    val msg = if (ok) {
                                        "Kokoro TTS playback finished."
                                    } else {
                                        ttsEngine.lastError ?: "Kokoro TTS unavailable (${ttsEngine.getAvailability().name})."
                                    }
                                    runOnUiThread { onDone(msg) }
                                }
                            },
                            onRegisterImportCallback = { cb -> onModelImported = cb },
                            onImportModel = { importModelLauncher.launch(arrayOf("*/*")) },
                            onInspectOnce = { query ->
                                app.agentScope.launch {
                                    val hasCam = ContextCompat.checkSelfPermission(
                                        this@MainActivity,
                                        Manifest.permission.CAMERA
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (!hasCam) {
                                        runOnUiThread { requestRequiredPermissions() }
                                    } else {
                                        mirageController.inspectOnce(query, this@MainActivity)
                                    }
                                }
                            },
                            onStartVision = { query ->
                                val hasCam = ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasCam) {
                                    requestRequiredPermissions()
                                } else {
                                    mirageController.startSession(this@MainActivity, query)
                                }
                            },
                            onStopVision = {
                                app.agentScope.launch { mirageController.closeCameraSession() }
                            },
                            onRunCommand = { cmd ->
                                app.agentScope.launch { agentController.processCommand(cmd) }
                            },
                            onConfirmPending = {
                                app.agentScope.launch { agentController.confirmPending() }
                            },
                            onCancelPending = {
                                app.agentScope.launch { agentController.cancelPending() }
                            },
                            onRequestPermissions = { requestRequiredPermissions() },
                            onStartVoice = { startVoiceService() },
                            onStopVoice = { stopVoiceService() },
                            onOpenAccessibilitySettings = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        JarvisApp.instance.mirageController.detachLifecycleOwner(this)
        super.onDestroy()
    }

    private fun importUriIntoAppStorage(uri: Uri): String {
        val displayName = queryDisplayName(uri) ?: "imported.cact"
        return try {
            val result = contentResolver.openInputStream(uri)?.use { input ->
                ModelImporter.importFromStream(filesDir, displayName, input)
            } ?: return "Could not open selected file."
            JarvisApp.instance.liteRtEngine.refreshModelInfo()
            result.message
        } catch (t: Throwable) {
            "Import failed: ${t.message}"
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startVoiceService() {
        val intent = Intent(this, VoiceForegroundService::class.java).apply {
            action = VoiceForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopVoiceService() {
        val intent = Intent(this, VoiceForegroundService::class.java).apply {
            action = VoiceForegroundService.ACTION_STOP
        }
        startService(intent)
    }
}

@Composable
private fun DiagnosticsScreen(
    modelsDirPath: String,
    memoryMonitor: com.jarvis.core.memory.MemoryMonitor,
    agentController: AgentLoopController,
    mirageController: MirageController,
    fallbackManager: FallbackLlmManager,
    dialectNormalizer: DialectNormalizer,
    whisperEngine: WhisperSttEngine,
    initialUseWhisper: Boolean,
    onSetUseWhisper: (Boolean) -> Unit,
    onSetWhisperMode: (WhisperMode) -> Unit,
    onUnloadWhisper: () -> Unit,
    onUnloadFallback: () -> Unit,
    ttsAvailabilityProvider: () -> String,
    ttsMissingProvider: () -> List<String>,
    ttsLastErrorProvider: () -> String?,
    onTestSpeak: ((String) -> Unit) -> Unit,
    onRegisterImportCallback: ((String) -> Unit) -> Unit,
    onImportModel: () -> Unit,
    onInspectOnce: (String) -> Unit,
    onStartVision: (String) -> Unit,
    onStopVision: () -> Unit,
    onRunCommand: (String) -> Unit,
    onConfirmPending: () -> Unit,
    onCancelPending: () -> Unit,
    onRequestPermissions: () -> Unit,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    val memory by memoryMonitor.snapshot.collectAsState()
    val voiceState by VoiceForegroundService.state.collectAsState()
    val a11yState by JarvisAccessibilityService.state.collectAsState()
    val agentState by agentController.state.collectAsState()
    val visionState by mirageController.state.collectAsState()
    val fallbackState by fallbackManager.state.collectAsState()

    var engineStatus by remember { mutableStateOf(NativeBridge.readStatus()) }
    var initResult by remember {
        mutableStateOf(
            com.jarvis.core.native.ModelInitResult(
                ok = false,
                cactusLinked = engineStatus.cactusLinked,
                whistleFilePresent = false,
                mirageFilePresent = false,
                needleFilePresent = false,
                whistleLoaded = false,
                mirageLoaded = false,
                needleLoaded = false,
                peakRamMb = engineStatus.rssMb,
                errorCode = null
            )
        )
    }
    var ttsStatus by remember { mutableStateOf(ttsAvailabilityProvider()) }
    var ttsMissing by remember { mutableStateOf(ttsMissingProvider()) }
    var whisperStatus by remember { mutableStateOf(whisperEngine.checkAvailability().name) }
    var whisperLabel by remember { mutableStateOf(whisperEngine.activeModelLabel()) }
    var useWhisper by remember { mutableStateOf(initialUseWhisper) }
    var whisperMode by remember { mutableStateOf(whisperEngine.mode) }
    var whisperPolicy by remember { mutableStateOf(whisperEngine.policy) }
    var whisperTierSummary by remember { mutableStateOf(whisperEngine.availableTierSummary()) }
    var sileroPresent by remember { mutableStateOf(VoiceForegroundService.sileroVadEngine?.isModelPresent() == true) }
    var speakerModelName by remember { mutableStateOf(VoiceForegroundService.speakerVerifier?.activeModelName() ?: "none") }
    var speakerStored by remember { mutableStateOf(VoiceForegroundService.speakerVerifier?.stored()) }
    var speakerNote by remember { mutableStateOf("") }
    var quickAliasOpen by remember { mutableStateOf(false) }
    var quickAliasTarget by remember { mutableStateOf("") }
    var quickAliasNote by remember { mutableStateOf("") }
    var ttsNote by remember { mutableStateOf("") }
    var importNote by remember { mutableStateOf("") }
    var testCommand by remember { mutableStateOf("") }
    var visionQuery by remember { mutableStateOf(MirageController.DEFAULT_QUERY) }
    var aliasPhrase by remember { mutableStateOf("") }
    var aliasTarget by remember { mutableStateOf("") }
    var savedAliases by remember { mutableStateOf(dialectNormalizer.listAliases()) }
    var backupNote by remember { mutableStateOf("") }

    fun refreshAllModelStates() {
        memoryMonitor.refresh()
        engineStatus = NativeBridge.readStatus()
        ttsStatus = ttsAvailabilityProvider()
        ttsMissing = ttsMissingProvider()
        whisperStatus = whisperEngine.checkAvailability().name
        whisperLabel = whisperEngine.activeModelLabel()
        whisperTierSummary = whisperEngine.availableTierSummary()
        VoiceForegroundService.sileroVadEngine?.onModelImported()
        sileroPresent = VoiceForegroundService.sileroVadEngine?.isModelPresent() == true
        VoiceForegroundService.speakerVerifier?.onModelImported()
        speakerModelName = VoiceForegroundService.speakerVerifier?.activeModelName() ?: "none"
        speakerStored = VoiceForegroundService.speakerVerifier?.stored()
        VoiceForegroundService.refreshSpeakerStatus()
        JarvisApp.instance.liteRtEngine.refreshModelInfo()
        savedAliases = dialectNormalizer.listAliases()
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            NativeBridge.initializeModels(modelsDirPath)
        }
        initResult = loaded
        refreshAllModelStates()
    }

    onRegisterImportCallback { note ->
        importNote = note
        JarvisApp.instance.agentScope.launch {
            val loaded = NativeBridge.initializeModels(modelsDirPath)
            initResult = loaded
        }
        refreshAllModelStates()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Lili (Offline-First)",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "ONLINE MODE: OFF BY DEFAULT • APPROVAL-GATED HTTPS • CACTUS_TELEMETRY=0",
            style = MaterialTheme.typography.labelMedium
        )

        // Compact App Health & OEM Survival card (zero extra permissions).
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val healthCtx = androidx.compose.ui.platform.LocalContext.current
                var healthTick by remember { mutableStateOf(0) }
                val items = remember(healthTick, a11yState.connected, voiceState.isRunning) {
                    com.jarvis.core.ui.AppHealthHelper.evaluate(healthCtx)
                }
                val okCount = items.count { it.ok }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("App Health ($okCount/${items.size})", fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = { healthTick++ }) { Text("Refresh") }
                }
                items.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${if (item.ok) "✓" else "⚠"} ${item.title}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                            Text(item.statusText, style = MaterialTheme.typography.labelSmall)
                        }
                        if (!item.ok) {
                            OutlinedButton(onClick = {
                                com.jarvis.core.ui.AppHealthHelper.openSettingsFor(healthCtx, item.target)
                            }) { Text("Fix") }
                        }
                    }
                }
            }
        }

        // Feature 25: 1-Tap Keyboard-Mic Dictate & Clean card.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val dictateCtx = androidx.compose.ui.platform.LocalContext.current
                Text("Dictate & Clean (Keyboard Mic)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Use Gboard offline Indian English / Hindi mic (or any keyboard) → Gemma 4 E2B cleanup → 1-tap Run, Save Note, or Add Reminder.",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    onClick = {
                        dictateCtx.startActivity(
                            Intent(dictateCtx, DictateActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Dictate & Clean")
                }
            }
        }

        // Feature 25: Persona & Kokoro TTS Voice / Speed picker.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val app = JarvisApp.instance
                val prefStore = app.assistantSettings
                val prefs by prefStore.settings.collectAsState()
                var customPromptDraft by remember(prefs.customPersonaPrompt) {
                    mutableStateOf(prefs.customPersonaPrompt)
                }

                Text("Persona & Voice (Kokoro TTS)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Active: ${prefs.personaPreset.label} | Voice sid=${prefs.kokoroSpeakerId} | Speed=${String.format(Locale.US, "%.1fx", prefs.kokoroSpeed)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("Persona Preset:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (preset in com.jarvis.core.storage.PersonaPreset.entries) {
                        OutlinedButton(
                            onClick = { prefStore.setPersonaPreset(preset) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (prefs.personaPreset == preset) "${preset.label} ✓" else preset.label)
                        }
                    }
                }
                OutlinedTextField(
                    value = customPromptDraft,
                    onValueChange = { customPromptDraft = it },
                    label = { Text("Custom persona override (blank = use preset)") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { prefStore.setCustomPersonaPrompt(customPromptDraft) }) {
                        Text("Save Persona")
                    }
                    if (prefs.customPersonaPrompt.isNotEmpty()) {
                        OutlinedButton(onClick = {
                            customPromptDraft = ""
                            prefStore.setCustomPersonaPrompt("")
                        }) { Text("Reset") }
                    }
                }

                Text("Kokoro Voice ID (sid 0–53):", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { prefStore.setKokoroSpeakerId(prefs.kokoroSpeakerId - 1) }) { Text("-") }
                    for (sid in com.jarvis.core.storage.AssistantSettings.SPEAKER_PRESETS) {
                        OutlinedButton(onClick = { prefStore.setKokoroSpeakerId(sid) }) {
                            Text(if (prefs.kokoroSpeakerId == sid) "$sid✓" else "$sid")
                        }
                    }
                    OutlinedButton(onClick = { prefStore.setKokoroSpeakerId(prefs.kokoroSpeakerId + 1) }) { Text("+") }
                }

                Text("Speech Speed (0.8x–1.3x):", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (spd in com.jarvis.core.storage.AssistantSettings.SPEED_PRESETS) {
                        OutlinedButton(
                            onClick = { prefStore.setKokoroSpeed(spd) },
                            modifier = Modifier.weight(1f)
                        ) {
                            val lbl = String.format(Locale.US, "%.1f", spd)
                            Text(if (kotlin.math.abs(prefs.kokoroSpeed - spd) < 0.04f) "${lbl}✓" else lbl)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            app.agentScope.launch {
                                app.ttsEngine.speak("Hey, this is Lili speaking with your selected voice and speed.")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Test Voice") }
                    OutlinedButton(
                        onClick = { app.ttsEngine.stop() },
                        modifier = Modifier.weight(1f)
                    ) { Text("Stop Speech") }
                }
                Text(
                    "Mic auto-mutes while Kokoro speaks. Tap the floating bubble mid-speech to barge in & stop.",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Native Engine & Models (REAL STATE)", fontWeight = FontWeight.SemiBold)
                Text("JNI Library Loaded: ${NativeBridge.isLibraryLoaded()}")
                Text("Cactus v4 Linked: ${engineStatus.cactusLinked} (${engineStatus.status})")
                Text("whistle.cact: file=${initResult.whistleFilePresent}, loaded=${initResult.whistleLoaded}")
                Text("mirage.cact: file=${initResult.mirageFilePresent}, loaded=${initResult.mirageLoaded}")
                Text("needle3.cact: file=${initResult.needleFilePresent}, loaded=${initResult.needleLoaded}")
                Text("Whisper STT (sherpa): $whisperStatus ($whisperLabel)")
                if (whisperStatus == SttAvailability.INIT_FAILED.name && whisperEngine.lastError != null) {
                    Text("Whisper Error: ${whisperEngine.lastError}", style = MaterialTheme.typography.bodySmall)
                }
                Text("Kokoro TTS: $ttsStatus")
                if (ttsStatus == TtsAvailability.MISSING_KOKORO_MODEL_FILES.name && ttsMissing.isNotEmpty()) {
                    Text(
                        "Kokoro missing: ${ttsMissing.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                val ttsErr = ttsLastErrorProvider()
                if (ttsErr != null && ttsStatus == TtsAvailability.INIT_FAILED.name) {
                    Text("Kokoro Error: $ttsErr", style = MaterialTheme.typography.bodySmall)
                }
                if (ttsNote.isNotEmpty()) {
                    Text(ttsNote, style = MaterialTheme.typography.bodySmall)
                }
                if (initResult.errorCode != null) {
                    Text("Engine Error: ${initResult.errorCode}")
                }
                if (importNote.isNotEmpty()) {
                    Text(importNote, style = MaterialTheme.typography.bodySmall)
                }
                Text("Storage: files/models (app-private)", style = MaterialTheme.typography.labelSmall)
                Button(onClick = onImportModel, modifier = Modifier.fillMaxWidth()) {
                    Text("Import Model (.cact, Kokoro/Whisper .zip)")
                }
                OutlinedButton(
                    onClick = {
                        onTestSpeak { note ->
                            ttsNote = note
                            ttsStatus = ttsAvailabilityProvider()
                            ttsMissing = ttsMissingProvider()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Test Kokoro Speak")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val safCtx = androidx.compose.ui.platform.LocalContext.current
                val app = JarvisApp.instance
                var busyBackup by remember { mutableStateOf(false) }

                val folderLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree()
                ) { treeUri ->
                    if (treeUri != null) {
                        busyBackup = true
                        backupNote = "Scanning folder..."
                        app.agentScope.launch {
                            val res = com.jarvis.core.storage.FolderModelImporter.importTree(
                                resolver = safCtx.contentResolver,
                                treeUri = treeUri,
                                filesDir = safCtx.filesDir,
                                onProgress = { msg -> backupNote = msg }
                            )
                            val loaded = NativeBridge.initializeModels(modelsDirPath)
                            initResult = loaded
                            backupNote = res.summary
                            busyBackup = false
                            refreshAllModelStates()
                        }
                    }
                }

                val exportBackupLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/json")
                ) { uri ->
                    if (uri != null) {
                        busyBackup = true
                        app.agentScope.launch {
                            val json = com.jarvis.core.storage.SetupBackupManager.exportJson(
                                voiceprintStore = app.voiceprintStore,
                                dialectNormalizer = dialectNormalizer,
                                contactAliases = app.contactAliases,
                                inboxStore = app.inboxStore,
                                notesStore = app.notesStore,
                                memoryStore = app.memoryStore,
                                commitmentStore = app.commitmentStore,
                                assistantSettings = app.assistantSettings
                            )
                            val msg = try {
                                safCtx.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(json.toByteArray(Charsets.UTF_8))
                                }
                                "Backup v2 saved offline (voiceprint, aliases, VIP, Vault, persona & voice)."
                            } catch (t: Throwable) {
                                "Backup failed: ${t.message}"
                            }
                            backupNote = msg
                            busyBackup = false
                        }
                    }
                }

                val importBackupLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        busyBackup = true
                        app.agentScope.launch {
                            val msg = try {
                                val text = safCtx.contentResolver.openInputStream(uri)?.use { input ->
                                    input.bufferedReader(Charsets.UTF_8).readText()
                                }.orEmpty()
                                com.jarvis.core.storage.SetupBackupManager.importJson(
                                    rawJson = text,
                                    voiceprintStore = app.voiceprintStore,
                                    dialectNormalizer = dialectNormalizer,
                                    contactAliases = app.contactAliases,
                                    inboxStore = app.inboxStore,
                                    notesStore = app.notesStore,
                                    memoryStore = app.memoryStore,
                                    commitmentStore = app.commitmentStore,
                                    assistantSettings = app.assistantSettings
                                ).message
                            } catch (t: Throwable) {
                                "Restore failed: ${t.message}"
                            }
                            backupNote = msg
                            busyBackup = false
                            refreshAllModelStates()
                        }
                    }
                }

                Text("Backup, Restore & Bulk Import", fontWeight = FontWeight.SemiBold)
                Text(
                    "Save your voiceprint vector + dialect & contact aliases to one JSON file, or bulk-import all models from one folder in a single tap.",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    enabled = !busyBackup,
                    onClick = { folderLauncher.launch(null) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (busyBackup) "Working..." else "Import Models Folder (1-Tap)")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !busyBackup,
                        onClick = { exportBackupLauncher.launch("lili-backup.json") },
                        modifier = Modifier.weight(1f)
                    ) { Text("Export Backup") }
                    OutlinedButton(
                        enabled = !busyBackup,
                        onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Restore Backup") }
                }
                if (backupNote.isNotEmpty()) {
                    Text(backupNote, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Voice Ears (16 kHz PCM + VAD)", fontWeight = FontWeight.SemiBold)
                Text("Running: ${voiceState.isRunning} (${voiceState.status})")
                Text("Active STT: ${voiceState.activeEngine} | RMS: ${formatOne(voiceState.lastRms)}")
                Text(
                    "VAD: ${voiceState.vadMode} (${if (sileroPresent) "silero ready" else "import silero_vad.onnx"}) | DSP: ${voiceState.dspStatus}"
                )
                Text("Mode: ${if (voiceState.wakeRequired) "Wake \"Lili\"" else "Direct (no wake)"}")
                if (voiceState.lastTranscript.isNotEmpty()) {
                    Text("Last Transcript: ${voiceState.lastTranscript}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            quickAliasOpen = !quickAliasOpen
                            quickAliasNote = ""
                        }) { Text(if (quickAliasOpen) "Close Fix" else "Fix last heard") }
                    }
                    if (quickAliasOpen) {
                        OutlinedTextField(
                            value = quickAliasTarget,
                            onValueChange = { quickAliasTarget = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("What did you actually mean? (e.g. turn on flashlight)") },
                            singleLine = true
                        )
                        Button(onClick = {
                            val heard = voiceState.lastTranscript.trim()
                            val intended = quickAliasTarget.trim()
                            if (heard.isNotEmpty() && intended.isNotEmpty()) {
                                dialectNormalizer.learnAlias(heard, intended)
                                savedAliases = dialectNormalizer.listAliases()
                                quickAliasNote = "Saved: \"$heard\" -> \"$intended\""
                                quickAliasTarget = ""
                                quickAliasOpen = false
                            }
                        }) { Text("Save Alias") }
                    }
                    if (quickAliasNote.isNotEmpty()) {
                        Text(quickAliasNote, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (
                    voiceState.lastNormalizedTranscript.isNotEmpty() &&
                    voiceState.lastNormalizedTranscript != voiceState.lastTranscript
                ) {
                    Text("Normalized: ${voiceState.lastNormalizedTranscript}")
                }
                if (voiceState.lastError != null) {
                    Text("Voice Error: ${voiceState.lastError}")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onStartVoice) { Text("Start Voice") }
                    OutlinedButton(onClick = onStopVoice) { Text("Stop Voice") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { VoiceForegroundService.setWakeRequired(true) }) {
                        Text(if (voiceState.wakeRequired) "Wake: \"Lili\" ✓" else "Wake: \"Lili\"")
                    }
                    OutlinedButton(onClick = { VoiceForegroundService.setWakeRequired(false) }) {
                        Text(if (!voiceState.wakeRequired) "Direct ✓" else "Direct")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val next = !voiceState.pocketLazyMode
                        JarvisApp.instance.assistantSettings.setPocketLazyMode(next)
                        VoiceForegroundService.setPocketLazyMode(next)
                    }) {
                        Text(if (voiceState.pocketLazyMode) "Pocket / Lazy Mode: ON ✓" else "Pocket / Lazy Mode: OFF")
                    }
                }
                Text(
                    "Pocket Mode listens lazily for OWNER promises (>3 words) to log commitments without executing commands.",
                    style = MaterialTheme.typography.labelSmall
                )
                val uiContext = androidx.compose.ui.platform.LocalContext.current
                Text("Mic DSP (Natural Speech vs Noisy Outdoors):", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        VoiceForegroundService.setDspBoost(false)
                        if (voiceState.isRunning) {
                            val restart = Intent(uiContext, VoiceForegroundService::class.java).apply {
                                action = VoiceForegroundService.ACTION_RESTART_DSP
                            }
                            ContextCompat.startForegroundService(uiContext, restart)
                        }
                    }) {
                        Text(if (!voiceState.dspBoostEnabled) "Clean ✓" else "Clean")
                    }
                    OutlinedButton(onClick = {
                        VoiceForegroundService.setDspBoost(true)
                        if (voiceState.isRunning) {
                            val restart = Intent(uiContext, VoiceForegroundService::class.java).apply {
                                action = VoiceForegroundService.ACTION_RESTART_DSP
                            }
                            ContextCompat.startForegroundService(uiContext, restart)
                        }
                    }) {
                        Text(if (voiceState.dspBoostEnabled) "Boost ✓" else "Boost")
                    }
                }
                Text("STT Backend & Whisper Mode:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        useWhisper = true
                        onSetUseWhisper(true)
                    }) { Text(if (useWhisper) "Whisper ✓" else "Whisper") }
                    OutlinedButton(onClick = {
                        useWhisper = false
                        onSetUseWhisper(false)
                    }) { Text(if (!useWhisper) "Whistle ✓" else "Whistle") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        whisperMode = WhisperMode.ENGLISH
                        onSetWhisperMode(WhisperMode.ENGLISH)
                    }) { Text(if (whisperMode == WhisperMode.ENGLISH) "EN ✓" else "EN") }
                    OutlinedButton(onClick = {
                        whisperMode = WhisperMode.AUTO_TRANSLATE
                        onSetWhisperMode(WhisperMode.AUTO_TRANSLATE)
                    }) { Text(if (whisperMode == WhisperMode.AUTO_TRANSLATE) "Auto→EN ✓" else "Auto→EN") }
                    OutlinedButton(onClick = onUnloadWhisper) { Text("Unload") }
                }
                Text(
                    "Whisper Tiers: $whisperTierSummary | Active: ${whisperEngine.activeTier?.label ?: whisperLabel} (${whisperEngine.lastSwitchReason})",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (tierPolicy in com.jarvis.core.audio.WhisperTierPolicy.entries) {
                        OutlinedButton(onClick = {
                            whisperPolicy = tierPolicy
                            whisperEngine.policy = tierPolicy
                        }) {
                            Text(if (whisperPolicy == tierPolicy) "${tierPolicy.label} ✓" else tierPolicy.label)
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val bubbleCtx = androidx.compose.ui.platform.LocalContext.current
                val bubbleOn by com.jarvis.core.service.FloatingBubbleService.isVisible.collectAsState()
                var overlayTick by remember { mutableStateOf(0) }
                val canOverlay = remember(overlayTick) { Settings.canDrawOverlays(bubbleCtx) }
                Text("Floating Bubble (Focus Mode)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Overlay: ${if (canOverlay) "GRANTED" else "NEEDED"} | " +
                        "Bubble: ${if (bubbleOn) "SHOWN" else "HIDDEN"} | " +
                        "Focus Mic: ${if (voiceState.focusRecording) "RECORDING ●" else "READY"}"
                )
                Text(
                    "Hold to speak naturally (release = instant decode) or quick-tap to toggle. Bypasses wake word and VAD silence cutoffs.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!canOverlay) {
                        Button(onClick = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${bubbleCtx.packageName}")
                            )
                            bubbleCtx.startActivity(intent)
                        }) { Text("Grant Overlay") }
                        OutlinedButton(onClick = { overlayTick++ }) { Text("Refresh") }
                    } else {
                        Button(onClick = {
                            val intent = Intent(bubbleCtx, com.jarvis.core.service.FloatingBubbleService::class.java).apply {
                                action = if (bubbleOn) {
                                    com.jarvis.core.service.FloatingBubbleService.ACTION_HIDE
                                } else {
                                    com.jarvis.core.service.FloatingBubbleService.ACTION_SHOW
                                }
                            }
                            bubbleCtx.startService(intent)
                        }) { Text(if (bubbleOn) "Hide Bubble" else "Show Bubble") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val verifier = VoiceForegroundService.speakerVerifier
                val stored = remember(
                    voiceState.speakerStatus,
                    voiceState.speakerEnrollRemaining,
                    voiceState.speakerLockEnabled,
                    speakerStored
                ) {
                    verifier?.stored() ?: speakerStored
                }
                val threshold = stored?.threshold ?: 0.60
                val enrolled = stored?.isEnrolled == true
                val lockOn = stored?.enabled == true
                Text("Voiceprint Lock (Only My Voice)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Model: ${if (speakerModelName != "none") "READY ($speakerModelName)" else "MISSING (import wespeaker .onnx)"}"
                )
                Text(
                    "Voiceprint: ${if (enrolled) "Enrolled (${stored!!.sampleCount} clips)" else "Not enrolled"} | " +
                        "Lock: ${if (lockOn) "ON" else "OFF"}"
                )
                Text("Status: ${voiceState.speakerStatus}" +
                    if (voiceState.speakerEnrollRemaining > 0) " (${voiceState.speakerEnrollRemaining} clips left)" else ""
                )
                if (speakerNote.isNotEmpty()) {
                    Text(speakerNote, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val started = verifier?.startEnrollment(3) == true
                        VoiceForegroundService.refreshSpeakerStatus()
                        speakerStored = verifier?.stored()
                        speakerNote = if (started) {
                            "Speak 3 short phrases aloud (Voice Ears must be running)."
                        } else {
                            verifier?.lastError ?: "Could not start enrollment."
                        }
                    }) {
                        Text(if (voiceState.speakerEnrollRemaining > 0) "Enrolling..." else "Enroll (3 clips)")
                    }
                    OutlinedButton(onClick = {
                        speakerStored = verifier?.clearVoiceprint()
                        VoiceForegroundService.refreshSpeakerStatus()
                        speakerNote = "Voiceprint cleared."
                    }) { Text("Clear") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val next = !lockOn
                        speakerStored = verifier?.setLockEnabled(next)
                        VoiceForegroundService.refreshSpeakerStatus()
                        speakerNote = if (next && speakerStored?.enabled != true) {
                            "Enroll your voice first before turning Lock ON."
                        } else {
                            ""
                        }
                    }) { Text(if (lockOn) "Lock: ON ✓" else "Lock: OFF") }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    OutlinedButton(onClick = {
                        speakerStored = verifier?.setThreshold(threshold - 0.05)
                    }) { Text("-") }
                    Text("Thr: ${"%.2f".format(java.util.Locale.US, threshold)}")
                    OutlinedButton(onClick = {
                        speakerStored = verifier?.setThreshold(threshold + 0.05)
                    }) { Text("+") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Agent Loop (Needle 3 -> Hands)", fontWeight = FontWeight.SemiBold)
                Text("Decision: ${agentState.lastDecision}")
                if (agentState.lastNormalizedCommand.isNotEmpty()) {
                    Text("Command: ${agentState.lastNormalizedCommand}", style = MaterialTheme.typography.bodySmall)
                }
                if (agentState.lastActionResult.isNotEmpty()) {
                    Text("Result: ${agentState.lastActionResult}", style = MaterialTheme.typography.bodySmall)
                }
                if (agentState.lastRouteRaw.isNotEmpty()) {
                    Text(
                        "Raw Needle: ${agentState.lastRouteRaw.take(220)}",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                val prompt = agentState.pendingPrompt
                if (prompt != null) {
                    Text("Confirm: $prompt", fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onConfirmPending) { Text("Confirm (Yes)") }
                        OutlinedButton(onClick = onCancelPending) { Text("Cancel (No)") }
                    }
                }
                OutlinedTextField(
                    value = testCommand,
                    onValueChange = { testCommand = it },
                    label = { Text("Test command (e.g. torch on kar, scroll down)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val trimmed = testCommand.trim()
                        if (trimmed.isNotEmpty()) {
                            onRunCommand(trimmed)
                            testCommand = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Run Command")
                }
                if (agentState.history.isNotEmpty()) {
                    Text("Recent Actions:", style = MaterialTheme.typography.labelMedium)
                    agentState.history.take(4).forEach { entry ->
                        Text("• $entry", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Vision Eyes (Mirage 2-bit)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Active: ${visionState.isActive} | Analyzing: ${visionState.isAnalyzing}"
                )
                if (visionState.lastSummary.isNotEmpty()) {
                    Text("Last Scene: ${visionState.lastSummary}", style = MaterialTheme.typography.bodySmall)
                }
                if (visionState.lastResultJson.isNotEmpty()) {
                    Text(
                        "Raw Mirage: ${visionState.lastResultJson.take(220)}",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                if (visionState.lastError != null) {
                    Text("Vision Error: ${visionState.lastError}", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = visionQuery,
                    onValueChange = { visionQuery = it },
                    label = { Text("Vision query") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onInspectOnce(visionQuery) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Inspect Once (Auto-Release Camera)")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onStartVision(visionQuery) }) { Text("Start Live") }
                    OutlinedButton(onClick = onStopVision) { Text("Stop Vision") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Hands (Accessibility + PackageGuard)", fontWeight = FontWeight.SemiBold)
                Text("Connected: ${a11yState.connected}")
                Text("Active Package: ${a11yState.activePackage.ifEmpty { "none" }}")
                Text("Blocked by Guard: ${a11yState.blockedByGuard}")
                Text("Pruned Nodes: ${a11yState.prunedNodeCount} (~${a11yState.estimatedTokens} / 1024 tok)")
                OutlinedButton(onClick = onOpenAccessibilitySettings) {
                    Text("Open Accessibility Settings")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val inboxCtx = androidx.compose.ui.platform.LocalContext.current
                val inboxStore = JarvisApp.instance.inboxStore
                val drafts by inboxStore.drafts.collectAsState()
                val vipCfg by inboxStore.vipConfig.collectAsState()
                val inboxNote by inboxStore.lastEventNote.collectAsState()
                var notifTick by remember { mutableStateOf(0) }
                val notifGranted = remember(notifTick) {
                    com.jarvis.core.service.LiliNotificationListenerService.isPermissionGranted(inboxCtx)
                }
                var vipInput by remember { mutableStateOf("") }

                Text("Smart Inbox & Quick Reply", fontWeight = FontWeight.SemiBold)
                Text(
                    "Notification Access: ${if (notifGranted) "GRANTED" else "NEEDED"} | Pending Drafts: ${drafts.size}"
                )
                Text(
                    "Reads WhatsApp/Telegram/Signal/SMS/Instagram notifications locally (skips banks, UPI & OTPs). Approve replies via notification, home-screen widget, or below.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!notifGranted) {
                        Button(onClick = {
                            inboxCtx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }) { Text("Enable Access") }
                    }
                    OutlinedButton(onClick = { notifTick++ }) { Text("Refresh") }
                }
                if (inboxNote.isNotEmpty()) {
                    Text(inboxNote, style = MaterialTheme.typography.bodySmall)
                }
                drafts.take(5).forEach { d ->
                    var editedReply by remember(d.id, d.draftReply) { mutableStateOf(d.draftReply) }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            "${if (d.isVip) "★ VIP • " else ""}${d.sender} (${d.appLabel}): \"${d.incomingText}\"",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        OutlinedTextField(
                            value = editedReply,
                            onValueChange = {
                                editedReply = it
                                inboxStore.updateDraftText(d.id, it)
                            },
                            label = { Text("Draft reply") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = d.canDirectReply,
                                onClick = {
                                    inboxCtx.sendBroadcast(
                                        Intent(inboxCtx, com.jarvis.core.service.DraftActionReceiver::class.java).apply {
                                            action = com.jarvis.core.service.ReplyNotificationHelper.ACTION_SEND_DRAFT
                                            putExtra(com.jarvis.core.service.ReplyNotificationHelper.EXTRA_DRAFT_ID, d.id)
                                        }
                                    )
                                }
                            ) { Text("Send") }
                            OutlinedButton(onClick = {
                                inboxCtx.sendBroadcast(
                                    Intent(inboxCtx, com.jarvis.core.service.DraftActionReceiver::class.java).apply {
                                        action = com.jarvis.core.service.ReplyNotificationHelper.ACTION_DENY_DRAFT
                                        putExtra(com.jarvis.core.service.ReplyNotificationHelper.EXTRA_DRAFT_ID, d.id)
                                    }
                                )
                            }) { Text("Deny") }
                        }
                    }
                }
                Text(
                    "VIP Unreplied Reminders (Timeout: ${vipCfg.timeoutMinutes} min)",
                    style = MaterialTheme.typography.labelMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (mins in com.jarvis.core.notifications.VipConfig.ALLOWED_TIMEOUTS) {
                        OutlinedButton(onClick = { inboxStore.setVipTimeout(mins) }) {
                            Text(if (vipCfg.timeoutMinutes == mins) "${mins}m ✓" else "${mins}m")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = vipInput,
                        onValueChange = { vipInput = it },
                        label = { Text("Add VIP name (e.g. Mumma)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        inboxStore.addVip(vipInput)
                        vipInput = ""
                    }) { Text("Add") }
                }
                if (vipCfg.contacts.isNotEmpty()) {
                    vipCfg.contacts.forEach { name ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("★ $name", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = { inboxStore.removeVip(name) }) { Text("Del") }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val app = JarvisApp.instance
                val onlineCfg = app.onlineConfig
                val onlineClient = app.onlineMcpClient
                val onlineOn by onlineCfg.onlineEnabled.collectAsState()
                val wsCfg by onlineCfg.workspaceConfig.collectAsState()
                val pendingReq by onlineClient.pendingRequest.collectAsState()
                val lastOnlineRes by onlineClient.lastResult.collectAsState()

                var queryOrUrl by remember { mutableStateOf("") }
                var busyOnline by remember { mutableStateOf(false) }
                var showWsConfig by remember { mutableStateOf(false) }
                var wsClientId by remember(wsCfg.oauthClientId) { mutableStateOf(wsCfg.oauthClientId) }
                var wsEndpoint by remember(wsCfg.mcpEndpointUrl) { mutableStateOf(wsCfg.mcpEndpointUrl) }

                Text("Online MCP (Approval-Gated)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Pure HttpURLConnection • HTTPS-only • Zero OkHttp/Retrofit/analytics. Never sends voiceprint, inbox, or Vault data.",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    onClick = {
                        if (onlineOn) onlineClient.denyPending()
                        onlineCfg.setOnlineEnabled(!onlineOn)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (onlineOn) "Online Mode: ON (Tap to Disable)" else "Online Mode: OFF (Default)")
                }

                OutlinedTextField(
                    value = queryOrUrl,
                    onValueChange = { queryOrUrl = it },
                    label = { Text("Search query or https:// URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = queryOrUrl.isNotBlank(),
                        onClick = {
                            onlineClient.requestApproval(
                                com.jarvis.core.online.OnlineMcpPolicy.createSearchRequest(queryOrUrl)
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Web Search") }
                    OutlinedButton(
                        enabled = queryOrUrl.isNotBlank(),
                        onClick = {
                            onlineClient.requestApproval(
                                com.jarvis.core.online.OnlineMcpPolicy.createFetchRequest(queryOrUrl)
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Fetch URL") }
                }

                val pending = pendingReq
                if (pending != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Approve Outgoing Request?", fontWeight = FontWeight.SemiBold)
                        Text("Action: ${pending.displayTarget}", style = MaterialTheme.typography.bodySmall)
                        Text("Method: ${pending.method}", style = MaterialTheme.typography.bodySmall)
                        Text("URL: ${pending.url}", style = MaterialTheme.typography.labelSmall)
                        if (pending.payloadPreview.isNotEmpty()) {
                            Text("Payload: ${pending.payloadPreview}", style = MaterialTheme.typography.labelSmall)
                        }
                        Text("Attached Data: ${pending.attachedContextSummary}", style = MaterialTheme.typography.labelSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !busyOnline,
                                onClick = {
                                    busyOnline = true
                                    app.agentScope.launch {
                                        onlineClient.approveAndExecute(pending.id)
                                        busyOnline = false
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text(if (busyOnline) "Running..." else "Approve") }
                            OutlinedButton(
                                onClick = { onlineClient.denyPending() },
                                modifier = Modifier.weight(1f)
                            ) { Text("Deny") }
                        }
                    }
                }

                val res = lastOnlineRes
                if (res != null) {
                    Text(
                        "${if (res.ok) "✓" else "⚠"} ${res.summary}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    if (res.body.isNotBlank()) {
                        Text(res.body.take(800), style = MaterialTheme.typography.bodySmall)
                    }
                }

                OutlinedButton(
                    onClick = { showWsConfig = !showWsConfig },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (showWsConfig) "Hide Google Workspace Config"
                        else "Google Workspace MCP Config (${if (wsCfg.isConfigured) "Set" else "Unset"})"
                    )
                }
                if (showWsConfig) {
                    Text(
                        "No secrets hardcoded. Paste your own OAuth Client ID and HTTPS MCP endpoint:",
                        style = MaterialTheme.typography.labelSmall
                    )
                    OutlinedTextField(
                        value = wsClientId,
                        onValueChange = { wsClientId = it },
                        label = { Text("OAuth Client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = wsEndpoint,
                        onValueChange = { wsEndpoint = it },
                        label = { Text("HTTPS MCP Endpoint URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onlineCfg.saveWorkspaceConfig(wsClientId, wsEndpoint) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Save Config") }
                        OutlinedButton(
                            onClick = {
                                onlineCfg.clearWorkspaceConfig()
                                wsClientId = ""
                                wsEndpoint = ""
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Clear") }
                    }
                    OutlinedButton(
                        enabled = wsCfg.isConfigured,
                        onClick = {
                            onlineClient.requestApproval(
                                com.jarvis.core.online.OnlineMcpPolicy.createWorkspaceRequest(
                                    actionName = "list_recent_docs",
                                    endpointUrl = wsCfg.mcpEndpointUrl,
                                    argsPreview = "{}"
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Test Workspace Approval Gate") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val app = JarvisApp.instance
                val vaultCtx = androidx.compose.ui.platform.LocalContext.current
                val notes by app.notesStore.notes.collectAsState()
                val memories by app.memoryStore.memories.collectAsState()
                val commitments by app.commitmentStore.commitments.collectAsState()
                var noteInput by remember { mutableStateOf("") }
                var memKey by remember { mutableStateOf("") }
                var memValue by remember { mutableStateOf("") }
                var vaultTab by remember { mutableStateOf(0) } // 0=Commitments, 1=Notes, 2=Memory

                Text("Local MCP Vault (Offline)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Tools: ${app.localMcpRegistry.tools.size} local • Commitments: ${commitments.count { it.status == com.jarvis.core.vault.CommitmentStatus.PENDING }} pending • Notes: ${notes.size} • Memory: ${memories.size}",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { vaultTab = 0 }, modifier = Modifier.weight(1f)) {
                        Text(if (vaultTab == 0) "Tasks ✓" else "Tasks")
                    }
                    OutlinedButton(onClick = { vaultTab = 1 }, modifier = Modifier.weight(1f)) {
                        Text(if (vaultTab == 1) "Notes ✓" else "Notes")
                    }
                    OutlinedButton(onClick = { vaultTab = 2 }, modifier = Modifier.weight(1f)) {
                        Text(if (vaultTab == 2) "Memory ✓" else "Memory")
                    }
                }

                when (vaultTab) {
                    0 -> {
                        val visible = commitments.filterNot { it.status == com.jarvis.core.vault.CommitmentStatus.DISMISSED }.take(6)
                        if (visible.isEmpty()) {
                            Text("No commitments yet. Enable Pocket Mode or save from Dictate.", style = MaterialTheme.typography.bodySmall)
                        } else {
                            visible.forEach { item ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "[${item.status.name}] ${item.title}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    val dueText = item.dueEpochMs?.let {
                                        java.text.SimpleDateFormat("EEE d MMM, HH:mm", Locale.US).format(java.util.Date(it))
                                    } ?: "No specific time parsed"
                                    Text("$dueText • speaker=${item.speakerLabel}", style = MaterialTheme.typography.labelSmall)
                                    if (item.status == com.jarvis.core.vault.CommitmentStatus.PENDING) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Button(onClick = {
                                                val ok = com.jarvis.core.vault.AndroidCalendarHelper.openCalendarEvent(
                                                    context = vaultCtx,
                                                    title = item.title,
                                                    startEpochMs = item.dueEpochMs,
                                                    description = item.sourceText
                                                )
                                                if (ok) {
                                                    app.commitmentStore.updateStatus(
                                                        item.id,
                                                        com.jarvis.core.vault.CommitmentStatus.ADDED
                                                    )
                                                }
                                            }) { Text("Add to Calendar") }
                                            OutlinedButton(onClick = {
                                                app.commitmentStore.updateStatus(
                                                    item.id,
                                                    com.jarvis.core.vault.CommitmentStatus.DISMISSED
                                                )
                                            }) { Text("Dismiss") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = noteInput,
                                onValueChange = { noteInput = it },
                                label = { Text("Add encrypted note") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(onClick = {
                                app.notesStore.add(noteInput)
                                noteInput = ""
                            }) { Text("Save") }
                        }
                        notes.take(6).forEach { n ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("• ${n.content.take(90)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                OutlinedButton(onClick = { app.notesStore.delete(n.id) }) { Text("Del") }
                            }
                        }
                    }
                    2 -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = memKey,
                                onValueChange = { memKey = it },
                                label = { Text("Key (e.g. home)") },
                                singleLine = true,
                                modifier = Modifier.weight(0.42f)
                            )
                            OutlinedTextField(
                                value = memValue,
                                onValueChange = { memValue = it },
                                label = { Text("Fact/pref") },
                                singleLine = true,
                                modifier = Modifier.weight(0.58f)
                            )
                        }
                        Button(
                            onClick = {
                                app.memoryStore.remember(memKey, memValue)
                                memKey = ""
                                memValue = ""
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Remember Offline") }
                        memories.take(6).forEach { m ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "• ${m.key}: ${m.value}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(onClick = { app.memoryStore.delete(m.id) }) { Text("Del") }
                            }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val app = JarvisApp.instance
                val deepBrain = app.liteRtEngine
                val brainState by deepBrain.state.collectAsState()
                var chatInput by remember { mutableStateOf("") }
                var speakReplies by remember { mutableStateOf(true) }
                var cleanedIntent by remember { mutableStateOf("") }
                var cleanedAnswer by remember { mutableStateOf("") }

                Text("Deep Brain Chat & Analysis (LiteRT-LM)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Model: ${brainState.modelFileName}" +
                        if (brainState.isModelPresent) " (${deepBrain.formatSize(brainState.modelSizeMb)})" else " (import .litertlm)"
                )
                Text("Status: ${brainState.status} | Loaded: ${brainState.isLoaded}")
                if (brainState.lastError != null) {
                    Text("Note: ${brainState.lastError}", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = chatInput,
                    onValueChange = { chatInput = it },
                    label = { Text("Ask Lili, analyze, or paste messy text") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !brainState.isBusy && chatInput.isNotBlank(),
                        onClick = {
                            val prompt = chatInput.trim()
                            chatInput = ""
                            app.agentScope.launch {
                                val reply = deepBrain.chat(prompt)
                                if (speakReplies &&
                                    app.ttsEngine.getAvailability() == TtsAvailability.READY &&
                                    reply.isNotBlank() &&
                                    !reply.startsWith("Deep Brain error:")
                                ) {
                                    app.ttsEngine.speak(reply)
                                }
                            }
                        }
                    ) { Text(if (brainState.isBusy) "..." else "Ask") }
                    OutlinedButton(
                        enabled = !brainState.isBusy && voiceState.lastTranscript.isNotBlank(),
                        onClick = {
                            val raw = voiceState.lastTranscript
                            val activePkg = a11yState.activePackage
                            app.agentScope.launch {
                                val res = deepBrain.cleanAndInterpret(raw, activePkg)
                                cleanedIntent = res.intent
                                cleanedAnswer = res.answer
                                if (speakReplies &&
                                    app.ttsEngine.getAvailability() == TtsAvailability.READY &&
                                    res.answer.isNotBlank()
                                ) {
                                    app.ttsEngine.speak(res.answer)
                                }
                            }
                        }
                    ) { Text("Clean Heard") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { speakReplies = !speakReplies }) {
                        Text(if (speakReplies) "Speak: ON ✓" else "Speak: OFF")
                    }
                    OutlinedButton(onClick = { deepBrain.clearChatHistory() }) { Text("Clear Chat") }
                    OutlinedButton(onClick = {
                        app.agentScope.launch { deepBrain.unloadAsync() }
                    }) { Text("Unload") }
                }
                if (cleanedIntent.isNotEmpty() || cleanedAnswer.isNotEmpty()) {
                    Text("Cleaned Intent: $cleanedIntent", style = MaterialTheme.typography.bodySmall)
                    if (cleanedAnswer.isNotEmpty()) {
                        Text("Analysis: $cleanedAnswer", style = MaterialTheme.typography.bodySmall)
                    }
                    if (cleanedIntent.isNotEmpty()) {
                        OutlinedButton(onClick = {
                            val cmd = cleanedIntent
                            app.agentScope.launch {
                                app.agentController.processCommand(cmd)
                            }
                        }) { Text("Run Cleaned Intent") }
                    }
                }
                if (brainState.messages.isNotEmpty()) {
                    brainState.messages.takeLast(6).forEach { (role, text) ->
                        Text(
                            "$role: $text",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Deep Brain & Dialect Memory", fontWeight = FontWeight.SemiBold)
                val fallbackFileExists = File(fallbackState.modelPath).isFile
                Text("Fallback File: ${File(fallbackState.modelPath).name} (present=$fallbackFileExists)")
                Text("Loaded: ${fallbackState.isLoaded} | Status: ${fallbackState.lastStatus}")
                OutlinedButton(onClick = onUnloadFallback, modifier = Modifier.fillMaxWidth()) {
                    Text("Unload Fallback & Restore Needle 3")
                }
                Text("Learned Dialect Aliases: ${savedAliases.size}", fontWeight = FontWeight.Medium)
                OutlinedTextField(
                    value = aliasPhrase,
                    onValueChange = { aliasPhrase = it },
                    label = { Text("Spoken phrase (e.g. ghar ki light chalu)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = aliasTarget,
                    onValueChange = { aliasTarget = it },
                    label = { Text("English command (e.g. turn on flashlight)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val phrase = aliasPhrase.trim()
                        val target = aliasTarget.trim()
                        if (phrase.isNotEmpty() && target.isNotEmpty()) {
                            dialectNormalizer.learnAlias(phrase, target)
                            savedAliases = dialectNormalizer.listAliases()
                            aliasPhrase = ""
                            aliasTarget = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Alias Offline")
                }
                if (savedAliases.isNotEmpty()) {
                    savedAliases.entries.take(5).forEach { (phrase, target) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "• \"$phrase\" → \"$target\"",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    dialectNormalizer.forgetAlias(phrase)
                                    savedAliases = dialectNormalizer.listAliases()
                                }
                            ) {
                                Text("Del")
                            }
                        }
                    }
                }
                val contactAliases = JarvisApp.instance.contactAliases
                var contactSpoken by remember { mutableStateOf("") }
                var contactActual by remember { mutableStateOf("") }
                var savedContacts by remember { mutableStateOf(contactAliases.listAll()) }
                Text("Contact Name Aliases: ${savedContacts.size}", fontWeight = FontWeight.Medium)
                OutlinedTextField(
                    value = contactSpoken,
                    onValueChange = { contactSpoken = it },
                    label = { Text("Heard name (e.g. momma)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = contactActual,
                    onValueChange = { contactActual = it },
                    label = { Text("WhatsApp chat name (e.g. Mumma)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        val s = contactSpoken.trim()
                        val a = contactActual.trim()
                        if (s.isNotEmpty() && a.isNotEmpty()) {
                            contactAliases.learn(s, a)
                            savedContacts = contactAliases.listAll()
                            contactSpoken = ""
                            contactActual = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save Contact Alias") }
                savedContacts.entries.take(5).forEach { (spoken, actual) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "• \"$spoken\" → \"$actual\"",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = {
                            contactAliases.forget(spoken)
                            savedContacts = contactAliases.listAll()
                        }) { Text("Del") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Device Memory (8 GB Budget)", fontWeight = FontWeight.SemiBold)
                Text("System RAM: ${memory.availableSystemMb} MB free / ${memory.totalSystemMb} MB total")
                Text("Native RSS: ${formatOne(memory.nativeRssMb)} MB (target < 200 MB resident)")
                Text("Low Memory: ${memory.isLowMemory} | Safe for Fallback LLM: ${memory.canLoadFallbackModel()}")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRequestPermissions, modifier = Modifier.weight(1f)) {
                Text("Grant Perms")
            }
            Button(
                onClick = {
                    memoryMonitor.refresh()
                    engineStatus = NativeBridge.readStatus()
                    initResult = NativeBridge.initializeModels(modelsDirPath)
                    ttsStatus = ttsAvailabilityProvider()
                    ttsMissing = ttsMissingProvider()
                    whisperStatus = whisperEngine.checkAvailability().name
                    whisperLabel = whisperEngine.activeModelLabel()
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Re-Check State")
            }
        }
    }
}

private fun formatOne(value: Double): String {
    return if (value < 0.0) "N/A" else String.format(Locale.US, "%.1f", value)
}
