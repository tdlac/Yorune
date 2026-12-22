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
import org.oxycblt.auxio.webdav.NdJson
import timber.log.Timber as L

/**
 * 按 `series_id` 聚合的官方系列名册本地缓存与低频礼貌查询器。
 *
 * 直接调用 DLsite 官方结构化 JSON API（`api/=/product.json?title_id=...&limit=100&page=N`），
 * 获取整套系列的精确 `workno`、`regist_date`、`image_main.url`、`translation_info` 与
 * `language_editions`，使用并查集做跨语言等价类合并归一并优先保留日文原版。
 *
 * 礼貌限流约束：
 * 1. 同系列下多张专辑共享同一份按 `series_id` 索引的名册，不修改云盘 `dlsite.json`；
 * 2. 全站单并发串行限流（相邻请求间隔 ≥ 3.5 秒），绝不并发轰炸 DLsite；
 * 3. 后台静默懒刷新仅对「无 v4 缓存」或「缓存超过 14 天 + 最近 18 个月内有新作的活跃系列」生效，
 *    首次缺缓存走独立首拉配额（30 个系列/天），常规巡检配额为 8 个系列/天，两者互不挤占；
 * 4. 手动点击「检查更新」不受日配额限制，但单系列带 10 分钟防连点冷却。
 */
@Singleton
class SeriesRosterCache @Inject constructor(@ApplicationContext private val context: Context) {

    data class Entry(
        val seriesId: String,
        val fetchedAtMs: Long,
        val works: List<DoujinSeriesWork>,
        val excludedIds: Set<String> = emptySet(),
    )

