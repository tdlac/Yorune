/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryFastCache.kt is part of Auxio.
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

import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.DoujinSection
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.auxio.webdav.doujin.DoujinSeriesWork
import timber.log.Timber as L

/**
 * `webdav_library.json` 的紧凑二进制快速镜像（v3：不含歌词正文，带共享字符串池、特典去重池、前缀压缩歌词偏移表，并预计算 songUid/锚点）。
 *
 * - `webdav_library.json` 始终是唯一真相源（用于备份导出/恢复与按偏移懒读歌词）。
 * - 本文件头部绑定源 JSON 的 `(length, lastModified, FORMAT_VERSION)`；只要源文件被备份恢复、重新同步或
 *   外部改动，镜像即自动失效并回退到 NDJSON 解析，读取完毕后后台重建镜像。
 * - v2 引入三项压缩：
 *   1. 特典媒体去重池（实测多专辑共享相同特典引用可达 17× 重复，池化后 50MB → <1MB 且减少 17× `Uri.parse()`）；
 *   2. 共享字符串池（专辑键、封面地址、目录名、艺人/流派等高频重复字段以 Int 索引存储并自动驻留共享）；
 *   3. 排序前缀压缩歌词偏移表（同目录相邻 URL 共享 ~85% 前缀，9000+ 条目从 ~2.8MB 缩至 ~400KB）。
 * - 歌曲记录前写有 `modeOrdinal` 与 `recordByteLength`，冷启动启用单个云盘源时可直接 `skip` 跳过未启用源
 *   的整条记录（零对象分配）。
 * - v3 每条歌曲记录额外带预计算的 UID 与路径锚点，冷启动建库时不再逐首做 MD5 与目录扫描；格式版本变化会让
 *   v2 镜像自动失效并由后台重建。
 */
internal object WebDavLibraryFastCache {
    private const val MAGIC = 0x59524E46 // "YRNF"
    private const val FORMAT_VERSION = 3
    private const val MAX_STR_BYTES = 8 * 1024 * 1024
    private const val MAX_COUNT = 1_000_000
    private const val MIN_FREE_BYTES_FOR_FAST = 96L * 1024 * 1024
    const val FAST_FILE_NAME = "webdav_library.fast"

    private val writeLock = Any()

    /**
     * 低磁盘空间保护：镜像属于可有可无的加速层，剩余空间不足时宁可不写，也不该把磁盘挤爆。
     *
     * `usableSpace == 0` 的虚拟文件系统表示「未知」而不是「已满」，按有空间处理，避免测试目录或特殊挂载点
     * 上永远写不出镜像；只有明确知道剩余空间落在 `(0, requiredBytes)` 区间才判定不足。
     */
    internal fun hasEnoughDiskSpaceForFast(
        dir: File?,
        requiredBytes: Long = MIN_FREE_BYTES_FOR_FAST,
    ): Boolean {
        val usable = dir?.usableSpace ?: Long.MAX_VALUE
        return usable <= 0 || usable >= requiredBytes
    }

    data class SnapshotData(
        val albumExtras: Map<String, List<ExtraMediaItem>>,
        val albumDoujin: Map<String, DoujinMeta>,
        val albumDoujinStamps: Map<String, String>,
        val songs: List<Triple<WebDavFileInfo, WebDavParsedMetadata, String?>>,
        val lyricsSpans: Map<String, LyricsSpan>,
        val outdatedDoujinProductIds: Set<String>,
    )

    data class FastLoadResult(
        val entries: List<Pair<WebDavFileInfo, WebDavParsedMetadata>>,
        val lyricsSpans: Map<String, LyricsSpan>,
        val outdatedDoujinProductIds: Set<String>,
    )

    /** 单首歌的解码结果，外加 v3 预计算字段（不能挂在 fileInfo 上，因为随后 `copy()` 会丢掉它们）。 */
    private data class SongRecord(
        val fileInfo: WebDavFileInfo,
        val meta: WebDavParsedMetadata,
        val albumKey: String?,
        val preUid: org.oxycblt.musikr.Music.UID?,
        val anchorKey: String,
        val isSigned: Boolean,
    )

    private class StringPoolBuilder {
        private val indexByValue = HashMap<String, Int>(4096)
        val values = ArrayList<String>(4096)

        fun intern(value: String): Int {
            val existing = indexByValue[value]
            if (existing != null) return existing
            val id = values.size
            values.add(value)
            indexByValue[value] = id
            return id
        }

        fun internNullable(value: String?): Int = if (value == null) -1 else intern(value)
    }

