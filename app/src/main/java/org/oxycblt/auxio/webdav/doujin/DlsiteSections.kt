/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteSections.kt is part of Auxio.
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

import java.util.regex.Pattern
import org.oxycblt.auxio.webdav.NdJson

/**
 * One block of the work page, with the PC's own kind label. `promo` survives here even though
 * [DoujinSectionKind] has no such value: the record written back to the share is the PC's file, and
 * its reader is the one that drops 导购 blocks.
 */
internal data class DlsiteSection(val heading: String, val text: String, val kind: String)

/**
 * Python3 的正则默认按 Unicode 算 \s \w \d，JVM 默认只认 ASCII，安卓的 ICU 引擎更是连 (?U) 这个开关都不收（一编译就抛
 * PatternSyntaxException）。所以这里不用开关，而是把这几个转义 展开成两边引擎都认的显式字符类，从 PC 移植过来的形态规则才是同一条规则。
 */
internal fun uRegex(pattern: String, vararg options: RegexOption): Regex {
    var flags = 0
    for (option in options) {
        when (option) {
            RegexOption.IGNORE_CASE ->
                flags = flags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
            RegexOption.MULTILINE -> flags = flags or Pattern.MULTILINE
            else -> throw IllegalArgumentException("uRegex does not support $option")
        }
    }
    return Pattern.compile(expandUnicodeEscapes(pattern), flags).toRegex()
}

/** Python3 的 Unicode \s 全集，含全角空格与 U+2028 这类行分隔符。 */
private const val WS =
    " \\t\\n\\r\\u000B\\u000C\\u001C-\\u001F\\u0085\\u00A0\\u1680\\u2000-\\u200A" +
        "\\u2028\\u2029\\u202F\\u205F\\u3000"
private const val WORD = "\\p{L}\\p{N}_"
private const val DIGIT = "\\p{Nd}"

/**
 * Walk the pattern once, tracking whether we are inside a character class: outside, \s becomes
 * [class]; inside, only the class contents are spliced in. Every other escape is copied as a pair
 * so \[ \\ \1 never get reinterpreted. Negated shorthands inside a class have no equivalent and
 * none of the ported rules uses one.
 */
private fun expandUnicodeEscapes(pattern: String): String {
    val out = StringBuilder(pattern.length + 64)
    var inClass = false
    var i = 0
    while (i < pattern.length) {
        val c = pattern[i]
        if (c == '\\' && i + 1 < pattern.length) {
            val expanded =
                when (pattern[i + 1]) {
                    's' -> if (inClass) WS else "[$WS]"
                    'w' -> if (inClass) WORD else "[$WORD]"
                    'd' -> if (inClass) DIGIT else "[$DIGIT]"
                    'S' ->
                        if (inClass) throw IllegalArgumentException("\\S inside a class")
                        else "[^$WS]"
                    'W' ->
                        if (inClass) throw IllegalArgumentException("\\W inside a class")
                        else "[^$WORD]"
                    'D' ->
                        if (inClass) throw IllegalArgumentException("\\D inside a class")
                        else "[^$DIGIT]"
                    else -> null
                }
            if (expanded != null) {
                out.append(expanded)
            } else {
                out.append(c).append(pattern[i + 1])
            }
            i += 2
            continue
        }
        if (c == '[' && !inClass) {
            inClass = true
        } else if (c == ']' && inClass) {
            inClass = false
        }
        out.append(c)
        i++
    }
    return out.toString()
}

/** Python counts code points; a decoration emoji is one glyph there and two UTF-16 units here. */
internal fun String.cpLen(): Int = codePointCount(0, length)

internal fun String.cpTake(n: Int): String =
    if (codePointCount(0, length) <= n) this else substring(0, offsetByCodePoints(0, n))

private val LINE_SEPARATORS = uRegex("[\u2028\u2029\u0085\u000B\u000C\u001C-\u001E]")
private val AROUND_NEWLINE = uRegex("[ \t\r\u000B\u000C]*\n[ \t\r\n]*")
private val BLANK_RUNS = uRegex("\n{3,}")

/**
 * Normalize a block's text: fold the line separators DLsite really uses (U+2028 inside character
 * sheets), collapse the whitespace around newlines, and keep at most one blank line.
 */
internal fun cleanBody(text: String): String =
    BLANK_RUNS.replace(AROUND_NEWLINE.replace(LINE_SEPARATORS.replace(text, "\n"), "\n"), "\n\n")
        .trim()

