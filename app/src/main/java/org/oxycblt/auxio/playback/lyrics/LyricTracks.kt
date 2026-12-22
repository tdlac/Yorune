/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricTracks.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import android.content.Context
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs
import org.oxycblt.auxio.R

/** Detected or filename-hinted language of a lyric/subtitle track. */
enum class LyricLanguage(val code: String) {
    JAPANESE("ja"),
    CHINESE("zh"),
    ENGLISH("en"),
    UNKNOWN("unknown");

    fun displayName(context: Context): String =
        when (this) {
            JAPANESE -> context.getString(R.string.lbl_lyric_lang_ja)
            CHINESE -> context.getString(R.string.lbl_lyric_lang_zh)
            ENGLISH -> context.getString(R.string.lbl_lyric_lang_en)
            UNKNOWN -> context.getString(R.string.lbl_lyric_lang_unknown)
        }
}

/** User preference for displaying lyrics when multiple matching subtitle files exist. */
enum class LyricDisplayMode(val intCode: Int) {
    BILINGUAL(0),
    ORIGINAL_ONLY(1),
    TRANSLATION_ONLY(2);

    companion object {
        fun fromIntCode(code: Int): LyricDisplayMode? = entries.firstOrNull { it.intCode == code }
    }
}

/** One parsed lyric or subtitle track discovered for a song. */
data class LyricTrack(
    val id: String,
    val fileName: String?,
    val ext: String,
    val language: LyricLanguage,
    val lyric: Lyric,
)

/** Resolved lyric ready to render along with track pairing metadata for UI controls. */
data class ResolvedLyric(
    val lyric: Lyric,
    val effectiveMode: LyricDisplayMode,
    val primaryTrack: LyricTrack?,
    val secondaryTrack: LyricTrack?,
    val activeTrack: LyricTrack?,
) {
    fun formatLanguageBadge(context: Context): String? {
        if (primaryTrack == null || secondaryTrack == null) return null
        return if (activeTrack != null) {
            if (activeTrack.language != LyricLanguage.UNKNOWN) {
                activeTrack.language.displayName(context)
            } else {
                activeTrack.ext.uppercase(Locale.ROOT)
            }
        } else {
            context.getString(R.string.lbl_lyric_badge_bilingual)
        }
    }
}

/** All lyric/subtitle tracks found for a single song. */
data class LyricBundle(val tracks: List<LyricTrack> = emptyList()) {
    val isEmpty: Boolean
        get() = tracks.isEmpty()

    val isNotEmpty: Boolean
        get() = tracks.isNotEmpty()

    val hasMultipleTracks: Boolean
        get() = tracks.size >= 2

    fun pairPrimaryAndSecondary(): Pair<LyricTrack?, LyricTrack?> {
        if (tracks.isEmpty()) return null to null
        if (tracks.size == 1) return tracks[0] to null

        val primary =
            tracks.minWithOrNull(
                compareBy<LyricTrack> { primaryLanguageRank(it.language) }
                    .thenByDescending { hasOriginalTagHint(it.fileName) }
                    .thenBy { extPriorityRank(it.ext) }
            ) ?: tracks[0]

        val remaining = tracks.filter { it.id != primary.id }
        val secondary =
            remaining.minWithOrNull(
                compareBy<LyricTrack> { secondaryLanguageRank(it.language, primary.language) }
                    .thenBy { extPriorityRank(it.ext) }
            ) ?: remaining.firstOrNull()

        return primary to secondary
    }

