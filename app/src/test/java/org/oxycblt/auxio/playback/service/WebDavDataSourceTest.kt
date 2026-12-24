/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavDataSourceTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.service

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import io.mockk.every
import io.mockk.mockk
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.settings.WebDavSettings

/**
 * 纯 JVM 单测，无 Robolectric。所有网络交互都走本地 [ServerSocket] 回环 + 真实的
 * [WebDavDataSource.defaultOkHttpClient]，不依赖 android.net.Uri.parse / org.json.JSONObject。
 */
class WebDavDataSourceTest {

    @Before
    fun setUp() {
        WebDavDataSource.globalSettings = null
        WebDavDataSource.onUrlResolved = null
    }

    // --- isSameWebDavOrigin：同源鉴权检查 ---

    @Test
    fun isSameWebDavOrigin_sameSchemeHostPort_returnsTrue() {
        val settings = settingsWithServer("https://dav.example.com:5244/dav")
        assertTrue(
            WebDavDataSource.isSameWebDavOrigin(
                "https://dav.example.com:5244/music/01.flac",
                settings,
            )
        )
    }

    @Test
    fun isSameWebDavOrigin_differentHostPortScheme_returnsFalse() {
        val settings = settingsWithServer("https://dav.example.com:5244/dav")
        assertFalse(
            WebDavDataSource.isSameWebDavOrigin(
                "https://other.example.com:5244/a.flac",
                settings,
            )
        )
        assertFalse(
            WebDavDataSource.isSameWebDavOrigin(
                "https://dav.example.com:5245/a.flac",
                settings,
            )
        )
        assertFalse(
            WebDavDataSource.isSameWebDavOrigin(
                "http://dav.example.com:5244/a.flac",
                settings,
            )
        )
    }

    @Test
    fun isSameWebDavOrigin_defaultPorts80And443_areEquivalent() {
        val httpSettings = settingsWithServer("http://dav.example.com/dav")
        assertTrue(
            WebDavDataSource.isSameWebDavOrigin("http://dav.example.com:80/a.flac", httpSettings)
        )
        assertTrue(
            WebDavDataSource.isSameWebDavOrigin("http://dav.example.com/a.flac", httpSettings)
        )

        val httpsSettings = settingsWithServer("https://dav.example.com/dav")
        assertTrue(
            WebDavDataSource.isSameWebDavOrigin("https://dav.example.com:443/a.flac", httpsSettings)
        )
        assertTrue(
            WebDavDataSource.isSameWebDavOrigin("https://dav.example.com/a.flac", httpsSettings)
        )
    }

    @Test
    fun isSameWebDavOrigin_nullSettingsOrInvalidUrl_returnsFalse() {
        assertFalse(WebDavDataSource.isSameWebDavOrigin("https://dav.example.com/a.flac", null))
        assertFalse(
            WebDavDataSource.isSameWebDavOrigin(
                "not a url",
                settingsWithServer("https://dav.example.com/dav"),
            )
        )
        assertFalse(
            WebDavDataSource.isSameWebDavOrigin(
                "https://dav.example.com/a.flac",
                settingsWithServer("not a url"),
            )
        )
    }

    @Test
    fun resolveSafeCredentialsForUrl_stripsCredentialsOnCrossOriginRedirect() {
        val creds = "Basic dXNlcjpwYXNz"
        val settings = settingsWithServer("https://dav.example.com:8443/webdav")
        val orig = "https://dav.example.com:8443/webdav/RJ01/01.flac"

        assertEquals(
            creds,
            WebDavDataSource.resolveSafeCredentialsForUrl(
                "https://dav.example.com:8443/webdav/RJ01/renamed.flac",
                orig,
                creds,
                settings,
            ),
        )
        org.junit.Assert.assertNull(
            WebDavDataSource.resolveSafeCredentialsForUrl(
                "https://evil.example.net:8443/steal.flac",
                orig,
                creds,
                settings,
            )
        )
        org.junit.Assert.assertNull(
            WebDavDataSource.resolveSafeCredentialsForUrl(
                "http://dav.example.com:8443/webdav/RJ01/renamed.flac",
                orig,
                creds,
                settings,
            )
        )
        org.junit.Assert.assertNull(
            WebDavDataSource.resolveSafeCredentialsForUrl(
                "https://dav.example.com:9443/webdav/RJ01/renamed.flac",
                orig,
                creds,
                settings,
            )
        )
    }