    private data class ExtraKey(
        val uriStr: String,
        val name: String,
        val typeOrdinal: Int,
        val sizeBytes: Long,
        val parentDirName: String,
    )

    private class FastReader(val inp: DataInputStream) {
        private var buf = ByteArray(8192)

        fun readStr(): String {
            val len = inp.readInt()
            if (len == 0) return ""
            if (len !in 0..MAX_STR_BYTES) throw IOException("Bad string length: $len")
            if (len > buf.size) {
                buf = ByteArray(maxOf(len, buf.size * 2))
            }
            inp.readFully(buf, 0, len)
            return String(buf, 0, len, StandardCharsets.UTF_8)
        }

        fun readNullableStr(): String? {
            val len = inp.readInt()
            if (len == -1) return null
            if (len == 0) return ""
            if (len !in 0..MAX_STR_BYTES) throw IOException("Bad nullable string length: $len")
            if (len > buf.size) {
                buf = ByteArray(maxOf(len, buf.size * 2))
            }
            inp.readFully(buf, 0, len)
            return String(buf, 0, len, StandardCharsets.UTF_8)
        }

        fun readStrList(): List<String> {
            val count = inp.readInt()
            if (count !in 0..MAX_COUNT) throw IOException("Bad list count")
            if (count == 0) return emptyList()
            val list = ArrayList<String>(count)
            repeat(count) { list.add(readStr()) }
            return list
        }

        fun readPooledStr(pool: Array<String>): String {
            val idx = inp.readInt()
            if (idx !in pool.indices) throw IOException("Bad pooled string index: $idx")
            return pool[idx]
        }

        fun readNullablePooledStr(pool: Array<String>): String? {
            val idx = inp.readInt()
            if (idx == -1) return null
            if (idx !in pool.indices) throw IOException("Bad pooled string index: $idx")
            return pool[idx]
        }

        fun readPooledStrList(pool: Array<String>): List<String> {
            val count = inp.readInt()
            if (count !in 0..MAX_COUNT) throw IOException("Bad pooled list count")
            if (count == 0) return emptyList()
            val list = ArrayList<String>(count)
            repeat(count) { list.add(readPooledStr(pool)) }
            return list
        }
    }

