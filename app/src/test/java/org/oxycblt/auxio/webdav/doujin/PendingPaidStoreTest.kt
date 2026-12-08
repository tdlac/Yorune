/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PendingPaidStoreTest.kt is part of Auxio.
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
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song

/** 云盘没起来时金额先记在手机上。这里守住三件事：落盘后新实例读得回来、同专辑只留最新一次、 认专辑靠目录名或作品号（目录改名也认得出）。 */
class PendingPaidStoreTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun context(): Context {
        val context = mockk<Context>()
        every { context.filesDir } returns temporaryFolder.root
        return context
    }

    private fun store(): PendingPaidStore = PendingPaidStore(context())

    private fun albumOf(url: String): Album {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns url
        every { uri.scheme } returns url.substringBefore(':')
        val song = mockk<Song>(relaxed = true)
        every { song.uri } returns uri
        val album = mockk<Album>(relaxed = true)
        every { album.songs } returns listOf(song)
        return album
    }

    @Test
    fun queuedAmountSurvivesANewInstance() {
        store().note("RJ01716374", "RJ01716374", 2500)

        val reloaded = store().all()

        assertEquals(1, reloaded.size)
        assertEquals(2500, reloaded.first().paidJpy)
        assertEquals("RJ01716374", reloaded.first().productId)
    }

    @Test
    fun oneEntryPerAlbum() {
        val store = store()
        store.note("RJ01716374", "RJ01716374", 2500)
        store.note("RJ01716374", "RJ01716374", 3000)

        assertEquals(1, store.all().size)
        assertEquals(3000, store.all().first().paidJpy)
    }

    @Test
    fun clearIsQueuedAsZero() {
        store().note("RJ01716374", "RJ01716374", 0)

        val entry = store().find("RJ01716374", null)
        assertTrue(entry != null)
        assertNull("0 表示清除，不该当成金额", entry?.paidJpy)
    }

    @Test
    fun findsByProductIdWhenFolderWasRenamed() {
        val store = store()
        store.note("旧目录名", "rj01716374", 1980)

        assertTrue(store().find("旧目录名", null) != null)
        assertTrue("作品号对得上就该认出来", store().find("新目录名", "RJ01716374") != null)
    }

    @Test
    fun removalIsPersisted() {
        val store = store()
        store.note("RJ01716374", "RJ01716374", 2500)
        store.remove("RJ01716374")

        assertTrue(store().isEmpty)
        assertFalse(store().all().isNotEmpty())
    }

    /** 曲目常在「正篇」「特典」子目录里，作品目录要往上退一层，否则同一部作品会认成两张。 */
    @Test
    fun folderIsTheWorkDirectoryNotTheDiscSubdirectory() {
        assertEquals(
            "RJ01716374",
            PendingPaidStore.folderOf(albumOf("http://host/dav/RJ01716374/正篇/track01.flac")),
        )
        assertEquals(
            "RJ01716374",
            PendingPaidStore.folderOf(albumOf("http://host/dav/RJ01716374/track01.flac")),
        )
        assertNull(
            "本地曲库不走待补写队列",
            PendingPaidStore.folderOf(albumOf("content://media/external/audio/1")),
        )
    }
}
