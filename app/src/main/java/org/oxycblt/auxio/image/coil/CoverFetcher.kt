/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * CoverFetcher.kt is part of Auxio.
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

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer as CoilKeyer
import coil3.request.Options
import java.io.IOException
import javax.inject.Inject
import okio.FileSystem
import okio.buffer
import okio.source
import org.oxycblt.auxio.image.covers.NullCover
import org.oxycblt.musikr.covers.Cover

class CoverFetcher private constructor(private val cover: Cover) : Fetcher {
    override suspend fun fetch(): FetchResult {
        // 打不开就抛，不能 return null。Coil 把 null 读成「这个 fetcher 不吃这份数据」，会从下一个
        // factory 继续找，全链拒收后抛出 "Unable to create a fetcher that supports: <cover>"，
        // 于是封面文件被删、云盘 404 都被说成是客户端不支持这个对象。
        val stream =
            cover.open()
                ?: throw IOException(
                    if (cover is NullCover) {
                        "Cover loading is off (CoverMode.OFF), nothing to decode"
                    } else {
                        "Unable to open cover stream: " +
                            "${cover::class.java.simpleName}#${cover.id}"
                    }
                )
        return SourceFetchResult(
            source = ImageSource(stream.source().buffer(), FileSystem.SYSTEM, null),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    class Factory @Inject constructor() : Fetcher.Factory<Cover> {
        override fun create(data: Cover, options: Options, imageLoader: ImageLoader) =
            CoverFetcher(data)
    }

    class Keyer @Inject constructor() : CoilKeyer<Cover> {
        override fun key(data: Cover, options: Options) = "${data.id}&${options.size}&${options.scale}"
    }
}
