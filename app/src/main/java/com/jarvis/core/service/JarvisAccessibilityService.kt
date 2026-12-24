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

        @Volatile
        var onContactAliasLearned: ((spoken: String, actual: String) -> Unit)? = null
    }

    // Maps PrunedNode.id -> AccessibilityNodeInfo for click_node / input_text execution.
    private val nodeLock = Any()
    private val nodeMap = mutableMapOf<Int, AccessibilityNodeInfo>()
    private var pruneThread: android.os.HandlerThread? = null
    private var pruneHandler: android.os.Handler? = null

    @Volatile
    private var lastPruneTimeMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val thread = android.os.HandlerThread("lili-a11y-prune").apply { start() }
        pruneThread = thread
        pruneHandler = android.os.Handler(thread.looper)
        _state.value = _state.value.copy(connected = true)
    }

    @Volatile
    private var pendingContactQuery: String? = null

    @Volatile
    private var pendingContactExpiryMs: Long = 0L

    fun armContactAliasLearning(spokenContact: String, windowMs: Long = 15_000L) {
        val cleaned = spokenContact.trim()
        if (cleaned.isEmpty()) return
        pendingContactQuery = cleaned
        pendingContactExpiryMs = System.currentTimeMillis() + windowMs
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

        // Offline auto-learn: if user taps a WhatsApp chat right after an unmatched search,
        // remember what Whisper heard -> actual chat name (no READ_CONTACTS needed).
        val pending = pendingContactQuery
        if (pending != null &&
            event?.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED &&
            pkg.contains("whatsapp", ignoreCase = true)
        ) {
            if (System.currentTimeMillis() <= pendingContactExpiryMs) {
                val tapped = extractClickedContactName(event)
                if (tapped != null) {
                    pendingContactQuery = null
                    onContactAliasLearned?.invoke(pending, tapped)
                }
            } else {
                pendingContactQuery = null
            }
        }

        // Throttle heavy tree walks (off main thread) so scrolling/typing stays butter-smooth.
        val isWindowChange = event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val now = System.currentTimeMillis()
        if (!isWindowChange && (now - lastPruneTimeMs) < 450L) {
            return
        }
        lastPruneTimeMs = now
        val handler = pruneHandler
        if (handler != null) {
            handler.post {
                try {
                    captureAndPruneCurrentScreen(pkg)
                } catch (_: Throwable) {
                    // Window may have detached mid-walk.
                }
            }
        } else {
            captureAndPruneCurrentScreen(pkg)
        }
    }

    private fun extractClickedContactName(event: AccessibilityEvent): String? {
        val candidates = mutableListOf<String>()
        event.text?.forEach { cs ->
            val s = cs?.toString()?.trim().orEmpty()
            if (s.isNotEmpty()) candidates.add(s)
        }
        event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
        val source = event.source
        if (source != null) {
            source.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
            for (i in 0 until source.childCount.coerceAtMost(4)) {
                val ch = source.getChild(i) ?: continue
                ch.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
            }
        }
        val ignored = setOf("search", "back", "clear", "cancel", "close", "send", "attach", "camera", "more options")
        return candidates.firstOrNull { c ->
            val lower = c.lowercase()
            c.length in 2..40 &&
                lower !in ignored &&
                !lower.contains("ask meta ai") &&
                !lower.contains("unread message") &&
                !c.all { it.isDigit() || it == ':' || it == ' ' }
        }
    }

    override fun onInterrupt() {
        clearNodeMap()
    }

    override fun onDestroy() {
        clearNodeMap()
        pruneHandler?.removeCallbacksAndMessages(null)
        pruneHandler = null
        pruneThread?.quitSafely()
        pruneThread = null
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

    fun performGlobalNavAction(action: String): Boolean {
        return when (action.lowercase()) {
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "lock_screen" -> {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                } else {
                    false
                }
            }
            "app_drawer" -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                try {
                    Thread.sleep(280L)
                } catch (_: InterruptedException) {
                    // Continue.
                }
                val metrics = resources.displayMetrics
                val cx = metrics.widthPixels / 2f
                val path = Path().apply {
                    moveTo(cx, metrics.heightPixels * 0.85f)
                    lineTo(cx, metrics.heightPixels * 0.25f)
                }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
                    .build()
                dispatchGesture(gesture, null, null)
            }
            else -> false
        }
    }

    fun waitForForegroundPackage(expectedContains: String, timeoutMs: Long = 2_500L): Boolean {
        val needle = expectedContains.trim().lowercase()
        if (needle.isEmpty()) return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val pkg = getCurrentPackage().lowercase()
            if (pkg.contains(needle)) return true
            try {
                Thread.sleep(150L)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return getCurrentPackage().lowercase().contains(needle)
    }

    fun clickSearchControl(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (PackageGuard.isBlocked(pkg)) return false

        var bestScore = 0
        var bestNode: AccessibilityNodeInfo? = null

        fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            var cur: AccessibilityNodeInfo? = node
            var hops = 0
            while (cur != null && hops < 4) {
                if (cur.isClickable && cur.isEnabled) return cur
                cur = cur.parent
                hops++
            }
            return null
        }

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40) return
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val resId = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                val score = when {
                    text == "search" || desc == "search" -> 100
                    resId.contains("menuitem_search") || resId.contains("search_bar") ||
                        resId.contains("search_src_text") || resId.contains("toolbar_search") -> 95
                    text.contains("ask meta ai or search") || desc.contains("ask meta ai or search") -> 92
                    text.contains("search") || desc.contains("search") || resId.contains("search") -> 75
                    else -> 0
                }
                if (score > bestScore) {
                    val target = if (node.isEditable) node else findClickableTarget(node)
                    if (target != null) {
                        bestScore = score
                        bestNode = target
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        return bestNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    fun clickNodeByLabel(targetLabel: String, fuzzyContact: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (PackageGuard.isBlocked(pkg)) return false
        val isWhatsApp = pkg.contains("whatsapp", ignoreCase = true)
        val cleaned = targetLabel.trim().lowercase()
            .replace(Regex("\\s+(?:page|tab|button|section|screen|icon|option)$"), "")
            .trim()
        if (cleaned.isEmpty()) return false

        val synonyms = buildList {
            add(cleaned)
            if (pkg.contains("youtube", ignoreCase = true) && cleaned == "reels") {
                add("shorts")
            }
        }

        var bestScore = 0
        var bestNode: AccessibilityNodeInfo? = null

        fun isAvatarOrDpNode(node: AccessibilityNodeInfo): Boolean {
            val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
            val cls = node.className?.toString()?.substringAfterLast('.')?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            return id.contains("contact_photo") ||
                id.contains("profile_pic") ||
                id.contains("avatar") ||
                id.contains("photo") ||
                id.contains("picture") ||
                desc.contains("profile picture") ||
                desc.contains("profile photo") ||
                desc.contains("group icon") ||
                (isWhatsApp && fuzzyContact && (cls == "imageview" || cls == "imagebutton"))
        }

        fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            var cur: AccessibilityNodeInfo? = node
            var hops = 0
            while (cur != null && hops < 5) {
                if (cur.isClickable && cur.isEnabled) {
                    if (isWhatsApp && fuzzyContact && isAvatarOrDpNode(cur)) {
                        // Never click the DP preview button when opening a chat!
                        cur = cur.parent
                        hops++
                        continue
                    }
                    return cur
                }
                cur = cur.parent
                hops++
            }
            return null
        }

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40) return
            if (node.isVisibleToUser) {
                val skipSelf = isWhatsApp && fuzzyContact && isAvatarOrDpNode(node)
                if (!skipSelf) {
                    val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                    val resId = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                    val isContactNameField = isWhatsApp && fuzzyContact && (
                        resId.contains("conversations_row_contact_name") ||
                            resId.contains("row_contact_name") ||
                            resId == "contact_name" ||
                            resId == "name"
                        )
                    // Prefer actual visible text over contentDescription/resId for chat rows.
                    val candidates = if (isWhatsApp && fuzzyContact) {
                        listOf(text, desc).filter { it.isNotEmpty() }
                    } else {
                        listOf(text, desc, resId).filter { it.isNotEmpty() }
                    }
                    for (target in synonyms) {
                        for ((idx, c) in candidates.withIndex()) {
                            val baseScore = if (fuzzyContact) {
                                com.jarvis.core.agent.ContactNameMatcher.score(target, c)
                            } else {
                                when {
                                    c == target -> 100
                                    c.startsWith(target) -> 80 - (c.length - target.length).coerceAtMost(20)
                                    c.contains(target) -> 55 - (c.length - target.length).coerceAtMost(20)
                                    else -> 0
                                }
                            }
                            if (baseScore > 0) {
                                val bonus = when {
                                    isContactNameField -> 30
                                    isWhatsApp && fuzzyContact && idx == 0 -> 15
                                    else -> 0
                                }
                                val totalScore = baseScore + bonus
                                if (totalScore > bestScore) {
                                    val clickable = findClickableTarget(node)
                                    if (clickable != null) {
                                        bestScore = totalScore
                                        bestNode = clickable
                                    }
                                }
                            }
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        return bestNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    /**
     * Targets the actual chat message composer box (e.g. WhatsApp `entry`),
     * explicitly skipping search bars, and falls back to clipboard paste if ACTION_SET_TEXT fails.
     */
    fun inputMessageIntoChatBox(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (PackageGuard.isBlocked(pkg)) return false

        var bestScore = -1
        var bestNode: AccessibilityNodeInfo? = null

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40) return
            if (node.isEditable && node.isEnabled && node.isVisibleToUser) {
                val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                val hint = (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    node.hintText?.toString().orEmpty()
                } else "").lowercase()
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val combined = "$id $hint $desc"

                val isSearchBar = id.contains("search") || hint.contains("search") ||
                    hint.contains("ask meta ai") || desc.contains("search")
                if (!isSearchBar) {
                    var score = 10
                    if (id == "entry" || id.contains("conversation_entry") || id.contains("message_entry")) {
                        score += 90
                    }
                    if (hint.contains("message") || desc.contains("message") || combined.contains("compose")) {
                        score += 40
                    }
                    if (node.isFocused) score += 10
                    if (score > bestScore) {
                        bestScore = score
                        bestNode = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        val target = bestNode ?: return false
        return setTextWithPasteFallback(target, text)
    }

    fun inputTextIntoFirstEditable(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (PackageGuard.isBlocked(pkg)) return false

        var focusedMatch: AccessibilityNodeInfo? = null
        var firstEditable: AccessibilityNodeInfo? = null

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40) return
            if (node.isEditable && node.isEnabled && node.isVisibleToUser) {
                if (node.isFocused) {
                    focusedMatch = node
                    return
                }
                if (firstEditable == null) firstEditable = node
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
                if (focusedMatch != null) return
            }
        }

        walk(root, 0)
        val target = focusedMatch ?: firstEditable ?: return false
        return setTextWithPasteFallback(target, text)
    }

    private fun setTextWithPasteFallback(target: AccessibilityNodeInfo, text: String): Boolean {
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        // Fallback for custom input views that reject ACTION_SET_TEXT.
        return try {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("lili_draft", text))
            target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Throwable) {
            false
        }
    }

    fun clickShutterButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (PackageGuard.isBlocked(pkg)) return false

        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.toFloat().coerceAtLeast(1f)
        val height = metrics.heightPixels.toFloat().coerceAtLeast(1f)
        val isCameraPkg = pkg.lowercase().contains("camera")

        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val fallbackBottomCenter = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40) return
            if (node.isClickable && node.isEnabled && node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val label = listOf(
                    node.contentDescription?.toString().orEmpty(),
                    node.text?.toString().orEmpty(),
                    node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                ).joinToString(" ").lowercase().trim()

                val isExcluded = SHUTTER_EXCLUDE_TERMS.any { label.contains(it) }
                if (!isExcluded) {
                    var score = 0
                    when {
                        label.contains("shutter") -> score = 100
                        label.contains("take photo") || label.contains("take picture") ||
                            label.contains("take a photo") || label.contains("click photo") -> score = 95
                        label.contains("capture photo") || label.contains("capture picture") -> score = 90
                        label.contains("capture") -> score = 70
                    }
                    if (score > 0) {
                        val cyNorm = rect.exactCenterY() / height
                        if (cyNorm in 0.55f..0.96f) score += 15
                        candidates.add(score to node)
                    } else if (isCameraPkg) {
                        val cxNorm = rect.exactCenterX() / width
                        val cyNorm = rect.exactCenterY() / height
                        val size = minOf(rect.width(), rect.height())
                        if (cxNorm in 0.35f..0.65f && cyNorm in 0.68f..0.93f && size > 60) {
                            fallbackBottomCenter.add(size to node)
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        val best = candidates.maxByOrNull { it.first }?.second
            ?: fallbackBottomCenter.maxByOrNull { it.first }?.second
            ?: return false
        return best.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        outRaw: MutableList<RawUiNode>,
        outInfos: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null || outRaw.size >= 250) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val label = text.ifEmpty { desc }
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

    private val SHUTTER_EXCLUDE_TERMS = setOf(
        "video", "mode", "switch", "flip", "settings", "flash", "timer",
        "gallery", "thumbnail", "preview", "pause", "close", "back", "cancel",
        "delete", "edit", "share", "zoom", "filter", "beauty", "hdr"
    )

    private fun clearNodeMap() {
        synchronized(nodeLock) {
            nodeMap.clear()
        }
    }
}
