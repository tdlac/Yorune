/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SeriesRosterCache.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.doujin

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber as L

/**
 * 按 `series_id` 聚合的官方系列名册本地缓存与低频礼貌查询器。
 *
 * 直接调用 DLsite 官方结构化 JSON API（`api/=/product.json?title_id=...&limit=100&page=1`），
 * 1 次请求即可获取整套系列的精确 `workno`、`regist_date`、`image_main.url`、`translation_info`
 * 与 `language_editions`，完全基于结构化 `editionIds` 做跨语言精确折叠与归并，无需解析 HTML。
 *
 * 礼貌限流约束：
 * 1. 同系列下多张专辑共享同一份按 `series_id` 索引的名册，不修改云盘 `dlsite.json`；
 * 2. 全站单并发串行限流（相邻请求间隔 ≥ 3.5 秒），绝不并发轰炸 DLsite；
 * 3. 后台静默懒刷新仅对「缓存超过 14 天 + 最近 18 个月内有新作的活跃系列」生效，
 *    且受每日自动查询上限（8 个系列/天）保护；
 * 4. 手动点击「检查更新」不受日配额限制，但单系列带 10 分钟防连点冷却。
 */
@Singleton
class SeriesRosterCache @Inject constructor(@ApplicationContext private val context: Context) {

    data class Entry(
        val seriesId: String,
        val fetchedAtMs: Long,
        val works: List<DoujinSeriesWork>,
    )

    sealed interface RefreshResult {
        data class Updated(val works: List<DoujinSeriesWork>, val addedCount: Int) : RefreshResult
        data class UpToDate(val works: List<DoujinSeriesWork>) : RefreshResult
        data object Cooldown : RefreshResult
        data object Failed : RefreshResult
    }

    private val file = File(context.filesDir, FILE_NAME)
    private val http =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

    private val requestMutex = Mutex()
    private var lastRequestAtMs = 0L

    private val lock = Any()
    private var loaded = false
    private val entries = LinkedHashMap<String, Entry>()
    private var autoQuotaDay: String = ""
    private var autoQuotaUsed: Int = 0

