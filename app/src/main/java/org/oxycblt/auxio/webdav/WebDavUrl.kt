/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavUrl.kt is part of Auxio.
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

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 云盘地址的唯一规范化入口：命中 http/https 且能被 okhttp 解析时返回合法 URL，否则返回 null。
 *
 * 这里刻意不做「看着像双重编码就先解一次」的猜测。扫描期 [WebDavScanner] 交给我们的地址已经是 `HttpUrl.resolve(href)` 的产物，服务端把文件名里真实的 %
 * 编成 %25；对这种地址解一次码会得到 `100%%E7%89%B9.png` 这种服务端不存在的名字，而 `URLDecoder` 还会额外把 `+` 变成空格。
 * [toHttpUrlOrNull] 既补齐非法字符（裸空格、中文、♡）又保留合法转义，且对同一地址重复调用幂等。
 *
 * 不改写 userinfo：凭据是否内嵌在地址里由云盘设置决定，剥掉会让只有内嵌凭据的库拿不到鉴权。 缓存键那边要剥凭据是另一回事（见 playback 侧的
 * canonicalCacheKey）。
 */
fun normalizeRemoteUrl(url: String): String? {
    val lower = url.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
    return url.toHttpUrlOrNull()?.toString()
}