    fun readIfFresh(
        fastFile: File,
        sourceLength: Long,
        sourceLastModified: Long,
        allowedModes: Set<RemoteBackendMode>?,
    ): FastLoadResult? {
        if (!fastFile.exists() || fastFile.length() < 24L) {
            return null
        }
        val start = System.currentTimeMillis()
        return runCatching {
                DataInputStream(BufferedInputStream(FileInputStream(fastFile), 65536)).use { inp ->
                    if (inp.readInt() != MAGIC) return@use null
                    if (inp.readInt() != FORMAT_VERSION) return@use null
                    val recordedLen = inp.readLong()
                    val recordedMtime = inp.readLong()
                    if (recordedLen != sourceLength || recordedMtime != sourceLastModified) {
                        return@use null
                    }

                    val reader = FastReader(inp)

                    val outdatedCount = inp.readInt()
                    if (outdatedCount !in 0..MAX_COUNT) return@use null
                    val outdatedIds = HashSet<String>(outdatedCount * 4 / 3 + 4)
                    repeat(outdatedCount) { outdatedIds.add(reader.readStr()) }

                    // 1. 共享字符串池
                    val strPoolCount = inp.readInt()
                    if (strPoolCount !in 0..MAX_COUNT) return@use null
                    val strPool = Array(strPoolCount) { reader.readStr() }

                    // 2. 特典媒体去重池（每个唯一条目仅做一次 Uri.parse）
                    val extraPoolCount = inp.readInt()
                    if (extraPoolCount !in 0..MAX_COUNT) return@use null
                    val extraPool =
                        Array(extraPoolCount) {
                            val name = reader.readStr()
                            val uriStr = reader.readStr()
                            val typeOrdinal = inp.readUnsignedByte()
                            val type =
                                mediaTypeValues.getOrNull(typeOrdinal)
                                    ?: ExtraMediaItem.MediaType.TXT
                            val sizeBytes = inp.readLong()
                            val parentDirName = reader.readPooledStr(strPool)
                            ExtraMediaItem(
                                name = name,
                                uri = Uri.parse(uriStr),
                                type = type,
                                sizeBytes = sizeBytes,
                                parentDirName = parentDirName,
                            )
                        }

                    // 3. 专辑表（特典仅存池索引）
                    val albumCount = inp.readInt()
                    if (albumCount !in 0..MAX_COUNT) return@use null
                    val albumExtraMap = HashMap<String, List<ExtraMediaItem>>(albumCount * 4 / 3 + 4)
                    val albumDoujinMap = HashMap<String, DoujinMeta>(albumCount * 4 / 3 + 4)
                    val albumStampMap = HashMap<String, String>(albumCount * 4 / 3 + 4)
                    repeat(albumCount) {
                        val key = reader.readPooledStr(strPool)
                        val extrasCount = inp.readInt()
                        if (extrasCount !in 0..MAX_COUNT) throw IOException("Bad extrasCount")
                        if (extrasCount > 0) {
                            val extras = ArrayList<ExtraMediaItem>(extrasCount)
                            repeat(extrasCount) {
                                val poolIdx = inp.readInt()
                                if (poolIdx !in extraPool.indices) {
                                    throw IOException("Bad extraPool index: $poolIdx")
                                }
                                extras.add(extraPool[poolIdx])
                            }
                            albumExtraMap[key] = extras
                        }
                        if (inp.readBoolean()) {
                            albumDoujinMap[key] = readDoujinMeta(reader, strPool)
                        }
                        val stamp = reader.readNullableStr()
                        if (!stamp.isNullOrEmpty()) {
                            albumStampMap[key] = stamp
                        }
                    }

                    // 4. 歌曲表（未启用云源按字节长度整条 skip，零分配）
                    val allowedOrdinals =
                        allowedModes?.let { modes ->
                            var mask = 0
                            for (m in modes) {
                                mask = mask or (1 shl m.ordinal)
                            }
                            mask
                        } ?: -1

                    val songCount = inp.readInt()
                    if (songCount !in 0..MAX_COUNT) return@use null
                    val entries =
                        ArrayList<Pair<WebDavFileInfo, WebDavParsedMetadata>>(
                            if (allowedModes == null) songCount else (songCount / 2).coerceAtLeast(16)
                        )
                    repeat(songCount) {
                        val modeOrdinal = inp.readUnsignedByte()
                        val recordByteLen = inp.readInt()
                        if (recordByteLen < 0 || recordByteLen > MAX_STR_BYTES) {
                            throw IOException("Bad song record length: $recordByteLen")
                        }
                        val included =
                            allowedOrdinals == -1 ||
                                (modeOrdinal < 31 && (allowedOrdinals and (1 shl modeOrdinal)) != 0)
                        if (!included) {
                            skipFully(inp, recordByteLen)
                        } else {
                            val song = readSongRecord(reader, strPool)
                            val extras = albumExtraMap[song.albumKey].orEmpty()
                            val doujin = albumDoujinMap[song.albumKey]
                            val doujinStamp = albumStampMap[song.albumKey]
                            val finalFileInfo =
                                if (extras.isNotEmpty() || doujin != null || doujinStamp != null) {
                                    song.fileInfo.copy(
                                        extraMedia = extras,
                                        doujinMeta = doujin,
                                        doujinStamp = doujinStamp,
                                    )
                                } else {
                                    song.fileInfo
                                }
                            // @Transient 字段位于 data class 主构造体之外，copy() 不会复制；
                            // 必须在 copy 之后回填，否则带特典/元数据的歌曲会丢掉预计算结果。
                            finalFileInfo.precomputedUid = song.preUid
                            finalFileInfo.precomputedAnchorKey = song.anchorKey
                            finalFileInfo.precomputedIsSigned = song.isSigned
                            entries.add(finalFileInfo to song.meta)
                        }
                    }

                    // 5. 前缀压缩歌词偏移表
                    val spanCount = inp.readInt()
                    if (spanCount !in 0..MAX_COUNT) return@use null
                    val spans = HashMap<String, LyricsSpan>(spanCount * 4 / 3 + 16)
                    var prevUrl = ""
                    repeat(spanCount) {
                        val prefixLen = inp.readUnsignedShort()
                        val suffix = reader.readStr()
                        val url =
                            if (prefixLen == 0) {
                                suffix
                            } else {
                                if (prefixLen > prevUrl.length) {
                                    throw IOException("Bad span prefixLen: $prefixLen > ${prevUrl.length}")
                                }
                                prevUrl.substring(0, prefixLen) + suffix
                            }
                        prevUrl = url
                        val offset = inp.readLong()
                        val byteCount = inp.readInt()
                        spans[url] = LyricsSpan(offset, byteCount)
                    }

                    L.d(
                        "Loaded fast binary cache v$FORMAT_VERSION: ${entries.size}/$songCount songs, " +
                            "$extraPoolCount unique extras, $strPoolCount pooled strings, " +
                            "${spans.size} lyric spans in ${System.currentTimeMillis() - start}ms " +
                            "(${fastFile.length() / 1024}KB)"
                    )
                    FastLoadResult(entries, spans, outdatedIds)
                }
            }
            .onFailure { L.w(it, "Fast binary cache unreadable, falling back to NDJSON") }
            .getOrNull()
    }

