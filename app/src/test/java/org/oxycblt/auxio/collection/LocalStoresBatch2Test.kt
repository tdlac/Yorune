/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LocalStoresBatch2Test.kt is part of Auxio.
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

package org.oxycblt.auxio.collection

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.R
import org.oxycblt.auxio.detail.CustomMetadataState
import org.oxycblt.auxio.detail.CustomMetadataStore
import org.oxycblt.auxio.playback.lyrics.LyricFrameConfig
import org.oxycblt.auxio.playback.lyrics.LyricFrameFocus
import org.oxycblt.auxio.playback.lyrics.LyricFrameRatio
import org.oxycblt.auxio.playback.lyrics.LyricFrameStore
import org.oxycblt.auxio.playback.lyrics.LyricFrameStyle
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.tag.Name

/** 纯 JVM 回归测试：三个本地持久化 Store 迁移到 [NdJson] 后磁盘格式必须 100% 向后兼容。 */
class LocalStoresBatch2Test {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("local-stores-batch2").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun context(dir: File = tempDir): Context =
        mockk<Context>().apply {
            every { filesDir } returns dir
            every { getString(R.string.lbl_listen_later) } returns "稍后听"
        }

    private fun workStore(dir: File = tempDir) = WorkCollectionStore(context(dir))

    private fun metadataStore(dir: File = tempDir) = CustomMetadataStore(context(dir))

    private fun lyricStore(dir: File = tempDir) = LyricFrameStore(context(dir))

    private fun album(
        uid: String,
        title: String = "测试专辑",
        circle: String = "测试社团",
    ): Album {
        val albumName =
            mockk<Name.Known> { every { raw } returns title }
        val artistName =
            mockk<Name.Known> { every { raw } returns circle }
        val artist =
            mockk<Artist> { every { name } returns artistName }
        return mockk<Album>(relaxed = true).apply {
            every { this@apply.uid.toString() } returns uid
            every { this@apply.name } returns albumName
            every { this@apply.artists } returns listOf(artist)
        }
    }

    @Test
    fun workCollectionInitializesWithListenLaterSystemCollection() {
        val store = workStore()

        val list = store.collections.value
        assertEquals(1, list.size)
        assertEquals(WorkCollectionStore.ID_LISTEN_LATER, list[0].id)
        assertEquals("稍后听", list[0].name)
        assertTrue(list[0].isSystem)
        assertTrue(list[0].albumIds.isEmpty())
        assertTrue(store.listenLaterIds.isEmpty())

        @Suppress("UNCHECKED_CAST")
        val parsed = NdJson.parseTyped(store.exportJson()) as List<Map<String, Any?>>
        assertEquals(1, parsed.size)
        assertEquals(WorkCollectionStore.ID_LISTEN_LATER, parsed[0]["id"])
        assertEquals("稍后听", parsed[0]["name"])
        assertEquals(true, parsed[0]["system"])
        assertEquals(emptyList<Any?>(), parsed[0]["albums"])
    }

