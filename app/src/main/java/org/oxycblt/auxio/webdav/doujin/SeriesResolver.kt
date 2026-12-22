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
    val identitiesByUid: Map<String, Set<String>> = emptyMap(),
) {
    private val groupsByKey: Map<String, ResolvedSeriesGroup> = groups.associateBy { it.key }

    fun seriesOf(album: Album?): ResolvedAlbumSeries? =
        album?.let { byAlbumUid[it.uid.toString()] }

    fun groupOf(key: String?): ResolvedSeriesGroup? = key?.let { groupsByKey[it] }

    fun groupOf(album: Album?): ResolvedSeriesGroup? = seriesOf(album)?.let { groupsByKey[it.key] }

    fun japaneseReleaseDateOf(album: Album?): String? =
        album?.let { japaneseReleaseDateByUid[it.uid.toString()] }

    fun identitiesOf(album: Album?): Set<String> =
        album?.let { identitiesByUid[it.uid.toString()] }.orEmpty()

    /**
     * 按规范作品身份去重（同作品的不同语言版本只保留一部，优先保留 [preferredUid] 对应的专辑）。
     * 用于「顺序连播本系列」避免把同一部作品的日文版和中文版连播两遍。
     */
    fun deduplicateCanonicalWorks(albums: List<Album>, preferredUid: String? = null): List<Album> {
        if (albums.size <= 1) return albums
        val kept = mutableListOf<Album>()
        val keptIdentities = mutableListOf<MutableSet<String>>()
        for (album in albums) {
            val uid = album.uid.toString()
            val ids = identitiesByUid[uid].orEmpty()
            val matchIndex =
                if (ids.isEmpty()) -1
                else keptIdentities.indexOfFirst { existing -> ids.any { it in existing } }
            if (matchIndex < 0) {
                kept += album
                keptIdentities += ids.toMutableSet()
            } else {
                keptIdentities[matchIndex].addAll(ids)
                if (preferredUid != null && uid == preferredUid) {
                    kept[matchIndex] = album
                }
            }
        }
        return kept
    }

    companion object {
        val EMPTY = SeriesIndex(emptyList(), emptyMap(), emptyMap(), emptyMap())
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

    private data class CacheKey(
        val generation: Long,
        val albumsSize: Int,
        val albumsHash: Int,
        val refSize: Int,
        val refHash: Int,
    )

    private val cacheLock = Any()
    @Volatile private var cacheGeneration = 0L
    private var cachedFullKey: CacheKey? = null
    private var cachedFullIndex: SeriesIndex? = null
    private var cachedFullAlbumsRef: Collection<Album>? = null
    private var cachedFullRefAlbumsRef: Collection<Album>? = null
    private var cachedFullSize: Int = -1
    private var cachedFullGen: Long = -1L
    private var cachedSubsetKey: CacheKey? = null
    private var cachedSubsetIndex: SeriesIndex? = null
    private val evidenceCache =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<DoujinMeta, SeriesEvidence>())
    private val canonicalTitleCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private const val TITLE_CACHE_LIMIT = 30000
    private const val REF_FAST_PATH_MIN_SIZE = 32

    fun currentCacheGeneration(): Long = cacheGeneration

    /** 当本地元数据或曲库发生变化时清空内存缓存。 */
    fun invalidateCache() {
        synchronized(cacheLock) {
            cacheGeneration++
            cachedFullKey = null
            cachedFullIndex = null
            cachedFullAlbumsRef = null
            cachedFullRefAlbumsRef = null
            cachedFullSize = -1
            cachedFullGen = -1L
            cachedSubsetKey = null
            cachedSubsetIndex = null
        }
        evidenceCache.clear()
    }

    /** 顺序无关的集合指纹：避免调用方拼装不同顺序的同一专辑集合导致缓存 0% 命中。 */
    private fun collectionSignature(albums: Collection<Album>): Int {
        var sum = 0
        var xor = 0
        var count = 0
        for (album in albums) {
            var itemHash = album.uid.hashCode()
            val meta = DoujinAggregator.metaOf(album)
            if (meta != null) {
                itemHash = 31 * itemHash + meta.productId.hashCode()
                itemHash = 31 * itemHash + meta.seriesId.hashCode()
                itemHash = 31 * itemHash + meta.seriesName.hashCode()
                itemHash = 31 * itemHash + meta.seriesOverride.hashCode()
            }
            // 混合高地位减少碰撞，使用加法与异或保证顺序无关
            val mixed = itemHash xor (itemHash ushr 16)
            sum += mixed
            xor = xor xor (mixed * 0x45d9f3b)
            count++
        }
        return (sum * 31 + xor) * 31 + count
    }

    fun seriesKey(value: String): String =
        foldCjkVariants(Normalizer.normalize(value, Normalizer.Form.NFKC))
            .filter { it.isLetterOrDigit() }
            .lowercase(Locale.ROOT)

    /** 去掉语言/版本前缀后的归一化标题键，用于识别同一部作品的不同语言版本。 */
    fun canonicalTitleKey(title: String): String {
        if (title.isEmpty()) return ""
        canonicalTitleCache[title]?.let { return it }
        val cleaned = cleanFirstWorkSeriesTitle(title)
        val computed = seriesKey(CENSOR_MARKS.replace(cleaned, ""))
        if (canonicalTitleCache.size < TITLE_CACHE_LIMIT) {
            canonicalTitleCache[title] = computed
        }
        return computed
    }

    /** 判断标题是否显式带有外语/中文译制版标记，或为纯英文/韩文译制版标题。 */
    fun isForeignEditionTitle(title: String): Boolean {
        val clean = title.trim()
        if (clean.isEmpty()) return false
        if (FOREIGN_EDITION_MARKER.containsMatchIn(clean)) return true
        // 包含韩文 Hangul 音节直接判为韩语译制版
        if (clean.any { it in '\uAC00'..'\uD7A3' }) return true
        // 纯拉丁字母（无任何假名与汉字）且包含空格英文短语，判为英语/欧语译制版
        val hasCjkOrKana =
            clean.any { c ->
                c in '\u3040'..'\u30FF' || c in '\u4E00'..'\u9FFF'
            }
        if (!hasCjkOrKana && clean.count { it in 'a'..'z' || it in 'A'..'Z' } >= 8) return true
        return false
    }

    /**
     * 判断两个标题是否指向同一部作品（容忍审查打码如 `レ○プ`↔`レイプ` 以及译制标题偶发漏字如 `シェハウス`↔`シェアハウス`）。
     */
    fun titlesRepresentSameWork(titleA: String, titleB: String): Boolean {
        val ka = canonicalTitleKey(titleA)
        val kb = canonicalTitleKey(titleB)
        return canonicalKeysRepresentSameWork(ka, kb)
    }

    internal fun canonicalKeysRepresentSameWork(ka: String, kb: String): Boolean {
        if (ka.length < 4 || kb.length < 4) return false
        if (ka == kb) return true
        val maxLen = maxOf(ka.length, kb.length)
        val minLen = minOf(ka.length, kb.length)
        if (maxLen < 12 || minLen * 100 / maxLen < 75) return false
        return bigramJaccard(ka, kb) >= 0.78
    }

    private fun sortedUniqueBigrams(s: String): IntArray {
        val n = s.length - 1
        if (n <= 0) return IntArray(0)
        val arr = IntArray(n)
        for (i in 0 until n) {
            arr[i] = (s[i].code shl 16) or s[i + 1].code
        }
        arr.sort()
        var unique = 1
        for (i in 1 until n) {
            if (arr[i] != arr[unique - 1]) {
                arr[unique++] = arr[i]
            }
        }
        return if (unique == n) arr else arr.copyOf(unique)
    }

    private fun bigramJaccardFromSorted(a: IntArray, b: IntArray): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var i = 0
        var j = 0
        var inter = 0
        while (i < a.size && j < b.size) {
            val va = a[i]
            val vb = b[j]
            when {
                va == vb -> {
                    inter++
                    i++
                    j++
                }
                va < vb -> i++
                else -> j++
            }
        }
        val union = a.size + b.size - inter
        return if (union <= 0) 0.0 else inter.toDouble() / union.toDouble()
    }

    private fun bigramJaccard(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return 0.0
        return bigramJaccardFromSorted(sortedUniqueBigrams(a), sortedUniqueBigrams(b))
    }

    fun seriesOrdinal(title: String): Int {
        SERIES_ORDINAL.find(title)?.let { match ->
            val digits = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            if (digits != null) {
                parseArabicOrCjkOrdinal(digits)?.let { return it }
            }
        }
        PART_WORD_ORDINAL.find(title)?.let { match ->
            when {
                match.groupValues[1].isNotEmpty() -> return 1
                match.groupValues[2].isNotEmpty() -> return 2
                match.groupValues[3].isNotEmpty() -> return 3
            }
        }
        HASH_OR_BRACKET_ORDINAL.find(title)?.let { match ->
            val digits = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            if (digits != null) {
                val parsed = parseArabicOrCjkOrdinal(digits)
                if (parsed != null && parsed in 1..99) return parsed
            }
        }
        TRAILING_ORDINAL.find(title)?.let { match ->
            val digits = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            if (digits != null) {
                val parsed = parseArabicOrCjkOrdinal(digits)
                if (parsed != null && parsed in 1..99) return parsed
            }
        }
        return Int.MAX_VALUE
    }

    private fun parseArabicOrCjkOrdinal(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val ascii = trimmed.map { if (it in '０'..'９') '0' + (it - '０') else it }.joinToString("")
        ascii.toIntOrNull()?.let { return it }
        return parseCjkNumber(trimmed)
    }

    private fun parseCjkNumber(raw: String): Int? {
        val map =
            mapOf(
                '零' to 0,
                '〇' to 0,
                '一' to 1,
                '二' to 2,
                '三' to 3,
                '四' to 4,
                '五' to 5,
                '六' to 6,
                '七' to 7,
                '八' to 8,
                '九' to 9,
            )
        if (raw == "十") return 10
        if (raw.contains('十')) {
            val parts = raw.split('十')
            if (parts.size != 2) return null
            val tens = if (parts[0].isEmpty()) 1 else map[parts[0].singleOrNull()] ?: return null
            val ones = if (parts[1].isEmpty()) 0 else map[parts[1].singleOrNull()] ?: return null
            return tens * 10 + ones
        }
        if (raw.length == 1) return map[raw[0]]
        return null
    }

    fun seriesPart(title: String): Int =
        ROMAN_PARTS.indexOfFirst { it in title }.let { if (it < 0) 0 else it % PART_STRIDE + 1 }

    fun seriesOrderKey(title: String, releaseDate: String): SeriesOrder =
        SeriesOrder(seriesPart(title), seriesOrdinal(title), releaseDate.ifBlank { "9999" })

    fun extractSeriesEvidence(meta: DoujinMeta): SeriesEvidence {
        evidenceCache[meta]?.let { return it }
        val computed = extractSeriesEvidenceUncached(meta)
        evidenceCache[meta] = computed
        return computed
    }

    private fun extractSeriesEvidenceUncached(meta: DoujinMeta): SeriesEvidence {
        val identities = linkedSetOf<String>()
        if (meta.productId.isNotBlank()) identities.add(meta.productId.uppercase())
        for (alias in meta.rjAliases) {
            val clean = alias.trim().uppercase()
            if (clean.isNotEmpty()) identities.add(clean)
        }
        val origId = meta.origProductId.trim().uppercase()
        if (origId.isNotEmpty()) identities.add(origId)
        for (ed in meta.editionIds) {
            val clean = ed.trim().uppercase()
            if (clean.isNotEmpty()) identities.add(clean)
        }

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

        val gen = cacheGeneration
        if (albums.size >= REF_FAST_PATH_MIN_SIZE) {
            synchronized(cacheLock) {
                val hit = cachedFullIndex
                if (
                    hit != null &&
                        cachedFullGen == gen &&
                        albums === cachedFullAlbumsRef &&
                        referenceAlbums === cachedFullRefAlbumsRef &&
                        albums.size == cachedFullSize
                ) {
                    return hit
                }
            }
        }

        val isFull = albums === referenceAlbums || albums.size == referenceAlbums.size
        val key =
            CacheKey(
                generation = gen,
                albumsSize = albums.size,
                albumsHash = collectionSignature(albums),
                refSize = referenceAlbums.size,
                refHash =
                    if (albums === referenceAlbums) 0 else collectionSignature(referenceAlbums),
            )
        synchronized(cacheLock) {
            if (isFull && cachedFullKey == key) {
                cachedFullIndex?.let { hit ->
                    if (albums.size >= REF_FAST_PATH_MIN_SIZE) {
                        cachedFullAlbumsRef = albums
                        cachedFullRefAlbumsRef = referenceAlbums
                        cachedFullSize = albums.size
                        cachedFullGen = gen
                    }
                    return hit
                }
            } else if (!isFull && cachedSubsetKey == key) {
                cachedSubsetIndex?.let { return it }
            }
        }

        val refMetas =
            referenceAlbums.mapNotNull { album -> DoujinAggregator.metaOf(album) }
        val (allMetasById, seriesWorkDateById) = buildReferenceMaps(refMetas)

        val entries = mutableListOf<Entry<Album>>()
        val jpDateByUid = LinkedHashMap<String, String>()
        val identitiesByUid = LinkedHashMap<String, Set<String>>()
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
            val uid = album.uid.toString()
            jpDateByUid[uid] = jpDate
            identitiesByUid[uid] = evidence.identities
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
        val index = SeriesIndex(groups, byUid, jpDateByUid, identitiesByUid)
        synchronized(cacheLock) {
            if (key.generation == cacheGeneration) {
                if (isFull) {
                    cachedFullKey = key
                    cachedFullIndex = index
                    if (albums.size >= REF_FAST_PATH_MIN_SIZE) {
                        cachedFullAlbumsRef = albums
                        cachedFullRefAlbumsRef = referenceAlbums
                        cachedFullSize = albums.size
                        cachedFullGen = key.generation
                    }
                } else {
                    cachedSubsetKey = key
                    cachedSubsetIndex = index
                }
            }
        }
        return index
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

        // 2. 自动图连通聚类（官方系列 + 非官方正文推断系列），基于倒排索引近线性建图
        val n = autoEntries.size
        if (n > 0) {
            val adjacency = Array(n) { LinkedHashMap<Int, EdgeKind>() }
            fun connect(i: Int, j: Int, kind: EdgeKind) {
                if (i == j) return
                val idA = autoEntries[i].evidence.officialSeriesId
                val idB = autoEntries[j].evidence.officialSeriesId
                // 明确携带不同官方 series_id 的两部作品禁止连边
                if (idA.isNotEmpty() && idB.isNotEmpty() && idA != idB) return
                val prev = adjacency[i][j]
                if (prev == null || (prev == EdgeKind.EDITION_ONLY && kind == EdgeKind.SERIES_OR_SEQUEL)) {
                    adjacency[i][j] = kind
                    adjacency[j][i] = kind
                }
            }

            // 2a. 相同官方 series_id 互连
            val byOfficialId = LinkedHashMap<String, MutableList<Int>>()
            val byGroup = LinkedHashMap<String, MutableList<Int>>()
            for (i in 0 until n) {
                val entry = autoEntries[i]
                val oid = entry.evidence.officialSeriesId
                if (oid.isNotEmpty()) {
                    byOfficialId.getOrPut(oid) { mutableListOf() }.add(i)
                }
                val gk = entry.meta.relationGroupKey
                if (gk.isNotBlank()) {
                    byGroup.getOrPut(gk) { mutableListOf() }.add(i)
                }
            }
            for (bucket in byOfficialId.values) {
                if (bucket.size < 2) continue
                val anchor = bucket[0]
                for (k in 1 until bucket.size) {
                    connect(anchor, bucket[k], EdgeKind.SERIES_OR_SEQUEL)
                }
            }

            // 2b. 同社团内按 seriesKey / identities / references / rosterIds 建边
            for (groupIndices in byGroup.values) {
                if (groupIndices.size < 2) continue
                val bySeriesKey = LinkedHashMap<String, MutableList<Int>>()
                val byIdentity = LinkedHashMap<String, MutableList<Int>>()
                for (i in groupIndices) {
                    val ev = autoEntries[i].evidence
                    for (sk in ev.allSeriesKeys) {
                        bySeriesKey.getOrPut(sk) { mutableListOf() }.add(i)
                    }
                    for (id in ev.identities) {
                        byIdentity.getOrPut(id) { mutableListOf() }.add(i)
                    }
                }
                for (bucket in bySeriesKey.values) {
                    if (bucket.size < 2) continue
                    for (a in 0 until bucket.size) {
                        for (b in a + 1 until bucket.size) {
                            connect(bucket[a], bucket[b], EdgeKind.SERIES_OR_SEQUEL)
                        }
                    }
                }
                for (bucket in byIdentity.values) {
                    if (bucket.size < 2) continue
                    for (a in 0 until bucket.size) {
                        for (b in a + 1 until bucket.size) {
                            connect(bucket[a], bucket[b], EdgeKind.EDITION_ONLY)
                        }
                    }
                }
                for (i in groupIndices) {
                    val ev = autoEntries[i].evidence
                    for (ref in ev.references) {
                        val targets = byIdentity[ref] ?: continue
                        for (j in targets) {
                            connect(i, j, EdgeKind.SERIES_OR_SEQUEL)
                        }
                    }
                    for (rosterId in ev.rosterIds) {
                        val targets = byIdentity[rosterId] ?: continue
                        for (j in targets) {
                            connect(i, j, EdgeKind.SERIES_OR_SEQUEL)
                        }
                    }
                }
                // 2c. 同社团内缺官方系列字段的译制版（如「大家一起来翻译」），若去掉语言前缀后的标题
                // 直接以本社团某个官方系列名（归一化后 ≥4 字符）开头，自动归并至该官方系列。
                val officialSeriesBuckets = LinkedHashMap<String, MutableList<Int>>()
                for (i in groupIndices) {
                    val officialName = autoEntries[i].evidence.officialSeriesName
                    if (officialName.isNotEmpty()) {
                        val sk = seriesKey(officialName)
                        if (sk.length >= 4) {
                            officialSeriesBuckets.getOrPut(sk) { mutableListOf() }.add(i)
                        }
                    }
                }
                if (officialSeriesBuckets.isNotEmpty()) {
                    for (i in groupIndices) {
                        val ev = autoEntries[i].evidence
                        if (ev.officialSeriesId.isNotEmpty() || ev.officialSeriesName.isNotEmpty()) {
                            continue
                        }
                        val titleKey = canonicalTitleKey(autoEntries[i].displayTitle)
                        if (titleKey.length < 4) continue
                        val matched =
                            officialSeriesBuckets.entries
                                .filter { (sk, _) -> titleKey.startsWith(sk) }
                                .maxByOrNull { (sk, _) -> sk.length }
                                ?.value
                        if (!matched.isNullOrEmpty()) {
                            connect(i, matched.first(), EdgeKind.SERIES_OR_SEQUEL)
                        }
                    }
                }
                // 2d. 同社团内缺官方系列字段的译制版，若其标题与本社团某部官方系列作品的 seriesWorks 名册条目
                // 高度相似（容忍审查打码与漏字，如 RJ01386005 ↔ RJ01364161），自动并入该官方系列。
                val rosterHolders =
                    groupIndices.filter { idx ->
                        autoEntries[idx].meta.seriesWorks.isNotEmpty()
                    }
                if (rosterHolders.isNotEmpty()) {
                    val exactTitleHolder = HashMap<String, Int>()
                    val fuzzyRosterCandidates = ArrayList<Triple<String, IntArray, Int>>()
                    for (h in rosterHolders) {
                        for (w in autoEntries[h].meta.seriesWorks) {
                            if (w.title.isBlank()) continue
                            val wk = canonicalTitleKey(w.title)
                            if (wk.length < 4) continue
                            if (!exactTitleHolder.containsKey(wk)) {
                                exactTitleHolder[wk] = h
                                if (wk.length >= 9) {
                                    fuzzyRosterCandidates.add(Triple(wk, sortedUniqueBigrams(wk), h))
                                }
                            }
                        }
                    }
                    for (i in groupIndices) {
                        val ev = autoEntries[i].evidence
                        if (ev.officialSeriesId.isNotEmpty() || ev.officialSeriesName.isNotEmpty()) {
                            continue
                        }
                        val titleI = autoEntries[i].displayTitle
                        if (titleI.isBlank()) continue
                        val ki = canonicalTitleKey(titleI)
                        if (ki.length < 4) continue
                        var holder = exactTitleHolder[ki]
                        if (holder == null && ki.length >= 9 && fuzzyRosterCandidates.isNotEmpty()) {
                            var bigramsI: IntArray? = null
                            for ((wk, wkBigrams, h) in fuzzyRosterCandidates) {
                                val maxLen = maxOf(ki.length, wk.length)
                                val minLen = minOf(ki.length, wk.length)
                                if (maxLen < 12 || minLen * 100 / maxLen < 75) continue
                                val bI = bigramsI ?: sortedUniqueBigrams(ki).also { bigramsI = it }
                                if (bigramJaccardFromSorted(bI, wkBigrams) >= 0.78) {
                                    holder = h
                                    break
                                }
                            }
                        }
                        if (holder != null) {
                            connect(i, holder, EdgeKind.SERIES_OR_SEQUEL)
                        }
                    }
                }
            }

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
                    component += autoEntries[idx]
                    for ((otherIdx, edge) in adjacency[idx]) {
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
                // 按规范作品等价类计数（同一作品的日文版/中文版只算 1 部，避免双语版被误判为系列）
                val distinctWorkCount = countDistinctCanonicalWorks(component)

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

    /** 按 `identities` 等价类合并同作品的不同语言版本，返回真实不同作品数。 */
    private fun <T> countDistinctCanonicalWorks(entries: List<Entry<T>>): Int {
        if (entries.size <= 1) return entries.size
        val parent = IntArray(entries.size) { it }
        fun find(x: Int): Int {
            var cur = x
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }
        val firstByIdentity = HashMap<String, Int>()
        for (i in entries.indices) {
            val ids = entries[i].evidence.identities
            for (id in ids) {
                val prev = firstByIdentity[id]
                if (prev == null) {
                    firstByIdentity[id] = i
                } else {
                    union(prev, i)
                }
            }
        }
        return entries.indices.map { find(it) }.distinct().size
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

    private fun <T> sortGroupEntries(entries: List<Entry<T>>): List<Entry<T>> {
        val minNumbered =
            entries
                .map { it to seriesOrdinal(it.displayTitle) }
                .filter { (_, ord) -> ord != Int.MAX_VALUE }
                .minByOrNull { (_, ord) -> ord }
        val minNumberedDate =
            if (minNumbered != null && minNumbered.second >= 2) {
                minNumbered.first.jpReleaseDate.takeIf { it.isNotBlank() }
            } else {
                null
            }
        return entries.sortedWith(
            compareBy<Entry<T>> { entry ->
                    val rawOrd = seriesOrdinal(entry.displayTitle)
                    val effectiveOrd =
                        if (
                            rawOrd == Int.MAX_VALUE &&
                                minNumberedDate != null &&
                                entry.jpReleaseDate.isNotBlank() &&
                                entry.jpReleaseDate < minNumberedDate
                        ) {
                            1
                        } else {
                            rawOrd
                        }
                    SeriesOrder(
                        seriesPart(entry.displayTitle),
                        effectiveOrd,
                        entry.jpReleaseDate.ifBlank { "9999" },
                    )
                }
                .thenBy { it.jpReleaseDate.ifBlank { "9999" } }
                .thenBy { it.meta.productId }
        )
    }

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
        while (true) {
            val next = EDITION_SUFFIX.replaceFirst(current, "").trim()
            if (next == current) break
            current = next
        }
        return current.ifBlank { title.trim() }
    }

    private val EDITION_PREFIX =
        Regex(
            "^[\\s]*[【\\[（(][^】\\]）)]{0,24}?(?:简体中文|簡体中文|繁體中文|繁体中文|中文|中国語|中國語|繁中|简中|簡中|官中|日本語|日文|韓国語|韩国语|英語版?|英語|英语|英文|立体声|立體聲|身歷聲|身历声|Simplified Chinese|Traditional Chinese|English|Korean)[^】\\]）)]{0,12}[】\\]）)]",
            RegexOption.IGNORE_CASE,
        )
    private val EDITION_SUFFIX =
        Regex(
            "[\\s]*[【\\[（(](?:大家一起来翻译|大家一起來翻譯|みんなで翻訳|简体中文版?|簡体中文版?|繁體中文版?|繁体中文版?|中文版?|官中)[】\\]）)][\\s]*$",
            RegexOption.IGNORE_CASE,
        )
    private val FOREIGN_EDITION_MARKER =
        Regex(
            "(?:[【\\[（(][^】\\]）)]{0,24}?(?:简体|簡体|繁体|繁體|繁中|简中|簡中|中文|中国語|中國語|华语|華語|官中|漢化|汉化|英語|英语|英文|韓国語|韩国语|韩文|韓文|韓語|西班牙語|スペイン語|English|Chinese|Korean|Spanish|Taiwanese|Simplified|Traditional)[^】\\]）)]{0,12}[】\\]）)]|\\[(?:ENG|CHI|KOR|TC|SC)\\])",
            RegexOption.IGNORE_CASE,
        )
    private val CENSOR_MARKS = Regex("[○〇◯●×*＊]")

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
                "|(?:第\\s*([0-9０-９一二三四五六七八九十]+)\\s*[話话回作部章弾弹巻卷篇集])" +
                "|(?:その\\s*([0-9０-９一二三四五六七八九十]+))"
        )
    private val PART_WORD_ORDINAL =
        Regex("(前[編篇]|上[巻卷]|[(（\\[]上[)）\\]])|(中[編篇]|中[巻卷]|[(（\\[]中[)）\\]])|(後[編篇]|后[编篇]|下[巻卷]|[(（\\[]下[)）\\]])")
    private val HASH_OR_BRACKET_ORDINAL =
        Regex("(?:#|＃)\\s*([0-9０-９]{1,2})(?![0-9０-９])|[〜~]\\s*([0-9０-９]{1,2})\\s*[〜~]|[(（]\\s*([0-9０-９]{1,2})\\s*[)）](?=\\s*(?:$|【|\\[|\\(|（))")
    private val TRAILING_ORDINAL =
        Regex("(?:[\\s　・：:_-]+([0-9０-９]{1,2})|(?<![0-9０-９a-zA-Z])([2-9２-９]))(?=\\s*(?:$|〜|~|～|【|\\[|（|\\())")
    private const val ROMAN_PARTS = "ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅰⅱⅲⅳⅴⅵⅶⅷⅸⅹ"
    private const val PART_STRIDE = 10
}
