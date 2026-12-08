/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmbUrl.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.smb

import java.net.URLDecoder
import java.net.URLEncoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 稳定虚拟地址工具：为局域网 SMB / NAS 文件/目录生成固定不变的 `https://smb.internal/...` URL。
 *
 * 与 [org.oxycblt.auxio.webdav.cloud139.Cloud139Url] 同构，使用 `https://` 协议头可无缝兼容
 * `normalizeRemoteUrl`、Media3 字节缓存 `canonicalCacheKey`、封面缓存与 `WebDavLibraryBuilder`。
 */
object SmbUrl {
    const val VIRTUAL_HOST = "smb.internal"
    private const val FILE_PREFIX = "https://$VIRTUAL_HOST/f/"
    private const val DIR_PREFIX = "https://$VIRTUAL_HOST/d/"

    fun isSmbUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return lower.startsWith("https://$VIRTUAL_HOST/") ||
            lower.startsWith("http://$VIRTUAL_HOST/")
    }

    /** 构建文件的稳定虚拟 URL：`https://smb.internal/f/<encodedShare>/<encodedRelativePath>` */
    fun buildFileUrl(share: String, relativePath: String): String {
        val encodedShare = encodeSegment(share.trim().trim('/', '\\'))
        val encodedPath = encodePathSegments(relativePath)
        return if (encodedPath.isEmpty()) {
            "$FILE_PREFIX$encodedShare"
        } else {
            "$FILE_PREFIX$encodedShare/$encodedPath"
        }
    }

    /** 构建目录的稳定虚拟 URL：`https://smb.internal/d/<encodedShare>/<encodedRelativePath>/` */
    fun buildDirUrl(share: String, relativePath: String): String {
        val encodedShare = encodeSegment(share.trim().trim('/', '\\'))
        val encodedPath = encodePathSegments(relativePath)
        return if (encodedPath.isEmpty()) {
            "$DIR_PREFIX$encodedShare/"
        } else {
            "$DIR_PREFIX$encodedShare/$encodedPath/"
        }
    }

    /** 从虚拟 URL 中提取共享名（Share）。 */
    fun extractShare(url: String): String? {
        if (!isSmbUrl(url)) return null
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val segments = httpUrl.pathSegments.filter { it.isNotEmpty() }
        if (segments.size < 2) return null
        val kind = segments[0]
        if (kind != "f" && kind != "d") return null
        return runCatching { URLDecoder.decode(segments[1], "UTF-8") }
            .getOrDefault(segments[1])
            .takeIf { it.isNotBlank() }
    }

    /** 从虚拟 URL 中提取解码后的共享内相对路径（以 `/` 开头）。 */
    fun extractRelativePath(url: String): String {
        if (!isSmbUrl(url)) return "/"
        val httpUrl = url.toHttpUrlOrNull() ?: return "/"
        val segments = httpUrl.pathSegments.filter { it.isNotEmpty() }
        if (segments.size <= 2) return "/"
        val rel =
            segments.drop(2).joinToString("/") { seg ->
                runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
            }
        return "/$rel"
    }

    /** 将以 `/` 分隔的相对路径转为 SMBJ 使用的反斜杠路径（根目录返回 `""`）。 */
    fun toSmbPath(relativePath: String): String {
        return relativePath
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("\\")
    }

    /** 规范化用户输入的扫描根路径（统一为 `/` 或 `/sub/path`）。 */
    fun normalizeRootPath(raw: String): String {
        val segments =
            raw.trim()
                .replace('\\', '/')
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
    }

    private fun encodePathSegments(relativePath: String): String {
        return relativePath
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodeSegment(it) }
    }

    private fun encodeSegment(segment: String): String {
        return URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }
}