/** 标题单独成行，读者不看结构也能读；与 PC 的 join_sections 一致。 */
internal fun joinSections(sections: List<DlsiteSection>): String =
    sections.joinToString("\n\n") { s ->
        val heading = s.heading.trim()
        val body = s.text.trim()
        if (heading.isNotEmpty()) "$heading\n$body" else body
    }

private val I = RegexOption.IGNORE_CASE
private val M = RegexOption.MULTILINE

/**
 * Heading words, first match wins. The order is measured, not guessed: 「トラックリスト【本編+ キャストトーク】」 and
 * 「ご注意」 both look like a character sheet to the content rules, so notice/tracks have to be tried
 * before cast.
 */
private val HEADING_WORDS =
    listOf(
        "notice" to listOf("注意", "お願い", "お詫び", "訂正", "免责", "须知", "notice", "warning"),
        "tracks" to
            listOf(
                "トラック",
                "トラックリスト",
                "収録内容",
                "收录内容",
                "音轨",
                "内容物",
                "収録時間",
                "收录时长",
                "収録分数",
                "本編",
                "特典",
                "track",
                "sample",
                "试听",
            ),
        "cast" to
            listOf(
                "キャラクター",
                "キャラ",
                "キャスト",
                "登場人物",
                "角色",
                "人物",
                "主人公",
                "ヒロイン",
                "主角",
                "登场",
                "chara",
                "cast",
            ),
        "story" to
            listOf(
                "あらすじ",
                "ストーリー",
                "故事",
                "剧情",
                "大纲",
                "梗概",
                "概要",
                "内容紹介",
                "作品紹介",
                "作品概要",
                "見所",
                "ポイント",
                "story",
                "synopsis",
                "introduction",
            ),
        "credit" to listOf("スタッフ", "クレジット", "制作", "声優", "声优", "插画", "credit", "staff"),
        "promo" to
            listOf(
                "おすすめ",
                "関連リンク",
                "SNS",
                "Twitter",
                "X にて",
                "グッズ",
                "販売",
                "サークル",
                "fantia",
                "ベスト",
                "紹介",
                "リンク",
            ),
    )

private val CAST_LINE = uRegex("[（(【\\[].{1,20}[）)】\\]]")
private val CAST_MARK = uRegex("(歳|cm|CV|声優)")
private val CREDIT_MARK = uRegex("(クレジット|スタッフ|staff|credit)", I)
private val TRACK_TIME = uRegex("^\\s*\\d{1,3}[:：]\\d{2}", M)

private const val ROLE_WORDS =
    "声優|声优|キャスト|CV|シナリオ|脚本|剧本|原作|監修|イラスト|插画|原画|表紙|ジャケット|ジャケ|" +
        "ロゴ|LOGO|企画|制作|製作|編集|编辑|録音|录音|音源|音楽|BGM|効果|デザイン|協力|翻訳|翻译|" +
        "通訳|校正|小说|小說|作家|Staff|スタッフ|クレジット"

private val URL =
    uRegex(
        "https?://\\S*|\\S+@(?:gmail|qq|163)\\.\\S*|twitter\\.com\\S*|x\\.com\\S*|" +
            "weibo\\.com\\S*|ci-en\\.dlsite\\S*"
    )
private val ROLE_LABELED =
    uRegex("^\\s*[^\\w\\s]{0,4}\\s*(?:$ROLE_WORDS)[^\\w\\s]{0,6}\\s*(?:[:：/／、]|\\s*$)", I)
private val ROLE_BARE =
    uRegex("^[^\\w\\s]{0,3}[\\w\u3000・&/]{0,8}(?:$ROLE_WORDS)[\\w\u3000・&/]{0,8}[^\\w\\s]{0,3}$", I)
private val PROSE_TAIL = uRegex("[。！？!?…]")
private val WORK_LINK =
    uRegex(
        "RJ\\d{6,}|dlsite\\.com/(?:adult/)?(?:home|work)/product|R15\\.dlsite|" +
            "dl\\.dlsite\\.com|ci-en\\.dlsite\\.com",
        I,
    )
private val BUY_LINK =
    uRegex(
        "(?:販売|購入|ダウンロード|下载|购买)[^\\n]{0,8}(?:[:：]|链接|サイト|ページ)|" +
            "BOOTH|fantia|melonbooks|toranoana",
        I,
    )
private val PROMO_HEAD =
    uRegex(
        "^\\s*[^\\w\\s]{0,3}\\s*(?:おすすめ|オススメ|関連|其他|其它|他作品|他サークル|" +
            "シリーズ|シリーズ作品|作品|新作|人気|販売|購入|ダウンロード|试听|試聴|" +
            "連結|链接|LINK|link)" +
            "[^\\w\\s]{0,3}(?:作品|一覧|リスト|リンク|链接|連結|販売|サイト|フォーム|先|" +
            "ページ|紹介|LIST|URL|样本|樣本)[^\\n]{0,14}\\s*$"
    )
