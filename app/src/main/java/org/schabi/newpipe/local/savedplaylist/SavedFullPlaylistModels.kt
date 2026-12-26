/*
 * SPDX-FileCopyrightText: 2026 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.local.savedplaylist

import kotlinx.serialization.Serializable
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.util.image.ImageStrategy

@Serializable
data class SavedStreamItem(
    val serviceId: Int,
    val url: String,
    val title: String,
    val uploaderName: String = "",
    val uploaderUrl: String? = null,
    val thumbnailUrl: String? = null,
    val duration: Long = 0L,
    val streamTypeName: String = StreamType.VIDEO_STREAM.name
) {
    fun toStreamInfoItem(): StreamInfoItem {
        val streamType = runCatching { StreamType.valueOf(streamTypeName) }
            .getOrDefault(StreamType.VIDEO_STREAM)
        return StreamInfoItem(serviceId, url, title, streamType).apply {
            duration = this@SavedStreamItem.duration
            uploaderName = this@SavedStreamItem.uploaderName
            uploaderUrl = this@SavedStreamItem.uploaderUrl
            thumbnails = ImageStrategy.dbUrlToImageList(this@SavedStreamItem.thumbnailUrl)
        }
    }

    companion object {
        fun fromStreamInfoItem(item: StreamInfoItem): SavedStreamItem {
            return SavedStreamItem(
                serviceId = item.serviceId,
                url = item.url.orEmpty(),
                title = item.name.orEmpty(),
                uploaderName = item.uploaderName.orEmpty(),
                uploaderUrl = item.uploaderUrl,
                thumbnailUrl = ImageStrategy.imageListToDbUrl(item.thumbnails),
                duration = item.duration,
                streamTypeName = item.streamType?.name ?: StreamType.VIDEO_STREAM.name
            )
        }
    }
}

@Serializable
data class SavedFullPlaylistSummary(
    val id: String,
    val serviceId: Int,
    val url: String,
    val name: String,
    val uploaderName: String,
    val thumbnailUrl: String? = null,
    val streamCount: Int,
    val totalDurationSeconds: Long,
    val lastSyncedEpochMillis: Long
)

@Serializable
data class SavedFullPlaylist(
    val id: String,
    val serviceId: Int,
    val url: String,
    val name: String,
    val uploaderName: String,
    val thumbnailUrl: String? = null,
    val lastSyncedEpochMillis: Long,
    val streams: List<SavedStreamItem>
) {
    val streamCount: Int
        get() = streams.size

    val totalDurationSeconds: Long
        get() = streams.sumOf { maxOf(it.duration, 0L) }

    fun toSummary(): SavedFullPlaylistSummary {
        return SavedFullPlaylistSummary(
            id = id,
            serviceId = serviceId,
            url = url,
            name = name,
            uploaderName = uploaderName,
            thumbnailUrl = thumbnailUrl,
            streamCount = streamCount,
            totalDurationSeconds = totalDurationSeconds,
            lastSyncedEpochMillis = lastSyncedEpochMillis
        )
    }
}
