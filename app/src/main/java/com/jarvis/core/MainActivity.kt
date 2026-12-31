package com.jarvis.core

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.jarvis.core.agent.AgentLoopController
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.FallbackLlmManager
import com.jarvis.core.audio.SttAvailability
import com.jarvis.core.audio.TtsAvailability
import com.jarvis.core.audio.WhisperMode
import com.jarvis.core.audio.WhisperSttEngine
import com.jarvis.core.audio.WhisperTierPolicy
import com.jarvis.core.memory.MemoryMonitor
import com.jarvis.core.native.ModelInitResult
import com.jarvis.core.native.NativeBridge
import com.jarvis.core.notifications.VipConfig
import com.jarvis.core.online.OnlineMcpPolicy
import com.jarvis.core.service.DraftActionReceiver
import com.jarvis.core.service.FloatingBubbleService
import com.jarvis.core.service.JarvisAccessibilityService
import com.jarvis.core.service.LiliNotificationListenerService
import com.jarvis.core.service.ReplyNotificationHelper
import com.jarvis.core.service.VoiceForegroundService
import com.jarvis.core.storage.AssistantSettings
import com.jarvis.core.storage.FolderModelImporter
import com.jarvis.core.storage.ModelImporter
import com.jarvis.core.storage.ModelPaths
import com.jarvis.core.storage.PersonaPreset
import com.jarvis.core.storage.SetupBackupManager
import com.jarvis.core.ui.AppHealthHelper
import com.jarvis.core.ui.components.LiliCard
import com.jarvis.core.ui.components.LiliChipButton
import com.jarvis.core.ui.components.LiliNavIcon
import com.jarvis.core.ui.components.LiliPinLockOverlay
import com.jarvis.core.ui.components.LiliPrimaryButton
import com.jarvis.core.ui.components.LiliTab
import com.jarvis.core.ui.components.StatusPill
import com.jarvis.core.ui.components.VisualizerMode
import com.jarvis.core.ui.components.VoiceWaveformVisualizer
import com.jarvis.core.ui.theme.LiliColors
import com.jarvis.core.ui.theme.LiliTheme
import com.jarvis.core.vault.AndroidCalendarHelper
import com.jarvis.core.vault.CommitmentStatus
import com.jarvis.core.vision.MirageController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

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

    private val deviceCredentialLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            JarvisApp.instance.appLockStore.unlockWithDeviceCredential()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = JarvisApp.instance
        app.mirageController.attachLifecycleOwner(this)

        setContent {
            LiliTheme {
                val lockState by app.appLockStore.state.collectAsState()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(LiliColors.Background)
                        .systemBarsPadding()
                ) {
                    if (lockState.isLocked) {
                        LiliPinLockOverlay(
                            appLockStore = app.appLockStore,
                            hasPin = lockState.hasPin,
                            allowDeviceCredential = lockState.allowDeviceCredential,
                            onRequestDeviceUnlock = { launchDeviceCredentialUnlock() }
                        )
                    } else {
                        LiliMainShell(
                            modelsDirPath = modelsDir.absolutePath,
                            memoryMonitor = app.memoryMonitor,
                            agentController = app.agentController,
                            mirageController = app.mirageController,
                            fallbackManager = app.fallbackManager,
                            dialectNormalizer = app.dialectNormalizer,
                            whisperEngine = app.whisperEngine,
                            initialUseWhisper = app.useWhisperWhenReady,
                            onSetUseWhisper = { enabled ->
                                app.useWhisperWhenReady = enabled
                                if (!enabled) app.whisperEngine.release()
                            },
                            onSetWhisperMode = { mode -> app.setWhisperMode(mode) },
                            onUnloadWhisper = {
                                app.agentScope.launch {
                                    app.whisperEngine.release()
                                    app.memoryMonitor.refresh()
                                }
                            },
                            onUnloadFallback = {
                                app.agentScope.launch {
                                    app.fallbackManager.unloadNow()
                                    app.memoryMonitor.refresh()
                                }
                            },
                            ttsAvailabilityProvider = { app.ttsEngine.checkAvailability().name },
                            ttsMissingProvider = { app.ttsEngine.missingItems() },
                            ttsLastErrorProvider = { app.ttsEngine.lastError },
                            onTestSpeak = { onDone ->
                                onDone("Speaking test phrase offline...")
                                app.agentScope.launch {
                                    val ok = app.ttsEngine.speak("Hello, Lili is ready offline.")
                                    val msg = if (ok) {
                                        "Kokoro TTS playback finished."
                                    } else {
                                        app.ttsEngine.lastError ?: "Kokoro TTS unavailable (${app.ttsEngine.getAvailability().name})."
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
                                        app.mirageController.inspectOnce(query, this@MainActivity)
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
                                    app.mirageController.startSession(this@MainActivity, query)
                                }
                            },
                            onStopVision = {
                                app.agentScope.launch { app.mirageController.closeCameraSession() }
                            },
                            onRunCommand = { cmd ->
                                app.agentScope.launch { app.agentController.processCommand(cmd) }
                            },
                            onConfirmPending = {
                                app.agentScope.launch { app.agentController.confirmPending() }
                            },
                            onCancelPending = {
                                app.agentScope.launch { app.agentController.cancelPending() }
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

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            JarvisApp.instance.appLockStore.onAppBackgrounded()
        }
    }

    override fun onDestroy() {
        JarvisApp.instance.mirageController.detachLifecycleOwner(this)
        super.onDestroy()
    }

    private fun launchDeviceCredentialUnlock() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        @Suppress("DEPRECATION")
        val intent = km.createConfirmDeviceCredentialIntent(
            "Unlock Lili",
            "Confirm your phone PIN, pattern, or biometric to unlock Lili."
        )
        if (intent != null) {
            try {
                deviceCredentialLauncher.launch(intent)
            } catch (_: Throwable) {
                // Ignore if unavailable.
            }
        }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiliMainShell(
    modelsDirPath: String,
    memoryMonitor: MemoryMonitor,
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
    val app = JarvisApp.instance
    val context = LocalContext.current

    val memory by memoryMonitor.snapshot.collectAsState()
    val voiceState by VoiceForegroundService.state.collectAsState()
    val liveRms by VoiceForegroundService.liveRms.collectAsState()
    val a11yState by JarvisAccessibilityService.state.collectAsState()
    val agentState by agentController.state.collectAsState()
    val visionState by mirageController.state.collectAsState()
    val fallbackState by fallbackManager.state.collectAsState()
    val lockState by app.appLockStore.state.collectAsState()
    val onlineOn by app.onlineConfig.onlineEnabled.collectAsState()
    val bubbleOn by FloatingBubbleService.isVisible.collectAsState()
    val drafts by app.inboxStore.drafts.collectAsState()
    val commitments by app.commitmentStore.commitments.collectAsState()

    var selectedTab by remember { mutableStateOf(LiliTab.HOME) }
    var engineStatus by remember { mutableStateOf(NativeBridge.readStatus()) }
    var initResult by remember {
        mutableStateOf(
            ModelInitResult(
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
    var denoiserPresent by remember { mutableStateOf(VoiceForegroundService.gtcrnDenoiser?.isModelPresent() == true) }
    var speakerModelName by remember { mutableStateOf(VoiceForegroundService.speakerVerifier?.activeModelName() ?: "none") }
    var speakerStored by remember { mutableStateOf(VoiceForegroundService.speakerVerifier?.stored()) }
    var speakerNote by remember { mutableStateOf("") }
    var ttsNote by remember { mutableStateOf("") }
    var importNote by remember { mutableStateOf("") }
    var backupNote by remember { mutableStateOf("") }
    var savedAliases by remember { mutableStateOf(dialectNormalizer.listAliases()) }
    var savedContacts by remember { mutableStateOf(app.contactAliases.listAll()) }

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
        VoiceForegroundService.gtcrnDenoiser?.onModelImported()
        denoiserPresent = VoiceForegroundService.gtcrnDenoiser?.isModelPresent() == true
        VoiceForegroundService.refreshDenoiserStatus()
        VoiceForegroundService.speakerVerifier?.onModelImported()
        speakerModelName = VoiceForegroundService.speakerVerifier?.activeModelName() ?: "none"
        speakerStored = VoiceForegroundService.speakerVerifier?.stored()
        VoiceForegroundService.refreshSpeakerStatus()
        app.liteRtEngine.refreshModelInfo()
        savedAliases = dialectNormalizer.listAliases()
        savedContacts = app.contactAliases.listAll()
    }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            NativeBridge.initializeModels(modelsDirPath)
        }
        initResult = loaded
        refreshAllModelStates()
    }

    onRegisterImportCallback { note ->
        importNote = note
        app.ttsEngine.onModelImported()
        app.agentScope.launch {
            initResult = NativeBridge.initializeModels(modelsDirPath)
        }
        refreshAllModelStates()
    }

    Scaffold(
        containerColor = LiliColors.Background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LiliColors.Background)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    voiceState.focusRecording -> LiliColors.Coral
                                    voiceState.ttsSpeaking -> LiliColors.Blue
                                    voiceState.isRunning -> LiliColors.Accent
                                    else -> LiliColors.TextMuted
                                }
                            )
                    )
                    Column {
                        Text("Lili", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = LiliColors.TextPrimary)
                        Text(
                            if (onlineOn) "Online Mode: ON (Approval-Gated)" else "Offline Mode • CACTUS_TELEMETRY=0",
                            fontSize = 11.sp,
                            color = if (onlineOn) LiliColors.Amber else LiliColors.TextMuted
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val pendingCount = drafts.size + commitments.count { it.status == CommitmentStatus.PENDING }
                    if (pendingCount > 0 && selectedTab != LiliTab.INBOX) {
                        StatusPill(
                            text = "$pendingCount",
                            color = LiliColors.Amber,
                            modifier = Modifier.clickable { selectedTab = LiliTab.INBOX }
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(LiliColors.SurfaceElevated)
                            .border(1.dp, LiliColors.Border, RoundedCornerShape(10.dp))
                            .clickable {
                                if (lockState.enabled) {
                                    app.appLockStore.lockNow()
                                } else {
                                    selectedTab = LiliTab.SETTINGS
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            if (lockState.enabled) "Lock" else "PIN Off",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (lockState.enabled) LiliColors.Accent else LiliColors.TextSecondary
                        )
                    }
                }
            }
        },
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LiliColors.NavBar)
                    .border(width = 1.dp, color = LiliColors.Border, shape = RoundedCornerShape(0.dp))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiliTab.entries.forEach { tab ->
                    val active = tab == selectedTab
                    val tint = if (active) LiliColors.Accent else LiliColors.TextMuted
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (active) LiliColors.AccentSoft else Color.Transparent)
                            .clickable { selectedTab = tab }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        LiliNavIcon(tab = tab, tint = tint)
                        Text(
                            text = tab.label,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = tint,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (selectedTab) {
                LiliTab.HOME -> HomeTabContent(
                    voiceState = voiceState,
                    liveRms = liveRms,
                    agentState = agentState,
                    bubbleOn = bubbleOn,
                    dialectNormalizer = dialectNormalizer,
                    onAliasesUpdated = { savedAliases = dialectNormalizer.listAliases() },
                    onStartVoice = onStartVoice,
                    onStopVoice = onStopVoice,
                    onToggleBubble = {
                        if (!Settings.canDrawOverlays(context)) {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                            )
                        } else {
                            context.startService(
                                Intent(context, FloatingBubbleService::class.java).apply {
                                    action = if (bubbleOn) FloatingBubbleService.ACTION_HIDE else FloatingBubbleService.ACTION_SHOW
                                }
                            )
                        }
                    },
                    onOpenDictate = {
                        context.startActivity(
                            Intent(context, DictateActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                        )
                    },
                    onRunCommand = onRunCommand,
                    onConfirmPending = onConfirmPending,
                    onCancelPending = onCancelPending,
                    onStopSpeech = { app.ttsEngine.stop() },
                    onLockPhone = {
                        val svc = JarvisAccessibilityService.instance
                        if (svc != null) svc.performGlobalNavAction("lock_screen")
                        else onOpenAccessibilitySettings()
                    },
                    useWhisper = useWhisper,
                    onSetUseWhisper = { enabled ->
                        useWhisper = enabled
                        onSetUseWhisper(enabled)
                    },
                    whisperMode = whisperMode,
                    onSetWhisperMode = { mode ->
                        whisperMode = mode
                        onSetWhisperMode(mode)
                    }
                )

                LiliTab.INBOX -> InboxAndVaultTabContent(app = app)

                LiliTab.CHAT -> ChatAndOnlineTabContent(app = app, voiceState = voiceState, a11yState = a11yState)

                LiliTab.IMPORT -> ImportAndVisionTabContent(
                    app = app,
                    modelsDirPath = modelsDirPath,
                    initResult = initResult,
                    onInitResult = { initResult = it },
                    ttsStatus = ttsStatus,
                    ttsMissing = ttsMissing,
                    ttsErr = ttsLastErrorProvider(),
                    ttsNote = ttsNote,
                    whisperStatus = whisperStatus,
                    whisperLabel = whisperLabel,
                    whisperTierSummary = whisperTierSummary,
                    whisperPolicy = whisperPolicy,
                    whisperEngine = whisperEngine,
                    onPolicyChange = { whisperPolicy = it; whisperEngine.policy = it },
                    sileroPresent = sileroPresent,
                    denoiserPresent = denoiserPresent,
                    speakerModelName = speakerModelName,
                    importNote = importNote,
                    backupNote = backupNote,
                    onBackupNote = { backupNote = it },
                    dialectNormalizer = dialectNormalizer,
                    onImportModel = onImportModel,
                    onTestSpeak = {
                        onTestSpeak { note ->
                            ttsNote = note
                            ttsStatus = ttsAvailabilityProvider()
                            ttsMissing = ttsMissingProvider()
                        }
                    },
                    onRefreshAll = { refreshAllModelStates() },
                    visionState = visionState,
                    onInspectOnce = onInspectOnce,
                    onStartVision = onStartVision,
                    onStopVision = onStopVision
                )

                LiliTab.SETTINGS -> SettingsTabContent(
                    app = app,
                    voiceState = voiceState,
                    a11yState = a11yState,
                    memory = memory,
                    engineStatus = engineStatus,
                    fallbackState = fallbackState,
                    bubbleOn = bubbleOn,
                    useWhisper = useWhisper,
                    onSetUseWhisper = { enabled -> useWhisper = enabled; onSetUseWhisper(enabled) },
                    whisperMode = whisperMode,
                    onSetWhisperMode = { mode -> whisperMode = mode; onSetWhisperMode(mode) },
                    onUnloadWhisper = onUnloadWhisper,
                    onUnloadFallback = onUnloadFallback,
                    speakerModelName = speakerModelName,
                    speakerStored = speakerStored,
                    onSpeakerStored = { speakerStored = it },
                    speakerNote = speakerNote,
                    onSpeakerNote = { speakerNote = it },
                    dialectNormalizer = dialectNormalizer,
                    savedAliases = savedAliases,
                    onAliasesChange = { savedAliases = it },
                    savedContacts = savedContacts,
                    onContactsChange = { savedContacts = it },
                    onRequestPermissions = onRequestPermissions,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onStartVoice = onStartVoice,
                    onStopVoice = onStopVoice,
                    onRefreshAll = { refreshAllModelStates() }
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun HomeTabContent(
    voiceState: com.jarvis.core.service.VoiceServiceState,
    liveRms: Double,
    agentState: com.jarvis.core.agent.AgentLoopState,
    bubbleOn: Boolean,
    dialectNormalizer: DialectNormalizer,
    onAliasesUpdated: () -> Unit,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onToggleBubble: () -> Unit,
    onOpenDictate: () -> Unit,
    onRunCommand: (String) -> Unit,
    onConfirmPending: () -> Unit,
    onCancelPending: () -> Unit,
    onStopSpeech: () -> Unit,
    onLockPhone: () -> Unit,
    useWhisper: Boolean,
    onSetUseWhisper: (Boolean) -> Unit,
    whisperMode: WhisperMode,
    onSetWhisperMode: (WhisperMode) -> Unit
) {
    var quickAliasOpen by remember { mutableStateOf(false) }
    var quickAliasTarget by remember { mutableStateOf("") }
    var quickAliasNote by remember { mutableStateOf("") }
    var commandInput by remember { mutableStateOf("") }

    val vizMode = when {
        voiceState.focusRecording -> VisualizerMode.RECORDING
        voiceState.ttsSpeaking -> VisualizerMode.SPEAKING
        voiceState.isRunning && voiceState.pocketLazyMode -> VisualizerMode.POCKET
        voiceState.isRunning -> VisualizerMode.LISTENING
        else -> VisualizerMode.STOPPED
    }
    val statusLabel = when (vizMode) {
        VisualizerMode.RECORDING -> "Focus Recording ●"
        VisualizerMode.SPEAKING -> "Speaking..."
        VisualizerMode.POCKET -> "Pocket Mode Active"
        VisualizerMode.LISTENING -> "Listening (${voiceState.activeEngine})"
        VisualizerMode.STOPPED -> "Tap to Start Listening"
    }
    val hintLabel = when (vizMode) {
        VisualizerMode.RECORDING -> "Tap again to stop & execute immediately"
        VisualizerMode.SPEAKING -> "Tap wave to interrupt speech"
        VisualizerMode.POCKET -> "Scanning OWNER promises • Say \"Lili\" for commands"
        VisualizerMode.LISTENING -> if (voiceState.wakeRequired) "Say \"Hey Lili...\" or tap to Focus Record" else "Direct Mode — speak naturally"
        VisualizerMode.STOPPED -> "100% local voice • ${voiceState.vadMode} VAD • DSP ${voiceState.dspStatus}"
    }

    VoiceWaveformVisualizer(
        mode = vizMode,
        liveRms = liveRms,
        statusLabel = statusLabel,
        hintLabel = hintLabel,
        onClick = {
            when {
                voiceState.ttsSpeaking -> onStopSpeech()
                voiceState.focusRecording -> VoiceForegroundService.endFocusCaptureAndDispatch()
                !voiceState.isRunning -> onStartVoice()
                else -> VoiceForegroundService.beginFocusCapture()
            }
        }
    )

    // Primary 2x2 action grid for fast daily driving.
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LiliPrimaryButton(
            text = if (voiceState.isRunning) "Stop Voice" else "Start Voice",
            onClick = { if (voiceState.isRunning) onStopVoice() else onStartVoice() },
            containerColor = if (voiceState.isRunning) LiliColors.Coral else LiliColors.Accent,
            contentColor = if (voiceState.isRunning) Color(0xFF280606) else LiliColors.OnAccent,
            modifier = Modifier.weight(1f).height(46.dp)
        )
        OutlinedButton(
            onClick = onOpenDictate,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).height(46.dp)
        ) { Text("Dictate ⌨") }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            onClick = onToggleBubble,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).height(42.dp)
        ) { Text(if (bubbleOn) "Hide Bubble" else "Show Bubble") }
        OutlinedButton(
            onClick = onLockPhone,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).height(42.dp)
        ) { Text("Lock Phone") }
    }

    // Voice-first quick tuning strip right on Home.
    LiliCard {
        Text("Voice Ears Quick Controls", style = MaterialTheme.typography.labelMedium)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiliChipButton("Wake \"Lili\"", voiceState.wakeRequired, { VoiceForegroundService.setWakeRequired(true) }, Modifier.weight(1f))
            LiliChipButton("Direct", !voiceState.wakeRequired, { VoiceForegroundService.setWakeRequired(false) }, Modifier.weight(1f))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiliChipButton("Whisper", useWhisper, { onSetUseWhisper(true) }, Modifier.weight(1f))
            LiliChipButton("Whistle", !useWhisper, { onSetUseWhisper(false) }, Modifier.weight(1f))
            LiliChipButton("EN", whisperMode == WhisperMode.ENGLISH, { onSetWhisperMode(WhisperMode.ENGLISH) }, Modifier.weight(0.8f))
            LiliChipButton("Auto→EN", whisperMode == WhisperMode.AUTO_TRANSLATE, { onSetWhisperMode(WhisperMode.AUTO_TRANSLATE) }, Modifier.weight(1f))
        }
    }

    // Live transcript + intent understanding trace + Save & Run correction card.
    if (voiceState.lastTranscript.isNotEmpty() || voiceState.lastError != null) {
        LiliCard {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Heard → Understood", style = MaterialTheme.typography.titleMedium)
                StatusPill(text = voiceState.activeEngine, color = LiliColors.Accent)
            }
            if (voiceState.lastTranscript.isNotEmpty()) {
                Text("Heard: \"${voiceState.lastTranscript}\"", style = MaterialTheme.typography.bodyMedium)
            }
            if (voiceState.lastNormalizedTranscript.isNotEmpty() &&
                voiceState.lastNormalizedTranscript != voiceState.lastTranscript
            ) {
                Text("Normalized: ${voiceState.lastNormalizedTranscript}", style = MaterialTheme.typography.bodySmall, color = LiliColors.Accent)
            }
            if (agentState.lastActionResult.isNotEmpty()) {
                Text("Result: ${agentState.lastActionResult}", style = MaterialTheme.typography.bodySmall, color = LiliColors.Emerald)
            }
            if (voiceState.lastError != null) {
                Text("Error: ${voiceState.lastError}", color = LiliColors.Coral, fontSize = 12.sp)
            }
            if (voiceState.lastTranscript.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiliChipButton(
                        text = if (quickAliasOpen) "Close Fix" else "Fix & Teach Lili",
                        selected = quickAliasOpen,
                        onClick = { quickAliasOpen = !quickAliasOpen; quickAliasNote = "" },
                        modifier = Modifier.weight(1f)
                    )
                    LiliChipButton(
                        text = "Re-Run",
                        selected = false,
                        onClick = { onRunCommand(voiceState.lastTranscript) }
                    )
                }
                if (quickAliasOpen) {
                    OutlinedTextField(
                        value = quickAliasTarget,
                        onValueChange = { quickAliasTarget = it },
                        label = { Text("What did you mean? (e.g. open antigravity)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LiliPrimaryButton(
                            text = "Save & Run",
                            enabled = quickAliasTarget.isNotBlank(),
                            onClick = {
                                val heard = voiceState.lastTranscript.trim()
                                val intended = quickAliasTarget.trim()
                                if (heard.isNotEmpty() && intended.isNotEmpty()) {
                                    dialectNormalizer.learnAlias(heard, intended)
                                    onAliasesUpdated()
                                    onRunCommand(intended)
                                    quickAliasNote = "Saved & ran: \"$heard\" → \"$intended\""
                                    quickAliasTarget = ""
                                    quickAliasOpen = false
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        LiliChipButton(
                            text = "Save Only",
                            selected = false,
                            onClick = {
                                val heard = voiceState.lastTranscript.trim()
                                val intended = quickAliasTarget.trim()
                                if (heard.isNotEmpty() && intended.isNotEmpty()) {
                                    dialectNormalizer.learnAlias(heard, intended)
                                    onAliasesUpdated()
                                    quickAliasNote = "Saved: \"$heard\" → \"$intended\""
                                    quickAliasTarget = ""
                                    quickAliasOpen = false
                                }
                            }
                        )
                    }
                }
                if (quickAliasNote.isNotEmpty()) {
                    Text(quickAliasNote, color = LiliColors.Emerald, fontSize = 12.sp)
                }
            }
        }
    }

    // Pending confirmation banner if an action needs approval.
    val prompt = agentState.pendingPrompt
    if (prompt != null) {
        LiliCard(borderColor = LiliColors.Amber) {
            Text("Confirmation Needed", color = LiliColors.Amber, fontWeight = FontWeight.SemiBold)
            Text(prompt, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiliPrimaryButton(text = "Yes (Run)", onClick = onConfirmPending, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onCancelPending, modifier = Modifier.weight(1f)) { Text("No (Cancel)") }
            }
        }
    }

    // Quick typed command runner.
    LiliCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Quick Command", style = MaterialTheme.typography.titleMedium)
            StatusPill(text = agentState.lastDecision, color = LiliColors.Blue)
        }
        OutlinedTextField(
            value = commandInput,
            onValueChange = { commandInput = it },
            label = { Text("e.g. lock phone, turn on flashlight, open WhatsApp") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        LiliPrimaryButton(
            text = "Run Command",
            enabled = commandInput.isNotBlank(),
            onClick = {
                val cmd = commandInput.trim()
                if (cmd.isNotEmpty()) {
                    onRunCommand(cmd)
                    commandInput = ""
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (agentState.lastActionResult.isNotEmpty()) {
            Text(agentState.lastActionResult, style = MaterialTheme.typography.bodySmall)
        }
        if (agentState.history.isNotEmpty()) {
            Text("Recent:", style = MaterialTheme.typography.labelSmall)
            agentState.history.take(3).forEach { entry ->
                Text("• $entry", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun InboxAndVaultTabContent(app: JarvisApp) {
    val inboxCtx = LocalContext.current
    val inboxStore = app.inboxStore
    val drafts by inboxStore.drafts.collectAsState()
    val vipCfg by inboxStore.vipConfig.collectAsState()
    val inboxNote by inboxStore.lastEventNote.collectAsState()
    var notifTick by remember { mutableIntStateOf(0) }
    val notifGranted = remember(notifTick) { LiliNotificationListenerService.isPermissionGranted(inboxCtx) }
    var vipInput by remember { mutableStateOf("") }
    var autoMsgDraft by remember(vipCfg.autoReplyMessage) { mutableStateOf(vipCfg.autoReplyMessage) }
    var aiDraftNote by remember { mutableStateOf("") }

    LiliCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Smart Notification Inbox", style = MaterialTheme.typography.titleMedium)
            StatusPill(
                text = if (notifGranted) "${drafts.size} pending" else "Access Off",
                color = if (notifGranted) LiliColors.Emerald else LiliColors.Amber
            )
        }
        Text(
            "Reads WhatsApp, Telegram, Signal, SMS & Instagram locally (auto-dismisses when opened; skips banks, UPI & OTPs).",
            style = MaterialTheme.typography.bodySmall
        )
        if (!notifGranted) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiliPrimaryButton(
                    text = "Enable Access",
                    onClick = { inboxCtx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                )
                OutlinedButton(onClick = { notifTick++ }) { Text("Refresh") }
            }
        }
        if (inboxNote.isNotEmpty()) {
            Text(inboxNote, color = LiliColors.Emerald, fontSize = 12.sp)
        }
        if (aiDraftNote.isNotEmpty()) {
            Text(aiDraftNote, color = LiliColors.Accent, fontSize = 11.sp)
        }
        if (drafts.size > 10) {
            Text("Showing newest 10 of ${drafts.size} pending replies.", style = MaterialTheme.typography.labelSmall)
        }
        drafts.take(10).forEach { d ->
            var editedReply by remember(d.id, d.draftReply) { mutableStateOf(d.draftReply) }
            val chipOptions = remember(d.id, d.suggestions, d.draftReply) {
                d.suggestions.ifEmpty { listOf(d.draftReply) }.take(3)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(LiliColors.SurfaceElevated)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${if (d.isVip) "★ VIP • " else ""}${d.sender} (${d.appLabel})",
                        fontWeight = FontWeight.SemiBold,
                        color = if (d.isVip) LiliColors.Amber else LiliColors.TextPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    StatusPill(
                        text = d.draftSource,
                        color = if (d.draftSource.contains("Gemma")) LiliColors.Emerald else LiliColors.Accent
                    )
                }
                Text("\"${d.incomingText}\"", style = MaterialTheme.typography.bodySmall)
                if (chipOptions.size > 1) {
                    Text("Suggestions (tap to pick):", style = MaterialTheme.typography.labelSmall)
                    chipOptions.forEach { option ->
                        LiliChipButton(
                            text = if (option.length > 52) option.take(50) + "…" else option,
                            selected = editedReply == option,
                            onClick = {
                                editedReply = option
                                inboxStore.updateDraftText(d.id, option)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                OutlinedTextField(
                    value = editedReply,
                    onValueChange = {
                        editedReply = it
                        inboxStore.updateDraftText(d.id, it)
                    },
                    label = { Text("Reply text") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LiliPrimaryButton(
                        text = "Send",
                        enabled = d.canDirectReply,
                        onClick = {
                            inboxCtx.sendBroadcast(
                                Intent(inboxCtx, DraftActionReceiver::class.java).apply {
                                    action = ReplyNotificationHelper.ACTION_SEND_DRAFT
                                    putExtra(ReplyNotificationHelper.EXTRA_DRAFT_ID, d.id)
                                }
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (app.liteRtEngine.hasModel()) {
                        LiliChipButton(
                            text = "AI Draft",
                            selected = false,
                            onClick = {
                                if (!app.liteRtEngine.state.value.isLoaded) {
                                    aiDraftNote = "Load Gemma 4 E2B in Chat tab first for AI-contextual replies."
                                } else {
                                    aiDraftNote = "Drafting reply for ${d.sender}..."
                                    app.agentScope.launch {
                                        val ai = app.liteRtEngine.draftReplyIfLoaded(d.sender, d.incomingText)
                                        if (!ai.isNullOrBlank()) {
                                            val updated = inboxStore.updateDraftWithAi(d.id, ai)
                                            if (updated != null) {
                                                ReplyNotificationHelper.showDraftNotification(inboxCtx, updated, silent = true)
                                                com.jarvis.core.widget.QuickReplyWidgetProvider.updateAllWidgets(inboxCtx)
                                            }
                                            aiDraftNote = "AI reply ready for ${d.sender}."
                                        } else {
                                            aiDraftNote = "AI draft unavailable right now."
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    LiliChipButton(
                        text = "Dismiss",
                        selected = false,
                        onClick = {
                            inboxCtx.sendBroadcast(
                                Intent(inboxCtx, DraftActionReceiver::class.java).apply {
                                    action = ReplyNotificationHelper.ACTION_DENY_DRAFT
                                    putExtra(ReplyNotificationHelper.EXTRA_DRAFT_ID, d.id)
                                }
                            )
                        },
                        modifier = Modifier.weight(0.9f)
                    )
                }
            }
        }

        val timeoutLabel = if (vipCfg.timeoutMinutes >= 60 && vipCfg.timeoutMinutes % 60 == 0) {
            "${vipCfg.timeoutMinutes / 60}h"
        } else {
            "${vipCfg.timeoutMinutes}m"
        }
        Text("VIP Timeout ($timeoutLabel):", style = MaterialTheme.typography.labelMedium)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (mins in VipConfig.ALLOWED_TIMEOUTS) {
                val chipLbl = if (mins >= 60 && mins % 60 == 0) "${mins / 60}h" else "${mins}m"
                LiliChipButton(
                    text = chipLbl,
                    selected = vipCfg.timeoutMinutes == mins,
                    onClick = { inboxStore.setVipTimeout(mins) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiliChipButton(
                text = if (vipCfg.instantAutoReply) "Instant Auto: ON" else "Instant Auto: OFF",
                selected = vipCfg.instantAutoReply,
                onClick = { inboxStore.setInstantAutoReply(!vipCfg.instantAutoReply) },
                modifier = Modifier.weight(1f)
            )
            LiliChipButton(
                text = if (vipCfg.timeoutAutoSend) "Auto @ $timeoutLabel: ON" else "Auto @ $timeoutLabel: OFF",
                selected = vipCfg.timeoutAutoSend,
                onClick = { inboxStore.setTimeoutAutoSend(!vipCfg.timeoutAutoSend) },
                modifier = Modifier.weight(1f)
            )
        }
        OutlinedTextField(
            value = autoMsgDraft,
            onValueChange = { autoMsgDraft = it },
            label = { Text("VIP auto-reply message") },
            maxLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
        LiliChipButton(
            text = "Save Auto-Reply Message",
            selected = false,
            onClick = {
                inboxStore.setAutoReplyMessage(autoMsgDraft)
                inboxStore.setNote("Saved VIP auto-reply trigger message.")
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = vipInput,
                onValueChange = { vipInput = it },
                label = { Text("Add VIP (e.g. Mumma)") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            LiliPrimaryButton(
                text = "Add",
                onClick = { inboxStore.addVip(vipInput); vipInput = "" }
            )
        }
        vipCfg.contacts.forEach { name ->
            val autoOn = vipCfg.isAutoReplyVip(name)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("★ $name", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                LiliChipButton(
                    text = if (autoOn) "Auto: ON" else "Auto: OFF",
                    selected = autoOn,
                    onClick = { inboxStore.toggleVipAutoReply(name) }
                )
                LiliChipButton(
                    text = "Del",
                    selected = false,
                    onClick = { inboxStore.removeVip(name) }
                )
            }
        }
    }

    // Local MCP Vault card.
    val notes by app.notesStore.notes.collectAsState()
    val memories by app.memoryStore.memories.collectAsState()
    val commitments by app.commitmentStore.commitments.collectAsState()
    var noteInput by remember { mutableStateOf("") }
    var memKey by remember { mutableStateOf("") }
    var memValue by remember { mutableStateOf("") }
    var vaultTab by remember { mutableIntStateOf(0) }

    LiliCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Local MCP Vault", style = MaterialTheme.typography.titleMedium)
            StatusPill(text = "${app.localMcpRegistry.tools.size} tools", color = LiliColors.Accent)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiliChipButton("Tasks", vaultTab == 0, { vaultTab = 0 }, Modifier.weight(1f))
            LiliChipButton("Notes", vaultTab == 1, { vaultTab = 1 }, Modifier.weight(1f))
            LiliChipButton("Memory", vaultTab == 2, { vaultTab = 2 }, Modifier.weight(1f))
        }
        when (vaultTab) {
            0 -> {
                val visible = commitments.filterNot { it.status == CommitmentStatus.DISMISSED }.take(8)
                if (visible.isEmpty()) {
                    Text("No commitments yet. Enable Pocket Mode in Settings or save from Dictate.", style = MaterialTheme.typography.bodySmall)
                } else {
                    visible.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(LiliColors.SurfaceElevated)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("[${item.status.name}] ${item.title}", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            val dueText = item.dueEpochMs?.let {
                                SimpleDateFormat("EEE d MMM, HH:mm", Locale.US).format(Date(it))
                            } ?: "No specific time parsed"
                            Text("$dueText • speaker=${item.speakerLabel}", style = MaterialTheme.typography.labelSmall)
                            if (item.status == CommitmentStatus.PENDING) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    LiliPrimaryButton(
                                        text = "Add to Calendar",
                                        onClick = {
                                            val ok = AndroidCalendarHelper.openCalendarEvent(
                                                inboxCtx, item.title, item.dueEpochMs, description = item.sourceText
                                            )
                                            if (ok) app.commitmentStore.updateStatus(item.id, CommitmentStatus.ADDED)
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedButton(
                                        onClick = { app.commitmentStore.updateStatus(item.id, CommitmentStatus.DISMISSED) }
                                    ) { Text("Dismiss") }
                                }
                            }
                        }
                    }
                }
            }
            1 -> {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = noteInput,
                        onValueChange = { noteInput = it },
                        label = { Text("Add encrypted note") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    LiliPrimaryButton(text = "Save", onClick = { app.notesStore.add(noteInput); noteInput = "" })
                }
                notes.take(8).forEach { n ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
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
                        label = { Text("Key") },
                        singleLine = true,
                        modifier = Modifier.weight(0.42f)
                    )
                    OutlinedTextField(
                        value = memValue,
                        onValueChange = { memValue = it },
                        label = { Text("Fact / preference") },
                        singleLine = true,
                        modifier = Modifier.weight(0.58f)
                    )
                }
                LiliPrimaryButton(
                    text = "Remember Offline",
                    onClick = { app.memoryStore.remember(memKey, memValue); memKey = ""; memValue = "" },
                    modifier = Modifier.fillMaxWidth()
                )
                memories.take(8).forEach { m ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("• ${m.key}: ${m.value}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { app.memoryStore.delete(m.id) }) { Text("Del") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatAndOnlineTabContent(
    app: JarvisApp,
    voiceState: com.jarvis.core.service.VoiceServiceState,
    a11yState: com.jarvis.core.service.AccessibilitySnapshotState
) {
    val deepBrain = app.liteRtEngine
    val brainState by deepBrain.state.collectAsState()
    var chatInput by remember { mutableStateOf("") }
    var speakReplies by remember { mutableStateOf(true) }
    var cleanedIntent by remember { mutableStateOf("") }
    var cleanedAnswer by remember { mutableStateOf("") }

    LiliCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Deep Brain (Gemma 4 E2B)", style = MaterialTheme.typography.titleMedium)
            StatusPill(
                text = when {
                    brainState.isBusy -> brainState.status
                    brainState.status == "ERROR" || brainState.status == "LOAD_FAILED" || brainState.status == "BLOCKED_LOW_MEMORY" -> brainState.status.take(12)
                    brainState.isLoaded -> "LOADED"
                    brainState.isModelPresent -> "READY"
                    else -> "NO MODEL"
                },
                color = when {
                    brainState.isBusy -> LiliColors.Amber
                    brainState.status == "ERROR" || brainState.status == "LOAD_FAILED" || brainState.status == "BLOCKED_LOW_MEMORY" -> LiliColors.Coral
                    brainState.isLoaded -> LiliColors.Emerald
                    brainState.isModelPresent -> LiliColors.Blue
                    else -> LiliColors.Amber
                }
            )
        }
        Text(
            if (brainState.isModelPresent) "${brainState.modelFileName} (${deepBrain.formatSize(brainState.modelSizeMb)})"
            else "Import gemma-4-E2B-it.litertlm in the Import tab",
            style = MaterialTheme.typography.bodySmall
        )
        if (brainState.lastError != null) {
            Text(brainState.lastError!!, color = LiliColors.Coral, fontSize = 12.sp)
        }

        // Chat bubbles.
        if (brainState.messages.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                brainState.messages.takeLast(10).forEach { (role, text) ->
                    val isUser = role.equals("You", ignoreCase = true)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.84f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isUser) LiliColors.AccentSoft else LiliColors.SurfaceElevated)
                                .border(
                                    1.dp,
                                    if (isUser) LiliColors.Accent.copy(alpha = 0.4f) else LiliColors.Border,
                                    RoundedCornerShape(14.dp)
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(text, style = MaterialTheme.typography.bodySmall, color = LiliColors.TextPrimary)
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = chatInput,
            onValueChange = { chatInput = it },
            label = { Text("Ask Lili, analyze, or paste messy text") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (brainState.isBusy) {
                LiliPrimaryButton(
                    text = "Stop (${brainState.status})",
                    containerColor = LiliColors.Coral,
                    contentColor = Color(0xFF280606),
                    onClick = { deepBrain.cancelGeneration() },
                    modifier = Modifier.weight(1f)
                )
            } else {
                LiliPrimaryButton(
                    text = "Ask",
                    enabled = chatInput.isNotBlank(),
                    onClick = {
                        val prompt = chatInput.trim()
                        chatInput = ""
                        app.agentScope.launch {
                            val reply = deepBrain.chat(prompt)
                            if (speakReplies && app.ttsEngine.getAvailability() == TtsAvailability.READY &&
                                reply.isNotBlank() && !reply.startsWith("Deep Brain error:") &&
                                !reply.startsWith("Error:")
                            ) {
                                app.ttsEngine.speak(reply)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedButton(
                enabled = !brainState.isBusy && voiceState.lastTranscript.isNotBlank(),
                onClick = {
                    val raw = voiceState.lastTranscript
                    val pkg = a11yState.activePackage
                    app.agentScope.launch {
                        val res = deepBrain.cleanAndInterpret(raw, pkg)
                        cleanedIntent = res.intent
                        cleanedAnswer = res.answer
                        if (speakReplies && app.ttsEngine.getAvailability() == TtsAvailability.READY && res.answer.isNotBlank()) {
                            app.ttsEngine.speak(res.answer)
                        }
                    }
                }
            ) { Text("Clean Heard") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiliChipButton(
                text = if (speakReplies) "Speak" else "Muted",
                selected = speakReplies,
                onClick = { speakReplies = !speakReplies },
                modifier = Modifier.weight(1f)
            )
            LiliChipButton(
                text = "Clear",
                selected = false,
                onClick = { deepBrain.clearChatHistory() },
                modifier = Modifier.weight(1f)
            )
            LiliChipButton(
                text = "Unload",
                selected = false,
                onClick = { app.agentScope.launch { deepBrain.unloadAsync() } },
                modifier = Modifier.weight(1f)
            )
        }
        if (cleanedIntent.isNotEmpty() || cleanedAnswer.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(LiliColors.SurfaceElevated)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Intent: $cleanedIntent", style = MaterialTheme.typography.bodySmall, color = LiliColors.Accent)
                if (cleanedAnswer.isNotEmpty()) Text(cleanedAnswer, style = MaterialTheme.typography.bodySmall)
                if (cleanedIntent.isNotEmpty()) {
                    LiliPrimaryButton(
                        text = "Run Cleaned Intent",
                        onClick = {
                            val cmd = cleanedIntent
                            app.agentScope.launch { app.agentController.processCommand(cmd) }
                        }
                    )
                }
            }
        }
    }

    // Approval-gated Online MCP card.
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

    LiliCard(borderColor = if (onlineOn) LiliColors.Amber.copy(alpha = 0.6f) else LiliColors.Border) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Online MCP", style = MaterialTheme.typography.titleMedium)
            StatusPill(text = if (onlineOn) "ON • Gated" else "OFF", color = if (onlineOn) LiliColors.Amber else LiliColors.TextMuted)
        }
        LiliPrimaryButton(
            text = if (onlineOn) "Disable Online Mode" else "Enable Online Mode (Default OFF)",
            containerColor = if (onlineOn) LiliColors.Amber else LiliColors.SurfaceElevated,
            contentColor = if (onlineOn) Color(0xFF281800) else LiliColors.TextPrimary,
            onClick = {
                if (onlineOn) onlineClient.denyPending()
                onlineCfg.setOnlineEnabled(!onlineOn)
            },
            modifier = Modifier.fillMaxWidth()
        )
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
                onClick = { onlineClient.requestApproval(OnlineMcpPolicy.createSearchRequest(queryOrUrl)) },
                modifier = Modifier.weight(1f)
            ) { Text("Web Search") }
            OutlinedButton(
                enabled = queryOrUrl.isNotBlank(),
                onClick = { onlineClient.requestApproval(OnlineMcpPolicy.createFetchRequest(queryOrUrl)) },
                modifier = Modifier.weight(1f)
            ) { Text("Fetch URL") }
        }
        val pending = pendingReq
        if (pending != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(LiliColors.AmberSoft)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Approve Outgoing Request?", fontWeight = FontWeight.SemiBold, color = LiliColors.Amber)
                Text("${pending.method} • ${pending.displayTarget}", style = MaterialTheme.typography.bodySmall)
                Text(pending.url, style = MaterialTheme.typography.labelSmall)
                Text(pending.attachedContextSummary, style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiliPrimaryButton(
                        text = if (busyOnline) "Running..." else "Approve",
                        enabled = !busyOnline,
                        onClick = {
                            busyOnline = true
                            app.agentScope.launch {
                                onlineClient.approveAndExecute(pending.id)
                                busyOnline = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { onlineClient.denyPending() }, modifier = Modifier.weight(1f)) { Text("Deny") }
                }
            }
        }
        val res = lastOnlineRes
        if (res != null) {
            Text(
                "${if (res.ok) "✓" else "⚠"} ${res.summary}",
                color = if (res.ok) LiliColors.Emerald else LiliColors.Amber,
                fontSize = 12.sp
            )
            if (res.body.isNotBlank()) Text(res.body.take(800), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = { showWsConfig = !showWsConfig }, modifier = Modifier.fillMaxWidth()) {
            Text("Google Workspace MCP (${if (wsCfg.isConfigured) "Set" else "Unset"})")
        }
        if (showWsConfig) {
            OutlinedTextField(
                value = wsClientId,
                onValueChange = { wsClientId = it },
                label = { Text("OAuth Client ID (no secrets hardcoded)") },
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
                LiliPrimaryButton(text = "Save", onClick = { onlineCfg.saveWorkspaceConfig(wsClientId, wsEndpoint) }, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { onlineCfg.clearWorkspaceConfig(); wsClientId = ""; wsEndpoint = "" }, modifier = Modifier.weight(1f)) { Text("Clear") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportAndVisionTabContent(
    app: JarvisApp,
    modelsDirPath: String,
    initResult: ModelInitResult,
    onInitResult: (ModelInitResult) -> Unit,
    ttsStatus: String,
    ttsMissing: List<String>,
    ttsErr: String?,
    ttsNote: String,
    whisperStatus: String,
    whisperLabel: String,
    whisperTierSummary: String,
    whisperPolicy: WhisperTierPolicy,
    whisperEngine: WhisperSttEngine,
    onPolicyChange: (WhisperTierPolicy) -> Unit,
    sileroPresent: Boolean,
    denoiserPresent: Boolean,
    speakerModelName: String,
    importNote: String,
    backupNote: String,
    onBackupNote: (String) -> Unit,
    dialectNormalizer: DialectNormalizer,
    onImportModel: () -> Unit,
    onTestSpeak: () -> Unit,
    onRefreshAll: () -> Unit,
    visionState: com.jarvis.core.vision.CameraSessionState,
    onInspectOnce: (String) -> Unit,
    onStartVision: (String) -> Unit,
    onStopVision: () -> Unit
) {
    val safCtx = LocalContext.current
    var busyBackup by remember { mutableStateOf(false) }
    val brainState by app.liteRtEngine.state.collectAsState()
    var visionQuery by remember { mutableStateOf(MirageController.DEFAULT_QUERY) }

    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) {
            busyBackup = true
            onBackupNote("Scanning folder...")
            app.agentScope.launch {
                val res = FolderModelImporter.importTree(
                    resolver = safCtx.contentResolver,
                    treeUri = treeUri,
                    filesDir = safCtx.filesDir,
                    onProgress = { onBackupNote(it) }
                )
                onInitResult(NativeBridge.initializeModels(modelsDirPath))
                onBackupNote(res.summary)
                busyBackup = false
                onRefreshAll()
            }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            busyBackup = true
            app.agentScope.launch {
                val json = SetupBackupManager.exportJson(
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
                    safCtx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    "Backup v2 saved (voiceprint, aliases, VIP, Vault, persona & voice)."
                } catch (t: Throwable) {
                    "Backup failed: ${t.message}"
                }
                onBackupNote(msg)
                busyBackup = false
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busyBackup = true
            app.agentScope.launch {
                val msg = try {
                    val text = safCtx.contentResolver.openInputStream(uri)?.use {
                        it.bufferedReader(Charsets.UTF_8).readText()
                    }.orEmpty()
                    SetupBackupManager.importJson(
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
                onBackupNote(msg)
                busyBackup = false
                onRefreshAll()
            }
        }
    }

    // Dedicated Model Import card.
    LiliCard(borderColor = LiliColors.Accent.copy(alpha = 0.4f)) {
        Text("Import Models", style = MaterialTheme.typography.titleMedium)
        Text(
            "Stored privately inside files/models/. Import a whole folder in 1 tap or pick individual .cact, .zip, .onnx, or .litertlm files.",
            style = MaterialTheme.typography.bodySmall
        )
        LiliPrimaryButton(
            text = if (busyBackup) "Importing..." else "1-Tap Import Models Folder",
            enabled = !busyBackup,
            onClick = { folderLauncher.launch(null) },
            modifier = Modifier.fillMaxWidth().height(46.dp)
        )
        OutlinedButton(onClick = onImportModel, modifier = Modifier.fillMaxWidth()) {
            Text("Pick Single File (.cact / .zip / .onnx / .litertlm)")
        }
        if (importNote.isNotEmpty()) Text(importNote, color = LiliColors.Emerald, fontSize = 12.sp)
        if (backupNote.isNotEmpty()) Text(backupNote, style = MaterialTheme.typography.bodySmall)
    }

    // Live Model Inventory pills.
    LiliCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Installed Models", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onRefreshAll) { Text("Re-Check") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill("Whistle", if (initResult.whistleLoaded || initResult.whistleFilePresent) LiliColors.Emerald else LiliColors.TextMuted)
            StatusPill("Needle 3", if (initResult.needleLoaded || initResult.needleFilePresent) LiliColors.Emerald else LiliColors.TextMuted)
            StatusPill("Mirage", if (initResult.mirageLoaded || initResult.mirageFilePresent) LiliColors.Emerald else LiliColors.TextMuted)
            StatusPill("Whisper", if (whisperStatus == SttAvailability.READY.name) LiliColors.Emerald else LiliColors.Amber)
            StatusPill("Silero VAD", if (sileroPresent) LiliColors.Emerald else LiliColors.TextMuted)
            StatusPill("Denoiser", if (denoiserPresent) LiliColors.Emerald else LiliColors.TextMuted)
            StatusPill("WeSpeaker", if (speakerModelName != "none") LiliColors.Emerald else LiliColors.TextMuted)
            StatusPill("Kokoro TTS", if (ttsStatus == TtsAvailability.READY.name) LiliColors.Emerald else LiliColors.Amber)
            StatusPill("Gemma 4 E2B", if (brainState.isModelPresent) LiliColors.Emerald else LiliColors.Amber)
        }
        Text("Whisper: $whisperStatus ($whisperLabel) • Tiers: $whisperTierSummary", style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (tierPolicy in WhisperTierPolicy.entries) {
                LiliChipButton(
                    text = tierPolicy.label,
                    selected = whisperPolicy == tierPolicy,
                    onClick = { onPolicyChange(tierPolicy) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        if (ttsMissing.isNotEmpty() && ttsStatus == TtsAvailability.MISSING_KOKORO_MODEL_FILES.name) {
            Text("Kokoro missing: ${ttsMissing.joinToString(", ")}", color = LiliColors.Amber, fontSize = 11.sp)
        }
        if (ttsErr != null && ttsStatus == TtsAvailability.INIT_FAILED.name) {
            Text("Kokoro error: $ttsErr", color = LiliColors.Coral, fontSize = 11.sp)
        }
        if (ttsNote.isNotEmpty()) Text(ttsNote, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = onTestSpeak, modifier = Modifier.fillMaxWidth()) { Text("Test Kokoro Speak") }
    }

    // Backup & Restore v2.
    LiliCard {
        Text("Backup & Restore (v2)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Saves voiceprint vector, aliases, VIP list, Vault (notes, memory, commitments), persona & Kokoro voice settings into one JSON file.",
            style = MaterialTheme.typography.bodySmall
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliPrimaryButton(
                text = "Export Backup",
                enabled = !busyBackup,
                onClick = { exportBackupLauncher.launch("lili-backup.json") },
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                enabled = !busyBackup,
                onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                modifier = Modifier.weight(1f)
            ) { Text("Restore Backup") }
        }
    }

    // Mirage Vision test card.
    LiliCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Vision (Mirage 2-bit)", style = MaterialTheme.typography.titleMedium)
            StatusPill(
                text = if (visionState.isActive) "LIVE" else "IDLE",
                color = if (visionState.isActive) LiliColors.Emerald else LiliColors.TextMuted
            )
        }
        if (visionState.lastSummary.isNotEmpty()) Text("Scene: ${visionState.lastSummary}", style = MaterialTheme.typography.bodySmall)
        if (visionState.lastResultJson.isNotEmpty()) Text("Raw: ${visionState.lastResultJson.take(180)}", style = MaterialTheme.typography.labelSmall)
        if (visionState.lastError != null) Text(visionState.lastError!!, color = LiliColors.Coral, fontSize = 12.sp)
        OutlinedTextField(
            value = visionQuery,
            onValueChange = { visionQuery = it },
            label = { Text("Vision query") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        LiliPrimaryButton(text = "Inspect Once", onClick = { onInspectOnce(visionQuery) }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onStartVision(visionQuery) }, modifier = Modifier.weight(1f)) { Text("Start Live") }
            OutlinedButton(onClick = onStopVision, modifier = Modifier.weight(1f)) { Text("Stop") }
        }
    }
}

@Composable
private fun SettingsTabContent(
    app: JarvisApp,
    voiceState: com.jarvis.core.service.VoiceServiceState,
    a11yState: com.jarvis.core.service.AccessibilitySnapshotState,
    memory: com.jarvis.core.memory.MemorySnapshot,
    engineStatus: com.jarvis.core.native.EngineStatus,
    fallbackState: com.jarvis.core.agent.FallbackState,
    bubbleOn: Boolean,
    useWhisper: Boolean,
    onSetUseWhisper: (Boolean) -> Unit,
    whisperMode: WhisperMode,
    onSetWhisperMode: (WhisperMode) -> Unit,
    onUnloadWhisper: () -> Unit,
    onUnloadFallback: () -> Unit,
    speakerModelName: String,
    speakerStored: com.jarvis.core.audio.StoredVoiceprint?,
    onSpeakerStored: (com.jarvis.core.audio.StoredVoiceprint?) -> Unit,
    speakerNote: String,
    onSpeakerNote: (String) -> Unit,
    dialectNormalizer: DialectNormalizer,
    savedAliases: Map<String, String>,
    onAliasesChange: (Map<String, String>) -> Unit,
    savedContacts: Map<String, String>,
    onContactsChange: (Map<String, String>) -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onRefreshAll: () -> Unit
) {
    val ctx = LocalContext.current

    // 1. App Lock & Device Lock card.
    val lockState by app.appLockStore.state.collectAsState()
    var newPin by remember { mutableStateOf("") }
    var lockMsg by remember { mutableStateOf("") }

    LiliCard(borderColor = if (lockState.enabled) LiliColors.Accent.copy(alpha = 0.55f) else LiliColors.Border) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("App Lock & Device Lock", style = MaterialTheme.typography.titleMedium)
            StatusPill(
                text = if (lockState.enabled) "LOCK ON" else "LOCK OFF",
                color = if (lockState.enabled) LiliColors.Emerald else LiliColors.TextMuted
            )
        }
        Text(
            "Protect Lili with a 4–6 digit PIN (stored as salted SHA-256 hash) or your phone's lock screen. Say \"Hey Lili, lock phone\" to lock your device anytime.",
            style = MaterialTheme.typography.bodySmall
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newPin,
                onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) newPin = it },
                label = { Text(if (lockState.hasPin) "Change PIN (4–6 digits)" else "Set PIN (4–6 digits)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            LiliPrimaryButton(
                text = if (lockState.hasPin) "Update" else "Set PIN",
                enabled = newPin.length in 4..6,
                onClick = {
                    if (app.appLockStore.setPin(newPin, autoEnable = true)) {
                        lockMsg = "PIN saved & App Lock enabled."
                        newPin = ""
                    } else {
                        lockMsg = "PIN must be 4–6 digits."
                    }
                }
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { app.appLockStore.setLockOnBackground(!lockState.lockOnBackground) },
                modifier = Modifier.weight(1f)
            ) { Text(if (lockState.lockOnBackground) "Auto-Lock: ON ✓" else "Auto-Lock: OFF") }
            OutlinedButton(
                onClick = { app.appLockStore.setAllowDeviceCredential(!lockState.allowDeviceCredential) },
                modifier = Modifier.weight(1f)
            ) { Text(if (lockState.allowDeviceCredential) "Bio/Sys: ON ✓" else "Bio/Sys: OFF") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliPrimaryButton(
                text = "Lock Lili Now",
                enabled = lockState.enabled,
                onClick = { app.appLockStore.lockNow() },
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    val svc = JarvisAccessibilityService.instance
                    if (svc != null) svc.performGlobalNavAction("lock_screen")
                    else onOpenAccessibilitySettings()
                },
                modifier = Modifier.weight(1f)
            ) { Text("Lock Phone") }
        }
        if (lockState.enabled || lockState.hasPin) {
            OutlinedButton(
                onClick = {
                    app.appLockStore.clearLockAndPin()
                    lockMsg = "App Lock disabled and PIN removed."
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Disable App Lock & Remove PIN") }
        }
        if (lockMsg.isNotEmpty()) Text(lockMsg, color = LiliColors.Emerald, fontSize = 12.sp)
    }

    // 2. App Health & OEM Survival.
    LiliCard {
        var healthTick by remember { mutableIntStateOf(0) }
        val items = remember(healthTick, a11yState.connected, voiceState.isRunning) {
            AppHealthHelper.evaluate(ctx)
        }
        val okCount = items.count { it.ok }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("App Health ($okCount/${items.size})", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { healthTick++ }) { Text("Refresh") }
        }
        items.forEach { item ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${if (item.ok) "✓" else "⚠"} ${item.title}",
                        color = if (item.ok) LiliColors.Emerald else LiliColors.Amber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(item.statusText, style = MaterialTheme.typography.labelSmall)
                }
                if (!item.ok) {
                    OutlinedButton(onClick = { AppHealthHelper.openSettingsFor(ctx, item.target) }) { Text("Fix") }
                }
            }
        }
        OutlinedButton(onClick = onRequestPermissions, modifier = Modifier.fillMaxWidth()) { Text("Request Mic / Cam / Notif Perms") }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(LiliColors.SurfaceElevated, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "Payment Safety (Google Pay / UPI)",
                color = LiliColors.Amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "UPI apps block payments whenever any sideloaded app has Accessibility ON. To pay normally, turn OFF Lili in Accessibility and restart your phone. Voice, Whisper, Gemma Chat, Notification Inbox, Quick-Reply, Dictate, TTS, and Vault all still work without Accessibility.",
                style = MaterialTheme.typography.labelSmall
            )
            LiliChipButton(
                text = "Open Accessibility Settings",
                selected = false,
                onClick = { AppHealthHelper.openSettingsFor(ctx, com.jarvis.core.ui.HealthTarget.ACCESSIBILITY) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    // 3. Persona & Kokoro Voice.
    val prefStore = app.assistantSettings
    val prefs by prefStore.settings.collectAsState()
    var customPromptDraft by remember(prefs.customPersonaPrompt) { mutableStateOf(prefs.customPersonaPrompt) }
    var voiceTestNote by remember { mutableStateOf("") }
    LiliCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Persona & Voice (Kokoro TTS)", style = MaterialTheme.typography.titleMedium)
            StatusPill(
                text = app.ttsEngine.checkAvailability().name.replace("MISSING_", "NO ").take(12),
                color = if (app.ttsEngine.checkAvailability() == TtsAvailability.READY) LiliColors.Emerald else LiliColors.Amber
            )
        }
        Text(
            "${prefs.personaPreset.label} • sid=${prefs.kokoroSpeakerId} • ${String.format(Locale.US, "%.1fx", prefs.kokoroSpeed)}",
            style = MaterialTheme.typography.bodySmall
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (preset in PersonaPreset.entries) {
                LiliChipButton(
                    text = preset.label,
                    selected = prefs.personaPreset == preset,
                    onClick = { prefStore.setPersonaPreset(preset) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        OutlinedTextField(
            value = customPromptDraft,
            onValueChange = { customPromptDraft = it },
            label = { Text("Custom persona override") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliChipButton(
                text = "Save Persona",
                selected = false,
                onClick = {
                    prefStore.setCustomPersonaPrompt(customPromptDraft)
                    voiceTestNote = "Persona saved."
                },
                modifier = Modifier.weight(1f)
            )
            if (prefs.customPersonaPrompt.isNotEmpty()) {
                LiliChipButton(
                    text = "Reset",
                    selected = false,
                    onClick = {
                        customPromptDraft = ""
                        prefStore.setCustomPersonaPrompt("")
                        voiceTestNote = "Persona reset to preset."
                    }
                )
            }
        }
        Text("Voice ID (0–53):", style = MaterialTheme.typography.labelMedium)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            LiliChipButton(
                text = "-",
                selected = false,
                onClick = { prefStore.setKokoroSpeakerId(prefs.kokoroSpeakerId - 1) },
                modifier = Modifier.weight(0.9f)
            )
            for (sid in AssistantSettings.SPEAKER_PRESETS) {
                LiliChipButton(
                    text = "$sid",
                    selected = prefs.kokoroSpeakerId == sid,
                    onClick = { prefStore.setKokoroSpeakerId(sid) },
                    modifier = Modifier.weight(1f)
                )
            }
            LiliChipButton(
                text = "+",
                selected = false,
                onClick = { prefStore.setKokoroSpeakerId(prefs.kokoroSpeakerId + 1) },
                modifier = Modifier.weight(0.9f)
            )
        }
        Text("Speed:", style = MaterialTheme.typography.labelMedium)
        val speedRows = AssistantSettings.SPEED_PRESETS.chunked(3)
        speedRows.forEach { speedRow ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (spd in speedRow) {
                    val lbl = "${String.format(Locale.US, "%.1f", spd)}x"
                    LiliChipButton(
                        text = lbl,
                        selected = abs(prefs.kokoroSpeed - spd) < 0.04f,
                        onClick = { prefStore.setKokoroSpeed(spd) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliPrimaryButton(
                text = "Test Voice",
                onClick = {
                    voiceTestNote = "Synthesizing sid=${prefs.kokoroSpeakerId} at ${String.format(Locale.US, "%.1fx", prefs.kokoroSpeed)}..."
                    app.agentScope.launch {
                        val ok = app.ttsEngine.speak("Hey, this is Lili with your selected voice and speed.")
                        val msg = if (ok) {
                            "Played sid=${prefs.kokoroSpeakerId} at ${String.format(Locale.US, "%.1fx", prefs.kokoroSpeed)}."
                        } else {
                            app.ttsEngine.lastError
                                ?: "Kokoro unavailable (${app.ttsEngine.checkAvailability().name}). Import Kokoro files in Import tab."
                        }
                        voiceTestNote = msg
                    }
                },
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    app.ttsEngine.stop()
                    voiceTestNote = "Stopped."
                },
                modifier = Modifier.weight(1f)
            ) { Text("Stop", maxLines = 1) }
        }
        if (voiceTestNote.isNotEmpty()) {
            Text(
                voiceTestNote,
                color = if (voiceTestNote.startsWith("Played") || voiceTestNote.startsWith("Persona") || voiceTestNote == "Stopped.") LiliColors.Emerald else LiliColors.Amber,
                fontSize = 12.sp
            )
        }
    }

    // 4. Voice Ears tuning.
    LiliCard {
        Text("Voice Ears & Speech", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliChipButton("Wake \"Lili\"", voiceState.wakeRequired, { VoiceForegroundService.setWakeRequired(true) }, Modifier.weight(1f))
            LiliChipButton("Direct", !voiceState.wakeRequired, { VoiceForegroundService.setWakeRequired(false) }, Modifier.weight(1f))
        }
        LiliChipButton(
            text = if (voiceState.pocketLazyMode) "Pocket / Lazy Mode: ON" else "Pocket / Lazy Mode: OFF",
            selected = voiceState.pocketLazyMode,
            onClick = {
                val next = !voiceState.pocketLazyMode
                app.assistantSettings.setPocketLazyMode(next)
                VoiceForegroundService.setPocketLazyMode(next)
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliChipButton(
                text = "DSP Clean",
                selected = !voiceState.dspBoostEnabled,
                onClick = {
                    VoiceForegroundService.setDspBoost(false)
                    if (voiceState.isRunning) {
                        ContextCompat.startForegroundService(ctx, Intent(ctx, VoiceForegroundService::class.java).apply {
                            action = VoiceForegroundService.ACTION_RESTART_DSP
                        })
                    }
                },
                modifier = Modifier.weight(1f)
            )
            LiliChipButton(
                text = "DSP Boost",
                selected = voiceState.dspBoostEnabled,
                onClick = {
                    VoiceForegroundService.setDspBoost(true)
                    if (voiceState.isRunning) {
                        ContextCompat.startForegroundService(ctx, Intent(ctx, VoiceForegroundService::class.java).apply {
                            action = VoiceForegroundService.ACTION_RESTART_DSP
                        })
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliChipButton("Whisper", useWhisper, { onSetUseWhisper(true) }, Modifier.weight(1f))
            LiliChipButton("Whistle", !useWhisper, { onSetUseWhisper(false) }, Modifier.weight(1f))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiliChipButton("EN", whisperMode == WhisperMode.ENGLISH, { onSetWhisperMode(WhisperMode.ENGLISH) }, Modifier.weight(1f))
            LiliChipButton("Auto→EN", whisperMode == WhisperMode.AUTO_TRANSLATE, { onSetWhisperMode(WhisperMode.AUTO_TRANSLATE) }, Modifier.weight(1f))
            LiliChipButton("Unload", false, onUnloadWhisper, Modifier.weight(1f))
        }
        Text("Media in Focus (stops speaker bleed):", style = MaterialTheme.typography.labelMedium)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (focusMode in com.jarvis.core.storage.MediaFocusMode.entries) {
                LiliChipButton(
                    text = focusMode.label,
                    selected = prefs.mediaFocusMode == focusMode,
                    onClick = {
                        app.assistantSettings.setMediaFocusMode(focusMode)
                        VoiceForegroundService.setMediaFocusMode(focusMode)
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        val denoiserModelName = VoiceForegroundService.gtcrnDenoiser?.activeModelName() ?: "none"
        Text(
            "GTCRN Denoiser: ${if (denoiserModelName != "none") denoiserModelName else "Not imported (optional ~530 KB)"} • ${voiceState.denoiserStatus}",
            style = MaterialTheme.typography.labelSmall
        )
        LiliChipButton(
            text = if (prefs.denoiserEnabled) "Neural Denoiser (GTCRN): ON" else "Neural Denoiser (GTCRN): OFF",
            selected = prefs.denoiserEnabled,
            onClick = {
                val next = !prefs.denoiserEnabled
                app.assistantSettings.setDenoiserEnabled(next)
                VoiceForegroundService.setDenoiserEnabled(next)
            },
            modifier = Modifier.fillMaxWidth()
        )
    }

    // 5. Voiceprint Lock.
    LiliCard {
        val verifier = VoiceForegroundService.speakerVerifier
        val stored = remember(voiceState.speakerStatus, voiceState.speakerEnrollRemaining, voiceState.speakerLockEnabled, speakerStored) {
            verifier?.stored() ?: speakerStored
        }
        val threshold = stored?.threshold ?: 0.60
        val enrolled = stored?.isEnrolled == true
        val lockOn = stored?.enabled == true
        Text("Voiceprint Lock (Only My Voice)", style = MaterialTheme.typography.titleMedium)
        Text("Model: $speakerModelName • ${if (enrolled) "Enrolled (${stored!!.sampleCount})" else "Not enrolled"} • ${voiceState.speakerStatus}", style = MaterialTheme.typography.bodySmall)
        if (speakerNote.isNotEmpty()) Text(speakerNote, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiliPrimaryButton(
                text = if (voiceState.speakerEnrollRemaining > 0) "Enrolling..." else "Enroll (3 clips)",
                onClick = {
                    val started = verifier?.startEnrollment(3) == true
                    VoiceForegroundService.refreshSpeakerStatus()
                    onSpeakerStored(verifier?.stored())
                    onSpeakerNote(if (started) "Speak 3 short phrases aloud (Voice Ears ON)." else verifier?.lastError ?: "Start failed.")
                },
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = {
                onSpeakerStored(verifier?.clearVoiceprint())
                VoiceForegroundService.refreshSpeakerStatus()
                onSpeakerNote("Voiceprint cleared.")
            }) { Text("Clear") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = {
                val next = !lockOn
                onSpeakerStored(verifier?.setLockEnabled(next))
                VoiceForegroundService.refreshSpeakerStatus()
                onSpeakerNote(if (next && verifier?.stored()?.enabled != true) "Enroll first." else "")
            }, modifier = Modifier.weight(1f)) { Text(if (lockOn) "Voice Lock: ON ✓" else "Voice Lock: OFF") }
            OutlinedButton(onClick = { onSpeakerStored(verifier?.setThreshold(threshold - 0.05)) }) { Text("-") }
            Text("${"%.2f".format(Locale.US, threshold)}", fontSize = 12.sp)
            OutlinedButton(onClick = { onSpeakerStored(verifier?.setThreshold(threshold + 0.05)) }) { Text("+") }
        }
    }

    // 6. Floating Bubble shortcut.
    LiliCard {
        val canOverlay = Settings.canDrawOverlays(ctx)
        Text("Floating Bubble (Focus Mode)", style = MaterialTheme.typography.titleMedium)
        Text("Overlay: ${if (canOverlay) "Allowed" else "Needed"} • Bubble: ${if (bubbleOn) "Shown" else "Hidden"}", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!canOverlay) {
                LiliPrimaryButton(
                    text = "Grant Overlay",
                    onClick = { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) },
                    modifier = Modifier.weight(1f)
                )
            } else {
                LiliPrimaryButton(
                    text = if (bubbleOn) "Hide Bubble" else "Show Bubble",
                    onClick = {
                        ctx.startService(Intent(ctx, FloatingBubbleService::class.java).apply {
                            action = if (bubbleOn) FloatingBubbleService.ACTION_HIDE else FloatingBubbleService.ACTION_SHOW
                        })
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    // 7. Dialect & Contact Aliases.
    var aliasPhrase by remember { mutableStateOf("") }
    var aliasTarget by remember { mutableStateOf("") }
    var contactSpoken by remember { mutableStateOf("") }
    var contactActual by remember { mutableStateOf("") }
    LiliCard {
        Text("Dialect & Contact Aliases", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(value = aliasPhrase, onValueChange = { aliasPhrase = it }, label = { Text("Spoken phrase") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = aliasTarget, onValueChange = { aliasTarget = it }, label = { Text("English command") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        LiliPrimaryButton(
            text = "Save Dialect Alias",
            onClick = {
                if (aliasPhrase.isNotBlank() && aliasTarget.isNotBlank()) {
                    dialectNormalizer.learnAlias(aliasPhrase.trim(), aliasTarget.trim())
                    onAliasesChange(dialectNormalizer.listAliases())
                    aliasPhrase = ""; aliasTarget = ""
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        savedAliases.entries.take(5).forEach { (p, t) ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("• \"$p\" → \"$t\"", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { dialectNormalizer.forgetAlias(p); onAliasesChange(dialectNormalizer.listAliases()) }) { Text("Del") }
            }
        }
        OutlinedTextField(value = contactSpoken, onValueChange = { contactSpoken = it }, label = { Text("Heard contact name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = contactActual, onValueChange = { contactActual = it }, label = { Text("WhatsApp chat name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedButton(
            onClick = {
                if (contactSpoken.isNotBlank() && contactActual.isNotBlank()) {
                    app.contactAliases.learn(contactSpoken.trim(), contactActual.trim())
                    onContactsChange(app.contactAliases.listAll())
                    contactSpoken = ""; contactActual = ""
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Save Contact Alias") }
        savedContacts.entries.take(5).forEach { (s, a) ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("• \"$s\" → \"$a\"", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { app.contactAliases.forget(s); onContactsChange(app.contactAliases.listAll()) }) { Text("Del") }
            }
        }
    }

    // 8. System & RAM diagnostics.
    LiliCard {
        Text("System & Memory (8 GB Budget)", style = MaterialTheme.typography.titleMedium)
        Text("RAM: ${memory.availableSystemMb} MB free / ${memory.totalSystemMb} MB • RSS: ${formatOne(memory.nativeRssMb)} MB", style = MaterialTheme.typography.bodySmall)
        Text("Cactus v4 Linked: ${engineStatus.cactusLinked} • Fallback: ${fallbackState.lastStatus}", style = MaterialTheme.typography.bodySmall)
        Text("Hands: ${if (a11yState.connected) "Connected" else "Off"} • App: ${a11yState.activePackage.ifEmpty { "none" }} • Guard: ${a11yState.blockedByGuard}", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onUnloadFallback, modifier = Modifier.weight(1f)) { Text("Unload Fallback") }
            OutlinedButton(onClick = onRefreshAll, modifier = Modifier.weight(1f)) { Text("Refresh") }
        }
    }
}

private fun formatOne(value: Double): String {
    return if (value < 0.0) "N/A" else String.format(Locale.US, "%.1f", value)
}