    // --- Range 请求头与断点续传位置边界 ---

    @Test
    fun open_fullRequest_sendsNoRangeHeader_andReadsBody() {
        val server = LoopbackServer("200 OK", "Content-Length: 11", "hello world".toByteArray())
        val ds = WebDavDataSource()
        try {
            val spec = dataSpec("http://127.0.0.1:${server.port}/file.flac")
            assertEquals(11L, ds.open(spec))
            assertFalse(server.requestHeaders.containsKey("Range"))

            val buf = ByteArray(64)
            assertEquals(11, ds.read(buf, 0, buf.size))
            assertEquals("hello world", String(buf, 0, 11))
            assertEquals(C.RESULT_END_OF_INPUT, ds.read(buf, 0, buf.size))
        } finally {
            ds.close()
            server.close()
        }
    }

    @Test
    fun open_positionOnly_sendsOpenEndedRange_andSkipsOn200() {
        // 服务端不支持 Range、返回整文件 200：open() 必须跳过 position 字节，
        // 且 bytesRemaining = contentLength - position（断点续传位置计算边界）。
        val server = LoopbackServer("200 OK", "Content-Length: 10", "0123456789".toByteArray())
        val ds = WebDavDataSource()
        try {
            val spec = dataSpec("http://127.0.0.1:${server.port}/file.flac", position = 4L)
            assertEquals(6L, ds.open(spec))
            assertEquals("bytes=4-", server.requestHeaders["Range"])

            val buf = ByteArray(64)
            assertEquals(6, ds.read(buf, 0, buf.size))
            assertEquals("456789", String(buf, 0, 6))
        } finally {
            ds.close()
            server.close()
        }
    }

    @Test
    fun open_positionAndLength_sendsClosedRange() {
        val body = ByteArray(50) { 'A'.code.toByte() }
        val server =
            LoopbackServer("206 Partial Content", "Content-Range: bytes 100-149/1000\r\nContent-Length: 50", body)
        val ds = WebDavDataSource()
        try {
            val spec =
                dataSpec("http://127.0.0.1:${server.port}/file.flac", position = 100L, length = 50L)
            assertEquals(50L, ds.open(spec))
            assertEquals("bytes=100-149", server.requestHeaders["Range"])

            val buf = ByteArray(64)
            assertEquals(50, ds.read(buf, 0, buf.size))
        } finally {
            ds.close()
            server.close()
        }
    }

    @Test
    fun open_zeroPositionWithLength_sendsRangeFromZero() {
        val body = ByteArray(50) { 'B'.code.toByte() }
        val server =
            LoopbackServer("206 Partial Content", "Content-Range: bytes 0-49/1000\r\nContent-Length: 50", body)
        val ds = WebDavDataSource()
        try {
            val spec = dataSpec("http://127.0.0.1:${server.port}/file.flac", position = 0L, length = 50L)
            assertEquals(50L, ds.open(spec))
            assertEquals("bytes=0-49", server.requestHeaders["Range"])
        } finally {
            ds.close()
            server.close()
        }
    }

    @Test
    fun open_206PartialContent_readsPartialBody() {
        val server =
            LoopbackServer(
                "206 Partial Content",
                "Content-Range: bytes 4-9/10\r\nContent-Length: 6",
                "456789".toByteArray(),
            )
        val ds = WebDavDataSource()
        try {
            val spec = dataSpec("http://127.0.0.1:${server.port}/file.flac", position = 4L)
            assertEquals(6L, ds.open(spec))
            assertEquals("bytes=4-", server.requestHeaders["Range"])

            val buf = ByteArray(64)
            assertEquals(6, ds.read(buf, 0, buf.size))
            assertEquals("456789", String(buf, 0, 6))
        } finally {
            ds.close()
            server.close()
        }
    }

