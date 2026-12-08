/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmbClient.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File as IoFile
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.settings.WebDavSettings
import timber.log.Timber as L

data class SmbConnConfig(
    val host: String,
    val port: Int = 445,
    val share: String,
    val username: String = "",
    val password: String = "",
    val domain: String = "",
    val guest: Boolean = false,
)

data class SmbEntry(
    val name: String,
    val isFolder: Boolean,
    val size: Long,
    val modifiedMs: Long,
)

data class SmbOpenStream(
    val stream: InputStream,
    val contentLength: Long,
    val closeable: Closeable,
)

/**
 * 局域网 SMB / NAS 直连客户端（基于 SMBJ，支持 SMB 2.0.2 - 3.1.1）。
 *
 * 维护可复用的 [Connection] / [Session] / [DiskShare]，遇到切网、NAS 休眠等传输异常时自动重建连接并重试一次。
 */
@Singleton
class SmbClient
internal constructor(
    private val webDavSettings: WebDavSettings,
    registerAsGlobal: Boolean,
) {
    @Inject
    constructor(webDavSettings: WebDavSettings) : this(webDavSettings, registerAsGlobal = true)

    init {
        if (registerAsGlobal) {
            instance = this
        }
    }

    private data class CachedHolder(
        val generation: Long,
        val config: SmbConnConfig,
        val client: SMBClient,
        val connection: Connection,
        val session: Session,
        val share: DiskShare,
    ) {
        val activeUsers = AtomicInteger(0)
        @Volatile var retired = false
        @Volatile var closed = false

        fun closeOnce() {
            if (closed) return
            closed = true
            runCatching { share.close() }
            runCatching { session.close() }
            runCatching { connection.close() }
            runCatching { client.close() }
        }
    }

    private val lock = Any()
    private val generationSeq = AtomicLong(0L)
    @Volatile private var holder: CachedHolder? = null

    fun currentConfig(shareOverride: String? = null): SmbConnConfig {
        val share = shareOverride?.trim()?.takeIf { it.isNotEmpty() } ?: webDavSettings.smbShare
        return SmbConnConfig(
            host = webDavSettings.smbHost.trim(),
            port = webDavSettings.smbPort,
            share = share.trim(),
            username = webDavSettings.smbUsername.trim(),
            password = webDavSettings.smbPassword,
            domain = webDavSettings.smbDomain.trim(),
            guest = webDavSettings.smbGuest,
        )
    }

    private fun buildSmbConfig(): SmbConfig =
        SmbConfig.builder()
            .withSecurityProvider(AndroidSmbSecurityProvider())
            .withTimeout(15, TimeUnit.SECONDS)
            .withSoTimeout(30, TimeUnit.SECONDS)
            .withMultiProtocolNegotiate(true)
            .build()

    private fun authContextFor(config: SmbConnConfig): AuthenticationContext {
        if (config.guest) {
            return AuthenticationContext.guest()
        }
        if (config.username.isBlank() && config.password.isEmpty()) {
            return AuthenticationContext.anonymous()
        }
        return AuthenticationContext(
            config.username,
            config.password.toCharArray(),
            config.domain.ifBlank { null },
        )
    }

    private fun connectNewHolder(config: SmbConnConfig): CachedHolder {
        require(config.host.isNotBlank()) { "SMB 服务器地址不能为空" }
        require(config.share.isNotBlank()) { "SMB 共享名不能为空" }
        val client = SMBClient(buildSmbConfig())
        try {
            val connection = client.connect(config.host, config.port)
            val session = connection.authenticate(authContextFor(config))
            val share =
                session.connectShare(config.share) as? DiskShare
                    ?: throw IOException("共享 ${config.share} 不是磁盘共享目录")
            return CachedHolder(
                generation = generationSeq.incrementAndGet(),
                config = config,
                client = client,
                connection = connection,
                session = session,
                share = share,
            )
        } catch (e: Exception) {
            runCatching { client.close() }
            throw e
        }
    }

    private fun acquireHolder(config: SmbConnConfig): CachedHolder {
        synchronized(lock) {
            val existing = holder
            if (
                existing != null &&
                    !existing.retired &&
                    !existing.closed &&
                    existing.config == config &&
                    existing.connection.isConnected &&
                    existing.share.isConnected
            ) {
                existing.activeUsers.incrementAndGet()
                return existing
            }
            if (existing != null) {
                holder = null
                existing.retired = true
                if (existing.activeUsers.get() == 0) {
                    existing.closeOnce()
                }
            }
            val created = connectNewHolder(config)
            created.activeUsers.incrementAndGet()
            holder = created
            return created
        }
    }

    private fun releaseHolder(h: CachedHolder) {
        val remaining = h.activeUsers.decrementAndGet()
        if (remaining <= 0 && h.retired) {
            synchronized(lock) {
                if (h.retired && h.activeUsers.get() <= 0) {
                    h.closeOnce()
                }
            }
        }
    }

    private fun retireHolder(failed: CachedHolder) {
        synchronized(lock) {
            if (holder === failed) {
                holder = null
            }
            failed.retired = true
            if (failed.activeUsers.get() <= 0) {
                failed.closeOnce()
            }
        }
    }

    private fun <T> withDiskShare(
        config: SmbConnConfig,
        block: (DiskShare) -> T,
    ): T {
        val first = acquireHolder(config)
        return try {
            block(first.share)
        } catch (e: Exception) {
            if (!shouldResetConnection(e)) {
                throw e
            }
            L.w(e, "SMB transport/session error (gen=${first.generation}), retiring holder and retrying once")
            retireHolder(first)
            val second = acquireHolder(config)
            try {
                block(second.share)
            } finally {
                releaseHolder(second)
            }
        } finally {
            releaseHolder(first)
        }
    }

    fun closeCachedConnection() {
        synchronized(lock) {
            val current = holder ?: return
            holder = null
            current.retired = true
            if (current.activeUsers.get() <= 0) {
                current.closeOnce()
            }
        }
    }

    /** 测试临时连接与根目录可读性，成功返回首层过滤后条目数。 */
    suspend fun testConnection(config: SmbConnConfig, rootPath: String): Int =
        withContext(Dispatchers.IO) {
            val cleanHost = config.host.trim()
            val cleanShare = config.share.trim()
            require(cleanHost.isNotEmpty()) { "请输入服务器 IP 或主机名" }
            require(cleanShare.isNotEmpty()) { "请输入共享名称（Share）" }

            val client = SMBClient(buildSmbConfig())
            try {
                client.connect(cleanHost, config.port).use { conn ->
                    conn.authenticate(authContextFor(config)).use { session ->
                        val share =
                            session.connectShare(cleanShare) as? DiskShare
                                ?: throw IOException("共享 \"$cleanShare\" 不是可用的文件夹共享")
                        share.use { diskShare ->
                            val smbPath = SmbUrl.toSmbPath(SmbUrl.normalizeRootPath(rootPath))
                            val entries =
                                diskShare.list(smbPath).filter { info ->
                                    !isIgnoredEntryName(info.fileName)
                                }
                            entries.size
                        }
                    }
                }
            } finally {
                runCatching { client.close() }
            }
        }

    /** 列出共享内指定相对目录的子项。 */
    fun listDirectory(
        relativeDir: String,
        configOverride: SmbConnConfig? = null,
    ): List<SmbEntry> {
        val cfg = configOverride ?: currentConfig()
        val smbPath = SmbUrl.toSmbPath(relativeDir)
        return withDiskShare(cfg) { diskShare ->
            diskShare
                .list(smbPath)
                .asSequence()
                .filter { !isIgnoredEntryName(it.fileName) }
                .map { info ->
                    val isDir =
                        EnumWithValue.EnumUtils.isSet(
                            info.fileAttributes,
                            FileAttributes.FILE_ATTRIBUTE_DIRECTORY,
                        )
                    val modifiedMs = info.lastWriteTime?.toEpochMillis() ?: 0L
                    SmbEntry(
                        name = info.fileName,
                        isFolder = isDir,
                        size = if (isDir) 0L else info.endOfFile.coerceAtLeast(0L),
                        modifiedMs = modifiedMs,
                    )
                }
                .toList()
        }
    }

    /** 读取指定偏移与长度的字节（供音频标签与头尾解析使用）。 */
    fun readRange(
        shareName: String,
        relativePath: String,
        offset: Long,
        length: Int,
    ): ByteArray {
        if (offset < 0L || length <= 0) return ByteArray(0)
        val cfg = currentConfig(shareName)
        val smbPath = SmbUrl.toSmbPath(relativePath)
        if (smbPath.isEmpty()) return ByteArray(0)
        return withDiskShare(cfg) { diskShare ->
            openReadOnlyFile(diskShare, smbPath).use { file ->
                val fileSize = file.fileInformation.standardInformation.endOfFile
                if (offset >= fileSize) return@use ByteArray(0)
                val targetLen = minOf(length.toLong(), fileSize - offset).toInt()
                if (targetLen <= 0) return@use ByteArray(0)
                val out = ByteArray(targetLen)
                var totalRead = 0
                while (totalRead < targetLen) {
                    val read =
                        file.read(
                            out,
                            offset + totalRead,
                            totalRead,
                            targetLen - totalRead,
                        )
                    if (read <= 0) break
                    totalRead += read
                }
                if (totalRead == targetLen) out else out.copyOf(totalRead)
            }
        }
    }

    /** 读取完整小文件字节（供封面缓存、Coil 特典图等使用）。 */
    fun readAllBytes(
        shareName: String,
        relativePath: String,
        maxBytes: Int,
    ): ByteArray? {
        val cfg = currentConfig(shareName)
        val smbPath = SmbUrl.toSmbPath(relativePath)
        if (smbPath.isEmpty()) return null
        return withDiskShare(cfg) { diskShare ->
            openReadOnlyFile(diskShare, smbPath).use { file ->
                val fileSize = file.fileInformation.standardInformation.endOfFile
                if (fileSize <= 0L || fileSize > maxBytes.toLong()) return@use null
                val targetLen = fileSize.toInt()
                val out = ByteArray(targetLen)
                var totalRead = 0
                while (totalRead < targetLen) {
                    val read =
                        file.read(
                            out,
                            totalRead.toLong(),
                            totalRead,
                            targetLen - totalRead,
                        )
                    if (read <= 0) break
                    totalRead += read
                }
                if (totalRead == targetLen) out else out.copyOf(totalRead)
            }
        }
    }

    /** 检查共享内指定相对路径的文件是否存在。 */
    fun fileExists(shareName: String, relativePath: String): Boolean {
        val cfg = currentConfig(shareName)
        val smbPath = SmbUrl.toSmbPath(relativePath)
        if (smbPath.isEmpty()) return false
        return withDiskShare(cfg) { diskShare -> diskShare.fileExists(smbPath) }
    }

    /** 流式复制共享内文件到本地文件（适合 PDF、视频或大文件外部打开）。 */
    fun copyToFile(
        shareName: String,
        relativePath: String,
        destFile: IoFile,
        maxBytes: Long = Long.MAX_VALUE,
    ) {
        val cfg = currentConfig(shareName)
        val smbPath = SmbUrl.toSmbPath(relativePath)
        if (smbPath.isEmpty()) throw IOException("无效的 SMB 文件路径")
        withDiskShare(cfg) { diskShare ->
            openReadOnlyFile(diskShare, smbPath).use { file ->
                val fileSize = file.fileInformation.standardInformation.endOfFile
                if (fileSize > maxBytes) {
                    throw IOException("SMB 文件大小超出上限: $fileSize > $maxBytes")
                }
                val buf = ByteArray(STREAM_CHUNK_BYTES)
                var offset = 0L
                FileOutputStream(destFile).use { out ->
                    while (true) {
                        val read = file.read(buf, offset, 0, buf.size)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        offset += read
                    }
                    out.flush()
                }
            }
        }
    }

    /** 有界读取小文本文件（如 TXT、LRC、dlsite.json），区分 404 不存在与网络异常。 */
    fun readTextBounded(
        shareName: String,
        relativePath: String,
        maxBytes: Int,
    ): Pair<Int, ByteArray?> {
        val cfg = currentConfig(shareName)
        val smbPath = SmbUrl.toSmbPath(relativePath)
        if (smbPath.isEmpty()) return 404 to null
        return withDiskShare(cfg) { diskShare ->
            if (!diskShare.fileExists(smbPath)) {
                return@withDiskShare 404 to null
            }
            openReadOnlyFile(diskShare, smbPath).use { file ->
                val buf = ByteArray(8192)
                val out = ByteArrayOutputStream()
                var offset = 0L
                var remaining = maxBytes
                while (remaining > 0) {
                    val toRead = minOf(buf.size, remaining)
                    val read = file.read(buf, offset, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    offset += read
                    remaining -= read
                }
                200 to out.toByteArray()
            }
        }
    }

    /** 覆盖写入字节到共享内指定路径（如写回 dlsite.json 或 cover.jpg）。 */
    fun writeBytes(
        shareName: String,
        relativePath: String,
        bytes: ByteArray,
    ) {
        val cfg = currentConfig(shareName)
        val smbPath = SmbUrl.toSmbPath(relativePath)
        if (smbPath.isEmpty()) throw IOException("无效的 SMB 写入路径")
        withDiskShare(cfg) { diskShare ->
            diskShare
                .openFile(
                    smbPath,
                    EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.DELETE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OVERWRITE_IF,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE),
                )
                .use { file ->
                    var offset = 0
                    while (offset < bytes.size) {
                        val chunkLen = minOf(WRITE_CHUNK_BYTES, bytes.size - offset)
                        val written = file.write(bytes, offset.toLong(), offset, chunkLen).toInt()
                        if (written <= 0) {
                            throw IOException("SMB 写入中断（已写 $offset / ${bytes.size} 字节）")
                        }
                        offset += written
                    }
                }
        }
    }

    /** 打开支持随机偏移起始位置的 SMB 流（供 ExoPlayer/Media3 播放与拖拽 Seek）。 */
    fun openSeekableStream(
        shareName: String,
        relativePath: String,
        startOffset: Long,
        requestedLength: Long,
    ): SmbOpenStream {
        val cfg = currentConfig(shareName)
        val smbPath = SmbUrl.toSmbPath(relativePath)
        val streamHolder = acquireHolder(cfg)
        val file =
            try {
                openReadOnlyFile(streamHolder.share, smbPath)
            } catch (e: Exception) {
                releaseHolder(streamHolder)
                throw e
            }
        try {
            val totalSize = file.fileInformation.standardInformation.endOfFile
            if (startOffset < 0L || (totalSize > 0L && startOffset > totalSize)) {
                throw IOException("SMB seek offset out of range: $startOffset / $totalSize")
            }
            val remaining =
                if (requestedLength >= 0L) {
                    minOf(requestedLength, (totalSize - startOffset).coerceAtLeast(0L))
                } else {
                    (totalSize - startOffset).coerceAtLeast(0L)
                }
            val released = AtomicBoolean(false)
            val releaseOnce = {
                if (released.compareAndSet(false, true)) {
                    runCatching { file.close() }
                    releaseHolder(streamHolder)
                }
            }
            val stream = SmbBufferedInputStream(file, startOffset, remaining, releaseOnce)
            return SmbOpenStream(
                stream = stream,
                contentLength = remaining,
                closeable = Closeable { releaseOnce() },
            )
        } catch (e: Exception) {
            runCatching { file.close() }
            releaseHolder(streamHolder)
            throw e
        }
    }

    private fun openReadOnlyFile(diskShare: DiskShare, smbPath: String): SmbFile =
        diskShare.openFile(
            smbPath,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )

    private class SmbBufferedInputStream(
        private val file: SmbFile,
        initialOffset: Long,
        private var remaining: Long,
        private val onClose: () -> Unit,
    ) : InputStream() {
        private var fileOffset = initialOffset
        private val chunkBuf = ByteArray(STREAM_CHUNK_BYTES)
        private var chunkPos = 0
        private var chunkLen = 0
        private var closed = false

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n == -1) -1 else (single[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed) throw IOException("SMB stream already closed")
            if (len == 0) return 0
            if (remaining <= 0L) return -1

            if (chunkPos >= chunkLen) {
                val toFetch = minOf(chunkBuf.size.toLong(), remaining).toInt()
                val fetched = file.read(chunkBuf, fileOffset, 0, toFetch)
                if (fetched <= 0) {
                    remaining = 0L
                    return -1
                }
                fileOffset += fetched
                chunkPos = 0
                chunkLen = fetched
            }

            val avail = chunkLen - chunkPos
            val copyLen = minOf(avail, len, remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            System.arraycopy(chunkBuf, chunkPos, b, off, copyLen)
            chunkPos += copyLen
            remaining -= copyLen
            return copyLen
        }

        override fun close() {
            if (!closed) {
                closed = true
                onClose()
            }
        }
    }

    companion object {
        private const val STREAM_CHUNK_BYTES = 128 * 1024
        private const val WRITE_CHUNK_BYTES = 64 * 1024

        @Volatile
        var instance: SmbClient? = null
            private set

        internal fun shouldResetConnection(e: Throwable): Boolean {
            if (e is SMBApiException) {
                return when (e.status) {
                    NtStatus.STATUS_USER_SESSION_DELETED,
                    NtStatus.STATUS_NETWORK_NAME_DELETED,
                    NtStatus.STATUS_CONNECTION_DISCONNECTED,
                    NtStatus.STATUS_FILE_CLOSED,
                    NtStatus.STATUS_NETWORK_SESSION_EXPIRED -> true
                    else -> false
                }
            }
            return e is TransportException || e is SMBRuntimeException || e is IOException
        }

        internal fun isIgnoredEntryName(name: String): Boolean {
            if (name == "." || name == "..") return true
            val lower = name.lowercase(Locale.ROOT)
            return lower == "@eadir" ||
                lower == "#recycle" ||
                lower == "\$recycle.bin" ||
                lower == "system volume information" ||
                lower == ".ds_store" ||
                lower.startsWith(".trash")
        }
    }
}
