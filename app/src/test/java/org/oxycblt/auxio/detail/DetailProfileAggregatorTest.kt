/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DetailProfileAggregatorTest.kt is part of Auxio.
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter

class DetailProfileAggregatorTest {

    @Test
    fun circleCvStatsSplitsFeaturedAndRemainingWithSharesAndYearSpan() {
        val works =
            listOf(
                CircleCvWorkInput(listOf("六条銀"), "2022"),
                CircleCvWorkInput(listOf("六条 銀", "一介"), "2024"),
                CircleCvWorkInput(listOf("六条銀"), "2026"),
                CircleCvWorkInput(listOf("一介", "一介"), "2025"),
                CircleCvWorkInput(listOf("昼海大吉"), "2026"),
            )
        val result = DetailProfileAggregator.aggregateCircleCvStats(works)
        assertEquals(5, result.totalCanonicalWorks)
        assertEquals(3, result.totalUniqueCvs)
        assertEquals(2, result.featured.size)
        assertEquals(1, result.remaining.size)

        val top = result.featured[0]
        assertEquals("六条銀", top.name)
        assertEquals(3, top.workCount)
        assertEquals(60, top.sharePercent)
        assertEquals("2022–2026", top.yearSpanLabel)

        val second = result.featured[1]
        assertEquals("一介", second.name)
        assertEquals(2, second.workCount)
        assertEquals(40, second.sharePercent)
        assertEquals("2024–2025", second.yearSpanLabel)

        val single = result.remaining[0]
        assertEquals("昼海大吉", single.name)
        assertEquals(1, single.workCount)
        assertEquals(20, single.sharePercent)
        assertEquals("2026", single.yearSpanLabel)
    }

    @Test
    fun circleCvStatsCapsFeaturedAtSixAndKeepsSingleWorksInRemaining() {
        val works =
            buildList {
                for (i in 1..8) {
                    val repeats = if (i <= 7) 2 else 1
                    repeat(repeats) {
                        add(CircleCvWorkInput(listOf("CV_$i"), "2025"))
                    }
                }
            }
        val result = DetailProfileAggregator.aggregateCircleCvStats(works)
        assertEquals(6, result.featured.size)
        assertEquals(2, result.remaining.size)
        assertTrue(result.remaining.any { it.workCount == 2 })
        assertTrue(result.remaining.any { it.workCount == 1 })
    }

    @Test
    fun artistCharactersMergesAcrossSequelsAndAliasesWithDescriptionsAndCoStarOrder() {
        val kaito1 =
            ArtistCharacterAlbumInput(
                album = "w1",
                title = "系列作 1",
                detailLine = "RJ001 · 2024-01-01",
                shortLine = "RJ001 · 2024-01-01",
                releaseDay = "2024-01-01",
                seriesName = "偶像系列",
                cast = listOf(CharacterProfileNames("KAITO", listOf("本郷快斗"))),
                descriptionsByKey =
                    DetailProfileAggregator.buildCharacterDescriptionIndex(
                        listOf(DoujinCharacter("KAITO", "傲娇年下偶像"))
                    ),
                isCoStarWork = false,
            )
        val kaito2 =
            ArtistCharacterAlbumInput(
                album = "w2",
                title = "系列作 2",
                detailLine = "RJ002 · 2026-02-01",
                shortLine = "RJ002 · 2026-02-01",
                releaseDay = "2026-02-01",
                seriesName = "偶像系列",
                cast = listOf(CharacterProfileNames("本郷快斗")),
                descriptionsByKey =
                    DetailProfileAggregator.buildCharacterDescriptionIndex(
                        listOf(DoujinCharacter("本郷快斗", "傲娇但独占欲极强的年下偶像，台前冷淡私下粘人。"))
                    ),
                isCoStarWork = true, // 其中一部为共演，但另一部独演已确认该 CV 饰演
            )
        val soloSingle =
            ArtistCharacterAlbumInput(
                album = "w3",
                title = "单作新作",
                detailLine = "RJ003 · 2026-05-01",
                shortLine = "RJ003 · 2026-05-01",
                releaseDay = "2026-05-01",
                seriesName = null,
                cast = listOf(CharacterProfileNames("希瑞尔")),
                descriptionsByKey =
                    DetailProfileAggregator.buildCharacterDescriptionIndex(
                        listOf(DoujinCharacter("希瑞尔", "落魄贵族弟弟"))
                    ),
                isCoStarWork = false,
            )
        val coStarOnly =
            ArtistCharacterAlbumInput(
                album = "w4",
                title = "群像剧",
                detailLine = "RJ004 · 2026-08-01",
                shortLine = "RJ004 · 2026-08-01",
                releaseDay = "2026-08-01",
                seriesName = null,
                cast = listOf(CharacterProfileNames("桐生莲")),
                descriptionsByKey = emptyMap(),
                isCoStarWork = true,
            )

        val merged =
            DetailProfileAggregator.aggregateArtistCharacters(
                listOf(coStarOnly, soloSingle, kaito1, kaito2)
            )
        assertEquals(3, merged.size)

        // 1. 独演多作常驻角色排第一，且选到最详尽的人设简介、保留别名与年份跨度
        val first = merged[0]
        assertEquals(2, first.canonicalWorkCount)
        assertEquals(2, first.albums.size)
        assertFalse(first.isCoStarOnly)
        assertEquals("偶像系列", first.seriesLabel)
        assertEquals("2024–2026", first.yearSpanLabel)
        assertEquals("傲娇但独占欲极强的年下偶像，台前冷淡私下粘人。", first.description)
        assertEquals(1, first.aliases.size)

        // 2. 独演单作次之
        val second = merged[1]
        assertEquals("希瑞尔", second.primaryName)
        assertFalse(second.isCoStarOnly)
        assertEquals(1, second.canonicalWorkCount)

        // 3. 纯多人共演作品人物排最后且打上 isCoStarOnly
        val third = merged[2]
        assertEquals("桐生莲", third.primaryName)
        assertTrue(third.isCoStarOnly)
    }
}
