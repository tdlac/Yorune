/*
 * Copyright (c) 2022 Auxio Project
 * Modified by tdlac, 2026
 * ViewHolders.kt is part of Auxio.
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

package org.oxycblt.auxio.list.recycler

import android.annotation.SuppressLint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.divider.MaterialDivider
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemGenreGridBinding
import org.oxycblt.auxio.databinding.ItemHeaderBinding
import org.oxycblt.auxio.databinding.ItemParentBinding
import org.oxycblt.auxio.databinding.ItemSongBinding
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.AlbumViewDensity
import org.oxycblt.auxio.list.BasicHeader
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.PlainDivider
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.SongMetaSnapshot
import org.oxycblt.auxio.list.SongViewConfig
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.util.effectiveCardDensitySpan
import org.oxycblt.auxio.list.adapter.SimpleDiffCallback
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.areNamesTheSame
import org.oxycblt.auxio.music.formatArtistCounts
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.ui.attachPressScale
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.inflater
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

/**
 * A [RecyclerView.ViewHolder] that displays a [Song]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class SongViewHolder private constructor(private val binding: ItemSongBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private val defaultPadding = binding.root.paddingTop
    private val defaultNameTextSize = binding.songName.textSize
    private val defaultInfoTextSize = binding.songInfo.textSize
    private val defaultInfoMaxLines = binding.songInfo.maxLines
    private val defaultInfoEllipsize = binding.songInfo.ellipsize

    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(
        song: Song,
        listener: SelectableListListener<Song>,
        sortMode: Sort.Mode? = null,
        viewConfig: SongViewConfig? = null,
        snapshot: SongMetaSnapshot? = null,
    ) {
        listener.bind(song, this, menuButton = binding.songMenu)
        binding.songAlbumCover.bind(song)
        binding.songName.text = song.name.resolve(binding.context)

        if (viewConfig != null && snapshot != null) {
            val display =
                LibraryCardFormatters.song(
                    binding.context,
                    song,
                    viewConfig,
                    snapshot,
                    sortMode ?: Sort.Mode.ByName,
                )
            val compact = viewConfig.density == AlbumViewDensity.COMPACT
            val verticalPadding =
                binding.context.resources.getDimensionPixelSize(
                    if (compact) R.dimen.spacing_tiny else R.dimen.spacing_mid_medium
                )
            binding.root.setPadding(
                binding.root.paddingLeft,
                verticalPadding,
                binding.root.paddingRight,
                verticalPadding,
            )
            binding.songName.setTextSize(
                if (compact) TypedValue.COMPLEX_UNIT_SP else TypedValue.COMPLEX_UNIT_PX,
                if (compact) 12f else defaultNameTextSize,
            )
            binding.songInfo.setTextSize(
                if (compact) TypedValue.COMPLEX_UNIT_SP else TypedValue.COMPLEX_UNIT_PX,
                if (compact) 10.5f else defaultInfoTextSize,
            )
            binding.songInfo.text = display.subtitle
            binding.songInfo.maxLines = 1
            binding.songInfo.ellipsize = TextUtils.TruncateAt.END
            binding.songInfo.isVisible = display.subtitle != null
            return
        }

        binding.root.setPadding(
            binding.root.paddingLeft,
            defaultPadding,
            binding.root.paddingRight,
            defaultPadding,
        )
        binding.songName.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultNameTextSize)
        binding.songInfo.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultInfoTextSize)
        binding.songInfo.maxLines = defaultInfoMaxLines
        binding.songInfo.ellipsize = defaultInfoEllipsize
        binding.songInfo.text =
            SortBasis.songLine(
                binding.context,
                song,
                sortMode,
                DoujinAggregator.dlsiteSubtitle(
                    binding.context,
                    song,
                    song.artists.resolveNames(binding.context),
                ),
            )
        binding.songInfo.isVisible = binding.songInfo.text.isNotBlank()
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
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_SONG

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            SongViewHolder(ItemSongBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Song>() {
                override fun areContentsTheSame(oldItem: Song, newItem: Song) =
                    oldItem.name == newItem.name && oldItem.artists.areNamesTheSame(newItem.artists)
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Album]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class AlbumViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private val defaultNameTextSize = binding.parentName.textSize
    private val defaultInfoTextSize = binding.parentInfo.textSize

    /**
     * Bind new data to this instance.
     *
     * @param album The new [Album] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(
        album: Album,
        listener: SelectableListListener<Album>,
        sortMode: Sort.Mode? = null,
        viewConfig: AlbumViewConfig? = null,
        snapshot: AlbumCardSnapshot? = null,
    ) {
        listener.bind(album, this, menuButton = binding.parentMenu)
        binding.parentImage.bind(album)
        binding.parentName.text = DoujinAggregator.displayName(album, binding.context)

        if (viewConfig != null && snapshot != null) {
            val display =
                AlbumCardFormatter.format(
                    binding.context,
                    album,
                    viewConfig,
                    snapshot,
                    sortMode ?: Sort.Mode.ByName,
                )
            val compact = viewConfig.density == AlbumViewDensity.COMPACT
            val verticalPadding =
                binding.context.resources.getDimensionPixelSize(
                    if (compact) R.dimen.spacing_tiny else R.dimen.spacing_mid_medium
                )
            binding.root.setPadding(
                binding.root.paddingLeft,
                verticalPadding,
                binding.root.paddingRight,
                verticalPadding,
            )
            binding.parentName.setTextSize(
                if (compact) TypedValue.COMPLEX_UNIT_SP else TypedValue.COMPLEX_UNIT_PX,
                if (compact) 12f else defaultNameTextSize,
            )
            binding.parentInfo.setTextSize(
                if (compact) TypedValue.COMPLEX_UNIT_SP else TypedValue.COMPLEX_UNIT_PX,
                if (compact) 10.5f else defaultInfoTextSize,
            )
            binding.parentInfo.text =
                (listOfNotNull(display.subtitle) + display.badges).joinToString(" · ")
            binding.parentInfo.maxLines =
                if (!compact && viewConfig.subtitleFields.size == 2) 2 else 1
            binding.parentInfo.ellipsize = TextUtils.TruncateAt.END
            binding.parentInfo.isVisible = binding.parentInfo.text.isNotBlank()
            return
        }

        val verticalPadding =
            binding.context.resources.getDimensionPixelSize(R.dimen.spacing_mid_medium)
        binding.root.setPadding(
            binding.root.paddingLeft,
            verticalPadding,
            binding.root.paddingRight,
            verticalPadding,
        )
        binding.parentName.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultNameTextSize)
        binding.parentInfo.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultInfoTextSize)
        binding.parentInfo.maxLines = 2
        binding.parentInfo.ellipsize = null
        // 专辑页按 CV 展示：官方 voice_by 优先，标签派生的 album.artists 兜底。
        val cvText = DoujinAggregator.cvsOf(album).joinToString(" / ")
        binding.parentInfo.text =
            SortBasis.albumLine(
                binding.context,
                album,
                sortMode,
                cvText.ifBlank { album.artists.resolveNames(binding.context) },
            )
        binding.parentInfo.isVisible = binding.parentInfo.text.isNotBlank()
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ALBUM

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: View) = AlbumViewHolder(ItemParentBinding.inflate(parent.context.inflater))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Album>() {
                override fun areContentsTheSame(oldItem: Album, newItem: Album): Boolean {
                    val oldSongs = oldItem.songs.toList()
                    val newSongs = newItem.songs.toList()
                    return oldItem.name == newItem.name &&
                        oldItem.artists.areNamesTheSame(newItem.artists) &&
                        oldItem.releaseType == newItem.releaseType &&
                        oldItem.durationMs == newItem.durationMs &&
                        oldItem.covers == newItem.covers &&
                        DoujinAggregator.metaOf(oldItem) == DoujinAggregator.metaOf(newItem) &&
                        oldSongs.size == newSongs.size &&
                        oldSongs.indices.all { index ->
                            val oldSong = oldSongs[index]
                            val newSong = newSongs[index]
                            oldSong.uid == newSong.uid &&
                                oldSong.artists.areNamesTheSame(newSong.artists) &&
                                oldSong.uri == newSong.uri &&
                                (oldSong as? WebDavSong)?.rjCode == (newSong as? WebDavSong)?.rjCode
                        }
                }
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Artist]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class ArtistViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private val defaultPadding = binding.root.paddingTop
    private val defaultNameTextSize = binding.parentName.textSize
    private val defaultInfoTextSize = binding.parentInfo.textSize

    /**
     * Bind new data to this instance.
     *
     * @param artist The new [Artist] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(
        artist: Artist,
        listener: SelectableListListener<Artist>,
        sortMode: Sort.Mode? = null,
        viewConfig: ParentViewConfig? = null,
        snapshot: ParentMetaSnapshot? = null,
    ) {
        listener.bind(artist, this, menuButton = binding.parentMenu)
        binding.parentImage.bind(artist)
        binding.parentName.text = artist.name.resolve(binding.context)

        if (viewConfig != null && snapshot != null) {
            ParentCard.bindList(
                binding,
                artist,
                MusicType.ARTISTS,
                viewConfig,
                snapshot,
                sortMode,
                defaultNameTextSize,
                defaultInfoTextSize,
            )
            return
        }

        binding.root.setPadding(
            binding.root.paddingLeft,
            defaultPadding,
            binding.root.paddingRight,
            defaultPadding,
        )
        binding.parentName.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultNameTextSize)
        binding.parentInfo.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultInfoTextSize)
        binding.parentInfo.maxLines = 2
        binding.parentInfo.ellipsize = null
        binding.parentInfo.text =
            SortBasis.artistLine(
                binding.context,
                artist,
                sortMode,
                formatArtistCounts(binding.context, artist),
            )
        binding.parentInfo.isVisible = binding.parentInfo.text.isNotBlank()
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ARTIST

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: View) =
            ArtistViewHolder(ItemParentBinding.inflate(parent.context.inflater))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Artist>() {
                override fun areContentsTheSame(oldItem: Artist, newItem: Artist) =
                    oldItem.name == newItem.name &&
                        oldItem.explicitAlbums.size == newItem.explicitAlbums.size &&
                        oldItem.songs.size == newItem.songs.size
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Genre]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class GenreViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private val defaultPadding = binding.root.paddingTop
    private val defaultNameTextSize = binding.parentName.textSize
    private val defaultInfoTextSize = binding.parentInfo.textSize

    /**
     * Bind new data to this instance.
     *
     * @param genre The new [Genre] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(
        genre: Genre,
        listener: SelectableListListener<Genre>,
        sortMode: Sort.Mode? = null,
        viewConfig: ParentViewConfig? = null,
        snapshot: ParentMetaSnapshot? = null,
    ) {
        listener.bind(genre, this, menuButton = binding.parentMenu)
        binding.parentImage.bind(genre)
        binding.parentName.text = genre.name.resolve(binding.context)

        if (viewConfig != null && snapshot != null) {
            ParentCard.bindList(
                binding,
                genre,
                MusicType.GENRES,
                viewConfig,
                snapshot,
                sortMode,
                defaultNameTextSize,
                defaultInfoTextSize,
            )
            return
        }

        binding.root.setPadding(
            binding.root.paddingLeft,
            defaultPadding,
            binding.root.paddingRight,
            defaultPadding,
        )
        binding.parentName.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultNameTextSize)
        binding.parentInfo.setTextSize(TypedValue.COMPLEX_UNIT_PX, defaultInfoTextSize)
        binding.parentInfo.maxLines = 2
        binding.parentInfo.ellipsize = null
        val counts =
            binding.context.getString(
                R.string.fmt_two,
                binding.context.getPlural(R.plurals.fmt_artist_count, genre.artists.size),
                binding.context.getPlural(R.plurals.fmt_song_count, genre.songs.size),
            )
        binding.parentInfo.text = SortBasis.genreLine(binding.context, genre, sortMode, counts)
        binding.parentInfo.isVisible = binding.parentInfo.text.isNotBlank()
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_GENRE

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: View) = GenreViewHolder(ItemParentBinding.inflate(parent.context.inflater))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Genre>() {
                override fun areContentsTheSame(oldItem: Genre, newItem: Genre) =
                    oldItem.name == newItem.name &&
                        oldItem.artists.size == newItem.artists.size &&
                        oldItem.songs.size == newItem.songs.size
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Genre] in a 1:1 square grid card. Use [from] to
 * create an instance.
 */
