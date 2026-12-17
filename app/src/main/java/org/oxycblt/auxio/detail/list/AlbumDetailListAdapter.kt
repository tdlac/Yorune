/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AlbumDetailListAdapter.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail.list

import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.divider.MaterialDivider
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemAlbumFolderBinding
import org.oxycblt.auxio.databinding.ItemAlbumFolderHeaderBinding
import org.oxycblt.auxio.databinding.ItemAlbumSongBinding
import org.oxycblt.auxio.databinding.ItemDiscHeaderBinding
import org.oxycblt.auxio.detail.list.AlbumSongViewHolder.Companion.from
import org.oxycblt.auxio.detail.list.DiscDividerViewHolder.Companion.from
import org.oxycblt.auxio.detail.list.DiscHeaderViewHolder.Companion.from
import org.oxycblt.auxio.list.Divider
import org.oxycblt.auxio.list.Header
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.adapter.SimpleDiffCallback
import org.oxycblt.auxio.list.sort.NaturalSongComparator
import org.oxycblt.auxio.music.areNamesTheSame
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.inflater
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Disc

/**
 * An [DetailListAdapter] implementing the header and sub-items for the [Album] detail view.
 *
 * @param listener A [DetailListAdapter.Listener] to bind interactions to.
 * @author Alexander Capehart (OxygenCobalt)
 */
class AlbumDetailListAdapter(
    private val listener: Listener<Song>,
    private val folderListener: FolderListener? = null,
) : DetailListAdapter(listener, DIFF_CALLBACK) {

    interface FolderListener {
        fun onFolderClick(folder: AlbumFolderEntry)
        fun onFolderNavigateUp()
        fun onToggleFolderMode()
        fun onUnlockEncryptedZip()
    }

    override fun getItemViewType(position: Int) =
        when (getItem(position)) {
            // Support sub-headers for each disc, folder browsing, and special album songs.
            is AlbumFolderPathHeader -> AlbumFolderHeaderViewHolder.VIEW_TYPE
            is AlbumFolderEntry -> AlbumFolderViewHolder.VIEW_TYPE
            is DiscHeader -> DiscHeaderViewHolder.VIEW_TYPE
            is DiscDivider -> DiscDividerViewHolder.VIEW_TYPE
            is Song -> AlbumSongViewHolder.VIEW_TYPE
            else -> super.getItemViewType(position)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        when (viewType) {
            AlbumFolderHeaderViewHolder.VIEW_TYPE -> AlbumFolderHeaderViewHolder.from(parent)
            AlbumFolderViewHolder.VIEW_TYPE -> AlbumFolderViewHolder.from(parent)
            DiscHeaderViewHolder.VIEW_TYPE -> DiscHeaderViewHolder.from(parent)
            DiscDividerViewHolder.VIEW_TYPE -> DiscDividerViewHolder.from(parent)
            AlbumSongViewHolder.VIEW_TYPE -> AlbumSongViewHolder.from(parent)
            else -> super.onCreateViewHolder(parent, viewType)
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)
        when (val item = getItem(position)) {
            is AlbumFolderPathHeader -> {
                (holder as AlbumFolderHeaderViewHolder).bind(item, folderListener)
            }
            is AlbumFolderEntry -> {
                (holder as AlbumFolderViewHolder).bind(item, folderListener)
            }
            is DiscHeader -> {
                (holder as DiscHeaderViewHolder).bind(item)
            }
            is Song -> {
                val displayTrack = getDisplayTrackNumber(position, item)
                (holder as AlbumSongViewHolder).bind(item, listener, displayTrack)
            }
        }
    }

    private fun getDisplayTrackNumber(position: Int, song: Song): Int {
        val naturalIndex = NaturalSongComparator.extractNaturalTrackIndex(song)
        if (naturalIndex in 1..9998) {
            return naturalIndex
        }

        var start = position
        while (start > 0 && getItem(start - 1) !is DiscHeader) {
            start--
        }
        var relativeIndex = 1
        for (i in start until position) {
            if (getItem(i) is Song) {
                relativeIndex++
            }
        }
        return song.track?.takeIf { it > 0 } ?: relativeIndex
    }

    private companion object {
        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Item>() {
                override fun areContentsTheSame(oldItem: Item, newItem: Item) =
                    when {
                        oldItem is AlbumFolderPathHeader && newItem is AlbumFolderPathHeader ->
                            oldItem == newItem
                        oldItem is AlbumFolderEntry && newItem is AlbumFolderEntry ->
                            oldItem == newItem
                        oldItem is DiscHeader && newItem is DiscHeader ->
                            DiscHeaderViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                        oldItem is DiscDivider && newItem is DiscDivider ->
                            DiscDividerViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                        oldItem is Song && newItem is Song ->
                            AlbumSongViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)

                        // Fall back to DetailAdapter's differ to handle other headers.
                        else -> DetailListAdapter.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                    }
            }
    }
}

