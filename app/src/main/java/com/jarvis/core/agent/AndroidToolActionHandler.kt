package com.jarvis.core.agent

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.provider.Settings
import com.jarvis.core.security.PackageGuard
import com.jarvis.core.service.JarvisAccessibilityService

/**
 * Real Android execution backend for Needle 3 tools.
 * Strictly offline and respectful of [PackageGuard] and Android platform restrictions.
 */
class AndroidToolActionHandler(
    private val context: Context,
    private val onInspectCamera: ((String) -> ToolExecutionResult)? = null,
    private val onBeforeTorchToggle: (() -> Unit)? = null
) : ToolActionHandler {

    override fun launchApp(packageName: String): ToolExecutionResult {
        val pm = context.packageManager
        val directIntent = pm.getLaunchIntentForPackage(packageName)
            ?: resolveFallbackIntent(packageName)
        var resolvedLabel = packageName
        val intent = if (directIntent != null) {
            directIntent
        } else {
            val installed = queryLaunchableApps()
            val match = AppLaunchMatcher.findBestMatch(packageName, installed)
                ?: return ToolExecutionResult(
                    false,
                    ToolRegistry.LAUNCH_APP,
                    "No launchable app found for '$packageName'."
                )
            resolvedLabel = match.label
            pm.getLaunchIntentForPackage(match.packageName)
                ?: return ToolExecutionResult(
                    false,
                    ToolRegistry.LAUNCH_APP,
                    "Could not open '${match.label}' (${match.packageName})."
                )
        }

        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ToolExecutionResult(true, ToolRegistry.LAUNCH_APP, "Opened $resolvedLabel.")
        } catch (t: Throwable) {
            ToolExecutionResult(
                false,
                ToolRegistry.LAUNCH_APP,
                "Failed to open $resolvedLabel: ${t.message}"
            )
        }
    }

    private fun queryLaunchableApps(): List<LaunchableApp> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(mainIntent, 0)
        return activities.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
            LaunchableApp(label = label, packageName = pkg)
        }
    }

    override fun clickNode(id: Int): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.CLICK_NODE)
        val pkg = svc.getCurrentPackage()
        if (PackageGuard.isBlocked(pkg)) {
            return blockedResult(ToolRegistry.CLICK_NODE, pkg)
        }
        val ok = svc.clickNode(id)
        return ToolExecutionResult(
            ok,
            ToolRegistry.CLICK_NODE,
            if (ok) "Clicked node #$id." else "Could not click node #$id."
        )
    }

    override fun clickXy(x: Float, y: Float): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.CLICK_XY)
        val pkg = svc.getCurrentPackage()
        if (PackageGuard.isBlocked(pkg)) {
            return blockedResult(ToolRegistry.CLICK_XY, pkg)
        }
        val ok = svc.clickXy(x, y)
        return ToolExecutionResult(
            ok,
            ToolRegistry.CLICK_XY,
            if (ok) "Tapped ($x, $y)." else "Gesture tap failed at ($x, $y)."
        )
    }

    override fun inputText(id: Int, text: String): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.INPUT_TEXT)
        val pkg = svc.getCurrentPackage()
        if (PackageGuard.isBlocked(pkg)) {
            return blockedResult(ToolRegistry.INPUT_TEXT, pkg)
        }
        val ok = svc.inputText(id, text)
        return ToolExecutionResult(
            ok,
            ToolRegistry.INPUT_TEXT,
            if (ok) "Entered text into node #$id." else "Failed to enter text into node #$id."
        )
    }

    override fun scrollScreen(direction: String): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.SCROLL_SCREEN)
        val pkg = svc.getCurrentPackage()
        if (PackageGuard.isBlocked(pkg)) {
            return blockedResult(ToolRegistry.SCROLL_SCREEN, pkg)
        }
        val ok = svc.scrollScreen(direction)
        return ToolExecutionResult(
            ok,
            ToolRegistry.SCROLL_SCREEN,
            if (ok) "Scrolled $direction." else "Scroll $direction failed."
        )
    }

    override fun inspectCamera(query: String): ToolExecutionResult {
        return onInspectCamera?.invoke(query) ?: ToolExecutionResult(
            false,
            ToolRegistry.INSPECT_CAMERA,
            "Mirage camera hook is not wired yet (queued for Vision feature)."
        )
    }

    override fun capturePhoto(): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.CAPTURE_PHOTO)
        val pkg = svc.getCurrentPackage()
        if (PackageGuard.isBlocked(pkg)) {
            return blockedResult(ToolRegistry.CAPTURE_PHOTO, pkg)
        }
        val ok = svc.clickShutterButton()
        return ToolExecutionResult(
            ok,
            ToolRegistry.CAPTURE_PHOTO,
            if (ok) {
                "Clicked camera shutter."
            } else {
                "No camera shutter button found on screen. Open the Camera app first."
            }
        )
    }

    override fun toggleSystem(setting: String, state: String): ToolExecutionResult {
        val enable = (state == "on")
        return when (setting) {
            "flashlight" -> toggleFlashlight(enable)
            "wifi" -> openSettingsPanel(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_WIFI
                else Settings.ACTION_WIFI_SETTINGS,
                "Opened Wi-Fi panel (Android restricts direct silent toggling)."
            )
            "bluetooth" -> openSettingsPanel(
                Settings.ACTION_BLUETOOTH_SETTINGS,
                "Opened Bluetooth settings (Android restricts direct silent toggling)."
            )
            "dnd" -> openSettingsPanel(
                Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
                "Opened Do Not Disturb settings."
            )
            else -> ToolExecutionResult(false, ToolRegistry.TOGGLE_SYSTEM, "Unsupported setting '$setting'.")
        }
    }

    private fun toggleFlashlight(enable: Boolean): ToolExecutionResult {
        return try {
            // Release CameraX if live vision is active so setTorchMode never hits CAMERA_IN_USE.
            onBeforeTorchToggle?.invoke()
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return ToolExecutionResult(false, ToolRegistry.TOGGLE_SYSTEM, "No flashlight found on device.")

            cm.setTorchMode(cameraId, enable)
            ToolExecutionResult(
                true,
                ToolRegistry.TOGGLE_SYSTEM,
                "Flashlight turned ${if (enable) "on" else "off"}."
            )
        } catch (t: Throwable) {
            ToolExecutionResult(false, ToolRegistry.TOGGLE_SYSTEM, "Flashlight error: ${t.message}")
        }
    }

    private fun openSettingsPanel(action: String, message: String): ToolExecutionResult {
        return try {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ToolExecutionResult(true, ToolRegistry.TOGGLE_SYSTEM, message)
        } catch (t: Throwable) {
            ToolExecutionResult(false, ToolRegistry.TOGGLE_SYSTEM, "Could not open settings: ${t.message}")
        }
    }

    private fun resolveFallbackIntent(query: String): Intent? {
        val lower = query.trim().lowercase()
        return when (lower) {
            "settings", "setting" -> Intent(Settings.ACTION_SETTINGS)
            "camera" -> Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            else -> null
        }
    }

    private fun a11yNotConnected(tool: String) = ToolExecutionResult(
        false,
        tool,
        "Accessibility service is not connected."
    )

    private fun blockedResult(tool: String, pkg: String) = ToolExecutionResult(
        false,
        tool,
        PackageGuard.blockedReason(pkg) ?: "Blocked by PackageGuard."
    )
}
