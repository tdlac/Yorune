/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryBackup.kt is part of Auxio.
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

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import timber.log.Timber as L

/**
 * 曲库缓存（`webdav_library.json`）的备份与恢复。
 *
 * 这份缓存是 NDJSON，一行一条记录，**歌词正文就躺在歌曲行里**（占本机缓存 64%），行内的字节位置
 * 被用来懒读歌词。所以这里一律按字节搬运：整行读出来重新序列化会洗掉转义、也会让歌词位置对不上， 而位置对不上意味着「这首歌本来没歌词」和「我没读到」分不开——那 27MB 歌词就静默没了。
 *
 * 跨设备恢复时曲库里的地址是导出设备自己的（`http://127.0.0.1:5244`），换台设备后必须改写， 否则曲库指着一台机器自己的回环地址。改写只动 URL
 * 的**服务器前缀**（scheme://host:port）， 路径原样保留：路径是云盘上的相对位置，跟着服务器地址一起换才对。
 */
internal object WebDavLibraryBackup {
    /** 压缩包里的曲库条目名。 */
    const val ENTRY_NAME = "library.json"

    private val NEWLINE_BYTE = byteArrayOf('\n'.code.toByte())
    private const val COLON = ':'.code.toByte()
    private const val SLASH = '/'.code.toByte()
    private val KEY_TYPE = "t"
    private val KEY_URL = "url"
    private val KEY_COVER_URL = "coverUrl"
    private val REC_TYPE_SONG = "s"
    private val REC_TYPE_ALBUM = "a"

    /** 曲库条目在压缩包里的位置信息，供备份清单写给人看。 */
    class Meta(val serverPrefix: String, val songs: Int, val albums: Int)

