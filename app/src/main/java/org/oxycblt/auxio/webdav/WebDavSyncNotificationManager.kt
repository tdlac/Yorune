/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavSyncNotificationManager.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.newMainPendingIntent

internal enum class CloudSyncNotifPhase {
    SCANNING,
    COMPARING,
    PARSING,
    COMPLETED,
}

/**
 * Rate-limits repeated progress updates within the same active sync phase while always letting
 * phase transitions and completion notifications through immediately.
 */
internal class WebDavSyncNotificationThrottle(
    private val minUpdateIntervalMs: Long = MIN_UPDATE_INTERVAL_MS,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var lastPhase: CloudSyncNotifPhase? = null
    private var lastNotifyAtMs: Long = -1L

    @Synchronized
    fun shouldNotify(state: WebDavSyncState): Boolean {
        val phase = phaseOf(state)
        val now = elapsedRealtimeMs()
        val isTerminal = phase == CloudSyncNotifPhase.COMPLETED
        val phaseChanged = phase != lastPhase
        if (!isTerminal && !phaseChanged && lastNotifyAtMs >= 0L && (now - lastNotifyAtMs) < minUpdateIntervalMs) {
            return false
        }
        lastPhase = phase
        lastNotifyAtMs = now
        return true
    }

    @Synchronized
    fun reset() {
        lastPhase = null
        lastNotifyAtMs = -1L
    }

    private fun phaseOf(state: WebDavSyncState): CloudSyncNotifPhase =
        when (state) {
            is WebDavSyncState.Indexing ->
                when (state.progress) {
                    is WebDavSyncProgress.Scanning -> CloudSyncNotifPhase.SCANNING
                    is WebDavSyncProgress.Comparing -> CloudSyncNotifPhase.COMPARING
                    is WebDavSyncProgress.Parsing -> CloudSyncNotifPhase.PARSING
                }
            is WebDavSyncState.Completed -> CloudSyncNotifPhase.COMPLETED
        }

    companion object {
        const val MIN_UPDATE_INTERVAL_MS = 500L
    }
}

/**
 * Posts cloud library scan/sync progress and completion into an independent system notification
 * channel so it remains visible even while media playback occupies the foreground service slot.
 */
@Singleton
class WebDavSyncNotificationManager
@Inject
constructor(@ApplicationContext private val context: Context) {
    private val notificationManager = NotificationManagerCompat.from(context)
    private val throttle = WebDavSyncNotificationThrottle()

    @Volatile private var channelCreated = false
    @Volatile private var lastState: WebDavSyncState? = null

    fun update(state: WebDavSyncState?) {
        if (state == null) {
            cancel()
            return
        }
        lastState = state
        if (!throttle.shouldNotify(state)) {
            return
        }
        postNotification(state)
    }

    fun repostIfActive() {
        val current = lastState
        if (current is WebDavSyncState.Indexing) {
            postNotification(current)
        }
    }

    fun cancel() {
        throttle.reset()
        lastState = null
        runCatching { notificationManager.cancel(IntegerTable.CLOUD_SYNC_NOTIFICATION_CODE) }
    }

    @SuppressLint("MissingPermission")
    private fun postNotification(state: WebDavSyncState) {
        if (!hasNotificationPermission()) {
            return
        }
        ensureChannel()
        val builder =
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_indexer_24)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(context.newMainPendingIntent())

        when (state) {
            is WebDavSyncState.Indexing -> {
                builder
                    .setOngoing(true)
                    .setAutoCancel(false)
                    .setContentTitle(context.getString(R.string.lbl_cloud_sync_running))
                val text =
                    when (val p = state.progress) {
                        is WebDavSyncProgress.Scanning -> {
                            builder.setProgress(0, 0, true)
                            context.getString(R.string.lbl_webdav_scanning_format, p.dirs, p.files)
                        }
                        is WebDavSyncProgress.Comparing -> {
                            if (p.total > 0) {
                                builder.setProgress(p.total, p.current.coerceIn(0, p.total), false)
                            } else {
                                builder.setProgress(0, 0, true)
                            }
                            context.getString(R.string.lbl_webdav_comparing_format, p.current, p.total)
                        }
                        is WebDavSyncProgress.Parsing -> {
                            if (p.total > 0) {
                                builder.setProgress(p.total, p.current.coerceIn(0, p.total), false)
                                context.getString(R.string.lbl_webdav_parsing, p.current, p.total)
                            } else {
                                builder.setProgress(0, 0, true)
                                context.getString(R.string.lbl_webdav_parsing_format, p.updatedCount)
                            }
                        }
                    }
                builder.setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            }
            is WebDavSyncState.Completed -> {
                builder.setOngoing(false).setAutoCancel(true).setProgress(0, 0, false)
                val error = state.error
                if (error != null) {
                    val text =
                        context.getString(
                            R.string.msg_webdav_sync_failed,
                            error.localizedMessage ?: error.message.orEmpty(),
                        )
                    builder
                        .setContentTitle(context.getString(R.string.lbl_webdav_progress_failed))
                        .setContentText(text)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                } else {
                    val text =
                        context.getString(
                            R.string.msg_webdav_sync_incremental,
                            state.totalSongs,
                            state.updated,
                            state.unchanged,
                            state.scanDurationSec,
                        )
                    builder
                        .setContentTitle(context.getString(R.string.lbl_webdav_progress_done))
                        .setContentText(text)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                }
            }
        }

        runCatching {
            notificationManager.notify(IntegerTable.CLOUD_SYNC_NOTIFICATION_CODE, builder.build())
        }
    }

    private fun ensureChannel() {
        if (channelCreated) return
        val channel =
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.lbl_cloud_sync_channel))
                .setLightsEnabled(false)
                .setVibrationEnabled(false)
                .setShowBadge(false)
                .build()
        notificationManager.createNotificationChannel(channel)
        channelCreated = true
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

    private companion object {
        const val CHANNEL_ID = BuildConfig.APPLICATION_ID + ".channel.CLOUD_SYNC"
    }
}
