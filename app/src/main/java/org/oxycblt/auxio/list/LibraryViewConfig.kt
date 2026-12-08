/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LibraryViewConfig.kt is part of Auxio.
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
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.playback.BookmarkStore
import org.oxycblt.musikr.Music

enum class SongFilter(val code: Int) {
    ALL(0xB200),
    FAVORITE(0xB201),
    BOOKMARKED(0xB202);

    companion object {
        fun fromCode(code: Int): SongFilter? = entries.firstOrNull { it.code == code }
    }
}

val SongFilter.labelRes: Int
    get() =
        when (this) {
            SongFilter.ALL -> R.string.lbl_filter_all
            SongFilter.FAVORITE -> R.string.lbl_favorite_playlist
            SongFilter.BOOKMARKED -> R.string.lbl_album_bookmarks
        }

data class ParentViewConfig(
    val density: AlbumViewDensity = AlbumViewDensity.COMFORTABLE,
    val subtitleFields: List<AlbumCardField> = listOf(AlbumCardField.ALBUM_COUNT),
    val badgeFields: List<AlbumCardField> = emptyList(),
) {
    companion object {
        const val MAX_FIELDS = 2
        val DEFAULT = ParentViewConfig()

        fun normalized(config: ParentViewConfig): ParentViewConfig =
            config.copy(
                subtitleFields = config.subtitleFields.distinct().take(MAX_FIELDS),
                badgeFields = config.badgeFields.distinct().take(MAX_FIELDS),
            )
    }
}

data class SongViewConfig(
    val density: AlbumViewDensity = AlbumViewDensity.COMFORTABLE,
    val filter: SongFilter = SongFilter.ALL,
    val subtitleFields: List<AlbumCardField> = listOf(AlbumCardField.ALBUM, AlbumCardField.ARTISTS),
) {
    companion object {
        const val MAX_FIELDS = 2
        val DEFAULT = SongViewConfig()

        fun normalized(config: SongViewConfig): SongViewConfig =
            config.copy(subtitleFields = config.subtitleFields.distinct().take(MAX_FIELDS))
    }
}

data class ParentStats(
    val albumCount: Int,
    val songCount: Int,
    val totalDurationMs: Long,
    val totalSpendJpy: Int?,
    val latestReleaseDate: String?,
    val latestAddedMs: Long?,
    val purchaseDate: String? = null,
    val circle: String? = null,
)

data class ParentMetaSnapshot(val statsMap: Map<String, ParentStats> = emptyMap())

data class BookmarkSummary(val count: Int, val latestNote: String?)

data class SongMetaSnapshot(
    val favoriteSongUids: Set<Music.UID> = emptySet(),
    val songBookmarksMap: Map<String, List<BookmarkStore.Bookmark>> = emptyMap(),
)

object ParentViewConfigCodec {
    private const val VERSION = "1"
    private const val MAX_ENCODED_LENGTH = 256

    fun encode(config: ParentViewConfig): String {
        val normalized = ParentViewConfig.normalized(config)
        return listOf(
                VERSION,
                normalized.density.code,
                normalized.subtitleFields.joinToString(",") { it.code.toString() },
                normalized.badgeFields.joinToString(",") { it.code.toString() },
            )
            .joinToString("|")
    }

    fun decode(raw: String?): ParentViewConfig {
        if (raw == null || raw.length > MAX_ENCODED_LENGTH) return ParentViewConfig.DEFAULT
        val parts = raw.split('|')
        if (parts.size != 4 || parts[0] != VERSION) return ParentViewConfig.DEFAULT
        val density = parts[1].toIntOrNull()?.let(AlbumViewDensity::fromCode)
            ?: return ParentViewConfig.DEFAULT
        fun fields(value: String): List<AlbumCardField>? =
            if (value.isEmpty()) {
                emptyList()
            } else {
                value.split(',').map { token ->
                    token.toIntOrNull()?.let(AlbumCardField::fromCode)
                        ?: return null
                }
            }
        val subtitles = fields(parts[2]) ?: return ParentViewConfig.DEFAULT
        val badges = fields(parts[3]) ?: return ParentViewConfig.DEFAULT
        if (subtitles.size > ParentViewConfig.MAX_FIELDS || badges.size > ParentViewConfig.MAX_FIELDS) {
            return ParentViewConfig.DEFAULT
        }
        return ParentViewConfig.normalized(
            ParentViewConfig(density, subtitles.distinct(), badges.distinct())
        )
    }
}

object SongViewConfigCodec {
    private const val VERSION = "1"
    private const val MAX_ENCODED_LENGTH = 256

    fun encode(config: SongViewConfig): String {
        val normalized = SongViewConfig.normalized(config)
        return listOf(
                VERSION,
                normalized.density.code,
                normalized.filter.code,
                normalized.subtitleFields.joinToString(",") { it.code.toString() },
            )
            .joinToString("|")
    }

