/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SeriesResolver.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.doujin

import java.text.Normalizer
import java.util.Locale
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.tag.Name

/** 系列归属的置信度来源。 */
enum class SeriesConfidence {
    /** 人工/PC 端手改的 `series_override`，最高优先级。 */
    MANUAL_OVERRIDE,

    /** DLsite 官方系列（`series_id` / `series_name` / 名册互联）。 */
    OFFICIAL,

    /** 无官方系列字段，但通过正文系列声明或续篇引用连接而成的独立系列（≥2 部）。 */
    INFERRED,
}

/** 排序后的系列内顺序键：罗马数字分部 → 明确序号 → 日文版发售日。 */
internal data class SeriesOrder(val part: Int, val ordinal: Int, val releaseDate: String) :
    Comparable<SeriesOrder> {
    override fun compareTo(other: SeriesOrder) =
        compareValuesBy(this, other, { it.part }, { it.ordinal }, { it.releaseDate })
}

/** 已解析的一个系列分组（面向 UI 展示与全站消费）。 */
data class ResolvedSeriesGroup(
    val key: String,
    val name: String,
    val confidence: SeriesConfidence,
    val albums: List<Album>,
    val latestJapaneseReleaseDate: String,
    val officialSeriesId: String = "",
)

/** 单张专辑在系列索引中的归属摘要。 */
data class ResolvedAlbumSeries(
    val key: String,
    val name: String,
    val confidence: SeriesConfidence,
    val groupSize: Int,
    val latestJapaneseReleaseDate: String,
    val albumJapaneseReleaseDate: String,
    val officialSeriesId: String = "",
)

/** 纯 DoujinMeta 层的系列分组结果（便于无 Android/Album 依赖的单元测试）。 */
internal data class ResolvedMetaSeriesGroup(
    val key: String,
    val name: String,
    val confidence: SeriesConfidence,
    val metas: List<DoujinMeta>,
    val latestJapaneseReleaseDate: String,
    val officialSeriesId: String = "",
)

/** 全库系列解析索引。 */
class SeriesIndex(
    val groups: List<ResolvedSeriesGroup>,
    val byAlbumUid: Map<String, ResolvedAlbumSeries>,
    val japaneseReleaseDateByUid: Map<String, String>,
) {
    fun seriesOf(album: Album?): ResolvedAlbumSeries? =
        album?.let { byAlbumUid[it.uid.toString()] }

    fun japaneseReleaseDateOf(album: Album?): String? =
        album?.let { japaneseReleaseDateByUid[it.uid.toString()] }

    companion object {
        val EMPTY = SeriesIndex(emptyList(), emptyMap(), emptyMap())
    }
}

/** 单部作品抽取出的系列证据。 */
internal data class SeriesEvidence(
    val identities: Set<String>,
    val editionTargetId: String?,
    val officialSeriesId: String,
    val officialSeriesName: String,
    val overrideSeriesName: String,
    val declaredSeriesNames: List<String>,
    val declaredSeriesKeys: Set<String>,
    val allSeriesKeys: Set<String>,
    val references: Set<String>,
    val rosterIds: Set<String>,
)

/**
 * 全站统一的社团系列判断引擎。
 *
 * 1. `series_override` 最高优先级直接成组；
 * 2. 官方 `series_id`、官方 `series_name`、`series_works` 名册与正文系列/续篇/版本声明联合建图；
 * 3. 单部官方系列保留展示；纯非官方正文推断系列要求 ≥2 部不同作品且存在系列/续篇边（排除单品双语版误判）；
 * 4. 所有发售日按「`orig_release_date` → 库内/名册原版发售日 → 自身 `release_date`」三级取日文原版发售日。
 */
internal object SeriesResolver {

    fun seriesKey(value: String): String =
        foldCjkVariants(Normalizer.normalize(value, Normalizer.Form.NFKC))
            .filter { it.isLetterOrDigit() }
            .lowercase(Locale.ROOT)

