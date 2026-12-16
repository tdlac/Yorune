/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumWorkRelations.kt is part of Auxio.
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

import java.text.Normalizer
import org.oxycblt.auxio.webdav.doujin.CV_NAME_SPLIT
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.DoujinSection
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.foldCjkVariants

internal val DoujinMeta.albumCharacterNames: List<String>
    get() {
        // 模型介绍和 PC 人物表是两次提取：介绍常只覆盖主角，人物表更全，并起来按同一把钥匙去重。
        val supplied =
            (characters.map { it.name } + castNames)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { relationKey(it) }
        if (supplied.isNotEmpty()) return supplied
        val profiles = characterProfiles().filterNot(DoujinSection::isWorkAdvertisement)
        val unmarked =
            sections.filter {
                (it.kind == DoujinSectionKind.STORY || it.kind == DoujinSectionKind.OTHER) &&
                    !it.isWorkAdvertisement() &&
                    profiles.none { profile ->
                        profile.text == it.text || it.text.contains(profile.text)
                    }
            }
        // A crawler can file a sheet under tracks; an explicit 名前 field is evidence in any block.
        val mislabeled =
            sections.filter {
                (it.kind == DoujinSectionKind.TRACKS || it.kind == DoujinSectionKind.NOTICE) &&
                    !it.isWorkAdvertisement() &&
                    it.text.lineSequence().any { line ->
                        NAME_FIELD.matchEntire(line.trim()) != null
                    }
            }
        return (profiles.flatMap { characterNames(it.text, sheetOnly = false) } +
                (unmarked + mislabeled).flatMap {
                    characterNames(it.text, sheetOnly = !it.isFieldList())
                } +
                sheetHeaderNames())
            // 蒼井 誠也 and 蒼井誠也 are the same person twice, and the row would show both.
            .distinctBy { relationKey(it) }
    }

internal val DoujinMeta.albumIntroduction: DoujinSection?
    get() = characterProfiles().firstOrNull() ?: preview

/**
 * The circle's own advertisement: a block that sells another work. Its entries look exactly like a
 * cast sheet — 「【規格外♂】…」 followed by 「(cv.深川緑)」 — but they name other works and their actors, so
 * mining them puts a work title on the 人物 row and links unrelated albums. One link is not enough: a
 * credit block often points at the original manga an ASMR adapts while listing this work's own
 * cast.
 */
private fun DoujinSection.isWorkAdvertisement(): Boolean =
    WORK_AD_HEADING.containsMatchIn(heading) || WORK_LINK.findAll(text).count() >= 2

private fun DoujinMeta.characterProfiles(): List<DoujinSection> =
    sections.mapNotNull { section ->
        if (section.kind == DoujinSectionKind.CAST && section.text.isNotBlank())
            return@mapNotNull section
        if (section.kind != DoujinSectionKind.STORY && section.kind != DoujinSectionKind.OTHER) {
            return@mapNotNull null
        }
        val lines = section.text.lines()
        val start = lines.indexOfFirst { PROFILE_HEADING.matches(it.trim()) }
        if (start == -1) return@mapNotNull null
        val text =
            lines
                .drop(start + 1)
                .takeWhile { !PROFILE_END.matches(it.trim()) }
                .joinToString("\n")
                .trim()
        if (text.isBlank()) null else DoujinSection(DoujinSectionKind.CAST, lines[start], text)
    }

/**
 * The names in the 名前 fields of [text]. An unmarked block counts only when the field sits beside
 * another profile field, so a stray 名前 in prose or a staff credit still yields nothing.
 */
private fun characterNames(text: String, sheetOnly: Boolean): List<String> {
    val lines = text.lines()
    return lines.indices.mapNotNull { index ->
        val value =
            NAME_FIELD.matchEntire(lines[index].trim())?.groupValues?.get(1)
                ?: return@mapNotNull null
        if (
            sheetOnly &&
                listOf(index - 1, index + 1)
                    .mapNotNull { lines.getOrNull(it) }
                    .none { PROFILE_FIELD.containsMatchIn(it.trim()) }
        ) {
            return@mapNotNull null
        }
        val field = FIELD_ANYWHERE.find(value)?.range?.first ?: value.length
        val name =
            dropReading(
                value
                    .take(field)
                    .substringBefore('(')
                    .substringBefore('（')
                    .substringBefore('<')
                    .substringBefore('＜')
                    .replace('\u3000', ' ')
                    .trim()
            )
        name.takeIf { it.length in 1..40 && NAME_VALUE.matches(it) }
    }
}

