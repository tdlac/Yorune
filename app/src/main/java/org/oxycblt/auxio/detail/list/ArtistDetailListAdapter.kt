/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * ArtistDetailListAdapter.kt is part of Auxio.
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
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.databinding.ItemArtistGridBinding
import org.oxycblt.auxio.databinding.ItemDetailAlbumCardBinding
import org.oxycblt.auxio.databinding.ItemSongBinding
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.adapter.SimpleDiffCallback
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.formatArtistCounts
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.inflater
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song

/**
 * A [DetailListAdapter] implementing the header and sub-items for the [Artist] detail view.
 *
 * @param listener A [DetailListAdapter.Listener] to bind interactions to.
 * @param showCvLine Whether album cards add a line of CV names.
 * @param sortMode The [Sort.Mode] the song section is ordered by; its value is appended to each
 *   song's subtitle. Album cards keep their own lines: they are narrow, single-line, and the circle
 *   name they show is what the page is browsed by.
 * @author Alexander Capehart (OxygenCobalt)
 */
class ArtistDetailListAdapter(
    private val listener: Listener<Music>,
    private val showCvLine: Boolean = false,
    private val sortMode: () -> Sort.Mode = { Sort.Mode.ByName },
) : DetailListAdapter(listener, DIFF_CALLBACK) {
    override fun getItemViewType(position: Int) =
        when (getItem(position)) {
            is Album -> ArtistAlbumViewHolder.VIEW_TYPE
            is Song -> ArtistSongViewHolder.VIEW_TYPE
            else -> super.getItemViewType(position)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        when (viewType) {
            ArtistAlbumViewHolder.VIEW_TYPE -> ArtistAlbumViewHolder.from(parent)
            ArtistSongViewHolder.VIEW_TYPE -> ArtistSongViewHolder.from(parent)
            else -> super.onCreateViewHolder(parent, viewType)
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)
        // Re-binding an item with new data and not just a changed selection/playing state.
        when (val item = getItem(position)) {
            is Album -> (holder as ArtistAlbumViewHolder).bind(item, listener, showCvLine)
            is Song -> (holder as ArtistSongViewHolder).bind(item, listener, sortMode())
        }
    }

    private companion object {
        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Item>() {
                override fun areContentsTheSame(oldItem: Item, newItem: Item) =
                    when {
                        oldItem is Album && newItem is Album ->
                            ArtistAlbumViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                        oldItem is Song && newItem is Song ->
                            ArtistSongViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                        else -> DetailListAdapter.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                    }
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays an [Album] as a compact card, the way the detail page
 * grids lay them out. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
internal class ArtistAlbumViewHolder
private constructor(private val binding: ItemDetailAlbumCardBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param album The new [Album] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     * @param showCvLine Whether to add a second line with the album's CVs. An artist page is
     *   already about a CV, so it would repeat the page title on every card.
     */
    fun bind(album: Album, listener: SelectableListListener<Album>, showCvLine: Boolean) {
        listener.bind(album, this, binding.root)
        // A grid card has no overflow button, so a long press starts a selection like other grids.
        binding.root.setOnLongClickListener {
            listener.onSelect(album)
            true
        }
        val context = binding.context
        binding.albumCover.bind(album)
        binding.albumTitle.text = album.name.resolve(context)

        // The circle is the information a row layout couldn't show; the date it replaced is less
        // useful when browsing one artist's discography.
        val circleName =
            (album as? WebDavAlbum)?.albumArtist?.name?.resolve(context)
                ?: album.artists.resolveNames(context)
        binding.albumArtist.text = circleName
        binding.albumArtist.isVisible = circleName.isNotBlank()

        val cvNames =
            if (showCvLine) {
                album.songs
                    .flatMap { it.artists }
                    .distinctBy { it.name }
                    .map { it.name.resolve(context) }
                    .filter { it.isNotBlank() && it != circleName }
                    .joinToString(" / ")
            } else ""
        binding.albumSubArtist.text = cvNames
        binding.albumSubArtist.isVisible = cvNames.isNotBlank()
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.albumCover.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ARTIST_ALBUM

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            ArtistAlbumViewHolder(
                ItemDetailAlbumCardBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Album>() {
                override fun areContentsTheSame(oldItem: Album, newItem: Album) =
                    oldItem.name == newItem.name && oldItem.artists == newItem.artists
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Song] in the context of an [Artist]. Use [from] to
 * create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class ArtistSongViewHolder private constructor(private val binding: ItemSongBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     * @param sortMode The [Sort.Mode] the section is ordered by.
     */
    fun bind(song: Song, listener: SelectableListListener<Song>, sortMode: Sort.Mode?) {
        listener.bind(song, this, menuButton = binding.songMenu)
        binding.songAlbumCover.bind(song)
        binding.songName.text = song.name.resolve(binding.context)
        binding.songInfo.text =
            SortBasis.songLine(
                binding.context,
                song,
                sortMode,
                song.album.name.resolve(binding.context),
            )
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.songAlbumCover.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ARTIST_SONG

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            ArtistSongViewHolder(ItemSongBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Song>() {
                override fun areContentsTheSame(oldItem: Song, newItem: Song) =
                    oldItem.name == newItem.name && oldItem.album.name == newItem.album.name
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays an [Artist] as a square cover card, the way the artist
 * library does. Use [from] to create an instance.
 *
 * @param sortMode The [Sort.Mode] the section is ordered by; its value is appended to the card's
 *   subtitle so the ordering is visible on every row.
 */
internal class ArtistCardViewHolder
private constructor(private val binding: ItemArtistGridBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param artist The new [Artist] to bind.
     * @param listener A [SelectableListListener] to bind interactions to.
     * @param sortMode The [Sort.Mode] the section is ordered by.
     */
    fun bind(
        artist: Artist,
        listener: SelectableListListener<Artist>,
        sortMode: Sort.Mode? = null,
    ) {
        listener.bind(artist, this, binding.root)
        // A grid card has no overflow button, so a long press starts a selection like other grids.
        binding.root.setOnLongClickListener {
            listener.onSelect(artist)
            true
        }
        binding.artistImage.bind(artist, group = true)
        binding.artistName.text = artist.name.resolve(binding.context)
        binding.artistDuration.text =
            SortBasis.artistLine(
                binding.context,
                artist,
                sortMode,
                formatArtistCounts(binding.context, artist),
            )
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.artistImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ARTIST_CARD

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            ArtistCardViewHolder(
                ItemArtistGridBinding.inflate(parent.context.inflater, parent, false)
            )
    }
}
