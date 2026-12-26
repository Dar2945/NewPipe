/*
 * SPDX-FileCopyrightText: 2026 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.local.savedplaylist

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.FragmentSavedFullPlaylistDetailBinding
import org.schabi.newpipe.databinding.ListStreamMiniItemBinding
import org.schabi.newpipe.error.ErrorUtil
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.image.CoilHelper

class SavedFullPlaylistDetailFragment : BaseFragment() {
    private var binding: FragmentSavedFullPlaylistDetailBinding? = null
    private val disposables = CompositeDisposable()
    private val adapter = SavedStreamsAdapter()
    private var playlistId: String = ""
    private var currentPlaylist: SavedFullPlaylist? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setHasOptionsMenu(true)
        playlistId = arguments?.getString(ARG_PLAYLIST_ID).orEmpty()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val viewBinding = FragmentSavedFullPlaylistDetailBinding.inflate(
            inflater,
            container,
            false
        )
        binding = viewBinding
        return viewBinding.root
    }

    override fun initViews(rootView: View, savedInstanceState: Bundle?) {
        super.initViews(rootView, savedInstanceState)
        binding?.streamsRecyclerView?.adapter = adapter
    }

    override fun initListeners() {
        super.initListeners()
        binding?.btnShuffleBackground?.setOnClickListener {
            playCurrentPlaylist(startIndex = -1, shuffle = true, background = true)
        }
        binding?.btnPlayBackground?.setOnClickListener {
            playCurrentPlaylist(startIndex = 0, shuffle = false, background = true)
        }
        binding?.btnPlayMain?.setOnClickListener {
            playCurrentPlaylist(startIndex = 0, shuffle = false, background = false)
        }
    }

    override fun onResume() {
        super.onResume()
        loadPlaylist()
    }

    override fun onDestroyView() {
        disposables.clear()
        binding = null
        super.onDestroyView()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        inflater.inflate(R.menu.menu_saved_full_playlist_detail, menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_sync_saved_playlist -> {
                syncCurrentPlaylist()
                true
            }

            R.id.action_open_remote_playlist -> {
                currentPlaylist?.let { playlist ->
                    NavigationHelper.openPlaylistFragment(
                        getFM(),
                        playlist.serviceId,
                        playlist.url,
                        playlist.name
                    )
                }
                true
            }

            R.id.action_delete_saved_playlist -> {
                confirmDelete()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun loadPlaylist() {
        val ctx = context ?: return
        if (playlistId.isEmpty()) {
            return
        }
        disposables.add(
            Single.fromCallable {
                SavedFullPlaylistManager.getPlaylist(ctx, playlistId)
                    ?: throw IllegalStateException("Saved playlist not found")
            }
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                    { playlist -> bindPlaylist(playlist) },
                    { error ->
                        ErrorUtil.showUiErrorSnackbar(this, "Loading saved full playlist", error)
                    }
                )
        )
    }

    private fun bindPlaylist(playlist: SavedFullPlaylist) {
        currentPlaylist = playlist
        setTitle(playlist.name)

        val viewBinding = binding ?: return
        val ctx = context ?: return
        viewBinding.playlistTitleView.text = playlist.name

        val countText = Localization.localizeStreamCount(ctx, playlist.streamCount.toLong())
        val durationText = Localization.getDurationString(
            playlist.totalDurationSeconds,
            true,
            true
        )
        val syncedRelative = DateUtils.getRelativeTimeSpanString(
            playlist.lastSyncedEpochMillis,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS
        )
        val syncedText = getString(R.string.saved_playlist_last_synced, syncedRelative)

        viewBinding.playlistMetaView.text = Localization.concatenateStrings(
            playlist.uploaderName,
            countText,
            durationText,
            syncedText
        )

        adapter.submitList(playlist.streams)
    }

    private fun playCurrentPlaylist(startIndex: Int, shuffle: Boolean, background: Boolean) {
        val ctx = context ?: return
        val playlist = currentPlaylist ?: return
        if (playlist.streams.isEmpty()) {
            Toast.makeText(ctx, R.string.saved_playlist_empty_streams, Toast.LENGTH_SHORT).show()
            return
        }

        val queue = if (shuffle && startIndex < 0) {
            SavedFullPlaylistManager.buildShuffledPlayQueue(playlist)
        } else {
            SavedFullPlaylistManager.buildPlayQueue(playlist, startIndex, shuffle)
        }

        if (background) {
            NavigationHelper.playOnBackgroundPlayer(ctx, queue, false)
        } else {
            activity?.let { NavigationHelper.playOnMainPlayer(it, queue) }
        }
    }

    private fun syncCurrentPlaylist() {
        val ctx = context ?: return
        val playlist = currentPlaylist ?: return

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
            playlist.serviceId,
            playlist.url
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
                    playlistId = saved.id
                    bindPlaylist(saved)
                    Toast.makeText(
                        ctx,
                        getString(R.string.saved_playlist_saved_toast, saved.streamCount),
                        Toast.LENGTH_SHORT
                    ).show()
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

    private fun confirmDelete() {
        val ctx = context ?: return
        val playlist = currentPlaylist ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.saved_playlist_delete_confirm, playlist.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                disposables.add(
                    Single.fromCallable {
                        SavedFullPlaylistManager.deletePlaylist(ctx, playlist.id)
                        true
                    }
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(
                            {
                                if (isAdded) {
                                    parentFragmentManager.popBackStack()
                                }
                            },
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

    private fun showStreamOptionsDialog(position: Int, item: SavedStreamItem) {
        val ctx = context ?: return
        val options = arrayOf(
            getString(R.string.start_here_on_background),
            getString(R.string.saved_playlist_shuffle_from_here),
            getString(R.string.play_all)
        )
        AlertDialog.Builder(ctx)
            .setTitle(item.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> playCurrentPlaylist(startIndex = position, shuffle = false, background = true)
                    1 -> playCurrentPlaylist(startIndex = position, shuffle = true, background = true)
                    2 -> playCurrentPlaylist(startIndex = position, shuffle = false, background = false)
                }
            }
            .show()
    }

    private inner class SavedStreamsAdapter :
        RecyclerView.Adapter<SavedStreamsAdapter.ViewHolder>() {

        private val items = ArrayList<SavedStreamItem>()

        fun submitList(newItems: List<SavedStreamItem>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val itemBinding = ListStreamMiniItemBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(itemBinding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position], position)
        }

        override fun getItemCount(): Int = items.size

        inner class ViewHolder(
            private val itemBinding: ListStreamMiniItemBinding
        ) : RecyclerView.ViewHolder(itemBinding.root) {

            fun bind(item: SavedStreamItem, position: Int) {
                itemBinding.itemVideoTitleView.text = item.title
                itemBinding.itemUploaderView.text = item.uploaderName
                itemBinding.itemProgressView.visibility = View.GONE
                if (item.duration > 0L) {
                    itemBinding.itemDurationView.visibility = View.VISIBLE
                    itemBinding.itemDurationView.text = Localization.getDurationString(item.duration)
                } else {
                    itemBinding.itemDurationView.visibility = View.GONE
                }
                CoilHelper.loadThumbnail(itemBinding.itemThumbnailView, item.thumbnailUrl)

                itemBinding.itemRoot.setOnClickListener {
                    playCurrentPlaylist(startIndex = position, shuffle = false, background = true)
                }
                itemBinding.itemRoot.setOnLongClickListener {
                    showStreamOptionsDialog(position, item)
                    true
                }
            }
        }
    }

    companion object {
        private const val ARG_PLAYLIST_ID = "saved_full_playlist_id"

        @JvmStatic
        fun newInstance(playlistId: String): SavedFullPlaylistDetailFragment {
            return SavedFullPlaylistDetailFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_PLAYLIST_ID, playlistId)
                }
            }
        }
    }
}
