/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavCoverSetter.kt is part of Auxio.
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

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil3.ImageLoader
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.covers.CoverCollection
import timber.log.Timber as L

/** 手动把一张插画设为专辑封面：字节覆盖写回云盘专辑目录的 cover.jpg（用户选择优先，不像自动抓取 那样留旧），随后当场换掉内存里的专辑/歌曲封面并落缓存，免一次全量重扫。 */
@Singleton
class WebDavCoverSetter
@Inject
constructor(
    private val doujinMetaLoader: DoujinMetaLoader,
    private val musicRepository: MusicRepository,
    private val webDavCoverCache: WebDavCoverCache,
    private val imageLoader: ImageLoader,
) {
    private val _coverChanged = MutableSharedFlow<Music.UID>(extraBufferCapacity = 16)

    /** 封面换好后通知还开着的界面重绑；列表等其余界面走各自的刷新时机。 */
    val coverChanged: SharedFlow<Music.UID> = _coverChanged.asSharedFlow()

    suspend fun setFromImage(album: Album, item: ExtraMediaItem, log: (String) -> Unit): Boolean {
        val dir = doujinMetaLoader.metadataRootUrl(album)
        if (dir == null || !dir.startsWith("http")) {
            log("这张专辑不在云盘上，没法写封面")
            return false
        }
        val sourceCover = item.coilData as? WebDavCover
        val sourceUrl = sourceCover?.url ?: item.uri.toString()
        if (!sourceUrl.startsWith("http")) {
            log("这张图不是云盘文件，取不到字节")
            return false
        }
        if (QuarkUrl.isQuarkUrl(sourceUrl)) {
            applyCover(album, WebDavCover(sourceUrl))
            L.i("Manual cover set for %s from Quark %s", album.uid, sourceUrl)
            return true
        }
        val raw =
            doujinMetaLoader.downloadImage(sourceUrl, item.authHeader ?: sourceCover?.authHeader)
        if (raw == null) {
            log("原图下载失败，封面没换")
            return false
        }
        val jpeg = encodeCoverJpeg(raw)
        if (jpeg == null) {
            log("原图读不出位图，封面没换")
            return false
        }
        val target = "$dir/cover.jpg"
        val resolvedTarget =
            if (Cloud139Url.isCloud139Url(target)) {
                doujinMetaLoader.putBytesAndResolveUrl(target, jpeg)
            } else if (doujinMetaLoader.putBytes(target, jpeg)) {
                target
            } else {
                null
            }
        if (resolvedTarget == null) {
            log("封面写回云盘失败")
            return false
        }

        val cover = WebDavCover(resolvedTarget, item.authHeader ?: sourceCover?.authHeader)
        applyCover(album, cover)
        L.i("Manual cover set for %s from %s", album.uid, sourceUrl)
        return true
    }

    /**
     * DLsite 抓取写回 cover.jpg 后即时刷新本进程内的封面，免一次「更新曲库」。
     *
     * 抓取写盘发生在 [org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader.writeBack] 里，它只写云盘、 不碰内存封面；而
     * WebDavCover 的 id 与磁盘缓存键都只认 URL，cover.jpg 内容换了但地址没变， 必须把两层缓存都清掉再重绑，才能看到新图。[coverUrl]
     * 就是刚写回（或本就存在）的 cover.jpg 地址。
     */
    suspend fun applyFetchedCover(album: Album, coverUrl: String) {
        if (!coverUrl.startsWith("http")) return
        applyCover(album, WebDavCover(coverUrl))
        L.i("Applied fetched cover for %s from %s", album.uid, coverUrl)
    }

    /** 内存替换 + 清两层缓存 + 落盘 + 通知订阅界面重绑。 */
    private suspend fun applyCover(album: Album, cover: WebDavCover) {
        if (album is WebDavAlbum) {
            album.covers = CoverCollection.from(listOf(cover))
            for (song in album.songs) {
                (song as? WebDavSong)?.cover = cover
            }
        }
        // 地址没变、内容变了：两层缓存都得清，否则绑上去的还是旧图
        webDavCoverCache.evict(cover.url)
        imageLoader.memoryCache?.clear()
        musicRepository.persistWebDavLibrary()
        _coverChanged.tryEmit(album.uid)
    }

    /** 插画可能是几十兆像素的 PNG，直接当 cover.jpg 会让每个列表/通知都去解巨图。 统一重编码成最长边不超过 [COVER_MAX_EDGE] 的 JPEG。 */
    internal fun encodeCoverJpeg(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > COVER_MAX_EDGE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val out = ByteArrayOutputStream()
        val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return if (ok) out.toByteArray() else null
    }

    private companion object {
        const val COVER_MAX_EDGE = 2048
    }
}
