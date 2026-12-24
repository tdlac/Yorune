/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinFolderNameParser.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav

internal object DoujinFolderNameParser {
    private val DISALLOWED_ALBUM_NAMES =
        setOf(
            "webdav",
            "dav",
            "music",
            "root",
            "audio",
            "default",
            "unknown",
            "unknown artist",
            "unknown album",
            "unknown title",
            "untitled",
        )

    // 特典、子目录、扫描件黑名单，禁止作为艺术家或专辑
    private val CATEGORY_BLACKLIST =
        setOf(
            "pv",
            "特典",
            "artworks",
            "artwork",
            "bonus",
            "scans",
            "scan",
            "bk",
            "booklet",
            "cd",
            "cd1",
            "cd2",
            "disc",
            "disc 1",
            "disc 2",
            "disc1",
            "disc2",
            "sub",
            "raw",
            "video",
            "videos",
            "movie",
            "movies",
            "other",
        )

    // 常见前置修饰标签（全年龄/R18/同人音声等）正则
    private val PREFIX_TAGS_REGEX =
        Regex("""(?i)^[\[(【](全年齢|全年龄|18禁|r-?18|r18g|同人音声|音声|dl版|cn|c9\d|c10\d)[\])】]\s*""")

    private val ALBUM_ROOT_REGEX = Regex("""(?i)[rvbj]\d{6,8}""")
    private val BONUS_DIR_REGEX =
        Regex(
            """(?i)(特典|おまけ|ボーナス|サンプル|try\s*it|demo|プレビュー|映像|pv|trailer|teaser|购入|入手|初回|非卖|试听|体験版|scan|scans|booklet|bk|other)"""
        )

    internal fun isStandardAlbumDir(name: String): Boolean =
        name.startsWith("[") || name.startsWith("【") || ALBUM_ROOT_REGEX.containsMatchIn(name)

    internal fun isBonusDirName(name: String): Boolean = BONUS_DIR_REGEX.containsMatchIn(name.trim())

    private val AGE_RATING_REGEX =
        Regex("""(?i)^[(\[（【]\s*(全年齢|全年龄|18禁|r-?18|r18g)\s*[)\]）】]\s*""")
    private val CV_PREFIX_BRANCH_REGEX =
        Regex("""(?i)^(?:CV|CAST|出演)\s*[.．:：]?\s*([^\s()\[\]（）【】_、]+?)[_\s]+(.+)$""")
    private val CV_EXPLICIT_REGEX =
        Regex("""(?i)[(\[（【]\s*(?:CV|CAST|出演)[.．:：、\s]*([^()\[\]（）【】]+)[)\]）】]""")
    private val CV_TAIL_FALLBACK_REGEX = Regex("""(?i)[(\[（【]\s*([^()\[\]（）【】]+)[)\]）】]\s*$""")
    private val LANG_VERSION_REGEX =
        Regex("""(?i)^(?:日文版?|中文版?|简体|繁体|全文版|CL|フルボイス|JP|CN|EN|WAV|FLAC|MP3|音声)$""")
    private val TRAILING_LANG_REGEX =
        Regex(
            """(?i)(?:[_\s]+|[(\[（【]\s*)(?:日文版?|中文版?|简体|繁体|全文版|CL|フルボイス|JP|CN|EN)\s*[)\]）】]?\s*$"""
        )
    private val RJ_EXACT_PATTERN = Regex("""(?i)^(RJ|BJ|VJ|RE)\d{6,8}$""")
    private val RJ_FIND_PATTERN = Regex("""(?i)\b(RJ|BJ|VJ|RE)\d{6,8}\b""")
    private val IGNORE_TAGS =
        setOf("cn", "音声", "fantia音声", "booth音声", "同人音声", "dl版", "wav", "flac", "mp3")
    private val CV_TAG_PREFIX_REGEX = Regex("""(?i)^(?:CV|CAST|出演)[.．:：、\s]""")

    internal fun extractFirstBracketPair(input: String): Pair<String, String>? {
        val trimmed = input.trimStart()
        if (trimmed.isEmpty()) return null
        val openChar = trimmed[0]
        val closeChar =
            when (openChar) {
                '[' -> ']'
                '【' -> '】'
                '(' -> ')'
                '（' -> '）'
                else -> return null
            }
        var depth = 0
        for (i in trimmed.indices) {
            val c = trimmed[i]
            if (c == openChar) {
                depth++
            } else if (c == closeChar) {
                depth--
                if (depth == 0) {
                    val content = trimmed.substring(1, i).trim()
                    val remainder = trimmed.substring(i + 1).trim()
                    return content to remainder
                }
            }
        }
        return null
    }

    internal fun isDisallowedName(name: String?): Boolean {
        if (name.isNullOrBlank()) return true
        val lower = name.trim().lowercase()
        return DISALLOWED_ALBUM_NAMES.contains(lower) ||
            CATEGORY_BLACKLIST.contains(lower) ||
            lower.startsWith("webdav") ||
            lower.startsWith("unknown") ||
            lower.startsWith("<unknown>") ||
            Regex("""^(disc|cd)\s*\d+$""").matches(lower)
    }

