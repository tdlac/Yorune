/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * SearchEngine.kt is part of Auxio.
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
 
package org.oxycblt.auxio.search

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Normalizer
import javax.inject.Inject
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.foldCjkVariants
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

/**
 * Implements the fuzzy-ish searching algorithm used in the search view.
 *
 * @author Alexander Capehart
 */
interface SearchEngine {
    /**
     * Begin a search.
     *
     * @param items The items to search over.
     * @param query The query to search for.
     * @return A list of items filtered by the given query.
     */
    suspend fun search(items: Items, query: String): Items

    /**
     * Input/output data to use with [SearchEngine].
     *
     * @param songs A list of [Song]s, null if empty.
     * @param albums A list of [Album]s, null if empty.
     * @param artists A list of [Artist]s, null if empty.
     * @param albumArtists A list of circle/社团 [Artist]s, null if empty.
     * @param genres A list of [Genre]s, null if empty.
     * @param playlists A list of [Playlist], null if empty.
     */
    data class Items(
        val songs: Collection<Song>? = null,
        val albums: Collection<Album>? = null,
        val artists: Collection<Artist>? = null,
        val albumArtists: Collection<Artist>? = null,
        val genres: Collection<Genre>? = null,
        val playlists: Collection<Playlist>? = null,
    )
}

class SearchEngineImpl @Inject constructor(@ApplicationContext private val context: Context) :
    SearchEngine {
    override suspend fun search(items: SearchEngine.Items, query: String): SearchEngine.Items {
        L.d("Launching search for $query")
        val seriesIndex =
            items.albums?.takeIf { it.isNotEmpty() }?.let { SeriesResolver.resolveIndex(it) }
        return SearchEngine.Items(
            songs =
                items.songs?.searchListImpl(query) { q, song ->
                    song.path.name?.contains(q, ignoreCase = true) == true
                },
            albums =
                items.albums?.searchListImpl(query) { q, album ->
                    // 这批库的专辑大多按 RJ 号找，人物名和系列名也只存在于抓取来的元数据里，
                    // 标签名一条都覆盖不到。
                    val meta = DoujinAggregator.metaOf(album)
                    // 专辑目录号、记录的 product_id、以及改号产生的新旧别名都参与匹配：
                    // 旧号目录（RJ01735453）与换号后的新号记录（RJ01716374）能互相搜到。
                    val ids = buildList {
                        (album as? WebDavAlbum)?.rjCode?.let { add(it) }
                        meta?.productId?.let { add(it) }
                        meta?.rjAliases?.let { addAll(it) }
                    }
                    val seriesName =
                        seriesIndex?.seriesOf(album)?.name ?: meta?.effectiveSeriesName.orEmpty()
                    val qKey = foldCjkVariants(normalizeCircleKey(q))
                    val seriesMatch =
                        seriesName.isNotBlank() &&
                            (seriesName.contains(q, ignoreCase = true) ||
                                (qKey.isNotEmpty() &&
                                    foldCjkVariants(normalizeCircleKey(seriesName))
                                        .contains(qKey)))
                    ids.any { it.contains(q, ignoreCase = true) } ||
                        meta?.castNames.orEmpty().any { it.containsIgnoringSpaces(q, true) } ||
                        meta?.cv.orEmpty().any { it.contains(q, ignoreCase = true) } ||
                        seriesMatch
                },
            artists = items.artists?.searchListImpl(query),
            albumArtists = items.albumArtists?.searchListImpl(query),
            genres = items.genres?.searchListImpl(query),
            playlists = items.playlists?.searchListImpl(query),
        )
    }

    /**
     * Search a given [Music] list.
     *
     * @param query The query to search for. The routine will compare this query to the names of
     *   each object in the list and
     * @param fallback Additional comparison code to run if the item does not match the query
     *   initially. This can be used to compare against additional attributes to improve search
     *   result quality.
     */
    private inline fun <T : Music> Collection<T>.searchListImpl(
        query: String,
        fallback: (String, T) -> Boolean = { _, _ -> false },
    ) =
        filter {
                // See if the plain resolved name matches the query. This works for most
                // situations.
                val name = it.name

                val resolvedName = name.resolve(context)
                if (resolvedName.contains(query, ignoreCase = true)) {
                    return@filter true
                }

                // See if the sort name matches. This can sometimes be helpful as certain
                // libraries
                // will tag sort names to have a alphabetized version of the title.
                if (name is Name.Known) {
                    val sortName = name.sort
                    if (sortName != null && sortName.contains(query, ignoreCase = true)) {
                        return@filter true
                    }
                }

                // As a last-ditch effort, see if the normalized name matches. This will replace
                // any non-alphabetical characters with their alphabetical representations,
                // which
                // could make it match the query.
                val normalizedName =
                    NORMALIZE_POST_PROCESSING_REGEX.replace(
                        Normalizer.normalize(resolvedName, Normalizer.Form.NFKD),
                        "",
                    )
                if (normalizedName.contains(query, ignoreCase = true)) {
                    return@filter true
                }

                fallback(query, it)
            }
            .ifEmpty { null }

    /**
     * Match a scraped character name against a search query without letting whitespace get in the
     * way. The cast tables split given names with half-width or full-width spaces (e.g. 小宫 郁 /
     * 垂水　優) that the user almost never types, so a plain [String.contains] silently drops
     * otherwise perfect matches. Strip whitespace on both sides and compare what is left.
     */
    private fun String.containsIgnoringSpaces(query: String, ignoreCase: Boolean): Boolean {
        val haystack = filterNot { it.isSearchWhitespace() }
        val needle = query.filterNot { it.isSearchWhitespace() }
        return needle.isNotEmpty() && haystack.contains(needle, ignoreCase = ignoreCase)
    }

    private fun Char.isSearchWhitespace(): Boolean =
        isWhitespace() || this == '\u3000' || this == '\u00A0'

    private companion object {
        /**
         * Converts the output of [Normalizer] to remove any junk characters added by it's
         * replacements, alongside punctuation.
         */
        val NORMALIZE_POST_PROCESSING_REGEX by lazy {
            Regex("(\\p{InCombiningDiacriticalMarks}+)|(\\p{Punct})")
        }
    }
}
