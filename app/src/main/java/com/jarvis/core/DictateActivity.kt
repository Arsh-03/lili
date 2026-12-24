package com.jarvis.core

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jarvis.core.agent.DictationPipeline
import com.jarvis.core.agent.DictationResult
import com.jarvis.core.audio.TtsAvailability
import com.jarvis.core.service.FloatingBubbleService
import com.jarvis.core.service.JarvisAccessibilityService
import kotlinx.coroutines.launch

/**
 * Translucent 1-tap Dictate & Clean overlay dialog.
 * Auto-focuses the text field so any keyboard mic (e.g. Gboard offline Indian English / Hindi)
 * opens immediately. Runs text through Gemma 4 E2B (when imported/loaded) with instant offline fallback.
 */
class DictateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )

        val app = JarvisApp.instance
        setContent {
            com.jarvis.core.ui.theme.LiliTheme {
                var input by remember { mutableStateOf(intent?.getStringExtra(EXTRA_INITIAL_TEXT).orEmpty()) }
                var busy by remember { mutableStateOf(false) }
                var result by remember { mutableStateOf<DictationResult?>(null) }
                var actionNote by remember { mutableStateOf("") }
                val focusRequester = remember { FocusRequester() }

                LaunchedEffect(Unit) {
                    try {
                        focusRequester.requestFocus()
                    } catch (_: Throwable) {
                        // Safe if window not focused yet.
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xAA05080F))
                        .imePadding()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { finish() },
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = androidx.compose.material3.CardDefaults.cardColors(
                            containerColor = com.jarvis.core.ui.theme.LiliColors.Surface
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            com.jarvis.core.ui.theme.LiliColors.BorderBright
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { /* consume clicks inside card */ }
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Dictate & Clean",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedButton(onClick = { finish() }) { Text("Close") }
                            }
                            Text(
                                "Tap your keyboard mic (Gboard EN-IN / Hindi) and speak naturally. Lili cleans Hinglish & typos locally.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it },
                                label = { Text("Speak or type command, note, or reminder...") },
                                maxLines = 4,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !busy && input.isNotBlank(),
                                    onClick = {
                                        val raw = input.trim()
                                        busy = true
                                        actionNote = ""
                                        app.agentScope.launch {
                                            val computed = if (app.liteRtEngine.hasModel()) {
                                                val activeApp = JarvisAccessibilityService.state.value.activePackage
                                                val interpreted = app.liteRtEngine.cleanAndInterpret(raw, activeApp)
                                                val usedBrain = app.liteRtEngine.state.value.isLoaded
                                                if (usedBrain) {
                                                    DictationPipeline.fromDeepBrain(raw, interpreted)
                                                } else {
                                                    DictationPipeline.offlineFallback(raw, app.dialectNormalizer)
                                                        .copy(answer = interpreted.answer.ifBlank { "Offline cleanup applied." })
                                                }
                                            } else {
                                                DictationPipeline.offlineFallback(raw, app.dialectNormalizer)
                                            }
                                            runOnUiThread {
                                                result = computed
                                                busy = false
                                            }
                                            if (computed.usedDeepBrain &&
                                                computed.answer.isNotBlank() &&
                                                app.ttsEngine.getAvailability() == TtsAvailability.READY
                                            ) {
                                                app.ttsEngine.speak(computed.answer)
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (busy) "Cleaning..." else "Clean & Interpret")
                                }
                                OutlinedButton(
                                    enabled = input.isNotBlank(),
                                    onClick = {
                                        val cmd = DictationPipeline.cleanRawSurface(input)
                                        if (cmd.isNotEmpty()) {
                                            app.agentScope.launch {
                                                app.agentController.processCommand(cmd)
                                            }
                                            FloatingBubbleService.showFeedbackPill("Running: ${cmd.take(36)}")
                                            finish()
                                        }
                                    }
                                ) { Text("Run Now") }
                            }

                            val current = result
                            if (current != null) {
                                Text(
                                    if (current.usedDeepBrain) "Gemma 4 E2B Result:" else "Offline Cleanup:",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Intent: ${current.cleanedIntent}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (current.answer.isNotBlank()) {
                                    Text(
                                        current.answer,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Button(
                                        enabled = current.cleanedIntent.isNotBlank(),
                                        onClick = {
                                            val cmd = current.cleanedIntent
                                            app.agentScope.launch {
                                                app.agentController.processCommand(cmd)
                                            }
                                            FloatingBubbleService.showFeedbackPill("Running: ${cmd.take(36)}")
                                            finish()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Run Intent") }
                                    OutlinedButton(
                                        enabled = current.suggestedNote.isNotBlank(),
                                        onClick = {
                                            val note = app.saveDictatedNote(current.suggestedNote)
                                            actionNote = note
                                            FloatingBubbleService.showFeedbackPill("Saved note")
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Save Note") }
                                    OutlinedButton(
                                        enabled = current.suggestedReminder.isNotBlank(),
                                        onClick = {
                                            val msg = app.addDictatedReminder(current.suggestedReminder)
                                            actionNote = msg
                                            FloatingBubbleService.showFeedbackPill("Reminder saved")
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Remind") }
                                }
                            } else if (input.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            actionNote = app.saveDictatedNote(input.trim())
                                            FloatingBubbleService.showFeedbackPill("Saved note")
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Save Note") }
                                    OutlinedButton(
                                        onClick = {
                                            actionNote = app.addDictatedReminder(input.trim())
                                            FloatingBubbleService.showFeedbackPill("Reminder saved")
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Add Reminder") }
                                }
                            }

                            if (actionNote.isNotEmpty()) {
                                Text(actionNote, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_TEXT = "extra_initial_text"
    }
}
