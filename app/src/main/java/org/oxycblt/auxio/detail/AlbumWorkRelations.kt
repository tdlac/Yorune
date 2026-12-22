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
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.DoujinSection
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.foldCjkVariants

/**
 * 单个角色的规范展示名及其提取出的全部别名（如本名、艺名、通称、括号内真实姓名）。
 *
 * 用于打通艺名与本名（如「KAITO」↔「本郷快斗」）在详情展示、跨作品同人关联、搜索与声优人物统计中的身份归并。
 */
internal data class CharacterProfileNames(
    val primary: String,
    val aliases: List<String> = emptyList(),
) {
    /** 主名与全部别名去重后的集合（保留主名在首位）。 */
    val allNames: List<String>
        get() = (listOf(primary) + aliases).distinctBy { foldedCharacterKey(it).ifEmpty { it } }

    /** 供跨作品人物统计使用的折叠身份键集合（已折叠空白与繁简异体）。 */
    val identityKeys: Set<String>
        get() = allNames.mapNotNull { foldedCharacterKey(it).takeIf { k -> k.isNotEmpty() } }.toSet()

    /** 供同人精确匹配使用的原始规范键集合（仅去空白并 NFKC 小写，保留繁简以兼容既有 CV 校验）。 */
    val rawCharacterKeys: Set<String>
        get() = allNames.mapNotNull { characterKey(it).takeIf { k -> k.isNotEmpty() } }.toSet()

    /** 详情页主标题展示形态：主名未自带括号且存在提取出的本名/艺名时附注首个别名。 */
    val displayName: String
        get() {
            val alias = aliases.firstOrNull() ?: return primary
            if (primary.any { it in HAS_BRACKET_CHARS }) return primary
            return "$primary（$alias）"
        }
}

internal val DoujinMeta.albumCharacterProfiles: List<CharacterProfileNames>
    get() {
        val fromCharacters = mutableListOf<CharacterProfileNames>()
        val charByKey = LinkedHashMap<String, Int>()
        for (ch in characters) {
            val rawName = ch.name.trim()
            if (rawName.isEmpty() || isListenerCharacterEntry(rawName)) continue
            val primary = cleanPrimaryCharacterName(rawName)
            if (primary.isEmpty() || isListenerCharacterEntry(primary)) continue
            val aliases = extractCharacterAliases(ch)
            // 检测同作品内被拆成独立条目的别名（如「えにし」的描述为「时透縁的别名」）
            val aliasOwnerKey = extractAliasTargetOwnerKey(ch.description)
            val ownerIdx =
                if (aliasOwnerKey != null) {
                    charByKey[aliasOwnerKey]
                } else {
                    val candidateKeys =
                        (listOf(primary) + aliases)
                            .map { foldedCharacterKey(it) }
                            .filter { it.length >= 2 }
                    candidateKeys.firstNotNullOfOrNull { charByKey[it] }
                }
            if (ownerIdx != null) {
                val existing = fromCharacters[ownerIdx]
                val mergedAliases =
                    (existing.aliases + listOf(primary) + aliases)
                        .distinctBy { foldedCharacterKey(it).ifEmpty { it } }
                        .filterNot { foldedCharacterKey(it) == foldedCharacterKey(existing.primary) }
                val updated = existing.copy(aliases = mergedAliases)
                fromCharacters[ownerIdx] = updated
                for (k in updated.identityKeys) {
                    if (k.length >= 2) charByKey[k] = ownerIdx
                }
                continue
            }
            val profile = CharacterProfileNames(primary, aliases)
            val idx = fromCharacters.size
            fromCharacters.add(profile)
            for (k in profile.identityKeys) {
                if (k.length >= 2) charByKey[k] = idx
            }
        }
        val knownKeys =
            fromCharacters
                .flatMap { it.identityKeys + setOf(relationKey(it.primary)) }
                .filter { it.isNotEmpty() }
                .toMutableSet()
        val extras = mutableListOf<CharacterProfileNames>()
        val extraCandidates =
            if (fromCharacters.isNotEmpty() || castNames.isNotEmpty()) {
                castNames
            } else {
                fallbackCharacterNames()
            }
        for (raw in extraCandidates) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || isListenerCharacterEntry(trimmed)) continue
            val primary = cleanPrimaryCharacterName(trimmed)
            if (primary.isEmpty() || isListenerCharacterEntry(primary)) continue
            val aliases = extractBracketAliases(trimmed).filterNot {
                foldedCharacterKey(it) == foldedCharacterKey(primary)
            }
            val profile = CharacterProfileNames(primary, aliases)
            val keys = profile.identityKeys + setOf(relationKey(primary))
            if (keys.any { it.isNotEmpty() && it in knownKeys }) continue
            knownKeys.addAll(keys.filter { it.isNotEmpty() })
            extras.add(profile)
        }
        return fromCharacters + extras
    }

