/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumViewConfig.kt is part of Auxio.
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

package org.oxycblt.auxio.list

import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.WorkProgressStore
import org.oxycblt.musikr.Album

enum class AlbumViewDensity(val code: Int) {
    COMFORTABLE(0xB100),
    COMPACT(0xB101);

    companion object {
        val DEFAULT = COMFORTABLE

        fun fromCode(code: Int): AlbumViewDensity? = entries.firstOrNull { it.code == code }
    }
}

enum class AlbumListenFilter(val code: Int) {
    ALL(0xB110),
    UNPLAYED(0xB111),
    IN_PROGRESS(0xB112),
    COMPLETED(0xB113);

    companion object {
        val DEFAULT = ALL

        fun fromCode(code: Int): AlbumListenFilter? = entries.firstOrNull { it.code == code }
    }
}

val AlbumListenFilter.labelRes: Int
    get() = when (this) {
        AlbumListenFilter.ALL -> R.string.lbl_filter_all
        AlbumListenFilter.UNPLAYED -> R.string.lbl_album_unplayed
        AlbumListenFilter.IN_PROGRESS -> R.string.lbl_album_in_progress
        AlbumListenFilter.COMPLETED -> R.string.lbl_album_completed
    }

enum class AlbumGroupBy(val code: Int) {
    NONE(0xB150),
    SERIES(0xB151),
    CIRCLE(0xB152),
    CV(0xB153),
    RELEASE_YEAR(0xB154);

    companion object {
        val DEFAULT = NONE

        fun fromCode(code: Int): AlbumGroupBy? = entries.firstOrNull { it.code == code }
    }
}

val AlbumGroupBy.labelRes: Int
    get() = when (this) {
        AlbumGroupBy.NONE -> R.string.lbl_group_none
        AlbumGroupBy.SERIES -> R.string.lbl_group_series
        AlbumGroupBy.CIRCLE -> R.string.lbl_circle
        AlbumGroupBy.CV -> R.string.lbl_cv
        AlbumGroupBy.RELEASE_YEAR -> R.string.lbl_group_release_year
    }

val AlbumGroupBy.uncategorizedLabelRes: Int
    get() = when (this) {
        AlbumGroupBy.NONE -> R.string.lbl_group_uncategorized
        AlbumGroupBy.SERIES -> R.string.lbl_group_no_series
        AlbumGroupBy.CIRCLE -> R.string.lbl_group_unknown_circle
        AlbumGroupBy.CV -> R.string.lbl_group_unknown_cv
        AlbumGroupBy.RELEASE_YEAR -> R.string.lbl_group_unknown_year
    }

enum class AlbumCardField(val code: Int) {
    CIRCLE(0xB120),
    CV(0xB121),
    RJ_CODE(0xB122),
    DURATION(0xB123),
    RATING(0xB124),
    PROGRESS(0xB125),
    BOOKMARKS(0xB126),
    RELEASE_DATE(0xB127),
    PURCHASE_DATE(0xB128),
    DATE_ADDED(0xB129),
    SPEND(0xB12A),
    ALBUM_COUNT(0xB12B),
    SONG_COUNT(0xB12C),
    SORT_BASIS(0xB12D),
    ALBUM(0xB12E),
    ARTISTS(0xB12F),
    AUDIO_SPEC(0xB140),
    BOOKMARK_SUMMARY(0xB141);

    companion object {
        fun fromCode(code: Int): AlbumCardField? = entries.firstOrNull { it.code == code }
    }
}

enum class AlbumSubtitleField(val code: Int) {
    NONE(0xB130),
    CIRCLE(0xB131),
    CV(0xB132),
    RJ_CODE(0xB133),
    DURATION(0xB134),
    PROGRESS(0xB135);

    companion object {
        val DEFAULT = CIRCLE

        fun fromCode(code: Int): AlbumSubtitleField? = entries.firstOrNull { it.code == code }
    }
}

data class AlbumCardSnapshot(
    val progressMap: Map<String, WorkProgressStore.Progress> = emptyMap(),
    val bookmarkCountMap: Map<String, Int> = emptyMap(),
    val ratingMap: Map<String, Float> = emptyMap(),
)

data class AlbumViewConfig(
    val density: AlbumViewDensity = AlbumViewDensity.COMFORTABLE,
    val listenFilter: AlbumListenFilter = AlbumListenFilter.ALL,
    val subtitleFields: List<AlbumCardField> = listOf(AlbumCardField.CIRCLE),
    val badgeFields: List<AlbumCardField> = listOf(AlbumCardField.RATING, AlbumCardField.PROGRESS),
    val groupBy: AlbumGroupBy = AlbumGroupBy.NONE,
) {
    companion object {
        const val MAX_BADGES = 2
        const val MAX_SUBTITLES = 2
        val DEFAULT = AlbumViewConfig()

        fun normalized(config: AlbumViewConfig): AlbumViewConfig =
            config.copy(
                subtitleFields = config.subtitleFields.distinct().take(MAX_SUBTITLES),
                badgeFields = config.badgeFields.distinct().take(MAX_BADGES),
            )
    }

    fun matches(album: Album, progress: WorkProgressStore.Progress?): Boolean =
        when (listenFilter) {
            AlbumListenFilter.ALL -> true
            AlbumListenFilter.UNPLAYED ->
                classifyListenState(album, progress) == AlbumListenState.UNPLAYED
            AlbumListenFilter.IN_PROGRESS ->
                classifyListenState(album, progress) == AlbumListenState.IN_PROGRESS
            AlbumListenFilter.COMPLETED ->
                classifyListenState(album, progress) == AlbumListenState.COMPLETED
        }
}

