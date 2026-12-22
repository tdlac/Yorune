/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumExtraMediaResolver.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail.extra

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavScanner
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkItem
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Album
import timber.log.Timber as L

object AlbumExtraMediaResolver {

    private val AUDIO_EXTS =
        setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "ape", "alac")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")
    private val DOC_EXTS = setOf("pdf", "txt")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "avi", "mov", "flv")
    private val DISC_DIR_REGEX = Regex("^(cd|disc|disk)\\s*\\d+$", RegexOption.IGNORE_CASE)
    private const val PROBE_SESSION_TTL_MS = 5 * 60 * 1000L
    private val recentProbedAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun isDiscSubDir(name: String): Boolean {
        return name.trim().matches(DISC_DIR_REGEX)
    }

    /** 同步快速读取：读取已挂载在内存或缓存中的 ExtraMediaItem */
    fun resolveSync(album: Album?, context: Context): List<ExtraMediaItem> {
        if (album == null) return emptyList()

        val webDavExtras = (album as? WebDavAlbum)?.extraMedia
        if (!webDavExtras.isNullOrEmpty()) {
            // 老缓存里还留着 .lrc 之类的条目，展示前先按当前支持的类型筛一遍
            return webDavExtras.filter { it.hasSupportedExtension() }
        }

        return runCatching { resolveFromLocalAlbum(album) }
            .getOrElse { e ->
                L.w(e, "Failed to resolve local extra media for album: ${album.name}")
                emptyList()
            }
    }

    /** 异步即时动态穿透探测：点进专辑详情页时调用，摆脱全量重扫依赖。 探测成功时以探测结果为准（支持新增与删除）；探测失败时保留旧缓存。 */
    suspend fun resolveAsync(
        album: Album?,
        context: Context,
        authHeader: String? = null,
        cloud139RootPath: String = "",
        quarkRootPath: String = "",
        serverRootUrl: String? = null,
    ): List<ExtraMediaItem> =
        withContext(Dispatchers.IO) {
            if (album == null) return@withContext emptyList()

            val cached = (album as? WebDavAlbum)?.extraMedia.orEmpty()
            val probeKey = album.uid.toString()
            val nowMs = System.currentTimeMillis()
            val lastProbed = recentProbedAtMs[probeKey]
            if (lastProbed != null && nowMs - lastProbed < PROBE_SESSION_TTL_MS) {
                return@withContext cached.filter { it.hasSupportedExtension() }
            }
            val sampleUri = album.songs.firstOrNull()?.uri
            val scheme = sampleUri?.scheme?.lowercase()

            if (album is WebDavAlbum || scheme == "http" || scheme == "https") {
                val sampleStr = sampleUri?.toString().orEmpty()
                if (Cloud139Url.isCloud139Url(sampleStr)) {
                    val relDir = resolveCloud139ProbeRelDir(album)
                    val client = Cloud139Client.instance
                    if (relDir != null && client != null) {
                        val probed = probeCloud139ExtraMedia(client, cloud139RootPath, relDir)
                        val merged =
                            mergeProbedExtras(
                                cached = cached,
                                probed = probed,
                                isInProbedSubtree = { item ->
                                    val uriStr = item.uri.toString()
                                    Cloud139Url.isCloud139Url(uriStr) &&
                                        isUnderRelativeDir(
                                            Cloud139Url.extractRelativePath(uriStr).trim('/'),
                                            relDir,
                                        )
                                },
                                authHeader = null,
                                probeRootIsAlbumRoot = isRjDirName(relDir),
                            )
                        if (album is WebDavAlbum) {
                            album.extraMedia = merged
                        }
                        if (probed != null) recentProbedAtMs[probeKey] = System.currentTimeMillis()
                        return@withContext merged
                    }
                    return@withContext cached.filter { it.hasSupportedExtension() }
                }

                if (QuarkUrl.isQuarkUrl(sampleStr)) {
                    val relDir = resolveQuarkProbeRelDir(album)
                    val client = QuarkClient.instance
                    if (relDir != null && client != null) {
                        val probed = probeQuarkExtraMedia(client, quarkRootPath, relDir)
                        val merged =
                            mergeProbedExtras(
                                cached = cached,
                                probed = probed,
                                isInProbedSubtree = { item ->
                                    val uriStr = item.uri.toString()
                                    QuarkUrl.isQuarkUrl(uriStr) &&
                                        isUnderRelativeDir(
                                            QuarkUrl.extractRelativePath(uriStr).trim('/'),
                                            relDir,
                                        )
                                },
                                authHeader = null,
                                probeRootIsAlbumRoot = isRjDirName(relDir),
                            )
                        if (album is WebDavAlbum) {
                            album.extraMedia = merged
                        }
                        if (probed != null) recentProbedAtMs[probeKey] = System.currentTimeMillis()
                        return@withContext merged
                    }
                    return@withContext cached.filter { it.hasSupportedExtension() }
                }

                if (SmbUrl.isSmbUrl(sampleStr)) {
                    val target = resolveSmbProbeTarget(album)
                    val smb = SmbClient.instance
                    if (target != null && smb != null) {
                        val (share, relDir) = target
                        val probed = probeSmbExtraMedia(smb, share, relDir)
                        val merged =
                            mergeProbedExtras(
                                cached = cached,
                                probed = probed,
                                isInProbedSubtree = { item ->
                                    val uriStr = item.uri.toString()
                                    SmbUrl.isSmbUrl(uriStr) &&
                                        isUnderRelativeDir(
                                            SmbUrl.extractRelativePath(uriStr).trim('/'),
                                            relDir,
                                        )
                                },
                                authHeader = null,
                                probeRootIsAlbumRoot = isRjDirName(relDir),
                            )
                        if (album is WebDavAlbum) {
                            album.extraMedia = merged
                        }
                        if (probed != null) recentProbedAtMs[probeKey] = System.currentTimeMillis()
                        return@withContext merged
                    }
                    return@withContext cached.filter { it.hasSupportedExtension() }
                }

                val probeRoot = resolveWebDavProbeRoot(album, serverRootUrl)
                if (probeRoot != null) {
                    val cleanRoot = probeRoot.trimEnd('/')
                    val probed = WebDavScanner().probeAlbumExtraMedia(cleanRoot, authHeader)
                    val merged =
                        mergeProbedExtras(
                            cached = cached,
                            probed = probed,
                            isInProbedSubtree = { item ->
                                item.uri.toString().startsWith("$cleanRoot/")
                            },
                            authHeader = authHeader,
                            probeRootIsAlbumRoot =
                                isRjDirName(
                                    cleanRoot.substringAfterLast('/').let { seg ->
                                        runCatching { java.net.URLDecoder.decode(seg, "UTF-8") }
                                            .getOrDefault(seg)
                                    }
                                ),
                        )
                    if (album is WebDavAlbum) {
                        album.extraMedia = merged
                    }
                    return@withContext merged
                }
            }

            resolveFromLocalAlbum(album)
        }

    internal fun mergeProbedExtras(
        cached: List<ExtraMediaItem>,
        probed: List<ExtraMediaItem>?,
        isInProbedSubtree: (ExtraMediaItem) -> Boolean,
        authHeader: String? = null,
        probeRootIsAlbumRoot: Boolean = false,
    ): List<ExtraMediaItem> {
        val supportedCached = cached.filter { it.hasSupportedExtension() }
        if (probed == null) {
            return supportedCached
        }
        // 探测根本身就是带 RJ 号的专辑根时，根外的缓存条目只可能是旧版扫描把合集目录里的图片误挂进来的，一律丢弃
        if (probeRootIsAlbumRoot) {
            return probed
                .distinctBy { it.uri.toString() }
                .sortedWith(
                    compareBy<ExtraMediaItem> { it.type.ordinal }.thenBy { it.name.lowercase() }
                )
        }
        val keptOutside =
            supportedCached
                .filterNot(isInProbedSubtree)
                .map { item ->
                    if (authHeader != null && item.authHeader == null) {
                        item.copy(authHeader = authHeader)
                    } else {
                        item
                    }
                }
        return (probed + keptOutside)
            .distinctBy { it.uri.toString() }
            .sortedWith(
                compareBy<ExtraMediaItem> { it.type.ordinal }.thenBy { it.name.lowercase() }
            )
    }

    internal fun resolveWebDavProbeRoot(album: Album, serverRootUrl: String? = null): String? {
        val parentDirs =
            album.songs
                .mapNotNull { song ->
                    val url = song.uri.toString()
                    val scheme = song.uri.scheme?.lowercase()
                    if (
                        (scheme == "http" || scheme == "https") &&
                            !Cloud139Url.isCloud139Url(url) &&
                            !QuarkUrl.isQuarkUrl(url) &&
                            !SmbUrl.isSmbUrl(url)
                    ) {
                        url.substringBeforeLast('/').trimEnd('/')
                    } else null
                }
                .distinct()
        if (parentDirs.isEmpty()) return null

        val common = commonUrlPrefix(parentDirs) ?: parentDirs.first()
        val lastSeg = common.substringAfterLast('/')
        val base = if (isDiscSubDir(lastSeg)) common.substringBeforeLast('/').trimEnd('/') else common

        val minDepthUrl = serverRootUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        val schemeEnd = base.indexOf("://")
        val hostSlash = if (schemeEnd >= 0) base.indexOf('/', schemeEnd + 3) else -1

        // 绝不在只剩 host/根目录时穿透探测，那等于把整个 WebDAV 根当专辑
        if (base.isEmpty()) return null
        if (minDepthUrl != null && base.length <= minDepthUrl.length) return null
        if (hostSlash >= 0 && base.length <= hostSlash) return null

        var dir = base
        var hop = 0
        while (hop <= WebDavScanner.MAX_EXTRA_DIR_DEPTH && dir.isNotEmpty()) {
            if (minDepthUrl != null && dir.length <= minDepthUrl.length) break
            if (hostSlash >= 0 && dir.length <= hostSlash) break
            val seg = dir.substringAfterLast('/')
            if (RjCodeExtractor.extractFromText(seg) != null) {
                return dir
            }
            val cut = dir.lastIndexOf('/')
            if (cut <= hostSlash) break
            dir = dir.substring(0, cut)
            hop++
        }
        return base
    }

    internal fun resolveCloud139ProbeRelDir(album: Album): String? {
        if (isPureZipAlbum(album)) return null
        val relDirs =
            album.songs
                .mapNotNull { song ->
                    val url = song.uri.toString()
                    if (!Cloud139Url.isCloud139Url(url)) return@mapNotNull null
                    val relPath = Cloud139Url.extractRelativePath(url).trim('/')
                    if (relPath.contains('/')) relPath.substringBeforeLast('/') else ""
                }
                .distinct()
        if (relDirs.isEmpty()) return null

        val common = commonRelativePrefix(relDirs)
        val lastSeg = common.substringAfterLast('/', common)
        val base =
            if (common.isNotEmpty() && isDiscSubDir(lastSeg)) {
                common.substringBeforeLast('/', "")
            } else {
                common
            }
        if (base.isEmpty()) return null

        var dir = base
        var hop = 0
        while (hop <= WebDavScanner.MAX_EXTRA_DIR_DEPTH && dir.isNotEmpty()) {
            val seg = dir.substringAfterLast('/', dir)
            if (RjCodeExtractor.extractFromText(seg) != null) {
                return dir
            }
            if (!dir.contains('/')) break
            dir = dir.substringBeforeLast('/', "")
            hop++
        }
        return base
    }

    internal fun resolveSmbProbeTarget(album: Album): Pair<String, String>? {
        if (isPureZipAlbum(album)) return null
        val shareAndDirs =
            album.songs.mapNotNull { song ->
                val url = song.uri.toString()
                if (!SmbUrl.isSmbUrl(url)) return@mapNotNull null
                val share = SmbUrl.extractShare(url) ?: return@mapNotNull null
                val relPath = SmbUrl.extractRelativePath(url).trim('/')
                val relDir = if (relPath.contains('/')) relPath.substringBeforeLast('/') else ""
                share to relDir
            }
        if (shareAndDirs.isEmpty()) return null
        val share = shareAndDirs.first().first
        val relDirs = shareAndDirs.filter { it.first == share }.map { it.second }.distinct()
        val common = commonRelativePrefix(relDirs)
        val lastSeg = common.substringAfterLast('/', common)
        val base =
            if (common.isNotEmpty() && isDiscSubDir(lastSeg)) {
                common.substringBeforeLast('/', "")
            } else {
                common
            }
        if (base.isEmpty()) return null

        var dir = base
        var hop = 0
        while (hop <= WebDavScanner.MAX_EXTRA_DIR_DEPTH && dir.isNotEmpty()) {
            val seg = dir.substringAfterLast('/', dir)
            if (RjCodeExtractor.extractFromText(seg) != null) {
                return share to dir
            }
            if (!dir.contains('/')) break
            dir = dir.substringBeforeLast('/', "")
            hop++
        }
        return share to base
    }

    private suspend fun probeSmbExtraMedia(
        client: SmbClient,
        share: String,
        relDir: String,
    ): List<ExtraMediaItem>? {
        val cfg = client.currentConfig(share)
        val rootEntries =
            runCatching { client.listDirectory(relDir, cfg) }.getOrNull() ?: return null
        val collected = mutableListOf<ExtraMediaItem>()
        val visited = mutableSetOf(relDir)
        val queue = ArrayDeque<Triple<String, String, Int>>()

        fun collectEntries(
            entries: List<org.oxycblt.auxio.webdav.smb.SmbEntry>,
            label: String,
            depth: Int,
        ) {
            for (entry in entries) {
                val childSharePath =
                    listOf(relDir, label, entry.name)
                        .filter { it.isNotEmpty() }
                        .joinToString("/")
                if (entry.isFolder) {
                    if (depth < WebDavScanner.MAX_EXTRA_DIR_DEPTH && visited.add(childSharePath)) {
                        val nextLabel = if (label.isEmpty()) entry.name else "$label/${entry.name}"
                        queue.addLast(Triple(childSharePath, nextLabel, depth + 1))
                    }
                    continue
                }
                val lower = entry.name.lowercase(Locale.ROOT)
                val ext = lower.substringAfterLast('.', "")
                if (AUDIO_EXTS.contains(ext)) continue
                if (
                    label.isEmpty() &&
                        (lower.startsWith("cover.") ||
                            lower.startsWith("folder.") ||
                            lower.startsWith("front."))
                ) {
                    continue
                }
                val type = ExtraMediaItem.inferType(entry.name) ?: continue
                val virtualUrl = SmbUrl.buildFileUrl(share, childSharePath)
                collected.add(
                    ExtraMediaItem(
                        name = entry.name,
                        uri = Uri.parse(virtualUrl),
                        type = type,
                        sizeBytes = entry.size,
                        parentDirName = label,
                    )
                )
            }
        }

        collectEntries(rootEntries, "", 0)
        while (queue.isNotEmpty()) {
            val (dirPath, label, depth) = queue.removeFirst()
            val subEntries = runCatching { client.listDirectory(dirPath, cfg) }.getOrNull() ?: continue
            collectEntries(subEntries, label, depth)
        }
        return collected
    }

    private fun commonUrlPrefix(urls: List<String>): String? {
        if (urls.size == 1) return urls.first()
        val split = urls.map { it.split('/') }
        val minLen = split.minOf { it.size }
        var commonCount = 0
        while (commonCount < minLen) {
            val seg = split[0][commonCount]
            if (split.all { it[commonCount] == seg }) {
                commonCount++
            } else {
                break
            }
        }
        return if (commonCount >= 3) split[0].take(commonCount).joinToString("/") else null
    }

    private fun commonRelativePrefix(relDirs: List<String>): String {
        if (relDirs.size == 1) return relDirs.first()
        val split = relDirs.map { if (it.isEmpty()) emptyList() else it.split('/') }
        val minLen = split.minOf { it.size }
        var commonCount = 0
        while (commonCount < minLen) {
            val seg = split[0][commonCount]
            if (split.all { it[commonCount] == seg }) {
                commonCount++
            } else {
                break
            }
        }
        return split[0].take(commonCount).joinToString("/")
    }

    private fun isRjDirName(path: String): Boolean =
        path.isNotEmpty() &&
            RjCodeExtractor.extractFromText(path.trimEnd('/').substringAfterLast('/')) != null

    private fun isUnderRelativeDir(fileRelPath: String, probeRelDir: String): Boolean {
        // 空相对路径代表整个云盘根目录，绝不能算作单张专辑子树
        if (probeRelDir.isEmpty()) return false
        return fileRelPath.startsWith("$probeRelDir/")
    }

    /** 纯压缩包专辑不做云端目录穿透：否则会把 /同步盘 根目录里的兄弟专辑文件全扫进来。 */
    private fun isPureZipAlbum(album: Album): Boolean =
        album.songs.isNotEmpty() && album.songs.all { ZipUrl.isZipUrl(it.uri.toString()) }

    private suspend fun probeCloud139ExtraMedia(
        client: Cloud139Client,
        rootPath: String,
        relDir: String,
    ): List<ExtraMediaItem>? {
        val rootPrefix = rootPath.trim().trim('/')
        val fullCloudDir =
            listOf(rootPrefix, relDir)
                .filter { it.isNotEmpty() }
                .joinToString("/")
                .let { if (it.isEmpty()) "/" else "/$it" }

        // 优先复用目录路径缓存与 10 分钟子项缓存，避免每次打开专辑从 "/" 强制全量重列 /同步盘 阻塞网络与曲目直链拉取；
        // 仅在缓存 folderId 失效导致列目录失败时才清缓存强制重解析一次。
        var rootFolderId =
            runCatching { client.resolvePathToFolderId(fullCloudDir, forceRefresh = false) }
                .getOrNull() ?: return null

        val rootEntries =
            runCatching { client.listAllEntries(rootFolderId, forceRefresh = false) }.getOrNull()
                ?: run {
                    client.invalidateFolderPath(fullCloudDir)
                    rootFolderId =
                        runCatching { client.resolvePathToFolderId(fullCloudDir, forceRefresh = true) }
                            .getOrNull() ?: return null
                    runCatching { client.listAllEntries(rootFolderId, forceRefresh = true) }.getOrNull()
                }
                ?: return null

        val collected = mutableListOf<ExtraMediaItem>()
        val visited = mutableSetOf(rootFolderId)
        val queue = ArrayDeque<Triple<String, String, Int>>()

        fun collectEntries(entries: List<org.oxycblt.auxio.webdav.cloud139.Cloud139Item>, label: String, depth: Int) {
            for (entry in entries) {
                if (entry.isFolder) {
                    if (depth < WebDavScanner.MAX_EXTRA_DIR_DEPTH && visited.add(entry.fileId)) {
                        val nextLabel = if (label.isEmpty()) entry.name else "$label/${entry.name}"
                        queue.addLast(Triple(entry.fileId, nextLabel, depth + 1))
                    }
                    continue
                }
                val lower = entry.name.lowercase(Locale.ROOT)
                val ext = lower.substringAfterLast('.', "")
                if (AUDIO_EXTS.contains(ext)) continue
                if (
                    label.isEmpty() &&
                        (lower.startsWith("cover.") ||
                            lower.startsWith("folder.") ||
                            lower.startsWith("front."))
                ) {
                    continue
                }
                val type = ExtraMediaItem.inferType(entry.name) ?: continue
                val childRelPath =
                    listOf(relDir, label, entry.name)
                        .filter { it.isNotEmpty() }
                        .joinToString("/")
                val virtualUrl = Cloud139Url.buildFileUrl(entry.fileId, childRelPath)
                collected.add(
                    ExtraMediaItem(
                        name = entry.name,
                        uri = Uri.parse(virtualUrl),
                        type = type,
                        sizeBytes = entry.size,
                        parentDirName = label,
                    )
                )
            }
        }

        collectEntries(rootEntries, "", 0)
        while (queue.isNotEmpty()) {
            val (folderId, label, depth) = queue.removeFirst()
            val entries =
                runCatching { client.listAllEntries(folderId, forceRefresh = false) }.getOrNull()
                    ?: continue
            collectEntries(entries, label, depth)
        }

        return collected.sortedWith(
            compareBy<ExtraMediaItem> { it.type.ordinal }.thenBy { it.name.lowercase() }
        )
    }

    internal fun resolveQuarkProbeRelDir(album: Album): String? {
        if (isPureZipAlbum(album)) return null
        val relDirs =
            album.songs
                .mapNotNull { song ->
                    val url = song.uri.toString()
                    if (!QuarkUrl.isQuarkUrl(url)) return@mapNotNull null
                    val relPath = QuarkUrl.extractRelativePath(url).trim('/')
                    if (relPath.contains('/')) relPath.substringBeforeLast('/') else ""
                }
                .distinct()
        if (relDirs.isEmpty()) return null

        val common = commonRelativePrefix(relDirs)
        val lastSeg = common.substringAfterLast('/', common)
        val base =
            if (common.isNotEmpty() && isDiscSubDir(lastSeg)) {
                common.substringBeforeLast('/', "")
            } else {
                common
            }
        if (base.isEmpty()) return null

        var dir = base
        var hop = 0
        while (hop <= WebDavScanner.MAX_EXTRA_DIR_DEPTH && dir.isNotEmpty()) {
            val seg = dir.substringAfterLast('/', dir)
            if (RjCodeExtractor.extractFromText(seg) != null) {
                return dir
            }
            if (!dir.contains('/')) break
            dir = dir.substringBeforeLast('/', "")
            hop++
        }
        return base
    }

    private suspend fun probeQuarkExtraMedia(
        client: QuarkClient,
        rootPath: String,
        relDir: String,
    ): List<ExtraMediaItem>? {
        val rootPrefix = rootPath.trim().trim('/')
        val fullCloudDir =
            listOf(rootPrefix, relDir)
                .filter { it.isNotEmpty() }
                .joinToString("/")
                .let { if (it.isEmpty()) "/" else "/$it" }

        var rootFolderId =
            runCatching { client.resolvePathToFolderId(fullCloudDir, forceRefresh = false) }
                .getOrNull() ?: return null

        val rootEntries =
            runCatching { client.listAllEntries(rootFolderId, forceRefresh = false) }.getOrNull()
                ?: run {
                    rootFolderId =
                        runCatching { client.resolvePathToFolderId(fullCloudDir, forceRefresh = true) }
                            .getOrNull() ?: return null
                    runCatching { client.listAllEntries(rootFolderId, forceRefresh = true) }.getOrNull()
                }
                ?: return null

        val collected = mutableListOf<ExtraMediaItem>()
        val visited = mutableSetOf(rootFolderId)
        val queue = ArrayDeque<Triple<String, String, Int>>()

        fun collectEntries(entries: List<QuarkItem>, label: String, depth: Int) {
            for (entry in entries) {
                if (entry.isFolder) {
                    if (depth < WebDavScanner.MAX_EXTRA_DIR_DEPTH && visited.add(entry.fid)) {
                        val nextLabel = if (label.isEmpty()) entry.name else "$label/${entry.name}"
                        queue.addLast(Triple(entry.fid, nextLabel, depth + 1))
                    }
                    continue
                }
                val lower = entry.name.lowercase(Locale.ROOT)
                val ext = lower.substringAfterLast('.', "")
                if (AUDIO_EXTS.contains(ext)) continue
                if (
                    label.isEmpty() &&
                        (lower.startsWith("cover.") ||
                            lower.startsWith("folder.") ||
                            lower.startsWith("front."))
                ) {
                    continue
                }
                val type = ExtraMediaItem.inferType(entry.name) ?: continue
                val childRelPath =
                    listOf(relDir, label, entry.name)
                        .filter { it.isNotEmpty() }
                        .joinToString("/")
                val virtualUrl = QuarkUrl.buildFileUrl(entry.fid, childRelPath)
                collected.add(
                    ExtraMediaItem(
                        name = entry.name,
                        uri = Uri.parse(virtualUrl),
                        type = type,
                        sizeBytes = entry.size,
                        parentDirName = label,
                    )
                )
            }
        }

        collectEntries(rootEntries, "", 0)
        while (queue.isNotEmpty()) {
            val (folderId, label, depth) = queue.removeFirst()
            val entries =
                runCatching { client.listAllEntries(folderId, forceRefresh = false) }.getOrNull()
                    ?: continue
            collectEntries(entries, label, depth)
        }

        return collected.sortedWith(
            compareBy<ExtraMediaItem> { it.type.ordinal }.thenBy { it.name.lowercase() }
        )
    }

    private fun resolveFromLocalAlbum(album: Album): List<ExtraMediaItem> {
        val sampleSong = album.songs.firstOrNull() ?: return emptyList()
        val songUri = sampleSong.uri
        val scheme = songUri.scheme ?: return emptyList()

        if (scheme == "file") {
            val songPath = songUri.path ?: return emptyList()
            val songFile = File(songPath)
            return scanLocalDirectory(songFile.parentFile)
        }

        val pathStr = sampleSong.path.toString()
        val fileCandidate = File(pathStr)
        if (fileCandidate.exists()) {
            return scanLocalDirectory(fileCandidate.parentFile)
        }

        return emptyList()
    }

    /**
     * 深度穿透探测本地目录：
     * 1. 确定专辑真实根目录（若音轨在 CD1/Disc 1 等子目录，向上退一级回退到真实根目录）
     * 2. 从根目录向下最多 [WebDavScanner.MAX_EXTRA_DIR_DEPTH] 层：根目录与所有子文件夹（特典、插图、台本…） 里的非音频文件一律收集，不设英文白名单
     * 3. 根目录的 cover.* / folder.* / front.* 视为专辑封面而非特典；子文件夹内的同名文件保留
     * 4. 分组标签是相对专辑根目录的路径（特典、特典/插画），深度 2 的同名目录不会撞在一起
     */
    fun scanLocalDirectory(dir: File?): List<ExtraMediaItem> {
        if (dir == null || !dir.exists() || !dir.isDirectory) return emptyList()

        val realRootDir = if (isDiscSubDir(dir.name)) (dir.parentFile ?: dir) else dir
        if (!realRootDir.exists() || !realRootDir.isDirectory) return emptyList()

        val results = mutableListOf<ExtraMediaItem>()
        val foundUris = mutableSetOf<String>()
        val pending = ArrayDeque<Pair<File, String>>()
        pending.addLast(realRootDir to "")

        while (pending.isNotEmpty()) {
            val (current, label) = pending.removeFirst()
            val depth = if (label.isEmpty()) 0 else label.count { it == '/' } + 1

            for (f in current.listFiles() ?: emptyArray()) {
                if (f.isDirectory) {
                    if (depth >= WebDavScanner.MAX_EXTRA_DIR_DEPTH) continue
                    if (f.name.startsWith(".")) continue
                    val childLabel = if (label.isEmpty()) f.name else "$label/${f.name}"
                    pending.addLast(f to childLabel)
                    continue
                }

                val name = f.name
                val lower = name.lowercase()
                val ext = lower.substringAfterLast('.', "")
                if (AUDIO_EXTS.contains(ext)) continue

                if (
                    label.isEmpty() &&
                        (lower.startsWith("cover.") ||
                            lower.startsWith("folder.") ||
                            lower.startsWith("front."))
                )
                    continue

                val type = ExtraMediaItem.inferType(name) ?: continue
                val uri = Uri.fromFile(f)
                if (foundUris.add(uri.toString())) {
                    results.add(
                        ExtraMediaItem(
                            name = name,
                            uri = uri,
                            type = type,
                            sizeBytes = f.length(),
                            parentDirName = label,
                            filePath = f.absolutePath,
                        )
                    )
                }
            }
        }

        return results.sortedWith(
            compareBy<ExtraMediaItem> { it.type.ordinal }.thenBy { it.name.lowercase() }
        )
    }

    /** 缓存条目可能来自旧版本（.lrc 曾被当成特典）；名字没有扩展名时不判断，保留原样。 */
    private fun ExtraMediaItem.hasSupportedExtension(): Boolean =
        !name.contains('.') || ExtraMediaItem.inferType(name) != null
}
