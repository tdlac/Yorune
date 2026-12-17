/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ApkDownloader.kt is part of Auxio.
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

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.security.MessageDigest
import org.oxycblt.auxio.R
import timber.log.Timber as L

private const val APK_MIME = "application/vnd.android.package-archive"

/**
 * Downloads the selected GitHub release asset with the system downloader, keeping the public
 * release URL intact so GitHub still records the download. Completion is handled by
 * [ApkDownloadReceiver], which verifies the published digest before handing the APK to the
 * system installer.
 */
object ApkDownloader {
    fun start(context: Context, info: UpdateInfo) {
        val url = info.downloadUrl
        if (url == null) {
            context.openInBrowser(info.htmlUrl)
            return
        }
        val manager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: run {
                    context.showToast(R.string.err_update_download_failed)
                    return
                }
        val fileName = apkFileName(url, info.version)
        val request =
            DownloadManager.Request(Uri.parse(url))
                .setTitle(context.getString(R.string.lbl_update_available, info.version))
                .setDescription(context.getString(R.string.msg_update_download_started))
                .setMimeType(APK_MIME)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)
        val id =
            runCatching { manager.enqueue(request) }
                .getOrElse {
                    L.w(it, "Could not enqueue APK download")
                    context.showToast(R.string.err_update_download_failed)
                    return
                }
        UpdatePrefs.recordPendingDownload(context, id, info.sha256)
        context.showToast(R.string.msg_update_download_started)
    }

    /** Only react to the download this app actually queued. Internal for tests and the receiver. */
    internal fun handleCompleted(context: Context, intent: Intent) {
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id == -1L || id != UpdatePrefs.pendingDownloadId(context)) return
        // Read the digest before clearing the pending record.
        val expectedSha = UpdatePrefs.pendingSha256(context)
        UpdatePrefs.clearPendingDownload(context)

        val manager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: return
        val cursor = manager.query(DownloadManager.Query().setFilterById(id))
        val status =
            cursor.use { c ->
                if (c.moveToFirst()) {
                    c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                } else {
                    DownloadManager.STATUS_FAILED
                }
            }
        if (status != DownloadManager.STATUS_SUCCESSFUL) {
            L.w("Update download $id ended with status $status")
            context.showToast(R.string.err_update_download_failed)
            return
        }
        if (expectedSha != null && !digestMatches(context, manager, id, expectedSha)) {
            manager.remove(id)
            L.w("Update download $id failed SHA-256 verification")
            context.showToast(R.string.err_update_download_corrupt)
            return
        }
        install(context, manager, id)
    }

    private fun digestMatches(
        context: Context,
        manager: DownloadManager,
        id: Long,
        expected: String,
    ): Boolean {
        val uri = manager.getUriForDownloadedFile(id) ?: return false
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = context.contentResolver.openInputStream(uri) ?: return false
        stream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
    }

    private fun install(context: Context, manager: DownloadManager, id: Long) {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
        ) {
            val settings =
                Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(settings) }
                .onFailure { L.w(it, "Could not open unknown sources settings") }
            context.showToast(R.string.msg_update_allow_install)
            return
        }
        val uri =
            manager.getUriForDownloadedFile(id)
                ?: run {
                    context.showToast(R.string.err_update_install_failed)
                    return
                }
        val intent =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        for (activity in context.packageManager.queryIntentActivities(intent, 0)) {
            runCatching {
                context.grantUriPermission(
                    activity.activityInfo.packageName,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        runCatching { context.startActivity(intent) }
            .onFailure {
                L.w(it, "Could not start APK installer")
                context.showToast(R.string.err_update_install_failed)
            }
    }

    private fun apkFileName(url: String, version: String): String {
        val raw = url.substringAfterLast('/', "").substringBefore('?')
        val safe = raw.filter { it.isLetterOrDigit() || it in ".-_" }.take(80)
        return safe.takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: "Yorune-${version.filter { it.isLetterOrDigit() || it in ".-_" }}.apk"
    }
}

/** Receives the system download completion broadcast for update APKs. */
class ApkDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) {
            ApkDownloader.handleCompleted(context.applicationContext, intent)
        }
    }
}
