/*
 * Copyright (c) 2026 Auxio Project
 * PlaybackStatsManagerTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.stats

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.Placeholder
import org.oxycblt.musikr.tag.Token

class PlaybackStatsManagerTest {
    private class TestKnownName(override val raw: String) : Name.Known() {
        override val sort: String? = null
        override val tokens: List<Token> = emptyList()

        override fun equals(other: Any?): Boolean = other is TestKnownName && other.raw == raw

        override fun hashCode(): Int = raw.hashCode()
    }

    private fun fakeArtist(seed: String, artistName: Name): Artist {
        val uidValue =
            requireNotNull(Music.UID.fromString("uar${UUID.nameUUIDFromBytes(seed.toByteArray())}"))
        return mockk<Artist>(relaxed = true) {
            every { uid } returns uidValue
            every { name } returns artistName
        }
    }

    private fun createManager(intPrefs: Map<String, Int>): PlaybackStatsManager {
        val prefs =
            mockk<SharedPreferences>(relaxed = true) {
                every { getInt(any(), any()) } answers { intPrefs[firstArg()] ?: secondArg() }
            }
        val context =
            mockk<Context>(relaxed = true) {
                every { getSharedPreferences(any(), any()) } returns prefs
            }
        return PlaybackStatsManager(context)
    }

    @Test
    fun getTopArtists_filtersOutUnknownAndRanksByPlayCount() {
        val unknown = fakeArtist("unknown", Name.Unknown(Placeholder.ARTIST))
        val artistA = fakeArtist("artistA", TestKnownName("Alpha"))
        val artistB = fakeArtist("artistB", TestKnownName("Beta"))
        val manager =
            createManager(
                mapOf(
                    "artist_plays_${unknown.uid}" to 99,
                    "artist_plays_${artistA.uid}" to 5,
                    "artist_plays_${artistB.uid}" to 12,
                )
            )

        val top = manager.getTopArtists(listOf(unknown, artistA, artistB), limit = 10)
        assertEquals(listOf(artistB, artistA), top)
    }

    @Test
    fun getTopArtists_returnsEmptyWhenOnlyUnknownArtistsExist() {
        val unknown = fakeArtist("onlyUnknown", Name.Unknown(Placeholder.ARTIST))
        val manager = createManager(mapOf("artist_plays_${unknown.uid}" to 10))

        assertTrue(manager.getTopArtists(listOf(unknown), limit = 10).isEmpty())
    }
}
