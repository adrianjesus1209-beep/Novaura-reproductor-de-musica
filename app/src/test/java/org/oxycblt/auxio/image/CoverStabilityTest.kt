/*
 * Copyright (c) 2026 Auxio Project
 * CoverStabilityTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.image

import coil3.request.Options
import coil3.size.Size
import io.mockk.every
import io.mockk.mockk
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.image.coil.CoverCompositionFetcher
import org.oxycblt.auxio.list.recycler.SongViewHolder
import org.oxycblt.auxio.list.recycler.areCoverCollectionsTheSame
import org.oxycblt.auxio.playback.ui.swiper.CoverViewHolder
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.tag.Name

class CoverStabilityTest {
    private fun fakeCover(coverId: String): Cover =
        object : Cover {
            override val id: String = coverId

            override suspend fun open(): InputStream? = null

            override fun equals(other: Any?): Boolean = other is Cover && other.id == id

            override fun hashCode(): Int = id.hashCode()
        }

    private class TestKnownName(override val raw: String) : Name.Known() {
        override val sort: String? = null
        override val tokens: List<org.oxycblt.musikr.tag.Token> = emptyList()

        override fun equals(other: Any?): Boolean = other is TestKnownName && other.raw == raw

        override fun hashCode(): Int = raw.hashCode()
    }

    private fun fakeSong(title: String, coverId: String?): Song {
        val nameObj: Name.Known = TestKnownName(title)
        val artistObj = mockk<Artist>(relaxed = true) { every { name } returns nameObj }
        val albumObj = mockk<Album>(relaxed = true) { every { name } returns nameObj }
        return mockk<Song>(relaxed = true) {
            every { name } returns nameObj
            every { artists } returns listOf(artistObj)
            every { album } returns albumObj
            every { modifiedMs } returns 100L
            every { size } returns 2048L
            every { cover } returns coverId?.let(::fakeCover)
        }
    }

    @Test
    fun calculateInSampleSize_downsamplesLargeCoversAsPowerOfTwo() {
        assertEquals(16, CoverCompositionFetcher.calculateInSampleSize(2048, 2048, 128))
        assertEquals(8, CoverCompositionFetcher.calculateInSampleSize(1024, 1024, 128))
        assertEquals(1, CoverCompositionFetcher.calculateInSampleSize(200, 200, 128))
        assertEquals(2, CoverCompositionFetcher.calculateInSampleSize(0, 0, 128))
    }

    @Test
    fun buildCacheKey_usesDeterministicCoverIds() {
        val options = mockk<Options>(relaxed = true) { every { size } returns Size(256, 256) }
        val c1 = CoverCollection.from(listOf(fakeCover("a"), fakeCover("b")))
        val c2 = CoverCollection.from(listOf(fakeCover("a"), fakeCover("c")))
        val c1Copy = CoverCollection.from(listOf(fakeCover("a"), fakeCover("b")))

        val k1 = CoverCompositionFetcher.buildCacheKey("s", c1, options, "cfg")
        val k2 = CoverCompositionFetcher.buildCacheKey("s", c2, options, "cfg")
        val k1Copy = CoverCompositionFetcher.buildCacheKey("s", c1Copy, options, "cfg")

        assertEquals(k1, k1Copy)
        assertNotEquals(k1, k2)
        assertTrue(k1.contains("b|a"))
    }

    @Test
    fun diffCallbacks_detectCoverChanges() {
        val oldSong = fakeSong("Track", "mcf:file:///cover_old.jpg#v=1")
        val newSong = fakeSong("Track", "mcf:file:///cover_new.jpg#v=2")
        val sameSong = fakeSong("Track", "mcf:file:///cover_old.jpg#v=1")

        assertFalse(SongViewHolder.DIFF_CALLBACK.areContentsTheSame(oldSong, newSong))
        assertTrue(SongViewHolder.DIFF_CALLBACK.areContentsTheSame(oldSong, sameSong))

        assertFalse(CoverViewHolder.DIFF_CALLBACK.areContentsTheSame(oldSong, newSong))
        assertTrue(CoverViewHolder.DIFF_CALLBACK.areContentsTheSame(oldSong, sameSong))

        val colA = CoverCollection.from(listOf(fakeCover("id1"), fakeCover("id2")))
        val colB = CoverCollection.from(listOf(fakeCover("id1"), fakeCover("id3")))
        val colACopy = CoverCollection.from(listOf(fakeCover("id1"), fakeCover("id2")))
        assertFalse(areCoverCollectionsTheSame(colA, colB))
        assertTrue(areCoverCollectionsTheSame(colA, colACopy))
    }
}
