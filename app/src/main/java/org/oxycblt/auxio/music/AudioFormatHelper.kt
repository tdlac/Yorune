/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioFormatHelper.kt is part of Auxio.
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
 
package org.oxycblt.auxio.music

import java.util.Locale
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.Format

/** 统一音频格式解析与精简格式化工具类。 拒绝冗长中文描述，规范化输出短小精致的纯大写标签（如 FLAC、MP3、AAC、M4A、OGG、WAV、OPUS）。 */
object AudioFormatHelper {

    /** 将 Format、MIME 类型、扩展名或系统描述统一格式化为纯大写简称。 */
    fun formatShortName(
        format: Format?,
        mimeType: String? = null,
        extensionOrPath: String? = null,
    ): String {
        // 1. 优先分析 Format 类型
        if (format != null) {
            when (format) {
                is Format.FLAC -> return "FLAC"
                is Format.MPEG3 -> return "MP3"
                is Format.AAC -> return "AAC"
                is Format.ALAC -> return "ALAC"
                is Format.Opus -> return "OPUS"
                is Format.Vorbis -> return "OGG"
                is Format.Wav -> return "WAV"
                is Format.MPEG4 -> {
                    val inner = format.containing
                    return if (inner != null) formatShortName(inner) else "M4A"
                }
                is Format.Ogg -> {
                    val inner = format.containing
                    return if (inner != null) formatShortName(inner) else "OGG"
                }
                is Format.Unknown -> {
                    val ext = format.extension
                    if (!ext.isNullOrBlank()) {
                        return cleanExtension(ext)
                    }
                }
            }
        }

        // 2. 分析 MIME 类型
        if (!mimeType.isNullOrBlank()) {
            val mimeLower = mimeType.lowercase(Locale.US)
            when {
                mimeLower.contains("flac") -> return "FLAC"
                mimeLower.contains("mp3") || mimeLower.contains("mpeg") -> return "MP3"
                mimeLower.contains("aac") -> return "AAC"
                mimeLower.contains("alac") -> return "ALAC"
                mimeLower.contains("opus") -> return "OPUS"
                mimeLower.contains("ogg") || mimeLower.contains("vorbis") -> return "OGG"
                mimeLower.contains("wav") || mimeLower.contains("wave") -> return "WAV"
                mimeLower.contains("mp4") || mimeLower.contains("m4a") -> return "M4A"
            }
        }

        // 3. 从扩展名或路径推断
        if (!extensionOrPath.isNullOrBlank()) {
            val clean = cleanExtension(extensionOrPath)
            if (clean.isNotBlank()) {
                return clean
            }
        }

        return "UNKNOWN"
    }

    /** 根据 Song 实体获取音频格式的纯大写简称。 */
    fun formatShortName(song: Song): String {
        val webDavSong = song as? WebDavSong
        val webDavAudioFormat = webDavSong?.audioFormat
        if (!webDavAudioFormat.isNullOrBlank()) {
            val shortName = cleanExtension(webDavAudioFormat)
            if (shortName.isNotBlank() && shortName != "UNKNOWN") {
                return shortName
            }
        }

        val pathStr = runCatching { song.path.toString() }.getOrNull()
        return formatShortName(song.format, extensionOrPath = pathStr)
    }

    /** 将常见后缀或带括号的格式字符串清洗为纯大写简称。 */
    fun cleanExtension(text: String): String {
        val trimmed = text.trim()
        val ext =
            if (trimmed.contains('.')) {
                trimmed.substringAfterLast('.')
            } else {
                trimmed
            }

        // 处理带括号的格式如 "免费无损音频编码 (FLAC)"
        val bracketMatch = Regex("""\(([^)]+)\)""").find(ext)
        if (bracketMatch != null) {
            val candidate = bracketMatch.groupValues[1].trim().uppercase(Locale.US)
            if (isValidFormat(candidate)) {
                return candidate
            }
        }

        val upper = ext.uppercase(Locale.US).trim()
        return when {
            upper.contains("FLAC") -> "FLAC"
            upper.contains("MP3") -> "MP3"
            upper.contains("AAC") -> "AAC"
            upper.contains("ALAC") -> "ALAC"
            upper.contains("OPUS") -> "OPUS"
            upper.contains("OGG") || upper.contains("VORBIS") -> "OGG"
            upper.contains("WAV") -> "WAV"
            upper.contains("M4A") || upper.contains("MP4") -> "M4A"
            upper.length in 2..5 && upper.all { it.isLetterOrDigit() } -> upper
            else -> "UNKNOWN"
        }
    }

    private fun isValidFormat(candidate: String): Boolean {
        return candidate in
            listOf("FLAC", "MP3", "AAC", "ALAC", "OGG", "WAV", "OPUS", "M4A", "APE", "DSD", "DSF")
    }

    /** 格式化规格字符串，例如：`FLAC · 836 kbps · 48.0 kHz` */
    fun formatAudioSpec(song: Song): String = formatAudioSpecTiers(song).firstOrNull().orEmpty()

    /**
     * 按完整度从高到低返回规格候选（例如：`FLAC · 1249 kbps · 48.0 kHz` -> `FLAC · 1249 kbps` -> `FLAC`），
     * 供窄空间下自动逐级缩略，避免被生硬截断。
     */
    fun formatAudioSpecTiers(song: Song): List<String> {
        val formatStr = formatShortName(song)
        val kbps = song.bitrateKbps
        val hz = song.sampleRateHz
        val specTokens = mutableListOf<String>()

        if (formatStr.isNotBlank() && formatStr != "UNKNOWN") {
            specTokens.add(formatStr)
        }
        if (kbps > 0) {
            specTokens.add("$kbps kbps")
        }
        if (hz > 0) {
            specTokens.add(String.format(Locale.US, "%.1f kHz", hz / 1000f))
        }
        if (specTokens.isEmpty()) return emptyList()
        return (specTokens.size downTo 1).map { count ->
            specTokens.take(count).joinToString(" · ")
        }
    }
}
