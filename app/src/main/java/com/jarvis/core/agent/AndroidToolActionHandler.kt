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
    private val onBeforeTorchToggle: (() -> Unit)? = null,
    private val contactAliases: ContactNameMatcher.ContactAliasResolver? = null
) : ToolActionHandler {

    override fun launchApp(packageName: String): ToolExecutionResult {
        val pm = context.packageManager
        val directIntent = pm.getLaunchIntentForPackage(packageName)
            ?: resolveFallbackIntent(packageName)
        var resolvedLabel = packageName
        var targetPkgHint = packageName
        var matchSuffix = ""
        val intent = if (directIntent != null) {
            directIntent
        } else {
            val installed = queryLaunchableApps()
            val appMatch = AppLaunchMatcher.findBestMatchWithReason(packageName, installed)
                ?: return ToolExecutionResult(
                    false,
                    ToolRegistry.LAUNCH_APP,
                    "No launchable app found for '$packageName'."
                )
            val match = appMatch.app
            resolvedLabel = match.label
            targetPkgHint = match.packageName
            if (appMatch.score < 98) {
                matchSuffix = " (matched '$packageName' via ${appMatch.reason}, ${appMatch.score}%)"
            }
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
            val svc = JarvisAccessibilityService.instance
            if (svc != null) {
                svc.waitForForegroundPackage(targetPkgHint, timeoutMs = 2_500L)
                sleepQuietly(350L)
            }
            ToolExecutionResult(true, ToolRegistry.LAUNCH_APP, "Opened $resolvedLabel$matchSuffix.")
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

    override fun globalAction(action: String): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.GLOBAL_ACTION)
        val ok = svc.performGlobalNavAction(action)
        val detail = when {
            !ok -> "Global action '$action' failed."
            action == "home" -> "Went home (Android blocks force-stopping other apps)."
            else -> "Performed $action."
        }
        return ToolExecutionResult(ok, ToolRegistry.GLOBAL_ACTION, detail)
    }

    override fun clickLabel(label: String): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.CLICK_LABEL)
        val pkg = svc.getCurrentPackage()
        if (PackageGuard.isBlocked(pkg)) {
            return blockedResult(ToolRegistry.CLICK_LABEL, pkg)
        }
        var ok = svc.clickNodeByLabel(label)
        if (!ok) {
            sleepQuietly(450L)
            ok = svc.clickNodeByLabel(label)
        }
        return ToolExecutionResult(
            ok,
            ToolRegistry.CLICK_LABEL,
            if (ok) "Tapped '$label'." else "Could not find visible button '$label'."
        )
    }

    override fun draftMessage(contact: String, message: String): ToolExecutionResult {
        val svc = JarvisAccessibilityService.instance
            ?: return a11yNotConnected(ToolRegistry.DRAFT_MESSAGE)
        var pkg = svc.getCurrentPackage()
        if (PackageGuard.isBlocked(pkg)) {
            return blockedResult(ToolRegistry.DRAFT_MESSAGE, pkg)
        }

        var targetContact = contactAliases?.resolve(contact) ?: contact.trim()
        var targetMessage = message.trim()

        // Open WhatsApp if not already in foreground (wait cleanly for window transition).
        if (!pkg.contains("whatsapp", ignoreCase = true)) {
            val openRes = launchApp("whatsapp")
            if (!openRes.ok) {
                return ToolExecutionResult(false, ToolRegistry.DRAFT_MESSAGE, openRes.detail)
            }
            pkg = svc.getCurrentPackage()
            if (PackageGuard.isBlocked(pkg)) {
                return blockedResult(ToolRegistry.DRAFT_MESSAGE, pkg)
            }
        }

        // Check if contact is already directly visible (with phonetic/fuzzy match for Indian names).
        var openedChat = svc.clickNodeByLabel(targetContact, fuzzyContact = true)
        if (!openedChat) {
            val tappedSearch = svc.clickSearchControl()
            if (tappedSearch) {
                sleepQuietly(450L)
            }
            var typedContact = svc.inputTextIntoFirstEditable(targetContact)
            if (!typedContact) {
                // Retry once after fake search bar expansion.
                svc.clickSearchControl()
                sleepQuietly(450L)
                typedContact = svc.inputTextIntoFirstEditable(targetContact)
            }
            if (!typedContact) {
                svc.armContactAliasLearning(targetContact)
                return ToolExecutionResult(
                    false,
                    ToolRegistry.DRAFT_MESSAGE,
                    "Opened WhatsApp, but couldn't find the search bar for '$targetContact'."
                )
            }

            // Poll briefly for search results to populate (phonetic/fuzzy match handles "momma" -> "Mumma").
            openedChat = pollForChat(svc, targetContact, 1_400L)

            // Fallback: if a 2-word search with empty message returned no chat,
            // the trailing word was likely a 1-word message (e.g. "mumma yo").
            val contactWords = targetContact.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (!openedChat && targetMessage.isEmpty() && contactWords.size == 2) {
                val shortened = contactAliases?.resolve(contactWords[0]) ?: contactWords[0]
                if (svc.inputTextIntoFirstEditable(shortened)) {
                    openedChat = pollForChat(svc, shortened, 1_200L)
                    if (openedChat) {
                        targetContact = shortened
                        targetMessage = contactWords[1]
                    }
                }
            }

            if (!openedChat) {
                svc.armContactAliasLearning(targetContact)
                return ToolExecutionResult(
                    false,
                    ToolRegistry.DRAFT_MESSAGE,
                    "Searched '$targetContact' in WhatsApp — tap the right chat and Lili will remember this name."
                )
            }
        }

        if (targetMessage.isBlank()) {
            return ToolExecutionResult(
                true,
                ToolRegistry.DRAFT_MESSAGE,
                "Opened chat with $targetContact in WhatsApp. Say your message to draft it."
            )
        }

        // Poll briefly for the chat composer box (excludes search bar; falls back to paste).
        var typedMsg = false
        val msgDeadline = System.currentTimeMillis() + 1_800L
        while (System.currentTimeMillis() < msgDeadline && !typedMsg) {
            sleepQuietly(300L)
            typedMsg = svc.inputMessageIntoChatBox(targetMessage)
        }
        return if (typedMsg) {
            ToolExecutionResult(
                true,
                ToolRegistry.DRAFT_MESSAGE,
                "Drafted message to $targetContact: \"$targetMessage\" (not sent — review & tap Send)."
            )
        } else {
            ToolExecutionResult(
                false,
                ToolRegistry.DRAFT_MESSAGE,
                "Opened chat with $targetContact, but couldn't find the message box to type \"$targetMessage\"."
            )
        }
    }

    private fun pollForChat(svc: JarvisAccessibilityService, contact: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            sleepQuietly(250L)
            if (svc.clickNodeByLabel(contact, fuzzyContact = true)) return true
        }
        return false
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            // Continue.
        }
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
