/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavCoverSetterTest.kt is part of Auxio.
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
import android.net.Uri
import coil3.ImageLoader
import coil3.memory.MemoryCache
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.tag.interpret.SimpleNaming

class WebDavCoverSetterTest {

    @Test
    fun testSetFromImageOverwritesAndRefreshes() = runBlocking {
        mockkStatic(BitmapFactory::class)
        try {
            stubDecode(4000, 3000, jpegBitmap())
            val (album, song) = newAlbum()
            val loader = mockk<DoujinMetaLoader>()
            every { loader.metadataRootUrl(album) } returns ROOT
            coEvery { loader.downloadImage(SOURCE, AUTH) } returns RAW
            val putBytes = slot<ByteArray>()
            coEvery { loader.putBytes("$ROOT/cover.jpg", capture(putBytes)) } returns true
            val repo = mockk<MusicRepository>(relaxed = true)
            val cache = mockk<WebDavCoverCache>(relaxed = true)
            val memory = mockk<MemoryCache>(relaxed = true)
            val imageLoader = mockk<ImageLoader>()
            every { imageLoader.memoryCache } returns memory
            val setter = WebDavCoverSetter(loader, repo, cache, imageLoader)
            val item = cloudItem()

            val event = async { setter.coverChanged.first() }
            yield()
            val logs = mutableListOf<String>()
            val ok = setter.setFromImage(album, item) { logs += it }

            assertTrue(ok)
            assertEquals(album.uid, event.await())
            assertEquals("$ROOT/cover.jpg", (album.covers.covers.single() as WebDavCover).url)
            assertEquals("$ROOT/cover.jpg", (song.cover as WebDavCover).url)
            assertTrue(putBytes.captured.contentEquals(JPEG_BYTES))
            verify { cache.evict("$ROOT/cover.jpg") }
            verify { memory.clear() }
            coVerify { repo.persistWebDavLibrary() }
            assertTrue(logs.isEmpty())
        } finally {
            unmockkStatic(BitmapFactory::class)
        }
    }

    @Test
    fun testDownloadFailureKeepsOldCover() = runBlocking {
        val (album, song) = newAlbum()
        val oldCover = song.cover
        val loader = mockk<DoujinMetaLoader>()
        every { loader.metadataRootUrl(album) } returns ROOT
        coEvery { loader.downloadImage(SOURCE, AUTH) } returns null
        val repo = mockk<MusicRepository>(relaxed = true)
        val setter = WebDavCoverSetter(loader, repo, mockk(relaxed = true), mockk(relaxed = true))

        val logs = mutableListOf<String>()
        val ok = setter.setFromImage(album, cloudItem()) { logs += it }

        assertFalse(ok)
        assertEquals(oldCover, song.cover)
        assertEquals(oldCover, album.covers.covers.single())
        assertEquals(listOf("原图下载失败，封面没换"), logs)
        coVerify(exactly = 0) { loader.putBytes(any(), any()) }
        coVerify(exactly = 0) { repo.persistWebDavLibrary() }
    }

    @Test
    fun testNonCloudAlbumRejected() = runBlocking {
        val (album, _) = newAlbum()
        val loader = mockk<DoujinMetaLoader>()
        every { loader.metadataRootUrl(album) } returns null
        val setter =
            WebDavCoverSetter(
                loader,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
            )

        val logs = mutableListOf<String>()
        val ok = setter.setFromImage(album, cloudItem()) { logs += it }

        assertFalse(ok)
        assertEquals(listOf("这张专辑不在云盘上，没法写封面"), logs)
        coVerify(exactly = 0) { loader.downloadImage(any(), any()) }
    }

