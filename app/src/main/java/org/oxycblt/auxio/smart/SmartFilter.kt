/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmartFilter.kt is part of Auxio.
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
 
package org.oxycblt.auxio.smart

import java.util.Locale
import org.oxycblt.auxio.webdav.doujin.foldCjkVariants
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.auxio.webdav.doujin.splitCvNames

/** How highly a track must be rated to pass. Ratings are half-star steps in 0..5. */
enum class SmartRating(val id: String, val minimum: Float) {
    ANY("any", 0f),
    THREE("three", 3f),
    FOUR("four", 4f),
    FIVE("five", 4.5f);

    companion object {
        fun fromId(id: String?): SmartRating = entries.firstOrNull { it.id == id } ?: ANY
    }
}

/** The listening-history side of a rule. */
enum class SmartListened(val id: String) {
    ANY("any"),
    UNPLAYED("unplayed"),
    PLAYED("played"),
    RECENT("recent");

    companion object {
        fun fromId(id: String?): SmartListened = entries.firstOrNull { it.id == id } ?: ANY
    }
}

/** How recently a track entered the library. */
enum class SmartAddedWindow(val id: String, val days: Int?) {
    ANY("any", null),
    WEEK("week", 7),
    MONTH("month", 30),
    QUARTER("quarter", 90),
    YEAR("year", 365);

    companion object {
        fun fromId(id: String?): SmartAddedWindow = entries.firstOrNull { it.id == id } ?: ANY
    }
}

/** Result order. Every mode ends with a stable name comparison. */
enum class SmartSort(val id: String) {
    ADDED_DESC("added"),
    NAME("name"),
    RATING_DESC("rating"),
    PLAYS_DESC("plays"),
    DURATION_DESC("duration"),
    ALBUM("album");

    companion object {
        fun fromId(id: String?): SmartSort = entries.firstOrNull { it.id == id } ?: ADDED_DESC
    }
}

/**
 * A saved, re-evaluated query over the whole library.
 *
 * The rule holds no track identifiers on purpose: a smart list is the condition, and the songs are
 * whatever currently satisfies it. That is what makes it survive a rescan, a new purchase and a
 * changed rating without being edited.
 */
data class SmartFilter(
    val name: String = "",
    val query: String = "",
    val rating: SmartRating = SmartRating.ANY,
    val listened: SmartListened = SmartListened.ANY,
    val addedWindow: SmartAddedWindow = SmartAddedWindow.ANY,
    val downloadedOnly: Boolean = false,
    val onSaleOnly: Boolean = false,
    val circle: String = "",
    val cv: String = "",
    val series: String = "",
    val minMinutes: Int? = null,
    val maxMinutes: Int? = null,
    val sort: SmartSort = SmartSort.ADDED_DESC,
) {
    val isEmpty: Boolean
        get() =
            query.isBlank() &&
                rating == SmartRating.ANY &&
                listened == SmartListened.ANY &&
                addedWindow == SmartAddedWindow.ANY &&
                !downloadedOnly &&
                !onSaleOnly &&
                circle.isBlank() &&
                cv.isBlank() &&
                series.isBlank() &&
                minMinutes == null &&
                maxMinutes == null
}

/**
 * One track, flattened to the facts a rule needs.
 *
 * The engine never touches [org.oxycblt.musikr.Song] or Android: the ViewModel resolves the live
 * library, reviews, play history and download ledger into this snapshot first. That keeps the
 * matching口径 testable without a device.
 *
 * @param rating The track's own rating, or the album's when the track is unrated.
 * @param playCount Lifetime play count, not restricted to a statistics range.
 * @param lastPlayedMs Wall-clock time of the newest play, or 0 when never played.
 */
data class SmartFilterSubject(
    val songUid: String,
    val songName: String,
    val albumName: String,
    val artistNames: List<String>,
    val circle: String?,
    val cvs: List<String>,
    val series: String?,
    val durationMs: Long,
    val addedMs: Long,
    val rating: Float,
    val playCount: Int,
    val lastPlayedMs: Long,
    val downloaded: Boolean,
    val onSale: Boolean,
)

object SmartFilterEngine {
    private const val RECENT_MS = 30L * 24 * 60 * 60 * 1000
    private const val MINUTE_MS = 60_000L

