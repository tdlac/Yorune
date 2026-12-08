/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * QuarkUrl.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.quark

import java.net.URLDecoder
import java.net.URLEncoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 稳定虚拟地址工具：为夸克网盘文件/目录生成固定不变的 `https://quarkdrive.internal/...` URL。
 *
 * 设计原因：
 * 1. 夸克 `file/download` 返回的直链带有短期 `auth_key`，不能直接用作曲库主键、缓存键或下载键。
 * 2. 使用 `https://` 协议头可无缝兼容现有的 `normalizeRemoteUrl`、Media3 字节缓存 `canonicalCacheKey`、
 *    封面缓存与 `WebDavDownload.remoteCacheKey()`。
 * 3. 第 2 段携带不可变的 `fid`，后续路径段保留可读相对路径，确保同人音声 RJ 码提取、
 *    专辑目录分组、多碟合并与祖先封面继承逻辑与其他后端完全一致。
 */
object QuarkUrl {
    const val VIRTUAL_HOST = "quarkdrive.internal"
    private const val FILE_PREFIX = "https://$VIRTUAL_HOST/f/"
    private const val DIR_PREFIX = "https://$VIRTUAL_HOST/d/"

    fun isQuarkUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return lower.startsWith("https://$VIRTUAL_HOST/") ||
            lower.startsWith("http://$VIRTUAL_HOST/")
    }

    /** 构建文件的稳定虚拟 URL：`https://quarkdrive.internal/f/<fid>/<encodedRelativePath>` */
    fun buildFileUrl(fid: String, relativePath: String): String {
        val encodedId = encodeSegment(fid)
        val encodedPath = encodePathSegments(relativePath)
        return if (encodedPath.isEmpty()) {
            "$FILE_PREFIX$encodedId"
        } else {
            "$FILE_PREFIX$encodedId/$encodedPath"
        }
    }

    /** 构建目录的稳定虚拟 URL：`https://quarkdrive.internal/d/<fid>/<encodedRelativePath>/` */
    fun buildDirUrl(fid: String, relativePath: String): String {
        val encodedId = encodeSegment(fid)
        val encodedPath = encodePathSegments(relativePath)
        return if (encodedPath.isEmpty()) {
            "$DIR_PREFIX$encodedId/"
        } else {
            "$DIR_PREFIX$encodedId/$encodedPath/"
        }
    }

    /** 从虚拟 URL 中提取真实 `fid`（文件或目录 ID）。 */
    fun extractFileId(url: String): String? {
        if (!isQuarkUrl(url)) return null
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val segments = httpUrl.pathSegments.filter { it.isNotEmpty() }
        if (segments.size < 2) return null
        val kind = segments[0]
        if (kind != "f" && kind != "d") return null
        return runCatching { URLDecoder.decode(segments[1], "UTF-8") }
            .getOrDefault(segments[1])
            .takeIf { it.isNotBlank() }
    }

    /** 从虚拟 URL 中提取解码后的夸克网盘相对路径（以 `/` 开头）。 */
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

    /** 规范化夸克根目录路径。 */
    fun normalizeRootPath(raw: String): String {
        val segments =
            raw.trim()
                .replace('\\', '/')
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "." }
        return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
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
