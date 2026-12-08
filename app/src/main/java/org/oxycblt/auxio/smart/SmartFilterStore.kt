/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmartFilterStore.kt is part of Auxio.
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
 
package org.oxycblt.auxio.smart

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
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

/** A named rule as it was saved. [id] is stable across edits; [filter.name] is the label shown. */
data class SavedSmartFilter(val id: String, val filter: SmartFilter, val updatedMs: Long)

/**
 * Named smart lists, stored as line-delimited JSON next to the other fork-side stores.
 *
 * Only the rule is written. The matching songs are recomputed from the live library every time the
 * page opens, so a list cannot go stale and does not grow with the library.
 */
@Singleton
class SmartFilterStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val storageFile: File
        get() = File(context.filesDir, FILE_NAME)

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false

    private val _filters = MutableStateFlow<List<SavedSmartFilter>>(emptyList())

    /** Every saved rule, ordered by name. */
    val filters: StateFlow<List<SavedSmartFilter>> = _filters.asStateFlow()

    init {
        scope.launch { mutex.withLock { ensureLoaded() } }
    }

    fun peek(id: String): SavedSmartFilter? = _filters.value.firstOrNull { it.id == id }

    /**
     * Store [filter] under [id], or under a fresh id when null. Returns what was written so the
     * caller can select the list it just created.
     */
    suspend fun save(id: String?, filter: SmartFilter): SavedSmartFilter =
        mutex.withLock {
            ensureLoaded()
            val saved =
                SavedSmartFilter(
                    id = id ?: UUID.randomUUID().toString(),
                    filter = filter.normalized(),
                    updatedMs = System.currentTimeMillis(),
                )
            _filters.value =
                (_filters.value.filterNot { it.id == saved.id } + saved).sortedWith(
                    compareBy { it.filter.name.lowercase() }
                )
            persist()
            saved
        }

    suspend fun delete(id: String) =
        mutex.withLock {
            ensureLoaded()
            _filters.value = _filters.value.filterNot { it.id == id }
            persist()
        }

    /** 备份恢复之后重读盘。理由同其他 NDJSON 存储：内存里是恢复前的表，而下一次保存会整表写回， 不重新读就会把刚恢复进来的智能列表顶掉。 */
    suspend fun reloadAfterRestore() =
        mutex.withLock {
            loaded = false
            _filters.value = emptyList()
            ensureLoaded()
        }

    private suspend fun ensureLoaded() {
        if (loaded) {
            return
        }
        loaded = true
        val file = storageFile
        if (!file.exists()) {
            return
        }
        _filters.value =
            withContext(Dispatchers.IO) {
                runCatching {
                        decodeSmartFilters(file.readText(StandardCharsets.UTF_8))
                            .sortedWith(compareBy { it.filter.name.lowercase() })
                    }
                    .onFailure { L.e(it, "Failed to read $FILE_NAME") }
                    .getOrDefault(emptyList())
            }
        L.d("Loaded ${_filters.value.size} smart filters")
    }

    private suspend fun persist() {
        val file = storageFile
        val content = encodeSmartFilters(_filters.value)
        withContext(Dispatchers.IO) {
            runCatching {
                    val temp = File(context.filesDir, "$FILE_NAME.tmp")
                    temp.writeText(content, StandardCharsets.UTF_8)
                    if (!temp.renameTo(file)) {
                        temp.copyTo(file, overwrite = true)
                        temp.delete()
                    }
                }
                .onFailure { L.e(it, "Failed to write $FILE_NAME") }
        }
    }

    internal companion object {
        const val FILE_NAME = "smart_filters.ndjson"
    }
}

private fun SmartFilter.normalized() =
    copy(
        name = name.trim(),
        query = query.trim(),
        circle = circle.trim(),
        cv = cv.trim(),
        series = series.trim(),
        minMinutes = minMinutes?.coerceAtLeast(0),
        maxMinutes = maxMinutes?.coerceAtLeast(0),
    )

