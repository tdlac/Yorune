/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SeriesResolverTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesResolverTest {

    private fun meta(
        id: String,
        title: String = id,
        circle: String = "CircleA",
        releaseDate: String = "",
        origReleaseDate: String = "",
        origProductId: String = "",
        seriesId: String = "",
        seriesName: String = "",
        seriesOverride: String = "",
        rjAliases: List<String> = emptyList(),
        seriesWorks: List<DoujinSeriesWork> = emptyList(),
        sections: List<DoujinSection> = emptyList(),
    ) =
        DoujinMeta(
            productId = id,
            rjAliases = rjAliases,
            title = title,
            sellerCircle = circle,
            origCircle = circle,
            origCircleNormkey = normalizeCircleKey(circle),
            origCircleId = "RG1",
            cv = emptyList(),
            releaseDate = releaseDate,
            purchaseDate = "",
            officialPriceJpy = null,
            paidJpy = null,
            sections = sections,
            castNames = emptyList(),
            seriesName = seriesName,
            workType = "SOU",
            onSale = true,
            circleWorkCount = 0,
            seriesWorks = seriesWorks,
            seriesId = seriesId,
            seriesOverride = seriesOverride,
            origProductId = origProductId,
            origReleaseDate = origReleaseDate,
        )

    @Test
    fun `series_override takes precedence over official series`() {
        val a = meta("RJ100001", seriesId = "SRI1", seriesName = "官方名", seriesOverride = "手改系列")
        val b = meta("RJ100002", seriesOverride = "手改系列")

        val groups = SeriesResolver.resolveMetaGroups(listOf(a, b))
        assertEquals(1, groups.size)
        assertEquals(SeriesConfidence.MANUAL_OVERRIDE, groups[0].confidence)
        assertEquals("手改系列", groups[0].name)
        assertEquals(listOf("RJ100001", "RJ100002"), groups[0].metas.map { it.productId })
    }

    @Test
    fun `same series_id merges cross-language editions and keeps single official series`() {
        val jp = meta("RJ200001", title = "原作", seriesId = "SRI100", seriesName = "甘えんぼ")
        val cn = meta("RJ200002", title = "中文版", seriesId = "SRI100", seriesName = "爱撒娇的他")
        val solo = meta("RJ200003", title = "单部官方", seriesId = "SRI200", seriesName = "单部官方系列")

        val groups = SeriesResolver.resolveMetaGroups(listOf(jp, cn, solo))
        assertEquals(2, groups.size)
        assertEquals(2, groups[0].metas.size)
        assertEquals("SRI100", groups[0].officialSeriesId)
        assertEquals(1, groups[1].metas.size)
        assertEquals("单部官方系列", groups[1].name)
    }

    @Test
    fun `inferred series connects sequel links and uses cleaned first title when no series name`() {
        val first = meta("RJ300001", title = "【简体中文版】与温柔学长的雨夜", releaseDate = "2024-01-10")
        val second =
            meta(
                "RJ300002",
                title = "与温柔学长的雨夜 2",
                releaseDate = "2024-06-20",
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "作品介绍",
                            "这是前作的续篇。\nhttps://www.dlsite.com/girls/work/=/product_id/RJ300001.html",
                        )
                    ),
            )

        val groups = SeriesResolver.resolveMetaGroups(listOf(second, first))
        assertEquals(1, groups.size)
        assertEquals(SeriesConfidence.INFERRED, groups[0].confidence)
        assertEquals("与温柔学长的雨夜", groups[0].name)
        assertEquals(listOf("RJ300001", "RJ300002"), groups[0].metas.map { it.productId })
    }

    @Test
    fun `inferred series extracts expanded quantifiers and multi-clause declarations`() {
        val a =
            meta(
                "RJ400001",
                title = "系列第一弹",
                releaseDate = "2024-01-01",
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "介绍",
                            "大好评配信中！「星降る夜の約束」シリーズ第1弾！",
                        )
                    ),
            )
        val b =
            meta(
                "RJ400002",
                title = "系列第二弹",
                releaseDate = "2024-05-01",
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "介绍",
                            "终于迎来完结。这是「星降る夜の約束」系列的第2弾！",
                        )
                    ),
            )

        val groups = SeriesResolver.resolveMetaGroups(listOf(a, b))
        assertEquals(1, groups.size)
        assertEquals(SeriesConfidence.INFERRED, groups[0].confidence)
        assertEquals("星降る夜の約束", groups[0].name)
    }

    @Test
    fun `bilingual editions of same single work without series or sequel do not form inferred series`() {
        val jp = meta("RJ500001", title = "单品日文版", releaseDate = "2024-01-01")
        val cn =
            meta(
                "RJ500002",
                title = "单品中文版",
                origProductId = "RJ500001",
                releaseDate = "2025-01-01",
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "说明",
                            "※本作品与「单品日文版 (RJ500001)」内容重复。",
                        )
                    ),
            )

        val groups = SeriesResolver.resolveMetaGroups(listOf(jp, cn))
        assertTrue(groups.isEmpty())
    }

    @Test
    fun `different official series ids never merge even if body mentions each other`() {
        val a =
            meta(
                "RJ600001",
                seriesId = "SRI1",
                seriesName = "系列A",
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "介绍",
                            "本作は前作の続編。\nhttps://www.dlsite.com/girls/work/=/product_id/RJ600002.html",
                        )
                    ),
            )
        val b = meta("RJ600002", seriesId = "SRI2", seriesName = "系列B")

        val groups = SeriesResolver.resolveMetaGroups(listOf(a, b))
        assertEquals(2, groups.size)
    }

    @Test
    fun `roster and rjAliases connect missing official series work`() {
        val remappedOld = meta("RJ700001", rjAliases = listOf("RJ700000"), title = "旧作")
        val sequel =
            meta(
                "RJ700002",
                seriesId = "SRI700",
                seriesName = "名册系列",
                seriesWorks = listOf(DoujinSeriesWork("RJ700000", "旧作", "2023-01-01", "")),
            )

        val groups = SeriesResolver.resolveMetaGroups(listOf(remappedOld, sequel))
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].metas.size)
        assertEquals("名册系列", groups[0].name)
    }

    @Test
    fun `orders groups by count desc then latest japanese release date desc and intra-series by jp date`() {
        // 系列 X：2 部，第一部晚翻译（2026-01），但日版发售日是 2023-05；第二部是 2024-08
        val x1cn =
            meta(
                "RJ800001",
                title = "系列X 第1话",
                seriesId = "SRIX",
                seriesName = "系列X",
                releaseDate = "2026-01-10",
                origReleaseDate = "2023-05-01",
            )
        val x2jp =
            meta(
                "RJ800002",
                title = "系列X 第2话",
                seriesId = "SRIX",
                seriesName = "系列X",
                releaseDate = "2024-08-10",
            )
        // 系列 Y：2 部，最新日版 2025-03-01（应排在 X 前面，不能让 X1 的中文翻译日 2026-01 把 X 顶到前面）
        val y1 =
            meta(
                "RJ800003",
                title = "系列Y 1",
                seriesId = "SRIY",
                seriesName = "系列Y",
                releaseDate = "2025-01-01",
            )
        val y2 =
            meta(
                "RJ800004",
                title = "系列Y 2",
                seriesId = "SRIY",
                seriesName = "系列Y",
                releaseDate = "2025-03-01",
            )
        // 系列 Z：1 部但很新（2026-10-01），因为只有 1 部应排在 2 部的后面
        val z1 =
            meta(
                "RJ800005",
                title = "系列Z 1",
                seriesId = "SRIZ",
                seriesName = "系列Z",
                releaseDate = "2026-10-01",
            )

        val groups = SeriesResolver.resolveMetaGroups(listOf(x1cn, x2jp, y1, y2, z1))
        assertEquals(listOf("系列Y", "系列X", "系列Z"), groups.map { it.name })
        assertEquals("2025-03-01", groups[0].latestJapaneseReleaseDate)
        assertEquals("2024-08-10", groups[1].latestJapaneseReleaseDate)
    }

    @Test
    fun `falls back to in-library original release date when orig_release_date is absent`() {
        val orig = meta("RJ900001", title = "原版", releaseDate = "2023-02-14", seriesId = "SRIK")
        val cn =
            meta(
                "RJ900002",
                title = "中文版",
                origProductId = "RJ900001",
                releaseDate = "2026-09-01",
                seriesId = "SRIK",
            )
        val date =
            SeriesResolver.resolveJapaneseReleaseDate(
                meta = cn,
                allMetasByProductId = mapOf("RJ900001" to orig, "RJ900002" to cn),
            )
        assertEquals("2023-02-14", date)
    }

    @Test
    fun `cross-variant series declarations merge and translation seller never cross-links`() {
        val jp =
            meta(
                "RJ910001",
                title = "紫月园1",
                releaseDate = "2021-05-06",
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "紹介",
                            "「温泉旅館・紫月園」シリーズ第1作。",
                        )
                    ),
            )
        val cn =
            meta(
                "RJ910002",
                title = "紫月园2",
                releaseDate = "2021-08-22",
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "介绍",
                            "这是《温泉旅馆·紫月园》系列第2作。",
                        )
                    ),
            )
        val groups = SeriesResolver.resolveMetaGroups(listOf(jp, cn))
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].metas.size)

        // 两个未反查出原社团的「大家一起来翻译」作品，即使人物或陈述巧合也不能跨社团硬连
        val transA =
            meta(
                "RJ920001",
                circle = "大家一起来翻译",
                releaseDate = "2025-01-01",
                sections = listOf(DoujinSection(DoujinSectionKind.STORY, "介绍", "「某系列」系列第1作。")),
            ).copy(origCircle = "", origCircleNormkey = "")
        val transB =
            meta(
                "RJ920002",
                circle = "大家一起来翻译",
                releaseDate = "2025-02-01",
                sections = listOf(DoujinSection(DoujinSectionKind.STORY, "介绍", "「某系列」系列第2作。")),
            ).copy(origCircle = "", origCircleNormkey = "")
        assertTrue(SeriesResolver.resolveMetaGroups(listOf(transA, transB)).isEmpty())
    }
}
