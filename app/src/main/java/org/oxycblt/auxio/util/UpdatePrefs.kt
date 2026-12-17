/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * UpdatePrefs.kt is part of Auxio.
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

import android.content.Context
import androidx.preference.PreferenceManager

/** Small SharedPreferences wrapper for throttling update checks and remembering dismissals. */
object UpdatePrefs {
    private const val KEY_LAST_CHECK = "yorune.update.last_check_ms"
    private const val KEY_IGNORED_TAG = "yorune.update.ignored_tag"
    private const val KEY_PENDING_DOWNLOAD = "yorune.update.pending_download_id"
    private const val KEY_PENDING_SHA256 = "yorune.update.pending_sha256"

    /** Automatic checks run at most once per 24 hours. */
    const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    private fun prefs(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    fun lastCheckMs(context: Context): Long = prefs(context).getLong(KEY_LAST_CHECK, 0L)

    fun recordCheck(context: Context, nowMs: Long) {
        prefs(context).edit().putLong(KEY_LAST_CHECK, nowMs).apply()
    }

    fun ignoredTag(context: Context): String? = prefs(context).getString(KEY_IGNORED_TAG, null)

    fun ignoreTag(context: Context, tag: String) {
        prefs(context).edit().putString(KEY_IGNORED_TAG, tag).apply()
    }

    fun clearIgnoredTag(context: Context) {
        prefs(context).edit().remove(KEY_IGNORED_TAG).apply()
    }

    /** Remember the single in-flight APK download so only our own completion event is handled. */
    fun recordPendingDownload(context: Context, id: Long, sha256: String?) {
        prefs(context)
            .edit()
            .putLong(KEY_PENDING_DOWNLOAD, id)
            .putString(KEY_PENDING_SHA256, sha256)
            .apply()
    }

    fun pendingDownloadId(context: Context): Long = prefs(context).getLong(KEY_PENDING_DOWNLOAD, -1L)

    fun pendingSha256(context: Context): String? = prefs(context).getString(KEY_PENDING_SHA256, null)

    fun clearPendingDownload(context: Context) {
        prefs(context)
            .edit()
            .remove(KEY_PENDING_DOWNLOAD)
            .remove(KEY_PENDING_SHA256)
            .apply()
    }
}
