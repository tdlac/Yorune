/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * UpdatePrompt.kt is part of Auxio.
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R

/** Shared entry point for automatic (startup) and manual (About page) update checks. */
object UpdatePrompt {
    sealed interface Result {
        /** A strictly newer public release exists. */
        data class Available(val info: UpdateInfo) : Result
        /** The running build is already the latest. */
        data object UpToDate : Result
        /** The check could not be completed (offline, rate-limited, malformed response). */
        data object Unavailable : Result
        /** The check was intentionally not performed (throttled, disabled, or ignored). */
        data object Skipped : Result
    }

    /**
     * Run a check, applying throttling and ignored-tag rules for automatic checks only.
     * Manual checks always reach the network so the user gets a definitive answer.
     */
    suspend fun check(context: Context, manual: Boolean): Result {
        if (!manual) {
            val now = System.currentTimeMillis()
            if (
                !shouldCheckForUpdates(
                    now,
                    UpdatePrefs.lastCheckMs(context),
                    UpdatePrefs.CHECK_INTERVAL_MS,
                )
            ) {
                return Result.Skipped
            }
        }

        val info = UpdateChecker.checkLatest() ?: return Result.Unavailable
        // Record the attempt once we have a response, so a transient failure cannot cause
        // the startup check to hammer the API on every launch.
        UpdatePrefs.recordCheck(context, System.currentTimeMillis())
        if (!manual && info.tag == UpdatePrefs.ignoredTag(context)) return Result.Skipped

        return if (isNewerVersion(info.version, BuildConfig.VERSION_NAME)) {
            Result.Available(info)
        } else {
            Result.UpToDate
        }
    }

    /** Show the standard "new version" dialog. [context] must be an Activity context. */
    fun showDialog(context: Context, info: UpdateInfo) {
        val notes =
            info.body.ifEmpty { context.getString(R.string.lng_update_no_notes) }
        val builder =
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.lbl_update_available, info.version))
                .setMessage(notes)
                .setNeutralButton(R.string.lbl_update_ignore) { _, _ ->
                    UpdatePrefs.ignoreTag(context, info.tag)
                }
        if (info.downloadUrl != null) {
            // Keep both routes: the direct one still hits GitHub's release asset URL so its
            // download counter keeps working, while the browser remains the explicit fallback.
            builder
                .setPositiveButton(R.string.lbl_update_download) { _, _ ->
                    ApkDownloader.start(context, info)
                }
                .setNegativeButton(R.string.lbl_update_browser) { _, _ ->
                    context.openInBrowser(info.htmlUrl)
                }
        } else {
            // The tag-only redirect fallback has no asset list, so it cannot offer a direct link.
            builder
                .setPositiveButton(R.string.lbl_update_browser) { _, _ ->
                    context.openInBrowser(info.htmlUrl)
                }
                .setNegativeButton(android.R.string.cancel, null)
        }
        builder.show()
    }
}