    fun write(
        fastFile: File,
        sourceLength: Long,
        sourceLastModified: Long,
        data: SnapshotData,
    ) =
        synchronized(writeLock) {
            if (!hasEnoughDiskSpaceForFast(fastFile.parentFile)) {
                L.w("Skipped fast binary cache write: insufficient disk space in ${fastFile.parent}")
                return@synchronized
            }
            val start = System.currentTimeMillis()
            val tmpFile = File(fastFile.parentFile, "${fastFile.name}.tmp")
            try {
                val allAlbumKeys = LinkedHashSet<String>()
                allAlbumKeys.addAll(data.albumExtras.keys)
                allAlbumKeys.addAll(data.albumDoujin.keys)
                allAlbumKeys.addAll(data.albumDoujinStamps.keys)

                // 先构建共享字符串池与特典去重池（把实际写入缓冲在内存中整理好索引再一次性顺序写出）
                val strPool = StringPoolBuilder()
                val extraIndexByKey = HashMap<ExtraKey, Int>(4096)
                val extraPool = ArrayList<ExtraMediaItem>(4096)
                val extraParentIndices = ArrayList<Int>(4096)

                val albumKeyIndices = IntArray(allAlbumKeys.size)
                val albumExtraIndexLists = ArrayList<IntArray>(allAlbumKeys.size)
                val albumDoujinList = ArrayList<DoujinMeta?>(allAlbumKeys.size)
                val albumStampList = ArrayList<String?>(allAlbumKeys.size)

                var aIdx = 0
                for (key in allAlbumKeys) {
                    albumKeyIndices[aIdx++] = strPool.intern(key)
                    val extras = data.albumExtras[key].orEmpty()
                    val indices = IntArray(extras.size)
                    for (i in extras.indices) {
                        val em = extras[i]
                        val uriStr = em.uri.toString()
                        val ek = ExtraKey(uriStr, em.name, em.type.ordinal, em.sizeBytes, em.parentDirName)
                        val existing = extraIndexByKey[ek]
                        if (existing != null) {
                            indices[i] = existing
                        } else {
                            val newId = extraPool.size
                            extraIndexByKey[ek] = newId
                            extraPool.add(em)
                            extraParentIndices.add(strPool.intern(em.parentDirName))
                            indices[i] = newId
                        }
                    }
                    albumExtraIndexLists.add(indices)
                    val dm = data.albumDoujin[key]
                    albumDoujinList.add(dm)
                    if (dm != null) {
                        internDoujinMetaStrings(strPool, dm)
                    }
                    albumStampList.add(data.albumDoujinStamps[key])
                }

                // 预先把每首歌的高频重复字符串注册进 strPool，再一次性写出头与池
                val songEncodedBuffers = ArrayList<ByteArray>(data.songs.size)
                val songModes = ByteArray(data.songs.size)
                val songBuf = ByteArrayOutputStream(1024)
                val songOut = DataOutputStream(songBuf)
                // v3：锚点按目录缓存，同专辑的歌只扫一次路径；uid 与锚点一并写进每条歌曲记录
                val anchorCache = HashMap<String, Pair<String, Boolean>>(1024)
                for (i in data.songs.indices) {
                    val (fileInfo, meta, albumKey) = data.songs[i]
                    songBuf.reset()
                    val uuid = fastNameUuid(fileInfo.url)
                    val (anchorKey, isSigned) = WebDavLibraryBuilder.anchorPath(fileInfo, anchorCache)
                    writeSongRecord(songOut, strPool, fileInfo, meta, albumKey, uuid, anchorKey, isSigned)
                    songOut.flush()
                    songEncodedBuffers.add(songBuf.toByteArray())
                    songModes[i] = RemoteBackendMode.fromUrl(fileInfo.url).ordinal.toByte()
                }

                // 歌词偏移表按 URL 排序以最大化前缀压缩率
                val sortedSpans = data.lyricsSpans.entries.sortedBy { it.key }

                DataOutputStream(BufferedOutputStream(FileOutputStream(tmpFile), 65536)).use { out ->
                    out.writeInt(MAGIC)
                    out.writeInt(FORMAT_VERSION)
                    out.writeLong(sourceLength)
                    out.writeLong(sourceLastModified)

                    out.writeInt(data.outdatedDoujinProductIds.size)
                    for (pid in data.outdatedDoujinProductIds) {
                        writeStr(out, pid)
                    }

                    // 1. 共享字符串池
                    out.writeInt(strPool.values.size)
                    for (s in strPool.values) {
                        writeStr(out, s)
                    }

                    // 2. 特典媒体去重池
                    out.writeInt(extraPool.size)
                    for (i in extraPool.indices) {
                        val em = extraPool[i]
                        writeStr(out, em.name)
                        writeStr(out, em.uri.toString())
                        out.writeByte(em.type.ordinal)
                        out.writeLong(em.sizeBytes)
                        out.writeInt(extraParentIndices[i])
                    }

                    // 3. 专辑表
                    out.writeInt(allAlbumKeys.size)
                    for (i in 0 until allAlbumKeys.size) {
                        out.writeInt(albumKeyIndices[i])
                        val extraIndices = albumExtraIndexLists[i]
                        out.writeInt(extraIndices.size)
                        for (ei in extraIndices) {
                            out.writeInt(ei)
                        }
                        val dm = albumDoujinList[i]
                        if (dm != null) {
                            out.writeBoolean(true)
                            writeDoujinMeta(out, strPool, dm)
                        } else {
                            out.writeBoolean(false)
                        }
                        writeNullableStr(out, albumStampList[i])
                    }

                    // 4. 歌曲表
                    out.writeInt(songEncodedBuffers.size)
                    for (i in songEncodedBuffers.indices) {
                        val recordBytes = songEncodedBuffers[i]
                        out.writeByte(songModes[i].toInt())
                        out.writeInt(recordBytes.size)
                        out.write(recordBytes)
                    }

                    // 5. 前缀压缩歌词偏移表
                    out.writeInt(sortedSpans.size)
                    var prevUrl = ""
                    for ((url, span) in sortedSpans) {
                        val maxCommon = minOf(prevUrl.length, url.length, 65535)
                        var common = 0
                        while (common < maxCommon && prevUrl[common] == url[common]) {
                            common++
                        }
                        out.writeShort(common)
                        writeStr(out, if (common == 0) url else url.substring(common))
                        out.writeLong(span.offset)
                        out.writeInt(span.byteCount)
                        prevUrl = url
                    }
                    out.flush()
                }

                if (!tmpFile.renameTo(fastFile)) {
                    tmpFile.copyTo(fastFile, overwrite = true)
                    tmpFile.delete()
                }
                L.d(
                    "Wrote fast binary cache v$FORMAT_VERSION: ${data.songs.size} songs, " +
                        "${allAlbumKeys.size} albums, ${extraPool.size} unique extras, " +
                        "${strPool.values.size} pooled strings, ${data.lyricsSpans.size} lyric spans " +
                        "in ${System.currentTimeMillis() - start}ms (${fastFile.length() / 1024}KB)"
                )
            } catch (t: Throwable) {
                L.w(t, "Failed to write fast binary cache")
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
            }
        }

