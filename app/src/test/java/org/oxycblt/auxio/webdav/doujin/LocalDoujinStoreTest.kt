/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LocalDoujinStoreTest.kt is part of Auxio.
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
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume

/**
 * 本地专辑没有 `dlsite.json` 可写，记录存在私有索引里。这里守住两件事：记录按**文件夹**认领 （换一个 album 实例、uid 不同也要读得到），以及落盘后在新的 store
 * 实例里还能读回来。
 */
class LocalDoujinStoreTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun album(folder: String, uid: String = folder): Album {
        val volume = mockk<Volume>(relaxed = true)
        every { volume.mediaStoreName } returns "external_primary"
        every { volume.components } returns null
        val song = mockk<Song>(relaxed = true)
        every { song.path } returns
            Path(volume, Components.root().child(folder).child("track01.wav"))
        val album = mockk<Album>(relaxed = true)
        every { album.songs } returns listOf(song)
        every { album.uid.toString() } returns uid
        return album
    }

    private fun context(): Context {
        val context = mockk<Context>()
        every { context.filesDir } returns temporaryFolder.root
        return context
    }

    private fun store(): LocalDoujinStore = LocalDoujinStore(context())

    private fun pendingStore(): PendingPaidStore = PendingPaidStore(context())

    @Test
    fun keepsRecordUnderTheAlbumFolder() {
        val target = album("RJ01735453")
        val meta =
            store()
                .put(
                    target,
                    """{"product_id":"RJ01735453","title":"那是，命中注定的恋爱。","circle":"Love Fatal","cv":["金森幸雅"]}""",
                )

        assertEquals("那是，命中注定的恋爱。", meta?.title)
        val stored = store().lookup(target)
        assertEquals("那是，命中注定的恋爱。", stored?.title)
        assertEquals("Love Fatal", stored?.sellerCircle)
        assertEquals(listOf("金森幸雅"), stored?.cv)
    }

    @Test
    fun recordSurvivesANewStoreInstance() {
        store().put(album("RJ01735453"), """{"product_id":"RJ01735453","title":"正式作品名"}""")

        // 重建曲库后是全新的 album 实例、uid 也不同，仍然要按目录读到同一条记录
        val reloaded = store().lookup(album("RJ01735453", uid = "rebuilt"))
        assertEquals("正式作品名", reloaded?.title)
    }

    @Test
    fun noRecordMeansNothingToShow() {
        assertNull(store().lookup(album("RJ09999999")))
    }

    /**
     * 实付金额是本机唯一能补的字段（PC 才能记）。写回必须落进 `paid_jpy`，并且记进 `manual_fields`——否则下一次抓取资料的合并会把它当成机器抓来的值覆盖掉。
     */
    @Test
    fun paidAmountIsWrittenAndMarkedManual() = runBlocking {
        val target = album("RJ01735453")
        val store = store()
        val pending = pendingStore()
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        // 真实场景里能录金额的都是抓到过资料的专辑，记录里已经有作品号
        store.put(target, """{"product_id":"RJ01735453","title":"t","official_price_jpy":1980}""")

        val result = loader.updatePaid(target, 1500)

        assertTrue("应报保存成功，实际 $result", result is DoujinMetaLoader.PaidUpdate.Saved)
        val meta = (result as DoujinMetaLoader.PaidUpdate.Saved).meta
        assertEquals(1500, meta.paidJpy)
        assertEquals(1500, meta.spendJpy)
        val raw = store.rawOf(target).orEmpty()
        assertTrue("记录里应有 paid_jpy：$raw", raw.contains("paid_jpy"))
        assertTrue("记录里应把手填标出来：$raw", raw.contains("manual_fields"))
        // 旧记录里的其它字段必须还在：金额是增量的，不是整份重写
        assertTrue("原有字段被冲掉了：$raw", raw.contains("official_price_jpy"))
    }

    @Test
    fun clearingPaidAmountFallsBackToTheListPrice() = runBlocking {
        val target = album("RJ01735453")
        val store = store()
        val pending = pendingStore()
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        store.put(
            target,
            """{"product_id":"RJ01735453","title":"t","official_price_jpy":1980,"paid_jpy":900}""",
        )

        val result = loader.updatePaid(target, null)

        assertTrue("应报保存成功，实际 $result", result is DoujinMetaLoader.PaidUpdate.Saved)
        val meta = (result as DoujinMetaLoader.PaidUpdate.Saved).meta
        assertNull(meta.paidJpy)
        assertEquals(1980, meta.spendJpy)
    }
}
