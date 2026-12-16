/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumGrouping.kt is part of Auxio.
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

import java.util.Locale
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.SeriesIndex
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.tag.Name

/**
 * One visual row/cell in the main Album list when grouping is enabled or disabled.
 *
 * [AlbumItem] carries [groupKey] alongside [album] so multi-CV albums expanded across multiple CV
 * groups maintain distinct DiffUtil identities without losing shared selection or playback state.
 */
sealed interface AlbumListEntry {
    data class GroupHeader(
        val groupBy: AlbumGroupBy,
        val groupKey: String,
        val title: String,
        val isUncategorized: Boolean,
        val count: Int,
        val collapsed: Boolean,
        val fastScrollLabel: String,
    ) : AlbumListEntry

    data class AlbumItem(
        val groupKey: String,
        val groupLabel: String,
        val album: Album,
    ) : AlbumListEntry
}

/**
 * Result of projecting a sorted & filtered album list into grouped/flattened entries.
 *
 * @param groupBy Active grouping dimension.
 * @param entries Flat list of headers and visible albums ready for RecyclerView.
 * @param groupCount Number of non-empty groups (0 when [groupBy] is [AlbumGroupBy.NONE]).
 * @param allGroupKeys Every group key present in this projection, used for collapse/expand all.
 * @param allCollapsed True when at least one group exists and every group is currently collapsed.
 */
data class AlbumGroupedResult(
    val groupBy: AlbumGroupBy = AlbumGroupBy.NONE,
    val entries: List<AlbumListEntry> = emptyList(),
    val groupCount: Int = 0,
    val allGroupKeys: Set<String> = emptySet(),
    val allCollapsed: Boolean = false,
) {
    companion object {
        val EMPTY = AlbumGroupedResult()
    }
}

/**
 * Pure key extraction functions for [AlbumGrouping], injectable so unit tests do not require
 * Android resources or global singletons.
 */
data class AlbumGroupExtractors(
    val seriesOf: ((Album) -> String?)? = null,
    val seriesIndexOf: (List<Album>) -> SeriesIndex = { SeriesResolver.resolveIndex(it) },
    val circleOf: (Album) -> Pair<String, String>? = ::defaultCircleOf,
    val cvsOf: (Album) -> List<String> = ::defaultCvsOf,
    val releaseYearOf: (Album) -> Int? = ::defaultReleaseYearOf,
    val releaseDateOf: (Album) -> String? = { null },
)

object AlbumGrouping {
    const val KEY_UNCATEGORIZED = "__uncategorized__"

    private data class Bucket(
        val key: String,
        val title: String,
        val isUncategorized: Boolean,
        val sortYear: Int? = null,
        var sortDate: String = "",
        val albums: MutableList<Album> = mutableListOf(),
    )

