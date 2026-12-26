/*
 * SPDX-FileCopyrightText: 2026 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.local.savedplaylist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.schabi.newpipe.extractor.Page

class SavedFullPlaylistManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun saveReloadUpdateAndDeleteFullPlaylistBeyond100Streams() {
        val baseDir = tempFolder.newFolder("saved_full_playlists")
        val url = "https://www.youtube.com/playlist?list=PL_TEST_350"
        val id = SavedFullPlaylistManager.computePlaylistId(0, url)
        val streams = (0 until 350).map { index ->
            SavedStreamItem(
                serviceId = 0,
                url = "https://www.youtube.com/watch?v=vid_$index",
                title = "Track #$index",
                uploaderName = "Artist",
                duration = 180L
            )
        }
        val playlist = SavedFullPlaylist(
            id = id,
            serviceId = 0,
            url = url,
            name = "Big 350 Track Playlist",
            uploaderName = "Curator",
            lastSyncedEpochMillis = 1_700_000_000_000L,
            streams = streams
        )

        SavedFullPlaylistManager.savePlaylist(baseDir, playlist)

        assertTrue(SavedFullPlaylistManager.isSaved(baseDir, id))
        val summaries = SavedFullPlaylistManager.getSummaries(baseDir)
        assertEquals(1, summaries.size)
        assertEquals(350, summaries[0].streamCount)
        assertEquals(350L * 180L, summaries[0].totalDurationSeconds)

        val loaded = SavedFullPlaylistManager.getPlaylist(baseDir, id)
        assertNotNull(loaded)
        assertEquals(350, loaded!!.streams.size)
        assertEquals("Track #349", loaded.streams[349].title)

        // Updating the same playlist replaces it without duplicating index entries
        val updated = playlist.copy(
            name = "Big 350 Track Playlist (Updated)",
            lastSyncedEpochMillis = 1_700_000_500_000L
        )
        SavedFullPlaylistManager.savePlaylist(baseDir, updated)
        assertEquals(1, SavedFullPlaylistManager.getSummaries(baseDir).size)
        assertEquals(
            "Big 350 Track Playlist (Updated)",
            SavedFullPlaylistManager.getSummaries(baseDir)[0].name
        )

        SavedFullPlaylistManager.deletePlaylist(baseDir, id)
        assertFalse(SavedFullPlaylistManager.isSaved(baseDir, id))
        assertNull(SavedFullPlaylistManager.getPlaylist(baseDir, id))
        assertTrue(SavedFullPlaylistManager.getSummaries(baseDir).isEmpty())
    }

    @Test
    fun shuffledPlayQueueIncludesAllTracksBeyond100AndUnshufflesCleanly() {
        val url = "https://www.youtube.com/playlist?list=PL_SHUFFLE_350"
        val streams = (0 until 350).map { index ->
            SavedStreamItem(
                serviceId = 0,
                url = "https://www.youtube.com/watch?v=vid_$index",
                title = "Track #$index",
                uploaderName = "Artist",
                duration = 200L
            )
        }
        val playlist = SavedFullPlaylist(
            id = SavedFullPlaylistManager.computePlaylistId(0, url),
            serviceId = 0,
            url = url,
            name = "Shuffle Test 350",
            uploaderName = "Curator",
            lastSyncedEpochMillis = 1_700_000_000_000L,
            streams = streams
        )

        val queue = SavedFullPlaylistManager.buildShuffledPlayQueue(playlist)

        assertEquals(350, queue.size())
        assertTrue(queue.isComplete)
        assertTrue(queue.isShuffled)

        val first50Urls = queue.streams.take(50).map { it.url }
        val beyond100CountInFirst50 = first50Urls.count { streamUrl ->
            val idx = streamUrl.substringAfter("vid_").toInt()
            idx >= 100
        }
        assertTrue(
            "Expected tracks beyond index 100 in first 50 shuffled items, got $beyond100CountInFirst50",
            beyond100CountInFirst50 > 0
        )

        queue.unshuffle()
        assertFalse(queue.isShuffled)
        assertEquals(350, queue.size())
        assertEquals("https://www.youtube.com/watch?v=vid_0", queue.streams[0].url)
        assertEquals("https://www.youtube.com/watch?v=vid_349", queue.streams[349].url)
    }

    @Test
    fun pageSignatureDistinguishesYoutubeContinuationBodies() {
        val browseUrl = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
        val page2 = Page(
            browseUrl,
            "false",
            """{"continuation":"token_page_2"}""".toByteArray(Charsets.UTF_8)
        )
        val page3 = Page(
            browseUrl,
            "false",
            """{"continuation":"token_page_3"}""".toByteArray(Charsets.UTF_8)
        )
        val page2Duplicate = Page(
            browseUrl,
            "false",
            """{"continuation":"token_page_2"}""".toByteArray(Charsets.UTF_8)
        )

        assertNotEquals(
            SavedFullPlaylistManager.buildPageSignature(page2),
            SavedFullPlaylistManager.buildPageSignature(page3)
        )
        assertEquals(
            SavedFullPlaylistManager.buildPageSignature(page2),
            SavedFullPlaylistManager.buildPageSignature(page2Duplicate)
        )
    }
}