    internal data class CollapsedSeriesRoster(
        val works: List<DoujinSeriesWork>,
        val excludedIds: Set<String> = emptySet(),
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
    private var initialQuotaDay: String = ""
    private var initialQuotaUsed: Int = 0

    /** 备份恢复后重新从磁盘读取系列名册缓存。 */
    fun reloadAfterRestore() {
        synchronized(lock) {
            entries.clear()
            autoQuotaDay = ""
            autoQuotaUsed = 0
            initialQuotaDay = ""
            initialQuotaUsed = 0
            loaded = false
            ensureLoaded()
        }
    }

    private fun ensureLoaded() {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            if (!file.exists()) return
            runCatching {
                    val root = JSONObject(file.readText())
                    if (root.optInt("v", 1) < CACHE_VERSION) {
                        // v1/v2 缓存可能缺失 editionIds 或受历史 null 字符串 / 逗号语言串影响，自然失效重拉
                        return@runCatching
                    }
                    autoQuotaDay = root.optCleanString("auto_quota_day")
                    autoQuotaUsed = root.optInt("auto_quota_used", 0)
                    initialQuotaDay = root.optCleanString("initial_quota_day")
                    initialQuotaUsed = root.optInt("initial_quota_used", 0)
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
                            val pid = normalizeWorkId(w.optCleanString("p")) ?: continue
                            val edArr = w.optJSONArray("e")
                            val edList =
                                if (edArr != null) {
                                    (0 until edArr.length())
                                        .mapNotNull { idx ->
                                            if (edArr.isNull(idx)) null
                                            else normalizeWorkId(edArr.optString(idx, ""))
                                        }
                                        .distinct()
                                } else {
                                    emptyList()
                                }
                            works +=
                                DoujinSeriesWork(
                                    productId = pid,
                                    title = w.optCleanString("t"),
                                    releaseDate = w.optCleanString("r"),
                                    coverUrl = w.optCleanString("c"),
                                    editionIds = (listOf(pid) + edList).distinct(),
                                )
                        }
                        val exArr = item.optJSONArray("x")
                        val excludedIds =
                            if (exArr != null) {
                                (0 until exArr.length())
                                    .mapNotNull { idx ->
                                        if (exArr.isNull(idx)) null
                                        else normalizeWorkId(exArr.optString(idx, ""))
                                    }
                                    .toSet()
                            } else {
                                emptySet()
                            }
                        if (sid.isNotEmpty() && (works.isNotEmpty() || excludedIds.isNotEmpty())) {
                            entries[sid] = Entry(sid, fetchedAt, works, excludedIds)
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
                root.put("initial_quota_day", initialQuotaDay)
                root.put("initial_quota_used", initialQuotaUsed)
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
                    if (entry.excludedIds.isNotEmpty()) {
                        val xArr = JSONArray()
                        entry.excludedIds.forEach { xArr.put(it) }
                        eObj.put("x", xArr)
                    }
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
     * - 使用并查集做完整传递闭包归并；
     * - 合并后优先保留日文原版作为规范代表条目，并集补齐 `editionIds`、`releaseDate` 与 `coverUrl`。
     */
    fun mergeWorks(seriesId: String, baseWorks: List<DoujinSeriesWork>): List<DoujinSeriesWork> {
        val sid = seriesId.trim().uppercase()
        if (sid.isEmpty()) return mergeWorkLists(emptyList(), baseWorks)
        ensureLoaded()
        val entry = synchronized(lock) { entries[sid] }
        return mergeWorkLists(
            cachedWorks = entry?.works.orEmpty(),
            baseWorks = baseWorks,
            excludedIds = entry?.excludedIds.orEmpty(),
        )
    }

    /** 判断该系列是否满足后台静默刷新条件（首次无 v4 缓存走首拉配额，后续按 14 天 TTL + 活跃窗口维护）。 */
    fun shouldAutoRefresh(seriesId: String, latestReleaseDate: String): Boolean {
        val sid = seriesId.trim().uppercase()
        if (!SERIES_ID_SHAPE.matches(sid)) return false
        ensureLoaded()
        val now = System.currentTimeMillis()
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        return synchronized(lock) {
            val cached = entries[sid]
            if (cached == null) {
                // v4 首次升级缺缓存：走独立首拉配额，不挤占常规 14 天巡检的 8 个/天
                val usedToday = if (initialQuotaDay == today) initialQuotaUsed else 0
                usedToday < DAILY_INITIAL_REFRESH_LIMIT
            } else {
                val usedToday = if (autoQuotaDay == today) autoQuotaUsed else 0
                if (usedToday >= DAILY_AUTO_REFRESH_LIMIT) return@synchronized false
                isRecentlyActive(latestReleaseDate) && (now - cached.fetchedAtMs) >= AUTO_REFRESH_TTL_MS
            }
        }
    }

    /** 是否存在当前 v4 版本、可直接使用的该系列缓存；供详情页决定是否提示用户点「检查更新」。 */
    fun hasFreshCache(seriesId: String): Boolean {
        val sid = seriesId.trim().uppercase()
        if (!SERIES_ID_SHAPE.matches(sid)) return false
        ensureLoaded()
        // ensureLoaded 会丢弃低于 CACHE_VERSION 的旧缓存，因此 entries 中的条目均为 v4。
        return synchronized(lock) { entries[sid] != null }
    }

    private fun isRecentlyActive(latestReleaseDate: String): Boolean {
        val clean = latestReleaseDate.trim().take(10)
        if (clean.length < 10) return false
        val parsed =
            runCatching { LocalDate.parse(clean, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull()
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
                        val quotaExceeded =
                            if (prev == null) {
                                val usedToday = if (initialQuotaDay == today) initialQuotaUsed else 0
                                usedToday >= DAILY_INITIAL_REFRESH_LIMIT
                            } else {
                                val usedToday = if (autoQuotaDay == today) autoQuotaUsed else 0
                                usedToday >= DAILY_AUTO_REFRESH_LIMIT
                            }
                        quotaExceeded ||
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

            val normalizedExisting = existingIds.mapNotNull(::normalizeWorkId).toSet()
            var addedCount = 0
            synchronized(lock) {
                val prevEntry = entries[sid]
                val isInitialPull = prevEntry == null
                val prevIds =
                    prevEntry
                        ?.works
                        ?.flatMap { listOf(it.productId) + it.editionIds }
                        .orEmpty()
                        .mapNotNull(::normalizeWorkId)
                        .toSet()
                val known = normalizedExisting + prevIds
                addedCount =
                    fetched.works.count { w ->
                        val wIds = (listOf(w.productId) + w.editionIds).mapNotNull(::normalizeWorkId)
                        wIds.isNotEmpty() && wIds.none { it in known }
                    }
                entries[sid] = Entry(sid, System.currentTimeMillis(), fetched.works, fetched.excludedIds)
                if (!force) {
                    if (isInitialPull) {
                        if (initialQuotaDay != today) {
                            initialQuotaDay = today
                            initialQuotaUsed = 1
                        } else {
                            initialQuotaUsed++
                        }
                    } else {
                        if (autoQuotaDay != today) {
                            autoQuotaDay = today
                            autoQuotaUsed = 1
                        } else {
                            autoQuotaUsed++
                        }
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
                RefreshResult.Updated(fetched.works, addedCount)
            } else {
                RefreshResult.UpToDate(fetched.works)
            }
        }

    /** 直接调用 DLsite 官方结构化 JSON API 拉取整套系列作品，跨分区跨页统一按多语言与版本等价类归一，并过滤纯非音声作品。 */
    private suspend fun fetchSeriesWorksFromApi(seriesId: String): CollapsedSeriesRoster? {
        // 正篇常在 girls / maniax，前传与全年龄番外、免费广播剧可能挂在 home，三个分区取并集。
        val sites = listOf("girls", "home", "maniax")
        var anySuccess = false
        val allRawItems = mutableListOf<RawApiWork>()
        for (site in sites) {
            var page = 1
            while (page <= MAX_PAGES_PER_SITE) {
                if (page > 1) delay(PAGE_INTERVAL_MS)
                val url =
                    "https://www.dlsite.com/$site/api/=/product.json?title_id=$seriesId&limit=$API_PAGE_LIMIT&page=$page"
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
                if (body.isBlank()) break
                val pageRaw = parseRawItemsFromApiJson(body)
                if (pageRaw.isEmpty()) break
                allRawItems += pageRaw
                if (pageRaw.size < API_PAGE_LIMIT) break
                page++
            }
        }
        val collapsed = collapseRawApiWorksWithExclusions(allRawItems)
        return when {
            collapsed.works.isNotEmpty() || collapsed.excludedIds.isNotEmpty() -> collapsed
            anySuccess -> CollapsedSeriesRoster(emptyList(), emptySet())
            else -> null
        }
    }

    internal data class RawApiWork(
        val productId: String,
        val title: String,
        val releaseDate: String,
        val coverUrl: String,
        val editionIds: List<String>,
        val editionGroupId: String,
        val ownDisplayOrder: Int,
        val ownPrimaryLang: String,
        val isOriginal: Boolean,
        val isJapaneseOriginal: Boolean,
        val workType: String = "",
        val hasAudioContent: Boolean = true,
        val hasEditionTierMarker: Boolean = false,
        val isDeluxeEdition: Boolean = false,
        val editionBaseTitleKey: String = "",
    )

    companion object {
        const val FILE_NAME = "series_roster_cache.json"
        private const val CACHE_VERSION = 4
        private const val MAX_CACHED_SERIES = 200
        private const val DAILY_AUTO_REFRESH_LIMIT = 8
        /** v4 首次升级时缺缓存系列的每日首拉上限，与常规巡检配额互不挤占。 */
        private const val DAILY_INITIAL_REFRESH_LIMIT = 30
        private const val ACTIVE_WINDOW_DAYS = 540L
        private const val API_PAGE_LIMIT = 100
        private const val MAX_PAGES_PER_SITE = 5
        private const val PAGE_INTERVAL_MS = 1_200L
        private val AUTO_REFRESH_TTL_MS = TimeUnit.DAYS.toMillis(14)
        private val MANUAL_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(10)
        private const val MIN_REQUEST_INTERVAL_MS = 3_500L
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val SERIES_ID_SHAPE = Regex("^SRI\\d{6,}$", RegexOption.IGNORE_CASE)
        private val WORK_ID_SHAPE = Regex("^(?:RJ|BJ|VJ|RE)\\d{6,}$", RegexOption.IGNORE_CASE)
        private val WORK_NUM_REGEX = Regex("\\d+")
        private val AUDIO_PRIMARY_WORK_TYPES = setOf("SOU", "MUS")
        private val AUDIO_BONUS_TITLE_REGEX =
            Regex(
                "(?:音声特典|ボイス特典|音频特典|语音特典|特典音声|特典ボイス|ミニドラマ|ドラマCD|バイノーラル|ASMR)",
                RegexOption.IGNORE_CASE,
            )
        private val EDITION_TIER_BRACKET_REGEX =
            Regex(
                "[【\\[（(][^】\\]）)]{0,24}(?:豪華版|豪华版|通常版|普通版|特装版|限定版|完全版|再録版|リマスター版|新装版|愛蔵版|合本版|完整版|重制版|精装版|DX版|デラックス版|音声特典付き|带音频特典|特典付き|特典版|ボーナストラック付き)[^】\\]）)]{0,12}[】\\]）)]",
                RegexOption.IGNORE_CASE,
            )
        private val EDITION_TIER_TAIL_REGEX =
            Regex(
                "(?:\\s*[-～~・/／]?\\s*)(?:音声特典付き豪華版|带音频特典豪华版|豪華版|豪华版|通常版|普通版|特装版|限定版|完全版|再録版|リマスター版|新装版|愛蔵版|合本版|完整版|重制版|精装版|DX版|デラックス版)$",
                RegexOption.IGNORE_CASE,
            )
        private val DELUXE_EDITION_MARKER =
            Regex(
                "(?:豪華版|豪华版|特装版|完全版|再録版|リマスター版|新装版|愛蔵版|合本版|完整版|重制版|精装版|DX版|デラックス版|音声特典|带音频特典|特典付き|特典版)",
                RegexOption.IGNORE_CASE,
            )
        /** DLsite 常见合集/总集篇/套装词；英文词用单词边界，避免命中 Package/Collective 等普通词。 */
        private val COMPILATION_BUNDLE_REGEX =
            Regex(
                "(?:総集編|総集版|コンプリート|パック|バンドル|まとめ|全巻|全集|合集|套装|大合集|セット)" +
                    "|\\b(?:Complete|Collection|Bundle|Pack|BOX)\\b",
                RegexOption.IGNORE_CASE,
            )
        /** 这些词虽含「セット」字样，但均为普通词而非套装，匹配前先剔除。 */
        private val BUNDLE_FALSE_POSITIVE_REGEX =
            Regex("(?:リセット|カセット|プリセット)", RegexOption.IGNORE_CASE)

        internal data class EditionTierInfo(
            val hasMarker: Boolean,
            val isDeluxe: Boolean,
            val baseTitleKey: String,
        )

        /**
         * 判断作品是否含音频内容：
         * - `SOU`（音声/ASMR）与 `MUS`（音乐）直接保留；
         * - 漫画（`MNG`）等跨媒介作品仅当带 DLsite `#SND#` 音声标记或标题含明确音声特典标识时保留；
         * - 纯漫画/CG/小说/游戏（无音频）返回 `false`。
         */
        internal fun hasAudioContent(workType: String, options: String, title: String): Boolean {
            val cleanType = workType.trim().uppercase()
            if (cleanType.isEmpty() || cleanType in AUDIO_PRIMARY_WORK_TYPES) return true
            if (
                options.split('#', ',', ' ')
                    .any { it.trim().equals("SND", ignoreCase = true) }
            ) {
                return true
            }
            return AUDIO_BONUS_TITLE_REGEX.containsMatchIn(title)
        }

        /** 剥离显式的「豪华版/通常版/音声特典付き豪華版」等版本层级括号与后缀，提取用于版本归并的核心标题键。 */
        internal fun analyzeEditionTier(title: String): EditionTierInfo {
            val trimmed = title.trim()
            if (trimmed.isEmpty()) return EditionTierInfo(false, false, "")
            val strippedBracket = EDITION_TIER_BRACKET_REGEX.replace(trimmed, " ").trim()
            val stripped = EDITION_TIER_TAIL_REGEX.replace(strippedBracket, "").trim()
            val hasMarker = stripped != trimmed
            val isDeluxe = hasMarker && DELUXE_EDITION_MARKER.containsMatchIn(trimmed)
            val baseKey = SeriesResolver.canonicalTitleKey(stripped.ifEmpty { trimmed })
            return EditionTierInfo(
                hasMarker = hasMarker,
                isDeluxe = isDeluxe,
                baseTitleKey = baseKey,
            )
        }

        /**
         * 判断标题是否为 DLsite 常见的合集/总集篇/套装（総集編、コンプリートBOX、1～3巻セット 等）。
         * 先剔除「リセット/カセット/プリセット」避免「セット」误命中，英文词仅按完整单词匹配；
         * 普通正篇卷号（第1弾、Vol.2 等）不含合集词时返回 false。
         */
        internal fun isCompilationBundleTitle(title: String): Boolean {
            val clean = title.trim()
            if (clean.isEmpty()) return false
            val withoutFalsePositives = BUNDLE_FALSE_POSITIVE_REGEX.replace(clean, " ")
            return COMPILATION_BUNDLE_REGEX.containsMatchIn(withoutFalsePositives)
        }

        private fun JSONObject.optCleanString(key: String): String {
            if (isNull(key)) return ""
            val v = optString(key, "").trim()
            return if (v.equals("null", ignoreCase = true)) "" else v
        }

        internal fun normalizeWorkId(raw: String?): String? {
            val clean = raw?.trim()?.uppercase().orEmpty()
            return clean.takeIf { WORK_ID_SHAPE.matches(it) }
        }

        /**
         * 判断 `language_editions` 单条记录是否指向日文原版。
         *
         * 实测 DLsite 会给附带简中字幕的日文原版标 `lang="JPN,CHI_HANS"`、`label="日本語"`（如 RJ01426406），
         * 而对应的官方简中版标 `lang="CHI_HANS,JPN"`、`label="簡体中文"`（如 RJ01443579）。
         * 因此不能用 `lang == "JPN"` 精确等值判断，也不能用 `contains("JPN")`，
         * 必须认准 `label` 为日本語/Japanese/日文，或逗号分隔的首语言等于 `JPN`。
         */
        internal fun isJapaneseLanguageEdition(label: String, lang: String): Boolean {
            val cleanLabel = label.trim()
            if (
                cleanLabel == "日本語" ||
                    cleanLabel == "日文" ||
                    cleanLabel.equals("Japanese", ignoreCase = true)
            ) {
                return true
            }
            val primaryLang = primaryLanguageCode(lang)
            return primaryLang == "JPN"
        }

        internal fun primaryLanguageCode(lang: String): String =
            lang.split(',', ';', ' ', '/')
                .map { it.trim().uppercase() }
                .firstOrNull { it.isNotEmpty() && it != "NULL" }
                .orEmpty()

        private fun containsJapaneseKana(text: String): Boolean =
            text.any { it in '\u3040'..'\u309F' || it in '\u30A0'..'\u30FF' }

        private fun workIdNumericOrder(workId: String): Long =
            WORK_NUM_REGEX.find(workId)?.value?.toLongOrNull() ?: Long.MAX_VALUE

        /** 解析单个 `product.json` JSON 响应并折叠多语言版本（纯函数，可直接 JVM 单测）。 */
        internal fun parseProductsFromApiJson(body: String): List<DoujinSeriesWork> =
            collapseRawApiWorks(parseRawItemsFromApiJson(body))

        internal fun parseRawItemsFromApiJson(body: String): List<RawApiWork> {
            val parsed = runCatching { NdJson.parse(body) }.getOrNull() ?: return emptyList()
            val list =
                when (parsed) {
                    is List<*> -> parsed
                    is Map<*, *> ->
                        (parsed["product"] ?: parsed["results"] ?: parsed["data"] ?: parsed["work_list"])
                            as? List<*> ?: listOf(parsed)
                    else -> emptyList<Any?>()
                }
            val rawItems = mutableListOf<RawApiWork>()
            for (entry in list) {
                val obj = entry as? Map<*, *> ?: continue
                val pid =
                    normalizeWorkId(jsonText(obj["workno"]).ifBlank { jsonText(obj["product_id"]) })
                        ?: continue
                val title = jsonText(obj["work_name"]).ifBlank { jsonText(obj["product_name"]) }.trim()
                val date = jsonText(obj["regist_date"]).trim().take(10)
                val imgMain = obj["image_main"] as? Map<*, *>
                val rawImg = jsonText(imgMain?.get("url")).trim()
                val coverUrl = if (rawImg.startsWith("//")) "https:$rawImg" else rawImg

                val edIds = LinkedHashSet<String>()
                edIds.add(pid)
                var jpnWorkno = ""
                var editionGroupId = ""
                var ownDisplayOrder = Int.MAX_VALUE
                var ownPrimaryLang = ""
                var ownIsJpnLabel = false

                for (eMap in DlsiteFetcher.editionList(obj["language_editions"])) {
                    val wno =
                        normalizeWorkId(jsonText(eMap["workno"]).ifBlank { jsonText(eMap["product_id"]) })
                            ?: continue
                    edIds.add(wno)
                    val label = jsonText(eMap["label"]).trim()
                    val lang = jsonText(eMap["lang"]).trim()
                    val edIdNum = jsonText(eMap["edition_id"]).trim()
                    if (editionGroupId.isEmpty() && edIdNum.isNotEmpty() && edIdNum != "0") {
                        editionGroupId = edIdNum
                    }
                    val order = jsonInt(eMap["display_order"]) ?: Int.MAX_VALUE
                    val isJpn = isJapaneseLanguageEdition(label, lang)
                    if (isJpn && jpnWorkno.isEmpty()) {
                        jpnWorkno = wno
                    }
                    if (wno == pid) {
                        ownDisplayOrder = order
                        ownPrimaryLang = primaryLanguageCode(lang)
                        ownIsJpnLabel = isJpn
                    }
                }

                val trans = obj["translation_info"] as? Map<*, *>
                normalizeWorkId(jsonText(trans?.get("original_workno")))?.let { edIds.add(it) }
                normalizeWorkId(jsonText(trans?.get("parent_workno")))?.let { edIds.add(it) }
                (trans?.get("child_worknos") as? List<*>)?.forEach { child ->
                    normalizeWorkId(jsonText(child))?.let { edIds.add(it) }
                }

                val isOrigFlag = trans?.get("is_original") != false
                val transLang = primaryLanguageCode(jsonText(trans?.get("lang")))
                val isOrig = isOrigFlag && transLang.isEmpty()
                val isJpnOrig =
                    when {
                        jpnWorkno.isNotEmpty() -> pid == jpnWorkno
                        ownIsJpnLabel || ownPrimaryLang == "JPN" -> true
                        ownPrimaryLang.isNotEmpty() -> false
                        else -> isOrig && !SeriesResolver.isForeignEditionTitle(title)
                    }
                val workType = jsonText(obj["work_type"]).trim().uppercase()
                val options = jsonText(obj["options"]).trim()
                val audioCapable = hasAudioContent(workType, options, title)
                val tierInfo = analyzeEditionTier(title)

                rawItems +=
                    RawApiWork(
                        productId = pid,
                        title = title,
                        releaseDate = date,
                        coverUrl = coverUrl,
                        editionIds = edIds.toList(),
                        editionGroupId = editionGroupId,
                        ownDisplayOrder = ownDisplayOrder,
                        ownPrimaryLang = ownPrimaryLang,
                        isOriginal = isOrig,
                        isJapaneseOriginal = isJpnOrig,
                        workType = workType,
                        hasAudioContent = audioCapable,
                        hasEditionTierMarker = tierInfo.hasMarker,
                        isDeluxeEdition = tierInfo.isDeluxe,
                        editionBaseTitleKey = tierInfo.baseTitleKey,
                    )
            }
            return rawItems
        }

        /** 使用并查集将同作品的所有语言版本、跨分区重复项与同日豪华/普通版合并归一，过滤纯非音声作品并优先保留日文原版。 */
        internal fun collapseRawApiWorks(rawItems: List<RawApiWork>): List<DoujinSeriesWork> =
            collapseRawApiWorksWithExclusions(rawItems).works

        internal fun collapseRawApiWorksWithExclusions(rawItems: List<RawApiWork>): CollapsedSeriesRoster {
            if (rawItems.isEmpty()) return CollapsedSeriesRoster(emptyList(), emptySet())
            val n = rawItems.size
            val parent = IntArray(n) { it }
            fun find(x: Int): Int {
                var cur = x
                while (parent[cur] != cur) {
                    parent[cur] = parent[parent[cur]]
                    cur = parent[cur]
                }
                return cur
            }
            fun union(a: Int, b: Int) {
                val ra = find(a)
                val rb = find(b)
                if (ra != rb) parent[rb] = ra
            }

            val idOwner = HashMap<String, Int>()
            val edGroupOwner = HashMap<String, Int>()
            val tierGroups = LinkedHashMap<String, MutableList<Int>>()
            val crossDateTierGroups = LinkedHashMap<String, MutableList<Int>>()
            for (i in 0 until n) {
                val item = rawItems[i]
                for (id in item.editionIds) {
                    val prev = idOwner[id]
                    if (prev == null) idOwner[id] = i else union(prev, i)
                }
                if (item.editionGroupId.isNotEmpty()) {
                    val prev = edGroupOwner[item.editionGroupId]
                    if (prev == null) edGroupOwner[item.editionGroupId] = i else union(prev, i)
                }
                val baseKey =
                    item.editionBaseTitleKey.ifEmpty { analyzeEditionTier(item.title).baseTitleKey }
                if (item.releaseDate.isNotEmpty() && baseKey.length >= 4) {
                    val tierKey = "${item.releaseDate}|${item.workType}|$baseKey"
                    tierGroups.getOrPut(tierKey) { mutableListOf() }.add(i)
                }
                // 跨日期版本归并：核心词更长（>=6）才启用，避免短标题误合并
                if (baseKey.length >= 6) {
                    val crossDateKey = "${item.workType}|$baseKey"
                    crossDateTierGroups.getOrPut(crossDateKey) { mutableListOf() }.add(i)
                }
            }
            // 同发售日、同媒介且核心标题一致、且至少一方显式标注「豪华版/通常版/音声特典版」时归并为同一作品
            for (indices in tierGroups.values) {
                if (indices.size < 2) continue
                val hasTierVariant =
                    indices.any { idx ->
                        val item = rawItems[idx]
                        item.hasEditionTierMarker || analyzeEditionTier(item.title).hasMarker
                    }
                if (!hasTierVariant) continue
                val first = indices[0]
                for (k in 1 until indices.size) {
                    union(first, indices[k])
                }
            }
            // 跨日期版本归并（完全版/再録版/リマスター版常晚于原版发售）：必须至少一方有显式版本标记，
            // 且组内不存在互异的显式卷号，否则可能是不同卷，不能合并。
            for (indices in crossDateTierGroups.values) {
                if (indices.size < 2) continue
                val hasTierVariant =
                    indices.any { idx ->
                        val item = rawItems[idx]
                        item.hasEditionTierMarker || analyzeEditionTier(item.title).hasMarker
                    }
                if (!hasTierVariant) continue
                val distinctOrdinals =
                    indices
                        .mapNotNull { idx ->
                            SeriesResolver.seriesOrdinal(rawItems[idx].title).takeIf { it != Int.MAX_VALUE }
                        }
                        .distinct()
                if (distinctOrdinals.size >= 2) continue
                val first = indices[0]
                for (k in 1 until indices.size) {
                    union(first, indices[k])
                }
            }

            val buckets = LinkedHashMap<Int, MutableList<RawApiWork>>()
            for (i in 0 until n) {
                buckets.getOrPut(find(i)) { mutableListOf() }.add(rawItems[i])
            }

            val works = mutableListOf<DoujinSeriesWork>()
            val excludedIds = LinkedHashSet<String>()
            for (members in buckets.values) {
                val allEds =
                    members
                        .flatMap { listOf(it.productId) + it.editionIds }
                        .mapNotNull(::normalizeWorkId)
                        .distinct()
                // 若整个等价类（含豪华/普通与多语言版本）均不含音频内容（如纯漫画/CG/小说），整组排除并记录 ID 防旧名册复活
                if (members.none { it.hasAudioContent }) {
                    excludedIds.addAll(allEds)
                    continue
                }
                val best = members.minWith(RAW_WORK_CANONICAL_ORDER)
                val orderedEds = (listOf(best.productId) + allEds).distinct()
                val earliestReleaseDate =
                    members.mapNotNull { it.releaseDate.takeIf(String::isNotBlank) }.minOrNull().orEmpty()
                // 跨日期版本归并后，代表条目可能是较晚的豪华/完全版；发售日取组内最早原版以维持系列时间线。
                val releaseDate =
                    when {
                        best.releaseDate.isBlank() -> earliestReleaseDate
                        earliestReleaseDate.isNotBlank() && best.releaseDate > earliestReleaseDate -> earliestReleaseDate
                        else -> best.releaseDate
                    }
                val coverUrl =
                    best.coverUrl.ifBlank {
                        members.firstNotNullOfOrNull { it.coverUrl.takeIf(String::isNotBlank) }.orEmpty()
                    }
                works +=
                    DoujinSeriesWork(
                        productId = best.productId,
                        title = best.title.ifBlank {
                            members.firstNotNullOfOrNull { it.title.takeIf(String::isNotBlank) }.orEmpty()
                        },
                        releaseDate = releaseDate,
                        coverUrl = coverUrl,
                        editionIds = orderedEds,
                    )
            }
            return CollapsedSeriesRoster(works, excludedIds)
        }

        private val RAW_WORK_CANONICAL_ORDER =
            compareBy<RawApiWork>(
                { if (it.hasAudioContent) 0 else 1 },
                { if (it.isJapaneseOriginal) 0 else 1 },
                { if (it.ownPrimaryLang == "JPN") 0 else 1 },
                { if (it.ownDisplayOrder == 1) 0 else 1 },
                { if (!SeriesResolver.isForeignEditionTitle(it.title) && containsJapaneseKana(it.title)) 0 else 1 },
                { if (!SeriesResolver.isForeignEditionTitle(it.title)) 0 else 1 },
                { if (it.isDeluxeEdition) 0 else 1 },
                { it.ownDisplayOrder },
                { if (it.isOriginal) 0 else 1 },
                { it.releaseDate.ifBlank { "9999" } },
                { workIdNumericOrder(it.productId) },
            )

        /** 比较两条已解析的 [DoujinSeriesWork]，判断 [candidate] 是否比 [existing] 更适合作为日文原版代表条目。 */
        internal fun isBetterCanonicalWork(
            candidate: DoujinSeriesWork,
            existing: DoujinSeriesWork,
        ): Boolean = WORK_CANONICAL_ORDER.compare(candidate, existing) < 0

        private fun workRepresentativeRank(work: DoujinSeriesWork): Int {
            val title = work.title.trim()
            if (title.isEmpty()) return 5
            val foreign = SeriesResolver.isForeignEditionTitle(title)
            val hasKana = containsJapaneseKana(title)
            return when {
                !foreign && hasKana -> 0
                !foreign -> 1
                hasKana -> 2
                else -> 3
            }
        }

        private val WORK_CANONICAL_ORDER =
            compareBy<DoujinSeriesWork>(
                { workRepresentativeRank(it) },
                { if (it.releaseDate.isNotBlank()) 0 else 1 },
                { it.releaseDate.ifBlank { "9999" } },
                { workIdNumericOrder(it.productId) },
            )

        /**
         * 合并官方 API 缓存名册 [cachedWorks] 与 `dlsite.json` 基础名册 [baseWorks]：
         * - 自动剔除已被 API 确认的纯非音声排除集合 [excludedIds]，避免旧名册复活纯漫画；
         * - 使用并查集做 ID 集合、归一化标题与同日豪华/普通版传递闭包合并；
         * - 合并后优先保留日文原版与豪华音声特典版作为规范代表条目。
         */
        internal fun mergeWorkLists(
            cachedWorks: List<DoujinSeriesWork>,
            baseWorks: List<DoujinSeriesWork>,
            excludedIds: Set<String> = emptySet(),
        ): List<DoujinSeriesWork> {
            val normalizedExcluded = excludedIds.mapNotNull(::normalizeWorkId).toSet()
            val filteredBase =
                if (normalizedExcluded.isEmpty()) {
                    baseWorks
                } else {
                    baseWorks.filterNot { w ->
                        val pid = normalizeWorkId(w.productId)
                        (pid != null && pid in normalizedExcluded) ||
                            w.editionIds.mapNotNull(::normalizeWorkId).any { it in normalizedExcluded }
                    }
                }
            val tagged =
                cachedWorks.map { it to true } + filteredBase.map { it to false }
            val valid =
                tagged.mapNotNull { (w, fromCache) ->
                    val pid = normalizeWorkId(w.productId) ?: return@mapNotNull null
                    val eds =
                        (listOf(pid) + w.editionIds.mapNotNull(::normalizeWorkId)).distinct()
                    Triple(
                        w.copy(productId = pid, editionIds = eds),
                        fromCache,
                        SeriesResolver.canonicalTitleKey(w.title),
                    )
                }
            if (valid.isEmpty()) return emptyList()

            val n = valid.size
            val parent = IntArray(n) { it }
            fun find(x: Int): Int {
                var cur = x
                while (parent[cur] != cur) {
                    parent[cur] = parent[parent[cur]]
                    cur = parent[cur]
                }
                return cur
            }
            fun union(a: Int, b: Int) {
                val ra = find(a)
                val rb = find(b)
                if (ra != rb) parent[rb] = ra
            }

            val idOwner = HashMap<String, Int>()
            val titleOwner = HashMap<String, Int>()
            val tierInfos = Array(n) { idx -> analyzeEditionTier(valid[idx].first.title) }
            val tierGroups = LinkedHashMap<String, MutableList<Int>>()
            val crossDateTierGroups = LinkedHashMap<String, MutableList<Int>>()
            for (i in 0 until n) {
                val (work, _, titleKey) = valid[i]
                for (id in work.editionIds) {
                    val prev = idOwner[id]
                    if (prev == null) idOwner[id] = i else union(prev, i)
                }
                if (titleKey.length >= 4) {
                    val prev = titleOwner[titleKey]
                    if (prev == null) titleOwner[titleKey] = i else union(prev, i)
                }
                val tier = tierInfos[i]
                if (work.releaseDate.isNotBlank() && tier.baseTitleKey.length >= 4) {
                    val key = "${work.releaseDate.trim().take(10)}|${tier.baseTitleKey}"
                    tierGroups.getOrPut(key) { mutableListOf() }.add(i)
                }
                // 跨日期版本归并：核心词 >=6 且有显式版本标记，且组内卷号不冲突
                if (tier.baseTitleKey.length >= 6) {
                    crossDateTierGroups.getOrPut(tier.baseTitleKey) { mutableListOf() }.add(i)
                }
            }
            for (indices in tierGroups.values) {
                if (indices.size < 2) continue
                if (indices.none { tierInfos[it].hasMarker }) continue
                val first = indices[0]
                for (k in 1 until indices.size) {
                    union(first, indices[k])
                }
            }
            for (indices in crossDateTierGroups.values) {
                if (indices.size < 2) continue
                if (indices.none { tierInfos[it].hasMarker }) continue
                val distinctOrdinals =
                    indices
                        .mapNotNull { i ->
                            SeriesResolver.seriesOrdinal(valid[i].first.title).takeIf { it != Int.MAX_VALUE }
                        }
                        .distinct()
                if (distinctOrdinals.size >= 2) continue
                val first = indices[0]
                for (k in 1 until indices.size) {
                    union(first, indices[k])
                }
            }

            val buckets = LinkedHashMap<Int, MutableList<Pair<DoujinSeriesWork, Boolean>>>()
            for (i in 0 until n) {
                val (work, fromCache, _) = valid[i]
                buckets.getOrPut(find(i)) { mutableListOf() }.add(work to fromCache)
            }

            return buckets.values.map { members ->
                val best =
                    members
                        .minWith(
                            compareBy<Pair<DoujinSeriesWork, Boolean>>(
                                { workRepresentativeRank(it.first) },
                                { if (it.second) 0 else 1 },
                                { if (analyzeEditionTier(it.first.title).isDeluxe) 0 else 1 },
                                { if (it.first.editionIds.size > 1) 0 else 1 },
                                { it.first.releaseDate.ifBlank { "9999" } },
                                { workIdNumericOrder(it.first.productId) },
                            )
                        )
                        .first
                val allEds =
                    (listOf(best.productId) + members.flatMap { it.first.editionIds })
                        .mapNotNull(::normalizeWorkId)
                        .distinct()
                val title =
                    best.title.ifBlank {
                        members.firstNotNullOfOrNull { it.first.title.takeIf(String::isNotBlank) }.orEmpty()
                    }
                val earliestReleaseDate =
                    members.mapNotNull { it.first.releaseDate.takeIf(String::isNotBlank) }.minOrNull().orEmpty()
                val releaseDate =
                    when {
                        best.releaseDate.isBlank() -> earliestReleaseDate
                        earliestReleaseDate.isNotBlank() && best.releaseDate > earliestReleaseDate -> earliestReleaseDate
                        else -> best.releaseDate
                    }
                val coverUrl =
                    best.coverUrl.ifBlank {
                        members.firstNotNullOfOrNull { it.first.coverUrl.takeIf(String::isNotBlank) }.orEmpty()
                    }
                DoujinSeriesWork(
                    productId = best.productId,
                    title = title,
                    releaseDate = releaseDate,
                    coverUrl = coverUrl,
                    editionIds = allEds,
                )
            }
        }
    }
}
