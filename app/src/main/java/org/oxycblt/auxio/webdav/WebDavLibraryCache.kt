/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryCache.kt is part of Auxio.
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

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.decodeDoujinMeta
import org.oxycblt.auxio.webdav.doujin.encodeDoujinMeta
import org.oxycblt.auxio.webdav.doujin.isOutdatedDoujinCacheLine
import org.oxycblt.auxio.webdav.doujin.isStaleDoujinCacheLine
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbUrl
import timber.log.Timber as L

@Singleton
class WebDavLibraryCache
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val webDavSettings: WebDavSettings,
) {
    private val cacheFile: File
        get() = File(context.filesDir, CACHE_FILE_NAME)

    private val lyricsFile: File
        get() = File(context.filesDir, LYRICS_FILE_NAME)

    private val fastCacheFile: File
        get() = File(context.filesDir, WebDavLibraryFastCache.FAST_FILE_NAME)

    private val fastCacheScope =
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
        )

    private fun deleteFastCache() {
        runCatching {
            val f = fastCacheFile
            if (f.exists()) f.delete()
        }
    }

    private fun activeBackendMode(): RemoteBackendMode =
        webDavSettings.backendMode ?: RemoteBackendMode.WEBDAV

    /** 读取缓存文件记录的后端模式（缺失 `"bm"` 时按首条歌曲 URL 自动推断；多源缓存 `"multi"` 返回 null）。 */
    fun cachedBackendMode(): RemoteBackendMode? {
        val file = cacheFile
        if (!file.exists() || file.length() == 0L) {
            return null
        }
        return try {
            BufferedReader(InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8), 65536).use {
                reader ->
                var firstLineParsed = false
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!firstLineParsed) {
                        firstLineParsed = true
                        val header = runCatching { NdJson.parseObject(line) }.getOrNull()
                        if (header != null && header.str("t") == REC_HEADER) {
                            val bm = header.str("bm")?.takeIf { it.isNotBlank() }
                            if (bm == HEADER_BM_MULTI) {
                                return null
                            }
                            if (bm != null) {
                                return RemoteBackendMode.fromKey(bm)
                            }
                        }
                    }
                    if (line.contains("\"t\":\"s\"")) {
                        val rec = runCatching { NdJson.parseObject(line, LYRICS_KEY) }.getOrNull()
                        val url = rec?.str("url").orEmpty()
                        if (url.isNotEmpty()) {
                            return RemoteBackendMode.fromUrl(url)
                        }
                    }
                }
                null
            }
        } catch (e: Throwable) {
            L.e(e, "Failed to inspect cached backend mode")
            null
        }
    }

    /** 磁盘缓存所属后端模式是否与当前激活模式不一致（多源模式已兼容共存，固定返回 false）。 */
    fun isCacheBackendMismatch(): Boolean = false

    /**
     * 快速探测磁盘是否存在有效的云端歌曲缓存，无需反序列化全库。
     *
     * @param modes 指定检测的云端源集合；为 null 时只要存在任意源歌曲即返回 true。
     */
    fun hasCachedLibrary(modes: Set<RemoteBackendMode>? = null): Boolean {
        if (modes != null && modes.isEmpty()) {
            return false
        }
        val file = cacheFile
        if (!file.exists() || file.length() == 0L) {
            return false
        }
        return try {
            BufferedReader(InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8), 65536).use {
                reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.contains("\"t\":\"s\"")) {
                        continue
                    }
                    if (modes == null) {
                        return true
                    }
                    val rec = runCatching { NdJson.parseObject(line, LYRICS_KEY) }.getOrNull()
                    val url = rec?.str("url").orEmpty()
                    if (url.isNotEmpty() && RemoteBackendMode.fromUrl(url) in modes) {
                        return true
                    }
                }
                false
            }
        } catch (e: Throwable) {
            L.e(e, "Failed to check if cached library exists")
            false
        }
    }

    private fun resolveAuthHeader(): String? {
        val u = webDavSettings.username
        val p = webDavSettings.password
        return if (u.isNotBlank() || p.isNotBlank()) {
            Credentials.basic(u, p)
        } else null
    }

    /** 落盘串行化：冷启动的 addedMs 补写、DLsite 元数据补齐、同步保存都可能在同一时刻写这份文件， 共用同一个 .tmp 会互相截断。 */
    private val saveMutex = Mutex()

    /**
     * 歌词位置快照，连同它来自哪一版文件（长度 + 修改时间）。
     *
     * 写盘会把每一行的位置都往后挪，所以快照只在对应那一版文件上成立；判定不看内容，只看这两个数， 因为 filesDir 里的这份文件只有本应用会写。
     */
    private class LyricsIndex(
        val fileLength: Long,
        val lastModified: Long,
        val spans: Map<String, LyricsSpan>,
    )

    @Volatile private var lyricsIndex: LyricsIndex? = null
    @Volatile private var externalLyricsIndex: LyricsIndex? = null

    private enum class ExternalLyricsSyncResult {
        READY,
        FALLBACK_INLINE,
        BLOCKED,
    }

    /**
     * 播放期自愈改掉的网址：`新网址 → 旧网址`。
     *
     * 自愈那一步是唯一同时知道「改前改后是同一首歌」的地方，之后每一层看到的都只是「旧的没了 + 新的 出现」，而歌词位置表按网址认人——不在这儿记一笔，那次改名之后这首歌的正文就没人能搬走。
     * 换封装后缀和网盘冲突尾缀自愈已经认得，照样走这条；自愈认不出的（整首换了标题、挪去别的子目录）落在同步比对那条，本表帮不上。
     */
    private val urlAliases = ConcurrentHashMap<String, String>()

    /**
     * 登记一次自愈改网址（`[oldUrl]` → `[newUrl]`），让下一次写盘把旧网址名下的歌词搬过去。
     *
     * 连续两次改名在这里折成一跳（新键直接指向最旧那一版），因为搬运只回查一次。
     */
    internal fun noteUrlAlias(oldUrl: String, newUrl: String) {
        if (oldUrl == newUrl) {
            return
        }
        urlAliases[newUrl] = urlAliases[oldUrl] ?: oldUrl
    }

    private data class PreservedRecords(
        val albumLinesByKey: Map<String, String>,
        val songLines: List<String>,
        val songUrls: Set<String>,
        val preservedSongSpans: List<PreservedSongSpan> = emptyList(),
        val preservedSourceFile: File? = null,
        val songTriples: List<Triple<WebDavFileInfo, WebDavParsedMetadata, String?>> = emptyList(),
    )

    private fun collectPreservedRecords(
        sourceFile: File,
        replacedModes: Set<RemoteBackendMode>,
    ): PreservedRecords {
        if (!sourceFile.exists() || sourceFile.length() == 0L || !isLineDelimitedCache(sourceFile)) {
            return PreservedRecords(emptyMap(), emptyList(), emptySet())
        }
        val allAlbumLines = LinkedHashMap<String, String>()
        val neededAlbumKeys = HashSet<String>()
        val preservedSongSpans = ArrayList<PreservedSongSpan>()
        val keptSongUrls = HashSet<String>()
        val songTriples = ArrayList<Triple<WebDavFileInfo, WebDavParsedMetadata, String?>>()
        val fieldOut = IntArray(PRESERVED_SONG_KEYS.size * 2)

        NdJsonLineReader(FileInputStream(sourceFile)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val bytes = line.bytes
                if (bytes.isEmpty()) continue
                when (cacheLineType(bytes)) {
                    'a' -> {
                        // 专辑行没有歌词，整行留内存没有峰值问题
                        val rec = runCatching { NdJson.parseObject(line.text) }.getOrNull() ?: continue
                        val k = rec.str("k") ?: continue
                        allAlbumLines[k] = line.text
                    }
                    's' -> {
                        // 歌曲行只走字节游标：把 35MB 歌词正文解成 String 是这次保存的峰值来源。
                        // 一趟扫描同时拿到 url / ak / 歌词区间，歌词正文既不解码也不进堆。
                        if (topLevelStringFields(bytes, bytes.size, PRESERVED_SONG_KEYS, fieldOut) < 0) {
                            continue
                        }
                        val url = byteFieldString(bytes, fieldOut[0], fieldOut[1]) ?: continue
                        if (RemoteBackendMode.fromUrl(url) in replacedModes) continue
                        preservedSongSpans.add(PreservedSongSpan(line.startOffset, bytes.size))
                        keptSongUrls.add(url)
                        byteFieldString(bytes, fieldOut[2], fieldOut[3])?.let { neededAlbumKeys.add(it) }

                        // 顺手把不含歌词的轻量三元组也解析出来：renameTo 之后原文件已被新版本替换，
                        // 那时再回来读就是另一份数据了。一次读盘把 span、url、快照三件事都办完。
                        val lyricFrom = fieldOut[4]
                        val lyricLength = fieldOut[5]
                        val text =
                            if (lyricFrom >= 0 && lyricLength > 0) {
                                val stripped = ByteArray(bytes.size - lyricLength)
                                bytes.copyInto(stripped, 0, 0, lyricFrom)
                                bytes.copyInto(stripped, lyricFrom, lyricFrom + lyricLength, bytes.size)
                                String(stripped, StandardCharsets.UTF_8)
                            } else {
                                line.text
                            }
                        val record = runCatching { NdJson.parseObject(text, LYRICS_KEY) }.getOrNull()
                        record?.let { songFrom(it) }?.let { songTriples.add(it) }
                    }
                    else -> Unit
                }
            }
        }
        val filteredAlbums = LinkedHashMap<String, String>()
        for (k in neededAlbumKeys) {
            allAlbumLines[k]?.let { filteredAlbums[k] = it }
        }
        return PreservedRecords(
            albumLinesByKey = filteredAlbums,
            songLines = emptyList(),
            songUrls = keptSongUrls,
            preservedSongSpans = preservedSongSpans,
            preservedSourceFile = sourceFile,
            songTriples = songTriples,
        )
    }

    suspend fun saveLibrary(
        library: WebDavLibrary,
        replacedModes: Set<RemoteBackendMode>? = null,
    ) =
        withContext(Dispatchers.IO) {
            saveMutex.withLock {
                val tempFile = File(context.filesDir, "$CACHE_FILE_NAME.tmp")
                val sourceFile = cacheFile
                val hasSource = sourceFile.exists() && sourceFile.length() > 0L
                // 低磁盘空间保护：临时文件与旧文件会同时占盘，宁可跳过这一轮保存也不能把磁盘写满。
                // usableSpace 为 0 的虚拟文件系统表示「未知」，按有空间处理。
                val usable = context.filesDir?.usableSpace ?: Long.MAX_VALUE
                val required = sourceFile.length() + 16L * 1024 * 1024
                if (hasSource && usable > 0 && usable < required) {
                    L.w(
                        "Skipped WebDAV cache save: insufficient disk space " +
                            "($usable bytes usable, need $required)"
                    )
                    return@withContext
                }
                val preserved =
                    if (hasSource && replacedModes != null) {
                        collectPreservedRecords(sourceFile, replacedModes)
                    } else {
                        PreservedRecords(emptyMap(), emptyList(), emptySet())
                    }
                // 先确认歌词位置拿得到再动手：[writeRecords] 自己会去同一份快照取 passthrough，
                // 所以这里只负责「取不到就别写」，不负责把数据源递给谁。
                val sourceIndex = if (hasSource) lyricsIndexFor(sourceFile) else null
                if (hasSource && sourceIndex == null) {
                    // 位置取不到就分不清「这首歌本来没歌词」和「我没读到」，宁可不写这一次：
                    // debounce 下一轮会重来，而少写一轮最多让 addedMs 再漂一天，丢掉的歌词回不来。
                    L.e(
                        "Skipped WebDAV cache save: cached lyric index unavailable (${sourceFile.length()} bytes)"
                    )
                    return@withContext
                }
                // 这次写盘用得到的改名对应关系，动手之前先钉住：写盘期间自愈还能登记新的，那些要留给下一轮。
                val aliasesAtStart = HashMap(urlAliases)
                val extSyncResult =
                    syncExternalLyricsLocked(
                        library = library,
                        preserved = preserved,
                        sourceFile = if (hasSource) sourceFile else null,
                        sourceIndex = sourceIndex,
                        replacedModes = replacedModes,
                        aliasesAtStart = aliasesAtStart,
                        usableSpace = usable,
                    )
                if (extSyncResult == ExternalLyricsSyncResult.BLOCKED) {
                    L.e(
                        "Skipped WebDAV cache save: previous file held relevant cached " +
                            "lyrics, the new one holds none"
                    )
                    return@withContext
                }
                val inlineLyrics = extSyncResult == ExternalLyricsSyncResult.FALLBACK_INLINE
                try {
                    FileOutputStream(tempFile).use { fos ->
                        BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8), 65536).use { bw ->
                            writeRecords(
                                out = bw,
                                library = library,
                                preservedAlbumLines = preserved.albumLinesByKey,
                                preservedSongLines = preserved.songLines,
                                preservedSongSpans = preserved.preservedSongSpans,
                                preservedSourceFile = preserved.preservedSourceFile,
                                inlineLyrics = inlineLyrics,
                            )
                        }
                    }
                    // 外置歌词模式下新 webdav_library.json 不再包含内联歌词，跳过全量歌词字节扫描；
                    // 仅在磁盘空间不足回退内联模式时仍执行旧版验收。
                    val freshSpans = if (inlineLyrics) rebuildLyricsIndex(tempFile) else emptyMap()
                    if (inlineLyrics && sourceIndex != null && sourceIndex.spans.isNotEmpty() && freshSpans.isEmpty()) {
                        val shouldBlock =
                            if (replacedModes == null) {
                                true
                            } else {
                                val expectedLyricKeys =
                                    HashSet<String>(library.songs.size + preserved.songUrls.size)
                                for (song in library.songs) {
                                    val u = song.uri.toString()
                                    expectedLyricKeys.add(aliasesAtStart[u] ?: u)
                                }
                                expectedLyricKeys.addAll(preserved.songUrls)
                                sourceIndex.spans.keys.any {
                                    RemoteBackendMode.fromUrl(it) !in replacedModes ||
                                        it in expectedLyricKeys
                                }
                            }
                        if (shouldBlock) {
                            L.e(
                                "Skipped WebDAV cache save: previous file held relevant cached " +
                                    "lyrics, the new one holds none"
                            )
                            tempFile.delete()
                            return@withContext
                        }
                    }

                    if (!tempFile.renameTo(cacheFile)) {
                        tempFile.copyTo(cacheFile, overwrite = true)
                        tempFile.delete()
                    }
                    deleteFastCache()
                    val newLen = cacheFile.length()
                    val newMtime = cacheFile.lastModified()
                    lyricsIndex = LyricsIndex(newLen, newMtime, freshSpans)
                    // 新文件里正文已经挂在新网址名下了，留着这些对应关系只会把下一次读指回旧偏移。
                    aliasesAtStart.keys.forEach { urlAliases.remove(it) }
                    L.d(
                        "Saved ${library.songs.size} + ${preserved.preservedSongSpans.size} preserved remote songs to local cache ($CACHE_FILE_NAME, ${newLen / 1024}KB, inlineLyrics=$inlineLyrics), " +
                            "carried ${aliasesAtStart.size} self-healed URLs"
                    )
                    // 后台立即基于刚落盘的库与偏移表重建紧凑二进制镜像，避免任意一次写盘让下次冷启动回退全量 NDJSON 解析
                    val snapshot =
                        runCatching { buildSnapshotFromSave(library, preserved, freshSpans) }
                            .onFailure { L.w(it, "Failed to assemble fast cache snapshot after save") }
                            .getOrNull()
                    if (snapshot != null) {
                        val targetFast = fastCacheFile
                        fastCacheScope.launch {
                            if (cacheFile.length() == newLen && cacheFile.lastModified() == newMtime) {
                                WebDavLibraryFastCache.write(
                                    fastFile = targetFast,
                                    sourceLength = newLen,
                                    sourceLastModified = newMtime,
                                    data = snapshot,
                                )
                            }
                        }
                    }
                } catch (e: Throwable) {
                    L.e(e, "Failed to save WebDAV library cache")
                    if (tempFile.exists()) {
                        tempFile.delete()
                    }
                }
            }
        }

    /**
     * 将歌词正文外置到独立的 `webdav_lyrics.ndjson`（追加写 + O(1) 字节游标直读），
     * 使主曲库索引 `webdav_library.json` 瘦身约 65% 且后续常规保存零歌词搬运。
     */
    private fun syncExternalLyricsLocked(
        library: WebDavLibrary,
        preserved: PreservedRecords,
        sourceFile: File?,
        sourceIndex: LyricsIndex?,
        replacedModes: Set<RemoteBackendMode>?,
        aliasesAtStart: Map<String, String>,
        usableSpace: Long,
    ): ExternalLyricsSyncResult {
        val extFile = lyricsFile
        val extIndex =
            if (extFile.exists() && extFile.length() > 0L) externalLyricsIndexFor(extFile)
            else null
        val extSpans = extIndex?.spans.orEmpty()
        val srcSpans = sourceIndex?.spans.orEmpty()

        // 统计本次保存涉及的歌曲是否还能匹配到至少一条歌词（沿用原有「全库歌词骤然消失即拒写」守卫）
        var matchedCount = 0
        val toWriteFromMemory = ArrayList<Pair<String, String>>()
        val toMigrateFromSource = LinkedHashMap<String, String>() // targetUrl -> sourceLookupUrl
        val toCopyFromExtAlias = LinkedHashMap<String, String>() // targetUrl -> oldExtUrl

        for (song in library.songs) {
            val url = song.uri.toString()
            val memLyrics = (song as? WebDavSong)?.lyrics?.takeIf { it.isNotEmpty() }
            if (memLyrics != null) {
                matchedCount++
                toWriteFromMemory.add(url to memLyrics)
                continue
            }
            val alias = aliasesAtStart[url]
            when {
                url in extSpans -> matchedCount++
                alias != null && alias in extSpans -> {
                    matchedCount++
                    toCopyFromExtAlias[url] = alias
                }
                url in srcSpans -> {
                    matchedCount++
                    toMigrateFromSource[url] = url
                }
                alias != null && alias in srcSpans -> {
                    matchedCount++
                    toMigrateFromSource[url] = alias
                }
            }
        }
        for (keptUrl in preserved.songUrls) {
            when {
                keptUrl in extSpans -> matchedCount++
                keptUrl in srcSpans -> {
                    matchedCount++
                    toMigrateFromSource.putIfAbsent(keptUrl, keptUrl)
                }
            }
        }

        if (matchedCount == 0 && (srcSpans.isNotEmpty() || extSpans.isNotEmpty())) {
            val allExistingKeys = HashSet<String>(srcSpans.size + extSpans.size)
            allExistingKeys.addAll(srcSpans.keys)
            allExistingKeys.addAll(extSpans.keys)
            val shouldBlock =
                if (replacedModes == null) {
                    true
                } else {
                    val expectedLyricKeys = HashSet<String>(library.songs.size + preserved.songUrls.size)
                    for (song in library.songs) {
                        val u = song.uri.toString()
                        expectedLyricKeys.add(aliasesAtStart[u] ?: u)
                    }
                    expectedLyricKeys.addAll(preserved.songUrls)
                    allExistingKeys.any {
                        RemoteBackendMode.fromUrl(it) !in replacedModes || it in expectedLyricKeys
                    }
                }
            if (shouldBlock) {
                return ExternalLyricsSyncResult.BLOCKED
            }
        }

        // 估算待追加字节数：首次将旧 webdav_library.json 内联歌词外置时校验磁盘空间，避免写满闪存
        var estimatedAppendBytes = 0L
        for ((_, text) in toWriteFromMemory) {
            estimatedAppendBytes += text.length * 2L + 128L
        }
        for ((_, srcUrl) in toMigrateFromSource) {
            estimatedAppendBytes += (srcSpans[srcUrl]?.byteCount?.toLong() ?: 0L) + 128L
        }
        for ((_, oldUrl) in toCopyFromExtAlias) {
            estimatedAppendBytes += (extSpans[oldUrl]?.byteCount?.toLong() ?: 0L) + 128L
        }
        if (estimatedAppendBytes > 0L && usableSpace > 0L && usableSpace < estimatedAppendBytes + 16L * 1024 * 1024) {
            L.w(
                "Insufficient disk space to externalize lyrics ($usableSpace usable, need ${estimatedAppendBytes + 16L * 1024 * 1024}), falling back to inline"
            )
            return ExternalLyricsSyncResult.FALLBACK_INLINE
        }

        if (toWriteFromMemory.isEmpty() && toMigrateFromSource.isEmpty() && toCopyFromExtAlias.isEmpty()) {
            return ExternalLyricsSyncResult.READY
        }

        val appendStartOffset = if (extFile.exists()) extFile.length() else 0L
        return try {
            extFile.parentFile?.mkdirs()
            val srcReader =
                if (toMigrateFromSource.isNotEmpty() && sourceFile != null) {
                    LyricsSpanReader(sourceFile, srcSpans)
                } else null
            val extAliasReader =
                if (toCopyFromExtAlias.isNotEmpty() && extFile.exists()) {
                    LyricsSpanReader(extFile, extSpans)
                } else null
            try {
                FileOutputStream(extFile, true).use { fos ->
                    BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8), 65536).use { bw ->
                        for ((targetUrl, srcLookupUrl) in toMigrateFromSource) {
                            val text = srcReader?.read(srcLookupUrl) ?: continue
                            if (text.isNotEmpty()) {
                                bw.write("{\"url\":")
                                bw.write(quote(targetUrl))
                                bw.write(",\"lyrics\":")
                                bw.write(quote(text))
                                bw.write("}\n")
                            }
                        }
                        for ((targetUrl, oldExtUrl) in toCopyFromExtAlias) {
                            val text = extAliasReader?.read(oldExtUrl) ?: continue
                            if (text.isNotEmpty()) {
                                bw.write("{\"url\":")
                                bw.write(quote(targetUrl))
                                bw.write(",\"lyrics\":")
                                bw.write(quote(text))
                                bw.write("}\n")
                            }
                        }
                        for ((url, text) in toWriteFromMemory) {
                            bw.write("{\"url\":")
                            bw.write(quote(url))
                            bw.write(",\"lyrics\":")
                            bw.write(quote(text))
                            bw.write("}\n")
                        }
                        bw.flush()
                    }
                }
            } finally {
                srcReader?.close()
                extAliasReader?.close()
            }
            val mergedSpans = rebuildLyricsIndexFrom(extFile, appendStartOffset, extSpans)
            externalLyricsIndex = LyricsIndex(extFile.length(), extFile.lastModified(), mergedSpans)
            L.d(
                "Externalized lyrics to $LYRICS_FILE_NAME: migrated=${toMigrateFromSource.size}, " +
                    "aliased=${toCopyFromExtAlias.size}, fresh=${toWriteFromMemory.size}, " +
                    "total=${mergedSpans.size} (${extFile.length() / 1024}KB)"
            )
            ExternalLyricsSyncResult.READY
        } catch (e: Throwable) {
            L.w(e, "Failed to sync external lyrics store, falling back to inline lyrics")
            ExternalLyricsSyncResult.FALLBACK_INLINE
        }
    }

    internal fun writeRecords(
        out: BufferedWriter,
        library: WebDavLibrary,
        preservedAlbumLines: Map<String, String> = emptyMap(),
        preservedSongLines: List<String> = emptyList(),
        preservedSongSpans: List<PreservedSongSpan> = emptyList(),
        preservedSourceFile: File? = null,
        inlineLyrics: Boolean = true,
    ) {
        val involvedModes = HashSet<RemoteBackendMode>()
        for (song in library.songs) {
            involvedModes.add(RemoteBackendMode.fromUrl(song.uri.toString()))
        }
        val headerBm =
            when {
                involvedModes.size > 1 ||
                    preservedSongLines.isNotEmpty() ||
                    preservedSongSpans.isNotEmpty() -> HEADER_BM_MULTI
                involvedModes.size == 1 -> involvedModes.first().key
                else -> activeBackendMode().key
            }
        out.write(
            "{" +
                field("t", quote(REC_HEADER)) +
                "," +
                field("v", "2") +
                "," +
                field("savedAt", System.currentTimeMillis().toString()) +
                "," +
                field("rev", CURRENT_METADATA_REV.toString()) +
                "," +
                field("bm", quote(headerBm)) +
                "}"
        )
        out.newLine()

        // 专辑记录：每个 clusterKey 一行，extraMedia 只存一份而不是每首歌复制一份
        val visitedClusterKeys = mutableSetOf<String>()
        for (song in library.songs) {
            val clusterKey = clusterKeyOf(song)
            if (!visitedClusterKeys.add(clusterKey)) {
                continue
            }
            val extras = (song.album as? WebDavAlbum)?.extraMedia ?: emptyList()
            val extrasJson = StringBuilder(extras.size * 96)
            extrasJson.append('[')
            for ((index, em) in extras.withIndex()) {
                if (index > 0) {
                    extrasJson.append(',')
                }
                extrasJson
                    .append('{')
                    .append(field("name", quote(em.name)))
                    .append(',')
                    .append(field("uri", quote(em.uri.toString())))
                    .append(',')
                    .append(field("type", quote(em.type.name)))
                    .append(',')
                    .append(field("size", em.sizeBytes.toString()))
                    .append(',')
                    .append(field("parentDirName", quote(em.parentDirName)))
                    .append('}')
            }
            extrasJson.append(']')

            // DLsite 元数据挂在专辑行而不是每首歌：一部作品一份，且 dm 缺失时整字段不写，
            // 老缓存文件不会因为多了个 "dm":null 而变大。
            val webDavAlbum = song.album as? WebDavAlbum
            val doujinField =
                webDavAlbum
                    ?.doujinMeta
                    ?.let { "," + field("dm", encodeDoujinMeta(it)) }
                    .orEmpty()
            val doujinStampField =
                webDavAlbum
                    ?.doujinStamp
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { "," + field("ds", quote(it)) }
                    .orEmpty()

            out.write(
                "{" +
                    field("t", quote(REC_ALBUM)) +
                    "," +
                    field("k", quote(clusterKey)) +
                    "," +
                    field("e", extrasJson.toString()) +
                    doujinField +
                    doujinStampField +
                    "}"
            )
            out.newLine()
        }

        // 保留来自未参与本次保存的云端源的专辑记录
        for ((key, albumLine) in preservedAlbumLines) {
            if (visitedClusterKeys.add(key)) {
                out.write(albumLine)
                out.newLine()
            }
        }

        // 内存里没有歌词的那些歌，仅在 inlineLyrics=true 时才从上一版文件按 span 原样搬过来。
        val passthrough = if (inlineLyrics) openLyricsPassthrough() else null
        try {
            for (song in library.songs) {
                val clusterKey = clusterKeyOf(song)
                out.write(songRecordLine(song, clusterKey, passthrough, inlineLyrics))
                out.newLine()
            }
            if (preservedSongSpans.isNotEmpty() && preservedSourceFile != null) {
                // 他源歌曲只记了字节区间，按 span 从旧文件搬正文：复用一个缓冲区，歌词不再常驻堆；
                // 外置模式下同步剥离旧他源行内残留的内联歌词字段。
                writePreservedSongBytes(out, preservedSongSpans, preservedSourceFile, stripLyrics = !inlineLyrics)
            } else {
                for (songLine in preservedSongLines) {
                    out.write(songLine)
                    out.newLine()
                }
            }
        } finally {
            if (passthrough != null) {
                val orphans = passthrough.orphans
                if (orphans.isNotEmpty()) {
                    L.w(
                        "WebDAV cache save left ${orphans.size} cached lyric entries behind, " +
                            "e.g. ${orphans.first()}"
                    )
                }
                passthrough.close()
            }
        }
        out.flush()
    }

    /**
     * 按 span 从旧缓存文件逐条搬出他源歌曲行，复用单个缓冲区，歌词正文不进堆。
     *
     * 必须在新文件 rename 覆盖旧文件之前调用：span 指向的是旧文件里的字节位置。
     */
    private fun writePreservedSongBytes(
        out: BufferedWriter,
        spans: List<PreservedSongSpan>,
        sourceFile: File,
        stripLyrics: Boolean = false,
    ) {
        if (spans.isEmpty()) return
        var buf = ByteArray(spans.maxOf { it.length })
        val lyricsOut = IntArray(2)
        RandomAccessFile(sourceFile, "r").use { raf ->
            for (span in spans) {
                if (span.length > buf.size) buf = ByteArray(span.length)
                raf.seek(span.offset)
                raf.readFully(buf, 0, span.length)
                if (stripLyrics) {
                    val stripped = stripInlineLyricsFromSongLine(buf, span.length, lyricsOut)
                    if (stripped != null) {
                        out.write(stripped)
                        out.newLine()
                        continue
                    }
                }
                out.write(String(buf, 0, span.length, StandardCharsets.UTF_8))
                out.newLine()
            }
        }
    }

    /** 从旧版他源歌曲 JSON 行里零解析剥离顶层 `"lyrics":"..."` 字段，避免旧他源行把主缓存继续撑大。 */
    private fun stripInlineLyricsFromSongLine(
        bytes: ByteArray,
        length: Int,
        out: IntArray,
    ): String? {
        if (topLevelStringFields(bytes, length, LYRICS_SCAN_KEYS, out) < 0 || out[0] < 0) {
            return null
        }
        val valueStart = out[0] // 引号内的起点
        val valueEnd = valueStart + out[1] + 1 // 跳过右引号
        // 回溯找到 "lyrics" 键之前的逗号或起始引号
        var keyStart = valueStart - 1
        while (keyStart > 0 && bytes[keyStart] != COLON) keyStart--
        keyStart-- // 跳过 ':'
        while (keyStart > 0 && isJsonSpace(bytes[keyStart])) keyStart--
        if (keyStart <= 0 || bytes[keyStart] != QUOTE) return null
        keyStart--
        while (keyStart > 0 && bytes[keyStart] != QUOTE) keyStart--
        if (keyStart <= 0) return null
        // 决定吃掉前逗号还是后逗号
        var cutStart = keyStart
        var cutEnd = valueEnd
        var probeBefore = keyStart - 1
        while (probeBefore >= 0 && isJsonSpace(bytes[probeBefore])) probeBefore--
        if (probeBefore >= 0 && bytes[probeBefore] == COMMA) {
            cutStart = probeBefore
        } else {
            var probeAfter = valueEnd
            while (probeAfter < length && isJsonSpace(bytes[probeAfter])) probeAfter++
            if (probeAfter < length && bytes[probeAfter] == COMMA) {
                cutEnd = probeAfter + 1
            }
        }
        val sb = StringBuilder(length - (cutEnd - cutStart))
        sb.append(String(bytes, 0, cutStart, StandardCharsets.UTF_8))
        sb.append(String(bytes, cutEnd, length - cutEnd, StandardCharsets.UTF_8))
        return sb.toString()
    }

    /**
     * 写盘 passthrough 的数据源：当前这份缓存文件里的歌词位置，外加自愈改过网址那些歌的旧→新对应。
     *
     * 取不到就返回 null，此时内存里没有歌词的歌确实写不出歌词——所以 [saveLibrary] 动手之前会把
     * 同一个判定再走一遍，取不到就整次保存作废，不留一份「看起来成功了」的缺歌词文件。
     */
    private fun openLyricsPassthrough(): LyricsSpanReader? {
        val file = cacheFile
        if (!file.exists() || file.length() == 0L) {
            return null
        }
        val index = lyricsIndexFor(file) ?: return null
        return runCatching { LyricsSpanReader(file, index.spans, urlAliases) }
            .onFailure { L.w(it, "Failed to open the lyric passthrough reader") }
            .getOrNull()
    }

    private fun clusterKeyOf(song: org.oxycblt.musikr.Song): String {
        val webDavSong = song as? WebDavSong
        val effectiveAlbumArtist =
            webDavSong?.albumArtist?.takeIf { it.isNotBlank() }
                ?: song.artists.firstOrNull()?.name?.resolve(context).orEmpty()
        return "$effectiveAlbumArtist|||${song.album.name.resolve(context)}"
    }

    /**
     * 把刚落盘的活跃曲库 + 保留的其它云源行组装为 [WebDavLibraryFastCache.SnapshotData]（不含歌词正文），
     * 供后台立即刷新 `.fast` 二进制镜像，确保下次冷启动始终命中快速缓存。
     */
    private fun buildSnapshotFromSave(
        library: WebDavLibrary,
        preserved: PreservedRecords,
        freshSpans: Map<String, LyricsSpan>,
    ): WebDavLibraryFastCache.SnapshotData {
        val albumExtraMap = HashMap<String, List<ExtraMediaItem>>(library.albums.size + preserved.albumLinesByKey.size + 16)
        val albumDoujinMap = HashMap<String, DoujinMeta>(library.albums.size + preserved.albumLinesByKey.size + 16)
        val albumStampMap = HashMap<String, String>(library.albums.size + preserved.albumLinesByKey.size + 16)
        val outdatedIds = HashSet<String>()
        val extraIntern = HashMap<String, ExtraMediaItem>(2048)

        val visitedClusterKeys = HashSet<String>(library.albums.size * 2 + 16)
        val songTriples =
            ArrayList<Triple<WebDavFileInfo, WebDavParsedMetadata, String?>>(
                library.songs.size + preserved.songTriples.size
            )
        val nowMs = System.currentTimeMillis()

        for (song in library.songs) {
            val clusterKey = clusterKeyOf(song)
            val webDavAlbum = song.album as? WebDavAlbum
            if (visitedClusterKeys.add(clusterKey) && webDavAlbum != null) {
                if (webDavAlbum.extraMedia.isNotEmpty()) {
                    albumExtraMap[clusterKey] = webDavAlbum.extraMedia
                }
                webDavAlbum.doujinMeta?.let { albumDoujinMap[clusterKey] = it }
                webDavAlbum.doujinStamp?.takeIf { it.isNotEmpty() }?.let {
                    albumStampMap[clusterKey] = it
                }
            }
            val webDavSong = song as? WebDavSong
            val url = song.uri.toString()
            val fileName =
                webDavSong
                    ?.let { (it.uri.path ?: "").substringAfterLast('/') }
                    ?.takeIf { it.isNotEmpty() } ?: song.name.resolve(context)
            val parentDir =
                song.uri.path?.trimEnd('/')?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""
            val webDavCover = webDavSong?.cover as? WebDavCover
            val artistNames = song.artists.map { it.name.resolve(context) }
            val fileInfo =
                WebDavFileInfo(
                    url = url,
                    name = fileName,
                    size = song.size,
                    parentDirName = parentDir,
                    modifiedMs = webDavSong?.modifiedMs ?: nowMs,
                    coverUrl = webDavCover?.url,
                    coverStamp = webDavCover?.stamp,
                    etag = webDavSong?.etag,
                    path = WebDavFileInfo.extractPathFromUrl(url),
                    extraMedia = emptyList(),
                    addedMs = song.addedMs,
                )
            val meta =
                WebDavParsedMetadata(
                    title = song.name.resolve(context),
                    artist = artistNames.firstOrNull().orEmpty(),
                    artists = artistNames,
                    album = song.album.name.resolve(context),
                    track = song.track,
                    durationMs = song.durationMs,
                    lyrics = null,
                    albumArtist = webDavSong?.albumArtist,
                    genre = webDavSong?.genre,
                    year = webDavSong?.year,
                    trackNo = webDavSong?.trackNo ?: (song.track ?: 0),
                    trackTotal = webDavSong?.trackTotal ?: 0,
                    discNo = webDavSong?.discNo ?: (song.disc?.number ?: 0),
                    discTotal = webDavSong?.discTotal ?: 0,
                    bitrateKbps = song.bitrateKbps,
                    sampleRateHz = song.sampleRateHz,
                    format = webDavSong?.audioFormat,
                    comment = webDavSong?.comment,
                    description = webDavSong?.description,
                    summary = webDavSong?.summary,
                    rjCode = webDavSong?.rjCode ?: RjCodeExtractor.extract(url),
                )
            songTriples.add(Triple(fileInfo, meta, clusterKey))
        }

        for ((key, albumLine) in preserved.albumLinesByKey) {
            if (!visitedClusterKeys.add(key)) continue
            val record = runCatching { NdJson.parseObject(albumLine) }.getOrNull() ?: continue
            val extras = record["e"]
            if (extras is List<*>) {
                val parsed =
                    extras.mapNotNull { entry ->
                        if (entry is Map<*, *>) {
                            extraMediaFrom(entry)?.let { item ->
                                val internKey =
                                    "${item.uri}|${item.name}|${item.type.ordinal}|${item.sizeBytes}|${item.parentDirName}"
                                extraIntern.getOrPut(internKey) { item }
                            }
                        } else null
                    }
                if (parsed.isNotEmpty()) {
                    albumExtraMap[key] = parsed
                }
            }
            val dmRaw = record["dm"]
            val doujin = if (isStaleDoujinCacheLine(dmRaw)) null else decodeDoujinMeta(dmRaw)
            if (doujin != null) {
                albumDoujinMap[key] = doujin
                if (isOutdatedDoujinCacheLine(dmRaw)) {
                    outdatedIds.add(doujin.productId)
                }
            }
            record.str("ds")?.takeIf { it.isNotEmpty() && it != "null" }?.let {
                albumStampMap[key] = it
            }
        }

        // 他源歌曲的三元组在 collectPreservedRecords 时已剥离歌词解析好，直接用：
        // 既不二次读盘，也不让带歌词的整行字符串常驻堆。
        songTriples.addAll(preserved.songTriples)

        return WebDavLibraryFastCache.SnapshotData(
            albumExtras = albumExtraMap,
            albumDoujin = albumDoujinMap,
            albumDoujinStamps = albumStampMap,
            songs = songTriples,
            lyricsSpans = HashMap(freshSpans),
            outdatedDoujinProductIds = outdatedIds,
        )
    }

    private fun songRecordLine(
        song: org.oxycblt.musikr.Song,
        clusterKey: String,
        passthrough: LyricsSpanReader?,
        inlineLyrics: Boolean = true,
    ): String {
        val webDavSong = song as? WebDavSong
        val url = song.uri.toString()
        val parts = ArrayList<String>(32)

        parts.add(field("t", quote(REC_SONG)))
        parts.add(field("url", quote(url)))
        parts.add(field("ak", quote(clusterKey)))

        val fileName =
            webDavSong
                ?.let {
                    val p = it.uri.path ?: ""
                    p.substringAfterLast('/')
                }
                ?.takeIf { it.isNotEmpty() } ?: song.name.resolve(context)
        parts.add(field("name", quote(fileName)))
        parts.add(field("size", song.size.toString()))

        val parentDir =
            song.uri.path?.trimEnd('/')?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""
        parts.add(field("parentDirName", quote(parentDir)))
        parts.add(
            field("modifiedMs", (webDavSong?.modifiedMs ?: System.currentTimeMillis()).toString())
        )
        // 首次入库时间：ByDateAdded 排序与「添加日期」副标题的依据。
        // 老缓存行没有 ad 字段，读回来是 null，由加载方种成当天后补写一次盘。
        parts.add(field("ad", song.addedMs.toString()))

        val webDavCover = webDavSong?.cover as? WebDavCover
        val coverUrl = webDavCover?.url
        if (!coverUrl.isNullOrEmpty()) {
            parts.add(field("coverUrl", quote(coverUrl)))
        }
        val coverStamp = webDavCover?.stamp
        if (!coverStamp.isNullOrEmpty()) {
            parts.add(field("cs", quote(coverStamp)))
        }

        parts.add(field("title", quote(song.name.resolve(context))))
        parts.add(field("artist", quote(song.artists.firstOrNull()?.name?.resolve(context) ?: "")))
        parts.add(field("album", quote(song.album.name.resolve(context))))
        val trackVal = song.track
        if (trackVal != null) {
            parts.add(field("track", trackVal.toString()))
        }
        parts.add(field("durationMs", song.durationMs.toString()))

        if (inlineLyrics) {
            val lyrics = webDavSong?.lyrics?.takeIf { it.isNotEmpty() } ?: passthrough?.read(url)
            if (!lyrics.isNullOrEmpty()) {
                parts.add(field("lyrics", quote(lyrics)))
            }
        }

        if (!webDavSong?.albumArtist.isNullOrEmpty()) {
            parts.add(field("albumArtist", quote(webDavSong.albumArtist)))
        }
        if (!webDavSong?.genre.isNullOrEmpty()) {
            parts.add(field("genre", quote(webDavSong.genre)))
        }
        parts.add(field("trackNo", (webDavSong?.trackNo ?: (song.track ?: 0)).toString()))
        parts.add(field("trackTotal", (webDavSong?.trackTotal ?: 0).toString()))
        parts.add(field("discNo", (webDavSong?.discNo ?: (song.disc?.number ?: 0)).toString()))
        parts.add(field("discTotal", (webDavSong?.discTotal ?: 0).toString()))
        if (!webDavSong?.year.isNullOrEmpty()) {
            parts.add(field("year", quote(webDavSong.year)))
        }
        val audioFmt = webDavSong?.audioFormat
        if (!audioFmt.isNullOrEmpty()) {
            parts.add(field("format", quote(audioFmt)))
        }
        parts.add(field("bitrateKbps", song.bitrateKbps.toString()))
        parts.add(field("sampleRateHz", song.sampleRateHz.toString()))
        if (!webDavSong?.comment.isNullOrEmpty()) {
            parts.add(field("comment", quote(webDavSong.comment)))
        }
        if (!webDavSong?.description.isNullOrEmpty()) {
            parts.add(field("description", quote(webDavSong.description)))
        }
        if (!webDavSong?.summary.isNullOrEmpty()) {
            parts.add(field("summary", quote(webDavSong.summary)))
        }
        val rj = webDavSong?.rjCode ?: RjCodeExtractor.extract(url)
        if (!rj.isNullOrEmpty()) {
            parts.add(field("rjCode", quote(rj)))
        }

        val artistsJson = StringBuilder()
        artistsJson.append('[')
        for ((index, a) in song.artists.withIndex()) {
            if (index > 0) {
                artistsJson.append(',')
            }
            artistsJson.append(quote(a.name.resolve(context)))
        }
        artistsJson.append(']')
        parts.add(field("artists", artistsJson.toString()))

        if (!webDavSong?.etag.isNullOrEmpty()) {
            parts.add(field("etag", quote(webDavSong.etag)))
        }

        return parts.joinToString(prefix = "{", postfix = "}")
    }

    suspend fun loadCachedEntries(
        outdatedDoujinProductIds: MutableSet<String>? = null
    ): List<Pair<WebDavFileInfo, WebDavParsedMetadata>> =
        loadCachedEntriesInternal(outdatedDoujinProductIds, allowedModes = null)

    private suspend fun loadCachedEntriesInternal(
        outdatedDoujinProductIds: MutableSet<String>?,
        allowedModes: Set<RemoteBackendMode>?,
    ): List<Pair<WebDavFileInfo, WebDavParsedMetadata>> =
        withContext(Dispatchers.IO) {
            val file = cacheFile
            if (!file.exists() || file.length() == 0L) {
                return@withContext emptyList()
            }
            val sourceLen = file.length()
            val sourceMtime = file.lastModified()
            // 优先命中紧凑二进制快速镜像（跳过 130MB 歌词正文 I/O 与 JSON 解析，支持按启用源零分配跳过）
            val fast =
                WebDavLibraryFastCache.readIfFresh(
                    fastFile = fastCacheFile,
                    sourceLength = sourceLen,
                    sourceLastModified = sourceMtime,
                    allowedModes = allowedModes,
                )
            if (fast != null) {
                outdatedDoujinProductIds?.addAll(fast.outdatedDoujinProductIds)
                lyricsIndex = LyricsIndex(sourceLen, sourceMtime, fast.lyricsSpans)
                return@withContext fast.entries
            }
            // 旧格式是整个库一行的巨型 JSON，直接 readLine 会把它重新读成一个大 String 打穿堆，
            // 所以先用字节前缀判定格式
            if (!isLineDelimitedCache(file)) {
                L.w("Legacy WebDAV cache format detected, discarding and clearing cache")
                clearCache()
                return@withContext emptyList()
            }
            try {
                val spans = HashMap<String, LyricsSpan>()
                val outdatedCollector = outdatedDoujinProductIds ?: mutableSetOf()
                var snapshot: WebDavLibraryFastCache.SnapshotData? = null
                NdJsonLineReader(FileInputStream(file)).use { reader ->
                    val result =
                        readRecordsFrom(
                            nextLine = { reader.readLine() },
                            outdatedDoujinProductIds = outdatedCollector,
                            lyricsSpans = spans,
                            onSnapshotReady = { snapshot = it },
                        )
                    if (result == null) {
                        L.w("Unusable WebDAV cache, discarding and clearing cache")
                        clearCache()
                        emptyList()
                    } else {
                        // 快照与它对应的那一版文件绑定：长度或修改时间一变，全部偏移就此作废
                        lyricsIndex = LyricsIndex(sourceLen, sourceMtime, spans)
                        val readySnapshot = snapshot
                        if (readySnapshot != null) {
                            val targetFast = fastCacheFile
                            fastCacheScope.launch {
                                WebDavLibraryFastCache.write(
                                    fastFile = targetFast,
                                    sourceLength = sourceLen,
                                    sourceLastModified = sourceMtime,
                                    data = readySnapshot,
                                )
                            }
                        }
                        if (allowedModes == null) {
                            result
                        } else {
                            result.filter { RemoteBackendMode.fromUrl(it.first.url) in allowedModes }
                        }
                    }
                }
            } catch (e: Throwable) {
                L.e(e, "Failed to load cached WebDAV entries")
                emptyList()
            }
        }

    /**
     * 取一首 WebDAV 歌曲的歌词。
     *
     * 本轮扫描/解析已经把正文放进内存的直接用；冷启动读回来的库只留下字节位置，就按 span 去文件里 读那一段字节。这里不放内存缓存：哪些歌值得留在记忆里由调用方决定。
     *
     * 保持 internal：歌词正文不该被更多调用方随手拉进内存，播放侧与详情侧这两个入口之外再加人要重新想过。
     */
    internal suspend fun readLyrics(song: WebDavSong): String? =
        withContext(Dispatchers.IO) {
            val inMemory = song.lyrics?.takeIf { it.isNotEmpty() }
            if (inMemory != null) {
                return@withContext inMemory
            }
            val url = song.uri.toString()
            val alias = urlAliases[url]
            // 1. 优先从独立外置歌词库 webdav_lyrics.ndjson O(1) seek 读取
            val extFile = lyricsFile
            if (extFile.exists() && extFile.length() > 0L) {
                val extIndex = externalLyricsIndexFor(extFile)
                if (
                    extIndex != null &&
                        (extIndex.spans.containsKey(url) ||
                            (alias != null && extIndex.spans.containsKey(alias)))
                ) {
                    val found =
                        runCatching {
                                LyricsSpanReader(extFile, extIndex.spans, urlAliases).use {
                                    it.read(url)
                                }
                            }
                            .onFailure { L.e(it, "External cached lyric span unreadable for %s", url) }
                            .getOrNull()
                    if (found != null) {
                        return@withContext found
                    }
                }
            }
            // 2. 兼容尚未迁移的旧版 webdav_library.json 内联歌词
            val file = cacheFile
            if (!file.exists() || file.length() == 0L) {
                return@withContext null
            }
            val index = lyricsIndexFor(file) ?: return@withContext null
            if (
                !index.spans.containsKey(url) && (alias == null || !index.spans.containsKey(alias))
            ) {
                return@withContext null
            }
            runCatching { LyricsSpanReader(file, index.spans, urlAliases).use { it.read(url) } }
                .onFailure { L.e(it, "Cached lyric span present but unreadable for %s", url) }
                .getOrNull()
        }

    private fun externalLyricsIndexFor(file: File): LyricsIndex? {
        val fileLength = file.length()
        val lastModified = file.lastModified()
        val current = externalLyricsIndex
        if (
            current != null &&
                current.fileLength == fileLength &&
                current.lastModified == lastModified
        ) {
            return current
        }
        val rebuilt =
            runCatching { rebuildLyricsIndexFrom(file, 0L, emptyMap()) }
                .onFailure { L.w(it, "Failed to rebuild the external cached lyric index") }
                .getOrNull()
        if (rebuilt == null) {
            externalLyricsIndex = null
            return null
        }
        val index = LyricsIndex(fileLength, lastModified, rebuilt)
        externalLyricsIndex = index
        return index
    }

    /** 从指定字节偏移增量扫描歌词索引，追加写后无需重扫已索引的前半段文件。 */
    private fun rebuildLyricsIndexFrom(
        file: File,
        startOffset: Long,
        baseSpans: Map<String, LyricsSpan>,
    ): Map<String, LyricsSpan> {
        val spans = HashMap<String, LyricsSpan>(baseSpans)
        val out = IntArray(SPAN_REBUILD_KEYS.size * 2)
        FileInputStream(file).use { fis ->
            if (startOffset > 0L) {
                var remaining = startOffset
                while (remaining > 0L) {
                    val skipped = fis.skip(remaining)
                    if (skipped <= 0L) break
                    remaining -= skipped
                }
            }
            NdJsonLineReader(fis).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val bytes = line.bytes
                    if (bytes.isEmpty() || isNonSongPrefix(bytes)) {
                        continue
                    }
                    val matched = topLevelStringFields(bytes, bytes.size, SPAN_REBUILD_KEYS, out)
                    if (matched < 0 || out[0] < 0 || out[2] < 0) {
                        continue
                    }
                    val url =
                        unescapeJsonStringBytes(bytes.copyOfRange(out[0], out[0] + out[1]), out[1])
                    spans[url] = LyricsSpan(startOffset + line.startOffset + out[2], out[3])
                }
            }
        }
        return spans
    }

    /**
     * 快照只在它对应的那一版文件上成立：长度或修改时间一变就整份重建。
     *
     * 重建只走字节游标取 url 与歌词两段的**位置**，不解析也不物化正文，比重扫云盘便宜得多——代价是 42.8MB 的一次顺序读，而且只在写盘之后或进程刚起来时发生。
     */
    private fun lyricsIndexFor(file: File): LyricsIndex? {
        val fileLength = file.length()
        val lastModified = file.lastModified()
        val current = lyricsIndex
        if (
            current != null &&
                current.fileLength == fileLength &&
                current.lastModified == lastModified
        ) {
            return current
        }
        val rebuilt =
            runCatching { rebuildLyricsIndex(file) }
                .onFailure { L.w(it, "Failed to rebuild the cached lyric index") }
                .getOrNull()
        if (rebuilt == null) {
            lyricsIndex = null
            return null
        }
        val index = LyricsIndex(fileLength, lastModified, rebuilt)
        lyricsIndex = index
        return index
    }

    private fun rebuildLyricsIndex(file: File): Map<String, LyricsSpan> {
        val start = System.currentTimeMillis()
        val spans = HashMap<String, LyricsSpan>()
        val out = IntArray(SPAN_REBUILD_KEYS.size * 2)
        NdJsonLineReader(FileInputStream(file)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val bytes = line.bytes
                if (bytes.isEmpty() || isNonSongPrefix(bytes)) {
                    continue
                }
                val matched = topLevelStringFields(bytes, bytes.size, SPAN_REBUILD_KEYS, out)
                if (matched < 0 || out[0] < 0 || out[2] < 0) {
                    continue
                }
                val url =
                    unescapeJsonStringBytes(bytes.copyOfRange(out[0], out[0] + out[1]), out[1])
                spans[url] = LyricsSpan(line.startOffset + out[2], out[3])
            }
        }
        L.d(
            "Rebuilt the cached lyric index: ${spans.size} songs in ${System.currentTimeMillis() - start}ms " +
                "(${file.length() / 1048576}MB scanned)"
        )
        return spans
    }

    private fun isLineDelimitedCache(file: File): Boolean =
        try {
            val prefix = ByteArray(REC_HEADER_PREFIX.length)
            FileInputStream(file).use { fis ->
                var filled = 0
                while (filled < prefix.size) {
                    val read = fis.read(prefix, filled, prefix.size - filled)
                    if (read < 0) {
                        return@use false
                    }
                    filled += read
                }
                String(prefix, StandardCharsets.UTF_8) == REC_HEADER_PREFIX
            }
        } catch (e: Throwable) {
            L.e(e, "Failed to sniff WebDAV cache format")
            false
        }

    /**
     * 字节行版本：歌词只记位置、不进内存。冷启动走这条。
     *
     * 参数与返回里都带 internal 类型，所以整个方法也只能 internal；生产调用方只有 [loadCachedEntries]，其余是同模块的单测。
     *
     * 不提供 BufferedReader 重载：这里的全部意义就是让歌词不进内存，留一条「整行按字符读、歌词照样 物化」的后门，下一个改这块的人一定会顺手用回去。测试要用字符流时，包一层
     * `NdJsonLineReader(bytes(...))` 就是同一条路径。
     *
     * @param lyricsSpans 收集器。传 null 表示这次既不要正文也不要位置——那份歌词就此两头落空， 所以会记一条警告，别让这种调用静默通过。
     */
    internal fun readRecords(
        reader: NdJsonLineReader,
        outdatedDoujinProductIds: MutableSet<String>? = null,
        lyricsSpans: MutableMap<String, LyricsSpan>? = null,
    ): List<Pair<WebDavFileInfo, WebDavParsedMetadata>>? {
        if (lyricsSpans == null) {
            L.w(
                "Reading the WebDAV cache without a lyric span collector: lyrics stay in the file but " +
                    "are neither located nor decoded"
            )
        }
        return readRecordsFrom({ reader.readLine() }, outdatedDoujinProductIds, lyricsSpans)
    }

    /**
     * @param outdatedDoujinProductIds 收集器：传入一个空集合，本次读到的「还能渲染但代际落后」的 `dm` 的作品号会被装进去。调用方据此让 loader
     *   重取这些专辑的 dlsite.json——旧 dm 原样保留 用于渲染，取到新数据才替换，所以云盘副本缺文件也只是这一轮白跑一次请求。
     * @param lyricsSpans 收集器：歌曲行里的歌词只记下**它在文件里的字节位置**，既不解码也不进内存。 本机 42.8MB 缓存里
     *   27.3MB（64%）是歌词，这一步做完，冷启动的解码量与分配量都由它决定。
     * @return 缓存内容，或 null 表示这份缓存不可用需要作废重扫
     */
    private fun readRecordsFrom(
        nextLine: () -> NdJsonLine?,
        outdatedDoujinProductIds: MutableSet<String>?,
        lyricsSpans: MutableMap<String, LyricsSpan>?,
        onSnapshotReady: ((WebDavLibraryFastCache.SnapshotData) -> Unit)? = null,
    ): List<Pair<WebDavFileInfo, WebDavParsedMetadata>>? {
        val albumExtraMap = mutableMapOf<String, List<ExtraMediaItem>>()
        val extraInternMap = HashMap<String, ExtraMediaItem>(2048)
        val albumDoujinMap = mutableMapOf<String, DoujinMeta>()
        val albumDoujinStampMap = mutableMapOf<String, String>()
        val songs = mutableListOf<Triple<WebDavFileInfo, WebDavParsedMetadata, String?>>()
        var headerSeen = false
        val spanOut = IntArray(2)

        while (true) {
            val line = nextLine() ?: break
            val bytes = line.bytes
            if (bytes.isEmpty()) {
                continue
            }
            // 先定位歌词正文的字节区间，再决定喂给解析器的那段字节：正文留在文件里，一个字节都不进字符串。
            // 专辑行（{"t":"a"...}）和头行（{"t":"h"...}）不含歌词，直接跳过整行字节扫描。
            var lyricFrom = -1
            var lyricLength = 0
            val spanSink = lyricsSpans
            if (spanSink != null && !isNonSongPrefix(bytes)) {
                if (
                    topLevelStringFields(bytes, bytes.size, LYRICS_SCAN_KEYS, spanOut) >= 0 &&
                        spanOut[0] >= 0
                ) {
                    lyricFrom = spanOut[0]
                    lyricLength = spanOut[1]
                }
            }

            val text =
                if (lyricFrom < 0) {
                    line.text
                } else {
                    // lyricFrom 是左引号之后的第一个字节，lyricFrom+lyricLength 正好落在右引号上；
                    // 把中间那段抽掉，"lyrics":"…长正文…" 就还原成合法的 "lyrics":""。
                    val stripped = ByteArray(bytes.size - lyricLength)
                    bytes.copyInto(stripped, 0, 0, lyricFrom)
                    bytes.copyInto(stripped, lyricFrom, lyricFrom + lyricLength, bytes.size)
                    String(stripped, StandardCharsets.UTF_8)
                }
            val record =
                runCatching { NdJson.parseObject(text, LYRICS_KEY) }
                    .getOrElse {
                        L.w(it, "Malformed WebDAV cache record, discarding cache")
                        return null
                    }
            when (record.str("t")) {
                REC_HEADER -> {
                    if (headerSeen || record.int("v") != 2) {
                        return null
                    }
                    headerSeen = true
                }
                REC_ALBUM -> {
                    val albumKey = record.str("k")
                    val extras = record["e"]
                    if (!albumKey.isNullOrEmpty() && extras is List<*>) {
                        albumExtraMap[albumKey] =
                            extras.mapNotNull { entry ->
                                if (entry is Map<*, *>) {
                                    extraMediaFrom(entry)?.let { item ->
                                        val internKey =
                                            "${item.uri}|${item.name}|${item.type.ordinal}|${item.sizeBytes}|${item.parentDirName}"
                                        extraInternMap.getOrPut(internKey) { item }
                                    }
                                } else {
                                    null
                                }
                            }
                    }
                    // 分节改造之前写的 dm 只有整段正文：丢掉它，让 loader 重取这一个文件即可，
                    // 曲目缓存原样保留，不构成重扫。
                    val doujin =
                        if (isStaleDoujinCacheLine(record["dm"])) {
                            null
                        } else {
                            decodeDoujinMeta(record["dm"])
                        }
                    // 代际落后但还能渲染的：照旧用，只把作品号登记给 loader 去重取那一个文件
                    if (doujin != null && isOutdatedDoujinCacheLine(record["dm"])) {
                        outdatedDoujinProductIds?.add(doujin.productId)
                    }
                    if (!albumKey.isNullOrEmpty() && doujin != null) {
                        albumDoujinMap[albumKey] = doujin
                    }
                    val doujinStamp = record.str("ds")?.takeIf { it.isNotEmpty() && it != "null" }
                    if (!albumKey.isNullOrEmpty() && doujinStamp != null) {
                        albumDoujinStampMap[albumKey] = doujinStamp
                    }
                }
                REC_SONG -> {
                    // 自带 extraMedia 的歌曲记录属于流式改造之前的格式
                    if (record.containsKey("extraMedia")) {
                        return null
                    }
                    val songRecord = songFrom(record)
                    if (songRecord != null) {
                        songs.add(songRecord)
                        if (lyricFrom >= 0) {
                            spanSink?.put(
                                songRecord.first.url,
                                LyricsSpan(line.startOffset + lyricFrom, lyricLength),
                            )
                        }
                    }
                }
                else -> return null
            }
        }

        if (!headerSeen) {
            return null
        }

        if (onSnapshotReady != null && lyricsSpans != null) {
            onSnapshotReady(
                WebDavLibraryFastCache.SnapshotData(
                    albumExtras = HashMap(albumExtraMap),
                    albumDoujin = HashMap(albumDoujinMap),
                    albumDoujinStamps = HashMap(albumDoujinStampMap),
                    songs = ArrayList(songs),
                    lyricsSpans = HashMap(lyricsSpans),
                    outdatedDoujinProductIds = outdatedDoujinProductIds?.toSet().orEmpty(),
                )
            )
        }

        return mapSongRecords(songs, albumExtraMap, albumDoujinMap, albumDoujinStampMap)
    }

    /** 缓存行的类型字符（`h`/`a`/`s`），只看行首 8 个字节，绝不把可能带歌词的整行物化成字符串。 */
    private fun cacheLineType(bytes: ByteArray): Char? {
        if (bytes.size < 8) return null
        if (bytes[0] != OPEN_BRACE || bytes[1] != QUOTE ||
            bytes[2] != 't'.code.toByte() || bytes[3] != QUOTE ||
            bytes[4] != COLON || bytes[5] != QUOTE || bytes[7] != QUOTE
        ) {
            return null
        }
        return bytes[6].toInt().toChar()
    }

    /** 按 [topLevelStringFields] 给出的 (起点, 字节数) 取出一个顶层字符串字段，不触碰同一行的其它正文。 */
    private fun byteFieldString(bytes: ByteArray, from: Int, length: Int): String? =
        if (from < 0 || length <= 0) null
        else
            runCatching { unescapeJsonStringBytes(bytes.copyOfRange(from, from + length), length) }
                .getOrNull()

    /** 快速判断是否为专辑行（{"t":"a"...）或头行（{"t":"h"...），避免对 20KB+ 专辑行做无意义歌词字节扫描。 */
    private fun isNonSongPrefix(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        return bytes[0] == OPEN_BRACE &&
            bytes[1] == QUOTE &&
            bytes[2] == 't'.code.toByte() &&
            bytes[3] == QUOTE &&
            bytes[4] == COLON &&
            bytes[5] == QUOTE &&
            (bytes[6] == 'a'.code.toByte() || bytes[6] == 'h'.code.toByte()) &&
            bytes[7] == QUOTE
    }

    /** 把读到的歌曲三元组落成对外可见的条目：专辑行里的 extras 与 `dm` 按 clusterKey 回填到各自专辑。 */
    private fun mapSongRecords(
        songs: List<Triple<WebDavFileInfo, WebDavParsedMetadata, String?>>,
        albumExtraMap: Map<String, List<ExtraMediaItem>>,
        albumDoujinMap: Map<String, DoujinMeta>,
        albumDoujinStampMap: Map<String, String>,
    ): List<Pair<WebDavFileInfo, WebDavParsedMetadata>> {
        return songs.map { (fileInfo, meta, albumKey) ->
            val extras = albumExtraMap[albumKey].orEmpty()
            val withExtras =
                if (extras.isNotEmpty() && fileInfo.extraMedia.isEmpty()) {
                    fileInfo.copy(extraMedia = extras)
                } else {
                    fileInfo
                }
            val doujin = albumDoujinMap[albumKey]
            val doujinStamp = albumDoujinStampMap[albumKey]
            val withDoujin =
                if (
                    (doujin != null && withExtras.doujinMeta == null) ||
                        (doujinStamp != null && withExtras.doujinStamp == null)
                ) {
                    withExtras.copy(
                        doujinMeta = withExtras.doujinMeta ?: doujin,
                        doujinStamp = withExtras.doujinStamp ?: doujinStamp,
                    )
                } else {
                    withExtras
                }
            withDoujin to meta
        }
    }

    private fun extraMediaFrom(map: Map<*, *>): ExtraMediaItem? {
        val uriStr = map.str("uri")
        if (uriStr.isNullOrEmpty()) {
            return null
        }
        val type =
            runCatching { ExtraMediaItem.MediaType.valueOf(map.str("type").orEmpty()) }
                .getOrDefault(ExtraMediaItem.MediaType.TXT)
        return ExtraMediaItem(
            name = map.str("name").orEmpty(),
            uri = Uri.parse(uriStr),
            type = type,
            sizeBytes = map.lng("size") ?: 0L,
            parentDirName = map.str("parentDirName").orEmpty(),
        )
    }

    private fun songFrom(
        record: Map<String, Any?>
    ): Triple<WebDavFileInfo, WebDavParsedMetadata, String?>? {
        val url = record.str("url") ?: return null
        val albumKey = record.str("ak")
        val rawArtists = record["artists"]
        val artistsList =
            if (rawArtists is List<*>) {
                rawArtists.mapNotNull { it as? String }
            } else {
                emptyList()
            }

        val pair =
            buildParsedSong(
                url = url,
                rawName = record.str("name").orEmpty(),
                size = record.lng("size") ?: 0L,
                parentDir = record.str("parentDirName").orEmpty(),
                modifiedMs = record.lng("modifiedMs") ?: 0L,
                addedMs = record.lng("ad"),
                coverUrl = record.str("coverUrl")?.takeIf { it.isNotEmpty() && it != "null" },
                coverStamp = record.str("cs")?.takeIf { it.isNotEmpty() && it != "null" },
                etag = record.str("etag")?.takeIf { it.isNotEmpty() && it != "null" },
                rawTitle = record.str("title").orEmpty(),
                artist = record.str("artist").orEmpty(),
                album = record.str("album").orEmpty(),
                track = record.int("track"),
                durationMs = record.lng("durationMs") ?: 0L,
                albumArtist = record.str("albumArtist")?.takeIf { it.isNotBlank() && it != "null" },
                genre = record.str("genre")?.takeIf { it.isNotBlank() && it != "null" },
                trackNo = record.int("trackNo") ?: 0,
                trackTotal = record.int("trackTotal") ?: 0,
                discNo = record.int("discNo") ?: 0,
                discTotal = record.int("discTotal") ?: 0,
                year = record.str("year")?.takeIf { it.isNotBlank() && it != "null" },
                format = record.str("format")?.takeIf { it.isNotBlank() && it != "null" },
                bitrateKbps = record.int("bitrateKbps") ?: 320,
                sampleRateHz = record.int("sampleRateHz") ?: 44100,
                comment = record.str("comment")?.takeIf { it.isNotBlank() && it != "null" },
                description = record.str("description")?.takeIf { it.isNotBlank() && it != "null" },
                summary = record.str("summary")?.takeIf { it.isNotBlank() && it != "null" },
                rawRjCode = record.str("rjCode")?.takeIf { it.isNotBlank() && it != "null" },
                rawArtistsList = artistsList,
            )
        return Triple(pair.first, pair.second, albumKey)
    }

    private fun buildParsedSong(
        url: String,
        rawName: String,
        size: Long,
        parentDir: String,
        modifiedMs: Long,
        addedMs: Long?,
        coverUrl: String?,
        coverStamp: String?,
        etag: String?,
        rawTitle: String,
        artist: String,
        album: String,
        track: Int?,
        durationMs: Long,
        albumArtist: String?,
        genre: String?,
        trackNo: Int,
        trackTotal: Int,
        discNo: Int,
        discTotal: Int,
        year: String?,
        format: String?,
        bitrateKbps: Int,
        sampleRateHz: Int,
        comment: String?,
        description: String?,
        summary: String?,
        rawRjCode: String?,
        rawArtistsList: List<String>,
    ): Pair<WebDavFileInfo, WebDavParsedMetadata> {
        var name = rawName
        if (name.isEmpty() && url.isNotEmpty()) {
            name = url.substringAfterLast('/')
        }
        val title = if (rawTitle.isEmpty()) name else rawTitle
        val rjCode = if (rawRjCode.isNullOrEmpty()) RjCodeExtractor.extract(url) else rawRjCode

        val artistsList = mutableListOf<String>()
        for (a in rawArtistsList) {
            for (norm in ArtistSplitter.splitAndNormalize(a)) {
                if (!artistsList.contains(norm)) {
                    artistsList.add(norm)
                }
            }
        }
        if (artistsList.isEmpty() && artist.isNotBlank() && artist != "Unknown Artist") {
            for (norm in ArtistSplitter.splitAndNormalize(artist)) {
                if (!artistsList.contains(norm)) {
                    artistsList.add(norm)
                }
            }
        }

        val fileInfo =
            WebDavFileInfo(
                url = url,
                name = name,
                size = size,
                parentDirName = parentDir,
                modifiedMs = if (modifiedMs != 0L) modifiedMs else System.currentTimeMillis(),
                coverUrl = coverUrl,
                coverStamp = coverStamp,
                etag = etag,
                extraMedia = emptyList(),
                addedMs = addedMs,
            )

        val meta =
            WebDavParsedMetadata(
                title = title,
                artist = artist,
                artists = artistsList,
                album = album,
                track = if (trackNo > 0) trackNo else track,
                durationMs = durationMs,
                // 缓存读取这一路永远不给歌词正文：正文只留在文件里，位置由 lyricsSpans 交出去。
                // 扫描路径（WebDavMetadataParser）才往这个字段填真内容。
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

        return fileInfo to meta
    }

    suspend fun loadCachedMap(
        modes: Set<RemoteBackendMode>? = null
    ): Map<String, Pair<WebDavFileInfo, WebDavParsedMetadata>> {
        if (modes != null && modes.isEmpty()) {
            return emptyMap()
        }
        val entries = loadCachedEntries()
        val filtered =
            if (modes == null) {
                entries
            } else {
                entries.filter { RemoteBackendMode.fromUrl(it.first.url) in modes }
            }
        return filtered.associateBy { it.first.url }
    }

    /**
     * 缓存里记录的解析器元数据版本。缺失（老缓存）视为 0。 版本落后说明条目可能带着旧解析逻辑的错误结果，增量同步时必须重解析， 否则 etag/修改时间没变就永远复用旧元数据（时长
     * 0、声优只留一位等）。
     */
    fun cachedMetadataRev(): Int {
        val file = cacheFile
        if (!file.exists() || file.length() == 0L) {
            return CURRENT_METADATA_REV
        }
        return try {
            BufferedReader(InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8), 65536).use {
                reader ->
                val line = reader.readLine() ?: return CURRENT_METADATA_REV
                val record = runCatching { NdJson.parseObject(line) }.getOrNull() ?: return 0
                if (record.str("t") != REC_HEADER) return 0
                record.int("rev") ?: 0
            }
        } catch (e: Throwable) {
            L.e(e, "Failed to read WebDAV cache metadata revision")
            0
        }
    }

    fun isMetadataOutdated(): Boolean = cachedMetadataRev() < CURRENT_METADATA_REV

    /**
     * @param library 缓存里的曲库；没有可用缓存时为 null
     * @param seededAddedMsCount 本次有多少条历史缓存缺 `ad`，其首次入库时间被种成当天。 大于 0 时调用方需要补写一次盘，否则这个"当天"每次冷启动都会漂。
     * @param outdatedDoujinProductIds 这份缓存里「还能渲染但分节代际落后」的专辑作品号。调用方 把它们交给
     *   [org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader.fillLibrary]，那几个专辑会 重取自己的 dlsite.json；旧
     *   dm 已经照常带在曲库里，所以重取失败也不会把卡片变空。
     */
    data class LoadResult(
        val library: WebDavLibrary?,
        val seededAddedMsCount: Int,
        val outdatedDoujinProductIds: Set<String> = emptySet(),
    )

    suspend fun loadLibrary(allowedModes: Set<RemoteBackendMode>? = null): LoadResult =
        withContext(Dispatchers.IO) {
            if (allowedModes != null && allowedModes.isEmpty()) {
                return@withContext LoadResult(null, 0)
            }
            val outdated = mutableSetOf<String>()
            val list = loadCachedEntriesInternal(outdated, allowedModes)
            if (list.isEmpty()) {
                return@withContext LoadResult(null, 0)
            }
            val usesWebDav =
                allowedModes?.contains(RemoteBackendMode.WEBDAV)
                    ?: list.any { RemoteBackendMode.fromUrl(it.first.url) == RemoteBackendMode.WEBDAV }
            val authHeader = if (usesWebDav) resolveAuthHeader() else null
            val seededAddedMsCount = list.count { it.first.addedMs == null }
            val library = WebDavLibraryBuilder.build(list, authHeader)
            L.d("Loaded ${library.songs.size} remote songs from local cache (modes=${allowedModes?.map { it.key }})")
            LoadResult(library, seededAddedMsCount, outdated)
        }

    /** 仅清除指定云端源的磁盘缓存条目，完整保留其他源的歌曲、专辑及歌词。 */
    suspend fun clearCacheForMode(mode: RemoteBackendMode) =
        withContext(Dispatchers.IO) {
            saveMutex.withLock {
                val sourceFile = cacheFile
                if (!sourceFile.exists() || sourceFile.length() == 0L || !isLineDelimitedCache(sourceFile)) {
                    return@withContext
                }
                val preserved = collectPreservedRecords(sourceFile, setOf(mode))
                if (preserved.preservedSongSpans.isEmpty()) {
                    clearCache()
                    return@withContext
                }
                val tempFile = File(context.filesDir, "$CACHE_FILE_NAME.tmp")
                try {
                    FileOutputStream(tempFile).use { fos ->
                        BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8), 65536).use { bw ->
                            val remainingModes =
                                preserved.songUrls
                                    .asSequence()
                                    .map { RemoteBackendMode.fromUrl(it) }
                                    .toSet()
                            val bm =
                                when {
                                    remainingModes.size > 1 -> HEADER_BM_MULTI
                                    remainingModes.size == 1 -> remainingModes.first().key
                                    else -> activeBackendMode().key
                                }
                            bw.write(
                                "{" +
                                    field("t", quote(REC_HEADER)) +
                                    "," +
                                    field("v", "2") +
                                    "," +
                                    field("savedAt", System.currentTimeMillis().toString()) +
                                    "," +
                                    field("rev", CURRENT_METADATA_REV.toString()) +
                                    "," +
                                    field("bm", quote(bm)) +
                                    "}"
                            )
                            bw.newLine()
                            for (albumLine in preserved.albumLinesByKey.values) {
                                bw.write(albumLine)
                                bw.newLine()
                            }
                            if (preserved.preservedSourceFile != null) {
                                writePreservedSongBytes(
                                    bw,
                                    preserved.preservedSongSpans,
                                    preserved.preservedSourceFile,
                                )
                            }
                            bw.flush()
                        }
                    }
                    val freshSpans = rebuildLyricsIndex(tempFile)
                    if (!tempFile.renameTo(sourceFile)) {
                        tempFile.copyTo(sourceFile, overwrite = true)
                        tempFile.delete()
                    }
                    deleteFastCache()
                    lyricsIndex =
                        LyricsIndex(sourceFile.length(), sourceFile.lastModified(), freshSpans)
                    L.i(
                        "Cleared cache for mode=${mode.key}, preserved ${preserved.preservedSongSpans.size} songs from other sources"
                    )
                } catch (e: Throwable) {
                    L.e(e, "Failed to clear cache for mode=${mode.key}")
                    if (tempFile.exists()) {
                        tempFile.delete()
                    }
                }
            }
        }

    /** 缓存不可用时只留档不删除：失配几乎都由版本判定引起，直接删等于丢掉整份扫描结果。 只保留最近一份留档，留档失败才退回删除。 */
    fun clearCache() {
        lyricsIndex = null
        externalLyricsIndex = null
        deleteFastCache()
        val file = cacheFile
        if (!file.exists()) {
            return
        }
        val archive = File(context.filesDir, "$CACHE_FILE_NAME.stale")
        val archived =
            runCatching {
                    archive.delete()
                    file.renameTo(archive) ||
                        (file.copyTo(archive, overwrite = true).exists() && file.delete())
                }
                .getOrDefault(false)
        if (archived) {
            L.w(
                "WebDAV library cache unusable, kept as ${archive.name} (${archive.length()} bytes)"
            )
        } else {
            file.delete()
            L.d("WebDAV library cache cleared")
        }
    }

    private fun field(name: String, rawValue: String): String = NdJson.quote(name) + ":" + rawValue

    private fun quote(value: String): String = NdJson.quote(value)

    private fun Map<*, *>.str(key: String): String? = this[key] as? String

    private fun Map<*, *>.lng(key: String): Long? = (this[key] as? String)?.toLongOrNull()

    private fun Map<*, *>.int(key: String): Int? = (this[key] as? String)?.toIntOrNull()

    companion object {
        /** 曲库索引的文件名。备份侧要访问同一个文件，所以放在这里而不是实例私有。 */
        const val CACHE_FILE_NAME = "webdav_library.json"

        /** 独立外置歌词库文件名：每行 `{"url":"...","lyrics":"..."}`，追加写 + O(1) 字节游标直读。 */
        const val LYRICS_FILE_NAME = "webdav_lyrics.ndjson"

        /** 解析逻辑的版本号，改动 WebDavMetadataParser 的取值逻辑（时长、艺术家切分等）时递增， 让旧缓存条目在下一次增量同步时重解析一次。 */
        const val CURRENT_METADATA_REV = 2
        private const val REC_HEADER = "h"
        private const val REC_ALBUM = "a"
        private const val REC_SONG = "s"
        private const val REC_HEADER_PREFIX = "{\"t\":\"h"
        private const val HEADER_BM_MULTI = "multi"
    }
}

private const val LYRICS_KEY = "lyrics"
private const val URL_KEY = "url"

/** 启动解析只需要歌词一段：url 已经在解析出来的记录里。 */
internal val LYRICS_SCAN_KEYS = arrayOf(LYRICS_KEY)

/** span 重建要自己认出这一行属于哪首歌，所以 url 排在前面、歌词排在后面。 */
private val SPAN_REBUILD_KEYS = arrayOf(URL_KEY, LYRICS_KEY)

/** 保留他源歌曲时一趟字节扫描同时取 url、专辑键与歌词区间。 */
private val PRESERVED_SONG_KEYS = arrayOf(URL_KEY, "ak", LYRICS_KEY)
