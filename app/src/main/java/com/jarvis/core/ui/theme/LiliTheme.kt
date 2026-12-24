package com.jarvis.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object LiliColors {
    val Background = Color(0xFF0A0E17)
    val Surface = Color(0xFF121826)
    val SurfaceElevated = Color(0xFF1A2335)
    val NavBar = Color(0xFF0E1420)
    val Border = Color(0xFF243149)
    val BorderBright = Color(0xFF334566)

    val Accent = Color(0xFF2DD4BF)       // Teal-cyan primary
    val AccentSoft = Color(0x282DD4BF)
    val Blue = Color(0xFF60A5FA)         // Speaking / chat
    val BlueSoft = Color(0x2860A5FA)
    val Coral = Color(0xFFF87171)        // Recording / danger
    val CoralSoft = Color(0x2BF87171)
    val Emerald = Color(0xFF34D399)      // Ready / healthy
    val EmeraldSoft = Color(0x2434D399)
    val Amber = Color(0xFFFBBF24)        // Warning / pending
    val AmberSoft = Color(0x26FBBF24)

    val TextPrimary = Color(0xFFE6EDF6)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
    val OnAccent = Color(0xFF04221E)
}

private val LiliDarkColorScheme = darkColorScheme(
    primary = LiliColors.Accent,
    onPrimary = LiliColors.OnAccent,
    primaryContainer = Color(0xFF133A3A),
    onPrimaryContainer = Color(0xFF99F6E4),
    secondary = LiliColors.Blue,
    onSecondary = Color(0xFF061B33),
    secondaryContainer = Color(0xFF172C4A),
    onSecondaryContainer = Color(0xFFBFDBFE),
    tertiary = LiliColors.Amber,
    background = LiliColors.Background,
    onBackground = LiliColors.TextPrimary,
    surface = LiliColors.Surface,
    onSurface = LiliColors.TextPrimary,
    surfaceVariant = LiliColors.SurfaceElevated,
    onSurfaceVariant = LiliColors.TextSecondary,
    outline = LiliColors.Border,
    error = LiliColors.Coral,
    onError = Color(0xFF2E0707)
)

private val LiliTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
        color = LiliColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        color = LiliColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = LiliColors.TextPrimary
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = LiliColors.TextSecondary
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
        color = LiliColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp,
        color = LiliColors.TextMuted
    )
)

@Composable
fun LiliTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LiliDarkColorScheme,
        typography = LiliTypography,
        content = content
    )
}
