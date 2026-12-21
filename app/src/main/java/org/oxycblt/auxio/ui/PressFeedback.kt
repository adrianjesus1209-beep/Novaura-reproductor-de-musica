/*
 * Copyright (c) 2026 Auxio Project
 * PressFeedback.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import org.oxycblt.auxio.R

enum class PressPreset(
    val pressedScale: Float,
    val pressedAlpha: Float,
    val delayInScrollableMs: Long,
) {
    ROW(pressedScale = 0.985f, pressedAlpha = 0.96f, delayInScrollableMs = 38L),
    CARD(pressedScale = 0.965f, pressedAlpha = 0.95f, delayInScrollableMs = 32L),
    PILL_BUTTON(pressedScale = 0.935f, pressedAlpha = 0.92f, delayInScrollableMs = 0L),
    NAV_TAB(pressedScale = 0.925f, pressedAlpha = 0.92f, delayInScrollableMs = 0L),
}

internal object PressFeedbackMath {
    fun exceedsTouchSlop(
        downX: Float,
        downY: Float,
        moveX: Float,
        moveY: Float,
        touchSlop: Int,
    ): Boolean {
        val dx = moveX - downX
        val dy = moveY - downY
        val limit = touchSlop.toFloat()
        return (dx * dx + dy * dy) > (limit * limit)
    }

    fun quickTapDipScale(pressedScale: Float): Float {
        val delta = (1f - pressedScale).coerceIn(0f, 0.2f)
        return 1f - (delta * 0.65f)
    }
}

internal class PressGestureMachine(
    private val delayMs: Long,
    private val touchSlop: Int,
    private val onAnimatePress: () -> Unit,
    private val onAnimateQuickTapRelease: () -> Unit,
    private val onAnimateRelease: () -> Unit,
    private val scheduleDelayed: (Runnable, Long) -> Unit,
    private val cancelScheduled: (Runnable) -> Unit,
) {
    var isPendingPress: Boolean = false
        private set

    var isPressedActive: Boolean = false
        private set

    private var cancelledByScroll = false
    private var downX = 0f
    private var downY = 0f

    private val delayedPressRunnable = Runnable {
        if (isPendingPress && !cancelledByScroll) {
            isPendingPress = false
            isPressedActive = true
            onAnimatePress()
        }
    }

    fun onDown(x: Float, y: Float, enabled: Boolean, animatorsEnabled: Boolean) {
        cancelPendingOnly()
        cancelledByScroll = false
        if (!enabled || !animatorsEnabled) {
            if (isPressedActive) {
                isPressedActive = false
                onAnimateRelease()
            }
            return
        }
        downX = x
        downY = y
        if (delayMs > 0L) {
            isPendingPress = true
            scheduleDelayed(delayedPressRunnable, delayMs)
        } else {
            isPressedActive = true
            onAnimatePress()
        }
    }

    fun onMove(x: Float, y: Float, pointInBounds: Boolean) {
        if (cancelledByScroll) return
        if (!pointInBounds || PressFeedbackMath.exceedsTouchSlop(downX, downY, x, y, touchSlop)) {
            cancelledByScroll = true
            cancelPendingOnly()
            if (isPressedActive) {
                isPressedActive = false
                onAnimateRelease()
            }
        }
    }

    fun onUp(animatorsEnabled: Boolean) {
        val wasPending = isPendingPress
        cancelPendingOnly()
        if (cancelledByScroll) {
            cancelledByScroll = false
            return
        }
        if (wasPending && animatorsEnabled) {
            isPressedActive = false
            onAnimateQuickTapRelease()
        } else if (isPressedActive) {
            isPressedActive = false
            onAnimateRelease()
        }
    }

    fun onCancel() {
        cancelledByScroll = true
        cancelPendingOnly()
        if (isPressedActive) {
            isPressedActive = false
            onAnimateRelease()
        }
    }

    private fun cancelPendingOnly() {
        if (isPendingPress) {
            isPendingPress = false
            cancelScheduled(delayedPressRunnable)
        }
    }
}

private class ViewPressAnimator(
    private val view: View,
    private val preset: PressPreset,
) {
    private val pressSpringX =
        SpringAnimation(view, DynamicAnimation.SCALE_X).apply {
            spring =
                SpringForce(1f).apply {
                    dampingRatio = PRESS_DAMPING
                    stiffness = PRESS_STIFFNESS
                }
        }

    private val pressSpringY =
        SpringAnimation(view, DynamicAnimation.SCALE_Y).apply {
            spring =
                SpringForce(1f).apply {
                    dampingRatio = PRESS_DAMPING
                    stiffness = PRESS_STIFFNESS
                }
        }

    fun animateToPressed() {
        configureSpring(PRESS_DAMPING, PRESS_STIFFNESS)
        pressSpringX.animateToFinalPosition(preset.pressedScale)
        pressSpringY.animateToFinalPosition(preset.pressedScale)
        view.animate().cancel()
        view.animate().alpha(preset.pressedAlpha).setDuration(90L).start()
    }

    fun animateQuickTapRelease() {
        val dip = PressFeedbackMath.quickTapDipScale(preset.pressedScale)
        pressSpringX.cancel()
        pressSpringY.cancel()
        view.scaleX = dip
        view.scaleY = dip
        configureSpring(RELEASE_DAMPING, RELEASE_STIFFNESS)
        pressSpringX.animateToFinalPosition(1f)
        pressSpringY.animateToFinalPosition(1f)
        if (view.alpha < 1f && view.isEnabled) {
            view.animate().alpha(1f).setDuration(130L).start()
        }
    }

    fun animateToReleased() {
        configureSpring(RELEASE_DAMPING, RELEASE_STIFFNESS)
        pressSpringX.animateToFinalPosition(1f)
        pressSpringY.animateToFinalPosition(1f)
        view.animate().cancel()
        val targetAlpha = if (view.isEnabled) 1f else view.alpha
        view.animate().alpha(targetAlpha).setDuration(150L).start()
    }

    fun resetImmediate() {
        pressSpringX.cancel()
        pressSpringY.cancel()
        view.animate().cancel()
        view.scaleX = 1f
        view.scaleY = 1f
        if (view.isEnabled && view.alpha != 1f && view.alpha >= preset.pressedAlpha - 0.05f) {
            view.alpha = 1f
        }
    }

    private fun configureSpring(damping: Float, stiffness: Float) {
        pressSpringX.spring.dampingRatio = damping
        pressSpringX.spring.stiffness = stiffness
        pressSpringY.spring.dampingRatio = damping
        pressSpringY.spring.stiffness = stiffness
    }

    private companion object {
        const val PRESS_DAMPING = 0.86f
        const val PRESS_STIFFNESS = 760f
        const val RELEASE_DAMPING = 0.74f
        const val RELEASE_STIFFNESS = 480f
    }
}

private val TAB_TRANSITION_INTERPOLATOR = FastOutSlowInInterpolator()

fun areSystemAnimationsEnabled(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
            }
            .getOrDefault(1f) > 0f
    }

@SuppressLint("ClickableViewAccessibility")
fun View.applyPressFeedback(preset: PressPreset = PressPreset.CARD) {
    if (getTag(R.id.tag_press_feedback_bound) == preset) {
        return
    }
    setTag(R.id.tag_press_feedback_bound, preset)

    val animator = ViewPressAnimator(this, preset)
    val slop = ViewConfiguration.get(context).scaledTouchSlop
    val machine =
        PressGestureMachine(
            delayMs = preset.delayInScrollableMs,
            touchSlop = slop,
            onAnimatePress = animator::animateToPressed,
            onAnimateQuickTapRelease = animator::animateQuickTapRelease,
            onAnimateRelease = animator::animateToReleased,
            scheduleDelayed = { runnable, delay -> postDelayed(runnable, delay) },
            cancelScheduled = { runnable -> removeCallbacks(runnable) },
        )

    addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}

            override fun onViewDetachedFromWindow(v: View) {
                machine.onCancel()
                animator.resetImmediate()
            }
        }
    )

    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                machine.onDown(
                    x = event.x,
                    y = event.y,
                    enabled = v.isEnabled && v.isClickable,
                    animatorsEnabled = areSystemAnimationsEnabled(v.context),
                )
            }
            MotionEvent.ACTION_MOVE -> {
                val inBounds =
                    event.x >= -slop &&
                        event.y >= -slop &&
                        event.x <= v.width + slop &&
                        event.y <= v.height + slop
                machine.onMove(event.x, event.y, inBounds)
            }
            MotionEvent.ACTION_UP -> {
                machine.onUp(areSystemAnimationsEnabled(v.context))
            }
            MotionEvent.ACTION_CANCEL -> {
                machine.onCancel()
            }
        }
        false
    }
}

fun View.animateTabEntrance(offsetDp: Float = 8f, durationMs: Long = 170L) {
    animate().cancel()
    if (!areSystemAnimationsEnabled(context)) {
        alpha = 1f
        translationY = 0f
        return
    }
    val offsetPx = offsetDp * resources.displayMetrics.density
    alpha = 0f
    translationY = offsetPx
    animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(durationMs)
        .setInterpolator(TAB_TRANSITION_INTERPOLATOR)
        .start()
}
