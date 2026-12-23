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
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.ContextCompat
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
 * - Hold-to-talk: hold >= 180 ms -> records continuously bypassing wake phrase & VAD cutoffs,
 *   release -> transcribes & executes immediately with zero silence-hangover wait.
 * - Quick tap: toggles Focus Mode recording on/off (tap once, speak naturally, tap again).
 * - Drag: moves orb anywhere and snaps cleanly to the nearest screen edge.
 */
class FloatingBubbleService : Service() {
    companion object {
        const val ACTION_SHOW = "com.jarvis.core.action.BUBBLE_SHOW"
        const val ACTION_HIDE = "com.jarvis.core.action.BUBBLE_HIDE"

        private const val HOLD_THRESHOLD_MS = 180L
        private const val BUBBLE_SIZE_DP = 58
        private const val COLOR_IDLE = 0xEE00695C.toInt()       // Deep teal
        private const val COLOR_LISTENING = 0xEE00897B.toInt()  // Active teal
        private const val COLOR_RECORDING = 0xFFE53935.toInt()  // Focus recording coral-red

        private val _isVisible = MutableStateFlow(false)
        val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var bubbleView: TextView? = null
    private var bubbleBg: GradientDrawable? = null
    private var params: WindowManager.LayoutParams? = null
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
        if (bubbleView != null) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val sizePx = (BUBBLE_SIZE_DP * density).toInt()
        val edgeMarginPx = (12 * density).toInt()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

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
            contentDescription = "Lili Focus Mode bubble. Tap or hold to speak."
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - sizePx - edgeMarginPx
            y = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        }
        params = lp

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var downTimeMs = 0L
        var moved = false
        var startedHoldRecording = false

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

                    // Schedule hold-to-talk only if not already recording.
                    holdStartRunnable?.let { mainHandler.removeCallbacks(it) }
                    val r = Runnable {
                        if (!moved && !VoiceForegroundService.state.value.focusRecording) {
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
                    }
                    if (moved && !startedHoldRecording) {
                        currentParams.x = startX + dx.toInt()
                        currentParams.y = (startY + dy.toInt()).coerceIn(
                            0,
                            (resources.displayMetrics.heightPixels - sizePx).coerceAtLeast(0)
                        )
                        try {
                            wm.updateViewLayout(orb, currentParams)
                        } catch (_: IllegalArgumentException) {
                            // View already detached.
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holdStartRunnable?.let { mainHandler.removeCallbacks(it) }
                    holdStartRunnable = null

                    if (startedHoldRecording) {
                        startedHoldRecording = false
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        stopFocusRecordingAndDispatch()
                    } else if (!moved && event.actionMasked == MotionEvent.ACTION_UP &&
                        (System.currentTimeMillis() - downTimeMs) < 500L
                    ) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (VoiceForegroundService.state.value.focusRecording) {
                            stopFocusRecordingAndDispatch()
                        } else {
                            startFocusRecording()
                        }
                    } else if (moved) {
                        // Snap neatly to left or right screen edge.
                        val screenW = resources.displayMetrics.widthPixels
                        val mid = currentParams.x + (sizePx / 2)
                        currentParams.x = if (mid < screenW / 2) edgeMarginPx else screenW - sizePx - edgeMarginPx
                        try {
                            wm.updateViewLayout(orb, currentParams)
                        } catch (_: IllegalArgumentException) {
                            // Ignore.
                        }
                    }
                    true
                }

                else -> false
            }
        }

        try {
            wm.addView(orb, lp)
            bubbleView = orb
            _isVisible.value = true
        } catch (_: Throwable) {
            bubbleView = null
            _isVisible.value = false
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

    private fun startFocusRecording() {
        // Ensure the single microphone service is running before arming focus capture.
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
        val view = bubbleView
        if (view != null) {
            try {
                windowManager?.removeView(view)
            } catch (_: Throwable) {
                // Already removed.
            }
        }
        bubbleView = null
        bubbleBg = null
        params = null
        _isVisible.value = false
    }
}