internal val DoujinMeta.albumCharacterNames: List<String>
    get() {
        // 模型介绍和 PC 人物表是两次提取：介绍常只覆盖主角，人物表更全，并起来按同一把钥匙去重。
        val supplied =
            (characters.map { it.name } + castNames)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { relationKey(it) }
        if (supplied.isNotEmpty()) return supplied
        return fallbackCharacterNames()
    }

/** 专辑详情页主标题展示用的人物名（主名附注提取出的本名/艺名，如「KAITO（本郷快斗）」）。 */
internal val DoujinMeta.albumCharacterDisplayNames: List<String>
    get() = albumCharacterProfiles.map { it.displayName }

/** 包含全部主名与提取出的本名/艺名/别名的扁平列表（供搜索索引与快速匹配使用）。 */
internal val DoujinMeta.albumCharacterAllNames: List<String>
    get() =
        albumCharacterProfiles
            .flatMap { it.allNames }
            .distinctBy { foldedCharacterKey(it).ifEmpty { it } }

/** 统计跨作品人物列表中的去重人数：共享任意长度 ≥ 2 身份键（主名/本名/艺名）的角色归为同一人。 */
internal fun countDistinctCharacters(profiles: List<CharacterProfileNames>): Int {
    val valid = profiles.filter { it.identityKeys.isNotEmpty() || it.primary.isNotBlank() }
    if (valid.isEmpty()) return 0
    val parent = IntArray(valid.size) { it }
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
    val keyOwner = HashMap<String, Int>()
    for ((idx, profile) in valid.withIndex()) {
        val keys =
            profile.identityKeys.ifEmpty {
                setOf(foldCjkVariants(relationKey(profile.primary))).filter { it.isNotEmpty() }.toSet()
            }
        for (key in keys) {
            if (key.length < 2 && keys.size > 1) continue
            val prev = keyOwner[key]
            if (prev == null) {
                keyOwner[key] = idx
            } else {
                union(prev, idx)
            }
        }
    }
    return valid.indices.map { find(it) }.distinct().size
}