/** Several profile fields in one block make it a sheet even without a heading to say so. */
private fun DoujinSection.isFieldList(): Boolean =
    text.lineSequence().count { PROFILE_FIELD.containsMatchIn(it.trim()) } >= 2

/**
 * Pages often write the reading beside the name without brackets, 「平賀椿季　ひらがつばき」, which would
 * otherwise become part of the name. Only a head that already carries three letters is long enough
 * to be a full name, so 「犬谷 るう」 keeps its hiragana given name and 「みやた」 keeps its whole one.
 */
private fun dropReading(value: String): String {
    val head = FURIGANA_TAIL.replace(value, "").replace(FURIGANA_RULED, "").trim()
    return if (head != value && head.count { it.isLetter() } >= 3) head else value
}

/**
 * The names opening the entries of a character sheet, which is how most pages write their cast: an
 * entry opens with 「犬谷るう (CV: 陸 智希)」 instead of a 名前 field. Inside a sheet every paragraph opener
 * is a candidate, and a profile field or actor on the next line rescues the entries that the page
 * did not separate with a blank line. Outside a sheet only a line with an actor beside or below it
 * counts, since a bonus or staff list otherwise reads its own item titles as names; track lists and
 * notices are skipped entirely. A sheet that does carry 名前 fields is left to [characterNames].
 *
 * The line under a cast heading is an opener even in a page that never breaks a paragraph, because
 * DLsite bodies are frequently one continuous block: 「◇人物紹介」 followed by 「河嶋 隆則（…）」.
 */
private fun DoujinMeta.sheetHeaderNames(): List<String> =
    sections.flatMap { section ->
        if (section.text.lineSequence().any { NAME_FIELD.matchEntire(it.trim()) != null }) {
            return@flatMap emptyList()
        }
        if (section.kind == DoujinSectionKind.TRACKS || section.kind == DoujinSectionKind.NOTICE) {
            return@flatMap emptyList()
        }
        if (section.isWorkAdvertisement()) {
            return@flatMap emptyList()
        }
        val lines = section.text.lines()
        val marked = isSheet(section)
        lines.mapIndexedNotNull { index, line ->
            val value = line.trim()
            if (value.isEmpty()) return@mapIndexedNotNull null
            val opener =
                (marked && (index == 0 || lines[index - 1].isBlank())) ||
                    (index > 0 && isCastHeadingLine(lines[index - 1].trim()))
            val actor = hasVoiceCredit(value)
            val below =
                if (marked) profileOnNextLine(lines, index) else actorOnNextLine(lines, index)
            if (opener || actor || below) {
                sheetEntryName(value)
            } else {
                null
            }
        }
    }

/**
 * A cast heading sitting in the body text rather than in the section title. Kept apart from
 * [PROFILE_HEADING] on purpose: widening that one would move the 简介 card onto the sheet.
 */
private fun isCastHeadingLine(value: String): Boolean =
    PROFILE_HEADING.matches(value) || CAST_HEADING_LINE.matches(value)

private fun isSheet(section: DoujinSection): Boolean =
    section.kind == DoujinSectionKind.CAST ||
        isCastHeading(section.heading) ||
        ((section.kind == DoujinSectionKind.STORY || section.kind == DoujinSectionKind.OTHER) &&
            section.text.lineSequence().any { PROFILE_HEADING.matches(it.trim()) })

private fun isCastHeading(heading: String): Boolean {
    val key = relationKey(heading)
    return key.length in 2..14 && CAST_HEADING_WORDS.any { key.contains(it) }
}

private fun hasVoiceCredit(line: String): Boolean = VOICE_CREDIT.containsMatchIn(line)

/** The 名前-less entry that puts its actor on the line below, which even a staff list can prove. */
private fun actorOnNextLine(lines: List<String>, index: Int): Boolean {
    var next = index + 1
    while (next < lines.size) {
        val value = lines[next].trim()
        if (value.isNotEmpty()) return ACTOR_LINE.containsMatchIn(value)
        next++
    }
    return false
}

