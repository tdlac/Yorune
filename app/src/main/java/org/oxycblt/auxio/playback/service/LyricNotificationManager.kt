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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.ForegroundServiceNotification
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.LyricRepository
import org.oxycblt.auxio.playback.lyrics.MiuiFocusLyricPayload
import org.oxycblt.auxio.playback.lyrics.MiuiIslandCapability
import org.oxycblt.auxio.playback.lyrics.MiuiStatusBarLyricEmitter
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.util.newBroadcastPendingIntent
import org.oxycblt.auxio.util.newMainPendingIntent
import timber.log.Timber as L

/**
 * System-standard MediaStyle playback notification with optional lyric rendering.
 *
 * Xiaomi integration is split the way the official documentation prescribes:
 * - OS3 (Xiaomi Hyper Island): media notifications are pulled into the island automatically by the
 *   system, which reads MediaSession metadata. When [PlaybackSettings.notificationLyricsOverride]
 *   is enabled, the current lyric line is written into title/artist so the expanded island card can
 *   render it; otherwise the real song info is preserved for lockscreen/car/Bluetooth.
 * - OS2 focus notification status bar: requires an explicit `miui.focus.param` JSON ticker payload,
 *   injected only when [MiuiIslandCapability.supportsOs2Ticker] reports support.
 * - Third-party status bar lyric modules (Lyrics Getter / HyperLyric etc.): served by the
 *   `com.miui.player.lyric` broadcast, independently switchable.
 */