/**
 * A wrapper around [Disc] signifying that a header should be shown for a disc group.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
data class DiscHeader(
    val inner: Disc?,
    val songCount: Int = 0,
    val totalDurationMs: Long = 0L,
    val discNumber: Int = inner?.number ?: 1,
) : Header

data class DiscDivider(override val anchor: DiscHeader?) : Divider<DiscHeader>

/**
 * A [RecyclerView.ViewHolder] that displays a [DiscHeader] to delimit different disc groups. Use
 * [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class DiscHeaderViewHolder(private val binding: ItemDiscHeaderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param discHeader The new [DiscHeader] to bind.
     */
    fun bind(discHeader: DiscHeader) {
        val disc = discHeader.inner ?: Disc(discHeader.discNumber, null)
        binding.discBadgeNumber.text = discHeader.discNumber.toString()
        binding.discNumber.text = disc.resolve(binding.context)
        binding.discName.apply {
            text = disc.name
            isVisible = !disc.name.isNullOrBlank()
        }
        val countStr = binding.context.getPlural(R.plurals.fmt_song_count, discHeader.songCount)
        val durStr = formatDiscDuration(discHeader.totalDurationMs)
        binding.discStats.text = "$countStr · $durStr"
    }

    private fun formatDiscDuration(durationMs: Long): String {
        val totalSecs = durationMs / 1000
        val hours = totalSecs / 3600
        val minutes = (totalSecs % 3600) / 60
        return if (hours > 0) {
            "${hours}h ${minutes}min"
        } else {
            "${minutes.coerceAtLeast(1)}min"
        }
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_DISC_HEADER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            DiscHeaderViewHolder(
                // TODO: Get all viewholders to inflate anchored to parent
                ItemDiscHeaderBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<DiscHeader>() {
                override fun areContentsTheSame(oldItem: DiscHeader, newItem: DiscHeader) =
                    oldItem.discNumber == newItem.discNumber &&
                        oldItem.songCount == newItem.songCount &&
                        oldItem.totalDurationMs == newItem.totalDurationMs &&
                        oldItem.inner?.name == newItem.inner?.name
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [DiscHeader]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class DiscDividerViewHolder private constructor(spacer: android.view.View) :
    RecyclerView.ViewHolder(spacer) {

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_DISC_DIVIDER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup): DiscDividerViewHolder {
            val heightPx = (4 * parent.resources.displayMetrics.density).toInt()
            val spacer =
                android.view.View(parent.context).apply {
                    layoutParams =
                        RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, heightPx)
                }
            return DiscDividerViewHolder(spacer)
        }

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<DiscDivider>() {
                override fun areContentsTheSame(oldItem: DiscDivider, newItem: DiscDivider) =
                    oldItem.anchor == newItem.anchor
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Song] in the context of an [Album]. Use [from] to
 * create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class AlbumSongViewHolder private constructor(private val binding: ItemAlbumSongBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener A [SelectableListListener] to bind interactions to.
     * @param displayTrackNumber The track number to display (1-based natural or relative index).
     */
    fun bind(song: Song, listener: SelectableListListener<Song>, displayTrackNumber: Int) {
        listener.bind(song, this, menuButton = binding.songMenu)

        val naturalIndex = NaturalSongComparator.extractNaturalTrackIndex(song)
        val displayNo =
            if (naturalIndex in 1..9998) {
                naturalIndex.toString()
            } else {
                (song.track?.takeIf { it > 0 } ?: displayTrackNumber).toString()
            }

        binding.songTrackCover.contentDescription =
            binding.context.getString(
                R.string.desc_track_number,
                displayNo.toIntOrNull() ?: displayTrackNumber,
            )
        binding.songTrackText.apply {
            isVisible = true
            text = displayNo
        }
        binding.songTrackPlaceholder.isInvisible = true

        binding.songName.text = song.name.resolve(binding.context)
        val duration = song.durationMs.formatDurationMs(false)
        // 专辑页的曲目行按 CV 展示：官方 voice_by 优先，标签派生的 song.artists 兜底。
        val cvText = DoujinAggregator.cvsOf(song.album).joinToString(" / ")
        val artistsText =
            cvText.takeIf { it.isNotBlank() }
                ?: if (song.artists.isNotEmpty()) {
                    song.artists.joinToString(" / ") { it.name.resolve(binding.context) }
                } else {
                    null
                }
        binding.songDuration.text =
            if (!artistsText.isNullOrBlank()) {
                "$artistsText · $duration"
            } else {
                duration
            }
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.songTrackCover.setPlaying(isPlaying)
        binding.songName.setTextColor(
            if (isActive) {
                binding.context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
            } else {
                androidx.core.content.ContextCompat.getColorStateList(
                    binding.context,
                    R.color.sel_selectable_text_primary,
                )
            }
        )
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ALBUM_SONG

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            AlbumSongViewHolder(
                ItemAlbumSongBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Song>() {
                override fun areContentsTheSame(oldItem: Song, newItem: Song) =
                    oldItem.name == newItem.name &&
                        oldItem.durationMs == newItem.durationMs &&
                        oldItem.artists.areNamesTheSame(newItem.artists) &&
                        oldItem.album.artists.areNamesTheSame(newItem.album.artists)
            }
    }
}

/** 专辑详情页曲目区域顶部的文件夹路径导航与加密解锁横幅。 */
data class AlbumFolderPathHeader(
    val segments: List<String>,
    val isZip: Boolean,
    val isFolderMode: Boolean,
    val isEncryptedLocked: Boolean,
) : Header

/** 专辑详情页曲目区域中的单个子文件夹行（如 MP3 / WAV / 有水声 / 无水声）。 */
data class AlbumFolderEntry(
    val name: String,
    val fullPath: List<String>,
    val songCount: Int,
    val subFolderCount: Int,
    val customSubtitle: String? = null,
    val nestedZipUrl: String? = null,
) : Item()

private class AlbumFolderHeaderViewHolder(private val binding: ItemAlbumFolderHeaderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    fun bind(
        header: AlbumFolderPathHeader,
        listener: AlbumDetailListAdapter.FolderListener?,
    ) {
        val ctx = binding.context
        val inSubdir = header.isFolderMode && header.segments.isNotEmpty()
        binding.folderUpButton.isVisible = inSubdir
        binding.folderUpButton.setOnClickListener { listener?.onFolderNavigateUp() }

        binding.folderPathTitle.text =
            when {
                !header.isFolderMode -> ctx.getString(R.string.action_show_all_tracks)
                header.segments.isEmpty() ->
                    ctx.getString(
                        if (header.isZip) R.string.lbl_zip_folder_root
                        else R.string.lbl_album_folder_root
                    )
                else -> header.segments.joinToString(" / ")
            }

        binding.folderModeToggle.setText(
            if (header.isFolderMode) R.string.action_show_all_tracks
            else R.string.action_show_folder_view
        )
        binding.folderModeToggle.setOnClickListener { listener?.onToggleFolderMode() }

        binding.folderPasswordButton.isVisible = header.isZip
        binding.folderPasswordButton.setOnClickListener { listener?.onUnlockEncryptedZip() }

        binding.folderLockCard.isVisible = header.isEncryptedLocked
        binding.folderLockCard.setOnClickListener { listener?.onUnlockEncryptedZip() }
    }

    companion object {
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ALBUM_FOLDER_HEADER

        fun from(parent: ViewGroup) =
            AlbumFolderHeaderViewHolder(
                ItemAlbumFolderHeaderBinding.inflate(parent.context.inflater, parent, false)
            )
    }
}

private class AlbumFolderViewHolder(private val binding: ItemAlbumFolderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    fun bind(
        folder: AlbumFolderEntry,
        listener: AlbumDetailListAdapter.FolderListener?,
    ) {
        val ctx = binding.context
        binding.folderName.text = folder.name
        binding.folderMeta.text =
            folder.customSubtitle
                ?: if (folder.subFolderCount > 0) {
                    ctx.getString(
                        R.string.fmt_album_folder_sub_and_songs,
                        folder.subFolderCount,
                        folder.songCount,
                    )
                } else {
                    ctx.getString(R.string.fmt_album_folder_songs_only, folder.songCount)
                }
        binding.root.setOnClickListener { listener?.onFolderClick(folder) }
    }

    companion object {
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ALBUM_FOLDER

        fun from(parent: ViewGroup) =
            AlbumFolderViewHolder(
                ItemAlbumFolderBinding.inflate(parent.context.inflater, parent, false)
            )
    }
}
