/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BookmarkIndex.kt is part of Yorune.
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

internal class BookmarkIndex private constructor(
    val albumBookmarks: Map<String, List<BookmarkStore.Bookmark>>,
    val albumCounts: Map<String, Int>,
    val songBookmarks: Map<String, List<BookmarkStore.Bookmark>>,
    val songCounts: Map<String, Int>,
) {
    companion object {
        fun fromAlbums(
            albumBookmarks: Map<String, List<BookmarkStore.Bookmark>>
        ): BookmarkIndex {
            val songBookmarks = mutableMapOf<String, MutableList<BookmarkStore.Bookmark>>()
            albumBookmarks.values.forEach { bookmarks ->
                bookmarks.forEach { bookmark ->
                    songBookmarks.getOrPut(bookmark.songUid) { mutableListOf() }.add(bookmark)
                }
            }
            val albumCounts =
                albumBookmarks.mapValues { (_, bookmarks) -> bookmarks.size }.filterValues { it > 0 }
            return BookmarkIndex(
                albumBookmarks,
                albumCounts,
                songBookmarks,
                songBookmarks.mapValues { (_, bookmarks) -> bookmarks.size },
            )
        }
    }

    fun replace(
        albumUid: String,
        bookmarks: List<BookmarkStore.Bookmark>,
    ): BookmarkIndex {
        val nextAlbumBookmarks =
            if (bookmarks.isEmpty()) {
                albumBookmarks - albumUid
            } else {
                albumBookmarks + (albumUid to bookmarks)
            }
        val nextAlbumCounts = albumCounts.toMutableMap()
        if (bookmarks.isEmpty()) {
            nextAlbumCounts.remove(albumUid)
        } else {
            nextAlbumCounts[albumUid] = bookmarks.size
        }

        val nextSongBookmarks = songBookmarks.toMutableMap()
        val nextSongCounts = songCounts.toMutableMap()
        albumBookmarks[albumUid].orEmpty().forEach { old ->
            val remaining =
                nextSongBookmarks[old.songUid].orEmpty().filterNot { it.id == old.id }
            if (remaining.isEmpty()) {
                nextSongBookmarks.remove(old.songUid)
                nextSongCounts.remove(old.songUid)
            } else {
                nextSongBookmarks[old.songUid] = remaining
                nextSongCounts[old.songUid] = remaining.size
            }
        }
        bookmarks.forEach { new ->
            val updated = nextSongBookmarks[new.songUid].orEmpty() + new
            nextSongBookmarks[new.songUid] = updated
            nextSongCounts[new.songUid] = updated.size
        }

        return BookmarkIndex(
            nextAlbumBookmarks,
            nextAlbumCounts,
            nextSongBookmarks,
            nextSongCounts,
        )
    }
}
