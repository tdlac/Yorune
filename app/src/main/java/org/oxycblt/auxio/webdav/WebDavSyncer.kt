/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavSyncer.kt is part of Auxio.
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
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.Credentials
import org.oxycblt.auxio.R
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Scanner
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkScanner
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbScanner
import org.oxycblt.auxio.webdav.zip.RemoteZipReader
import org.oxycblt.auxio.webdav.zip.ZipPasswordStore
import org.oxycblt.auxio.webdav.zip.ZipUrl
import timber.log.Timber as L

@Singleton
class WebDavSyncer
internal constructor(
    @ApplicationContext private val context: Context,
    private val webDavSettings: WebDavSettings,
    private val webDavLibraryCache: WebDavLibraryCache,
    private val webDavCoverCache: WebDavCoverCache,
    private val cloud139Client: Cloud139Client = Cloud139Client(webDavSettings),
    private val smbClient: SmbClient = SmbClient(webDavSettings, registerAsGlobal = false),
    private val quarkClient: QuarkClient = QuarkClient(webDavSettings, registerAsGlobal = false),
    private val remoteZipReader: RemoteZipReader =
        RemoteZipReader(context, webDavSettings, ZipPasswordStore(context)),
    internal val scanner: WebDavScanner = WebDavScanner(),
    internal val parser: WebDavMetadataParser = WebDavMetadataParser(),
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        webDavSettings: WebDavSettings,
        webDavLibraryCache: WebDavLibraryCache,
        webDavCoverCache: WebDavCoverCache,
        cloud139Client: Cloud139Client,
        smbClient: SmbClient,
        quarkClient: QuarkClient,
        remoteZipReader: RemoteZipReader,
    ) : this(
        context,
        webDavSettings,
        webDavLibraryCache,
        webDavCoverCache,
        cloud139Client,
        smbClient,
        quarkClient,
        remoteZipReader,
        WebDavScanner(),
        WebDavMetadataParser(),
    )

    companion object {
        private const val CLOUD139_PERSONAL_PARSE_CONCURRENCY = 6
        private const val CLOUD139_OPENAI_PARSE_CONCURRENCY = 1
        private const val QUARK_PARSE_CONCURRENCY = 4
        private const val SMB_PARSE_CONCURRENCY = 4
        private const val WEBDAV_PARSE_CONCURRENCY = 4
        private const val POST_SYNC_COVER_PREFETCH_LIMIT = 60

        internal fun shouldAbortEmptyScan(fileCount: Int, cachedCount: Int): Boolean {
            return fileCount == 0 && cachedCount > 0
        }
    }

    data class SyncResult(
        val library: WebDavLibrary,
        val updatedCount: Int,
        val unchangedCount: Int,
        val scanDurationSec: Long,
        val isTruncated: Boolean,
        val syncedModes: Set<RemoteBackendMode> = emptySet(),
        val failedModes: Map<RemoteBackendMode, Throwable> = emptyMap(),
    )

    private data class ScannedModeBatch(
        val mode: RemoteBackendMode,
        val files: List<WebDavFileInfo>,
    )

    private fun validateModeConfig(mode: RemoteBackendMode) {
        when (mode) {
            RemoteBackendMode.CLOUD139 -> {
                if (!webDavSettings.isCloud139Authorized) {
                    throw IllegalStateException("请先在设置中完成中国移动云盘登录授权")
                }
            }
            RemoteBackendMode.QUARK -> {
                if (!webDavSettings.isQuarkAuthorized) {
                    throw IllegalStateException("请先在设置中完成夸克网盘登录授权")
                }
            }
            RemoteBackendMode.SMB -> {
                if (!webDavSettings.isSmbConfigured) {
                    throw IllegalStateException("请先在设置中配置局域网 SMB / NAS 服务器与共享目录")
                }
            }
            RemoteBackendMode.WEBDAV -> {
                val url = webDavSettings.serverUrl.trim()
                if (
                    url.isEmpty() ||
                        (!url.startsWith("http://", ignoreCase = true) &&
                            !url.startsWith("https://", ignoreCase = true))
                ) {
                    throw IllegalArgumentException(context.getString(R.string.msg_webdav_url_empty))
                }
            }
        }
    }

    private fun resolveWebDavAuthHeader(): String? {
        val username = webDavSettings.username.trim()
        val password = webDavSettings.password
        return if (username.isNotEmpty() || password.isNotEmpty()) {
            Credentials.basic(username, password)
        } else {
            null
        }
    }

    private fun resolveModesToScan(
        targetModes: Set<RemoteBackendMode>?
    ): Pair<List<RemoteBackendMode>, Set<RemoteBackendMode>> {
        if (targetModes != null && targetModes.isNotEmpty()) {
            val orderedTargets = RemoteBackendMode.DISPLAY_ORDER.filter { it in targetModes }
            val activeDisplay = (webDavSettings.activeCloudModes + orderedTargets).toSet()
            return orderedTargets to activeDisplay
        }
        val active = webDavSettings.activeCloudModes
        if (active.isNotEmpty()) {
            return active to active.toSet()
        }
        // 兼容未显式配置 enabledCloudProviders 的单测/旧环境
        val fallback = webDavSettings.backendMode ?: RemoteBackendMode.WEBDAV
        return listOf(fallback) to setOf(fallback)
    }

    suspend fun sync(
        forceRescan: Boolean,
        targetModes: Set<RemoteBackendMode>? = null,
        onProgress: suspend (WebDavSyncProgress) -> Unit = {},
    ): SyncResult =
        withContext(Dispatchers.IO) {
            val (modesToScan, activeDisplayModes) = resolveModesToScan(targetModes)
            val preservedModes = activeDisplayModes - modesToScan.toSet()

            if (modesToScan.size == 1) {
                validateModeConfig(modesToScan.first())
            }

            val webDavAuthHeader =
                if (
                    RemoteBackendMode.WEBDAV in activeDisplayModes ||
                        RemoteBackendMode.WEBDAV in modesToScan
                ) {
                    resolveWebDavAuthHeader()
                } else {
                    null
                }

            val preservedMap =
                if (preservedModes.isNotEmpty()) {
                    webDavLibraryCache.loadCachedMap(preservedModes)
                } else {
                    emptyMap()
                }

            if (forceRescan) {
                if (targetModes == null && preservedModes.isEmpty()) {
                    webDavCoverCache.clearCache()
                } else {
                    val targetOldMap = webDavLibraryCache.loadCachedMap(modesToScan.toSet())
                    targetOldMap.values
                        .asSequence()
                        .mapNotNull { it.first.coverUrl }
                        .distinct()
                        .forEach { webDavCoverCache.evict(it) }
                }
            }

            val cachedMapForTargets =
                if (forceRescan) {
                    emptyMap()
                } else {
                    webDavLibraryCache.loadCachedMap(modesToScan.toSet())
                }
            val cachedByMode =
                cachedMapForTargets.entries.groupBy(
                    keySelector = { RemoteBackendMode.fromUrl(it.key) },
                    valueTransform = { it.key to it.value },
                )

            // 缓存条目由旧解析逻辑产出时（版本号落后）必须重解析：etag/修改时间没变不代表元数据还对。
            val metadataOutdated =
                !forceRescan &&
                    cachedMapForTargets.isNotEmpty() &&
                    webDavLibraryCache.isMetadataOutdated()
            if (metadataOutdated) {
                L.i(
                    "WebDAV cache metadata revision is outdated, re-parsing ${cachedMapForTargets.size} files"
                )
            }

            // 1. Enumeration phase (per-source, fault-tolerant when scanning multiple sources)
            val scanStartTime = System.currentTimeMillis()
            val scannedBatches = mutableListOf<ScannedModeBatch>()
            val syncedModes = linkedSetOf<RemoteBackendMode>()
            val failedModes = linkedMapOf<RemoteBackendMode, Throwable>()
            val failedFallbackEntries =
                mutableListOf<Pair<WebDavFileInfo, WebDavParsedMetadata>>()

            var accumulatedDirs = 0
            var accumulatedAudios = 0

            for (mode in modesToScan) {
                var modeDirs = 0
                var modeAudios = 0
                try {
                    validateModeConfig(mode)
                    val scanResult =
                        when (mode) {
                            RemoteBackendMode.CLOUD139 ->
                                Cloud139Scanner(cloud139Client).scan(
                                    webDavSettings.cloud139RootPath
                                ) { dirs, audios ->
                                    modeDirs = dirs
                                    modeAudios = audios
                                    onProgress(
                                        WebDavSyncProgress.Scanning(
                                            accumulatedDirs + dirs,
                                            accumulatedAudios + audios,
                                        )
                                    )
                                }
                            RemoteBackendMode.QUARK ->
                                QuarkScanner(quarkClient).scan(webDavSettings.quarkRootPath) {
                                    dirs,
                                    audios ->
                                    modeDirs = dirs
                                    modeAudios = audios
                                    onProgress(
                                        WebDavSyncProgress.Scanning(
                                            accumulatedDirs + dirs,
                                            accumulatedAudios + audios,
                                        )
                                    )
                                }
                            RemoteBackendMode.SMB ->
                                SmbScanner(smbClient).scan(
                                    webDavSettings.smbShare,
                                    webDavSettings.smbRootPath,
                                ) { dirs, audios ->
                                    modeDirs = dirs
                                    modeAudios = audios
                                    onProgress(
                                        WebDavSyncProgress.Scanning(
                                            accumulatedDirs + dirs,
                                            accumulatedAudios + audios,
                                        )
                                    )
                                }
                            RemoteBackendMode.WEBDAV ->
                                scanner.scan(
                                    webDavSettings.serverUrl.trim(),
                                    webDavSettings.username.trim(),
                                    webDavSettings.password,
                                ) { dirs, audios ->
                                    modeDirs = dirs
                                    modeAudios = audios
                                    onProgress(
                                        WebDavSyncProgress.Scanning(
                                            accumulatedDirs + dirs,
                                            accumulatedAudios + audios,
                                        )
                                    )
                                }
                        }

                    accumulatedDirs += modeDirs
                    accumulatedAudios += modeAudios

                    if (scanResult.truncated) {
                        val msg =
                            context.getString(
                                R.string.msg_webdav_max_dirs_reached,
                                WebDavScanner.MAX_DIRS,
                            )
                        L.e(
                            "Remote scan (${mode.key}) reached MAX_DIRS (${WebDavScanner.MAX_DIRS}) limit: $msg"
                        )
                        throw IllegalStateException(msg)
                    }

                    val modeFiles =
                        expandZipArchives(
                            files = scanResult.files,
                            cachedMap = cachedMapForTargets,
                            forceRescan = forceRescan,
                        )
                    val modeCachedCount =
                        if (!forceRescan) {
                            cachedByMode[mode]?.size ?: 0
                        } else {
                            if (webDavLibraryCache.hasCachedLibrary(setOf(mode))) 1 else 0
                        }
                    if (shouldAbortEmptyScan(modeFiles.size, modeCachedCount)) {
                        val errorMsg = context.getString(R.string.msg_webdav_no_audio)
                        L.e(
                            "Remote scan (${mode.key}) returned 0 files but local cache exists (cachedCount=$modeCachedCount). Aborting this source."
                        )
                        throw IllegalStateException(errorMsg)
                    }

                    syncedModes.add(mode)
                    if (modeFiles.isNotEmpty()) {
                        scannedBatches.add(ScannedModeBatch(mode, modeFiles))
                    }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (modesToScan.size == 1) {
                        throw e
                    }
                    L.w(e, "Failed to scan source ${mode.key}, keeping its cached entries if any")
                    failedModes[mode] = e
                    val fallbackForMode =
                        cachedByMode[mode]?.map { it.second }
                            ?: webDavLibraryCache.loadCachedMap(setOf(mode)).values.toList()
                    failedFallbackEntries.addAll(fallbackForMode)
                }
            }

            if (syncedModes.isEmpty() && failedModes.isNotEmpty()) {
                throw failedModes.values.first()
            }

            val scanDurationSec =
                ((System.currentTimeMillis() - scanStartTime) / 1000L).coerceAtLeast(0L)

            val files = scannedBatches.flatMap { it.files }
            if (files.isEmpty() && preservedMap.isEmpty() && failedFallbackEntries.isEmpty()) {
                return@withContext SyncResult(
                    library = WebDavLibrary(emptyList(), emptyList(), emptyList()),
                    updatedCount = 0,
                    unchangedCount = 0,
                    scanDurationSec = scanDurationSec,
                    isTruncated = false,
                    syncedModes = syncedModes,
                    failedModes = failedModes,
                )
            }

            // 2. Comparison phase
            val total = files.size
            val parsedList = mutableListOf<Pair<WebDavFileInfo, WebDavParsedMetadata>>()
            val needParseByMode =
                linkedMapOf<RemoteBackendMode, MutableList<WebDavFileInfo>>()
            // 重解析路径不能丢首次入库时间：rev 升级或标签解析失败会让老文件重走解析，
            // 若不回带 addedMs，「添加日期」会被刷成同步当天。
            val firstAddedMsByUrl = HashMap<String, Long>()
            var unchangedCount = 0
            var comparedIdx = 0

            for (batch in scannedBatches) {
                for (file in batch.files) {
                    yield()
                    comparedIdx++
                    if (comparedIdx % 50 == 0 || comparedIdx == total) {
                        onProgress(WebDavSyncProgress.Comparing(comparedIdx, total))
                    }

                    val cached = cachedMapForTargets[file.url]
                    // 时长为 0 的缓存条目也要重解析（ZIP 音轨按文件名/目录零流量解析，允许 durationMs == 0 命中缓存）
                    val isUnchanged =
                        !forceRescan &&
                            !metadataOutdated &&
                            cached != null &&
                            (cached.second.durationMs > 0L || ZipUrl.isZipUrl(file.url)) &&
                            run {
                                val fileEtag = file.etag
                                val cachedEtag = cached.first.etag
                                if (!fileEtag.isNullOrEmpty() && !cachedEtag.isNullOrEmpty()) {
                                    fileEtag == cachedEtag
                                } else {
                                    (file.modifiedMs > 0L &&
                                        cached.first.modifiedMs == file.modifiedMs &&
                                        (file.size == 0L || cached.first.size == file.size)) ||
                                        (file.modifiedMs == 0L &&
                                            file.size > 0L &&
                                            cached.first.size == file.size)
                                }
                            }

                    if (isUnchanged) {
                        if (
                            !forceRescan &&
                                file.coverUrl != null &&
                                file.coverUrl == cached.first.coverUrl &&
                                file.coverStamp != null &&
                                cached.first.coverStamp != null &&
                                file.coverStamp != cached.first.coverStamp
                        ) {
                            webDavCoverCache.evict(file.coverUrl)
                        }
                        val mergedFileInfo =
                            file.copy(
                                parentDirName =
                                    if (file.parentDirName.isNotEmpty()) file.parentDirName
                                    else cached.first.parentDirName,
                                addedMs = file.addedMs ?: cached.first.addedMs,
                                // 带上缓存里的 dlsite.json 记录与上次指纹：build() 要用它命名专辑、建社团/CV 实体，
                                // 同时保留本次扫描到的 scannedDoujinUrl/scannedDoujinStamp 供后续增量比对。
                                doujinMeta = file.doujinMeta ?: cached.first.doujinMeta,
                                doujinStamp = file.doujinStamp ?: cached.first.doujinStamp,
                            )
                        parsedList.add(mergedFileInfo to cached.second)
                        unchangedCount++
                    } else {
                        cached?.first?.addedMs?.let { firstAddedMsByUrl[file.url] = it }
                        needParseByMode
                            .getOrPut(batch.mode) { mutableListOf() }
                            .add(file)
                    }
                }
            }

            // 3. Tag extraction phase (per-source concurrency & prefetch)
            val needParseTotal = needParseByMode.values.sumOf { it.size }
            needParseByMode[RemoteBackendMode.CLOUD139]?.let { cloud139Files ->
                if (!cloud139Client.usesPersonalNew && cloud139Files.isNotEmpty()) {
                    // open-ai-space 有 100/批 的批量接口，解析前先串行分批预取直链
                    cloud139Client.prefetchVirtualUrls(cloud139Files.map { it.url })
                }
            }
            needParseByMode[RemoteBackendMode.QUARK]?.let { quarkFiles ->
                if (quarkFiles.isNotEmpty()) {
                    quarkClient.prefetchVirtualUrls(quarkFiles.map { it.url })
                }
            }

            if (needParseTotal > 0) {
                val completedCounter = AtomicInteger(0)
                val parsedEntries =
                    coroutineScope {
                        needParseByMode.entries
                            .flatMap { (mode, modeFiles) ->
                                val parseConcurrency =
                                    when (mode) {
                                        RemoteBackendMode.CLOUD139 ->
                                            if (cloud139Client.usesPersonalNew) {
                                                CLOUD139_PERSONAL_PARSE_CONCURRENCY
                                            } else {
                                                CLOUD139_OPENAI_PARSE_CONCURRENCY
                                            }
                                        RemoteBackendMode.QUARK -> QUARK_PARSE_CONCURRENCY
                                        RemoteBackendMode.SMB -> SMB_PARSE_CONCURRENCY
                                        RemoteBackendMode.WEBDAV -> WEBDAV_PARSE_CONCURRENCY
                                    }
                                val modeAuthHeader =
                                    if (mode == RemoteBackendMode.WEBDAV) webDavAuthHeader else null
                                val semaphore = Semaphore(parseConcurrency)
                                modeFiles.map { file ->
                                    async {
                                        semaphore.withPermit {
                                            yield()
                                            val meta =
                                                parser.parseAt(file.url, modeAuthHeader, file)
                                            val cachedEntry = cachedMapForTargets[file.url]?.first
                                            if (
                                                !forceRescan &&
                                                    cachedEntry != null &&
                                                    file.coverUrl != null &&
                                                    file.coverUrl == cachedEntry.coverUrl &&
                                                    file.coverStamp != null &&
                                                    cachedEntry.coverStamp != null &&
                                                    file.coverStamp != cachedEntry.coverStamp
                                            ) {
                                                webDavCoverCache.evict(file.coverUrl)
                                            }
                                            val carriedAddedMs =
                                                file.addedMs ?: firstAddedMsByUrl[file.url]
                                            val carriedDm = cachedEntry?.doujinMeta
                                            val carriedDs = cachedEntry?.doujinStamp
                                            val parsedFileInfo =
                                                if (
                                                    carriedAddedMs != null ||
                                                        carriedDm != null ||
                                                        carriedDs != null
                                                ) {
                                                    file.copy(
                                                        addedMs = carriedAddedMs ?: file.addedMs,
                                                        doujinMeta = file.doujinMeta ?: carriedDm,
                                                        doujinStamp = file.doujinStamp ?: carriedDs,
                                                    )
                                                } else {
                                                    file
                                                }
                                            val done = completedCounter.incrementAndGet()
                                            if (done % 10 == 0 || done == needParseTotal) {
                                                onProgress(
                                                    WebDavSyncProgress.Parsing(
                                                        current = done,
                                                        total = needParseTotal,
                                                        updatedCount = done,
                                                    )
                                                )
                                            }
                                            parsedFileInfo to meta
                                        }
                                    }
                                }
                            }
                            .awaitAll()
                    }
                parsedList.addAll(parsedEntries)
            }
            val updatedCount = needParseTotal

            // 4. Library assembly (merge preserved sources + failed fallback + newly synced)
            val mergedEntries =
                ArrayList<Pair<WebDavFileInfo, WebDavParsedMetadata>>(
                    preservedMap.size + failedFallbackEntries.size + parsedList.size
                )
            mergedEntries.addAll(preservedMap.values)
            mergedEntries.addAll(failedFallbackEntries)
            mergedEntries.addAll(parsedList)

            val webDavLibrary = WebDavLibraryBuilder.build(mergedEntries, webDavAuthHeader)

            // 5. 移动云盘 / 夸克模式顺手预热首批未落盘封面的直链，避免首屏加载逐张等待
            if (RemoteBackendMode.CLOUD139 in syncedModes) {
                val uncachedCloudCovers =
                    files
                        .asSequence()
                        .mapNotNull { it.coverUrl }
                        .distinct()
                        .filterNot { webDavCoverCache.hasCachedCover(it) }
                        .map { ZipUrl.extractRootArchiveUrl(it) ?: it }
                        .filter { Cloud139Url.isCloud139Url(it) }
                        .distinct()
                        .take(POST_SYNC_COVER_PREFETCH_LIMIT)
                        .toList()
                if (uncachedCloudCovers.isNotEmpty()) {
                    cloud139Client.prefetchVirtualUrls(uncachedCloudCovers)
                }
            }
            if (RemoteBackendMode.QUARK in syncedModes) {
                val uncachedQuarkCovers =
                    files
                        .asSequence()
                        .mapNotNull { it.coverUrl }
                        .distinct()
                        .filterNot { webDavCoverCache.hasCachedCover(it) }
                        .map { ZipUrl.extractRootArchiveUrl(it) ?: it }
                        .filter { QuarkUrl.isQuarkUrl(it) }
                        .distinct()
                        .take(POST_SYNC_COVER_PREFETCH_LIMIT)
                        .toList()
                if (uncachedQuarkCovers.isNotEmpty()) {
                    quarkClient.prefetchVirtualUrls(uncachedQuarkCovers)
                }
            }

            SyncResult(
                library = webDavLibrary,
                updatedCount = updatedCount,
                unchangedCount = unchangedCount,
                scanDurationSec = scanDurationSec,
                isTruncated = false,
                syncedModes = syncedModes,
                failedModes = failedModes,
            )
        }

    /**
     * 将扫描发现的 `.zip` 压缩包展开为虚拟音轨 [WebDavFileInfo] 列表，
     * 使压缩包与普通文件夹专辑一样直接入库并在专辑页/发现页/社团页展示。
     * 仅通过 HTTP Range / SMB Seek 拉取尾部 Central Directory，不下载整包；
     * 未变更的压缩包直接复用本地缓存。
     */
    private suspend fun expandZipArchives(
        files: List<WebDavFileInfo>,
        cachedMap: Map<String, Pair<WebDavFileInfo, WebDavParsedMetadata>>,
        forceRescan: Boolean,
    ): List<WebDavFileInfo> {
        val zipFiles = files.filter { ZipUrl.isZipFileName(it.name) }
        if (zipFiles.isEmpty()) return files

        val normalFiles = files.filterNot { ZipUrl.isZipFileName(it.name) }
        val cachedByArchive = HashMap<String, MutableList<WebDavFileInfo>>()
        if (!forceRescan) {
            for ((url, pair) in cachedMap) {
                val archive = ZipUrl.extractRootArchiveUrl(url) ?: continue
                cachedByArchive.getOrPut(archive) { mutableListOf() }.add(pair.first)
            }
        }

        val audioExts =
            setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "ape", "alac")
        val imageExts = setOf("jpg", "jpeg", "png", "webp")
        val docExts = setOf("pdf", "txt")

        data class FlatZipEntry(
            val entryUrl: String,
            val logicalPath: String,
            val fileName: String,
            val parentDir: String,
            val uncompressedSize: Long,
            val crc32: Long,
        )

        fun collectNestedZipEntries(
            archiveUrl: String,
            prefixPath: String,
            depth: Int,
            out: MutableList<FlatZipEntry>,
        ) {
            if (depth > 3) return
            val entries =
                runCatching { remoteZipReader.loadIndex(archiveUrl).entries }
                    .onFailure { e ->
                        L.w(e, "Failed to read ZIP central directory (depth=%d): %s", depth, archiveUrl)
                    }
                    .getOrNull()
                    ?.filterNot { it.isDirectory || it.fileName.startsWith("._") }
                    ?: return

            for (entry in entries) {
                val entryUrl = ZipUrl.build(archiveUrl, entry.path)
                val cleanEntryPath = entry.path.trimStart('/')
                val logical =
                    if (prefixPath.isEmpty()) cleanEntryPath else "$prefixPath/$cleanEntryPath"
                if (ZipUrl.isZipFileName(entry.fileName) && depth < 3) {
                    // 仅对未压缩且未加密的 STORE 内层 ZIP 做零拷贝 64KB 递归展开；
                    // DEFLATE/加密内层 ZIP 绝不在曲库扫描期整包下载，改为保留占位条目，点进专辑时按需展开。
                    if (entry.isPlainStore) {
                        val innerFolderPrefix =
                            logical.substringBeforeLast('.').ifBlank { logical }
                        collectNestedZipEntries(entryUrl, innerFolderPrefix, depth + 1, out)
                    } else {
                        out.add(
                            FlatZipEntry(
                                entryUrl = entryUrl,
                                logicalPath = logical,
                                fileName = entry.fileName,
                                parentDir = logical.substringBeforeLast('/', ""),
                                uncompressedSize = entry.uncompressedSize,
                                crc32 = entry.crc32,
                            )
                        )
                    }
                } else {
                    out.add(
                        FlatZipEntry(
                            entryUrl = entryUrl,
                            logicalPath = logical,
                            fileName = entry.fileName,
                            parentDir = logical.substringBeforeLast('/', ""),
                            uncompressedSize = entry.uncompressedSize,
                            crc32 = entry.crc32,
                        )
                    )
                }
            }
        }

        val expanded =
            coroutineScope {
                val sem = Semaphore(4)
                zipFiles
                    .map { zipFile ->
                        async(Dispatchers.IO) {
                            sem.withPermit {
                                yield()
                                val archiveStamp =
                                    zipFile.etag?.takeIf { it.isNotBlank() }
                                        ?: "${zipFile.size}:${zipFile.modifiedMs}"
                                val stampPrefix = "z3:$archiveStamp#"
                                val cachedEntries = cachedByArchive[zipFile.url]
                                if (
                                    !forceRescan &&
                                        !cachedEntries.isNullOrEmpty() &&
                                        cachedEntries.all { it.etag?.startsWith(stampPrefix) == true }
                                ) {
                                    return@withPermit cachedEntries.map { old ->
                                        old.copy(
                                            coverUrl = zipFile.coverUrl ?: old.coverUrl,
                                            coverStamp = zipFile.coverStamp ?: old.coverStamp,
                                            scannedDoujinUrl =
                                                zipFile.scannedDoujinUrl ?: old.scannedDoujinUrl,
                                            scannedDoujinStamp =
                                                zipFile.scannedDoujinStamp ?: old.scannedDoujinStamp,
                                        )
                                    }
                                }

                                val flatEntries = mutableListOf<FlatZipEntry>()
                                collectNestedZipEntries(zipFile.url, "", 0, flatEntries)
                                if (flatEntries.isEmpty()) return@withPermit emptyList()

                                val audioEntries =
                                    flatEntries.filter { entry ->
                                        val ext = entry.fileName.substringAfterLast('.', "").lowercase()
                                        ext in audioExts || ext == "zip"
                                    }
                                if (audioEntries.isEmpty()) return@withPermit emptyList()

                                val imageEntries =
                                    flatEntries.filter { entry ->
                                        val ext = entry.fileName.substringAfterLast('.', "").lowercase()
                                        ext in imageExts
                                    }
                                val bestInnerCover =
                                    imageEntries.firstOrNull { entry ->
                                        val base = entry.fileName.substringBeforeLast('.').lowercase()
                                        base == "cover" ||
                                            base == "folder" ||
                                            base == "front" ||
                                            base == "jacket" ||
                                            base.contains("cover") ||
                                            base.contains("main")
                                    } ?: imageEntries.firstOrNull()
                                val effectiveCoverUrl =
                                    zipFile.coverUrl ?: bestInnerCover?.entryUrl
                                val effectiveCoverStamp =
                                    zipFile.coverStamp
                                        ?: bestInnerCover?.let { "$archiveStamp#${it.crc32}" }

                                val innerExtras =
                                    buildList {
                                        for (img in imageEntries) {
                                            add(
                                                ExtraMediaItem(
                                                    name = img.fileName,
                                                    uri = Uri.parse(img.entryUrl),
                                                    type = ExtraMediaItem.MediaType.IMAGE,
                                                    sizeBytes = img.uncompressedSize,
                                                    parentDirName = img.parentDir,
                                                )
                                            )
                                        }
                                        for (entry in flatEntries) {
                                            val ext = entry.fileName.substringAfterLast('.', "").lowercase()
                                            if (ext !in docExts) continue
                                            val type =
                                                if (ext == "pdf") ExtraMediaItem.MediaType.PDF
                                                else ExtraMediaItem.MediaType.TXT
                                            add(
                                                ExtraMediaItem(
                                                    name = entry.fileName,
                                                    uri = Uri.parse(entry.entryUrl),
                                                    type = type,
                                                    sizeBytes = entry.uncompressedSize,
                                                    parentDirName = entry.parentDir,
                                                )
                                            )
                                        }
                                    }

                                val archiveBaseName =
                                    zipFile.name.substringBeforeLast('.').ifBlank { zipFile.parentDirName }
                                val archiveDirPath = zipFile.path.substringBeforeLast('/', "")
                                // 散装在公共根目录（如 /同步盘）的 zip 会从目录级继承来一堆跨专辑特典：
                                // 只有 zip 自身位于 RJ 专属专辑目录时才继承，且再做一次作用域清洗。
                                // 包内自带特典/图片（innerExtras）一律全量保留。
                                val zipParentRj = RjCodeExtractor.extractFromText(zipFile.parentDirName)
                                val inheritedExtras =
                                    if (zipParentRj != null) {
                                        AlbumExtraSanitizer.sanitize(
                                            songUrls = listOf(zipFile.url),
                                            songDecodedPaths = listOf(zipFile.path),
                                            albumRjCode = zipParentRj,
                                            extras = zipFile.extraMedia,
                                        ).extras
                                    } else {
                                        emptyList()
                                    }
                                val combinedExtras =
                                    (inheritedExtras + innerExtras).distinctBy { it.uri.toString() }

                                audioEntries.mapIndexed { idx, entry ->
                                    val fullPath =
                                        if (archiveDirPath.isNotEmpty()) {
                                            "$archiveDirPath/$archiveBaseName/${entry.logicalPath}"
                                        } else {
                                            "/$archiveBaseName/${entry.logicalPath}"
                                        }
                                    WebDavFileInfo(
                                        url = entry.entryUrl,
                                        name = entry.fileName,
                                        size = entry.uncompressedSize,
                                        parentDirName = archiveBaseName,
                                        modifiedMs = zipFile.modifiedMs,
                                        coverUrl = effectiveCoverUrl,
                                        coverStamp = effectiveCoverStamp,
                                        etag = "$stampPrefix${entry.crc32}",
                                        path = fullPath,
                                        extraMedia = if (idx == 0) combinedExtras else emptyList(),
                                        doujinMeta = zipFile.doujinMeta,
                                        doujinStamp = zipFile.doujinStamp,
                                        scannedDoujinUrl = zipFile.scannedDoujinUrl,
                                        scannedDoujinStamp = zipFile.scannedDoujinStamp,
                                        addedMs = zipFile.addedMs,
                                    )
                                }
                            }
                        }
                    }
                    .awaitAll()
                    .flatten()
            }

        return normalFiles + expanded
    }
}