    private fun ensureLoaded() {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            if (!file.exists()) return
            runCatching {
                    val root = JSONObject(file.readText())
                    if (root.optInt("v", 1) < CACHE_VERSION) {
                        // 旧版 HTML 缓存不含 editionIds 与发售日，直接跳过等待自然重拉
                        return@runCatching
                    }
                    autoQuotaDay = root.optString("auto_quota_day", "")
                    autoQuotaUsed = root.optInt("auto_quota_used", 0)
                    val obj = root.optJSONObject("entries") ?: return@runCatching
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val sid = keys.next().trim().uppercase()
                        val item = obj.optJSONObject(sid) ?: continue
                        val fetchedAt = item.optLong("fetched_at", 0L)
                        val arr = item.optJSONArray("works") ?: JSONArray()
                        val works = mutableListOf<DoujinSeriesWork>()
                        for (i in 0 until arr.length()) {
                            val w = arr.optJSONObject(i) ?: continue
                            val pid = w.optString("p").trim().uppercase()
                            if (pid.isEmpty()) continue
                            val edArr = w.optJSONArray("e")
                            val edList =
                                if (edArr != null) {
                                    (0 until edArr.length())
                                        .mapNotNull { edArr.optString(it).trim().uppercase().takeIf(String::isNotEmpty) }
                                        .distinct()
                                } else {
                                    emptyList()
                                }
                            works +=
                                DoujinSeriesWork(
                                    productId = pid,
                                    title = w.optString("t", ""),
                                    releaseDate = w.optString("r", ""),
                                    coverUrl = w.optString("c", ""),
                                    editionIds = edList,
                                )
                        }
                        if (sid.isNotEmpty() && works.isNotEmpty()) {
                            entries[sid] = Entry(sid, fetchedAt, works)
                        }
                    }
                }
                .onFailure { L.w(it, "Failed to load series roster cache") }
        }
    }

    private fun persistLocked() {
        runCatching {
                val root = JSONObject()
                root.put("v", CACHE_VERSION)
                root.put("auto_quota_day", autoQuotaDay)
                root.put("auto_quota_used", autoQuotaUsed)
                val mapObj = JSONObject()
                for ((sid, entry) in entries) {
                    val eObj = JSONObject()
                    eObj.put("fetched_at", entry.fetchedAtMs)
                    val arr = JSONArray()
                    for (w in entry.works) {
                        val wObj =
                            JSONObject()
                                .put("p", w.productId)
                                .put("t", w.title)
                                .put("r", w.releaseDate)
                                .put("c", w.coverUrl)
                        if (w.editionIds.isNotEmpty()) {
                            val eArr = JSONArray()
                            w.editionIds.forEach { eArr.put(it) }
                            wObj.put("e", eArr)
                        }
                        arr.put(wObj)
                    }
                    eObj.put("works", arr)
                    mapObj.put(sid, eObj)
                }
                root.put("entries", mapObj)
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString())
                    tmp.delete()
                }
            }
            .onFailure { L.w(it, "Failed to persist series roster cache") }
    }

    /**
     * 将 `dlsite.json` 中的基础名册与手机本地 JSON API 缓存名册合并：
     * - 缓存名册已按 `language_editions` 折叠为 1 作品 = 1 条目，并携带精确 `editionIds`；
     * - 若缓存条目与基础名册条目在 `editionIds` 上重叠，合并二者字段并补齐 `editionIds`、`releaseDate` 与 `coverUrl`。
     */
    fun mergeWorks(seriesId: String, baseWorks: List<DoujinSeriesWork>): List<DoujinSeriesWork> {
        val sid = seriesId.trim().uppercase()
        if (sid.isEmpty()) return baseWorks
        ensureLoaded()
        val cached = synchronized(lock) { entries[sid]?.works }.orEmpty()
        if (cached.isEmpty()) return baseWorks

        // 先按精确 ID / editionIds 建立索引：以官方 API 缓存名册的规范作品为骨架，把 baseWorks 里的本地信息合进去
        val result = mutableListOf<DoujinSeriesWork>()
        val idToIndex = HashMap<String, Int>()

        fun register(work: DoujinSeriesWork) {
            val allIds =
                (listOf(work.productId) + work.editionIds)
                    .map { it.trim().uppercase() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            val matchIdx = allIds.firstNotNullOfOrNull { idToIndex[it] }
            if (matchIdx == null) {
                val idx = result.size
                result += work.copy(productId = work.productId.trim().uppercase(), editionIds = allIds)
                for (id in allIds) idToIndex[id] = idx
            } else {
                val prev = result[matchIdx]
                val mergedEds = (prev.editionIds + allIds).distinct()
                result[matchIdx] =
                    prev.copy(
                        title = prev.title.ifBlank { work.title },
                        releaseDate = prev.releaseDate.ifBlank { work.releaseDate },
                        coverUrl = prev.coverUrl.ifBlank { work.coverUrl },
                        editionIds = mergedEds,
                    )
                for (id in mergedEds) idToIndex[id] = matchIdx
            }
        }

        // 先注册 API 缓存（每部作品都带完整 editionIds，且已按原版去重），再合并 dlsite.json 基础名册
        for (w in cached) register(w)
        for (w in baseWorks) register(w)
        return result
    }

    /** 判断该系列是否满足「14 天 TTL + 最近 18 个月活跃 + 未超当日自动配额」的后台静默刷新条件。 */
    fun shouldAutoRefresh(seriesId: String, latestReleaseDate: String): Boolean {
        val sid = seriesId.trim().uppercase()
        if (!SERIES_ID_SHAPE.matches(sid)) return false
        if (!isRecentlyActive(latestReleaseDate)) return false
        ensureLoaded()
        val now = System.currentTimeMillis()
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        return synchronized(lock) {
            val usedToday = if (autoQuotaDay == today) autoQuotaUsed else 0
            if (usedToday >= DAILY_AUTO_REFRESH_LIMIT) return@synchronized false
            val cached = entries[sid]
            cached == null || (now - cached.fetchedAtMs) >= AUTO_REFRESH_TTL_MS
        }
    }

    private fun isRecentlyActive(latestReleaseDate: String): Boolean {
        val clean = latestReleaseDate.trim().take(10)
        if (clean.length < 10) return false
        val parsed = runCatching { LocalDate.parse(clean, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull()
            ?: return false
        val days = ChronoUnit.DAYS.between(parsed, LocalDate.now())
        return days in -30..ACTIVE_WINDOW_DAYS
    }

    /**
     * 刷新指定 `seriesId` 的官方系列名册。
     *
     * @param force true 表示用户手动点击或追更任务触发（10 分钟冷却，不消耗每日静默配额）；
     *   false 表示详情页自动静默懒刷新（14 天 TTL，消耗每日静默配额）。
     */
    suspend fun refreshSeries(
        seriesId: String,
        existingIds: Set<String> = emptySet(),
        force: Boolean = false,
    ): RefreshResult =
        withContext(Dispatchers.IO) {
            val sid = seriesId.trim().uppercase()
            if (!SERIES_ID_SHAPE.matches(sid)) return@withContext RefreshResult.Failed
            ensureLoaded()
            val now = System.currentTimeMillis()
            val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

            val skipCooldown =
                synchronized(lock) {
                    val prev = entries[sid]
                    if (force) {
                        prev != null && (now - prev.fetchedAtMs) < MANUAL_COOLDOWN_MS
                    } else {
                        val usedToday = if (autoQuotaDay == today) autoQuotaUsed else 0
                        usedToday >= DAILY_AUTO_REFRESH_LIMIT ||
                            (prev != null && (now - prev.fetchedAtMs) < AUTO_REFRESH_TTL_MS)
                    }
                }
            if (skipCooldown) return@withContext RefreshResult.Cooldown

            val fetched =
                requestMutex.withLock {
                    val wait = MIN_REQUEST_INTERVAL_MS - (System.currentTimeMillis() - lastRequestAtMs)
                    if (wait > 0) delay(wait)
                    lastRequestAtMs = System.currentTimeMillis()
                    fetchSeriesWorksFromApi(sid)
                }
            if (fetched == null) return@withContext RefreshResult.Failed

            val normalizedExisting = existingIds.map { it.trim().uppercase() }.toSet()
            var addedCount = 0
            synchronized(lock) {
                val prevIds =
                    entries[sid]
                        ?.works
                        ?.flatMap { listOf(it.productId) + it.editionIds }
                        .orEmpty()
                        .toSet()
                val known = normalizedExisting + prevIds
                addedCount =
                    fetched.count { w ->
                        val wIds = (listOf(w.productId) + w.editionIds)
                        wIds.none { it in known }
                    }
                entries[sid] = Entry(sid, System.currentTimeMillis(), fetched)
                if (!force) {
                    if (autoQuotaDay != today) {
                        autoQuotaDay = today
                        autoQuotaUsed = 1
                    } else {
                        autoQuotaUsed++
                    }
                }
                if (entries.size > MAX_CACHED_SERIES) {
                    val oldestKey = entries.entries.minByOrNull { it.value.fetchedAtMs }?.key
                    if (oldestKey != null && oldestKey != sid) {
                        entries.remove(oldestKey)
                    }
                }
                persistLocked()
            }
            if (addedCount > 0) {
                RefreshResult.Updated(fetched, addedCount)
            } else {
                RefreshResult.UpToDate(fetched)
            }
        }

    /** 直接调用 DLsite 官方结构化 JSON API 拉取整套系列作品，并按 `language_editions` 精确去重。 */
    private fun fetchSeriesWorksFromApi(seriesId: String): List<DoujinSeriesWork>? {
        val sites = listOf("girls", "maniax")
        var anySuccess = false
        for (site in sites) {
            val url =
                "https://www.dlsite.com/$site/api/=/product.json?title_id=$seriesId&limit=100&page=1"
            val req =
                Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,ja;q=0.8")
                    .header("Cookie", "adultchecked=1")
                    .build()
            val body =
                runCatching {
                        http.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                anySuccess = true
                                resp.body?.string().orEmpty()
                            } else {
                                ""
                            }
                        }
                    }
                    .getOrDefault("")
            if (body.isBlank()) continue
            val parsed = parseProductsFromApiJson(body)
            if (parsed.isNotEmpty()) return parsed
        }
        return if (anySuccess) emptyList() else null
    }

    private data class RawApiWork(
        val productId: String,
        val title: String,
        val releaseDate: String,
        val coverUrl: String,
        val editionIds: List<String>,
        val isOriginal: Boolean,
        val isJapaneseOriginal: Boolean,
    )

    private fun parseProductsFromApiJson(body: String): List<DoujinSeriesWork> {
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
        val rawItems = mutableListOf<RawApiWork>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val pid = obj.optString("workno").ifBlank { obj.optString("product_id") }.trim().uppercase()
            if (pid.isEmpty()) continue
            val title = obj.optString("work_name").trim()
            val date = obj.optString("regist_date").trim().take(10)
            val rawImg = obj.optJSONObject("image_main")?.optString("url").orEmpty().trim()
            val coverUrl = if (rawImg.startsWith("//")) "https:$rawImg" else rawImg

            val edIds = LinkedHashSet<String>()
            edIds.add(pid)
            var jpnWorkno = ""
            val langEds = obj.opt("language_editions")
            fun readEditionObj(eObj: JSONObject) {
                val wno = eObj.optString("workno").trim().uppercase()
                if (wno.isNotEmpty()) {
                    edIds.add(wno)
                    if (eObj.optString("lang").equals("JPN", ignoreCase = true) && jpnWorkno.isEmpty()) {
                        jpnWorkno = wno
                    }
                }
            }
            when (langEds) {
                is JSONArray -> {
                    for (j in 0 until langEds.length()) {
                        langEds.optJSONObject(j)?.let(::readEditionObj)
                    }
                }
                is JSONObject -> {
                    val keys = langEds.keys()
                    while (keys.hasNext()) {
                        langEds.optJSONObject(keys.next())?.let(::readEditionObj)
                    }
                }
            }

            val trans = obj.optJSONObject("translation_info")
            val origWorkno = trans?.optString("original_workno").orEmpty().trim().uppercase()
            if (origWorkno.isNotEmpty()) edIds.add(origWorkno)
            val parentWorkno = trans?.optString("parent_workno").orEmpty().trim().uppercase()
            if (parentWorkno.isNotEmpty()) edIds.add(parentWorkno)
            trans?.optJSONArray("child_worknos")?.let { children ->
                for (j in 0 until children.length()) {
                    children.optString(j).trim().uppercase().takeIf { it.isNotEmpty() }?.let { edIds.add(it) }
                }
            }

            val isOrig = trans?.optBoolean("is_original", true) ?: true
            val lang = trans?.optString("lang").orEmpty().trim()
            val isJpnOrig =
                (jpnWorkno.isNotEmpty() && pid == jpnWorkno) ||
                    (isOrig && lang.isEmpty() && jpnWorkno.isEmpty())

            rawItems +=
                RawApiWork(
                    productId = pid,
                    title = title,
                    releaseDate = date,
                    coverUrl = coverUrl,
                    editionIds = edIds.toList(),
                    isOriginal = isOrig && lang.isEmpty(),
                    isJapaneseOriginal = isJpnOrig,
                )
        }

        // 按 language_editions 等价类将同一部作品的多语言条目折叠为 1 条（优先保留日文原版）
        val groups = mutableListOf<MutableList<RawApiWork>>()
        val idToGroup = HashMap<String, Int>()
        for (item in rawItems) {
            val groupIdx = item.editionIds.firstNotNullOfOrNull { idToGroup[it] }
            if (groupIdx == null) {
                val idx = groups.size
                groups += mutableListOf(item)
                for (id in item.editionIds) idToGroup[id] = idx
            } else {
                groups[groupIdx] += item
                for (id in item.editionIds) idToGroup[id] = groupIdx
            }
        }

        return groups.map { members ->
            val best =
                members.firstOrNull { it.isJapaneseOriginal }
                    ?: members.firstOrNull { it.isOriginal }
                    ?: members.first()
            val allEds = members.flatMap { it.editionIds }.distinct()
            DoujinSeriesWork(
                productId = best.productId,
                title = best.title,
                releaseDate = best.releaseDate.ifBlank { members.firstNotNullOfOrNull { it.releaseDate.takeIf(String::isNotBlank) }.orEmpty() },
                coverUrl = best.coverUrl.ifBlank { members.firstNotNullOfOrNull { it.coverUrl.takeIf(String::isNotBlank) }.orEmpty() },
                editionIds = allEds,
            )
        }
    }

    companion object {
        private const val FILE_NAME = "series_roster_cache.json"
        private const val CACHE_VERSION = 2
        private const val MAX_CACHED_SERIES = 200
        private const val DAILY_AUTO_REFRESH_LIMIT = 8
        private const val ACTIVE_WINDOW_DAYS = 540L
        private val AUTO_REFRESH_TTL_MS = TimeUnit.DAYS.toMillis(14)
        private val MANUAL_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(10)
        private const val MIN_REQUEST_INTERVAL_MS = 3_500L
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val SERIES_ID_SHAPE = Regex("^SRI\\d{6,}$", RegexOption.IGNORE_CASE)
    }
}