    @Test
    fun workCollectionCrudToggleAndLookup() {
        val store = workStore()
        val a1 = album("a:1")
        val a2 = album("a:2")

        assertNull(store.createCollection("   "))
        assertEquals(1, store.collections.value.size)

        val created = store.createCollection("  Mix 合集  ")
        assertNotNull(created)
        assertEquals("Mix 合集", created!!.name)
        assertFalse(created.isSystem)
        assertTrue(created.albumIds.isEmpty())

        store.renameCollection(created.id, "  MixCol 合集  ")
        assertEquals("MixCol 合集", store.findByNameOrId(created.id)?.name)
        store.renameCollection(created.id, "   ")
        assertEquals("MixCol 合集", store.findByNameOrId(created.id)?.name)
        store.renameCollection(WorkCollectionStore.ID_LISTEN_LATER, "不应生效")
        assertEquals("稍后听", store.findByNameOrId(WorkCollectionStore.ID_LISTEN_LATER)?.name)

        assertTrue(store.toggleListenLater(a1))
        assertEquals(listOf("a:1"), store.listenLaterIds)
        assertTrue(store.isInListenLater(a1))
        assertFalse(store.isInListenLater(a2))
        assertFalse(store.toggleListenLater(a1))
        assertTrue(store.listenLaterIds.isEmpty())

        assertTrue(store.toggleAlbum(created.id, a1))
        assertTrue(store.toggleAlbum(created.id, a2))
        assertTrue(store.isInCollection(created.id, a1))
        assertEquals(listOf("a:2", "a:1"), store.findByNameOrId(created.id)?.albumIds)
        assertFalse(store.toggleAlbum(created.id, a1))
        assertEquals(listOf("a:2"), store.findByNameOrId(created.id)?.albumIds)

        assertEquals(created.id, store.findByNameOrId("MixCol 合集")?.id)
        assertEquals(created.id, store.findByNameOrId("mixcol 合集")?.id)
        assertEquals(
            WorkCollectionStore.ID_LISTEN_LATER,
            store.findByNameOrId("稍后听")?.id,
        )
        assertNull(store.findByNameOrId("不存在的合集"))

        store.deleteCollection(WorkCollectionStore.ID_LISTEN_LATER)
        assertNotNull(store.findByNameOrId(WorkCollectionStore.ID_LISTEN_LATER))
        store.deleteCollection(created.id)
        assertNull(store.findByNameOrId(created.id))
        assertEquals(1, store.collections.value.size)
    }

    @Test
    fun workCollectionExportRestoreRoundTripAndBadJson() {
        val specialName = "精选 \"A\" \\ B / 中文"
        val specialAlbum = "uid:\"q\"\\b\\中文"
        val source = workStore()
        val created = source.createCollection(specialName)!!
        source.toggleAlbum(created.id, album(specialAlbum))
        source.toggleListenLater(album("a:later"))
        val exported = source.exportJson()

        val targetDir = File(tempDir, "target")
        assertTrue(targetDir.mkdirs())
        val target = workStore(targetDir)
        target.restoreJson("{not json")
        assertEquals(1, target.collections.value.size)
        target.restoreJson(exported)
        target.reloadAfterRestore()

        assertEquals(source.collections.value, target.collections.value)
        assertEquals(exported, target.exportJson())
        assertEquals(listOf("a:later"), target.listenLaterIds)
        assertEquals(listOf(specialAlbum), target.findByNameOrId(created.id)?.albumIds)

        // 坏 JSON 落盘时不得破坏初始系统合集
        File(targetDir, "work_collections.json").writeText("[broken", StandardCharsets.UTF_8)
        val afterCorruption = workStore(targetDir)
        assertEquals(1, afterCorruption.collections.value.size)
        assertEquals(
            WorkCollectionStore.ID_LISTEN_LATER,
            afterCorruption.collections.value[0].id,
        )
    }

    @Test
    fun workCollectionLegacySchemaDefaultsAndDedup() {
        val dir = File(tempDir, "legacy-work")
        assertTrue(dir.mkdirs())
        File(dir, "work_collections.json")
            .writeText(
                """[{"id":"listen_later","name":"稍后听","albums":["a1","a1"," a2 ",""]},""" +
                    """{"id":"c1","name":" 老合集 ","albums":["x"]},""" +
                    """{"id":"","name":"跳过"},{"id":"c2","name":"","albums":[]}]""",
                StandardCharsets.UTF_8,
            )

        val loaded = workStore(dir)
        assertEquals(2, loaded.collections.value.size)
        val listenLater = loaded.collections.value[0]
        assertEquals(WorkCollectionStore.ID_LISTEN_LATER, listenLater.id)
        assertTrue("缺失 system 时 listen_later 应默认为系统合集", listenLater.isSystem)
        assertEquals(listOf("a1", "a2"), listenLater.albumIds)
        val custom = loaded.collections.value[1]
        assertEquals("老合集", custom.name)
        assertEquals("c1", custom.id)
        assertFalse(custom.isSystem)
        assertEquals(listOf("x"), custom.albumIds)
    }