/** Render the whole store as its line-delimited file body. Visible for testing. */
internal fun encodeSmartFilters(filters: Collection<SavedSmartFilter>): String {
    val sb = StringBuilder()
    sb.append('{')
        .append(field("t", NdJson.quote(REC_HEADER)))
        .append(',')
        .append(field("v", NdJson.quote(STORE_VERSION)))
        .append(',')
        .append(field("savedAt", NdJson.quote(System.currentTimeMillis().toString())))
        .append("}\n")
    for (saved in filters.sortedBy { it.filter.name }) {
        val filter = saved.filter
        sb.append('{')
            .append(field("t", NdJson.quote(REC_FILTER)))
            .append(',')
            .append(field("i", NdJson.quote(saved.id)))
            .append(',')
            .append(field("u", NdJson.quote(saved.updatedMs.toString())))
            .append(',')
            .append(field("n", NdJson.quote(filter.name)))
            .append(',')
            .append(field("q", NdJson.quote(filter.query)))
            .append(',')
            .append(field("r", NdJson.quote(filter.rating.id)))
            .append(',')
            .append(field("l", NdJson.quote(filter.listened.id)))
            .append(',')
            .append(field("w", NdJson.quote(filter.addedWindow.id)))
            .append(',')
            .append(field("d", NdJson.quote(if (filter.downloadedOnly) "1" else "0")))
            .append(',')
            .append(field("o", NdJson.quote(if (filter.onSaleOnly) "1" else "0")))
            .append(',')
            .append(field("c", NdJson.quote(filter.circle)))
            .append(',')
            .append(field("v", NdJson.quote(filter.cv)))
            .append(',')
            .append(field("s", NdJson.quote(filter.series)))
            .append(',')
            .append(field("a", NdJson.quote(filter.minMinutes?.toString().orEmpty())))
            .append(',')
            .append(field("b", NdJson.quote(filter.maxMinutes?.toString().orEmpty())))
            .append(',')
            .append(field("z", NdJson.quote(filter.sort.id)))
            .append("}\n")
    }
    return sb.toString()
}

/**
 * Read back [encodeSmartFilters]. One damaged line is skipped rather than failing every saved list;
 * a rule that no longer parses is not worth losing the rest of the collection over.
 */
internal fun decodeSmartFilters(text: String): List<SavedSmartFilter> {
    val out = ArrayList<SavedSmartFilter>()
    for (line in text.lineSequence()) {
        if (line.isBlank()) {
            continue
        }
        val record = runCatching { NdJson.parseObject(line) }.getOrNull() ?: continue
        if (record["t"] != REC_FILTER) {
            continue
        }
        val id = record["i"] as? String ?: continue
        if (id.isBlank()) {
            continue
        }
        val filter =
            SmartFilter(
                name = record["n"] as? String ?: "",
                query = record["q"] as? String ?: "",
                rating = SmartRating.fromId(record["r"] as? String),
                listened = SmartListened.fromId(record["l"] as? String),
                addedWindow = SmartAddedWindow.fromId(record["w"] as? String),
                downloadedOnly = record["d"] == "1",
                onSaleOnly = record["o"] == "1",
                circle = record["c"] as? String ?: "",
                cv = record["v"] as? String ?: "",
                series = record["s"] as? String ?: "",
                minMinutes = (record["a"] as? String)?.toIntOrNull(),
                maxMinutes = (record["b"] as? String)?.toIntOrNull(),
                sort = SmartSort.fromId(record["z"] as? String),
            )
        out +=
            SavedSmartFilter(
                id = id,
                filter = filter,
                updatedMs = (record["u"] as? String)?.toLongOrNull() ?: 0L,
            )
    }
    return out
}

private fun field(name: String, rawValue: String): String = NdJson.quote(name) + ":" + rawValue

private const val STORE_VERSION = "1"
private const val REC_HEADER = "h"
private const val REC_FILTER = "f"