    fun resolve(mode: LyricDisplayMode, selectedTrackId: String? = null): ResolvedLyric {
        if (tracks.isEmpty()) {
            return ResolvedLyric(Lyric(), mode, null, null, null)
        }
        if (tracks.size == 1) {
            val only = tracks[0]
            return ResolvedLyric(only.lyric, LyricDisplayMode.ORIGINAL_ONLY, only, null, only)
        }

        val (primary, secondary) = pairPrimaryAndSecondary()
        if (primary == null) {
            return ResolvedLyric(Lyric(), mode, null, null, null)
        }

        if (selectedTrackId != null) {
            val hit = tracks.firstOrNull { it.id == selectedTrackId }
            if (hit != null) {
                val effectiveMode =
                    when (hit.id) {
                        primary.id -> LyricDisplayMode.ORIGINAL_ONLY
                        secondary?.id -> LyricDisplayMode.TRANSLATION_ONLY
                        else -> mode
                    }
                return ResolvedLyric(hit.lyric, effectiveMode, primary, secondary, hit)
            }
        }

        return when (mode) {
            LyricDisplayMode.BILINGUAL -> {
                val merged =
                    if (secondary != null) {
                        LyricMerger.merge(primary.lyric, secondary.lyric)
                    } else {
                        primary.lyric
                    }
                ResolvedLyric(merged, LyricDisplayMode.BILINGUAL, primary, secondary, null)
            }
            LyricDisplayMode.ORIGINAL_ONLY -> {
                ResolvedLyric(
                    primary.lyric,
                    LyricDisplayMode.ORIGINAL_ONLY,
                    primary,
                    secondary,
                    primary,
                )
            }
            LyricDisplayMode.TRANSLATION_ONLY -> {
                val target = secondary ?: primary
                ResolvedLyric(
                    target.lyric,
                    LyricDisplayMode.TRANSLATION_ONLY,
                    primary,
                    secondary,
                    target,
                )
            }
        }
    }

    private companion object {
        fun primaryLanguageRank(lang: LyricLanguage): Int =
            when (lang) {
                LyricLanguage.JAPANESE -> 0
                LyricLanguage.ENGLISH -> 1
                LyricLanguage.UNKNOWN -> 2
                LyricLanguage.CHINESE -> 3
            }

        fun secondaryLanguageRank(lang: LyricLanguage, primaryLang: LyricLanguage): Int =
            when {
                lang == LyricLanguage.CHINESE && primaryLang != LyricLanguage.CHINESE -> 0
                lang != primaryLang -> 1
                else -> 2
            }

        fun extPriorityRank(ext: String): Int =
            when (ext.lowercase(Locale.ROOT)) {
                "srt" -> 0
                "vtt" -> 1
                "lrc" -> 2
                "txt" -> 3
                else -> 4
            }

        fun hasOriginalTagHint(fileName: String?): Boolean {
            if (fileName.isNullOrBlank()) return false
            val lower = fileName.lowercase(Locale.ROOT)
            return lower.contains("orig") || lower.contains("原文")
        }
    }
}

data class MatchedLyricFile(
    val fileName: String,
    val ext: String,
    val languageHint: LyricLanguage,
    val isCompoundMatch: Boolean,
    val priority: Int,
)

private val LYRIC_EXT_SET = setOf("lrc", "vtt", "srt", "txt")

private val LANGUAGE_TAG_MAP: Map<String, LyricLanguage> =
    mapOf(
        // Japanese
        "ja" to LyricLanguage.JAPANESE,
        "jp" to LyricLanguage.JAPANESE,
        "jpn" to LyricLanguage.JAPANESE,
        "japanese" to LyricLanguage.JAPANESE,
        "日" to LyricLanguage.JAPANESE,
        "日文" to LyricLanguage.JAPANESE,
        "日语" to LyricLanguage.JAPANESE,
        "日語" to LyricLanguage.JAPANESE,
        "原文" to LyricLanguage.JAPANESE,
        "orig" to LyricLanguage.JAPANESE,
        "original" to LyricLanguage.JAPANESE,
        // Chinese
        "zh" to LyricLanguage.CHINESE,
        "zh-cn" to LyricLanguage.CHINESE,
        "zh_cn" to LyricLanguage.CHINESE,
        "zh-hans" to LyricLanguage.CHINESE,
        "zh_hans" to LyricLanguage.CHINESE,
        "zh-tw" to LyricLanguage.CHINESE,
        "zh_tw" to LyricLanguage.CHINESE,
        "zh-hant" to LyricLanguage.CHINESE,
        "zh_hant" to LyricLanguage.CHINESE,
        "chs" to LyricLanguage.CHINESE,
        "cht" to LyricLanguage.CHINESE,
        "cn" to LyricLanguage.CHINESE,
        "sc" to LyricLanguage.CHINESE,
        "tc" to LyricLanguage.CHINESE,
        "chinese" to LyricLanguage.CHINESE,
        "中" to LyricLanguage.CHINESE,
        "中文" to LyricLanguage.CHINESE,
        "简中" to LyricLanguage.CHINESE,
        "繁中" to LyricLanguage.CHINESE,
        "汉化" to LyricLanguage.CHINESE,
        "翻译" to LyricLanguage.CHINESE,
        "譯" to LyricLanguage.CHINESE,
        "译文" to LyricLanguage.CHINESE,
        // English
        "en" to LyricLanguage.ENGLISH,
        "eng" to LyricLanguage.ENGLISH,
        "english" to LyricLanguage.ENGLISH,
        "英" to LyricLanguage.ENGLISH,
        "英文" to LyricLanguage.ENGLISH,
        "英语" to LyricLanguage.ENGLISH,
    )

