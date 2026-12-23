package com.jarvis.core.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.jarvis.core.DictateActivity
import com.jarvis.core.JarvisApp
import com.jarvis.core.storage.AssistantSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Lightweight always-on-screen Focus Mode floating bubble (~0 extra model RAM).
 * - Hold-to-talk (>= 180 ms): records continuously bypassing wake phrase & VAD cutoffs.
 * - Quick tap: interrupts Kokoro speech if speaking (barge-in), otherwise toggles Focus Mode recording.
 * - Dictate badge (⌨): 1-tap opens translucent DictateActivity for keyboard-mic input.
 * - Drag: moves orb anywhere, snaps to nearest edge, persists last X/Y position,
 *   or drop on bottom `X` target to dismiss.
 * - Feedback pill: auto-dismissing overlay pill showing quick status confirmations.
 */
class FloatingBubbleService : Service() {
    companion object {
        const val ACTION_SHOW = "com.jarvis.core.action.BUBBLE_SHOW"
        const val ACTION_HIDE = "com.jarvis.core.action.BUBBLE_HIDE"

        private const val HOLD_THRESHOLD_MS = 180L
        private const val BUBBLE_SIZE_DP = 58
        private const val CONTAINER_SIZE_DP = 72
        private const val BADGE_SIZE_DP = 26
        private const val DISMISS_SIZE_DP = 64
        private const val PILL_DISMISS_MS = 2_400L

        private const val COLOR_IDLE = 0xEE00695C.toInt()       // Deep teal
        private const val COLOR_LISTENING = 0xEE00897B.toInt()  // Active teal
        private const val COLOR_RECORDING = 0xFFE53935.toInt()  // Focus recording coral-red
        private const val COLOR_SPEAKING = 0xEE1565C0.toInt()   // Barge-in ready blue
        private const val COLOR_DISMISS_IDLE = 0xCC263238.toInt()
        private const val COLOR_DISMISS_HOT = 0xEED32F2F.toInt()

        private val _isVisible = MutableStateFlow(false)
        val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

        @Volatile
        private var activeInstance: FloatingBubbleService? = null

        /** Shows a brief auto-dismissing confirmation pill when the bubble overlay is active. */
        fun showFeedbackPill(text: String, durationMs: Long = PILL_DISMISS_MS) {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.showFeedbackPillInternal(cleaned.take(80), durationMs)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var bubbleContainer: FrameLayout? = null
    private var bubbleView: TextView? = null
    private var bubbleBg: GradientDrawable? = null
    private var params: WindowManager.LayoutParams? = null
    private var dismissView: TextView? = null
    private var dismissBg: GradientDrawable? = null
    private var pillView: TextView? = null
    private var hidePillRunnable: Runnable? = null
    private var holdStartRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            removeBubble()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            removeBubble()
            stopSelf()
            return START_NOT_STICKY
        }

        ensureBubbleShown()
        return START_STICKY
    }

    override fun onDestroy() {
        removeBubble()
        scope.cancel()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureBubbleShown() {
        if (bubbleContainer != null) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm
        activeInstance = this

        val density = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val containerPx = (CONTAINER_SIZE_DP * density).toInt()
        val orbPx = (BUBBLE_SIZE_DP * density).toInt()
        val badgePx = (BADGE_SIZE_DP * density).toInt()
        val edgeMarginPx = (8 * density).toInt()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val container = FrameLayout(this)

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_IDLE)
            setStroke((2 * density).toInt(), 0xCCFFFFFF.toInt())
        }
        bubbleBg = bg

        val orb = TextView(this).apply {
            text = "Lili"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            background = bg
            elevation = 8 * density
            contentDescription = "Lili Focus Mode bubble. Tap to speak or stop speech, hold to talk."
        }
        val orbLp = FrameLayout.LayoutParams(orbPx, orbPx, Gravity.TOP or Gravity.START)
        container.addView(orb, orbLp)

