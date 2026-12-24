/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavMetadataParser.kt is part of Auxio.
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

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.auxio.webdav.zip.ZipUrl
import timber.log.Timber as L

class WebDavMetadataParser(
    private val client: OkHttpClient =
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
) {
    companion object {
        private const val DEFAULT_HEADER_SIZE = 262144 // 256 KB
        private const val MOOV_PROBE_SIZE = 1024 * 1024L // moov 经常比尾部缓冲大，单独按起点探测 1 MB

        private fun isStandardAlbumDir(name: String): Boolean =
            DoujinFolderNameParser.isStandardAlbumDir(name)

        internal fun isBonusDirName(name: String): Boolean =
            DoujinFolderNameParser.isBonusDirName(name)

        internal fun extractFirstBracketPair(input: String): Pair<String, String>? =
            DoujinFolderNameParser.extractFirstBracketPair(input)

        internal fun isDisallowedName(name: String?): Boolean =
            DoujinFolderNameParser.isDisallowedName(name)

        internal fun parseDoujinFolderName(rawName: String): ParsedFolderInfo =
            DoujinFolderNameParser.parseDoujinFolderName(rawName)
    }

    suspend fun resolveLiveUrl(url: String, authHeader: String?): String? =
        WebDavLiveUrlResolver.resolveLiveUrl(url, authHeader, client)

    internal fun id3v2Size(bytes: ByteArray): Int = AudioTagCodecs.id3v2Size(bytes)

    private data class ResolvedRemoteTarget(
        val url: String,
        val authHeader: String?,
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private suspend fun resolveTarget(url: String, authHeader: String?): ResolvedRemoteTarget? {
        if (Cloud139Url.isCloud139Url(url)) {
            val resolved = Cloud139Client.resolveUrlSuspend(url) ?: return null
            return ResolvedRemoteTarget(resolved, null)
        }
        if (QuarkUrl.isQuarkUrl(url)) {
            val resolved = QuarkClient.resolveUrlSuspend(url) ?: return null
            return ResolvedRemoteTarget(resolved, null, QuarkClient.currentDownloadHeaders())
        }
        return ResolvedRemoteTarget(url, authHeader)
    }

    private fun resolveTargetBlocking(url: String, authHeader: String?): ResolvedRemoteTarget? {
        if (Cloud139Url.isCloud139Url(url)) {
            val resolved = Cloud139Client.resolveUrlBlocking(url) ?: return null
            return ResolvedRemoteTarget(resolved, null)
        }
        if (QuarkUrl.isQuarkUrl(url)) {
            val resolved = QuarkClient.resolveUrlBlocking(url) ?: return null
            return ResolvedRemoteTarget(resolved, null, QuarkClient.currentDownloadHeaders())
        }
        return ResolvedRemoteTarget(url, authHeader)
    }

    suspend fun fetchHeader(
        url: String,
        authHeader: String?,
        targetSize: Int = DEFAULT_HEADER_SIZE,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            if (SmbUrl.isSmbUrl(url)) {
                return@withContext fetchSmbHeader(url, targetSize)
            }
            val target = resolveTarget(url, authHeader) ?: return@withContext ByteArray(0)
            try {
                val req =
                    Request.Builder()
                        .url(target.url)
                        .header("Range", "bytes=0-${targetSize - 1}")
                        .apply {
                            if (target.authHeader != null) header("Authorization", target.authHeader)
                            for ((k, v) in target.extraHeaders) header(k, v)
                        }
                        .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 206) return@use ByteArray(0)
                    val body = resp.body ?: return@use ByteArray(0)
                    val source = body.source()
                    val buffer = Buffer()
                    var total = 0L
                    val maxRead = targetSize.toLong()
                    while (total < maxRead) {
                        val read = source.read(buffer, minOf(maxRead - total, 16384L))
                        if (read == -1L) break
                        total += read
                    }
                    val firstBatch = buffer.readByteArray()

                    // 如果是 ID3v2 标签且总大小超过当前已读内容但在 2MB 以内，补充拉取完整 ID3 头 + 4096 字节音频帧
                    val fullTagSize = id3v2Size(firstBatch)
                    if (fullTagSize > firstBatch.size && fullTagSize <= 2 * 1024 * 1024) {
                        return@use fetchRemainingBytes(url, authHeader, fullTagSize + 4096)
                            ?: firstBatch
                    }
                    firstBatch
                }
            } catch (e: Exception) {
                L.w(e, "Failed to fetch header for $url")
                ByteArray(0)
            }
        }

    suspend fun fetchRange(url: String, authHeader: String?, start: Long, end: Long): ByteArray =
        withContext(Dispatchers.IO) {
            if (start < 0 || end < start) return@withContext ByteArray(0)
            if (SmbUrl.isSmbUrl(url)) {
                val share = SmbUrl.extractShare(url) ?: return@withContext ByteArray(0)
                val relPath = SmbUrl.extractRelativePath(url)
                val len = (end - start + 1L).coerceAtMost(4L * 1024 * 1024).toInt()
                return@withContext runCatching {
                    SmbClient.instance?.readRange(share, relPath, start, len) ?: ByteArray(0)
                }.getOrDefault(ByteArray(0))
            }
            val target = resolveTarget(url, authHeader) ?: return@withContext ByteArray(0)
            runCatching {
                    val req =
                        Request.Builder()
                            .url(target.url)
                            .header("Range", "bytes=$start-$end")
                            .apply {
                                if (target.authHeader != null) header("Authorization", target.authHeader)
                                for ((k, v) in target.extraHeaders) header(k, v)
                            }
                            .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.code == 206 || resp.isSuccessful) {
                            val body = resp.body ?: return@use ByteArray(0)
                            val expectedLen =
                                (end - start + 1L).coerceAtMost(4L * 1024 * 1024).toInt()
                            val source = body.source()
                            val buffer = Buffer()
                            var total = 0L
                            while (total < expectedLen) {
                                val read =
                                    source.read(
                                        buffer,
                                        minOf((expectedLen - total).toLong(), 32768L),
                                    )
                                if (read == -1L) break
                                total += read
                            }
                            buffer.readByteArray()
                        } else ByteArray(0)
                    }
                }
                .getOrDefault(ByteArray(0))
        }

    suspend fun parseAt(
        url: String,
        authHeader: String?,
        file: WebDavFileInfo,
    ): WebDavParsedMetadata {
        if (ZipUrl.isZipUrl(url)) {
            return parseTags(file, ByteArray(0))
        }
        var effectiveUrl = url
        var effectiveFile = file
        var head = fetchHeader(effectiveUrl, authHeader)

        if (
            head.isEmpty() &&
                !Cloud139Url.isCloud139Url(url) &&
                !SmbUrl.isSmbUrl(url) &&
                !QuarkUrl.isQuarkUrl(url)
        ) {
            val liveUrl = resolveLiveUrl(url, authHeader)
            if (liveUrl != null && liveUrl != url) {
                val newHead = fetchHeader(liveUrl, authHeader)
                if (newHead.isNotEmpty()) {
                    effectiveUrl = liveUrl
                    effectiveFile = file.copy(url = liveUrl)
                    head = newHead
                }
            }
        }

        val id3Size = id3v2Size(head)
        val mp4Base =
            when {
                isMp4ContainerAt(head, 0) -> 0
                id3Size > 0 && isMp4ContainerAt(head, id3Size) -> id3Size
                else -> -1
            }
        if (mp4Base >= 0) {
            return resolveMp4(effectiveUrl, authHeader, effectiveFile, head, mp4Base)
        }

        if (id3Size > 0 && id3Size >= head.size && effectiveFile.size > id3Size) {
            val audioStart = id3Size.toLong()
            val audioEnd = (audioStart + 8191L).coerceAtMost(effectiveFile.size - 1L)
            val audioHead = fetchRange(effectiveUrl, authHeader, audioStart, audioEnd)
            // 有些 .mp3 实际是带 ID3 头的 m4a，标签比 head 还大，只能从标签之后探测
            if (isMp4ContainerAt(audioHead, 0)) {
                return resolveMp4(effectiveUrl, authHeader, effectiveFile, head, id3Size)
            }
            if (audioHead.isNotEmpty()) {
                return parseTags(
                    effectiveFile,
                    head,
                    tail = null,
                    moov = null,
                    audioHead = audioHead,
                )
            }
        }

        val meta = parseTags(effectiveFile, head)
        // STREAMINFO 里总采样数为 0（流式编码产物）时，用尾部最后一个帧头推算总采样数
        if (meta.durationMs <= 0L && effectiveFile.size > 0L && AudioTagCodecs.isFlacContainer(head)) {
            val tail = fetchTail(effectiveUrl, authHeader, effectiveFile.size)
            val estimated = estimateFlacDurationFromTail(tail, meta.sampleRateHz)
            if (estimated > 0L) {
                return meta.copy(durationMs = estimated)
            }
        }
        return meta
    }

    /**
     * MP4 元数据解析：moov 可能在 head 内、head 之后（ID3 前缀/大文件）、或文件尾部。 [base] 是 MP4 起始偏移（普通文件为 0，带 ID3 头的 m4a
     * 为标签长度）。
     */
    private suspend fun resolveMp4(
        url: String,
        authHeader: String?,
        file: WebDavFileInfo,
        head: ByteArray,
        base: Int,
    ): WebDavParsedMetadata {
        if (base + 8 <= head.size) {
            val moovInfo = findMoovAtom(head, base)
            if (moovInfo != null) {
                val availableInHead = head.size - moovInfo.atomOffset
                if (
                    moovInfo.declaredSize > availableInHead &&
                        moovInfo.declaredSize <= 4L * 1024 * 1024
                ) {
                    val start = moovInfo.atomOffset.toLong()
                    val maxEnd = if (file.size > 0L) file.size - 1L else Long.MAX_VALUE
                    val end =
                        (moovInfo.atomOffset + moovInfo.declaredSize - 1L).coerceAtMost(maxEnd)
                    val fullMoovBytes = fetchRange(url, authHeader, start, end)
                    if (fullMoovBytes.isNotEmpty()) {
                        return parseTags(
                            file,
                            head,
                            tail = null,
                            moov = fullMoovBytes,
                            mp4HintOffset = base,
                        )
                    }
                }
                return parseTags(file, head, mp4HintOffset = base)
            }
        }

        if (file.size > 0L) {
            // head 里没有 moov：它通常在文件尾部。moov 经常比 256KB 尾巴还大，只取尾巴连 mvhd
            // 都碰不到，所以先算前一个顶层 atom（一般是 mdat）的结束偏移，从那里取 moov。
            val moovStart =
                if (base + 8 <= head.size) {
                    nextTopLevelAtomOffset(head, file.size, base)
                } else {
                    base.toLong()
                }
            if (moovStart in 1 until file.size) {
                val probeEnd = (moovStart + MOOV_PROBE_SIZE - 1L).coerceAtMost(file.size - 1L)
                val chunk = fetchRange(url, authHeader, moovStart, probeEnd)
                if (chunk.isNotEmpty()) {
                    val found =
                        findMoovAtom(chunk)
                            ?: findMoovAtomAnywhere(
                                chunk,
                                endsAtBufferEnd = probeEnd == file.size - 1L,
                            )
                    if (found != null) {
                        return parseTags(file, head, moov = chunk, mp4HintOffset = base)
                    }
                }
            }
            val tail = fetchTail(url, authHeader, file.size)
            if (tail.isNotEmpty()) {
                return parseTags(file, head, tail = tail, mp4HintOffset = base)
            }
        }
        return parseTags(file, head, mp4HintOffset = base)
    }

    private fun fetchSmbHeader(url: String, targetSize: Int): ByteArray {
        val share = SmbUrl.extractShare(url) ?: return ByteArray(0)
        val relPath = SmbUrl.extractRelativePath(url)
        val smb = SmbClient.instance ?: return ByteArray(0)
        return try {
            val firstBatch = smb.readRange(share, relPath, 0L, targetSize)
            val fullTagSize = id3v2Size(firstBatch)
            if (fullTagSize > firstBatch.size && fullTagSize <= 2 * 1024 * 1024) {
                smb.readRange(share, relPath, 0L, fullTagSize + 4096)
            } else {
                firstBatch
            }
        } catch (e: Exception) {
            L.w(e, "Failed to fetch SMB header for $url")
            ByteArray(0)
        }
    }

    private fun fetchRemainingBytes(url: String, authHeader: String?, fullSize: Int): ByteArray? {
        if (SmbUrl.isSmbUrl(url)) {
            val share = SmbUrl.extractShare(url) ?: return null
            val relPath = SmbUrl.extractRelativePath(url)
            return runCatching {
                SmbClient.instance?.readRange(share, relPath, 0L, fullSize)
            }.getOrNull()
        }
        val target = resolveTargetBlocking(url, authHeader) ?: return null
        val req =
            Request.Builder()
                .url(target.url)
                .header("Range", "bytes=0-${fullSize - 1}")
                .apply {
                    if (target.authHeader != null) header("Authorization", target.authHeader)
                    for ((k, v) in target.extraHeaders) header(k, v)
                }
                .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return@use null
                val body = resp.body ?: return@use null
                val source = body.source()
                val buffer = Buffer()
                var total = 0L
                val maxRead = fullSize.toLong()
                while (total < maxRead) {
                    val read = source.read(buffer, minOf(maxRead - total, 32768L))
                    if (read == -1L) break
                    total += read
                }
                buffer.readByteArray()
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun fetchTail(
        url: String,
        authHeader: String?,
        fileSize: Long,
        size: Int = DEFAULT_HEADER_SIZE,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            if (size <= 0 || fileSize <= 0L) return@withContext ByteArray(0)
            if (SmbUrl.isSmbUrl(url)) {
                val share = SmbUrl.extractShare(url) ?: return@withContext ByteArray(0)
                val relPath = SmbUrl.extractRelativePath(url)
                val start = (fileSize - size).coerceAtLeast(0L)
                val len = (fileSize - start).coerceAtMost(4L * 1024 * 1024).toInt()
                return@withContext runCatching {
                    SmbClient.instance?.readRange(share, relPath, start, len) ?: ByteArray(0)
                }.getOrDefault(ByteArray(0))
            }
            val target = resolveTarget(url, authHeader) ?: return@withContext ByteArray(0)

            // 优先 Range: bytes=-$size
            val firstReq =
                Request.Builder()
                    .url(target.url)
                    .header("Range", "bytes=-$size")
                    .apply {
                        if (target.authHeader != null) header("Authorization", target.authHeader)
                        for ((k, v) in target.extraHeaders) header(k, v)
                    }
                    .build()

            val firstBytes =
                runCatching {
                        client.newCall(firstReq).execute().use { resp ->
                            if (resp.code == 206 || resp.isSuccessful) {
                                resp.body?.bytes() ?: ByteArray(0)
                            } else {
                                ByteArray(0)
                            }
                        }
                    }
                    .getOrDefault(ByteArray(0))

            if (firstBytes.isNotEmpty()) {
                return@withContext firstBytes
            }

            // 若 fileSize > size 且响应非 206/为空，退回 bytes=${(fileSize -
            // size).coerceAtLeast(0)}-${fileSize - 1}
            if (fileSize > size) {
                val start = (fileSize - size).coerceAtLeast(0)
                val end = fileSize - 1
                val fallbackReq =
                    Request.Builder()
                        .url(target.url)
                        .header("Range", "bytes=$start-$end")
                        .apply {
                            if (target.authHeader != null) header("Authorization", target.authHeader)
                            for ((k, v) in target.extraHeaders) header(k, v)
                        }
                        .build()

                val fallbackBytes =
                    runCatching {
                            client.newCall(fallbackReq).execute().use { resp ->
                                if (resp.code == 206 || resp.isSuccessful) {
                                    resp.body?.bytes() ?: ByteArray(0)
                                } else {
                                    ByteArray(0)
                                }
                            }
                        }
                        .getOrDefault(ByteArray(0))

                return@withContext fallbackBytes
            }

            ByteArray(0)
        }

    fun parseTags(
        file: WebDavFileInfo,
        bytes: ByteArray,
        tail: ByteArray? = null,
        moov: ByteArray? = null,
        audioHead: ByteArray? = null,
        mp4HintOffset: Int = -1,
    ): WebDavParsedMetadata {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var lyrics: String? = null
        var albumArtist: String? = null
        var genre: String? = null
        var year: String? = null
        var comment: String? = null
        var description: String? = null
        var summary: String? = null
        var trackNo = 0
        var trackTotal = 0
        var discNo = 0
        var discTotal = 0
        var durationMs = 0L
        var sampleRateHz = 44100
        var bitrateKbps = 320

        // 探测 FLAC 偏移量（支持开头即 fLaC，或跳过 ID3v2 后的 fLaC）
        var flacOffset = -1
        if (
            bytes.size >= 4 &&
                bytes[0] == 'f'.code.toByte() &&
                bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'a'.code.toByte() &&
                (bytes[3] == 'C'.code.toByte() || bytes[3] == 'c'.code.toByte())
        ) {
            flacOffset = 0
        } else if (
            bytes.size >= 14 &&
                bytes[0] == 'I'.code.toByte() &&
                bytes[1] == 'D'.code.toByte() &&
                bytes[2] == '3'.code.toByte()
        ) {
            val tagSize = id3v2Size(bytes)
            if (tagSize > 0 && tagSize + 4 <= bytes.size) {
                if (
                    bytes[tagSize] == 'f'.code.toByte() &&
                        bytes[tagSize + 1] == 'L'.code.toByte() &&
                        bytes[tagSize + 2] == 'a'.code.toByte()
                ) {
                    flacOffset = tagSize
                }
            }
        }

        // 探测 MP4 基址（可为 0，也可位于 ID3v2 标签之后；hint 允许超出 head 范围）
        val mp4Base =
            when {
                mp4HintOffset >= 0 -> mp4HintOffset
                isMp4ContainerAt(bytes, 0) -> 0
                id3v2Size(bytes).let { it > 0 && isMp4ContainerAt(bytes, it) } -> id3v2Size(bytes)
                else -> -1
            }

        if (mp4Base >= 0) {
            val mp4Meta = AudioTagCodecs.parseMp4(bytes, mp4Base, tail, moov)
            title = mp4Meta.title
            artist = mp4Meta.artist
            album = mp4Meta.album
            albumArtist = mp4Meta.albumArtist
            genre = cleanGenre(mp4Meta.genre)
            lyrics = mp4Meta.lyrics
            year = mp4Meta.year
            comment = mp4Meta.comment
            description = mp4Meta.description
            trackNo = mp4Meta.trackNo
            trackTotal = mp4Meta.trackTotal
            discNo = mp4Meta.discNo
            discTotal = mp4Meta.discTotal
            durationMs = mp4Meta.durationMs
        } else if (flacOffset >= 0) {
            durationMs = AudioTagCodecs.parseFlacDurationAt(bytes, flacOffset)
            sampleRateHz = AudioTagCodecs.parseFlacSampleRateAt(bytes, flacOffset)
            val flac = AudioTagCodecs.parseFlacCommentsAt(bytes, flacOffset)
            title = flac["TITLE"]
            artist = flac["ARTIST"]
            album = flac["ALBUM"]
            lyrics = flac["LYRICS"] ?: flac["UNSYNCEDLYRICS"]
            albumArtist = flac["ALBUMARTIST"] ?: flac["ALBUM_ARTIST"] ?: flac["ALBUM ARTIST"]
            genre = cleanGenre(flac["GENRE"])
            year = flac["DATE"] ?: flac["YEAR"]
            comment = flac["COMMENT"]
            description = flac["DESCRIPTION"]
            summary = flac["SUMMARY"]

            val trkPair = parseNumberAndTotal(flac["TRACKNUMBER"])
            trackNo = trkPair.first
            trackTotal =
                if (trkPair.second > 0) trkPair.second
                else (flac["TRACKTOTAL"]?.trim()?.toIntOrNull() ?: 0)

            val discPair = parseNumberAndTotal(flac["DISCNUMBER"])
            discNo = discPair.first
            discTotal =
                if (discPair.second > 0) discPair.second
                else (flac["DISCTOTAL"]?.trim()?.toIntOrNull() ?: 0)
        } else if (
            bytes.size >= 10 &&
                bytes[0] == 'I'.code.toByte() &&
                bytes[1] == 'D'.code.toByte() &&
                bytes[2] == '3'.code.toByte()
        ) {
            val id3 = AudioTagCodecs.parseId3v2(bytes)
            title = id3["TIT2"] ?: id3["TT2"]
            artist = id3["TPE1"] ?: id3["TP1"]
            album = id3["TALB"] ?: id3["TAL"]
            lyrics = id3["USLT"] ?: id3["ULT"]
            albumArtist = id3["TPE2"] ?: id3["TP2"]
            genre = cleanGenre(id3["TCON"] ?: id3["TCO"])
            year = id3["TDRC"] ?: id3["TYER"] ?: id3["TDAT"]
            comment = id3["COMM"] ?: id3["COM"]
            description = id3["TIT3"] ?: id3["TDES"]

            val trkPair = parseNumberAndTotal(id3["TRCK"] ?: id3["TRK"])
            trackNo = trkPair.first
            trackTotal = trkPair.second

            val discPair = parseNumberAndTotal(id3["TPOS"] ?: id3["TPA"])
            discNo = discPair.first
            discTotal = discPair.second

            val tlenStr = id3["TLEN"]
            val parsedTlen = tlenStr?.trim()?.toLongOrNull()
            if (parsedTlen != null && parsedTlen > 0L) {
                durationMs = parsedTlen
            } else {
                val tagSize = id3v2Size(bytes)
                durationMs = estimateMp3Duration(bytes, tagSize, file.size, audioHead)
            }
        } else if (
            bytes.size >= 4 &&
                bytes[0] == 'O'.code.toByte() &&
                bytes[1] == 'g'.code.toByte() &&
                bytes[2] == 'g'.code.toByte() &&
                bytes[3] == 'S'.code.toByte()
        ) {
            val ogg = AudioTagCodecs.parseOggComments(bytes)
            title = ogg["TITLE"]
            artist = ogg["ARTIST"]
            album = ogg["ALBUM"]
            lyrics = ogg["LYRICS"] ?: ogg["UNSYNCEDLYRICS"]
            albumArtist = ogg["ALBUMARTIST"] ?: ogg["ALBUM_ARTIST"] ?: ogg["ALBUM ARTIST"]
            genre = cleanGenre(ogg["GENRE"])
            year = ogg["DATE"] ?: ogg["YEAR"]
            comment = ogg["COMMENT"]
            description = ogg["DESCRIPTION"]
            summary = ogg["SUMMARY"]

            val trkPair = parseNumberAndTotal(ogg["TRACKNUMBER"])
            trackNo = trkPair.first
            trackTotal =
                if (trkPair.second > 0) trkPair.second
                else (ogg["TRACKTOTAL"]?.trim()?.toIntOrNull() ?: 0)

            val discPair = parseNumberAndTotal(ogg["DISCNUMBER"])
            discNo = discPair.first
            discTotal =
                if (discPair.second > 0) discPair.second
                else (ogg["DISCTOTAL"]?.trim()?.toIntOrNull() ?: 0)

            val durTag = ogg["DURATION"] ?: ogg["LENGTH"] ?: ogg["TOTAL_TIME"]
            if (!durTag.isNullOrBlank()) {
                durationMs = parseTimeStringToMs(durTag)
            }
            if (durationMs <= 0L) {
                val needleVorbis =
                    byteArrayOf(
                        0x01,
                        'v'.code.toByte(),
                        'o'.code.toByte(),
                        'r'.code.toByte(),
                        'b'.code.toByte(),
                        'i'.code.toByte(),
                        's'.code.toByte(),
                    )
                val vorbisPos = AudioTagCodecs.indexOf(bytes, needleVorbis)
                if (vorbisPos >= 0 && vorbisPos + 27 <= bytes.size) {
                    sampleRateHz = AudioTagCodecs.readLe32(bytes, vorbisPos + 11)
                    val nominalBitrate = AudioTagCodecs.readLe32(bytes, vorbisPos + 19)
                    if (nominalBitrate > 0 && file.size > 0L) {
                        durationMs = (file.size * 8000L) / nominalBitrate.toLong()
                    }
                }
            }
        } else if (AudioTagCodecs.isWavContainer(bytes)) {
            val wavInfo = AudioTagCodecs.parseWav(bytes, file.size)
            durationMs = wavInfo.first
            sampleRateHz = wavInfo.second
            bitrateKbps = wavInfo.third
        }

        // 碟号兜底提取（支持 CD1, Disc 2, [Disc 1] 等文件夹或文件名命名）
        if (discNo <= 0) {
            val discRegex = Regex("""(?i)(?:disc|cd|disk)\s*([0-9]{1,2})""")
            val parentMatch = discRegex.find(file.parentDirName)
            if (parentMatch != null) {
                discNo = parentMatch.groupValues[1].toIntOrNull() ?: 0
            } else {
                val fileMatch = discRegex.find(file.name)
                if (fileMatch != null) {
                    discNo = fileMatch.groupValues[1].toIntOrNull() ?: 0
                }
            }
        }

        // 格式规格与比特率计算
        val ext = file.name.substringAfterLast('.', "").uppercase().ifEmpty { "UNKNOWN" }
        bitrateKbps =
            if (durationMs > 0 && file.size > 0) {
                val br = ((file.size * 8L) / durationMs).toInt()
                when (ext) {
                    "FLAC",
                    "WAV",
                    "APE" -> if (br in 200..9999) br else 850
                    else -> if (br in 32..500) br else 320
                }
            } else {
                when (ext) {
                    "FLAC" -> 850
                    "WAV" -> 1411
                    else -> 320
                }
            }

        // 智能定位真实专辑文件夹（跳过特典、Disc 1 等目录）
        val targetDir = resolveTargetDirName(file)

        // 收集父级及祖先目录的结构化信息（自底向上多级目录探测提取）
        val segments = file.path.split('/').filter { it.isNotBlank() }
        val dirSegments = if (segments.isNotEmpty()) segments.dropLast(1) else emptyList()

        val candidateDirs = mutableListOf<String>()
        if (targetDir.isNotBlank() && !isDisallowedName(targetDir)) {
            candidateDirs.add(targetDir)
        }
        if (
            file.parentDirName.isNotBlank() &&
                !isDisallowedName(file.parentDirName) &&
                !candidateDirs.contains(file.parentDirName.trim())
        ) {
            candidateDirs.add(file.parentDirName.trim())
        }
        for (seg in dirSegments.reversed()) {
            val cleanSeg = seg.trim()
            if (!isDisallowedName(cleanSeg) && !candidateDirs.contains(cleanSeg)) {
                candidateDirs.add(cleanSeg)
            }
        }

        var folderInfo = ParsedFolderInfo(null, null, null, null)
        for (dir in candidateDirs) {
            val info = parseDoujinFolderName(dir)
            val dirIsAlbumRoot = isStandardAlbumDir(dir)
            folderInfo =
                ParsedFolderInfo(
                    circle = folderInfo.circle ?: info.circle,
                    rjCode = folderInfo.rjCode ?: info.rjCode,
                    albumName =
                        folderInfo.albumName
                            ?: info.albumName?.takeIf { dirIsAlbumRoot || !isBonusDirName(dir) },
                    cvs = folderInfo.cvs ?: info.cvs,
                )
            if (
                folderInfo.circle != null &&
                    folderInfo.cvs != null &&
                    folderInfo.albumName != null &&
                    folderInfo.rjCode != null
            ) {
                break
            }
        }

        // RJ/BJ 编号递归回溯探测（沿文件路径从底向上探测父级目录及当前文件）
        val rjCode = RjCodeExtractor.extract(file.path) ?: folderInfo.rjCode

        val nameNoExt = file.name.substringBeforeLast('.')
        if (title.isNullOrBlank() || isDisallowedName(title)) {
            if (nameNoExt.contains(" - ")) {
                val parts = nameNoExt.split(" - ", limit = 2)
                if (artist.isNullOrBlank() || isDisallowedName(artist)) artist = parts[0].trim()
                title = parts[1].trim()
            } else {
                title =
                    nameNoExt.replace(Regex("""^\d+[\s._-]+"""), "").trim().ifBlank { nameNoExt }
            }
        }

        // 制作社团 (albumArtist) 与声优 (artists) 严格分离解耦：
        // 1. 社团：严格绑定制作社团（提取自内嵌标签 TPE2/ALBUMARTIST，若缺失或为 Unknown 则从父级/祖先级目录提取作为兜底，严禁将 CV 声优作为社团）
        val parsedCircle = folderInfo.circle?.takeIf { !isDisallowedName(it) }
        val rawAlbumArtist = albumArtist?.takeIf { !isDisallowedName(it) } ?: parsedCircle
        val finalAlbumArtist =
            rawAlbumArtist?.let { ArtistNormalizer.normalize(it) }?.takeIf { !isDisallowedName(it) }

        // 2. 声优：提取声优（TPE1/ARTIST），若内嵌缺失或为 Unknown 则尝试从目录中提取声优，调用 ArtistSplitter 规范化切分
        val rawArtistsSource = artist?.takeIf { !isDisallowedName(it) } ?: folderInfo.cvs

        var artistsList =
            if (!rawArtistsSource.isNullOrBlank() && !isDisallowedName(rawArtistsSource)) {
                ArtistSplitter.splitAndNormalize(rawArtistsSource)
            } else emptyList()

        // 如果声优仍为空，兜底使用制作社团或目录名称，严禁回退为 Unknown
        val fallbackArtist =
            finalAlbumArtist
                ?: folderInfo.albumName?.takeIf { !isDisallowedName(it) }
                ?: targetDir.takeIf { !isDisallowedName(it) }
                ?: file.parentDirName.takeIf { !isDisallowedName(it) }
                ?: title.takeIf { !it.isNullOrBlank() && !isDisallowedName(it) }
                ?: "Audio Drama"

        if (artistsList.isEmpty()) {
            val normalizedFallback = ArtistNormalizer.normalize(fallbackArtist) ?: fallbackArtist
            artistsList = listOf(normalizedFallback)
        }

        val finalArtistString = artistsList.joinToString(" / ")

        // 专辑名称（优先内嵌合法标签 -> 格式化后的纯作品名 -> 目标目录名 -> 父目录名 -> 标题，严禁回退为 Unknown）
        val finalAlbum: String =
            if (!album.isNullOrBlank() && !isDisallowedName(album)) {
                album.trim()
            } else if (
                !folderInfo.albumName.isNullOrBlank() && !isDisallowedName(folderInfo.albumName)
            ) {
                folderInfo.albumName
            } else if (targetDir.isNotBlank() && !isDisallowedName(targetDir)) {
                targetDir.trim()
            } else if (file.parentDirName.isNotBlank() && !isDisallowedName(file.parentDirName)) {
                file.parentDirName.trim()
            } else {
                title.takeIf { !it.isNullOrBlank() && !isDisallowedName(it) } ?: "Audio Drama"
            }

        // 年份只保留合法年份或原串
        val finalYear =
            year
                ?.takeIf { it.isNotBlank() }
                ?.let { y -> Regex("""\b(19\d{2}|20\d{2})\b""").find(y)?.value ?: y.trim() }

        return WebDavParsedMetadata(
            title = title,
            artist = finalArtistString,
            artists = artistsList,
            album = finalAlbum,
            track = if (trackNo > 0) trackNo else null,
            durationMs = durationMs,
            lyrics = lyrics,
            albumArtist = finalAlbumArtist,
            genre = genre?.takeIf { it.isNotBlank() },
            year = finalYear,
            trackNo = trackNo,
            trackTotal = trackTotal,
            discNo = discNo,
            discTotal = discTotal,
            bitrateKbps = bitrateKbps,
            sampleRateHz = sampleRateHz,
            format = ext,
            comment = comment?.takeIf { it.isNotBlank() },
            description = description?.takeIf { it.isNotBlank() },
            summary = summary?.takeIf { it.isNotBlank() },
            rjCode = rjCode,
        )
    }

    private fun normalizeArtistName(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val trimmed = name.trim()
        if (isDisallowedName(trimmed)) return null
        return ArtistNormalizer.normalize(trimmed)
    }

    private fun isDisallowedName(name: String?): Boolean =
        DoujinFolderNameParser.isDisallowedName(name)

    // 智能定位真实的作品根目录名（如果父目录是“特典/Disc 1”，向上提取）
    private fun resolveTargetDirName(file: WebDavFileInfo): String {
        val parent = file.parentDirName.trim()
        val segments = file.path.split('/').filter { it.isNotBlank() }
        val dirSegments = if (segments.isNotEmpty()) segments.dropLast(1) else emptyList()

        // 1. 如果路径中存在带 RJ 特征或社团中括号特征的目录，直接精准锁定该目录为专辑根目录
        for (seg in dirSegments.reversed()) {
            val cleanSeg = seg.trim()
            if (!isDisallowedName(cleanSeg) && isStandardAlbumDir(cleanSeg)) {
                return cleanSeg
            }
        }

        // 2. 如果当前父目录有效且不是特典/CD等子目录，优先直接用
        if (parent.isNotBlank() && !isDisallowedName(parent)) {
            return parent
        }

        // 3. 倒序寻找第一个非黑名单且有意义的目录
        for (seg in dirSegments.reversed()) {
            val cleanSeg = seg.trim()
            if (!isDisallowedName(cleanSeg)) {
                if (isBonusDirName(cleanSeg) && !isStandardAlbumDir(cleanSeg)) continue
                return cleanSeg
            }
        }
        return parent
    }

    fun parseDirectoryFallback(dirName: String): WebDavParsedMetadata {
        val folderInfo = parseDoujinFolderName(dirName)
        val rjCode = folderInfo.rjCode
        val finalAlbum =
            folderInfo.albumName?.takeIf { it.isNotBlank() && !isDisallowedName(it) }
                ?: dirName.trim()
        val finalAlbumArtist =
            folderInfo.circle
                ?.let { ArtistNormalizer.normalize(it) }
                ?.takeIf { !isDisallowedName(it) }

        val artistsList =
            if (!folderInfo.cvs.isNullOrBlank()) {
                ArtistSplitter.splitAndNormalize(folderInfo.cvs)
            } else emptyList()

        val fallbackArtist =
            finalAlbumArtist ?: dirName.takeIf { !isDisallowedName(it) } ?: "Audio Drama"
        val finalArtistsList =
            if (artistsList.isEmpty()) {
                val normalizedFallback =
                    ArtistNormalizer.normalize(fallbackArtist) ?: fallbackArtist
                listOf(normalizedFallback)
            } else {
                artistsList
            }

        return WebDavParsedMetadata(
            title = finalAlbum,
            artist = finalArtistsList.joinToString(" / "),
            artists = finalArtistsList,
            album = finalAlbum,
            albumArtist = finalAlbumArtist,
            rjCode = rjCode,
        )
    }

    internal fun parseDoujinFolderName(rawName: String): ParsedFolderInfo =
        Companion.parseDoujinFolderName(rawName)

    private fun parseNumberAndTotal(raw: String?): Pair<Int, Int> {
        if (raw.isNullOrBlank()) return Pair(0, 0)
        val trimmed = raw.trim()
        val slashOrOf =
            if (trimmed.contains('/')) {
                trimmed.split('/')
            } else if (trimmed.contains(Regex("""(?i)\bof\b"""))) {
                trimmed.split(Regex("""(?i)\bof\b"""))
            } else {
                null
            }

        if (slashOrOf != null) {
            val no = Regex("""\d+""").find(slashOrOf.getOrNull(0) ?: "")?.value?.toIntOrNull() ?: 0
            val total =
                Regex("""\d+""").find(slashOrOf.getOrNull(1) ?: "")?.value?.toIntOrNull() ?: 0
            return Pair(no, total)
        }

        val no = Regex("""\d+""").find(trimmed)?.value?.toIntOrNull() ?: 0
        return Pair(no, 0)
    }

    private fun cleanGenre(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var cleaned = raw.trim()
        if (cleaned.startsWith("(") && cleaned.contains(")")) {
            val after = cleaned.substringAfter(")").trim()
            if (after.isNotEmpty()) {
                cleaned = after
            }
        }
        return cleaned.takeIf { it.isNotBlank() }
    }

    internal fun estimateMp3Duration(
        bytes: ByteArray,
        tagEnd: Int,
        fileSize: Long,
        audioHead: ByteArray? = null,
    ): Long = AudioDurationEstimator.estimateMp3Duration(bytes, tagEnd, fileSize, audioHead)

    internal fun isMp4ContainerAt(bytes: ByteArray, offset: Int): Boolean =
        AudioTagCodecs.isMp4ContainerAt(bytes, offset)

    internal fun findMoovAtom(bytes: ByteArray, startOffset: Int = 0): MoovAtomInfo? =
        AudioTagCodecs.findMoovAtom(bytes, startOffset)

    /** head 里最后一个越界 atom 的结束偏移，也就是下一个顶层 atom 的起点。 典型布局 ftyp + (free) + mdat + moov 里可以直接得到 moov 的偏移。 */
    internal fun nextTopLevelAtomOffset(
        bytes: ByteArray,
        fileSize: Long,
        startOffset: Int = 0,
    ): Long = AudioTagCodecs.nextTopLevelAtomOffset(bytes, fileSize, startOffset)

    /**
     * 在任意偏移处按签名查找 moov atom，用于从 mdat 中间开始的尾部缓冲。 [endsAtBufferEnd] 为 true 表示缓冲就是文件尾，此时允许 moov
     * 恰好结束在缓冲末尾。
     */
    internal fun findMoovAtomAnywhere(bytes: ByteArray, endsAtBufferEnd: Boolean): MoovAtomInfo? =
        AudioTagCodecs.findMoovAtomAnywhere(bytes, endsAtBufferEnd)

    /** STREAMINFO 里总采样数为 0 时从文件尾的最后一个帧头推算总采样数。 帧头用 CRC-8 校验，避免把音频数据里的伪同步字当成帧。 */
    internal fun estimateFlacDurationFromTail(tail: ByteArray, sampleRateHz: Int): Long =
        AudioDurationEstimator.estimateFlacDurationFromTail(tail, sampleRateHz)

    internal fun parseTimeStringToMs(timeStr: String): Long =
        AudioDurationEstimator.parseTimeStringToMs(timeStr)
}
