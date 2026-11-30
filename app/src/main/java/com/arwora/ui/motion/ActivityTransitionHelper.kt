package com.arwora.ui.motion

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.arwora.R

/**
 * Centralized Activity & View motion helpers ensuring fluid 60/120 FPS transitions,
 * display-paced hardware acceleration, and physics-based AndroidX [SpringAnimation]
 * touch micro-interactions while respecting system animation scales.
 */
object ActivityTransitionHelper {

    fun areAnimatorsActive(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)
        } else {
            true
        }
    }

    /**
     * Enforces window-level hardware acceleration and requests the display's highest supported
     * refresh rate (90/120Hz where hardware permits) without blocking startup or failing on legacy APIs.
     */
    fun enableHighRefreshRateAndHardwareAcceleration(window: Window?) {
        if (window == null) return
        runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val display = window.decorView.display ?: window.windowManager?.defaultDisplay
                val bestMode = display?.supportedModes?.maxByOrNull { it.refreshRate }
                if (bestMode != null && window.attributes.preferredDisplayModeId != bestMode.modeId) {
                    val attrs = window.attributes
                    attrs.preferredDisplayModeId = bestMode.modeId
                    window.attributes = attrs
                }
            }
        }
    }

    fun startActivityWithTransition(
        context: Context,
        intent: Intent,
        useFade: Boolean = false
    ) {
        val enterAnim = if (useFade) R.anim.fade_in else R.anim.slide_in_right
        val exitAnim = if (useFade) R.anim.fade_out else R.anim.slide_out_left

        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        }

        if (!areAnimatorsActive()) {
            context.startActivity(intent)
            return
        }

        val options = runCatching {
            ActivityOptions.makeCustomAnimation(context, enterAnim, exitAnim).toBundle()
        }.getOrNull()

        if (options != null) {
            context.startActivity(intent, options)
        } else {
            context.startActivity(intent)
            @Suppress("DEPRECATION")
            context.overridePendingTransition(enterAnim, exitAnim)
        }
    }

    fun applyOpenTransition(activity: Activity, useFade: Boolean = false) {
        if (!areAnimatorsActive()) return
        val enterAnim = if (useFade) R.anim.fade_in else R.anim.slide_in_right
        val exitAnim = if (useFade) R.anim.fade_out else R.anim.slide_out_left
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                activity.overrideActivityTransition(
                    Activity.OVERRIDE_TRANSITION_OPEN,
                    enterAnim,
                    exitAnim
                )
            }
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(enterAnim, exitAnim)
        }
    }

    fun applyFinishTransition(activity: Activity, useFade: Boolean = false) {
        if (!areAnimatorsActive()) return
        val enterAnim = if (useFade) R.anim.fade_in else R.anim.slide_in_left
        val exitAnim = if (useFade) R.anim.fade_out else R.anim.slide_out_right
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                activity.overrideActivityTransition(
                    Activity.OVERRIDE_TRANSITION_CLOSE,
                    enterAnim,
                    exitAnim
                )
            }
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(enterAnim, exitAnim)
        }
    }
}

/**
 * Applies a GPU-accelerated AndroidX [SpringAnimation] scale micro-interaction (`0.95f` on press
 * down, springing back to `1.0f` on release with [SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY] and
 * [SpringForce.STIFFNESS_MEDIUM]) plus subtle keyboard-tap haptic feedback to View buttons/cards.
 */
@SuppressLint("ClickableViewAccessibility")
fun View.applySpringTouchFeedback(
    pressedScale: Float = 0.95f,
    enableHaptic: Boolean = true
) {
    var scaleXAnim: SpringAnimation? = null
    var scaleYAnim: SpringAnimation? = null

    fun ensureSpring(property: DynamicAnimation.ViewProperty, existing: SpringAnimation?): SpringAnimation {
        return existing ?: SpringAnimation(this, property, 1f).apply {
            spring = SpringForce(1f).apply {
                stiffness = SpringForce.STIFFNESS_MEDIUM
                dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
            }
        }
    }

    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (enableHaptic) {
                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                }
                if (ActivityTransitionHelper.areAnimatorsActive()) {
                    scaleXAnim = ensureSpring(DynamicAnimation.SCALE_X, scaleXAnim).apply {
                        spring?.stiffness = SpringForce.STIFFNESS_HIGH
                        spring?.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
                        animateToFinalPosition(pressedScale)
                    }
                    scaleYAnim = ensureSpring(DynamicAnimation.SCALE_Y, scaleYAnim).apply {
                        spring?.stiffness = SpringForce.STIFFNESS_HIGH
                        spring?.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
                        animateToFinalPosition(pressedScale)
                    }
                } else {
                    v.scaleX = pressedScale
                    v.scaleY = pressedScale
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (ActivityTransitionHelper.areAnimatorsActive()) {
                    scaleXAnim = ensureSpring(DynamicAnimation.SCALE_X, scaleXAnim).apply {
                        spring?.stiffness = SpringForce.STIFFNESS_MEDIUM
                        spring?.dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
                        animateToFinalPosition(1f)
                    }
                    scaleYAnim = ensureSpring(DynamicAnimation.SCALE_Y, scaleYAnim).apply {
                        spring?.stiffness = SpringForce.STIFFNESS_MEDIUM
                        spring?.dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
                        animateToFinalPosition(1f)
                    }
                } else {
                    scaleXAnim?.cancel()
                    scaleYAnim?.cancel()
                    v.scaleX = 1f
                    v.scaleY = 1f
                }
            }
        }
        false
    }
}
