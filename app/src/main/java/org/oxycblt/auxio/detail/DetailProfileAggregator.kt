/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DetailProfileAggregator.kt is part of Auxio.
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

package org.oxycblt.auxio.detail

import kotlin.math.roundToInt
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.cvNamesMatch

/** 单部规范作品提供给社团 CV 频次统计的输入。 */
internal data class CircleCvWorkInput(
    val cvNames: List<String>,
    val releaseYear: String? = null,
)

/** 社团资料页单个 CV 的聚合统计结果。 */
internal data class CircleCvStat(
    val name: String,
    val workCount: Int,
    val sharePercent: Int,
    val firstYear: String? = null,
    val lastYear: String? = null,
) {
    /** 仅当存在年份时返回单年或起止年份区间。 */
    val yearSpanLabel: String?
        get() =
            when {
                firstYear.isNullOrBlank() -> null
                lastYear.isNullOrBlank() || firstYear == lastYear -> firstYear
                else -> "$firstYear–$lastYear"
            }
}

/** 社团 CV 两段分层结果：常驻合作（频次 ≥ 2）+ 仅单作合作（频次 = 1）。 */
internal data class CircleCvBreakdown(
    val frequent: List<CircleCvStat>,
    val singleWork: List<CircleCvStat>,
    val totalCanonicalWorks: Int,
    val totalUniqueCvs: Int,
) {
    val isEmpty: Boolean
        get() = frequent.isEmpty() && singleWork.isEmpty()
}

/** CV 资料页单部规范作品所属社团的输入。 */
internal data class ArtistCircleInput<T>(
    val name: String,
    val canonicalWorkCount: Int,
    val years: List<String>,
    val payload: T,
)

/** CV 资料页单个合作社团的聚合统计结果。 */
internal data class ArtistCircleStat<T>(
    val name: String,
    val canonicalWorkCount: Int,
    val sharePercent: Int,
    val firstYear: String? = null,
    val lastYear: String? = null,
    val payload: T,
) {
    /** 仅当存在年份时返回单年或起止年份区间。 */
    val yearSpanLabel: String?
        get() =
            when {
                firstYear.isNullOrBlank() -> null
                lastYear.isNullOrBlank() || firstYear == lastYear -> firstYear
                else -> "$firstYear–$lastYear"
            }
}

/** CV 资料页合作社团两段分层结果：常驻合作（作品数 ≥ 2）+ 仅单作合作（作品数 = 1）。 */
internal data class ArtistCircleBreakdown<T>(
    val frequent: List<ArtistCircleStat<T>>,
    val singleWork: List<ArtistCircleStat<T>>,
    val totalCanonicalWorks: Int,
    val totalUniqueCircles: Int,
) {
    val isEmpty: Boolean
        get() = frequent.isEmpty() && singleWork.isEmpty()
}

/** 声优资料页单张专辑贡献给登场人物聚合的输入。 */
internal data class ArtistCharacterAlbumInput<T>(
    val album: T,
    val title: String,
    val detailLine: String,
    val shortLine: String,
    val releaseDay: String?,
    val seriesName: String?,
    val cast: List<CharacterProfileNames>,
    val descriptionsByKey: Map<String, String>,
    val isCoStarWork: Boolean,
)

/** 角色卡片展开后可跳转的关联作品条目。 */
internal data class ArtistCharacterAlbumRef<T>(
    val album: T,
    val title: String,
    val detailLine: String,
    val releaseDay: String?,
    val seriesName: String?,
    val isCoStarWork: Boolean,
)

/** 跨续作/别名归并后的唯一角色档案。 */
internal data class MergedArtistCharacter<T>(
    val primaryName: String,
    val aliases: List<String>,
    val description: String,
    val canonicalWorkCount: Int,
    val albums: List<ArtistCharacterAlbumRef<T>>,
    val seriesLabel: String?,
    val firstYear: String?,
    val lastYear: String?,
    val isCoStarOnly: Boolean,
    val latestReleaseDay: String,
) {
    val yearSpanLabel: String?
        get() =
            when {
                firstYear.isNullOrBlank() -> null
                lastYear.isNullOrBlank() || firstYear == lastYear -> firstYear
                else -> "$firstYear–$lastYear"
            }
}

