/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteCast.kt is part of Auxio.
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

/**
 * Character names read off the page's 人物 block, ported from the PC's `extract_cast_names`.
 *
 * DLsite has no structured character table, only layout, so every rule here is a shape measured on
 * real cast blocks. The bias is deliberate: a name that cannot be recognized is left out rather
 * than guessed, because a sentence listed as a 人物 is worse than a missing one.
 */
internal object DlsiteCast {
    private val I = RegexOption.IGNORE_CASE

    private const val DECOR =
        "◆◇■□●○★☆✦✧❖▾▼▲◈※‖／\\_=`~†‡<>《》「」『』〔〕｛｝【】？！?\"“”‘’♥♡≪≫‹›«»─━―–…◎◤◢◥◣▽△〚〛・\uFEFF"

    /** Escape the four characters that mean something inside a regex character class. */
    private fun cls(chars: String): String = buildString {
        for (c in chars) {
            if (c == '\\' || c == ']' || c == '^' || c == '-') {
                append('\\')
            }
            append(c)
        }
    }

    private val DECOR_START = uRegex("^[\\s\u3000${cls(DECOR)}]+")
    private val DECOR_END = uRegex("[\\s\u3000${cls(DECOR)}]+$")

    /** 汉字要带上扩展 A 区：「㭴木 紫雨」的 㭴 在 U+3B74，只写 一-鿿 会把它当装饰吃掉。 */
    private val LEAD_SYMBOL = uRegex("^[^0-9A-Za-z\u3040-\u30FF\u3400-\u9FFF]+")
    private val BULLET_START = uRegex("^[\\s\u3000・〇･‧]+")
    private val INDEX = uRegex("^\\d+\\s*[】.、)）]?")
    private val TRAILING_NUM = uRegex("[\\s\u3000]*\\d+[\\s\u3000]*(?:歳|岁|歳)?[\\s\u3000]*$")
    private val KANA_TAIL =
        uRegex("(?:[\\s\u3000]+(?:[―—–\\-][\\s\u3000]*)?[\u3041-\u309F]+[\\s\u3000]*[―—–\\-]?)+$")
    private val BRACKET_PAIRS =
        listOf("(" to ")", "（" to "）", "[" to "]", "［" to "］", "{" to "}", "【" to "】")
    private val SPEC_LABEL =
        uRegex(
            "^(?:年齢|年龄|身長|身高|体重|血液型|血型|誕生日|生日|職業|职业|一人称|CV|cv|ｃｖ|声優|声优|" +
                "見た目|外見|容姿|性格|趣味|設定|实际|実際|使用)"
        )
    private val BAD_TAIL = uRegex("[のをがはにと]$")
    private val BAD_HEAD =
        uRegex("^(?:元[\u3041-\u309F\u30A0-\u30FA]|故人|先輩|後輩|幼馴染|同級生|クラスメイト|上司|部下|あなた|アナタ)")
    private val BAD_WORD = uRegex("(人物|人目|主角|主人公|父亲|母亲|アイテム|役名|場所|地点|時間|企画|ジャンル|語り)")
    private val NAME_LABEL = uRegex("^(?:.{0,3}(?:名前|名称|役名|角色名|キャラ名))\\s*(?:[：:「『【】［\\[]|[ 　]+)")
    private val WRAPPED = uRegex("^\\s*([◆◇■●○★☆✦❖※])\\1{0,3}\\s*(.+?)\\s*\\1\\1{0,3}\\s*$")
    private val MARKER = uRegex("(歳|歲|岁|年齢|年龄|身長|身高|体重|血液型|血型|誕生日|生日|一人称|CV|ｃｖ|cv|声優)")
    private val AGE_WORDS = setOf("歳", "歲", "岁")
    private val BRACKET = uRegex("[（(【\\[]([^）)】\\]]{1,24})[)）】\\]]")
    private val NAME_FIELD =
        uRegex("^(?:.{0,3}(?:名前|名稱|名称|角色名))\\s*(?:[：:「『【】［\\[\\]]|[ 　]+)?(.+)$")
    private val NOISE = uRegex("(https?://|www\\.|\\.html|@|作品ページ|発売|購入|Twitter|twitter|x\\.com)")
    private val RULE_LINE = uRegex("^[\\s\u3000+\\-*…_=~・.。─━―–◇◆■□●○★☆✦✧❖※|｜]+$")
    private val CV_LINE = uRegex("^(?:[CＣcｃ][VＶvｖ]|声優|声优|CV[:：.．])")
    private val BLACKLIST =
        uRegex(
            "(レポート|コメント|特典|作品|制作|収録|注意|CREDIT|credit|STAFF|staff|スタッフ|イラスト|" +
                "サンプル|トラック|テーマ|リンク|ガイド|あらすじ|ストーリー|シノプシ|お願い|お断り|敬称略|" +
                "販売|新作|本作|ループ|サークル|情報|信息|製品|产品|クレジット|ポイント|こだわり|" +
                "応募|资格|資格|所属|SE?録り|二人寝)"
        )
    private val PROSE =
        uRegex("(なかっ|ません|ました|です|でしょ|ている|ていた|的|了|は|が|だけ|くらい|だが|のよ|" + "吗|呢|吧|呀|啊|与|或|就|都|很|把|被|让)")
    private val ROLE_WORDS = uRegex("(キャラクター|角色|登場人物|character|キャスト|紹介|简介|ステートメント)", I)
    private val DIRTY =
        uRegex("[:：、，,。.;；!！?？→↑↓■◆●◇☆★※/|_()（）\\[\\]{}【】〈《》<>「」『』”“’‧—–…×⁉&＆#＃0-9\u2028\u2029]")
    private val KANA_OR_HAN = uRegex("[\u3040-\u30FF\u3400-\u9FFF]")
    private val NAME_STOP =
        uRegex(
            "^(?:妹|姉|兄|弟|君|私|僕|俺|彼|彼女|女|男|子|娘|父|母|息子|孫|出|岁|歲|你|我|您|他|她|它|" +
                "高|現|同|少年|貴女|貴方|身丈|出演|Age|本編内容|原作漫画|淫魔|HERO|YOU|INTRODUCTION|" +
                "ヒロイン|ヒーロー|女主角|主人公|出道作|cm|kg|自从|约|大约|" +
                "マスター|バーテンダー|バトラー|執事|案内人|語り部|依頼人|車掌|店長|社長|会長|秘書)$"
        )
    private val KANJI_NUM = uRegex("^[一二三四五六七八九十百千零两多几]+$")
    private val ROLE_TAIL = uRegex("(前辈|先輩|後輩|先生)$")
    private val PARTICLE = uRegex("(?<![\u3041-\u309F])[とのをへにはがで](?![\u3041-\u309F])")
    private val HAN = uRegex("[\u3400-\u9FFF]")
    private val AGE_ENTRY = uRegex("^.+?[\\s 　]\\d{1,3}\\s*(?:岁|歳|歲)")
    private val AGE_FOLLOW = uRegex("^[\\s 　、，,。.．・/|（(:：【】\\[\\])）]")
    private val ALNUM = uRegex("[A-Za-z0-9]")
    private val LATIN_WORD = uRegex("[A-Za-z][A-Za-z.'\\-]*")
    private val SPACES = uRegex("\\s+")

