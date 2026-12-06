/*
 * Copyright (c) 2026 Auxio Project
 * Cloud139Client.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
@Inject
constructor(
    private val webDavSettings: WebDavSettings,
) {
    private val httpClient: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    val authClient: Cloud139AuthClient = Cloud139AuthClient(webDavSettings, httpClient)

    private data class CachedUrl(val url: String, val expiresAtMs: Long)

    private val downloadUrlCache = ConcurrentHashMap<String, CachedUrl>()

    init {
        instance = this
    }

    /** 发起授权或检查授权完成状态（供设置页按钮直接调用）。 */
    suspend fun loginOrCheckAuth(forcedAuth: Boolean = false): Cloud139AuthClient.AuthResult =
        authClient.ensureTicket(forceRefresh = true, forcedAuth = forcedAuth)

    /** 退出并解绑当前账号。 */
    suspend fun logout(): Boolean {
        downloadUrlCache.clear()
        return authClient.unbindAndLogout()
    }

    /** 分页列出单个目录的直接子项（pageSize 范围 10~100）。 */
    suspend fun listDirectory(
        parentFileId: String = "/",
        pageSize: Int = 100,
        pageCursor: String? = null,
    ): Cloud139ListPage =
        withContext(Dispatchers.IO) {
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

    /** 拉取指定目录的全部分页子项（内置循环游标保护）。 */
    suspend fun listAllEntries(parentFileId: String = "/"): List<Cloud139Item> =
        withContext(Dispatchers.IO) {
            val all = ArrayList<Cloud139Item>()
            var cursor: String? = null
            val seenCursors = HashSet<String>()
            var pages = 0
            while (pages < MAX_PAGES_PER_DIR) {
                val page = listDirectory(parentFileId, 100, cursor)
                all.addAll(page.items)
                pages++
                val next = page.nextPageCursor
                if (next.isNullOrBlank() || !seenCursors.add(next)) {
                    break
                }
                cursor = next
            }
            all
        }

    /**
     * 将用户配置的云盘根路径（如 `/`、`/Music`、`/音频/同人`）解析为目录 `fileId`。
     */
    suspend fun resolvePathToFolderId(rootPath: String): String =
        withContext(Dispatchers.IO) {
            val segments = rootPath.trim().split('/').filter { it.isNotBlank() }
            if (segments.isEmpty()) return@withContext "/"
            var currentId = "/"
            for (seg in segments) {
                val entries = listAllEntries(currentId)
                val match =
                    entries.firstOrNull { it.isFolder && it.name == seg }
                        ?: entries.firstOrNull {
                            it.isFolder && it.name.equals(seg, ignoreCase = true)
                        }
                        ?: throw IOException("移动云盘中未找到目录: /$seg（完整路径: $rootPath）")
                currentId = match.fileId
            }
            currentId
        }

    /**
     * 获取单个文件的预签名直链（默认有效期 1 小时，内存缓存至过期前 5 分钟）。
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
            }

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
            if (url.isEmpty()) {
                throw IOException("getDownloadUrl 响应缺少下载直链 url")
            }
            val expiresAtMs =
                parseIsoTimestampMs(data.optString("expiration")).takeIf { it > now }
                    ?: (now + expireSec * 1000L)
            downloadUrlCache[fileId] = CachedUrl(url, expiresAtMs)
            url
        }

    /** 批量预取直链并写入缓存（单批最多 100 个 fileId）。 */
    suspend fun batchGetDownloadUrls(fileIds: List<String>): Map<String, String> =
        withContext(Dispatchers.IO) {
            if (fileIds.isEmpty()) return@withContext emptyMap()
            val result = LinkedHashMap<String, String>(fileIds.size)
            val now = System.currentTimeMillis()
            for (chunk in fileIds.distinct().chunked(100)) {
                val body = JSONObject().put("fileIds", JSONArray(chunk))
                val payload = postBusinessApi(PATH_BATCH_GET_DOWNLOAD_URL, body)
                val items = payload.optJSONObject("data")?.optJSONArray("items") ?: continue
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
                    result[id] = url
                }
            }
            result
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

    private suspend fun postBusinessApi(path: String, body: JSONObject): JSONObject {
        var retried = false
        while (true) {
            val auth = authClient.ensureTicket(forceRefresh = retried)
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

            if (httpCode == 401 && !retried) {
                L.i("Cloud139 API returned HTTP 401 on $path, refreshing creditToken once")
                authClient.invalidateShortTicket()
                retried = true
                continue
            }

            val json = runCatching { JSONObject(rawBody) }.getOrNull()
            val bizCode = json?.optString("code")?.trim().orEmpty()
            val bizMsg = json?.optString("message").orEmpty()

            if (!retried && bizCode in REFRESHABLE_BIZ_CODES) {
                L.i("Cloud139 API returned code=$bizCode on $path, refreshing creditToken once")
                authClient.invalidateShortTicket()
                retried = true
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
                throw IOException("移动云盘返回失败 (code=$bizCode): $bizMsg")
            }
            return json
        }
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
        private const val MAX_PAGES_PER_DIR = 500
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        // 官方 auth.md 定义的触发自动换票并单次重试的业务错误码
        private val REFRESHABLE_BIZ_CODES =
            setOf("110044", "130090", "16110038", "01000003", "103082")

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

        /** 供 WebDavDataSource / WebDavCoverCache 等同步 IO 线程解析虚拟 URL。 */
        fun resolveUrlBlocking(virtualUrl: String, forceRefresh: Boolean = false): String? {
            val client = instance ?: return null
            return runCatching {
                    runBlocking(Dispatchers.IO) { client.resolveVirtualUrl(virtualUrl, forceRefresh) }
                }
                .onFailure { L.w(it, "Failed to resolve Cloud139 URL (blocking): $virtualUrl") }
                .getOrNull()
        }

        fun invalidateVirtualUrl(virtualUrl: String) {
            val fileId = Cloud139Url.extractFileId(virtualUrl) ?: return
            instance?.invalidateDownloadUrl(fileId)
        }
    }
}
