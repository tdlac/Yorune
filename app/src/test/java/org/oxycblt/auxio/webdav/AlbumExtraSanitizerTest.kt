/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumExtraSanitizerTest.kt is part of Auxio.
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

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.zip.ZipUrl

class AlbumExtraSanitizerTest {

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val raw = firstArg<String>()
            mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
    }

    private fun extra(uri: String, name: String): ExtraMediaItem =
        ExtraMediaItem(
            name = name,
            uri = Uri.parse(uri),
            type = ExtraMediaItem.MediaType.IMAGE,
            sizeBytes = 1024L,
            parentDirName = "bonus",
        )

    private fun keptUris(result: AlbumExtraSanitizer.SanitizeResult): List<String> =
        result.extras.map { it.uri.toString() }

    @Test
    fun brokenRelativeExtraUri_isRemoved() {
        // 无 scheme 的 /f/xxx/... 是历史脏数据，永远打不开，必须剔除。
        val song = Cloud139Url.buildFileUrl("id1", "同步盘/[社团][RJ01181001]/CD1/01.flac")
        val own = Cloud139Url.buildFileUrl("id2", "同步盘/[社团][RJ01181001]/イラスト/1.jpg")
        val broken = "/f/xxx/cover.jpg"

        val result =
            AlbumExtraSanitizer.sanitize(
                songUrls = listOf(song),
                songDecodedPaths = emptyList(),
                albumRjCode = "RJ01181001",
                extras = listOf(extra(broken, "cover.jpg"), extra(own, "1.jpg")),
            )

        assertEquals(listOf(own), keptUris(result))
        assertEquals(1, result.removedCount)
    }

    @Test
    fun zipAlbumAtSyncRoot_keepsOnlySameArchiveExtras() {
        // 散装 zip 落在 /同步盘 根目录没有 RJ 作用域：同压缩包条目全留，一条兄弟文件都不继承。
        val archive = "https://nas.local/dav/同步盘/F10的蘑菇.zip"
        val song = ZipUrl.build(archive, "01.mp3")
        val sameImage = ZipUrl.build(archive, "插画/1.jpg")
        val sameText = ZipUrl.build(archive, "readme.txt")
        val otherRjCover = "https://nas.local/dav/同步盘/[社团][RJ338882]/cover.jpg"
        val otherZipEntry = ZipUrl.build("https://nas.local/dav/同步盘/另一张.zip", "cover.jpg")

        val result =
            AlbumExtraSanitizer.sanitize(
                songUrls = listOf(song),
                songDecodedPaths = emptyList(),
                albumRjCode = null,
                extras =
                    listOf(
                        extra(sameImage, "1.jpg"),
                        extra(sameText, "readme.txt"),
                        extra(otherRjCover, "cover.jpg"),
                        extra(otherZipEntry, "other.zip"),
                    ),
            )

        assertEquals(listOf(sameImage, sameText), keptUris(result))
        assertEquals(2, result.removedCount)
    }

    @Test
    fun zipAlbumInRjDir_keepsSameArchiveAndSiblingLooseExtras() {
        // 压缩包位于专属 RJ 目录：同压缩包条目 + 同 [RJ123456] 目录下的散装特典都留，其他 RJ 目录剔除。
        val archive = "https://nas.local/dav/同步盘/[社团][RJ123456]/work.zip"
        val song = ZipUrl.build(archive, "01.mp3")
        val sameArchiveImage = ZipUrl.build(archive, "插画/1.jpg")
        val looseReadme = "https://nas.local/dav/同步盘/[社团][RJ123456]/readme.txt"
        val looseIllustration = "https://nas.local/dav/同步盘/[社团][RJ123456]/イラスト/2.jpg"
        val crossRjCover = "https://nas.local/dav/同步盘/[社团][RJ999999]/cover.jpg"

        val result =
            AlbumExtraSanitizer.sanitize(
                songUrls = listOf(song),
                songDecodedPaths = emptyList(),
                albumRjCode = "RJ123456",
                extras =
                    listOf(
                        extra(sameArchiveImage, "1.jpg"),
                        extra(looseReadme, "readme.txt"),
                        extra(looseIllustration, "2.jpg"),
                        extra(crossRjCover, "cover.jpg"),
                    ),
            )

        assertEquals(listOf(sameArchiveImage, looseReadme, looseIllustration), keptUris(result))
        assertEquals(1, result.removedCount)
    }

    @Test
    fun cloud139RjAlbum_keepsOwnExtrasAndRemovesCrossRjCover() {
        // 移动云盘 RJ 专辑：CD1 子目录上溯到 [RJ01181001] 目录作为作用域。
        val song = Cloud139Url.buildFileUrl("id1", "同步盘/[社团][RJ01181001] 标题/CD1/01.flac")
        val ownIllustration =
            Cloud139Url.buildFileUrl("id2", "同步盘/[社团][RJ01181001] 标题/イラスト/1.jpg")
        val ownReadme =
            Cloud139Url.buildFileUrl("id3", "同步盘/[社团][RJ01181001] 标题/readme.txt")
        val crossCover = Cloud139Url.buildFileUrl("id4", "同步盘/[社团][RJ338882]/cover.jpg")

        val result =
            AlbumExtraSanitizer.sanitize(
                songUrls = listOf(song),
                songDecodedPaths = emptyList(),
                albumRjCode = "RJ01181001",
                extras =
                    listOf(
                        extra(ownIllustration, "1.jpg"),
                        extra(ownReadme, "readme.txt"),
                        extra(crossCover, "cover.jpg"),
                    ),
            )

        assertEquals(listOf(ownIllustration, ownReadme), keptUris(result))
        assertEquals(1, result.removedCount)
    }

    @Test
    fun plainMultiLevelAlbum_keepsOwnBonusAndRemovesSiblingAlbumCover() {
        // 无 RJ 的多级目录专辑：作用域为该作品目录，兄弟作品目录的特典必须剔除。
        val song = "同步盘/某社团/某作品/01.mp3"
        val ownBonus = "同步盘/某社团/某作品/特典/1.jpg"
        val siblingCover = "同步盘/某社团/另一作品/cover.jpg"

        val result =
            AlbumExtraSanitizer.sanitize(
                songUrls = listOf(song),
                songDecodedPaths = emptyList(),
                albumRjCode = null,
                extras = listOf(extra(ownBonus, "1.jpg"), extra(siblingCover, "cover.jpg")),
            )

        assertEquals(listOf(ownBonus), keptUris(result))
        assertEquals(1, result.removedCount)
    }

    @Test
    fun encodedWebDavUrl_decodesBeforeScopingExtras() {
        // WebDAV 路径经过 URL 编码，归一化时必须先解码再比较作用域。
        val song = "https://nas.local/dav/%E5%90%8C%E6%AD%A5/%5BRJ111111%5D/01.mp3"
        val ownBonus =
            "https://nas.local/dav/%E5%90%8C%E6%AD%A5/%5BRJ111111%5D/%E3%82%A4%E3%83%A9%E3%82%B9%E3%83%88/1.jpg"
        val crossCover = "https://nas.local/dav/%E5%90%8C%E6%AD%A5/%5BRJ999999%5D/cover.jpg"

        val result =
            AlbumExtraSanitizer.sanitize(
                songUrls = listOf(song),
                songDecodedPaths = emptyList(),
                albumRjCode = "RJ111111",
                extras = listOf(extra(ownBonus, "1.jpg"), extra(crossCover, "cover.jpg")),
            )

        assertEquals(listOf(ownBonus), keptUris(result))
        assertEquals(1, result.removedCount)
    }
}
