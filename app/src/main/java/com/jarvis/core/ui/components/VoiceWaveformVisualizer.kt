package com.jarvis.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.core.ui.theme.LiliColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

enum class VisualizerMode {
    STOPPED,
    LISTENING,
    RECORDING,
    SPEAKING,
    POCKET
}

/**
 * Sleek animated waveform & oscillating wave-line centerpiece.
 * Reacts smoothly to real-time 16 kHz mic RMS (`liveRms`), Focus Mode recording,
 * Kokoro TTS playback, and Pocket/Lazy mode with near-zero CPU overhead.
 */
@Composable
fun VoiceWaveformVisualizer(
    mode: VisualizerMode,
    liveRms: Double,
    statusLabel: String,
    hintLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Normalize typical speech RMS (80..3200) smoothly into 0f..1f.
    val rawEnergy = when (mode) {
        VisualizerMode.STOPPED -> 0.04f
        VisualizerMode.SPEAKING -> 0.62f
        VisualizerMode.RECORDING -> ((liveRms - 50.0) / 2400.0).coerceIn(0.18, 1.0).toFloat()
        VisualizerMode.POCKET -> ((liveRms - 80.0) / 3000.0).coerceIn(0.08, 0.72).toFloat()
        VisualizerMode.LISTENING -> ((liveRms - 70.0) / 2600.0).coerceIn(0.09, 0.96).toFloat()
    }
    val smoothEnergy by animateFloatAsState(
        targetValue = rawEnergy,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 260f),
        label = "rmsEnergy"
    )

    val accentColor by animateColorAsState(
        targetValue = when (mode) {
            VisualizerMode.RECORDING -> LiliColors.Coral
            VisualizerMode.SPEAKING -> LiliColors.Blue
            VisualizerMode.LISTENING -> LiliColors.Accent
            VisualizerMode.POCKET -> Color(0xFF818CF8) // Soft indigo
            VisualizerMode.STOPPED -> LiliColors.TextMuted
        },
        animationSpec = tween(260),
        label = "vizColor"
    )

    val secondaryColor = when (mode) {
        VisualizerMode.RECORDING -> Color(0xFFFBBF24)
        VisualizerMode.SPEAKING -> LiliColors.Accent
        VisualizerMode.POCKET -> LiliColors.Accent
        else -> LiliColors.Blue
    }

    val infinite = rememberInfiniteTransition(label = "waveLoop")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (mode) {
                    VisualizerMode.RECORDING -> 950
                    VisualizerMode.SPEAKING -> 1150
                    VisualizerMode.LISTENING -> 1850
                    VisualizerMode.POCKET -> 2400
                    VisualizerMode.STOPPED -> 4200
                },
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )

    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF101829),
                        Color(0xFF0C121E)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(accentColor.copy(alpha = 0.55f), LiliColors.Border)
                ),
                shape = shape
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 18.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
            ) {
                val w = size.width
                val h = size.height
                val midY = h / 2f
                val midX = w / 2f

                // Soft glowing ambient aura in center.
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.16f + smoothEnergy * 0.22f),
                            accentColor.copy(alpha = 0.04f),
                            Color.Transparent
                        ),
                        center = Offset(midX, midY),
                        radius = (h * 0.58f) + smoothEnergy * 28f
                    ),
                    radius = (h * 0.65f) + smoothEnergy * 30f,
                    center = Offset(midX, midY)
                )

                // Two flowing sinusoidal wave lines behind the bars (moves continuously when speaking).
                val waveCount = if (mode == VisualizerMode.STOPPED) 1 else 2
                for (waveIdx in 0 until waveCount) {
                    val path = Path()
                    val freq = if (waveIdx == 0) 2.2f else 3.1f
                    val ampBase = if (waveIdx == 0) h * 0.22f else h * 0.14f
                    val amp = ampBase * (0.14f + smoothEnergy * 0.86f)
                    val speedShift = if (waveIdx == 0) phase else -phase * 1.3f
                    val steps = 48
                    for (i in 0..steps) {
                        val t = i.toFloat() / steps
                        val x = t * w
                        val env = sin(t * PI).toFloat() // taper neatly at edges
                        val y = midY + sin((t * freq * 2f * PI + speedShift).toDouble()).toFloat() * amp * env
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    val color = if (waveIdx == 0) accentColor else secondaryColor
                    drawPath(
                        path = path,
                        color = color.copy(alpha = if (waveIdx == 0) 0.34f else 0.22f),
                        style = Stroke(width = if (waveIdx == 0) 2.8f else 2.0f, cap = StrokeCap.Round)
                    )
                }

                // 23 symmetric vertical equalizer bars that leap smoothly as you speak.
                val barCount = 23
                val gap = 6.dp.toPx()
                val usableWidth = w * 0.86f
                val startX = (w - usableWidth) / 2f
                val barWidth = ((usableWidth - gap * (barCount - 1)) / barCount).coerceAtLeast(3.dp.toPx())
                val maxBarHeight = h * 0.82f
                val minBarHeight = 7.dp.toPx()

                for (i in 0 until barCount) {
                    val normPos = (i.toFloat() / (barCount - 1)) * 2f - 1f // -1..1
                    val centerWeight = (1f - abs(normPos) * 0.72f).coerceIn(0.22f, 1f)
                    val ripple = 0.52f + 0.48f * sin((phase * 1.5f) + i * 0.55f).toFloat()
                    val harmonic = 0.75f + 0.25f * sin((phase * -0.9f) + i * 1.1f).toFloat()
                    val activity = when (mode) {
                        VisualizerMode.STOPPED -> 0.08f + 0.05f * ripple
                        else -> (0.12f + smoothEnergy * 0.92f) * ripple * harmonic
                    }
                    val barH = (minBarHeight + maxBarHeight * centerWeight * activity)
                        .coerceIn(minBarHeight, maxBarHeight)
                    val x = startX + i * (barWidth + gap)
                    val y = midY - barH / 2f

                    val barBrush = Brush.verticalGradient(
                        colors = listOf(
                            accentColor,
                            secondaryColor.copy(alpha = 0.82f),
                            accentColor
                        ),
                        startY = y,
                        endY = y + barH
                    )
                    drawRoundRect(
                        brush = barBrush,
                        topLeft = Offset(x, y),
                        size = Size(barWidth, barH),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                        alpha = if (mode == VisualizerMode.STOPPED) 0.45f else 0.95f
                    )
                }
            }

            Text(
                text = statusLabel,
                color = accentColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp
            )
            Text(
                text = hintLabel,
                color = LiliColors.TextSecondary,
                fontSize = 12.sp
            )
        }
    }
}
