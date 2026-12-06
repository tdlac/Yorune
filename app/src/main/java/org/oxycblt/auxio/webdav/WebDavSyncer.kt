/*
 * Copyright (c) 2026 Auxio Project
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
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Scanner
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import timber.log.Timber as L

@Singleton
class WebDavSyncer
internal constructor(
    @ApplicationContext private val context: Context,
    private val webDavSettings: WebDavSettings,
    private val webDavLibraryCache: WebDavLibraryCache,
    private val webDavCoverCache: WebDavCoverCache,
    private val cloud139Client: Cloud139Client = Cloud139Client(webDavSettings),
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
    ) : this(
        context,
        webDavSettings,
        webDavLibraryCache,
        webDavCoverCache,
        cloud139Client,
        WebDavScanner(),
        WebDavMetadataParser(),
    )

    companion object {
        private const val CLOUD139_PERSONAL_PARSE_CONCURRENCY = 6
        private const val CLOUD139_OPENAI_PARSE_CONCURRENCY = 1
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
    )

    suspend fun sync(
        forceRescan: Boolean,
        onProgress: suspend (WebDavSyncProgress) -> Unit = {},
    ): SyncResult =
        withContext(Dispatchers.IO) {
            val isCloud139 = webDavSettings.backendMode == RemoteBackendMode.CLOUD139
            val url = webDavSettings.serverUrl.trim()
            val username = webDavSettings.username.trim()
            val password = webDavSettings.password

            if (isCloud139) {
                if (!webDavSettings.isCloud139Authorized) {
                    throw IllegalStateException("请先在设置中完成中国移动云盘登录授权")
                }
            } else if (
                url.isEmpty() ||
                    (!url.startsWith("http://", ignoreCase = true) &&
                        !url.startsWith("https://", ignoreCase = true))
            ) {
                throw IllegalArgumentException(context.getString(R.string.msg_webdav_url_empty))
            }

            val authHeader =
                if (!isCloud139 && (username.isNotEmpty() || password.isNotEmpty())) {
                    Credentials.basic(username, password)
                } else null

            if (forceRescan) {
                webDavCoverCache.clearCache()
            }

            val cachedMap =
                if (forceRescan) {
                    emptyMap()
                } else {
                    webDavLibraryCache.loadCachedMap()
                }
            // 缓存条目由旧解析逻辑产出时（版本号落后）必须重解析：etag/修改时间没变不代表元数据还对。
            val metadataOutdated =
                !forceRescan && cachedMap.isNotEmpty() && webDavLibraryCache.isMetadataOutdated()
            if (metadataOutdated) {
                L.i(
                    "WebDAV cache metadata revision is outdated, re-parsing ${cachedMap.size} files"
                )
            }

            // 1. Enumeration phase
            val scanStartTime = System.currentTimeMillis()
            val scanResult =
                if (isCloud139) {
                    Cloud139Scanner(cloud139Client).scan(webDavSettings.cloud139RootPath) {
                        dirs,
                        audios ->
                        onProgress(WebDavSyncProgress.Scanning(dirs, audios))
                    }
                } else {
                    scanner.scan(url, username, password) { dirs, audios ->
                        onProgress(WebDavSyncProgress.Scanning(dirs, audios))
                    }
                }
            val scanDurationSec =
                ((System.currentTimeMillis() - scanStartTime) / 1000L).coerceAtLeast(0L)

            // Abort sync immediately if directory limit is hit to avoid saving partial libraries
            if (scanResult.truncated) {
                val msg =
                    context.getString(R.string.msg_webdav_max_dirs_reached, WebDavScanner.MAX_DIRS)
                L.e(
                    "Remote scan reached MAX_DIRS (${WebDavScanner.MAX_DIRS}) limit, aborting sync to prevent partial library overwrite: $msg"
                )
                throw IllegalStateException(msg)
            }

            val files = scanResult.files
            val cachedCount =
                if (!forceRescan) {
                    cachedMap.size
                } else {
                    if (webDavLibraryCache.hasCachedLibrary()) 1 else 0
                }
            if (shouldAbortEmptyScan(files.size, cachedCount)) {
                val errorMsg = context.getString(R.string.msg_webdav_no_audio)
                L.e(
                    "Remote scan returned 0 files but local cache exists (cachedCount=$cachedCount). Aborting sync to prevent data loss."
                )
                throw IllegalStateException(errorMsg)
            }
            if (files.isEmpty()) {
                return@withContext SyncResult(
                    library = WebDavLibrary(emptyList(), emptyList(), emptyList()),
                    updatedCount = 0,
                    unchangedCount = 0,
                    scanDurationSec = scanDurationSec,
                    isTruncated = false,
                )
            }

            // 2. Comparison phase
            val total = files.size
            val parsedList = mutableListOf<Pair<WebDavFileInfo, WebDavParsedMetadata>>()
            val needParseFiles = mutableListOf<WebDavFileInfo>()
            // 重解析路径不能丢首次入库时间：rev 升级或标签解析失败会让老文件重走解析，
            // 若不回带 addedMs，「添加日期」会被刷成同步当天。
            val firstAddedMsByUrl = HashMap<String, Long>()
            var unchangedCount = 0

            for ((idx, file) in files.withIndex()) {
                yield()
                val current = idx + 1
                if (current % 50 == 0 || current == total) {
                    onProgress(WebDavSyncProgress.Comparing(current, total))
                }

                val cached = cachedMap[file.url]
                // 时长为 0 的缓存条目也要重解析：解析失败/旧逻辑算不出来时，靠后续同步自愈
                val isUnchanged =
                    !forceRescan &&
                        !metadataOutdated &&
                        cached != null &&
                        cached.second.durationMs > 0L &&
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
                            cached != null &&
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
                    needParseFiles.add(file)
                }
            }

            // 3. Tag extraction phase
            val needParseTotal = needParseFiles.size
            if (isCloud139 && !cloud139Client.usesPersonalNew && needParseTotal > 0) {
                // open-ai-space 有 100/批 的批量接口，解析前先串行分批预取直链
                cloud139Client.prefetchVirtualUrls(needParseFiles.map { it.url })
            }

            if (needParseTotal > 0) {
                val parseConcurrency =
                    when {
                        isCloud139 && cloud139Client.usesPersonalNew ->
                            CLOUD139_PERSONAL_PARSE_CONCURRENCY
                        isCloud139 -> CLOUD139_OPENAI_PARSE_CONCURRENCY
                        else -> WEBDAV_PARSE_CONCURRENCY
                    }
                val semaphore = Semaphore(parseConcurrency)
                val completedCounter = AtomicInteger(0)
                val parsedResults =
                    arrayOfNulls<Pair<WebDavFileInfo, WebDavParsedMetadata>>(needParseTotal)

                coroutineScope {
                    needParseFiles
                        .mapIndexed { idx, file ->
                            async {
                                semaphore.withPermit {
                                    yield()
                                    val meta = parser.parseAt(file.url, authHeader, file)
                                    val cachedEntry = cachedMap[file.url]?.first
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
                                    val carriedAddedMs = file.addedMs ?: firstAddedMsByUrl[file.url]
                                    // 重解析的条目同样要带上缓存里的 dlsite.json（reparse 只重算标签，不动 sidecar），
                                    // 让 build() 能据此命名专辑并把作品归入社团/CV 实体。
                                    val carriedDm = cachedEntry?.doujinMeta
                                    val carriedDs = cachedEntry?.doujinStamp
                                    val parsedFileInfo =
                                        if (carriedAddedMs != null || carriedDm != null || carriedDs != null) {
                                            file.copy(
                                                addedMs = carriedAddedMs ?: file.addedMs,
                                                doujinMeta = file.doujinMeta ?: carriedDm,
                                                doujinStamp = file.doujinStamp ?: carriedDs,
                                            )
                                        } else {
                                            file
                                        }
                                    parsedResults[idx] = parsedFileInfo to meta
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
                                }
                            }
                        }
                        .awaitAll()
                }
                for (entry in parsedResults) {
                    if (entry != null) parsedList.add(entry)
                }
            }
            val updatedCount = needParseTotal

            // 4. Library assembly
            val webDavLibrary = WebDavLibraryBuilder.build(parsedList, authHeader)

            // 5. 移动云盘模式顺手预热首批未落盘封面的 CDN 直链，避免首屏加载逐张等待
            if (isCloud139) {
                val uncachedCovers =
                    files
                        .asSequence()
                        .mapNotNull { it.coverUrl }
                        .filter { Cloud139Url.isCloud139Url(it) }
                        .distinct()
                        .filterNot { webDavCoverCache.hasCachedCover(it) }
                        .take(POST_SYNC_COVER_PREFETCH_LIMIT)
                        .toList()
                if (uncachedCovers.isNotEmpty()) {
                    cloud139Client.prefetchVirtualUrls(uncachedCovers)
                }
            }

            SyncResult(
                library = webDavLibrary,
                updatedCount = updatedCount,
                unchangedCount = unchangedCount,
                scanDurationSec = scanDurationSec,
                isTruncated = false,
            )
        }
}
