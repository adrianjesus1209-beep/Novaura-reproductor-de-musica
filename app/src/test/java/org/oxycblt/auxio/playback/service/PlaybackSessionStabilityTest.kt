/*
 * Copyright (c) 2026 Auxio Project
 * PlaybackSessionStabilityTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionStabilityTest {
    @Test
    fun shouldFinalizeSessionEnd_blocksStaleGenerationAndBufferingNewTrack() {
        // Stale endSession callback after newPlayback incremented generation must never kill audio.
        assertFalse(
            ExoPlaybackStateHolder.shouldFinalizeSessionEnd(
                capturedGeneration = 3L,
                currentGeneration = 4L,
                playWhenReady = false,
                isPlaying = false,
            )
        )

        // Buffering newly opened song has playWhenReady=true and isPlaying=false -> must not stop.
        assertFalse(
            ExoPlaybackStateHolder.shouldFinalizeSessionEnd(
                capturedGeneration = 4L,
                currentGeneration = 4L,
                playWhenReady = true,
                isPlaying = false,
            )
        )

        // Actively playing -> must not stop.
        assertFalse(
            ExoPlaybackStateHolder.shouldFinalizeSessionEnd(
                capturedGeneration = 4L,
                currentGeneration = 4L,
                playWhenReady = true,
                isPlaying = true,
            )
        )

        // Matching generation and paused/stopped -> safe to finalize session end.
        assertTrue(
            ExoPlaybackStateHolder.shouldFinalizeSessionEnd(
                capturedGeneration = 4L,
                currentGeneration = 4L,
                playWhenReady = false,
                isPlaying = false,
            )
        )
    }

    @Test
    fun computeQueueWindow_boundsLargeLibrariesAndPreservesFullSmallQueues() {
        assertEquals(IntRange.EMPTY, MediaSessionHolder.computeQueueWindow(0, 0))
        assertEquals(0..49, MediaSessionHolder.computeQueueWindow(50, 20))
        assertEquals(0..99, MediaSessionHolder.computeQueueWindow(100, 99))

        // Large 5,000-track library: capped strictly to 100 items around activeIndex.
        val startWindow = MediaSessionHolder.computeQueueWindow(5000, 3)
        assertEquals(0..99, startWindow)

        val midWindow = MediaSessionHolder.computeQueueWindow(5000, 2500)
        assertEquals(2475..2574, midWindow)
        assertEquals(100, midWindow.count())
        assertTrue(2500 in midWindow)

        val endWindow = MediaSessionHolder.computeQueueWindow(5000, 4995)
        assertEquals(4900..4999, endWindow)
        assertEquals(100, endWindow.count())
    }

    @Test
    fun shouldRewindowQueue_triggersNearEdgesAndSkipsCoveredSmallQueues() {
        assertFalse(MediaSessionHolder.shouldRewindowQueue(50, 49, 0..49))
        assertFalse(MediaSessionHolder.shouldRewindowQueue(5000, 2520, 2475..2574))

        // Within 10 tracks of right edge -> must rewindow forward.
        assertTrue(MediaSessionHolder.shouldRewindowQueue(5000, 2566, 2475..2574))
        // Within 10 tracks of left edge -> must rewindow backward.
        assertTrue(MediaSessionHolder.shouldRewindowQueue(5000, 2480, 2475..2574))
        // At start of queue (0), no need to rewindow backward.
        assertFalse(MediaSessionHolder.shouldRewindowQueue(5000, 5, 0..99))
        // At end of queue (4999), no need to rewindow forward.
        assertFalse(MediaSessionHolder.shouldRewindowQueue(5000, 4995, 4900..4999))
    }
}
