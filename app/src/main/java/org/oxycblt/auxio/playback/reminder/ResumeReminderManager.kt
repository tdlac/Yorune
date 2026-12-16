/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ResumeReminderManager.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.reminder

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
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import org.oxycblt.auxio.MainActivity
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.WorkProgressStore
import timber.log.Timber as L

/**
 * Manages daily local "Continue Listening" reminders for unfinished works using
 * Android's built-in [JobScheduler] (zero extra dependencies).
 */
@Singleton
class ResumeReminderManager @Inject constructor() {
    fun isEnabled(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putBoolean(KEY_ENABLED, enabled)
        }
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return
        if (enabled) {
            val component = ComponentName(context, ResumeReminderJobService::class.java)
            val job =
                JobInfo.Builder(JOB_ID, component)
                    .setPeriodic(TimeUnit.HOURS.toMillis(24))
                    .setPersisted(false)
                    .build()
            scheduler.schedule(job)
            L.d("Scheduled daily resume reminder job")
        } else {
            scheduler.cancel(JOB_ID)
            L.d("Cancelled resume reminder job")
        }
    }

    companion object {
        private const val PREFS_NAME = "yorune_resume_reminder"
        private const val KEY_ENABLED = "enabled"
        private const val JOB_ID = 0x5952_01
        const val CHANNEL_ID = "yorune_resume_reminder"
        const val NOTIFICATION_ID = 0x5952_10
    }
}

@AndroidEntryPoint
class ResumeReminderJobService : JobService() {
    @Inject lateinit var workProgressStore: WorkProgressStore
    @Inject lateinit var musicRepository: MusicRepository
    @Inject lateinit var reminderManager: ResumeReminderManager

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!reminderManager.isEnabled(this)) {
            return false
        }
        postReminderIfUnfinished()
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    private fun postReminderIfUnfinished() {
        val progressMap = workProgressStore.progressMap.value
        val library = musicRepository.library ?: return
        val albumByUid = library.albums.associateBy { it.uid.toString() }
        val recentAlbums =
            org.oxycblt.auxio.playback.PlaybackHistoryManager.getRecentSongUids(this)
                .mapNotNull { uid -> library.findSong(uid)?.album }
                .distinctBy { it.uid }
        val album =
            recentAlbums.firstOrNull { a ->
                val p = progressMap[a.uid.toString()] ?: return@firstOrNull false
                a.songs.isNotEmpty() && p.heard.size < a.songs.size
            }
                ?: progressMap.entries
                    .firstOrNull { (uid, p) ->
                        val a = albumByUid[uid] ?: return@firstOrNull false
                        a.songs.isNotEmpty() && p.positionMs > 0L && p.heard.size < a.songs.size
                    }
                    ?.let { albumByUid[it.key] }
                ?: return
        val title = album.name.resolve(this)

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel =
                NotificationChannel(
                    ResumeReminderManager.CHANNEL_ID,
                    getString(R.string.set_resume_reminder),
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            nm.createNotificationChannel(channel)
        }

        val launchIntent =
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val pi =
            PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val notification =
            NotificationCompat.Builder(this, ResumeReminderManager.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_auxio_24)
                .setContentTitle(getString(R.string.lbl_resume_reminder_notif_title))
                .setContentText(getString(R.string.fmt_resume_reminder_notif_body, title))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

        runCatching { nm.notify(ResumeReminderManager.NOTIFICATION_ID, notification) }
            .onFailure { L.w(it, "Unable to post resume reminder notification") }
    }
}
