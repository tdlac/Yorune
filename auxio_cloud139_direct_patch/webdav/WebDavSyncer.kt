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
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.Credentials
import org.oxycblt.auxio.R
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Scanner
import timber.log.Timber as L

@Singleton
class WebDavSyncer
internal constructor(
    @ApplicationContext private val context: Context,
    private val webDavSettings: WebDavSettings,
    private val webDavLibraryCache: WebDavLibraryCache,
    private val webDavCoverCache: WebDavCoverCache,
    private val cloud139Client: Cloud139Client,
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
                    val mergedFileInfo =
                        file.copy(
                            parentDirName =
                                if (file.parentDirName.isNotEmpty()) file.parentDirName
                                else cached.first.parentDirName,
                            coverUrl = file.coverUrl ?: cached.first.coverUrl,
                            addedMs = file.addedMs ?: cached.first.addedMs,
                            // 带上缓存里的 dlsite.json 记录：build() 要用它命名专辑、建社团/CV 实体，
                            // 否则每次增量同步都会把上一次抓取的信息退回成 RJ 号/空社团。
                            doujinMeta = file.doujinMeta ?: cached.first.doujinMeta,
                        )
                    parsedList.add(mergedFileInfo to cached.second)
                    unchangedCount++
                } else {
                    cached?.first?.addedMs?.let { firstAddedMsByUrl[file.url] = it }
                    needParseFiles.add(file)
                }
            }

            // 3. Tag extraction phase
            var updatedCount = 0
            val needParseTotal = needParseFiles.size
            for ((idx, file) in needParseFiles.withIndex()) {
                yield()
                updatedCount++
                val current = idx + 1
                if (current % 50 == 0 || current == needParseTotal) {
                    onProgress(
                        WebDavSyncProgress.Parsing(
                            current = current,
                            total = needParseTotal,
                            updatedCount = updatedCount,
                        )
                    )
                }
                val meta = parser.parseAt(file.url, authHeader, file)
                val carriedAddedMs = file.addedMs ?: firstAddedMsByUrl[file.url]
                // 重解析的条目同样要带上缓存里的 dlsite.json（reparse 只重算标签，不动 sidecar），
                // 让 build() 能据此命名专辑并把作品归入社团/CV 实体。
                val carriedDm = cachedMap[file.url]?.first?.doujinMeta
                val parsedFileInfo =
                    if (carriedAddedMs != null || carriedDm != null) {
                        file.copy(
                            addedMs = carriedAddedMs ?: file.addedMs,
                            doujinMeta = file.doujinMeta ?: carriedDm,
                        )
                    } else {
                        file
                    }
                parsedList.add(parsedFileInfo to meta)
            }

            // 4. Library assembly
            val webDavLibrary = WebDavLibraryBuilder.build(parsedList, authHeader)
            SyncResult(
                library = webDavLibrary,
                updatedCount = updatedCount,
                unchangedCount = unchangedCount,
                scanDurationSec = scanDurationSec,
                isTruncated = false,
            )
        }
}
