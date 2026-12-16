/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackLayout.kt is part of Auxio.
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

import org.oxycblt.auxio.R

/** Structural layout presets for the playback panel. */
enum class PlaybackLayoutPreset(val intCode: Int) {
    /** Large 1:1 artwork carousel with tap-to-toggle inline lyrics. */
    COVER_FIRST(0xA144),
    /** Persistent lyric workspace with compact header card and merged transport row. */
    LYRICS_FIRST(0xA145),
    /** Info-dense header card with customizable doujin work metadata summary. */
    COMPACT_INFO(0xA146);

    companion object {
        val DEFAULT = COVER_FIRST

        fun fromIntCode(code: Int): PlaybackLayoutPreset? =
            entries.firstOrNull { it.intCode == code }
    }
}

val PlaybackLayoutPreset.labelRes: Int
    get() =
        when (this) {
            PlaybackLayoutPreset.COVER_FIRST -> R.string.set_playback_layout_cover
            PlaybackLayoutPreset.LYRICS_FIRST -> R.string.set_playback_layout_lyrics
            PlaybackLayoutPreset.COMPACT_INFO -> R.string.set_playback_layout_compact
        }

/** Actions that can be selected and ordered in playback surfaces. */
enum class PlaybackBottomAction(val intCode: Int) {
    REPEAT(0xA140),
    EQUALIZER(0xA141),
    LYRICS(0xA142),
    QUEUE(0xA143),
    SHUFFLE(0xA147),
    SLEEP_TIMER(0xA148),
    BOOKMARK(0xA149),
    SPEED(0xA14A);

    companion object {
        val DEFAULT = listOf(REPEAT, EQUALIZER, LYRICS, QUEUE)

        fun fromIntCode(code: Int): PlaybackBottomAction? =
            entries.firstOrNull { it.intCode == code }

        /** Put unselected actions after the saved selection without changing its order. */
        fun withRemaining(actions: List<PlaybackBottomAction>): List<PlaybackBottomAction> {
            val normalized = actions.distinct()
            return normalized + entries.filterNot { it in normalized }
        }
    }
}

val PlaybackBottomAction.labelRes: Int
    get() =
        when (this) {
            PlaybackBottomAction.REPEAT -> R.string.set_action_mode_repeat
            PlaybackBottomAction.EQUALIZER -> R.string.lbl_equalizer
            PlaybackBottomAction.LYRICS -> R.string.lbl_lyrics
            PlaybackBottomAction.QUEUE -> R.string.lbl_queue
            PlaybackBottomAction.SHUFFLE -> R.string.lbl_shuffle
            PlaybackBottomAction.SLEEP_TIMER -> R.string.lbl_sleep_timer
            PlaybackBottomAction.BOOKMARK -> R.string.lbl_scene_bookmarks
            PlaybackBottomAction.SPEED -> R.string.lbl_playback_speed
        }

/** Stable, human-readable storage codec for the ordered bottom-action selection. */
object PlaybackBottomActionCodec {
    fun encode(actions: List<PlaybackBottomAction>): String =
        actions.distinct().joinToString(separator = ",") { it.intCode.toString() }

    fun decode(raw: String?): List<PlaybackBottomAction> {
        val actions =
            raw.orEmpty()
                .split(',')
                .mapNotNull { token -> token.trim().toIntOrNull() }
                .mapNotNull(PlaybackBottomAction::fromIntCode)
                .distinct()
        return actions.ifEmpty { PlaybackBottomAction.DEFAULT }
    }
}

/** Actions that fit the merged transport row in the lyrics-first layout. */
fun effectiveLyricsFirstActions(
    actions: List<PlaybackBottomAction>,
    capacity: Int = 2,
): List<PlaybackBottomAction> =
    actions
        .filterNot { it == PlaybackBottomAction.LYRICS || it == PlaybackBottomAction.EQUALIZER }
        .take(capacity.coerceAtLeast(0))

/**
 * Customizable metadata rows shown in the middle summary card of
 * [PlaybackLayoutPreset.COMPACT_INFO].
 */
enum class CompactMetaField(val intCode: Int) {
    RJ_CODE(0xA150),
    CIRCLE(0xA151),
    CV_AND_CAST(0xA152),
    SERIES(0xA153),
    GENRES(0xA154),
    WORK_PROGRESS(0xA155),
    BOOKMARKS(0xA156),
    AUDIO_SPEC(0xA157),
    RELEASE_DATE(0xA158);

    companion object {
        val DEFAULT = listOf(RJ_CODE, CIRCLE, WORK_PROGRESS, BOOKMARKS, AUDIO_SPEC)

        fun fromIntCode(code: Int): CompactMetaField? = entries.firstOrNull { it.intCode == code }

        /** Put unselected fields after the saved selection without changing its order. */
        fun withRemaining(fields: List<CompactMetaField>): List<CompactMetaField> {
            val normalized = fields.distinct()
            return normalized + entries.filterNot { it in normalized }
        }
    }
}

val CompactMetaField.labelRes: Int
    get() =
        when (this) {
            CompactMetaField.RJ_CODE -> R.string.lbl_compact_meta_rj_code
            CompactMetaField.CIRCLE -> R.string.lbl_compact_meta_circle
            CompactMetaField.CV_AND_CAST -> R.string.lbl_compact_meta_cv_cast
            CompactMetaField.SERIES -> R.string.lbl_compact_meta_series
            CompactMetaField.GENRES -> R.string.lbl_compact_meta_genres
            CompactMetaField.WORK_PROGRESS -> R.string.lbl_compact_meta_progress
            CompactMetaField.BOOKMARKS -> R.string.lbl_compact_meta_bookmarks
            CompactMetaField.AUDIO_SPEC -> R.string.lbl_compact_meta_audio_spec
            CompactMetaField.RELEASE_DATE -> R.string.lbl_compact_meta_release_date
        }

/** Stable, human-readable storage codec for the ordered compact-metadata selection. */
object CompactMetaFieldCodec {
    fun encode(fields: List<CompactMetaField>): String =
        fields.distinct().joinToString(separator = ",") { it.intCode.toString() }

    fun decode(raw: String?): List<CompactMetaField> {
        val fields =
            raw.orEmpty()
                .split(',')
                .mapNotNull { token -> token.trim().toIntOrNull() }
                .mapNotNull(CompactMetaField::fromIntCode)
                .distinct()
        return fields.ifEmpty { CompactMetaField.DEFAULT }
    }
}
