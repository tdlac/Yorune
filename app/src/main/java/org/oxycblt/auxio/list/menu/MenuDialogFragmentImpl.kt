/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * MenuDialogFragmentImpl.kt is part of Auxio.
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
 
package org.oxycblt.auxio.list.menu

import android.os.Bundle
import android.view.MenuItem
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogMenuBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.BookmarkListDialogFragment
import org.oxycblt.auxio.playback.BookmarkNoteDialogFragment
import org.oxycblt.auxio.playback.PlaybackBottomAction
import org.oxycblt.auxio.playback.PlaybackBottomActionController
import org.oxycblt.auxio.playback.PlaybackCustomizeSheet
import org.oxycblt.auxio.playback.PlaybackLayoutPreset
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.effectiveLyricsFirstActions
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.playback.timer.SleepTimerDialogFragment
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.share
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.WebDavDiscOverrideManager
import org.oxycblt.auxio.webdav.WebDavDownload
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

/**
 * [MenuDialogFragment] implementation for a [Song].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class SongMenuDialogFragment : MenuDialogFragment<Menu.ForSong>() {
    override val menuModel: MenuViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val args: SongMenuDialogFragmentArgs by navArgs()

    @Inject lateinit var playbackManager: org.oxycblt.auxio.playback.state.PlaybackStateManager
    @Inject lateinit var sleepTimerState: org.oxycblt.auxio.playback.timer.SleepTimerState
    @Inject lateinit var bookmarkStore: org.oxycblt.auxio.playback.BookmarkStore
    private var actionController: PlaybackBottomActionController? = null

    override val parcel
        get() = args.parcel

    override fun onBindingCreated(binding: DialogMenuBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        actionController = PlaybackBottomActionController(this, playbackModel)
    }

    override fun onDestroyBinding(binding: DialogMenuBinding) {
        actionController?.release()
        actionController = null
        super.onDestroyBinding(binding)
    }

    // Nothing to disable in song menus.
    override fun getDisabledItemIds(menu: Menu.ForSong) = setOf<Int>()

    private fun getQueueItemsForSong(song: Song): Int? {
        val currentQueue = playbackManager.queue
        val currentIndex = playbackManager.index
        if (currentIndex !in 0 until currentQueue.size) return null

        var targetIndex = -1
        for (i in currentIndex until currentQueue.size) {
            if (currentQueue[i] == song) {
                targetIndex = i
                break
            }
        }
        if (targetIndex == -1) return null
        return org.oxycblt.auxio.playback.timer.sleepAfterItemsForIndex(
            targetIndex,
            currentIndex,
            currentQueue.size,
        )
    }

    override fun getInvisibleItemIds(menu: Menu.ForSong): Set<Int> {
        val hidden = mutableSetOf<Int>()
        if (menu.res != R.menu.playback_song) {
            hidden.add(R.id.action_customize_playback)
        }
        if (getQueueItemsForSong(menu.song) == null) {
            hidden.add(R.id.action_sleep_timer_stop)
        }
        val visibleActions = playbackModel.bottomActions.value
        if (playbackModel.layoutPreset.value == PlaybackLayoutPreset.LYRICS_FIRST) {
            hidden.add(R.id.action_toggle_lyrics)
        }
        if (PlaybackBottomAction.REPEAT in visibleActions) hidden.add(R.id.action_change_repeat)
        if (PlaybackBottomAction.EQUALIZER in visibleActions)
            hidden.add(R.id.action_open_equalizer)
        if (PlaybackBottomAction.LYRICS in visibleActions) hidden.add(R.id.action_toggle_lyrics)
        if (PlaybackBottomAction.QUEUE in visibleActions) hidden.add(R.id.action_open_queue)
        if (PlaybackBottomAction.SLEEP_TIMER in visibleActions)
            hidden.add(R.id.action_sleep_timer)
        if (PlaybackBottomAction.SPEED in visibleActions)
            hidden.add(R.id.action_playback_speed)
        return hidden
    }

    override fun onCustomizeMenuItem(item: MenuItem, menu: Menu.ForSong) {
        if (item.itemId == R.id.action_sleep_timer_stop) {
            val items = getQueueItemsForSong(menu.song)
            if (items != null) {
                item.title =
                    resources.getQuantityString(
                        R.plurals.fmt_sleep_timer_stop_after_n_tracks,
                        items,
                        items,
                    )
            }
        }
    }

    override fun getMenuItemTrailing(item: MenuItem, menu: Menu.ForSong): MenuTrailing {
        val ctx = requireContext()
        return when (item.itemId) {
            R.id.action_playlist_add,
            R.id.action_album_details -> MenuTrailing(showChevron = true)
            R.id.action_customize_playback -> {
                val presetLabel =
                    when (playbackModel.layoutPreset.value) {
                        PlaybackLayoutPreset.LYRICS_FIRST -> R.string.set_playback_layout_lyrics
                        else -> R.string.set_playback_layout_cover
                    }
                MenuTrailing(trailingText = getString(presetLabel))
            }
            R.id.action_playback_speed -> {
                val speed = playbackModel.playbackSpeed.value
                MenuTrailing(
                    trailingText =
                        org.oxycblt.auxio.playback.PlaybackSpeedDialogFragment.formatPlaybackSpeed(
                            speed
                        ),
                    monospaceTrailing = true,
                )
            }
            R.id.action_sleep_timer -> {
                val cfg = sleepTimerState.config.value
                val remSec = sleepTimerState.remainingSeconds.value
                val status =
                    when {
                        cfg.enableAfterMins && remSec > 0 ->
                            String.format(java.util.Locale.US, "%02d:%02d", remSec / 60, remSec % 60)
                        cfg.enableAfterItems && cfg.sleepAfterItems > 0 ->
                            resources.getQuantityString(
                                R.plurals.fmt_sleep_timer_stop_after_n_tracks,
                                cfg.sleepAfterItems,
                                cfg.sleepAfterItems,
                            )
                        else -> getString(R.string.lbl_menu_timer_off)
                    }
                MenuTrailing(trailingText = status, monospaceTrailing = cfg.enableAfterMins && remSec > 0)
            }
            R.id.action_bookmark_add -> {
                if (playbackManager.currentSong?.uid == menu.song.uid) {
                    val posSec =
                        (playbackManager.progression.calculateElapsedPositionMs() / 1000L)
                            .coerceAtLeast(0L)
                    val stamp =
                        String.format(java.util.Locale.US, "%02d:%02d", posSec / 60, posSec % 60)
                    MenuTrailing(badgeText = stamp)
                } else {
                    MenuTrailing.NONE
                }
            }
            R.id.action_bookmarks -> {
                val count = bookmarkStore.countMap.value[menu.song.album.uid.toString()] ?: 0
                MenuTrailing(
                    trailingText =
                        if (count > 0) getString(R.string.fmt_menu_bookmark_count, count) else null,
                    showChevron = true,
                )
            }
            R.id.action_artist_details ->
                MenuTrailing(
                    trailingText = menu.song.artists.resolveNames(ctx),
                    showChevron = true,
                )
            R.id.action_detail -> {
                val tiers = org.oxycblt.auxio.music.AudioFormatHelper.formatAudioSpecTiers(menu.song)
                val shortSpec = tiers.getOrNull(1) ?: tiers.firstOrNull()
                MenuTrailing(
                    trailingText = shortSpec,
                    showChevron = true,
                    monospaceTrailing = true,
                )
            }
            else -> MenuTrailing.NONE
        }
    }

    override fun updateMenu(binding: DialogMenuBinding, menu: Menu.ForSong) {
        val context = requireContext()
        binding.menuCover.bind(menu.song)
        binding.menuType.text = getString(R.string.lbl_song)
        binding.menuName.text = menu.song.name.resolve(context)

        val artistText = menu.song.artists.resolveNames(context)
        val albumText = menu.song.album.name.resolve(context)
        binding.menuInfo.text =
            if (albumText.isNotBlank() && albumText != artistText) {
                "$artistText · $albumText"
            } else {
                artistText
            }

        val specParts = mutableListOf<String>()
        val fmt = org.oxycblt.auxio.music.AudioFormatHelper.formatShortName(menu.song)
        if (fmt.isNotBlank() && fmt != "UNKNOWN") specParts.add(fmt)
        if (menu.song.sampleRateHz > 0) {
            specParts.add(
                String.format(java.util.Locale.US, "%.1f kHz", menu.song.sampleRateHz / 1000f)
            )
        }
        val spec = specParts.joinToString(" · ")
        binding.menuSpecBadgeCard.visibility = if (spec.isNotBlank()) android.view.View.VISIBLE else android.view.View.GONE
        binding.menuSpecBadge.text = spec
    }

    override fun onClick(item: MenuItem, menu: Menu.ForSong) {
        when (item.itemId) {
            R.id.action_play -> playbackModel.playExplicit(menu.song, menu.playWith)
            R.id.action_shuffle -> playbackModel.shuffleExplicit(menu.song, menu.playWith)
            R.id.action_play_next -> {
                playbackModel.playNext(menu.song)
                requireContext().showToast(R.string.lng_play_next)
            }
            R.id.action_queue_add -> {
                playbackModel.addToQueue(menu.song)
                requireContext().showToast(R.string.lng_queue_added)
            }
            R.id.action_change_repeat -> actionController?.perform(PlaybackBottomAction.REPEAT)
            R.id.action_open_equalizer -> actionController?.perform(PlaybackBottomAction.EQUALIZER)
            R.id.action_playback_speed -> {
                dismiss()
                if (
                    parentFragmentManager.findFragmentByTag(
                        org.oxycblt.auxio.playback.PlaybackSpeedDialogFragment.TAG
                    ) == null
                ) {
                    org.oxycblt.auxio.playback.PlaybackSpeedDialogFragment()
                        .show(
                            parentFragmentManager,
                            org.oxycblt.auxio.playback.PlaybackSpeedDialogFragment.TAG,
                        )
                }
            }
            R.id.action_toggle_lyrics -> actionController?.perform(PlaybackBottomAction.LYRICS)
            R.id.action_open_queue -> actionController?.perform(PlaybackBottomAction.QUEUE)
            R.id.action_customize_playback -> {
                dismiss()
                if (parentFragmentManager.findFragmentByTag(PlaybackCustomizeSheet.TAG) == null) {
                    PlaybackCustomizeSheet().show(parentFragmentManager, PlaybackCustomizeSheet.TAG)
                }
            }
            R.id.action_playback_speed -> {
                val speed = playbackModel.playbackSpeed.value
                MenuTrailing(
                    trailingText =
                        org.oxycblt.auxio.playback.PlaybackSpeedDialogFragment.formatPlaybackSpeed(
                            speed
                        ),
                    monospaceTrailing = true,
                )
            }
            R.id.action_sleep_timer -> {
                // Reachable from the playback panel overflow. Settings open the same dialog as a
                // nav destination; there is no action for it inside the nested library graph.
                dismiss()
                if (parentFragmentManager.findFragmentByTag(SleepTimerDialogFragment.TAG) == null) {
                    SleepTimerDialogFragment()
                        .show(parentFragmentManager, SleepTimerDialogFragment.TAG)
                }
            }
            R.id.action_sleep_timer_stop -> {
                val items = getQueueItemsForSong(menu.song)
                if (items != null) {
                    sleepTimerState.updateSleepTimer(
                        org.oxycblt.auxio.playback.timer.SleepTimerConfig(
                            enableAfterItems = true,
                            sleepAfterItems = items,
                        ),
                        playbackManager.index,
                        playbackManager.queue.map { it.uid },
                    )
                    requireContext()
                        .showToast(
                            resources.getQuantityString(
                                R.plurals.fmt_sleep_timer_set_items,
                                items,
                                items,
                            )
                        )
                }
            }
            R.id.action_bookmark_add -> {
                if (playbackManager.currentSong?.uid == menu.song.uid) {
                    val positionMs = playbackManager.progression.calculateElapsedPositionMs()
                    dismiss()
                    if (
                        parentFragmentManager.findFragmentByTag(BookmarkNoteDialogFragment.TAG) ==
                            null
                    ) {
                        BookmarkNoteDialogFragment.newInstance(
                                menu.song.album.uid.toString(),
                                menu.song.uid.toString(),
                                positionMs,
                            )
                            .show(parentFragmentManager, BookmarkNoteDialogFragment.TAG)
                    }
                } else {
                    requireContext().showToast(R.string.msg_bookmark_not_playing)
                }
            }
            R.id.action_clip_create -> {
                dismiss()
                if (
                    parentFragmentManager.findFragmentByTag(
                        org.oxycblt.auxio.playback.clip.CreateClipDialogFragment.TAG
                    ) == null
                ) {
                    org.oxycblt.auxio.playback.clip
                        .CreateClipDialogFragment()
                        .show(
                            parentFragmentManager,
                            org.oxycblt.auxio.playback.clip.CreateClipDialogFragment.TAG,
                        )
                }
            }
            R.id.action_clip_list -> {
                dismiss()
                if (
                    parentFragmentManager.findFragmentByTag(
                        org.oxycblt.auxio.playback.clip.ClipPlaylistDialogFragment.TAG
                    ) == null
                ) {
                    org.oxycblt.auxio.playback.clip
                        .ClipPlaylistDialogFragment()
                        .show(
                            parentFragmentManager,
                            org.oxycblt.auxio.playback.clip.ClipPlaylistDialogFragment.TAG,
                        )
                }
            }
            R.id.action_edit_song_meta -> {
                val orig = menu.song.name.resolve(requireContext())
                dismiss()
                if (
                    parentFragmentManager.findFragmentByTag(
                        org.oxycblt.auxio.detail.EditMetadataDialogFragment.TAG
                    ) == null
                ) {
                    org.oxycblt.auxio.detail.EditMetadataDialogFragment
                        .forSong(menu.song.uid.toString(), orig)
                        .show(
                            parentFragmentManager,
                            org.oxycblt.auxio.detail.EditMetadataDialogFragment.TAG,
                        )
                }
            }
            R.id.action_bookmarks -> {
                dismiss()
                if (
                    parentFragmentManager.findFragmentByTag(BookmarkListDialogFragment.TAG) == null
                ) {
                    BookmarkListDialogFragment.newInstance(menu.song.album.uid.toString())
                        .show(parentFragmentManager, BookmarkListDialogFragment.TAG)
                }
            }
            R.id.action_playlist_add -> musicModel.addToPlaylist(menu.song)
            R.id.action_artist_details -> detailModel.showArtist(menu.song)
            R.id.action_album_details -> detailModel.showAlbum(menu.song.album)
            R.id.action_share -> requireContext().share(menu.song)
            R.id.action_detail -> detailModel.showSong(menu.song)
            R.id.action_adjust_track -> showAdjustTrackDialog(menu.song)
            else -> error("Unexpected menu item selected $item")
        }
    }

    /**
     * 单曲音轨号/碟号纠偏：两格各留空=不改，填正数=改成该值，填 0=清除该项覆盖恢复默认。 保存后 refreshCurrentAlbum 会重建列表（Replace
     * 真重绑），排序与显示号一起归位。
     */
    private fun showAdjustTrackDialog(song: Song) {
        val context = requireContext()
        // dismiss() 后 Fragment 会脱附，届时再访问 activityViewModels() 委托会抛
        // "not attached to an activity"。在 dismiss 前把 ViewModel 取成局部引用，
        // 下面输入框的按钮回调里用这个引用刷新专辑页。
        val detailModelRef = detailModel
        val currentTrack =
            WebDavDiscOverrideManager.getTrackOverride(song.album.uid, song.uid)
                ?: org.oxycblt.auxio.list.sort.NaturalSongComparator.extractNaturalTrackIndex(song)
        val currentDisc =
            WebDavDiscOverrideManager.getDiscOverride(song.album.uid, song.uid)
                ?: (song.disc?.number ?: 1)

        val trackInput =
            com.google.android.material.textfield.TextInputEditText(context).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(currentTrack.toString())
                setSelection(text?.length ?: 0)
            }
        val discInput =
            com.google.android.material.textfield.TextInputEditText(context).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(currentDisc.toString())
                setSelection(text?.length ?: 0)
            }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val trackLayout =
            com.google.android.material.textfield.TextInputLayout(context).apply {
                hint = getString(R.string.lbl_adjust_track_hint)
                setPadding(pad, 0, pad, 0)
                addView(trackInput)
            }
        val discLayout =
            com.google.android.material.textfield.TextInputLayout(context).apply {
                hint = getString(R.string.lbl_adjust_disc_hint)
                setPadding(pad, (8 * resources.displayMetrics.density).toInt(), pad, 0)
                addView(discInput)
            }
        val container =
            android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(trackLayout)
                addView(discLayout)
            }

        dismiss()
        com.google.android.material.dialog
            .MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_adjust_track)
            .setView(container)
            .setPositiveButton(R.string.lbl_ok) { _, _ ->
                val trackNo = trackInput.text?.toString()?.trim()?.toIntOrNull()
                val discNo = discInput.text?.toString()?.trim()?.toIntOrNull()
                // 0 或负数=清除该项覆盖；null(空)=不动；正数=写入新值。
                if (trackNo != null) {
                    WebDavDiscOverrideManager.setTrackOverride(
                        song.album.uid,
                        song.uid,
                        trackNo,
                        context,
                    )
                }
                if (discNo != null) {
                    WebDavDiscOverrideManager.setDiscOverride(
                        song.album.uid,
                        song.uid,
                        discNo,
                        context,
                    )
                }
                if (trackNo != null || discNo != null) detailModelRef.refreshCurrentAlbum()
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .setNeutralButton(R.string.lbl_adjust_reset) { _, _ ->
                WebDavDiscOverrideManager.setTrackOverride(song.album.uid, song.uid, 0, context)
                WebDavDiscOverrideManager.setDiscOverride(song.album.uid, song.uid, 0, context)
                detailModelRef.refreshCurrentAlbum()
            }
            .show()
    }
}

