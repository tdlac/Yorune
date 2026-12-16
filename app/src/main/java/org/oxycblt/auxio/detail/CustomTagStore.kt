/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CustomTagStore.kt is part of Auxio.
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
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * 持久化用户为单曲或专辑自定义的流派与标签列表（支持本地与云盘内容，不依赖写回音频文件）。
 *
 * 未自定义过的条目在映射中不存在（返回 null），界面直接展示 DLsite / 音频标签默认流派；
 * 一旦用户添加、修改或删除，即以自定义列表覆盖展示，支持随时一键「恢复默认」。
 * 专辑级覆盖同时作为该专辑下曲目（没有曲目级覆盖时）的默认标签来源。
 */
@Singleton
class CustomTagStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val storageFile: File
        get() = File(context.filesDir, FILE_NAME)

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false

    private val _tags = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val tags: StateFlow<Map<String, List<String>>> = _tags.asStateFlow()

    init {
        scope.launch { mutex.withLock { ensureLoaded() } }
    }

    fun keyFor(song: Song): String = "s:${song.uid}"

    fun keyFor(album: Album): String = "a:${album.uid}"

    fun peekOverride(key: String): List<String>? = _tags.value[key]

    suspend fun setTags(key: String, tags: List<String>) =
        mutex.withLock {
            ensureLoaded()
            val cleaned = normalizeTags(tags)
            val next = HashMap(_tags.value)
            next[key] = cleaned
            _tags.value = next
            persist(next)
        }

    suspend fun clearOverride(key: String) =
        mutex.withLock {
            ensureLoaded()
            if (!_tags.value.containsKey(key)) return@withLock
            val next = HashMap(_tags.value)
            next.remove(key)
            _tags.value = next
            persist(next)
        }

    private suspend fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val file = storageFile
        if (!file.exists()) return
        val parsed =
            withContext(Dispatchers.IO) {
                runCatching {
                        val raw = file.readText(StandardCharsets.UTF_8)
                        val obj = JSONObject(raw)
                        val result = HashMap<String, List<String>>()
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val arr = obj.optJSONArray(k) ?: continue
                            val list = ArrayList<String>(arr.length())
                            for (i in 0 until arr.length()) {
                                val v = arr.optString(i, "").trim()
                                if (v.isNotEmpty()) list.add(v)
                            }
                            result[k] = list.distinct()
                        }
                        result
                    }
                    .onFailure { L.w(it, "Failed to read custom tags") }
                    .getOrNull()
            }
        if (parsed != null) {
            _tags.value = parsed
        }
    }

    private suspend fun persist(map: Map<String, List<String>>) {
        withContext(Dispatchers.IO) {
            runCatching {
                    val obj = JSONObject()
                    for ((key, list) in map) {
                        val arr = JSONArray()
                        for (tag in list) arr.put(tag)
                        obj.put(key, arr)
                    }
                    val target = storageFile
                    val tmp = File(target.parentFile, "$FILE_NAME.tmp")
                    tmp.writeText(obj.toString(), StandardCharsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(obj.toString(), StandardCharsets.UTF_8)
                        tmp.delete()
                    }
                }
                .onFailure { L.w(it, "Failed to persist custom tags") }
        }
    }

    companion object {
        private const val FILE_NAME = "custom_tags.json"
        private val TAG_SPLIT = Regex("[,，、;；\\n\\r]+")

        fun parseInput(raw: String): List<String> = normalizeTags(TAG_SPLIT.split(raw))

        fun normalizeTags(tags: Iterable<String>): List<String> =
            tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}
