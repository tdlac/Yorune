/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LocalSubtitleStore.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ai

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject
import org.oxycblt.auxio.playback.lyrics.LyricLanguage
import org.oxycblt.auxio.playback.lyrics.LyricLanguageDetector
import org.oxycblt.auxio.playback.lyrics.LyricTrack
import org.oxycblt.auxio.playback.lyrics.parseLyricBody
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/** App 私有字幕库的单曲元信息。 */
data class LocalSubtitleMeta(
    val songName: String = "",
    val sourceKind: String = "",
    val sourceExt: String = "",
    val sourceLang: String = "",
    val hasSource: Boolean = false,
    val hasTranslation: Boolean = false,
    val translationModel: String = "",
    val offsetMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

data class LocalSubtitleStats(
    val songCount: Int,
    val totalBytes: Long,
)

data class RawSubtitleFile(
    val content: String,
    val ext: String,
    val fileName: String,
)

/**
 * App 内私有持久化字幕库（位于 `filesDir/subtitles/`，与会被 LRU 淘汰的 `lyrics_cache/` 完全隔离）。
 *
 * - 通义听悟生成的日文 `.srt` 仅存于此，不污染音乐目录；
 * - 云端曲目触发翻译时，将远端 `.lrc/.srt/.vtt` 下载落盘一份原文副本于此；
 * - AI 翻译产出的中文译文轨统一落盘于此，仅本 App 可见，并随 [org.oxycblt.auxio.util.Backup] 一同备份恢复。
 */
@Singleton
class LocalSubtitleStore @Inject constructor(@ApplicationContext context: Context) {

    private val rootDir = File(context.filesDir, DIR_NAME)
    private val lock = Any()

    /** 为本地/云端曲目生成稳定不随 Token/fileId 漂移的目录键（32 位十六进制 SHA-256）。 */
    fun stableKey(song: Song): String {
        val uriStr = song.uri.toString()
        val raw =
            if (ZipUrl.isZipUrl(uriStr)) {
                val rootArchive = ZipUrl.extractRootArchiveUrl(uriStr)
                val nestedPath = ZipUrl.extractFullNestedPath(uriStr)?.trim('/').orEmpty()
                if (!rootArchive.isNullOrBlank() && nestedPath.isNotEmpty()) {
                    "zip|${stableRawUriKey(rootArchive, null, null)}|$nestedPath"
                } else {
                    "uri|$uriStr"
                }
            } else {
                stableRawUriKey(uriStr, song.uri.scheme, song.uri.path)
            }
        return sha256Hex(raw).take(32)
    }

    private fun stableRawUriKey(uriStr: String, scheme: String?, path: String?): String =
        when {
            Cloud139Url.isCloud139Url(uriStr) ->
                "cloud139|${Cloud139Url.extractRelativePath(uriStr).trim('/')}"
            QuarkUrl.isQuarkUrl(uriStr) ->
                "quark|${QuarkUrl.extractRelativePath(uriStr).trim('/')}"
            SmbUrl.isSmbUrl(uriStr) ->
                "smb|${SmbUrl.extractShare(uriStr).orEmpty()}|${SmbUrl.extractRelativePath(uriStr).trim('/')}"
            uriStr.startsWith("http://", ignoreCase = true) ||
                uriStr.startsWith("https://", ignoreCase = true) ->
                "http|${uriStr.substringBefore('?')}"
            scheme == "file" && !path.isNullOrBlank() -> "local|$path"
            else -> "uri|$uriStr"
        }

    fun getMeta(song: Song): LocalSubtitleMeta? {
        val dir = songDir(stableKey(song))
        synchronized(lock) {
            if (!dir.isDirectory) return null
            return readMetaLocked(dir)
        }
    }

    fun readTracks(song: Song): List<LyricTrack> {
        val key = stableKey(song)
        val dir = songDir(key)
        synchronized(lock) {
            if (!dir.isDirectory) return emptyList()
            val meta = readMetaLocked(dir)
            val tracks = mutableListOf<LyricTrack>()

            val sourceFile = findSourceFileLocked(dir, meta?.sourceExt)
            if (sourceFile != null && sourceFile.length() > 0) {
                val ext = sourceFile.extension.lowercase().ifBlank { "srt" }
                val raw = runCatching { sourceFile.readText(StandardCharsets.UTF_8) }.getOrNull()
                if (!raw.isNullOrBlank()) {
                    val parsed = parseLyricBody(raw, ext)
                    if (parsed.isNotEmpty) {
                        val hint =
                            when (meta?.sourceLang?.lowercase()) {
                                "ja", "jp" -> LyricLanguage.JAPANESE
                                "zh", "cn" -> LyricLanguage.CHINESE
                                "en" -> LyricLanguage.ENGLISH
                                else -> LyricLanguage.UNKNOWN
                            }
                        val lang = LyricLanguageDetector.detect(hint, parsed.lines)
                        val labelName =
                            when (meta?.sourceKind) {
                                SOURCE_KIND_TINGWU -> "通义听悟.$ext"
                                SOURCE_KIND_CLOUD_COPY -> "云端原文.$ext"
                                SOURCE_KIND_SPLIT -> "重切分.$ext"
                                else -> "App原文.$ext"
                            }
                        tracks.add(
                            LyricTrack(
                                id = TRACK_ID_SOURCE,
                                fileName = labelName,
                                ext = ext,
                                language = lang,
                                lyric = parsed,
                            )
                        )
                    }
                }
            }

            val transFile = File(dir, TRANSLATED_FILE_NAME)
            if (transFile.isFile && transFile.length() > 0) {
                val raw = runCatching { transFile.readText(StandardCharsets.UTF_8) }.getOrNull()
                if (!raw.isNullOrBlank()) {
                    val parsed = parseLyricBody(raw, "srt")
                    if (parsed.isNotEmpty) {
                        val lang = LyricLanguageDetector.detect(LyricLanguage.CHINESE, parsed.lines)
                        tracks.add(
                            LyricTrack(
                                id = TRACK_ID_TRANSLATION,
                                fileName = "AI 译文.srt",
                                ext = "srt",
                                language = lang,
                                lyric = parsed,
                            )
                        )
                    }
                }
            }

            return tracks
        }
    }

    fun readSourceRaw(song: Song): RawSubtitleFile? {
        val dir = songDir(stableKey(song))
        synchronized(lock) {
            if (!dir.isDirectory) return null
            val meta = readMetaLocked(dir)
            val file = findSourceFileLocked(dir, meta?.sourceExt) ?: return null
            val content = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return null
            if (content.isBlank()) return null
            return RawSubtitleFile(
                content = content,
                ext = file.extension.lowercase().ifBlank { "srt" },
                fileName = file.name,
            )
        }
    }

    fun saveSource(
        song: Song,
        ext: String,
        content: String,
        sourceKind: String,
        sourceLang: String = "ja",
    ) {
        val rawExt = ext.lowercase().trimStart('.')
        val normExt = if (rawExt in SUPPORTED_EXTS) rawExt else "srt"
        val dir = songDir(stableKey(song))
        synchronized(lock) {
            if (!dir.exists()) dir.mkdirs()
            // 清理可能不同后缀的旧原文
            for (oldExt in SUPPORTED_EXTS) {
                if (oldExt != normExt) {
                    File(dir, "source.$oldExt").delete()
                }
            }
            atomicWriteText(File(dir, "source.$normExt"), content)
            val old = readMetaLocked(dir) ?: LocalSubtitleMeta()
            val updated =
                old.copy(
                    songName = song.name.raw ?: old.songName,
                    sourceKind = sourceKind,
                    sourceExt = normExt,
                    sourceLang = sourceLang,
                    hasSource = true,
                    updatedAtMs = System.currentTimeMillis(),
                )
            writeMetaLocked(dir, updated)
        }
    }

    fun saveTranslation(song: Song, srtContent: String, model: String) {
        val dir = songDir(stableKey(song))
        synchronized(lock) {
            if (!dir.exists()) dir.mkdirs()
            atomicWriteText(File(dir, TRANSLATED_FILE_NAME), srtContent)
            val old = readMetaLocked(dir) ?: LocalSubtitleMeta()
            val updated =
                old.copy(
                    songName = song.name.raw ?: old.songName,
                    hasTranslation = true,
                    translationModel = model,
                    updatedAtMs = System.currentTimeMillis(),
                )
            writeMetaLocked(dir, updated)
        }
    }

    fun getOffsetMs(song: Song): Long = getMeta(song)?.offsetMs ?: 0L

    fun setOffsetMs(song: Song, offsetMs: Long) {
        val dir = songDir(stableKey(song))
        synchronized(lock) {
            val old = readMetaLocked(dir)
            if (offsetMs == 0L && (old == null || (!old.hasSource && !old.hasTranslation))) {
                // 既无私有字幕又归零偏移时，无需保留空目录
                dir.deleteRecursively()
                return
            }
            if (!dir.exists()) dir.mkdirs()
            val base = old ?: LocalSubtitleMeta(songName = song.name.raw.orEmpty())
            writeMetaLocked(
                dir,
                base.copy(
                    songName = song.name.raw ?: base.songName,
                    offsetMs = offsetMs,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    fun deleteSong(song: Song): Boolean {
        val dir = songDir(stableKey(song))
        synchronized(lock) {
            return dir.deleteRecursively()
        }
    }

    fun stats(): LocalSubtitleStats {
        synchronized(lock) {
            if (!rootDir.isDirectory) return LocalSubtitleStats(0, 0L)
            var count = 0
            var bytes = 0L
            rootDir.listFiles()?.forEach { sub ->
                if (!sub.isDirectory) return@forEach
                val files = sub.listFiles() ?: return@forEach
                val hasData =
                    files.any {
                        it.isFile &&
                            (it.name.startsWith("source.") || it.name == TRANSLATED_FILE_NAME)
                    }
                if (hasData) {
                    count++
                    bytes += files.filter { it.isFile }.sumOf { it.length() }
                }
            }
            return LocalSubtitleStats(count, bytes)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            if (rootDir.exists()) {
                rootDir.deleteRecursively()
            }
        }
    }

    /** 供 [org.oxycblt.auxio.util.Backup] 打包导出，返回 `(相对路径, 文件)` 列表。 */
    fun allBackupFiles(): List<Pair<String, File>> {
        synchronized(lock) {
            if (!rootDir.isDirectory) return emptyList()
            val result = mutableListOf<Pair<String, File>>()
            rootDir.listFiles()?.forEach { sub ->
                if (!sub.isDirectory) return@forEach
                if (!KEY_REGEX.matches(sub.name)) return@forEach
                sub.listFiles()?.forEach { f ->
                    if (f.isFile && f.length() > 0 && isAllowedFileName(f.name)) {
                        result.add("${sub.name}/${f.name}" to f)
                    }
                }
            }
            return result
        }
    }

    /** 供 [org.oxycblt.auxio.util.Backup] 恢复单个条目。 */
    fun restoreBackupFile(relativePath: String, bytes: ByteArray): Boolean {
        val parts = relativePath.split('/')
        if (parts.size != 2) return false
        val key = parts[0]
        val fileName = parts[1]
        if (!KEY_REGEX.matches(key) || !isAllowedFileName(fileName)) return false
        synchronized(lock) {
            val dir = songDir(key)
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, fileName)
            val tmp = File(dir, "$fileName.tmp")
            return try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                true
            } catch (e: Throwable) {
                L.w(e, "Failed to restore subtitle file: $relativePath")
                tmp.delete()
                false
            }
        }
    }

    private fun songDir(key: String): File = File(rootDir, key)

    private fun findSourceFileLocked(dir: File, preferredExt: String?): File? {
        if (!preferredExt.isNullOrBlank()) {
            val f = File(dir, "source.${preferredExt.lowercase()}")
            if (f.isFile) return f
        }
        for (ext in SUPPORTED_EXTS) {
            val f = File(dir, "source.$ext")
            if (f.isFile) return f
        }
        return null
    }

    private fun readMetaLocked(dir: File): LocalSubtitleMeta? {
        val metaFile = File(dir, META_FILE_NAME)
        val hasTrans = File(dir, TRANSLATED_FILE_NAME).let { it.isFile && it.length() > 0 }
        val srcFile = findSourceFileLocked(dir, null)
        val hasSrc = srcFile != null && srcFile.length() > 0
        if (!metaFile.isFile) {
            if (!hasSrc && !hasTrans) return null
            return LocalSubtitleMeta(
                sourceExt = srcFile?.extension?.lowercase().orEmpty(),
                hasSource = hasSrc,
                hasTranslation = hasTrans,
            )
        }
        return runCatching {
                val obj = JSONObject(metaFile.readText(StandardCharsets.UTF_8))
                val offset = obj.optLong("offsetMs", 0L)
                if (!hasSrc && !hasTrans && offset == 0L) return null
                LocalSubtitleMeta(
                    songName = obj.optString("songName"),
                    sourceKind = obj.optString("sourceKind"),
                    sourceExt = obj.optString("sourceExt").ifBlank { srcFile?.extension?.lowercase().orEmpty() },
                    sourceLang = obj.optString("sourceLang"),
                    hasSource = hasSrc,
                    hasTranslation = hasTrans,
                    translationModel = obj.optString("translationModel"),
                    offsetMs = offset,
                    updatedAtMs = obj.optLong("updatedAtMs", 0L),
                )
            }
            .getOrElse {
                if (!hasSrc && !hasTrans) null
                else LocalSubtitleMeta(hasSource = hasSrc, hasTranslation = hasTrans)
            }
    }

    private fun writeMetaLocked(dir: File, meta: LocalSubtitleMeta) {
        val obj =
            JSONObject()
                .put("songName", meta.songName)
                .put("sourceKind", meta.sourceKind)
                .put("sourceExt", meta.sourceExt)
                .put("sourceLang", meta.sourceLang)
                .put("hasSource", meta.hasSource)
                .put("hasTranslation", meta.hasTranslation)
                .put("translationModel", meta.translationModel)
                .put("offsetMs", meta.offsetMs)
                .put("updatedAtMs", meta.updatedAtMs)
        atomicWriteText(File(dir, META_FILE_NAME), obj.toString())
    }

    private fun atomicWriteText(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(content, StandardCharsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    private fun isAllowedFileName(name: String): Boolean =
        name == META_FILE_NAME ||
            name == TRANSLATED_FILE_NAME ||
            SUPPORTED_EXTS.any { name == "source.$it" }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val DIR_NAME = "subtitles"
        const val TRACK_ID_SOURCE = "local_ai_source"
        const val TRACK_ID_TRANSLATION = "local_ai_translation"
        const val SOURCE_KIND_TINGWU = "tingwu"
        const val SOURCE_KIND_CLOUD_COPY = "cloud_copy"
        const val SOURCE_KIND_LOCAL_COPY = "local_copy"
        const val SOURCE_KIND_SPLIT = "split"

        private const val META_FILE_NAME = "meta.json"
        private const val TRANSLATED_FILE_NAME = "translated.zh.srt"
        private val SUPPORTED_EXTS = listOf("srt", "lrc", "vtt", "txt")
        private val KEY_REGEX = Regex("^[0-9a-f]{32}$")
    }
}
