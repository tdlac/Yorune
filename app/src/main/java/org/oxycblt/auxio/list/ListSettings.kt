/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * ListSettings.kt is part of Auxio.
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
 
package org.oxycblt.auxio.list

import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.settings.Settings
import org.oxycblt.auxio.util.computeDefaultGridSpan

/**
 * Resolve the SharedPreferences key that stores a grid span for a given orientation.
 *
 * Portrait deliberately keeps the historical, unsuffixed key so existing installs keep their
 * saved spans; landscape uses a separate key so rotating the device does not overwrite them.
 */
fun gridSpanStorageKey(baseKey: String, isLandscape: Boolean): String =
    if (isLandscape) "${baseKey}_land" else baseKey

interface ListSettings : Settings<ListSettings.Listener> {
    companion object {
        const val DEFAULT_ALBUM_GRID_SPAN = 2
        const val DEFAULT_ALBUM_ARTIST_GRID_SPAN = 2
        const val DEFAULT_ARTIST_GRID_SPAN = 3
        const val DEFAULT_GENRE_GRID_SPAN = 2
    }

    /** The [Sort] mode used in Song lists. */
    var songSort: Sort
    /** The [Sort] mode used in Album lists. */
    var albumSort: Sort
    /** The number of columns in the Album list (1 for list, 2..6 for grid). */
    var albumGridSpan: Int
    /** Density, metadata fields, and listening filter for the main Album list. */
    var albumViewConfig: AlbumViewConfig
    var songViewConfig: SongViewConfig
    var albumArtistViewConfig: ParentViewConfig
    var artistViewConfig: ParentViewConfig
    var genreViewConfig: ParentViewConfig
    /** The number of columns in the Artist list (1 for list, 2..6 for grid). */
    var artistGridSpan: Int
    /** The number of columns in the Album Artist list (1 for list, 2..6 for grid). */
    var albumArtistGridSpan: Int
    /** The number of columns in the Genre list (1 for list, 2..6 for grid). */
    var genreGridSpan: Int

    // Orientation-aware accessors. The legacy properties above remain for callers that do not
    // care about the current configuration (and for existing tests); default implementations
    // keep mock/fake implementations source-compatible.
    fun getAlbumGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int = albumGridSpan

    fun setAlbumGridSpan(span: Int, isLandscape: Boolean) {
        albumGridSpan = span
    }

    fun resetAlbumGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        computeDefaultGridSpan(DEFAULT_ALBUM_GRID_SPAN, screenWidthDp)

    fun getArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int = artistGridSpan

    fun setArtistGridSpan(span: Int, isLandscape: Boolean) {
        artistGridSpan = span
    }

    fun resetArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        computeDefaultGridSpan(DEFAULT_ARTIST_GRID_SPAN, screenWidthDp)

    fun getAlbumArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int = albumArtistGridSpan

    fun setAlbumArtistGridSpan(span: Int, isLandscape: Boolean) {
        albumArtistGridSpan = span
    }

    fun resetAlbumArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        computeDefaultGridSpan(DEFAULT_ALBUM_ARTIST_GRID_SPAN, screenWidthDp)

    fun getGenreGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int = genreGridSpan

    fun setGenreGridSpan(span: Int, isLandscape: Boolean) {
        genreGridSpan = span
    }

    fun resetGenreGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        computeDefaultGridSpan(DEFAULT_GENRE_GRID_SPAN, screenWidthDp)

    /** The [Sort] mode used in Artist lists. */
    var artistSort: Sort
    /** The [Sort] mode used in Album Artist (circle) lists. */
    var albumArtistSort: Sort
    /** The [Sort] mode used in Genre lists. */
    var genreSort: Sort
    /** The [Sort] mode used in Playlist lists. */
    var playlistSort: Sort
    /** The [Sort] mode used in an Album's Song list. */
    var albumSongSort: Sort
    /** The [Sort] mode used in an Artist's Song list. */
    var artistSongSort: Sort
    /** The [Sort] mode used in a Genre's Song list. */
    var genreSongSort: Sort
    /** The [Sort] mode used in a Genre's Album list. */
    var genreAlbumSort: Sort
    /** The [Sort] mode used in a Genre's Artist list. */
    var genreArtistSort: Sort

