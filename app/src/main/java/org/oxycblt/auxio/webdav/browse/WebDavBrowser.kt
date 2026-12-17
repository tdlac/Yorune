/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavBrowser.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav.browse

import java.net.URLDecoder
import java.util.Locale
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.oxycblt.auxio.webdav.WebDavLiveUrlResolver
import org.oxycblt.auxio.webdav.WebDavScanner

/** Coarse file category used by the browser to pick row icons and open the right viewer. */
enum class BrowseFileKind {
    DIRECTORY,
    ARCHIVE,
    AUDIO,
    VIDEO,
    IMAGE,
    PDF,
    TEXT,
    OTHER,
}

/**
 * One row of a remote directory. [name] is decoded; [url] is the address to PROPFIND or play.
 * [parentSubPath] and [parentFolderIds] are populated for deep-search hits inside subdirectories
 * so the UI can display their relative location and navigate directly into nested folders.
 */
data class BrowseEntry(
    val name: String,
    val url: String,
    val isDirectory: Boolean,
    val size: Long,
    val modifiedMs: Long,
    val parentSubPath: List<String> = emptyList(),
    val parentFolderIds: List<String> = emptyList(),
) {
    val fileKind: BrowseFileKind
        get() = WebDavBrowser.classify(this)

    val isAudio: Boolean
        get() = fileKind == BrowseFileKind.AUDIO
}

/**
 * Read-only listing of the AList/WebDAV tree using the same PROPFIND the scanner already speaks.
 *
 * Only Depth 1 is requested, so a directory with thousands of nested files still costs one round
 * trip. Sizes and timestamps come along for free because every sync client already reports them.
 */
object WebDavBrowser {
    private val PROPFIND_BODY =
        """
        <?xml version="1.0" encoding="utf-8" ?>
        <D:propfind xmlns:D="DAV:">
            <D:prop>
                <D:resourcetype/>
                <D:getcontentlength/>
                <D:getlastmodified/>
            </D:prop>
        </D:propfind>
        """
            .trimIndent()
            .toRequestBody("application/xml; charset=utf-8".toMediaType())

    private val RESPONSE_REGEX =
        Regex("""(?s)<(?:[a-zA-Z0-9]+:)?response[\s>](.*?)<\/(?:[a-zA-Z0-9]+:)?response>""")
    private val HREF_REGEX =
        Regex("""(?s)<(?:[a-zA-Z0-9]+:)?href>(.*?)<\/(?:[a-zA-Z0-9]+:)?href>""")
    private val COLLECTION_REGEX = Regex("""<(?:[a-zA-Z0-9]+:)?collection[\s/>]""")
    private val LENGTH_REGEX = Regex("""<(?:[a-zA-Z0-9]+:)?getcontentlength>\s*(\d+)\s*<""")
    private val MODIFIED_REGEX =
        Regex(
            """(?s)<(?:[a-zA-Z0-9]+:)?getlastmodified>(.*?)<\/(?:[a-zA-Z0-9]+:)?getlastmodified>"""
        )