private val TAG_SEPARATORS = charArrayOf('.', '_', '-', ' ')
private val OPEN_BRACKETS = setOf('(', '[', '（', '【')

/**
 * Match all sidecar lyric/subtitle files in the same directory for [audioFileName].
 * Supports exact stem/compound matches (e.g. `Track1.srt`, `Track1.wav.lrc`) and explicit
 * language-tagged suffixes (e.g. `Track1.ja.srt`, `Track1_中文.lrc`, `Track1(日文).srt`),
 * while strictly avoiding prefix collisions like `Track 1.wav` matching `Track 10.lrc`.
 */
fun matchSidecarLyricFiles(
    audioFileName: String,
    dirFileNames: Collection<String>,
    maxFiles: Int = 4,
): List<MatchedLyricFile> {
    if (audioFileName.isBlank() || dirFileNames.isEmpty() || maxFiles <= 0) return emptyList()

    val fullNameLower = audioFileName.lowercase(Locale.ROOT)
    val dotIdx = fullNameLower.lastIndexOf('.')
    val stemLower = if (dotIdx > 0) fullNameLower.substring(0, dotIdx) else fullNameLower

    val matches = mutableListOf<MatchedLyricFile>()
    for (candidate in dirFileNames) {
        val extDot = candidate.lastIndexOf('.')
        if (extDot <= 0 || extDot >= candidate.length - 1) continue
        val ext = candidate.substring(extDot + 1).lowercase(Locale.ROOT)
        if (ext !in LYRIC_EXT_SET) continue

        val baseLower = candidate.substring(0, extDot).lowercase(Locale.ROOT)
        val matched =
            matchBaseName(baseLower, fullNameLower, stemLower, candidate, ext) ?: continue
        matches.add(matched)
    }

    return matches
        .distinctBy { it.fileName.lowercase(Locale.ROOT) }
        .sortedWith(compareBy<MatchedLyricFile> { it.priority }.thenBy { it.fileName.lowercase(Locale.ROOT) })
        .take(maxFiles)
}

private fun matchBaseName(
    baseLower: String,
    fullNameLower: String,
    stemLower: String,
    rawFileName: String,
    ext: String,
): MatchedLyricFile? {
    val extOrder = LYRIC_EXTS.indexOf(ext).let { if (it >= 0) it else LYRIC_EXTS.size }

    if (baseLower == fullNameLower) {
        return MatchedLyricFile(
            fileName = rawFileName,
            ext = ext,
            languageHint = LyricLanguage.UNKNOWN,
            isCompoundMatch = true,
            priority = extOrder,
        )
    }

    if (baseLower == stemLower) {
        return MatchedLyricFile(
            fileName = rawFileName,
            ext = ext,
            languageHint = LyricLanguage.UNKNOWN,
            isCompoundMatch = false,
            priority = 10 + extOrder,
        )
    }

    val compoundSuffix =
        if (fullNameLower != stemLower && baseLower.startsWith(fullNameLower)) {
            baseLower.substring(fullNameLower.length)
        } else null
    if (compoundSuffix != null) {
        val lang = parseLanguageTagSuffix(compoundSuffix)
        if (lang != null) {
            return MatchedLyricFile(
                fileName = rawFileName,
                ext = ext,
                languageHint = lang,
                isCompoundMatch = true,
                priority = 20 + extOrder,
            )
        }
    }

    val stemSuffix =
        if (baseLower.startsWith(stemLower)) {
            baseLower.substring(stemLower.length)
        } else null
    if (stemSuffix != null) {
        val lang = parseLanguageTagSuffix(stemSuffix)
        if (lang != null) {
            return MatchedLyricFile(
                fileName = rawFileName,
                ext = ext,
                languageHint = lang,
                isCompoundMatch = false,
                priority = 30 + extOrder,
            )
        }
    }

    return null
}

