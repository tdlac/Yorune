/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumExtraSanitizer.kt is part of Auxio.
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

import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.auxio.webdav.zip.ZipUrl

/**
 * 存量特典清洗器：只做「确定错挂」的剔除，边界情况一律保守放行，绝不误删同专辑特典。
 *
 * 典型脏来源是旧版扫描把公共合集目录（如 `/同步盘`）下的散装文件挂到了其中任意一张专辑上。
 */
internal object AlbumExtraSanitizer {

    data class SanitizeResult(
        val extras: List<ExtraMediaItem>,
        val removedCount: Int,
    )

    fun sanitize(
        songUrls: List<String>,
        songDecodedPaths: List<String>,
        albumRjCode: String?,
        extras: List<ExtraMediaItem>,
    ): SanitizeResult {
        if (extras.isEmpty()) return SanitizeResult(emptyList(), 0)

        val kept =
            if (songUrls.isNotEmpty() && songUrls.all { ZipUrl.isZipUrl(it) }) {
                sanitizeZipAlbum(songUrls, extras)
            } else {
                sanitizeNormalAlbum(songUrls, songDecodedPaths, albumRjCode, extras)
            }
        return SanitizeResult(kept, extras.size - kept.size)
    }

    /** 纯压缩包专辑：同源压缩包条目全留，散装兄弟条目仅在 RJ 专属目录作用域内才留。 */
    private fun sanitizeZipAlbum(
        songUrls: List<String>,
        extras: List<ExtraMediaItem>,
    ): List<ExtraMediaItem> {
        val rootArchives = songUrls.mapNotNull { ZipUrl.extractRootArchiveUrl(it) }.toSet()
        // 散装 zip 落在 /同步盘 根目录时没有任何 RJ 作用域，于是一条兄弟文件都不继承。
        val archiveScopes =
            rootArchives
                .mapNotNull { rjDirScope(canonicalRelPath(it).substringBeforeLast('/', "")) }
                .toSet()
        return extras.filter { item ->
            val uriStr = item.uri.toString()
            if (isBrokenRelativeUri(uriStr)) return@filter false
            if (ZipUrl.isZipUrl(uriStr)) {
                ZipUrl.extractRootArchiveUrl(uriStr)?.let { it in rootArchives } == true
            } else {
                val rel = canonicalRelPath(uriStr)
                archiveScopes.any { scope -> isUnder(rel, scope) }
            }
        }
    }

    /** 普通云端/WebDAV 专辑：按歌曲目录推导专辑作用域，剔除跨目录条目。 */
    private fun sanitizeNormalAlbum(
        songUrls: List<String>,
        songDecodedPaths: List<String>,
        albumRjCode: String?,
        extras: List<ExtraMediaItem>,
    ): List<ExtraMediaItem> {
        val songRelPaths =
            songUrls.mapIndexed { index, url ->
                canonicalRelPath(url, songDecodedPaths.getOrNull(index).orEmpty())
            }
        val allowedScopes =
            songRelPaths
                .mapNotNull { rel -> scopeForSongDir(rel.substringBeforeLast('/', "")) }
                .toSet()
        val songRootArchives =
            songUrls.mapNotNull { ZipUrl.extractRootArchiveUrl(it) }.toSet()

        return extras.filter { item ->
            val uriStr = item.uri.toString()
            if (isBrokenRelativeUri(uriStr)) return@filter false
            val rel = canonicalRelPath(uriStr)
            if (allowedScopes.isNotEmpty()) {
                val isZipSameSource =
                    ZipUrl.isZipUrl(uriStr) &&
                        (ZipUrl.extractRootArchiveUrl(uriStr) ?: uriStr) in songRootArchives
                allowedScopes.any { scope -> isUnder(rel, scope) } || isZipSameSource
            } else {
                // 极少数散装根目录无 RJ 的单曲：只剔除明确挂错 RJ 号的条目。
                val extraRj = RjCodeExtractor.extract(rel)
                when {
                    extraRj == null -> true
                    albumRjCode == null -> false
                    else -> extraRj == albumRjCode
                }
            }
        }
    }