    internal val AUDIO_EXTS =
        setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "ape", "alac")

    internal val VIDEO_EXTS =
        setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "m4v", "3gp", "ts")

    internal val IMAGE_EXTS =
        setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")

    internal val PDF_EXTS = setOf("pdf")

    internal val TEXT_EXTS =
        setOf(
            "txt",
            "lrc",
            "md",
            "markdown",
            "srt",
            "ass",
            "ssa",
            "vtt",
            "json",
            "xml",
            "csv",
            "tsv",
            "log",
            "ini",
            "cfg",
            "conf",
            "nfo",
            "cue",
            "html",
            "htm",
            "yaml",
            "yml",
        )

    private val EXTRA_MIME_TYPES =
        mapOf(
            "doc" to "application/msword",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xls" to "application/vnd.ms-excel",
            "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "ppt" to "application/vnd.ms-powerpoint",
            "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "rtf" to "application/rtf",
            "epub" to "application/epub+zip",
            "zip" to "application/zip",
            "rar" to "application/vnd.rar",
            "7z" to "application/x-7z-compressed",
            "tar" to "application/x-tar",
            "gz" to "application/gzip",
            "apk" to "application/vnd.android.package-archive",
            "svg" to "image/svg+xml",
            "psd" to "image/vnd.adobe.photoshop",
        )

    internal fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun classify(entry: BrowseEntry): BrowseFileKind {
        if (entry.isDirectory) return BrowseFileKind.DIRECTORY
        return when (extensionOf(entry.name)) {
            "zip" -> BrowseFileKind.ARCHIVE
            in AUDIO_EXTS -> BrowseFileKind.AUDIO
            in VIDEO_EXTS -> BrowseFileKind.VIDEO
            in IMAGE_EXTS -> BrowseFileKind.IMAGE
            in PDF_EXTS -> BrowseFileKind.PDF
            in TEXT_EXTS -> BrowseFileKind.TEXT
            else -> BrowseFileKind.OTHER
        }
    }

    fun mimeTypeFor(name: String): String? = EXTRA_MIME_TYPES[extensionOf(name)]

    private val QUERY_SPLIT_REGEX = Regex("""\s+""")

    /** Case-insensitive multi-token AND match against [BrowseEntry.name]. */
    fun matchesQuery(entry: BrowseEntry, query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        val lowerName = entry.name.lowercase(Locale.ROOT)
        return trimmed.split(QUERY_SPLIT_REGEX).all { token ->
            token.isEmpty() || lowerName.contains(token.lowercase(Locale.ROOT))
        }
    }

    /** Filter [entries] by [query] using [matchesQuery]. */
    fun filterEntries(entries: List<BrowseEntry>, query: String): List<BrowseEntry> {
        if (query.isBlank()) return entries
        return entries.filter { matchesQuery(it, query) }
    }

    /**
     * Resolve [path] under [serverUrl], or null when the configured URL is not a usable HTTP URL.
     */
    fun buildDirUrl(serverUrl: String, path: List<String>): HttpUrl? {
        val trimmed = serverUrl.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        val base =
            (if (trimmed.endsWith("/")) trimmed else "$trimmed/").toHttpUrlOrNull() ?: return null
        val builder = base.newBuilder()
        for (segment in path) {
            if (segment.isNotEmpty()) {
                builder.addPathSegment(segment)
            }
        }
        return builder.build()
    }

    /** The Basic auth header the rest of the WebDAV stack uses, or null for anonymous mounts. */
    fun authHeader(username: String, password: String): String? =
        if (username.isNotBlank() || password.isNotBlank()) {
            Credentials.basic(username, password)
        } else {
            null
        }

    /** Parse a Depth 1 PROPFIND response into the directory's immediate children. */
    fun parseListing(dirUrl: String, xml: String): List<BrowseEntry> {
        val base = dirUrl.toHttpUrlOrNull() ?: return emptyList()
        val dirKey = base.toString().trimEnd('/')
        val entries = ArrayList<BrowseEntry>()
        for (response in RESPONSE_REGEX.findAll(xml)) {
            val block = response.groupValues[1]
            val rawHref = HREF_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: continue
            val resolved = base.resolve(WebDavLiveUrlResolver.unescapeXml(rawHref)) ?: continue
            val resolvedUrl = resolved.toString()
            if (resolvedUrl.trimEnd('/') == dirKey) {
                continue
            }
            // Directory hrefs end with a slash, so the last segment is empty for those.
            val rawName = resolved.pathSegments.lastOrNull { it.isNotEmpty() }.orEmpty()
            if (rawName.isBlank()) {
                continue
            }
            val name = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
            if (name.isBlank()) {
                continue
            }
            val modified =
                MODIFIED_REGEX.find(block)?.groupValues?.get(1)?.let {
                    WebDavScanner.parseWebDavDate(WebDavLiveUrlResolver.unescapeXml(it))
                } ?: 0L
            entries +=
                BrowseEntry(
                    name = name,
                    url = resolvedUrl,
                    isDirectory = COLLECTION_REGEX.containsMatchIn(block),
                    size = LENGTH_REGEX.find(block)?.groupValues?.get(1)?.toLongOrNull() ?: 0L,
                    modifiedMs = modified,
                )
        }
        return entries.sortedWith(
            compareBy<BrowseEntry> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    /**
     * Fetch one directory. Returns the listing, or throws with a readable reason so the page can
     * distinguish "empty folder" from "server unreachable".
     */
    suspend fun list(
        dirUrl: String,
        authHeader: String?,
        client: OkHttpClient = WebDavLiveUrlResolver.resolverOkHttpClient,
    ): List<BrowseEntry> {
        val request =
            Request.Builder()
                .url(dirUrl)
                .method("PROPFIND", PROPFIND_BODY)
                .header("Depth", "1")
                .apply { if (authHeader != null) header("Authorization", authHeader) }
                .build()
        client.newCall(request).execute().use { response ->
            if (response.code != 207 && !response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            return parseListing(dirUrl, body)
        }
    }
}