    fun seriesOrdinal(title: String): Int {
        val digits =
            SERIES_ORDINAL.find(title)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
                ?: return Int.MAX_VALUE
        return digits
            .map { if (it in '０'..'９') '0' + (it - '０') else it }
            .joinToString("")
            .toIntOrNull() ?: Int.MAX_VALUE
    }

    fun seriesPart(title: String): Int =
        ROMAN_PARTS.indexOfFirst { it in title }.let { if (it < 0) 0 else it % PART_STRIDE + 1 }

    fun seriesOrderKey(title: String, releaseDate: String): SeriesOrder =
        SeriesOrder(seriesPart(title), seriesOrdinal(title), releaseDate.ifBlank { "9999" })

    fun extractSeriesEvidence(meta: DoujinMeta): SeriesEvidence {
        val identities = linkedSetOf<String>()
        if (meta.productId.isNotBlank()) identities.add(meta.productId.uppercase())
        for (alias in meta.rjAliases) {
            val clean = alias.trim().uppercase()
            if (clean.isNotEmpty()) identities.add(clean)
        }
        val origId = meta.origProductId.trim().uppercase()
        if (origId.isNotEmpty()) identities.add(origId)

        var editionTargetId: String? = null
        val references = linkedSetOf<String>()
        val declaredNames = mutableListOf<String>()
        val declaredKeys = linkedSetOf<String>()
        val allKeys = linkedSetOf<String>()

        val officialId = meta.seriesId.trim().uppercase()
        val officialName = meta.seriesName.trim()
        val overrideName = meta.seriesOverride.trim()
        if (officialName.isNotEmpty()) {
            seriesKey(officialName).takeIf { it.isNotEmpty() }?.let { allKeys.add(it) }
        }

        for (section in meta.sections) {
            if (section.kind != DoujinSectionKind.STORY && section.kind != DoujinSectionKind.OTHER) {
                continue
            }
            if (RECOMMENDATION.containsMatchIn(section.heading)) continue
            val lines = section.text.lines()
            for ((index, line) in lines.withIndex()) {
                val clauses =
                    line.split(CLAUSE_SPLIT).map {
                        it.trim().trimStart('※', '*', '＊', '・', '●').trim()
                    }
                val nonEmptyIndices =
                    clauses.indices.filter { clauses[it].isNotEmpty() }
                val lastClauseIndex = nonEmptyIndices.lastOrNull() ?: -1

                for (clauseIdx in nonEmptyIndices) {
                    val statement = clauses[clauseIdx]
                    if (RECOMMENDATION.containsMatchIn(statement)) continue
                    val ids = PRODUCT_ID.findAll(statement).map { it.value.uppercase() }.toSet()
                    if (EDITION_STATEMENT.containsMatchIn(statement) && ids.size == 1) {
                        val target = ids.first()
                        identities.add(target)
                        if (editionTargetId == null) {
                            editionTargetId = target
                        }
                    }
                    val declaration = SERIES_DECLARATION.find(statement)
                    if (declaration != null) {
                        val rawDeclared = declaration.groupValues[1].trim()
                        val key = seriesKey(rawDeclared)
                        if (key.isNotEmpty()) {
                            declaredNames.add(rawDeclared)
                            declaredKeys.add(key)
                            allKeys.add(key)
                        }
                    }
                    if (SEQUEL_STATEMENT.containsMatchIn(statement) || declaration != null) {
                        if (ids.size == 1) references.addAll(ids)
                        if (clauseIdx == lastClauseIndex) {
                            val next = lines.getOrNull(index + 1)?.trim().orEmpty()
                            if (WORK_LINK.matches(next)) {
                                references.addAll(
                                    PRODUCT_ID.findAll(next).map { it.value.uppercase() }.toList()
                                )
                            }
                        }
                    }
                }
            }
        }

        val rosterIds =
            meta.seriesWorks
                .mapNotNull { it.productId.trim().uppercase().takeIf(String::isNotEmpty) }
                .toSet()

        return SeriesEvidence(
            identities = identities,
            editionTargetId = editionTargetId,
            officialSeriesId = officialId,
            officialSeriesName = officialName,
            overrideSeriesName = overrideName,
            declaredSeriesNames = declaredNames,
            declaredSeriesKeys = declaredKeys,
            allSeriesKeys = allKeys,
            references = references,
            rosterIds = rosterIds,
        )
    }