/**
 * [MenuDialogFragment] implementation for a [AlbumMenuDialogFragment].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AlbumMenuDialogFragment : MenuDialogFragment<Menu.ForAlbum>() {
    override val menuModel: MenuViewModel by viewModels()
    override val listModel: ListViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val args: AlbumMenuDialogFragmentArgs by navArgs()

    @Inject lateinit var webDavDownload: WebDavDownload
    @Inject lateinit var privacyStore: org.oxycblt.auxio.privacy.PrivacyStore

    override val parcel
        get() = args.parcel

    // Nothing to disable in album menus.
    override fun getDisabledItemIds(menu: Menu.ForAlbum) = setOf<Int>()

    // An album entirely on this device has no bytes left to fetch.
    override fun getInvisibleItemIds(menu: Menu.ForAlbum) =
        if (webDavDownload.isRemote(menu.album)) setOf<Int>() else setOf(R.id.action_download)

    override fun updateMenu(binding: DialogMenuBinding, menu: Menu.ForAlbum) {
        val context = requireContext()
        binding.menuCover.bind(menu.album)
        binding.menuType.text = menu.album.releaseType.resolve(context)
        binding.menuName.text = menu.album.name.resolve(context)
        binding.menuInfo.text = menu.album.artists.resolveNames(context)
    }

    override fun onClick(item: MenuItem, menu: Menu.ForAlbum) {
        when (item.itemId) {
            R.id.action_play -> playbackModel.play(menu.album)
            R.id.action_shuffle -> playbackModel.shuffle(menu.album)
            R.id.action_detail -> detailModel.showAlbum(menu.album)
            R.id.action_album_properties ->
                findNavController()
                    .navigateSafe(
                        org.oxycblt.auxio.InnerGraphDirections.showAlbumProperties(menu.album.uid)
                    )
            R.id.action_play_next -> {
                playbackModel.playNext(menu.album)
                requireContext().showToast(R.string.lng_play_next)
            }
            R.id.action_queue_add -> {
                playbackModel.addToQueue(menu.album)
                requireContext().showToast(R.string.lng_queue_added)
            }
            R.id.action_artist_details -> detailModel.showArtist(menu.album)
            R.id.action_playlist_add -> musicModel.addToPlaylist(menu.album)
            R.id.action_work_collection -> {
                dismiss()
                if (
                    parentFragmentManager.findFragmentByTag(
                        org.oxycblt.auxio.collection.WorkCollectionPickerDialogFragment.TAG
                    ) == null
                ) {
                    org.oxycblt.auxio.collection.WorkCollectionPickerDialogFragment
                        .newInstance(menu.album.uid)
                        .show(
                            parentFragmentManager,
                            org.oxycblt.auxio.collection.WorkCollectionPickerDialogFragment.TAG,
                        )
                }
            }
            R.id.action_download -> downloadAlbum(menu.album)
            R.id.action_hide_album -> {
                privacyStore.hideAlbum(menu.album)
                requireContext().showToast(R.string.msg_work_hidden)
            }
            R.id.action_edit_work_meta -> {
                val orig = menu.album.name.resolve(requireContext())
                dismiss()
                if (
                    parentFragmentManager.findFragmentByTag(
                        org.oxycblt.auxio.detail.EditMetadataDialogFragment.TAG
                    ) == null
                ) {
                    org.oxycblt.auxio.detail.EditMetadataDialogFragment
                        .forAlbum(menu.album.uid.toString(), orig)
                        .show(
                            parentFragmentManager,
                            org.oxycblt.auxio.detail.EditMetadataDialogFragment.TAG,
                        )
                }
            }
            R.id.action_share -> requireContext().share(menu.album)
            else -> error("Unexpected menu item selected $item")
        }
    }

    /**
     * Hand the album to the download engine. Opening the span ledger is disk I/O, so the result is
     * what backs the toast — reporting success before the index was read would be a guess.
     */
    private fun downloadAlbum(album: Album) {
        val context = requireContext()
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val queued = runCatching { webDavDownload.start(album) }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                context.showToast(
                    if (queued) R.string.lng_download_queued else R.string.msg_download_failed
                )
            }
        }
    }
}

