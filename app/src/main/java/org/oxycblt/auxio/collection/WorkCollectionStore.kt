/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WorkCollectionStore.kt is part of Auxio.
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

package org.oxycblt.auxio.collection

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oxycblt.auxio.R
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.musikr.Album
import timber.log.Timber as L

data class WorkCollection(
    val id: String,
    val name: String,
    val albumIds: List<String>,
    val isSystem: Boolean = false,
)

/**
 * Persists album-level collections (MyLists / favorites folders) plus the built-in
 * "Listen Later" queue. Independent of song-level playlists.
 */
@Singleton
class WorkCollectionStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val file = File(context.filesDir, FILE_NAME)
    private val _collections = MutableStateFlow(loadFromDisk())
    val collections: StateFlow<List<WorkCollection>> = _collections.asStateFlow()

    val listenLaterIds: List<String>
        get() = _collections.value.firstOrNull { it.id == ID_LISTEN_LATER }?.albumIds.orEmpty()

    fun isInCollection(collectionId: String, album: Album): Boolean =
        _collections.value
            .firstOrNull { it.id == collectionId }
            ?.albumIds
            ?.contains(album.uid.toString()) == true

    fun isInListenLater(album: Album): Boolean = isInCollection(ID_LISTEN_LATER, album)

    @Synchronized
    fun toggleListenLater(album: Album): Boolean = toggleAlbum(ID_LISTEN_LATER, album)

    @Synchronized
    fun toggleAlbum(collectionId: String, album: Album): Boolean {
        val uid = album.uid.toString()
        var added = false
        val updated =
            _collections.value.map { col ->
                if (col.id != collectionId) {
                    col
                } else if (uid in col.albumIds) {
                    added = false
                    col.copy(albumIds = col.albumIds.filterNot { it == uid })
                } else {
                    added = true
                    col.copy(albumIds = listOf(uid) + col.albumIds)
                }
            }
        commit(updated)
        return added
    }

    @Synchronized
    fun createCollection(name: String): WorkCollection? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val created =
            WorkCollection(
                id = "col_${System.currentTimeMillis()}",
                name = trimmed,
                albumIds = emptyList(),
                isSystem = false,
            )
        commit(_collections.value + created)
        return created
    }

    @Synchronized
    fun renameCollection(id: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || id == ID_LISTEN_LATER) return
        commit(_collections.value.map { if (it.id == id) it.copy(name = trimmed) else it })
    }

    @Synchronized
    fun deleteCollection(id: String) {
        if (id == ID_LISTEN_LATER) return
        commit(_collections.value.filterNot { it.id == id })
    }

    fun findByNameOrId(key: String): WorkCollection? =
        _collections.value.firstOrNull { it.id == key || it.name.equals(key, ignoreCase = true) }

    fun exportJson(): String = encode(_collections.value)

    @Synchronized
    fun restoreJson(raw: String?) {
        if (raw.isNullOrBlank()) return
        val decoded = decode(raw) ?: return
        commit(ensureSystemCollections(decoded))
    }

    @Synchronized
    fun reloadAfterRestore() {
        _collections.value = emptyList()
        _collections.value = loadFromDisk()
    }

    private fun commit(next: List<WorkCollection>) {
        val normalized = ensureSystemCollections(next)
        _collections.value = normalized
        runCatching {
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(encode(normalized), StandardCharsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(encode(normalized), StandardCharsets.UTF_8)
                    tmp.delete()
                }
            }
            .onFailure { L.e(it, "Failed to persist work collections") }
    }

    private fun loadFromDisk(): List<WorkCollection> {
        val decoded =
            if (file.isFile) {
                runCatching { decode(file.readText(StandardCharsets.UTF_8)) }.getOrNull()
            } else {
                null
            }
        return ensureSystemCollections(decoded.orEmpty())
    }

    private fun ensureSystemCollections(list: List<WorkCollection>): List<WorkCollection> {
        val hasListenLater = list.any { it.id == ID_LISTEN_LATER }
        return if (hasListenLater) {
            list.map {
                if (it.id == ID_LISTEN_LATER) {
                    it.copy(name = context.getString(R.string.lbl_listen_later), isSystem = true)
                } else {
                    it
                }
            }
        } else {
            listOf(
                WorkCollection(
                    id = ID_LISTEN_LATER,
                    name = context.getString(R.string.lbl_listen_later),
                    albumIds = emptyList(),
                    isSystem = true,
                )
            ) + list
        }
    }

    private fun encode(list: List<WorkCollection>): String =
        buildString {
            append('[')
            list.forEachIndexed { index, col ->
                if (index > 0) append(',')
                append("{\"id\":").append(NdJson.quote(col.id))
                append(",\"name\":").append(NdJson.quote(col.name))
                append(",\"system\":").append(col.isSystem)
                append(",\"albums\":[")
                col.albumIds.forEachIndexed { i, id ->
                    if (i > 0) append(',')
                    append(NdJson.quote(id))
                }
                append("]}")
            }
            append(']')
        }

    private fun decode(raw: String): List<WorkCollection>? =
        runCatching {
                val arr = NdJson.parseTyped(raw) as? List<*> ?: return@runCatching null
                val out = mutableListOf<WorkCollection>()
                for (element in arr) {
                    val obj = element as? Map<*, *> ?: continue
                    val id = (obj["id"] as? String).orEmpty().trim()
                    val name = (obj["name"] as? String).orEmpty().trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    val albumsArr = obj["albums"] as? List<*>
                    val ids = mutableListOf<String>()
                    if (albumsArr != null) {
                        for (a in albumsArr) {
                            val album = (a as? String).orEmpty().trim()
                            if (album.isNotEmpty()) ids += album
                        }
                    }
                    out +=
                        WorkCollection(
                            id = id,
                            name = name,
                            albumIds = ids.distinct(),
                            isSystem = (obj["system"] as? Boolean) ?: (id == ID_LISTEN_LATER),
                        )
                }
                out
            }
            .getOrNull()

    companion object {
        const val ID_LISTEN_LATER = "listen_later"
        private const val FILE_NAME = "work_collections.json"
    }
}