    /** 三级解析单部作品的日文原版发售日（ISO `YYYY-MM-DD`）。 */
    fun resolveJapaneseReleaseDate(
        meta: DoujinMeta,
        allMetasByProductId: Map<String, DoujinMeta>,
        seriesWorkDateById: Map<String, String> = emptyMap(),
        editionTargetId: String? = null,
        albumFallbackDate: String? = null,
    ): String {
        // L1：直接读取 orig_release_date
        SortBasis.normalizeIsoDate(meta.origReleaseDate)?.let { return it }

        // L2：通过 orig_product_id 或同内容版本声明查找库内原版或名册中的原版发售日
        val candidates =
            listOfNotNull(
                meta.origProductId.trim().uppercase().takeIf { it.isNotEmpty() },
                editionTargetId?.trim()?.uppercase()?.takeIf { it.isNotEmpty() },
            )
        for (origId in candidates) {
            if (origId == meta.productId.uppercase()) continue
            val origMeta = allMetasByProductId[origId]
            if (origMeta != null) {
                SortBasis.normalizeIsoDate(origMeta.origReleaseDate)?.let { return it }
                SortBasis.normalizeIsoDate(origMeta.releaseDate)?.let { return it }
            }
            meta.seriesWorks
                .firstOrNull { it.productId.equals(origId, ignoreCase = true) }
                ?.let { work -> SortBasis.normalizeIsoDate(work.releaseDate)?.let { return it } }
            seriesWorkDateById[origId]?.let { return it }
        }

        // L3：回退当前作品自身发售日
        return SortBasis.normalizeIsoDate(meta.releaseDate)
            ?: SortBasis.normalizeIsoDate(albumFallbackDate)
            ?: ""
    }

    fun resolveIndex(
        albums: Collection<Album>,
        referenceAlbums: Collection<Album> = albums,
    ): SeriesIndex {
        if (albums.isEmpty()) return SeriesIndex.EMPTY

        val refMetas =
            referenceAlbums.mapNotNull { album -> DoujinAggregator.metaOf(album) }
        val (allMetasById, seriesWorkDateById) = buildReferenceMaps(refMetas)

        val entries = mutableListOf<Entry<Album>>()
        val jpDateByUid = LinkedHashMap<String, String>()
        for (album in albums) {
            val meta = DoujinAggregator.metaOf(album) ?: continue
            val evidence = extractSeriesEvidence(meta)
            val fallbackDate = album.dates?.min?.toString()
            val jpDate =
                resolveJapaneseReleaseDate(
                    meta = meta,
                    allMetasByProductId = allMetasById,
                    seriesWorkDateById = seriesWorkDateById,
                    editionTargetId = evidence.editionTargetId,
                    albumFallbackDate = fallbackDate,
                )
            jpDateByUid[album.uid.toString()] = jpDate
            val fallbackTitle = (album.name as? Name.Known)?.raw.orEmpty()
            entries +=
                Entry(
                    payload = album,
                    meta = meta,
                    evidence = evidence,
                    displayTitle = meta.title.ifBlank { fallbackTitle },
                    jpReleaseDate = jpDate,
                )
        }

        val resolved = resolveEntries(entries)
        val groups =
            resolved.map { group ->
                ResolvedSeriesGroup(
                    key = group.key,
                    name = group.name,
                    confidence = group.confidence,
                    albums = group.items.map { it.payload },
                    latestJapaneseReleaseDate = group.latestJapaneseReleaseDate,
                    officialSeriesId = group.officialSeriesId,
                )
            }
        val byUid = LinkedHashMap<String, ResolvedAlbumSeries>(entries.size)
        for (group in resolved) {
            for (item in group.items) {
                byUid[item.payload.uid.toString()] =
                    ResolvedAlbumSeries(
                        key = group.key,
                        name = group.name,
                        confidence = group.confidence,
                        groupSize = group.items.size,
                        latestJapaneseReleaseDate = group.latestJapaneseReleaseDate,
                        albumJapaneseReleaseDate = item.jpReleaseDate,
                        officialSeriesId = group.officialSeriesId,
                    )
            }
        }
        return SeriesIndex(groups, byUid, jpDateByUid)
    }

