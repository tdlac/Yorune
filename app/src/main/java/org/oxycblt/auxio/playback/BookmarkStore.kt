/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BookmarkStore.kt is part of Auxio.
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
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oxycblt.auxio.webdav.NdJson
import timber.log.Timber as L

/**
 * Stores timestamped scene bookmarks, scoped per work so that a drama's scenes do not mix with the
 * rest of the library. A bookmark is just a track plus a position and an optional note; the note is
 * what makes it usable later ("where the confession starts").
 *
 * Persisted as one JSON array per album in SharedPreferences. A single work has at most a few dozen
 * bookmarks, so the whole array is cheap to read and rewrite.
 */
@Singleton
class BookmarkStore @Inject constructor(@ApplicationContext context: Context) {
    data class Bookmark(
        val id: String,
        val songUid: String,
        val positionMs: Long,
        val note: String,
        val createdAt: Long,
    )

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var bookmarkIndex =
        BookmarkIndex.fromAlbums(
            prefs.all.entries.mapNotNull { (key, value) ->
                val raw = value as? String ?: return@mapNotNull null
                val bookmarks = decodeBookmarks(raw)
                if (bookmarks.isNotEmpty()) key to bookmarks else null
            }.toMap()
        )

    private val _countMap = MutableStateFlow(bookmarkIndex.albumCounts)
    private val _songBookmarksMap = MutableStateFlow(bookmarkIndex.songBookmarks)

    /** Positive bookmark counts for every work, loaded once and updated on writes. */
    val countMap: StateFlow<Map<String, Int>> = _countMap.asStateFlow()

    /** Bookmarks grouped by song UID, loaded once and updated on writes. */
    val songBookmarksMap: StateFlow<Map<String, List<Bookmark>>> = _songBookmarksMap.asStateFlow()

    /** All bookmarks of the work with the given album UID, in insertion order. */
    fun bookmarksOf(albumUid: String): List<Bookmark> {
        val raw = prefs.getString(albumUid, null) ?: return emptyList()
        return decodeBookmarks(raw)
    }

    /** Add a bookmark, returning the stored entry. */
    fun add(albumUid: String, songUid: String, positionMs: Long, note: String): Bookmark {
        val bookmark =
            Bookmark(
                id = UUID.randomUUID().toString(),
                songUid = songUid,
                positionMs = positionMs.coerceAtLeast(0L),
                note = note.trim(),
                createdAt = System.currentTimeMillis(),
            )
        val bookmarks = bookmarksOf(albumUid).toMutableList()
        bookmarks.add(bookmark)
        while (bookmarks.size > MAX_BOOKMARKS) {
            bookmarks.removeAt(0)
        }
        write(albumUid, bookmarks)
        return bookmark
    }

    fun remove(albumUid: String, id: String) {
        write(albumUid, bookmarksOf(albumUid).filterNot { it.id == id })
    }

    fun restore(albumUid: String, bookmark: Bookmark) {
        val current = bookmarksOf(albumUid)
        if (current.any { it.id == bookmark.id }) return
        val restored = (current + bookmark).sortedBy { it.createdAt }
        write(albumUid, restored)
    }

    private fun write(albumUid: String, bookmarks: List<Bookmark>) {
        prefs.edit { putString(albumUid, encodeBookmarks(bookmarks)) }
        val updated = bookmarkIndex.replace(albumUid, bookmarks)
        bookmarkIndex = updated
        _countMap.value = updated.albumCounts
        _songBookmarksMap.value = updated.songBookmarks
    }

    internal companion object {
        const val PREFS_NAME = "auxio_bookmarks"

        /** Bounds corrupted data; real use never approaches this for one work. */
        const val MAX_BOOKMARKS = 500

        const val KEY_ID = "id"
        const val KEY_SONG = "song"
        const val KEY_POSITION = "pos"
        const val KEY_NOTE = "note"
        const val KEY_CREATED = "at"

        internal fun encodeBookmarks(bookmarks: List<Bookmark>): String =
            buildString {
                append('[')
                bookmarks.forEachIndexed { index, bookmark ->
                    if (index > 0) append(',')
                    append('{')
                    append(NdJson.quote(KEY_ID)).append(':').append(NdJson.quote(bookmark.id))
                    append(',')
                    append(NdJson.quote(KEY_SONG)).append(':').append(NdJson.quote(bookmark.songUid))
                    append(',')
                    append(NdJson.quote(KEY_POSITION)).append(':').append(bookmark.positionMs)
                    append(',')
                    append(NdJson.quote(KEY_NOTE)).append(':').append(NdJson.quote(bookmark.note))
                    append(',')
                    append(NdJson.quote(KEY_CREATED)).append(':').append(bookmark.createdAt)
                    append('}')
                }
                append(']')
            }

        internal fun decodeBookmarks(raw: String): List<Bookmark> =
            try {
                val array =
                    NdJson.parseTyped(raw) as? List<*>
                        ?: throw IllegalStateException("Expected a JSON array")
                array.mapNotNull { element ->
                    val obj = element as? Map<*, *> ?: return@mapNotNull null
                    val id = (obj[KEY_ID] as? String)?.takeIf { it.isNotEmpty() }
                        ?: return@mapNotNull null
                    val songUid = (obj[KEY_SONG] as? String)?.takeIf { it.isNotEmpty() }
                        ?: return@mapNotNull null
                    Bookmark(
                        id = id,
                        songUid = songUid,
                        positionMs = optLong(obj, KEY_POSITION),
                        note = obj[KEY_NOTE] as? String ?: "",
                        createdAt = optLong(obj, KEY_CREATED),
                    )
                }
            } catch (e: Exception) {
                L.w(e, "Dropping unreadable bookmark list")
                emptyList()
            }

        /** Preserves legacy optLong behavior, including numeric strings from older on-disk data. */
        private fun optLong(obj: Map<*, *>, key: String): Long =
            when (val value = obj[key]) {
                is Number -> value.toLong()
                is String -> value.toLongOrNull() ?: value.toDoubleOrNull()?.toLong() ?: 0L
                else -> 0L
            }
    }
}