    @Test
    fun customMetadataOverridesDedupAndClear() {
        val store = metadataStore()

        store.setAlbumTitle("a1", "  标题 \"A\" \\ 中文  ")
        assertEquals("标题 \"A\" \\ 中文", store.albumTitleOverride("a1"))
        store.setAlbumTitle("a1", "  ")
        assertNull(store.albumTitleOverride("a1"))
        store.setAlbumTitle("a1", null)
        assertNull(store.albumTitleOverride("a1"))

        store.setSongTitle("s1", "  曲名  ")
        assertEquals("曲名", store.songTitleOverride("s1"))
        store.setSongTitle("s1", null)
        assertNull(store.songTitleOverride("s1"))

        store.setTrackOrder("a1", listOf("s1", "s2", "s1", "s3"))
        assertEquals(listOf("s1", "s2", "s3"), store.trackOrderOverride("a1"))
        store.setTrackOrder("a1", emptyList())
        assertNull(store.trackOrderOverride("a1"))
        store.setTrackOrder("a1", listOf("s9"))
        store.setTrackOrder("a1", null)
        assertNull(store.trackOrderOverride("a1"))
    }

    @Test
    fun customMetadataExportRestoreRoundTripBadJsonAndLegacyFields() {
        val source = metadataStore()
        source.setAlbumTitle("a:1", "  中文 \"专辑\" \\ 1  ")
        source.setSongTitle("s:1", "  曲目 \\ \"2\"  ")
        source.setTrackOrder("a:1", listOf("s:2", "s:1", "s:2"))
        val exported = source.exportJson()

        @Suppress("UNCHECKED_CAST")
        val root = NdJson.parseTyped(exported) as Map<String, Any?>
        assertEquals(setOf("albumTitles", "songTitles", "trackOrders"), root.keys)
        assertEquals("中文 \"专辑\" \\ 1", (root["albumTitles"] as Map<*, *>)["a:1"])
        assertEquals(listOf("s:2", "s:1"), (root["trackOrders"] as Map<*, *>)["a:1"])

        val targetDir = File(tempDir, "meta-target")
        assertTrue(targetDir.mkdirs())
        val target = metadataStore(targetDir)
        target.restoreJson("{oops")
        assertEquals(CustomMetadataState(), target.state.value)
        target.restoreJson(exported)
        target.reloadAfterRestore()

        assertEquals(source.state.value, target.state.value)
        assertEquals(exported, target.exportJson())

        // 部分键 + 空值容错
        target.restoreJson(
            """{"albumTitles":{"a:2":" 有效 "},"songTitles":{"s:2":"  "},""" +
                """"trackOrders":{"a:2":["s:1",""," s:2 "]}}"""
        )
        assertEquals("有效", target.albumTitleOverride("a:2"))
        assertNull(target.songTitleOverride("s:2"))
        assertEquals(listOf("s:1", "s:2"), target.trackOrderOverride("a:2"))
        assertNull(target.albumTitleOverride("a:1"))
    }

    @Test
    fun lyricConfigsEncodeDecodeRoundTripAllFields() {
        val key = "a:uid\"1\\中文"
        val cfg =
            LyricFrameConfig(
                enabled = true,
                albumTitle = "标题 \"A\" \\ 中文",
                circle = "社团 \\ \"B\"",
                style = LyricFrameStyle.TOP_BOTTOM,
                imageKey = "cover:\"special\"\\path",
                ratio = LyricFrameRatio.RATIO_4_3,
                focus = LyricFrameFocus(fx = 0.3125f, fy = 0.75f, zoom = 2.25f),
                callVoiceMode = true,
            )
        val json = LyricFrameStore.encodeConfigs(mapOf(key to cfg))

        @Suppress("UNCHECKED_CAST")
        val root = NdJson.parseTyped(json) as Map<String, Map<String, Any?>>
        val obj = root[key]!!
        assertEquals(setOf("enabled", "albumTitle", "circle", "style", "imageKey", "ratio", "focusX", "focusY", "zoom", "callVoiceMode"), obj.keys)
        assertEquals("top_bottom", obj["style"])
        assertEquals("4:3", obj["ratio"])
        assertEquals(0.3125, (obj["focusX"] as Number).toDouble(), 0.00001)
        assertEquals(0.75, (obj["focusY"] as Number).toDouble(), 0.00001)
        assertEquals(2.25, (obj["zoom"] as Number).toDouble(), 0.00001)
        assertEquals(true, obj["callVoiceMode"])

        assertEquals(mapOf(key to cfg), LyricFrameStore.decodeConfigs(json))
        assertNull(LyricFrameStore.decodeConfigs("{broken"))
    }

