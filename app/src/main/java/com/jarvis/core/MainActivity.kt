package com.jarvis.core

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import com.jarvis.core.audio.KokoroTtsEngine
import com.jarvis.core.native.NativeBridge
import com.jarvis.core.service.JarvisAccessibilityService
import com.jarvis.core.service.VoiceForegroundService
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Live status updates on re-check/start. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val memoryMonitor = JarvisApp.instance.memoryMonitor
        val ttsEngine = KokoroTtsEngine(this)

        setContent {
            MaterialTheme {
                Scaffold(modifier = Modifier.fillMaxSize().systemBarsPadding()) { innerPadding ->
                    Surface(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        DiagnosticsScreen(
                            memoryMonitor = memoryMonitor,
                            ttsAvailabilityProvider = { ttsEngine.checkAvailability().name },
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
    memoryMonitor: com.jarvis.core.memory.MemoryMonitor,
    ttsAvailabilityProvider: () -> String,
    onRequestPermissions: () -> Unit,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    val memory by memoryMonitor.snapshot.collectAsState()
    val voiceState by VoiceForegroundService.state.collectAsState()
    val a11yState by JarvisAccessibilityService.state.collectAsState()

    var engineStatus by remember { mutableStateOf(NativeBridge.readStatus()) }
    var initResult by remember { mutableStateOf(NativeBridge.initializeModels()) }
    var ttsStatus by remember { mutableStateOf(ttsAvailabilityProvider()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Lili (Air-Gapped)",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "NO INTERNET PERMISSION • arm64-v8a • CACTUS_TELEMETRY=0",
            style = MaterialTheme.typography.labelMedium
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Native Engine & Models (REAL STATE)", fontWeight = FontWeight.SemiBold)
                Text("JNI Library Loaded: ${NativeBridge.isLibraryLoaded()}")
                Text("Cactus v4 Linked: ${engineStatus.cactusLinked} (${engineStatus.status})")
                Text("whistle.cact: file=${initResult.whistleFilePresent}, loaded=${initResult.whistleLoaded}")
                Text("mirage.cact: file=${initResult.mirageFilePresent}, loaded=${initResult.mirageLoaded}")
                Text("needle3.cact: file=${initResult.needleFilePresent}, loaded=${initResult.needleLoaded}")
                Text("Kokoro TTS: $ttsStatus")
                if (initResult.errorCode != null) {
                    Text("Engine Error: ${initResult.errorCode}")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Voice Ears (16 kHz PCM + VAD)", fontWeight = FontWeight.SemiBold)
                Text("Running: ${voiceState.isRunning} (${voiceState.status})")
                Text("RMS Energy: ${formatOne(voiceState.lastRms)}")
                if (voiceState.lastTranscript.isNotEmpty()) {
                    Text("Last Transcript: ${voiceState.lastTranscript}")
                }
                if (voiceState.lastError != null) {
                    Text("Voice Error: ${voiceState.lastError}")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onStartVoice) { Text("Start Voice") }
                    OutlinedButton(onClick = onStopVoice) { Text("Stop Voice") }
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
                    initResult = NativeBridge.initializeModels()
                    ttsStatus = ttsAvailabilityProvider()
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
