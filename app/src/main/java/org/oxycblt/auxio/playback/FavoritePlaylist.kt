/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FavoritePlaylist.kt is part of Auxio.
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

package org.oxycblt.auxio.playback

import android.content.Context
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.resolve
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

fun Library.findFavoritesPlaylist(context: Context): Playlist? {
    val localizedName = context.getString(R.string.lbl_favorite_playlist)
    val acceptedNames =
        listOf(localizedName, "Favorites", "我喜爱的音乐", "我喜欢的音乐")
    return playlists.find { playlist ->
        val resolvedName = playlist.name.resolve(context)
        acceptedNames.any { accepted ->
            resolvedName.equals(accepted, ignoreCase = true) ||
                playlist.name.raw.equals(accepted, ignoreCase = true)
        }
    }
}

fun Library.favoriteSongUids(context: Context): Set<Music.UID> =
    findFavoritesPlaylist(context)?.songs?.mapTo(mutableSetOf()) { it.uid }.orEmpty()

fun Library.isSongFavorite(context: Context, song: Song): Boolean =
    findFavoritesPlaylist(context)?.songs?.any { it.uid == song.uid } == true
