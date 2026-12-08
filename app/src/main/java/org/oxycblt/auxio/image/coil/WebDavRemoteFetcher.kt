/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavRemoteFetcher.kt is part of Auxio.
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
 
package org.oxycblt.auxio.image.coil

import coil3.Extras
import coil3.ImageLoader
import coil3.Uri as CoilUri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer as CoilKeyer
import coil3.request.ImageRequest
import coil3.request.Options
import java.io.IOException
import javax.inject.Inject
import okio.FileSystem
import okio.buffer
import okio.source
import org.oxycblt.auxio.webdav.WebDavCoverCache
import org.oxycblt.auxio.webdav.normalizeRemoteUrl

val EXTRA_AUTH_HEADER = Extras.Key(default = "")

fun ImageRequest.Builder.addHeader(name: String, value: String): ImageRequest.Builder {
    if (name.equals("Authorization", ignoreCase = true)) {
        extras.set(EXTRA_AUTH_HEADER, value)
    }
    return this
}

/**
 * 云盘特典图的唯一 http 抓取器。
 *
 * 不需要再为 String / android.net.Uri 各注册一个：Coil 3.4.0 的 StringMapper 与 AndroidUriMapper
 * 在自定义组件之后追加，会把这两种形状无条件折成 [CoilUri]，抓取器查找和缓存键都只看折完之后的 [CoilUri]（RealImageLoader.addCommonComponents
 * / MemoryCacheService 用的是 mappedData）。
 *
 * 封面不走这里：封面以 [org.oxycblt.musikr.covers.Cover] 对象经 CoverFetcher 进来，所以这条路径
 * 不落磁盘缓存（[WebDavCoverCache.openStreamInternal] 的 persist=false）。
 */
class WebDavCoilUriFetcher
private constructor(
    private val uri: CoilUri,
    private val coverCache: WebDavCoverCache,
    private val authHeader: String? = null,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val rawUrl = uri.toString()
        // 失败一律抛异常，绝不 return null。Coil 把 null 读成「这个 fetcher 不吃这份数据」，
        // 会从下一个 factory 继续找（EngineInterceptor.fetch 的 while 循环），而 http 地址后面
        // 只剩 file/content/asset 之类的 factory，全部拒收，最后抛出
        // "Unable to create a fetcher that supports: <url>"——把 404、鉴权失败、位图校验不过
        // 统统伪装成「客户端不支持这个地址」，正是这次误报的成因。
        val validUrl =
            normalizeRemoteUrl(rawUrl) ?: throw IOException("Malformed WebDAV image URL: $rawUrl")
        val stream =
            coverCache.openStreamInternal(validUrl, explicitAuth = authHeader, persist = false)
                ?: throw IOException(
                    "WebDAV image unavailable: $validUrl (HTTP 状态与校验结果见 WebDavCoverCache 日志)"
                )
        return SourceFetchResult(
            source = ImageSource(stream.source().buffer(), FileSystem.SYSTEM, null),
            mimeType = null,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory @Inject constructor(private val coverCache: WebDavCoverCache) :
        Fetcher.Factory<CoilUri> {
        override fun create(data: CoilUri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val scheme = data.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val auth = options.extras[EXTRA_AUTH_HEADER]?.takeIf { it.isNotEmpty() }
            return WebDavCoilUriFetcher(data, coverCache, auth)
        }
    }

    class Keyer @Inject constructor() : CoilKeyer<CoilUri> {
        override fun key(data: CoilUri, options: Options): String? {
            val scheme = data.scheme?.lowercase()
            return if (scheme == "http" || scheme == "https") "$data&${options.size}" else null
        }
    }
}
