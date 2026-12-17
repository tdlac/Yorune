/*
 * Copyright (c) 2022 Auxio Project
 * Modified by tdlac, 2026
 * IntegerTable.kt is part of Auxio.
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
 
package org.oxycblt.auxio

/**
 * A table containing all of the magic integer codes that the codebase has currently reserved. May
 * be non-contiguous.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
object IntegerTable {
    /** SongViewHolder */
    const val VIEW_TYPE_SONG = 0xA000
    /** AlbumViewHolder */
    const val VIEW_TYPE_ALBUM = 0xA001
    /** ArtistViewHolder */
    const val VIEW_TYPE_ARTIST = 0xA002
    /** GenreViewHolder */
    const val VIEW_TYPE_GENRE = 0xA003
    /** PlaylistViewHolder */
    const val VIEW_TYPE_PLAYLIST = 0xA004
    /** BasicHeaderViewHolder */
    const val VIEW_TYPE_BASIC_HEADER = 0xA005
    /** DividerViewHolder */
    const val VIEW_TYPE_DIVIDER = 0xA006
    /** SortHeaderViewHolder */
    const val VIEW_TYPE_SORT_HEADER = 0xA007
    /** AlbumSongViewHolder */
    const val VIEW_TYPE_ALBUM_SONG = 0xA008
    /** ArtistAlbumViewHolder */
    const val VIEW_TYPE_ARTIST_ALBUM = 0xA009
    /** ArtistSongViewHolder */
    const val VIEW_TYPE_ARTIST_SONG = 0xA00A
    /** DiscHeaderViewHolder */
    const val VIEW_TYPE_DISC_HEADER = 0xA00B
    /** DiscHeaderViewHolder */
    const val VIEW_TYPE_DISC_DIVIDER = 0xA00C
    /** EditHeaderViewHolder */
    const val VIEW_TYPE_EDIT_HEADER = 0xA00D
    /** PlaylistSongViewHolder */
    const val VIEW_TYPE_PLAYLIST_SONG = 0xA00E
    /** GenreGridViewHolder */
    const val VIEW_TYPE_GENRE_GRID = 0xA00F
    /** ArtistCardViewHolder */
    const val VIEW_TYPE_ARTIST_CARD = 0xA011
    /** AlbumFolderHeaderViewHolder */
    const val VIEW_TYPE_ALBUM_FOLDER_HEADER = 0xA012
    /** AlbumFolderViewHolder */
    const val VIEW_TYPE_ALBUM_FOLDER = 0xA013
    /** "Music playback" notification code */
    const val PLAYBACK_NOTIFICATION_CODE = 0xA0A0
    /** "Music loading" notification code */
    const val INDEXER_NOTIFICATION_CODE = 0xA0A1
    /** "WebDAV download" notification code */
    const val DOWNLOAD_NOTIFICATION_CODE = 0xA0A2
    /** "Cloud library sync" notification code */
    const val CLOUD_SYNC_NOTIFICATION_CODE = 0xA0A3
    /** MainActivity Intent request code */
    const val REQUEST_CODE = 0xA0C0
    /** Activity AuxioService Start ID */
    const val START_ID_ACTIVITY = 0xA050
    /** Tasker AuxioService Start ID */
    const val START_ID_TASKER = 0xA051
    /** MediaButtonReceiver AuxioService Start ID */
    const val START_ID_MEDIA_BUTTON = 0xA052
    /** RepeatMode.NONE */
    const val REPEAT_MODE_NONE = 0xA100
    /** RepeatMode.ALL */
    const val REPEAT_MODE_ALL = 0xA101
    /** RepeatMode.TRACK */
    const val REPEAT_MODE_TRACK = 0xA102
    //    /** PlaybackMode.IN_GENRE (No longer used but still reserved) */
    //    const val PLAYBACK_MODE_IN_GENRE = 0xA103
    //    /** PlaybackMode.IN_ARTIST (No longer used but still reserved) */
    //    const val PLAYBACK_MODE_IN_ARTIST = 0xA104
    //    /** PlaybackMode.IN_ALBUM (No longer used but still reserved) */
    //    const val PLAYBACK_MODE_IN_ALBUM = 0xA105
    //    /** PlaybackMode.ALL_SONGS (No longer used but still reserved) */
    //    const val PLAYBACK_MODE_ALL_SONGS = 0xA106
    /** MusicMode.DISCOVER */
    const val MUSIC_MODE_DISCOVER = 0xA11F
    /** MusicMode.ALBUM_ARTISTS */
    const val MUSIC_MODE_ALBUM_ARTISTS = 0xA120
    /** MusicMode.SONGS */
    const val MUSIC_MODE_SONGS = 0xA10B
    /** MusicMode.ALBUMS */
    const val MUSIC_MODE_ALBUMS = 0xA10A
    /** MusicMode.ARTISTS */
    const val MUSIC_MODE_ARTISTS = 0xA109
    /** MusicMode.GENRES */
    const val MUSIC_MODE_GENRES = 0xA108
    /** MusicMode.PLAYLISTS */
    const val MUSIC_MODE_PLAYLISTS = 0xA107
    /** Sort.Mode.ByName */
    const val SORT_BY_NAME = 0xA10C
    /** Sort.Mode.ByArtist */
    const val SORT_BY_ARTIST = 0xA10D
    /** Sort.Mode.ByAlbum */
    const val SORT_BY_ALBUM = 0xA10E
    /** Sort.Mode.ByYear */
    const val SORT_BY_YEAR = 0xA10F
    /** Sort.Mode.ByDuration */
    const val SORT_BY_DURATION = 0xA114
    /** Sort.Mode.ByCount */
    const val SORT_BY_COUNT = 0xA115
    /** Sort.Mode.ByDisc */
    const val SORT_BY_DISC = 0xA116
    /** Sort.Mode.ByTrack */
    const val SORT_BY_TRACK = 0xA117
    /** Sort.Mode.ByDateAdded */
    const val SORT_BY_DATE_ADDED = 0xA118
    /** Sort.Mode.ByNatural */
    const val SORT_BY_NATURAL = 0xA11A
    /** ReplayGainMode.Off (No longer used but still reserved) */
    const val REPLAY_GAIN_MODE_OFF = 0xA110
    /** ReplayGainMode.Track */
    const val REPLAY_GAIN_MODE_TRACK = 0xA111
    /** ReplayGainMode.Album */
    const val REPLAY_GAIN_MODE_ALBUM = 0xA112
    /** ReplayGainMode.Dynamic */
    const val REPLAY_GAIN_MODE_DYNAMIC = 0xA113
    /** ActionMode.Next */
    const val ACTION_MODE_NEXT = 0xA119
    /** ActionMode.Repeat */
    const val ACTION_MODE_REPEAT = 0xA11A
    /** ActionMode.Shuffle */
    const val ACTION_MODE_SHUFFLE = 0xA11B
    /** CoverMode.Off */
    const val COVER_MODE_OFF = 0xA11C
    /** CoverMode.Balanced */
    const val COVER_MODE_BALANCED = 0xA11D
    /** CoverMode.Quality */
    const val COVER_MODE_HIGH_QUALITY = 0xA11E
    /** PlaySong.FromAll */
    const val PLAY_SONG_FROM_ALL = 0xA11F
    /** PlaySong.FromAlbum */
    const val PLAY_SONG_FROM_ALBUM = 0xA120
    /** PlaySong.FromArtist */
    const val PLAY_SONG_FROM_ARTIST = 0xA121
    /** PlaySong.FromGenre */
    const val PLAY_SONG_FROM_GENRE = 0xA122
    /** PlaySong.FromPlaylist */
    const val PLAY_SONG_FROM_PLAYLIST = 0xA123
    /** PlaySong.ByItself */
    const val PLAY_SONG_BY_ITSELF = 0xA124
    /** CoverMode.SaveSpace */
    const val COVER_MODE_SAVE_SPACE = 0xA125
    /** CoverMode.AsIs */
    const val COVER_MODE_AS_IS = 0xA126
    /** LocationMode.SAF */
    const val LOCATION_MODE_SAF = 0xA127
    /** LocationMode.MediaStore */
    const val LOCATION_MODE_MEDIA_STORE = 0xA128
    /** LocationMode.FileSystem */
    const val FILTER_MODE_INCLUDE = 0xA129
    /** LocationMode.FileSystem */
    const val FILTER_MODE_EXCLUDE = 0xA12A
    /** Sort.Mode.ByAlbumCount */
    const val SORT_BY_ALBUM_COUNT = 0xA12B
    /** Sort.Mode.BySpend */
    const val SORT_BY_SPEND = 0xA12C
    /** Sort.Mode.ByWorkCount */
    const val SORT_BY_WORK_COUNT = 0xA12D
    /** Sort.Mode.ByPurchaseDate */
    const val SORT_BY_PURCHASE_DATE = 0xA12E
    /** Sort.Mode.ByCircle */
    const val SORT_BY_CIRCLE = 0xA12F
    /** PlaybackLayoutPreset.COVER_FIRST */
    const val PLAYBACK_LAYOUT_COVER_FIRST = 0xA144
    /** PlaybackLayoutPreset.LYRICS_FIRST */
    const val PLAYBACK_LAYOUT_LYRICS_FIRST = 0xA145
    /** PlaybackLayoutPreset.COMPACT_INFO */
    const val PLAYBACK_LAYOUT_COMPACT_INFO = 0xA146
    /** FontScale.COMPACT */
    const val FONT_SCALE_COMPACT = 0xA160
    /** FontScale.DEFAULT */
    const val FONT_SCALE_DEFAULT = 0xA161
    /** FontScale.MEDIUM */
    const val FONT_SCALE_MEDIUM = 0xA162
    /** FontScale.LARGE */
    const val FONT_SCALE_LARGE = 0xA163
    /** CornerScale.NONE */
    const val CORNER_SCALE_NONE = 0xA164
    /** CornerScale.SUBTLE */
    const val CORNER_SCALE_SUBTLE = 0xA165
    /** CornerScale.DEFAULT */
    const val CORNER_SCALE_DEFAULT = 0xA166
    /** CornerScale.ROUNDED */
    const val CORNER_SCALE_ROUNDED = 0xA167
}