private val CREDIT_VETO =
    uRegex(
        "ご注意|※※※|著作権|人物紹介|キャラクター紹介|^\\s*名前\\s*[:：]|^\\s*年齢\\s*[:：]|" +
            "ご視聴を推奨|续篇|續篇|这是前作|作品介绍|作品介紹|推荐作品|推薦作品",
        M,
    )

private fun lineCore(line: String): String = URL.replace(line, "").trim(' ', '\t', '\u3000')

/** A staff line: short once the links are gone, and never a sentence ending in punctuation. */
private fun roleLine(line: String): Boolean {
    val core = lineCore(line)
    if (core.isEmpty() || core.cpLen() > 26 || PROSE_TAIL.containsMatchIn(core)) {
        return false
    }
    return ROLE_LABELED.matchAt(core, 0) != null || ROLE_BARE.matchAt(core, 0) != null
}

private fun proseLine(line: String): Boolean {
    val core = lineCore(line)
    return core.cpLen() > 26 || PROSE_TAIL.containsMatchIn(core)
}

private fun contentIsCredit(lines: List<String>): Boolean {
    if (CREDIT_VETO.containsMatchIn(lines.joinToString("\n"))) {
        return false
    }
    if (lines.size < 3) {
        return false
    }
    val role = lines.count { roleLine(it) }
    val urls = lines.count { URL.containsMatchIn(it) }
    if (role < 3 || (role + urls).toDouble() / lines.size < 0.6) {
        return false
    }
    return lines.take(6).none { proseLine(it) }
}

/** 导购块：独立成行的作品清单小标题 + 至少两条作品指针，缺一不认。 */
private fun contentIsPromo(heading: String, text: String): Boolean {
    val lines = text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    val heads =
        lines.take(20).filter { it.cpLen() <= 40 && PROMO_HEAD.matchAt(lineCore(it), 0) != null }
    if (heads.isEmpty() && PROMO_HEAD.matchAt(lineCore(heading), 0) == null) {
        return false
    }
    return lines.count { WORK_LINK.containsMatchIn(it) || BUY_LINK.containsMatchIn(it) } >= 2
}

private fun matchKind(lowered: String): String =
    HEADING_WORDS.firstOrNull { (_, words) -> words.any { it.lowercase() in lowered } }
        ?.first
        .orEmpty()

/**
 * Guess a kind from the body's shape: credit → tracks → cast → promo. credit goes before cast
 * because 「CV(八柳しのぶ):三橋渡」 is a staff line that also carries a bracket and CV; promo goes last
 * because a 导购 block mentions 「作品紹介」 too.
 */
private fun matchContent(text: String, heading: String): String {
    if (CREDIT_MARK.containsMatchIn(text.cpTake(40))) {
        return "credit"
    }
    if (TRACK_TIME.findAll(text.cpTake(900)).count() >= 3) {
        return "tracks"
    }
    val headLines = ArrayList<String>()
    for (line in text.cpTake(600).split("\n").take(12)) {
        val s = line.trim()
        if (s.cpLen() > 60 || s.isEmpty()) {
            continue
        }
        if (CAST_LINE.containsMatchIn(s) && CAST_MARK.containsMatchIn(s)) {
            return "cast"
        }
        headLines.add(s)
    }
    if (contentIsCredit(headLines)) {
        return "credit"
    }
    if (contentIsPromo(heading, text.cpTake(1200))) {
        return "promo"
    }
    return ""
}

/**
 * Label one block. A heading that matches wins outright -- feeding the body to the heading words
 * would turn 「内容紹介」 and 「ご注意」 into cast, because a plot mentions ヒロイン/人物 all the time.
 */
internal fun classifySection(
    heading: String,
    text: String,
    classes: List<String> = emptyList(),
): String {
    if ("type_notice" in classes) {
        return "notice"
    }
    val head = heading.trim()
    if (head.isNotEmpty()) {
        val kind = matchKind(head.lowercase())
        if (kind.isNotEmpty()) {
            return kind
        }
    }
    return matchContent(text, head).ifEmpty { "other" }
}

private val HEADINGS = setOf("h2", "h3", "h4")
private val NUXT_BLOCKS = setOf("c-productContent__text", "c-productContent__image")

