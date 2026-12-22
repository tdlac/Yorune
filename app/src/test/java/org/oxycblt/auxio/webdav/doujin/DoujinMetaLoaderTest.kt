/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinMetaLoaderTest.kt is part of Auxio.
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
import android.net.Uri
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.interpret.SimpleNaming

/**
 * `dlsite.json` sits next to the audio files, so the loader has to find that directory from a track
 * URL alone -- including the disc sub-directories some works are shipped in.
 */
class DoujinMetaLoaderTest {

    private val loader =
        DoujinMetaLoader(
            mockk<WebDavSettings>(relaxed = true),
            mockk<LocalDoujinStore>(relaxed = true),
            mockk<PendingPaidStore>(relaxed = true),
            mockk<ManualOverrideStore>(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
        )

    private fun albumWithTrack(url: String): Album {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns url
        every { uri.scheme } returns url.substringBefore(':')
        val song = mockk<Song>(relaxed = true)
        every { song.uri } returns uri
        val album = mockk<WebDavAlbum>(relaxed = true)
        every { album.songs } returns listOf(song)
        return album
    }

    @Test
    fun usesTheTrackDirectory() {
        assertEquals(
            "https://host/dav/works/[RJ294700] 2周目男友",
            loader.albumRootUrl(
                albumWithTrack("https://host/dav/works/[RJ294700] 2周目男友/track_01.mp3")
            ),
        )
        assertEquals(
            "http://host:8080/a/b",
            loader.albumRootUrl(albumWithTrack("http://host:8080/a/b/disc_01.mp3")),
        )
    }

    @Test
    fun rollsBackOutOfADiscSubDirectory() {
        assertEquals(
            "https://host/dav/RJ294700",
            loader.albumRootUrl(albumWithTrack("https://host/dav/RJ294700/CD2/track_05.mp3")),
        )
        assertEquals(
            "https://host/dav/RJ294700",
            loader.albumRootUrl(albumWithTrack("https://host/dav/RJ294700/disc 1/track_01.mp3")),
        )
    }

    @Test
    fun ignoresAnythingThatIsNotWebDav() {
        assertNull(loader.albumRootUrl(albumWithTrack("file:///storage/emulated/0/Music/a.mp3")))
        assertNull(loader.albumRootUrl(mockk<Album>(relaxed = true)))
        assertNull(loader.albumRootUrl(null))
    }

    @Test
    fun metadataStaysWhereTheTrackAlreadyIs() {
        val album = albumWithTrack("https://host/dav/works/[RJ294700] 2周目男友/track_01.mp3")
        assertEquals(loader.albumRootUrl(album), loader.metadataRootUrl(album))
    }

    @Test
    fun metadataClimbsOutOfANonDiscSubDirectory() {
        // 「正篇」「特典」不是 CD1 那种分碟目录，曲目目录回退不到作品层；PC 的文件在带号的那一层，
        // 读与写都得爬上去，否则手机写进去的文件下次启动读的是另一个目录，等于白写。
        val album = albumWithTrack("https://host/dav/works/RJ01742637/正篇/track_01.wav")
        assertEquals("https://host/dav/works/RJ01742637/正篇", loader.albumRootUrl(album))
        assertEquals("https://host/dav/works/RJ01742637", loader.metadataRootUrl(album))
        assertEquals(
            "https://host/dav/works/[RJ294700] 2周目男友",
            loader.metadataRootUrl(
                albumWithTrack("https://host/dav/works/[RJ294700] 2周目男友/特典/bonus.mp3")
            ),
        )
    }

    @Test
    fun metadataPrefersTheAncestorCarryingTheWantedCode() {
        val album = albumWithTrack("https://host/dav/RJ01111111/RJ01742637/track_01.mp3")
        assertEquals("https://host/dav/RJ01111111", loader.metadataRootUrl(album, "rj01111111"))
        // 不给号就取最近的一个带号祖先
        assertEquals("https://host/dav/RJ01111111/RJ01742637", loader.metadataRootUrl(album))
    }

    @Test
    fun metadataFallsBackToTheTrackDirectoryWithoutAnyCode() {
        val album = albumWithTrack("https://host/dav/works/普通目录/track_01.mp3")
        assertEquals("https://host/dav/works/普通目录", loader.metadataRootUrl(album))
        assertEquals("https://host/dav/works/普通目录", loader.metadataRootUrl(album, "RJ01742637"))
        assertNull(loader.metadataRootUrl(null))
    }

    @Test
    fun metadataNeverClimbsIntoTheHostName() {
        val album = albumWithTrack("http://127.0.0.1:5244/dav/a/b/track_01.mp3")
        assertEquals("http://127.0.0.1:5244/dav/a/b", loader.metadataRootUrl(album))
    }

    @Test
    fun syncAlbum_skipsUnchanged_refreshesChanged_preservesPaid_andClearsDeleted() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var jsonBody =
            """{"product_id":"RJ294700","title":"新标题","circle":"新社团","official_price_jpy":1980}"""
        var httpStatus = 200
        server.createContext("/dav/RJ294700/dlsite.json") { exchange ->
            val bytes =
                if (httpStatus == 200) jsonBody.toByteArray(StandardCharsets.UTF_8) else ByteArray(0)
            exchange.sendResponseHeaders(httpStatus, if (httpStatus == 200) bytes.size.toLong() else -1)
            if (httpStatus == 200) {
                exchange.responseBody.use { it.write(bytes) }
            }
            exchange.close()
        }
        server.start()
        val tempDir: File = Files.createTempDirectory("doujin_sync_test").toFile()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/dav/RJ294700"
            val settings =
                mockk<WebDavSettings>(relaxed = true).also {
                    every { it.backendMode } returns RemoteBackendMode.WEBDAV
                }
            val context =
                mockk<Context>(relaxed = true).also { every { it.filesDir } returns tempDir }
            val localStore = LocalDoujinStore(context)
            val syncLoader =
                DoujinMetaLoader(
                    settings,
                    localStore,
                    mockk(relaxed = true),
                    mockk<ManualOverrideStore>(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                )

            val uri = mockk<Uri>(relaxed = true)
            every { uri.toString() } returns "$baseUrl/01.mp3"
            every { uri.scheme } returns "http"
            val song = mockk<Song>(relaxed = true)
            every { song.uri } returns uri
            val album =
                WebDavAlbum(
                    uid = createMusicUid('a', "test:RJ294700"),
                    name = SimpleNaming.name("RJ294700", null),
                    songs = listOf(song),
                    artists = emptyList(),
                )

            // 先写入本地实付金额
            localStore.put(
                album,
                """{"product_id":"RJ294700","title":"旧标题","paid_jpy":880,"purchase_date":"2026-01-01","manual_fields":["paid_jpy","purchase_date"]}""",
            )
            album.doujinMeta = localStore.lookup(album)
            album.doujinStamp = "stamp-v1"
            album.scannedDoujinUrl = "$baseUrl/dlsite.json"
            album.scannedDoujinStamp = "stamp-v1"

            // 1. 指纹未变 -> 不需要刷新
            assertFalse(syncLoader.shouldRefreshInSync(album, emptySet()))

            // 2. 指纹变化 -> 需要刷新，且刷新后保留本地实付金额并更新 stamp
            album.scannedDoujinStamp = "stamp-v2"
            assertTrue(syncLoader.shouldRefreshInSync(album, emptySet()))
            assertTrue(syncLoader.syncAlbum(album))
            assertEquals("新标题", album.doujinMeta?.title)
            assertEquals(880, album.doujinMeta?.paidJpy)
            assertEquals("2026-01-01", album.doujinMeta?.purchaseDate)
            assertEquals("stamp-v2", album.doujinStamp)

            // 3. 服务器暂不可用（500）-> 保留旧记录和旧 stamp，不清空
            httpStatus = 500
            album.scannedDoujinStamp = "stamp-v3"
            assertFalse(syncLoader.syncAlbum(album))
            assertEquals("新标题", album.doujinMeta?.title)
            assertEquals("stamp-v2", album.doujinStamp)

            // 4. clearMissingRoots 后遇到 404（且无本地记录时）清空 doujinMeta
            val cleanAlbum =
                WebDavAlbum(
                    uid = createMusicUid('a', "test:RJ294700_clean"),
                    name = SimpleNaming.name("RJ294700", null),
                    songs = listOf(song),
                    artists = emptyList(),
                    doujinMeta = album.doujinMeta,
                    doujinStamp = "stamp-v2",
                    scannedDoujinUrl = "$baseUrl/dlsite.json",
                    scannedDoujinStamp = "stamp-v3",
                )
            // 使用独立目录的 localStore 模拟无本地记录
            val emptyLocalContext =
                mockk<Context>(relaxed = true).also {
                    every { it.filesDir } returns File(tempDir, "empty").apply { mkdirs() }
                }
            val cleanLoader =
                DoujinMetaLoader(
                    settings,
                    LocalDoujinStore(emptyLocalContext),
                    mockk(relaxed = true),
                    mockk<ManualOverrideStore>(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                )
            httpStatus = 404
            assertTrue(cleanLoader.syncAlbum(cleanAlbum))
            assertNull(cleanAlbum.doujinMeta)
            assertNull(cleanAlbum.doujinStamp)

            // 5. clearMissingRoots 允许同一进程内目录从 404 恢复可读
            httpStatus = 200
            assertNull(cleanLoader.fetch(cleanAlbum))
            cleanLoader.clearMissingRoots()
            assertNotNull(cleanLoader.fetch(cleanAlbum))
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun writeOverrideBackDoesNotCreateFileOn404() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var getCount = 0
        var putCount = 0
        server.createContext("/dav/RJ294700/dlsite.json") { exchange ->
            if (exchange.requestMethod == "PUT") putCount++ else getCount++
            // 云盘原本没有 dlsite.json：404
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.start()
        val tempDir: File = Files.createTempDirectory("doujin_404_test").toFile()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/dav/RJ294700"
            val settings =
                mockk<WebDavSettings>(relaxed = true).also {
                    every { it.backendMode } returns RemoteBackendMode.WEBDAV
                }
            val context =
                mockk<Context>(relaxed = true).also { every { it.filesDir } returns tempDir }

            val folder = "RJ294700"
            val productId = "RJ294700"
            val pendingPaid = PendingPaidStore(context).also { it.note(folder, productId, 1980) }
            val manualOverrides =
                ManualOverrideStore(context).also {
                    it.put(
                        album = mockk(relaxed = true),
                        folder = folder,
                        paidJpy = 1980,
                        purchaseDate = "",
                        seriesOverride = "",
                        fields = setOf(ManualOverrideStore.FIELD_PAID),
                    )
                }
            val loader =
                DoujinMetaLoader(
                    settings,
                    mockk<LocalDoujinStore>(relaxed = true),
                    pendingPaid,
                    manualOverrides,
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                )

            val uri = mockk<Uri>(relaxed = true)
            every { uri.toString() } returns "$baseUrl/01.mp3"
            every { uri.scheme } returns "http"
            val song = mockk<Song>(relaxed = true)
            every { song.uri } returns uri
            val album =
                WebDavAlbum(
                    uid = createMusicUid('a', "test:RJ294700_404"),
                    name = SimpleNaming.name("RJ294700", null),
                    songs = listOf(song),
                    artists = emptyList(),
                )

            // 404 时 writeOverrideBack 直接成功：清掉待补写队列，但绝不发起 PUT 新建空壳
            assertEquals(1, loader.flushPendingPaid(listOf(album)))
            assertTrue(getCount >= 1)
            assertEquals(0, putCount)
            assertTrue(pendingPaid.isEmpty)
            val stillThere = manualOverrides.find(folder, productId)
            assertNotNull(stillThere)
            assertEquals(1980, stillThere?.paidJpy)
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }
}
