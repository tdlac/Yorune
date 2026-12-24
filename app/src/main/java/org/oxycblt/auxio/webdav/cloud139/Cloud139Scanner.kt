/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139Scanner.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import android.net.Uri
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavFileInfo
import org.oxycblt.auxio.webdav.OrphanExtrasOwner
import org.oxycblt.auxio.webdav.WebDavScanner
import timber.log.Timber as L

/**
 * 跳过 AList，直接通过中国移动云盘官方 API 递归扫描音频库。
 *
 * 输出与 [WebDavScanner.ScanResult] 完全同构：保留封面选择优先级、嵌套子目录祖先封面继承、
 * 无音频特典子目录向上归位以及多碟（Disc/CD）分组逻辑。
 */
class Cloud139Scanner(
    private val client: Cloud139Client,
) {
    private data class DirTask(
        val folderId: String,
        /** 相对扫描根的干净目录路径，根目录为空串 `""`，子目录为 `"专辑名"` 或 `"分类/专辑名"` */
        val relativeDir: String,
    )

    private class DirQueue(private val maxDirs: Int) {
        private val deque = ArrayDeque<DirTask>()
        private var activeCount = 0
        @Volatile
        var isTruncated = false
            private set

        private var isClosed = false
        private var scannedCount = 0
        private val lock = Object()

        fun init(root: DirTask) = synchronized(lock) { deque.add(root) }

        fun poll(): DirTask? =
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

        fun addAll(dirs: List<DirTask>) {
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

    suspend fun scan(
        rootPath: String,
        onProgress: suspend (scannedDirs: Int, foundAudios: Int) -> Unit = { _, _ -> },
    ): WebDavScanner.ScanResult =
        withContext(Dispatchers.IO) {
            client.clearDirectoryCaches()
            val normalizedRootPath = Cloud139Client.normalizeCloudPath(rootPath)
            val rootFolderId = client.resolvePathToFolderId(normalizedRootPath, forceRefresh = true)
            client.rememberFolderPath(normalizedRootPath, rootFolderId)
            val dirQueue = DirQueue(WebDavScanner.MAX_DIRS)
            dirQueue.init(DirTask(folderId = rootFolderId, relativeDir = ""))

            val visited = ConcurrentHashMap.newKeySet<String>()
            val results = Collections.synchronizedList(mutableListOf<WebDavFileInfo>())
            val orphanDirExtras = ConcurrentHashMap<String, List<ExtraMediaItem>>()
            val coverByDir = ConcurrentHashMap<String, String>()
            val coverStampByUrl = ConcurrentHashMap<String, String>()
            val doujinByDir = ConcurrentHashMap<String, Pair<String, String?>>()

            val scanConcurrency =
                if (client.usesPersonalNew) PERSONAL_SCAN_CONCURRENCY else OPEN_AI_SCAN_CONCURRENCY
            try {
                coroutineScope {
                    repeat(scanConcurrency) {
                        launch {
                            while (isActive && !dirQueue.isTruncated) {
                                val task = dirQueue.poll() ?: break
                                if (!visited.add(task.folderId)) {
                                    dirQueue.finishWork()
                                    continue
                                }

                                val entries = listFolderWithRetry(task, dirQueue)

                                val dirAudios = mutableListOf<WebDavFileInfo>()
                                val dirImages = mutableListOf<Triple<String, String, Long>>()
                                val dirExtras = mutableListOf<ExtraMediaItem>()
                                val subDirs = mutableListOf<DirTask>()

                                val parentName =
                                    task.relativeDir.substringAfterLast('/', task.relativeDir)

                                for (entry in entries) {
                                    val childRelPath =
                                        if (task.relativeDir.isEmpty()) entry.name
                                        else "${task.relativeDir}/${entry.name}"

                                    if (entry.isFolder) {
                                        val fullChildCloudPath =
                                            if (normalizedRootPath == "/") "/$childRelPath"
                                            else "$normalizedRootPath/$childRelPath"
                                        client.rememberFolderPath(fullChildCloudPath, entry.fileId)
                                        if (!visited.contains(entry.fileId)) {
                                            subDirs.add(
                                                DirTask(
                                                    folderId = entry.fileId,
                                                    relativeDir = childRelPath,
                                                )
                                            )
                                        }
                                        continue
                                    }

                                    val virtualUrl =
                                        Cloud139Url.buildFileUrl(entry.fileId, childRelPath)
                                    val ext =
                                        entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    val fullRelativePath = "/$childRelPath"
                                    val modifiedMs =
                                        if (entry.modifiedMs > 0L) entry.modifiedMs
                                        else System.currentTimeMillis()
                                    // 组合 fileId + size + modifiedMs 作为稳定 etag，保证增量同步能准确跳过未改动的曲目
                                    val etag = "${entry.fileId}:${entry.size}:$modifiedMs"

                                    when {
                                        AUDIO_EXTS.contains(ext) || ext == "zip" -> {
                                            dirAudios.add(
                                                WebDavFileInfo(
                                                    url = virtualUrl,
                                                    name = entry.name,
                                                    size = entry.size,
                                                    parentDirName = parentName,
                                                    modifiedMs = modifiedMs,
                                                    etag = etag,
                                                    path = fullRelativePath,
                                                )
                                            )
                                        }
                                        IMAGE_EXTS.contains(ext) -> {
                                            coverStampByUrl[virtualUrl] = etag
                                            dirImages.add(
                                                Triple(virtualUrl, entry.name, entry.size)
                                            )
                                        }
                                        entry.name.equals("dlsite.json", ignoreCase = true) -> {
                                            doujinByDir[task.relativeDir] = virtualUrl to etag
                                        }
                                        DOC_EXTS.contains(ext) -> {
                                            val type =
                                                if (ext == "pdf") ExtraMediaItem.MediaType.PDF
                                                else ExtraMediaItem.MediaType.TXT
                                            dirExtras.add(
                                                ExtraMediaItem(
                                                    name = entry.name,
                                                    uri = Uri.parse(virtualUrl),
                                                    type = type,
                                                    sizeBytes = entry.size,
                                                    parentDirName = parentName,
                                                )
                                            )
                                        }
                                        VIDEO_EXTS.contains(ext) -> {
                                            dirExtras.add(
                                                ExtraMediaItem(
                                                    name = entry.name,
                                                    uri = Uri.parse(virtualUrl),
                                                    type = ExtraMediaItem.MediaType.VIDEO,
                                                    sizeBytes = entry.size,
                                                    parentDirName = parentName,
                                                )
                                            )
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
                                selectExplicitCover(imagePairs)?.let {
                                    coverByDir[task.relativeDir] = it
                                }

                                val extraImages =
                                    if (hasAudios) {
                                        dirImages
                                            .filter { triple ->
                                                val lower = triple.second.lowercase(Locale.ROOT)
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
                                        dirImages.map { triple ->
                                            ExtraMediaItem(
                                                name = triple.second,
                                                uri = Uri.parse(triple.first),
                                                type = ExtraMediaItem.MediaType.IMAGE,
                                                sizeBytes = triple.third,
                                                parentDirName = parentName,
                                            )
                                        }
                                    }

                                val totalExtras = dirExtras + extraImages
                                if (hasAudios) {
                                    // 散装在无 RJ 号目录（如 /同步盘）下的压缩包自带包内特典，不继承目录级特典
                                    val dirHasRj = RjCodeExtractor.extractFromText(parentName) != null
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
                                } else if (totalExtras.isNotEmpty() && task.relativeDir.isNotEmpty()) {
                                    orphanDirExtras[task.relativeDir] = totalExtras
                                }

                                val scanned = dirQueue.currentScannedDirs
                                val found = results.size
                                dirQueue.finishWork()
                                onProgress(scanned, found)
                            }
                        }
                    }
                }
            } finally {
                dirQueue.close()
            }

            if (orphanDirExtras.isNotEmpty() && results.isNotEmpty()) {
                attachOrphanDirExtras(orphanDirExtras, results)
            }

            if (coverByDir.isNotEmpty() && results.isNotEmpty()) {
                inheritAncestorCovers(coverByDir, results)
            }

            if (coverStampByUrl.isNotEmpty() && results.isNotEmpty()) {
                for (i in results.indices) {
                    val audio = results[i]
                    val stamp = audio.coverUrl?.let { coverStampByUrl[it] } ?: continue
                    results[i] = audio.copy(coverStamp = stamp)
                }
            }

            if (doujinByDir.isNotEmpty() && results.isNotEmpty()) {
                attachDoujinSidecars(doujinByDir, results)
            }

            client.flushDirectoryCache()

            WebDavScanner.ScanResult(files = results.toList(), truncated = dirQueue.isTruncated)
        }

    private suspend fun listFolderWithRetry(task: DirTask, dirQueue: DirQueue): List<Cloud139Item> {
        var lastError: Exception? = null
        for (attempt in 0 until LIST_MAX_ATTEMPTS) {
            try {
                return client.listAllEntries(task.folderId, forceRefresh = true)
            } catch (e: Cloud139AuthRequiredException) {
                dirQueue.close()
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt + 1 < LIST_MAX_ATTEMPTS) {
                    delay(LIST_RETRY_DELAYS_MS[attempt])
                }
            }
        }
        L.w(
            lastError,
            "Failed to list Cloud139 folder after $LIST_MAX_ATTEMPTS attempts: ${task.relativeDir} (${task.folderId})",
        )
        return emptyList()
    }

    private fun dirOfPath(path: String): String {
        val trimmed = path.trim('/')
        val idx = trimmed.lastIndexOf('/')
        return if (idx < 0) "" else trimmed.substring(0, idx)
    }

    private fun attachOrphanDirExtras(
        orphanDirExtras: Map<String, List<ExtraMediaItem>>,
        results: MutableList<WebDavFileInfo>,
    ) {
        val audiosByDir = results.groupBy { dirOfPath(it.path) }
        val audioDirs = audiosByDir.keys.toSet()
        val pending = LinkedHashMap<WebDavFileInfo, MutableList<ExtraMediaItem>>()

        for ((relDir, items) in orphanDirExtras) {
            val target =
                OrphanExtrasOwner.resolve(
                    orphanDir = relDir,
                    audioDirs = audioDirs,
                    stopAt = "",
                    maxHops = WebDavScanner.MAX_EXTRA_DIR_DEPTH,
                ) ?: continue

            val label = relDir.removePrefix(target).trim('/')
            val labelled =
                items.map { if (it.parentDirName == label) it else it.copy(parentDirName = label) }
            val targetRj = RjCodeExtractor.extractFromText(target.substringAfterLast('/'))
            for (audioDir in audioDirs) {
                if (audioDir != target && !audioDir.startsWith("$target/")) continue
                // 嵌套子作品（子目录带自己的 RJ 号）不继承父目录的孤儿特典
                if (audioDir != target) {
                    val hasOtherRj =
                        audioDir
                            .removePrefix("$target/")
                            .split('/')
                            .mapNotNull { RjCodeExtractor.extractFromText(it) }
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

    private fun inheritAncestorCovers(
        coverByDir: Map<String, String>,
        results: MutableList<WebDavFileInfo>,
    ) {
        for (i in results.indices) {
            val audio = results[i]
            if (audio.coverUrl != null) continue
            var ancestor = dirOfPath(audio.path)
            var cover: String? = null
            var hop = 0
            while (cover == null && hop < WebDavScanner.MAX_EXTRA_DIR_DEPTH) {
                ancestor = ancestor.substringBeforeLast('/', missingDelimiterValue = "")
                if (ancestor.isEmpty()) break
                cover = coverByDir[ancestor]
                hop++
            }
            if (cover != null) {
                results[i] = audio.copy(coverUrl = cover)
            }
        }
    }

    private fun attachDoujinSidecars(
        doujinByDir: Map<String, Pair<String, String?>>,
        results: MutableList<WebDavFileInfo>,
    ) {
        for (i in results.indices) {
            val audio = results[i]
            var dir = dirOfPath(audio.path)
            var hop = 0
            var hit: Pair<String, String?>? = null
            while (hit == null && hop <= WebDavScanner.MAX_EXTRA_DIR_DEPTH && dir.isNotEmpty()) {
                hit = doujinByDir[dir]
                if (hit != null) break
                dir = dir.substringBeforeLast('/', missingDelimiterValue = "")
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

    private fun selectExplicitCover(images: List<Pair<String, String>>): String? {
        val named =
            images.filter { (_, name) ->
                val lower = name.lowercase(Locale.ROOT)
                lower.startsWith("cover.") ||
                    lower.startsWith("folder.") ||
                    lower.startsWith("front.")
            }
        return selectBestCover(named)
    }

    private fun selectBestCover(images: List<Pair<String, String>>): String? {
        if (images.isEmpty()) return null
        val coverImg =
            images.firstOrNull { (_, name) ->
                val lower = name.lowercase(Locale.ROOT)
                lower == "cover.jpg" || lower == "cover.jpeg" || lower == "cover.png"
            }
        if (coverImg != null) return coverImg.first

        val folderImg =
            images.firstOrNull { (_, name) ->
                val lower = name.lowercase(Locale.ROOT)
                lower == "folder.jpg" || lower == "folder.jpeg" || lower == "folder.png"
            }
        if (folderImg != null) return folderImg.first

        return images.firstOrNull()?.first
    }

    companion object {
        private const val PERSONAL_SCAN_CONCURRENCY = 6
        private const val OPEN_AI_SCAN_CONCURRENCY = 1
        private const val LIST_MAX_ATTEMPTS = 3
        private val LIST_RETRY_DELAYS_MS = longArrayOf(250L, 600L)
        private val AUDIO_EXTS =
            setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "ape", "alac")
        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")
        private val DOC_EXTS = setOf("pdf", "txt")
        private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "avi", "mov", "flv")
    }
}
