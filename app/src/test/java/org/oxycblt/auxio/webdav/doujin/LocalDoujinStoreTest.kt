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
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.tag.interpret.SimpleNaming

/**
 * 本地专辑没有 `dlsite.json` 可写，记录存在私有索引里。这里守住两件事：记录按**文件夹**认领 （换一个 album 实例、uid 不同也要读得到），以及落盘后在新的 store
 * 实例里还能读回来。
 */
class LocalDoujinStoreTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    @After
    fun tearDown() {
        DoujinAggregator.localStore = null
        DoujinAggregator.manualOverrides = null
        DoujinAggregator.pendingPaid = null
    }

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
     * 实付金额是本机唯一能补的字段（PC 才能记）。新方案下手改只落独立 Overlay：
     * 读取时盖在云盘/本地底稿上，原底稿的一个字段都不许被整份重写冲掉。
     */
    @Test
    fun paidAmountIsOverlaidOnTopOfTheBaseRecord() = runBlocking {
        val target = album("RJ01735453")
        val store = store()
        val pending = pendingStore()
        val overrides = ManualOverrideStore(context())
        DoujinAggregator.localStore = store
        DoujinAggregator.manualOverrides = overrides
        DoujinAggregator.pendingPaid = pending
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                overrides,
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
        // 手改字段不烘进底稿：整条快照不再遮蔽云盘新底稿
        val raw = store.rawOf(target).orEmpty()
        assertTrue("手改字段不应写回底稿：$raw", !raw.contains("paid_jpy"))
        // 底稿原有字段必须原样保留
        assertTrue("原有字段被冲掉了：$raw", raw.contains("official_price_jpy"))
        // 新 store 实例仍读得到 Overlay（落盘持久）
        val reloaded = ManualOverrideStore(context())
        val found = reloaded.find(store.folderKey(target), "RJ01735453")
        assertEquals(1500, found?.paidJpy)
        assertTrue(ManualOverrideStore.FIELD_PAID in (found?.fields.orEmpty()))
    }

    @Test
    fun clearingPaidAmountOverridesTheBaseValue() = runBlocking {
        val target = album("RJ01735453")
        val store = store()
        val pending = pendingStore()
        val overrides = ManualOverrideStore(context())
        DoujinAggregator.localStore = store
        DoujinAggregator.manualOverrides = overrides
        DoujinAggregator.pendingPaid = pending
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                overrides,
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
        // 用户清空必须盖掉底稿里的 900，回退到原价估算
        assertNull(meta.paidJpy)
        assertEquals(1980, meta.spendJpy)
        val found = overrides.find(store.folderKey(target), "RJ01735453")
        assertTrue("清空也要记为已覆盖", ManualOverrideStore.FIELD_PAID in (found?.fields.orEmpty()))
    }

    private fun webDavAlbum(url: String, productId: String): WebDavAlbum {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns url
        every { uri.scheme } returns url.substringBefore(':')
        val song = mockk<Song>(relaxed = true)
        every { song.uri } returns uri
        return WebDavAlbum(
            uid = createMusicUid('a', "test:$productId"),
            name = SimpleNaming.name(productId, null),
            songs = listOf(song),
            artists = emptyList(),
            doujinMeta = parseDoujinJson("""{"product_id":"$productId","title":"t"}"""),
        )
    }

    /**
     * 升级兼容：旧版本把没补写完的金额存在 pending_paid.ndjson，新版改用 manual_overrides.ndjson。
     * 若升级后 pending 条目没有对应 Overlay 就被当成补写成功清掉，手填的钱会彻底丢失。
     * 这里守住：flush 时先把 legacy pending 迁移成 Overlay，金额落进本地权威层。
     */
    @Test
    fun legacyPendingIsMigratedIntoOverlayBeforeFlush() = runBlocking {
        val productId = "RJ01735453"
        val folder = "RJ01735453"
        val store = mockk<LocalDoujinStore>(relaxed = true)
        every { store.folderKey(any()) } returns folder
        val pending = pendingStore()
        val overrides = ManualOverrideStore(context())
        // 模拟升级前的遗留：pending 里有金额，Overlay 完全为空
        pending.note(folder, productId, 2500, "2026-01-01")
        assertTrue("前置条件：此时还没有 Overlay", overrides.find(folder, productId) == null)
        DoujinAggregator.localStore = store
        DoujinAggregator.manualOverrides = overrides
        DoujinAggregator.pendingPaid = pending
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                overrides,
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        val album = webDavAlbum("http://127.0.0.1:1/dav/$folder/track01.wav", productId)

        loader.flushPendingPaid(listOf(album))

        // 关键：金额进了 Overlay，即使这轮回写因云盘不可达而失败也不会丢
        val found = overrides.find(folder, productId)
        assertTrue("legacy pending 必须迁移成 Overlay", found != null)
        assertEquals(2500, found?.paidJpy)
        assertEquals("2026-01-01", found?.purchaseDate)
        assertTrue(ManualOverrideStore.FIELD_PAID in (found?.fields.orEmpty()))
        assertTrue(ManualOverrideStore.FIELD_DATE in (found?.fields.orEmpty()))
    }

    /** 旧 pending 里 amount=0 是「清除」意图，迁移后必须仍带 PAID 标记，别让底稿旧金额复活。 */
    @Test
    fun legacyClearedPendingIsMigratedAsClearMarker() = runBlocking {
        val productId = "RJ01735453"
        val folder = "RJ01735453"
        val store = mockk<LocalDoujinStore>(relaxed = true)
        every { store.folderKey(any()) } returns folder
        val pending = pendingStore()
        val overrides = ManualOverrideStore(context())
        pending.note(folder, productId, 0)
        DoujinAggregator.localStore = store
        DoujinAggregator.manualOverrides = overrides
        DoujinAggregator.pendingPaid = pending
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                overrides,
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        val album = webDavAlbum("http://127.0.0.1:1/dav/$folder/track01.wav", productId)

        loader.flushPendingPaid(listOf(album))

        val found = overrides.find(folder, productId)
        assertTrue("清除意图也要迁移", found != null)
        assertNull("amount=0 不可当成金额", found?.paidJpy)
        assertTrue("清除必须记为已覆盖，挡住底稿旧值", ManualOverrideStore.FIELD_PAID in (found?.fields.orEmpty()))
    }

    /** 只读源（夸克）仅修改系列归属时，不得抹掉底稿原有实付金额，也不得挂入待补写队列。 */
    @Test
    fun seriesOverrideOnReadOnlySourceDoesNotWipePaidAmountOrQueuePending() = runBlocking {
        val productId = "RJ01735453"
        val store = store()
        val pending = pendingStore()
        val overrides = ManualOverrideStore(context())
        DoujinAggregator.localStore = store
        DoujinAggregator.manualOverrides = overrides
        DoujinAggregator.pendingPaid = pending
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                overrides,
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns "https://quark.internal/f/fid123/RJ01735453/track01.wav"
        every { uri.scheme } returns "https"
        val song = mockk<Song>(relaxed = true)
        every { song.uri } returns uri
        val album =
            WebDavAlbum(
                uid = createMusicUid('a', "test:quark:$productId"),
                name = SimpleNaming.name(productId, null),
                songs = listOf(song),
                artists = emptyList(),
                doujinMeta =
                    parseDoujinJson(
                        """{"product_id":"$productId","title":"t","official_price_jpy":1980,"paid_jpy":1320}"""
                    ),
            )

        val result = loader.updateSeriesOverride(album, "自定义系列")

        assertTrue(result is DoujinMetaLoader.PaidUpdate.Saved)
        val meta = DoujinAggregator.metaOf(album)!!
        assertEquals("自定义系列", meta.seriesOverride)
        assertEquals("仅改系列不得抹掉原有实付金额", 1320, meta.paidJpy)
        assertTrue("只读源不应入待补写队列", pending.isEmpty)
        assertFalse("只读源不应显示待同步", DoujinAggregator.isPaidPending(album))
    }

    /** 即使待补写队列里已有占位 amount=0，只要 Overlay 存在且未标 FIELD_PAID，也不得抹掉底稿实付金额。 */
    @Test
    fun seriesOverrideWithExistingPendingZeroDoesNotWipePaidAmount() {
        val productId = "RJ01735453"
        val store = store()
        val pending = pendingStore()
        val overrides = ManualOverrideStore(context())
        DoujinAggregator.localStore = store
        DoujinAggregator.manualOverrides = overrides
        DoujinAggregator.pendingPaid = pending
        val album = webDavAlbum("http://127.0.0.1:1/dav/$productId/track01.wav", productId)
        album.doujinMeta =
            parseDoujinJson(
                """{"product_id":"$productId","title":"t","official_price_jpy":1980,"paid_jpy":1320}"""
            )
        val folder = store.folderKey(album)!!
        pending.note(folder, productId, 0, null)
        overrides.put(
            album = album,
            folder = folder,
            paidJpy = null,
            purchaseDate = "",
            seriesOverride = "新系列",
            fields = setOf(ManualOverrideStore.FIELD_SERIES),
        )

        val meta = DoujinAggregator.metaOf(album)!!
        assertEquals("新系列", meta.seriesOverride)
        assertEquals("PendingPaid 占位 0 不得覆盖底稿实付金额", 1320, meta.paidJpy)
    }

    /** 从未抓过资料的专辑手改字段时，不往 LocalDoujinStore 写假空壳，但 metaOf 仍可动态合成展示。 */
    @Test
    fun overrideWithoutBaseRecordDoesNotPolluteLocalStore() = runBlocking {
        val target = album("RJ01735453")
        val store = store()
        val pending = pendingStore()
        val overrides = ManualOverrideStore(context())
        DoujinAggregator.localStore = store
        DoujinAggregator.manualOverrides = overrides
        DoujinAggregator.pendingPaid = pending
        val loader =
            DoujinMetaLoader(
                mockk<WebDavSettings>(relaxed = true),
                store,
                pending,
                overrides,
                mockk(relaxed = true),
                mockk(relaxed = true),
            )

        val result = loader.updateSeriesOverride(target, "手改系列")

        assertTrue(result is DoujinMetaLoader.PaidUpdate.Saved)
        assertNull("不得往 LocalDoujinStore 写空壳遮蔽未来云盘底稿", store.rawOf(target))
        val shown = DoujinAggregator.metaOf(target)
        assertEquals("RJ01735453", shown?.productId)
        assertEquals("手改系列", shown?.seriesOverride)
    }
}
