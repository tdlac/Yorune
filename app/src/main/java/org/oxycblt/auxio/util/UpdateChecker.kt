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

import kotlinx.coroutines.CancellationException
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
    /** Direct GitHub release asset URL used by the in-app updater. Null on the redirect fallback. */
    val downloadUrl: String? = null,
    /** SHA-256 hex digest published by GitHub for that asset, when available. */
    val sha256: String? = null,
)

/**
 * Parse a dotted version string into its numeric components, dropping an optional leading "v"
 * and any pre-release/build suffix. Returns null when any component is not a plain number, so a
 * malformed tag can never be mistaken for a newer release.
 */
fun parseVersion(raw: String): List<Int>? {
    val trimmed = raw.trim()
    val core =
        if (trimmed.startsWith("v", ignoreCase = true)) trimmed.drop(1) else trimmed
    val components =
        core
            .substringBefore("-")
            .substringBefore("+")
            .split(".")
            .map { it.toIntOrNull() ?: return null }
    return components
}

/** True when [raw] carries a pre-release suffix such as `-rc1` (build metadata is ignored). */
private fun isPreRelease(raw: String): Boolean {
    val trimmed = raw.trim()
    val core =
        if (trimmed.startsWith("v", ignoreCase = true)) trimmed.drop(1) else trimmed
    return core.substringBefore("+").contains("-")
}

/** True when [remote] is a strictly newer stable version than [local]. */
fun isNewerVersion(remote: String, local: String): Boolean {
    // A pre-release tag must never be offered as an upgrade over a stable build.
    if (isPreRelease(remote)) return false
    val r = parseVersion(remote) ?: return false
    val l = parseVersion(local) ?: return false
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

/**
 * Fetches the latest release from GitHub. Network and parse failures are logged and return null;
 * coroutine cancellation is propagated to the caller.
 */
object UpdateChecker {
    private const val TIMEOUT_MS = 10_000L
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    // The redirect endpoint is only ever used without following the 302, so keep a dedicated
    // client with redirects disabled rather than rebuilding one per check.
    private val redirectClient = client.newBuilder().followRedirects(false).build()

    suspend fun checkLatest(): UpdateInfo? =
        withContext(Dispatchers.IO) {
            // The API carries full release notes, but its anonymous 60/hour limit is easily
            // exhausted by users behind a shared NAT/VPN exit IP (403). Fall back to the
            // browser-facing redirect, which has no such limit, so a throttled user still gets
            // an update prompt instead of a silent "check failed".
            checkApi() ?: checkRedirect()
        }

    /** Fetch the full release payload from the GitHub API. */
    private fun checkApi(): UpdateInfo? =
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
                    L.w("Update check API returned HTTP ${it.code}")
                    return null
                }
                val payload = it.body?.string() ?: return null
                parseRelease(payload)
            }
        } catch (e: CancellationException) {
            // Never swallow cancellation: the caller's scope is going away.
            throw e
        } catch (e: Exception) {
            // A failed update check must never disturb the user.
            L.w(e, "Update check API failed")
            null
        }

    /**
     * Resolve the latest release tag through the browser-facing redirect. The endpoint replies
     * 302 with a `Location: .../releases/tag/<tag>` header and is not subject to the API rate
     * limit. No release notes are available on this path, so [UpdateInfo.body] is left empty.
     */
    private fun checkRedirect(): UpdateInfo? =
        try {
            val request =
                Request.Builder()
                    .url(ProjectLinks.RELEASES_REDIRECT)
                    .header("User-Agent", "Yorune/${BuildConfig.VERSION_NAME}")
                    .build()
            // Do not follow the 302: the tag lives in the Location header itself.
            val response = redirectClient.newCall(request).execute()
            response.use {
                val location = it.header("Location") ?: return null
                val tag = parseTagFromRedirect(location)
                if (tag == null) {
                    L.w("Could not parse release tag from redirect: $location")
                    null
                } else {
                    UpdateInfo(
                        tag = tag,
                        version = tag,
                        body = "",
                        htmlUrl = ProjectLinks.RELEASES_PAGE,
                        // The redirect only carries the tag, not the asset list. Keep the
                        // browser fallback in this case rather than guessing a filename.
                        downloadUrl = null,
                        sha256 = null,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Update check redirect fallback failed")
            null
        }

    /** Extract the tag from a `/releases/tag/<tag>` redirect location. Internal for tests. */
    internal fun parseTagFromRedirect(location: String): String? {
        val marker = "/releases/tag/"
        val start = location.indexOf(marker)
        if (start < 0) return null
        val tag = location.substring(start + marker.length).substringBefore("/").substringBefore("?")
        return tag.takeIf { it.isNotEmpty() }
    }

    /** Minimal asset fields needed by the in-app updater. */
    internal data class ReleaseAsset(
        val name: String,
        val contentType: String,
        val url: String,
        val digest: String,
    )

    /**
     * Pure selection logic: only GitHub's own release download URL is accepted, and only a
     * well-formed SHA-256 digest is forwarded. A missing or untrusted asset means browser fallback.
     */
    internal fun selectApkAsset(assets: List<ReleaseAsset>): Pair<String, String?>? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val asset =
            apks.firstOrNull { it.contentType.contains("android.package-archive", true) }
                ?: apks.firstOrNull()
                ?: return null
        if (
            !asset.url.startsWith("https://github.com/tdlac/Yorune/releases/download/", true)
        ) {
            L.w("Ignoring untrusted update asset URL")
            return null
        }
        val sha =
            if (asset.digest.startsWith("sha256:", true)) asset.digest.substring(7) else ""
        return asset.url to
            sha.takeIf {
                it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }
            }
    }

    /** Map a GitHub "latest release" payload into [ReleaseAsset] values, then select one. */
    internal fun pickApkAsset(payload: String): Pair<String, String?>? =
        try {
            val jsonAssets = JSONObject(payload).optJSONArray("assets") ?: return null
            val assets =
                (0 until jsonAssets.length()).mapNotNull { jsonAssets.optJSONObject(it) }.map {
                    ReleaseAsset(
                        name = it.optString("name", ""),
                        contentType = it.optString("content_type", ""),
                        url = it.optString("browser_download_url", ""),
                        digest = it.optString("digest", ""),
                    )
                }
            selectApkAsset(assets)
        } catch (e: Exception) {
            L.w(e, "Malformed update assets")
            null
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
                val asset = pickApkAsset(payload)
                UpdateInfo(
                    tag = tag,
                    version = tag,
                    body = json.optString("body", ""),
                    htmlUrl = json.optString("html_url", ProjectLinks.RELEASES_PAGE),
                    downloadUrl = asset?.first,
                    sha256 = asset?.second,
                )
            }
        } catch (e: Exception) {
            L.w(e, "Malformed update payload")
            null
        }
}
