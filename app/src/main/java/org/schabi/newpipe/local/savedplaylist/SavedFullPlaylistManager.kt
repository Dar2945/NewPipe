/*
 * SPDX-FileCopyrightText: 2026 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.local.savedplaylist

import android.content.Context
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ThreadLocalRandom
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.ExtractorHelper
import org.schabi.newpipe.util.image.ImageStrategy

object SavedFullPlaylistManager {
    private const val STORAGE_DIR_NAME = "saved_full_playlists"
    private const val PLAYLISTS_SUBDIR_NAME = "playlists"
    private const val INDEX_FILE_NAME = "index.json"
    private const val MAX_PAGES = 500

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun interface ProgressListener {
        fun onProgress(loadedCount: Int, expectedTotal: Long)
    }

    @JvmStatic
    fun computePlaylistId(serviceId: Int, url: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$serviceId:${url.trim()}".toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { "%02x".format(it) }.take(24)
    }

    private fun getBaseDir(context: Context): File {
        return File(context.applicationContext.filesDir, STORAGE_DIR_NAME)
    }

    @JvmStatic
    fun getSummaries(context: Context): List<SavedFullPlaylistSummary> {
        return getSummaries(getBaseDir(context))
    }

    fun getSummaries(baseDir: File): List<SavedFullPlaylistSummary> = synchronized(lock) {
        val indexFile = File(baseDir, INDEX_FILE_NAME)
        if (!indexFile.exists()) {
            return emptyList()
        }
        return runCatching {
            val raw = indexFile.readText(Charsets.UTF_8)
            json.decodeFromString(ListSerializer(SavedFullPlaylistSummary.serializer()), raw)
                .sortedByDescending { it.lastSyncedEpochMillis }
        }.getOrDefault(emptyList())
    }

    @JvmStatic
    fun isSaved(context: Context, serviceId: Int, url: String): Boolean {
        val id = computePlaylistId(serviceId, url)
        return isSaved(getBaseDir(context), id)
    }

    fun isSaved(baseDir: File, id: String): Boolean = synchronized(lock) {
        playlistFile(baseDir, id).exists()
    }

    @JvmStatic
    fun getPlaylist(context: Context, id: String): SavedFullPlaylist? {
        return getPlaylist(getBaseDir(context), id)
    }

    fun getPlaylist(baseDir: File, id: String): SavedFullPlaylist? = synchronized(lock) {
        val file = playlistFile(baseDir, id)
        if (!file.exists()) {
            return null
        }
        return runCatching {
            json.decodeFromString(SavedFullPlaylist.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    @JvmStatic
    fun getPlaylistByUrl(context: Context, serviceId: Int, url: String): SavedFullPlaylist? {
        return getPlaylist(context, computePlaylistId(serviceId, url))
    }

    @JvmStatic
    fun savePlaylist(context: Context, playlist: SavedFullPlaylist) {
        savePlaylist(getBaseDir(context), playlist)
    }

    fun savePlaylist(baseDir: File, playlist: SavedFullPlaylist) = synchronized(lock) {
        val playlistsDir = File(baseDir, PLAYLISTS_SUBDIR_NAME)
        if (!playlistsDir.exists()) {
            playlistsDir.mkdirs()
        }

        val payload = json.encodeToString(SavedFullPlaylist.serializer(), playlist)
        writeAtomically(playlistFile(baseDir, playlist.id), payload)

        val updatedSummaries = getSummaries(baseDir)
            .filterNot { it.id == playlist.id }
            .toMutableList()
        updatedSummaries.add(0, playlist.toSummary())

        val indexPayload = json.encodeToString(
            ListSerializer(SavedFullPlaylistSummary.serializer()),
            updatedSummaries.sortedByDescending { it.lastSyncedEpochMillis }
        )
        writeAtomically(File(baseDir, INDEX_FILE_NAME), indexPayload)
    }

    @JvmStatic
    fun deletePlaylist(context: Context, id: String) {
        deletePlaylist(getBaseDir(context), id)
    }

    fun deletePlaylist(baseDir: File, id: String) = synchronized(lock) {
        val file = playlistFile(baseDir, id)
        if (file.exists()) {
            file.delete()
        }
        val updatedSummaries = getSummaries(baseDir).filterNot { it.id == id }
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
        val indexPayload = json.encodeToString(
            ListSerializer(SavedFullPlaylistSummary.serializer()),
            updatedSummaries
        )
        writeAtomically(File(baseDir, INDEX_FILE_NAME), indexPayload)
    }

    @JvmStatic
    @JvmOverloads
    fun fetchAndSave(
        context: Context,
        serviceId: Int,
        url: String,
        progressListener: ProgressListener? = null
    ): Single<SavedFullPlaylist> {
        val appContext = context.applicationContext
        return Single.fromCallable {
            val info: PlaylistInfo = ExtractorHelper.getPlaylistInfo(serviceId, url, true)
                .blockingGet()

            val collected = ArrayList<StreamInfoItem>()
            info.relatedItems.filterIsInstanceTo(collected)

            val expectedTotal = info.streamCount
            reportProgress(progressListener, collected.size, expectedTotal)

            val seenPages = HashSet<String>()
            var nextPage: Page? = if (info.hasNextPage()) info.nextPage else null
            var pageCount = 0

            while (Page.isValid(nextPage) && pageCount < MAX_PAGES) {
                val signature = buildPageSignature(nextPage!!)
                if (!seenPages.add(signature)) {
                    break
                }

                val pageResult = ExtractorHelper
                    .getMorePlaylistItems(info.serviceId, info.url, nextPage)
                    .blockingGet()
                val pageStreams = pageResult.items.filterIsInstance<StreamInfoItem>()

                if (pageStreams.isEmpty() && !pageResult.hasNextPage()) {
                    break
                }

                collected.addAll(pageStreams)
                pageCount++
                reportProgress(progressListener, collected.size, expectedTotal)

                nextPage = if (pageResult.hasNextPage()) pageResult.nextPage else null
            }

            val savedStreams = collected.map { SavedStreamItem.fromStreamInfoItem(it) }
            val thumbnailUrl = ImageStrategy.imageListToDbUrl(info.thumbnails)
                ?: savedStreams.firstOrNull()?.thumbnailUrl
            val resolvedUrl = info.url.ifBlank { url }
            val playlist = SavedFullPlaylist(
                id = computePlaylistId(info.serviceId, resolvedUrl),
                serviceId = info.serviceId,
                url = resolvedUrl,
                name = info.name.orEmpty(),
                uploaderName = info.uploaderName.orEmpty(),
                thumbnailUrl = thumbnailUrl,
                lastSyncedEpochMillis = System.currentTimeMillis(),
                streams = savedStreams
            )

            savePlaylist(appContext, playlist)
            playlist
        }.subscribeOn(Schedulers.io())
    }

    @JvmStatic
    fun buildShuffledPlayQueue(playlist: SavedFullPlaylist): PlayQueue {
        return buildPlayQueue(playlist, -1, true)
    }

    @JvmStatic
    fun buildPlayQueue(
        playlist: SavedFullPlaylist,
        startIndex: Int,
        shuffle: Boolean
    ): PlayQueue {
        val items = playlist.streams.map { it.toStreamInfoItem() }
        return buildPlayQueueFromStreams(items, startIndex, shuffle)
    }

    fun buildPlayQueueFromStreams(
        items: List<StreamInfoItem>,
        startIndex: Int,
        shuffle: Boolean
    ): PlayQueue {
        if (items.isEmpty()) {
            return SinglePlayQueue(emptyList(), 0)
        }
        if (!shuffle) {
            return SinglePlayQueue(items, startIndex.coerceIn(0, items.lastIndex))
        }
        val chosenStart = if (startIndex in items.indices) {
            startIndex
        } else {
            ThreadLocalRandom.current().nextInt(items.size)
        }
        val queue = SinglePlayQueue(items, chosenStart)
        queue.shuffle()
        return queue
    }

    private fun reportProgress(
        listener: ProgressListener?,
        loadedCount: Int,
        expectedTotal: Long
    ) {
        if (listener == null) {
            return
        }
        AndroidSchedulers.mainThread().scheduleDirect {
            listener.onProgress(loadedCount, expectedTotal)
        }
    }

    internal fun buildPageSignature(page: Page): String {
        val idsPart = page.ids?.joinToString(",") ?: ""
        val cookiesPart = page.cookies?.entries
            ?.sortedBy { it.key }
            ?.joinToString(",") { "${it.key}=${it.value}" }
            ?: ""
        val bodyBytes = page.body
        val bodyHash = if (bodyBytes != null && bodyBytes.isNotEmpty()) {
            MessageDigest.getInstance("SHA-256")
                .digest(bodyBytes)
                .joinToString(separator = "") { "%02x".format(it) }
        } else {
            ""
        }
        return "${page.url.orEmpty()}|${page.id.orEmpty()}|$idsPart|$cookiesPart|$bodyHash"
    }

    private fun playlistFile(baseDir: File, id: String): File {
        return File(File(baseDir, PLAYLISTS_SUBDIR_NAME), "$id.json")
    }

    private fun writeAtomically(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tempFile = File(target.parentFile, "${target.name}.tmp")
        tempFile.writeText(content, Charsets.UTF_8)
        if (!tempFile.renameTo(target)) {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
        }
    }
}