private fun profileOnNextLine(lines: List<String>, index: Int): Boolean {
    var next = index + 1
    while (next < lines.size) {
        val value = lines[next].trim()
        if (value.isNotEmpty()) {
            return PROFILE_FIELD.containsMatchIn(value) || VOICE_CREDIT.containsMatchIn(value)
        }
        next++
    }
    return false
}

private fun sheetEntryName(line: String): String? {
    // 「【藤堂蓮(とうどうれん)】日本东北地区的…」: the name sits in a head bracket and the prose is glued
    // on the same line, so the prose check below would throw the whole entry away. A bracket that
    // closes
    // the line is a title or a notice instead, and stays out.
    val bracket = BRACKET_HEAD.find(line)
    if (bracket != null) {
        if (line.substring(bracket.range.last + 1).isBlank()) return null
        val content = bracket.groupValues[1].substringAfterLast(':').substringAfterLast('：')
        cleanSheetName(content)?.let {
            return it
        }
    }
    val head = SHEET_LEAD.replace(line, "").replace(SHEET_ROLE, "")
    if (SHEET_PROSE.containsMatchIn(head)) {
        return null
    }
    // 「現年齢CV:三橋渡」 is a field whose head would otherwise read as the one character 現.
    if (FIELD_ANYWHERE.containsMatchIn(head)) {
        return null
    }
    // 「三橋渡様 [部下役 : 三輪]」 stays out on purpose: a credit block names actors, not characters,
    // and AlbumWorkRelationsTest pins that.
    return cleanSheetName(head)
}

/** The name an entry head carries, once its reading, fields and decorations are off. */
private fun cleanSheetName(head: String): String? {
    val name =
        dropReading(
            head
                .stripOrnaments()
                .split(SHEET_FIELD)
                .first()
                .replace('\u3000', ' ')
                .replace(SHEET_SPACES, " ")
                .trim('.', '・', ' ', '-', '―', '~', '～', '*', '☆', '♥')
                .replace(SHEET_NAME_LABEL, "")
                .removeSuffix("役")
        )
    if (
        SHEET_NOT_A_NAME.containsMatchIn(name) ||
            SHEET_CREDIT.containsMatchIn(name) ||
            SHEET_PLACEHOLDER.containsMatchIn(name) ||
            PROFILE_LABELS.split('|').any { name.contains(it) } ||
            name.contains("様") ||
            name.contains("さん") ||
            name.length !in 1..12 ||
            !NAME_VALUE.matches(name) ||
            name.first().isDigit() ||
            name.first() == '_' ||
            relationKey(name) in SHEET_LABELS
    ) {
        return null
    }
    return name
}

/**
 * Authors open an entry with whatever decoration they have: ⭐︎ 陰科 玖生 ⭐︎, ◎六(ロク). Brackets and
 * quotes stay — they are what [BRACKET_HEAD] reads, and a quoted phrase is a catchphrase, not a
 * name.
 */
private fun String.stripOrnaments(): String =
    dropWhile { !it.isLetterOrDigit() && it !in BRACKET_OPENERS && it !in QUOTES }
        .trimEnd { !it.isLetterOrDigit() && it !in BRACKET_CLOSERS && it !in QUOTES }

internal data class AlbumWorkRelations(
    val seriesIds: Set<String>,
    val otherCharacterIds: Set<String>,
)

