/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * OrphanExtrasOwnerTest.kt is part of Auxio.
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

class OrphanExtrasOwnerTest {

    private fun resolve(orphan: String, vararg audioDirs: String, stopAt: String = "") =
        OrphanExtrasOwner.resolve(orphan, audioDirs.toSet(), stopAt, WebDavScanner.MAX_EXTRA_DIR_DEPTH)

    @Test
    fun collectionImageFolder_isNotSprayedOverEveryAlbum() {
        // 分类/图片包 不属于 分类 下任何一张专辑
        assertNull(resolve("音声/图片包", "音声/RJ01000001", "音声/RJ01000002/正篇"))
        assertNull(resolve("音声/杂项/壁纸", "音声/RJ01000001", "音声/RJ01000002"))
    }

    @Test
    fun collectionOfNonRjAlbums_isNotAnOwner() {
        assertNull(resolve("合集/插画", "合集/专辑甲", "合集/专辑乙"))
    }

    @Test
    fun bonusFolderInsideRjAlbum_attachesToThatAlbum() {
        assertEquals(
            "音声/RJ01000002",
            resolve("音声/RJ01000002/特典/插画", "音声/RJ01000001", "音声/RJ01000002/正篇"),
        )
    }

    @Test
    fun albumWithSingleAudioBranch_ownsSiblingBonus() {
        assertEquals("专辑甲", resolve("专辑甲/特典", "专辑甲/本编"))
    }

    @Test
    fun albumWithFormatBranches_ownsSiblingBonus() {
        assertEquals("专辑甲", resolve("专辑甲/特典", "专辑甲/mp3", "专辑甲/wav"))
    }

    @Test
    fun dirWithOwnAudio_ownsSubfolder() {
        assertEquals("专辑甲", resolve("专辑甲/插画", "专辑甲"))
    }

    @Test
    fun scanRoot_isNeverAnOwner() {
        assertNull(
            resolve(
                "https://h/dav/imgs",
                "https://h/dav/a",
                stopAt = "https://h/dav",
            )
        )
    }

    @Test
    fun collectionRootWithLooseAudioAndRjChildren_neverOwnsOrphan() {
        // 同步盘 自身散装了音频/zip（在 audioDirs 中），且挂着多个 RJ 专辑子目录。
        // 根目录图片包、以及更深一层的杂项目录，都不能挂到 同步盘 上。
        val audioDirs =
            arrayOf(
                "同步盘",
                "同步盘/[社团][RJ338882]",
                "同步盘/[社团][RJ01204747]",
            )
        assertNull(resolve("同步盘/图片包", *audioDirs))
        assertNull(resolve("同步盘/杂项/壁纸", *audioDirs))
    }

    @Test
    fun albumRootWithLooseAudioAndFormatChildren_ownsSiblingBonus() {
        // 专辑自身有音频，且音频只落在 CD1 / wav 这类分碟/格式子目录 → 仍是单张专辑根。
        assertEquals(
            "专辑甲",
            resolve("专辑甲/特典", "专辑甲", "专辑甲/CD1", "专辑甲/wav"),
        )
        assertEquals(
            "专辑乙",
            resolve("专辑乙/插画", "专辑乙", "专辑乙/WAV", "专辑乙/mp3"),
        )
    }

    @Test
    fun collectionRootWithLooseAudioAndPlainAlbumChildren_neverOwnsOrphan() {
        // 合集自身散装文件 + 多个无 RJ 的不同专辑子目录 → 不能当归属。
        assertNull(
            resolve(
                "分类/图片包",
                "分类",
                "分类/专辑A",
                "分类/专辑B",
            )
        )
    }
}
