/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * WebDavDataSource.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.service

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl

/**
 * A [DataSource] supporting HTTP/HTTPS WebDAV audio stream playback as well as China Mobile Cloud
 * (139) direct presigned streaming. Supports Basic Auth (WebDAV), automatic presigned URL
 * resolution & expiry retry (Cloud139), HTTP Range requests for seeking, and handles 206 Partial
 * Content / 200 OK.
 */
@OptIn(UnstableApi::class)
class WebDavDataSource(
    private val callFactory: Call.Factory = defaultOkHttpClient,
    private val username: String? = null,
    private val password: String? = null,
    private val webDavSettings: WebDavSettings? = null,
) : BaseDataSource(/* isNetwork= */ true) {

    init {
        if (webDavSettings != null) {
            globalSettings = webDavSettings
        }
    }

    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var smbCloseable: Closeable? = null
    private var opened = false
    private var bytesRemaining: Long = 0L
    @Volatile private var cancelled = false
    private var zipStoreArchiveUrl: String? = null
    private var zipStoreCurrentOffset: Long = 0L
    private var zipStoreReconnectAttempts: Int = 0
    private var directOriginalUrl: String? = null
    private var directTargetUrl: String? = null
    private var directCredentials: String? = null
    private var directExtraHeaders: Map<String, String> = emptyMap()
    private var directIsCloud139: Boolean = false
    private var directIsQuark: Boolean = false
    private var directCurrentPosition: Long = 0L
    private var directReconnectAttempts: Int = 0

    private fun buildStreamRequest(
        targetUrl: String,
        credentials: String?,
        dataSpec: DataSpec,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request {
        val requestBuilder = Request.Builder().url(targetUrl)
        if (credentials != null) {
            requestBuilder.header("Authorization", credentials)
        }
        for ((k, v) in extraHeaders) {
            requestBuilder.header(k, v)
        }
        // 根据 DataSpec flags 处理压缩：默认显式要求 identity，避免服务端 gzip 压缩破坏 Range Seek 与总长度
        if (dataSpec.flags and DataSpec.FLAG_ALLOW_GZIP == 0) {
            requestBuilder.header("Accept-Encoding", "identity")
        }
        // 严格支持 HTTP Range 请求：根据 dataSpec.position 和 dataSpec.length 构建 Range 请求头
        if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            val rangeHeader = buildString {
                append("bytes=")
                append(dataSpec.position)
                append("-")
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    append(dataSpec.position + dataSpec.length - 1L)
                }
            }
            requestBuilder.header("Range", rangeHeader)
        }
        return requestBuilder.build()
    }

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        this.cancelled = false
        this.zipStoreArchiveUrl = null
        this.zipStoreCurrentOffset = 0L
        this.zipStoreReconnectAttempts = 0
        this.directOriginalUrl = null
        this.directTargetUrl = null
        this.directCredentials = null
        this.directExtraHeaders = emptyMap()
        this.directIsCloud139 = false
        this.directIsQuark = false
        this.directCurrentPosition = 0L
        this.directReconnectAttempts = 0
        transferInitializing(dataSpec)

        val uri = dataSpec.uri
        val originalUrl = uri.toString()
        if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(originalUrl)) {
            val archiveUrl =
                org.oxycblt.auxio.webdav.zip.ZipUrl.extractArchiveUrl(originalUrl)
                    ?: throw DataSourceException(
                        IOException("无效的 ZIP 归档路径: $originalUrl"),
                        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                    )
            val entryPath =
                org.oxycblt.auxio.webdav.zip.ZipUrl.extractEntryPath(originalUrl)
                    ?: throw DataSourceException(
                        IOException("无效的 ZIP 条目路径: $originalUrl"),
                        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                    )
            val reader =
                org.oxycblt.auxio.webdav.zip.RemoteZipReader.instance
                    ?: throw DataSourceException(
                        IOException("ZIP 读取器尚未初始化"),
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    )
            try {
                val index = reader.loadIndex(archiveUrl)
                val entry =
                    index.findEntry(entryPath)
                        ?: throw IOException("ZIP 中未找到音频条目: $entryPath")
                val seekPos = dataSpec.position.coerceAtLeast(0L)
                if (entry.isPlainStore) {
                    // Fast path: zero-copy HTTP Range / SMB Seek streaming directly inside the archive
                    val dataOffset = reader.resolveDataOffset(archiveUrl, entry)
                    val remaining = (entry.uncompressedSize - seekPos).coerceAtLeast(0L)
                    val reqLen =
                        if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                            minOf(dataSpec.length, remaining)
                        } else {
                            remaining
                        }
                    val openedStream = reader.openRangeStream(archiveUrl, dataOffset + seekPos, reqLen)
                    this.inputStream = openedStream.stream
                    this.smbCloseable = openedStream.closeable
                    this.bytesRemaining = reqLen
                    this.zipStoreArchiveUrl = archiveUrl
                    this.zipStoreCurrentOffset = dataOffset + seekPos
                    this.zipStoreReconnectAttempts = 0
                } else {
                    // Compressed (DEFLATE) or encrypted entry: extract only this single track on demand
                    val cached =
                        reader.getOrExtractCachedFile(
                            archiveUrl,
                            entry,
                            checkCancelled = { cancelled },
                        )
                    val raf = java.io.RandomAccessFile(cached, "r")
                    val total = raf.length()
                    val clampedPos = seekPos.coerceAtMost(total)
                    val remaining = (total - clampedPos).coerceAtLeast(0L)
                    val reqLen =
                        if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                            minOf(dataSpec.length, remaining)
                        } else {
                            remaining
                        }
                    raf.seek(clampedPos)
                    var left = reqLen
                    this.inputStream =
                        object : InputStream() {
                            override fun read(): Int {
                                if (left <= 0L) return -1
                                val b = raf.read()
                                if (b >= 0) left--
                                return b
                            }

                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (left <= 0L) return -1
                                val n = raf.read(b, off, minOf(len.toLong(), left).toInt())
                                if (n > 0) left -= n
                                return n
                            }
                        }
                    this.smbCloseable = Closeable { runCatching { raf.close() } }
                    this.bytesRemaining = reqLen
                }
                opened = true
                transferStarted(dataSpec)
                return bytesRemaining
            } catch (e: Exception) {
                throw DataSourceException(
                    e as? IOException ?: IOException(e),
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                )
            }
        }
        if (SmbUrl.isSmbUrl(originalUrl)) {
            val share =
                SmbUrl.extractShare(originalUrl)
                    ?: throw DataSourceException(
                        IOException("无效的 SMB 共享路径: $originalUrl"),
                        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                    )
            val relPath = SmbUrl.extractRelativePath(originalUrl)
            val smb =
                SmbClient.instance
                    ?: throw DataSourceException(
                        IOException("SMB 客户端尚未初始化"),
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    )
            val openStream =
                try {
                    smb.openSeekableStream(share, relPath, dataSpec.position, dataSpec.length)
                } catch (e: Exception) {
                    throw DataSourceException(
                        e as? IOException ?: IOException(e),
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    )
                }
            this.inputStream = openStream.stream
            this.smbCloseable = openStream.closeable
            this.bytesRemaining = openStream.contentLength
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        }

        val isCloud139 = Cloud139Url.isCloud139Url(originalUrl)
        val isQuark = QuarkUrl.isQuarkUrl(originalUrl)

        var credentials: String?
        var targetUrl: String
        var extraHeaders: Map<String, String> = emptyMap()

        if (isCloud139) {
            // 移动云盘直连模式：把稳定的虚拟 URL 解析为预签名 CDN 直链，且不附带 WebDAV Basic Auth 头
            credentials = null
            targetUrl =
                Cloud139Client.resolveUrlBlocking(originalUrl, forceRefresh = false)
                    ?: throw DataSourceException(
                        IOException("无法解析中国移动云盘下载直链: $originalUrl"),
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    )
        } else if (isQuark) {
            // 夸克网盘直连模式：解析短期 download_url 并附带桌面 UA / Referer / Cookie
            credentials = null
            targetUrl =
                QuarkClient.resolveUrlBlocking(originalUrl, forceRefresh = false)
                    ?: throw DataSourceException(
                        IOException("无法解析夸克网盘下载直链: $originalUrl"),
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    )
            extraHeaders = QuarkClient.currentDownloadHeaders()
        } else {
            targetUrl = originalUrl
            // 1. Basic Auth 鉴权参数处理：
            // - 显式构造凭据直接生效；
            // - 来自 WebDavSettings 的全局凭据仅在与已配置 WebDAV 服务严格同源（scheme+host+port）时附带，
            //   避免向第三方直链/CDN 越界发送账号密码（CWE-522）；
            // - 其余情况仅降级读取 URL 自带 userInfo。
            val activeSettings = webDavSettings ?: globalSettings
            val canUseSettingsAuth = isSameWebDavOrigin(targetUrl, activeSettings)
            val effUsername =
                username?.takeIf { it.isNotEmpty() }
                    ?: if (canUseSettingsAuth) activeSettings?.username?.takeIf { it.isNotEmpty() }
                    else null
            val effPassword =
                if (username != null) {
                    password
                } else if (canUseSettingsAuth) {
                    activeSettings?.password
                } else {
                    null
                }

            credentials =
                if (!effUsername.isNullOrEmpty() && effPassword != null) {
                    Credentials.basic(effUsername, effPassword)
                } else {
                    val user = uri.userInfo
                    if (!user.isNullOrEmpty() && user.contains(":")) {
                        val parts = user.split(":", limit = 2)
                        Credentials.basic(parts[0], parts[1])
                    } else {
                        null
                    }
                }
        }

        val request = buildStreamRequest(targetUrl, credentials, dataSpec, extraHeaders)
        var response: Response
        try {
            response = callFactory.newCall(request).execute()
            this.response = response
        } catch (e: IOException) {
            resetConnections()
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }

        var responseCode = response.code

        // 移动云盘预签名直链过期（通常返回 401/403）时强制刷新一次直链并重试
        if (isCloud139 && (responseCode == 401 || responseCode == 403)) {
            timber.log.Timber.i(
                "WebDavDataSource: Cloud139 CDN returned $responseCode, refreshing presigned URL"
            )
            Cloud139Client.invalidateVirtualUrl(originalUrl)
            val refreshedUrl = Cloud139Client.resolveUrlBlocking(originalUrl, forceRefresh = true)
            if (!refreshedUrl.isNullOrBlank()) {
                response.close()
                this.response = null
                val retryReq = buildStreamRequest(refreshedUrl, null, dataSpec)
                val retryResp = runCatching { callFactory.newCall(retryReq).execute() }.getOrNull()
                if (retryResp != null) {
                    targetUrl = refreshedUrl
                    response = retryResp
                    this.response = retryResp
                    responseCode = retryResp.code
                }
            }
        } else if (isQuark && (responseCode == 401 || responseCode == 403)) {
            timber.log.Timber.i(
                "WebDavDataSource: Quark CDN returned $responseCode, refreshing download URL"
            )
            QuarkClient.invalidateVirtualUrl(originalUrl)
            val refreshedUrl = QuarkClient.resolveUrlBlocking(originalUrl, forceRefresh = true)
            if (!refreshedUrl.isNullOrBlank()) {
                response.close()
                this.response = null
                val refreshedHeaders = QuarkClient.currentDownloadHeaders()
                val retryReq =
                    buildStreamRequest(
                        refreshedUrl,
                        null,
                        dataSpec,
                        refreshedHeaders,
                    )
                val retryResp = runCatching { callFactory.newCall(retryReq).execute() }.getOrNull()
                if (retryResp != null) {
                    targetUrl = refreshedUrl
                    extraHeaders = refreshedHeaders
                    response = retryResp
                    this.response = retryResp
                    responseCode = retryResp.code
                }
            }
        } else if (!isCloud139 && !isQuark && responseCode == 404) {
            val resolvedUrl: String? =
                try {
                    kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                        kotlinx.coroutines.withTimeoutOrNull(5_000) {
                            org.oxycblt.auxio.webdav.WebDavLiveUrlResolver.resolveLiveUrl(
                                originalUrl,
                                credentials,
                            )
                        }
                    }
                } catch (e: Exception) {
                    null
                }

            if (resolvedUrl != null && resolvedUrl != originalUrl) {
                val resolvedCredentials =
                    resolveSafeCredentialsForUrl(
                        targetUrl = resolvedUrl,
                        originalUrl = originalUrl,
                        currentCredentials = credentials,
                        settings = webDavSettings ?: globalSettings,
                    )
                timber.log.Timber.i(
                    "WebDavDataSource: 404 resolved to $resolvedUrl (authPreserved=${resolvedCredentials != null}), retrying"
                )
                response.close()
                this.response = null

                val retryRequest = buildStreamRequest(resolvedUrl, resolvedCredentials, dataSpec)
                val retryResp =
                    runCatching { callFactory.newCall(retryRequest).execute() }.getOrNull()
                if (retryResp != null) {
                    targetUrl = resolvedUrl
                    credentials = resolvedCredentials
                    response = retryResp
                    this.response = retryResp
                    responseCode = retryResp.code
                    onUrlResolved?.invoke(originalUrl, resolvedUrl)
                }
            } else {
                timber.log.Timber.w(
                    "WebDavDataSource: 404 encountered for $originalUrl, live URL resolution failed"
                )
            }
        }

        // 校验响应状态
        if (!response.isSuccessful) {
            val headers = response.headers.toMultimap()
            response.close()
            this.response = null
            if (responseCode == 401 || responseCode >= 500) {
                resetConnections()
            }
            throw HttpDataSource.InvalidResponseCodeException(
                responseCode,
                response.message,
                null,
                headers,
                dataSpec,
                byteArrayOf(),
            )
        }

        val responseBody =
            response.body
                ?: run {
                    response.close()
                    this.response = null
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                }
        val stream = responseBody.byteStream()
        this.inputStream = stream

        // 3. 处理 206 Partial Content 与 200 OK（服务端不支持 Range 时的流跳过逻辑）
        val bytesToSkip =
            if (responseCode == 200 && dataSpec.position != 0L) {
                dataSpec.position
            } else {
                0L
            }

        if (bytesToSkip > 0L) {
            try {
                skipFully(stream, bytesToSkip)
            } catch (e: IOException) {
                close()
                throw if (e is DataSourceException) e
                else
                    DataSourceException(
                        e,
                        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    )
            }
        }

        // 4. 计算需要读取的剩余字节数
        bytesRemaining =
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                val contentLength = responseBody.contentLength()
                if (contentLength != -1L) {
                    if (responseCode == 200 && dataSpec.position != 0L) {
                        maxOf(0L, contentLength - dataSpec.position)
                    } else {
                        contentLength
                    }
                } else {
                    C.LENGTH_UNSET.toLong()
                }
            }

        directOriginalUrl = originalUrl
        directTargetUrl = targetUrl
        directCredentials = credentials
        directExtraHeaders = extraHeaders
        directIsCloud139 = isCloud139
        directIsQuark = isQuark
        directCurrentPosition = dataSpec.position
        directReconnectAttempts = 0

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) {
            return 0
        }
        if (bytesRemaining == 0L) {
            return C.RESULT_END_OF_INPUT
        }

        val bytesToRead =
            if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
                length
            } else {
                minOf(bytesRemaining, length.toLong()).toInt()
            }

        var stream =
            inputStream ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        var bytesRead: Int
        try {
            bytesRead = stream.read(buffer, offset, bytesToRead)
        } catch (e: IOException) {
            if (tryReconnectZipStore() || tryReconnectDirectStream()) {
                stream = inputStream
                    ?: throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
                try {
                    bytesRead = stream.read(buffer, offset, bytesToRead)
                } catch (retryErr: IOException) {
                    resetConnections()
                    throw DataSourceException(
                        retryErr,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    )
                }
            } else {
                resetConnections()
                throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
            }
        }

        if (bytesRead == -1) {
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                if (tryReconnectZipStore() || tryReconnectDirectStream()) {
                    stream = inputStream
                        ?: throw DataSourceException(
                            EOFException("Unexpected end of stream"),
                            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                        )
                    bytesRead =
                        try {
                            stream.read(buffer, offset, bytesToRead)
                        } catch (retryErr: IOException) {
                            resetConnections()
                            throw DataSourceException(
                                retryErr,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                            )
                        }
                    if (bytesRead == -1) {
                        throw DataSourceException(
                            EOFException("Unexpected end of stream"),
                            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                        )
                    }
                } else {
                    throw DataSourceException(
                        EOFException("Unexpected end of stream"),
                        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    )
                }
            } else {
                return C.RESULT_END_OF_INPUT
            }
        }

        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= bytesRead
        }
        if (zipStoreArchiveUrl != null) {
            zipStoreCurrentOffset += bytesRead
            zipStoreReconnectAttempts = 0
        }
        if (directOriginalUrl != null) {
            directCurrentPosition += bytesRead
            directReconnectAttempts = 0
        }
        bytesTransferred(bytesRead)
        return bytesRead
    }

    /**
     * 长音频（1–2h 同人音声）流式播放中途 CDN 预签名过期、TCP 断开或提前 EOF 时，
     * 强制刷新直链并通过 HTTP Range 从当前已读字节位置续传，避免用户被迫从头再播。
     */
    private fun tryReconnectDirectStream(): Boolean {
        val origUrl = directOriginalUrl ?: return false
        val spec = dataSpec ?: return false
        if (cancelled || bytesRemaining == 0L || directReconnectAttempts >= 2) return false
        directReconnectAttempts++
        timber.log.Timber.i(
            "WebDavDataSource: direct stream interrupted at pos=%d (remaining=%d), reconnecting (attempt %d)",
            directCurrentPosition,
            bytesRemaining,
            directReconnectAttempts,
        )
        runCatching { inputStream?.close() }
        runCatching { response?.close() }
        inputStream = null
        response = null
        return try {
            val refreshedUrl: String
            var headers = directExtraHeaders
            when {
                directIsCloud139 -> {
                    Cloud139Client.invalidateVirtualUrl(origUrl)
                    refreshedUrl =
                        Cloud139Client.resolveUrlBlocking(origUrl, forceRefresh = true)
                            ?: return false
                }
                directIsQuark -> {
                    QuarkClient.invalidateVirtualUrl(origUrl)
                    refreshedUrl =
                        QuarkClient.resolveUrlBlocking(origUrl, forceRefresh = true)
                            ?: return false
                    headers = QuarkClient.currentDownloadHeaders()
                    directExtraHeaders = headers
                }
                else -> {
                    refreshedUrl = directTargetUrl ?: origUrl
                }
            }
            val resumeSpec =
                spec
                    .buildUpon()
                    .setPosition(directCurrentPosition)
                    .setLength(
                        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining
                        else C.LENGTH_UNSET.toLong()
                    )
                    .build()
            val reconnectCreds =
                if (directIsCloud139 || directIsQuark) {
                    null
                } else {
                    resolveSafeCredentialsForUrl(
                        targetUrl = refreshedUrl,
                        originalUrl = origUrl,
                        currentCredentials = directCredentials,
                        settings = webDavSettings ?: globalSettings,
                    )
                }
            val retryReq =
                buildStreamRequest(refreshedUrl, reconnectCreds, resumeSpec, headers)
            val retryResp = callFactory.newCall(retryReq).execute()
            val code = retryResp.code
            if (!retryResp.isSuccessful) {
                retryResp.close()
                if (code == 401 || code >= 500) {
                    resetConnections()
                }
                return false
            }
            val body =
                retryResp.body
                    ?: run {
                        retryResp.close()
                        return false
                    }
            val newStream = body.byteStream()
            if (code == 200 && directCurrentPosition > 0L) {
                // 服务端忽略 Range 返回整文件时仅在小偏移下快进，避免在大文件尾端静默重下数百 MB
                if (directCurrentPosition > 2L * 1024L * 1024L) {
                    retryResp.close()
                    return false
                }
                skipFully(newStream, directCurrentPosition)
            }
            this.response = retryResp
            this.inputStream = newStream
            this.directTargetUrl = refreshedUrl
            true
        } catch (e: Exception) {
            timber.log.Timber.w(e, "WebDavDataSource: direct stream reconnect failed")
            runCatching { inputStream?.close() }
            runCatching { response?.close() }
            inputStream = null
            response = null
            resetConnections()
            false
        }
    }

    private fun tryReconnectZipStore(): Boolean {
        val archiveUrl = zipStoreArchiveUrl ?: return false
        if (cancelled || bytesRemaining <= 0L || zipStoreReconnectAttempts >= 2) return false
        val reader = org.oxycblt.auxio.webdav.zip.RemoteZipReader.instance ?: return false
        zipStoreReconnectAttempts++
        timber.log.Timber.i(
            "WebDavDataSource: ZIP STORE stream interrupted at offset=%d (remaining=%d), reconnecting with refreshed URL (attempt %d)",
            zipStoreCurrentOffset,
            bytesRemaining,
            zipStoreReconnectAttempts,
        )
        runCatching { inputStream?.close() }
        runCatching { smbCloseable?.close() }
        inputStream = null
        smbCloseable = null
        return runCatching {
                val reopened =
                    reader.openRangeStream(
                        archiveUrl = archiveUrl,
                        offset = zipStoreCurrentOffset,
                        length = bytesRemaining,
                        forceRefresh = true,
                    )
                inputStream = reopened.stream
                smbCloseable = reopened.closeable
                true
            }
            .getOrDefault(false)
    }

    override fun getUri(): Uri? = dataSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun close() {
        cancelled = true
        zipStoreArchiveUrl = null
        directOriginalUrl = null
        directTargetUrl = null
        directCredentials = null
        directExtraHeaders = emptyMap()
        try {
            inputStream?.close()
        } catch (e: IOException) {
            // Ignored
        } finally {
            inputStream = null
            try {
                smbCloseable?.close()
            } catch (e: IOException) {
                // Ignored
            } finally {
                smbCloseable = null
            }
            try {
                response?.close()
            } finally {
                response = null
                if (opened) {
                    opened = false
                    transferEnded()
                }
            }
        }
    }

    private fun skipFully(inputStream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val skipBuffer = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = inputStream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val toRead = minOf(remaining, skipBuffer.size.toLong()).toInt()
                val read = inputStream.read(skipBuffer, 0, toRead)
                if (read == -1) {
                    throw DataSourceException(
                        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                    )
                }
                remaining -= read
            }
        }
    }

    class Factory(
        private val callFactory: Call.Factory = defaultOkHttpClient,
        private val username: String? = null,
        private val password: String? = null,
        private val webDavSettings: WebDavSettings? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): WebDavDataSource =
            WebDavDataSource(callFactory, username, password, webDavSettings)
    }

    companion object {
        @Volatile var globalSettings: WebDavSettings? = null

        @Volatile var onUrlResolved: ((oldUrl: String, newUrl: String) -> Unit)? = null

        val connectionPool = ConnectionPool(5, 5, TimeUnit.MINUTES)

        val defaultOkHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(connectionPool)
                .retryOnConnectionFailure(true)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .authenticator { _, response ->
                    val settings = globalSettings
                    // 多源共存下按请求 URL 是否与已配置的 WebDAV 服务严格同源来决定是否附带 Basic Auth，
                    // 避免向移动云盘/夸克 CDN 等第三方主机泄漏 WebDAV 凭据。
                    val configuredUrl = settings?.serverUrl?.trim()?.toHttpUrlOrNull()
                    val requestUrl = response.request.url
                    if (
                        configuredUrl == null ||
                            !requestUrl.scheme.equals(configuredUrl.scheme, ignoreCase = true) ||
                            !requestUrl.host.equals(configuredUrl.host, ignoreCase = true) ||
                            requestUrl.port != configuredUrl.port
                    ) {
                        return@authenticator null
                    }
                    val effUser = settings.username.takeIf { it.isNotEmpty() }
                    val effPass = settings.password
                    if (!effUser.isNullOrEmpty()) {
                        val credential = Credentials.basic(effUser, effPass)
                        if (credential != response.request.header("Authorization")) {
                            response.request
                                .newBuilder()
                                .header("Authorization", credential)
                                .build()
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
                .build()
        }

        fun isSameOriginUrl(urlA: String, urlB: String): Boolean {
            val httpA = urlA.trim().toHttpUrlOrNull() ?: return false
            val httpB = urlB.trim().toHttpUrlOrNull() ?: return false
            return httpA.scheme.equals(httpB.scheme, ignoreCase = true) &&
                httpA.host.equals(httpB.host, ignoreCase = true) &&
                httpA.port == httpB.port
        }

        fun isSameWebDavOrigin(targetUrl: String, settings: WebDavSettings?): Boolean {
            val targetHttp = targetUrl.toHttpUrlOrNull() ?: return false
            val serverHttp = settings?.serverUrl?.trim()?.toHttpUrlOrNull() ?: return false
            return targetHttp.scheme.equals(serverHttp.scheme, ignoreCase = true) &&
                targetHttp.host.equals(serverHttp.host, ignoreCase = true) &&
                targetHttp.port == serverHttp.port
        }

        /**
         * 二次同源凭据守卫（CWE-522）：404 直链解析与断流重连前，若目标地址与原地址或已配置
         * WebDAV 服务不同源，立即剥离 Basic Auth 凭据，防止向第三方主机外泄账号密码。
         */
        internal fun resolveSafeCredentialsForUrl(
            targetUrl: String,
            originalUrl: String,
            currentCredentials: String?,
            settings: WebDavSettings?,
        ): String? {
            if (currentCredentials == null) return null
            if (!isSameOriginUrl(targetUrl, originalUrl)) return null
            if (settings != null && !isSameWebDavOrigin(targetUrl, settings)) return null
            return currentCredentials
        }

        fun resetConnections() {
            try {
                connectionPool.evictAll()
            } catch (e: Exception) {
                // Ignore
            }
        }
    }
}