    // --- 异常处理与 close() 幂等 ---

    @Test
    fun open_404_throwsInvalidResponseCodeException() {
        val server = LoopbackServer("404 Not Found", "Content-Length: 0")
        val ds = WebDavDataSource()
        try {
            ds.open(dataSpec("http://127.0.0.1:${server.port}/file.flac"))
            fail("Expected InvalidResponseCodeException")
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            assertEquals(404, e.responseCode)
        } finally {
            ds.close()
            server.close()
        }
    }

    @Test
    fun open_500_throwsInvalidResponseCodeException() {
        val server = LoopbackServer("500 Internal Server Error", "Content-Length: 0")
        val ds = WebDavDataSource()
        try {
            ds.open(dataSpec("http://127.0.0.1:${server.port}/file.flac"))
            fail("Expected InvalidResponseCodeException")
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            assertEquals(500, e.responseCode)
        } finally {
            ds.close()
            server.close()
        }
    }

    @Test
    fun close_isIdempotent_andClearsResponse() {
        val server = LoopbackServer("200 OK", "Content-Length: 5", "hello".toByteArray())
        val ds = WebDavDataSource()
        try {
            ds.open(dataSpec("http://127.0.0.1:${server.port}/file.flac"))
            assertTrue(ds.getResponseHeaders().isNotEmpty())

            ds.close()
            ds.close()
            assertTrue(ds.getResponseHeaders().isEmpty())
        } finally {
            ds.close()
            server.close()
        }
    }

    // --- helpers ---

    private fun dataSpec(
        url: String,
        position: Long = 0L,
        length: Long = C.LENGTH_UNSET.toLong(),
    ): DataSpec {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns url
        return DataSpec(uri).buildUpon().setPosition(position).setLength(length).build()
    }

    private fun settingsWithServer(serverUrl: String): WebDavSettings {
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.serverUrl } returns serverUrl
        return settings
    }

    /** 单次请求的轻量回环 HTTP 服务：读请求头后返回给定响应并保持连接直到客户端关闭。 */
    private class LoopbackServer(
        private val statusLine: String,
        private val headers: String,
        private val body: ByteArray = ByteArray(0),
    ) {
        private val serverSocket = ServerSocket(0)
        val port: Int = serverSocket.localPort
        val requestHeaders = ConcurrentHashMap<String, String>()

        @Volatile
        private var clientSocket: Socket? = null

        private val thread = Thread {
            runCatching {
                val socket = serverSocket.accept()
                clientSocket = socket
                socket.soTimeout = 5000
                val input = socket.getInputStream()
                val output = socket.getOutputStream()
                val reader = BufferedReader(InputStreamReader(input, Charsets.ISO_8859_1))
                var line = reader.readLine()
                while (line != null && line.isNotEmpty()) {
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        requestHeaders[line.substring(0, idx).trim()] =
                            line.substring(idx + 1).trim()
                    }
                    line = reader.readLine()
                }
                val head = "HTTP/1.1 $statusLine\r\n$headers\r\n\r\n"
                output.write(head.toByteArray(Charsets.ISO_8859_1))
                output.write(body)
                output.flush()
                try {
                    while (reader.read() != -1) {
                        // 保持连接直到客户端关闭，避免 OkHttp 读半包
                    }
                } catch (_: IOException) {
                    // 客户端关闭连接
                }
                runCatching { socket.close() }
            }
        }

        init {
            thread.isDaemon = true
            thread.start()
        }

        fun close() {
            runCatching { clientSocket?.close() }
            runCatching { serverSocket.close() }
            runCatching { thread.join(5000) }
        }
    }
}
