/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * PlaybackSettings.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.lyrics.FloatingLyricsStyle
import org.oxycblt.auxio.playback.lyrics.LyricDisplayMode
import org.oxycblt.auxio.playback.lyrics.floatingLyricFontSizeDsFromLegacy
import org.oxycblt.auxio.playback.lyrics.floatingLyricRgb
import org.oxycblt.auxio.playback.lyrics.floatingLyricTextColorFromLegacyIndex
import org.oxycblt.auxio.playback.replaygain.ReplayGainMode
import org.oxycblt.auxio.playback.replaygain.ReplayGainPreAmp
import org.oxycblt.auxio.settings.Settings
import timber.log.Timber as L

/**
 * User configuration specific to the playback system.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
interface PlaybackSettings : Settings<PlaybackSettings.Listener> {
    /** The action to display on the playback bar. */
    val barAction: ActionMode
    /** The structural layout preset for the playback panel. */
    var layoutPreset: PlaybackLayoutPreset
    /** The selected playback actions, in display order. */
    var bottomActions: List<PlaybackBottomAction>
    /** The selected doujin metadata rows in compact playback layout, in display order. */
    var compactMetaFields: List<CompactMetaField>
    /** Whether playback accents follow the current cover. */
    var coverAccentEnabled: Boolean
    /** Whether to start playback when a headset is plugged in. */
    val headsetAutoplay: Boolean
    /** Whether to silence playback when audio would come out of the phone's own speaker. */
    val muteOnSpeaker: Boolean
    /** The current ReplayGain configuration. */
    val replayGainMode: ReplayGainMode
    /** The current ReplayGain pre-amp configuration. */
    var replayGainPreAmp: ReplayGainPreAmp
    /** How to play a song from a general list of songs, specified by [PlaySong] */
    val playInListWith: PlaySong
    /**
     * How to play a song from a parent item, specified by [PlaySong]. Null if to delegate to the UI
     * context.
     */
    val inParentPlaybackMode: PlaySong?
    /** Whether to keep shuffle on when playing a new Song. */
    val keepShuffle: Boolean
    /** Whether to rewind when the skip previous button is pressed before skipping back. */
    val rewindWithPrev: Boolean
    /**
     * How far into a track "skip previous" still rewinds instead of going back, in milliseconds.
     */
    val prevRewindWindowMs: Long
    /** Whether a song should pause after every repeat. */
    val pauseOnRepeat: Boolean
    /** Whether to maintain the play/pause state when skipping or editing the queue */
    val rememberPause: Boolean
    /** Whether to resume a song at the position it was skipped away from. */
    val rememberPosition: Boolean
    /** Whether listening time and per-play events are written to disk at all. */
    val recordListenStats: Boolean
    /** Whether to always exit when task is removed, even if playing. */
    val exitOnTaskRemoval: Boolean
    /** Whether desktop floating lyrics is enabled. */
    var floatingLyricsEnabled: Boolean
    /** Whether desktop floating lyrics is locked into touch-through mode. */
    var floatingLyricsLocked: Boolean
    /** The saved X coordinate of the floating lyrics window. */
    var floatingLyricsX: Int
    /** The saved Y coordinate of the floating lyrics window. */
    var floatingLyricsY: Int
    /** The appearance of the floating lyrics window. */
    var floatingLyricsStyle: FloatingLyricsStyle
    /** Whether to render lyrics into the playback notification. */
    val notificationLyricsEnabled: Boolean
    /**
     * Whether to push the current lyric line into MediaSession title/artist fields. Required for
     * the Xiaomi media island to show lyrics, but lockscreen and car displays lose song info.
     */
    var notificationLyricsOverride: Boolean
    /** Whether to broadcast lyrics through the miui status bar lyric protocol. */
    var notificationStatusbarBroadcast: Boolean
    /** How multilingual lyric tracks are displayed when multiple sidecar files exist. */
    var lyricDisplayMode: LyricDisplayMode
    /** Playback speed multiplier (0.5f..2.0f). */
    var playbackSpeed: Float

    interface Listener {
        /** Called when one of the ReplayGain configurations have changed. */
        fun onReplayGainSettingsChanged() {}

        /** Called when [barAction] has changed. */
        fun onBarActionChanged() {}

        /** Called when the playback layout or bottom-action configuration has changed. */
        fun onPlaybackLayoutChanged() {}

        /** Called when [coverAccentEnabled] has changed. */
        fun onPlaybackAccentChanged() {}

        /** Called when [muteOnSpeaker] has changed. */
        fun onMuteOnSpeakerChanged() {}

        /** Called when [pauseOnRepeat] has changed. */
        fun onPauseOnRepeatChanged() {}

        /** Called when floating lyrics settings have changed. */
        fun onFloatingLyricsSettingsChanged() {}

        /** Called when notification lyrics settings have changed. */
        fun onNotificationLyricsSettingsChanged() {}

        /** Called when [lyricDisplayMode] has changed. */
        fun onLyricDisplayModeChanged() {}

        /** Called when [playbackSpeed] has changed. */
        fun onPlaybackSpeedChanged() {}
    }
}