    fun build(
        albums: List<Album>,
        groupBy: AlbumGroupBy,
        collapsedKeys: Set<String> = emptySet(),
        extractors: AlbumGroupExtractors = AlbumGroupExtractors(),
    ): AlbumGroupedResult {
        if (albums.isEmpty()) {
            return AlbumGroupedResult(groupBy = groupBy)
        }
        if (groupBy == AlbumGroupBy.NONE) {
            return AlbumGroupedResult(
                groupBy = AlbumGroupBy.NONE,
                entries = albums.map { AlbumListEntry.AlbumItem("", "", it) },
            )
        }

        val buckets = linkedMapOf<String, Bucket>()
        fun addToBucket(
            key: String,
            title: String,
            isUncategorized: Boolean,
            album: Album,
            sortYear: Int? = null,
            sortDate: String = "",
        ) {
            val bucket =
                buckets.getOrPut(key) {
                    Bucket(
                        key = key,
                        title = title,
                        isUncategorized = isUncategorized,
                        sortYear = sortYear,
                        sortDate = sortDate,
                    )
                }
            bucket.albums.add(album)
            if (sortDate > bucket.sortDate) {
                bucket.sortDate = sortDate
            }
        }

        val seriesIndex =
            if (groupBy == AlbumGroupBy.SERIES && extractors.seriesOf == null) {
                extractors.seriesIndexOf(albums)
            } else {
                null
            }

        for (album in albums) {
            when (groupBy) {
                AlbumGroupBy.NONE -> Unit
                AlbumGroupBy.SERIES -> {
                    if (seriesIndex != null) {
                        val resolved = seriesIndex.seriesOf(album)
                        if (resolved != null) {
                            addToBucket(
                                key = resolved.key,
                                title = resolved.name,
                                isUncategorized = false,
                                album = album,
                                sortDate = resolved.latestJapaneseReleaseDate,
                            )
                        } else {
                            addToBucket(KEY_UNCATEGORIZED, "", isUncategorized = true, album = album)
                        }
                    } else {
                        val series = extractors.seriesOf?.invoke(album)?.trim()?.takeIf { it.isNotEmpty() }
                        val key = series?.let(::normalizeCircleKey)?.takeIf { it.isNotEmpty() }
                        val date = extractors.releaseDateOf(album).orEmpty()
                        if (series != null && key != null) {
                            addToBucket(
                                key = key,
                                title = series,
                                isUncategorized = false,
                                album = album,
                                sortDate = date,
                            )
                        } else {
                            addToBucket(KEY_UNCATEGORIZED, "", isUncategorized = true, album = album)
                        }
                    }
                }
                AlbumGroupBy.CIRCLE -> {
                    val resolved = extractors.circleOf(album)
                    if (resolved != null && resolved.first.isNotEmpty() && resolved.second.isNotEmpty()) {
                        addToBucket(
                            key = resolved.first,
                            title = resolved.second,
                            isUncategorized = false,
                            album = album,
                        )
                    } else {
                        addToBucket(KEY_UNCATEGORIZED, "", isUncategorized = true, album = album)
                    }
                }
                AlbumGroupBy.CV -> {
                    // Multi-attribution expansion: a work credited to multiple CVs appears under
                    // every participating CV group (deduplicated per normalized CV key within the
                    // same album).
                    val cvs =
                        extractors
                            .cvsOf(album)
                            .mapNotNull { raw ->
                                val trimmed = raw.trim()
                                val key = normalizeCircleKey(trimmed)
                                if (trimmed.isNotEmpty() && key.isNotEmpty()) key to trimmed
                                else null
                            }
                            .distinctBy { it.first }
                    if (cvs.isEmpty()) {
                        addToBucket(KEY_UNCATEGORIZED, "", isUncategorized = true, album = album)
                    } else {
                        for ((key, display) in cvs) {
                            addToBucket(key, display, isUncategorized = false, album = album)
                        }
                    }
                }
                AlbumGroupBy.RELEASE_YEAR -> {
                    val year = extractors.releaseYearOf(album)?.takeIf { it in 1000..9999 }
                    if (year != null) {
                        val label = year.toString()
                        addToBucket(
                            key = label,
                            title = label,
                            isUncategorized = false,
                            album = album,
                            sortYear = year,
                        )
                    } else {
                        addToBucket(KEY_UNCATEGORIZED, "", isUncategorized = true, album = album)
                    }
                }
            }
        }

        val ordered =
            when (groupBy) {
                AlbumGroupBy.RELEASE_YEAR ->
                    buckets.values.sortedWith(
                        compareBy<Bucket> { it.isUncategorized }
                            .thenByDescending { it.sortYear ?: Int.MIN_VALUE }
                    )
                AlbumGroupBy.SERIES ->
                    buckets.values.sortedWith(
                        compareBy<Bucket> { it.isUncategorized }
                            .thenByDescending { it.albums.size }
                            .thenByDescending { it.sortDate }
                            .thenBy { sortKeyFor(it.title) }
                            .thenBy { it.key }
                    )
                else ->
                    buckets.values.sortedWith(
                        compareBy<Bucket> { it.isUncategorized }
                            .thenBy { sortKeyFor(it.title) }
                            .thenBy { it.key }
                    )
            }

        val entries = ArrayList<AlbumListEntry>(albums.size + ordered.size)
        val groupKeys = LinkedHashSet<String>(ordered.size)
        for (bucket in ordered) {
            groupKeys.add(bucket.key)
            val collapsed = bucket.key in collapsedKeys
            val fastScrollLabel = fastScrollLabelFor(groupBy, bucket.title, bucket.isUncategorized)
            entries.add(
                AlbumListEntry.GroupHeader(
                    groupBy = groupBy,
                    groupKey = bucket.key,
                    title = bucket.title,
                    isUncategorized = bucket.isUncategorized,
                    count = bucket.albums.size,
                    collapsed = collapsed,
                    fastScrollLabel = fastScrollLabel,
                )
            )
            if (!collapsed) {
                val orderedAlbums =
                    if (
                        groupBy == AlbumGroupBy.SERIES &&
                            seriesIndex != null &&
                            !bucket.isUncategorized
                    ) {
                        seriesIndex.groupOf(bucket.key)?.albums ?: bucket.albums
                    } else {
                        bucket.albums
                    }
                for (album in orderedAlbums) {
                    entries.add(
                        AlbumListEntry.AlbumItem(
                            groupKey = bucket.key,
                            groupLabel = fastScrollLabel,
                            album = album,
                        )
                    )
                }
            }
        }

        return AlbumGroupedResult(
            groupBy = groupBy,
            entries = entries,
            groupCount = ordered.size,
            allGroupKeys = groupKeys,
            allCollapsed = groupKeys.isNotEmpty() && groupKeys.all { it in collapsedKeys },
        )
    }

