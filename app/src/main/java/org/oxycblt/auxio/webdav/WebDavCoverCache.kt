/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavCoverCache.kt is part of Auxio.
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

import android.content.Context
import android.graphics.BitmapFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.auxio.webdav.zip.RemoteZipReader
import org.oxycblt.auxio.webdav.zip.ZipUrl
import timber.log.Timber as L

@Singleton
class WebDavCoverCache
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val webDavSettings: WebDavSettings,
) {
    private val client =
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(12, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    private val cacheDir = coverDir(context)

    /** 封面缓存目录中当前可读取的图片文件，用于统计占用与打包备份。改造后这个目录里只有封面。 */
    fun cachedFiles(): List<File> = coverFiles(context)

    /** 封面缓存当前占用的字节数。 */
    fun cacheSizeBytes(): Long = cachedFiles().sumOf { it.length() }

    init {
        instance = this
    }

    private fun isImageValid(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.outWidth > 0 && options.outHeight > 0
    }

    private fun isCachedFileValid(file: File): Boolean {
        if (!file.exists() || file.length() < 16) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth > 0 && options.outHeight > 0
    }

    private fun normalize(url: String): String? =
        if (
            Cloud139Url.isCloud139Url(url) ||
                QuarkUrl.isQuarkUrl(url) ||
                SmbUrl.isSmbUrl(url) ||
                ZipUrl.isZipUrl(url)
        ) {
            url
        } else {
            normalizeRemoteUrl(url)
        }

    /** 快速检查封面是否已有有效本地缓存（不触发解码，仅用于跳过无需预取直链的已缓存封面）。 */
    fun hasCachedCover(url: String): Boolean {
        if (url.isBlank()) return false
        val validUrl = normalize(url) ?: return false
        val key = md5(validUrl)
        val ext =
            validUrl.substringBefore('?').substringAfterLast('.', "jpg").take(4).lowercase()
        val targetFile = File(cacheDir, "$key.$ext")
        return targetFile.exists() && targetFile.length() >= 16L
    }

    /** 下载并校验一张图片的完整字节，失败返回 null。调用方决定这些字节是落盘还是用完即弃。 */
    private suspend fun downloadValidated(
        validUrl: String,
        auth: String?,
        forceRefreshCloud139: Boolean = false,
    ): ByteArray? {
        if (ZipUrl.isZipUrl(validUrl)) {
            val archiveUrl = ZipUrl.extractArchiveUrl(validUrl) ?: return null
            val entryPath = ZipUrl.extractEntryPath(validUrl) ?: return null
            val reader = RemoteZipReader.instance ?: return null
            return try {
                val index = reader.loadIndex(archiveUrl)
                val entry = index.findEntry(entryPath) ?: return null
                val bytes =
                    reader.readEntryBytes(archiveUrl, entry, maxBytes = MAX_DOWNLOAD_BYTES)
                if (!isImageValid(bytes)) {
                    throw IOException("ZIP bitmap decode validation failed")
                }
                bytes
            } catch (e: Exception) {
                L.w(e, "Error reading ZIP cover image from $validUrl")
                null
            }
        }
        if (SmbUrl.isSmbUrl(validUrl)) {
            val share = SmbUrl.extractShare(validUrl) ?: return null
            val relPath = SmbUrl.extractRelativePath(validUrl)
            val smb = SmbClient.instance ?: return null
            return try {
                val bytes = smb.readAllBytes(share, relPath, MAX_DOWNLOAD_BYTES.toInt()) ?: return null
                if (!isImageValid(bytes)) {
                    throw IOException("SMB bitmap decode validation failed")
                }
                bytes
            } catch (e: Exception) {
                L.w(e, "Error downloading SMB image from $validUrl")
                null
            }
        }
        val isCloud139 = Cloud139Url.isCloud139Url(validUrl)
        val isQuark = QuarkUrl.isQuarkUrl(validUrl)
        val fetchUrl =
            when {
                isCloud139 ->
                    Cloud139Client.resolveUrlSuspend(validUrl, forceRefresh = forceRefreshCloud139)
                        ?: return null
                isQuark ->
                    QuarkClient.resolveUrlSuspend(validUrl, forceRefresh = forceRefreshCloud139)
                        ?: return null
                else -> validUrl
            }
        val isPublicImage = fetchUrl.contains("dlsite.jp", ignoreCase = true)
        val effectiveAuth = if (isCloud139 || isQuark || isPublicImage) null else auth
        val extraHeaders = if (isQuark) QuarkClient.currentDownloadHeaders() else emptyMap()

        val req =
            Request.Builder()
                .url(fetchUrl)
                .apply {
                    if (effectiveAuth != null) header("Authorization", effectiveAuth)
                    for ((k, v) in extraHeaders) header(k, v)
                }
                .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (
                        (isCloud139 || isQuark) &&
                            !forceRefreshCloud139 &&
                            (resp.code == 401 || resp.code == 403)
                    ) {
                        if (isCloud139) {
                            Cloud139Client.invalidateVirtualUrl(validUrl)
                        } else {
                            QuarkClient.invalidateVirtualUrl(validUrl)
                        }
                        return@use downloadValidated(
                            validUrl,
                            auth,
                            forceRefreshCloud139 = true,
                        )
                    }
                    L.w(
                        "Failed to fetch remote image: $validUrl (HTTP ${resp.code}) authPresent=${effectiveAuth != null}"
                    )
                    return@use null
                }
                val body = resp.body ?: return@use null
                val expectedLength = body.contentLength()
                if (expectedLength > MAX_DOWNLOAD_BYTES) {
                    L.w("Refusing oversized WebDAV image: $validUrl ($expectedLength bytes)")
                    return@use null
                }

                // 全量安全缓冲读取，严禁流式边读边解码
                val bytes = body.byteStream().use { it.readBytes() }
                if (bytes.size > MAX_DOWNLOAD_BYTES) {
                    // 分块传输没有 Content-Length，靠实读字节兜住
                    L.w("Refusing oversized WebDAV image: $validUrl (${bytes.size} bytes)")
                    return@use null
                }

                // 校验 Content-Length
                if (expectedLength > 0 && bytes.size.toLong() < expectedLength) {
                    throw IOException(
                        "Image stream truncated: expected $expectedLength bytes, got ${bytes.size}"
                    )
                }

                // 严格校验位图完整性与有效性
                if (!isImageValid(bytes)) {
                    throw IOException(
                        "Bitmap decode validation failed: invalid image or corrupted stream"
                    )
                }

                bytes
            }
        } catch (e: Exception) {
            L.w(e, "Error downloading or validating WebDAV image from $validUrl")
            null
        }
    }

    suspend fun getCachedFileInternal(url: String, explicitAuth: String? = null): File? =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) return@withContext null
            val validUrl = normalize(url) ?: return@withContext null
            val key = md5(validUrl)
            val ext =
                validUrl.substringBefore('?').substringAfterLast('.', "jpg").take(4).lowercase()
            val targetFile = File(cacheDir, "$key.$ext")

            if (targetFile.exists()) {
                if (isCachedFileValid(targetFile)) {
                    return@withContext targetFile
                } else {
                    L.w(
                        "Existing cached cover is corrupted or truncated, evicting: ${targetFile.name}"
                    )
                    targetFile.delete()
                }
            }

            val bytes =
                downloadValidated(validUrl, explicitAuth ?: resolveAuthHeader())
                    ?: return@withContext null

            val tempFile = File(cacheDir, "$key.tmp")
            try {
                FileOutputStream(tempFile).use { output ->
                    output.write(bytes)
                    output.flush()
                }
                if (tempFile.length() > 0) {
                    if (targetFile.exists()) targetFile.delete()
                    if (tempFile.renameTo(targetFile)) {
                        return@withContext targetFile
                    } else if (targetFile.exists()) {
                        return@withContext targetFile
                    }
                }
            } catch (e: Exception) {
                L.w(e, "Error writing cached cover for $url")
                if (targetFile.exists()) targetFile.delete()
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }
            null
        }

    suspend fun openStreamInternal(
        url: String,
        explicitAuth: String? = null,
        persist: Boolean = true,
    ): InputStream? =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) return@withContext null
            if (!persist) {
                val validUrl = normalize(url) ?: return@withContext null
                val bytes =
                    downloadValidated(validUrl, explicitAuth ?: resolveAuthHeader())
                        ?: return@withContext null
                return@withContext bytes.inputStream()
            }
            val file = getCachedFileInternal(url, explicitAuth) ?: return@withContext null
            try {
                FileInputStream(file)
            } catch (e: Exception) {
                L.w(e, "Failed to open cached cover file for $url")
                null
            }
        }

    /** 清空 WebDAV 封面缓存 */
    fun clearCache() {
        try {
            cacheDir.listFiles()?.forEach { it.delete() }
            L.d("WebDAV cover cache directory cleared")
        } catch (e: Exception) {
            L.w(e, "Error clearing WebDAV cover cache")
        }
    }

    suspend fun pruneTo(coverUrls: Set<String>): Long =
        withContext(Dispatchers.IO) {
            val allowed = HashSet<String>(coverUrls.size * 2)
            for (url in coverUrls) {
                allowed += md5(normalize(url) ?: url)
                allowed += md5(url)
            }

            var freed = 0L
            var removed = 0
            cacheDir.listFiles()?.forEach { file ->
                if (!file.isFile || file.name.endsWith(".tmp")) return@forEach
                if (file.name.substringBefore('.') in allowed) return@forEach
                val size = file.length()
                if (file.delete()) {
                    freed += size
                    removed++
                }
            }
            if (removed > 0) {
                L.i("Pruned $removed stale cover cache files, freed $freed bytes")
            }
            freed
        }

    /** 剔除指定 URL 的封面缓存 */
    fun evict(url: String) {
        try {
            val key = md5(normalize(url) ?: url)
            cacheDir.listFiles { _, name -> name.startsWith(key) }?.forEach { it.delete() }
        } catch (e: Exception) {
            L.w(e, "Error evicting cover cache for $url")
        }
    }

    private fun resolveAuthHeader(): String? {
        val u = webDavSettings.username
        val p = webDavSettings.password
        return if (u.isNotBlank() || p.isNotBlank()) {
            Credentials.basic(u, p)
        } else null
    }

    companion object {
        @Volatile var instance: WebDavCoverCache? = null

        private const val MAX_DOWNLOAD_BYTES = 48L * 1024 * 1024

        fun coverDir(context: Context): File =
            File(context.cacheDir, "webdav_covers").apply { if (!exists()) mkdirs() }

        fun coverFiles(context: Context): List<File> =
            coverDir(context).listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()

        suspend fun openStream(url: String, explicitAuth: String? = null): InputStream? {
            return instance?.openStreamInternal(url, explicitAuth)
                ?: fallbackOpenStream(url, explicitAuth)
        }

        suspend fun getCachedFile(url: String, explicitAuth: String? = null): File? {
            return instance?.getCachedFileInternal(url, explicitAuth)
        }

        fun clearAll() {
            instance?.clearCache()
        }

        fun evictUrl(url: String) {
            instance?.evict(url)
        }

        fun fileNameFor(url: String): String {
            val validUrl = normalizeRemoteUrl(url) ?: url
            val key = md5(validUrl)
            val rawExt =
                validUrl
                    .substringBefore('?')
                    .substringAfterLast('/')
                    .substringAfterLast('.', "")
                    .lowercase()
                    .take(4)
            val ext = if (rawExt.matches(SAFE_COVER_EXT_REGEX)) rawExt else "jpg"
            return "$key.$ext"
        }

        private val SAFE_COVER_EXT_REGEX = Regex("^[a-z0-9]{1,4}$")

        private fun md5(input: String): String {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(input.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }
        }

        private suspend fun fallbackOpenStream(url: String, explicitAuth: String?): InputStream? =
            withContext(Dispatchers.IO) {
                try {
                    val validUrl = normalizeRemoteUrl(url) ?: return@withContext null
                    val isCloud139 = Cloud139Url.isCloud139Url(validUrl)
                    val fetchUrl =
                        if (isCloud139) {
                            Cloud139Client.resolveUrlSuspend(validUrl) ?: return@withContext null
                        } else {
                            validUrl
                        }
                    val effectiveAuth = if (isCloud139) null else explicitAuth
                    val req =
                        Request.Builder()
                            .url(fetchUrl)
                            .apply {
                                if (effectiveAuth != null) header("Authorization", effectiveAuth)
                            }
                            .build()
                    val resp = OkHttpClient().newCall(req).execute()
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body ?: return@withContext null
                    val bytes = body.byteStream().use { it.readBytes() }
                    val expectedLength = body.contentLength()
                    if (expectedLength > 0 && bytes.size.toLong() < expectedLength)
                        return@withContext null
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
                    bytes.inputStream()
                } catch (e: Exception) {
                    null
                }
            }
    }
}