/** 登场人物分区结果：独演或至少一部独演作确认的角色 vs 纯多人共演作品角色。 */
internal data class ArtistCharacterPartition<T>(
    val confirmed: List<MergedArtistCharacter<T>>,
    val coStarOnly: List<MergedArtistCharacter<T>>,
) {
    val isEmpty: Boolean
        get() = confirmed.isEmpty() && coStarOnly.isEmpty()
    val totalCount: Int
        get() = confirmed.size + coStarOnly.size
}

internal object DetailProfileAggregator {
    /** UI 层默认折叠时常驻 CV 的可见数量上限。 */
    const val DEFAULT_FREQUENT_VISIBLE_LIMIT = 6
    const val FEATURED_CV_MIN_WORKS = 2

    /**
     * 按规范独立作品集合统计社团用 CV 次数、占比与合作年份跨度。
     *
     * 调用方需先对多语言/重制版本做规范作品去重，避免三语同作把单次合作虚高成 3 次；
     * 仅存在空格/全半角差异的同一 CV 名会自动归并，保留出现频次最高的写法。
     */
    fun aggregateCircleCvStats(
        canonicalWorks: List<CircleCvWorkInput>,
    ): CircleCvBreakdown {
        if (canonicalWorks.isEmpty()) {
            return CircleCvBreakdown(emptyList(), emptyList(), 0, 0)
        }
        data class Bucket(
            val nameCounts: LinkedHashMap<String, Int> = LinkedHashMap(),
            var workCount: Int = 0,
            val years: MutableList<String> = mutableListOf(),
        )

        val buckets = mutableListOf<Bucket>()
        for (work in canonicalWorks) {
            val year = work.releaseYear?.takeIf { it.length >= 4 }?.take(4)
            // 单部作品内先按 cvNamesMatch 去重，防止同一作品 CV 栏重复写同一个人
            val workCvs = mutableListOf<String>()
            for (raw in work.cvNames) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                if (workCvs.none { cvNamesMatch(it, trimmed) }) {
                    workCvs += trimmed
                }
            }
            for (cv in workCvs) {
                val bucket =
                    buckets.firstOrNull { existing ->
                        existing.nameCounts.keys.any { cvNamesMatch(it, cv) }
                    }
                        ?: Bucket().also { buckets += it }
                bucket.nameCounts[cv] = (bucket.nameCounts[cv] ?: 0) + 1
                bucket.workCount++
                if (year != null) {
                    bucket.years += year
                }
            }
        }
        if (buckets.isEmpty()) {
            return CircleCvBreakdown(emptyList(), emptyList(), canonicalWorks.size, 0)
        }
        val denom = canonicalWorks.size.coerceAtLeast(1)
        val sorted =
            buckets
                .map { bucket ->
                    val displayName =
                        bucket.nameCounts.entries
                            .maxWith(
                                compareBy<Map.Entry<String, Int>> { it.value }
                                    .thenByDescending { it.key.length }
                            )
                            .key
                    val sortedYears = bucket.years.sorted()
                    val share = ((bucket.workCount * 100.0) / denom).roundToInt().coerceIn(1, 100)
                    CircleCvStat(
                        name = displayName,
                        workCount = bucket.workCount,
                        sharePercent = share,
                        firstYear = sortedYears.firstOrNull(),
                        lastYear = sortedYears.lastOrNull(),
                    )
                }
                .sortedWith(
                    compareByDescending<CircleCvStat> { it.workCount }
                        .thenByDescending { it.lastYear.orEmpty() }
                        .thenBy { it.name.lowercase() }
                )

