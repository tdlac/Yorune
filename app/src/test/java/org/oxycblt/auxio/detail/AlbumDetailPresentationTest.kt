/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumDetailPresentationTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.DoujinSection
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.auxio.webdav.doujin.parseDoujinJson

class AlbumDetailPresentationTest {
    private val meta =
        requireNotNull(
            parseDoujinJson(
                """
                {
                  "product_id": "RJ360371",
                  "title": "“奶声奶气”的后辈进入了发情期。",
                  "cv": ["一条ひらめ"],
                  "cast_names": ["夜宫 色"],
                  "sections": [
                    {"kind": "story", "heading": "故事", "text": "他现在已经变成年下小男友了。"},
                    {"kind": "cast", "heading": "人物介绍", "text": "◆夜宫 色(Yorumiya Shiki)\n拥有狼一样的耳朵及尾巴的狼人青年。"}
                  ]
                }
                """
                    .trimIndent()
            )
        )

    @Test
    fun characterNameDoesNotUseVoiceActor() {
        assertEquals(listOf("夜宫 色"), meta.albumCharacterNames)
        val derived = meta.copy(castNames = emptyList()).albumCharacterNames
        assertEquals(listOf("夜宫 色"), derived)
        assertFalse(derived.any { it.contains("一条") })
    }

    @Test
    fun characterNamesTrimBlanksAndDuplicatesWithoutDroppingOtherCharacters() {
        assertEquals(
            listOf("夜宫 色", "女主角"),
            meta.copy(castNames = listOf(" 夜宫 色 ", "", "夜宫 色", "女主角", " ")).albumCharacterNames,
        )
    }

    @Test
    fun introductionPrefersCharacterProfileOverStory() {
        assertEquals(DoujinSectionKind.CAST, meta.albumIntroduction?.kind)
        assertEquals("◆夜宫 色(Yorumiya Shiki)\n拥有狼一样的耳朵及尾巴的狼人青年。", meta.albumIntroduction?.text)
    }

    @Test
    fun missingCharacterProfileFallsBackToStory() {
        val storyOnly =
            meta.copy(sections = meta.sections.filter { it.kind == DoujinSectionKind.STORY })
        assertEquals(DoujinSectionKind.STORY, storyOnly.albumIntroduction?.kind)
        assertEquals("他现在已经变成年下小男友了。", storyOnly.albumIntroduction?.text)
    }

    @Test
    fun blankCharacterProfileDoesNotHideStory() {
        val blankProfile =
            meta.copy(
                sections =
                    listOf(DoujinSection(DoujinSectionKind.CAST, "人物", " "), meta.sections.first())
            )
        assertEquals(DoujinSectionKind.STORY, blankProfile.albumIntroduction?.kind)
    }

    @Test
    fun emptyMetadataDoesNotInventCharacterOrIntroduction() {
        val empty = meta.copy(castNames = emptyList(), sections = emptyList())
        assertEquals(emptyList<String>(), empty.albumCharacterNames)
        assertNull(empty.albumIntroduction)
    }

    @Test
    fun modelCharactersJoinTheNameRowWithoutRepeatingThePcSpellings() {
        val withAi =
            meta.copy(
                castNames = listOf("夜宫色", "夜宫 色"),
                characters =
                    listOf(DoujinCharacter("夜宫 色", "狼人青年。"), DoujinCharacter("六条 銀", "配音角色。")),
            )
        // 模型先写，PC 的全名表补上介绍没覆盖的人；「夜宫 色」与「夜宫色」只留一条。
        assertEquals(listOf("夜宫 色", "六条 銀"), withAi.albumCharacterNames)
    }

    @Test
    fun portraitToWideRetainsSameSongIndex() {
        assertEquals(4, albumScrollPosition(5, 1, 0))
    }

    @Test
    fun wideToPortraitRetainsSameSongIndex() {
        assertEquals(5, albumScrollPosition(4, 0, 1))
    }

    @Test
    fun portraitContentDoesNotRestoreToNegativeIndexInWideLayout() {
        assertEquals(0, albumScrollPosition(0, 1, 0))
    }

    @Test
    fun sameLayoutKeepsPosition() {
        assertEquals(5, albumScrollPosition(5, 1, 1))
        assertEquals(4, albumScrollPosition(4, 0, 0))
    }
}