    private fun clean(line: String): String {
        var text = line.trim().trimStart('\uFEFF', '\u200B')
        text = DECOR_START.replace(text, "")
        text = DECOR_END.replace(text, "")
        text = LEAD_SYMBOL.replace(text, "")
        text = BULLET_START.replace(text, "")
        text = INDEX.replace(text, "")
        return TRAILING_NUM.replace(text, "").trim()
    }

    /** 括号里是读音（かな/罗马字）而不是年龄或备注：「(20)」「(※注意)」不当ふりがな。 */
    private fun isReading(inner: String): Boolean {
        val text = SPACES.replace(inner, "")
        if (text.cpLen() < 2) {
            return false
        }
        val kana = text.count { it.code in 0x3041..0x30FF }
        val latin = text.count { it.code < 128 && it.isLetter() }
        return (kana + latin) * 10 >= text.cpLen() * 8
    }

    /** 裸注音尾巴：「鳳 才二 おおとりさいじ」。头部还剩三个字母以上才动手，免得切坏假名名。 */
    private fun dropReading(cand: String): String {
        val head = KANA_TAIL.replace(cand, "").trim()
        return if (head != cand && head.count { it.isLetter() } >= 3) head else cand
    }

    private fun okName(cand: String, allowSingle: Boolean = false): Boolean {
        val low = if (allowSingle) 1 else 2
        val len = cand.cpLen()
        if (len < low || len > 12 || cand[0].isDigit()) {
            return false
        }
        if (NAME_STOP.matchEntire(cand) != null || KANJI_NUM.matchEntire(cand) != null) {
            return false
        }
        if (ROLE_TAIL.containsMatchIn(cand)) {
            return false
        }
        if (HAN.containsMatchIn(cand) && PARTICLE.containsMatchIn(cand)) {
            return false
        }
        if (SPEC_LABEL.matchAt(cand, 0) != null) {
            return false
        }
        if (
            BAD_WORD.containsMatchIn(cand) ||
                BAD_TAIL.containsMatchIn(cand) ||
                BAD_HEAD.matchAt(cand, 0) != null
        ) {
            return false
        }
        if (DIRTY.containsMatchIn(cand) || NOISE.containsMatchIn(cand)) {
            return false
        }
        if (
            BLACKLIST.containsMatchIn(cand) ||
                ROLE_WORDS.containsMatchIn(cand) ||
                PROSE.containsMatchIn(cand)
        ) {
            return false
        }
        if (KANA_OR_HAN.containsMatchIn(cand)) {
            return true
        }
        return LATIN_WORD.matchEntire(cand) != null
    }

