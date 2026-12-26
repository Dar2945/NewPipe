/*
 * SPDX-FileCopyrightText: 2026 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.local.savedplaylist

import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.FragmentSavedFullPlaylistsBinding
import org.schabi.newpipe.databinding.ItemSavedFullPlaylistBinding
import org.schabi.newpipe.error.ErrorUtil
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.util.DeviceUtils
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.image.CoilHelper

class SavedFullPlaylistsFragment : BaseFragment() {
    private var binding: FragmentSavedFullPlaylistsBinding? = null
    private val disposables = CompositeDisposable()
    private val adapter = SavedPlaylistsAdapter()
    private var currentSummaries: List<SavedFullPlaylistSummary> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val viewBinding = FragmentSavedFullPlaylistsBinding.inflate(inflater, container, false)
        binding = viewBinding
        return viewBinding.root
    }

    override fun initViews(rootView: View, savedInstanceState: Bundle?) {
        super.initViews(rootView, savedInstanceState)
        binding?.itemsList?.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        setTitle(getString(R.string.saved_full_playlists_title))
        loadSavedPlaylists()
    }

    override fun onDestroyView() {
        disposables.clear()
        binding = null
        super.onDestroyView()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        inflater.inflate(R.menu.menu_saved_full_playlists, menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_add_playlist_url -> {
                showAddByUrlDialog()
                true
            }

            R.id.action_sync_all_playlists -> {
                syncAllPlaylists()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun loadSavedPlaylists() {
        val ctx = context ?: return
        disposables.add(
            Single.fromCallable { SavedFullPlaylistManager.getSummaries(ctx) }
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                    { summaries ->
                        currentSummaries = summaries
                        adapter.submitList(summaries)
                        binding?.emptyStateText?.visibility =
                            if (summaries.isEmpty()) View.VISIBLE else View.GONE
                    },
                    { error ->
                        ErrorUtil.showUiErrorSnackbar(this, "Loading saved full playlists", error)
                    }
                )
        )
    }

    private fun playSavedPlaylist(summary: SavedFullPlaylistSummary, shuffle: Boolean) {
        val ctx = context ?: return
        disposables.add(
            Single.fromCallable {
                SavedFullPlaylistManager.getPlaylist(ctx, summary.id)
                    ?: throw IllegalStateException("Saved playlist not found")
            }
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                    { playlist ->
                        if (playlist.streams.isEmpty()) {
                            Toast.makeText(
                                ctx,
                                R.string.saved_playlist_empty_streams,
                                Toast.LENGTH_SHORT
                            ).show()
                            return@subscribe
                        }
                        val queue = if (shuffle) {
                            SavedFullPlaylistManager.buildShuffledPlayQueue(playlist)
                        } else {
                            SavedFullPlaylistManager.buildPlayQueue(playlist, 0, false)
                        }
                        NavigationHelper.playOnBackgroundPlayer(ctx, queue, false)
                    },
                    { error ->
                        ErrorUtil.showUiErrorSnackbar(this, "Playing saved full playlist", error)
                    }
                )
        )
    }

    private fun syncSinglePlaylist(serviceId: Int, url: String) {
        val ctx = context ?: return
        var fetchDisposable: Disposable? = null
        val progressDialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.saved_playlist_fetching_title)
            .setMessage(getString(R.string.saved_playlist_fetching_progress, 0))
            .setCancelable(true)
            .setNegativeButton(R.string.cancel) { dialog, _ ->
                fetchDisposable?.dispose()
                dialog.dismiss()
            }
            .setOnCancelListener {
                fetchDisposable?.dispose()
            }
            .create()
        progressDialog.show()

        fetchDisposable = SavedFullPlaylistManager.fetchAndSave(
            ctx,
            serviceId,
            url
        ) { loaded, expectedTotal ->
            if (!isAdded || !progressDialog.isShowing) {
                return@fetchAndSave
            }
            val message = if (expectedTotal > 0L) {
                getString(R.string.saved_playlist_fetching_progress_total, loaded, expectedTotal)
            } else {
                getString(R.string.saved_playlist_fetching_progress, loaded)
            }
            progressDialog.setMessage(message)
        }
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { saved ->
                    if (progressDialog.isShowing) {
                        progressDialog.dismiss()
                    }
                    if (!isAdded) {
                        return@subscribe
                    }
                    Toast.makeText(
                        ctx,
                        getString(R.string.saved_playlist_saved_toast, saved.streamCount),
                        Toast.LENGTH_SHORT
                    ).show()
                    loadSavedPlaylists()
                },
                { error ->
                    if (progressDialog.isShowing) {
                        progressDialog.dismiss()
                    }
                    if (isAdded) {
                        ErrorUtil.showUiErrorSnackbar(this, "Syncing saved full playlist", error)
                    }
                }
            )
        disposables.add(fetchDisposable)
    }

    private fun showAddByUrlDialog() {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.saved_playlist_add_url_hint)
            setSingleLine(true)
        }
        val padding = DeviceUtils.dpToPx(20, ctx)
        val container = FrameLayout(ctx).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        AlertDialog.Builder(ctx)
            .setTitle(R.string.saved_playlist_add_url)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                val rawUrl = input.text?.toString()?.trim().orEmpty()
                if (rawUrl.isEmpty()) {
                    Toast.makeText(ctx, R.string.saved_playlist_invalid_url, Toast.LENGTH_SHORT)
                        .show()
                    return@setPositiveButton
                }
                val service = runCatching { NewPipe.getServiceByUrl(rawUrl) }.getOrNull()
                val linkType = runCatching { service?.getLinkTypeByUrl(rawUrl) }.getOrNull()
                if (service == null || linkType != StreamingService.LinkType.PLAYLIST) {
                    Toast.makeText(ctx, R.string.saved_playlist_invalid_url, Toast.LENGTH_SHORT)
                        .show()
                    return@setPositiveButton
                }
                syncSinglePlaylist(service.serviceId, rawUrl)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun syncAllPlaylists() {
        val ctx = context ?: return
        val targets = currentSummaries
        if (targets.isEmpty()) {
            return
        }

        var syncDisposable: Disposable? = null
        val progressDialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.saved_playlist_sync_all)
            .setMessage("0 / ${targets.size}")
            .setCancelable(true)
            .setNegativeButton(R.string.cancel) { dialog, _ ->
                syncDisposable?.dispose()
                dialog.dismiss()
            }
            .setOnCancelListener {
                syncDisposable?.dispose()
            }
            .create()
        progressDialog.show()

        var syncedCount = 0
        syncDisposable = Observable.fromIterable(targets)
            .concatMapSingle { summary ->
                SavedFullPlaylistManager.fetchAndSave(ctx, summary.serviceId, summary.url)
            }
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { saved ->
                    syncedCount++
                    if (isAdded && progressDialog.isShowing) {
                        progressDialog.setMessage(
                            "$syncedCount / ${targets.size}: ${saved.name} (${saved.streamCount})"
                        )
                    }
                },
                { error ->
                    if (progressDialog.isShowing) {
                        progressDialog.dismiss()
                    }
                    if (isAdded) {
                        ErrorUtil.showUiErrorSnackbar(this, "Syncing all saved playlists", error)
                        loadSavedPlaylists()
                    }
                },
                {
                    if (progressDialog.isShowing) {
                        progressDialog.dismiss()
                    }
                    if (isAdded) {
                        Toast.makeText(
                            ctx,
                            getString(R.string.saved_playlist_sync_all_done, syncedCount),
                            Toast.LENGTH_SHORT
                        ).show()
                        loadSavedPlaylists()
                    }
                }
            )
        disposables.add(syncDisposable)
    }

    private fun confirmDelete(summary: SavedFullPlaylistSummary) {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.saved_playlist_delete_confirm, summary.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                disposables.add(
                    Single.fromCallable {
                        SavedFullPlaylistManager.deletePlaylist(ctx, summary.id)
                        true
                    }
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(
                            { loadSavedPlaylists() },
                            { error ->
                                ErrorUtil.showUiErrorSnackbar(
                                    this,
                                    "Deleting saved full playlist",
                                    error
                                )
                            }
                        )
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private inner class SavedPlaylistsAdapter :
        RecyclerView.Adapter<SavedPlaylistsAdapter.ViewHolder>() {

        private val items = ArrayList<SavedFullPlaylistSummary>()

        fun submitList(newItems: List<SavedFullPlaylistSummary>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val itemBinding = ItemSavedFullPlaylistBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(itemBinding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class ViewHolder(
            private val itemBinding: ItemSavedFullPlaylistBinding
        ) : RecyclerView.ViewHolder(itemBinding.root) {

            fun bind(summary: SavedFullPlaylistSummary) {
                val ctx = itemBinding.root.context
                itemBinding.itemTitleView.text = summary.name
                itemBinding.itemStreamCountView.text = summary.streamCount.toString()

                val durationText = Localization.getDurationString(
                    summary.totalDurationSeconds,
                    true,
                    true
                )
                val syncedRelative = DateUtils.getRelativeTimeSpanString(
                    summary.lastSyncedEpochMillis,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                )
                val syncedText = ctx.getString(R.string.saved_playlist_last_synced, syncedRelative)
                itemBinding.itemSubtitleView.text = Localization.concatenateStrings(
                    summary.uploaderName,
                    durationText,
                    syncedText
                )

                CoilHelper.loadPlaylistThumbnail(
                    itemBinding.itemThumbnailView,
                    summary.thumbnailUrl
                )

                itemBinding.itemRoot.setOnClickListener {
                    NavigationHelper.openSavedFullPlaylistDetailFragment(getFM(), summary.id)
                }
                itemBinding.buttonShuffleBg.setOnClickListener {
                    playSavedPlaylist(summary, true)
                }
                itemBinding.buttonPlayBg.setOnClickListener {
                    playSavedPlaylist(summary, false)
                }
                itemBinding.buttonSync.setOnClickListener {
                    syncSinglePlaylist(summary.serviceId, summary.url)
                }
                itemBinding.buttonDelete.setOnClickListener {
                    confirmDelete(summary)
                }
            }
        }
    }
}