/**
 * [MenuDialogFragment] implementation for a [Artist].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class ArtistMenuDialogFragment : MenuDialogFragment<Menu.ForArtist>() {
    override val menuModel: MenuViewModel by viewModels()
    override val listModel: ListViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val args: ArtistMenuDialogFragmentArgs by navArgs()

    override val parcel
        get() = args.parcel

    override fun getDisabledItemIds(menu: Menu.ForArtist) =
        if (menu.artist.songs.isEmpty()) {
            // Disable any operations that require some kind of songs to work with, as there won't
            // be any in an empty artist.
            setOf(
                R.id.action_play,
                R.id.action_shuffle,
                R.id.action_play_next,
                R.id.action_queue_add,
                R.id.action_playlist_add,
                R.id.action_share,
            )
        } else {
            setOf()
        }

    override fun updateMenu(binding: DialogMenuBinding, menu: Menu.ForArtist) {
        val context = requireContext()
        binding.menuCover.bind(menu.artist)
        binding.menuType.text = getString(R.string.lbl_artist)
        binding.menuName.text = menu.artist.name.resolve(context)
        binding.menuInfo.text =
            getString(
                R.string.fmt_two,
                if (menu.artist.explicitAlbums.isNotEmpty()) {
                    context.getPlural(R.plurals.fmt_album_count, menu.artist.explicitAlbums.size)
                } else {
                    context.getString(R.string.def_album_count)
                },
                if (menu.artist.songs.isNotEmpty()) {
                    context.getPlural(R.plurals.fmt_song_count, menu.artist.songs.size)
                } else {
                    getString(R.string.def_song_count)
                },
            )
    }

    override fun onClick(item: MenuItem, menu: Menu.ForArtist) {
        when (item.itemId) {
            R.id.action_play -> playbackModel.play(menu.artist)
            R.id.action_shuffle -> playbackModel.shuffle(menu.artist)
            R.id.action_detail -> detailModel.showArtist(menu.artist)
            R.id.action_play_next -> {
                playbackModel.playNext(menu.artist)
                requireContext().showToast(R.string.lng_play_next)
            }
            R.id.action_queue_add -> {
                playbackModel.addToQueue(menu.artist)
                requireContext().showToast(R.string.lng_queue_added)
            }
            R.id.action_playlist_add -> musicModel.addToPlaylist(menu.artist)
            R.id.action_share -> requireContext().share(menu.artist)
            else -> error("Unexpected menu item $item")
        }
    }
}

/**
 * [MenuDialogFragment] implementation for a [Genre].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class GenreMenuDialogFragment : MenuDialogFragment<Menu.ForGenre>() {
    override val menuModel: MenuViewModel by viewModels()
    override val listModel: ListViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val args: GenreMenuDialogFragmentArgs by navArgs()

    override val parcel
        get() = args.parcel

    override fun getDisabledItemIds(menu: Menu.ForGenre) = setOf<Int>()

    override fun updateMenu(binding: DialogMenuBinding, menu: Menu.ForGenre) {
        val context = requireContext()
        binding.menuCover.bind(menu.genre)
        binding.menuType.text = getString(R.string.lbl_genre)
        binding.menuName.text = menu.genre.name.resolve(context)
        binding.menuInfo.text =
            getString(
                R.string.fmt_two,
                context.getPlural(R.plurals.fmt_artist_count, menu.genre.artists.size),
                context.getPlural(R.plurals.fmt_song_count, menu.genre.songs.size),
            )
    }

    override fun onClick(item: MenuItem, menu: Menu.ForGenre) {
        when (item.itemId) {
            R.id.action_play -> playbackModel.play(menu.genre)
            R.id.action_shuffle -> playbackModel.shuffle(menu.genre)
            R.id.action_detail -> detailModel.showGenre(menu.genre)
            R.id.action_play_next -> {
                playbackModel.playNext(menu.genre)
                requireContext().showToast(R.string.lng_play_next)
            }
            R.id.action_queue_add -> {
                playbackModel.addToQueue(menu.genre)
                requireContext().showToast(R.string.lng_queue_added)
            }
            R.id.action_playlist_add -> musicModel.addToPlaylist(menu.genre)
            R.id.action_share -> requireContext().share(menu.genre)
            else -> error("Unexpected menu item $item")
        }
    }
}

/**
 * [MenuDialogFragment] implementation for a [Playlist].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class PlaylistMenuDialogFragment : MenuDialogFragment<Menu.ForPlaylist>() {
    override val menuModel: MenuViewModel by viewModels()
    override val listModel: ListViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val args: PlaylistMenuDialogFragmentArgs by navArgs()

    override val parcel
        get() = args.parcel

    override fun getDisabledItemIds(menu: Menu.ForPlaylist) =
        if (menu.playlist.songs.isEmpty()) {
            // Disable any operations that require some kind of songs to work with, as there won't
            // be any in an empty playlist.
            setOf(
                R.id.action_play,
                R.id.action_shuffle,
                R.id.action_play_next,
                R.id.action_queue_add,
                R.id.action_playlist_add,
                R.id.action_export,
                R.id.action_share,
            )
        } else {
            setOf()
        }

    override fun updateMenu(binding: DialogMenuBinding, menu: Menu.ForPlaylist) {
        val context = requireContext()
        binding.menuCover.bind(menu.playlist)
        binding.menuType.text = getString(R.string.lbl_playlist)
        binding.menuName.text = menu.playlist.name.resolve(context)
        binding.menuInfo.text =
            if (menu.playlist.songs.isNotEmpty()) {
                context.getPlural(R.plurals.fmt_song_count, menu.playlist.songs.size)
            } else {
                getString(R.string.def_song_count)
            }
    }

    override fun onClick(item: MenuItem, menu: Menu.ForPlaylist) {
        when (item.itemId) {
            R.id.action_play -> playbackModel.play(menu.playlist)
            R.id.action_shuffle -> playbackModel.shuffle(menu.playlist)
            R.id.action_detail -> detailModel.showPlaylist(menu.playlist)
            R.id.action_play_next -> {
                playbackModel.playNext(menu.playlist)
                requireContext().showToast(R.string.lng_play_next)
            }
            R.id.action_queue_add -> {
                playbackModel.addToQueue(menu.playlist)
                requireContext().showToast(R.string.lng_queue_added)
            }
            R.id.action_rename -> musicModel.renamePlaylist(menu.playlist)
            R.id.action_import -> musicModel.importPlaylist(target = menu.playlist)
            R.id.action_export -> musicModel.exportPlaylist(menu.playlist)
            R.id.action_delete -> musicModel.deletePlaylist(menu.playlist)
            R.id.action_share -> requireContext().share(menu.playlist)
            else -> error("Unexpected menu item $item")
        }
    }
}

/**
 * [MenuDialogFragment] implementation for a [Song] selection.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class SelectionMenuDialogFragment : MenuDialogFragment<Menu.ForSelection>() {
    override val menuModel: MenuViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val args: SelectionMenuDialogFragmentArgs by navArgs()

    override val parcel
        get() = args.parcel

    // Nothing to disable in song menus.
    override fun getDisabledItemIds(menu: Menu.ForSelection) = setOf<Int>()

    override fun updateMenu(binding: DialogMenuBinding, menu: Menu.ForSelection) {
        binding.menuCover.bind(
            menu.songs,
            getString(R.string.desc_selection_image),
            R.drawable.ic_song_24,
        )
        binding.menuType.text = getString(R.string.lbl_selection)
        binding.menuName.text =
            requireContext().getPlural(R.plurals.fmt_song_count, menu.songs.size)
        binding.menuInfo.text = menu.songs.sumOf { it.durationMs }.formatDurationMs(true)
    }

    override fun onClick(item: MenuItem, menu: Menu.ForSelection) {
        listModel.dropSelection()
        when (item.itemId) {
            R.id.action_play -> playbackModel.play(menu.songs)
            R.id.action_shuffle -> playbackModel.shuffle(menu.songs)
            R.id.action_play_next -> {
                playbackModel.playNext(menu.songs)
                requireContext().showToast(R.string.lng_play_next)
            }
            R.id.action_queue_add -> {
                playbackModel.addToQueue(menu.songs)
                requireContext().showToast(R.string.lng_queue_added)
            }
            R.id.action_playlist_add -> musicModel.addToPlaylist(menu.songs)
            R.id.action_share -> requireContext().share(menu.songs)
            else -> error("Unexpected menu item selected $item")
        }
    }
}
