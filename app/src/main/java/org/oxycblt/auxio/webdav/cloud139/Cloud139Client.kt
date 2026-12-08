/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139Client.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.settings.WebDavSettings
import timber.log.Timber as L

data class Cloud139Item(
    val fileId: String,
    val parentFileId: String,
    val name: String,
    val isFolder: Boolean,
    val size: Long,
    val modifiedMs: Long,
)

data class Cloud139ListPage(
    val items: List<Cloud139Item>,
    val nextPageCursor: String?,
)

class Cloud139AuthRequiredException(
    val authPageUrl: String?,
    message: String,
) : IOException(message)

/**
 * 中国移动云盘官方 Open API 客户端（`https://openapi.yun.139.com/open-ai-space`）。
 *
 * 对应官方 cm-cloud-manage v2.0.4 的：
 * - `POST /richlifeApp/idaasV3/personalSaas/file/list`
 * - `POST /richlifeApp/idaasV3/personalSaas/file/getDownloadUrl`
 * - `POST /richlifeApp/idaasV3/personalSaas/file/batchGetDownloadUrl`
 *
 * 内置预签名直链内存缓存（过期前 5 分钟自动续签），供 ExoPlayer 拉流、元数据 Range 探测与封面加载复用。
 */
@Singleton
class Cloud139Client
internal constructor(
    private val webDavSettings: WebDavSettings,
    private val personalNewWriter: Cloud139PersonalNewWriter,
    private val dirCacheFile: File?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        webDavSettings: WebDavSettings,
        personalNewWriter: Cloud139PersonalNewWriter,
    ) : this(webDavSettings, personalNewWriter, File(context.filesDir, DIR_CACHE_FILE_NAME))

    internal constructor(
        webDavSettings: WebDavSettings
    ) : this(webDavSettings, Cloud139PersonalNewWriter(webDavSettings), null)

    internal constructor(
        webDavSettings: WebDavSettings,
        personalNewWriter: Cloud139PersonalNewWriter,
    ) : this(webDavSettings, personalNewWriter, null)

    private val httpClient: OkHttpClient =
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    val authClient: Cloud139AuthClient = Cloud139AuthClient(webDavSettings, httpClient)

    /**
     * 是否具备全盘 `personal_new` 凭据（与 AList 139 同源）。
     * 为 true 时优先走 `personal_new`，可无限制读取/播放/写回「同步盘」并支持多并发扫库；
     * 否则退回官方 AI 空间 Skill 接口（串行化并自动重试 `16110030`）。
     */
    val usesPersonalNew: Boolean
        get() = webDavSettings.hasCloud139WriteCredential

    private data class CachedUrl(val url: String, val expiresAtMs: Long)

    private data class CachedDirEntries(val entries: List<Cloud139Item>, val fetchedAtMs: Long)

    private val downloadUrlCache = ConcurrentHashMap<String, CachedUrl>()
    private val inFlightDownloadUrls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val inFlightPrefetchIds = ConcurrentHashMap.newKeySet<String>()

    // AList 同款目录树与子项内存缓存：消除 dlsite.json、外挂歌词、文件浏览的重复列目录往返
    private val dirPathToIdCache = ConcurrentHashMap<String, String>()
    private val dirPathLowerToIdCache = ConcurrentHashMap<String, String>()
    private val dirEntriesCache = ConcurrentHashMap<String, CachedDirEntries>()
    private val inFlightDirLists =
        ConcurrentHashMap<String, CompletableDeferred<List<Cloud139Item>>>()

    private val dirCacheLock = Any()
    @Volatile private var dirCacheLoaded = false
    private val dirCacheSaveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dirCacheSaveJob: Job? = null

    // 官方 open-ai-space 网关对单账号并发调用会报 16110030（有其他授权在处理中），必须串行闸门保护
    private val openAiApiSemaphore = Semaphore(1)

    init {
        instance = this
    }

    private fun ensureDirCacheLoaded() {
        if (dirCacheLoaded) return
        val file = dirCacheFile
        if (file == null) {
            dirCacheLoaded = true
            return
        }
        synchronized(dirCacheLock) {
            if (dirCacheLoaded) return
            dirCacheLoaded = true
            if (!file.exists() || !file.isFile) return
            runCatching {
                DataInputStream(BufferedInputStream(FileInputStream(file))).use { inp ->
                    if (inp.readInt() != DIR_CACHE_MAGIC) return@use
                    if (inp.readInt() != DIR_CACHE_VERSION) return@use
                    val count = inp.readInt()
                    if (count !in 0..MAX_DIR_CACHE_ENTRIES) return@use
                    repeat(count) {
                        val path = readUtf8String(inp)
                        val id = readUtf8String(inp)
                        if (path.isNotBlank() && id.isNotEmpty()) {
                            val normalized = normalizeCloudPath(path)
                            dirPathToIdCache.putIfAbsent(normalized, id)
                            dirPathLowerToIdCache.putIfAbsent(normalized.lowercase(Locale.ROOT), id)
                        }
                    }
                }
                L.d("Loaded ${dirPathToIdCache.size} Cloud139 directory mappings from disk")
            }.onFailure {
                L.w(it, "Failed to load Cloud139 directory cache, ignoring")
            }
        }
    }

    private fun scheduleDirCacheSave() {
        if (dirCacheFile == null) return
        synchronized(dirCacheLock) {
            dirCacheSaveJob?.cancel()
            dirCacheSaveJob =
                dirCacheSaveScope.launch {
                    delay(DIR_CACHE_SAVE_DEBOUNCE_MS)
                    writeDirCacheToDisk()
                }
        }
    }

    /** 立即将内存中的目录路径映射写入磁盘（供扫描结束时调用）。 */
    fun flushDirectoryCache() {
        if (dirCacheFile == null) return
        synchronized(dirCacheLock) {
            dirCacheSaveJob?.cancel()
            dirCacheSaveJob = null
        }
        writeDirCacheToDisk()
    }

    private fun writeDirCacheToDisk() {
        val file = dirCacheFile ?: return
        val snapshot = HashMap(dirPathToIdCache)
        synchronized(dirCacheLock) {
            runCatching {
                file.parentFile?.let { if (!it.exists()) it.mkdirs() }
                val tmp = File(file.parentFile, "${file.name}.tmp")
                DataOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { out ->
                    out.writeInt(DIR_CACHE_MAGIC)
                    out.writeInt(DIR_CACHE_VERSION)
                    out.writeInt(snapshot.size)
                    for ((path, id) in snapshot) {
                        writeUtf8String(out, path)
                        writeUtf8String(out, id)
                    }
                }
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }.onFailure {
                L.w(it, "Failed to persist Cloud139 directory cache")
            }
        }
    }

    private fun writeUtf8String(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun readUtf8String(inp: DataInputStream): String {
        val len = inp.readInt()
        if (len !in 0..MAX_DIR_CACHE_STR_BYTES) throw IOException("Invalid string length: $len")
        val bytes = ByteArray(len)
        inp.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    /** 登记已知云盘目录路径与 folderId 映射（供扫库与逐级解析共享，避免重复列父目录）。 */
    fun rememberFolderPath(path: String, folderId: String) {
        val cleanId = folderId.trim()
        if (cleanId.isEmpty()) return
        ensureDirCacheLoaded()
        val normalized = normalizeCloudPath(path)
        val prev = dirPathToIdCache.put(normalized, cleanId)
        dirPathLowerToIdCache[normalized.lowercase(Locale.ROOT)] = cleanId
        if (prev != cleanId) {
            scheduleDirCacheSave()
        }
    }

    /** 查询本地缓存的目录 folderId（优先精确匹配，回退大小写不敏感匹配）。 */
    internal fun getCachedFolderId(path: String): String? {
        ensureDirCacheLoaded()
        val normalized = normalizeCloudPath(path)
        if (normalized == "/") return "/"
        return dirPathToIdCache[normalized]
            ?: dirPathLowerToIdCache[normalized.lowercase(Locale.ROOT)]
    }

    /** 移除指定目录路径的缓存映射（用于目录变更或失效时自愈）。 */
    fun invalidateFolderPath(path: String) {
        ensureDirCacheLoaded()
        val normalized = normalizeCloudPath(path)
        val removed = dirPathToIdCache.remove(normalized)
        val removedLower = dirPathLowerToIdCache.remove(normalized.lowercase(Locale.ROOT))
        if (removed != null || removedLower != null) {
            scheduleDirCacheSave()
        }
    }

    /** 写入云端文件后失效目标目录的子项缓存，确保新写入的 dlsite.json / cover.jpg 立即可见。 */
    fun invalidateDirectoryCache(folderId: String) {
        dirEntriesCache.remove(folderId.ifBlank { "/" })
    }

    /** 清空全部目录树与子项缓存（完整扫库或退出登录时调用）。 */
    fun clearDirectoryCaches() {
        synchronized(dirCacheLock) {
            dirCacheSaveJob?.cancel()
            dirCacheSaveJob = null
        }
        dirPathToIdCache.clear()
        dirPathLowerToIdCache.clear()
        dirEntriesCache.clear()
    }

    /** 发起授权或检查授权完成状态（供设置页按钮直接调用）。 */
    suspend fun loginOrCheckAuth(forcedAuth: Boolean = false): Cloud139AuthClient.AuthResult =
        authClient.ensureTicket(forceRefresh = true, forcedAuth = forcedAuth)

    /** 退出并解绑当前账号。 */
    suspend fun logout(): Boolean {
        downloadUrlCache.clear()
        clearDirectoryCaches()
        dirCacheFile?.let { file ->
            synchronized(dirCacheLock) {
                runCatching { if (file.exists()) file.delete() }
            }
        }
        return authClient.unbindAndLogout()
    }

    /** 分页列出单个目录的直接子项（pageSize 范围 10~100）。 */
    suspend fun listDirectory(
        parentFileId: String = "/",
        pageSize: Int = 100,
        pageCursor: String? = null,
    ): Cloud139ListPage =
        withContext(Dispatchers.IO) {
            if (usesPersonalNew) {
                return@withContext personalNewWriter.listDirectory(
                    parentFileId = parentFileId,
                    pageSize = pageSize,
                    pageCursor = pageCursor,
                )
            }
            val clampedSize = pageSize.coerceIn(10, 100)
            val body =
                JSONObject().apply {
                    put("parentFileId", parentFileId.ifBlank { "/" })
                    put(
                        "pageInfo",
                        JSONObject().apply {
                            put("pageSize", clampedSize)
                            if (!pageCursor.isNullOrBlank()) {
                                put("pageCursor", pageCursor)
                            }
                        },
                    )
                }

            val payload = postBusinessApi(PATH_FILE_LIST, body)
            val data =
                payload.optJSONObject("data")
                    ?: throw IOException("移动云盘目录响应缺少 data 对象")
            val rawItems = data.optJSONArray("items") ?: JSONArray()
            val parsed = ArrayList<Cloud139Item>(rawItems.length())
            for (i in 0 until rawItems.length()) {
                val obj = rawItems.optJSONObject(i) ?: continue
                val fileId = obj.optString("fileId").trim()
                val name = obj.optString("name").trim()
                if (fileId.isEmpty() || name.isEmpty()) continue
                val typeStr = obj.optString("type").lowercase(Locale.ROOT)
                val categoryStr = obj.optString("category").lowercase(Locale.ROOT)
                val isFolder =
                    typeStr == "folder" ||
                        typeStr == "1" ||
                        categoryStr == "folder" ||
                        categoryStr == "100"
                val size = obj.optLong("size", 0L).coerceAtLeast(0L)
                val updatedAt =
                    obj.optString("updatedAt").ifBlank { obj.optString("createdAt") }
                val modifiedMs = parseIsoTimestampMs(updatedAt)
                parsed +=
                    Cloud139Item(
                        fileId = fileId,
                        parentFileId = obj.optString("parentFileId", parentFileId),
                        name = name,
                        isFolder = isFolder,
                        size = size,
                        modifiedMs = modifiedMs,
                    )
            }
            val nextCursor = data.optString("nextPageCursor").takeIf { it.isNotBlank() }
            Cloud139ListPage(items = parsed, nextPageCursor = nextCursor)
        }

    /**
     * 拉取指定目录的全部分页子项（内置循环游标保护、10 分钟内存缓存与并发单飞去重）。
     *
     * @param forceRefresh 为 true 时跳过内存缓存强制拉取最新目录列表，并顺手刷新缓存。
     */
    suspend fun listAllEntries(
        parentFileId: String = "/",
        forceRefresh: Boolean = false,
    ): List<Cloud139Item> =
        withContext(Dispatchers.IO) {
            val normalizedId = parentFileId.ifBlank { "/" }
            val now = System.currentTimeMillis()
            if (!forceRefresh) {
                dirEntriesCache[normalizedId]?.let { cached ->
                    if (now - cached.fetchedAtMs < DIR_CACHE_TTL_MS) {
                        return@withContext cached.entries
                    }
                }
                inFlightDirLists[normalizedId]?.let { existing ->
                    return@withContext existing.await()
                }
            }

            val deferred = CompletableDeferred<List<Cloud139Item>>()
            if (!forceRefresh) {
                val raced = inFlightDirLists.putIfAbsent(normalizedId, deferred)
                if (raced != null) {
                    return@withContext raced.await()
                }
            }

            try {
                val all = ArrayList<Cloud139Item>()
                var cursor: String? = null
                val seenCursors = HashSet<String>()
                var pages = 0
                while (pages < MAX_PAGES_PER_DIR) {
                    val page = listDirectory(normalizedId, 100, cursor)
                    all.addAll(page.items)
                    pages++
                    val next = page.nextPageCursor
                    if (next.isNullOrBlank() || !seenCursors.add(next)) {
                        break
                    }
                    cursor = next
                }
                val immutable = all.toList()
                dirEntriesCache[normalizedId] =
                    CachedDirEntries(immutable, System.currentTimeMillis())
                deferred.complete(immutable)
                immutable
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
                throw t
            } finally {
                if (!forceRefresh) {
                    inFlightDirLists.remove(normalizedId, deferred)
                }
            }
        }

    /**
     * 将用户配置的云盘路径（如 `/`、`/同步盘`、`/同步盘/作品A`）解析为目录 `fileId`。
     *
     * 自动复用已缓存的最深祖先目录，并在每次列目录时顺手缓存全部同级子目录路径，避免反复分页列 `/同步盘`。
     */
    suspend fun resolvePathToFolderId(
        rootPath: String,
        forceRefresh: Boolean = false,
    ): String =
        withContext(Dispatchers.IO) {
            val normalized = normalizeCloudPath(rootPath)
            if (normalized == "/") return@withContext "/"
            if (!forceRefresh) {
                getCachedFolderId(normalized)?.let { return@withContext it }
            }

            val segments = normalized.split('/').filter { it.isNotBlank() }
            // 从最深已缓存的祖先目录起跳（例如直接从 "/同步盘" 开始，不必每次重列 "/"）
            var startIndex = 0
            var currentId = "/"
            var currentPath = "/"
            if (!forceRefresh) {
                for (i in segments.size - 1 downTo 1) {
                    val prefix = "/" + segments.subList(0, i).joinToString("/")
                    val cachedId = getCachedFolderId(prefix)
                    if (cachedId != null) {
                        currentId = cachedId
                        currentPath = prefix
                        startIndex = i
                        break
                    }
                }
            }

            for (i in startIndex until segments.size) {
                val seg = segments[i]
                val entries = listAllEntries(currentId, forceRefresh = forceRefresh)
                // 顺手把当前目录的所有子文件夹路径全部写入缓存，后续查询同级专辑直接 0ms 命中
                for (entry in entries) {
                    if (entry.isFolder) {
                        val childPath =
                            if (currentPath == "/") "/${entry.name}"
                            else "$currentPath/${entry.name}"
                        rememberFolderPath(childPath, entry.fileId)
                    }
                }
                val match =
                    entries.firstOrNull { it.isFolder && it.name == seg }
                        ?: entries.firstOrNull {
                            it.isFolder && it.name.equals(seg, ignoreCase = true)
                        }
                        ?: throw IOException("移动云盘中未找到目录: /$seg（完整路径: $rootPath）")
                currentId = match.fileId
                currentPath =
                    if (currentPath == "/") "/${match.name}" else "$currentPath/${match.name}"
                rememberFolderPath(currentPath, currentId)
            }
            currentId
        }

    /**
     * 获取单个文件的预签名直链（内存缓存至过期前 5 分钟，并内置并发单飞去重）。
     */
    suspend fun getDownloadUrl(
        fileId: String,
        expireSec: Int = DEFAULT_EXPIRE_SEC,
        forceRefresh: Boolean = false,
    ): String =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!forceRefresh) {
                downloadUrlCache[fileId]?.let { cached ->
                    if (cached.expiresAtMs > now + URL_REFRESH_MARGIN_MS) {
                        return@withContext cached.url
                    }
                }
                inFlightDownloadUrls[fileId]?.let { existing ->
                    return@withContext existing.await()
                }
            }

            val deferred = CompletableDeferred<String>()
            if (!forceRefresh) {
                val raced = inFlightDownloadUrls.putIfAbsent(fileId, deferred)
                if (raced != null) {
                    return@withContext raced.await()
                }
            }

            try {
                val resolvedUrl =
                    if (usesPersonalNew) {
                        val (url, expiresAtMs) = personalNewWriter.getDownloadUrl(fileId)
                        downloadUrlCache[fileId] = CachedUrl(url, expiresAtMs)
                        url
                    } else {
                        val body =
                            JSONObject().apply {
                                put("fileId", fileId)
                                put("expireSec", expireSec.coerceIn(60, 86400))
                            }
                        val payload = postBusinessApi(PATH_GET_DOWNLOAD_URL, body)
                        val data =
                            payload.optJSONObject("data")
                                ?: throw IOException("getDownloadUrl 响应缺少 data 对象")
                        val url = data.optString("url").trim()
                        if (url.isEmpty() || url.equals("null", ignoreCase = true)) {
                            throw IOException("getDownloadUrl 响应缺少下载直链 url")
                        }
                        val expiresAtMs =
                            parseIsoTimestampMs(data.optString("expiration")).takeIf { it > now }
                                ?: (now + expireSec * 1000L)
                        downloadUrlCache[fileId] = CachedUrl(url, expiresAtMs)
                        url
                    }
                deferred.complete(resolvedUrl)
                resolvedUrl
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
                throw t
            } finally {
                if (!forceRefresh) {
                    inFlightDownloadUrls.remove(fileId, deferred)
                }
            }
        }

    /** 批量预取直链并写入缓存（自动跳过已有有效缓存；单批最多 100 个 fileId，最多 4 批并发）。 */
    suspend fun batchGetDownloadUrls(fileIds: List<String>): Map<String, String> =
        withContext(Dispatchers.IO) {
            if (fileIds.isEmpty()) return@withContext emptyMap()
            val result = ConcurrentHashMap<String, String>(fileIds.size)
            val now = System.currentTimeMillis()
            val uncached = ArrayList<String>()
            for (rawId in fileIds) {
                val id = rawId.trim()
                if (id.isEmpty()) continue
                val cached = downloadUrlCache[id]
                if (cached != null && cached.expiresAtMs > now + URL_REFRESH_MARGIN_MS) {
                    result[id] = cached.url
                } else {
                    uncached.add(id)
                }
            }

            val distinctUncached = uncached.distinct()
            if (distinctUncached.isEmpty()) return@withContext LinkedHashMap(result)

            if (usesPersonalNew) {
                val semaphore = Semaphore(PERSONAL_URL_CONCURRENCY)
                coroutineScope {
                    distinctUncached
                        .map { id ->
                            async {
                                semaphore.withPermit {
                                    runCatching {
                                        val (url, expiresAtMs) = personalNewWriter.getDownloadUrl(id)
                                        downloadUrlCache[id] = CachedUrl(url, expiresAtMs)
                                        result[id] = url
                                    }.onFailure {
                                        L.w(it, "personal_new getDownloadUrl prefetch failed: $id")
                                    }
                                }
                            }
                        }
                        .awaitAll()
                }
                return@withContext LinkedHashMap(result)
            }

            // open-ai-space 网关不支持并发访问（会触发 16110030），按批串行预取
            for (chunk in distinctUncached.chunked(MAX_BATCH_URL_SIZE)) {
                runCatching { fetchDownloadUrlBatch(chunk, result) }
                    .onFailure {
                        L.w(it, "Cloud139 batchGetDownloadUrls chunk failed (${chunk.size} ids)")
                    }
            }
            LinkedHashMap(result)
        }

    private suspend fun fetchDownloadUrlBatch(
        chunk: List<String>,
        out: MutableMap<String, String>,
    ) {
        val now = System.currentTimeMillis()
        val body = JSONObject().put("fileIds", JSONArray(chunk))
        val payload = postBusinessApi(PATH_BATCH_GET_DOWNLOAD_URL, body)
        val items = payload.optJSONObject("data")?.optJSONArray("items") ?: return
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optString("fileId").trim()
            val url = item.optString("url").trim()
            val errCode = item.optString("errCode")
            if (id.isEmpty() || url.isEmpty()) continue
            if (errCode.isNotEmpty() && errCode != "0000") continue
            val expiresAtMs =
                parseIsoTimestampMs(item.optString("expiration")).takeIf { it > now }
                    ?: (now + DEFAULT_EXPIRE_SEC * 1000L)
            downloadUrlCache[id] = CachedUrl(url, expiresAtMs)
            out[id] = url
        }
    }

    /** 判断某 fileId 是否已有未临期直链缓存。 */
    internal fun isDownloadUrlCached(
        fileId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val cached = downloadUrlCache[fileId] ?: return false
        return cached.expiresAtMs > nowMs + URL_REFRESH_MARGIN_MS
    }

    /** 从一组虚拟 URL 中筛出需要预取的未缓存 Cloud139 fileId（去重并保持优先级顺序）。 */
    internal fun selectUncachedFileIds(
        virtualUrls: Collection<String>,
        maxCount: Int = Int.MAX_VALUE,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String> {
        if (virtualUrls.isEmpty() || maxCount <= 0) return emptyList()
        val selected = LinkedHashSet<String>()
        for (url in virtualUrls) {
            if (selected.size >= maxCount) break
            val id = Cloud139Url.extractFileId(url) ?: continue
            if (!isDownloadUrlCached(id, nowMs)) {
                selected.add(id)
            }
        }
        return selected.toList()
    }

    /**
     * 静默批量预热一组 Cloud139 虚拟 URL 的 CDN 直链（自动去重、跳过已缓存与进行中的 ID，不抛异常）。
     *
     * @return 本次实际成功预取并写入缓存的直链数量。
     */
    suspend fun prefetchVirtualUrls(
        virtualUrls: Collection<String>,
        maxCount: Int = Int.MAX_VALUE,
    ): Int {
        if (!webDavSettings.isCloud139Authorized) return 0
        val candidates = selectUncachedFileIds(virtualUrls, maxCount)
        if (candidates.isEmpty()) return 0
        val claimed = candidates.filter { inFlightPrefetchIds.add(it) }
        if (claimed.isEmpty()) return 0
        return try {
            runCatching { batchGetDownloadUrls(claimed).size }
                .onFailure { L.w(it, "Cloud139 prefetchVirtualUrls failed (${claimed.size} ids)") }
                .getOrDefault(0)
        } finally {
            inFlightPrefetchIds.removeAll(claimed.toSet())
        }
    }

    fun invalidateDownloadUrl(fileId: String) {
        downloadUrlCache.remove(fileId)
    }

    /** 将虚拟 URL 解析为可直接 HTTP GET / Range 请求的预签名 CDN 地址。 */
    suspend fun resolveVirtualUrl(virtualUrl: String, forceRefresh: Boolean = false): String {
        val fileId =
            Cloud139Url.extractFileId(virtualUrl)
                ?: throw IOException("无效的移动云盘虚拟地址: $virtualUrl")
        return getDownloadUrl(fileId = fileId, forceRefresh = forceRefresh)
    }

    private suspend fun postBusinessApi(path: String, body: JSONObject): JSONObject =
        openAiApiSemaphore.withPermit<JSONObject> {
            var retriedAuth = false
            var busyAttempt = 0
            while (true) {
                val auth = authClient.ensureTicket(forceRefresh = retriedAuth)
                val authorized =
                    when (auth) {
                        is Cloud139AuthClient.AuthResult.Authorized -> auth
                        is Cloud139AuthClient.AuthResult.NeedsUserAuth ->
                            throw Cloud139AuthRequiredException(
                                auth.authPageUrl,
                                "中国移动云盘需要重新登录授权",
                            )
                        is Cloud139AuthClient.AuthResult.Error ->
                            throw IOException("中国移动云盘鉴权失败 (${auth.code}): ${auth.message}")
                    }

                val req =
                    Request.Builder()
                        .url(BASE_URL + path)
                        .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .header("Content-Type", "application/json; charset=utf-8")
                        .header("Accept", "application/json")
                        .header("version", API_VERSION)
                        .header("creditToken", authorized.creditToken)
                        .header("skillId", Cloud139AuthClient.SKILL_ID)
                        .header("clientId", Cloud139AuthClient.CLIENT_ID)
                        .header("strategyId", Cloud139AuthClient.STRATEGY_ID)
                        .header("clawUid", authorized.clawUid)
                        .build()

                val (httpCode, rawBody) =
                    httpClient.newCall(req).execute().use { resp ->
                        resp.code to resp.body?.string().orEmpty()
                    }

                if (httpCode == 401 && !retriedAuth) {
                    L.i("Cloud139 API returned HTTP 401 on $path, refreshing creditToken once")
                    authClient.invalidateShortTicket()
                    retriedAuth = true
                    continue
                }

                val json = runCatching { JSONObject(rawBody) }.getOrNull()
                val bizCode = json?.optString("code")?.trim().orEmpty()
                val bizMsg = json?.optString("message").orEmpty()

                if (!retriedAuth && bizCode in REFRESHABLE_BIZ_CODES) {
                    L.i("Cloud139 API returned code=$bizCode on $path, refreshing creditToken once")
                    authClient.invalidateShortTicket()
                    retriedAuth = true
                    continue
                }

                if (bizCode in RETRYABLE_BUSY_CODES && busyAttempt < BUSY_RETRY_DELAYS_MS.size) {
                    val waitMs = BUSY_RETRY_DELAYS_MS[busyAttempt++]
                    L.w(
                        "Cloud139 open-ai-space busy (code=$bizCode: $bizMsg) on $path, retry #$busyAttempt after ${waitMs}ms"
                    )
                    delay(waitMs)
                    continue
                }

                if (httpCode !in 200..299) {
                    throw IOException("移动云盘接口错误 HTTP $httpCode (code=$bizCode): $bizMsg")
                }
                if (json == null) {
                    throw IOException("移动云盘响应不是合法 JSON")
                }

                val successRaw = json.opt("success")?.toString()?.trim()?.lowercase(Locale.ROOT)
                val successOk = successRaw == null || successRaw == "true" || successRaw == "1"
                val codeOk = bizCode.isEmpty() || bizCode == "0000" || bizCode == "0"
                if (!successOk || !codeOk) {
                    if (bizCode == "16110013") {
                        throw IOException(
                            "移动云盘 AI 空间接口限制访问该目录 (code=16110013: $bizMsg)，请在设置中使用「全盘直连登录」"
                        )
                    }
                    throw IOException("移动云盘返回失败 (code=$bizCode): $bizMsg")
                }
                return@withPermit json
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }

    companion object {
        @Volatile var instance: Cloud139Client? = null

        const val BASE_URL = "https://openapi.yun.139.com/open-ai-space"
        const val PATH_FILE_LIST = "/richlifeApp/idaasV3/personalSaas/file/list"
        const val PATH_GET_DOWNLOAD_URL = "/richlifeApp/idaasV3/personalSaas/file/getDownloadUrl"
        const val PATH_BATCH_GET_DOWNLOAD_URL =
            "/richlifeApp/idaasV3/personalSaas/file/batchGetDownloadUrl"
        const val API_VERSION = "2.0.0"

        private const val DEFAULT_EXPIRE_SEC = 3600
        private const val URL_REFRESH_MARGIN_MS = 5L * 60L * 1000L
        private const val DIR_CACHE_TTL_MS = 10L * 60L * 1000L
        private const val MAX_PAGES_PER_DIR = 500
        private const val MAX_BATCH_URL_SIZE = 100
        private const val PERSONAL_URL_CONCURRENCY = 6
        private const val DIR_CACHE_FILE_NAME = "cloud139_dir_cache.bin"
        private const val DIR_CACHE_SAVE_DEBOUNCE_MS = 1500L
        private const val DIR_CACHE_MAGIC = 0x43313339 // "C139"
        private const val DIR_CACHE_VERSION = 1
        private const val MAX_DIR_CACHE_ENTRIES = 100_000
        private const val MAX_DIR_CACHE_STR_BYTES = 64 * 1024

        internal fun normalizeCloudPath(path: String): String {
            val segments = path.trim().split('/').filter { it.isNotBlank() }
            return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
        }
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        // 官方 auth.md 定义的触发自动换票并单次重试的业务错误码
        private val REFRESHABLE_BIZ_CODES =
            setOf("110044", "130090", "16110038", "01000003", "103082")

        // open-ai-space 并发锁/瞬时繁忙错误码，退避重试避免漏目录或加载失败
        private val RETRYABLE_BUSY_CODES = setOf("16110030", "140005")
        private val BUSY_RETRY_DELAYS_MS = longArrayOf(180L, 400L, 800L, 1500L)

        private val ISO_PATTERNS =
            arrayOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd HH:mm:ss",
            )

        fun parseIsoTimestampMs(raw: String?): Long {
            if (raw.isNullOrBlank()) return 0L
            val trimmed = raw.trim()
            trimmed.toLongOrNull()?.let { num ->
                return if (num > 1_000_000_000_000L) num else num * 1000L
            }
            for (pattern in ISO_PATTERNS) {
                try {
                    val sdf = SimpleDateFormat(pattern, Locale.US)
                    sdf.timeZone = TimeZone.getTimeZone("UTC")
                    val d = sdf.parse(trimmed)
                    if (d != null) return d.time
                } catch (_: Exception) {}
            }
            return 0L
        }

        /** 供 WebDavMetadataParser 等协程调用方直接解析虚拟 URL。 */
        suspend fun resolveUrlSuspend(virtualUrl: String, forceRefresh: Boolean = false): String? {
            val client = instance ?: return null
            return runCatching { client.resolveVirtualUrl(virtualUrl, forceRefresh) }
                .onFailure { L.w(it, "Failed to resolve Cloud139 URL: $virtualUrl") }
                .getOrNull()
        }

        /** 供 WebDavDataSource 等同步 IO 线程解析虚拟 URL（直接在调用线程阻塞，避免占满 Dispatchers.IO 线程池）。 */
        fun resolveUrlBlocking(virtualUrl: String, forceRefresh: Boolean = false): String? {
            val client = instance ?: return null
            return runCatching {
                    runBlocking { client.resolveVirtualUrl(virtualUrl, forceRefresh) }
                }
                .onFailure { L.w(it, "Failed to resolve Cloud139 URL (blocking): $virtualUrl") }
                .getOrNull()
        }

        fun invalidateVirtualUrl(virtualUrl: String) {
            val fileId = Cloud139Url.extractFileId(virtualUrl) ?: return
            instance?.invalidateDownloadUrl(fileId)
        }

        /** 供详情页/曲库恢复等无直接注入场景静默批量预热直链。 */
        suspend fun prefetchUrlsSuspend(
            virtualUrls: Collection<String>,
            maxCount: Int = Int.MAX_VALUE,
        ): Int {
            val client = instance ?: return 0
            return client.prefetchVirtualUrls(virtualUrls, maxCount)
        }
    }
}
