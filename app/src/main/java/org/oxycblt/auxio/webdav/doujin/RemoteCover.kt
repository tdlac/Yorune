/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * RemoteCover.kt is part of Auxio.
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

import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.musikr.covers.Cover

/**
 * 只有 URL 的封面（DLsite 的 CDN 图）。
 *
 * 本地专辑没有 `cover.jpg` 可读，抓到的封面只存在于记录里；把 URL 包成一个 [Cover] 挂到专辑上， 图片加载链路（含缓存）与标签内嵌封面就走同一条路。DLsite 不接受
 * WebDAV 的凭据，所以这里 单独用一个匿名客户端，不碰 [org.oxycblt.auxio.webdav.WebDavCoverCache] 的鉴权逻辑。
 */
internal class RemoteCover(private val url: String) : Cover {

    override val id: String = "remote_cover:${UUID.nameUUIDFromBytes(url.toByteArray())}"

    override suspend fun open(): InputStream? =
        withContext(Dispatchers.IO) {
            runCatching {
                    client
                        .newCall(
                            Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
                        )
                        .execute()
                        .use { response ->
                            if (response.isSuccessful) response.body?.bytes() else null
                        }
                }
                .getOrNull()
                ?.inputStream()
        }

    override fun equals(other: Any?) = other is RemoteCover && url == other.url

    override fun hashCode() = url.hashCode()

    override fun toString() = "RemoteCover(url=$url)"

    private companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) Auxio"

        val client =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
    }
}
