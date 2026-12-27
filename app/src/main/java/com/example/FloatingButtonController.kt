package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.widget.ImageButton
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/**
 * Manages the lightweight native `WindowManager` floating save button anchored
 * to the right screen edge.
 *
 * Key guarantees:
 * - Spring slide-in physics (`DAMPING_RATIO_MEDIUM_BOUNCY`, `STIFFNESS_LOW`).
 * - `translationX` is clamped on every frame so the button never clips past the
 *   screen edge or reveals a blank sliver.
 * - Remains clickable throughout its slide-in animation with idempotent tap debouncing.
 * - Visible for 5 seconds per clip change; rapid successive clips reset the timer
 *   without stacking duplicate overlay windows.
 * - Exits smoothly over 200 ms (fade-out + slide-out), then removes itself cleanly.
 */
class FloatingButtonController(
    private val context: Context,
    private val onSaveClicked: () -> Unit
) {

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: View? = null
    private var buttonView: ImageButton? = null
    private var springAnimation: SpringAnimation? = null

    private var isShowing = false
    private var isExiting = false
    private var lastClickElapsedMs = 0L

    private val autoHideRunnable = Runnable { hideWithAnimation() }

    /** Exposes whether the floating overlay is currently attached and visible. */
    val isVisible: Boolean
        get() = isShowing && rootView != null

    /**
     * Shows the floating button or resets its 5-second auto-hide timer if already visible.
     * Silently returns `false` if `SYSTEM_ALERT_WINDOW` has been revoked.
     */
    fun show(): Boolean {
        if (!Settings.canDrawOverlays(context)) {
            removeImmediately()
            return false
        }
        val wm = windowManager ?: return false

        mainHandler.removeCallbacks(autoHideRunnable)

        if (isShowing && rootView != null && buttonView != null) {
            if (isExiting) {
                isExiting = false
                buttonView?.animate()?.cancel()
                buttonView?.alpha = 1f
                startSpringSlideIn(buttonView ?: return false)
            }
            mainHandler.postDelayed(autoHideRunnable, VISIBLE_DURATION_MS)
            return true
        }

        val view = inflateOverlayView() ?: return false
        val button = view.findViewById<ImageButton>(R.id.floating_save_button) ?: return false

        val density = context.resources.displayMetrics.density
        val offScreenOffsetPx = OFF_SCREEN_OFFSET_DP * density

        val params = createLayoutParams()
        button.alpha = 1f
        button.translationX = offScreenOffsetPx
        button.isEnabled = true

        return try {
            wm.addView(view, params)
            rootView = view
            buttonView = button
            isShowing = true
            isExiting = false

            startSpringSlideIn(button)
            mainHandler.postDelayed(autoHideRunnable, VISIBLE_DURATION_MS)
            true
        } catch (_: SecurityException) {
            cleanReferences()
            false
        } catch (_: WindowManager.BadTokenException) {
            cleanReferences()
            false
        } catch (_: IllegalArgumentException) {
            cleanReferences()
            false
        }
    }

    /** Animates the floating button out (fade + slide right over 200 ms) and detaches it. */
    fun hideWithAnimation() {
        mainHandler.removeCallbacks(autoHideRunnable)
        val button = buttonView
        if (!isShowing || button == null) {
            removeImmediately()
            return
        }
        if (isExiting) return
        isExiting = true

        springAnimation?.cancel()
        springAnimation = null

        val density = context.resources.displayMetrics.density
        val offScreenOffsetPx = OFF_SCREEN_OFFSET_DP * density

        button.animate()
            .alpha(0f)
            .translationX(offScreenOffsetPx)
            .setDuration(EXIT_DURATION_MS)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { removeImmediately() }
            .start()
    }

    /** Immediately cancels animations, timers, and detaches the overlay view. */
    fun removeImmediately() {
        mainHandler.removeCallbacks(autoHideRunnable)
        springAnimation?.cancel()
        springAnimation = null
        buttonView?.animate()?.cancel()

        val view = rootView
        val wm = windowManager
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: IllegalArgumentException) {
                // View was already detached by the system.
            } catch (_: SecurityException) {
                // Overlay permission revoked while removing view.
            }
        }
        cleanReferences()
    }

    @SuppressLint("InflateParams")
    private fun inflateOverlayView(): View? {
        val inflater = LayoutInflater.from(context)
        val view = inflater.inflate(R.layout.view_floating_button, null)
        val button = view.findViewById<ImageButton>(R.id.floating_save_button)

        button.setOnClickListener {
            val now = SystemClock.elapsedRealtime()
            if (now - lastClickElapsedMs < CLICK_DEBOUNCE_MS) {
                return@setOnClickListener
            }
            lastClickElapsedMs = now
            // Hide immediately after capturing the tap to avoid double launches.
            hideWithAnimation()
            onSaveClicked()
        }

        // Respect system gesture / display cutout safe areas when available.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.setOnApplyWindowInsetsListener { v, insets ->
                val cutoutRight = insets.displayCutout?.safeInsetRight ?: 0
                val baseEnd = (BASE_END_PADDING_DP * context.resources.displayMetrics.density).toInt()
                v.setPaddingRelative(
                    v.paddingStart,
                    v.paddingTop,
                    baseEnd + cutoutRight,
                    v.paddingBottom
                )
                insets
            }
        }
        return view
    }

    private fun startSpringSlideIn(button: ImageButton) {
        springAnimation?.cancel()

        val density = context.resources.displayMetrics.density
        val maxLeftOvershootPx = MAX_LEFT_OVERSHOOT_DP * density
        val maxRightOffsetPx = OFF_SCREEN_OFFSET_DP * density

        val startX = button.translationX.coerceIn(-maxLeftOvershootPx, maxRightOffsetPx)
        button.translationX = startX

        val spring = SpringAnimation(button, DynamicAnimation.TRANSLATION_X, 0f).apply {
            spring = SpringForce(0f).apply {
                dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
                stiffness = SpringForce.STIFFNESS_LOW
            }
            setStartValue(if (startX <= 0f) maxRightOffsetPx else startX)
            addUpdateListener { _, value, _ ->
                // Clamp translationX strictly inside the overlay headroom on every frame
                // to guarantee zero clipping past the screen edge or blank sliver.
                val clamped = clampTranslationX(value, maxLeftOvershootPx, maxRightOffsetPx)
                if (button.translationX != clamped) {
                    button.translationX = clamped
                }
            }
        }
        springAnimation = spring
        spring.start()
    }

    private fun createLayoutParams(): WindowManager.LayoutParams {
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun cleanReferences() {
        rootView = null
        buttonView = null
        isShowing = false
        isExiting = false
    }

    companion object {
        const val VISIBLE_DURATION_MS = 5_000L
        const val EXIT_DURATION_MS = 200L
        const val CLICK_DEBOUNCE_MS = 600L

        private const val BASE_END_PADDING_DP = 12f
        private const val OFF_SCREEN_OFFSET_DP = 60f
        private const val MAX_LEFT_OVERSHOOT_DP = 14f

        /** Pure helper exposed for unit tests verifying per-frame bounds clamping. */
        fun clampTranslationX(
            rawValue: Float,
            maxLeftOvershootPx: Float,
            maxRightOffsetPx: Float
        ): Float = rawValue.coerceIn(-maxLeftOvershootPx, maxRightOffsetPx)
    }
}
