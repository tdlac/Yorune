/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumExtraMediaTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail.extra

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.interpret.SimpleNaming

class AlbumExtraMediaTest {

    @Test
    fun testInferMediaType() {
        assertEquals(ExtraMediaItem.MediaType.PDF, ExtraMediaItem.inferType("script.pdf"))
        assertEquals(ExtraMediaItem.MediaType.PDF, ExtraMediaItem.inferType("SCENARIO.PDF"))
        assertEquals(ExtraMediaItem.MediaType.TXT, ExtraMediaItem.inferType("scenario.txt"))
        // 歌词不是特典
        assertNull(ExtraMediaItem.inferType("lyrics.lrc"))
        assertEquals(ExtraMediaItem.MediaType.IMAGE, ExtraMediaItem.inferType("illust_01.jpg"))
        assertEquals(ExtraMediaItem.MediaType.IMAGE, ExtraMediaItem.inferType("bonus.PNG"))
        assertEquals(ExtraMediaItem.MediaType.IMAGE, ExtraMediaItem.inferType("art.webp"))
        assertEquals(ExtraMediaItem.MediaType.VIDEO, ExtraMediaItem.inferType("preview.mp4"))
        assertEquals(ExtraMediaItem.MediaType.VIDEO, ExtraMediaItem.inferType("bonus_pv.mkv"))
        assertEquals(ExtraMediaItem.MediaType.VIDEO, ExtraMediaItem.inferType("clip.webm"))

        assertNull(ExtraMediaItem.inferType("audio.mp3"))
        assertNull(ExtraMediaItem.inferType("audio.flac"))
        assertNull(ExtraMediaItem.inferType("archive.zip"))
    }

    @Test
    fun testFormattedSize() {
        val item1 =
            ExtraMediaItem("test.txt", mockk(relaxed = true), ExtraMediaItem.MediaType.TXT, 500L)
        assertEquals("500 B", item1.formattedSize())

        val item2 =
            ExtraMediaItem("script.pdf", mockk(relaxed = true), ExtraMediaItem.MediaType.PDF, 2048L)
        assertEquals("2.0 KB", item2.formattedSize())

        val item3 =
            ExtraMediaItem(
                "video.mp4",
                mockk(relaxed = true),
                ExtraMediaItem.MediaType.VIDEO,
                10 * 1024 * 1024L,
            )
        assertEquals("10.0 MB", item3.formattedSize())
    }

    @Test
    fun testWebDavAlbumExtraMedia() {
        val dummyUri: Uri = mockk(relaxed = true)
        val extras =
            listOf(
                ExtraMediaItem("script.pdf", dummyUri, ExtraMediaItem.MediaType.PDF, 1024L),
                ExtraMediaItem("art.png", dummyUri, ExtraMediaItem.MediaType.IMAGE, 2048L),
            )
        val album =
            WebDavAlbum(
                uid = createMusicUid('a', "test_album"),
                name = SimpleNaming.name("Bonus Voice Drama", null),
                songs = emptyList(),
                artists = emptyList(),
                extraMedia = extras,
            )

        assertEquals(2, album.extraMedia.size)
        assertEquals("script.pdf", album.extraMedia[0].name)
        assertEquals(ExtraMediaItem.MediaType.PDF, album.extraMedia[0].type)
        assertEquals("art.png", album.extraMedia[1].name)
        assertEquals(ExtraMediaItem.MediaType.IMAGE, album.extraMedia[1].type)
    }

