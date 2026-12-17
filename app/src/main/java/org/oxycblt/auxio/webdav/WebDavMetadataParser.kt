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

import java.nio.charset.StandardCharsets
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
        private const val MAX_PLAUSIBLE_MP3_MS = 24L * 3600 * 1000 // 有声书/长音声远超 3 小时，放宽到 24 小时
        private val MOOV_CHILD_TYPES = setOf("mvhd", "trak", "udta", "iods", "meta", "mvex", "free")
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

        private fun isStandardAlbumDir(name: String): Boolean =
            name.startsWith("[") || name.startsWith("【") || ALBUM_ROOT_REGEX.containsMatchIn(name)

        internal fun isBonusDirName(name: String): Boolean =
            BONUS_DIR_REGEX.containsMatchIn(name.trim())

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

    suspend fun resolveLiveUrl(url: String, authHeader: String?): String? =
        WebDavLiveUrlResolver.resolveLiveUrl(url, authHeader, client)

    internal fun id3v2Size(bytes: ByteArray): Int {
        if (bytes.size < 10) return 0
        if (
            bytes[0] != 'I'.code.toByte() ||
                bytes[1] != 'D'.code.toByte() ||
                bytes[2] != '3'.code.toByte()
        )
            return 0
        val synchsafe =
            ((bytes[6].toInt() and 0x7F) shl 21) or
                ((bytes[7].toInt() and 0x7F) shl 14) or
                ((bytes[8].toInt() and 0x7F) shl 7) or
                (bytes[9].toInt() and 0x7F)
        return synchsafe + 10
    }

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
        if (meta.durationMs <= 0L && effectiveFile.size > 0L && isFlacContainer(head)) {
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
            val mp4Meta = parseMp4(bytes, mp4Base, tail, moov)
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
            durationMs = parseFlacDurationAt(bytes, flacOffset)
            sampleRateHz = parseFlacSampleRateAt(bytes, flacOffset)
            val flac = parseFlacCommentsAt(bytes, flacOffset)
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
            val id3 = parseId3v2(bytes)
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
            val ogg = parseOggComments(bytes)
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
                val vorbisPos = indexOf(bytes, needleVorbis)
                if (vorbisPos >= 0 && vorbisPos + 27 <= bytes.size) {
                    sampleRateHz = readLe32(bytes, vorbisPos + 11)
                    val nominalBitrate = readLe32(bytes, vorbisPos + 19)
                    if (nominalBitrate > 0 && file.size > 0L) {
                        durationMs = (file.size * 8000L) / nominalBitrate.toLong()
                    }
                }
            }
        } else if (isWavContainer(bytes)) {
            val wavInfo = parseWav(bytes, file.size)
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

    private fun parseFlacSampleRateAt(bytes: ByteArray, offset: Int): Int {
        if (bytes.size < offset + 42) return 44100
        val sampleRate =
            ((bytes[offset + 18].toInt() and 0xFF) shl 12) or
                ((bytes[offset + 19].toInt() and 0xFF) shl 4) or
                ((bytes[offset + 20].toInt() and 0xF0) ushr 4)
        return if (sampleRate > 0) sampleRate else 44100
    }

    private fun normalizeArtistName(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val trimmed = name.trim()
        if (isDisallowedName(trimmed)) return null
        return ArtistNormalizer.normalize(trimmed)
    }

    private fun isDisallowedName(name: String?): Boolean {
        if (name.isNullOrBlank()) return true
        val lower = name.trim().lowercase()
        return DISALLOWED_ALBUM_NAMES.contains(lower) ||
            CATEGORY_BLACKLIST.contains(lower) ||
            lower.startsWith("webdav") ||
            lower.startsWith("unknown") ||
            lower.startsWith("<unknown>") ||
            Regex("""^(disc|cd)\s*\d+$""").matches(lower)
    }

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

    private fun parseId3v2(bytes: ByteArray): Map<String, String> {
        val tags = mutableMapOf<String, String>()
        val version = bytes[3].toInt()
        var offset = 10
        val isSyncsafe = version >= 4

        while (offset + 10 <= bytes.size) {
            val frameId =
                String(bytes, offset, if (version == 2) 3 else 4, StandardCharsets.ISO_8859_1)
            if (frameId.all { it == '\u0000' } || !frameId.all { it.isLetterOrDigit() }) break

            val headerSize = if (version == 2) 6 else 10
            val frameSize =
                if (version == 2) {
                    ((bytes[offset + 3].toInt() and 0xFF) shl 16) or
                        ((bytes[offset + 4].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 5].toInt() and 0xFF)
                } else if (isSyncsafe) {
                    ((bytes[offset + 4].toInt() and 0x7F) shl 21) or
                        ((bytes[offset + 5].toInt() and 0x7F) shl 14) or
                        ((bytes[offset + 6].toInt() and 0x7F) shl 7) or
                        (bytes[offset + 7].toInt() and 0x7F)
                } else {
                    ((bytes[offset + 4].toInt() and 0xFF) shl 24) or
                        ((bytes[offset + 5].toInt() and 0xFF) shl 16) or
                        ((bytes[offset + 6].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 7].toInt() and 0xFF)
                }

            offset += headerSize
            if (frameSize <= 0 || offset + frameSize > bytes.size) break

            if (frameId.startsWith("T")) {
                val enc = bytes[offset].toInt()
                val charset =
                    when (enc) {
                        1 -> StandardCharsets.UTF_16
                        2 -> StandardCharsets.UTF_16BE
                        3 -> StandardCharsets.UTF_8
                        else -> StandardCharsets.ISO_8859_1
                    }
                val rawText =
                    String(bytes, offset + 1, frameSize - 1, charset).trim {
                        it <= ' ' || it == '\u0000'
                    }
                if (rawText.isNotEmpty()) {
                    // 多个 TPE1 帧表示多位艺术家，直接覆盖会只剩最后一位
                    if (frameId == "TPE1" || frameId == "TP1") {
                        appendArtist(tags, frameId, rawText)
                    } else {
                        tags[frameId] = rawText
                    }
                }
            } else if (frameId == "USLT" || frameId == "ULT") {
                val parsed = parseUsltFrame(bytes, offset, frameSize)
                if (!parsed.isNullOrBlank()) {
                    tags["USLT"] = parsed
                }
            } else if (frameId == "COMM" || frameId == "COM") {
                val parsed = parseUsltFrame(bytes, offset, frameSize)
                if (!parsed.isNullOrBlank()) {
                    tags["COMM"] = parsed
                }
            }
            offset += frameSize
        }
        return tags
    }

    private fun parseUsltFrame(bytes: ByteArray, offset: Int, frameSize: Int): String? {
        if (frameSize < 5) return null
        val enc = bytes[offset].toInt()
        val charset =
            when (enc) {
                1 -> StandardCharsets.UTF_16
                2 -> StandardCharsets.UTF_16BE
                3 -> StandardCharsets.UTF_8
                else -> StandardCharsets.ISO_8859_1
            }
        var p = offset + 4 // skip enc(1) + lang(3)
        val end = offset + frameSize
        val isUtf16 = (enc == 1 || enc == 2)
        while (p < end) {
            if (isUtf16) {
                if (p + 1 < end && bytes[p] == 0.toByte() && bytes[p + 1] == 0.toByte()) {
                    p += 2
                    break
                }
                p += 2
            } else {
                if (bytes[p] == 0.toByte()) {
                    p += 1
                    break
                }
                p += 1
            }
        }
        if (p >= end) return null
        return runCatching {
                String(bytes, p, end - p, charset).trim { it <= ' ' || it == '\u0000' }
            }
            .getOrNull()
    }

    private fun parseFlacCommentsAt(bytes: ByteArray, flacStart: Int): Map<String, String> {
        val tags = mutableMapOf<String, String>()
        var offset = flacStart + 4
        while (offset + 4 <= bytes.size) {
            val blockHeader = bytes[offset].toInt()
            val isLast = (blockHeader and 0x80) != 0
            val blockType = blockHeader and 0x7F
            val length =
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 3].toInt() and 0xFF)
            offset += 4

            if (blockType == 4 && offset + length <= bytes.size) {
                var p = offset
                val vendorLen = readLe32(bytes, p)
                p += 4 + vendorLen
                if (p + 4 <= offset + length) {
                    val count = readLe32(bytes, p)
                    p += 4
                    val maxComments = if (count in 1..100) count else if (count > 100) 100 else 0
                    for (i in 0 until maxComments) {
                        if (p + 4 > offset + length) break
                        val commentLen = readLe32(bytes, p)
                        p += 4
                        if (p + commentLen > offset + length) break
                        val comment = String(bytes, p, commentLen, StandardCharsets.UTF_8)
                        p += commentLen
                        val sep = comment.indexOf('=')
                        if (sep > 0) {
                            val key = comment.substring(0, sep).uppercase()
                            val value = comment.substring(sep + 1)
                            // Vorbis 注释允许重复键，重复 ARTIST 表示多位声优
                            if (key == "ARTIST") {
                                appendArtist(tags, key, value)
                            } else {
                                tags[key] = value
                            }
                        }
                    }
                }
                break
            }
            offset += length
            if (isLast) break
        }
        return tags
    }

    private fun appendArtist(tags: MutableMap<String, String>, key: String, value: String) {
        if (value.isEmpty()) return
        val existing = tags[key]
        tags[key] = if (existing.isNullOrEmpty()) value else "$existing / $value"
    }

    private fun readLe32(b: ByteArray, pos: Int): Int {
        if (pos + 4 > b.size) return 0
        return (b[pos].toInt() and 0xFF) or
            ((b[pos + 1].toInt() and 0xFF) shl 8) or
            ((b[pos + 2].toInt() and 0xFF) shl 16) or
            ((b[pos + 3].toInt() and 0xFF) shl 24)
    }

    private fun readBe32(b: ByteArray, pos: Int): Int {
        if (pos + 4 > b.size) return 0
        return ((b[pos].toInt() and 0xFF) shl 24) or
            ((b[pos + 1].toInt() and 0xFF) shl 16) or
            ((b[pos + 2].toInt() and 0xFF) shl 8) or
            (b[pos + 3].toInt() and 0xFF)
    }

    private fun readBe64(b: ByteArray, pos: Int): Long {
        if (pos + 8 > b.size) return 0L
        return ((b[pos].toLong() and 0xFF) shl 56) or
            ((b[pos + 1].toLong() and 0xFF) shl 48) or
            ((b[pos + 2].toLong() and 0xFF) shl 40) or
            ((b[pos + 3].toLong() and 0xFF) shl 32) or
            ((b[pos + 4].toLong() and 0xFF) shl 24) or
            ((b[pos + 5].toLong() and 0xFF) shl 16) or
            ((b[pos + 6].toLong() and 0xFF) shl 8) or
            (b[pos + 7].toLong() and 0xFF)
    }

    private fun indexOf(src: ByteArray, target: ByteArray): Int {
        for (i in 0..src.size - target.size) {
            var match = true
            for (j in target.indices) {
                if (src[i + j] != target[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }

    private fun parseFlacDurationAt(bytes: ByteArray, offset: Int): Long {
        if (bytes.size < offset + 42) return 0L
        val sampleRate =
            ((bytes[offset + 18].toInt() and 0xFF) shl 12) or
                ((bytes[offset + 19].toInt() and 0xFF) shl 4) or
                ((bytes[offset + 20].toInt() and 0xF0) ushr 4)
        val totalSamples =
            ((bytes[offset + 21].toLong() and 0x0F) shl 32) or
                ((bytes[offset + 22].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 23].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 24].toLong() and 0xFF) shl 8) or
                (bytes[offset + 25].toLong() and 0xFF)

        return if (sampleRate > 0 && totalSamples > 0) {
            (totalSamples * 1000L) / sampleRate
        } else 0L
    }

    internal fun estimateMp3Duration(
        bytes: ByteArray,
        tagEnd: Int,
        fileSize: Long,
        audioHead: ByteArray? = null,
    ): Long {
        if (fileSize <= 0L) return 0L
        val audioSize = (fileSize - tagEnd).coerceAtLeast(0L)
        if (audioSize <= 0L) return 0L

        val (scanBytes, startOffset) =
            if (audioHead != null && audioHead.isNotEmpty()) {
                Pair(audioHead, 0)
            } else {
                Pair(bytes, tagEnd)
            }

        var offset = startOffset
        val maxOffset = minOf(scanBytes.size - 4, startOffset + 32768)
        while (offset <= maxOffset) {
            if (
                (scanBytes[offset].toInt() and 0xFF) == 0xFF &&
                    (scanBytes[offset + 1].toInt() and 0xE0) == 0xE0
            ) {
                val b1 = scanBytes[offset + 1].toInt() and 0xFF
                val b2 = scanBytes[offset + 2].toInt() and 0xFF
                val b3 = scanBytes[offset + 3].toInt() and 0xFF

                val mpegVersion = (b1 ushr 3) and 3
                val layer = (b1 ushr 1) and 3
                if (mpegVersion != 1 && layer != 0) {
                    val bitrateIndex = (b2 ushr 4) and 0x0F
                    val samplingRateIndex = (b2 ushr 2) and 0x03
                    val channelMode = (b3 ushr 6) and 0x03

                    val sampleRate =
                        when (mpegVersion) {
                            3 ->
                                intArrayOf(44100, 48000, 32000, 0).getOrElse(samplingRateIndex) {
                                    0
                                }
                            2 ->
                                intArrayOf(22050, 24000, 16000, 0).getOrElse(samplingRateIndex) {
                                    0
                                }
                            0 ->
                                intArrayOf(11025, 12000, 8000, 0).getOrElse(samplingRateIndex) { 0 }
                            else -> 0
                        }

                    if (sampleRate > 0 && bitrateIndex in 1..14) {
                        val samplesPerFrame =
                            when {
                                layer == 3 -> 384
                                layer == 2 -> 1152
                                mpegVersion == 3 -> 1152
                                else -> 576
                            }

                        // Xing / Info 探测
                        val xingOffsets =
                            when {
                                mpegVersion == 3 ->
                                    if (channelMode == 3) intArrayOf(offset + 21, offset + 17)
                                    else intArrayOf(offset + 36, offset + 32)
                                else ->
                                    if (channelMode == 3) intArrayOf(offset + 13)
                                    else intArrayOf(offset + 21)
                            }

                        for (xo in xingOffsets) {
                            if (xo + 8 <= scanBytes.size) {
                                val tag = String(scanBytes, xo, 4, StandardCharsets.ISO_8859_1)
                                if (tag == "Xing" || tag == "Info") {
                                    val flags = readBe32(scanBytes, xo + 4)
                                    if ((flags and 0x01) != 0 && xo + 12 <= scanBytes.size) {
                                        val frames =
                                            (readBe32(scanBytes, xo + 8).toLong() and 0xFFFFFFFFL)
                                        if (frames > 0L) {
                                            val dur =
                                                (frames * samplesPerFrame * 1000L) / sampleRate
                                            if (dur in 1000L..MAX_PLAUSIBLE_MP3_MS) {
                                                return dur
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // VBRI 探测
                        val vbriOffset = offset + 36
                        if (vbriOffset + 18 <= scanBytes.size) {
                            val tag = String(scanBytes, vbriOffset, 4, StandardCharsets.ISO_8859_1)
                            if (tag == "VBRI") {
                                val frames =
                                    (readBe32(scanBytes, vbriOffset + 14).toLong() and 0xFFFFFFFFL)
                                if (frames > 0L) {
                                    val dur = (frames * samplesPerFrame * 1000L) / sampleRate
                                    if (dur in 1000L..MAX_PLAUSIBLE_MP3_MS) {
                                        return dur
                                    }
                                }
                            }
                        }

                        // CBR 兜底
                        val kbps =
                            if (mpegVersion == 3 && layer == 1) {
                                intArrayOf(
                                    0,
                                    32,
                                    40,
                                    48,
                                    56,
                                    64,
                                    80,
                                    96,
                                    112,
                                    128,
                                    160,
                                    192,
                                    224,
                                    256,
                                    320,
                                )[bitrateIndex]
                            } else if (mpegVersion == 3 && layer == 2) {
                                intArrayOf(
                                    0,
                                    32,
                                    48,
                                    56,
                                    64,
                                    80,
                                    96,
                                    112,
                                    128,
                                    160,
                                    192,
                                    224,
                                    256,
                                    320,
                                    384,
                                )[bitrateIndex]
                            } else {
                                intArrayOf(
                                    0,
                                    8,
                                    16,
                                    24,
                                    32,
                                    40,
                                    48,
                                    56,
                                    64,
                                    80,
                                    96,
                                    112,
                                    128,
                                    144,
                                    160,
                                )[bitrateIndex]
                            }

                        if (kbps > 0) {
                            val dur = (audioSize * 8L * 1000L) / (kbps * 1000L)
                            if (dur in 1000L..MAX_PLAUSIBLE_MP3_MS) {
                                return dur
                            }
                        }
                    }
                }
            }
            offset++
        }
        return 0L
    }

    internal fun isMp4ContainerAt(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 8 > bytes.size) return false
        val brand = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
        return brand == "ftyp" || brand == "moov"
    }

    private data class Mp4Metadata(
        var title: String? = null,
        var artist: String? = null,
        var album: String? = null,
        var albumArtist: String? = null,
        var genre: String? = null,
        var lyrics: String? = null,
        var year: String? = null,
        var comment: String? = null,
        var description: String? = null,
        var trackNo: Int = 0,
        var trackTotal: Int = 0,
        var discNo: Int = 0,
        var discTotal: Int = 0,
        var durationMs: Long = 0L,
    )

    data class MoovAtomInfo(
        val contentOffset: Int,
        val clampedLength: Int,
        val declaredSize: Long,
        val atomOffset: Int,
    )

    internal fun findMoovAtom(bytes: ByteArray, startOffset: Int = 0): MoovAtomInfo? {
        var offset = startOffset.coerceAtLeast(0)
        while (offset + 8 <= bytes.size) {
            val atomSize = readBe32(bytes, offset)
            val atomType = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            val (headerSize, effectiveSize) =
                when {
                    atomSize == 1 -> {
                        if (offset + 16 > bytes.size) break
                        Pair(16, readBe64(bytes, offset + 8))
                    }
                    atomSize == 0 -> {
                        Pair(8, (bytes.size - offset).toLong())
                    }
                    else -> {
                        Pair(8, (atomSize.toLong() and 0xFFFFFFFFL))
                    }
                }

            if (effectiveSize < headerSize) break

            if (atomType == "moov") {
                val available = (bytes.size - (offset + headerSize)).coerceAtLeast(0)
                val clampedLength =
                    (effectiveSize - headerSize).coerceAtMost(available.toLong()).toInt()
                return MoovAtomInfo(
                    contentOffset = offset + headerSize,
                    clampedLength = clampedLength,
                    declaredSize = effectiveSize,
                    atomOffset = offset,
                )
            }

            if (offset + effectiveSize > bytes.size) break
            offset += effectiveSize.toInt()
        }
        return null
    }

    /**
     * head 里最后一个越界 atom 的结束偏移，也就是下一个顶层 atom 的起点。 典型布局 ftyp + (free) + mdat + moov 里可以直接得到 moov 的偏移。
     */
    internal fun nextTopLevelAtomOffset(
        bytes: ByteArray,
        fileSize: Long,
        startOffset: Int = 0,
    ): Long {
        var offset = startOffset.toLong().coerceIn(0L, bytes.size.toLong())
        while (offset + 8L <= bytes.size.toLong()) {
            val o = offset.toInt()
            val sizeField = readBe32(bytes, o).toLong() and 0xFFFFFFFFL
            val headerSize = if (sizeField == 1L) 16L else 8L
            val effective =
                when {
                    sizeField == 1L -> {
                        if (o + 16 <= bytes.size) readBe64(bytes, o + 8) else return -1L
                    }
                    sizeField == 0L -> fileSize - offset
                    else -> sizeField
                }
            if (effective < headerSize) return -1L
            val end = offset + effective
            if (end > bytes.size.toLong()) {
                return if (end < fileSize) end else -1L
            }
            offset = end
        }
        return -1L
    }

    /**
     * 在任意偏移处按签名查找 moov atom，用于从 mdat 中间开始的尾部缓冲。 [endsAtBufferEnd] 为 true 表示缓冲就是文件尾，此时允许 moov
     * 恰好结束在缓冲末尾。
     */
    internal fun findMoovAtomAnywhere(bytes: ByteArray, endsAtBufferEnd: Boolean): MoovAtomInfo? {
        var i = 4
        while (i + 8 <= bytes.size) {
            if (
                bytes[i] == 'm'.code.toByte() &&
                    bytes[i + 1] == 'o'.code.toByte() &&
                    bytes[i + 2] == 'o'.code.toByte() &&
                    bytes[i + 3] == 'v'.code.toByte()
            ) {
                val atomOffset = i - 4
                var headerSize = 8
                var declared = readBe32(bytes, atomOffset).toLong() and 0xFFFFFFFFL
                if (declared == 1L) {
                    headerSize = 16
                    declared = if (i + 12 <= bytes.size) readBe64(bytes, i + 4) else 0L
                }
                if (declared >= headerSize) {
                    val contentOffset = i + 4
                    val contentAvailable = bytes.size - contentOffset
                    val atomEnd = atomOffset.toLong() + declared
                    val fits = atomEnd <= bytes.size.toLong()
                    val endsAtEnd = endsAtBufferEnd && atomEnd == bytes.size.toLong()
                    if (contentAvailable > 0 && (fits || endsAtEnd)) {
                        val clampedLength =
                            (declared - headerSize).coerceAtMost(contentAvailable.toLong()).toInt()
                        if (isPlausibleMoovContent(bytes, contentOffset, clampedLength)) {
                            return MoovAtomInfo(
                                contentOffset = contentOffset,
                                clampedLength = clampedLength,
                                declaredSize = declared,
                                atomOffset = atomOffset,
                            )
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    private fun isPlausibleMoovContent(bytes: ByteArray, start: Int, length: Int): Boolean {
        if (length < 8 || start + 8 > bytes.size) return false
        val childSize = readBe32(bytes, start).toLong() and 0xFFFFFFFFL
        if (childSize < 8L || childSize > length.toLong()) return false
        val childType = String(bytes, start + 4, 4, StandardCharsets.ISO_8859_1)
        return childType in MOOV_CHILD_TYPES
    }

    private fun isFlacContainer(bytes: ByteArray): Boolean {
        if (
            bytes.size >= 4 &&
                bytes[0] == 'f'.code.toByte() &&
                bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'a'.code.toByte() &&
                (bytes[3] == 'C'.code.toByte() || bytes[3] == 'c'.code.toByte())
        ) {
            return true
        }
        if (
            bytes.size >= 10 &&
                bytes[0] == 'I'.code.toByte() &&
                bytes[1] == 'D'.code.toByte() &&
                bytes[2] == '3'.code.toByte()
        ) {
            val tagSize = id3v2Size(bytes)
            if (tagSize > 0 && tagSize + 4 <= bytes.size) {
                return bytes[tagSize] == 'f'.code.toByte() &&
                    bytes[tagSize + 1] == 'L'.code.toByte() &&
                    bytes[tagSize + 2] == 'a'.code.toByte()
            }
        }
        return false
    }

    /** STREAMINFO 里总采样数为 0 时从文件尾的最后一个帧头推算总采样数。 帧头用 CRC-8 校验，避免把音频数据里的伪同步字当成帧。 */
    internal fun estimateFlacDurationFromTail(tail: ByteArray, sampleRateHz: Int): Long {
        if (sampleRateHz <= 0 || tail.size < 16) return 0L
        val maxPlausibleSamples = sampleRateHz.toLong() * 24L * 3600L
        var bestSamples = 0L
        var i = 0
        while (i + 16 <= tail.size) {
            if ((tail[i].toInt() and 0xFF) == 0xFF && (tail[i + 1].toInt() and 0xFE) == 0xF8) {
                val blockSizeCode = (tail[i + 2].toInt() and 0xF0) ushr 4
                val sampleRateCode = tail[i + 2].toInt() and 0x0F
                val decoded = decodeFlacUtf8Number(tail, i + 4)
                if (blockSizeCode != 0 && sampleRateCode != 15 && decoded != null) {
                    val numberOffset = i + 4
                    val (number, numberLength) = decoded
                    var extraOffset = numberOffset + numberLength
                    val (blockSize, blockExtra) = flacBlockSize(blockSizeCode, tail, extraOffset)
                    extraOffset += blockExtra
                    val sampleRateExtra =
                        when (sampleRateCode) {
                            12 -> 1
                            13,
                            14 -> 2
                            else -> 0
                        }
                    val headerLength = 4 + numberLength + blockExtra + sampleRateExtra
                    if (
                        blockSize > 0 &&
                            i + headerLength < tail.size &&
                            flacCrc8(tail, i, headerLength) ==
                                (tail[i + headerLength].toInt() and 0xFF)
                    ) {
                        val fixedBlocking = (tail[i + 1].toInt() and 0x01) == 0
                        val totalSamples =
                            if (fixedBlocking) {
                                (number + 1L) * blockSize
                            } else {
                                number + blockSize
                            }
                        if (totalSamples in 1L..maxPlausibleSamples) {
                            bestSamples = maxOf(bestSamples, totalSamples)
                        }
                        i += headerLength
                        continue
                    }
                }
            }
            i++
        }
        return if (bestSamples > 0L) (bestSamples * 1000L) / sampleRateHz else 0L
    }

    private fun flacBlockSize(code: Int, bytes: ByteArray, extraOffset: Int): Pair<Long, Int> =
        when (code) {
            1 -> 192L to 0
            in 2..5 -> (576L shl (code - 2)) to 0
            6 ->
                if (extraOffset < bytes.size) ((bytes[extraOffset].toLong() and 0xFF) + 1L) to 1
                else 0L to 0
            7 ->
                if (extraOffset + 2 <= bytes.size) {
                    (((bytes[extraOffset].toLong() and 0xFF) shl 8) or
                        (bytes[extraOffset + 1].toLong() and 0xFF)) + 1L to 2
                } else 0L to 0
            in 8..15 -> (256L shl (code - 8)) to 0
            else -> 0L to 0
        }

    private fun flacCrc8(bytes: ByteArray, start: Int, length: Int): Int {
        var crc = 0
        for (k in start until start + length) {
            crc = crc xor (bytes[k].toInt() and 0xFF)
            repeat(8) {
                crc =
                    if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF
                    else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    private fun decodeFlacUtf8Number(bytes: ByteArray, start: Int): Pair<Long, Int>? {
        if (start >= bytes.size) return null
        val first = bytes[start].toInt() and 0xFF
        val length: Int
        var value: Long
        when {
            first < 0x80 -> return first.toLong() to 1
            first and 0xE0 == 0xC0 -> {
                length = 2
                value = (first and 0x1F).toLong()
            }
            first and 0xF0 == 0xE0 -> {
                length = 3
                value = (first and 0x0F).toLong()
            }
            first and 0xF8 == 0xF0 -> {
                length = 4
                value = (first and 0x07).toLong()
            }
            first and 0xFC == 0xF8 -> {
                length = 5
                value = (first and 0x03).toLong()
            }
            first and 0xFE == 0xFC -> {
                length = 6
                value = (first and 0x01).toLong()
            }
            first == 0xFE -> {
                length = 7
                value = 0L
            }
            else -> return null
        }
        if (start + length > bytes.size) return null
        for (k in 1 until length) {
            val b = bytes[start + k].toInt() and 0xFF
            if (b and 0xC0 != 0x80) return null
            value = (value shl 6) or (b and 0x3F).toLong()
        }
        return value to length
    }

    private fun parseMp4(
        bytes: ByteArray,
        baseOffset: Int = 0,
        tail: ByteArray? = null,
        moov: ByteArray? = null,
    ): Mp4Metadata {
        val meta = Mp4Metadata()
        if (moov != null && moov.isNotEmpty()) {
            if (moov.size >= 8 && String(moov, 4, 4, StandardCharsets.ISO_8859_1) == "moov") {
                parseMoovAtom(moov, 8, moov.size - 8, meta)
            } else {
                val found =
                    findMoovAtom(moov) ?: findMoovAtomAnywhere(moov, endsAtBufferEnd = false)
                if (found != null) {
                    parseMoovAtom(moov, found.contentOffset, found.clampedLength, meta)
                } else {
                    parseMoovAtom(moov, 0, moov.size, meta)
                }
            }
            return meta
        }

        val moovInHead = findMoovAtom(bytes, baseOffset)
        if (moovInHead != null) {
            parseMoovAtom(bytes, moovInHead.contentOffset, moovInHead.clampedLength, meta)
        } else if (tail != null && tail.isNotEmpty()) {
            // 真实尾部缓冲从 mdat 中间开始，顶层 atom 遍历第一步就会撞到垃圾长度；
            // 这里直接按 "moov" 签名扫描，并要求 atom 内容像 moov。
            val moovInTail =
                findMoovAtom(tail) ?: findMoovAtomAnywhere(tail, endsAtBufferEnd = true)
            if (moovInTail != null) {
                parseMoovAtom(tail, moovInTail.contentOffset, moovInTail.clampedLength, meta)
            }
        }
        return meta
    }

    private fun parseMoovAtom(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "mvhd") {
                parseMvhd(bytes, offset + 8, size - 8, meta)
            } else if (type == "udta") {
                parseUdta(bytes, offset + 8, size - 8, meta)
            }
            offset += size
        }
    }

    private fun parseMvhd(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        if (length < 24) return
        val version = bytes[start].toInt()
        val (timescale, duration) =
            if (version == 1) {
                if (length < 32) return
                val ts = readBe32(bytes, start + 20)
                val dur = readBe64(bytes, start + 24)
                Pair(ts, dur)
            } else {
                val ts = readBe32(bytes, start + 12)
                val dur = readBe32(bytes, start + 16).toLong()
                Pair(ts, dur)
            }
        if (timescale > 0 && duration > 0) {
            meta.durationMs = (duration * 1000L) / timescale
        }
    }

    private fun parseUdta(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "meta") {
                parseMetaAtom(bytes, offset + 12, size - 12, meta)
            }
            offset += size
        }
    }

    private fun parseMetaAtom(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "ilst") {
                parseIlst(bytes, offset + 8, size - 8, meta)
            }
            offset += size
        }
    }

    private fun parseIlst(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            val text = extractDataAtomText(bytes, offset + 8, size - 8)

            when (type) {
                "©nam" -> meta.title = text
                "©ART" -> meta.artist = text
                "aART" -> meta.albumArtist = text
                "©alb" -> meta.album = text
                "©gen" -> meta.genre = text
                "©lyr" -> meta.lyrics = text
                "©day" -> meta.year = text
                "©cmt" -> meta.comment = text
                "desc" -> meta.description = text
                "trkn" -> {
                    val pair = extractTrkn(bytes, offset + 8, size - 8)
                    meta.trackNo = pair.first
                    meta.trackTotal = pair.second
                }
                "disk" -> {
                    val pair = extractDisk(bytes, offset + 8, size - 8)
                    meta.discNo = pair.first
                    meta.discTotal = pair.second
                }
            }
            offset += size
        }
    }

    private fun extractDataAtomText(bytes: ByteArray, start: Int, length: Int): String? {
        var offset = start
        val end = start + length
        while (offset + 16 <= end) {
            val size = readBe32(bytes, offset)
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "data" && size >= 16 && offset + size <= end) {
                return String(bytes, offset + 16, size - 16, StandardCharsets.UTF_8).trim()
            }
            offset += if (size >= 8) size else 8
        }
        return null
    }

    private fun extractTrkn(bytes: ByteArray, start: Int, length: Int): Pair<Int, Int> {
        var offset = start
        val end = start + length
        while (offset + 16 <= end) {
            val size = readBe32(bytes, offset)
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "data" && size >= 20 && offset + size <= end) {
                val trk =
                    ((bytes[offset + 18].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 19].toInt() and 0xFF)
                val tot =
                    ((bytes[offset + 20].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 21].toInt() and 0xFF)
                return Pair(trk, tot)
            }
            offset += if (size >= 8) size else 8
        }
        return Pair(0, 0)
    }

    private fun extractDisk(bytes: ByteArray, start: Int, length: Int): Pair<Int, Int> {
        var offset = start
        val end = start + length
        while (offset + 16 <= end) {
            val size = readBe32(bytes, offset)
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "data" && size >= 20 && offset + size <= end) {
                val dsk =
                    ((bytes[offset + 18].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 19].toInt() and 0xFF)
                val tot =
                    ((bytes[offset + 20].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 21].toInt() and 0xFF)
                return Pair(dsk, tot)
            }
            offset += if (size >= 8) size else 8
        }
        return Pair(0, 0)
    }

    private fun parseOggComments(bytes: ByteArray): Map<String, String> {
        val tags = mutableMapOf<String, String>()
        val needleVorbis = "vorbis".toByteArray(StandardCharsets.ISO_8859_1)
        val needleOpus = "OpusTags".toByteArray(StandardCharsets.ISO_8859_1)
        var p = indexOf(bytes, needleOpus)
        if (p >= 0) {
            p += needleOpus.size
        } else {
            p = indexOf(bytes, needleVorbis)
            if (p >= 0) p += needleVorbis.size
        }
        if (p < 0 || p + 4 > bytes.size) return tags

        val vendorLen = readLe32(bytes, p)
        p += 4 + vendorLen
        if (p + 4 <= bytes.size) {
            val count = readLe32(bytes, p)
            p += 4
            val maxComments = if (count in 1..200) count else if (count > 200) 200 else 0
            for (i in 0 until maxComments) {
                if (p + 4 > bytes.size) break
                val commentLen = readLe32(bytes, p)
                p += 4
                if (p + commentLen > bytes.size) break
                val comment = String(bytes, p, commentLen, StandardCharsets.UTF_8)
                p += commentLen
                val sep = comment.indexOf('=')
                if (sep > 0) {
                    val key = comment.substring(0, sep).uppercase()
                    val value = comment.substring(sep + 1)
                    if (key == "ARTIST") {
                        appendArtist(tags, key, value)
                    } else {
                        tags[key] = value
                    }
                }
            }
        }
        return tags
    }

    private fun isWavContainer(b: ByteArray): Boolean {
        return b.size >= 12 &&
            b[0] == 'R'.code.toByte() &&
            b[1] == 'I'.code.toByte() &&
            b[2] == 'F'.code.toByte() &&
            b[3] == 'F'.code.toByte() &&
            b[8] == 'W'.code.toByte() &&
            b[9] == 'A'.code.toByte() &&
            b[10] == 'V'.code.toByte() &&
            b[11] == 'E'.code.toByte()
    }

    private fun parseWav(bytes: ByteArray, fileSize: Long): Triple<Long, Int, Int> {
        if (!isWavContainer(bytes)) return Triple(0L, 44100, 1411)

        var offset = 12
        var byteRate = 0
        var sampleRate = 44100
        var dataSize = 0L

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, StandardCharsets.ISO_8859_1)
            val chunkSize = readLe32(bytes, offset + 4).toLong() and 0xFFFFFFFFL
            val chunkDataOffset = offset + 8

            if (chunkId == "fmt " && chunkDataOffset + 16 <= bytes.size) {
                sampleRate = readLe32(bytes, chunkDataOffset + 4)
                byteRate = readLe32(bytes, chunkDataOffset + 8)
            } else if (chunkId == "data") {
                dataSize = chunkSize
                break
            }

            val step = 8L + chunkSize + (chunkSize and 1L)
            if (step <= 0 || offset + step > bytes.size) break
            offset += step.toInt()
        }

        if (dataSize <= 0L && fileSize > 44L) {
            dataSize = fileSize - 44L
        }

        val durationMs =
            if (byteRate > 0 && dataSize > 0L) {
                (dataSize * 1000L) / byteRate.toLong()
            } else {
                0L
            }

        val bitrateKbps = if (byteRate > 0) (byteRate * 8) / 1000 else 1411
        return Triple(durationMs, sampleRate, bitrateKbps)
    }

    private fun parseTimeStringToMs(timeStr: String): Long {
        return try {
            val trimmed = timeStr.trim()
            if (trimmed.contains(':')) {
                val parts = trimmed.split(':')
                var totalSeconds = 0.0
                for (part in parts) {
                    totalSeconds = totalSeconds * 60.0 + part.toDouble()
                }
                (totalSeconds * 1000).toLong()
            } else {
                val secOrMs = trimmed.toDouble()
                if (secOrMs > 10000) secOrMs.toLong() else (secOrMs * 1000).toLong()
            }
        } catch (_: Exception) {
            0L
        }
    }
}

data class ParsedFolderInfo(
    val circle: String?,
    val rjCode: String?,
    val albumName: String?,
    val cvs: String?,
)