    internal fun fastScrollLabelFor(
        groupBy: AlbumGroupBy,
        title: String,
        isUncategorized: Boolean,
    ): String {
        if (isUncategorized) {
            return "?"
        }
        if (groupBy == AlbumGroupBy.RELEASE_YEAR) {
            return title.ifBlank { "?" }
        }
        val stripped = stripLeadingDecorations(title)
        if (stripped.isEmpty()) {
            return "?"
        }
        return stripped.first().uppercaseChar().toString()
    }

    private fun sortKeyFor(title: String): String =
        stripLeadingDecorations(title).lowercase(Locale.ROOT)

    private fun stripLeadingDecorations(title: String): String {
        val trimmed = title.trim()
        val start = trimmed.indexOfFirst { ch -> !ch.isWhitespace() && ch !in LEADING_DECORATION_CHARS }
        return if (start >= 0) trimmed.substring(start) else trimmed
    }

    private val LEADING_DECORATION_CHARS =
        setOf('【', '】', '[', ']', '「', '」', '『', '』', '(', ')', '（', '）', '《', '》', '〈', '〉', '"', '\'', '・', '-', '_', '～', '~', '★', '☆', '◆', '◇', '●', '○', '※')
}

private fun defaultCircleOf(album: Album): Pair<String, String>? {
    val meta = DoujinAggregator.metaOf(album)
    val official = DoujinAggregator.circleOf(album)?.trim()?.takeIf { it.isNotEmpty() }
    if (official != null) {
        val key = meta?.groupKey?.takeIf { it.isNotEmpty() } ?: normalizeCircleKey(official)
        if (key.isNotEmpty()) {
            return key to official
        }
    }
    val fallback =
        album.artists
            .firstNotNullOfOrNull { artist -> (artist.name as? Name.Known)?.raw?.trim()?.takeIf { it.isNotEmpty() } }
            ?: return null
    val key = normalizeCircleKey(fallback).takeIf { it.isNotEmpty() } ?: return null
    return key to fallback
}

private fun defaultCvsOf(album: Album): List<String> {
    val official = DoujinAggregator.cvsOf(album).map { it.trim() }.filter { it.isNotEmpty() }
    if (official.isNotEmpty()) {
        return official
    }
    return album.songs
        .flatMap { it.artists }
        .mapNotNull { artist -> (artist.name as? Name.Known)?.raw?.trim()?.takeIf { it.isNotEmpty() } }
        .distinct()
}

private fun defaultReleaseYearOf(album: Album): Int? {
    val isoYear =
        SortBasis.normalizeIsoDate(DoujinAggregator.metaOf(album)?.releaseDate)
            ?.take(4)
            ?.toIntOrNull()
    if (isoYear != null && isoYear in 1000..9999) {
        return isoYear
    }
    return album.dates?.max?.year ?: album.dates?.min?.year
}
