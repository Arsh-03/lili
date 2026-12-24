package com.jarvis.core.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.core.security.AppLockStore
import com.jarvis.core.ui.theme.LiliColors

@Composable
fun LiliCard(
    modifier: Modifier = Modifier,
    borderColor: Color = LiliColors.Border,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiliColors.Surface)
            .border(1.dp, borderColor, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

enum class LiliTab(val label: String) {
    HOME("Home"),
    INBOX("Inbox"),
    CHAT("Chat"),
    IMPORT("Import"),
    SETTINGS("Settings")
}

@Composable
fun LiliNavIcon(tab: LiliTab, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (tab) {
            LiliTab.HOME -> {
                // Minimal microphone / waveform icon.
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.34f, h * 0.12f),
                    size = Size(w * 0.32f, h * 0.48f),
                    cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
                    style = stroke
                )
                drawArc(
                    color = tint,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.2f, h * 0.32f),
                    size = Size(w * 0.6f, h * 0.42f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.5f, h * 0.74f), Offset(w * 0.5f, h * 0.9f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            LiliTab.INBOX -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.2f),
                    size = Size(w * 0.76f, h * 0.6f),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    style = stroke
                )
                val p = Path().apply {
                    moveTo(w * 0.14f, h * 0.26f)
                    lineTo(w * 0.5f, h * 0.56f)
                    lineTo(w * 0.86f, h * 0.26f)
                }
                drawPath(p, color = tint, style = stroke)
            }
            LiliTab.CHAT -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.16f),
                    size = Size(w * 0.76f, h * 0.56f),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.3f, h * 0.4f), Offset(w * 0.7f, h * 0.4f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.3f, h * 0.56f), Offset(w * 0.56f, h * 0.56f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.32f, h * 0.72f), Offset(w * 0.22f, h * 0.88f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            LiliTab.IMPORT -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.14f), Offset(w * 0.5f, h * 0.64f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                val arrow = Path().apply {
                    moveTo(w * 0.3f, h * 0.44f)
                    lineTo(w * 0.5f, h * 0.66f)
                    lineTo(w * 0.7f, h * 0.44f)
                }
                drawPath(arrow, color = tint, style = stroke)
                val tray = Path().apply {
                    moveTo(w * 0.16f, h * 0.68f)
                    lineTo(w * 0.16f, h * 0.86f)
                    lineTo(w * 0.84f, h * 0.86f)
                    lineTo(w * 0.84f, h * 0.68f)
                }
                drawPath(tray, color = tint, style = stroke)
            }
            LiliTab.SETTINGS -> {
                drawCircle(color = tint, radius = w * 0.16f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawCircle(color = tint, radius = w * 0.36f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = 1.8.dp.toPx()))
            }
        }
    }
}

@Composable
fun LiliPinLockOverlay(
    appLockStore: AppLockStore,
    hasPin: Boolean,
    allowDeviceCredential: Boolean,
    onRequestDeviceUnlock: () -> Unit
) {
    var entered by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LiliColors.Background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(LiliColors.AccentSoft)
                    .border(1.5.dp, LiliColors.Accent.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(28.dp)) {
                    val w = size.width
                    val h = size.height
                    val st = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(
                        color = LiliColors.Accent,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(w * 0.25f, h * 0.1f),
                        size = Size(w * 0.5f, h * 0.5f),
                        style = st
                    )
                    drawRoundRect(
                        color = LiliColors.Accent,
                        topLeft = Offset(w * 0.16f, h * 0.42f),
                        size = Size(w * 0.68f, h * 0.48f),
                        cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
                        style = st
                    )
                }
            }
            Text("Lili is Locked", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (hasPin) "Enter your PIN to unlock" else "Use phone lock to unlock",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )

            if (hasPin) {
                // PIN dots indicator.
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val dotCount = maxOf(4, entered.length)
                    for (i in 0 until dotCount) {
                        val filled = i < entered.length
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(if (filled) LiliColors.Accent else Color.Transparent)
                                .border(1.5.dp, if (filled) LiliColors.Accent else LiliColors.BorderBright, CircleShape)
                        )
                    }
                }
                if (errorMsg.isNotEmpty()) {
                    Text(errorMsg, color = LiliColors.Coral, fontSize = 12.sp)
                }

                // Sleek dark numeric keypad.
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("⌫", "0", "✓")
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            row.forEach { key ->
                                Box(
                                    modifier = Modifier
                                        .size(width = 78.dp, height = 56.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(
                                            when (key) {
                                                "✓" -> LiliColors.Accent
                                                else -> LiliColors.SurfaceElevated
                                            }
                                        )
                                        .border(
                                            1.dp,
                                            if (key == "✓") LiliColors.Accent else LiliColors.Border,
                                            RoundedCornerShape(16.dp)
                                        )
                                        .clickable {
                                            errorMsg = ""
                                            when (key) {
                                                "⌫" -> if (entered.isNotEmpty()) entered = entered.dropLast(1)
                                                "✓" -> {
                                                    val waitSec = appLockStore.remainingLockoutSeconds()
                                                    if (waitSec > 0) {
                                                        errorMsg = "Too many attempts. Try again in ${waitSec}s."
                                                    } else if (!appLockStore.verifyPinAndUnlock(entered)) {
                                                        entered = ""
                                                        val sec = appLockStore.remainingLockoutSeconds()
                                                        errorMsg = if (sec > 0) "Locked for ${sec}s." else "Wrong PIN. Try again."
                                                    }
                                                }
                                                else -> if (entered.length < 6) entered += key
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = key,
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (key == "✓") LiliColors.OnAccent else LiliColors.TextPrimary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (allowDeviceCredential) {
                OutlinedButton(
                    onClick = onRequestDeviceUnlock,
                    modifier = Modifier.height(44.dp)
                ) {
                    Text("Use Phone Lock / Biometric", color = LiliColors.Accent)
                }
            }
        }
    }
}

@Composable
fun LiliChipButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = LiliColors.Accent
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(
                when {
                    !enabled -> LiliColors.SurfaceElevated.copy(alpha = 0.5f)
                    selected -> activeColor.copy(alpha = 0.18f)
                    else -> LiliColors.SurfaceElevated
                }
            )
            .border(
                width = 1.dp,
                color = when {
                    !enabled -> LiliColors.Border.copy(alpha = 0.5f)
                    selected -> activeColor
                    else -> LiliColors.Border
                },
                shape = shape
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = when {
                !enabled -> LiliColors.TextMuted
                selected -> activeColor
                else -> LiliColors.TextPrimary
            },
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun LiliPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = LiliColors.Accent,
    contentColor: Color = LiliColors.OnAccent
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = LiliColors.SurfaceElevated,
            disabledContentColor = LiliColors.TextMuted
        )
    ) {
        Text(text, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
