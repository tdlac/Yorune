/*
 * Copyright (c) 2026 Auxio Project
 * Cloud139PersonalNewWriter.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import android.util.Base64
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.settings.WebDavSettings
import timber.log.Timber as L

/**
 * 仅在「移动云盘直连模式 + 用户选择回写同步盘 dlsite.json / cover.jpg」时按需使用的个人云写入器。
 *
 * 使用网页版 `authorization` Cookie（`personal_new` 协议，`https://personal-kd-njs.yun.139.com/hcy`），
 * 解决官方 Skill 开放接口禁止往 `AI空间` 专属目录以外写入（返回 16110013）的限制。
 *
 * 使用 AList / WebDAV 模式时永远不会触发此类。
 */
@Singleton
class Cloud139PersonalNewWriter
@Inject
constructor(
    private val webDavSettings: WebDavSettings,
) {
    enum class UploadResult {
        OK,
        AUTH_EXPIRED,
        UNREACHABLE,
        REJECTED,
    }

    private val client =
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

    private val mutex = Mutex()
    private val random = SecureRandom()

    /**
     * 在指定个人云目录 [parentFolderId] 下写入或原地替换文件（如 `dlsite.json`、`cover.jpg`）。
     *
     * 流程：
     * 1. 校验并按需续期 `authorization`（距离过期不足 15 天自动调 `authTokenRefresh.do`）。
     * 2. 查询/复用个人云网关地址（`qryRoutePolicy`）。
     * 3. 列出目标目录找到同名旧文件 ID（若存在先移入回收站，再上传新文件，避免云端生成 `(1)` 冲突副本）。
     * 4. 调用 `/file/create` 申请 EOS 单分片上传地址，如非秒传则 HTTP PUT 上传字节，再调用 `/file/complete` 提交。
     */
    suspend fun uploadOrReplaceFile(
        parentFolderId: String,
        fileName: String,
        bytes: ByteArray,
        contentType: String = "application/octet-stream",
    ): UploadResult =
        withContext(Dispatchers.IO) {
            val authToken =
                ensureFreshAuthorization()
                    ?: return@withContext UploadResult.AUTH_EXPIRED

            val host =
                try {
                    ensurePersonalHost(authToken)
                } catch (e: AuthExpiredException) {
                    webDavSettings.clearCloud139WriteCredential()
                    return@withContext UploadResult.AUTH_EXPIRED
                } catch (e: IOException) {
                    return@withContext classifyIoError(e)
                }

            try {
                // 1. 查找同名旧文件，若存在先移入回收站以实现原地覆盖
                val existingId = findFileIdInFolder(host, authToken, parentFolderId, fileName)
                if (existingId != null) {
                    trashFile(host, authToken, existingId)
                }

                // 2. 创建上传任务（单分片）
                val sha256 = sha256Hex(bytes)
                val createBody =
                    JSONObject().apply {
                        put("parentFileId", parentFolderId)
                        put("name", fileName)
                        put("type", "file")
                        put("size", bytes.size)
                        put("fileRenameMode", "force_rename")
                        put("contentHash", sha256)
                        put("contentHashAlgorithm", "SHA256")
                        put(
                            "partInfos",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("partNumber", 1)
                                    put("partSize", bytes.size.coerceAtLeast(1))
                                }
                            ),
                        )
                    }

                val createResp = personalPost(host, "/file/create", authToken, createBody)
                val data =
                    createResp.optJSONObject("data")
                        ?: return@withContext UploadResult.REJECTED

                // 秒传命中时无需再 PUT 分片与 complete
                if (data.optBoolean("rapidUpload", false) || data.optBoolean("exist", false)) {
                    return@withContext UploadResult.OK
                }

                val fileId = data.optString("fileId").trim()
                val uploadId = data.optString("uploadId").trim()
                val partInfos = data.optJSONArray("partInfos")
                val uploadUrl =
                    partInfos?.optJSONObject(0)?.optString("uploadUrl")?.trim().orEmpty()

                if (fileId.isEmpty() || uploadId.isEmpty() || uploadUrl.isEmpty()) {
                    L.w("personal_new /file/create missing upload metadata: $createResp")
                    return@withContext UploadResult.REJECTED
                }

                // 3. PUT 字节到 EOS 预签名上传地址（不携带移动云盘 Authorization 头）
                val putReq =
                    Request.Builder()
                        .url(uploadUrl)
                        .put(bytes.toRequestBody(contentType.toMediaType()))
                        .build()
                client.newCall(putReq).execute().use { putResp ->
                    if (!putResp.isSuccessful) {
                        L.w("EOS PUT failed for $fileName: HTTP ${putResp.code}")
                        return@withContext UploadResult.REJECTED
                    }
                }

                // 4. 提交完成上传
                val completeBody =
                    JSONObject().apply {
                        put("fileId", fileId)
                        put("uploadId", uploadId)
                        put("contentHash", sha256)
                        put("contentHashAlgorithm", "SHA256")
                    }
                personalPost(host, "/file/complete", authToken, completeBody)
                UploadResult.OK
            } catch (e: AuthExpiredException) {
                L.w(e, "Cloud139 personal_new auth expired during upload of $fileName")
                webDavSettings.clearCloud139WriteCredential()
                UploadResult.AUTH_EXPIRED
            } catch (e: IOException) {
                L.w(e, "Cloud139 personal_new upload failed for $fileName")
                classifyIoError(e)
            } catch (e: Exception) {
                L.w(e, "Unexpected error in Cloud139 personal_new upload for $fileName")
                UploadResult.REJECTED
            }
        }

    private suspend fun findFileIdInFolder(
        host: String,
        authToken: String,
        parentFolderId: String,
        fileName: String,
    ): String? {
        var cursor = ""
        val seen = HashSet<String>()
        var pages = 0
        while (pages < 100) {
            val body =
                JSONObject().apply {
                    put("parentFileId", parentFolderId)
                    put("orderBy", "updated_at")
                    put("orderDirection", "DESC")
                    put(
                        "pageInfo",
                        JSONObject().apply {
                            put("pageCursor", cursor)
                            put("pageSize", 100)
                        },
                    )
                }
            val resp = personalPost(host, "/file/list", authToken, body)
            val data = resp.optJSONObject("data") ?: return null
            val items = data.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                if (item.optString("type") == "folder") continue
                if (item.optString("name") == fileName) {
                    return item.optString("fileId").takeIf { it.isNotBlank() }
                }
            }
            val next = data.optString("nextPageCursor").trim()
            if (next.isEmpty() || !seen.add(next)) break
            cursor = next
            pages++
        }
        return null
    }

    private fun trashFile(host: String, authToken: String, fileId: String) {
        val body = JSONObject().put("fileIds", JSONArray().put(fileId))
        personalPost(host, "/recyclebin/batchTrash", authToken, body)
    }

    private suspend fun ensureFreshAuthorization(): String? =
        mutex.withLock {
            val raw = normalizeAuthorizationCookie(webDavSettings.cloud139WriteAuthorization)
                ?: return@withLock null
            val decoded =
                runCatching { String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8) }
                    .getOrNull() ?: return@withLock raw
            val splits = decoded.split(":")
            if (splits.size < 3) return@withLock raw
            val account = splits[1]
            val tokenParts = splits[2].split("|")
            if (tokenParts.size < 4) return@withLock raw
            val expireMs = tokenParts[3].toLongOrNull() ?: return@withLock raw
            val remainingMs = expireMs - System.currentTimeMillis()
            if (remainingMs > 15L * 24L * 3600L * 1000L) {
                return@withLock raw
            }
            if (remainingMs < 0L) {
                webDavSettings.clearCloud139WriteCredential()
                return@withLock null
            }
            // 有效期不足 15 天时尝试自动续期
            val xml =
                "<root><token>${splits[2]}</token><account>$account</account><clienttype>656</clienttype></root>"
            val req =
                Request.Builder()
                    .url(TOKEN_REFRESH_URL)
                    .post(xml.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                    .build()
            runCatching {
                client.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    val retCode = Regex("<return>(.*?)</return>").find(text)?.groupValues?.get(1)
                    val newToken = Regex("<token>(.*?)</token>").find(text)?.groupValues?.get(1)
                    if (retCode == "0" && !newToken.isNullOrBlank()) {
                        val rebuilt = "${splits[0]}:$account:$newToken"
                        val encoded =
                            Base64.encodeToString(rebuilt.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                        webDavSettings.saveCloud139WriteCredential(
                            encoded,
                            webDavSettings.cloud139PersonalHost,
                        )
                        return@withLock encoded
                    }
                }
            }.onFailure { L.w(it, "Cloud139 personal_new token refresh failed, continuing with current token") }
            raw
        }

    private suspend fun ensurePersonalHost(authToken: String): String =
        mutex.withLock {
            val cached = webDavSettings.cloud139PersonalHost.trim().trimEnd('/')
            if (cached.startsWith("https://")) return@withLock cached

            val account = extractAccount(authToken) ?: return@withLock DEFAULT_PERSONAL_HOST
            val body =
                JSONObject().apply {
                    put(
                        "userInfo",
                        JSONObject().apply {
                            put("userType", 1)
                            put("accountType", 1)
                            put("accountName", account)
                        },
                    )
                    put("modAddrType", 1)
                }
            val resp = signedPost(ROUTE_POLICY_URL, authToken, body, isPersonalHost = false)
            val list = resp.optJSONObject("data")?.optJSONArray("routePolicyList")
            var resolved = DEFAULT_PERSONAL_HOST
            if (list != null) {
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    if (item.optString("modName") == "personal") {
                        val url = item.optString("httpsUrl").trim().trimEnd('/')
                        if (url.startsWith("https://")) {
                            resolved = url
                            break
                        }
                    }
                }
            }
            webDavSettings.saveCloud139WriteCredential(authToken, resolved)
            resolved
        }

    private fun personalPost(
        host: String,
        pathname: String,
        authToken: String,
        body: JSONObject,
    ): JSONObject = signedPost(host.trimEnd('/') + pathname, authToken, body, isPersonalHost = true)

    private fun signedPost(
        url: String,
        authToken: String,
        body: JSONObject,
        isPersonalHost: Boolean,
    ): JSONObject {
        val bodyStr = body.toString()
        val ts = makeCnTimestamp()
        val randStr = randomAlphaNum(16)
        val sign = calSign(bodyStr, ts, randStr)

        val builder =
            Request.Builder()
                .url(url)
                .post(bodyStr.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json, text/plain, */*")
                .header("Authorization", "Basic $authToken")
                .header("CMS-DEVICE", "default")
                .header("mcloud-channel", "1000101")
                .header("mcloud-client", "10701")
                .header("mcloud-sign", "$ts,$randStr,$sign")
                .header("mcloud-version", "7.14.0")
                .header("Origin", "https://yun.139.com")
                .header("Referer", "https://yun.139.com/w/")
                .header("x-DeviceInfo", "||9|7.14.0|chrome|120.0.0.0|||windows 10||zh-CN|||")
                .header("x-huawei-channelSrc", "10000034")
                .header("x-inner-ntwk", "2")
                .header("x-m4c-caller", "PC")
                .header("x-m4c-src", "10002")
                .header("x-SvcType", "1")

        if (isPersonalHost) {
            builder
                .header("Caller", "web")
                .header("Mcloud-Route", "001")
                .header("X-Yun-Api-Version", "v1")
                .header("X-Yun-App-Channel", "10000034")
                .header("X-Yun-Channel-Source", "10000034")
                .header(
                    "X-Yun-Client-Info",
                    "||13|7.14.0|chrome|120.0.0.0|||windows 10||zh-CN|||dW5kZWZpbmVk||",
                )
                .header("X-Yun-Module-Type", "100")
                .header("X-Yun-Svc-Type", "1")
        } else {
            builder.header("Inner-Hcy-Router-Https", "1")
        }

        client.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw AuthExpiredException("HTTP ${resp.code}")
            }
            val json =
                runCatching { JSONObject(raw) }.getOrNull()
                    ?: throw IOException("Non-JSON response (HTTP ${resp.code})")
            val code = json.optString("code")
            val message = json.optString("message")
            if (!json.optBoolean("success", false)) {
                if (code in AUTH_ERROR_CODES || message.contains("token", ignoreCase = true) || message.contains("认证")) {
                    throw AuthExpiredException("code=$code, msg=$message")
                }
                throw IOException("personal_new error code=$code: $message")
            }
            return json
        }
    }

    private fun extractAccount(authToken: String): String? =
        runCatching {
            val decoded = String(Base64.decode(authToken, Base64.DEFAULT), Charsets.UTF_8)
            decoded.split(":").getOrNull(1)?.takeIf { it.isNotBlank() }
        }.getOrNull()

    private fun makeCnTimestamp(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        return sdf.format(Date())
    }

    private fun randomAlphaNum(len: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        return buildString(len) { repeat(len) { append(chars[random.nextInt(chars.length)]) } }
    }

    private fun encodeURIComponent(str: String): String =
        URLEncoder.encode(str, "UTF-8")
            .replace("+", "%20")
            .replace("%21", "!")
            .replace("%27", "'")
            .replace("%28", "(")
            .replace("%29", ")")
            .replace("%2A", "*")

    private fun calSign(body: String, ts: String, randStr: String): String {
        val sortedChars = encodeURIComponent(body).toCharArray().apply { sort() }
        val sortedB64 =
            Base64.encodeToString(String(sortedChars).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val combined = md5Hex(sortedB64) + md5Hex("$ts:$randStr")
        return md5Hex(combined).uppercase(Locale.ROOT)
    }

    private fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun classifyIoError(e: IOException): UploadResult =
        if (
            e is ConnectException ||
                e is UnknownHostException ||
                e is SocketTimeoutException ||
                e is InterruptedIOException
        ) {
            UploadResult.UNREACHABLE
        } else {
            UploadResult.REJECTED
        }

    private class AuthExpiredException(message: String) : IOException(message)

    companion object {
        private const val DEFAULT_PERSONAL_HOST = "https://personal-kd-njs.yun.139.com/hcy"
        private const val ROUTE_POLICY_URL =
            "https://user-njs.yun.139.com/user/route/qryRoutePolicy"
        private const val TOKEN_REFRESH_URL =
            "https://aas.caiyun.feixin.10086.cn:443/tellin/authTokenRefresh.do"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val AUTH_ERROR_CODES = setOf("401", "01000003", "110044", "130090", "9001")

        /**
         * 规范化用户粘贴的 `authorization` 或 WebView `CookieManager.getCookie(...)` 字符串，
         * 统一提取去掉 `Basic ` 前缀后的纯 Token；无法识别时返回 null。
         */
        fun normalizeAuthorizationCookie(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var candidate = raw.trim()

            // 如果传入的是整段 Cookie 字符串（如 "a=1; authorization=Basic xxx; b=2"），先抽出 authorization 值
            if (candidate.contains("authorization=", ignoreCase = true)) {
                val match =
                    Regex("""(?i)(?:^|;\s*)authorization=([^;]+)""").find(candidate)
                if (match != null) {
                    candidate = match.groupValues[1].trim()
                }
            }

            candidate = runCatching { URLDecoder.decode(candidate, "UTF-8") }.getOrDefault(candidate).trim()
            candidate = candidate.trim('"', '\'')
            if (candidate.startsWith("Basic ", ignoreCase = true)) {
                candidate = candidate.substring(6).trim()
            }
            if (candidate.length < 16 || candidate.any { it.isWhitespace() }) {
                return null
            }
            return candidate
        }
    }
}