        val badgeBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xEE1F2937.toInt())
            setStroke((1.5f * density).toInt(), 0xDDFFFFFF.toInt())
        }
        val dictateBadge = TextView(this).apply {
            text = "⌨"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            background = badgeBg
            elevation = 10 * density
            contentDescription = "Open keyboard dictation"
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                openDictateActivity()
            }
        }
        val badgeLp = FrameLayout.LayoutParams(badgePx, badgePx, Gravity.BOTTOM or Gravity.END)
        container.addView(dictateBadge, badgeLp)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val saved = try {
            JarvisApp.instance.assistantSettings.current()
        } catch (_: Throwable) {
            AssistantSettings()
        }
        val initialX = if (saved.bubbleX != AssistantSettings.UNSET_POS) {
            saved.bubbleX.coerceIn(0, (screenW - containerPx).coerceAtLeast(0))
        } else {
            (screenW - containerPx - edgeMarginPx).coerceAtLeast(0)
        }
        val initialY = if (saved.bubbleY != AssistantSettings.UNSET_POS) {
            saved.bubbleY.coerceIn(0, (screenH - containerPx).coerceAtLeast(0))
        } else {
            (screenH * 0.42f).toInt()
        }

        val lp = WindowManager.LayoutParams(
            containerPx,
            containerPx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
        }
        params = lp

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var downTimeMs = 0L
        var moved = false
        var startedHoldRecording = false
        var overDismissZone = false

        orb.setOnTouchListener { view, event ->
            val currentParams = params ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = currentParams.x
                    startY = currentParams.y
                    downTimeMs = System.currentTimeMillis()
                    moved = false
                    startedHoldRecording = false
                    overDismissZone = false

                    // Schedule hold-to-talk only if not already recording or speaking.
                    holdStartRunnable?.let { mainHandler.removeCallbacks(it) }
                    val r = Runnable {
                        if (!moved &&
                            !VoiceForegroundService.state.value.focusRecording &&
                            !isTtsSpeakingSafe()
                        ) {
                            startedHoldRecording = true
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            startFocusRecording()
                        }
                    }
                    holdStartRunnable = r
                    mainHandler.postDelayed(r, HOLD_THRESHOLD_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                        holdStartRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (!startedHoldRecording) {
                            showDismissTarget(overlayType, density)
                        }
                    }
                    if (moved && !startedHoldRecording) {
                        val curW = resources.displayMetrics.widthPixels
                        val curH = resources.displayMetrics.heightPixels
                        currentParams.x = (startX + dx.toInt()).coerceIn(-containerPx / 4, curW - containerPx / 2)
                        currentParams.y = (startY + dy.toInt()).coerceIn(0, (curH - containerPx).coerceAtLeast(0))
                        try {
                            wm.updateViewLayout(container, currentParams)
                        } catch (_: IllegalArgumentException) {
                            // View already detached.
                        }
                        val hot = isInDismissZone(event.rawX, event.rawY, curW, curH, density)
                        if (hot != overDismissZone) {
                            overDismissZone = hot
                            dismissBg?.setColor(if (hot) COLOR_DISMISS_HOT else COLOR_DISMISS_IDLE)
                            dismissView?.animate()?.scaleX(if (hot) 1.2f else 1.0f)?.scaleY(if (hot) 1.2f else 1.0f)
                                ?.setDuration(90)?.start()
                            if (hot) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holdStartRunnable?.let { mainHandler.removeCallbacks(it) }
                    holdStartRunnable = null
                    hideDismissTarget()

                    if (startedHoldRecording) {
                        startedHoldRecording = false
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        stopFocusRecordingAndDispatch()
                        showFeedbackPillInternal("Processing speech...", 1_800L)
                    } else if (!moved && event.actionMasked == MotionEvent.ACTION_UP &&
                        (System.currentTimeMillis() - downTimeMs) < 500L
                    ) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        when {
                            isTtsSpeakingSafe() -> {
                                stopTtsBargeIn()
                            }
                            VoiceForegroundService.state.value.focusRecording -> {
                                stopFocusRecordingAndDispatch()
                                showFeedbackPillInternal("Processing speech...", 1_800L)
                            }
                            else -> {
                                startFocusRecording()
                            }
                        }
                    } else if (moved) {
                        val curW = resources.displayMetrics.widthPixels
                        val curH = resources.displayMetrics.heightPixels
                        if (overDismissZone && event.actionMasked == MotionEvent.ACTION_UP) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            removeBubble()
                            stopSelf()
                            return@setOnTouchListener true
                        }
                        // Snap neatly to left or right screen edge and persist.
                        val mid = currentParams.x + (containerPx / 2)
                        currentParams.x = if (mid < curW / 2) edgeMarginPx else curW - containerPx - edgeMarginPx
                        currentParams.y = currentParams.y.coerceIn(0, (curH - containerPx).coerceAtLeast(0))
                        try {
                            wm.updateViewLayout(container, currentParams)
                        } catch (_: IllegalArgumentException) {
                            // Ignore.
                        }
                        persistPosition(currentParams.x, currentParams.y)
                    }
                    true
                }

                else -> false
            }
        }

        try {
            wm.addView(container, lp)
            bubbleContainer = container
            bubbleView = orb
            _isVisible.value = true
        } catch (_: Throwable) {
            bubbleContainer = null
            bubbleView = null
            _isVisible.value = false
            activeInstance = null
            stopSelf()
            return
        }

        scope.launch {
            VoiceForegroundService.state.collectLatest { st ->
                val bgDrawable = bubbleBg ?: return@collectLatest
                val view = bubbleView ?: return@collectLatest
                when {
                    st.focusRecording -> {
                        bgDrawable.setColor(COLOR_RECORDING)
                        view.text = "●"
                        view.animate().scaleX(1.16f).scaleY(1.16f).setDuration(100).start()
                    }
                    st.ttsSpeaking -> {
                        bgDrawable.setColor(COLOR_SPEAKING)
                        view.text = "■"
                        view.animate().scaleX(1.06f).scaleY(1.06f).setDuration(100).start()
                    }
                    st.isRunning -> {
                        bgDrawable.setColor(COLOR_LISTENING)
                        view.text = "Lili"
                        view.animate().scaleX(1.0f).scaleY(1.0f).setDuration(100).start()
                    }
                    else -> {
                        bgDrawable.setColor(COLOR_IDLE)
                        view.text = "Lili"
                        view.animate().scaleX(1.0f).scaleY(1.0f).setDuration(100).start()
                    }
                }
            }
        }
    }

    private fun isInDismissZone(rawX: Float, rawY: Float, screenW: Int, screenH: Int, density: Float): Boolean {
        val centerX = screenW / 2f
        val centerY = screenH - (76f * density)
        val radius = 64f * density
        val dx = rawX - centerX
        val dy = rawY - centerY
        return (dx * dx + dy * dy) <= (radius * radius)
    }

    private fun showDismissTarget(overlayType: Int, density: Float) {
        if (dismissView != null) return
        val wm = windowManager ?: return
        val sizePx = (DISMISS_SIZE_DP * density).toInt()
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_DISMISS_IDLE)
            setStroke((2 * density).toInt(), 0xCCFFFFFF.toInt())
        }
        dismissBg = bg
        val tv = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            background = bg
            elevation = 12 * density
        }
        val lp = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (44 * density).toInt()
        }
        try {
            wm.addView(tv, lp)
            dismissView = tv
        } catch (_: Throwable) {
            dismissView = null
        }
    }

    private fun hideDismissTarget() {
        val tv = dismissView ?: return
        dismissView = null
        dismissBg = null
        try {
            windowManager?.removeView(tv)
        } catch (_: Throwable) {
            // Already removed.
        }
    }

    private fun showFeedbackPillInternal(message: String, durationMs: Long) {
        val wm = windowManager ?: return
        hidePillRunnable?.let { mainHandler.removeCallbacks(it) }
        val existing = pillView
        if (existing != null) {
            existing.text = message
            existing.visibility = View.VISIBLE
        } else {
            val density = resources.displayMetrics.density
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * density
                setColor(0xE6111827.toInt())
                setStroke((1 * density).toInt(), 0x55FFFFFF.toInt())
            }
            val tv = TextView(this).apply {
                text = message
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(
                    (14 * density).toInt(),
                    (8 * density).toInt(),
                    (14 * density).toInt(),
                    (8 * density).toInt()
                )
                background = bg
                elevation = 10 * density
            }
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (68 * density).toInt()
            }
            try {
                wm.addView(tv, lp)
                pillView = tv
            } catch (_: Throwable) {
                pillView = null
                return
            }
        }

        val hide = Runnable { removeFeedbackPill() }
        hidePillRunnable = hide
        mainHandler.postDelayed(hide, durationMs.coerceIn(800L, 6_000L))
    }

    private fun removeFeedbackPill() {
        hidePillRunnable?.let { mainHandler.removeCallbacks(it) }
        hidePillRunnable = null
        val tv = pillView ?: return
        pillView = null
        try {
            windowManager?.removeView(tv)
        } catch (_: Throwable) {
            // Already removed.
        }
    }

    private fun isTtsSpeakingSafe(): Boolean {
        return try {
            JarvisApp.instance.ttsEngine.isSpeaking
        } catch (_: Throwable) {
            false
        }
    }

    private fun stopTtsBargeIn() {
        try {
            JarvisApp.instance.ttsEngine.stop()
            showFeedbackPillInternal("Stopped speaking", 1_400L)
        } catch (_: Throwable) {
            // Ignore.
        }
    }

    private fun openDictateActivity() {
        val intent = Intent(this, DictateActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(intent)
        } catch (_: Throwable) {
            // Ignore.
        }
    }

    private fun persistPosition(x: Int, y: Int) {
        try {
            JarvisApp.instance.assistantSettings.setBubblePosition(x, y)
        } catch (_: Throwable) {
            // Ignore if app not initialized.
        }
    }

    private fun startFocusRecording() {
        if (!VoiceForegroundService.state.value.isRunning) {
            val startIntent = Intent(this, VoiceForegroundService::class.java).apply {
                action = VoiceForegroundService.ACTION_START
            }
            ContextCompat.startForegroundService(this, startIntent)
        }
        VoiceForegroundService.beginFocusCapture()
    }

    private fun stopFocusRecordingAndDispatch() {
        VoiceForegroundService.endFocusCaptureAndDispatch()
    }

    private fun removeBubble() {
        holdStartRunnable?.let { mainHandler.removeCallbacks(it) }
        holdStartRunnable = null
        hideDismissTarget()
        removeFeedbackPill()
        val container = bubbleContainer
        if (container != null) {
            try {
                windowManager?.removeView(container)
            } catch (_: Throwable) {
                // Already removed.
            }
        }
        bubbleContainer = null
        bubbleView = null
        bubbleBg = null
        params = null
        if (activeInstance === this) activeInstance = null
        _isVisible.value = false
    }
}