/**
 * The page body, block by block.
 *
 * Every live DLsite page measured on 2026-11-19 (RJ01742637 / RJ01562975 / RJ01398252 / RJ01440259)
 * is the Nuxt template: `work_parts_container`, `work_parts_area`, `work_main_area` and
 * `itemprop=description` are all gone, and the body lives in `section.c-productContent`. The old
 * containers are kept as fallbacks for pages that still serve them.
 */
internal fun extractSections(root: HtmlNode): List<DlsiteSection> {
    val out = ArrayList<DlsiteSection>()
    for (container in root.findByClass("work_parts_container")) {
        for (part in container.children.filter { it.hasClass("work_parts") }) {
            val heading =
                part.find { it.hasClass("work_parts_heading") }?.text(" ", strip = true).orEmpty()
            val area = part.find { it.hasClass("work_parts_area") }
            val text = cleanBody(area?.text().orEmpty())
            if (text.isNotEmpty()) {
                out.add(
                    DlsiteSection(heading, text, classifySection(heading, text, part.classes()))
                )
            }
        }
    }
    if (out.isNotEmpty()) {
        return out
    }
    for (area in root.findByClass("work_parts_area")) {
        val text = cleanBody(area.text())
        if (text.isNotEmpty()) {
            out.add(DlsiteSection("", text, classifySection("", text, area.classes())))
        }
    }
    if (out.isNotEmpty()) {
        return out
    }
    out.addAll(nuxtSections(root))
    if (out.isNotEmpty()) {
        return out
    }
    val main = root.find { it.attr("id") == "work_main_area" || it.hasClass("work_main_area") }
    if (main != null) {
        val text = cleanBody(main.text())
        if (text.isNotEmpty()) {
            return listOf(DlsiteSection("", text, classifySection("", text)))
        }
    }
    val description = root.find { it.attr("itemprop") == "description" }
    if (description != null) {
        val text = cleanBody(description.attr("content").ifEmpty { description.text("\n") })
        if (text.isNotEmpty()) {
            return listOf(DlsiteSection("", text, classifySection("", text)))
        }
    }
    val ld = productJsonLd(root)
    val ldDescription = (ld?.get("description") as? String).orEmpty()
    if (ldDescription.isNotBlank()) {
        val text = cleanBody(ldDescription)
        return listOf(DlsiteSection("", text, classifySection("", text)))
    }
    return emptyList()
}

private fun HtmlNode.classes(): List<String> =
    attr("class").split(uRegex("\\s+")).filter { it.isNotEmpty() }

/**
 * Nuxt body blocks. The same paragraph is served twice -- once in the `__image` block that carries
 * the picture and once in the `__text` mirror inside it -- so a block whose whitespace-free text
 * was already seen is dropped. Headings sit in `h3.headline__title` before the block, not inside
 * it.
 */
private fun nuxtSections(root: HtmlNode): List<DlsiteSection> {
    val order = root.findAll { true }
    val headingBefore = HashMap<HtmlNode, HtmlNode?>()
    var last: HtmlNode? = null
    for (node in order) {
        headingBefore[node] = last
        if (node.tag in HEADINGS) {
            last = node
        }
    }
    val out = ArrayList<DlsiteSection>()
    val seen = HashSet<String>()
    for (node in order) {
        val isBlock =
            (node.tag == "div" && NUXT_BLOCKS.any { node.hasClass(it) }) ||
                (node.tag == "ul" && node.hasClass("c-productContent__trackList"))
        if (
            !isBlock ||
                node.findParent { it.tag == "section" && it.hasClass("c-productContent") } == null
        ) {
            continue
        }
        val heading =
            (node.find { it.tag in HEADINGS } ?: headingBefore[node])
                ?.text(" ", strip = true)
                .orEmpty()
        val body = cleanBody(node.text("\n"))
        if (body.isEmpty()) {
            continue
        }
        val key = body.filterNot { it.isWhitespace() }
        if (key.isNotEmpty() && !seen.add(key)) {
            continue
        }
        out.add(DlsiteSection(heading, body, classifySection(heading, body, node.classes())))
    }
    return out
}

/** The schema.org Product block, which on the Nuxt template is the only structured data left. */
internal fun productJsonLd(root: HtmlNode): Map<String, Any?>? {
    for (node in root.findAll { it.tag == "script" && it.attr("type") == "application/ld+json" }) {
        val data = runCatching { NdJson.parse(node.text()) }.getOrNull()
        if (data is Map<*, *> && data["@type"] == "Product") {
            @Suppress("UNCHECKED_CAST")
            return data as Map<String, Any?>
        }
    }
    return null
}