    private fun stripBrackets(s: String): String =
        clean(BRACKET.replace(s, "").replace(uRegex("[】〛』」)）]"), ""))

    /** 「名(ふりがな)」这一种形态：括号里是读音，括号前就是名字。只看第一对括号。 */
    private fun nameFromReading(line: String): String? {
        val match = BRACKET.find(line) ?: return null
        if (!isReading(match.groupValues[1])) {
            return null
        }
        val cand = stripBrackets(line.substring(0, match.range.first))
        return if (okName(cand, allowSingle = true)) cand else null
    }

    /** 一行了望一次：先认「名(ふりがな)」，再退到「名　25歳」「■マオ　― 身長169cm」。 */
    private fun nameInLine(line: String): String? {
        nameFromReading(line)?.let {
            return it
        }
        val marker = MARKER.find(line) ?: return null
        if (marker.range.first <= 0) {
            return null
        }
        val after = line.substring(marker.range.last + 1)
        if (
            marker.groupValues[1] in AGE_WORDS &&
                after.isNotEmpty() &&
                AGE_FOLLOW.matchAt(after, 0) == null
        ) {
            return null
        }
        var head = line.substring(0, marker.range.first)
        // 规格词写在括号里时（「犬谷るう (CV: 陸 智希)」），只在这对括号就是行尾时才切到括号前。
        for ((opener, closer) in BRACKET_PAIRS) {
            val at = head.lastIndexOf(opener)
            if (at <= 0) {
                continue
            }
            val end = line.indexOf(closer, at)
            if (
                end >= 0 &&
                    line
                        .substring(end + 1)
                        .trim(' ', '\u3000', '…', '・', '.', '。', '~', '～', '-', '—', '|', '/', '／')
                        .isEmpty()
            ) {
                head = head.substring(0, at)
                break
            }
        }
        val cand = dropReading(stripBrackets(head))
        return if (okName(cand, allowSingle = true)) cand else null
    }

    /** 标题认不出的块里只认两种强形态：「名(ふりがな)」和「名 + 空格 + 年龄」。 */
    private fun strictName(line: String, raw: String): String? {
        val name = nameFromReading(line)
        if (name != null || AGE_ENTRY.matchAt(raw.ifEmpty { line }, 0) == null) {
            return name
        }
        nameInLine(line)?.let {
            return it
        }
        return if (line.cpLen() <= 10 && okName(line)) line else null
    }

    /** 名字下一行常隔着一条分隔线（-+-+-+、◆◆◆），跳过去再找规格词。 */
    private fun nextBodyLine(lines: List<String>, start: Int, maxSkip: Int = 3): String {
        for (idx in start until minOf(lines.size, start + maxSkip + 1)) {
            val raw = lines[idx]
            if (RULE_LINE.matchAt(raw.trim(), 0) != null) {
                continue
            }
            val nxt = clean(raw)
            if (
                nxt.isNotEmpty() && (KANA_OR_HAN.containsMatchIn(nxt) || ALNUM.containsMatchIn(nxt))
            ) {
                return nxt
            }
        }
        return ""
    }

    /** 名字后面几行里有没有规格词：跨过装饰线、称谓行再判断。 */
    private fun profileAhead(lines: List<String>, start: Int, look: Int = 6): Boolean {
        var seen = 0
        for (idx in start until minOf(lines.size, start + look + 2)) {
            val nxt = clean(lines[idx])
            if (nxt.isEmpty() || RULE_LINE.matchAt(lines[idx].trim(), 0) != null) {
                continue
            }
            if (!KANA_OR_HAN.containsMatchIn(nxt) && !ALNUM.containsMatchIn(nxt)) {
                continue
            }
            seen++
            if (MARKER.containsMatchIn(nxt) || SPEC_LABEL.matchAt(nxt, 0) != null) {
                return true
            }
            if (seen >= look) {
                break
            }
        }
        return false
    }