    internal fun parseDoujinFolderName(rawName: String): ParsedFolderInfo {
        if (rawName.isBlank()) return ParsedFolderInfo(null, null, null, null)

        var text = rawName.trim()

        // 1. 剥离年龄分级标签
        while (AGE_RATING_REGEX.containsMatchIn(text)) {
            text = text.replace(AGE_RATING_REGEX, "").trim()
        }

        // 2. 新增前缀式分支：^(?:CV|CAST|出演)\s*[.．:：]?\s*(名字)[_\s]+(剩余)$
        // → cvs=名字，albumName=剩余（保留方括号原样，不再走社团括号剥离）
        val prefixMatch = CV_PREFIX_BRANCH_REGEX.find(text)
        if (prefixMatch != null) {
            val rawCv = prefixMatch.groupValues[1].trim(' ', '.', '．', ':', '：', '、')
            val normalizedCvs = ArtistSplitter.splitAndNormalize(rawCv).joinToString(" / ")
            val cvs = normalizedCvs.ifBlank { rawCv }

            var rest = prefixMatch.groupValues[2].trim()
            // 剥离前缀后，末尾的 _日文/_中文版 之类语言尾巴一并去掉
            rest = rest.replace(TRAILING_LANG_REGEX, "").trim()

            var rjCode: String? = null
            val rjFind = RJ_FIND_PATTERN.find(rest)
            if (rjFind != null) {
                rjCode = rjFind.value.uppercase()
                rest = rest.replace(Regex("""(?i)[(\[（【]?\s*${rjCode}\s*[)\]）】]?"""), "").trim()
            }

            rest =
                rest.trim {
                    it <= ' ' || it == '-' || it == '_' || it == '—' || it == '~' || it == '・'
                }
            val albumTitle = rest.ifBlank { rawName }

            return ParsedFolderInfo(
                circle = null,
                rjCode = rjCode,
                albumName = albumTitle.takeIf { !isDisallowedName(it) },
                cvs = cvs.takeIf { !isDisallowedName(it) },
            )
        }

        // 3. 显式 CV 提取：先只认显式 CV/CAST/出演 标记
        var cvs: String? = null
        val cvExplicitMatch = CV_EXPLICIT_REGEX.find(text)
        if (cvExplicitMatch != null) {
            val rawCv = cvExplicitMatch.groupValues[1].trim(' ', '.', '．', ':', '：', '、')
            val normalizedCvs = ArtistSplitter.splitAndNormalize(rawCv).joinToString(" / ")
            cvs = normalizedCvs.ifBlank { rawCv }
            text = text.removeRange(cvExplicitMatch.range).trim()
        } else {
            // 找不到显式标记时才用末尾括号兜底，且兜底要排除语言/版本词
            val cvTailMatch = CV_TAIL_FALLBACK_REGEX.find(text)
            if (cvTailMatch != null) {
                val rawTail = cvTailMatch.groupValues[1].trim()
                val isLangOrVersion =
                    LANG_VERSION_REGEX.matches(rawTail) ||
                        rawTail.contains("日文") ||
                        rawTail.contains("中文") ||
                        rawTail.contains("版")
                if (isLangOrVersion) {
                    // 排除语言/版本词，不能当 CV，但从末尾剥离以清理标题
                    text = text.removeRange(cvTailMatch.range).trim()
                } else if (!isDisallowedName(rawTail)) {
                    val normalizedCvs =
                        ArtistSplitter.splitAndNormalize(rawTail).joinToString(" / ")
                    cvs = normalizedCvs.ifBlank { rawTail }
                    text = text.removeRange(cvTailMatch.range).trim()
                }
            }
        }

        // 4. 提取社团名（albumArtist）与 RJ/BJ 编号
        var circle: String? = null
        var rjCode: String? = null

        while (true) {
            val bracketPair = extractFirstBracketPair(text) ?: break
            val tag = bracketPair.first.trim()
            val remainder = bracketPair.second.trim()

            if (RJ_EXACT_PATTERN.matches(tag)) {
                if (rjCode == null) {
                    rjCode = tag.uppercase()
                }
                text = remainder
            } else if (
                CV_TAG_PREFIX_REGEX.containsMatchIn(tag) ||
                    tag.startsWith("CV", ignoreCase = true) ||
                    tag.startsWith("CAST", ignoreCase = true)
            ) {
                // 括号 tag 若命中 CV/CAST/出演 前缀，不得当社团名！
                if (cvs == null) {
                    val rawCv =
                        tag.replace(Regex("""(?i)^(?:CV|CAST|出演)[.．:：、\s]*"""), "")
                            .trim(' ', '.', '．', ':', '：', '、')
                    if (rawCv.isNotEmpty()) {
                        val normalizedCvs =
                            ArtistSplitter.splitAndNormalize(rawCv).joinToString(" / ")
                        cvs = normalizedCvs.ifBlank { rawCv }
                    }
                }
                text = remainder
            } else if (!IGNORE_TAGS.contains(tag.lowercase()) && !isDisallowedName(tag)) {
                if (circle == null) {
                    circle = tag
                    text = remainder
                } else {
                    break
                }
            } else {
                text = remainder
            }
        }

        // 5. 提取并清除 RJ/BJ 编号
        if (rjCode == null) {
            val rjFind = RJ_FIND_PATTERN.find(text)
            if (rjFind != null) {
                rjCode = rjFind.value.uppercase()
            }
        }
        if (rjCode != null) {
            text = text.replace(Regex("""(?i)[(\[（【]?\s*${rjCode}\s*[)\]）】]?"""), "").trim()
        }

        // 6. 规范化纯净专辑名（album）
        text = text.replace(TRAILING_LANG_REGEX, "").trim()
        text = text.replace(Regex("""^[(\[（【][)\]）】]\s*"""), "").trim()
        text =
            text.trim {
                it <= ' ' || it == '-' || it == '_' || it == '—' || it == '~' || it == '・'
            }
        val albumTitle = text.ifBlank { rawName }

        return ParsedFolderInfo(
            circle = circle?.takeIf { !isDisallowedName(it) },
            rjCode = rjCode,
            albumName = albumTitle.takeIf { !isDisallowedName(it) },
            cvs = cvs?.takeIf { !isDisallowedName(it) },
        )
    }
}

data class ParsedFolderInfo(
    val circle: String?,
    val rjCode: String?,
    val albumName: String?,
    val cvs: String?,
)
