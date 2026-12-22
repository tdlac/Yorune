/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * RemoteZipReader.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.zip

import android.content.Context
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl
import timber.log.Timber as L

data class ZipEntryMeta(
    val path: String,
    val isDirectory: Boolean,
    val compressionMethod: Int,
    val actualCompressionMethod: Int,
    val encrypted: Boolean,
    val aesStrength: Int,
    val generalFlags: Int,
    val crc32: Long,
    val modTime: Int,
    val compressedSize: Long,
    val uncompressedSize: Long,
    val localHeaderOffset: Long,
) {
    val fileName: String
        get() = path.trimEnd('/').substringAfterLast('/')

    val parentDir: String
        get() {
            val clean = path.trimEnd('/')
            val idx = clean.lastIndexOf('/')
            return if (idx <= 0) "" else clean.substring(0, idx)
        }

    val isPlainStore: Boolean
        get() = !encrypted && actualCompressionMethod == METHOD_STORE

    companion object {
        const val METHOD_STORE = 0
        const val METHOD_DEFLATE = 8
        const val METHOD_WINZIP_AES = 99
    }
}

data class ZipArchiveIndex(
    val archiveUrl: String,
    val archiveSize: Long,
    val entries: List<ZipEntryMeta>,
    val hasEncryptedEntries: Boolean,
) {
    fun findEntry(path: String): ZipEntryMeta? =
        entries.firstOrNull { it.path == path || it.path.trimEnd('/') == path.trimEnd('/') }

    /** Direct children (subfolders + files) inside [dirPath] ("" = archive root). */
    fun listDirectory(dirPath: String): Pair<List<String>, List<ZipEntryMeta>> {
        val prefix = if (dirPath.isBlank()) "" else dirPath.trim('/') + "/"
        val subDirs = linkedSetOf<String>()
        val files = mutableListOf<ZipEntryMeta>()
        for (entry in entries) {
            val clean = entry.path.trimStart('/')
            if (!clean.startsWith(prefix)) continue
            val rest = clean.removePrefix(prefix)
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                val childDir = rest.substring(0, slash)
                if (childDir.isNotEmpty() && !childDir.equals("__MACOSX", ignoreCase = true)) {
                    subDirs += childDir
                }
            } else if (!entry.isDirectory && !rest.startsWith("._")) {
                files += entry
            }
        }
        return subDirs.sorted() to files.sortedBy { it.fileName.lowercase() }
    }
}

data class OpenedRangeStream(
    val stream: InputStream,
    val closeable: Closeable,
    val contentLength: Long,
)

/**
 * Parses ZIP Central Directory & streams individual entries over HTTP Range / SMB Seek / local File
 * without downloading the whole archive. Supports ZIP64, Shift-JIS/GBK/UTF-8 filenames,
 * STORE zero-copy streaming, DEFLATE on-demand extraction, and ZipCrypto / WinZip AES decryption.
 */