    /** 一节人物正文里的角色名，最多 10 个。[strictReadings] 只认两种强形态，给标题认不出的块兜底用： 那种块里常混着章节名和宣传句，宁可少列。 */
    fun extract(text: String, strictReadings: Boolean = false): List<String> {
        val names = ArrayList<String>()
        val lines = text.split("\n")
        for (idx in lines.indices) {
            val raw = lines[idx]
            var line = clean(raw)
            if (
                line.isEmpty() ||
                    line.cpLen() > 44 ||
                    NOISE.containsMatchIn(line) ||
                    SPEC_LABEL.matchAt(line, 0) != null
            ) {
                continue
            }
            if (CV_LINE.matchAt(line, 0) != null) {
                continue
            }
            if (strictReadings) {
                strictName(line, raw)?.let { names.add(it) }
                continue
            }
            val label = NAME_LABEL.matchAt(line, 0)
            if (label != null) {
                line = line.substring(label.range.last + 1).trim(' ', '\u3000', '：', ':')
                if (line.isEmpty() || SPEC_LABEL.matchAt(line, 0) != null) {
                    continue
                }
            }
            val field = NAME_FIELD.matchAt(line, 0)
            if (field != null) {
                val cand = dropReading(stripBrackets(field.groupValues[1]))
                if (okName(cand)) {
                    names.add(cand)
                }
                continue
            }
            val inLine = nameInLine(line)
            if (inLine != null) {
                names.add(inLine)
                continue
            }
            val wrapped = WRAPPED.matchEntire(raw.trim())
            if (wrapped != null) {
                val cand = clean(wrapped.groupValues[2])
                if (okName(cand)) {
                    names.add(cand)
                }
                continue
            }
            // 独立成行的名字，靠下一行的规格词或本行行尾的年龄确认（那个年龄已被 clean 剥掉）。
            if (okName(line) && line.cpLen() <= 10) {
                val nxt = nextBodyLine(lines, idx + 1)
                if (
                    MARKER.containsMatchIn(nxt) ||
                        SPEC_LABEL.matchAt(nxt, 0) != null ||
                        AGE_ENTRY.matchAt(raw, 0) != null
                ) {
                    names.add(line)
                }
            }
        }
        val out = ArrayList<String>()
        for (name in names) {
            val normalized = SPACES.replace(name, " ").trim()
            if (okName(normalized, allowSingle = normalized.cpLen() == 1) && normalized !in out) {
                out.add(normalized)
            }
        }
        return dropEpithets(out).take(10)
    }

    /** 「オレ様勇者・セシル」和「セシル」是同一个人：中点前是称号，正文里另有本名时不再重复列。 */
    private fun dropEpithets(names: List<String>): List<String> =
        names.filter { n -> names.none { o -> n != o && n.substringAfterLast('・').trim() == o } }

    /** 标题认不出、正文却是人物表的块：名字带ふりがな或带年龄，下一行就是规格词。 */
    private fun looksLikeCast(text: String): Boolean {
        val lines = text.split("\n")
        for (idx in lines.indices) {
            val raw = lines[idx]
            val line = clean(raw)
            if (line.isEmpty() || line.cpLen() > 44 || SPEC_LABEL.matchAt(line, 0) != null) {
                continue
            }
            if (AGE_ENTRY.matchAt(raw, 0) != null && line.cpLen() <= 10 && okName(line)) {
                return true
            }
            if (strictName(line, raw) == null) {
                continue
            }
            if (profileAhead(lines, idx + 1)) {
                return true
            }
        }
        return false
    }

    /** 整部作品的主角名：所有 cast 节并起来，没有 cast 节时再看形态完整的 other 节。 */
    fun derive(sections: List<DlsiteSection>): List<String> {
        val out = ArrayList<String>()
        for (s in sections) {
            if (s.kind != "cast") {
                continue
            }
            for (name in extract(s.text)) {
                if (name !in out) {
                    out.add(name)
                }
            }
        }
        if (out.isEmpty()) {
            for (s in sections) {
                if (s.kind != "other" || !looksLikeCast(s.text)) {
                    continue
                }
                for (name in extract(s.text, strictReadings = true)) {
                    if (name !in out) {
                        out.add(name)
                    }
                }
            }
        }
        return dropEpithets(out).take(10)
    }
}
