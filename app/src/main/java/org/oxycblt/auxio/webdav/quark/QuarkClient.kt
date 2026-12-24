/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * QuarkClient.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.quark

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
import java.util.Locale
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
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.settings.WebDavSettings
import timber.log.Timber as L

data class QuarkItem(
    val fid: String,
    val parentFid: String,
    val name: String,
    val isFolder: Boolean,
    val size: Long,
    val modifiedMs: Long,
)

data class QuarkAccountInfo(
    val nickname: String,
    val vipLabel: String,
    val isVip: Boolean,
    val totalCapacityBytes: Long = 0L,
    val usedCapacityBytes: Long = 0L,
)

class QuarkAuthRequiredException(message: String) : IOException(message)

/**
 * 夸克网盘 PC/Web API 直连客户端（`https://drive-pc.quark.cn`）。
 *
 * - 通过内嵌 WebView 捕获或手动粘贴的 Cookie（需含 `__puus` 或 `__pus`）进行鉴权；
 * - 全程使用官方桌面客户端 User-Agent 与 `Referer: https://pan.quark.cn/` 避免 `code=23018` 限制；
 * - 每次接口响应均检查 `Set-Cookie`，自动合并更新 `__puus` 并静默持久化，维持长效登录态；
 * - 内置下载直链缓存（TTL 12 分钟）与目录路径映射磁盘缓存，供播放、Range 探测与浏览共用。
 */