    /**
     * Whether [subject] satisfies every condition in [filter]. [nowMs] anchors both time windows.
     */
    fun matches(filter: SmartFilter, subject: SmartFilterSubject, nowMs: Long): Boolean {
        if (filter.rating != SmartRating.ANY && subject.rating < filter.rating.minimum) {
            return false
        }
        when (filter.listened) {
            SmartListened.ANY -> {}
            SmartListened.UNPLAYED -> if (subject.playCount > 0) return false
            SmartListened.PLAYED -> if (subject.playCount <= 0) return false
            SmartListened.RECENT ->
                if (subject.lastPlayedMs <= 0 || nowMs - subject.lastPlayedMs > RECENT_MS) {
                    return false
                }
        }
        filter.addedWindow.days?.let { days ->
            val windowMs = days.toLong() * 24 * 60 * 60 * 1000
            if (nowMs - subject.addedMs > windowMs) {
                return false
            }
        }
        if (filter.downloadedOnly && !subject.downloaded) {
            return false
        }
        if (filter.onSaleOnly && !subject.onSale) {
            return false
        }
        if (
            filter.circle.isNotBlank() &&
                !subject.circle.orEmpty().contains(filter.circle, ignoreCase = true)
        ) {
            return false
        }
        if (filter.cv.isNotBlank() && !cvsMatch(filter.cv, subject.cvs)) {
            return false
        }
        if (filter.series.isNotBlank() && !seriesMatches(filter.series, subject.series)) {
            return false
        }
        val minutes = subject.durationMs / MINUTE_MS
        filter.minMinutes?.let { if (minutes < it) return false }
        filter.maxMinutes?.let { if (minutes > it) return false }

        val tokens = filter.query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isNotEmpty()) {
            val haystack =
                buildString {
                        append(subject.songName).append('\n')
                        append(subject.albumName).append('\n')
                        subject.artistNames.forEach { append(it).append('\n') }
                        subject.circle?.let { append(it).append('\n') }
                        subject.cvs.forEach { append(it).append('\n') }
                        subject.series?.let { append(it).append('\n') }
                    }
                    .lowercase(Locale.ROOT)
            if (tokens.any { !haystack.contains(it.lowercase(Locale.ROOT)) }) {
                return false
            }
        }
        return true
    }

    private fun seriesMatches(filter: String, subjectSeries: String?): Boolean {
        val rawSubject = subjectSeries.orEmpty()
        if (rawSubject.isBlank()) return false
        if (rawSubject.contains(filter, ignoreCase = true)) return true
        val filterKey = foldCjkVariants(normalizeCircleKey(filter))
        if (filterKey.isEmpty()) return false
        val subjectKey = foldCjkVariants(normalizeCircleKey(rawSubject))
        return subjectKey.contains(filterKey)
    }

    /**
     * A rule saved before CV entries were split can still hold a combined 「A／B」, and that value
     * meant "the work credits both". Requiring every name in it keeps such rules working against
     * the split subjects. A single-character CV query (e.g. `蓮`) requires exact equality after
     * CJK-variant folding so it does not match unrelated multi-character names (`不知火蓮`).
     */
    private fun cvsMatch(filter: String, cvs: List<String>): Boolean {
        val names = splitCvNames(listOf(filter)).ifEmpty { listOf(filter) }
        val foldedCvs = cvs.map { foldCjkVariants(normalizeCircleKey(it)) }
        return names.all { raw ->
            val key = foldCjkVariants(normalizeCircleKey(raw))
            if (key.isEmpty()) {
                false
            } else if (key.length == 1) {
                foldedCvs.any { it == key }
            } else {
                foldedCvs.any { it.contains(key) }
            }
        }
    }

    /** Filter and order [subjects]. The result is a new list; inputs are not modified. */
    fun apply(
        filter: SmartFilter,
        subjects: Collection<SmartFilterSubject>,
        nowMs: Long,
    ): List<SmartFilterSubject> {
        val matched = subjects.filter { matches(filter, it, nowMs) }
        return when (filter.sort) {
            SmartSort.ADDED_DESC ->
                matched.sortedWith(
                    compareByDescending<SmartFilterSubject> { it.addedMs }
                        .thenBy { it.albumName.lowercase(Locale.ROOT) }
                        .thenBy { it.songName.lowercase(Locale.ROOT) }
                )
            SmartSort.NAME ->
                matched.sortedWith(
                    compareBy<SmartFilterSubject> { it.songName.lowercase(Locale.ROOT) }
                        .thenBy { it.albumName.lowercase(Locale.ROOT) }
                )
            SmartSort.RATING_DESC ->
                matched.sortedWith(
                    compareByDescending<SmartFilterSubject> { it.rating }
                        .thenByDescending { it.addedMs }
                        .thenBy { it.songName.lowercase(Locale.ROOT) }
                )
            SmartSort.PLAYS_DESC ->
                matched.sortedWith(
                    compareByDescending<SmartFilterSubject> { it.playCount }
                        .thenByDescending { it.lastPlayedMs }
                        .thenBy { it.songName.lowercase(Locale.ROOT) }
                )
            SmartSort.DURATION_DESC ->
                matched.sortedWith(
                    compareByDescending<SmartFilterSubject> { it.durationMs }
                        .thenBy { it.songName.lowercase(Locale.ROOT) }
                )
            SmartSort.ALBUM ->
                matched.sortedWith(
                    compareBy<SmartFilterSubject> { it.albumName.lowercase(Locale.ROOT) }
                        .thenBy { it.songName.lowercase(Locale.ROOT) }
                )
        }
    }
}