    @Test
    fun lyricConfigsEncodeSanitizesNonFiniteFocus() {
        val cfg =
            LyricFrameConfig(
                focus = LyricFrameFocus(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
            )
        val json = LyricFrameStore.encodeConfigs(mapOf("a:1" to cfg))

        @Suppress("UNCHECKED_CAST")
        val obj = (NdJson.parseTyped(json) as Map<String, Map<String, Any?>>)["a:1"]!!
        assertEquals(0.5, (obj["focusX"] as Number).toDouble(), 0.00001)
        assertEquals(0.5, (obj["focusY"] as Number).toDouble(), 0.00001)
        assertEquals(1.0, (obj["zoom"] as Number).toDouble(), 0.00001)
        assertEquals(mapOf("a:1" to LyricFrameConfig()), LyricFrameStore.decodeConfigs(json))
    }

    @Test
    fun lyricConfigsP1LegacyFormatIsBackwardCompatible() {
        val raw = """{"a:legacy":{"enabled":true,"albumTitle":"旧标题","circle":"旧社团"}}"""
        val decoded = LyricFrameStore.decodeConfigs(raw)
        assertNotNull(decoded)
        assertEquals(
            mapOf(
                "a:legacy" to
                    LyricFrameConfig(
                        enabled = true,
                        albumTitle = "旧标题",
                        circle = "旧社团",
                    )
            ),
            decoded,
        )
    }

    @Test
    fun lyricStoreDiskPersistenceAndResolvePriority() = runBlocking {
        val store = lyricStore()
        val primary = album("uid-primary", "同一专辑", "同一社团")
        val rescanned = album("uid-rescanned", "同一专辑", "同一社团")
        val unrelated = album("uid-other", "别的专辑", "别的社团")
        val key = store.keyFor(primary)
        val cfg =
            LyricFrameConfig(
                enabled = true,
                albumTitle = "同一专辑",
                circle = "同一社团",
                style = LyricFrameStyle.OVERLAY,
                ratio = LyricFrameRatio.RATIO_1_1,
                focus = LyricFrameFocus(0.25f, 0.625f, 1.5f),
                callVoiceMode = true,
            )

        store.setConfig(key, cfg)
        store.reloadAfterRestore()

        assertEquals(cfg, store.peek(key))
        assertEquals(cfg, store.resolve(primary))
        assertEquals("主键失效后按 albumTitle + circle 兜底命中", cfg, store.resolve(rescanned))
        assertNull(store.resolve(unrelated))

        // 主键存在时优先于兜底匹配
        val override = cfg.copy(enabled = false, callVoiceMode = false)
        store.setConfig(store.keyFor(rescanned), override)
        store.reloadAfterRestore()
        assertEquals(override, store.resolve(rescanned))

        store.clearOverride(key)
        store.reloadAfterRestore()
        assertNull(store.peek(key))
        assertEquals(override, store.resolve(rescanned))
        assertEquals("仅剩兜底记录时主专辑也走兜底匹配", override, store.resolve(primary))

        store.clearOverride(store.keyFor(rescanned))
        store.reloadAfterRestore()
        assertNull(store.resolve(primary))
        assertNull(store.resolve(rescanned))
    }
}