@Singleton
class QuarkClient
internal constructor(
    private val webDavSettings: WebDavSettings,
    private val dirCacheFile: File?,
    registerAsGlobal: Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        webDavSettings: WebDavSettings,
    ) : this(webDavSettings, File(context.filesDir, DIR_CACHE_FILE_NAME), registerAsGlobal = true)

    internal constructor(
        webDavSettings: WebDavSettings,
        registerAsGlobal: Boolean = false,
    ) : this(webDavSettings, null, registerAsGlobal)

    private val httpClient: OkHttpClient =
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    private data class CachedUrl(val url: String, val expiresAtMs: Long)

    private data class CachedDirEntries(val entries: List<QuarkItem>, val fetchedAtMs: Long)

    private val downloadUrlCache = ConcurrentHashMap<String, CachedUrl>()
    private val inFlightDownloadUrls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val inFlightPrefetchIds = ConcurrentHashMap.newKeySet<String>()

    private val dirPathToIdCache = ConcurrentHashMap<String, String>()
    private val dirPathLowerToIdCache = ConcurrentHashMap<String, String>()
    private val dirEntriesCache = ConcurrentHashMap<String, CachedDirEntries>()
    private val inFlightDirLists =
        ConcurrentHashMap<String, CompletableDeferred<List<QuarkItem>>>()

    private val dirCacheLock = Any()
    @Volatile private var dirCacheLoaded = false
    private val dirCacheSaveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dirCacheSaveJob: Job? = null

    private val cookieMergeLock = Any()

    init {
        if (registerAsGlobal) {
            instance = this
        }
    }

    private fun currentCookie(overrideCookie: String? = null): String {
        val raw = overrideCookie ?: webDavSettings.quarkCookie
        return normalizeCookie(raw)
            ?: throw QuarkAuthRequiredException("夸克网盘未登录或 Cookie 缺少关键凭据（__puus / __pus）")
    }

    fun buildDownloadHeaders(cookie: String = webDavSettings.quarkCookie): Map<String, String> {
        val normalized = normalizeCookie(cookie) ?: cookie.trim()
        val headers = LinkedHashMap<String, String>(4)
        headers["User-Agent"] = QUARK_PC_USER_AGENT
        headers["Referer"] = QUARK_REFERER
        if (normalized.isNotEmpty()) {
            headers["Cookie"] = normalized
        }
        return headers
    }

    private fun applyResponseCookies(resp: Response, overrideCookie: String?) {
        if (overrideCookie != null) return
        val setCookies = resp.headers("Set-Cookie")
        if (setCookies.isEmpty()) return
        synchronized(cookieMergeLock) {
            val current = webDavSettings.quarkCookie
            val merged = mergeCookieHeader(current, setCookies)
            if (merged != null) {
                webDavSettings.updateQuarkCookie(merged)
            }
        }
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
                            val normalized = QuarkUrl.normalizeRootPath(path)
                            dirPathToIdCache.putIfAbsent(normalized, id)
                            dirPathLowerToIdCache.putIfAbsent(normalized.lowercase(Locale.ROOT), id)
                        }
                    }
                }
                L.d("Loaded ${dirPathToIdCache.size} Quark directory mappings from disk")
            }.onFailure { L.w(it, "Failed to load Quark directory cache, ignoring") }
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
            }.onFailure { L.w(it, "Failed to persist Quark directory cache") }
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

    fun rememberFolderPath(path: String, folderId: String) {
        val cleanId = folderId.trim()
        if (cleanId.isEmpty()) return
        ensureDirCacheLoaded()
        val normalized = QuarkUrl.normalizeRootPath(path)
        val prev = dirPathToIdCache.put(normalized, cleanId)
        dirPathLowerToIdCache[normalized.lowercase(Locale.ROOT)] = cleanId
        if (prev != cleanId) {
            scheduleDirCacheSave()
        }
    }

    internal fun getCachedFolderId(path: String): String? {
        ensureDirCacheLoaded()
        val normalized = QuarkUrl.normalizeRootPath(path)
        if (normalized == "/") return ROOT_FID
        return dirPathToIdCache[normalized]
            ?: dirPathLowerToIdCache[normalized.lowercase(Locale.ROOT)]
    }

    fun invalidateFolderPath(path: String) {
        ensureDirCacheLoaded()
        val normalized = QuarkUrl.normalizeRootPath(path)
        val lower = normalized.lowercase(Locale.ROOT)
        var removed = dirPathToIdCache.remove(normalized)
        val removedLower = dirPathLowerToIdCache.remove(lower)
        if (removed == null && removedLower != null) {
            dirPathToIdCache.keys
                .filter { it.lowercase(Locale.ROOT) == lower }
                .forEach { k ->
                    if (dirPathToIdCache.remove(k) != null && removed == null) {
                        removed = removedLower
                    }
                }
        }
        if (removed != null || removedLower != null) {
            scheduleDirCacheSave()
        }
    }

    fun clearDirectoryCaches() {
        synchronized(dirCacheLock) {
            dirCacheSaveJob?.cancel()
            dirCacheSaveJob = null
        }
        dirPathToIdCache.clear()
        dirPathLowerToIdCache.clear()
        dirEntriesCache.clear()
        downloadUrlCache.clear()
    }

    fun invalidateDownloadUrl(fid: String) {
        downloadUrlCache.remove(fid)
    }

    suspend fun fetchAccountInfo(overrideCookie: String? = null): QuarkAccountInfo =
        withContext(Dispatchers.IO) {
            val cookie = currentCookie(overrideCookie)

            val accountJson =
                executeGetJson(
                    url = "https://pan.quark.cn/account/info?fr=pc&platform=pc",
                    cookie = cookie,
                    overrideCookie = overrideCookie,
                )
            val accountSuccess = accountJson.optBoolean("success", true)
            val accountData = accountJson.optJSONObject("data")
            if (!accountSuccess || accountData == null) {
                val msg = accountJson.optString("message").ifBlank { "夸克账号校验失败，请重新登录" }
                throw QuarkAuthRequiredException(msg)
            }
            val nickname =
                accountData.optString("nickname").trim().ifEmpty {
                    accountData.optString("mobilekps").trim().ifEmpty { "夸克用户" }
                }

            var vipLabel = "普通用户"
            var isVip = false
            var totalCap = 0L
            var usedCap = 0L
            runCatching {
                    val memberJson =
                        executeGetJson(
                            url =
                                "https://drive-pc.quark.cn/1/clouddrive/member?pr=ucpro&fr=pc&fetch_subscribe=true&_ch=home",
                            cookie = cookie,
                            overrideCookie = overrideCookie,
                        )
                    val memberData = memberJson.optJSONObject("data")
                    if (memberData != null) {
                        val memberType =
                            memberData.optString("member_type").trim().uppercase(Locale.ROOT)
                        val memberStatus = memberData.optString("member_status").trim()
                        val isVipFlag = memberData.optBoolean("is_vip", false)
                        totalCap = memberData.optLong("total_capacity", 0L)
                        usedCap = memberData.optLong("use_capacity", 0L)
                        vipLabel =
                            when {
                                memberType.contains("88VIP") -> {
                                    isVip = true
                                    "88VIP"
                                }
                                memberType.contains("SVIP") || memberType == "SUPER_VIP" -> {
                                    isVip = true
                                    "SVIP"
                                }
                                memberType.contains("VIP") || isVipFlag -> {
                                    isVip = true
                                    "VIP"
                                }
                                memberStatus.equals("VIP", ignoreCase = true) -> {
                                    isVip = true
                                    "VIP"
                                }
                                else -> "普通用户"
                            }
                    }
                }
                .onFailure { L.w(it, "Failed to query Quark member tier, falling back") }

            QuarkAccountInfo(
                nickname = nickname,
                vipLabel = vipLabel,
                isVip = isVip,
                totalCapacityBytes = totalCap,
                usedCapacityBytes = usedCap,
            )
        }

    suspend fun listAllEntries(
        folderId: String = ROOT_FID,
        forceRefresh: Boolean = false,
        overrideCookie: String? = null,
    ): List<QuarkItem> {
        val cleanFolderId = normalizeFolderId(folderId)
        val canUseCache = overrideCookie == null
        if (canUseCache && !forceRefresh) {
            val cached = dirEntriesCache[cleanFolderId]
            if (cached != null && System.currentTimeMillis() - cached.fetchedAtMs <= DIR_CACHE_TTL_MS) {
                return cached.entries
            }
        }

        val flightKey = if (overrideCookie == null) cleanFolderId else "override:$cleanFolderId"
        val existing = inFlightDirLists[flightKey]
        if (existing != null) {
            return existing.await()
        }

        val deferred = CompletableDeferred<List<QuarkItem>>()
        val race = inFlightDirLists.putIfAbsent(flightKey, deferred)
        if (race != null) {
            return race.await()
        }

        try {
            val items =
                withContext(Dispatchers.IO) {
                    val cookie = currentCookie(overrideCookie)
                    val result = ArrayList<QuarkItem>()
                    var page = 1
                    while (page <= MAX_PAGES_PER_DIR) {
                        val url =
                            "https://drive-pc.quark.cn/1/clouddrive/file/sort" +
                                "?pr=ucpro&fr=pc&pdir_fid=${encodeQuery(cleanFolderId)}" +
                                "&_page=$page&_size=$PAGE_SIZE&_fetch_total=1&_fetch_sub_dirs=0" +
                                "&_sort=file_type:asc,file_name:asc"
                        val json =
                            executeGetJson(
                                url = url,
                                cookie = cookie,
                                overrideCookie = overrideCookie,
                            )
                        val dataObj = json.optJSONObject("data")
                        val listArr = dataObj?.optJSONArray("list")
                        if (listArr == null || listArr.length() == 0) {
                            break
                        }
                        for (i in 0 until listArr.length()) {
                            val obj = listArr.optJSONObject(i) ?: continue
                            val fid = obj.optString("fid").trim()
                            val name = obj.optString("file_name").trim()
                            if (fid.isEmpty() || name.isEmpty()) continue
                            val parentFid =
                                obj.optString("pdir_fid").trim().ifEmpty { cleanFolderId }
                            val isDir = obj.optBoolean("dir", false)
                            val size = obj.optLong("size", 0L).coerceAtLeast(0L)
                            val rawTime =
                                obj.optLong("updated_at", 0L).takeIf { it > 0L }
                                    ?: obj.optLong("l_updated_at", 0L)
                            val modifiedMs =
                                if (rawTime in 1L..9_999_999_999L) rawTime * 1000L else rawTime
                            result.add(
                                QuarkItem(
                                    fid = fid,
                                    parentFid = parentFid,
                                    name = name,
                                    isFolder = isDir,
                                    size = size,
                                    modifiedMs = modifiedMs,
                                )
                            )
                        }
                        val total =
                            json.optJSONObject("metadata")?.optInt("_total", -1) ?: -1
                        if (listArr.length() < PAGE_SIZE || (total >= 0 && result.size >= total)) {
                            break
                        }
                        page++
                    }
                    result
                }

            if (canUseCache) {
                dirEntriesCache[cleanFolderId] = CachedDirEntries(items, System.currentTimeMillis())
            }
            deferred.complete(items)
            return items
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightDirLists.remove(flightKey, deferred)
        }
    }

    suspend fun resolvePathToFolderId(
        path: String,
        forceRefresh: Boolean = false,
        overrideCookie: String? = null,
    ): String {
        val normalized = QuarkUrl.normalizeRootPath(path)
        if (normalized == "/") return ROOT_FID
        if (overrideCookie == null && !forceRefresh) {
            getCachedFolderId(normalized)?.let { return it }
        }

        val segments = normalized.split('/').filter { it.isNotEmpty() }
        var currentId = ROOT_FID
        val builtPath = StringBuilder()
        for (seg in segments) {
            builtPath.append('/').append(seg)
            val partial = builtPath.toString()
            if (overrideCookie == null && !forceRefresh) {
                val cached = getCachedFolderId(partial)
                if (cached != null) {
                    currentId = cached
                    continue
                }
            }
            val entries =
                listAllEntries(
                    folderId = currentId,
                    forceRefresh = forceRefresh,
                    overrideCookie = overrideCookie,
                )
            val matched =
                entries.firstOrNull { it.isFolder && it.name == seg }
                    ?: entries.firstOrNull { it.isFolder && it.name.equals(seg, ignoreCase = true) }
                    ?: throw IOException("夸克网盘目录不存在：$partial")
            currentId = matched.fid
            if (overrideCookie == null) {
                rememberFolderPath(partial, currentId)
            }
        }
        return currentId
    }

    suspend fun testConnection(
        overrideCookie: String? = null,
        rootPath: String = "/",
    ): Pair<QuarkAccountInfo, Int> {
        val account = fetchAccountInfo(overrideCookie = overrideCookie)
        val fid =
            resolvePathToFolderId(
                path = rootPath,
                forceRefresh = true,
                overrideCookie = overrideCookie,
            )
        val entries =
            listAllEntries(
                folderId = fid,
                forceRefresh = true,
                overrideCookie = overrideCookie,
            )
        return account to entries.size
    }

    suspend fun getDownloadUrl(fid: String, forceRefresh: Boolean = false): String {
        val cleanFid = fid.trim()
        if (cleanFid.isEmpty()) throw IOException("夸克文件 fid 为空")

        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = downloadUrlCache[cleanFid]
            if (cached != null && cached.expiresAtMs - URL_REFRESH_MARGIN_MS > now) {
                return cached.url
            }
        } else {
            downloadUrlCache.remove(cleanFid)
        }

        val existing = inFlightDownloadUrls[cleanFid]
        if (existing != null) {
            return existing.await()
        }

        val deferred = CompletableDeferred<String>()
        val race = inFlightDownloadUrls.putIfAbsent(cleanFid, deferred)
        if (race != null) {
            return race.await()
        }

        try {
            val url =
                withContext(Dispatchers.IO) {
                    val map = batchGetDownloadUrlsInternal(listOf(cleanFid))
                    map[cleanFid]
                        ?: throw IOException("夸克网盘未能返回文件直链：$cleanFid")
                }
            deferred.complete(url)
            return url
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightDownloadUrls.remove(cleanFid, deferred)
        }
    }

    suspend fun batchGetDownloadUrls(fids: List<String>): Map<String, String> =
        withContext(Dispatchers.IO) {
            val distinct = fids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (distinct.isEmpty()) return@withContext emptyMap()
            val result = LinkedHashMap<String, String>(distinct.size)
            for (chunk in distinct.chunked(MAX_BATCH_URL_SIZE)) {
                runCatching { batchGetDownloadUrlsInternal(chunk) }
                    .onSuccess { result.putAll(it) }
                    .onFailure { L.w(it, "Batch Quark download URL fetch failed for ${chunk.size} items") }
            }
            result
        }

    private fun batchGetDownloadUrlsInternal(fids: List<String>): Map<String, String> {
        val cookie = currentCookie(null)
        val payload = JSONObject().put("fids", JSONArray(fids)).toString()
        val req =
            Request.Builder()
                .url("https://drive-pc.quark.cn/1/clouddrive/file/download?pr=ucpro&fr=pc")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", QUARK_PC_USER_AGENT)
                .header("Referer", QUARK_REFERER)
                .header("Origin", QUARK_ORIGIN)
                .header("Cookie", cookie)
                .header("Accept", "application/json, text/plain, */*")
                .build()

        httpClient.newCall(req).execute().use { resp ->
            applyResponseCookies(resp, null)
            val bodyStr = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(bodyStr) }.getOrNull()
            val bizCode = json?.optInt("code", -1) ?: -1
            val msg = json?.optString("message").orEmpty()

            if (resp.code == 401 || resp.code == 403 || bizCode == 31001 || bizCode == 31002) {
                throw QuarkAuthRequiredException("夸克登录态已过期，请重新登录 (${msg.ifBlank { resp.code.toString() }})")
            }
            if (bizCode == 23018) {
                throw IOException("夸克接口限制单文件直链获取 (code=23018: $msg)")
            }
            if (!resp.isSuccessful || json == null) {
                throw IOException("夸克获取下载直链失败 HTTP ${resp.code} (code=$bizCode): $msg")
            }
            if (bizCode != 0 && json.optInt("status", 200) != 200) {
                throw IOException("夸克获取下载直链失败 (code=$bizCode): $msg")
            }

            val arr = json.optJSONArray("data") ?: return emptyMap()
            val expiresAt = System.currentTimeMillis() + DEFAULT_URL_TTL_MS
            val out = LinkedHashMap<String, String>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val fid = obj.optString("fid").trim()
                val downloadUrl = obj.optString("download_url").trim()
                if (fid.isNotEmpty() && downloadUrl.isNotEmpty()) {
                    downloadUrlCache[fid] = CachedUrl(downloadUrl, expiresAt)
                    out[fid] = downloadUrl
                }
            }
            return out
        }
    }

    suspend fun resolveVirtualUrl(virtualUrl: String, forceRefresh: Boolean = false): String {
        val fid =
            QuarkUrl.extractFileId(virtualUrl)
                ?: throw IOException("无法解析夸克虚拟地址 fid: $virtualUrl")
        return getDownloadUrl(fid, forceRefresh = forceRefresh)
    }

    suspend fun prefetchVirtualUrls(
        virtualUrls: Collection<String>,
        maxCount: Int = Int.MAX_VALUE,
    ): Int {
        if (virtualUrls.isEmpty() || maxCount <= 0) return 0
        val now = System.currentTimeMillis()
        val pendingIds =
            virtualUrls
                .asSequence()
                .mapNotNull { QuarkUrl.extractFileId(it) }
                .distinct()
                .filter { fid ->
                    val cached = downloadUrlCache[fid]
                    cached == null || cached.expiresAtMs - URL_REFRESH_MARGIN_MS <= now
                }
                .filter { inFlightPrefetchIds.add(it) }
                .take(maxCount)
                .toList()
        if (pendingIds.isEmpty()) return 0

        return try {
            val batches = pendingIds.chunked(MAX_BATCH_URL_SIZE)
            val semaphore = Semaphore(PREFETCH_CONCURRENCY)
            coroutineScope {
                batches
                    .map { batch ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                batchGetDownloadUrls(batch).size
                            }
                        }
                    }
                    .awaitAll()
                    .sum()
            }
        } finally {
            inFlightPrefetchIds.removeAll(pendingIds.toSet())
        }
    }

    private fun executeGetJson(
        url: String,
        cookie: String,
        overrideCookie: String?,
    ): JSONObject {
        val req =
            Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", QUARK_PC_USER_AGENT)
                .header("Referer", QUARK_REFERER)
                .header("Origin", QUARK_ORIGIN)
                .header("Cookie", cookie)
                .header("Accept", "application/json, text/plain, */*")
                .build()

        httpClient.newCall(req).execute().use { resp ->
            applyResponseCookies(resp, overrideCookie)
            val bodyStr = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(bodyStr) }.getOrNull()
            val bizCode = json?.optInt("code", 0) ?: 0
            val msg = json?.optString("message").orEmpty()

            if (resp.code == 401 || resp.code == 403 || bizCode == 31001 || bizCode == 31002) {
                throw QuarkAuthRequiredException(
                    "夸克登录凭据失效，请重新登录 (${msg.ifBlank { resp.code.toString() }})"
                )
            }
            if (!resp.isSuccessful || json == null) {
                throw IOException("夸克接口请求失败 HTTP ${resp.code}: $msg")
            }
            if (bizCode != 0 && bizCode != 200) {
                throw IOException("夸克接口返回错误 (code=$bizCode): $msg")
            }
            return json
        }
    }

    private fun normalizeFolderId(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty() || trimmed == "/") ROOT_FID else trimmed
    }

    private fun encodeQuery(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        @Volatile var instance: QuarkClient? = null

        const val ROOT_FID = "0"
        const val QUARK_REFERER = "https://pan.quark.cn/"
        const val QUARK_ORIGIN = "https://pan.quark.cn"
        const val QUARK_PC_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch"

        private const val PAGE_SIZE = 100
        private const val MAX_PAGES_PER_DIR = 200
        private const val MAX_BATCH_URL_SIZE = 50
        private const val PREFETCH_CONCURRENCY = 4
        private const val DIR_CACHE_TTL_MS = 60L * 1000L
        private const val DEFAULT_URL_TTL_MS = 12L * 60L * 1000L
        private const val URL_REFRESH_MARGIN_MS = 2L * 60L * 1000L
        private const val DIR_CACHE_FILE_NAME = "quark_dir_cache.bin"
        private const val DIR_CACHE_SAVE_DEBOUNCE_MS = 1500L
        private const val DIR_CACHE_MAGIC = 0x51524B31 // "QRK1"
        private const val DIR_CACHE_VERSION = 1
        private const val MAX_DIR_CACHE_ENTRIES = 100_000
        private const val MAX_DIR_CACHE_STR_BYTES = 64 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * 规范化夸克 Cookie：去除 `Cookie:` 前缀和换行，按 key 去重整理；
         * 必须至少包含非空 `__puus` 或 `__pus` 才视为有效夸克登录态。
         */
        fun normalizeCookie(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var cleaned = raw.trim().replace("\r", " ").replace("\n", "; ")
            if (cleaned.startsWith("cookie:", ignoreCase = true)) {
                cleaned = cleaned.substring(7).trim()
            }
            val map = LinkedHashMap<String, String>()
            for (part in cleaned.split(';')) {
                val seg = part.trim()
                if (seg.isEmpty()) continue
                val eq = seg.indexOf('=')
                if (eq <= 0) continue
                val name = seg.substring(0, eq).trim()
                val value = seg.substring(eq + 1).trim()
                if (name.isEmpty() || value.isEmpty()) continue
                map[name] = value
            }
            val hasPuus = !map["__puus"].isNullOrBlank()
            val hasPus = !map["__pus"].isNullOrBlank()
            if (!hasPuus && !hasPus) return null
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /**
         * 将服务端响应头 `Set-Cookie` 合并回现有 Cookie 字符串。
         * 若任一字段发生实际新增或变更，返回合并后的新 Cookie；若无变化返回 `null`。
         */
        fun mergeCookieHeader(
            existingCookie: String,
            setCookieHeaders: List<String>,
        ): String? {
            if (setCookieHeaders.isEmpty()) return null
            val map = LinkedHashMap<String, String>()
            for (part in existingCookie.split(';')) {
                val seg = part.trim()
                val eq = seg.indexOf('=')
                if (eq <= 0) continue
                val k = seg.substring(0, eq).trim()
                val v = seg.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    map[k] = v
                }
            }
            var changed = false
            for (header in setCookieHeaders) {
                val firstPair = header.substringBefore(';').trim()
                val eq = firstPair.indexOf('=')
                if (eq <= 0) continue
                val k = firstPair.substring(0, eq).trim()
                val v = firstPair.substring(eq + 1).trim()
                if (k.isEmpty() || v.isEmpty()) continue
                if (map[k] != v) {
                    map[k] = v
                    changed = true
                }
            }
            if (!changed) return null
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        suspend fun resolveUrlSuspend(virtualUrl: String, forceRefresh: Boolean = false): String? {
            val client = instance ?: return null
            return runCatching { client.resolveVirtualUrl(virtualUrl, forceRefresh) }
                .onFailure { L.w(it, "Failed to resolve Quark URL: $virtualUrl") }
                .getOrNull()
        }

        fun resolveUrlBlocking(virtualUrl: String, forceRefresh: Boolean = false): String? {
            val client = instance ?: return null
            return runCatching { runBlocking { client.resolveVirtualUrl(virtualUrl, forceRefresh) } }
                .onFailure { L.w(it, "Failed to resolve Quark URL (blocking): $virtualUrl") }
                .getOrNull()
        }

        fun invalidateVirtualUrl(virtualUrl: String) {
            val fid = QuarkUrl.extractFileId(virtualUrl) ?: return
            instance?.invalidateDownloadUrl(fid)
        }

        suspend fun prefetchUrlsSuspend(
            virtualUrls: Collection<String>,
            maxCount: Int = Int.MAX_VALUE,
        ): Int {
            val client = instance ?: return 0
            return client.prefetchVirtualUrls(virtualUrls, maxCount)
        }

        fun currentDownloadHeaders(): Map<String, String> =
            instance?.buildDownloadHeaders()
                ?: mapOf(
                    "User-Agent" to QUARK_PC_USER_AGENT,
                    "Referer" to QUARK_REFERER,
                )
    }
}