class GenreGridViewHolder private constructor(private val binding: ItemGenreGridBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    init {
        binding.root.attachPressScale(0.97f)
    }

    private val defaultPaddingStart = binding.root.paddingStart
    private val defaultPaddingTop = binding.root.paddingTop
    private val defaultPaddingEnd = binding.root.paddingEnd
    private val defaultPaddingBottom = binding.root.paddingBottom

    /**
     * Bind new data to this instance.
     *
     * @param genre The new [Genre] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     * @param spanCount The current grid span count for styling adjustments.
     */
    fun bind(
        genre: Genre,
        listener: SelectableListListener<Genre>,
        spanCount: Int = 2,
        sortMode: Sort.Mode? = null,
        viewConfig: ParentViewConfig? = null,
        snapshot: ParentMetaSnapshot? = null,
    ) {
        listener.bind(genre, this, binding.root)
        binding.root.setOnLongClickListener {
            listener.onSelect(genre)
            true
        }

        binding.genreCover.setOnArtworkBoundsChanged { bounds, viewW, viewH ->
            val bottomInset = -(viewH - bounds.bottom).coerceAtLeast(0f)
            binding.genreBadgePrimary.translationX = bounds.left
            binding.genreBadgePrimary.translationY = bottomInset
            binding.genreTrackCountBadge.translationX = -(viewW - bounds.right).coerceAtLeast(0f)
            binding.genreTrackCountBadge.translationY = bottomInset
        }
        binding.genreCover.bind(genre)
        binding.genreName.text = genre.name.resolve(binding.context)

        if (viewConfig != null && snapshot != null) {
            ParentCard.bindGrid(
                binding.root,
                binding.genreName,
                binding.genreInfo,
                binding.genreBadgePrimary,
                binding.genreTrackCountBadge,
                genre,
                MusicType.GENRES,
                viewConfig,
                snapshot,
                sortMode,
                spanCount,
            )
            return
        }

        binding.root.setPadding(
            defaultPaddingStart,
            defaultPaddingTop,
            defaultPaddingEnd,
            defaultPaddingBottom,
        )
        binding.genreBadgePrimary.isVisible = false
        val context = binding.context
        val densitySpan = context.effectiveCardDensitySpan(spanCount)

        // 曲目数角标绑定
        if (densitySpan < 5) {
            binding.genreTrackCountBadge.text =
                binding.context.getString(R.string.fmt_track_count_short, genre.songs.size)
            binding.genreTrackCountBadge.isVisible = true
        } else {
            binding.genreTrackCountBadge.isVisible = false
        }

        // 艺术家与歌曲数统计
        val artistCount = genre.artists.size
        val songCount = genre.songs.size
        val infoStr =
            when {
                artistCount > 0 && songCount > 0 -> {
                    context.getString(
                        R.string.fmt_two,
                        context.getPlural(R.plurals.fmt_artist_count, artistCount),
                        context.getPlural(R.plurals.fmt_song_count, songCount),
                    )
                }
                artistCount > 0 -> context.getPlural(R.plurals.fmt_artist_count, artistCount)
                songCount > 0 -> context.getPlural(R.plurals.fmt_song_count, songCount)
                else -> ""
            }
        // 排序依据追加在统计行末尾；角标已经显示过曲目数，5 列以上整行连统计一起隐藏
        val basis =
            SortBasis.genreLine(context, genre, sortMode, infoStr, SortBasis.Shown.SongCount)
        binding.genreInfo.text = basis
        binding.genreInfo.maxLines = 2
        binding.genreInfo.ellipsize = TextUtils.TruncateAt.END
        binding.genreInfo.isVisible = basis.isNotBlank() && densitySpan < 5

        // 根据列数微调字体大小
        when (densitySpan) {
            2 -> {
                binding.genreName.textSize = 13f
                binding.genreInfo.textSize = 11f
            }
            3 -> {
                binding.genreName.textSize = 12f
                binding.genreInfo.textSize = 10.5f
            }
            4 -> {
                binding.genreName.textSize = 11f
                binding.genreInfo.textSize = 10f
            }
            else -> {
                binding.genreName.textSize = 10f
                binding.genreInfo.textSize = 9f
            }
        }
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.genreCover.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_GENRE_GRID

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            GenreGridViewHolder(
                ItemGenreGridBinding.inflate(parent.context.inflater, parent, false)
            )
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Playlist]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class PlaylistViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param playlist The new [Playlist] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(
        playlist: Playlist,
        listener: SelectableListListener<Playlist>,
        sortMode: Sort.Mode? = null,
    ) {
        listener.bind(playlist, this, menuButton = binding.parentMenu)
        binding.parentImage.bind(playlist)
        binding.parentName.text = playlist.name.resolve(binding.context)
        val count =
            if (playlist.songs.isNotEmpty()) {
                binding.context.getPlural(R.plurals.fmt_song_count, playlist.songs.size)
            } else {
                binding.context.getString(R.string.def_song_count)
            }
        binding.parentInfo.text = SortBasis.playlistLine(binding.context, playlist, sortMode, count)
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_PLAYLIST

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: View) =
            PlaylistViewHolder(ItemParentBinding.inflate(parent.context.inflater))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Playlist>() {
                override fun areContentsTheSame(oldItem: Playlist, newItem: Playlist) =
                    oldItem.name == newItem.name && oldItem.songs.size == newItem.songs.size
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [BasicHeader]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class BasicHeaderViewHolder private constructor(private val binding: ItemHeaderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param basicHeader The new [BasicHeader] to bind.
     */
    fun bind(basicHeader: BasicHeader) {
        binding.title.text = binding.context.getString(basicHeader.titleRes)
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_BASIC_HEADER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: View) =
            BasicHeaderViewHolder(ItemHeaderBinding.inflate(parent.context.inflater))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<BasicHeader>() {
                override fun areContentsTheSame(oldItem: BasicHeader, newItem: BasicHeader) =
                    oldItem.titleRes == newItem.titleRes
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [PlainDivider]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class DividerViewHolder private constructor(divider: MaterialDivider) :
    RecyclerView.ViewHolder(divider) {

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_DIVIDER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: View) = DividerViewHolder(MaterialDivider(parent.context))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<PlainDivider>() {
                @SuppressLint("DiffUtilEquals")
                override fun areContentsTheSame(oldItem: PlainDivider, newItem: PlainDivider) =
                    oldItem.anchor == newItem.anchor
            }
    }
}