@Singleton
class RemoteZipReader
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val webDavSettings: WebDavSettings,
    private val passwordStore: ZipPasswordStore,
) {
    private val httpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

    private val indexCache = LruCache<String, ZipArchiveIndex>(16)
    private val dataOffsetCache = ConcurrentHashMap<String, Long>()
    private val archiveSizeCache = ConcurrentHashMap<String, Long>()

    init {
        instance = this
    }

    fun getCachedIndex(archiveUrl: String): ZipArchiveIndex? = indexCache.get(archiveUrl)

    fun getSavedPassword(archiveUrl: String): String? = passwordStore.getPassword(archiveUrl)

    fun savePassword(archiveUrl: String, password: String): Boolean =
        passwordStore.savePassword(archiveUrl, password)

    fun removePassword(archiveUrl: String) = passwordStore.removePassword(archiveUrl)

    fun loadIndex(archiveUrl: String, forceRefresh: Boolean = false): ZipArchiveIndex {
        if (!forceRefresh) {
            indexCache.get(archiveUrl)?.let { return it }
        }
        val totalSize = probeArchiveSize(archiveUrl)
        if (totalSize < 22L) {
            throw IOException("无效的 ZIP 压缩包（文件过小）")
        }

        val tailLen = minOf(totalSize, 65_557L)
        val tailOffset = totalSize - tailLen
        val tail = readRangeExact(archiveUrl, tailOffset, tailLen)

        val eocdPos = findEocd(tail)
        if (eocdPos < 0) {
            val headBytes =
                runCatching { readRangeExact(archiveUrl, 0L, minOf(8L, totalSize)) }.getOrNull()
            headBytes?.let { detectUnsupportedArchiveMagic(it) }?.let { throw it }
            throw IOException("未找到 ZIP 中央目录（可能不是标准 ZIP 文件）")
        }

        val bb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        var cdSize = (bb.getInt(eocdPos + 12).toLong() and 0xFFFFFFFFL)
        var cdOffset = (bb.getInt(eocdPos + 16).toLong() and 0xFFFFFFFFL)

        // Check for ZIP64 EOCD Locator right before EOCD (20 bytes)
        if (
            (cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) &&
                eocdPos >= 20 &&
                bb.getInt(eocdPos - 20) == SIG_ZIP64_LOCATOR
        ) {
            val zip64EocdOffset = bb.getLong(eocdPos - 12)
            val z64 = readRangeExact(archiveUrl, zip64EocdOffset, 56L)
            val zbb = ByteBuffer.wrap(z64).order(ByteOrder.LITTLE_ENDIAN)
            if (zbb.getInt(0) == SIG_ZIP64_EOCD) {
                cdSize = zbb.getLong(40)
                cdOffset = zbb.getLong(48)
            }
        }

        if (cdSize <= 0L || cdSize > MAX_CD_BYTES || cdOffset < 0L || cdOffset + cdSize > totalSize) {
            throw IOException("ZIP 中央目录偏移异常")
        }

        val cdBytes = readRangeExact(archiveUrl, cdOffset, cdSize)
        val entries = parseCentralDirectory(cdBytes)
        val hasEncrypted = entries.any { !it.isDirectory && it.encrypted }
        val index = ZipArchiveIndex(archiveUrl, totalSize, entries, hasEncrypted)
        indexCache.put(archiveUrl, index)
        return index
    }

    /** Resolves exact payload byte offset inside [archiveUrl] for [entry] via 30-byte Local Header. */
    fun resolveDataOffset(archiveUrl: String, entry: ZipEntryMeta): Long {
        val cacheKey = "$archiveUrl|${entry.localHeaderOffset}"
        dataOffsetCache[cacheKey]?.let { return it }
        val hdr = readRangeExact(archiveUrl, entry.localHeaderOffset, 30L)
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(0) != SIG_LOCAL_HEADER) {
            throw IOException("ZIP 本地文件头校验失败")
        }
        val nameLen = bb.getShort(26).toInt() and 0xFFFF
        val extraLen = bb.getShort(28).toInt() and 0xFFFF
        val dataOffset = entry.localHeaderOffset + 30L + nameLen + extraLen
        dataOffsetCache[cacheKey] = dataOffset
        return dataOffset
    }

    /** Resolves saved password for [archiveUrl], falling back to enclosing archive passwords if nested. */
    fun resolveSavedPassword(archiveUrl: String): String? {
        var cur: String? = archiveUrl
        var depth = 0
        while (cur != null && depth < 6) {
            passwordStore.getPassword(cur)?.let { return it }
            cur = if (ZipUrl.isZipUrl(cur)) ZipUrl.extractArchiveUrl(cur) else null
            depth++
        }
        return null
    }

    /** Opens a decrypted & decompressed [InputStream] for a single ZIP entry. */
    fun openEntryStream(
        archiveUrl: String,
        entry: ZipEntryMeta,
        password: String? = resolveSavedPassword(archiveUrl),
    ): OpenedRangeStream {
        val dataOffset = resolveDataOffset(archiveUrl, entry)
        val rawOpened = openRangeStream(archiveUrl, dataOffset, entry.compressedSize)
        try {
            var stream: InputStream = rawOpened.stream
            if (entry.encrypted) {
                val pwd =
                    password?.takeIf { it.isNotEmpty() }
                        ?: throw ZipPasswordException("该 ZIP 压缩包已加密，请输入密码")
                stream =
                    if (entry.compressionMethod == ZipEntryMeta.METHOD_WINZIP_AES) {
                        WinZipAesInputStream(stream, pwd, entry.aesStrength, entry.compressedSize)
                    } else {
                        val crcCheckByte = ((entry.crc32 ushr 24) and 0xFFL).toInt()
                        val timeCheckByte = (entry.modTime ushr 8) and 0xFF
                        val primary =
                            if ((entry.generalFlags and 0x08) != 0) timeCheckByte else crcCheckByte
                        val alt =
                            if ((entry.generalFlags and 0x08) != 0) crcCheckByte else timeCheckByte
                        val candidates = zipCryptoPasswordCandidates(pwd)
                        if (candidates.size == 1) {
                            ZipCryptoInputStream(stream, candidates[0], primary, alt)
                        } else {
                            // 仅读取一次 12 字节加密头，按 UTF-8 -> GBK -> MS932 依次校验，零额外网络请求
                            val encHeader = ByteArray(12)
                            var hPos = 0
                            while (hPos < 12) {
                                val n = stream.read(encHeader, hPos, 12 - hPos)
                                if (n < 0) throw IOException("ZIP 加密头不完整")
                                hPos += n
                            }
                            var matched: ZipCryptoInputStream? = null
                            var lastErr: ZipPasswordException? = null
                            for (cand in candidates) {
                                val combined =
                                    java.io.SequenceInputStream(
                                        java.io.ByteArrayInputStream(encHeader),
                                        stream,
                                    )
                                try {
                                    matched = ZipCryptoInputStream(combined, cand, primary, alt)
                                    break
                                } catch (e: ZipPasswordException) {
                                    lastErr = e
                                }
                            }
                            matched ?: throw (lastErr ?: ZipPasswordException("ZIP 密码错误"))
                        }
                    }
            }
            if (entry.actualCompressionMethod == ZipEntryMeta.METHOD_DEFLATE) {
                val inflater = Inflater(true)
                val infStream = InflaterInputStream(stream, inflater, 16 * 1024)
                return OpenedRangeStream(
                    stream = infStream,
                    closeable = Closeable {
                        runCatching { infStream.close() }
                        runCatching { inflater.end() }
                        runCatching { rawOpened.closeable.close() }
                    },
                    contentLength = entry.uncompressedSize,
                )
            } else if (entry.actualCompressionMethod != ZipEntryMeta.METHOD_STORE) {
                throw IOException("暂不支持的 ZIP 压缩算法: ${entry.actualCompressionMethod}")
            }
            return OpenedRangeStream(
                stream = stream,
                closeable = rawOpened.closeable,
                contentLength = entry.uncompressedSize,
            )
        } catch (e: Exception) {
            runCatching { rawOpened.closeable.close() }
            throw e
        }
    }

    /** Quickly validates [password] against the first encrypted entry in [index] (or [targetEntry]). */
    fun verifyPassword(
        index: ZipArchiveIndex,
        password: String,
        targetEntry: ZipEntryMeta? = null,
    ): Boolean {
        val sample =
            targetEntry?.takeIf { it.encrypted }
                ?: index.entries.firstOrNull { !it.isDirectory && it.encrypted }
                ?: return true
        return try {
            val opened = openEntryStream(index.archiveUrl, sample, password)
            opened.closeable.use {
                val probe = ByteArray(256)
                opened.stream.read(probe)
            }
            true
        } catch (_: ZipPasswordException) {
            false
        } catch (_: java.util.zip.ZipException) {
            false
        } catch (_: java.util.zip.DataFormatException) {
            false
        }
    }

    /** Reads a small entry (subtitle, image, text) fully into memory. */
    fun readEntryBytes(
        archiveUrl: String,
        entry: ZipEntryMeta,
        password: String? = resolveSavedPassword(archiveUrl),
        maxBytes: Long = 16L * 1024L * 1024L,
    ): ByteArray {
        if (entry.uncompressedSize > maxBytes) {
            throw IOException("文件过大，超过内存读取上限")
        }
        val opened = openEntryStream(archiveUrl, entry, password)
        return opened.closeable.use {
            val out = ByteArrayOutputStream(entry.uncompressedSize.toInt().coerceIn(256, 512 * 1024))
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = opened.stream.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) throw IOException("文件读取超过上限")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    /** Returns true if [innerZipUrl] can be indexed instantly (STORE or already cached on disk). */
    fun isNestedZipReadyInstantly(innerZipUrl: String): Boolean {
        if (!ZipUrl.isZipUrl(innerZipUrl)) return false
        val outerArchive = ZipUrl.extractArchiveUrl(innerZipUrl) ?: return false
        val innerPath = ZipUrl.extractEntryPath(innerZipUrl) ?: return false
        return runCatching {
                val outerIndex = loadIndex(outerArchive)
                val entry = outerIndex.findEntry(innerPath) ?: return@runCatching false
                if (entry.isPlainStore) return@runCatching true
                val dest = cacheFileFor(outerArchive, entry)
                dest.isFile && dest.length() == entry.uncompressedSize && entry.uncompressedSize > 0L
            }
            .getOrDefault(false)
    }

    fun streamCacheDir(): File = File(context.cacheDir, "zip_stream_cache")

    fun streamCacheSizeBytes(): Long {
        val dir = streamCacheDir()
        if (!dir.isDirectory) return 0L
        return dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    fun clearStreamCache(): Long {
        val dir = streamCacheDir()
        if (!dir.isDirectory) return 0L
        var freed = 0L
        dir.listFiles()?.forEach { f ->
            if (f.isFile) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        return freed
    }

    private fun cacheFileFor(archiveUrl: String, entry: ZipEntryMeta): File {
        val cacheDir = streamCacheDir().apply { mkdirs() }
        val ext = entry.fileName.substringAfterLast('.', "").lowercase().take(8)
        val keyHash =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest("$archiveUrl|${entry.path}|${entry.crc32}".toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(32)
        val fileName = if (ext.isNotEmpty()) "$keyHash.$ext" else keyHash
        return File(cacheDir, fileName)
    }

    /**
     * Returns an on-demand cached local file for [entry], extracting only this single entry
     * (never the whole archive) and evicting oldest cached entries above [MAX_CACHE_BYTES].
     */
    fun getOrExtractCachedFile(
        archiveUrl: String,
        entry: ZipEntryMeta,
        password: String? = resolveSavedPassword(archiveUrl),
        checkCancelled: () -> Boolean = { false },
    ): File {
        val dest = cacheFileFor(archiveUrl, entry)
        val cacheDir = dest.parentFile!!
        if (dest.isFile && dest.length() == entry.uncompressedSize && entry.uncompressedSize > 0L) {
            dest.setLastModified(System.currentTimeMillis())
            return dest
        }
        val extracted = extractEntryToFile(archiveUrl, entry, dest, password, checkCancelled)
        trimCacheDir(cacheDir, MAX_CACHE_BYTES, keepFile = extracted)
        return extracted
    }

    private fun trimCacheDir(dir: File, maxBytes: Long, keepFile: File? = null) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        val ordered =
            files.sortedWith(
                compareBy<File> { it.name.endsWith(".zip", ignoreCase = true) }
                    .thenBy { it.lastModified() }
            )
        for (f in ordered) {
            if (total <= maxBytes * 3 / 4) break
            if (keepFile != null && f.absolutePath == keepFile.absolutePath) continue
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    /** 读取 ZIP 单条音频的前 [maxBytes] 字节头（用于 MP3/FLAC/M4A/OGG/OPUS/WAV 时长与采样率探测）。 */
    fun readEntryHead(
        archiveUrl: String,
        entry: ZipEntryMeta,
        maxBytes: Int = 131_072,
    ): ByteArray? {
        if (entry.isDirectory || entry.uncompressedSize <= 0L) return null
        val target = minOf(maxBytes.toLong(), entry.uncompressedSize).toInt().coerceAtLeast(1)
        return runCatching {
                val opened = openEntryStream(archiveUrl, entry)
                val buf = ByteArray(target)
                val read =
                    opened.closeable.use {
                        var pos = 0
                        while (pos < target) {
                            val n = opened.stream.read(buf, pos, target - pos)
                            if (n <= 0) break
                            pos += n
                        }
                        pos
                    }
                if (read <= 0) null else if (read == buf.size) buf else buf.copyOf(read)
            }
            .getOrNull()
    }

    /**
     * 读取 ZIP 单条音频从 [offset] 开始的最多 [length] 字节。
     * 未压缩 STORE 条目直接按字节偏移零拷贝 Range 读取；DEFLATE/加密条目通过流跳过读取。
     */
    fun readEntrySlice(
        archiveUrl: String,
        entry: ZipEntryMeta,
        offset: Long,
        length: Int,
    ): ByteArray? {
        if (entry.isDirectory || entry.uncompressedSize <= 0L || offset >= entry.uncompressedSize) {
            return null
        }
        val target =
            minOf(length.toLong(), (entry.uncompressedSize - offset).coerceAtLeast(0L)).toInt()
        if (target <= 0) return null
        return runCatching {
                if (entry.isPlainStore) {
                    val dataOffset = resolveDataOffset(archiveUrl, entry)
                    return@runCatching readRangeExact(archiveUrl, dataOffset + offset, target.toLong())
                }
                val opened = openEntryStream(archiveUrl, entry)
                val buf = ByteArray(target)
                val read =
                    opened.closeable.use {
                        if (offset > 0L) {
                            skipFully(opened.stream, offset)
                        }
                        var pos = 0
                        while (pos < target) {
                            val n = opened.stream.read(buf, pos, target - pos)
                            if (n <= 0) break
                            pos += n
                        }
                        pos
                    }
                if (read <= 0) null else if (read == buf.size) buf else buf.copyOf(read)
            }
            .getOrNull()
    }

    /**
     * 综合探测 ZIP 单条音频的精确时长、采样率、码率与格式：
     * - WAV：读前 64B RIFF 头
     * - MP3/FLAC/OGG/OPUS/M4A：读前 128KB；若含超大 ID3v2 封面则自动跳过 ID3 读取音频首帧；
     *   若为 M4A/MP4 且 moov 在尾部则自动补读尾段。
     */
    fun probeAudioMeta(
        archiveUrl: String,
        entry: ZipEntryMeta,
        zipEntryUrl: String,
        parser: org.oxycblt.auxio.webdav.WebDavMetadataParser,
    ): org.oxycblt.auxio.webdav.WebDavParsedMetadata? {
        val ext = entry.fileName.substringAfterLast('.', "").lowercase()
        if (ext == "wav") {
            val wav = probeWavQuickMeta(archiveUrl, entry) ?: return null
            return org.oxycblt.auxio.webdav.WebDavParsedMetadata(
                title = entry.fileName.substringBeforeLast('.'),
                artist = "",
                album = "",
                durationMs = wav.first,
                bitrateKbps = wav.third,
                sampleRateHz = wav.second,
                format = "WAV",
            )
        }
        val head = readEntryHead(archiveUrl, entry, maxBytes = 131_072) ?: return null
        val fileInfo =
            org.oxycblt.auxio.webdav.WebDavFileInfo(
                url = zipEntryUrl,
                name = entry.fileName,
                size = entry.uncompressedSize,
                parentDirName = entry.parentDir,
                path = "/${entry.path.trimStart('/')}",
            )

        // 1) 检查是否存在超过 head 大小的 ID3v2 标签（常见于内嵌大图封面的中文 MP3）
        var audioHead: ByteArray? = null
        val id3Size = parseId3v2Size(head)
        if (id3Size > 0 && id3Size >= head.size && entry.uncompressedSize > id3Size) {
            audioHead = readEntrySlice(archiveUrl, entry, id3Size.toLong(), 16_384)
        }

        // 2) 检查是否为 MP4/M4A 容器（含被改名为 .mp3 的 M4A），必要时补读尾部 moov
        val isMp4 =
            (head.size >= 8 &&
                head[4] == 'f'.code.toByte() &&
                head[5] == 't'.code.toByte() &&
                head[6] == 'y'.code.toByte() &&
                head[7] == 'p'.code.toByte()) ||
                (audioHead != null &&
                    audioHead.size >= 8 &&
                    audioHead[4] == 'f'.code.toByte() &&
                    audioHead[5] == 't'.code.toByte() &&
                    audioHead[6] == 'y'.code.toByte() &&
                    audioHead[7] == 'p'.code.toByte())

        var parsed = parser.parseTags(fileInfo, head, audioHead = audioHead)
        if (parsed.durationMs <= 0L && isMp4 && entry.isPlainStore && entry.uncompressedSize > head.size) {
            val tailLen = minOf(262_144L, entry.uncompressedSize - head.size).toInt()
            val tail =
                readEntrySlice(archiveUrl, entry, entry.uncompressedSize - tailLen, tailLen)
            if (tail != null) {
                parsed = parser.parseTags(fileInfo, head, tail = tail, audioHead = audioHead)
            }
        }
        return parsed
    }

    private fun parseId3v2Size(head: ByteArray): Int {
        if (head.size < 10) return 0
        if (head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) {
            return 0
        }
        val b0 = head[6].toInt() and 0x7F
        val b1 = head[7].toInt() and 0x7F
        val b2 = head[8].toInt() and 0x7F
        val b3 = head[9].toInt() and 0x7F
        val body = (b0 shl 21) or (b1 shl 14) or (b2 shl 7) or b3
        val hasFooter = (head[5].toInt() and 0x10) != 0
        return 10 + body + if (hasFooter) 10 else 0
    }

    /** 快速探测 ZIP 内 WAV 音轨头（遍历 RIFF chunk 兼容 JUNK/bext/LIST 前置块）获取精确时长、采样率与码率。 */
    fun probeWavQuickMeta(
        archiveUrl: String,
        entry: ZipEntryMeta,
    ): Triple<Long, Int, Int>? {
        if (!entry.fileName.lowercase().endsWith(".wav") || entry.uncompressedSize < 44L) {
            return null
        }
        return runCatching {
                val hdr = readEntryHead(archiveUrl, entry, maxBytes = 4096) ?: return@runCatching null
                if (hdr.size < 44) return@runCatching null
                if (
                    hdr[0].toInt() != 'R'.code ||
                        hdr[1].toInt() != 'I'.code ||
                        hdr[2].toInt() != 'F'.code ||
                        hdr[3].toInt() != 'F'.code
                ) {
                    return@runCatching null
                }
                val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                var pos = 12
                var sampleRate = 0
                var byteRate = 0
                var dataBytes = (entry.uncompressedSize - 44L).coerceAtLeast(0L)
                while (pos + 8 <= hdr.size) {
                    val c0 = hdr[pos].toInt() and 0xFF
                    val c1 = hdr[pos + 1].toInt() and 0xFF
                    val c2 = hdr[pos + 2].toInt() and 0xFF
                    val c3 = hdr[pos + 3].toInt() and 0xFF
                    val chunkSize = bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL
                    if (
                        c0 == 'f'.code &&
                            c1 == 'm'.code &&
                            c2 == 't'.code &&
                            c3 == ' '.code &&
                            pos + 20 <= hdr.size
                    ) {
                        sampleRate = bb.getInt(pos + 12)
                        byteRate = bb.getInt(pos + 16)
                    } else if (
                        c0 == 'd'.code &&
                            c1 == 'a'.code &&
                            c2 == 't'.code &&
                            c3 == 'a'.code
                    ) {
                        if (chunkSize in 1L..entry.uncompressedSize) {
                            dataBytes = chunkSize
                        }
                        break
                    }
                    val step = 8L + chunkSize + (chunkSize and 1L)
                    if (step <= 8L || pos + step > hdr.size) break
                    pos += step.toInt()
                }
                if (sampleRate <= 0 || byteRate <= 0) return@runCatching null
                val durationMs = (dataBytes * 1000L) / byteRate.toLong()
                val bitrateKbps = (byteRate * 8) / 1000
                Triple(durationMs, sampleRate, bitrateKbps)
            }
            .getOrNull()
    }

    /** Extracts a single entry on-demand to [dest] (used for DEFLATE caching & AI transcription). */
    fun extractEntryToFile(
        archiveUrl: String,
        entry: ZipEntryMeta,
        dest: File,
        password: String? = resolveSavedPassword(archiveUrl),
        checkCancelled: () -> Boolean = { false },
    ): File {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.part")
        val maxAllowed = maxAllowedExtractedBytes(entry.uncompressedSize)
        val opened = openEntryStream(archiveUrl, entry, password)
        try {
            opened.closeable.use {
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        if (checkCancelled()) {
                            throw IOException("已取消提取")
                        }
                        val n = opened.stream.read(buf)
                        if (n <= 0) break
                        written += n
                        if (written > maxAllowed) {
                            throw IOException("ZIP 解压大小超出安全上限")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return dest
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** Opens a raw byte-range stream on the underlying archive across WebDAV / Cloud139 / Quark / SMB / file. */
    fun openRangeStream(
        archiveUrl: String,
        offset: Long,
        length: Long,
        forceRefresh: Boolean = false,
    ): OpenedRangeStream {
        // 0) Nested ZIP (yorune-zip://entry?archive=...&path=...)
        if (ZipUrl.isZipUrl(archiveUrl)) {
            val outerArchive =
                ZipUrl.extractArchiveUrl(archiveUrl) ?: throw IOException("无效嵌套 ZIP 地址")
            val innerPath =
                ZipUrl.extractEntryPath(archiveUrl) ?: throw IOException("无效嵌套 ZIP 条目")
            val outerIndex = loadIndex(outerArchive)
            val innerEntry =
                outerIndex.findEntry(innerPath) ?: throw IOException("未找到内层 ZIP: $innerPath")
            if (innerEntry.isPlainStore) {
                val outerDataOffset = resolveDataOffset(outerArchive, innerEntry)
                val remaining = (innerEntry.uncompressedSize - offset).coerceAtLeast(0L)
                val effectiveLen = if (length >= 0L) minOf(length, remaining) else remaining
                return openRangeStream(
                    outerArchive,
                    outerDataOffset + offset,
                    effectiveLen,
                    forceRefresh = forceRefresh,
                )
            }
            val cachedFile = getOrExtractCachedFile(outerArchive, innerEntry)
            val raf = RandomAccessFile(cachedFile, "r")
            val remaining =
                if (length >= 0L) minOf(length, (raf.length() - offset).coerceAtLeast(0L))
                else (raf.length() - offset).coerceAtLeast(0L)
            raf.seek(offset)
            val stream = BoundedRafInputStream(raf, remaining)
            return OpenedRangeStream(stream, Closeable { runCatching { raf.close() } }, remaining)
        }

        // 1) Local file://
        if (archiveUrl.startsWith("file://")) {
            val path = android.net.Uri.parse(archiveUrl).path ?: throw IOException("无效本地路径")
            val raf = RandomAccessFile(File(path), "r")
            val remaining =
                if (length >= 0L) minOf(length, (raf.length() - offset).coerceAtLeast(0L))
                else (raf.length() - offset).coerceAtLeast(0L)
            raf.seek(offset)
            val stream = BoundedRafInputStream(raf, remaining)
            return OpenedRangeStream(stream, Closeable { runCatching { raf.close() } }, remaining)
        }

        // 2) SMB
        if (SmbUrl.isSmbUrl(archiveUrl)) {
            val share = SmbUrl.extractShare(archiveUrl) ?: throw IOException("无效 SMB 路径")
            val rel = SmbUrl.extractRelativePath(archiveUrl)
            val smb = SmbClient.instance ?: throw IOException("SMB 未初始化")
            val opened = smb.openSeekableStream(share, rel, offset, length)
            return OpenedRangeStream(opened.stream, opened.closeable, opened.contentLength)
        }

        // 3) HTTP / WebDAV / Cloud139 / Quark
        val (targetUrl, headers) = resolveHttpTarget(archiveUrl, forceRefresh = forceRefresh)
        val reqBuilder =
            Request.Builder()
                .url(targetUrl)
                .header("Accept-Encoding", "identity")
                .apply {
                    headers.forEach { (k, v) -> header(k, v) }
                    val rangeEnd = if (length > 0L) (offset + length - 1L).toString() else ""
                    header("Range", "bytes=$offset-$rangeEnd")
                }

        var response = httpClient.newCall(reqBuilder.build()).execute()
        if (
            (response.code == 401 || response.code == 403) &&
                (Cloud139Url.isCloud139Url(archiveUrl) || QuarkUrl.isQuarkUrl(archiveUrl))
        ) {
            response.close()
            val (refreshedUrl, refreshedHeaders) = resolveHttpTarget(archiveUrl, forceRefresh = true)
            val retryReq =
                Request.Builder()
                    .url(refreshedUrl)
                    .header("Accept-Encoding", "identity")
                    .apply {
                        refreshedHeaders.forEach { (k, v) -> header(k, v) }
                        val rangeEnd = if (length > 0L) (offset + length - 1L).toString() else ""
                        header("Range", "bytes=$offset-$rangeEnd")
                    }
                    .build()
            response = httpClient.newCall(retryReq).execute()
        }

        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw IOException("读取 ZIP 分片失败 (HTTP $code)")
        }
        val body = response.body ?: run {
            response.close()
            throw IOException("空的 HTTP 响应体")
        }
        val stream = body.byteStream()
        if (response.code == 200 && offset > 0L) {
            skipFully(stream, offset)
        }
        val len = if (length >= 0L) length else body.contentLength()
        return OpenedRangeStream(stream, Closeable { runCatching { response.close() } }, len)
    }

    private fun probeArchiveSize(archiveUrl: String): Long {
        archiveSizeCache[archiveUrl]?.let { return it }

        if (ZipUrl.isZipUrl(archiveUrl)) {
            val outerArchive =
                ZipUrl.extractArchiveUrl(archiveUrl) ?: throw IOException("无效嵌套 ZIP 地址")
            val innerPath =
                ZipUrl.extractEntryPath(archiveUrl) ?: throw IOException("无效嵌套 ZIP 条目")
            val outerIndex = loadIndex(outerArchive)
            val innerEntry =
                outerIndex.findEntry(innerPath) ?: throw IOException("未找到内层 ZIP: $innerPath")
            val size = innerEntry.uncompressedSize
            archiveSizeCache[archiveUrl] = size
            return size
        }

        if (archiveUrl.startsWith("file://")) {
            val path = android.net.Uri.parse(archiveUrl).path ?: throw IOException("无效本地路径")
            val size = File(path).length()
            archiveSizeCache[archiveUrl] = size
            return size
        }

        if (SmbUrl.isSmbUrl(archiveUrl)) {
            val share = SmbUrl.extractShare(archiveUrl) ?: throw IOException("无效 SMB 路径")
            val rel = SmbUrl.extractRelativePath(archiveUrl)
            val smb = SmbClient.instance ?: throw IOException("SMB 未初始化")
            val opened = smb.openSeekableStream(share, rel, 0L, 1L)
            opened.closeable.close()
            // Fallback: list parent or use length returned
            val cfg = smb.currentConfig(share)
            val size =
                smb.listDirectory(rel.substringBeforeLast('/', ""), cfg)
                    .firstOrNull { it.name == rel.substringAfterLast('/') }
                    ?.size ?: throw IOException("无法获取 SMB ZIP 大小")
            archiveSizeCache[archiveUrl] = size
            return size
        }

        val (targetUrl, headers) = resolveHttpTarget(archiveUrl, forceRefresh = false)
        // Use Range: bytes=0-0 so servers return Content-Range: bytes 0-0/<total> reliably
        val req =
            Request.Builder()
                .url(targetUrl)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-0")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
        httpClient.newCall(req).execute().use { resp ->
            val contentRange = resp.header("Content-Range")
            val totalFromRange =
                contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
            val total =
                totalFromRange
                    ?: resp.header("Content-Length")?.toLongOrNull()
                    ?: throw IOException("服务器未返回 ZIP 文件大小 (HTTP ${resp.code})")
            archiveSizeCache[archiveUrl] = total
            return total
        }
    }

    private fun readRangeExact(archiveUrl: String, offset: Long, length: Long): ByteArray {
        val opened = openRangeStream(archiveUrl, offset, length)
        return opened.closeable.use {
            val out = ByteArray(length.toInt())
            var pos = 0
            while (pos < out.size) {
                val n = opened.stream.read(out, pos, out.size - pos)
                if (n < 0) break
                pos += n
            }
            if (pos == out.size) out else out.copyOf(pos)
        }
    }

    private fun resolveHttpTarget(
        archiveUrl: String,
        forceRefresh: Boolean,
    ): Pair<String, Map<String, String>> {
        if (Cloud139Url.isCloud139Url(archiveUrl)) {
            if (forceRefresh) {
                Cloud139Client.invalidateVirtualUrl(archiveUrl)
            }
            val direct =
                Cloud139Client.resolveUrlBlocking(archiveUrl, forceRefresh = forceRefresh)
                    ?: throw IOException("移动云盘直链解析失败")
            return direct to emptyMap()
        }
        if (QuarkUrl.isQuarkUrl(archiveUrl)) {
            if (forceRefresh) {
                QuarkClient.invalidateVirtualUrl(archiveUrl)
            }
            val resolved =
                QuarkClient.resolveUrlBlocking(archiveUrl, forceRefresh = forceRefresh)
                    ?: throw IOException("夸克网盘直链解析失败")
            return resolved to QuarkClient.currentDownloadHeaders()
        }
        val headers = mutableMapOf<String, String>()
        val targetHttp = archiveUrl.toHttpUrlOrNull()
        val serverHttp = webDavSettings.serverUrl.trim().toHttpUrlOrNull()
        val sameOrigin =
            targetHttp != null &&
                serverHttp != null &&
                targetHttp.scheme.equals(serverHttp.scheme, ignoreCase = true) &&
                targetHttp.host.equals(serverHttp.host, ignoreCase = true) &&
                targetHttp.port == serverHttp.port
        if (sameOrigin && webDavSettings.username.isNotEmpty()) {
            headers["Authorization"] =
                Credentials.basic(webDavSettings.username, webDavSettings.password)
        }
        return archiveUrl to headers
    }

    private fun findEocd(tail: ByteArray): Int {
        for (i in tail.size - 22 downTo 0) {
            if (
                tail[i] == 0x50.toByte() &&
                    tail[i + 1] == 0x4B.toByte() &&
                    tail[i + 2] == 0x05.toByte() &&
                    tail[i + 3] == 0x06.toByte()
            ) {
                val commentLen =
                    (tail[i + 20].toInt() and 0xFF) or ((tail[i + 21].toInt() and 0xFF) shl 8)
                if (i + 22 + commentLen == tail.size) {
                    return i
                }
            }
        }
        return -1
    }

    private fun parseCentralDirectory(cd: ByteArray): List<ZipEntryMeta> {
        val bb = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
        data class RawCdRecord(
            val flags: Int,
            val method: Int,
            val actualMethod: Int,
            val aesStrength: Int,
            val modTime: Int,
            val crc32: Long,
            val compSize: Long,
            val uncompSize: Long,
            val localOff: Long,
            val nameBytes: ByteArray,
            val unicodeExtraPath: String?,
        )

        val records = mutableListOf<RawCdRecord>()
        var pos = 0
        while (pos + 46 <= cd.size) {
            if (bb.getInt(pos) != SIG_CENTRAL_DIR) break
            val flags = bb.getShort(pos + 8).toInt() and 0xFFFF
            val method = bb.getShort(pos + 10).toInt() and 0xFFFF
            val modTime = bb.getShort(pos + 12).toInt() and 0xFFFF
            val crc32 = bb.getInt(pos + 16).toLong() and 0xFFFFFFFFL
            var compSize = bb.getInt(pos + 20).toLong() and 0xFFFFFFFFL
            var uncompSize = bb.getInt(pos + 24).toLong() and 0xFFFFFFFFL
            val nameLen = bb.getShort(pos + 28).toInt() and 0xFFFF
            val extraLen = bb.getShort(pos + 30).toInt() and 0xFFFF
            val commentLen = bb.getShort(pos + 32).toInt() and 0xFFFF
            var localOff = bb.getInt(pos + 42).toLong() and 0xFFFFFFFFL

            if (pos + 46 + nameLen + extraLen + commentLen > cd.size) break
            val nameBytes = cd.copyOfRange(pos + 46, pos + 46 + nameLen)

            var actualMethod = method
            var aesStrength = 0
            var unicodeExtraPath: String? = null
            val extraStart = pos + 46 + nameLen
            val extraEnd = extraStart + extraLen
            var ep = extraStart
            while (ep + 4 <= extraEnd) {
                val headerId = bb.getShort(ep).toInt() and 0xFFFF
                val dataSize = bb.getShort(ep + 2).toInt() and 0xFFFF
                val dataStart = ep + 4
                if (dataStart + dataSize > extraEnd) break
                if (headerId == 0x0001) {
                    var zp = dataStart
                    if (uncompSize == 0xFFFFFFFFL && zp + 8 <= dataStart + dataSize) {
                        uncompSize = bb.getLong(zp)
                        zp += 8
                    }
                    if (compSize == 0xFFFFFFFFL && zp + 8 <= dataStart + dataSize) {
                        compSize = bb.getLong(zp)
                        zp += 8
                    }
                    if (localOff == 0xFFFFFFFFL && zp + 8 <= dataStart + dataSize) {
                        localOff = bb.getLong(zp)
                    }
                } else if (headerId == 0x9901 && dataSize >= 7) {
                    aesStrength = cd[dataStart + 4].toInt() and 0xFF
                    actualMethod = bb.getShort(dataStart + 5).toInt() and 0xFFFF
                } else if (headerId == 0x7075 && dataSize > 5) {
                    // Info-ZIP Unicode Path Extra Field (version=1, 4-byte NameCRC32, UTF-8 name)
                    val version = cd[dataStart].toInt() and 0xFF
                    if (version == 1) {
                        val expectedCrc = bb.getInt(dataStart + 1).toLong() and 0xFFFFFFFFL
                        val actualCrc = java.util.zip.CRC32().apply { update(nameBytes) }.value
                        if (expectedCrc == actualCrc) {
                            unicodeExtraPath =
                                String(
                                    cd,
                                    dataStart + 5,
                                    dataSize - 5,
                                    StandardCharsets.UTF_8,
                                )
                        }
                    }
                }
                ep = dataStart + dataSize
            }

            records +=
                RawCdRecord(
                    flags = flags,
                    method = method,
                    actualMethod = actualMethod,
                    aesStrength = aesStrength,
                    modTime = modTime,
                    crc32 = crc32,
                    compSize = compSize,
                    uncompSize = uncompSize,
                    localOff = localOff,
                    nameBytes = nameBytes,
                    unicodeExtraPath = unicodeExtraPath,
                )
            pos += 46 + nameLen + extraLen + commentLen
        }

        // 在整包维度统计非 UTF-8 条目的 GBK vs MS932 得分，统一判定该压缩包的原生打包系统编码
        val legacySamples =
            records.filter { rec ->
                rec.unicodeExtraPath == null &&
                    (rec.flags and 0x0800) == 0 &&
                    !isValidUtf8(rec.nameBytes)
            }
        val preferredLegacyCharset =
            if (legacySamples.isNotEmpty()) {
                chooseBestLegacyCharset(legacySamples.map { it.nameBytes })
            } else {
                Charset.forName("GBK")
            }

        return records.map { rec ->
            val rawName =
                (rec.unicodeExtraPath
                        ?: decodeEntryName(
                            rec.nameBytes,
                            isUtf8Flag = (rec.flags and 0x0800) != 0,
                            preferredLegacy = preferredLegacyCharset,
                        ))
                    .replace('\\', '/')
            val isDir = rawName.endsWith("/")
            ZipEntryMeta(
                path = rawName,
                isDirectory = isDir,
                compressionMethod = rec.method,
                actualCompressionMethod = rec.actualMethod,
                encrypted = (rec.flags and 0x01) != 0,
                aesStrength = rec.aesStrength,
                generalFlags = rec.flags,
                crc32 = rec.crc32,
                modTime = rec.modTime,
                compressedSize = rec.compSize,
                uncompressedSize = rec.uncompSize,
                localHeaderOffset = rec.localOff,
            )
        }
    }

    internal fun decodeEntryName(
        bytes: ByteArray,
        isUtf8Flag: Boolean,
        preferredLegacy: Charset = Charset.forName("GBK"),
    ): String {
        if (isUtf8Flag || isValidUtf8(bytes)) {
            return String(bytes, StandardCharsets.UTF_8)
        }
        val gbk = runCatching { Charset.forName("GBK") }.getOrNull()
        val ms932 = runCatching { Charset.forName("MS932") }.getOrNull()
        val decodedPreferred = runCatching { String(bytes, preferredLegacy) }.getOrNull()
        if (decodedPreferred != null && !decodedPreferred.contains('\uFFFD')) {
            return decodedPreferred
        }
        val candidates = listOfNotNull(gbk, ms932, StandardCharsets.UTF_8)
        return candidates
            .map { cs -> String(bytes, cs) }
            .maxByOrNull { scoreDecodedName(it) }
            ?: String(bytes, StandardCharsets.UTF_8)
    }

    internal fun chooseBestLegacyCharset(samples: List<ByteArray>): Charset {
        val gbk = runCatching { Charset.forName("GBK") }.getOrElse { StandardCharsets.UTF_8 }
        val ms932 = runCatching { Charset.forName("MS932") }.getOrElse { StandardCharsets.UTF_8 }
        var gbkScore = 0
        var ms932Score = 0
        for (bytes in samples) {
            gbkScore += scoreDecodedName(String(bytes, gbk))
            ms932Score += scoreDecodedName(String(bytes, ms932))
        }
        return if (ms932Score > gbkScore) ms932 else gbk
    }

    internal fun scoreDecodedName(text: String): Int {
        var score = 0
        for (ch in text) {
            val code = ch.code
            score +=
                when {
                    ch == '\uFFFD' -> -100
                    code < 0x20 || code in 0x7F..0x9F -> -20
                    code in 0xE000..0xF8FF -> -20 // Private Use Area
                    code in 0xFF61..0xFF9F -> -12 // 半角片假名：GBK 误按 Shift-JIS 解码的典型乱码特征
                    code in 0x3040..0x309F -> 6 // 平假名（强日文信号）
                    code in 0x30A0..0x30FF -> 6 // 全角片假名（强日文信号）
                    code in 0x4E00..0x9FFF -> 2 // 常用 CJK 汉字
                    ch in "【】《》（）·—…、。，！？「」『』〜～" -> 3
                    code in 0x20..0x7E -> 1
                    else -> -2
                }
        }
        return score
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            val len =
                when {
                    b < 0x80 -> 1
                    b in 0xC2..0xDF -> 2
                    b in 0xE0..0xEF -> 3
                    b in 0xF0..0xF4 -> 4
                    else -> return false
                }
            if (i + len > bytes.size) return false
            for (j in 1 until len) {
                if ((bytes[i + j].toInt() and 0xC0) != 0x80) return false
            }
            i += len
        }
        return true
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val buf = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val n = stream.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            remaining -= n
        }
    }

    private class BoundedRafInputStream(
        private val raf: RandomAccessFile,
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = raf.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val n = raf.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n > 0) remaining -= n
            return n
        }
    }

    companion object {
        private const val SIG_LOCAL_HEADER = 0x04034b50
        private const val SIG_CENTRAL_DIR = 0x02014b50
        private const val SIG_ZIP64_EOCD = 0x06064b50
        private const val SIG_ZIP64_LOCATOR = 0x07064b50
        private const val MAX_CD_BYTES = 32L * 1024L * 1024L
        private const val MAX_CACHE_BYTES = 2L * 1024L * 1024L * 1024L

        @Volatile var instance: RemoteZipReader? = null
    }
}