@SuppressLint("RestrictedApi")
class LyricNotificationManager(
    private val context: Context,
    private val mediaSession: MediaSessionCompat,
    private val lyricRepository: LyricRepository,
    private val settings: PlaybackSettings,
) : ForegroundServiceNotification(context, CHANNEL_INFO) {

    private val notificationManager = NotificationManagerCompat.from(context)
    private val miuiEmitter = MiuiStatusBarLyricEmitter(context)

    /** Cached once: the ROM focus protocol cannot change while the service lives. */
    private val supportsOs2Ticker: Boolean by lazy {
        MiuiIslandCapability.supportsOs2Ticker(context)
    }

    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.Main + job)

    private var currentTitle: String = ""
    private var currentArtist: String = ""
    private var isPlaying: Boolean = false

    private var originalMetadata: MediaMetadataCompat? = null
    private var currentAlbumArt: Bitmap? = null

    private var lastCurrentLyricText: String = ""
    private var lastNextLyricText: String = ""

    init {
        setSmallIcon(R.drawable.ic_auxio_24)
        setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        setShowWhen(false)
        setSilent(true)
        setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        setOngoing(true)
        priority = NotificationCompat.PRIORITY_LOW

        setContentIntent(context.newMainPendingIntent())

        // 挂载标准 Media Actions（供系统播控中心、HyperOS 灵动岛胶囊使用）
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

        // Standard MediaStyle + session token: this is what HyperOS reads to auto-promote a media
        // notification into the island (official media-notification path). No fake miui.focus.*
        // keys - they match neither the OS2 `miui.focus.param` JSON nor the OS3 media auto-island
        // path, and unknown extras only risk breaking normal notification rendering.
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

        subscribeLyrics()
    }

    override val code: Int
        get() = IntegerTable.PLAYBACK_NOTIFICATION_CODE

    private fun subscribeLyrics() {
        scope.launch {
            lyricRepository.currentLyricLine.collect { line ->
                val nextLine = lyricRepository.nextLyricLine.value
                Log.d(
                    "LyricNotificationManager",
                    "Received lyric update: current='${line?.text}', next='${nextLine?.text}'",
                )
                handleLyricUpdate(line, nextLine)
            }
        }
    }

    /**
     * High-frequency throttling and diffing: compare the current and next line and skip every IPC
     * (notification rebuild, metadata rewrite, broadcast) when nothing actually changed.
     */
    private fun handleLyricUpdate(current: LyricLine?, next: LyricLine?) {
        if (!settings.notificationLyricsEnabled) {
            return
        }

        val currentText = current?.text?.trim().orEmpty()
        val secondaryText =
            current?.translation?.trim()?.replace('\n', ' ')?.ifBlank { null }
                ?: next?.text?.trim().orEmpty()

        if (currentText == lastCurrentLyricText && secondaryText == lastNextLyricText) {
            return
        }

        lastCurrentLyricText = currentText
        lastNextLyricText = secondaryText

        applyLyricToNotification(current, next)
        syncMediaSessionMetadata(current, next)

        if (currentText.isNotBlank() && settings.notificationStatusbarBroadcast) {
            miuiEmitter.emit(
                lyric = currentText,
                isPlaying = isPlaying,
                title = currentTitle,
                artist = currentArtist,
            )
        } else {
            miuiEmitter.clear()
        }

        notifySafely()
    }

    /**
     * Optionally push the current lyric line into MediaSession metadata. HyperOS renders the island
     * expanded card from MediaSession fields, so overriding TITLE/ARTIST is the only way lyrics
     * appear there - but it also replaces song info everywhere else (lockscreen, car, Bluetooth
     * AVRCP). Guarded by [PlaybackSettings.notificationLyricsOverride]; when disabled, metadata
     * stays untouched and only the notification text carries lyrics.
     */
    private fun syncMediaSessionMetadata(current: LyricLine?, next: LyricLine?) {
        if (!settings.notificationLyricsOverride) {
            return
        }
        try {
            val currentText = current?.text?.trim().orEmpty()
            val nextText =
                current?.translation?.trim()?.replace('\n', ' ')?.ifBlank { null }
                    ?: next?.text?.trim().orEmpty()

            val baseBuilder =
                originalMetadata?.let { MediaMetadataCompat.Builder(it) }
                    ?: MediaMetadataCompat.Builder()

            if (currentText.isNotBlank()) {
                val artistText = if (nextText.isNotBlank()) nextText else currentArtist
                val albumInfo =
                    when {
                        currentArtist.isNotBlank() && currentTitle.isNotBlank() ->
                            "$currentArtist - $currentTitle"
                        currentArtist.isNotBlank() -> currentArtist
                        else -> currentTitle
                    }
                baseBuilder
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentText)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artistText)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, albumInfo)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, currentText)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, artistText)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION, albumInfo)
            } else {
                // Fallback state: restore the real song title and artist.
                val originalAlbum =
                    originalMetadata?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM).orEmpty()
                baseBuilder
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, originalAlbum)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, currentTitle)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, currentArtist)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION, originalAlbum)
            }

            currentAlbumArt?.let {
                if (!it.isRecycled) {
                    baseBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, it)
                    baseBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
                }
            }

            mediaSession.setMetadata(baseBuilder.build())
        } catch (e: Exception) {
            L.w(e, "Failed to sync lyric metadata to MediaSession")
        }
    }

    /**
     * Notification text mapping: with lyrics, the title shows the current line and the body the
     * next line (or the artist when there is none), while subText keeps "artist - title". Without
     * lyrics the standard title/artist pair is restored.
     *
     * On OS2 ROMs only, the same text is also handed to the focus notification status bar through
     * the official `miui.focus.param` JSON payload. Other systems ignore it, so we never write it.
     */
    private fun applyLyricToNotification(current: LyricLine?, next: LyricLine?) {
        val currentText = current?.text?.trim().orEmpty()
        val nextText =
            current?.translation?.trim()?.replace('\n', ' ')?.ifBlank { null }
                ?: next?.text?.trim().orEmpty()

        if (currentText.isNotBlank()) {
            setContentTitle(currentText)
            val subContent = if (nextText.isNotBlank()) nextText else currentArtist
            setContentText(subContent)
            val subInfo =
                when {
                    currentArtist.isNotBlank() && currentTitle.isNotBlank() ->
                        "$currentArtist - $currentTitle"
                    currentArtist.isNotBlank() -> currentArtist
                    else -> currentTitle
                }
            setSubText(subInfo.ifBlank { null })
            putFocusTicker(currentText)
        } else {
            // Fallback state: no lyrics (or intro), restore the standard title and artist.
            setContentTitle(currentTitle)
            setContentText(currentArtist)
            setSubText(null)
            putFocusTicker("")
        }
    }

    /**
     * Inject the OS2 status bar ticker payload. Skipped entirely unless the ROM reports focus
     * protocol version 2, and dropped when the lyric is empty so a stale line cannot linger.
     */
    private fun putFocusTicker(lyric: String) {
        val extras = getExtras()
        if (!supportsOs2Ticker) {
            return
        }
        val payload = MiuiFocusLyricPayload.build(lyric, currentTitle)
        if (payload != null) {
            extras.putString(MiuiFocusLyricPayload.EXTRA_KEY, payload)
        } else {
            extras.remove(MiuiFocusLyricPayload.EXTRA_KEY)
        }
    }

    /** 更新播放元数据（歌曲名、艺术家、封面等）。 */
    fun updateMetadata(metadata: MediaMetadataCompat) {
        originalMetadata = metadata
        val title = metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata.getString(MediaMetadataCompat.METADATA_KEY_ARTIST).orEmpty()
        val albumArt =
            metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)
                ?: metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ART)

        currentTitle = title
        currentArtist = artist
        currentAlbumArt = albumArt

        if (albumArt != null && !albumArt.isRecycled) {
            setLargeIcon(albumArt)
        } else {
            setLargeIcon(EMPTY_BITMAP)
        }

        val currentLine = lyricRepository.currentLyricLine.value
        val nextLine = lyricRepository.nextLyricLine.value

        val useLyrics = settings.notificationLyricsEnabled
        val appliedCurrent = if (useLyrics) currentLine else null
        val appliedNext = if (useLyrics) nextLine else null

        lastCurrentLyricText = appliedCurrent?.text?.trim().orEmpty()
        lastNextLyricText =
            appliedCurrent?.translation?.trim()?.replace('\n', ' ')?.ifBlank { null }
                ?: appliedNext?.text?.trim().orEmpty()

        applyLyricToNotification(appliedCurrent, appliedNext)
        syncMediaSessionMetadata(appliedCurrent, appliedNext)

        if (lastCurrentLyricText.isNotBlank() && settings.notificationStatusbarBroadcast) {
            miuiEmitter.emit(
                lyric = lastCurrentLyricText,
                isPlaying = isPlaying,
                title = currentTitle,
                artist = currentArtist,
            )
        } else {
            miuiEmitter.clear()
        }

        notifySafely()
    }

    /** 更新播放/暂停状态。 */
    fun updatePlaying(playing: Boolean) {
        this.isPlaying = playing
        val iconRes = if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_24

        // 同步更新标准 Notification Action 列表中的播放状态图标
        if (mActions.size >= 2) {
            mActions[1] =
                NotificationCompat.Action.Builder(
                        iconRes,
                        context.getString(R.string.desc_play_pause),
                        context.newBroadcastPendingIntent(PlaybackActions.ACTION_PLAY_PAUSE),
                    )
                    .build()
        }

        if (playing) {
            if (lastCurrentLyricText.isNotBlank() && settings.notificationStatusbarBroadcast) {
                miuiEmitter.emit(
                    lyric = lastCurrentLyricText,
                    isPlaying = true,
                    title = currentTitle,
                    artist = currentArtist,
                )
            }
        } else {
            miuiEmitter.clear()
            if (lastCurrentLyricText.isBlank()) {
                syncMediaSessionMetadata(null, null)
            }
        }

        notifySafely()
    }

    fun updateRepeatMode(repeatMode: RepeatMode) {
        // Reserved for interface compatibility
    }

    fun updateShuffled(isShuffled: Boolean) {
        // Reserved for interface compatibility
    }

    /**
     * Re-apply notification content after a lyric-related setting changed. Diff caches are reset so
     * the next lyric tick is guaranteed to publish, and overriding metadata is rolled back to the
     * original song information as soon as [PlaybackSettings.notificationLyricsOverride] is off -
     * otherwise the island and every MediaSession consumer would keep showing the last lyric line.
     */
    fun onLyricSettingsChanged() {
        lastCurrentLyricText = ""
        lastNextLyricText = ""

        if (!settings.notificationLyricsEnabled) {
            // Lyrics off: drop any override residue and rebuild the notification with song info.
            val original = originalMetadata
            if (original != null) {
                try {
                    mediaSession.setMetadata(original)
                } catch (e: Exception) {
                    L.w(e, "Failed to restore original metadata")
                }
            }
            miuiEmitter.clear()
            applyLyricToNotification(null, null)
            notifySafely()
            return
        }

        if (!settings.notificationLyricsOverride) {
            val original = originalMetadata
            if (original != null) {
                try {
                    mediaSession.setMetadata(original)
                } catch (e: Exception) {
                    L.w(e, "Failed to restore original metadata")
                }
            }
        }

        val currentLine = lyricRepository.currentLyricLine.value
        val nextLine = lyricRepository.nextLyricLine.value
        applyLyricToNotification(currentLine, nextLine)
        syncMediaSessionMetadata(currentLine, nextLine)
        notifySafely()
    }

    fun setForegroundActive(active: Boolean) {
        if (!active) {
            miuiEmitter.clear()
        }
    }

    fun release() {
        job.cancel()
        miuiEmitter.clear()
    }

    private fun notifySafely() {
        try {
            notificationManager.notify(code, build())
        } catch (e: Exception) {
            L.w(e, "Failed to update lyric notification")
        }
    }

    companion object {
        const val KEY_PARENT = BuildConfig.APPLICATION_ID + ".metadata.PARENT"

        private val CHANNEL_INFO =
            ForegroundServiceNotification.ChannelInfo(
                id = BuildConfig.APPLICATION_ID + ".channel.PLAYBACK",
                nameRes = R.string.lbl_playback,
            )

        private val EMPTY_BITMAP = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
    }
}
