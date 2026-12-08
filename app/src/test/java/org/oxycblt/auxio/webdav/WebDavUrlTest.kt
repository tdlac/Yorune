/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavUrlTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 期望值全部来自 okhttp 4.12.0 的实测输出，不是按 URL 规范推的。
 *
 * 这些用例是本次修复的回归线：修复前抓取器与封面缓存各自都会做一次「含 %25 就解码」的猜测， 把扫描期已经编码正确的地址打坏（见 keepsEncodedPercentLiteral）。
 */
class WebDavUrlTest {

    @Test
    fun keepsEncodedUrlByteIdentical() {
        val url = "http://127.0.0.1:5244/dav/lib/100%25%E7%89%B9%E5%85%B8.png"
        assertEquals(url, normalizeRemoteUrl(url))
    }

    @Test
    fun keepsEncodedPercentLiteral() {
        // AList 上真实含 % 的文件名落进 URL 就是 %25。解一次码会得到 "100%%E7%89%B9.png"
        // 这种服务端不存在的名字——旧实现正是把特典图打成 404 的。
        val percent = "http://127.0.0.1:5244/dir/a%25b.png"
        val space = "http://127.0.0.1:5244/dir/a%20b.png"
        assertEquals(percent, normalizeRemoteUrl(percent))
        assertEquals(space, normalizeRemoteUrl(space))
    }

    @Test
    fun keepsPlusInPath() {
        // URLDecoder 会把 + 变成空格（那是表单编码的规则，不是 URI 的规则）
        val url = "http://127.0.0.1:5244/dir/a+b.png"
        assertEquals(url, normalizeRemoteUrl(url))
    }

    @Test
    fun keepsEncodedHashInPath() {
        // %23 不能被削成 fragment，否则路径只剩下文件名的一半
        val url = "http://127.0.0.1:5244/dir/name%232.png"
        assertEquals(url, normalizeRemoteUrl(url))
    }

    @Test
    fun encodesRawSpecialCharacters() {
        assertEquals(
            "http://127.0.0.1:5244/dav/dir/a%20b.png",
            normalizeRemoteUrl("http://127.0.0.1:5244/dav/dir/a b.png"),
        )
        assertEquals(
            "http://127.0.0.1:5244/dav/dir/%E2%99%A1%E2%98%85.png",
            normalizeRemoteUrl("http://127.0.0.1:5244/dav/dir/♡★.png"),
        )
    }

    @Test
    fun keepsQueryAndCredentials() {
        val withQuery = "http://127.0.0.1:5244/dav/a.png?sign=x&y=1"
        assertEquals(withQuery, normalizeRemoteUrl(withQuery))
        // 剥凭据只发生在播放缓存的键那边；这里动它会让只有内嵌凭据的库拿不到鉴权
        val withAuth = "http://otome:pw@dav.example.com/dir/a.png"
        assertEquals(withAuth, normalizeRemoteUrl(withAuth))
    }

    @Test
    fun lowercasesSchemeAndHostOnly() {
        assertEquals(
            "http://dav.example.com/dir/01.flac",
            normalizeRemoteUrl("HTTP://DAV.Example.com/dir/01.flac"),
        )
    }

    @Test
    fun passesTheSameUrlTwiceChangesNothing() {
        val urls =
            listOf(
                "http://127.0.0.1:5244/dir/a%25b.png",
                "http://127.0.0.1:5244/dir/a b.png",
                "http://127.0.0.1:5244/dir/a+b.png",
                "http://host/a%zz.png",
            )
        for (url in urls) {
            val once = normalizeRemoteUrl(url)
            assertEquals(once, normalizeRemoteUrl(once!!))
        }
    }

    @Test
    fun rejectsNonHttpAndMalformedUrls() {
        // 本地/SAF 地址由调用方按文件处理，不该被当成 http 地址规范化
        assertNull(normalizeRemoteUrl("file:///storage/emulated/0/Music/a.png"))
        assertNull(normalizeRemoteUrl("content://media/external/images/1"))
        assertNull(normalizeRemoteUrl("http://"))
        assertNull(normalizeRemoteUrl("http://[bad host/x.png"))
    }
}
