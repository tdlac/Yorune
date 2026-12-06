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