private fun parseLanguageTagSuffix(rawSuffix: String): LyricLanguage? {
    if (rawSuffix.isEmpty()) return null
    val first = rawSuffix[0]
    if (first !in TAG_SEPARATORS && first !in OPEN_BRACKETS) return null

    var token = rawSuffix.trimStart(*TAG_SEPARATORS).trimEnd(*TAG_SEPARATORS)
    if (token.isEmpty()) return null

    val stripped =
        when {
            token.startsWith("(") && token.endsWith(")") -> token.substring(1, token.length - 1)
            token.startsWith("[") && token.endsWith("]") -> token.substring(1, token.length - 1)
            token.startsWith("（") && token.endsWith("）") -> token.substring(1, token.length - 1)
            token.startsWith("【") && token.endsWith("】") -> token.substring(1, token.length - 1)
            else -> token
        }
    token = stripped.trim()
    if (token.isEmpty()) return null

    return LANGUAGE_TAG_MAP[token]
}

object LyricLanguageDetector {
    fun detect(fileNameHint: LyricLanguage, lines: List<LyricLine>): LyricLanguage {
        if (fileNameHint != LyricLanguage.UNKNOWN) return fileNameHint

        var kanaCount = 0
        var hanCount = 0
        var latinCount = 0

        val sampleSize = minOf(lines.size, 80)
        for (i in 0 until sampleSize) {
            val text = lines[i].text
            for (ch in text) {
                val code = ch.code
                when {
                    code in 0x3040..0x309F -> kanaCount++ // Hiragana
                    code in 0x30A0..0x30FF && code != 0x30FB && code != 0x30FC -> kanaCount++ // Katakana (excl. middle dot / prolonged)
                    code in 0x4E00..0x9FFF -> hanCount++ // CJK Unified Ideographs
                    (code in 'a'.code..'z'.code) || (code in 'A'.code..'Z'.code) -> latinCount++
                }
            }
        }

        val cjkTotal = (kanaCount + hanCount).coerceAtLeast(1)
        return when {
            kanaCount >= 3 && kanaCount.toFloat() / cjkTotal >= 0.05f -> LyricLanguage.JAPANESE
            hanCount >= 3 && hanCount >= latinCount -> LyricLanguage.CHINESE
            latinCount >= 10 -> LyricLanguage.ENGLISH
            else -> LyricLanguage.UNKNOWN
        }
    }
}

/**
 * Decode lyric file bytes with BOM detection, strict UTF-8 validation, and Shift-JIS / GB18030
 * fallback for legacy Japanese/Chinese subtitle files.
 */
fun decodeLyricBytes(
    bytes: ByteArray,
    languageHint: LyricLanguage = LyricLanguage.UNKNOWN,
): String {
    if (bytes.isEmpty()) return ""

    // UTF-8 BOM
    if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() &&
        bytes[1] == 0xBB.toByte() &&
        bytes[2] == 0xBF.toByte()
    ) {
        return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
    }

    // UTF-16LE BOM
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
    }

    // UTF-16BE BOM
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
    }

    // Try strict UTF-8 first
    try {
        val decoder =
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: Exception) {
        // Fall through to legacy CJK encodings
    }

    val shiftJis = runCatching { Charset.forName("Shift_JIS") }.getOrNull()
    val gb18030 = runCatching { Charset.forName("GB18030") }.getOrNull()

    val candidates =
        when (languageHint) {
            LyricLanguage.JAPANESE -> listOfNotNull(shiftJis, gb18030)
            LyricLanguage.CHINESE -> listOfNotNull(gb18030, shiftJis)
            else -> listOfNotNull(shiftJis, gb18030)
        }

    var bestText: String? = null
    var bestScore = Int.MIN_VALUE
    for (charset in candidates) {
        val decoded =
            runCatching {
                    charset
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString()
                }
                .getOrNull() ?: continue

        var replacementCount = 0
        var cjkOrKanaCount = 0
        for (ch in decoded) {
            if (ch == '\uFFFD') {
                replacementCount++
            } else {
                val c = ch.code
                if (c in 0x3040..0x30FF || c in 0x4E00..0x9FFF) {
                    cjkOrKanaCount++
                }
            }
        }
        val score = cjkOrKanaCount * 2 - replacementCount * 20
        if (score > bestScore) {
            bestScore = score
            bestText = decoded
        }
    }

    return bestText ?: String(bytes, StandardCharsets.UTF_8)
}

