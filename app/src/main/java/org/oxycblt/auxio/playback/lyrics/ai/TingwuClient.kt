/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * TingwuClient.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ai

import android.util.Base64
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber as L

class TingwuAuthExpiredException(message: String) : RuntimeException(message)

class TingwuStalledException(message: String, val transId: String) : RuntimeException(message)

class TingwuSilentException(message: String) : RuntimeException(message)

/**
 * 通义听悟网页端内部 API 客户端（纯 Kotlin + OkHttp 移植自 `otome/tingwu/client.py`）。
 *
 * 完整流程：
 * Cookie 鉴权 → `generatePutLink` 取 STS → 纯 Kotlin OSS STS V1 直传/分片上传 → `syncPutLink` 启动转录
 * → 轮询 `getTransList` + `getTransResult`（支持排队卡死自动清理重传、纯音乐无声提前退出）
 * → [TingwuSrtBuilder.resultToSrt] 生成智能断句 SRT → 可选清理云端记录。
 */
@Singleton
class TingwuClient @Inject constructor(private val settings: SubtitleAiSettings) {

    data class PutLinkInfo(
        val transId: String,
        val putLink: String,
        val getLink: String,
        val fileSize: Long,
        val accessKeyId: String,
        val accessKeySecret: String,
        val securityToken: String,
        val endpoint: String,
        val bucket: String,
        val fileKey: String,
    )

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val xmlMediaType = "application/xml; charset=utf-8".toMediaType()