enum class AlbumListenState {
    UNPLAYED,
    COMPLETED,
    IN_PROGRESS,
}

fun classifyListenState(album: Album, progress: WorkProgressStore.Progress?): AlbumListenState {
    if (progress == null || (progress.heard.isEmpty() && progress.positionMs <= 0L)) {
        return AlbumListenState.UNPLAYED
    }
    if (
        album.songs.isNotEmpty() &&
            album.songs.all { song -> song.uid.toString() in progress.heard }
    ) {
        return AlbumListenState.COMPLETED
    }
    return AlbumListenState.IN_PROGRESS
}

object AlbumViewConfigCodec {
    private const val VERSION = "3"
    private const val MAX_ENCODED_LENGTH = 256

    fun encode(config: AlbumViewConfig): String {
        val normalized = AlbumViewConfig.normalized(config)
        return listOf(
                VERSION,
                normalized.density.code.toString(),
                normalized.listenFilter.code.toString(),
                normalized.subtitleFields.joinToString(",") { it.code.toString() },
                normalized.badgeFields.joinToString(",") { it.code.toString() },
                normalized.groupBy.code.toString(),
            )
            .joinToString("|")
    }

    fun decode(raw: String?): AlbumViewConfig {
        if (raw == null || raw.length > MAX_ENCODED_LENGTH) {
            return AlbumViewConfig.DEFAULT
        }
        val parts = raw.split('|')
        if (parts.size == 5 && parts[0] == "1") {
            val density = parts[1].toIntOrNull()?.let(AlbumViewDensity::fromCode)
                ?: return AlbumViewConfig.DEFAULT
            val listenFilter = parts[2].toIntOrNull()?.let(AlbumListenFilter::fromCode)
                ?: return AlbumViewConfig.DEFAULT
            val subtitleField = parts[3].toIntOrNull()?.let(AlbumSubtitleField::fromCode)
                ?: return AlbumViewConfig.DEFAULT
            val badges = decodeFields(parts[4]) ?: return AlbumViewConfig.DEFAULT
            if (badges.size > AlbumViewConfig.MAX_BADGES) return AlbumViewConfig.DEFAULT
            val subtitles =
                when (subtitleField) {
                    AlbumSubtitleField.NONE -> emptyList()
                    AlbumSubtitleField.CIRCLE -> listOf(AlbumCardField.CIRCLE)
                    AlbumSubtitleField.CV -> listOf(AlbumCardField.CV)
                    AlbumSubtitleField.RJ_CODE -> listOf(AlbumCardField.RJ_CODE)
                    AlbumSubtitleField.DURATION -> listOf(AlbumCardField.DURATION)
                    AlbumSubtitleField.PROGRESS -> listOf(AlbumCardField.PROGRESS)
                }
            return AlbumViewConfig(density, listenFilter, subtitles, badges.distinct())
        }
        if (parts.size == 5 && parts[0] == "2") {
            return decodeV2OrV3(parts, AlbumGroupBy.NONE)
        }
        if (parts.size == 6 && parts[0] == VERSION) {
            val groupBy = parts[5].toIntOrNull()?.let(AlbumGroupBy::fromCode)
                ?: return AlbumViewConfig.DEFAULT
            return decodeV2OrV3(parts, groupBy)
        }
        return AlbumViewConfig.DEFAULT
    }

    private fun decodeV2OrV3(parts: List<String>, groupBy: AlbumGroupBy): AlbumViewConfig {
        val density = parts[1].toIntOrNull()?.let(AlbumViewDensity::fromCode)
            ?: return AlbumViewConfig.DEFAULT
        val listenFilter = parts[2].toIntOrNull()?.let(AlbumListenFilter::fromCode)
            ?: return AlbumViewConfig.DEFAULT
        val subtitles = decodeFields(parts[3]) ?: return AlbumViewConfig.DEFAULT
        val badges = decodeFields(parts[4]) ?: return AlbumViewConfig.DEFAULT
        if (
            subtitles.size > AlbumViewConfig.MAX_SUBTITLES ||
                badges.size > AlbumViewConfig.MAX_BADGES
        ) {
            return AlbumViewConfig.DEFAULT
        }
        return AlbumViewConfig.normalized(
            AlbumViewConfig(density, listenFilter, subtitles.distinct(), badges.distinct(), groupBy)
        )
    }

    private fun decodeFields(value: String): List<AlbumCardField>? =
        if (value.isEmpty()) {
            emptyList()
        } else {
            value.split(',').map { token ->
                token.toIntOrNull()?.let(AlbumCardField::fromCode) ?: return null
            }
        }
}