private fun DoujinMeta.fallbackCharacterNames(): List<String> {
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

/** 从角色结构化 aliases、主名括号附注和人物介绍中提取明确的本名/艺名/别名。 */
internal fun extractCharacterAliases(character: DoujinCharacter): List<String> {
    val rawPrimary = character.name.trim()
    val primary = cleanPrimaryCharacterName(rawPrimary)
    val primaryKey = foldedCharacterKey(primary)
    val result = mutableListOf<String>()
    val seen = HashSet<String>().apply { if (primaryKey.isNotEmpty()) add(primaryKey) }

    fun addCandidate(raw: String, allowSingleChar: Boolean = false) {
        val cleaned = cleanExtractedAlias(raw, allowSingleChar = allowSingleChar) ?: return
        val key = foldedCharacterKey(cleaned)
        if ((if (allowSingleChar) key.isEmpty() else key.length < 2) || key in seen) return
        seen.add(key)
        result.add(cleaned)
    }

    // 1. 优先采用 otome 模型产出的结构化 aliases
    for (structured in character.aliases) {
        addCandidate(structured, allowSingleChar = true)
    }

    // 2. 兼容未重跑存量数据：从带括号的主名与介绍中提取本名/艺名/网名/爱称/昵称/通称
    for (alias in extractBracketAliases(rawPrimary)) {
        addCandidate(alias)
    }

    val desc = character.description
    if (desc.isNotBlank()) {
        for (match in ALIAS_DECL_PATTERN.findAll(desc)) {
            val start = match.range.first
            val prefix = desc.substring(maxOf(0, start - 28), start)
            // 跳过紧贴在团体/组合名后的括号通称，如「偶像团体「XMANIACS」（通称：エクマニ）」
            if (
                (prefix.endsWith("(") || prefix.endsWith("（")) &&
                    GROUP_CONTEXT_MARKER.containsMatchIn(prefix)
            ) {
                continue
            }
            addCandidate(match.groupValues[1])
        }
        for (match in GROUP_STAGE_NAME_PATTERN.findAll(desc)) {
            addCandidate(match.groupValues[1])
        }
        for (match in HONORIFIC_NICKNAME_PATTERN.findAll(desc)) {
            addCandidate(match.groupValues[1])
        }
    }
    return result
}

/** 剥离纯假名/罗马音读音括号与（仮）占位后缀，以及把「主名（别名）」规范成干净主名。 */
private fun cleanPrimaryCharacterName(rawName: String): String {
    var s = PLACEHOLDER_SUFFIX_RE.replace(rawName.trim(), "").trim()
    if (s.isEmpty()) return ""
    // 含汉字时先剥离纯假名/罗马音注音括号（如「菅田 隼也人(すがた はやと)」「陛(Kizahashi) 创玖(Kizuku)」）
    if (s.any(::isCjkIdeograph)) {
        val stripped =
            READING_BRACKET_RE.replace(s) { m ->
                val inner = m.groupValues[1].trim()
                if (isPureKana(inner) || isPureLatinReading(inner)) "" else m.value
            }
                .replace(SHEET_SPACES, " ")
                .trim()
        if (stripped.isNotEmpty()) s = stripped
    }
    val bracket = FULL_INLINE_BRACKET_RE.matchEntire(s)
    if (bracket != null) {
        val head = bracket.groupValues[1].trim()
        val inner = bracket.groupValues[2].trim()
        if (head.isNotEmpty() && inner.isNotEmpty()) {
            return head
        }
    }
    return s
}

private fun isListenerCharacterEntry(name: String): Boolean {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return false
    if (LISTENER_ENTRY_MARKER.containsMatchIn(trimmed)) return true
    val folded = foldCjkVariants(relationKey(trimmed))
    return folded in LISTENER_EXACT_KEYS
}

private fun extractAliasTargetOwnerKey(description: String): String? {
    if (description.isBlank()) return null
    val match = ALIAS_OF_OWNER_PATTERN.find(description) ?: return null
    val key = foldedCharacterKey(match.groupValues[1])
    return key.takeIf { it.length >= 2 }
}

private fun isPureLatinReading(text: String): Boolean {
    val s = text.trim()
    if (s.isEmpty() || s.all { !it.isLetter() || it.isUpperCase() }) return false
    return s.all { it.code < 128 && (it.isLetter() || it == ' ' || it == '-' || it == '\'') }
}

/** 从带括号的角色名（如「ユーリ(如月 悠里|きさらぎ ゆうり)」「本郷 快斗[KAITO]」「塞尔凯（正绪）」）拆出真实别名（跳过纯读音）。 */
private fun extractBracketAliases(name: String): List<String> {
    val match = INLINE_BRACKET_PATTERN.find(name) ?: return emptyList()
    val result = mutableListOf<String>()
    val head = name.substring(0, match.range.first).trim()
    val inner = match.groupValues[1].trim()
    if (inner.isEmpty() || VOICE_CREDIT.containsMatchIn(inner)) return result
    if (LISTENER_ENTRY_MARKER.containsMatchIn(inner)) return result
    val parts =
        inner
            .split(Regex("[|｜/／、,，]"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    val hasKanjiOrLatin = parts.any { p -> p.any { isCjkIdeograph(it) || it in 'A'..'Z' || it in 'a'..'z' } }
    val headHasKanji = head.any(::isCjkIdeograph)
    for (part in parts) {
        if (VOICE_CREDIT.containsMatchIn(part)) continue
        // 同括号里已有汉字/拉丁名时，跳过纯假名读音（如「如月 悠里|きさらぎ ゆうり」）
        if (hasKanjiOrLatin && isPureKana(part)) continue
        // 主名含汉字时，括号里的纯假名或非全大写罗马音视为读音注音（如「優那(ゆな)」「陛(Kizahashi)」），不当作别名
        if (headHasKanji && (isPureKana(part) || isPureLatinReading(part))) continue
        result.add(part)
    }
    return result
}

private fun cleanExtractedAlias(raw: String, allowSingleChar: Boolean = false): String? {
    var s =
        raw.trim()
            .trim('「', '」', '『', '』', '【', '】', '"', '\'', '“', '”', '‘', '’', '(', ')', '（', '）')
            .replace('\u3000', ' ')
            .replace(SHEET_SPACES, " ")
            .trim()
    if (s.isEmpty()) return null
    // 截断紧贴在名字后的日语/中文谓词或句尾成分
    s = ALIAS_TAIL_CUT.replace(s, "").trim()
    s = dropReading(s).trim()
    val minLen = if (allowSingleChar) 1 else 2
    if (s.length !in minLen..16) return null
    if (!NAME_VALUE.matches(s)) return null
    if (s.first().isDigit() || s.first() == '_') return null
    val folded = foldCjkVariants(relationKey(s))
    if (folded.length < minLen) return null
    if (folded in ALIAS_STOP_WORDS || ALIAS_STOP_PREFIXES.any { folded.startsWith(it) }) return null
    if (folded in GENERIC_ROLE_KEYS || folded in SHEET_LABELS) return null
    if (SHEET_NOT_A_NAME.containsMatchIn(s) || SHEET_CREDIT.containsMatchIn(s)) return null
    if (ALIAS_PROSE_PARTICLES.containsMatchIn(s)) return null
    return s
}

private fun isCjkIdeograph(c: Char): Boolean = c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF'

private fun isPureKana(value: String): Boolean {
    var hasLetter = false
    for (c in value) {
        if (c.isWhitespace() || c == '・' || c == 'ー') continue
        if (c in '\u3040'..'\u309F' || c in '\u30A0'..'\u30FF') {
            hasLetter = true
        } else {
            return false
        }
    }
    return hasLetter
}

internal fun foldedCharacterKey(value: String): String {
    val key = characterKey(value)
    return if (key.isEmpty()) "" else foldCjkVariants(key)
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

    val worksById = works.associateBy { it.productId }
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
                                    val connMeta = worksById[id]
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
    val nameKeys: Set<String>,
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
 * after CJK variant folding, either a full name/alias matches or one is a ≥2-char suffix / ≥3-char
 * prefix abbreviation of the other (such as 「瀬戸内」 vs 「濑户内凛太郎」).
 */
private fun sameCharacter(a: CharacterIdentity, b: CharacterIdentity): Boolean {
    // 明确属于不同 CV 或不同官方系列的角色绝不判为同人
    if (a.cvKey != null && b.cvKey != null && a.cvKey != b.cvKey) return false
    if (a.seriesKey != null && b.seriesKey != null && a.seriesKey != b.seriesKey) return false
    val keysA = a.nameKeys
    val keysB = b.nameKeys
    for (ka in keysA) {
        if (ka in keysB) {
            // 单字名必须有同 CV 佐证，防止高产社团单字角色撞名
            if (ka.length >= 2 || (a.cvKey != null && a.cvKey == b.cvKey)) return true
        }
    }
    val cv = a.cvKey ?: return false
    if (cv != b.cvKey) return false
    for (ka in keysA) {
        val fa = foldCjkVariants(ka)
        for (kb in keysB) {
            val fb = foldCjkVariants(kb)
            if (fa == fb) return true
            val shorter = if (fa.length <= fb.length) fa else fb
            val longer = if (fa.length <= fb.length) fb else fa
            // 同社团 + 同 CV：允许 2 字名后缀匹配（如「彩人」↔「藤村彩人」）或 ≥3 字前缀匹配（如「瀬戸内」↔「濑户内凛太郎」），
            // 避免 2 字姓氏前缀导致同姓不同名角色（如「藤村瑠衣」vs「藤村彩人」）误连。
            if ((shorter.length >= 2 && longer.endsWith(shorter)) ||
                (shorter.length >= 3 && longer.startsWith(shorter))
            ) {
                return true
            }
        }
    }
    return false
}

/**
 * This album's characters, each with the actor the page credits under her and its declared series.
 */
private fun DoujinMeta.characterIdentities(): List<CharacterIdentity> {
    val profiles =
        albumCharacterProfiles
            .mapNotNull { profile ->
                val keys = profile.rawCharacterKeys
                if (keys.isEmpty()) return@mapNotNull null
                val primaryKey = characterKey(profile.primary).ifEmpty { keys.first() }
                Triple(profile, primaryKey, keys)
            }
    if (profiles.isEmpty()) return emptyList()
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
    val soloAlbumActor = soloCreditActor()
    val creditedActors =
        profiles.map { (profile, _, _) ->
            profile.allNames.firstNotNullOfOrNull { credits.creditedActor(it) }
        }
    // 专辑只有 1 位官方 CV 时：若只有 1 个角色未在正文中标出其他 CV（如另一条是被夹带的其他作品广告角色），
    // 该唯一未绑定角色可安全归属本专辑的唯一官方 CV。
    val unassignedCount = creditedActors.count { it == null }
    val fallbackActor = if (unassignedCount == 1) soloAlbumActor else null
    return profiles.mapIndexed { index, (_, primaryKey, keys) ->
        CharacterIdentity(primaryKey, keys, creditedActors[index] ?: fallbackActor, seriesKey)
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

private const val HAS_BRACKET_CHARS = "([【（"
private val INLINE_BRACKET_PATTERN = Regex("[(\\（\\[【]([^)\\）\\]】]{1,48})[)\\）\\]】]")
private val FULL_INLINE_BRACKET_RE = Regex("^\\s*([^(\\（\\[【]+?)\\s*[(\\（\\[【]([^)\\）\\]】]{1,48})[)\\）\\]】]\\s*$")
private val READING_BRACKET_RE =
    Regex("\\s*[(\\（\\[【]([ぁ-ゖァ-ヺー・\\s]+|[A-Za-z][A-Za-z\\s\\-']{1,24})[)\\）\\]】]")
private val PLACEHOLDER_SUFFIX_RE =
    Regex("(?:（仮）|\\(仮\\)|（暂定）|\\(暂定\\)|（暫定）|\\(暫定\\)|（自称）|\\(自称\\)|（假名）|\\(假名\\))$")
private val LISTENER_ENTRY_MARKER = Regex("リスナー|聴者|听者|本故事的女主角|女主角|主人公\\(听者\\)")
private val LISTENER_EXACT_KEYS = setOf("本故事的女主角", "女主角", "女主人公", "听者", "聴者")
private val ALIAS_OF_OWNER_PATTERN = Regex("^\\s*([\\p{L}\\p{M} ・·]{2,14})\\s*(?:的别名|的別名|の別名|の愛称)")
private val ALIAS_DECL_PATTERN =
    Regex(
        "(?:本名|真名|原名|旧名|舊名|艺名|藝名|芸名|花名|源氏名|活动名|活動名|配信名|用户名|用戶名|账号名|网名|網名|别名|別名|爱称|愛稱|昵称|暱稱|通称|通稱|あだ名|ニックネーム|ステージネーム|ハンドルネーム)" +
            "(?:\\s*(?:[:：]|は|为|為|是|叫|称作|稱為|称为|名曰)\\s*|\\s*)" +
            "([「『\"'“‘【]?[\\p{L}\\p{M}][\\p{L}\\p{M} ・·\\-'’]{0,20}[」』\"'”’】]?)"
    )
private val HONORIFIC_NICKNAME_PATTERN =
    Regex("(?:被称为|被稱為|称作|稱作|称为|稱為)\\s*[「『\"'“‘]([^」』\"'”’]{1,8}(?:様|さん|くん|ちゃん|酱|君|桑))[」』\"'”’]")
private val GROUP_STAGE_NAME_PATTERN =
    Regex(
        "(?:グループ|组合|組合|バンド|チーム|团体|團體)\\s*[「『【\"'“][^」』】\"'”]{1,32}[」』】\"'”]\\s*(?:の|的)" +
            "(?:センター|リーダー|メンバー|ボーカル|主C|队长|隊長|成员|成員|主唱)?\\s*" +
            "[「『【\"'“]([^」』】\"'”]{2,18})[」』】\"'”]"
    )
private val GROUP_CONTEXT_MARKER =
    Regex("(?:团体|團體|组合|組合|グループ|バンド|チーム|组织|組織|乐队|樂隊|社团|社團)")
private val ALIAS_TAIL_CUT =
    Regex("(?:です|という|と名乗.*|是你.*|是个.*|是一.*)$")
private val ALIAS_PROSE_PARTICLES = Regex("(?:[をがにへ]|から|まで|的|是|了|着|过)")
private val ALIAS_STOP_WORDS =
    setOf(
        "不明",
        "未知",
        "秘密",
        "非公开",
        "不详",
        "なし",
        "无",
        "有",
        "未定",
        "未公开",
        "任意",
        "自由",
        "不明瞭",
        "不公开",
        "暂无",
    )
private val ALIAS_STOP_PREFIXES =
    listOf("不明", "未知", "秘密", "非公开", "未公开", "不公开", "没有", "暂无")
