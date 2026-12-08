/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139Url.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import java.net.URLDecoder
import java.net.URLEncoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 稳定虚拟地址工具：为移动云盘文件/目录生成固定不变的 `https://cmcloud139.internal/...` URL。
 *
 * 设计原因：
 * 1. 移动云盘 `getDownloadUrl` 返回的预签名 CDN 链接会过期，不能直接用作曲库主键、缓存键或下载键。
 * 2. 使用 `https://` 协议头可无缝兼容现有的 `normalizeRemoteUrl`、Media3 字节缓存 `canonicalCacheKey`、
 *    封面缓存与 `WebDavDownload.remoteCacheKey()`。
 * 3. 在第 2 段携带不可变的 `fileId`，后续路径段保留可读的相对路径，确保同人音声 RJ 码提取、
 *    专辑目录分组、多碟合并和祖先封面继承逻辑与 WebDAV 模式完全一致。
 */
object Cloud139Url {
    const val VIRTUAL_HOST = "cmcloud139.internal"
    private const val FILE_PREFIX = "https://$VIRTUAL_HOST/f/"
    private const val DIR_PREFIX = "https://$VIRTUAL_HOST/d/"

    fun isCloud139Url(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return lower.startsWith("https://$VIRTUAL_HOST/") ||
            lower.startsWith("http://$VIRTUAL_HOST/")
    }

    /** 构建文件的稳定虚拟 URL：`https://cmcloud139.internal/f/<fileId>/<encodedRelativePath>` */
    fun buildFileUrl(fileId: String, relativePath: String): String {
        val encodedId = encodeSegment(fileId)
        val encodedPath = encodePathSegments(relativePath)
        return if (encodedPath.isEmpty()) {
            "$FILE_PREFIX$encodedId"
        } else {
            "$FILE_PREFIX$encodedId/$encodedPath"
        }
    }

    /** 构建目录的稳定虚拟 URL：`https://cmcloud139.internal/d/<folderId>/<encodedRelativePath>/` */
    fun buildDirUrl(folderId: String, relativePath: String): String {
        val encodedId = encodeSegment(folderId)
        val encodedPath = encodePathSegments(relativePath)
        return if (encodedPath.isEmpty()) {
            "$DIR_PREFIX$encodedId/"
        } else {
            "$DIR_PREFIX$encodedId/$encodedPath/"
        }
    }

    /** 从虚拟 URL 中提取真实 `fileId`（文件或目录 ID）。 */
    fun extractFileId(url: String): String? {
        if (!isCloud139Url(url)) return null
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val segments = httpUrl.pathSegments.filter { it.isNotEmpty() }
        if (segments.size < 2) return null
        val kind = segments[0]
        if (kind != "f" && kind != "d") return null
        return runCatching { URLDecoder.decode(segments[1], "UTF-8") }
            .getOrDefault(segments[1])
            .takeIf { it.isNotBlank() }
    }

    /** 从虚拟 URL 中提取解码后的云盘相对路径（以 `/` 开头）。 */
    fun extractRelativePath(url: String): String {
        val httpUrl = url.toHttpUrlOrNull() ?: return "/"
        val segments = httpUrl.pathSegments.filter { it.isNotEmpty() }
        if (segments.size <= 2) return "/"
        val rel =
            segments.drop(2).joinToString("/") { seg ->
                runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
            }
        return "/$rel"
    }

    private fun encodePathSegments(relativePath: String): String {
        return relativePath
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodeSegment(it) }
    }

    private fun encodeSegment(segment: String): String {
        return URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }
}
