package com.jarvis.core.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.core.security.PackageGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AccessibilitySnapshotState(
    val connected: Boolean = false,
    val activePackage: String = "",
    val blockedByGuard: Boolean = false,
    val prunedNodeCount: Int = 0,
    val estimatedTokens: Int = 0,
    val screenJson: String = "[]"
)

/**
 * Autonomous UI "hands" with strict PackageGuard denylist enforcement.
 * Never reads nodes or injects gestures inside banking, UPI, or password-manager apps.
 */
class JarvisAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        private val _state = MutableStateFlow(AccessibilitySnapshotState())
        val state: StateFlow<AccessibilitySnapshotState> = _state.asStateFlow()
    }

    // Maps PrunedNode.id -> AccessibilityNodeInfo for click_node / input_text execution.
    private val nodeLock = Any()
    private val nodeMap = mutableMapOf<Int, AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _state.value = _state.value.copy(connected = true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString().orEmpty()
        if (PackageGuard.isBlocked(pkg)) {
            clearNodeMap()
            _state.value = AccessibilitySnapshotState(
                connected = true,
                activePackage = pkg,
                blockedByGuard = true,
                prunedNodeCount = 0,
                estimatedTokens = 0,
                screenJson = "[]"
            )
            return
        }
        captureAndPruneCurrentScreen(pkg)
    }

    override fun onInterrupt() {
        clearNodeMap()
    }

    override fun onDestroy() {
        clearNodeMap()
        instance = null
        _state.value = AccessibilitySnapshotState(connected = false)
        super.onDestroy()
    }

    fun getCurrentPackage(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    fun captureAndPruneCurrentScreen(knownPackage: String? = null): PrunedScreen {
        val root = rootInActiveWindow ?: return PrunedScreen(emptyList(), "[]", 1)
        val pkg = knownPackage ?: root.packageName?.toString().orEmpty()

        if (PackageGuard.isBlocked(pkg)) {
            clearNodeMap()
            _state.value = AccessibilitySnapshotState(
                connected = true,
                activePackage = pkg,
                blockedByGuard = true,
                prunedNodeCount = 0,
                estimatedTokens = 0,
                screenJson = "[]"
            )
            return PrunedScreen(emptyList(), "[]", 1)
        }

        val rawNodes = mutableListOf<RawUiNode>()
        val collectedInfos = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, rawNodes, collectedInfos)

        val pruned = NodePruner.prune(rawNodes)
        synchronized(nodeLock) {
            nodeMap.clear()
            // Rebuild ID lookup using original sourceIndex so skipped nodes never shift click targets.
            for (prunedNode in pruned.nodes) {
                val srcIdx = prunedNode.sourceIndex
                if (srcIdx in collectedInfos.indices) {
                    nodeMap[prunedNode.id] = collectedInfos[srcIdx]
                }
            }
        }

        _state.value = AccessibilitySnapshotState(
            connected = true,
            activePackage = pkg,
            blockedByGuard = false,
            prunedNodeCount = pruned.nodes.size,
            estimatedTokens = pruned.estimatedTokens,
            screenJson = pruned.json
        )
        return pruned
    }

    fun clickNode(id: Int): Boolean {
        if (PackageGuard.isBlocked(getCurrentPackage())) return false
        val node = synchronized(nodeLock) { nodeMap[id] } ?: return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun inputText(id: Int, text: String): Boolean {
        if (PackageGuard.isBlocked(getCurrentPackage())) return false
        val node = synchronized(nodeLock) { nodeMap[id] } ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun clickXy(x: Float, y: Float): Boolean {
        if (PackageGuard.isBlocked(getCurrentPackage())) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun scrollScreen(direction: String): Boolean {
        if (PackageGuard.isBlocked(getCurrentPackage())) return false
        val metrics = resources.displayMetrics
        val cx = metrics.widthPixels / 2f
        val startY = metrics.heightPixels * 0.72f
        val endY = metrics.heightPixels * 0.28f
        val path = Path().apply {
            when (direction.lowercase()) {
                "down" -> { moveTo(cx, startY); lineTo(cx, endY) }
                "up" -> { moveTo(cx, endY); lineTo(cx, startY) }
                "right" -> { moveTo(metrics.widthPixels * 0.8f, metrics.heightPixels / 2f); lineTo(metrics.widthPixels * 0.2f, metrics.heightPixels / 2f) }
                "left" -> { moveTo(metrics.widthPixels * 0.2f, metrics.heightPixels / 2f); lineTo(metrics.widthPixels * 0.8f, metrics.heightPixels / 2f) }
                else -> return false
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        outRaw: MutableList<RawUiNode>,
        outInfos: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null || outRaw.size >= 250) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
        val role = node.className?.toString()?.substringAfterLast('.')?.lowercase().orEmpty()
        val interactive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable

        if (interactive || label.isNotEmpty()) {
            outRaw.add(
                RawUiNode(
                    label = label,
                    role = role,
                    cx = rect.centerX(),
                    cy = rect.centerY(),
                    isInteractive = interactive
                )
            )
            outInfos.add(node)
        }

        for (i in 0 until node.childCount) {
            collectNodes(node.getChild(i), outRaw, outInfos)
        }
    }

    private fun clearNodeMap() {
        synchronized(nodeLock) {
            nodeMap.clear()
        }
    }
}
