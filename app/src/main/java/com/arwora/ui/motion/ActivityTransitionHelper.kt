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
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.arwora.R

/**
 * Centralized Activity & View motion helpers ensuring fluid 60/120 FPS transitions
 * and physics-based spring touch micro-interactions while respecting system animation scales.
 */
object ActivityTransitionHelper {

    fun areAnimatorsActive(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)
        } else {
            true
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
 * Applies a GPU-accelerated spring scale micro-interaction (`0.95f` on press down, springing back
 * to `1.0f` on release) plus subtle keyboard-tap haptic feedback to Android View buttons/cards.
 */
@SuppressLint("ClickableViewAccessibility")
fun View.applySpringTouchFeedback(
    pressedScale: Float = 0.95f,
    enableHaptic: Boolean = true
) {
    val pressInterpolator = DecelerateInterpolator()
    val releaseInterpolator = OvershootInterpolator(1.5f)
    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (enableHaptic) {
                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                }
                if (ActivityTransitionHelper.areAnimatorsActive()) {
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(90L)
                        .setInterpolator(pressInterpolator)
                        .start()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (ActivityTransitionHelper.areAnimatorsActive()) {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(releaseInterpolator)
                        .start()
                } else {
                    v.scaleX = 1f
                    v.scaleY = 1f
                }
            }
        }
        false
    }
}