    interface Listener {
        fun onSongSortChanged() {}

        fun onAlbumSortChanged() {}

        fun onAlbumGridSpanChanged() {}

        fun onAlbumViewConfigChanged() {}
        fun onSongViewConfigChanged() {}
        fun onAlbumArtistViewConfigChanged() {}
        fun onArtistViewConfigChanged() {}
        fun onGenreViewConfigChanged() {}

        fun onArtistGridSpanChanged() {}

        fun onAlbumArtistGridSpanChanged() {}

        fun onGenreGridSpanChanged() {}

        fun onAlbumSongSortChanged() {}

        fun onArtistSortChanged() {}

        fun onAlbumArtistSortChanged() {}

        fun onArtistSongSortChanged() {}

        fun onGenreSortChanged() {}

        fun onGenreSongSortChanged() {}

        fun onGenreAlbumSortChanged() {}

        fun onGenreArtistSortChanged() {}

        fun onPlaylistSortChanged() {}
    }
}

class ListSettingsImpl @Inject constructor(@ApplicationContext val context: Context) :
    Settings.Impl<ListSettings.Listener>(context), ListSettings {
    private fun isContextLandscape(): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    override var songSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_songs_sort), Int.MIN_VALUE)
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_songs_sort), value.intCode)
                apply()
            }
        }

    override var albumSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_albums_sort), Int.MIN_VALUE)
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_albums_sort), value.intCode)
                apply()
            }
        }

    override var albumGridSpan: Int
        get() = getAlbumGridSpan(isContextLandscape(), context.resources.configuration.screenWidthDp)
        set(value) = setAlbumGridSpan(value, isContextLandscape())

    override fun getAlbumGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        sharedPreferences
            .getInt(
                gridSpanStorageKey(getString(R.string.set_key_albums_grid_span), isLandscape),
                computeDefaultGridSpan(ListSettings.DEFAULT_ALBUM_GRID_SPAN, screenWidthDp),
            )
            .coerceIn(1, 6)

    override fun setAlbumGridSpan(span: Int, isLandscape: Boolean) {
        sharedPreferences.edit {
            putInt(
                gridSpanStorageKey(getString(R.string.set_key_albums_grid_span), isLandscape),
                span.coerceIn(1, 6),
            )
            apply()
        }
    }

    override fun resetAlbumGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int {
        sharedPreferences.edit {
            remove(gridSpanStorageKey(getString(R.string.set_key_albums_grid_span), isLandscape))
            apply()
        }
        return computeDefaultGridSpan(ListSettings.DEFAULT_ALBUM_GRID_SPAN, screenWidthDp)
    }

    override var albumViewConfig: AlbumViewConfig
        get() =
            AlbumViewConfigCodec.decode(
                sharedPreferences.getString(getString(R.string.set_key_album_view_config), null)
            )
        set(value) {
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_album_view_config),
                    AlbumViewConfigCodec.encode(AlbumViewConfig.normalized(value)),
                )
                apply()
            }
        }

    override var songViewConfig: SongViewConfig
        get() =
            SongViewConfigCodec.decode(
                sharedPreferences.getString(getString(R.string.set_key_song_view_config), null)
            )
        set(value) {
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_song_view_config),
                    SongViewConfigCodec.encode(SongViewConfig.normalized(value)),
                )
                apply()
            }
        }

    override var albumArtistViewConfig: ParentViewConfig
        get() =
            ParentViewConfigCodec.decode(
                sharedPreferences.getString(
                    getString(R.string.set_key_album_artist_view_config),
                    null,
                )
            )
        set(value) {
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_album_artist_view_config),
                    ParentViewConfigCodec.encode(ParentViewConfig.normalized(value)),
                )
                apply()
            }
        }

    override var artistViewConfig: ParentViewConfig
        get() =
            ParentViewConfigCodec.decode(
                sharedPreferences.getString(getString(R.string.set_key_artist_view_config), null)
            )
        set(value) {
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_artist_view_config),
                    ParentViewConfigCodec.encode(ParentViewConfig.normalized(value)),
                )
                apply()
            }
        }

    override var genreViewConfig: ParentViewConfig
        get() =
            ParentViewConfigCodec.decode(
                sharedPreferences.getString(getString(R.string.set_key_genre_view_config), null)
            )
        set(value) {
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_genre_view_config),
                    ParentViewConfigCodec.encode(ParentViewConfig.normalized(value)),
                )
                apply()
            }
        }

    override var artistGridSpan: Int
        get() = getArtistGridSpan(isContextLandscape(), context.resources.configuration.screenWidthDp)
        set(value) = setArtistGridSpan(value, isContextLandscape())

    override fun getArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        sharedPreferences
            .getInt(
                gridSpanStorageKey(getString(R.string.set_key_artists_grid_span), isLandscape),
                computeDefaultGridSpan(ListSettings.DEFAULT_ARTIST_GRID_SPAN, screenWidthDp),
            )
            .coerceIn(1, 6)

    override fun setArtistGridSpan(span: Int, isLandscape: Boolean) {
        sharedPreferences.edit {
            putInt(
                gridSpanStorageKey(getString(R.string.set_key_artists_grid_span), isLandscape),
                span.coerceIn(1, 6),
            )
            apply()
        }
    }

    override fun resetArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int {
        sharedPreferences.edit {
            remove(gridSpanStorageKey(getString(R.string.set_key_artists_grid_span), isLandscape))
            apply()
        }
        return computeDefaultGridSpan(ListSettings.DEFAULT_ARTIST_GRID_SPAN, screenWidthDp)
    }

    override var albumArtistGridSpan: Int
        get() =
            getAlbumArtistGridSpan(
                isContextLandscape(),
                context.resources.configuration.screenWidthDp,
            )
        set(value) = setAlbumArtistGridSpan(value, isContextLandscape())

    override fun getAlbumArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        sharedPreferences
            .getInt(
                gridSpanStorageKey(
                    getString(R.string.set_key_album_artists_grid_span),
                    isLandscape,
                ),
                computeDefaultGridSpan(ListSettings.DEFAULT_ALBUM_ARTIST_GRID_SPAN, screenWidthDp),
            )
            .coerceIn(1, 6)

    override fun setAlbumArtistGridSpan(span: Int, isLandscape: Boolean) {
        sharedPreferences.edit {
            putInt(
                gridSpanStorageKey(
                    getString(R.string.set_key_album_artists_grid_span),
                    isLandscape,
                ),
                span.coerceIn(1, 6),
            )
            apply()
        }
    }

    override fun resetAlbumArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int {
        sharedPreferences.edit {
            remove(
                gridSpanStorageKey(
                    getString(R.string.set_key_album_artists_grid_span),
                    isLandscape,
                )
            )
            apply()
        }
        return computeDefaultGridSpan(ListSettings.DEFAULT_ALBUM_ARTIST_GRID_SPAN, screenWidthDp)
    }

    override var genreGridSpan: Int
        get() = getGenreGridSpan(isContextLandscape(), context.resources.configuration.screenWidthDp)
        set(value) = setGenreGridSpan(value, isContextLandscape())

    override fun getGenreGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int =
        sharedPreferences
            .getInt(
                gridSpanStorageKey(getString(R.string.set_key_genres_grid_span), isLandscape),
                computeDefaultGridSpan(ListSettings.DEFAULT_GENRE_GRID_SPAN, screenWidthDp),
            )
            .coerceIn(1, 6)

    override fun setGenreGridSpan(span: Int, isLandscape: Boolean) {
        sharedPreferences.edit {
            putInt(
                gridSpanStorageKey(getString(R.string.set_key_genres_grid_span), isLandscape),
                span.coerceIn(1, 6),
            )
            apply()
        }
    }

    override fun resetGenreGridSpan(isLandscape: Boolean, screenWidthDp: Int): Int {
        sharedPreferences.edit {
            remove(gridSpanStorageKey(getString(R.string.set_key_genres_grid_span), isLandscape))
            apply()
        }
        return computeDefaultGridSpan(ListSettings.DEFAULT_GENRE_GRID_SPAN, screenWidthDp)
    }

    override var artistSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_artists_sort), Int.MIN_VALUE)
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_artists_sort), value.intCode)
                apply()
            }
        }

    override var albumArtistSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_album_artists_sort),
                    Int.MIN_VALUE,
                )
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_album_artists_sort), value.intCode)
                apply()
            }
        }

    override var genreSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_genres_sort), Int.MIN_VALUE)
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_genres_sort), value.intCode)
                apply()
            }
        }

    override var playlistSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_playlists_sort), Int.MIN_VALUE)
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_playlists_sort), value.intCode)
                apply()
            }
        }

    override var albumSongSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_album_songs_sort),
                    Int.MIN_VALUE,
                )
            ) ?: Sort(Sort.Mode.ByNatural, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_album_songs_sort), value.intCode)
                apply()
            }
        }

    override var artistSongSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_artist_songs_sort),
                    Int.MIN_VALUE,
                )
            ) ?: Sort(Sort.Mode.ByDate, Sort.Direction.DESCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_artist_songs_sort), value.intCode)
                apply()
            }
        }

    override var genreSongSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_genre_songs_sort),
                    Int.MIN_VALUE,
                )
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_genre_songs_sort), value.intCode)
                apply()
            }
        }

    override var genreAlbumSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_genre_albums_sort),
                    Int.MIN_VALUE,
                )
            ) ?: Sort(Sort.Mode.ByDate, Sort.Direction.DESCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_genre_albums_sort), value.intCode)
                apply()
            }
        }

    override var genreArtistSort: Sort
        get() =
            Sort.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_genre_artists_sort),
                    Int.MIN_VALUE,
                )
            ) ?: Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_genre_artists_sort), value.intCode)
                apply()
            }
        }

    override fun onSettingChanged(key: String, listener: ListSettings.Listener) {
        // A landscape-specific key must notify the same listener as its portrait base key.
        val normalizedKey =
            listOf(
                R.string.set_key_albums_grid_span,
                R.string.set_key_artists_grid_span,
                R.string.set_key_album_artists_grid_span,
                R.string.set_key_genres_grid_span,
            ).map(::getString)
                .firstOrNull { key == it || key == gridSpanStorageKey(it, true) } ?: key
        when (normalizedKey) {
            getString(R.string.set_key_songs_sort) -> listener.onSongSortChanged()
            getString(R.string.set_key_albums_sort) -> listener.onAlbumSortChanged()
            getString(R.string.set_key_albums_grid_span) -> listener.onAlbumGridSpanChanged()
            getString(R.string.set_key_album_view_config) -> listener.onAlbumViewConfigChanged()
            getString(R.string.set_key_song_view_config) -> listener.onSongViewConfigChanged()
            getString(R.string.set_key_album_artist_view_config) -> listener.onAlbumArtistViewConfigChanged()
            getString(R.string.set_key_artist_view_config) -> listener.onArtistViewConfigChanged()
            getString(R.string.set_key_genre_view_config) -> listener.onGenreViewConfigChanged()
            getString(R.string.set_key_artists_grid_span) -> listener.onArtistGridSpanChanged()
            getString(R.string.set_key_album_artists_grid_span) ->
                listener.onAlbumArtistGridSpanChanged()
            getString(R.string.set_key_genres_grid_span) -> listener.onGenreGridSpanChanged()
            getString(R.string.set_key_album_songs_sort) -> listener.onAlbumSongSortChanged()
            getString(R.string.set_key_artists_sort) -> listener.onArtistSortChanged()
            getString(R.string.set_key_album_artists_sort) -> listener.onAlbumArtistSortChanged()
            getString(R.string.set_key_artist_songs_sort) -> listener.onArtistSongSortChanged()
            getString(R.string.set_key_genres_sort) -> listener.onGenreSortChanged()
            getString(R.string.set_key_genre_songs_sort) -> listener.onGenreSongSortChanged()
            getString(R.string.set_key_genre_albums_sort) -> listener.onGenreAlbumSortChanged()
            getString(R.string.set_key_genre_artists_sort) -> listener.onGenreArtistSortChanged()
            getString(R.string.set_key_playlists_sort) -> listener.onPlaylistSortChanged()
        }
    }
}
