/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LocalDoujinStore.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav.doujin

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import org.oxycblt.auxio.detail.extra.AlbumExtraMediaResolver
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.fs.Volume
import timber.log.Timber as L

/**
 * 本地曲库的 DLsite 记录。
 *
 * 云端那一份写在作品目录的 `dlsite.json` 里，本地曲库没有这样一处可写目录——SAF 授权才可能写， MediaStore 模式连目录写权限都没有——所以本地记录统一存在 App
 * 私有索引里，键是专辑所在的 文件夹（卷 + 相对路径）。存的是 dlsite.json 的**原文**而不是解析结果：手机补抓时仍要走
 * [DlsiteRecord.mergeKeepOld]，原文才保得住购买信息、手填项这些手机抓不到的字段。
 *
 * 文件是 NDJSON，一行一条 `{"k":目录键,"v":记录原文}`；写入先落临时文件再改名，中途掉电不会 留下半截索引。
 */
@Singleton
class LocalDoujinStore @Inject constructor(@ApplicationContext context: Context) {

    private val file = File(context.filesDir, FILE_NAME)
    private val lock = Any()

    private var loaded = false
    private val raw = HashMap<String, String>()
    private val parsed = HashMap<String, DoujinMeta?>()
    private val folderKeys = ConcurrentHashMap<String, String>()

    /** 专辑所在的文件夹，用来在索引里认领一条记录；拿不到路径（极端情况）时返回 null。 */
    fun folderKey(album: Album): String? {
        folderKeys[album.uid.toString()]?.let {
            return it
        }
        val song = album.songs.firstOrNull() ?: return null
        val key =
            if (album is WebDavAlbum) {
                val rawUri = song.uri.toString()
                val isZip = ZipUrl.isZipUrl(rawUri)
                val uriStr = if (isZip) ZipUrl.extractRootArchiveUrl(rawUri) ?: rawUri else rawUri
                if (Cloud139Url.isCloud139Url(uriStr)) {
                    val fullRel = Cloud139Url.extractRelativePath(uriStr).trimEnd('/')
                    val rel = if (isZip) fullRel else fullRel.substringBeforeLast('/').trimEnd('/')
                    val lastSeg = rel.substringAfterLast('/')
                    val normDir =
                        if (!isZip && AlbumExtraMediaResolver.isDiscSubDir(lastSeg)) {
                            rel.substringBeforeLast('/').trimEnd('/')
                        } else {
                            rel
                        }
                    "cloud139|$normDir"
                } else if (SmbUrl.isSmbUrl(uriStr)) {
                    val share = SmbUrl.extractShare(uriStr).orEmpty()
                    val fullRel = SmbUrl.extractRelativePath(uriStr).trimEnd('/')
                    val rel = if (isZip) fullRel else fullRel.substringBeforeLast('/').trimEnd('/')
                    val lastSeg = rel.substringAfterLast('/')
                    val normDir =
                        if (!isZip && AlbumExtraMediaResolver.isDiscSubDir(lastSeg)) {
                            rel.substringBeforeLast('/').trimEnd('/')
                        } else {
                            rel
                        }
                    "smb|$share|$normDir"
                } else if (QuarkUrl.isQuarkUrl(uriStr)) {
                    val fullRel = QuarkUrl.extractRelativePath(uriStr).trimEnd('/')
                    val rel = if (isZip) fullRel else fullRel.substringBeforeLast('/').trimEnd('/')
                    val lastSeg = rel.substringAfterLast('/')
                    val normDir =
                        if (!isZip && AlbumExtraMediaResolver.isDiscSubDir(lastSeg)) {
                            rel.substringBeforeLast('/').trimEnd('/')
                        } else {
                            rel
                        }
                    "quark|$normDir"
                } else {
                    val parent = if (isZip) uriStr.trimEnd('/') else uriStr.substringBeforeLast('/').trimEnd('/')
                    val lastSeg = parent.substringAfterLast('/')
                    val normDir =
                        if (!isZip && AlbumExtraMediaResolver.isDiscSubDir(lastSeg)) {
                            parent.substringBeforeLast('/').trimEnd('/')
                        } else {
                            parent
                        }
                    "webdav|$normDir"
                }
            } else {
                val dir = song.path.directory
                "${volumeKey(dir.volume)}|${dir.components.unixString}"
            }
        folderKeys[album.uid.toString()] = key
        return key
    }

    /** 这条专辑的 DLsite 记录；没有记录、或记录读不出来时为 null。 */
    fun lookup(album: Album): DoujinMeta? {
        val key = folderKey(album) ?: return null
        synchronized(lock) {
            ensureLoaded()
            if (parsed.containsKey(key)) {
                return parsed[key]
            }
            val text = raw[key]
            if (text == null) {
                parsed[key] = null
                return null
            }
            val meta = parseDoujinJson(text)
            parsed[key] = meta
            return meta
        }
    }

    /** 记录原文，补抓时交给 [DlsiteRecord.mergeKeepOld] 保留手机看不到的旧字段。 */
    fun rawOf(album: Album): String? {
        val key = folderKey(album) ?: return null
        synchronized(lock) {
            ensureLoaded()
            return raw[key]
        }
    }

    /** 写入抓回来的记录并返回解析结果；定位不到文件夹时不落盘，避免写进一条永远读不回的记录。 */
    fun put(album: Album, json: String): DoujinMeta? {
        val key = folderKey(album) ?: return null
        val meta = parseDoujinJson(json) ?: return null
        synchronized(lock) {
            ensureLoaded()
            raw[key] = json
            parsed[key] = meta
            runCatching { save() }.onFailure { L.w(it, "本地 DLsite 索引写入失败") }
        }
        return meta
    }

    private fun volumeKey(volume: Volume): String =
        when (volume) {
            // SAF 根用 tree URI 标识，重新授权后通常不变，是这里最稳的锚点
            is Volume.ThirdParty -> volume.uri.toString()
            else -> volume.mediaStoreName ?: volume.components?.unixString ?: volume.toString()
        }

    /** 备份恢复后重新从磁盘读取本地 DLsite 资料库。 */
    fun reloadAfterRestore() {
        synchronized(lock) {
            raw.clear()
            parsed.clear()
            loaded = false
            ensureLoaded()
        }
    }

    private fun ensureLoaded() {
        if (loaded) {
            return
        }
        loaded = true
        if (!file.isFile) {
            return
        }
        runCatching {
                file.forEachLine { line ->
                    if (line.isBlank()) {
                        return@forEachLine
                    }
                    val obj = NdJson.parseObject(line)
                    val key = obj["k"] as? String ?: return@forEachLine
                    val value = obj["v"] as? String ?: return@forEachLine
                    raw[key] = value
                }
            }
            .onFailure { L.w(it, "本地 DLsite 索引读取失败，按空索引继续") }
    }

    private fun save() {
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        tmp.bufferedWriter().use { writer ->
            for ((key, value) in raw) {
                writer.write("{\"k\":")
                writer.write(NdJson.quote(key))
                writer.write(",\"v\":")
                writer.write(NdJson.quote(value))
                writer.write("}\n")
            }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                throw IllegalStateException("无法替换 $FILE_NAME")
            }
        }
    }

    companion object {
        const val FILE_NAME = "local_dlsite.ndjson"
    }
}