    @Test
    fun testLocalImageRejected() = runBlocking {
        val (album, _) = newAlbum()
        val loader = mockk<DoujinMetaLoader>()
        every { loader.metadataRootUrl(album) } returns ROOT
        val setter =
            WebDavCoverSetter(
                loader,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        val item =
            ExtraMediaItem(
                name = "local.png",
                uri = uriOf("content://media/external/images/1"),
                type = ExtraMediaItem.MediaType.IMAGE,
            )

        val logs = mutableListOf<String>()
        val ok = setter.setFromImage(album, item) { logs += it }

        assertFalse(ok)
        assertEquals(listOf("这张图不是云盘文件，取不到字节"), logs)
        coVerify(exactly = 0) { loader.downloadImage(any(), any()) }
    }

    @Test
    fun testWriteFailureKeepsOldCover() = runBlocking {
        mockkStatic(BitmapFactory::class)
        try {
            stubDecode(1000, 1000, jpegBitmap())
            val (album, song) = newAlbum()
            val oldCover = song.cover
            val loader = mockk<DoujinMetaLoader>()
            every { loader.metadataRootUrl(album) } returns ROOT
            coEvery { loader.downloadImage(SOURCE, AUTH) } returns RAW
            coEvery { loader.putBytes("$ROOT/cover.jpg", any()) } returns false
            val repo = mockk<MusicRepository>(relaxed = true)
            val setter =
                WebDavCoverSetter(loader, repo, mockk(relaxed = true), mockk(relaxed = true))

            val logs = mutableListOf<String>()
            val ok = setter.setFromImage(album, cloudItem()) { logs += it }

            assertFalse(ok)
            assertEquals(oldCover, song.cover)
            assertEquals(listOf("封面写回云盘失败"), logs)
            coVerify(exactly = 0) { repo.persistWebDavLibrary() }
        } finally {
            unmockkStatic(BitmapFactory::class)
        }
    }

    @Test
    fun testUnreadableImageKeepsOldCover() = runBlocking {
        mockkStatic(BitmapFactory::class)
        try {
            // 尺寸探测正常，真正解码失败
            stubDecode(1000, 1000, null)
            val (album, song) = newAlbum()
            val oldCover = song.cover
            val loader = mockk<DoujinMetaLoader>()
            every { loader.metadataRootUrl(album) } returns ROOT
            coEvery { loader.downloadImage(SOURCE, AUTH) } returns RAW
            val repo = mockk<MusicRepository>(relaxed = true)
            val setter =
                WebDavCoverSetter(loader, repo, mockk(relaxed = true), mockk(relaxed = true))

            val logs = mutableListOf<String>()
            val ok = setter.setFromImage(album, cloudItem()) { logs += it }

            assertFalse(ok)
            assertEquals(oldCover, song.cover)
            assertEquals(listOf("原图读不出位图，封面没换"), logs)
            coVerify(exactly = 0) { loader.putBytes(any(), any()) }
        } finally {
            unmockkStatic(BitmapFactory::class)
        }
    }

    @Test
    fun testEncodeDownsamplesLargeIllustration() {
        mockkStatic(BitmapFactory::class)
        try {
            val samples = mutableListOf<Int>()
            val bitmap = jpegBitmap()
            every { BitmapFactory.decodeByteArray(any(), any(), any(), any()) } answers
                {
                    val options = arg<BitmapFactory.Options>(3)
                    if (options.inJustDecodeBounds) {
                        options.outWidth = 8000
                        options.outHeight = 6000
                        null
                    } else {
                        samples += options.inSampleSize
                        bitmap
                    }
                }
            val setter =
                WebDavCoverSetter(
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                )

            val jpeg = setter.encodeCoverJpeg(RAW)

            assertTrue(jpeg!!.contentEquals(JPEG_BYTES))
            // 8000 / 4 = 2000 ≤ 2048，再减半就超了
            assertEquals(listOf(4), samples)
        } finally {
            unmockkStatic(BitmapFactory::class)
        }
    }

    @Test
    fun testEncodeRejectsUnreadableBytes() {
        mockkStatic(BitmapFactory::class)
        try {
            stubDecode(0, 0, null)
            val setter =
                WebDavCoverSetter(
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                )
            assertNull(setter.encodeCoverJpeg(RAW))
        } finally {
            unmockkStatic(BitmapFactory::class)
        }
    }

    private fun cloudItem(): ExtraMediaItem =
        ExtraMediaItem(
                name = "01.png",
                uri = uriOf(SOURCE),
                type = ExtraMediaItem.MediaType.IMAGE,
                authHeader = AUTH,
            )
            .apply { coilData = WebDavCover(SOURCE) }

    private fun uriOf(url: String): Uri =
        mockk<Uri>(relaxed = true).also { every { it.toString() } returns url }

    private fun newAlbum(): Pair<WebDavAlbum, WebDavSong> {
        val uri = uriOf("$ROOT/track1.mp3")
        val song =
            WebDavSong(
                uid = createMusicUid('s', "$ROOT/track1.mp3"),
                name = SimpleNaming.name("Track 1", null),
                track = 1,
                uri = uri,
                path =
                    Path(Volume.ThirdParty(uri), Components.parseUnix("/dav/RJ000001/track1.mp3")),
                format = Format.MPEG3,
                size = 1L,
                durationMs = 1000L,
                album = mockk(relaxed = true),
                artists = emptyList(),
                cover = WebDavCover("$ROOT/old.jpg"),
            )
        val album =
            WebDavAlbum(
                uid = createMusicUid('a', ROOT),
                name = SimpleNaming.name("RJ000001", null),
                songs = listOf(song),
                artists = emptyList(),
            )
        return album to song
    }

    private fun stubDecode(width: Int, height: Int, bitmap: Bitmap?) {
        every { BitmapFactory.decodeByteArray(any(), any(), any(), any()) } answers
            {
                val options = arg<BitmapFactory.Options>(3)
                if (options.inJustDecodeBounds) {
                    options.outWidth = width
                    options.outHeight = height
                    null
                } else {
                    bitmap
                }
            }
    }

    private fun jpegBitmap(): Bitmap =
        mockk<Bitmap>().also {
            every { it.compress(Bitmap.CompressFormat.JPEG, 90, any()) } answers
                {
                    arg<ByteArrayOutputStream>(2).write(JPEG_BYTES)
                    true
                }
            every { it.recycle() } returns Unit
        }

    private companion object {
        const val ROOT = "http://127.0.0.1:5244/dav/RJ000001"
        const val SOURCE = "$ROOT/illust/01.png"
        const val AUTH = "Basic dGVzdA=="
        val RAW = byteArrayOf(9, 8, 7)
        val JPEG_BYTES = byteArrayOf(1, 2, 3)
    }
}
