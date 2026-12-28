/*
 * SPDX-FileCopyrightText: 2026 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.helper

import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.HttpDataSource
import com.google.android.exoplayer2.util.Util
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.helper.Http403RecoveryCoordinator.ActionType
import org.schabi.newpipe.player.playqueue.PlayQueueItem
import org.schabi.newpipe.player.playqueue.SinglePlayQueue

class Http403RecoveryCoordinatorTest {
    private fun createQueueItem(id: String, durationSeconds: Long = 240L): PlayQueueItem {
        val infoItem = StreamInfoItem(
            0,
            "https://www.youtube.com/watch?v=$id",
            "Track $id",
            StreamType.VIDEO_STREAM
        ).apply {
            duration = durationSeconds
        }
        return SinglePlayQueue(infoItem).item!!
    }

    private fun createHttpStatusException(code: Int): HttpDataSource.InvalidResponseCodeException {
        val mockUri = Mockito.mock(Uri::class.java)
        return HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            null,
            emptyMap(),
            DataSpec(mockUri),
            Util.EMPTY_BYTE_ARRAY
        )
    }

    @Test
    fun detectsNestedHttp403AndIgnoresOtherErrors() {
        val nested403 = RuntimeException("outer", IOException("mid", createHttpStatusException(403)))
        val nested404 = RuntimeException("outer", createHttpStatusException(404))

        assertTrue(Http403RecoveryCoordinator.isHttp403Error(nested403))
        assertFalse(Http403RecoveryCoordinator.isHttp403Error(nested404))
        assertFalse(Http403RecoveryCoordinator.isHttp403Error(IOException("timeout")))
        assertFalse(Http403RecoveryCoordinator.isHttp403Error(null))
    }

    @Test
    fun preservesExactResumeTimestampAcrossRetriesEvenWhenExoResetsPositionAndDuration() {
        val coordinator = Http403RecoveryCoordinator()
        val item = createQueueItem("trackA", durationSeconds = 240L)

        // Track played up to 1:42.450 before hitting 403
        coordinator.onPlaybackProgress(item, 102_450L, isPlaying = true, nowMillis = 10_000L)

        val retry1 = coordinator.onHttp403Error(
            item = item,
            queueSize = 596,
            exoMatchesQueueIndex = true,
            exoCurrentPositionMillis = 102_450L,
            exoDurationMillis = 240_000L
        )
        assertEquals(ActionType.RETRY_SAME_TRACK, retry1.type)
        assertEquals(102_450L, retry1.resumePositionMillis)
        assertEquals(Http403RecoveryCoordinator.FIRST_RETRY_DELAY_MILLIS, retry1.delayMillis)
        assertEquals(1, retry1.attemptNumber)

        // Simulate Retry #1 failing before playback starts (ExoPlayer reports 0 and TIME_UNSET)
        val retry2 = coordinator.onHttp403Error(
            item = item,
            queueSize = 596,
            exoMatchesQueueIndex = true,
            exoCurrentPositionMillis = 0L,
            exoDurationMillis = C.TIME_UNSET
        )
        assertEquals(ActionType.RETRY_SAME_TRACK, retry2.type)
        assertEquals(102_450L, retry2.resumePositionMillis)
        assertEquals(Http403RecoveryCoordinator.SECOND_RETRY_DELAY_MILLIS, retry2.delayMillis)
        assertEquals(2, retry2.attemptNumber)
    }

    @Test
    fun healthyPlaybackResetsRetryCounterSoLater403GetsFreshRetries() {
        val coordinator = Http403RecoveryCoordinator()
        val item = createQueueItem("trackA", durationSeconds = 300L)

        val firstRetry = coordinator.onHttp403Error(item, 100, true, 60_000L, 300_000L)
        assertEquals(ActionType.RETRY_SAME_TRACK, firstRetry.type)
        assertEquals(1, firstRetry.attemptNumber)

        // Playback resumes at 60s and plays cleanly for 4 seconds
        coordinator.onPlaybackProgress(item, 60_500L, isPlaying = true, nowMillis = 20_000L)
        coordinator.onPlaybackProgress(item, 64_500L, isPlaying = true, nowMillis = 24_000L)

        // Later 403 at 2:30 starts fresh at attempt #1 and resumes at 2:30
        val laterRetry = coordinator.onHttp403Error(item, 100, true, 150_000L, 300_000L)
        assertEquals(ActionType.RETRY_SAME_TRACK, laterRetry.type)
        assertEquals(1, laterRetry.attemptNumber)
        assertEquals(150_000L, laterRetry.resumePositionMillis)
    }

    @Test
    fun autoSkipsAfterExhaustedRetriesAndTripsCircuitBreakerAfterThreeConsecutiveTracks() {
        val coordinator = Http403RecoveryCoordinator()
        val track1 = createQueueItem("t1")
        val track2 = createQueueItem("t2")
        val track3 = createQueueItem("t3")

        // Track 1: 2 retries -> skip
        assertEquals(ActionType.RETRY_SAME_TRACK, coordinator.onHttp403Error(track1, 50, true, 12_000L, 200_000L).type)
        assertEquals(ActionType.RETRY_SAME_TRACK, coordinator.onHttp403Error(track1, 50, true, 0L, C.TIME_UNSET).type)
        assertEquals(ActionType.SKIP_TO_NEXT_TRACK, coordinator.onHttp403Error(track1, 50, true, 0L, C.TIME_UNSET).type)

        // Track 2: 2 retries -> skip
        assertEquals(ActionType.RETRY_SAME_TRACK, coordinator.onHttp403Error(track2, 50, true, 0L, 200_000L).type)
        assertEquals(ActionType.RETRY_SAME_TRACK, coordinator.onHttp403Error(track2, 50, true, 0L, C.TIME_UNSET).type)
        assertEquals(ActionType.SKIP_TO_NEXT_TRACK, coordinator.onHttp403Error(track2, 50, true, 0L, C.TIME_UNSET).type)

        // Track 3: 2 retries -> circuit breaker pauses and preserves resume timestamp
        assertEquals(ActionType.RETRY_SAME_TRACK, coordinator.onHttp403Error(track3, 50, true, 45_000L, 200_000L).type)
        assertEquals(ActionType.RETRY_SAME_TRACK, coordinator.onHttp403Error(track3, 50, true, 0L, C.TIME_UNSET).type)
        val pauseDecision = coordinator.onHttp403Error(track3, 50, true, 0L, C.TIME_UNSET)
        assertEquals(ActionType.GIVE_UP_AND_PAUSE, pauseDecision.type)
        assertEquals(45_000L, pauseDecision.resumePositionMillis)
    }
}
