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
import org.json.JSONArray
import org.json.JSONObject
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

    private fun decodeBookmarks(raw: String): List<Bookmark> =
        try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.decode() }
        } catch (e: Exception) {
            L.w(e, "Dropping unreadable bookmark list")
            emptyList()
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
        val array = JSONArray()
        bookmarks.forEach { array.put(it.encode()) }
        prefs.edit { putString(albumUid, array.toString()) }
        val updated = bookmarkIndex.replace(albumUid, bookmarks)
        bookmarkIndex = updated
        _countMap.value = updated.albumCounts
        _songBookmarksMap.value = updated.songBookmarks
    }

    private fun Bookmark.encode() =
        JSONObject().apply {
            put(KEY_ID, id)
            put(KEY_SONG, songUid)
            put(KEY_POSITION, positionMs)
            put(KEY_NOTE, note)
            put(KEY_CREATED, createdAt)
        }

    private fun JSONObject.decode(): Bookmark? {
        val id = optString(KEY_ID).takeIf { it.isNotEmpty() } ?: return null
        val songUid = optString(KEY_SONG).takeIf { it.isNotEmpty() } ?: return null
        return Bookmark(
            id = id,
            songUid = songUid,
            positionMs = optLong(KEY_POSITION, 0L),
            note = optString(KEY_NOTE),
            createdAt = optLong(KEY_CREATED, 0L),
        )
    }

    private companion object {
        const val PREFS_NAME = "auxio_bookmarks"

        /** Bounds corrupted data; real use never approaches this for one work. */
        const val MAX_BOOKMARKS = 500

        const val KEY_ID = "id"
        const val KEY_SONG = "song"
        const val KEY_POSITION = "pos"
        const val KEY_NOTE = "note"
        const val KEY_CREATED = "at"
    }
}