    /**
     * 把曲库缓存写进压缩包。
     *
     * 顺带记下这份曲库用的是哪个服务器前缀（[Meta.serverPrefix]），恢复时才知道该把哪一段换掉。
     *
     * @return 曲库不存在或为空时返回 null（这台设备还没有曲库）。
     */
    fun export(zip: ZipOutputStream, source: File): Meta? {
        if (!source.isFile || source.length() == 0L) {
            return null
        }
        var songs = 0
        var albums = 0
        var serverPrefix: String? = null
        zip.putNextEntry(ZipEntry(ENTRY_NAME))
        try {
            NdJsonLineReader(FileInputStream(source)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val bytes = line.bytes
                    if (bytes.isNotEmpty()) {
                        val info = scanLine(bytes)
                        when (info.type) {
                            REC_TYPE_SONG -> {
                                songs++
                                if (serverPrefix == null) {
                                    serverPrefix = info.serverPrefix
                                }
                            }
                            REC_TYPE_ALBUM -> albums++
                        }
                    }
                    zip.write(bytes)
                    zip.write(NEWLINE_BYTE)
                }
            }
        } catch (e: Exception) {
            L.e(e, "Failed to write the WebDAV library into the backup archive")
            zip.closeEntry()
            throw e
        }
        zip.closeEntry()
        return Meta(serverPrefix.orEmpty(), songs, albums)
    }

    /**
     * 把压缩包里的曲库条目按目标服务器前缀改写后落到 [target]。
     *
     * @param sourcePrefix 曲库原来用的服务器前缀（空 = 不改写）。
     * @param targetPrefix 目标设备用的服务器前缀。
     * @return 封面缓存文件名的改名表：旧名 → 新名。服务器地址没变时是空表。
     */
    fun restore(
        source: File,
        target: File,
        sourcePrefix: String,
        targetPrefix: String,
    ): Map<String, String> {
        val renames = HashMap<String, String>()
        val rewriting = sourcePrefix.isNotEmpty() && sourcePrefix != targetPrefix
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { fos ->
            NdJsonLineReader(FileInputStream(source)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val bytes = line.bytes
                    if (bytes.isNotEmpty() && rewriting) {
                        collectCoverRename(bytes, sourcePrefix, targetPrefix, renames)
                        writeRewritten(fos, bytes, sourcePrefix, targetPrefix)
                    } else {
                        fos.write(bytes)
                    }
                    fos.write(NEWLINE_BYTE)
                }
            }
        }
        return renames
    }

    /**
     * 读一份曲库缓存的头部信息：用了哪个服务器前缀、有多少首歌。
     *
     * 恢复时要靠 [Meta.serverPrefix] 才知道该把曲库里的哪一段地址换掉 —— 换错了段， 轻则曲库指到不存在的路径，重则整份缓存作废。
     */
    fun readMeta(source: File): Meta {
        if (!source.isFile || source.length() == 0L) {
            return Meta("", 0, 0)
        }
        var songs = 0
        var albums = 0
        var serverPrefix: String? = null
        NdJsonLineReader(FileInputStream(source)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val bytes = line.bytes
                if (bytes.isEmpty()) continue
                val info = scanLine(bytes)
                when (info.type) {
                    REC_TYPE_SONG -> {
                        songs++
                        if (serverPrefix == null) {
                            serverPrefix = info.serverPrefix
                        }
                    }
                    REC_TYPE_ALBUM -> albums++
                }
            }
        }
        return Meta(serverPrefix.orEmpty(), songs, albums)
    }

    /**
     * 取出一个 URL 的服务器前缀：`scheme://host:port`，不含路径。
     *
     * 路径是云盘上的相对位置，换机器时不该跟着换；服务器地址（主机名/端口）才是要改的那一段。
     */
    fun serverPrefixOf(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) {
            return null
        }
        val pathStart = url.indexOf('/', schemeEnd + 3)
        val prefix = if (pathStart < 0) url else url.substring(0, pathStart)
        return prefix.takeIf { it.isNotEmpty() && it != "://" }
    }

    /** 一行里跟曲库备份有关的信息。 */
    private class LineInfo(val type: String, val serverPrefix: String?)

    /**
     * 取出一行的记录类型与它用的服务器前缀。
     *
     * 走结构而不是找字面量：`"url":"` 在歌词正文里也可能出现（正文里的引号是转义过的， 但正文本身可以含有这段文字），按字面量找会切错一段。
     */
    private fun scanLine(bytes: ByteArray): LineInfo {
        val out = IntArray(4)
        val matched = topLevelStringFields(bytes, bytes.size, arrayOf(KEY_TYPE, KEY_URL), out)
        if (matched < 0 || out[0] < 0) {
            return LineInfo("", null)
        }
        val type = String(bytes, out[0], out[1], StandardCharsets.ISO_8859_1)
        val prefix = if (out[2] >= 0) serverPrefixOf(bytes, out[2], out[3]) else null
        return LineInfo(type, prefix)
    }

    /**
     * 从一段原始字节里取出服务器前缀。
     *
     * 值本身是 JSON 转义过的，所以按字节找 `://` 和路径起点就行：这两处都不可能被转义破坏 （转义只影响引号、反斜杠和控制字符）。
     */
    private fun serverPrefixOf(bytes: ByteArray, start: Int, length: Int): String? {
        val end = start + length
        var i = start
        while (i + 2 < end) {
            if (bytes[i] == COLON && bytes[i + 1] == SLASH && bytes[i + 2] == SLASH) {
                var j = i + 3
                while (j < end && bytes[j] != SLASH) {
                    j++
                }
                if (j <= i + 3) {
                    return null
                }
                return String(bytes, start, j - start, StandardCharsets.ISO_8859_1)
            }
            i++
        }
        return null
    }

    /**
     * 记下这一行的封面在新旧地址下的缓存文件名。
     *
     * 封面缓存的文件名是 URL 的 md5（[WebDavCoverCache.fileNameFor]），地址一改，名字就得跟着改， 否则平板上会一张封面都命不中，只能重下 106MB。
     */
    private fun collectCoverRename(
        bytes: ByteArray,
        sourcePrefix: String,
        targetPrefix: String,
        renames: MutableMap<String, String>,
    ) {
        val out = IntArray(2)
        val matched = topLevelStringFields(bytes, bytes.size, arrayOf(KEY_COVER_URL), out)
        if (matched < 0 || out[0] < 0) {
            return
        }
        val oldUrl = unescapeJsonStringBytes(bytes.copyOfRange(out[0], out[0] + out[1]), out[1])
        if (!oldUrl.startsWith(sourcePrefix)) {
            return
        }
        val newUrl = targetPrefix + oldUrl.substring(sourcePrefix.length)
        val oldName = WebDavCoverCache.fileNameFor(oldUrl)
        val newName = WebDavCoverCache.fileNameFor(newUrl)
        if (oldName != newName) {
            renames[oldName] = newName
        }
    }

    /**
     * 把一行里的服务器前缀整段换掉，其余字节原样搬运。
     *
     * 换的是字节序列不是解析后的对象：这一行里还有歌词正文（几十 KB）和各种转义， 重新序列化会把它们洗掉。
     */
    private fun writeRewritten(
        out: OutputStream,
        bytes: ByteArray,
        sourcePrefix: String,
        targetPrefix: String,
    ) {
        val from = sourcePrefix.toByteArray(StandardCharsets.UTF_8)
        val to = targetPrefix.toByteArray(StandardCharsets.UTF_8)
        var i = 0
        while (i < bytes.size) {
            val hit = indexOf(bytes, from, i)
            if (hit < 0) {
                out.write(bytes, i, bytes.size - i)
                return
            }
            out.write(bytes, i, hit - i)
            out.write(to)
            i = hit + from.size
        }
    }

    private fun indexOf(bytes: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty() || from >= bytes.size) {
            return -1
        }
        outer@ for (i in from..bytes.size - needle.size) {
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) {
                    continue@outer
                }
            }
            return i
        }
        return -1
    }
}