    fun decode(raw: String?): SongViewConfig {
        if (raw == null || raw.length > MAX_ENCODED_LENGTH) return SongViewConfig.DEFAULT
        val parts = raw.split('|')
        if (parts.size != 4 || parts[0] != VERSION) return SongViewConfig.DEFAULT
        val density = parts[1].toIntOrNull()?.let(AlbumViewDensity::fromCode)
            ?: return SongViewConfig.DEFAULT
        val filter = parts[2].toIntOrNull()?.let(SongFilter::fromCode)
            ?: return SongViewConfig.DEFAULT
        val fields =
            if (parts[3].isEmpty()) {
                emptyList()
            } else {
                parts[3].split(',').map { token ->
                    token.toIntOrNull()?.let(AlbumCardField::fromCode)
                        ?: return SongViewConfig.DEFAULT
                }
            }
        if (fields.size > SongViewConfig.MAX_FIELDS) return SongViewConfig.DEFAULT
        return SongViewConfig.normalized(SongViewConfig(density, filter, fields.distinct()))
    }
}

val AlbumCardField.labelRes: Int
    get() =
        when (this) {
            AlbumCardField.CIRCLE -> R.string.lbl_circle
            AlbumCardField.CV -> R.string.lbl_cv
            AlbumCardField.RJ_CODE -> R.string.lbl_rj_code
            AlbumCardField.DURATION -> R.string.lbl_duration
            AlbumCardField.RATING -> R.string.lbl_album_rating
            AlbumCardField.PROGRESS -> R.string.lbl_album_progress
            AlbumCardField.BOOKMARKS -> R.string.lbl_album_bookmarks
            AlbumCardField.RELEASE_DATE -> R.string.lbl_date
            AlbumCardField.PURCHASE_DATE -> R.string.lbl_purchase_date
            AlbumCardField.DATE_ADDED -> R.string.lbl_date_added
            AlbumCardField.SPEND -> R.string.lbl_circle_spend
            AlbumCardField.ALBUM_COUNT -> R.string.lbl_album_count
            AlbumCardField.SONG_COUNT -> R.string.lbl_song_count
            AlbumCardField.SORT_BASIS -> R.string.lbl_sort_basis
            AlbumCardField.ALBUM -> R.string.lbl_album
            AlbumCardField.ARTISTS -> R.string.lbl_artist
            AlbumCardField.AUDIO_SPEC -> R.string.lbl_audio
            AlbumCardField.BOOKMARK_SUMMARY -> R.string.lbl_album_bookmarks
        }

fun libraryFieldsFor(type: MusicType): List<AlbumCardField> =
    when (type) {
        MusicType.ALBUMS ->
            listOf(
                AlbumCardField.CIRCLE,
                AlbumCardField.CV,
                AlbumCardField.RJ_CODE,
                AlbumCardField.RELEASE_DATE,
                AlbumCardField.PURCHASE_DATE,
                AlbumCardField.DATE_ADDED,
                AlbumCardField.SPEND,
                AlbumCardField.ALBUM_COUNT,
                AlbumCardField.SONG_COUNT,
                AlbumCardField.DURATION,
                AlbumCardField.RATING,
                AlbumCardField.PROGRESS,
                AlbumCardField.BOOKMARKS,
                AlbumCardField.SORT_BASIS,
            )
        MusicType.ALBUM_ARTISTS, MusicType.ARTISTS ->
            listOf(
                AlbumCardField.ALBUM_COUNT,
                AlbumCardField.SONG_COUNT,
                AlbumCardField.SPEND,
                AlbumCardField.DURATION,
                AlbumCardField.RELEASE_DATE,
                AlbumCardField.DATE_ADDED,
                AlbumCardField.SORT_BASIS,
            )
        MusicType.GENRES ->
            listOf(
                AlbumCardField.ALBUM_COUNT,
                AlbumCardField.SONG_COUNT,
                AlbumCardField.DURATION,
                AlbumCardField.SORT_BASIS,
            )
        MusicType.SONGS ->
            listOf(
                AlbumCardField.ALBUM,
                AlbumCardField.CIRCLE,
                AlbumCardField.ARTISTS,
                AlbumCardField.DURATION,
                AlbumCardField.AUDIO_SPEC,
                AlbumCardField.RJ_CODE,
                AlbumCardField.BOOKMARK_SUMMARY,
                AlbumCardField.SORT_BASIS,
            )
        MusicType.DISCOVER, MusicType.PLAYLISTS -> emptyList()
    }

fun AlbumViewConfig.normalizedFor(type: MusicType): AlbumViewConfig {
    val allowed = libraryFieldsFor(type).toSet()
    return AlbumViewConfig.normalized(
        copy(
            subtitleFields = subtitleFields.filter { it in allowed },
            badgeFields = badgeFields.filter { it in allowed },
        )
    )
}

fun ParentViewConfig.normalizedFor(type: MusicType): ParentViewConfig {
    val allowed = libraryFieldsFor(type).toSet()
    return ParentViewConfig.normalized(
        copy(
            subtitleFields = subtitleFields.filter { it in allowed },
            badgeFields = badgeFields.filter { it in allowed },
        )
    )
}

fun SongViewConfig.normalizedFor(type: MusicType): SongViewConfig {
    val allowed = libraryFieldsFor(type).toSet()
    return SongViewConfig.normalized(copy(subtitleFields = subtitleFields.filter { it in allowed }))
}

