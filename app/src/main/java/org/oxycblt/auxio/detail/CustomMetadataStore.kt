/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CustomMetadataStore.kt is part of Auxio.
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

package org.oxycblt.auxio.detail

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oxycblt.auxio.webdav.NdJson
import timber.log.Timber as L

data class CustomMetadataState(
    val albumTitles: Map<String, String> = emptyMap(),
    val songTitles: Map<String, String> = emptyMap(),
    val albumTrackOrders: Map<String, List<String>> = emptyMap(),
)

/**
 * Non-destructive local metadata override store (similar to PurePlay local album/track editing).
 * Lets users rename works/tracks and reorder tracks without modifying underlying local/cloud files.
 */
@Singleton
class CustomMetadataStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, FILE_NAME)
    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<CustomMetadataState> = _state.asStateFlow()

    fun albumTitleOverride(albumUid: String): String? = _state.value.albumTitles[albumUid]

    fun songTitleOverride(songUid: String): String? = _state.value.songTitles[songUid]

    fun trackOrderOverride(albumUid: String): List<String>? = _state.value.albumTrackOrders[albumUid]

    @Synchronized
    fun setAlbumTitle(albumUid: String, title: String?) {
        val trimmed = title?.trim().orEmpty()
        val nextMap = _state.value.albumTitles.toMutableMap()
        if (trimmed.isEmpty()) nextMap.remove(albumUid) else nextMap[albumUid] = trimmed
        commit(_state.value.copy(albumTitles = nextMap))
    }

    @Synchronized
    fun setSongTitle(songUid: String, title: String?) {
        val trimmed = title?.trim().orEmpty()
        val nextMap = _state.value.songTitles.toMutableMap()
        if (trimmed.isEmpty()) nextMap.remove(songUid) else nextMap[songUid] = trimmed
        commit(_state.value.copy(songTitles = nextMap))
    }

    @Synchronized
    fun setTrackOrder(albumUid: String, orderedSongUids: List<String>?) {
        val nextMap = _state.value.albumTrackOrders.toMutableMap()
        if (orderedSongUids.isNullOrEmpty()) {
            nextMap.remove(albumUid)
        } else {
            nextMap[albumUid] = orderedSongUids.distinct()
        }
        commit(_state.value.copy(albumTrackOrders = nextMap))
    }

    fun exportJson(): String = encode(_state.value)

    @Synchronized
    fun restoreJson(raw: String?) {
        if (raw.isNullOrBlank()) return
        val decoded = decode(raw) ?: return
        commit(decoded)
    }

    @Synchronized
    fun reloadAfterRestore() {
        _state.value = CustomMetadataState()
        _state.value = loadFromDisk()
    }

    private fun commit(next: CustomMetadataState) {
        _state.value = next
        runCatching {
                val json = encode(next)
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(json, StandardCharsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(json, StandardCharsets.UTF_8)
                    tmp.delete()
                }
            }
            .onFailure { L.e(it, "Failed to persist custom metadata overrides") }
    }

    private fun loadFromDisk(): CustomMetadataState {
        if (!file.isFile) return CustomMetadataState()
        return runCatching { decode(file.readText(StandardCharsets.UTF_8)) }.getOrNull()
            ?: CustomMetadataState()
    }

    private fun encode(state: CustomMetadataState): String =
        buildString {
            append("{\"albumTitles\":")
            appendStringObject(state.albumTitles)
            append(",\"songTitles\":")
            appendStringObject(state.songTitles)
            append(",\"trackOrders\":{")
            state.albumTrackOrders.entries.forEachIndexed { index, (key, value) ->
                if (index > 0) append(',')
                append(NdJson.quote(key)).append(':').append('[')
                value.forEachIndexed { i, uid ->
                    if (i > 0) append(',')
                    append(NdJson.quote(uid))
                }
                append(']')
            }
            append("}}")
        }

    private fun StringBuilder.appendStringObject(map: Map<String, String>) {
        append('{')
        map.entries.forEachIndexed { index, (key, value) ->
            if (index > 0) append(',')
            append(NdJson.quote(key)).append(':').append(NdJson.quote(value))
        }
        append('}')
    }

    private fun decode(raw: String): CustomMetadataState? =
        runCatching {
                val root = NdJson.parseTyped(raw) as? Map<*, *> ?: return@runCatching null
                fun stringMap(key: String): MutableMap<String, String> {
                    val out = mutableMapOf<String, String>()
                    val obj = root[key] as? Map<*, *> ?: return out
                    for ((k, value) in obj) {
                        val v = (value as? String).orEmpty().trim()
                        if (v.isNotEmpty()) out[k.toString()] = v
                    }
                    return out
                }
                val albumTitles = stringMap("albumTitles")
                val songTitles = stringMap("songTitles")
                val orders = mutableMapOf<String, List<String>>()
                val ordersObj = root["trackOrders"] as? Map<*, *>
                if (ordersObj != null) {
                    for ((k, value) in ordersObj) {
                        val arr = value as? List<*> ?: continue
                        val list = mutableListOf<String>()
                        for (item in arr) {
                            val uid = (item as? String).orEmpty().trim()
                            if (uid.isNotEmpty()) list += uid
                        }
                        if (list.isNotEmpty()) orders[k.toString()] = list
                    }
                }
                CustomMetadataState(albumTitles, songTitles, orders)
            }
            .getOrNull()

    private companion object {
        const val FILE_NAME = "custom_metadata.json"
    }
}
