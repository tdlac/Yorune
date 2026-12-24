/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavScanner.kt is part of Auxio.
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

import android.net.Uri
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import timber.log.Timber as L

class WebDavScanner(
    private val client: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
) {
    data class ScanResult(val files: List<WebDavFileInfo>, val truncated: Boolean)

    companion object {
        private val AUDIO_EXTS =
            setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "ape", "alac")
        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")
        private val DOC_EXTS = setOf("pdf", "txt")
        /** 专辑根目录之下最多穿透多少层子目录收集特典 */
        const val MAX_EXTRA_DIR_DEPTH = 4
        private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "avi", "mov", "flv")
        const val MAX_DIRS = 4000
        private const val SCAN_CONCURRENCY = 4
        private val DISC_DIR_REGEX = Regex("^(cd|disc|disk)\\s*\\d+$", RegexOption.IGNORE_CASE)

        fun isDiscSubDir(name: String): Boolean {
            return name.trim().matches(DISC_DIR_REGEX)
        }

        internal fun buildFileStamp(etag: String?, size: Long, modifiedMs: Long): String? {
            val cleanEtag = etag?.trim()?.trim('"', '\'')?.takeIf { it.isNotEmpty() }
            if (cleanEtag != null) return cleanEtag
            return if (size > 0L || modifiedMs > 0L) "$size:$modifiedMs" else null
        }

        private val PROPFIND_XML =
            """
            <?xml version="1.0" encoding="utf-8" ?>
                        <D:propfind xmlns:D="DAV:">
                            <D:prop>
                                <D:resourcetype/>
                                <D:getcontentlength/>
                                <D:getlastmodified/>
                                <D:getetag/>
                            </D:prop>
                        </D:propfind>
            """
                .trimIndent()
                .toRequestBody("application/xml; charset=utf-8".toMediaType())

        private val DATE_PATTERNS =
            arrayOf(
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
            )

        fun parseWebDavDate(dateStr: String?): Long {
            if (dateStr.isNullOrBlank()) return 0L
            val trimmed = dateStr.trim()
            for (pattern in DATE_PATTERNS) {
                try {
                    val sdf = SimpleDateFormat(pattern, Locale.US)
                    sdf.timeZone = TimeZone.getTimeZone("UTC")
                    val d = sdf.parse(trimmed)
                    if (d != null) return d.time
                } catch (_: Exception) {}
            }
            return 0L
        }
    }

    private class DirectoryQueue(private val maxDirs: Int) {
        private val deque = ArrayDeque<String>()
        private var activeCount = 0
        @Volatile
        var isTruncated = false
            private set

        private var isClosed = false
        private var scannedCount = 0
        private val lock = Object()

        fun init(root: String) = synchronized(lock) { deque.add(root) }

        fun poll(): String? =
            synchronized(lock) {
                while (deque.isEmpty()) {
                    if (isClosed || activeCount == 0) {
                        isClosed = true
                        lock.notifyAll()
                        return null
                    }
                    try {
                        lock.wait(100)
                    } catch (_: InterruptedException) {
                        return null
                    }
                }
                if (scannedCount >= maxDirs) {
                    isTruncated = true
                    isClosed = true
                    lock.notifyAll()
                    return null
                }
                scannedCount++
                activeCount++
                return deque.removeFirst()
            }

        fun addAll(dirs: List<String>) {
            synchronized(lock) {
                if (isClosed) return
                deque.addAll(dirs)
                lock.notifyAll()
            }
        }

        fun finishWork() =
            synchronized(lock) {
                activeCount--
                if (activeCount == 0 && deque.isEmpty()) {
                    isClosed = true
                }
                lock.notifyAll()
            }

        fun close() =
            synchronized(lock) {
                isClosed = true
                lock.notifyAll()
            }

        val currentScannedDirs: Int
            get() = synchronized(lock) { scannedCount }
    }

    private fun executePropfindWithRetry(req: Request, maxRetries: Int = 2): Response? {
        var attempt = 0
        while (attempt <= maxRetries) {
            attempt++
            try {
                val resp = client.newCall(req).execute()
                if (resp.isSuccessful || resp.code == 207) {
                    return resp
                }
                if (resp.code == 404 || resp.code in 500..599 || resp.code == 429) {
                    resp.close()
                    if (attempt <= maxRetries) {
                        try {
                            Thread.sleep(200L * attempt)
                        } catch (_: InterruptedException) {
                            return null
                        }
                        continue
                    }
                }
                return resp
            } catch (e: Exception) {
                if (attempt <= maxRetries) {
                    try {
                        Thread.sleep(200L * attempt)
                    } catch (_: InterruptedException) {
                        return null
                    }
                    continue
                }
                L.w(e, "PROPFIND request failed for ${req.url}")
            }
        }
        return null
    }

    /**
     * 无音频目录里的特典归位：往上找最近一个「自己有音频」或「子树里有音频」的祖先目录， 最多回退 [MAX_EXTRA_DIR_DEPTH]
     * 层。扫描根目录本身不作目标，否则根下散落的图片会把特典撒给全库。
     */
    private fun attachOrphanDirExtras(
        scanRootUrl: String,
        orphanDirExtras: Map<String, List<ExtraMediaItem>>,
        results: MutableList<WebDavFileInfo>,
    ) {
        val audiosByDir = results.groupBy { it.url.substringBeforeLast('/').trimEnd('/') }
        val audioDirs = audiosByDir.keys.toSet()
        val pending = LinkedHashMap<WebDavFileInfo, MutableList<ExtraMediaItem>>()
        val decodeSegment = { seg: String ->
            runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
        }

        for ((dirUrl, items) in orphanDirExtras) {
            // 到扫描根或合集目录就收手，否则一批图会挂到整个分类下的每张专辑
            val target =
                OrphanExtrasOwner.resolve(
                    orphanDir = dirUrl,
                    audioDirs = audioDirs,
                    stopAt = scanRootUrl,
                    maxHops = MAX_EXTRA_DIR_DEPTH,
                    decode = { seg ->
                        runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                    },
                ) ?: continue

            val label = relativeDirLabel(target, dirUrl)
            val labelled =
                items.map { if (it.parentDirName == label) it else it.copy(parentDirName = label) }
            val targetRj =
                RjCodeExtractor.extractFromText(decodeSegment(target.substringAfterLast('/')))
            for (audioDir in audioDirs) {
                if (audioDir != target && !audioDir.startsWith("$target/")) continue
                // 嵌套子作品（子目录带自己的 RJ 号）不继承父目录的孤儿特典
                if (audioDir != target) {
                    val hasOtherRj =
                        audioDir
                            .removePrefix("$target/")
                            .split('/')
                            .mapNotNull { RjCodeExtractor.extractFromText(decodeSegment(it)) }
                            .any { it != targetRj }
                    if (hasOtherRj) continue
                }
                for (audio in audiosByDir[audioDir].orEmpty()) {
                    // 散装压缩包自带包内特典，不继承同目录的兄弟文件
                    if (
                        audio.name.endsWith(".zip", ignoreCase = true) &&
                            audioDir == target &&
                            targetRj == null
                    ) {
                        continue
                    }
                    pending.getOrPut(audio) { mutableListOf() }.addAll(labelled)
                }
            }
        }

        for ((audio, added) in pending) {
            val existingUris = audio.extraMedia.mapTo(HashSet()) { it.uri.toString() }
            val merged =
                added
                    .filterNot { it.uri.toString() in existingUris }
                    .distinctBy { it.uri.toString() }
            if (merged.isEmpty()) continue
            val idx = results.indexOf(audio)
            if (idx != -1) {
                results[idx] = audio.copy(extraMedia = audio.extraMedia + merged)
            }
        }
    }

    private fun relativeDirLabel(ownerUrl: String, dirUrl: String): String {
        val rel = dirUrl.removePrefix(ownerUrl).trim('/')
        if (rel.isEmpty()) return ""
        return rel.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
    }

    suspend fun scan(
        serverUrl: String,
        username: String,
        password: String,
        onProgress: suspend (scannedDirs: Int, foundAudios: Int) -> Unit = { _, _ -> },
    ): ScanResult =
        withContext(Dispatchers.IO) {
            val trimmed = serverUrl.trim()
            val normalized = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
            val baseHttpUrl =
                normalized.toHttpUrlOrNull()
                    ?: throw IllegalArgumentException("Invalid server URL: $trimmed")

            val auth =
                if (username.isNotBlank() || password.isNotBlank()) {
                    Credentials.basic(username, password)
                } else null

            val dirQueue = DirectoryQueue(MAX_DIRS)
            dirQueue.init(normalized)
            val visited = ConcurrentHashMap.newKeySet<String>()
            val results = Collections.synchronizedList(mutableListOf<WebDavFileInfo>())
            // 不含音频的子目录（特典/插图/台本…）算出的特典先留在这里，整棵树走完再按最近的有音频祖先归位
            val orphanDirExtras = ConcurrentHashMap<String, List<ExtraMediaItem>>()
            // 每个目录的约定命名封面（cover/folder/front），供嵌套子目录里没选到封面的音频向上继承
            val coverByDir = ConcurrentHashMap<String, String>()
            val coverStampByUrl = ConcurrentHashMap<String, String>()
            // 每个目录发现的 dlsite.json（url to stamp）
            val doujinByDir = ConcurrentHashMap<String, Pair<String, String?>>()
            val xmlFactory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }

            try {
                kotlinx.coroutines.coroutineScope {
                    repeat(SCAN_CONCURRENCY) {
                        launch {
                            try {
                                while (isActive && !dirQueue.isTruncated) {
                                    val currentDir = dirQueue.poll() ?: break
                                    val cleanDir = currentDir.trimEnd('/')
                                    if (!visited.add(cleanDir)) {
                                        dirQueue.finishWork()
                                        continue
                                    }
                                    try {

                                val req =
                                    Request.Builder()
                                        .url(currentDir)
                                        .method("PROPFIND", PROPFIND_XML)
                                        .header("Depth", "1")
                                        .apply { if (auth != null) header("Authorization", auth) }
                                        .build()

                                val dirAudios = mutableListOf<WebDavFileInfo>()
                                val dirImages = mutableListOf<Triple<String, String, Long>>()
                                val dirExtras = mutableListOf<ExtraMediaItem>()
                                val subDirs = mutableListOf<String>()

                                val resp = executePropfindWithRetry(req)
                                if (resp != null) {
                                    resp.use { response ->
                                        if (response.isSuccessful || response.code == 207) {
                                            val body = response.body
                                            if (body != null) {
                                                val parser =
                                                    xmlFactory.newPullParser().apply {
                                                        setInput(body.byteStream(), "UTF-8")
                                                    }

                                                var href: String? = null
                                                var isCollection = false
                                                var contentLength = 0L
                                                var lastModifiedMs = 0L
                                                var etag: String? = null
                                                var event = parser.eventType

                                                while (event != XmlPullParser.END_DOCUMENT) {
                                                    val name =
                                                        parser.name
                                                            ?.substringAfterLast(':')
                                                            ?.lowercase()
                                                    when (event) {
                                                        XmlPullParser.START_TAG ->
                                                            when (name) {
                                                                "response" -> {
                                                                    href = null
                                                                    isCollection = false
                                                                    contentLength = 0L
                                                                    lastModifiedMs = 0L
                                                                    etag = null
                                                                }
                                                                "href" ->
                                                                    href = parser.nextText()?.trim()
                                                                "collection" -> isCollection = true
                                                                "getcontentlength" ->
                                                                    contentLength =
                                                                        parser
                                                                            .nextText()
                                                                            ?.trim()
                                                                            ?.toLongOrNull() ?: 0L
                                                                "getlastmodified" ->
                                                                    lastModifiedMs =
                                                                        parseWebDavDate(
                                                                            parser.nextText()
                                                                        )
                                                                "getetag" -> {
                                                                    val text =
                                                                        parser
                                                                            .nextText()
                                                                            ?.trim()
                                                                            ?.trim('"', '\'')
                                                                    if (!text.isNullOrEmpty())
                                                                        etag = text
                                                                }
                                                            }
                                                        XmlPullParser.END_TAG ->
                                                            if (
                                                                name == "response" && href != null
                                                            ) {
                                                                baseHttpUrl.resolve(href)?.let {
                                                                    resolved ->
                                                                    val rStr = resolved.toString()
                                                                    val cleanResolved =
                                                                        rStr.trimEnd('/')
                                                                    if (cleanResolved != cleanDir) {
                                                                        if (isCollection) {
                                                                            val dirSlash =
                                                                                if (
                                                                                    rStr.endsWith(
                                                                                        "/"
                                                                                    )
                                                                                )
                                                                                    rStr
                                                                                else "$rStr/"
                                                                            if (
                                                                                !visited.contains(
                                                                                    cleanResolved
                                                                                )
                                                                            ) {
                                                                                subDirs.add(
                                                                                    dirSlash
                                                                                )
                                                                            }
                                                                        } else {
                                                                            val rawName =
                                                                                resolved
                                                                                    .pathSegments
                                                                                    .lastOrNull()
                                                                                    ?: ""
                                                                            val decName =
                                                                                runCatching {
                                                                                        URLDecoder
                                                                                            .decode(
                                                                                                rawName,
                                                                                                "UTF-8",
                                                                                            )
                                                                                    }
                                                                                    .getOrDefault(
                                                                                        rawName
                                                                                    )
                                                                            val ext =
                                                                                decName
                                                                                    .substringAfterLast(
                                                                                        '.',
                                                                                        "",
                                                                                    )
                                                                                    .lowercase()
                                                                            val audioSegments =
                                                                                resolved
                                                                                    .pathSegments
                                                                                    .filter {
                                                                                        it
                                                                                            .isNotBlank()
                                                                                    }
                                                                            val baseSegments =
                                                                                baseHttpUrl
                                                                                    .pathSegments
                                                                                    .filter {
                                                                                        it
                                                                                            .isNotBlank()
                                                                                    }
                                                                            val decAudioSegments =
                                                                                resolved
                                                                                    .pathSegments
                                                                                    .map {
                                                                                        runCatching {
                                                                                                URLDecoder
                                                                                                    .decode(
                                                                                                        it,
                                                                                                        "UTF-8",
                                                                                                    )
                                                                                            }
                                                                                            .getOrDefault(
                                                                                                it
                                                                                            )
                                                                                    }
                                                                                    .filter {
                                                                                        it
                                                                                            .isNotBlank()
                                                                                    }
                                                                            val fullRelativePath =
                                                                                "/" +
                                                                                    decAudioSegments
                                                                                        .drop(
                                                                                            baseSegments
                                                                                                .size
                                                                                        )
                                                                                        .joinToString(
                                                                                            "/"
                                                                                        )
                                                                            // 仅当文件位于子文件夹下时提取父级文件夹名，挂载根路径直接标记为空
                                                                            val parent =
                                                                                if (
                                                                                    audioSegments
                                                                                        .size >
                                                                                        baseSegments
                                                                                            .size +
                                                                                            1
                                                                                ) {
                                                                                    resolved
                                                                                        .pathSegments
                                                                                        .dropLast(1)
                                                                                        .lastOrNull()
                                                                                        ?.let {
                                                                                            runCatching {
                                                                                                    URLDecoder
                                                                                                        .decode(
                                                                                                            it,
                                                                                                            "UTF-8",
                                                                                                        )
                                                                                                }
                                                                                                .getOrDefault(
                                                                                                    it
                                                                                                )
                                                                                        }
                                                                                        ?.takeIf {
                                                                                            !it
                                                                                                .equals(
                                                                                                    "webdav",
                                                                                                    ignoreCase =
                                                                                                        true,
                                                                                                ) &&
                                                                                                !it
                                                                                                    .equals(
                                                                                                        "dav",
                                                                                                        ignoreCase =
                                                                                                            true,
                                                                                                    )
                                                                                        } ?: ""
                                                                                } else {
                                                                                    ""
                                                                                }

                                                                            if (
                                                                                AUDIO_EXTS.contains(
                                                                                    ext
                                                                                ) || ext == "zip"
                                                                            ) {
                                                                                dirAudios.add(
                                                                                    WebDavFileInfo(
                                                                                        url = rStr,
                                                                                        name =
                                                                                            decName,
                                                                                        size =
                                                                                            contentLength,
                                                                                        parentDirName =
                                                                                            parent,
                                                                                        modifiedMs =
                                                                                            if (
                                                                                                lastModifiedMs >
                                                                                                    0L
                                                                                            )
                                                                                                lastModifiedMs
                                                                                            else
                                                                                                System
                                                                                                    .currentTimeMillis(),
                                                                                        etag = etag,
                                                                                        path =
                                                                                            fullRelativePath,
                                                                                    )
                                                                                )
                                                                            } else if (
                                                                                IMAGE_EXTS.contains(
                                                                                    ext
                                                                                )
                                                                            ) {
                                                                                buildFileStamp(
                                                                                        etag,
                                                                                        contentLength,
                                                                                        lastModifiedMs,
                                                                                    )
                                                                                    ?.let {
                                                                                        coverStampByUrl[
                                                                                            rStr
                                                                                        ] = it
                                                                                    }
                                                                                dirImages.add(
                                                                                    Triple(
                                                                                        rStr,
                                                                                        decName,
                                                                                        contentLength,
                                                                                    )
                                                                                )
                                                                            } else if (
                                                                                decName.equals(
                                                                                    "dlsite.json",
                                                                                    ignoreCase = true,
                                                                                )
                                                                            ) {
                                                                                doujinByDir[
                                                                                    cleanDir
                                                                                ] =
                                                                                    rStr to
                                                                                        buildFileStamp(
                                                                                            etag,
                                                                                            contentLength,
                                                                                            lastModifiedMs,
                                                                                        )
                                                                            } else if (
                                                                                DOC_EXTS.contains(
                                                                                    ext
                                                                                )
                                                                            ) {
                                                                                val type =
                                                                                    if (
                                                                                        ext == "pdf"
                                                                                    )
                                                                                        ExtraMediaItem
                                                                                            .MediaType
                                                                                            .PDF
                                                                                    else
                                                                                        ExtraMediaItem
                                                                                            .MediaType
                                                                                            .TXT
                                                                                dirExtras.add(
                                                                                    ExtraMediaItem(
                                                                                        name =
                                                                                            decName,
                                                                                        uri =
                                                                                            Uri
                                                                                                .parse(
                                                                                                    rStr
                                                                                                ),
                                                                                        type = type,
                                                                                        sizeBytes =
                                                                                            contentLength,
                                                                                        parentDirName =
                                                                                            parent,
                                                                                    )
                                                                                )
                                                                            } else if (
                                                                                VIDEO_EXTS.contains(
                                                                                    ext
                                                                                )
                                                                            ) {
                                                                                dirExtras.add(
                                                                                    ExtraMediaItem(
                                                                                        name =
                                                                                            decName,
                                                                                        uri =
                                                                                            Uri
                                                                                                .parse(
                                                                                                    rStr
                                                                                                ),
                                                                                        type =
                                                                                            ExtraMediaItem
                                                                                                .MediaType
                                                                                                .VIDEO,
                                                                                        sizeBytes =
                                                                                            contentLength,
                                                                                        parentDirName =
                                                                                            parent,
                                                                                    )
                                                                                )
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                    }
                                                    event = parser.next()
                                                }
                                            }
                                        }
                                    }
                                }

                                if (subDirs.isNotEmpty()) {
                                    dirQueue.addAll(subDirs)
                                }

                                val hasAudios = dirAudios.isNotEmpty()
                                val imagePairs = dirImages.map { it.first to it.second }
                                val bestCoverUrl =
                                    if (hasAudios) selectBestCover(imagePairs) else null
                                selectExplicitCover(imagePairs)?.let { coverByDir[cleanDir] = it }
                                val extraImages =
                                    if (hasAudios) {
                                        dirImages
                                            .filter { triple ->
                                                val lower = triple.second.lowercase()
                                                triple.first != bestCoverUrl &&
                                                    !lower.startsWith("cover.") &&
                                                    !lower.startsWith("folder.") &&
                                                    !lower.startsWith("front.")
                                            }
                                            .map { triple ->
                                                ExtraMediaItem(
                                                    name = triple.second,
                                                    uri = Uri.parse(triple.first),
                                                    type = ExtraMediaItem.MediaType.IMAGE,
                                                    sizeBytes = triple.third,
                                                    parentDirName = "",
                                                )
                                            }
                                    } else {
                                        val subDirName = cleanDir.substringAfterLast('/')
                                        val decSubDirName =
                                            runCatching { URLDecoder.decode(subDirName, "UTF-8") }
                                                .getOrDefault(subDirName)
                                        dirImages.map { triple ->
                                            ExtraMediaItem(
                                                name = triple.second,
                                                uri = Uri.parse(triple.first),
                                                type = ExtraMediaItem.MediaType.IMAGE,
                                                sizeBytes = triple.third,
                                                parentDirName = decSubDirName,
                                            )
                                        }
                                    }
                                val totalExtras = dirExtras + extraImages
                                if (hasAudios) {
                                    // 散装在无 RJ 号目录（如 /同步盘）下的压缩包自带包内特典，不继承目录级特典
                                    val dirName = cleanDir.substringAfterLast('/')
                                    val decDirName =
                                        runCatching { URLDecoder.decode(dirName, "UTF-8") }
                                            .getOrDefault(dirName)
                                    val dirHasRj =
                                        RjCodeExtractor.extractFromText(decDirName) != null
                                    for (audio in dirAudios) {
                                        val extras =
                                            if (
                                                audio.name.endsWith(".zip", ignoreCase = true) &&
                                                    !dirHasRj
                                            ) {
                                                emptyList<ExtraMediaItem>()
                                            } else {
                                                totalExtras
                                            }
                                        results.add(
                                            audio.copy(
                                                coverUrl = bestCoverUrl,
                                                extraMedia = extras,
                                            )
                                        )
                                    }
                                } else if (totalExtras.isNotEmpty()) {
                                    orphanDirExtras[cleanDir] = totalExtras
                                }

                                    val currentScanned = dirQueue.currentScannedDirs
                                    val currentResultsSize = results.size
                                    onProgress(currentScanned, currentResultsSize)
                                    } finally {
                                        dirQueue.finishWork()
                                    }
                                }
                            } catch (t: Throwable) {
                                dirQueue.close()
                                throw t
                            }
                        }
                    }
                }
            } finally {
                dirQueue.close()
            }

            if (orphanDirExtras.isNotEmpty() && results.isNotEmpty()) {
                attachOrphanDirExtras(normalized.trimEnd('/'), orphanDirExtras, results)
            }

            if (coverByDir.isNotEmpty() && results.isNotEmpty()) {
                inheritAncestorCovers(normalized.trimEnd('/'), coverByDir, results)
            }

            if (coverStampByUrl.isNotEmpty() && results.isNotEmpty()) {
                for (i in results.indices) {
                    val audio = results[i]
                    val stamp = audio.coverUrl?.let { coverStampByUrl[it] } ?: continue
                    results[i] = audio.copy(coverStamp = stamp)
                }
            }

            if (doujinByDir.isNotEmpty() && results.isNotEmpty()) {
                attachDoujinSidecars(normalized.trimEnd('/'), doujinByDir, results)
            }

            if (results.isNotEmpty()) {
                val cleanRootUrl = normalized.trimEnd('/')
                val audioByRoot =
                    results.groupBy { audio ->
                        val audioDir = audio.url.substringBeforeLast('/').trimEnd('/')
                        val dirName = audioDir.substringAfterLast('/')
                        val decDirName =
                            runCatching { URLDecoder.decode(dirName, "UTF-8") }
                                .getOrDefault(dirName)
                        if (isDiscSubDir(decDirName)) audioDir.substringBeforeLast('/').trimEnd('/')
                        else audioDir
                    }
                for ((rootDir, audios) in audioByRoot) {
                    // 扫描根或装着多张专辑的合集目录：跨专辑并集只会互相灌特典
                    if (rootDir == cleanRootUrl) continue
                    // 压缩包特典由包内提取，既不贡献也不接收跨文件并集
                    val regularAudios =
                        audios.filterNot { it.name.endsWith(".zip", ignoreCase = true) }
                    if (regularAudios.isEmpty()) continue
                    val rjCodes =
                        regularAudios
                            .mapNotNull { audio ->
                                val audioDir = audio.url.substringBeforeLast('/').trimEnd('/')
                                val dirName = audioDir.substringAfterLast('/')
                                val decDirName =
                                    runCatching { URLDecoder.decode(dirName, "UTF-8") }
                                        .getOrDefault(dirName)
                                RjCodeExtractor.extractFromText(decDirName)
                            }
                            .toSet()
                    if (rjCodes.size > 1) continue

                    val matchingExtras =
                        regularAudios.flatMap { it.extraMedia }.distinctBy { it.uri.toString() }
                    if (matchingExtras.isNotEmpty()) {
                        for (audio in regularAudios) {
                            if (audio.extraMedia.size != matchingExtras.size) {
                                val idx = results.indexOf(audio)
                                if (idx != -1) {
                                    results[idx] = audio.copy(extraMedia = matchingExtras)
                                }
                            }
                        }
                    }
                }
            }

            val isTruncated = dirQueue.isTruncated
            L.d(
                "WebDAV scan completed: ${dirQueue.currentScannedDirs} dirs, ${results.size} audios, truncated=$isTruncated"
            )
            ScanResult(files = results.toList(), truncated = isTruncated)
        }

    suspend fun scanAlbumExtraMedia(
        albumRootUrl: String,
        authHeader: String?,
    ): List<ExtraMediaItem> = probeAlbumExtraMedia(albumRootUrl, authHeader) ?: emptyList()

    /**
     * 探测专辑目录及子目录的特典媒体。
     *
     * @return 成功探测返回列表（可能为空）；根目录请求失败/异常时返回 null，交由调用方保留缓存。
     */
    suspend fun probeAlbumExtraMedia(
        albumRootUrl: String,
        authHeader: String?,
    ): List<ExtraMediaItem>? =
        withContext(Dispatchers.IO) {
            val rootHttpUrl = albumRootUrl.toHttpUrlOrNull() ?: return@withContext null
            val rootClean = albumRootUrl.trimEnd('/')
            val xmlFactory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }

            val reqRoot =
                Request.Builder()
                    .url(if (albumRootUrl.endsWith("/")) albumRootUrl else "$albumRootUrl/")
                    .method("PROPFIND", PROPFIND_XML)
                    .header("Depth", "1")
                    .apply { if (authHeader != null) header("Authorization", authHeader) }
                    .build()

            val rootFiles = mutableListOf<Triple<String, String, Long>>()
            val subCollections = mutableListOf<String>()
            var rootSucceeded = false

            try {
                client.newCall(reqRoot).execute().use { resp ->
                    if (resp.isSuccessful || resp.code == 207) {
                        rootSucceeded = true
                        resp.body?.let { body ->
                            parsePropfindResponse(body.byteStream(), rootHttpUrl, xmlFactory) {
                                rStr,
                                decName,
                                isCollection,
                                size ->
                                val cleanResolved = rStr.trimEnd('/')
                                if (cleanResolved != rootClean) {
                                    if (isCollection) {
                                        subCollections.add(
                                            if (rStr.endsWith("/")) rStr else "$rStr/"
                                        )
                                    } else {
                                        rootFiles.add(Triple(rStr, decName, size))
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                L.w(e, "Failed to explore album root: $albumRootUrl")
            }

            if (!rootSucceeded) {
                return@withContext null
            }

            val collectedExtras = mutableListOf<ExtraMediaItem>()

            for ((fUrl, fName, fSize) in rootFiles) {
                val lower = fName.lowercase()
                val ext = lower.substringAfterLast('.', "")
                if (AUDIO_EXTS.contains(ext)) continue
                if (
                    lower.startsWith("cover.") ||
                        lower.startsWith("folder.") ||
                        lower.startsWith("front.")
                )
                    continue

                val type = ExtraMediaItem.inferType(fName) ?: continue
                collectedExtras.add(
                    ExtraMediaItem(
                        name = fName,
                        uri = Uri.parse(fUrl),
                        type = type,
                        sizeBytes = fSize,
                        parentDirName = "",
                        authHeader = authHeader,
                    )
                )
            }

            val visited = mutableSetOf(rootClean)
            val pendingDirs = ArrayDeque<Pair<String, Int>>()
            subCollections.forEach { pendingDirs.addLast(it to 1) }

            while (pendingDirs.isNotEmpty()) {
                val (subCol, depth) = pendingDirs.removeFirst()
                val subClean = subCol.trimEnd('/')
                if (!visited.add(subClean)) continue

                val reqSub =
                    Request.Builder()
                        .url(subCol)
                        .method("PROPFIND", PROPFIND_XML)
                        .header("Depth", "1")
                        .apply { if (authHeader != null) header("Authorization", authHeader) }
                        .build()

                val label = relativeDirLabel(rootClean, subClean)
                try {
                    client.newCall(reqSub).execute().use { resp ->
                        if (resp.isSuccessful || resp.code == 207) {
                            resp.body?.let { body ->
                                parsePropfindResponse(body.byteStream(), rootHttpUrl, xmlFactory) {
                                    rStr,
                                    decName,
                                    isCol,
                                    size ->
                                    if (rStr.trimEnd('/') != subClean) {
                                        if (isCol) {
                                            if (depth < MAX_EXTRA_DIR_DEPTH) {
                                                val dirSlash =
                                                    if (rStr.endsWith("/")) rStr else "$rStr/"
                                                pendingDirs.addLast(dirSlash to depth + 1)
                                            }
                                        } else {
                                            val ext =
                                                decName.substringAfterLast('.', "").lowercase()
                                            if (!AUDIO_EXTS.contains(ext)) {
                                                val type = ExtraMediaItem.inferType(decName)
                                                if (type != null) {
                                                    collectedExtras.add(
                                                        ExtraMediaItem(
                                                            name = decName,
                                                            uri = Uri.parse(rStr),
                                                            type = type,
                                                            sizeBytes = size,
                                                            parentDirName = label,
                                                            authHeader = authHeader,
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    L.w(e, "Failed to explore sub folder: $subCol")
                }
            }

            collectedExtras.sortedWith(
                compareBy<ExtraMediaItem> { it.type.ordinal }.thenBy { it.name.lowercase() }
            )
        }

    private fun parsePropfindResponse(
        inputStream: java.io.InputStream,
        baseHttpUrl: okhttp3.HttpUrl,
        xmlFactory: XmlPullParserFactory,
        onEntry: (url: String, decName: String, isCollection: Boolean, contentLength: Long) -> Unit,
    ) {
        val parser = xmlFactory.newPullParser().apply { setInput(inputStream, "UTF-8") }
        var href: String? = null
        var isCollection = false
        var contentLength = 0L
        var event = parser.eventType

        while (event != XmlPullParser.END_DOCUMENT) {
            val name = parser.name?.substringAfterLast(':')?.lowercase()
            when (event) {
                XmlPullParser.START_TAG ->
                    when (name) {
                        "response" -> {
                            href = null
                            isCollection = false
                            contentLength = 0L
                        }
                        "href" -> href = parser.nextText()?.trim()
                        "collection" -> isCollection = true
                        "getcontentlength" ->
                            contentLength = parser.nextText()?.trim()?.toLongOrNull() ?: 0L
                    }
                XmlPullParser.END_TAG ->
                    if (name == "response" && href != null) {
                        baseHttpUrl.resolve(href)?.let { resolved ->
                            val rStr = resolved.toString()
                            val rawName = resolved.pathSegments.lastOrNull() ?: ""
                            val decName =
                                runCatching { URLDecoder.decode(rawName, "UTF-8") }
                                    .getOrDefault(rawName)
                            onEntry(rStr, decName, isCollection, contentLength)
                        }
                    }
            }
            event = parser.next()
        }
    }

    /** 只认约定命名的封面（cover/folder/front 前缀）。祖先继承不能用「任意图片」， 否则上层目录散落的一张插画会盖到下面所有专辑头上。 */
    internal fun selectExplicitCover(images: List<Pair<String, String>>): String? {
        val named =
            images.filter { (_, name) ->
                val lower = name.lowercase()
                lower.startsWith("cover.") ||
                    lower.startsWith("folder.") ||
                    lower.startsWith("front.")
            }
        return selectBestCover(named)
    }

    /**
     * 音频嵌在子目录（正篇/特典…）而封面放在专辑根目录时，按目录选封面会落空。 给没选到封面的音频向上找最近一个带约定命名封面的祖先目录，最多 [MAX_EXTRA_DIR_DEPTH]
     * 层； 扫描根不作来源，否则根上的 cover.jpg 会盖到全库。
     */
    internal fun inheritAncestorCovers(
        scanRootUrl: String,
        coverByDir: Map<String, String>,
        results: MutableList<WebDavFileInfo>,
    ) {
        for (i in results.indices) {
            val audio = results[i]
            if (audio.coverUrl != null) continue
            var ancestor =
                audio.url.substringBeforeLast('/', missingDelimiterValue = "").trimEnd('/')
            var cover: String? = null
            var hop = 0
            while (cover == null && hop < MAX_EXTRA_DIR_DEPTH) {
                ancestor =
                    ancestor.substringBeforeLast('/', missingDelimiterValue = "").trimEnd('/')
                if (ancestor.isEmpty() || ancestor == scanRootUrl) break
                cover = coverByDir[ancestor]
                hop++
            }
            if (cover != null) results[i] = audio.copy(coverUrl = cover)
        }
    }

    /**
     * 把扫描阶段在作品目录或祖先目录发现的 `dlsite.json`（地址 + 指纹）绑定到音频条目，
     * 最多向上回溯 [MAX_EXTRA_DIR_DEPTH] 层，遇到 [scanRootUrl] 停止。
     */
    internal fun attachDoujinSidecars(
        scanRootUrl: String,
        doujinByDir: Map<String, Pair<String, String?>>,
        results: MutableList<WebDavFileInfo>,
    ) {
        val cleanRoot = scanRootUrl.trimEnd('/')
        for (i in results.indices) {
            val audio = results[i]
            var dir = audio.url.substringBeforeLast('/', missingDelimiterValue = "").trimEnd('/')
            var hop = 0
            var hit: Pair<String, String?>? = null
            while (hit == null && hop <= MAX_EXTRA_DIR_DEPTH && dir.isNotEmpty() && dir != cleanRoot) {
                hit = doujinByDir[dir]
                if (hit != null) break
                dir = dir.substringBeforeLast('/', missingDelimiterValue = "").trimEnd('/')
                hop++
            }
            if (hit != null) {
                results[i] =
                    audio.copy(
                        scannedDoujinUrl = hit.first,
                        scannedDoujinStamp = hit.second,
                    )
            }
        }
    }

    private fun selectBestCover(images: List<Pair<String, String>>): String? {
        if (images.isEmpty()) return null

        // 优先级 1: cover.jpg, cover.jpeg, cover.png
        val coverImg =
            images.firstOrNull { (_, name) ->
                val lower = name.lowercase()
                lower == "cover.jpg" || lower == "cover.jpeg" || lower == "cover.png"
            }
        if (coverImg != null) return coverImg.first

        // 优先级 2: folder.jpg, folder.jpeg, folder.png
        val folderImg =
            images.firstOrNull { (_, name) ->
                val lower = name.lowercase()
                lower == "folder.jpg" || lower == "folder.jpeg" || lower == "folder.png"
            }
        if (folderImg != null) return folderImg.first

        // 优先级 3: 任意以 .jpg, .jpeg, .png 结尾的图片
        return images.firstOrNull()?.first
    }
}