internal fun albumWorkRelations(
    current: DoujinMeta,
    library: Collection<DoujinMeta>,
): AlbumWorkRelations {
    val currentGroupKey = current.relationGroupKey
    val currentOfficialId = current.seriesId.trim().uppercase()
    if (currentGroupKey.isBlank() && currentOfficialId.isBlank() && current.seriesOverride.isBlank()) {
        return AlbumWorkRelations(emptySet(), emptySet())
    }
    val works =
        (listOf(current) +
                library.filter { cand ->
                    (currentGroupKey.isNotEmpty() && cand.relationGroupKey == currentGroupKey) ||
                        (currentOfficialId.isNotEmpty() &&
                            cand.seriesId.trim().uppercase() == currentOfficialId)
                })
            .distinctBy { it.productId }

    val evidence =
        works.associate { it.productId to SeriesResolver.extractSeriesEvidence(it) }
    val currentEvidence = evidence.getValue(current.productId)

    fun isSameWork(a: DoujinMeta, b: DoujinMeta): Boolean {
        if (a.productId == b.productId) return true
        val evA = evidence[a.productId] ?: return false
        val evB = evidence[b.productId] ?: return false
        if (evA.identities.any { it in evB.identities }) return true
        // 同社团且去掉语言前缀后标题完全一致，视为同一部作品的不同语言版本
        if (
            a.relationGroupKey.isNotEmpty() &&
                a.relationGroupKey == b.relationGroupKey &&
                a.title.isNotBlank() &&
                b.title.isNotBlank()
        ) {
            val ta = SeriesResolver.canonicalTitleKey(a.title)
            val tb = SeriesResolver.canonicalTitleKey(b.title)
            if (ta.length >= 4 && ta == tb) return true
        }
        return false
    }

    val sameWorkIds =
        works
            .filter { it.productId != current.productId && isSameWork(current, it) }
            .map { it.productId }
            .toSet()

    val connected = mutableSetOf(current.productId)
    var hasSeriesOrSequelEdge = false
    val currentOverride = current.seriesOverride.trim()
    if (currentOverride.isNotEmpty()) {
        val overrideKey = SeriesResolver.seriesKey(currentOverride)
        for (work in works) {
            val wOverride = work.seriesOverride.trim()
            if (
                wOverride.isNotEmpty() &&
                    SeriesResolver.seriesKey(wOverride) == overrideKey &&
                    work.relationGroupKey == currentGroupKey
            ) {
                if (work.productId != current.productId && work.productId !in sameWorkIds) {
                    hasSeriesOrSequelEdge = true
                }
                connected.add(work.productId)
            }
        }
    } else {
        val autoWorks = works.filter { it.seriesOverride.isBlank() }
        val knownIds = currentEvidence.identities.toMutableSet()
        val knownSeries = currentEvidence.allSeriesKeys.toMutableSet()
        val knownOfficialIds =
            mutableSetOf<String>().apply {
                if (currentEvidence.officialSeriesId.isNotEmpty()) {
                    add(currentEvidence.officialSeriesId)
                }
            }
        var changed: Boolean
        do {
            changed = false
            for (work in autoWorks) {
                val candidate = evidence.getValue(work.productId)
                // 明确携带不同官方 series_id 的作品禁止连边
                if (
                    candidate.officialSeriesId.isNotEmpty() &&
                        knownOfficialIds.isNotEmpty() &&
                        candidate.officialSeriesId !in knownOfficialIds
                ) {
                    continue
                }
                val sameOfficialId =
                    candidate.officialSeriesId.isNotEmpty() &&
                        candidate.officialSeriesId in knownOfficialIds
                val sameGroup =
                    currentGroupKey.isNotEmpty() && work.relationGroupKey == currentGroupKey
                val seriesEdge =
                    sameOfficialId ||
                        (sameGroup &&
                            (candidate.references.any { it in knownIds } ||
                                candidate.rosterIds.any { it in knownIds } ||
                                candidate.allSeriesKeys.any { it in knownSeries } ||
                                connected.any { id ->
                                    val conn = evidence.getValue(id)
                                    val connMeta = works.firstOrNull { it.productId == id }
                                    conn.references.any { it in candidate.identities } ||
                                        conn.rosterIds.any { it in candidate.identities } ||
                                        (connMeta != null &&
                                            work.title.isNotBlank() &&
                                            connMeta.seriesWorks.any { rw ->
                                                rw.title.isNotBlank() &&
                                                    SeriesResolver.titlesRepresentSameWork(
                                                        work.title,
                                                        rw.title,
                                                    )
                                            })
                                }))
                val editionEdge =
                    sameGroup && candidate.identities.any { it in knownIds }
                if ((seriesEdge || editionEdge) && connected.add(work.productId)) {
                    if (seriesEdge && work.productId !in sameWorkIds) {
                        hasSeriesOrSequelEdge = true
                    }
                    knownIds.addAll(candidate.identities)
                    knownSeries.addAll(candidate.allSeriesKeys)
                    if (candidate.officialSeriesId.isNotEmpty()) {
                        knownOfficialIds.add(candidate.officialSeriesId)
                    }
                    changed = true
                }
            }
        } while (changed)
    }

    // 排除同作品的其他语言版本，并对系列内其他作品按规范作品去重，避免同一部作品以多语言形式重复出现
    val distinctSeriesIds = linkedSetOf<String>()
    if (hasSeriesOrSequelEdge) {
        val keptWorks = mutableListOf(current)
        distinctSeriesIds.add(current.productId)
        for (work in works) {
            if (work.productId == current.productId) continue
            if (work.productId !in connected || work.productId in sameWorkIds) continue
            if (keptWorks.any { isSameWork(it, work) }) continue
            keptWorks.add(work)
            distinctSeriesIds.add(work.productId)
        }
    }

    val others =
        if (currentGroupKey.isBlank()) {
            emptySet()
        } else {
            // 聚合当前作品及同系列已入库作品的角色，使番外篇（如主角换人但同属该系列）也能顺藤摸瓜找到本篇早期同人物作品
            val seriesMetas = works.filter { it.productId in connected }
            val identities =
                (current.characterIdentities() + seriesMetas.flatMap { it.characterIdentities() })
                    .distinct()
            works
                .filter { work ->
                    work.productId !in connected &&
                        work.productId !in sameWorkIds &&
                        work.relationGroupKey == currentGroupKey &&
                        work.characterIdentities().any { other ->
                            identities.any { sameCharacter(it, other) }
                        }
                }
                .map { it.productId }
                .toSet()
        }
    return AlbumWorkRelations(
        distinctSeriesIds.takeIf { it.size > 1 }.orEmpty(),
        others,
    )
}