    private fun buildApiClient(): OkHttpClient {
        val savedCookies = settings.loadTingwuCookies()
        val cookieJar =
            object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit

                override fun loadForRequest(url: HttpUrl): List<Cookie> {
                    if (!url.isHttps) return emptyList()
                    val host = url.host.lowercase(Locale.ROOT)
                    // 严格仅向 tingwu.aliyun.com 发送听悟 Cookie，杜绝向其他 *.aliyun.com 子域外泄
                    if (host != TINGWU_API_HOST) return emptyList()
                    return savedCookies.mapNotNull { entry ->
                        runCatching {
                            Cookie.Builder()
                                .name(entry.name)
                                .value(entry.value)
                                .hostOnlyDomain(TINGWU_API_HOST)
                                .path(entry.path.ifBlank { "/" })
                                .secure()
                                .build()
                        }
                            .getOrNull()
                    }
                }
            }
        return OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val ossClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .build()
    }

    private fun traceHeaders(reqBuilder: Request.Builder): Request.Builder {
        val trace = UUID.randomUUID().toString().replace("-", "")
        val ua = settings.tingwuUserAgent.ifBlank { DEFAULT_UA }
        return reqBuilder
            .header("Accept", "application/json, text/plain, */*")
            .header("User-Agent", ua)
            .header("x-b3-traceid", trace)
            .header("x-b3-spanid", trace.take(16))
            .header("x-b3-sampled", "1")
            .header("x-tw-canary", "")
            .header("Referer", "https://tingwu.aliyun.com/home")
    }

    private fun requestJson(
        client: OkHttpClient,
        method: String,
        path: String,
        body: JSONObject? = null,
        query: Map<String, String> = emptyMap(),
    ): JSONObject {
        val urlBuilder = "$BASE_URL$path".toHttpUrl().newBuilder()
        for ((k, v) in query) {
            urlBuilder.addQueryParameter(k, v)
        }
        val reqBuilder = traceHeaders(Request.Builder().url(urlBuilder.build()))
        if (method.equals("POST", ignoreCase = true)) {
            reqBuilder.post((body?.toString() ?: "{}").toRequestBody(jsonMediaType))
        } else {
            reqBuilder.get()
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            val code = resp.code
            val text = resp.body?.string().orEmpty()
            if (code == 401 || code == 403) {
                throw TingwuAuthExpiredException("听悟登录态已失效（HTTP $code），请重新登录通义听悟")
            }
            if (!resp.isSuccessful) {
                throw IOException("听悟接口返回异常（HTTP $code）")
            }
            val obj =
                runCatching { JSONObject(text) }
                    .getOrElse { throw IOException("听悟接口返回非 JSON：${text.take(160)}") }
            val apiCode = obj.optString("code", "")
            if (apiCode.isNotEmpty() && apiCode != "0" && apiCode != "200") {
                val msg = obj.optString("message").ifBlank { obj.optString("msg") }
                if (apiCode.contains("NotLogin", ignoreCase = true) ||
                    msg.contains("登录", ignoreCase = true)
                ) {
                    throw TingwuAuthExpiredException("听悟登录态已失效，请重新登录通义听悟")
                }
                throw RuntimeException("听悟接口错误 [$apiCode]：$msg")
            }
            return obj.optJSONObject("data") ?: obj
        }
    }

    /** 校验当前 Cookie 是否有效，返回 `(有效, 提示信息)`。 */
    fun checkAuth(): Pair<Boolean, String> {
        if (!settings.isTingwuLoggedIn) {
            return false to "尚未登录通义听悟"
        }
        return try {
            val client = buildApiClient()
            val info = requestJson(client, "GET", "/account/v2/user/info", query = mapOf("c" to "web"))
            val nick =
                info.optString("nickName")
                    .ifBlank { info.optString("userName") }
                    .ifBlank { info.optString("displayName") }
                    .ifBlank { "已登录" }
            true to nick
        } catch (e: Throwable) {
            false to (e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * 一站式转录：预处理/转码 → 申请 STS → 直传 OSS → 启动转录 → 轮询拿结果 → 生成 SRT。
     */
    suspend fun transcribeToSrt(
        audioFile: File,
        displayName: String,
        parentFolderName: String,
        tempDir: File,
        lang: String = settings.tingwuSourceLang,
        durationHintSec: Double = 0.0,
        onStatus: (String) -> Unit,
        checkCancelled: () -> Boolean,
    ): String {
        if (!settings.isTingwuLoggedIn) {
            throw TingwuAuthExpiredException("尚未登录通义听悟，请先登录")
        }
        if (checkCancelled()) throw CancellationException("用户已取消")

        val prepared =
            AudioTranscoder.prepareForTingwu(
                sourceFile = audioFile,
                tempDir = tempDir,
                onStatus = onStatus,
                checkCancelled = checkCancelled,
            )
        val durationSec =
            if (prepared.durationSec > 0.0) prepared.durationSec else durationHintSec
        val apiClient = buildApiClient()

        try {
            val maxStallRetries = 1
            for (attempt in 0..maxStallRetries) {
                if (checkCancelled()) throw CancellationException("用户已取消")
                onStatus("正在申请通义听悟上传凭证…")
                val putLink =
                    generatePutLink(
                        client = apiClient,
                        uploadFile = prepared.uploadFile,
                        displayName = displayName,
                        parentFolderName = parentFolderName,
                        lang = lang,
                    )
                onStatus("正在上传音频至阿里云 OSS…")
                uploadToOss(
                    file = prepared.uploadFile,
                    putLink = putLink,
                    onProgress = { pct -> onStatus("正在上传至通义听悟：$pct%") },
                    checkCancelled = checkCancelled,
                )
                onStatus("上传完成，正在启动云端语音识别…")
                syncPutLink(apiClient, putLink, durationSec)

                try {
                    val resultJson =
                        pollUntilDone(
                            client = apiClient,
                            transId = putLink.transId,
                            onStatus = onStatus,
                            checkCancelled = checkCancelled,
                        )
                    val srt = TingwuSrtBuilder.resultToSrt(resultJson.opt("result"))
                    if (srt.isBlank()) {
                        throw TingwuSilentException("识别完成但未提取到有效台词")
                    }
                    if (settings.tingwuAutoDeleteCloud) {
                        runCatching { deleteTrans(apiClient, listOf(putLink.transId)) }
                            .onFailure { L.w(it, "Auto-delete cloud Tingwu task failed") }
                    }
                    return srt
                } catch (stalled: TingwuStalledException) {
                    if (attempt >= maxStallRetries) throw stalled
                    onStatus("云端排队卡住，正在清理并自动重传…")
                    runCatching { deleteTrans(apiClient, listOf(stalled.transId)) }
                    delay(2000L)
                }
            }
            throw RuntimeException("通义听悟转录重传未能完成")
        } finally {
            prepared.tempFile?.delete()
        }
    }

    private fun generatePutLink(
        client: OkHttpClient,
        uploadFile: File,
        displayName: String,
        parentFolderName: String,
        lang: String,
    ): PutLinkInfo {
        val ext = uploadFile.extension.lowercase(Locale.ROOT).ifBlank { "mp3" }
        val isVideo = ext in VIDEO_EXTS
        val mime = MIME_MAP[ext] ?: "application/octet-stream"
        val showName = buildCloudShowName(displayName, parentFolderName)
        val tag =
            JSONObject()
                .put("showName", showName)
                .put("fileFormat", ext)
                .put("fileType", "local")
                .put("lang", lang)
                .put("roleSplitNum", 0)
                .put("translateSwitch", false)
                .put("transTargetValue", "")
                .put("originalFlag", 0)
                .put("originalTag", JSONObject().put("isVideo", if (isVideo) 1 else 0).toString())

        val body =
            JSONObject()
                .put("action", "generatePutLink")
                .put("version", "1.0")
                .put("taskId", "local-${UUID.randomUUID().toString().replace("-", "").take(16)}")
                .put("useSts", 1)
                .put("fileSize", uploadFile.length())
                .put("dirId", 0)
                .put("fileContentType", mime)
                .put("tag", tag)

        val result =
            requestJson(
                client = client,
                method = "POST",
                path = "/trans/request",
                body = body,
                query = mapOf("generatePutLink" to ""),
            )
        val sts =
            result.optJSONObject("sts")
                ?: throw TingwuAuthExpiredException("未获取到上传凭证 STS，请重新登录通义听悟")
        return PutLinkInfo(
            transId = result.getString("transId"),
            putLink = result.optString("putLink"),
            getLink = result.optString("getLink"),
            fileSize = uploadFile.length(),
            accessKeyId = sts.getString("accessKeyId"),
            accessKeySecret = sts.getString("accessKeySecret"),
            securityToken = sts.getString("securityToken"),
            endpoint = sts.getString("endpoint"),
            bucket = sts.getString("bucket"),
            fileKey = sts.getString("fileKey"),
        )
    }

    private fun syncPutLink(client: OkHttpClient, putLink: PutLinkInfo, durationSec: Double) {
        val body =
            JSONObject()
                .put("action", "syncPutLink")
                .put("version", "1.0")
                .put("fileLink", putLink.putLink.ifBlank { putLink.getLink })
                .put("fileSize", putLink.fileSize)
                .put("transId", putLink.transId)
        if (durationSec > 0.0) {
            body.put("duration", kotlin.math.round(durationSec).toInt())
        }
        requestJson(
            client = client,
            method = "POST",
            path = "/trans/request",
            body = body,
            query = mapOf("syncPutLink" to ""),
        )
    }

    private fun getTransListItem(client: OkHttpClient, transId: String): JSONObject? {
        val body =
            JSONObject()
                .put("action", "getTransList")
                .put("version", "1.0")
                .put("userId", "")
                .put("filter", JSONObject().put("status", JSONArray(listOf(0, 1, 2, 3, 4, 11))))
                .put("preview", 1)
                .put("pageNo", 1)
                .put("pageSize", 100)
        val result =
            requestJson(
                client = client,
                method = "POST",
                path = "/trans/request",
                body = body,
                query = mapOf("getTransList" to ""),
            )
        val arr =
            result.optJSONArray("list")
                ?: result.optJSONArray("records")
                ?: result.optJSONArray("items")
                ?: result.optJSONArray("data")
                ?: result.optJSONArray("tasks")
                ?: return null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("transId") == transId) return item
        }
        return null
    }

    private fun getTransResult(client: OkHttpClient, transId: String): JSONObject {
        val body =
            JSONObject()
                .put("action", "getTransResult")
                .put("version", "1.0")
                .put("transId", transId)
        return requestJson(
            client = client,
            method = "POST",
            path = "/trans/getTransResult",
            body = body,
            query = mapOf("c" to "web"),
        )
    }

    private fun deleteTrans(client: OkHttpClient, transIds: List<String>) {
        if (transIds.isEmpty()) return
        val body =
            JSONObject()
                .put("action", "delTrans")
                .put("version", "1.0")
                .put("userId", "")
                .put("transIds", JSONArray(transIds))
                .put("deletePermanently", false)
        requestJson(
            client = client,
            method = "POST",
            path = "/trans/request",
            body = body,
            query = mapOf("delTrans" to ""),
        )
    }

    private suspend fun pollUntilDone(
        client: OkHttpClient,
        transId: String,
        onStatus: (String) -> Unit,
        checkCancelled: () -> Boolean,
    ): JSONObject {
        val startMs = System.currentTimeMillis()
        var doneEmptyStreak = 0
        var consecutiveErrors = 0

        while (System.currentTimeMillis() - startMs < POLL_TIMEOUT_MS) {
            if (checkCancelled()) throw CancellationException("用户已取消")
            try {
                val info = getTransListItem(client, transId)
                if (info != null) {
                    val status = info.optInt("status", -1)
                    val statusMsg = info.optString("statusMsg").trim()
                    if (status == 4) {
                        throw RuntimeException("云端转录失败：${statusMsg.ifBlank { "未知原因" }}")
                    }
                    if (statusMsg.isNotEmpty()) {
                        throw RuntimeException("云端转录失败：$statusMsg")
                    }
                }

                val result = getTransResult(client, transId)
                consecutiveErrors = 0
                if (TingwuSrtBuilder.buildEntries(result.opt("result")).isNotEmpty()) {
                    onStatus("语音识别完成，正在生成字幕…")
                    return result
                }

                val status = info?.optInt("status", -1) ?: -1
                val forecast = info?.optLong("forecastTransDoneTime", 0L) ?: 0L
                val serverNow = info?.optLong("serverCurrentTime", 0L) ?: 0L
                if (status == 1 && forecast > 0L && serverNow > 0L) {
                    val overdue = serverNow - forecast
                    if (overdue > STALL_GRACE_MS) {
                        throw TingwuStalledException(
                            "云端排队超时未调度（已超出预估 ${overdue / 60000} 分钟）",
                            transId,
                        )
                    }
                }

                val hasStarted = info != null && info.optLong("transStartTime", 0L) > 0L
                if (info != null && (status == 3 || (status == 0 && hasStarted))) {
                    doneEmptyStreak++
                    if (doneEmptyStreak >= 3) {
                        throw TingwuSilentException("云端识别完成但结果为空（可能为纯音乐或无人声）")
                    }
                } else {
                    doneEmptyStreak = 0
                }

                val stageLabel =
                    when (status) {
                        1 -> "通义听悟排队中"
                        2 -> "通义听悟识别中"
                        3 -> "正在获取识别结果"
                        11 -> "云端处理上传中"
                        else -> "通义听悟处理中"
                    }
                val eta =
                    if (forecast > serverNow && serverNow > 0L && status in listOf(0, 1, 2)) {
                        val min = ((forecast - serverNow) / 60_000.0).coerceAtLeast(0.1)
                        String.format(Locale.ROOT, "（预计剩余 %.1f 分钟）", min)
                    } else {
                        ""
                    }
                onStatus("$stageLabel$eta")
            } catch (e: CancellationException) {
                throw e
            } catch (e: TingwuAuthExpiredException) {
                throw e
            } catch (e: TingwuStalledException) {
                throw e
            } catch (e: TingwuSilentException) {
                throw e
            } catch (e: RuntimeException) {
                throw e
            } catch (e: Throwable) {
                consecutiveErrors++
                L.w(e, "Tingwu poll transient error ($consecutiveErrors/8)")
                if (consecutiveErrors >= 8) {
                    throw RuntimeException("连续查询听悟状态失败：${e.message ?: e.javaClass.simpleName}", e)
                }
            }

            // 按 250ms 分片等待，确保取消响应及时
            var waited = 0L
            while (waited < POLL_INTERVAL_MS) {
                if (checkCancelled()) throw CancellationException("用户已取消")
                delay(250L)
                waited += 250L
            }
        }
        throw RuntimeException("通义听悟识别超时，请稍后重试")
    }

    // --- 纯 Kotlin 阿里云 OSS STS V1 直传与分片上传 ---

    private fun uploadToOss(
        file: File,
        putLink: PutLinkInfo,
        onProgress: (Int) -> Unit,
        checkCancelled: () -> Boolean,
    ) {
        val totalBytes = file.length()
        if (totalBytes <= SINGLE_PUT_THRESHOLD_BYTES) {
            ossSinglePut(file, putLink, onProgress, checkCancelled)
        } else {
            ossMultipartUpload(file, putLink, onProgress, checkCancelled)
        }
    }

    private fun ossSinglePut(
        file: File,
        putLink: PutLinkInfo,
        onProgress: (Int) -> Unit,
        checkCancelled: () -> Boolean,
    ) {
        val total = file.length().coerceAtLeast(1L)
        val contentType = "application/octet-stream"
        val url = buildOssObjectUrl(putLink.endpoint, putLink.bucket, putLink.fileKey)
        val body =
            object : RequestBody() {
                override fun contentType() = contentType.toMediaType()

                override fun contentLength() = file.length()

                override fun writeTo(sink: BufferedSink) {
                    val buf = ByteArray(64 * 1024)
                    var sent = 0L
                    var lastPct = -1
                    file.inputStream().use { inp ->
                        while (true) {
                            if (checkCancelled()) throw CancellationException("用户已取消上传")
                            val read = inp.read(buf)
                            if (read <= 0) break
                            sink.write(buf, 0, read)
                            sent += read
                            val pct = ((sent * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct && (pct - lastPct >= 2 || pct == 100)) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }

        executeOssWithRetry(checkCancelled) {
            val date = rfc1123Now()
            val auth =
                signOssV1(
                    method = "PUT",
                    contentType = contentType,
                    date = date,
                    securityToken = putLink.securityToken,
                    canonicalResource = "/${putLink.bucket}/${putLink.fileKey}",
                    accessKeyId = putLink.accessKeyId,
                    accessKeySecret = putLink.accessKeySecret,
                )
            val req =
                Request.Builder()
                    .url(url)
                    .put(body)
                    .header("Date", date)
                    .header("Content-Type", contentType)
                    .header("x-oss-security-token", putLink.securityToken)
                    .header("Authorization", auth)
                    .build()
            ossClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(240)
                    throw IOException("阿里云 OSS 上传失败（HTTP ${resp.code}）：$err")
                }
            }
        }
    }

    private fun ossMultipartUpload(
        file: File,
        putLink: PutLinkInfo,
        onProgress: (Int) -> Unit,
        checkCancelled: () -> Boolean,
    ) {
        val total = file.length().coerceAtLeast(1L)
        val baseUrl = buildOssObjectUrl(putLink.endpoint, putLink.bucket, putLink.fileKey)

        // Step 1: InitiateMultipartUpload
        val uploadId =
            executeOssWithRetry(checkCancelled) {
                val date = rfc1123Now()
                val auth =
                    signOssV1(
                        method = "POST",
                        contentType = "",
                        date = date,
                        securityToken = putLink.securityToken,
                        canonicalResource = "/${putLink.bucket}/${putLink.fileKey}?uploads",
                        accessKeyId = putLink.accessKeyId,
                        accessKeySecret = putLink.accessKeySecret,
                    )
                val req =
                    Request.Builder()
                        .url("$baseUrl?uploads")
                        .post(ByteArray(0).toRequestBody(null))
                        .header("Date", date)
                        .header("x-oss-security-token", putLink.securityToken)
                        .header("Authorization", auth)
                        .build()
                ossClient.newCall(req).execute().use { resp ->
                    val xml = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException("初始化 OSS 分片上传失败（HTTP ${resp.code}）：${xml.take(200)}")
                    }
                    UPLOAD_ID_RE.find(xml)?.groupValues?.get(1)?.trim()
                        ?: throw IOException("未能解析 OSS UploadId")
                }
            }

        // Step 2: UploadPart
        val etags = ArrayList<Pair<Int, String>>()
        var uploadedBytes = 0L
        var lastPct = -1
        var partNumber = 1
        RandomAccessFile(file, "r").use { raf ->
            var offset = 0L
            while (offset < total) {
                if (checkCancelled()) throw CancellationException("用户已取消上传")
                val partSize = minOf(MULTIPART_CHUNK_BYTES, total - offset).toInt()
                val chunk = ByteArray(partSize)
                raf.seek(offset)
                raf.readFully(chunk)

                val currentPart = partNumber
                val partUrl =
                    "$baseUrl?partNumber=$currentPart&uploadId=${URLEncoder.encode(uploadId, "UTF-8")}"
                val canonicalRes =
                    "/${putLink.bucket}/${putLink.fileKey}?partNumber=$currentPart&uploadId=$uploadId"

                val etag =
                    executeOssWithRetry(checkCancelled) {
                        val date = rfc1123Now()
                        val contentType = "application/octet-stream"
                        val auth =
                            signOssV1(
                                method = "PUT",
                                contentType = contentType,
                                date = date,
                                securityToken = putLink.securityToken,
                                canonicalResource = canonicalRes,
                                accessKeyId = putLink.accessKeyId,
                                accessKeySecret = putLink.accessKeySecret,
                            )
                        val req =
                            Request.Builder()
                                .url(partUrl)
                                .put(chunk.toRequestBody(contentType.toMediaType()))
                                .header("Date", date)
                                .header("Content-Type", contentType)
                                .header("x-oss-security-token", putLink.securityToken)
                                .header("Authorization", auth)
                                .build()
                        ossClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                val err = resp.body?.string().orEmpty().take(200)
                                throw IOException("上传分片 #$currentPart 失败（HTTP ${resp.code}）：$err")
                            }
                            resp.header("ETag")
                                ?: throw IOException("分片 #$currentPart 缺少 ETag")
                        }
                    }

                etags.add(currentPart to etag)
                offset += partSize
                uploadedBytes += partSize
                partNumber++
                val pct = ((uploadedBytes * 100L) / total).toInt().coerceIn(0, 99)
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress(pct)
                }
            }
        }

        // Step 3: CompleteMultipartUpload
        val xmlBody = buildString {
            append("<CompleteMultipartUpload>")
            for ((num, etag) in etags) {
                append("<Part><PartNumber>").append(num).append("</PartNumber><ETag>")
                append(etag)
                append("</ETag></Part>")
            }
            append("</CompleteMultipartUpload>")
        }
        executeOssWithRetry(checkCancelled) {
            val date = rfc1123Now()
            val contentType = "application/xml"
            val auth =
                signOssV1(
                    method = "POST",
                    contentType = contentType,
                    date = date,
                    securityToken = putLink.securityToken,
                    canonicalResource = "/${putLink.bucket}/${putLink.fileKey}?uploadId=$uploadId",
                    accessKeyId = putLink.accessKeyId,
                    accessKeySecret = putLink.accessKeySecret,
                )
            val req =
                Request.Builder()
                    .url("$baseUrl?uploadId=${URLEncoder.encode(uploadId, "UTF-8")}")
                    .post(xmlBody.toRequestBody(xmlMediaType))
                    .header("Date", date)
                    .header("Content-Type", contentType)
                    .header("x-oss-security-token", putLink.securityToken)
                    .header("Authorization", auth)
                    .build()
            ossClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(240)
                    throw IOException("合并 OSS 分片失败（HTTP ${resp.code}）：$err")
                }
            }
        }
        onProgress(100)
    }

    private fun <T> executeOssWithRetry(checkCancelled: () -> Boolean, block: () -> T): T {
        var lastErr: Throwable? = null
        for (attempt in 0..2) {
            if (checkCancelled()) throw CancellationException("用户已取消上传")
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastErr = e
                if (attempt < 2) {
                    Thread.sleep(2000L * (attempt + 1))
                }
            }
        }
        throw lastErr ?: IOException("上传阿里云 OSS 失败")
    }

    private fun buildOssObjectUrl(endpoint: String, bucket: String, fileKey: String): String {
        val cleanEndpoint =
            endpoint
                .trim()
                .removePrefix("https://")
                .removePrefix("http://")
                .trimEnd('/')
        val host =
            if (cleanEndpoint.startsWith("$bucket.", ignoreCase = true)) {
                cleanEndpoint
            } else {
                "$bucket.$cleanEndpoint"
            }
        val encodedPath =
            fileKey
                .trimStart('/')
                .split('/')
                .joinToString("/") { seg ->
                    URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
                }
        return "https://$host/$encodedPath"
    }

    private fun signOssV1(
        method: String,
        contentType: String,
        date: String,
        securityToken: String,
        canonicalResource: String,
        accessKeyId: String,
        accessKeySecret: String,
    ): String {
        val stringToSign =
            "$method\n\n$contentType\n$date\nx-oss-security-token:$securityToken\n$canonicalResource"
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(accessKeySecret.toByteArray(StandardCharsets.UTF_8), "HmacSHA1"))
        val sig =
            Base64.encodeToString(
                mac.doFinal(stringToSign.toByteArray(StandardCharsets.UTF_8)),
                Base64.NO_WRAP,
            )
        return "OSS $accessKeyId:$sig"
    }

    private fun rfc1123Now(): String {
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("GMT")
        return fmt.format(Date())
    }

    private fun buildCloudShowName(displayName: String, parentFolderName: String): String {
        val stem = displayName.substringBeforeLast('.').trim().ifBlank { displayName }
        val parent = parentFolderName.trim()
        val match = WORK_CODE_RE.find(stem) ?: WORK_CODE_RE.find(parent)
        if (match != null) {
            val code = match.value.uppercase(Locale.ROOT)
            return if (stem.uppercase(Locale.ROOT).contains(code)) {
                stem.take(150)
            } else {
                "[$code] $stem".take(150)
            }
        }
        if (GENERIC_TRACK_STEM_RE.matches(stem) && parent.isNotEmpty()) {
            return "${parent.take(28)}_$stem".take(150)
        }
        return stem.take(150)
    }

    companion object {
        private const val TINGWU_API_HOST = "tingwu.aliyun.com"
        private const val BASE_URL = "https://tingwu.aliyun.com/api"
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        private const val SINGLE_PUT_THRESHOLD_BYTES = 20L * 1024L * 1024L
        private const val MULTIPART_CHUNK_BYTES = 4L * 1024L * 1024L
        private const val POLL_INTERVAL_MS = 8_000L
        private const val POLL_TIMEOUT_MS = 3_600_000L
        private const val STALL_GRACE_MS = 5L * 60_000L

        private val UPLOAD_ID_RE = Regex("<UploadId>([^<]+)</UploadId>")
        private val WORK_CODE_RE = Regex("(?:RJ|VJ|BJ)\\d{5,9}", RegexOption.IGNORE_CASE)
        private val GENERIC_TRACK_STEM_RE =
            Regex("^(?:track|tr|cd|disc|disk|audio|vol|ep|part)?[\\s_\\-]*\\d{1,3}$", RegexOption.IGNORE_CASE)

        private val VIDEO_EXTS =
            setOf("mp4", "wmv", "m4v", "flv", "rmvb", "dat", "mov", "mkv", "webm", "avi", "mpeg", "3gp")

        private val MIME_MAP =
            mapOf(
                "mp3" to "audio/mpeg",
                "wav" to "audio/wav",
                "m4a" to "audio/mp4",
                "aac" to "audio/aac",
                "ogg" to "audio/ogg",
                "flac" to "audio/flac",
                "wma" to "audio/x-ms-wma",
                "amr" to "audio/amr",
                "aiff" to "audio/aiff",
                "mp4" to "video/mp4",
                "mkv" to "video/x-matroska",
                "webm" to "video/webm",
            )
    }
}
