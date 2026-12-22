/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricDiskCache.kt is part of Auxio.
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

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import timber.log.Timber as L

/**
 * 远端歌曲多轨歌词的本地磁盘 LRU 缓存。
 *
 * 按歌曲 URI 的 SHA-256 哈希分文件存储，避免冷启动或切歌时重复列目录和下载字幕文件。
 */
internal class LyricDiskCache(
    private val cacheDir: File,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxFileCount: Int = DEFAULT_MAX_FILE_COUNT,
) {
    private val lock = Any()

    fun read(uri: String): LyricBundle? {
        if (uri.isBlank()) return null
        val file = fileFor(uri)
        synchronized(lock) {
            if (!file.exists() || !file.isFile) return null
            return try {
                val bundle =
                    DataInputStream(BufferedInputStream(FileInputStream(file))).use { inp ->
                        deserialize(inp)
                    }
                if (bundle == null || bundle.isEmpty) {
                    file.delete()
                    null
                } else {
                    file.setLastModified(System.currentTimeMillis())
                    bundle
                }
            } catch (e: Throwable) {
                L.w(e, "Corrupted lyric disk cache entry, deleting: ${file.name}")
                file.delete()
                null
            }
        }
    }

    fun write(uri: String, bundle: LyricBundle) {
        if (uri.isBlank() || bundle.isEmpty) return
        val file = fileFor(uri)
        val tmpFile = File(cacheDir, "${file.name}.tmp")
        synchronized(lock) {
            try {
                if (!cacheDir.exists()) {
                    cacheDir.mkdirs()
                }
                DataOutputStream(BufferedOutputStream(FileOutputStream(tmpFile))).use { out ->
                    serialize(out, bundle)
                }
                if (!tmpFile.renameTo(file)) {
                    tmpFile.copyTo(file, overwrite = true)
                    tmpFile.delete()
                }
                evictIfNeededLocked()
            } catch (e: Throwable) {
                L.w(e, "Failed to write lyric disk cache entry: ${file.name}")
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            if (!cacheDir.exists()) return
            cacheDir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun evictIfNeededLocked() {
        val files =
            cacheDir.listFiles { f -> f.isFile && f.name.endsWith(CACHE_EXT) } ?: return
        var totalBytes = 0L
        for (f in files) {
            totalBytes += f.length()
        }
        var count = files.size
        if (totalBytes <= maxTotalBytes && count <= maxFileCount) return

        val targetBytes = (maxTotalBytes * EVICT_TARGET_RATIO).toLong()
        val targetCount = (maxFileCount * EVICT_TARGET_RATIO).toInt().coerceAtLeast(1)
        val sorted = files.sortedBy { it.lastModified() }
        for (f in sorted) {
            if (totalBytes <= targetBytes && count <= targetCount) break
            val len = f.length()
            if (f.delete()) {
                totalBytes -= len
                count--
            }
        }
    }

    private fun fileFor(uri: String): File = File(cacheDir, "${sha256Hex(uri)}$CACHE_EXT")

    private fun serialize(out: DataOutputStream, bundle: LyricBundle) {
        out.writeInt(MAGIC)
        out.writeInt(FORMAT_VERSION)
        out.writeInt(bundle.tracks.size)
        for (track in bundle.tracks) {
            writeString(out, track.id)
            writeNullableString(out, track.fileName)
            writeString(out, track.ext)
            writeString(out, track.language.name)
            out.writeInt(track.lyric.lines.size)
            for (line in track.lyric.lines) {
                out.writeLong(line.timeMs)
                writeString(out, line.text)
                writeNullableString(out, line.translation)
                out.writeLong(line.endTimeMs ?: -1L)
            }
        }
    }

    private fun deserialize(inp: DataInputStream): LyricBundle? {
        if (inp.readInt() != MAGIC) return null
        val version = inp.readInt()
        if (version != 1 && version != FORMAT_VERSION) return null
        val trackCount = inp.readInt()
        if (trackCount !in 1..MAX_TRACKS) return null
        val tracks = ArrayList<LyricTrack>(trackCount)
        repeat(trackCount) {
            val id = readString(inp)
            val fileName = readNullableString(inp)
            val ext = readString(inp)
            val langName = readString(inp)
            val language =
                runCatching { LyricLanguage.valueOf(langName) }
                    .getOrDefault(LyricLanguage.UNKNOWN)
            val lineCount = inp.readInt()
            if (lineCount !in 0..MAX_LINES) throw IOException("Invalid lineCount=$lineCount")
            val lines = ArrayList<LyricLine>(lineCount)
            repeat(lineCount) {
                val timeMs = inp.readLong()
                val text = readString(inp)
                val translation = readNullableString(inp)
                val endTimeMs =
                    if (version >= 2) {
                        val rawEnd = inp.readLong()
                        rawEnd.takeIf { it > timeMs }
                    } else {
                        null
                    }
                lines.add(
                    LyricLine(
                        timeMs = timeMs,
                        text = text,
                        translation = translation,
                        endTimeMs = endTimeMs,
                    )
                )
            }
            if (lines.isNotEmpty()) {
                tracks.add(
                    LyricTrack(
                        id = id,
                        fileName = fileName,
                        ext = ext,
                        language = language,
                        lyric = Lyric(lines),
                    )
                )
            }
        }
        return if (tracks.isEmpty()) null else LyricBundle(tracks)
    }

    private fun writeNullableString(out: DataOutputStream, value: String?) {
        if (value == null) {
            out.writeInt(-1)
        } else {
            writeString(out, value)
        }
    }

    private fun readNullableString(inp: DataInputStream): String? {
        val len = inp.readInt()
        if (len < 0) return null
        if (len > MAX_STR_BYTES) throw IOException("String too large: $len")
        val bytes = ByteArray(len)
        inp.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun writeString(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun readString(inp: DataInputStream): String {
        val len = inp.readInt()
        if (len !in 0..MAX_STR_BYTES) throw IOException("Invalid string length: $len")
        val bytes = ByteArray(len)
        inp.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAGIC = 0x59524C43 // "YRLC"
        private const val FORMAT_VERSION = 2
        private const val CACHE_EXT = ".bin"
        private const val MAX_TRACKS = 32
        private const val MAX_LINES = 50_000
        private const val MAX_STR_BYTES = 1024 * 1024
        private const val DEFAULT_MAX_TOTAL_BYTES = 20L * 1024L * 1024L
        private const val DEFAULT_MAX_FILE_COUNT = 1500
        private const val EVICT_TARGET_RATIO = 0.80
    }
}