    internal fun resolveMetaGroups(
        metas: Collection<DoujinMeta>,
        referenceMetas: Collection<DoujinMeta> = metas,
    ): List<ResolvedMetaSeriesGroup> {
        if (metas.isEmpty()) return emptyList()
        val (allMetasById, seriesWorkDateById) = buildReferenceMaps(referenceMetas)
        val entries =
            metas.map { meta ->
                val evidence = extractSeriesEvidence(meta)
                val jpDate =
                    resolveJapaneseReleaseDate(
                        meta = meta,
                        allMetasByProductId = allMetasById,
                        seriesWorkDateById = seriesWorkDateById,
                        editionTargetId = evidence.editionTargetId,
                    )
                Entry(
                    payload = meta,
                    meta = meta,
                    evidence = evidence,
                    displayTitle = meta.title,
                    jpReleaseDate = jpDate,
                )
            }
        return resolveEntries(entries).map { group ->
            ResolvedMetaSeriesGroup(
                key = group.key,
                name = group.name,
                confidence = group.confidence,
                metas = group.items.map { it.payload },
                latestJapaneseReleaseDate = group.latestJapaneseReleaseDate,
                officialSeriesId = group.officialSeriesId,
            )
        }
    }

    private fun buildReferenceMaps(
        metas: Collection<DoujinMeta>
    ): Pair<Map<String, DoujinMeta>, Map<String, String>> {
        val byId = LinkedHashMap<String, DoujinMeta>(metas.size)
        val workDates = LinkedHashMap<String, String>()
        for (meta in metas) {
            val pid = meta.productId.trim().uppercase()
            if (pid.isNotEmpty() && !byId.containsKey(pid)) {
                byId[pid] = meta
            }
            for (work in meta.seriesWorks) {
                val wid = work.productId.trim().uppercase()
                val date = SortBasis.normalizeIsoDate(work.releaseDate)
                if (wid.isNotEmpty() && date != null && !workDates.containsKey(wid)) {
                    workDates[wid] = date
                }
            }
        }
        return byId to workDates
    }

    private data class Entry<T>(
        val payload: T,
        val meta: DoujinMeta,
        val evidence: SeriesEvidence,
        val displayTitle: String,
        val jpReleaseDate: String,
    )

    private data class InternalGroup<T>(
        val key: String,
        val name: String,
        val confidence: SeriesConfidence,
        val items: List<Entry<T>>,
        val latestJapaneseReleaseDate: String,
        val officialSeriesId: String,
    )