class PlaybackSettingsImpl @Inject constructor(@ApplicationContext context: Context) :
    Settings.Impl<PlaybackSettings.Listener>(context), PlaybackSettings {
    override val playInListWith: PlaySong
        get() =
            PlaySong.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_play_in_list_with),
                    Int.MIN_VALUE,
                )
            ) ?: PlaySong.FromAll

    override val inParentPlaybackMode: PlaySong?
        get() =
            PlaySong.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_play_in_parent_with),
                    Int.MIN_VALUE,
                )
            )

    override val barAction: ActionMode
        get() =
            ActionMode.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_bar_action), Int.MIN_VALUE)
            ) ?: ActionMode.NEXT

    override var layoutPreset: PlaybackLayoutPreset
        get() {
            val saved =
                PlaybackLayoutPreset.fromIntCode(
                    sharedPreferences.getInt(
                        getString(R.string.set_key_playback_layout),
                        Int.MIN_VALUE,
                    )
                ) ?: PlaybackLayoutPreset.DEFAULT
            return if (saved == PlaybackLayoutPreset.COMPACT_INFO) {
                PlaybackLayoutPreset.COVER_FIRST
            } else {
                saved
            }
        }
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_playback_layout), value.intCode)
                apply()
            }
        }

    override var bottomActions: List<PlaybackBottomAction>
        get() =
            PlaybackBottomActionCodec.decode(
                sharedPreferences.getString(
                    getString(R.string.set_key_playback_bottom_actions),
                    null,
                )
            )
        set(value) {
            val normalized = value.distinct().ifEmpty { PlaybackBottomAction.DEFAULT }
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_playback_bottom_actions),
                    PlaybackBottomActionCodec.encode(normalized),
                )
                apply()
            }
        }

    override var compactMetaFields: List<CompactMetaField>
        get() =
            CompactMetaFieldCodec.decode(
                sharedPreferences.getString(
                    getString(R.string.set_key_compact_meta_fields),
                    null,
                )
            )
        set(value) {
            val normalized = value.distinct().ifEmpty { CompactMetaField.DEFAULT }
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_compact_meta_fields),
                    CompactMetaFieldCodec.encode(normalized),
                )
                apply()
            }
        }

    override var coverAccentEnabled: Boolean
        get() =
            sharedPreferences.getBoolean(getString(R.string.set_key_playback_cover_accent), false)
        set(value) {
            sharedPreferences.edit {
                putBoolean(getString(R.string.set_key_playback_cover_accent), value)
                apply()
            }
        }

    override val headsetAutoplay: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_headset_autoplay), false)

    override val muteOnSpeaker: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_mute_on_speaker), false)

    override val replayGainMode: ReplayGainMode
        get() =
            ReplayGainMode.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_replay_gain), Int.MIN_VALUE)
            ) ?: ReplayGainMode.DYNAMIC

    override var replayGainPreAmp: ReplayGainPreAmp
        get() =
            ReplayGainPreAmp(
                sharedPreferences.getFloat(getString(R.string.set_key_pre_amp_with), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_pre_amp_without), 0f),
            )
        set(value) {
            sharedPreferences.edit {
                putFloat(getString(R.string.set_key_pre_amp_with), value.with)
                putFloat(getString(R.string.set_key_pre_amp_without), value.without)
                apply()
            }
        }

    override val keepShuffle: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_keep_shuffle), true)

    override val rewindWithPrev: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_rewind_prev), true)

    // Media3's 3 second default is tuned for pop songs. A 20-40 minute drama track needs a much
    // wider window before "back" should mean "the previous track".
    override val prevRewindWindowMs: Long
        get() = sharedPreferences.getInt(getString(R.string.set_key_prev_rewind_window), 10) * 1000L

    override val pauseOnRepeat: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_repeat_pause), false)

    override val rememberPause: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_remember_pause), false)

    override val rememberPosition: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_remember_position), true)

    override val recordListenStats: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_record_listen_stats), true)

    override val exitOnTaskRemoval: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_task_exit), false)

    override var floatingLyricsEnabled: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_floating_lyrics), false)
        set(value) {
            sharedPreferences.edit {
                putBoolean(getString(R.string.set_key_floating_lyrics), value)
                apply()
            }
        }

    override var floatingLyricsLocked: Boolean
        get() =
            sharedPreferences.getBoolean(getString(R.string.set_key_floating_lyrics_locked), false)
        set(value) {
            sharedPreferences.edit {
                putBoolean(getString(R.string.set_key_floating_lyrics_locked), value)
                apply()
            }
        }

    override var floatingLyricsX: Int
        get() = sharedPreferences.getInt(getString(R.string.set_key_floating_lyrics_x), -1)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_floating_lyrics_x), value)
                apply()
            }
        }

    override var floatingLyricsY: Int
        get() = sharedPreferences.getInt(getString(R.string.set_key_floating_lyrics_y), -1)
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_floating_lyrics_y), value)
                apply()
            }
        }

    override var floatingLyricsStyle: FloatingLyricsStyle
        get() {
            val colorKey = getString(R.string.set_key_floating_lyrics_text_color)
            return FloatingLyricsStyle(
                fontSizeSp =
                    sharedPreferences
                        .getInt(
                            getString(R.string.set_key_floating_lyrics_font_size_ds),
                            FloatingLyricsStyle.DEFAULT.fontSizeDs,
                        )
                        .toFloat() / 10f,
                // 旧版本只存 5 色索引，ARGB key 缺席时用它兜一次，之后不再读旧 key。
                textColorArgb =
                    if (sharedPreferences.contains(colorKey)) {
                        sharedPreferences.getInt(
                            colorKey,
                            FloatingLyricsStyle.DEFAULT.textColorArgb,
                        )
                    } else {
                        floatingLyricTextColorFromLegacyIndex(
                            sharedPreferences.getInt(
                                getString(R.string.set_key_floating_lyrics_color),
                                0,
                            )
                        )
                    },
                textOpacityPercent =
                    sharedPreferences.getInt(
                        getString(R.string.set_key_floating_lyrics_opacity),
                        FloatingLyricsStyle.DEFAULT.textOpacityPercent,
                    ),
                shadowStrengthPercent =
                    sharedPreferences.getInt(
                        getString(R.string.set_key_floating_lyrics_shadow),
                        FloatingLyricsStyle.DEFAULT.shadowStrengthPercent,
                    ),
                backgroundColorArgb =
                    sharedPreferences.getInt(
                        getString(R.string.set_key_floating_lyrics_bg_color),
                        FloatingLyricsStyle.DEFAULT.backgroundColorArgb,
                    ),
                backgroundOpacityPercent =
                    sharedPreferences.getInt(
                        getString(R.string.set_key_floating_lyrics_background),
                        FloatingLyricsStyle.DEFAULT.backgroundOpacityPercent,
                    ),
                dualLine =
                    sharedPreferences.getBoolean(
                        getString(R.string.set_key_floating_lyrics_dual_line),
                        FloatingLyricsStyle.DEFAULT.dualLine,
                    ),
            )
        }
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_floating_lyrics_font_size_ds), value.fontSizeDs)
                putInt(
                    getString(R.string.set_key_floating_lyrics_text_color),
                    floatingLyricRgb(value.textColorArgb),
                )
                putInt(
                    getString(R.string.set_key_floating_lyrics_opacity),
                    value.textOpacityPercent,
                )
                putInt(
                    getString(R.string.set_key_floating_lyrics_shadow),
                    value.shadowStrengthPercent,
                )
                putInt(
                    getString(R.string.set_key_floating_lyrics_bg_color),
                    floatingLyricRgb(value.backgroundColorArgb),
                )
                putInt(
                    getString(R.string.set_key_floating_lyrics_background),
                    value.backgroundOpacityPercent,
                )
                putBoolean(getString(R.string.set_key_floating_lyrics_dual_line), value.dualLine)
                apply()
            }
        }

    override val notificationLyricsEnabled: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_notification_lyrics), true)

    override var notificationLyricsOverride: Boolean
        get() =
            sharedPreferences.getBoolean(
                getString(R.string.set_key_notification_lyrics_override),
                false,
            )
        set(value) {
            sharedPreferences.edit {
                putBoolean(getString(R.string.set_key_notification_lyrics_override), value)
                apply()
            }
        }

    override var notificationStatusbarBroadcast: Boolean
        get() =
            sharedPreferences.getBoolean(
                getString(R.string.set_key_notification_statusbar_lyrics),
                false,
            )
        set(value) {
            sharedPreferences.edit {
                putBoolean(getString(R.string.set_key_notification_statusbar_lyrics), value)
                apply()
            }
        }

    override var lyricDisplayMode: LyricDisplayMode
        get() =
            LyricDisplayMode.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_lyric_display_mode),
                    LyricDisplayMode.BILINGUAL.intCode,
                )
            ) ?: LyricDisplayMode.BILINGUAL
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_lyric_display_mode), value.intCode)
                apply()
            }
        }

    override fun migrate() {
        // MusicMode was converted to PlaySong in 3.2.0
        fun Int.migrateMusicMode() =
            when (this) {
                IntegerTable.MUSIC_MODE_SONGS -> PlaySong.FromAll
                IntegerTable.MUSIC_MODE_ALBUMS -> PlaySong.FromAlbum
                IntegerTable.MUSIC_MODE_ARTISTS -> PlaySong.FromArtist(null)
                IntegerTable.MUSIC_MODE_GENRES -> PlaySong.FromGenre(null)
                else -> null
            }

        // The floating lyrics font size moved from 4 fixed integer steps to a continuous slider.
        val legacyFontSizeKey = getString(R.string.set_key_floating_lyrics_font_size)
        val fontSizeDsKey = getString(R.string.set_key_floating_lyrics_font_size_ds)
        if (
            !sharedPreferences.contains(fontSizeDsKey) &&
                sharedPreferences.contains(legacyFontSizeKey)
        ) {
            L.d("Migrating floating lyrics font size")

            val legacySp =
                sharedPreferences.getInt(legacyFontSizeKey, FloatingLyricsStyle.DEFAULT.fontSizeDs)

            sharedPreferences.edit {
                putInt(fontSizeDsKey, floatingLyricFontSizeDsFromLegacy(legacySp))
                remove(legacyFontSizeKey)
                apply()
            }
        }

        if (sharedPreferences.contains(OLD_KEY_LIB_MUSIC_PLAYBACK_MODE)) {
            L.d("Migrating $OLD_KEY_LIB_MUSIC_PLAYBACK_MODE")

            val mode =
                sharedPreferences
                    .getInt(OLD_KEY_LIB_MUSIC_PLAYBACK_MODE, Int.MIN_VALUE)
                    .migrateMusicMode()

            sharedPreferences.edit {
                putInt(
                    getString(R.string.set_key_play_in_list_with),
                    mode?.intCode ?: Int.MIN_VALUE,
                )
                remove(OLD_KEY_LIB_MUSIC_PLAYBACK_MODE)
                apply()
            }
        }

        if (sharedPreferences.contains(OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE)) {
            L.d("Migrating $OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE")

            val mode =
                sharedPreferences
                    .getInt(OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE, Int.MIN_VALUE)
                    .migrateMusicMode()

            sharedPreferences.edit {
                putInt(
                    getString(R.string.set_key_play_in_parent_with),
                    mode?.intCode ?: Int.MIN_VALUE,
                )
                remove(OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE)
                apply()
            }
        }
    }

    override fun onSettingChanged(key: String, listener: PlaybackSettings.Listener) {
        when (key) {
            getString(R.string.set_key_replay_gain),
            getString(R.string.set_key_pre_amp_with),
            getString(R.string.set_key_pre_amp_without) -> {
                L.d("Dispatching ReplayGain setting change")
                listener.onReplayGainSettingsChanged()
            }
            getString(R.string.set_key_bar_action) -> {
                L.d("Dispatching bar action change")
                listener.onBarActionChanged()
            }
            getString(R.string.set_key_playback_layout),
            getString(R.string.set_key_playback_bottom_actions),
            getString(R.string.set_key_compact_meta_fields) -> {
                L.d("Dispatching playback layout change")
                listener.onPlaybackLayoutChanged()
            }
            getString(R.string.set_key_playback_cover_accent) -> {
                L.d("Dispatching playback accent change")
                listener.onPlaybackAccentChanged()
            }
            getString(R.string.set_key_mute_on_speaker) -> {
                L.d("Dispatching speaker mute setting change")
                listener.onMuteOnSpeakerChanged()
            }
            getString(R.string.set_key_repeat_pause) -> {
                L.d("Dispatching pause on repeat change")
                listener.onPauseOnRepeatChanged()
            }
            getString(R.string.set_key_floating_lyrics),
            getString(R.string.set_key_floating_lyrics_locked),
            getString(R.string.set_key_floating_lyrics_font_size_ds),
            getString(R.string.set_key_floating_lyrics_opacity),
            getString(R.string.set_key_floating_lyrics_background),
            getString(R.string.set_key_floating_lyrics_color),
            getString(R.string.set_key_floating_lyrics_dual_line) -> {
                L.d("Dispatching floating lyrics setting change")
                listener.onFloatingLyricsSettingsChanged()
            }
            getString(R.string.set_key_notification_lyrics),
            getString(R.string.set_key_notification_lyrics_override),
            getString(R.string.set_key_notification_statusbar_lyrics) -> {
                L.d("Dispatching notification lyrics setting change")
                listener.onNotificationLyricsSettingsChanged()
            }
            getString(R.string.set_key_lyric_display_mode) -> {
                L.d("Dispatching lyric display mode change")
                listener.onLyricDisplayModeChanged()
            }
            KEY_PLAYBACK_SPEED -> {
                L.d("Dispatching playback speed change")
                listener.onPlaybackSpeedChanged()
            }
        }
    }

    override var playbackSpeed: Float
        get() = sharedPreferences.getFloat(KEY_PLAYBACK_SPEED, 1.0f).coerceIn(0.5f, 2.0f)
        set(value) {
            sharedPreferences.edit {
                putFloat(KEY_PLAYBACK_SPEED, value.coerceIn(0.5f, 2.0f))
                apply()
            }
        }

    private companion object {
        const val OLD_KEY_LIB_MUSIC_PLAYBACK_MODE = "auxio_library_playback_mode"
        const val OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE = "auxio_detail_playback_mode"
        const val KEY_PLAYBACK_SPEED = "yorune_playback_speed"
    }
}
