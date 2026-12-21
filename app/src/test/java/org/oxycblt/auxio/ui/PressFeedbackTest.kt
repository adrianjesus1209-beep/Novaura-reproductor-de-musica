/*
 * Copyright (c) 2026 Auxio Project
 * PressFeedbackTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PressFeedbackTest {

    @Test
    fun exceedsTouchSlop_detectsMovementPastThreshold() {
        assertFalse(PressFeedbackMath.exceedsTouchSlop(10f, 10f, 15f, 15f, touchSlop = 8))
        assertTrue(PressFeedbackMath.exceedsTouchSlop(10f, 10f, 20f, 10f, touchSlop = 8))
    }

    @Test
    fun gestureMachine_scrollableRow_cancelsPendingPressOnScrollWithoutAnimating() {
        var pressCount = 0
        var quickTapCount = 0
        var releaseCount = 0
        var scheduledRunnable: Runnable? = null

        val machine =
            PressGestureMachine(
                delayMs = 38L,
                touchSlop = 8,
                onAnimatePress = { pressCount++ },
                onAnimateQuickTapRelease = { quickTapCount++ },
                onAnimateRelease = { releaseCount++ },
                scheduleDelayed = { runnable, _ -> scheduledRunnable = runnable },
                cancelScheduled = { runnable ->
                    if (scheduledRunnable === runnable) {
                        scheduledRunnable = null
                    }
                },
            )

        machine.onDown(x = 20f, y = 20f, enabled = true, animatorsEnabled = true)
        assertTrue(machine.isPendingPress)
        assertEquals(0, pressCount)

        // Finger scrolls beyond touch slop before delay fires
        machine.onMove(x = 20f, y = 35f, pointInBounds = true)
        assertFalse(machine.isPendingPress)
        assertFalse(machine.isPressedActive)
        assertEquals(0, pressCount)
        assertEquals(0, releaseCount)

        machine.onUp(animatorsEnabled = true)
        assertEquals(0, quickTapCount)
    }

    @Test
    fun gestureMachine_quickTapBeforeDelay_triggersQuickTapCushionOnUp() {
        var pressCount = 0
        var quickTapCount = 0
        var releaseCount = 0
        var scheduledRunnable: Runnable? = null

        val machine =
            PressGestureMachine(
                delayMs = 38L,
                touchSlop = 8,
                onAnimatePress = { pressCount++ },
                onAnimateQuickTapRelease = { quickTapCount++ },
                onAnimateRelease = { releaseCount++ },
                scheduleDelayed = { runnable, _ -> scheduledRunnable = runnable },
                cancelScheduled = { runnable ->
                    if (scheduledRunnable === runnable) {
                        scheduledRunnable = null
                    }
                },
            )

        machine.onDown(x = 12f, y = 12f, enabled = true, animatorsEnabled = true)
        machine.onUp(animatorsEnabled = true)

        assertEquals(0, pressCount)
        assertEquals(1, quickTapCount)
        assertEquals(0, releaseCount)
    }

    @Test
    fun gestureMachine_immediateButtonPressAndRelease_animatesPressThenRelease() {
        var pressCount = 0
        var quickTapCount = 0
        var releaseCount = 0

        val machine =
            PressGestureMachine(
                delayMs = 0L,
                touchSlop = 8,
                onAnimatePress = { pressCount++ },
                onAnimateQuickTapRelease = { quickTapCount++ },
                onAnimateRelease = { releaseCount++ },
                scheduleDelayed = { runnable, _ -> runnable.run() },
                cancelScheduled = {},
            )

        machine.onDown(x = 5f, y = 5f, enabled = true, animatorsEnabled = true)
        assertTrue(machine.isPressedActive)
        assertEquals(1, pressCount)

        machine.onUp(animatorsEnabled = true)
        assertFalse(machine.isPressedActive)
        assertEquals(0, quickTapCount)
        assertEquals(1, releaseCount)
    }

    @Test
    fun gestureMachine_disabledAnimators_skipsAllSpringAnimations() {
        var pressCount = 0
        var quickTapCount = 0
        var releaseCount = 0

        val machine =
            PressGestureMachine(
                delayMs = 0L,
                touchSlop = 8,
                onAnimatePress = { pressCount++ },
                onAnimateQuickTapRelease = { quickTapCount++ },
                onAnimateRelease = { releaseCount++ },
                scheduleDelayed = { runnable, _ -> runnable.run() },
                cancelScheduled = {},
            )

        machine.onDown(x = 5f, y = 5f, enabled = true, animatorsEnabled = false)
        machine.onUp(animatorsEnabled = false)

        assertEquals(0, pressCount)
        assertEquals(0, quickTapCount)
        assertEquals(0, releaseCount)
    }
}
