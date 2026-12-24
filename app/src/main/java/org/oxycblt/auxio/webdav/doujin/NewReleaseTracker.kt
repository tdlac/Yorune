/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NewReleaseTracker.kt is part of Auxio.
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

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.MainActivity
import org.oxycblt.auxio.R
import timber.log.Timber as L

enum class CreatorKind(val key: String) {
    CV("cv"),
    CIRCLE("circle"),
    SERIES("series");

    companion object {
        fun fromKey(key: String?): CreatorKind =
            when (key) {
                CIRCLE.key -> CIRCLE
                SERIES.key -> SERIES
                else -> CV
            }
    }
}

data class TrackedCreator(
    val id: String,
    val name: String,
    val kind: CreatorKind,
    val knownWorkIds: Set<String> = emptySet(),
    val lastCheckedMs: Long = 0L,
    val seriesId: String = "",
)

data class NewReleaseItem(
    val productId: String,
    val title: String,
    val creatorName: String,
    val creatorKind: CreatorKind,
    val url: String,
    val discoveredAtMs: Long,
    val read: Boolean = false,
)

data class NewReleaseState(
    val creators: List<TrackedCreator> = emptyList(),
    val releases: List<NewReleaseItem> = emptyList(),
    val allowLateNight: Boolean = true,
)

/** 追更通道的单条作品候选。[editionIds] 为该作品的全部跨语言版本 ID（日文原版 + 各译制版）。 */
internal data class TrackedWorkEntry(
    val productId: String,
    val title: String,
    val editionIds: List<String> = emptyList(),
)

/** 单次检查中最多向 DLsite 官方 API 核验的疑似新作数量，避免礼貌限流被击穿。 */
internal const val MAX_CREATOR_VERIFY_PER_CHECK = 6

private fun containsJapaneseKana(text: String): Boolean =
    text.any { it in '\u3040'..'\u309F' || it in '\u30A0'..'\u30FF' }

/**
 * 对 HTML 初筛候选做纯本地去重：
 * - 丢弃显式外语/译制版标题；
 * - 按 [SeriesResolver.canonicalTitleKey] 合并同一作品（键长 >= 4），优先保留带日文假名的原版标题。
 *
 * 无网络依赖，可直接在 JVM 单测中调用。
 */