/**
 * One character as [albumWorkRelations] can compare her: her name, the actor the page credits under
 * her and the series the album declares. The three fields are album-level on purpose -- [cvKey] is
 * read off the same block the name was, so a page that stops crediting mid-sheet leaves her
 * unmatched rather than matched to the wrong actor.
 */
private data class CharacterIdentity(
    val nameKey: String,
    val cvKey: String?,
    val seriesKey: String?,
)

/**
 * A translated edition renames its characters with variant glyphs instead of copying them: 小宫 郁
 * comes back as 小宮 郁, 瀬戸内 as 濑户内 凛太郎. NFKC leaves CJK ideograph variants (宮/宫, 瀬/濑)
 * alone, so [foldCjkVariants] maps common person-name variants to Simplified Chinese before
 * comparing.
 *
 * A shared single kanji (e.g. 「观月 阳」 vs 「籠守 葉月」 sharing 「月」, or same-surname characters
 * 「藤村瑠衣」 vs 「藤村彩人」) must NEVER link two characters even under the same circle and CV:
 * after CJK variant folding, either the full name matches or one is a ≥2-char prefix/suffix
 * abbreviation of the other (such as 「瀬戸内」 vs 「濑户内凛太郎」).
 */
private fun sameCharacter(a: CharacterIdentity, b: CharacterIdentity): Boolean {
    // 明确属于不同 CV 或不同官方系列的角色绝不判为同人
    if (a.cvKey != null && b.cvKey != null && a.cvKey != b.cvKey) return false
    if (a.seriesKey != null && b.seriesKey != null && a.seriesKey != b.seriesKey) return false
    if (a.nameKey == b.nameKey) {
        // 单字名必须有同 CV 佐证，防止高产社团单字角色撞名
        return a.nameKey.length >= 2 || (a.cvKey != null && a.cvKey == b.cvKey)
    }
    val cv = a.cvKey ?: return false
    if (cv != b.cvKey) return false
    val fa = foldCjkVariants(a.nameKey)
    val fb = foldCjkVariants(b.nameKey)
    if (fa == fb) return true
    val shorter = if (fa.length <= fb.length) fa else fb
    val longer = if (fa.length <= fb.length) fb else fa
    // 同社团 + 同 CV：允许 2 字名后缀匹配（如「彩人」↔「藤村彩人」）或 ≥3 字前缀匹配（如「瀬戸内」↔「濑户内凛太郎」），
    // 避免 2 字姓氏前缀导致同姓不同名角色（如「藤村瑠衣」vs「藤村彩人」）误连。
    return (shorter.length >= 2 && longer.endsWith(shorter)) ||
        (shorter.length >= 3 && longer.startsWith(shorter))
}

/**
 * This album's characters, each with the actor the page credits under her and its declared series.
 */
