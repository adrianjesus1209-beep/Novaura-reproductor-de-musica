/*
 * Copyright (c) 2026 Auxio Project
 * DownloadRepositoryTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.download

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.covers.CoverUtils
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest

class DownloadRepositoryTest {
    private val repository = DownloadRepository(mockk<Context>(relaxed = true))

    @Test
    fun sanitizeFileComponent_removesTraversalControlCharsAndUnsafeFatChars() {
        val sanitized = repository.sanitizeFileComponent("../../etc/passwd\u0000:*?\"<>|")
        assertFalse(sanitized.contains('/'))
        assertFalse(sanitized.contains('\\'))
        assertFalse(sanitized.contains('\u0000'))
        assertFalse(sanitized.contains(".."))

        assertEquals("track", repository.sanitizeFileComponent("...   ..."))
        assertEquals("fallback", repository.sanitizeFileComponent(".", fallback = "fallback"))
        assertEquals("fallback", repository.sanitizeFileComponent("..", fallback = "fallback"))
    }

    @Test
    fun sanitizeFileComponent_disambiguatesReservedFatDeviceNames() {
        assertEquals("CON_", repository.sanitizeFileComponent("CON"))
        assertEquals("nul_", repository.sanitizeFileComponent("nul"))
        assertEquals("prn_", repository.sanitizeFileComponent("prn"))
        assertEquals("com1_", repository.sanitizeFileComponent("com1"))
        assertEquals("LPT9_", repository.sanitizeFileComponent("LPT9"))
    }

    @Test
    fun sanitizeFileComponent_truncatesOnUtf8ByteBoundaries() {
        val multiByteInput = "Canción Águila 日本語テスト"
        val result = repository.sanitizeFileComponent(multiByteInput, maxBytes = 12)
        val bytes = result.toByteArray(Charsets.UTF_8)

        assertTrue(bytes.size <= 12)
        assertTrue(result.isNotEmpty())
        assertEquals(result, String(bytes, Charsets.UTF_8))

        val emojiOnly = "🎵🎶🎵🎶"
        val emojiTooTight =
            repository.sanitizeFileComponent(emojiOnly, fallback = "alt", maxBytes = 2)
        assertEquals("alt", emojiTooTight)
    }

    @Test
    fun computeTempPartFileName_disambiguatesFormatsForSameUrl() {
        val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        val m4aPart = DownloadRepository.computeTempPartFileName(url, "m4a")
        val webmPart = DownloadRepository.computeTempPartFileName(url, "webm")

        assertNotEquals(m4aPart, webmPart)
        assertTrue(m4aPart.endsWith("_m4a.part"))
        assertTrue(webmPart.endsWith("_webm.part"))
    }

    @Test
    fun newPipeDownloader_separatesMetadataAndStreamingTimeouts() {
        val downloader = NewPipeDownloader()
        assertEquals(30_000, downloader.client.callTimeoutMillis)
        assertEquals(0, downloader.streamClient.callTimeoutMillis)
        assertEquals(60_000, downloader.streamClient.readTimeoutMillis)
    }

    @Test
    fun newPipeDownloader_injectsConsentCookiesAndUserAgentForYouTubeOnly() {
        val downloader = NewPipeDownloader()

        val ytReq =
            ExtractorRequest.Builder()
                .get("https://www.youtube.com/results?search_query=rock")
                .build()
        val builtYt = downloader.buildOkHttpRequest(ytReq)
        assertEquals(NewPipeDownloader.USER_AGENT, builtYt.header("User-Agent"))
        val ytCookie = builtYt.header("Cookie").orEmpty()
        assertTrue(ytCookie.contains("SOCS="))
        assertTrue(ytCookie.contains("CONSENT="))

        val ytWithCustomCookie =
            ExtractorRequest.Builder()
                .get("https://music.youtube.com/watch?v=dQw4w9WgXcQ")
                .addHeaders("Cookie", listOf("PREF=f6=400"))
                .build()
        val builtCustom = downloader.buildOkHttpRequest(ytWithCustomCookie)
        val mergedCookie = builtCustom.header("Cookie").orEmpty()
        assertTrue(mergedCookie.contains("PREF=f6=400"))
        assertTrue(mergedCookie.contains("SOCS="))

        val nonYtReq =
            ExtractorRequest.Builder().get("https://i.ytimg.com/vi/abc/hqdefault.jpg").build()
        val builtNonYt = downloader.buildOkHttpRequest(nonYtReq)
        assertEquals(NewPipeDownloader.USER_AGENT, builtNonYt.header("User-Agent"))
        assertNull(builtNonYt.header("Cookie"))
    }

    @Test
    fun filterAndSortResults_keepsZeroDurationSongsUnderSongsFilter() {
        val unknownDurationSong =
            OnlineSong(
                id = "1",
                title = "Live Single",
                artist = "Artist A",
                durationText = "--:--",
                durationSeconds = 0L,
                thumbnailUrl = null,
                webUrl = "https://www.youtube.com/watch?v=11111111111",
            )
        val standardSong =
            OnlineSong(
                id = "2",
                title = "Studio Track",
                artist = "Artist B",
                durationText = "3:30",
                durationSeconds = 210L,
                thumbnailUrl = null,
                webUrl = "https://www.youtube.com/watch?v=22222222222",
            )
        val longMix =
            OnlineSong(
                id = "3",
                title = "2 Hour Mix",
                artist = "DJ Mix",
                durationText = "120:00",
                durationSeconds = 7200L,
                thumbnailUrl = null,
                webUrl = "https://www.youtube.com/watch?v=33333333333",
            )

        val filtered =
            DownloadViewModel.filterAndSortResults(
                results = listOf(unknownDurationSong, standardSong, longMix),
                type = SearchTypeFilter.SONGS,
                dur = SearchDurationFilter.ANY,
                sort = SearchSortFilter.RELEVANCE,
            )

        assertEquals(listOf(unknownDurationSong, standardSong), filtered)
    }

    @Test
    fun purgeSharedFolderCovers_deletesGenericFolderCoversAndKeepsPerFileAndAlbumCovers() {
        val tempRoot = Files.createTempDirectory("novaura_covers_test").toFile()
        try {
            val coversDir = File(tempRoot, "download_covers").apply { mkdirs() }
            val poisonedNovaura =
                File(coversDir, "folder_${CoverUtils.toMd5("Novaura")}.jpg").apply {
                    writeBytes(byteArrayOf(1, 2, 3))
                }
            val poisonedDownload =
                File(coversDir, "folder_${CoverUtils.toMd5("Download")}.jpg").apply {
                    writeBytes(byteArrayOf(4, 5, 6))
                }
            val perFileCover =
                File(coversDir, "file_${CoverUtils.toMd5("Artist - Song")}.jpg").apply {
                    writeBytes(byteArrayOf(7, 8, 9))
                }
            val dedicatedFolderCover =
                File(coversDir, "folder_${CoverUtils.toMd5("Artist - Unique Song")}.jpg").apply {
                    writeBytes(byteArrayOf(10, 11, 12))
                }

            val ctx = mockk<Context>(relaxed = true) { every { filesDir } returns tempRoot }
            val repo = DownloadRepository(ctx)

            assertTrue(repo.purgeSharedFolderCovers())
            assertFalse(poisonedNovaura.exists())
            assertFalse(poisonedDownload.exists())
            assertTrue(perFileCover.exists())
            assertTrue(dedicatedFolderCover.exists())
            // Second run finds nothing else to purge.
            assertFalse(repo.purgeSharedFolderCovers())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