    private fun skipFully(inp: DataInputStream, count: Int) {
        var remaining = count
        while (remaining > 0) {
            val skipped = inp.skipBytes(remaining)
            if (skipped <= 0) {
                if (inp.read() < 0) throw IOException("Unexpected EOF skipping $count bytes")
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }

    private fun writeSongRecord(
        out: DataOutputStream,
        strPool: StringPoolBuilder,
        fileInfo: WebDavFileInfo,
        meta: WebDavParsedMetadata,
        albumKey: String?,
        uuid: UUID,
        anchorKey: String,
        isSigned: Boolean,
    ) {
        writeStr(out, fileInfo.url)
        out.writeInt(strPool.internNullable(albumKey))
        writeStr(out, fileInfo.name)
        out.writeLong(fileInfo.size)
        out.writeInt(strPool.intern(fileInfo.parentDirName))
        out.writeLong(fileInfo.modifiedMs)
        val addedMs = fileInfo.addedMs
        if (addedMs != null) {
            out.writeBoolean(true)
            out.writeLong(addedMs)
        } else {
            out.writeBoolean(false)
        }
        out.writeInt(strPool.internNullable(fileInfo.coverUrl))
        out.writeInt(strPool.internNullable(fileInfo.coverStamp))
        writeNullableStr(out, fileInfo.etag)
        // path 拆为 (dirPrefix: pooled, leafName: raw) 节省 80% 路径重复字节
        val pathStr = fileInfo.path
        val slash = pathStr.lastIndexOf('/')
        if (slash > 0) {
            out.writeInt(strPool.intern(pathStr.substring(0, slash + 1)))
            writeStr(out, pathStr.substring(slash + 1))
        } else {
            out.writeInt(-1)
            writeStr(out, pathStr)
        }

        writeStr(out, meta.title)
        out.writeInt(strPool.intern(meta.artist))
        writePooledStrList(out, strPool, meta.artists)
        out.writeInt(strPool.intern(meta.album))
        val track = meta.track
        if (track != null) {
            out.writeBoolean(true)
            out.writeInt(track)
        } else {
            out.writeBoolean(false)
        }
        out.writeLong(meta.durationMs)
        out.writeInt(strPool.internNullable(meta.albumArtist))
        out.writeInt(strPool.internNullable(meta.genre))
        out.writeInt(strPool.internNullable(meta.year))
        out.writeInt(meta.trackNo)
        out.writeInt(meta.trackTotal)
        out.writeInt(meta.discNo)
        out.writeInt(meta.discTotal)
        out.writeInt(meta.bitrateKbps)
        out.writeInt(meta.sampleRateHz)
        out.writeInt(strPool.internNullable(meta.format))
        writeNullableStr(out, meta.comment)
        writeNullableStr(out, meta.description)
        writeNullableStr(out, meta.summary)
        out.writeInt(strPool.internNullable(meta.rjCode))
        // v3：与 createMusicUid('s', fileInfo.url) 逐比特等价的 UUID，冷启动直接复用
        out.writeLong(uuid.mostSignificantBits)
        out.writeLong(uuid.leastSignificantBits)
        out.writeInt(strPool.intern(anchorKey))
        out.writeBoolean(isSigned)
    }

    private fun readSongRecord(
        reader: FastReader,
        strPool: Array<String>,
    ): SongRecord {
        val inp = reader.inp
        val url = reader.readStr()
        val albumKey = reader.readNullablePooledStr(strPool)
        val name = reader.readStr()
        val size = inp.readLong()
        val parentDirName = reader.readPooledStr(strPool)
        val modifiedMs = inp.readLong()
        val addedMs = if (inp.readBoolean()) inp.readLong() else null
        val coverUrl = reader.readNullablePooledStr(strPool)
        val coverStamp = reader.readNullablePooledStr(strPool)
        val etag = reader.readNullableStr()
        val pathPrefix = reader.readNullablePooledStr(strPool)
        val pathLeaf = reader.readStr()
        val decodedPath = if (pathPrefix == null) pathLeaf else pathPrefix + pathLeaf

        val title = reader.readStr()
        val artist = reader.readPooledStr(strPool)
        val artists = reader.readPooledStrList(strPool)
        val album = reader.readPooledStr(strPool)
        val track = if (inp.readBoolean()) inp.readInt() else null
        val durationMs = inp.readLong()
        val albumArtist = reader.readNullablePooledStr(strPool)
        val genre = reader.readNullablePooledStr(strPool)
        val year = reader.readNullablePooledStr(strPool)
        val trackNo = inp.readInt()
        val trackTotal = inp.readInt()
        val discNo = inp.readInt()
        val discTotal = inp.readInt()
        val bitrateKbps = inp.readInt()
        val sampleRateHz = inp.readInt()
        val format = reader.readNullablePooledStr(strPool)
        val comment = reader.readNullableStr()
        val description = reader.readNullableStr()
        val summary = reader.readNullableStr()
        val rjCode = reader.readNullablePooledStr(strPool)
        // v3：预计算的 UID 与锚点，省掉冷启动每首歌的 MD5 与路径扫描
        val uidMsb = inp.readLong()
        val uidLsb = inp.readLong()
        val anchorKey = reader.readPooledStr(strPool)
        val isSigned = inp.readBoolean()
        val preUid = org.oxycblt.musikr.Music.UID.auxio('s', UUID(uidMsb, uidLsb))

        val fileInfo =
            WebDavFileInfo(
                url = url,
                name = name,
                size = size,
                parentDirName = parentDirName,
                modifiedMs = modifiedMs,
                coverUrl = coverUrl,
                coverStamp = coverStamp,
                etag = etag,
                path = decodedPath,
                extraMedia = emptyList(),
                addedMs = addedMs,
            )
        val meta =
            WebDavParsedMetadata(
                title = title,
                artist = artist,
                artists = artists,
                album = album,
                track = track,
                durationMs = durationMs,
                lyrics = null,
                albumArtist = albumArtist,
                genre = genre,
                year = year,
                trackNo = trackNo,
                trackTotal = trackTotal,
                discNo = discNo,
                discTotal = discTotal,
                bitrateKbps = bitrateKbps,
                sampleRateHz = sampleRateHz,
                format = format,
                comment = comment,
                description = description,
                summary = summary,
                rjCode = rjCode,
            )
        return SongRecord(fileInfo, meta, albumKey, preUid, anchorKey, isSigned)
    }

    private val mediaTypeValues = ExtraMediaItem.MediaType.entries.toTypedArray()
    private val sectionKindValues = DoujinSectionKind.entries.toTypedArray()

    private fun internDoujinMetaStrings(strPool: StringPoolBuilder, meta: DoujinMeta) {
        strPool.intern(meta.sellerCircle)
        strPool.intern(meta.origCircle)
        strPool.intern(meta.origCircleNormkey)
        strPool.intern(meta.origCircleId)
        for (c in meta.cv) strPool.intern(c)
        strPool.intern(meta.seriesName)
        strPool.intern(meta.workType)
        strPool.intern(meta.seriesSource)
        for (g in meta.genres) strPool.intern(g)
        for (g in meta.customGenres) strPool.intern(g)
    }

    private fun writeDoujinMeta(
        out: DataOutputStream,
        strPool: StringPoolBuilder,
        meta: DoujinMeta,
    ) {
        writeStr(out, meta.productId)
        writeStrList(out, meta.rjAliases)
        writeStr(out, meta.title)
        out.writeInt(strPool.intern(meta.sellerCircle))
        out.writeInt(strPool.intern(meta.origCircle))
        out.writeInt(strPool.intern(meta.origCircleNormkey))
        out.writeInt(strPool.intern(meta.origCircleId))
        writePooledStrList(out, strPool, meta.cv)
        writeStr(out, meta.releaseDate)
        writeStr(out, meta.purchaseDate)
        writeNullableInt(out, meta.officialPriceJpy)
        writeNullableInt(out, meta.paidJpy)
        writeSections(out, meta.sections)
        writeStrList(out, meta.castNames)
        out.writeInt(strPool.intern(meta.seriesName))
        out.writeInt(strPool.intern(meta.workType))
        out.writeByte(
            when (meta.onSale) {
                true -> 1
                false -> 0
                null -> 2
            }
        )
        out.writeInt(meta.circleWorkCount)
        out.writeInt(meta.seriesWorks.size)
        for (sw in meta.seriesWorks) {
            writeStr(out, sw.productId)
            writeStr(out, sw.title)
            writeStr(out, sw.releaseDate)
            writeStr(out, sw.coverUrl)
            writeStrList(out, sw.editionIds)
        }
        out.writeInt(strPool.intern(meta.seriesSource))
        out.writeInt(meta.characters.size)
        for (ch in meta.characters) {
            writeStr(out, ch.name)
            writeStr(out, ch.description)
            writeStrList(out, ch.aliases)
        }
        writeSections(out, meta.readBlocks)
        out.writeInt(meta.seriesWorksVintage)
        writePooledStrList(out, strPool, meta.genres)
        writePooledStrList(out, strPool, meta.customGenres)
        writeStr(out, meta.coverUrl)
        writeStr(out, meta.seriesId)
        writeStr(out, meta.seriesOverride)
        writeStr(out, meta.origProductId)
        writeStr(out, meta.origReleaseDate)
        writeStrList(out, meta.editionIds)
    }

    private fun readDoujinMeta(reader: FastReader, strPool: Array<String>): DoujinMeta {
        val inp = reader.inp
        val productId = reader.readStr()
        val rjAliases = reader.readStrList()
        val title = reader.readStr()
        val sellerCircle = reader.readPooledStr(strPool)
        val origCircle = reader.readPooledStr(strPool)
        val origCircleNormkey = reader.readPooledStr(strPool)
        val origCircleId = reader.readPooledStr(strPool)
        val cv = reader.readPooledStrList(strPool)
        val releaseDate = reader.readStr()
        val purchaseDate = reader.readStr()
        val officialPriceJpy = readNullableInt(inp)
        val paidJpy = readNullableInt(inp)
        val sections = readSections(reader)
        val castNames = reader.readStrList()
        val seriesName = reader.readPooledStr(strPool)
        val workType = reader.readPooledStr(strPool)
        val onSale =
            when (inp.readUnsignedByte()) {
                1 -> true
                0 -> false
                else -> null
            }
        val circleWorkCount = inp.readInt()
        val swCount = inp.readInt()
        if (swCount !in 0..MAX_COUNT) throw IOException("Bad swCount")
        val seriesWorks =
            if (swCount == 0) emptyList()
            else
                ArrayList<DoujinSeriesWork>(swCount).apply {
                    repeat(swCount) {
                        add(
                            DoujinSeriesWork(
                                productId = reader.readStr(),
                                title = reader.readStr(),
                                releaseDate = reader.readStr(),
                                coverUrl = reader.readStr(),
                                editionIds = reader.readStrList(),
                            )
                        )
                    }
                }
        val seriesSource = reader.readPooledStr(strPool)
        val chCount = inp.readInt()
        if (chCount !in 0..MAX_COUNT) throw IOException("Bad chCount")
        val characters =
            if (chCount == 0) emptyList()
            else
                ArrayList<DoujinCharacter>(chCount).apply {
                    repeat(chCount) {
                        add(
                            DoujinCharacter(
                                name = reader.readStr(),
                                description = reader.readStr(),
                                aliases = reader.readStrList(),
                            )
                        )
                    }
                }
        val readBlocks = readSections(reader)
        val seriesWorksVintage = inp.readInt()
        val genres = reader.readPooledStrList(strPool)
        val customGenres = reader.readPooledStrList(strPool)
        val coverUrl = reader.readStr()
        val seriesId = reader.readStr()
        val seriesOverride = reader.readStr()
        val origProductId = reader.readStr()
        val origReleaseDate = reader.readStr()
        val editionIds = reader.readStrList()
        return DoujinMeta(
            productId = productId,
            rjAliases = rjAliases,
            title = title,
            sellerCircle = sellerCircle,
            origCircle = origCircle,
            origCircleNormkey = origCircleNormkey,
            origCircleId = origCircleId,
            cv = cv,
            releaseDate = releaseDate,
            purchaseDate = purchaseDate,
            officialPriceJpy = officialPriceJpy,
            paidJpy = paidJpy,
            sections = sections,
            castNames = castNames,
            seriesName = seriesName,
            workType = workType,
            onSale = onSale,
            circleWorkCount = circleWorkCount,
            seriesWorks = seriesWorks,
            seriesSource = seriesSource,
            characters = characters,
            readBlocks = readBlocks,
            seriesWorksVintage = seriesWorksVintage,
            genres = genres,
            customGenres = customGenres,
            coverUrl = coverUrl,
            seriesId = seriesId,
            seriesOverride = seriesOverride,
            origProductId = origProductId,
            origReleaseDate = origReleaseDate,
            editionIds = editionIds,
        )
    }

    private fun writeSections(out: DataOutputStream, sections: List<DoujinSection>) {
        out.writeInt(sections.size)
        for (s in sections) {
            out.writeByte(s.kind.ordinal)
            writeStr(out, s.heading)
            writeStr(out, s.text)
        }
    }

    private fun readSections(reader: FastReader): List<DoujinSection> {
        val inp = reader.inp
        val count = inp.readInt()
        if (count !in 0..MAX_COUNT) throw IOException("Bad section count")
        if (count == 0) return emptyList()
        val out = ArrayList<DoujinSection>(count)
        repeat(count) {
            val kind = sectionKindValues.getOrNull(inp.readUnsignedByte()) ?: DoujinSectionKind.OTHER
            out.add(DoujinSection(kind = kind, heading = reader.readStr(), text = reader.readStr()))
        }
        return out
    }

    private fun writeStr(out: DataOutputStream, value: String) {
        if (value.isEmpty()) {
            out.writeInt(0)
            return
        }
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun writeNullableStr(out: DataOutputStream, value: String?) {
        if (value == null) {
            out.writeInt(-1)
        } else {
            writeStr(out, value)
        }
    }

    private fun writeNullableInt(out: DataOutputStream, value: Int?) {
        if (value == null) {
            out.writeBoolean(false)
        } else {
            out.writeBoolean(true)
            out.writeInt(value)
        }
    }

    private fun readNullableInt(inp: DataInputStream): Int? =
        if (inp.readBoolean()) inp.readInt() else null

    private fun writeStrList(out: DataOutputStream, list: List<String>) {
        out.writeInt(list.size)
        for (item in list) {
            writeStr(out, item)
        }
    }

    private fun writePooledStrList(
        out: DataOutputStream,
        strPool: StringPoolBuilder,
        list: List<String>,
    ) {
        out.writeInt(list.size)
        for (item in list) {
            out.writeInt(strPool.intern(item))
        }
    }
}
