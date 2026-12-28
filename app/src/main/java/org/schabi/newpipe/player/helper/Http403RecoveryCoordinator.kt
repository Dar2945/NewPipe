/*
 * SPDX-FileCopyrightText: 2026 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.helper

import com.google.android.exoplayer2.upstream.HttpDataSource
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubePostLiveStreamDvrDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.PlayQueueItem
import org.schabi.newpipe.util.InfoCache

class Http403RecoveryCoordinator {
    enum class ActionType {
        RETRY_SAME_TRACK,
        SKIP_TO_NEXT_TRACK,
        GIVE_UP_AND_PAUSE
    }

    data class RecoveryDecision(
        val type: ActionType,
        val resumePositionMillis: Long,
        val delayMillis: Long,
        val attemptNumber: Int
    )

    private var trackedItemKey: String? = null
    private var trackedPositionMillis: Long = 0L

    private var activeRecoveryItemKey: String? = null
    private var pendingResumePositionMillis: Long = PlayQueueItem.RECOVERY_UNSET
    private var perTrackRetryCount: Int = 0
    private var consecutiveFailedTracks: Int = 0
    private var playingHealthySinceMillis: Long = -1L

    fun reset() {
        trackedItemKey = null
        trackedPositionMillis = 0L
        activeRecoveryItemKey = null
        pendingResumePositionMillis = PlayQueueItem.RECOVERY_UNSET
        perTrackRetryCount = 0
        consecutiveFailedTracks = 0
        playingHealthySinceMillis = -1L
    }

    fun onManualSeek(item: PlayQueueItem?, positionMillis: Long) {
        if (item == null) {
            return
        }
        val safePos = maxOf(0L, positionMillis)
        val key = itemKey(item)
        trackedItemKey = key
        trackedPositionMillis = safePos
        if (activeRecoveryItemKey == key) {
            pendingResumePositionMillis = safePos
        }
    }

    fun onPlaybackProgress(
        item: PlayQueueItem?,
        positionMillis: Long,
        isPlaying: Boolean,
        nowMillis: Long
    ) {
        if (item == null) {
            return
        }
        val key = itemKey(item)
        if (trackedItemKey != key) {
            trackedItemKey = key
            trackedPositionMillis = maxOf(0L, positionMillis)
        } else if (positionMillis > 0L) {
            trackedPositionMillis = positionMillis
        }

        if (!isPlaying) {
            playingHealthySinceMillis = -1L
            return
        }

        if (perTrackRetryCount == 0 && consecutiveFailedTracks == 0 && activeRecoveryItemKey == null) {
            return
        }

        if (playingHealthySinceMillis < 0L) {
            playingHealthySinceMillis = nowMillis
        }

        val elapsedPlayingMillis = nowMillis - playingHealthySinceMillis
        val advancedPastFailure = activeRecoveryItemKey == key &&
            pendingResumePositionMillis >= 0L &&
            positionMillis >= pendingResumePositionMillis + HEALTHY_POSITION_ADVANCE_MILLIS

        if (elapsedPlayingMillis >= HEALTHY_PLAYBACK_RESET_MILLIS || advancedPastFailure) {
            perTrackRetryCount = 0
            consecutiveFailedTracks = 0
            activeRecoveryItemKey = null
            pendingResumePositionMillis = PlayQueueItem.RECOVERY_UNSET
            playingHealthySinceMillis = -1L
        }
    }

    fun onHttp403Error(
        item: PlayQueueItem,
        queueSize: Int,
        exoMatchesQueueIndex: Boolean,
        exoCurrentPositionMillis: Long,
        exoDurationMillis: Long
    ): RecoveryDecision {
        playingHealthySinceMillis = -1L
        val key = itemKey(item)

        if (activeRecoveryItemKey != key) {
            activeRecoveryItemKey = key
            perTrackRetryCount = 0
            pendingResumePositionMillis = PlayQueueItem.RECOVERY_UNSET
        }

        var candidate = 0L
        if (exoMatchesQueueIndex && exoCurrentPositionMillis > 0L) {
            candidate = exoCurrentPositionMillis
        } else if (item.recoveryPosition != PlayQueueItem.RECOVERY_UNSET && item.recoveryPosition > 0L) {
            candidate = item.recoveryPosition
        } else if (pendingResumePositionMillis > 0L) {
            candidate = pendingResumePositionMillis
        } else if (trackedItemKey == key && trackedPositionMillis > 0L) {
            candidate = trackedPositionMillis
        }

        if (pendingResumePositionMillis > candidate) {
            candidate = pendingResumePositionMillis
        }

        val knownDurationMillis = when {
            exoDurationMillis > 0L -> exoDurationMillis
            item.duration > 0L -> item.duration * 1_000L
            else -> -1L
        }
        val safeResumeMillis = if (knownDurationMillis > 1_000L) {
            candidate.coerceIn(0L, knownDurationMillis - 500L)
        } else {
            maxOf(0L, candidate)
        }

        pendingResumePositionMillis = safeResumeMillis

        if (perTrackRetryCount < MAX_RETRIES_PER_TRACK) {
            perTrackRetryCount++
            val delayMillis = if (perTrackRetryCount == 1) {
                FIRST_RETRY_DELAY_MILLIS
            } else {
                SECOND_RETRY_DELAY_MILLIS
            }
            return RecoveryDecision(
                type = ActionType.RETRY_SAME_TRACK,
                resumePositionMillis = safeResumeMillis,
                delayMillis = delayMillis,
                attemptNumber = perTrackRetryCount
            )
        }

        consecutiveFailedTracks++
        perTrackRetryCount = 0

        if (queueSize > 1 && consecutiveFailedTracks < MAX_CONSECUTIVE_FAILED_TRACKS) {
            activeRecoveryItemKey = null
            pendingResumePositionMillis = PlayQueueItem.RECOVERY_UNSET
            return RecoveryDecision(
                type = ActionType.SKIP_TO_NEXT_TRACK,
                resumePositionMillis = 0L,
                delayMillis = SKIP_DELAY_MILLIS,
                attemptNumber = 0
            )
        }

        consecutiveFailedTracks = 0
        activeRecoveryItemKey = null
        pendingResumePositionMillis = PlayQueueItem.RECOVERY_UNSET
        return RecoveryDecision(
            type = ActionType.GIVE_UP_AND_PAUSE,
            resumePositionMillis = safeResumeMillis,
            delayMillis = 0L,
            attemptNumber = 0
        )
    }

    private fun itemKey(item: PlayQueueItem): String = "${item.serviceId}:${item.url}"

    companion object {
        const val MAX_RETRIES_PER_TRACK = 2
        const val MAX_CONSECUTIVE_FAILED_TRACKS = 3
        const val FIRST_RETRY_DELAY_MILLIS = 1_200L
        const val SECOND_RETRY_DELAY_MILLIS = 2_500L
        const val SKIP_DELAY_MILLIS = 1_000L
        const val HEALTHY_PLAYBACK_RESET_MILLIS = 3_500L
        const val HEALTHY_POSITION_ADVANCE_MILLIS = 3_000L
        private const val MAX_CAUSE_DEPTH = 12

        @JvmStatic
        fun isHttp403Error(error: Throwable?): Boolean {
            var current = error
            var depth = 0
            while (current != null && depth < MAX_CAUSE_DEPTH) {
                if (current is HttpDataSource.InvalidResponseCodeException &&
                    current.responseCode == 403
                ) {
                    return true
                }
                current = current.cause
                depth++
            }
            return false
        }

        @JvmStatic
        fun evictStaleStreamCaches(playQueue: PlayQueue?) {
            if (playQueue != null) {
                val infoCache = InfoCache.getInstance()
                val current = playQueue.item
                if (current != null) {
                    infoCache.removeInfo(current.serviceId, current.url, InfoCache.Type.STREAM)
                }
                val next = playQueue.getItem(playQueue.index + 1)
                if (next != null) {
                    infoCache.removeInfo(next.serviceId, next.url, InfoCache.Type.STREAM)
                }
            }
            YoutubeProgressiveDashManifestCreator.getCache().clear()
            YoutubeOtfDashManifestCreator.getCache().clear()
            YoutubePostLiveStreamDvrDashManifestCreator.getCache().clear()
        }
    }
}