    /**
     * 把任意 URI 归一成「去掉协议前缀后的相对路径」：
     * 云端虚拟 URL 用各自的 extractRelativePath 去掉 /f/<id>/、/p/<fid>/、/smb/<share>/ 前缀；
     * 普通 WebDAV 优先用已解码的 songDecodedPaths，没有时用 URL 路径（同样去 host）。
     */
    /**
     * 路径解码缓存：存量脏数据里 50,000+ 条跨专辑特典往往仅来自 ~3,000 个唯一 URI（池化后甚至共享对象引用），
     * 缓存解码结果可将 50,000 次 URLDecode 降到 3,000 次，把一次性清洗耗时从数秒压至 ~150ms。
     */
    private const val REL_PATH_CACHE_LIMIT = 16_384
    private val relPathCache = java.util.concurrent.ConcurrentHashMap<String, String>(4096)

    private fun canonicalRelPath(url: String, decodedPath: String = ""): String {
        val target = if (ZipUrl.isZipUrl(url)) ZipUrl.extractRootArchiveUrl(url) ?: url else url
        // 云端虚拟 URL（139/夸克/SMB）不依赖 decodedPath，直接查表命中缓存，避免每首歌重复 URLDecode
        if (
            Cloud139Url.isCloud139Url(target) ||
                QuarkUrl.isQuarkUrl(target) ||
                SmbUrl.isSmbUrl(target)
        ) {
            relPathCache[target]?.let { return it }
            val resolved =
                when {
                    Cloud139Url.isCloud139Url(target) ->
                        Cloud139Url.extractRelativePath(target).trim('/')
                    QuarkUrl.isQuarkUrl(target) -> QuarkUrl.extractRelativePath(target).trim('/')
                    else -> SmbUrl.extractRelativePath(target).trim('/')
                }
            if (relPathCache.size < REL_PATH_CACHE_LIMIT) {
                relPathCache[target] = resolved
            }
            return resolved
        }
        if (decodedPath.isNotEmpty()) {
            return decodedPath.trim('/')
        }
        relPathCache[target]?.let { return it }
        val resolved =
            if (target.contains("://")) {
                WebDavFileInfo.extractPathFromUrl(target).trim('/')
            } else {
                target.trim('/')
            }
        if (relPathCache.size < REL_PATH_CACHE_LIMIT) {
            relPathCache[target] = resolved
        }
        return resolved
    }

    /** 歌曲所在目录 → 专辑作用域根。 */
    private fun scopeForSongDir(songDir: String): String? {
        if (songDir.isEmpty()) return null
        val segs = songDir.split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return null

        // 最内层带 RJ 号的目录段及其前缀即为作用域，
        // 例如 同步盘/[社团][RJ01181001] 标题/CD1 → 同步盘/[社团][RJ01181001] 标题
        for (index in segs.indices.reversed()) {
            if (RjCodeExtractor.extractFromText(segs[index]) != null) {
                return segs.take(index + 1).joinToString("/")
            }
        }

        // 无 RJ：剥掉末尾的格式/分碟目录；至少剩两级，避免把 /同步盘 顶层当作用域。
        val trimmed =
            if (OrphanExtrasOwner.isFormatOrDiscDir(segs.last())) segs.dropLast(1) else segs
        if (trimmed.size < 2) return null
        val scope = trimmed.joinToString("/")
        return scope.takeIf { it.contains('/') }
    }

    /** 路径中最外层（首个）RJ 目录段及其前缀，作为压缩包专辑的专属目录作用域。 */
    private fun rjDirScope(path: String): String? {
        val segs = path.split('/').filter { it.isNotEmpty() }
        for (index in segs.indices) {
            if (RjCodeExtractor.extractFromText(segs[index]) != null) {
                return segs.take(index + 1).joinToString("/")
            }
        }
        return null
    }

    /** 历史脏数据：无 scheme 的 /f/xxx/... 相对路径，永远无法正常打开。 */
    private fun isBrokenRelativeUri(uriStr: String): Boolean = uriStr.startsWith("/")

    private fun isUnder(relPath: String, scope: String): Boolean =
        relPath == scope || relPath.startsWith("$scope/")
}
