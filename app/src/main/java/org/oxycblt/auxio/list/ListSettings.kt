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
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.settings.Settings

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
        get() =
            sharedPreferences
                .getInt(
                    getString(R.string.set_key_albums_grid_span),
                    ListSettings.DEFAULT_ALBUM_GRID_SPAN,
                )
                .coerceIn(1, 6)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_albums_grid_span), value.coerceIn(1, 6))
                apply()
            }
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
        get() =
            sharedPreferences
                .getInt(
                    getString(R.string.set_key_artists_grid_span),
                    ListSettings.DEFAULT_ARTIST_GRID_SPAN,
                )
                .coerceIn(1, 6)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_artists_grid_span), value.coerceIn(1, 6))
                apply()
            }
        }

    override var albumArtistGridSpan: Int
        get() =
            sharedPreferences
                .getInt(
                    getString(R.string.set_key_album_artists_grid_span),
                    ListSettings.DEFAULT_ALBUM_ARTIST_GRID_SPAN,
                )
                .coerceIn(1, 6)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_album_artists_grid_span), value.coerceIn(1, 6))
                apply()
            }
        }

    override var genreGridSpan: Int
        get() =
            sharedPreferences
                .getInt(
                    getString(R.string.set_key_genres_grid_span),
                    ListSettings.DEFAULT_GENRE_GRID_SPAN,
                )
                .coerceIn(1, 6)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_genres_grid_span), value.coerceIn(1, 6))
                apply()
            }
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
        when (key) {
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
