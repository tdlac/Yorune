/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * UpdateChecker.kt is part of Auxio.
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

package org.oxycblt.auxio.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.oxycblt.auxio.BuildConfig
import timber.log.Timber as L
import java.util.concurrent.TimeUnit

/** Metadata of the latest published Yorune release. */
data class UpdateInfo(
    val tag: String,
    val version: String,
    val body: String,
    val htmlUrl: String,
    val apkUrl: String?,
)

/**
 * Parse a dotted version string into its numeric components, dropping an optional leading "v"
 * and any pre-release/build suffix. Non-numeric components become 0.
 */
fun parseVersion(raw: String): List<Int> {
    val trimmed = raw.trim()
    val core =
        if (trimmed.startsWith("v", ignoreCase = true)) trimmed.drop(1) else trimmed
    return core
        .substringBefore("-")
        .substringBefore("+")
        .split(".")
        .map { it.toIntOrNull() ?: 0 }
}

/** True when [remote] is a strictly newer version than [local]. */
fun isNewerVersion(remote: String, local: String): Boolean {
    val r = parseVersion(remote)
    val l = parseVersion(local)
    for (i in 0 until 3) {
        val rv = r.getOrElse(i) { 0 }
        val lv = l.getOrElse(i) { 0 }
        if (rv != lv) return rv > lv
    }
    return false
}

/** True when a throttled automatic check is due. A [last] of 0 means "never checked". */
fun shouldCheckForUpdates(now: Long, last: Long, interval: Long): Boolean =
    last <= 0L || now - last >= interval

/** Fetches the latest release from GitHub. Never throws: all failures are logged and return null. */
object UpdateChecker {
    private const val TIMEOUT_MS = 10_000L
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

    suspend fun checkLatest(): UpdateInfo? =
        withContext(Dispatchers.IO) {
            try {
                val request =
                    Request.Builder()
                        .url(ProjectLinks.RELEASES_API)
                        // GitHub rejects API requests without a User-Agent.
                        .header("User-Agent", "Yorune/${BuildConfig.VERSION_NAME}")
                        .header("Accept", "application/vnd.github+json")
                        .build()
                val response = client.newCall(request).execute()
                response.use {
                    if (!it.isSuccessful) {
                        L.w("Update check returned HTTP ${it.code}")
                        return@withContext null
                    }
                    val payload = it.body?.string() ?: return@withContext null
                    parseRelease(payload)
                }
            } catch (e: Exception) {
                // A failed update check must never disturb the user.
                L.w(e, "Update check failed")
                null
            }
        }

    /** Parse a GitHub "latest release" JSON payload. Internal so it can be exercised by tests. */
    internal fun parseRelease(payload: String): UpdateInfo? =
        try {
            val json = JSONObject(payload)
            val tag = json.optString("tag_name", "")
            if (tag.isEmpty()) {
                L.w("Update payload had no tag_name")
                null
            } else {
                val assets = json.optJSONArray("assets")
                var apkUrl: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        if (asset.optString("name", "").endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", "")
                            break
                        }
                    }
                }
                UpdateInfo(
                    tag = tag,
                    version = tag,
                    body = json.optString("body", ""),
                    htmlUrl = json.optString("html_url", ProjectLinks.RELEASES_PAGE),
                    apkUrl = apkUrl?.takeIf { it.isNotEmpty() },
                )
            }
        } catch (e: Exception) {
            L.w(e, "Malformed update payload")
            null
        }
}
