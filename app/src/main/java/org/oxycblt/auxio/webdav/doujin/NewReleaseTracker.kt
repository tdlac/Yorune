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
                val foundIds = found.map { it.first }.toSet()
                if (creator.knownWorkIds.isEmpty()) {
                    // Baseline seed: record current catalog without spamming old releases.
                    updatedCreators +=
                        creator.copy(knownWorkIds = foundIds, lastCheckedMs = now)
                } else {
                    val fresh = found.filter { it.first !in creator.knownWorkIds }
                    for ((rjId, title) in fresh) {
                        discovered +=
                            NewReleaseItem(
                                productId = rjId,
                                title = title,
                                creatorName = creator.name,
                                creatorKind = creator.kind,
                                url = "https://www.dlsite.com/maniax/work/=/product_id/$rjId.html",
                                discoveredAtMs = now,
                                read = false,
                            )
                    }
                    updatedCreators +=
                        creator.copy(
                            knownWorkIds = (creator.knownWorkIds + foundIds).take(200).toSet(),
                            lastCheckedMs = now,
                        )
                }
            }

            val mergedReleases =
                (discovered + _state.value.releases)
                    .distinctBy { it.productId }
                    .take(MAX_STORED_RELEASES)
            commit(_state.value.copy(creators = updatedCreators, releases = mergedReleases))

            if (notify && discovered.isNotEmpty() && shouldNotifyNow(_state.value.allowLateNight)) {
                postNewReleaseNotification(discovered)
            }
            discovered.size
        }

    /** 追更系列：复用 [SeriesRosterCache] 按 `series_id` 精确查最新作品，同时更新共享缓存。 */
    private suspend fun fetchSeriesWorks(creator: TrackedCreator): List<Pair<String, String>>? {
        return when (
            val res =
                seriesRosterCache.refreshSeries(
                    seriesId = creator.seriesId,
                    existingIds = creator.knownWorkIds,
                    force = true,
                )
        ) {
            is SeriesRosterCache.RefreshResult.Updated -> res.works.map { it.productId to it.title }
            is SeriesRosterCache.RefreshResult.UpToDate -> res.works.map { it.productId to it.title }
            SeriesRosterCache.RefreshResult.Cooldown ->
                seriesRosterCache
                    .mergeWorks(creator.seriesId, emptyList())
                    .map { it.productId to it.title }
                    .takeIf { it.isNotEmpty() }
            SeriesRosterCache.RefreshResult.Failed -> null
        }
    }

    /** Fetches recent RJ work IDs and titles for [creator] from DLsite's public search page. */
    private fun fetchCreatorWorks(creator: TrackedCreator): List<Pair<String, String>> {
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
        return out.entries.map { it.key to it.value }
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