        val frequent = sorted.filter { it.workCount >= FEATURED_CV_MIN_WORKS }
        val singleWork = sorted.filter { it.workCount == 1 }
        return CircleCvBreakdown(
            frequent = frequent,
            singleWork = singleWork,
            totalCanonicalWorks = canonicalWorks.size,
            totalUniqueCvs = sorted.size,
        )
    }

    /**
     * 按 CV 资料页的合作社团输入统计独立作品占比、年份跨度与两段分层。
     *
     * 排序规则为作品数降序、最新年份降序、名称小写升序；仅按作品数是否 ≥ 2 拆分，
     * 不做数量截断，由 UI 层决定默认折叠范围。
     */
    fun <T> aggregateArtistCircleStats(
        circles: List<ArtistCircleInput<T>>,
        totalCanonicalWorks: Int,
    ): ArtistCircleBreakdown<T> {
        val valid = circles.filter { it.canonicalWorkCount > 0 && it.name.isNotBlank() }
        if (valid.isEmpty()) {
            return ArtistCircleBreakdown(emptyList(), emptyList(), totalCanonicalWorks, 0)
        }
        val denom = totalCanonicalWorks.coerceAtLeast(1)
        val sorted =
            valid
                .map { c ->
                    val sortedYears =
                        c.years
                            .mapNotNull { it.takeIf { year -> year.length >= 4 }?.take(4) }
                            .sorted()
                    val share =
                        ((c.canonicalWorkCount * 100.0) / denom).roundToInt().coerceIn(1, 100)
                    ArtistCircleStat(
                        name = c.name,
                        canonicalWorkCount = c.canonicalWorkCount,
                        sharePercent = share,
                        firstYear = sortedYears.firstOrNull(),
                        lastYear = sortedYears.lastOrNull(),
                        payload = c.payload,
                    )
                }
                .sortedWith(
                    compareByDescending<ArtistCircleStat<T>> { it.canonicalWorkCount }
                        .thenByDescending { it.lastYear.orEmpty() }
                        .thenBy { it.name.lowercase() }
                )
        return ArtistCircleBreakdown(
            frequent = sorted.filter { it.canonicalWorkCount >= FEATURED_CV_MIN_WORKS },
            singleWork = sorted.filter { it.canonicalWorkCount == 1 },
            totalCanonicalWorks = totalCanonicalWorks,
            totalUniqueCircles = sorted.size,
        )
    }

    /** 将 [DoujinCharacter] 列表按折叠身份键索引为「角色键 → 简体中文人设简介」映射。 */
    fun buildCharacterDescriptionIndex(characters: List<DoujinCharacter>): Map<String, String> {
        if (characters.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (ch in characters) {
            val desc = ch.description.trim()
            if (desc.isEmpty()) continue
            val keys = buildList {
                add(foldedCharacterKey(ch.name))
                for (alias in ch.aliases) {
                    add(foldedCharacterKey(alias))
                }
            }
            for (key in keys) {
                if (key.isEmpty()) continue
                val prev = map[key]
                if (prev == null || desc.length > prev.length) {
                    map[key] = desc
                }
            }
        }
        return map
    }

    /**
     * 将 CV 作品里的登场人物按 [CharacterProfileNames.identityKeys] 并查集跨作品归并，
     * 与 [countDistinctCharacters] 保持 1:1 人数一致，并汇总人设简介、关联作品列表与共演标记。
     */
    fun <T> aggregateArtistCharacters(
        albumInputs: List<ArtistCharacterAlbumInput<T>>,
        countCanonicalWorks: (List<T>) -> Int = { it.size },
    ): List<MergedArtistCharacter<T>> {
        data class Occurrence(
            val profile: CharacterProfileNames,
            val albumInput: ArtistCharacterAlbumInput<T>,
            val description: String,
        )

        val occurrences = mutableListOf<Occurrence>()
        for (input in albumInputs) {
            for (profile in input.cast) {
                if (profile.identityKeys.isEmpty() && profile.primary.isBlank()) continue
                val desc =
                    profile.identityKeys
                        .mapNotNull { input.descriptionsByKey[it] }
                        .maxByOrNull { it.length }
                        .orEmpty()
                occurrences += Occurrence(profile, input, desc)
            }
        }
        if (occurrences.isEmpty()) return emptyList()

        // 并查集：与 countDistinctCharacters 完全一致（共享任意长度 ≥ 2 身份键即归为同一角色）
        val parent = IntArray(occurrences.size) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var cur = x
            while (parent[cur] != r) {
                val next = parent[cur]
                parent[cur] = r
                cur = next
            }
            return r
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }

        val ownerByKey = HashMap<String, Int>()
        for (i in occurrences.indices) {
            val keys = occurrences[i].profile.identityKeys.filter { it.length >= 2 }
            for (key in keys) {
                val prev = ownerByKey.putIfAbsent(key, i)
                if (prev != null) union(prev, i)
            }
        }

        val clusters = LinkedHashMap<Int, MutableList<Occurrence>>()
        for (i in occurrences.indices) {
            clusters.getOrPut(find(i)) { mutableListOf() }.add(occurrences[i])
        }

        val merged =
            clusters.values.map { list ->
                // 主名选择：优先出现次数最多的 primary，同频次优先较短的干净名称（带别名信息不丢）
                val primaryCounts = LinkedHashMap<String, Int>()
                for (occ in list) {
                    val p = occ.profile.primary.trim()
                    if (p.isNotEmpty()) {
                        primaryCounts[p] = (primaryCounts[p] ?: 0) + 1
                    }
                }
                val primaryName =
                    primaryCounts.entries
                        .maxWithOrNull(
                            compareBy<Map.Entry<String, Int>> { it.value }
                                .thenBy { -it.key.length }
                        )
                        ?.key
                        ?: list.first().profile.primary

                val primaryKey = foldedCharacterKey(primaryName)
                val aliases =
                    list
                        .flatMap { it.profile.allNames }
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && foldedCharacterKey(it) != primaryKey }
                        .distinctBy { foldedCharacterKey(it).ifEmpty { it } }

                val description =
                    list
                        .map { it.description.trim() }
                        .filter { it.isNotEmpty() }
                        .maxByOrNull { it.length }
                        .orEmpty()

                val uniqueAlbums =
                    list
                        .map { it.albumInput }
                        .distinctBy { it.album }
                        .sortedWith(
                            compareBy<ArtistCharacterAlbumInput<T>> { it.releaseDay.isNullOrBlank() }
                                .thenBy { it.releaseDay.orEmpty() }
                                .thenBy { it.title }
                        )
                val albumRefs =
                    uniqueAlbums.map { inp ->
                        ArtistCharacterAlbumRef(
                            album = inp.album,
                            title = inp.title,
                            detailLine = inp.detailLine,
                            releaseDay = inp.releaseDay,
                            seriesName = inp.seriesName,
                            isCoStarWork = inp.isCoStarWork,
                        )
                    }
                val canonicalCount =
                    countCanonicalWorks(uniqueAlbums.map { it.album }).coerceAtLeast(1)
                val years =
                    uniqueAlbums
                        .mapNotNull { it.releaseDay?.takeIf { d -> d.length >= 4 }?.take(4) }
                        .sorted()
                val seriesCounts =
                    uniqueAlbums
                        .mapNotNull { it.seriesName?.takeIf { s -> s.isNotBlank() } }
                        .groupingBy { it }
                        .eachCount()
                val dominantSeries = seriesCounts.maxByOrNull { it.value }?.key
                val isCoStarOnly = uniqueAlbums.all { it.isCoStarWork }
                val latestDay =
                    uniqueAlbums.mapNotNull { it.releaseDay?.takeIf { d -> d.isNotBlank() } }.maxOrNull()
                        .orEmpty()

                MergedArtistCharacter(
                    primaryName = primaryName,
                    aliases = aliases,
                    description = description,
                    canonicalWorkCount = canonicalCount,
                    albums = albumRefs,
                    seriesLabel = dominantSeries,
                    firstYear = years.firstOrNull(),
                    lastYear = years.lastOrNull(),
                    isCoStarOnly = isCoStarOnly,
                    latestReleaseDay = latestDay,
                )
            }

        // 排序：独演多作常驻角色 → 独演单作（按最新发售日） → 多人共演作品人物
        return merged.sortedWith(
            compareBy<MergedArtistCharacter<T>> { it.isCoStarOnly }
                .thenByDescending { if (it.canonicalWorkCount >= 2) it.canonicalWorkCount else 0 }
                .thenByDescending { it.latestReleaseDay }
                .thenBy { it.primaryName.lowercase() }
        )
    }

    /** 将归并后的登场人物拆分为确认角色与纯多人共演作品角色两个分区。 */
    fun <T> aggregateArtistCharactersPartitioned(
        albumInputs: List<ArtistCharacterAlbumInput<T>>,
        countCanonicalWorks: (List<T>) -> Int = { it.size },
    ): ArtistCharacterPartition<T> {
        val (confirmed, coStarOnly) =
            aggregateArtistCharacters(albumInputs, countCanonicalWorks).partition { !it.isCoStarOnly }
        return ArtistCharacterPartition(confirmed, coStarOnly)
    }
}