internal fun filterCreatorCandidates(raw: List<TrackedWorkEntry>): List<TrackedWorkEntry> {
    if (raw.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, TrackedWorkEntry>()
    val shortKeyed = mutableListOf<TrackedWorkEntry>()
    for (entry in raw) {
        if (SeriesResolver.isForeignEditionTitle(entry.title)) continue
        val key = SeriesResolver.canonicalTitleKey(entry.title)
        if (key.length < 4) {
            shortKeyed += entry
            continue
        }
        val previous = grouped[key]
        if (
            previous == null ||
                (!containsJapaneseKana(previous.title) && containsJapaneseKana(entry.title))
        ) {
            grouped[key] = entry
        }
    }
    return grouped.values + shortKeyed
}

/**
 * 对 CV/CIRCLE 通道的初筛候选做多语言版本归一（纯函数，网络查询完全由 [apiLookup] 注入）：
 * - 每批最多核验前 [MAX_CREATOR_VERIFY_PER_CHECK] 条疑似新作；
 * - 规范条目任一版本 ID 已知 => 判为已知作品的新译制版，只记 ID 不推送；
 * - API 返回纯非音声排除 => 丢弃并记 ID；
 * - 真正新作 => 用规范日文原版替换候选，并把全部跨语言版本并入 known；
 * - API 失败/无响应 => 保守保留初筛结果（显式外语标题已在 [filterCreatorCandidates] 阶段剔除）。
 *
 * @return 真正需要推送的去重新作列表 to 需追加进 knownWorkIds 的全部 ID 集合。
 */
internal fun resolveFreshCreatorWorks(
    candidates: List<TrackedWorkEntry>,
    knownWorkIds: Set<String>,
    apiLookup: (String) -> SeriesRosterCache.CollapsedSeriesRoster?,
): Pair<List<TrackedWorkEntry>, Set<String>> {
    if (candidates.isEmpty()) return emptyList<TrackedWorkEntry>() to emptySet()

    fun idsOf(entry: TrackedWorkEntry): List<String> =
        (listOf(entry.productId) + entry.editionIds)
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
            .distinct()

    val known = knownWorkIds.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toMutableSet()
    val fresh = mutableListOf<TrackedWorkEntry>()
    var verified = 0

    for (entry in candidates) {
        val entryIds = idsOf(entry)
        if (entryIds.any { it in known }) {
            // 已知作品的其它版本：补全 ID 即可，绝不推送。
            known.addAll(entryIds)
            continue
        }
        if (verified >= MAX_CREATOR_VERIFY_PER_CHECK) {
            // 超出本批核验配额：保守保留初筛结果。
            fresh += entry
            known.addAll(entryIds)
            continue
        }
        val rjId =
            SeriesRosterCache.normalizeWorkId(entry.productId) ?: entry.productId.trim().uppercase()
        val collapsed = runCatching { apiLookup(rjId) }.getOrNull()
        verified++
        if (collapsed == null || (collapsed.works.isEmpty() && collapsed.excludedIds.isEmpty())) {
            // API 失败/空响应：保守保留初筛结果。
            fresh += entry
            known.addAll(entryIds)
            continue
        }
        if (entryIds.any { it in collapsed.excludedIds } || rjId in collapsed.excludedIds) {
            // API 确认纯非音声作品：丢弃并记入已知，防止下轮反复查询。
            known.add(rjId)
            known.addAll(entryIds)
            continue
        }
        val canonical =
            collapsed.works.firstOrNull { rjId in it.editionIds } ?: collapsed.works.firstOrNull()
        if (canonical == null) {
            fresh += entry
            known.addAll(entryIds)
            continue
        }
        val canonicalProductId = canonical.productId.trim().uppercase()
        val canonicalEditionIds = canonical.editionIds.map { it.trim().uppercase() }.distinct()
        val canonicalIds = (listOf(canonicalProductId) + canonicalEditionIds).distinct()
        if (canonicalIds.any { it in known }) {
            // 已知作品的新语言译制版：并入 known，不推送。
            known.addAll(canonicalIds)
            known.addAll(entryIds)
            continue
        }
        // 全新作品：用归并后的日文原版替换候选，并合并全部跨语言版本。
        fresh +=
            TrackedWorkEntry(
                productId = canonicalProductId,
                title = canonical.title,
                editionIds = canonicalEditionIds,
            )
        known.addAll(canonicalIds)
        known.addAll(entryIds)
    }
    return fresh to known
}

/**
 * 将长耗时网络检查得到的 [checkedUpdates] 合并进当前最新关注列表 [latestCreators]：
 * - 已被取消关注的创作者不会复活；
 * - 检查期间新加入的创作者保持不变；
 * - 仍在关注的创作者合并其已知作品 ID 与最新检查时间戳。
 */
internal fun mergeCheckedCreators(
    latestCreators: List<TrackedCreator>,
    checkedUpdates: List<TrackedCreator>,
): List<TrackedCreator> {
    if (latestCreators.isEmpty() || checkedUpdates.isEmpty()) return latestCreators
    val updateById = checkedUpdates.associateBy { it.id }
    return latestCreators.map { existing ->
        val fresh = updateById[existing.id] ?: return@map existing
        existing.copy(
            knownWorkIds = (existing.knownWorkIds + fresh.knownWorkIds).take(400).toSet(),
            lastCheckedMs = maxOf(existing.lastCheckedMs, fresh.lastCheckedMs),
        )
    }
}

/** 仅保留仍处于关注列表中的创作者对应的新作条目。 */
internal fun filterActiveDiscovered(
    activeCreators: List<TrackedCreator>,
    discovered: List<NewReleaseItem>,
): List<NewReleaseItem> {
    if (discovered.isEmpty()) return emptyList()
    val activeKeys = activeCreators.mapTo(HashSet()) { it.kind to it.name }
    return discovered.filter { (it.creatorKind to it.creatorName) in activeKeys }
}

/**
 * Tracks followed Voice Actors (CVs) and Circles and periodically polls DLsite's public
 * search pages for newly released audio works, notifying the user locally.
 */
@Singleton
class NewReleaseTracker
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val seriesRosterCache: SeriesRosterCache,
) {
    private val file = File(context.filesDir, FILE_NAME)
    private val http =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    private var lastCreatorApiAtMs = 0L

    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<NewReleaseState> = _state.asStateFlow()

    fun isFollowing(name: String, kind: CreatorKind): Boolean {
        val id = creatorId(name, kind)
        return _state.value.creators.any { it.id == id }
    }

    fun isFollowingSeries(seriesId: String): Boolean {
        val sid = seriesId.trim().uppercase()
        if (sid.isEmpty()) return false
        val id = seriesCreatorId(sid)
        return _state.value.creators.any { it.id == id }
    }

    @Synchronized
    fun toggleFollowSeries(
        seriesId: String,
        seriesName: String,
        baselineWorkIds: Set<String> = emptySet(),
    ): Boolean {
        val sid = seriesId.trim().uppercase()
        val cleanName = seriesName.trim().ifEmpty { sid }
        if (sid.isEmpty()) return false
        val id = seriesCreatorId(sid)
        val existing = _state.value.creators
        val nowFollowing: Boolean
        val nextCreators =
            if (existing.any { it.id == id }) {
                nowFollowing = false
                existing.filterNot { it.id == id }
            } else {
                nowFollowing = true
                existing +
                    TrackedCreator(
                        id = id,
                        name = cleanName,
                        kind = CreatorKind.SERIES,
                        knownWorkIds = baselineWorkIds.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet(),
                        seriesId = sid,
                    )
            }
        commit(_state.value.copy(creators = nextCreators))
        syncJobSchedule()
        return nowFollowing
    }

    @Synchronized
    fun removeTrackedById(id: String) {
        val existing = _state.value.creators
        if (existing.none { it.id == id }) return
        commit(_state.value.copy(creators = existing.filterNot { it.id == id }))
        syncJobSchedule()
    }

    @Synchronized
    fun toggleFollow(name: String, kind: CreatorKind): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val id = creatorId(trimmed, kind)
        val existing = _state.value.creators
        val nowFollowing: Boolean
        val nextCreators =
            if (existing.any { it.id == id }) {
                nowFollowing = false
                existing.filterNot { it.id == id }
            } else {
                nowFollowing = true
                existing + TrackedCreator(id = id, name = trimmed, kind = kind)
            }
        commit(_state.value.copy(creators = nextCreators))
        syncJobSchedule()
        return nowFollowing
    }

    @Synchronized
    fun setAllowLateNight(allow: Boolean) {
        if (_state.value.allowLateNight == allow) return
        commit(_state.value.copy(allowLateNight = allow))
    }

    @Synchronized
    fun markAllRead() {
        commit(_state.value.copy(releases = _state.value.releases.map { it.copy(read = true) }))
    }

    @Synchronized
    fun clearReleases() {
        commit(_state.value.copy(releases = emptyList()))
    }

    /**
     * Checks DLsite public search results for every followed CV/Circle.
     * On a creator's very first check (empty [knownWorkIds]), seeds the baseline silently so
     * old back-catalog works do not spam notifications; subsequent runs notify on newly added RJ IDs.
     */
    suspend fun checkForNewReleases(notify: Boolean = true): Int =
        withContext(Dispatchers.IO) {
            val current = _state.value
            if (current.creators.isEmpty()) return@withContext 0

            val updatedCreators = mutableListOf<TrackedCreator>()
            val discovered = mutableListOf<NewReleaseItem>()
            val now = System.currentTimeMillis()

            for ((idx, creator) in current.creators.withIndex()) {
                if (idx > 0) {
                    kotlinx.coroutines.delay(POLITE_INTERVAL_MS)
                }
                val found =
                    runCatching {
                            if (creator.kind == CreatorKind.SERIES && creator.seriesId.isNotBlank()) {
                                fetchSeriesWorks(creator)
                            } else {
                                fetchCreatorWorks(creator)
                            }
                        }
                        .getOrNull()
                if (found == null) {
                    updatedCreators += creator
                    continue
                }
                val foundIds =
                    found.flatMap { listOf(it.productId) + it.editionIds }.map { it.uppercase() }.toSet()
                if (creator.knownWorkIds.isEmpty()) {
                    // Baseline seed: record current catalog without spamming old releases.
                    updatedCreators +=
                        creator.copy(knownWorkIds = foundIds.take(400).toSet(), lastCheckedMs = now)
                } else {
                    val (fresh, idsToRecord) =
                        if (creator.kind != CreatorKind.SERIES) {
                            // CV/CIRCLE 通道：对疑似新作做官方 API 多语言版本核验（网络查询由回调注入）。
                            resolveFreshCreatorWorks(found, creator.knownWorkIds) { rjId ->
                                queryCreatorWorkEditions(rjId)
                            }
                        } else {
                            found.filter { work ->
                                val allIds = listOf(work.productId) + work.editionIds
                                allIds.none { it in creator.knownWorkIds }
                            } to foundIds
                        }
                    for (work in fresh) {
                        discovered +=
                            NewReleaseItem(
                                productId = work.productId,
                                title = work.title,
                                creatorName = creator.name,
                                creatorKind = creator.kind,
                                url = "https://www.dlsite.com/maniax/work/=/product_id/${work.productId}.html",
                                discoveredAtMs = now,
                                read = false,
                            )
                    }
                    updatedCreators +=
                        creator.copy(
                            knownWorkIds = (creator.knownWorkIds + idsToRecord).take(400).toSet(),
                            lastCheckedMs = now,
                        )
                }
            }

            val activeDiscovered = commitCheckedResult(updatedCreators, discovered)

            if (notify && activeDiscovered.isNotEmpty() && shouldNotifyNow(_state.value.allowLateNight)) {
                postNewReleaseNotification(activeDiscovered)
            }
            activeDiscovered.size
        }

    /**
     * 合并长耗时网络抓取结果到最新状态：若用户在抓取期间取消了某位 CV/社团/系列的关注，
     * 绝不把旧快照中的已取消项写回，也不会丢弃期间新关注的创作者。
     */
    @Synchronized
    private fun commitCheckedResult(
        checkedUpdates: List<TrackedCreator>,
        discovered: List<NewReleaseItem>,
    ): List<NewReleaseItem> {
        val latest = _state.value
        val mergedCreators = mergeCheckedCreators(latest.creators, checkedUpdates)
        val activeDiscovered = filterActiveDiscovered(mergedCreators, discovered)
        val mergedReleases =
            (activeDiscovered + latest.releases)
                .distinctBy { it.productId }
                .take(MAX_STORED_RELEASES)
        commit(latest.copy(creators = mergedCreators, releases = mergedReleases))
        return activeDiscovered
    }

    /** 追更系列：复用 [SeriesRosterCache] 按 `series_id` 精确查最新作品，同时更新共享缓存。 */
    private suspend fun fetchSeriesWorks(creator: TrackedCreator): List<TrackedWorkEntry>? {
        return when (
            val res =
                seriesRosterCache.refreshSeries(
                    seriesId = creator.seriesId,
                    existingIds = creator.knownWorkIds,
                    force = true,
                )
        ) {
            is SeriesRosterCache.RefreshResult.Updated ->
                res.works.map { TrackedWorkEntry(it.productId, it.title, it.editionIds) }
            is SeriesRosterCache.RefreshResult.UpToDate ->
                res.works.map { TrackedWorkEntry(it.productId, it.title, it.editionIds) }
            SeriesRosterCache.RefreshResult.Cooldown ->
                seriesRosterCache
                    .mergeWorks(creator.seriesId, emptyList())
                    .map { TrackedWorkEntry(it.productId, it.title, it.editionIds) }
                    .takeIf { it.isNotEmpty() }
            SeriesRosterCache.RefreshResult.Failed -> null
        }
    }

    /** Fetches recent RJ work IDs and titles for [creator] from DLsite's public search page. */
    private fun fetchCreatorWorks(creator: TrackedCreator): List<TrackedWorkEntry> {
        val encoded = URLEncoder.encode(creator.name, "UTF-8")
        val urls =
            listOf(
                "https://www.dlsite.com/maniax/fsr/=/keyword_creater/$encoded/work_type_category[0]/audio/order/release_d/",
                "https://www.dlsite.com/home/fsr/=/keyword_creater/$encoded/work_type_category[0]/audio/order/release_d/",
            )
        val out = LinkedHashMap<String, String>()
        for (url in urls) {
            val req =
                Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept-Language", "zh-CN,zh;q=0.9,ja;q=0.8")
                    .header("Cookie", "adultchecked=1")
                    .build()
            val html =
                runCatching {
                        http.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                        }
                    }
                    .getOrDefault("")
            if (html.isEmpty()) continue
            WORK_LINK_REGEX.findAll(html).forEach { match ->
                val rjId = match.groupValues[1].uppercase()
                val rawTitle =
                    match.groupValues[2]
                        .replace(HTML_TAG_REGEX, "")
                        .replace("&amp;", "&")
                        .replace("&quot;", "\"")
                        .replace("&#039;", "'")
                        .trim()
                if (rjId.isNotEmpty() && rawTitle.isNotEmpty() && rjId !in out) {
                    out[rjId] = rawTitle
                }
            }
            if (out.size >= 30) break
        }
        return filterCreatorCandidates(out.entries.map { TrackedWorkEntry(it.key, it.value) })
    }

    /**
     * 礼貌串行查询 DLsite 官方 API，拿到疑似新作的跨语言版本归一结果。
     * girls / maniax / home 依次尝试，相邻请求间隔 >= [CREATOR_API_INTERVAL_MS]；
     * 失败或全分区无结果时返回 null，交由 [resolveFreshCreatorWorks] 保守降级。
     */
    private fun queryCreatorWorkEditions(rjId: String): SeriesRosterCache.CollapsedSeriesRoster? {
        val id = SeriesRosterCache.normalizeWorkId(rjId) ?: return null
        val rawItems = mutableListOf<SeriesRosterCache.RawApiWork>()
        var anySuccess = false
        for (site in CREATOR_API_SITES) {
            val wait = CREATOR_API_INTERVAL_MS - (System.currentTimeMillis() - lastCreatorApiAtMs)
            if (wait > 0) Thread.sleep(wait)
            lastCreatorApiAtMs = System.currentTimeMillis()
            val url = "https://www.dlsite.com/$site/api/=/product.json?workno=$id"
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
            val parsed = SeriesRosterCache.parseRawItemsFromApiJson(body)
            rawItems += parsed
            // 已拿到该作品（或其语言版本）即可停止，避免同一作品重复请求三个分区
            if (parsed.any { id in it.editionIds }) break
        }
        if (rawItems.isEmpty()) {
            return if (anySuccess) SeriesRosterCache.CollapsedSeriesRoster(emptyList(), emptySet()) else null
        }
        return SeriesRosterCache.collapseRawApiWorksWithExclusions(rawItems)
    }

    private fun shouldNotifyNow(allowLateNight: Boolean): Boolean {
        if (allowLateNight) return true
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour in 8..22
    }

    private fun postNewReleaseNotification(items: List<NewReleaseItem>) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.lbl_new_release_notifications),
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            nm.createNotificationChannel(channel)
        }
        val first = items.first()
        val title =
            if (items.size == 1) {
                context.getString(R.string.fmt_new_release_notif_single, first.creatorName)
            } else {
                context.getString(R.string.fmt_new_release_notif_multi, items.size)
            }
        val body = "${first.productId} · ${first.title}"
        val intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(first.url)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        val pi =
            PendingIntent.getActivity(
                context,
                first.productId.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_auxio_24)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
            .onFailure { L.w(it, "Unable to post new release notification") }
    }

    fun syncJobSchedule() {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return
        if (_state.value.creators.isNotEmpty()) {
            val component = ComponentName(context, NewReleaseCheckJobService::class.java)
            val job =
                JobInfo.Builder(JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(TimeUnit.HOURS.toMillis(12))
                    .setPersisted(false)
                    .build()
            scheduler.schedule(job)
        } else {
            scheduler.cancel(JOB_ID)
        }
    }

    fun exportJson(): String = encode(_state.value)

    @Synchronized
    fun restoreJson(raw: String?) {
        if (raw.isNullOrBlank()) return
        val decoded = decode(raw) ?: return
        commit(decoded)
        syncJobSchedule()
    }

    @Synchronized
    fun reloadAfterRestore() {
        _state.value = loadFromDisk()
        syncJobSchedule()
    }

    private fun creatorId(name: String, kind: CreatorKind) =
        "${kind.key}:${name.trim().lowercase()}"

    private fun seriesCreatorId(seriesId: String) =
        "${CreatorKind.SERIES.key}:${seriesId.trim().uppercase()}"

    private fun commit(next: NewReleaseState) {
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
            .onFailure { L.e(it, "Failed to persist new release tracker") }
    }

    private fun loadFromDisk(): NewReleaseState {
        if (!file.isFile) return NewReleaseState()
        return runCatching { decode(file.readText(StandardCharsets.UTF_8)) }.getOrNull()
            ?: NewReleaseState()
    }

    private fun encode(state: NewReleaseState): String {
        val root = JSONObject()
        root.put("allowLateNight", state.allowLateNight)
        val cArr = JSONArray()
        for (c in state.creators) {
            val known = JSONArray()
            c.knownWorkIds.forEach { known.put(it) }
            cArr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("kind", c.kind.key)
                    put("known", known)
                    put("lastCheckedMs", c.lastCheckedMs)
                    if (c.seriesId.isNotEmpty()) put("seriesId", c.seriesId)
                }
            )
        }
        val rArr = JSONArray()
        for (r in state.releases) {
            rArr.put(
                JSONObject().apply {
                    put("productId", r.productId)
                    put("title", r.title)
                    put("creatorName", r.creatorName)
                    put("creatorKind", r.creatorKind.key)
                    put("url", r.url)
                    put("discoveredAtMs", r.discoveredAtMs)
                    put("read", r.read)
                }
            )
        }
        root.put("creators", cArr)
        root.put("releases", rArr)
        return root.toString()
    }

    private fun decode(raw: String): NewReleaseState? =
        runCatching {
                val root = JSONObject(raw)
                val allowLateNight = root.optBoolean("allowLateNight", true)
                val creators = mutableListOf<TrackedCreator>()
                root.optJSONArray("creators")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id").trim()
                        val name = o.optString("name").trim()
                        if (id.isEmpty() || name.isEmpty()) continue
                        val known = mutableSetOf<String>()
                        o.optJSONArray("known")?.let { kArr ->
                            for (j in 0 until kArr.length()) {
                                val k = kArr.optString(j).trim()
                                if (k.isNotEmpty()) known += k
                            }
                        }
                        creators +=
                            TrackedCreator(
                                id = id,
                                name = name,
                                kind = CreatorKind.fromKey(o.optString("kind")),
                                knownWorkIds = known,
                                lastCheckedMs = o.optLong("lastCheckedMs", 0L),
                                seriesId = o.optString("seriesId", "").trim().uppercase(),
                            )
                    }
                }
                val releases = mutableListOf<NewReleaseItem>()
                root.optJSONArray("releases")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val pid = o.optString("productId").trim()
                        val title = o.optString("title").trim()
                        if (pid.isEmpty() || title.isEmpty()) continue
                        releases +=
                            NewReleaseItem(
                                productId = pid,
                                title = title,
                                creatorName = o.optString("creatorName"),
                                creatorKind = CreatorKind.fromKey(o.optString("creatorKind")),
                                url = o.optString("url"),
                                discoveredAtMs = o.optLong("discoveredAtMs", 0L),
                                read = o.optBoolean("read", false),
                            )
                    }
                }
                NewReleaseState(creators, releases, allowLateNight)
            }
            .getOrNull()

    companion object {
        private const val FILE_NAME = "new_release_tracker.json"
        private const val JOB_ID = 0x5952_02
        private const val MAX_STORED_RELEASES = 60
        private const val POLITE_INTERVAL_MS = 3_000L
        private const val CREATOR_API_INTERVAL_MS = 1_200L
        private val CREATOR_API_SITES = listOf("girls", "maniax", "home")
        const val CHANNEL_ID = "yorune_new_releases"
        const val NOTIFICATION_ID = 0x5952_20
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
        private val WORK_LINK_REGEX =
            Regex("""product_id/(RJ\d{6,8})\.html[^>]*title="([^"]+)"""", RegexOption.IGNORE_CASE)
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
    }
}

@AndroidEntryPoint
class NewReleaseCheckJobService : JobService() {
    @Inject lateinit var tracker: NewReleaseTracker
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        scope.launch {
            runCatching { tracker.checkForNewReleases(notify = true) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