/** Merges a primary lyric track and a secondary translation track along their timelines. */
object LyricMerger {
    private const val TOLERANCE_MS = 1200L
    private const val MAX_INTERVAL_HEAD_MS = 1500L

    fun merge(primary: Lyric, secondary: Lyric): Lyric {
        val priLines = primary.lines.filter { it.text.isNotBlank() }
        val secLines = secondary.lines.filter { it.text.isNotBlank() }

        if (priLines.isEmpty()) return Lyric(secLines)
        if (secLines.isEmpty()) return Lyric(priLines)

        // Untimed static scripts
        if (priLines.all { it.timeMs == 0L } && secLines.all { it.timeMs == 0L }) {
            return if (priLines.size == secLines.size) {
                Lyric(
                    priLines.indices.map { i ->
                        priLines[i].copy(translation = secLines[i].text.trim())
                    }
                )
            } else {
                Lyric(priLines + secLines)
            }
        }

        val attachedTranslations = Array(priLines.size) { mutableListOf<String>() }
        val orphanSecondaryLines = mutableListOf<LyricLine>()

        for (secLine in secLines) {
            val tSec = secLine.timeMs
            val secText = secLine.text.trim()
            val bestIdx = findBestPrimaryIndex(priLines, tSec)
            if (bestIdx >= 0) {
                val bucket = attachedTranslations[bestIdx]
                if (!bucket.contains(secText)) {
                    bucket.add(secText)
                }
            } else {
                orphanSecondaryLines.add(
                    LyricLine(
                        timeMs = tSec,
                        text = secText,
                        translation = null,
                        endTimeMs = secLine.endTimeMs,
                    )
                )
            }
        }

        val merged = ArrayList<LyricLine>(priLines.size + orphanSecondaryLines.size)
        for (i in priLines.indices) {
            val pri = priLines[i]
            val trans = attachedTranslations[i].joinToString("\n").ifBlank { pri.translation }
            merged.add(pri.copy(translation = trans))
        }
        merged.addAll(orphanSecondaryLines)
        return Lyric(merged.sortedBy { it.timeMs })
    }

    private fun findBestPrimaryIndex(priLines: List<LyricLine>, tSec: Long): Int {
        // Binary search for the insertion point where priLines[idx].timeMs >= tSec
        var low = 0
        var high = priLines.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val tMid = priLines[mid].timeMs
            when {
                tMid < tSec -> low = mid + 1
                tMid > tSec -> high = mid - 1
                else -> return mid
            }
        }
        // Now high < low: high is the last index <= tSec, low is the first index > tSec
        val leftIdx = high.takeIf { it >= 0 }
        val rightIdx = low.takeIf { it < priLines.size }

        val leftDist = leftIdx?.let { abs(tSec - priLines[it].timeMs) } ?: Long.MAX_VALUE
        val rightDist = rightIdx?.let { abs(priLines[it].timeMs - tSec) } ?: Long.MAX_VALUE

        val (nearestIdx, minDist) =
            if (leftDist <= rightDist) {
                (leftIdx ?: -1) to leftDist
            } else {
                (rightIdx ?: -1) to rightDist
            }

        if (nearestIdx >= 0 && minDist <= TOLERANCE_MS) {
            return nearestIdx
        }

        // Fallback: if tSec falls inside the first half of an interval [leftIdx, rightIdx]
        if (leftIdx != null && rightIdx != null) {
            val interval = priLines[rightIdx].timeMs - priLines[leftIdx].timeMs
            val offsetFromLeft = tSec - priLines[leftIdx].timeMs
            if (offsetFromLeft in 0L..minOf(MAX_INTERVAL_HEAD_MS, interval / 2)) {
                return leftIdx
            }
        }

        return -1
    }
}