private fun DoujinMeta.characterIdentities(): List<CharacterIdentity> {
    val names =
        albumCharacterNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .mapNotNull { name ->
                characterKey(name).takeIf { it.isNotEmpty() }?.let { name to it }
            }
    if (names.isEmpty()) return emptyList()
    val seriesKey =
        seriesId
            .trim()
            .uppercase()
            .ifEmpty { relationKey(effectiveSeriesName) }
            .takeIf { it.isNotEmpty() }
    val credits =
        sections
            .filter { it.kind == DoujinSectionKind.CAST || it.kind == DoujinSectionKind.CREDIT }
            .flatMap { it.text.lines() }
            .filter { it.isNotBlank() }
    val soloActor = if (names.size == 1) soloCreditActor() else null
    return names.map { (name, key) ->
        CharacterIdentity(key, credits.creditedActor(name) ?: soloActor, seriesKey)
    }
}

/** A single character and a single credited actor can only be each other's. */
private fun DoujinMeta.soloCreditActor(): String? {
    val actors =
        cv.flatMap { CV_NAME_SPLIT.split(it) }
            .map { cleanVoiceActor(it.trim()) }
            .filter { it.isNotEmpty() }
    return actors.singleOrNull()
}

/**
 * The first credit line that names [name] and carries an actor after it. The name is matched with
 * whitespace allowed between its characters because the pages sign 「小宮 郁」 in one line and 「小宮郁」 in
 * the next entry. 「CV: 六条銀 さま」 and the bare 「…初時チェリー」 of a credit block are the two shapes the
 * material library uses; nothing else is read, since a name that appears in prose would otherwise
 * borrow whichever actor the sentence happens to mention.
 */
private fun List<String>.creditedActor(name: String): String? {
    val chars = name.filterNot { it.isWhitespace() }
    if (chars.isEmpty()) return null
    val pattern = Regex(chars.map { Regex.escape(it.toString()) }.joinToString(SPACES))
    for (line in this) {
        val match = pattern.find(line) ?: continue
        val tail = line.substring(match.range.last + 1).take(36)
        val after = CV_AFTER.find(tail)
        if (after != null) {
            val actor = cleanVoiceActor(after.groupValues[1])
            if (actor.isNotEmpty()) return actor
            continue
        }
        val credited =
            CREDIT_TAIL.matchEntire(cleanVoiceActor(tail))
                ?.groupValues
                ?.get(1)
                ?.let(::cleanVoiceActor)
        if (credited != null && credited.isNotEmpty() && credited.length <= 8) return credited
    }
    return null
}

private const val SPACES = "[\\s\\u3000]*"

/**
 * The actor a credit line names, with its honorific and its second entry off; empty is not an
 * actor.
 */
private fun cleanVoiceActor(value: String): String {
    val first =
        ACTOR_CUT.split(value.trim()).firstOrNull().orEmpty().replace(ACTOR_HONORIFIC, "").trim()
    val folded = foldCjkVariants(first).lowercase()
    return if (folded in ACTOR_STOP) "" else folded
}

private val ACTOR_CUT = Regex("[、,，。/／(（)）\\[\\s\\u3000]")
private val ACTOR_HONORIFIC = Regex("さま|様|さん|老师|老師|先生")
private val ACTOR_STOP = setOf("なし", "无", "無し", "未定", "none")
private val CV_AFTER = Regex("(?i)CV$SPACES[:：]?$SPACES(.{1,12})${'$'}")
private val CREDIT_TAIL = Regex("^[…]{1,3}$SPACES(.{2,12})${'$'}")

private fun relationKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).filter { it.isLetterOrDigit() }.lowercase()

private fun characterKey(value: String): String =
    relationKey(value).takeUnless { foldCjkVariants(it) in GENERIC_ROLE_KEYS }.orEmpty()

private val GENERIC_ROLE_KEYS =
    setOf(
        "あなた",
        "アナタ",
        "貴女",
        "貴方",
        "你",
        "ヒロイン",
        "主人公",
        "主人公のあなた",
        "女主角",
        "男主角",
        "女主人公",
        "男主人公",
        "彼氏",
        "彼女",
        "男友",
        "女友",
        "恋人",
        "先辈",
        "前辈",
        "后辈",
        "先生",
        "老师",
        "兄",
        "お兄ちゃん",
        "お兄さん",
        "哥哥",
        "弟",
        "弟弟",
        "姉",
        "姐",
        "妹",
        "幼驯染",
        "青梅竹马",
        "同级生",
        "同学",
        "上司",
        "部下",
        "社长",
        "店长",
        "会长",
        "总裁",
        "经理",
        "秘书",
        "老板",
        "マスター",
        "バーテンダー",
        "バトラー",
        "执事",
        "案内人",
        "语り部",
        "车掌",
        "依赖人",
        "司机",
        "男の子",
        "女の子",
    )