    @Test
    fun testBonusSubDirPenetrationAndCoverFilter() {
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers
            {
                val f = firstArg<File>()
                val uriStr = "file://" + f.absolutePath.replace('\\', '/')
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns uriStr }
            }
        every { Uri.parse(any()) } answers
            {
                val s = firstArg<String>()
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns s }
            }

        val tempDir = Files.createTempDirectory("auxio_extra_penetration_test").toFile()
        try {
            // 根目录下包含 cover.jpg 与 01.flac
            File(tempDir, "cover.jpg").createNewFile()
            File(tempDir, "01.flac").createNewFile()

            // 子目录 03_插图/01.png 与 03_插图/02.png
            val subDir = File(tempDir, "03_插图").apply { mkdirs() }
            File(subDir, "01.png").createNewFile()
            File(subDir, "02.png").createNewFile()

            val results = AlbumExtraMediaResolver.scanLocalDirectory(tempDir)

            // 断言验证：根目录的 cover.jpg 被正确排除，03_插图 子目录内的 2 张图片成功提取，总数正确 (size == 2)
            assertEquals(2, results.size)
            assertEquals(ExtraMediaItem.MediaType.IMAGE, results[0].type)
            assertEquals(ExtraMediaItem.MediaType.IMAGE, results[1].type)
            assertEquals("03_插图", results[0].parentDirName)
            assertEquals("03_插图", results[1].parentDirName)

            val names = results.map { it.name }.toSet()
            assertTrue("01.png should be included", names.contains("01.png"))
            assertTrue("02.png should be included", names.contains("02.png"))
            assertFalse("cover.jpg in root dir must be filtered out", names.contains("cover.jpg"))
            assertFalse("01.flac must be filtered out", names.contains("01.flac"))
        } finally {
            unmockkStatic(Uri::class)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testNestedSubDirsUseRelativeLabelsAndRespectDepthCap() {
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers
            {
                val f = firstArg<File>()
                val uriStr = "file://" + f.absolutePath.replace('\\', '/')
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns uriStr }
            }

        val tempDir = Files.createTempDirectory("auxio_extra_depth_test").toFile()
        try {
            File(tempDir, "01.flac").createNewFile()
            File(tempDir, "cover.jpg").createNewFile()
            File(tempDir, "台本.lrc").createNewFile()

            val bonus = File(tempDir, "特典").apply { mkdirs() }
            File(bonus, "01.png").createNewFile()
            val nested = File(bonus, "插画").apply { mkdirs() }
            File(nested, "02.png").createNewFile()

            // 第 5 层的文件必须被深度上限挡在外面
            var deep = bonus
            listOf("a", "b", "c", "d").forEach { deep = File(deep, it).apply { mkdirs() } }
            File(deep, "deep.png").createNewFile()

            val labels =
                AlbumExtraMediaResolver.scanLocalDirectory(tempDir).associate {
                    it.name to it.parentDirName
                }

            assertEquals("特典", labels["01.png"])
            assertEquals("特典/插画", labels["02.png"])
            assertFalse(labels.containsKey("deep.png"))
            assertFalse(labels.containsKey("台本.lrc"))
            assertFalse(labels.containsKey("cover.jpg"))
        } finally {
            unmockkStatic(Uri::class)
            tempDir.deleteRecursively()
        }
    }

    private fun item(name: String, type: ExtraMediaItem.MediaType, dir: String = "") =
        ExtraMediaItem(name, mockk(relaxed = true), type, 1024L, dir)

    @Test
    fun testCategoryOrderAndCollapse() {
        val mixed =
            listOf(
                item("pv.mp4", ExtraMediaItem.MediaType.VIDEO),
                item("art.png", ExtraMediaItem.MediaType.IMAGE, "Bonus"),
                item("台本.txt", ExtraMediaItem.MediaType.TXT),
                item("设定.pdf", ExtraMediaItem.MediaType.PDF),
            )
        // PDF 与 TXT 归入同一类，分类顺序跟弹窗筛选 Chip 一致
        assertEquals(
            listOf(
                ExtraMediaItem.Category.DOCS,
                ExtraMediaItem.Category.IMAGES,
                ExtraMediaItem.Category.VIDEOS,
            ),
            extraMediaCategories(mixed),
        )
        assertTrue(extraMediaCategories(emptyList()).isEmpty())
        assertEquals(
            listOf(ExtraMediaItem.Category.DOCS),
            extraMediaCategories(listOf(item("设定.pdf", ExtraMediaItem.MediaType.PDF))),
        )
    }

    @Test
    fun testFolderGroupsStayQuietWhenEverythingSharesOneFolder() {
        val sameFolder =
            listOf(
                item("01.png", ExtraMediaItem.MediaType.IMAGE, "Bonus"),
                item("02.png", ExtraMediaItem.MediaType.IMAGE, "Bonus"),
            )
        val groups = extraMediaFolderGroups(sameFolder)
        // 只有一组时不插分组标题
        assertEquals(1, groups.size)
        assertEquals("Bonus", groups[0].first)
        assertEquals(2, groups[0].second.size)

        val spread =
            listOf(
                item("台本.txt", ExtraMediaItem.MediaType.TXT),
                item("01.png", ExtraMediaItem.MediaType.IMAGE, "Bonus"),
                item("设定.pdf", ExtraMediaItem.MediaType.PDF, "台本"),
            )
        val spreadGroups = extraMediaFolderGroups(spread)
        assertEquals(listOf("", "Bonus", "台本"), spreadGroups.map { it.first })
        assertEquals(listOf(1, 1, 1), spreadGroups.map { it.second.size })
    }

    @Test
    fun testDominantTypePicksTheMajority() {
        val docs =
            listOf(
                item("01.txt", ExtraMediaItem.MediaType.TXT),
                item("02.txt", ExtraMediaItem.MediaType.TXT),
                item("设定.pdf", ExtraMediaItem.MediaType.PDF),
            )
        assertEquals(ExtraMediaItem.MediaType.TXT, extraDominantType(docs))
        assertEquals(
            ExtraMediaItem.MediaType.PDF,
            extraDominantType(listOf(item("设定.pdf", ExtraMediaItem.MediaType.PDF))),
        )
    }

    @Test
    fun testMergeProbedExtras_handlesAdditionsDeletionsAndOfflineFallback() {
        fun extraAt(url: String, name: String, type: ExtraMediaItem.MediaType): ExtraMediaItem {
            val uri = mockk<Uri>(relaxed = true).also { every { it.toString() } returns url }
            return ExtraMediaItem(name, uri, type, 1024L, "")
        }

        val root = "http://host/dav/RJ100001"
        val kept = extraAt("$root/01.png", "01.png", ExtraMediaItem.MediaType.IMAGE)
        val deleted = extraAt("$root/deleted.png", "deleted.png", ExtraMediaItem.MediaType.IMAGE)
        val added = extraAt("$root/02.png", "02.png", ExtraMediaItem.MediaType.IMAGE)
        val outside = extraAt("http://host/dav/other/note.txt", "note.txt", ExtraMediaItem.MediaType.TXT)

        // 1. 探测成功（probed != null）：新增出现、已删消失、子树外条目保留
        val merged =
            AlbumExtraMediaResolver.mergeProbedExtras(
                cached = listOf(kept, deleted, outside),
                probed = listOf(kept, added),
                isInProbedSubtree = { it.uri.toString().startsWith("$root/") },
            )
        assertEquals(listOf("01.png", "02.png", "note.txt"), merged.map { it.name })

        // 2. 探测失败（probed == null）：完整保留旧缓存
        val offline =
            AlbumExtraMediaResolver.mergeProbedExtras(
                cached = listOf(kept, deleted),
                probed = null,
                isInProbedSubtree = { it.uri.toString().startsWith("$root/") },
            )
        assertEquals(listOf("01.png", "deleted.png"), offline.map { it.name })
    }

    @Test
    fun testProbeRootResolution_handlesNestedDirsAndCloud139() {
        fun songAt(url: String): Song {
            val uri =
                mockk<Uri>(relaxed = true).also {
                    every { it.toString() } returns url
                    every { it.scheme } returns url.substringBefore(':')
                }
            return mockk<Song>(relaxed = true).also { every { it.uri } returns uri }
        }

        val webDavAlbum =
            WebDavAlbum(
                uid = createMusicUid('a', "probe_webdav"),
                name = SimpleNaming.name("Work", null),
                songs =
                    listOf(
                        songAt("http://host/dav/RJ01742637/正篇/01.wav"),
                        songAt("http://host/dav/RJ01742637/特典/02.wav"),
                    ),
                artists = emptyList(),
            )
        assertEquals(
            "http://host/dav/RJ01742637",
            AlbumExtraMediaResolver.resolveWebDavProbeRoot(webDavAlbum, "http://host/dav/"),
        )

        val cloudAlbum =
            WebDavAlbum(
                uid = createMusicUid('a', "probe_cloud"),
                name = SimpleNaming.name("Work", null),
                songs =
                    listOf(
                        songAt("https://cmcloud139.internal/f/id1/works/RJ01742637/CD1/01.mp3")
                    ),
                artists = emptyList(),
            )
        assertEquals(
            "works/RJ01742637",
            AlbumExtraMediaResolver.resolveCloud139ProbeRelDir(cloudAlbum),
        )
    }
}