    private fun <T> resolveEntries(entries: List<Entry<T>>): List<InternalGroup<T>> {
        if (entries.isEmpty()) return emptyList()
        val result = mutableListOf<InternalGroup<T>>()

        // 1. 人工覆盖（series_override）最高优先级，直接按 (groupKey, seriesKey) 分组
        val manualBuckets = LinkedHashMap<String, MutableList<Entry<T>>>()
        val autoEntries = mutableListOf<Entry<T>>()
        for (entry in entries) {
            val overrideName = entry.evidence.overrideSeriesName
            if (overrideName.isNotEmpty()) {
                val sKey = seriesKey(overrideName).ifEmpty { overrideName.lowercase(Locale.ROOT) }
                val bucketKey = "${entry.meta.relationGroupKey}|manual|$sKey"
                manualBuckets.getOrPut(bucketKey) { mutableListOf() }.add(entry)
            } else {
                autoEntries += entry
            }
        }

        for ((bucketKey, bucket) in manualBuckets) {
            val sorted = sortGroupEntries(bucket)
            val displayName = pickMostFrequentName(bucket.map { it.evidence.overrideSeriesName })
            val latestDate = sorted.maxOfOrNull { it.jpReleaseDate }.orEmpty()
            result +=
                InternalGroup(
                    key = bucketKey,
                    name = displayName,
                    confidence = SeriesConfidence.MANUAL_OVERRIDE,
                    items = sorted,
                    latestJapaneseReleaseDate = latestDate,
                    officialSeriesId = "",
                )
        }

        // 2. 自动图连通聚类（官方系列 + 非官方正文推断系列）
        val n = autoEntries.size
        if (n > 0) {
            val visited = BooleanArray(n)
            for (start in 0 until n) {
                if (visited[start]) continue
                visited[start] = true
                val queue = ArrayDeque<Int>()
                queue.add(start)
                val component = mutableListOf<Entry<T>>()
                var hasSeriesOrSequelEdge = false

                while (queue.isNotEmpty()) {
                    val idx = queue.removeFirst()
                    val current = autoEntries[idx]
                    component += current
                    for (otherIdx in 0 until n) {
                        if (otherIdx == idx) continue
                        val edge = edgeKind(current, autoEntries[otherIdx]) ?: continue
                        if (edge == EdgeKind.SERIES_OR_SEQUEL) {
                            hasSeriesOrSequelEdge = true
                        }
                        if (!visited[otherIdx]) {
                            visited[otherIdx] = true
                            queue.add(otherIdx)
                        }
                    }
                }

                val officialIds =
                    component.mapNotNull { it.evidence.officialSeriesId.takeIf(String::isNotEmpty) }.distinct()
                val officialNames =
                    component.mapNotNull { it.evidence.officialSeriesName.takeIf(String::isNotEmpty) }
                val hasOfficial = officialIds.isNotEmpty() || officialNames.isNotEmpty()
                val distinctWorkCount =
                    component.map { it.meta.productId.uppercase() }.distinct().size

                val isValidSeries =
                    hasOfficial || (distinctWorkCount >= 2 && hasSeriesOrSequelEdge)
                if (!isValidSeries) continue

                val sorted = sortGroupEntries(component)
                val latestDate = sorted.maxOfOrNull { it.jpReleaseDate }.orEmpty()
                val declaredNames = component.flatMap { it.evidence.declaredSeriesNames }
                val primaryOfficialId = officialIds.firstOrNull().orEmpty()
                val displayName =
                    when {
                        officialNames.isNotEmpty() -> pickMostFrequentName(officialNames)
                        declaredNames.isNotEmpty() -> pickMostFrequentName(declaredNames)
                        else -> cleanFirstWorkSeriesTitle(sorted.first().displayTitle)
                    }.ifBlank { sorted.first().meta.productId }

                val groupKey =
                    if (primaryOfficialId.isNotEmpty()) {
                        "sid:$primaryOfficialId"
                    } else {
                        val nKey = seriesKey(displayName).ifEmpty { displayName.lowercase(Locale.ROOT) }
                        "name:${sorted.first().meta.relationGroupKey}:$nKey"
                    }

                result +=
                    InternalGroup(
                        key = groupKey,
                        name = displayName,
                        confidence =
                            if (hasOfficial) SeriesConfidence.OFFICIAL else SeriesConfidence.INFERRED,
                        items = sorted,
                        latestJapaneseReleaseDate = latestDate,
                        officialSeriesId = primaryOfficialId,
                    )
            }
        }

        return result.sortedWith(
            compareByDescending<InternalGroup<T>> { it.items.size }
                .thenByDescending { it.latestJapaneseReleaseDate }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private enum class EdgeKind {
        EDITION_ONLY,
        SERIES_OR_SEQUEL,
    }

    private fun <T> edgeKind(a: Entry<T>, b: Entry<T>): EdgeKind? {
        val idA = a.evidence.officialSeriesId
        val idB = b.evidence.officialSeriesId
        // 明确携带不同官方 series_id 的两部作品禁止连边
        if (idA.isNotEmpty() && idB.isNotEmpty() && idA != idB) {
            return null
        }
        if (idA.isNotEmpty() && idA == idB) {
            return EdgeKind.SERIES_OR_SEQUEL
        }
        val groupA = a.meta.relationGroupKey
        val groupB = b.meta.relationGroupKey
        if (groupA.isBlank() || groupA != groupB) {
            return null
        }
        if (
            a.evidence.allSeriesKeys.any { it in b.evidence.allSeriesKeys } ||
                a.evidence.references.any { it in b.evidence.identities } ||
                b.evidence.references.any { it in a.evidence.identities } ||
                a.evidence.rosterIds.any { it in b.evidence.identities } ||
                b.evidence.rosterIds.any { it in a.evidence.identities }
        ) {
            return EdgeKind.SERIES_OR_SEQUEL
        }
        if (a.evidence.identities.any { it in b.evidence.identities }) {
            return EdgeKind.EDITION_ONLY
        }
        return null
    }

    private fun <T> sortGroupEntries(entries: List<Entry<T>>): List<Entry<T>> =
        entries.sortedWith(
            compareBy<Entry<T>> { seriesOrderKey(it.displayTitle, it.jpReleaseDate) }
                .thenBy { it.jpReleaseDate.ifBlank { "9999" } }
                .thenBy { it.meta.productId }
        )

    private fun pickMostFrequentName(candidates: List<String>): String {
        val counts = LinkedHashMap<String, Int>()
        for (raw in candidates) {
            val clean = raw.trim()
            if (clean.isNotEmpty()) {
                counts[clean] = (counts[clean] ?: 0) + 1
            }
        }
        return counts.entries.maxByOrNull { it.value }?.key.orEmpty()
    }

    internal fun cleanFirstWorkSeriesTitle(title: String): String {
        var current = title.trim()
        while (true) {
            val next = EDITION_PREFIX.replaceFirst(current, "").trim()
            if (next == current) break
            current = next
        }
        return current.ifBlank { title.trim() }
    }

    private val EDITION_PREFIX =
        Regex(
            "^[\\s]*[【\\[](?:简体中文版?|繁體中文版?|繁体中文版?|中文版?|日本語版?|日文版?|中国語版?|韓国語版?|英語版?|官中)[】\\]]"
        )

    private val CLAUSE_SPLIT = Regex("[。！？!?]+")
    private val PRODUCT_ID = Regex("(?i)(?<![a-z0-9])(?:RJ|BJ)[0-9]{6,}(?![a-z0-9])")
    private val RECOMMENDATION = Regex("推荐|推薦|おすすめ|オススメ|他の作品|其他作品")
    private val EDITION_STATEMENT = Regex("(?:本作品|本作|此作品).*(?:内容重复|內容重複|内容重複|同一内容|同じ内容)")
    private val SEQUEL_STATEMENT =
        Regex("(?:(?:这是|這是).*(?:前作|续篇|續篇)|(?:本作は|本作品は|前作|前編).*(?:続編|続き))")
    private val SERIES_DECLARATION =
        Regex(
            "(?:^|(?:这是|這是|本作は|本作品は|人気|大好評|シリーズ))[^「《『\\n]{0,12}[「《『]([^」》』\\n]{2,120})[」》』]\\s*(?:シリーズ(?:の)?|系列(?:的)?)\\s*(?:第?[0-9０-９一二三四五六七八九十]+)(?:作目|作|部|弾目|弾|弹|巻|卷|話|话|回)"
        )
    private val WORK_LINK =
        Regex(
            "https://www\\.dlsite\\.com/[a-z-]+/work/=/product_id/(?:RJ|BJ)[0-9]{6,}\\.html(?:[?#].*)?",
            RegexOption.IGNORE_CASE,
        )

    private val SERIES_ORDINAL =
        Regex(
            "(?i)(?:\\bcase\\s*[.#]?\\s*([0-9０-９]+))" +
                "|(?:\\bno[.'’]?\\s*([0-9０-９]+))" +
                "|(?:\\bvol(?:ume)?\\.?\\s*([0-9０-９]+))" +
                "|(?:\\bpart\\.?\\s*([0-9０-９]+))" +
                "|(?:第\\s*([0-9０-９]+)\\s*[話话回作部章弾弹巻卷篇集])" +
                "|(?:その\\s*([0-9０-９]+))"
        )
    private const val ROMAN_PARTS = "ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅰⅱⅲⅳⅴⅵⅶⅷⅸⅹ"
    private const val PART_STRIDE = 10
}
