package com.jarvis.core.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.core.service.JarvisAccessibilityService
import com.jarvis.core.service.LiliNotificationListenerService

enum class HealthTarget {
    ACCESSIBILITY,
    NOTIFICATION_ACCESS,
    OVERLAY,
    MICROPHONE,
    BATTERY_OPTIMIZATION
}

data class HealthCheckItem(
    val target: HealthTarget,
    val title: String,
    val ok: Boolean,
    val statusText: String
)

/**
 * Compact App Health / OEM Survival checks with 1-tap Settings intents.
 * Requires ZERO extra dangerous permissions.
 */
object AppHealthHelper {
    fun evaluate(context: Context): List<HealthCheckItem> {
        val a11yOk = JarvisAccessibilityService.instance != null ||
            JarvisAccessibilityService.state.value.connected
        val notifOk = LiliNotificationListenerService.isPermissionGranted(context)
        val overlayOk = Settings.canDrawOverlays(context)
        val micOk = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val batteryOk = isBatteryUnrestricted(context)

        return listOf(
            HealthCheckItem(
                target = HealthTarget.ACCESSIBILITY,
                title = "Accessibility",
                ok = a11yOk,
                statusText = if (a11yOk) "Connected" else "Off — tap to enable"
            ),
            HealthCheckItem(
                target = HealthTarget.NOTIFICATION_ACCESS,
                title = "Notification Access",
                ok = notifOk,
                statusText = if (notifOk) "Granted" else "Off — needed for Inbox"
            ),
            HealthCheckItem(
                target = HealthTarget.OVERLAY,
                title = "Floating Bubble Overlay",
                ok = overlayOk,
                statusText = if (overlayOk) "Allowed" else "Off — needed for Bubble"
            ),
            HealthCheckItem(
                target = HealthTarget.MICROPHONE,
                title = "Microphone",
                ok = micOk,
                statusText = if (micOk) "Granted" else "Denied — tap to allow"
            ),
            HealthCheckItem(
                target = HealthTarget.BATTERY_OPTIMIZATION,
                title = "Battery Survival",
                ok = batteryOk,
                statusText = if (batteryOk) "Unrestricted" else "Optimized — tap to fix"
            )
        )
    }

    fun isBatteryUnrestricted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } else {
            true
        }
    }

    fun openSettingsFor(context: Context, target: HealthTarget) {
        val intent = when (target) {
            HealthTarget.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            HealthTarget.NOTIFICATION_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            HealthTarget.OVERLAY -> Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            HealthTarget.MICROPHONE -> Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
            HealthTarget.BATTERY_OPTIMIZATION -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {
                // Ignore if device lacks settings handler.
            }
        }
    }
}
