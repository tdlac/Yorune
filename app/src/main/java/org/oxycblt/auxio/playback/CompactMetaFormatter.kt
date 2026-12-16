/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CompactMetaFormatter.kt is part of Auxio.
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
import org.oxycblt.auxio.R
import org.oxycblt.auxio.detail.albumCharacterNames
import org.oxycblt.auxio.music.AudioFormatHelper
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song

/** Action triggered when the user taps an interactive compact metadata row. */
internal enum class CompactMetaAction {
    NONE,
    OPEN_ALBUM,
    OPEN_ARTIST,
    OPEN_BOOKMARKS,
    OPEN_SONG_DETAIL,
}

/** One resolved row inside the compact-layout doujin metadata summary card. */
internal data class CompactMetaItem(
    val field: CompactMetaField,
    val label: String,
    val value: String,
    val action: CompactMetaAction,
    val accentValue: Boolean = false,
)

/**
 * Resolves user-selected [CompactMetaField]s for [Song] using DLsite [DoujinAggregator] metadata,
 * [WorkProgressStore], [BookmarkStore], and local audio fallback fields.
 */
internal object CompactMetaFormatter {
    fun buildItems(
        context: Context,
        song: Song,
        fields: List<CompactMetaField>,
        workProgressStore: WorkProgressStore,
        bookmarkStore: BookmarkStore,
        libraryAlbums: Collection<Album>? = null,
    ): List<CompactMetaItem> {
        val meta = DoujinAggregator.metaOf(song.album)
        val seriesIndex =
            if (CompactMetaField.SERIES in fields && !libraryAlbums.isNullOrEmpty()) {
                SeriesResolver.resolveIndex(libraryAlbums)
            } else {
                null
            }
        return fields.mapNotNull { field ->
            val label = context.getString(field.labelRes)
            when (field) {
                CompactMetaField.RJ_CODE -> {
                    val code =
                        meta?.productId?.trim()?.takeIf { it.isNotEmpty() }
                            ?: RjCodeExtractor.extract(song.path.toString())
                            ?: RjCodeExtractor.extractFromText(song.album.name.resolve(context))
                    code?.let {
                        CompactMetaItem(
                            field = field,
                            label = label,
                            value = it,
                            action = CompactMetaAction.OPEN_ALBUM,
                            accentValue = true,
                        )
                    }
                }
                CompactMetaField.CIRCLE -> {
                    val circle =
                        DoujinAggregator.circleOf(song.album)
                            ?: song.album.artists.resolveNames(context).takeIf { it.isNotBlank() }
                    circle?.let {
                        CompactMetaItem(
                            field = field,
                            label = label,
                            value = it,
                            action = CompactMetaAction.OPEN_ALBUM,
                        )
                    }
                }
                CompactMetaField.CV_AND_CAST -> {
                    val cv = meta?.cv.orEmpty().joinToString(" / ").trim()
                    val cast = meta?.albumCharacterNames.orEmpty().joinToString("・").trim()
                    val combined =
                        listOf(cv, cast)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { song.artists.resolveNames(context) }
                    combined.takeIf { it.isNotBlank() }?.let {
                        CompactMetaItem(
                            field = field,
                            label = label,
                            value = it,
                            action = CompactMetaAction.OPEN_ARTIST,
                        )
                    }
                }
                CompactMetaField.SERIES -> {
                    val seriesName =
                        seriesIndex?.seriesOf(song.album)?.name?.takeIf { it.isNotBlank() }
                            ?: meta?.effectiveSeriesName?.takeIf { it.isNotEmpty() }
                    seriesName?.let {
                        CompactMetaItem(
                            field = field,
                            label = label,
                            value = it,
                            action = CompactMetaAction.OPEN_ALBUM,
                        )
                    }
                }
                CompactMetaField.GENRES -> {
                    val tags =
                        meta?.genres
                            ?.filter { it.isNotBlank() }
                            ?.take(4)
                            ?.ifEmpty { null }
                            ?: song.genres.map { it.name.resolve(context) }.filter { it.isNotBlank() }.take(4)
                    tags.takeIf { it.isNotEmpty() }?.let {
                        CompactMetaItem(
                            field = field,
                            label = label,
                            value = it.joinToString(" · "),
                            action = CompactMetaAction.NONE,
                        )
                    }
                }
                CompactMetaField.WORK_PROGRESS -> {
                    val totalTracks = song.album.songs.size.coerceAtLeast(1)
                    val progress = workProgressStore.progressOf(song.album)
                    val heardCount =
                        (progress?.heard.orEmpty() + song.uid.toString())
                            .size
                            .coerceAtMost(totalTracks)
                    val trackNumber = song.track
                    val text =
                        if (trackNumber != null && trackNumber > 0) {
                            context.getString(
                                R.string.fmt_compact_meta_progress_track,
                                heardCount,
                                totalTracks,
                                trackNumber,
                            )
                        } else {
                            context.getString(
                                R.string.fmt_compact_meta_progress,
                                heardCount,
                                totalTracks,
                            )
                        }
                    CompactMetaItem(
                        field = field,
                        label = label,
                        value = text,
                        action = CompactMetaAction.OPEN_ALBUM,
                    )
                }
                CompactMetaField.BOOKMARKS -> {
                    val bookmarks = bookmarkStore.bookmarksOf(song.album.uid.toString())
                    val text =
                        if (bookmarks.isEmpty()) {
                            context.getString(R.string.lbl_compact_meta_bookmarks_empty)
                        } else {
                            val latestNote = bookmarks.lastOrNull()?.note?.takeIf { it.isNotBlank() }
                            if (latestNote != null) {
                                context.getString(
                                    R.string.fmt_compact_meta_bookmarks_with_note,
                                    bookmarks.size,
                                    latestNote,
                                )
                            } else {
                                context.getString(
                                    R.string.fmt_compact_meta_bookmarks_count,
                                    bookmarks.size,
                                )
                            }
                        }
                    CompactMetaItem(
                        field = field,
                        label = label,
                        value = text,
                        action = CompactMetaAction.OPEN_BOOKMARKS,
                        accentValue = bookmarks.isNotEmpty(),
                    )
                }
                CompactMetaField.AUDIO_SPEC -> {
                    val spec = AudioFormatHelper.formatAudioSpec(song)
                    spec.takeIf { it.isNotBlank() }?.let {
                        CompactMetaItem(
                            field = field,
                            label = label,
                            value = it,
                            action = CompactMetaAction.OPEN_SONG_DETAIL,
                            accentValue = true,
                        )
                    }
                }
                CompactMetaField.RELEASE_DATE -> {
                    val releaseDate =
                        meta?.releaseDate?.trim()?.takeIf { it.isNotEmpty() }
                            ?: song.date?.toString()?.takeIf { it.isNotBlank() }
                    releaseDate?.let {
                        CompactMetaItem(
                            field = field,
                            label = label,
                            value = it,
                            action = CompactMetaAction.NONE,
                        )
                    }
                }
            }
        }
    }
}
