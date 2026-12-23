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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter

class DetailProfileAggregatorTest {

    @Test
    fun circleCvStatsSplitsFrequentAndSingleWorkWithSharesAndYearSpan() {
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
        assertEquals(2, result.frequent.size)
        assertEquals(1, result.singleWork.size)

        val top = result.frequent[0]
        assertEquals("六条銀", top.name)
        assertEquals(3, top.workCount)
        assertEquals(60, top.sharePercent)
        assertEquals("2022–2026", top.yearSpanLabel)

        val second = result.frequent[1]
        assertEquals("一介", second.name)
        assertEquals(2, second.workCount)
        assertEquals(40, second.sharePercent)
        assertEquals("2024–2025", second.yearSpanLabel)

        val single = result.singleWork[0]
        assertEquals("昼海大吉", single.name)
        assertEquals(1, single.workCount)
        assertEquals(20, single.sharePercent)
        assertEquals("2026", single.yearSpanLabel)
    }

    @Test
    fun circleCvStatsKeepsAllFrequentWithoutCapAndSingleWorkSeparate() {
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
        assertEquals(15, result.totalCanonicalWorks)
        assertEquals(8, result.totalUniqueCvs)
        assertEquals(7, result.frequent.size)
        assertEquals(1, result.singleWork.size)
        assertEquals((1..7).map { "CV_$it" }, result.frequent.map { it.name })
        assertTrue(result.frequent.all { it.workCount >= 2 })
        assertEquals(listOf("CV_8"), result.singleWork.map { it.name })
        assertTrue(result.singleWork.all { it.workCount == 1 })
    }