private val NAME_FIELD = Regex("^[・●○◆◇■□\\-\\s]*(?:名字|姓名|名前|氏名)\\s*[:：/／]\\s*(.+)$")
private val NAME_VALUE = Regex("[\\p{L}\\p{M} ・·'’\\-]+")
private const val PROFILE_LABELS =
    "名前|名字|姓名|氏名|年齢|年龄|誕生日|生日|生年月日|身長|体重|血液型|血型|趣味|特技|苦手|好き|嫌い|性格|職業|仕事|" +
        "所属|学部|学科|学年|ハンドルネーム|源氏名|あだ名|ニックネーム|キャラソン|台詞|セリフ|プロフィール|立場|関係|備考"
// 声優/CV is deliberately absent: a name with only a voice actor under it is a credit, not a sheet.
private val PROFILE_FIELD = Regex("^[・●○◆◇■□\\-\\s]*(?:$PROFILE_LABELS)[^\\n:：]{0,6}[:：]")
/** The same label away from the start of a line, used to cut the next field out of a 名前 value. */
private val FIELD_ANYWHERE = Regex("(?:$PROFILE_LABELS)[^\\n:：]{0,6}[:：]")
private val PROFILE_HEADING =
    Regex(
        "^[\\s\\-―─━=＝◆◇■□【】]*(?:人物简介|人物簡介|人物介绍|人物紹介|角色介绍|角色介紹|角色简介|角色簡介|キャラクター紹介|キャラクタープロフィール)[\\s\\-―─━=＝◆◇■□【】]*$"
    )
private val PROFILE_END = Regex("^(?:[\\-―─━=＝]{3,}|.*(?:トラックリスト|曲目列表|菜单|選單|メニュー).*)$")
/** Headings that announce the block as a list of the circle's other works. */
private val WORK_AD_HEADING = Regex("おすすめ|おススメ|オススメ|推荐|推薦|他の作品|其他作品|他作品|次回作|シリーズ情報|シリーズ作品|系列作品")
private val WORK_LINK =
    Regex(
        "https://www\\.dlsite\\.com/[a-z-]+/work/=/product_id/(?:RJ|BJ)[0-9]{6,}\\.html(?:[?#].*)?",
        RegexOption.IGNORE_CASE,
    )

private val CAST_HEADING_WORDS =
    listOf(
        "キャラクター",
        "キャラ",
        "キャスト",
        "登場人物",
        "人物",
        "角色",
        "character",
        "cast",
        "profile",
        "プロフィール",
        "自己紹介",
        "出演",
    )
private val ACTOR_LINE = Regex("[・●○◆◇■□＊\\-\\s]*[Cc][Vv][.．:：]")
private val CAST_HEADING_LINE =
    Regex(
        "^[\\s\\-―─━=＝◆◇■□▲▼△▽【】〔〕<>《》「」『』◤◢★☆*＊#+・.、0-9]*" +
            "(?:登场人物|登場人物|出场角色|出場角色|登场角色|登場角色|角色设定|角色設定|人物设定|人物設定" +
            "|角色|人物|登场|登場|出演者|cast|character|profile|characters|キャラ|キャラクター|キャスト)" +
            "[\\s\\-―─━=＝◆◇■□▲▼△▽【】〔〕<>《》「」『』◤◢★☆*＊#+・.、0-9]*$",
        RegexOption.IGNORE_CASE,
    )
private val VOICE_CREDIT = Regex("[Cc][Vv]|ＣＶ|声優|声优|配音|饰演|役[:：]")
private val SHEET_LEAD = Regex("^[・●○◆◇■□▲▼★☆✦✧♡♥♂♀◯〇♪＊*·\\-―~～'\"()（）\\[\\]【】〔〕/|＼:：;；,，.\\s]+")
private val SHEET_ROLE = Regex("^(?:主人公|女主角|男主角|ヒロイン|あなた)(?:…+|\\.{2,}|[:：,，、]|\\s)")
private val SHEET_FIELD =
    Regex(
        "[(（<【\\[{「『≪《\\[/／|｜…]|[Cc][Vv]|ＣＶ|声優|声优|配音|饰演|役[:：]|担当|年齢|年龄|身長|体重|血液型|血型|[0-9０-９]+\\s*(?:歳|岁|才)"
    )
