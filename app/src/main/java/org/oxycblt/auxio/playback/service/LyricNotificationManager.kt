/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricNotificationManager.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media.app.NotificationCompat.MediaStyle
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.ForegroundServiceNotification
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.util.newBroadcastPendingIntent
import org.oxycblt.auxio.util.newMainPendingIntent
import timber.log.Timber as L

/**
 * System-standard MediaStyle playback notification bound to [MediaSessionCompat].
 *
 * Always preserves the real song title, artist, and artwork without overriding [MediaSessionCompat]
 * metadata.
 */
@SuppressLint("RestrictedApi")
class LyricNotificationManager(
    private val context: Context,
    mediaSession: MediaSessionCompat,
) : ForegroundServiceNotification(context, CHANNEL_INFO) {

    private val notificationManager = NotificationManagerCompat.from(context)

    init {
        runCatching {
            notificationManager.cancel(LEGACY_LYRIC_NOTIFICATION_CODE)
            notificationManager.deleteNotificationChannel(LEGACY_LYRIC_CHANNEL_ID)
        }

        setSmallIcon(R.drawable.ic_auxio_24)
        setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        setShowWhen(false)
        setSilent(true)
        setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        setOngoing(true)
        priority = NotificationCompat.PRIORITY_LOW

        setContentIntent(context.newMainPendingIntent())

        addAction(
            NotificationCompat.Action.Builder(
                    R.drawable.ic_skip_prev_24,
                    context.getString(R.string.desc_skip_prev),
                    context.newBroadcastPendingIntent(PlaybackActions.ACTION_SKIP_PREV),
                )
                .build()
        )
        addAction(
            NotificationCompat.Action.Builder(
                    R.drawable.ic_pause_24,
                    context.getString(R.string.desc_play_pause),
                    context.newBroadcastPendingIntent(PlaybackActions.ACTION_PLAY_PAUSE),
                )
                .build()
        )
        addAction(
            NotificationCompat.Action.Builder(
                    R.drawable.ic_skip_next_24,
                    context.getString(R.string.desc_skip_next),
                    context.newBroadcastPendingIntent(PlaybackActions.ACTION_SKIP_NEXT),
                )
                .build()
        )

        val mediaStyle =
            MediaStyle()
                .setMediaSession(mediaSession.sessionToken)
                .setShowActionsInCompactView(0, 1, 2)
        setStyle(mediaStyle)

        val sessionExtras =
            Bundle().apply {
                putParcelable(NotificationCompat.EXTRA_MEDIA_SESSION, mediaSession.sessionToken)
            }
        addExtras(sessionExtras)
    }

    override val code: Int
        get() = IntegerTable.PLAYBACK_NOTIFICATION_CODE

    /** 更新播放元数据（歌曲名、艺术家、封面等）。 */
    fun updateMetadata(metadata: MediaMetadataCompat) {
        val title = metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata.getString(MediaMetadataCompat.METADATA_KEY_ARTIST).orEmpty()
        val albumArt =
            metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)
                ?: metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ART)

        setContentTitle(title)
        setContentText(artist)
        setSubText(null)
        if (albumArt != null && !albumArt.isRecycled) {
            setLargeIcon(albumArt)
        } else {
            setLargeIcon(EMPTY_BITMAP)
        }

        notifySafely()
    }

    /** 更新播放/暂停状态。 */
    fun updatePlaying(playing: Boolean) {
        val iconRes = if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_24

        if (mActions.size >= 2) {
            mActions[1] =
                NotificationCompat.Action.Builder(
                        iconRes,
                        context.getString(R.string.desc_play_pause),
                        context.newBroadcastPendingIntent(PlaybackActions.ACTION_PLAY_PAUSE),
                    )
                    .build()
        }

        notifySafely()
    }

    fun updateRepeatMode(repeatMode: RepeatMode) {
        // Reserved for interface compatibility
    }

    fun updateShuffled(isShuffled: Boolean) {
        // Reserved for interface compatibility
    }

    fun setForegroundActive(active: Boolean) {
        // Reserved for interface compatibility
    }

    fun release() {
        // Nothing additional to release
    }

    private fun notifySafely() {
        try {
            notificationManager.notify(code, build())
        } catch (e: Exception) {
            L.w(e, "Failed to update playback notification")
        }
    }

    companion object {
        const val KEY_PARENT = BuildConfig.APPLICATION_ID + ".metadata.PARENT"

        private val CHANNEL_INFO =
            ForegroundServiceNotification.ChannelInfo(
                id = BuildConfig.APPLICATION_ID + ".channel.PLAYBACK",
                nameRes = R.string.lbl_playback,
            )

        private const val LEGACY_LYRIC_CHANNEL_ID = BuildConfig.APPLICATION_ID + ".channel.LYRICS"
        private const val LEGACY_LYRIC_NOTIFICATION_CODE = 0xA0A4

        private val EMPTY_BITMAP: Bitmap by lazy {
            Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        }
    }
}