    @Test
    fun artistCircleStatsComputesSharesYearSpansAndPureTwoTierSplit() {
        val circles =
            listOf(
                ArtistCircleInput(
                    name = "紫阳花社",
                    canonicalWorkCount = 3,
                    years = listOf("2024-06-01", "2022", "2026-11-02", "20"),
                    payload = "c1",
                ),
                ArtistCircleInput(
                    name = "苍岚社",
                    canonicalWorkCount = 2,
                    years = listOf("2026", "2025"),
                    payload = "c2",
                ),
                ArtistCircleInput(
                    name = "zeta",
                    canonicalWorkCount = 1,
                    years = listOf("2025-03-01"),
                    payload = "c3",
                ),
                ArtistCircleInput(
                    name = "Alpha",
                    canonicalWorkCount = 1,
                    years = listOf("2025-01-01"),
                    payload = "c4",
                ),
                ArtistCircleInput(
                    name = "beta",
                    canonicalWorkCount = 1,
                    years = emptyList(),
                    payload = "c5",
                ),
                ArtistCircleInput(
                    name = "空社团",
                    canonicalWorkCount = 0,
                    years = listOf("2025"),
                    payload = "c6",
                ),
                ArtistCircleInput(
                    name = "   ",
                    canonicalWorkCount = 4,
                    years = listOf("2025"),
                    payload = "c7",
                ),
            )
        val result = DetailProfileAggregator.aggregateArtistCircleStats(circles, totalCanonicalWorks = 6)
        assertEquals(6, result.totalCanonicalWorks)
        assertEquals(5, result.totalUniqueCircles)
        assertFalse(result.isEmpty)

        // 排序：作品数降序 → 最新年份降序 → 名称小写升序
        assertEquals(listOf("紫阳花社", "苍岚社"), result.frequent.map { it.name })
        assertEquals(listOf("c1", "c2"), result.frequent.map { it.payload })
        assertEquals(listOf("Alpha", "zeta", "beta"), result.singleWork.map { it.name })
        assertEquals(listOf("c4", "c3", "c5"), result.singleWork.map { it.payload })
        assertTrue(result.frequent.all { it.canonicalWorkCount >= 2 })
        assertTrue(result.singleWork.all { it.canonicalWorkCount == 1 })

        val top = result.frequent[0]
        assertEquals(3, top.canonicalWorkCount)
        assertEquals(50, top.sharePercent)
        assertEquals("2022", top.firstYear)
        assertEquals("2026", top.lastYear)
        assertEquals("2022–2026", top.yearSpanLabel)

        val second = result.frequent[1]
        assertEquals(2, second.canonicalWorkCount)
        assertEquals(33, second.sharePercent)
        assertEquals("2025–2026", second.yearSpanLabel)

        val alpha = result.singleWork[0]
        assertEquals(17, alpha.sharePercent)
        assertEquals("2025", alpha.yearSpanLabel)
        assertNull(result.singleWork[2].yearSpanLabel)

        val empty =
            DetailProfileAggregator.aggregateArtistCircleStats(
                emptyList<ArtistCircleInput<String>>(),
                totalCanonicalWorks = 0,
            )
        assertTrue(empty.isEmpty)
        assertEquals(0, empty.totalUniqueCircles)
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

    @Test
    fun artistCharactersPartitionedSeparatesConfirmedFromCoStarOnly() {
        val descIndex =
            DetailProfileAggregator.buildCharacterDescriptionIndex(
                listOf(DoujinCharacter("KAITO", "傲娇年下偶像"))
            )
        val kaitoSolo =
            ArtistCharacterAlbumInput(
                album = "w1",
                title = "系列作 1",
                detailLine = "RJ001 · 2024-01-01",
                shortLine = "RJ001 · 2024-01-01",
                releaseDay = "2024-01-01",
                seriesName = "偶像系列",
                cast = listOf(CharacterProfileNames("KAITO", listOf("本郷快斗"))),
                descriptionsByKey = descIndex,
                isCoStarWork = false,
            )
        val kaitoCoStar =
            ArtistCharacterAlbumInput(
                album = "w2",
                title = "系列作 2",
                detailLine = "RJ002 · 2026-02-01",
                shortLine = "RJ002 · 2026-02-01",
                releaseDay = "2026-02-01",
                seriesName = "偶像系列",
                cast = listOf(CharacterProfileNames("本郷快斗")),
                descriptionsByKey = descIndex,
                isCoStarWork = true,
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
                descriptionsByKey = emptyMap(),
                isCoStarWork = false,
            )
        val coStar1 =
            ArtistCharacterAlbumInput(
                album = "w4",
                title = "群像剧 1",
                detailLine = "RJ004 · 2026-08-01",
                shortLine = "RJ004 · 2026-08-01",
                releaseDay = "2026-08-01",
                seriesName = null,
                cast = listOf(CharacterProfileNames("桐生莲")),
                descriptionsByKey = emptyMap(),
                isCoStarWork = true,
            )
        val coStar2 =
            ArtistCharacterAlbumInput(
                album = "w5",
                title = "群像剧 2",
                detailLine = "RJ005 · 2026-09-01",
                shortLine = "RJ005 · 2026-09-01",
                releaseDay = "2026-09-01",
                seriesName = null,
                cast = listOf(CharacterProfileNames("桐生莲")),
                descriptionsByKey = emptyMap(),
                isCoStarWork = true,
            )
        val albumInputs = listOf(coStar1, coStar2, soloSingle, kaitoSolo, kaitoCoStar)

        val partition = DetailProfileAggregator.aggregateArtistCharactersPartitioned(albumInputs)
        assertFalse(partition.isEmpty)
        assertEquals(3, partition.totalCount)
        assertEquals(3, DetailProfileAggregator.aggregateArtistCharacters(albumInputs).size)
        assertEquals(2, partition.confirmed.size)
        assertEquals(1, partition.coStarOnly.size)
        assertEquals(partition.totalCount, partition.confirmed.size + partition.coStarOnly.size)

        assertTrue(partition.confirmed.none { it.isCoStarOnly })
        assertTrue(partition.coStarOnly.all { it.isCoStarOnly })
        val kaito = partition.confirmed.first { it.canonicalWorkCount == 2 }
        assertTrue(kaito.primaryName == "KAITO" || "KAITO" in kaito.aliases)
        assertTrue(kaito.albums.any { it.isCoStarWork })
        assertTrue(partition.confirmed.any { it.primaryName == "希瑞尔" })

        val coStarCharacter = partition.coStarOnly[0]
        assertEquals("桐生莲", coStarCharacter.primaryName)
        assertEquals(2, coStarCharacter.canonicalWorkCount)

        assertTrue(DetailProfileAggregator.aggregateArtistCharactersPartitioned<Int>(emptyList()).isEmpty)
    }
}
