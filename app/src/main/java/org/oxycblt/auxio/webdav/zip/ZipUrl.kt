/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ZipUrl.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.zip

import android.net.Uri
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Virtual URI scheme addressing a single entry inside a remote (WebDAV / Cloud139 / Quark / SMB)
 * or local ZIP archive:
 *
 * `yorune-zip://entry?archive=<urlEncodedArchiveUrl>&path=<urlEncodedEntryPath>`
 */
object ZipUrl {
    const val SCHEME = "yorune-zip"
    private const val PREFIX = "$SCHEME://entry?"

    fun isZipUrl(url: String?): Boolean =
        url != null && url.startsWith(PREFIX, ignoreCase = true)

    fun isZipFileName(name: String): Boolean =
        name.lowercase().endsWith(".zip")

    fun build(archiveUrl: String, entryPath: String): String {
        val encArchive = URLEncoder.encode(archiveUrl, StandardCharsets.UTF_8.name())
        val encPath = URLEncoder.encode(entryPath, StandardCharsets.UTF_8.name())
        return "${PREFIX}archive=$encArchive&path=$encPath"
    }

    fun extractArchiveUrl(zipUrl: String): String? {
        if (!isZipUrl(zipUrl)) return null
        return parseParam(zipUrl, "archive")
    }

    fun extractEntryPath(zipUrl: String): String? {
        if (!isZipUrl(zipUrl)) return null
        return parseParam(zipUrl, "path")
    }

    /** Unwraps nested `yorune-zip://` layers to return the outermost archive URL. */
    fun extractRootArchiveUrl(zipUrl: String): String? {
        if (!isZipUrl(zipUrl)) return null
        var cur: String = zipUrl
        var depth = 0
        while (isZipUrl(cur) && depth < 8) {
            cur = extractArchiveUrl(cur) ?: return null
            depth++
        }
        return cur
    }

    /**
     * Unwraps nested `yorune-zip://` layers into a logical relative path for folder display,
     * e.g. `outer.zip -> MP3.zip -> 有水声/01.mp3` becomes `MP3/有水声/01.mp3`.
     */
    fun extractFullNestedPath(zipUrl: String): String? {
        if (!isZipUrl(zipUrl)) return null
        val parts = mutableListOf<String>()
        var cur = zipUrl
        var depth = 0
        while (isZipUrl(cur) && depth < 8) {
            val entryPath = extractEntryPath(cur)?.trim('/')
            if (!entryPath.isNullOrEmpty()) {
                val display =
                    if (depth > 0 && entryPath.lowercase().endsWith(".zip")) {
                        entryPath.substringBeforeLast('.')
                    } else {
                        entryPath
                    }
                parts.add(display)
            }
            cur = extractArchiveUrl(cur) ?: break
            depth++
        }
        if (parts.isEmpty()) return null
        return parts.asReversed().joinToString("/")
    }

    private fun parseParam(url: String, key: String): String? {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return null
        val query = url.substring(qIdx + 1)
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            if (pair.substring(0, eq) == key) {
                return runCatching {
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name())
                }.getOrNull()
            }
        }
        return runCatching { Uri.parse(url).getQueryParameter(key) }.getOrNull()
    }
}