private val SHEET_PROSE = Regex("[。！？!?]")
private val SHEET_CREDIT = Regex("キャスト|ＣＶ|CV|cv|声優|声优|出演")
private val SHEET_SPACES = Regex(" {2,}")
private val FURIGANA_TAIL = Regex("(?: [\\u3040-\\u309F]+)+$")
/** A reading ruled off from the name instead of spaced: 朝倉　燈　―あさくら　ともる―. */
private val FURIGANA_RULED =
    Regex("\\s*[―—–\\-「『〈《\\[(（][\\u3040-\\u309F\\s]+[―—–\\-」』〉》\\])）]?\\s*$")
private val BRACKET_HEAD = Regex("^[\\s・]*[【\\[(（「『]([^】\\])）」『』]{1,40})[】\\])）」』]")
private const val BRACKET_OPENERS = "([【「『〔〈《≪{"
private const val BRACKET_CLOSERS = ")]】」』〕〉》≫}"
private const val QUOTES = "'\"“”‘’＂＇`"
private val SHEET_NAME_LABEL = Regex("^(?:名前|氏名|姓名|名字) ")
private val SHEET_PLACEHOLDER =
    Regex(
        "^(?:あなた|貴女|ヒロイン|主人公|マスター|彼氏|彼女|男の子|女の子|女主角|男主角|貴方|兄|姐|哥|弟|妹|依頼人|車掌|バーテンダー|バトラー|執事|案内人|語り部" +
            "|老板|社長|社长|店長|店长|會長|会长|總裁|总裁|經理|经理|秘書|秘书|司機|司机|你)"
    )
private val SHEET_NOT_A_NAME =
    Regex(
        "ボイス|ボーカル|ドラマ|CD|SE録り|録り|収録|特典|オマケ|トラック|台本|サンプル|デモ|ポイント|タイトル|表紙|背表紙|" +
            "ジャケット|イラスト|デザイン|插画|插图|封面|音声|音响|効果音|制作|企画|脚本|剧本|演出|編集|编辑|声優|声优|ナレーション|クレジット|" +
            "スタッフ|STAFF|CAST|キャスト|登场|登場|人物|角色|キャラ|紹介|介绍|説明|简介|簡介|注意|価格|价格|仕様|内容|" +
            "応募|資格|资格|敬称|弾|追加|附带|下载|観賞|欣赏|寝息|膝枕|二人|男性|女性|少年|青年|上司|部下|先生|幼馴染|同級生|シリーズ|" +
            "使い方|時間|所属|的|地"
    )
private val SHEET_LABELS =
    setOf(
        "名前",
        "氏名",
        "姓名",
        "名字",
        "出演",
        "収録",
        "収録時間",
        "総収録時間",
        "総再生時間",
        "トラック",
        "トラックリスト",
        "曲目",
        "曲目列表",
        "特典",
        "オマケ",
        "備考",
        "备注",
        "性格",
        "年齢",
        "年龄",
        "性別",
        "性别",
        "男性",
        "女性",
        "身長",
        "体重",
        "趣味",
        "職業",
        "其他",
        "其它",
        "登场人物",
        "登場人物",
        "角色介绍",
        "角色設定",
        "角色设定",
        "人物介绍",
        "人物紹介",
        "キャラクター",
        "キャラ",
        "キャスト",
        "cast",
        "character",
        "characters",
        "story",
        "ストーリー",
        "シナリオ",
        "profile",
        "プロフィール",
        "tracklist",
        "mp3",
        "wav",
        "se",
        "ボイス",
        "声優",
        "声优",
        "公式",
        "サイト",
        "价格",
        "価格",
        "仕様",
        "内容",
        "注意",
        "ファイル詳細",
        "あらすじ",
        "故事",
        "大纲",
        "概要",
        "介绍",
        "介紹",
        "简介",
        "簡介",
        "出道作",
        "introduction",
        "intro",
        "cv",
        "解说员",
        "解说",
        "旁白",
        "主播",
        "ナレーター",
        "语り",
        "语り手",
        "演出",
        "脚本",
        "剧本",
        "シナリオ",
        "插画",
        "插绘",
        "设计",
        "制作",
        "企画",
        "编辑",
        "効果",
        "音效",
    )
