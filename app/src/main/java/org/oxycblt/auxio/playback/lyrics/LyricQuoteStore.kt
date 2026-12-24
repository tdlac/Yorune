/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricQuoteStore.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.webdav.NdJson
import timber.log.Timber as L

/**
 * 沉浸通话态「收藏当前台词」持久化存储（与 [org.oxycblt.auxio.playback.BookmarkStore] 场景书签独立，互不覆盖）。
 *
 * 按 `songUid + timeMs` 去重；文件为 `filesDir/lyric_quotes.json`，支持备份导出/恢复。
 */
data class SavedLyricQuote(
    val songUid: String,
    val albumUid: String,
    val songTitle: String,
    val speakerName: String,
    val timeMs: Long,
    val text: String,
    val savedAtMs: Long,
) {
    val id: String
        get() = "$songUid@$timeMs"
}

@Singleton
class LyricQuoteStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val storageFile: File
        get() = File(context.filesDir, FILE_NAME)

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false

    private val _quotes = MutableStateFlow<Map<String, SavedLyricQuote>>(emptyMap())
    val quotes: StateFlow<Map<String, SavedLyricQuote>> = _quotes.asStateFlow()

    init {
        scope.launch { mutex.withLock { ensureLoaded() } }
    }

    fun isSaved(songUid: String, timeMs: Long): Boolean =
        _quotes.value.containsKey("$songUid@$timeMs")

    /** 切换当前台词的收藏状态；返回 true 表示已收藏，false 表示已取消收藏。 */
    suspend fun toggle(quote: SavedLyricQuote): Boolean =
        mutex.withLock {
            ensureLoaded()
            val next = LinkedHashMap(_quotes.value)
            val added =
                if (next.containsKey(quote.id)) {
                    next.remove(quote.id)
                    false
                } else {
                    next[quote.id] = quote
                    true
                }
            _quotes.value = next
            persist(next.values.toList())
            added
        }

    suspend fun reloadAfterRestore() =
        mutex.withLock {
            loaded = false
            _quotes.value = emptyMap()
            ensureLoaded()
        }

    private suspend fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val file = storageFile
        if (!file.exists()) return
        val parsed =
            withContext(Dispatchers.IO) {
                runCatching {
                        decodeQuotes(file.readText(StandardCharsets.UTF_8))
                    }
                    .onFailure { L.w(it, "Failed to read saved lyric quotes") }
                    .getOrNull()
            }
        if (parsed != null) {
            _quotes.value = parsed
        }
    }

    private suspend fun persist(items: List<SavedLyricQuote>) {
        withContext(Dispatchers.IO) {
            runCatching {
                    val content = encodeQuotes(items)
                    val target = storageFile
                    val tmp = File(target.parentFile, "$FILE_NAME.tmp")
                    tmp.writeText(content, StandardCharsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(content, StandardCharsets.UTF_8)
                        tmp.delete()
                    }
                }
                .onFailure { L.w(it, "Failed to persist saved lyric quotes") }
        }
    }

    companion object {
        const val FILE_NAME = "lyric_quotes.json"

        internal fun encodeQuotes(items: List<SavedLyricQuote>): String =
            buildString {
                append('[')
                items.forEachIndexed { index, q ->
                    if (index > 0) append(',')
                    append('{')
                    append(NdJson.quote("songUid")).append(':').append(NdJson.quote(q.songUid))
                    append(',')
                    append(NdJson.quote("albumUid")).append(':').append(NdJson.quote(q.albumUid))
                    append(',')
                    append(NdJson.quote("songTitle")).append(':').append(NdJson.quote(q.songTitle))
                    append(',')
                    append(NdJson.quote("speakerName")).append(':').append(NdJson.quote(q.speakerName))
                    append(',')
                    append(NdJson.quote("timeMs")).append(':').append(q.timeMs)
                    append(',')
                    append(NdJson.quote("text")).append(':').append(NdJson.quote(q.text))
                    append(',')
                    append(NdJson.quote("savedAtMs")).append(':').append(q.savedAtMs)
                    append('}')
                }
                append(']')
            }

        internal fun decodeQuotes(raw: String): LinkedHashMap<String, SavedLyricQuote>? =
            try {
                val arr =
                    NdJson.parseTyped(raw) as? List<*>
                        ?: throw IllegalStateException("Expected a JSON array")
                val map = LinkedHashMap<String, SavedLyricQuote>(arr.size)
                for (element in arr) {
                    val obj = element as? Map<*, *> ?: continue
                    val q =
                        SavedLyricQuote(
                            songUid = obj["songUid"] as? String ?: "",
                            albumUid = obj["albumUid"] as? String ?: "",
                            songTitle = obj["songTitle"] as? String ?: "",
                            speakerName = obj["speakerName"] as? String ?: "",
                            timeMs = optLong(obj, "timeMs"),
                            text = obj["text"] as? String ?: "",
                            savedAtMs = optLong(obj, "savedAtMs"),
                        )
                    if (q.songUid.isNotEmpty() && q.text.isNotEmpty()) {
                        map[q.id] = q
                    }
                }
                map
            } catch (e: Exception) {
                L.w(e, "Failed to read saved lyric quotes")
                null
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
