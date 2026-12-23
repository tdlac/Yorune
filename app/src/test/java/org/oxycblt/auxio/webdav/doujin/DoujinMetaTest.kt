/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinMetaTest.kt is part of Auxio.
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

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.detail.albumCharacterNames
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.musikr.Album

/**
 * The fixtures below are verbatim `dlsite.json` records of the material library, trimmed to the
 * keys this parser reads; the PC side is the format's author, so it is the one worth pinning.
 */
class DoujinMetaTest {

    private val apiRecord =
        """
        {
          "schema": 1,
          "product_id": "rj294700",
          "title": "2周目男友～由于对恋人过于的渴求，就算限定1周回到同事关系也难以忍受～",
          "circle": "A-chromatic color",
          "circle_id": "RG46142",
          "circle_is_translation_group": false,
          "cv": ["深川緑"],
          "release_date": "2020-08-11",
          "update_date": "2021-12-06",
          "series_id": null,
          "series_name": null,
          "official_price_jpy": 1980,
          "point_jpy": 54,
          "paid_jpy": "",
          "purchase_date": "",
          "manual_fields": [],
          "on_sale": true,
          "work_type": "音声・ASMR",
          "age_category": "adult",
          "intro_s": "推荐周回视听！可以在二周目听到他的心声的类似乙女游戏的爱情喜剧声音。",
          "intro": "★累计3小时41分钟！\n1周目文件夹(1小时22分)+2周目文件夹(1小时47分)",
          "circle_works": [
            {"product_id": "RJ294700", "name": "2周目男友"},
            {"product_id": "RJ222222", "name": "1周目男友"}
          ],
          "fetch_via": "api",
          "orig_circle": "A-chromatic color",
          "orig_circle_normkey": "a-chromaticcolor",
          "orig_circle_source": "目录名",
          "orig_circle_id": "RG46142"
        }
        """
            .trimIndent()

    private val microdataRecord =
        """
        {
          "schema": 1,
          "product_id": "BJ01201038",
          "title": "束缚情爱君的生き方は俺が決める【がるま限定特典付き】",
          "circle": "chouchou",
          "circle_id": "BG01454",
          "cv": [],
          "release_date": "",
          "series_name": null,
          "official_price_jpy": 4323,
          "paid_jpy": "",
          "on_sale": true,
          "work_type": "",
          "intro_s": "",
          "intro": "【ストーリー】 \n大学入学を機に地元を離れ上京したあなた。...",
          "fetch_via": "microdata",
          "fetch_missing_fields": ["release_date", "cv"],
          "orig_circle": "chouchou",
          "orig_circle_normkey": "chouchou",
          "orig_circle_source": "circle",
          "orig_circle_id": "RG42074"
        }
        """
            .trimIndent()

    /**
     * The v2 record the PC writes now: the page body block by block, plus the names it read off.
     */
    private val sectionedRecord =
        """
        {
          "schema": 2,
          "product_id": "RJ01562975",
          "title": "【ボイス】傲慢な御曹司",
          "circle": "BEDROOM",
          "cv": ["三楽章"],
          "release_date": "2023-04-01",
          "official_price_jpy": 1200,
          "on_sale": true,
          "sections": [
            {"heading": "内容紹介", "kind": "story", "text": "剧情正文"},
            {"heading": "キャラクター", "kind": "cast", "text": "◆アレックス・ウォルター\n声優：x"},
            {"heading": "トラックリスト", "kind": "tracks", "text": "01 本編\n02 free talk"},
            {"heading": "ご注意", "kind": "notice", "text": "※音声のみ"},
            {"heading": "CREDIT", "kind": "credit", "text": "企画: BEDROOM"},
            {"heading": "其他作品", "kind": "promo", "text": "→ RJ0000000 作品ページ"}
          ],
          "cast_names": ["アレックス・ウォルター"],
          "intro": "整页拼接的正文，缓存里不该再有第二份"
        }
        """
            .trimIndent()

    /**
     * What the PC's slim export leaves for the phone: no `raw_api`, no body copy, roster as a
     * count.
     */
    private val slimRecord =
        """
        {
          "schema": 2,
          "product_id": "RJ01562975",
          "title": "【ボイス】傲慢な御曹司",
          "circle": "BEDROOM",
          "orig_circle": "BEDROOM",
          "orig_circle_normkey": "bedroom",
          "orig_circle_id": "RG01157152",
          "cv": ["三楽章"],
          "release_date": "2023-04-01",
          "purchase_date": "",
          "official_price_jpy": 1200,
          "paid_jpy": "",
          "sections": [
            {"heading": "内容紹介", "kind": "story", "text": "剧情正文"},
            {"heading": "キャラクター", "kind": "cast", "text": "◆アレックス・ウォルター\n声優：x"}
          ],
          "intro_s": "一句宣传语",
          "cast_names": ["アレックス・ウォルター"],
          "characters": [
            {"name": "アレックス・ウォルター", "description": "傲慢な御曹司。身高185cm，负责收购。",
             "evidence": [{"source_id": "section-2", "quote": "◆アレックス・ウォルター"}]}
          ],
          "read_blocks": [
            {"heading": "剧情简介", "kind": "story", "source_ids": ["section-1"], "text": "剧情正文"},
            {"heading": "人物", "kind": "cast", "source_ids": ["section-2"],
             "text": "◆アレックス・ウォルター\n声優：x"}
          ],
          "series_name": "傲慢な御曹司",
          "series_source": "api",
          "work_type": "音声・ASMR",
          "on_sale": true,
          "series_works": [
            {"product_id": "RJ01580277", "title": "日文版", "release_date": "2026-03-26",
             "cover_url": "https://img.dlsite.jp/x.jpg"}
          ],
          "circle_work_count": 41
        }
        """
            .trimIndent()

    @Test
    fun parsesApiRecord() {
        val meta = parseDoujinJson(apiRecord)
        assertEquals("RJ294700", meta?.productId)
        assertEquals("A-chromatic color", meta?.sellerCircle)
        assertEquals("A-chromatic color", meta?.origCircle)
        assertEquals("a-chromaticcolor", meta?.origCircleNormkey)
        assertEquals("RG46142", meta?.origCircleId)
        assertEquals(listOf("深川緑"), meta?.cv)
        assertEquals("2020-08-11", meta?.releaseDate)
        assertEquals(1980, meta?.officialPriceJpy)
        assertEquals("音声・ASMR", meta?.workType)
        assertEquals(2, meta?.circleWorkCount)
        assertTrue(meta?.onSale == true)
        assertEquals("a-chromaticcolor", meta?.groupKey)
    }

    @Test
    fun keepsSaleStatusUnknownWhenTheRecordCannotTell() {
        // DLsite 的 API 对每个译制版都回 on_sale=0，PC 侧已不再把它当售卖状态，改成下发 null。
        val unknown = parseDoujinJson(apiRecord.replace("\"on_sale\": true", "\"on_sale\": null"))
        assertNull(unknown?.onSale)
        assertNull(parseDoujinJson(apiRecord.replace("\"on_sale\": true,", ""))?.onSale)
        // 手填的真停售仍然是停售，不是 unknown
        assertEquals(
            false,
            parseDoujinJson(apiRecord.replace("\"on_sale\": true", "\"on_sale\": false"))?.onSale,
        )
        // 缓存行：unknown 不占 l，读回来仍是 unknown，不会退化成「已下架」
        val sparse = meta(productId = "RJ4", onSale = null)
        assertFalse(encodeDoujinMeta(sparse).contains("\"l\""))
        // 名册戳只在下发文件带 series_works_vintage 时才有；没有这个键的作品不占 rv，
        // 读回来仍是 0（旧名册），由 isOutdatedDoujinCacheLine 决定要不要重取。
        assertFalse(encodeDoujinMeta(sparse).contains("\"rv\""))
        assertEquals(
            0,
            decodeDoujinMeta(NdJson.parseObject(encodeDoujinMeta(sparse)))?.seriesWorksVintage,
        )
        assertEquals(sparse, decodeDoujinMeta(NdJson.parseObject(encodeDoujinMeta(sparse))))
    }

    @Test
    fun keepsTheFullDescriptionAndTreatsBlankPaymentsAsUnknown() {
        val meta = parseDoujinJson(apiRecord)
        // NdJson hands numbers back as digit strings and "" is not a price.
        assertNull(meta?.paidJpy)
        assertEquals(1980, meta?.spendJpy)
        assertTrue(meta?.spendIsEstimated == true)
        assertFalse(meta?.isFree == true)
        assertTrue(meta?.intro?.startsWith("★累计3小时41分钟！\n") == true)
        assertEquals("", meta?.purchaseDate)
        assertEquals("", meta?.seriesName)
    }

    @Test
    fun readsTheSlimExportThePcShipsToThePhone() {
        val meta = parseDoujinJson(slimRecord)
        // 瘦身副本把 1.7MB 的同社团全员表换成一个数，卡片只要长度
        assertEquals(41, meta?.circleWorkCount)
        assertEquals(2, meta?.sections?.size)
        assertEquals("剧情正文\n◆アレックス・ウォルター\n声優：x", meta?.intro)
        assertEquals(listOf("RJ01580277"), meta?.seriesWorks?.map { it.productId })
        assertEquals("https://img.dlsite.jp/x.jpg", meta?.seriesWorks?.firstOrNull()?.coverUrl)
        assertEquals("bedroom", meta?.groupKey)
        assertEquals(listOf("アレックス・ウォルター"), meta?.castNames)
    }

    @Test
    fun readsTheModelCharactersAndReadingBlocks() {
        val meta = parseDoujinJson(slimRecord)
        assertEquals(listOf("アレックス・ウォルター"), meta?.characters?.map { it.name })
        assertEquals("傲慢な御曹司。身高185cm，负责收购。", meta?.characters?.single()?.description)
        // 分块只带标题和正文；阅读页靠它代替页面原分节，正文必须与 sections 一字不差。
        assertEquals(listOf("剧情简介", "人物"), meta?.readBlocks?.map { it.heading })
        assertEquals(
            listOf(DoujinSectionKind.STORY, DoujinSectionKind.CAST),
            meta?.readBlocks?.map { it.kind },
        )
        assertEquals("◆アレックス・ウォルター\n声優：x", meta?.readBlocks?.last()?.text)

        val withZh =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ01562975",
                  "sections": [{"heading": "あらすじ", "kind": "story", "text": "あいうえお"}],
                  "read_blocks": [{"heading": "剧情简介", "kind": "story", "text": "あいうえお", "text_zh": "中文剧情译文。"}]
                }
                """
                    .trimIndent()
            )
        assertEquals("中文剧情译文。", withZh?.readBlocks?.single()?.text)
        assertTrue(withZh?.hasChineseIntro == true)
        assertTrue(withZh?.hasJapaneseBody == true)
    }

    @Test
    fun dropsBlankNamesAndTheSameCharacterSpelledTwice() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ1",
                  "characters": [
                    {"name": "業平橋 恩", "description": "地下偶像。"},
                    {"name": "  ", "description": "没有名字"},
                    {"name": "業平橋恩", "description": "重复"}
                  ]
                }
                """
                    .trimIndent()
            )
        assertEquals(listOf("業平橋 恩"), meta?.characters?.map { it.name })
        assertEquals("地下偶像。", meta?.characters?.single()?.description)
    }

    @Test
    fun parsesADelistedRecordWithoutDates() {
        val meta = parseDoujinJson(microdataRecord)
        assertEquals("BJ01201038", meta?.productId)
        assertEquals("", meta?.releaseDate)
        assertEquals("", meta?.workType)
        assertEquals(emptyList<String>(), meta?.cv)
        assertEquals(4323, meta?.officialPriceJpy)
        assertEquals("chouchou", meta?.groupKey)
    }

    @Test
    fun fallsBackToTheShortBlurb() {
        val meta =
            parseDoujinJson("""{"product_id":"RJ1","title":"t","intro":"","intro_s":"short"}""")
        assertEquals("short", meta?.intro)
    }

    @Test
    fun keepsTheSectionsAndDropsTheShoppingBlocks() {
        val meta = parseDoujinJson(sectionedRecord)
        assertEquals(
            listOf(
                DoujinSectionKind.STORY,
                DoujinSectionKind.CAST,
                DoujinSectionKind.TRACKS,
                DoujinSectionKind.NOTICE,
                DoujinSectionKind.CREDIT,
            ),
            meta?.sections?.map { it.kind },
        )
        assertTrue(meta?.sections?.none { it.text.contains("其他作品") } == true)
        assertEquals(listOf("アレックス・ウォルター"), meta?.castNames)
        // 卡片预览要的是剧情，不是 CAST 表或音轨表；三者都在这部作品里出现过。
        assertEquals("剧情正文", meta?.preview?.text)
        // intro 现在只是分节的拼接，缓存里不该再存第二份整页正文。
        val joined = "剧情正文\n◆アレックス・ウォルター\n声優：x\n01 本編\n02 free talk\n※音声のみ\n企画: BEDROOM"
        assertEquals(joined, meta?.intro)
    }

    @Test
    fun previewPrefersThePlotOverADisclaimerOrTheCast() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ2",
                  "sections": [
                    {"heading": "ご注意", "kind": "notice", "text": "※音声のみ"},
                    {"heading": "キャラクター", "kind": "cast", "text": "◆六"},
                    {"heading": "内容紹介", "kind": "story", "text": "剧情正文"}
                  ]
                }
                """
                    .trimIndent()
            )
        assertEquals("剧情正文", meta?.preview?.text)
    }

    @Test
    fun sectionCodecRoundTripsAndFlagsPreSplitCacheLinesAsStale() {
        val meta = parseDoujinJson(sectionedRecord)
        val encoded = encodeDoujinMeta(meta!!)
        assertEquals(meta, decodeDoujinMeta(NdJson.parseObject(encoded)))
        assertFalse(isStaleDoujinCacheLine(NdJson.parseObject(encoded)))

        // A cache line written before the split stored `x` as one string: no 人物 row, no folded
        // 音轨, so the reader drops it and the loader re-fetches just that dlsite.json.
        val legacy = NdJson.parseObject("""{"i":"RJ1","x":"旧缓存的整段正文"}""")
        assertTrue(isStaleDoujinCacheLine(legacy))
        assertEquals(emptyList<DoujinSection>(), decodeDoujinMeta(legacy)?.sections)
    }

    @Test
    fun previewFollowsTheHeadingWhenThePcLeftTheBlockUnclassified() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ4",
                  "sections": [
                    {"heading": "トラックリスト", "kind": "tracks", "text": "01 本編"},
                    {"heading": "あらすじ", "kind": "other", "text": "没被 PC 认出来的剧情块"},
                    {"heading": "内容紹介", "kind": "story", "text": "短的一句话卖点"}
                  ]
                }
                """
                    .trimIndent()
            )
        // 标题词优先：带「あらすじ」的块即使 kind 是 other 也比另一块 story 更像简介。
        assertEquals("没被 PC 认出来的剧情块", meta?.preview?.text)
    }

    @Test
    fun previewSkipsTheNoticeShapedBlockWhenNothingIsClassified() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ5",
                  "sections": [
                    {"heading": "", "kind": "other", "text": "※本作品は架空のものです\n很长的注意事项尾巴"},
                    {"heading": "", "kind": "other", "text": "http://example.com/サークルページ\n"},
                    {"heading": "", "kind": "other", "text": "下班后在常去的居酒屋偶遇了前男友。"}
                  ]
                }
                """
                    .trimIndent()
            )
        assertEquals("下班后在常去的居酒屋偶遇了前男友。", meta?.preview?.text)
    }

    @Test
    fun previewSkipsATrackListThatTitlesItselfASynopsis() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ7",
                  "sections": [
                    {"heading": "あらすじ", "kind": "story", "text": "下班后在常去的居酒屋偶遇了前男友。"},
                    {"heading": "各トラック内容紹介", "kind": "tracks", "text": "【Tr.1】(1:52) 婚約者の実家に挨拶\n【Tr.2】(12:04) 長時間の会話で仲直き\n【Tr.3】(9:12) その他"}
                  ]
                }
                """
                    .trimIndent()
            )
        // 实测 RJ01438200：音轨块的标题里也带「内容紹介」，但它再长也不是简介。
        assertEquals("下班后在常去的居酒屋偶遇了前男友。", meta?.preview?.text)
    }

    @Test
    fun previewChoosesTheParagraphOverALongerTable() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ8",
                  "sections": [
                    {"heading": "▼Special Thanks", "kind": "other", "text": "原作:Yatomomin/山本ともみつ\nイラスト:pika\n声優:六条銀\nシナリオ:皐桜タツト\n協力:many"},
                    {"heading": "", "kind": "other", "text": "雨之夜，他把你堵在楼梯间的墙角。"}
                  ]
                }
                """
                    .trimIndent()
            )
        assertEquals("雨之夜，他把你堵在楼梯间的墙角。", meta?.preview?.text)
    }

    @Test
    fun previewSkipsAnUnclassifiedTrackList() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ9",
                  "sections": [
                    {"heading": "", "kind": "other", "text": "这是一个在情欲与理性的相互拉扯中，年长的他与你的故事。"},
                    {"heading": "", "kind": "other", "text": "◉TRACK1(8:11) 【桃园的主人，滑】\n◉TRACK2(12:04) 【年长者的一面】\n◉TRACK3(9:12) 【其他的其它】"}
                  ]
                }
                """
                    .trimIndent()
            )
        // 实测 RJ01398252：音轨表没被 PC 认出来时，它比剧情段还长，只能靠形态排除。
        assertEquals("这是一个在情欲与理性的相互拉扯中，年长的他与你的故事。", meta?.preview?.text)
    }

    @Test
    fun dropsDividerLinesLeftInsideASection() {
        val meta =
            parseDoujinJson(
                """
                {
                  "product_id": "RJ6",
                  "sections": [
                    {
                        "heading": "あらすじ",
                        "kind": "story",
                        "text": "----------\n剧情第一行\n\uFF5E\uFF5E\uFF5E\uFF5E\nーーーーーーーーーー\n◤◢◤◢◤◢◤◢\n剧情第二行\n----- "
                    }
                  ]
                }
                """
                    .trimIndent()
            )
        assertEquals("剧情第一行\n剧情第二行", meta?.preview?.text)
    }

    @Test
    fun refetchesCacheLinesFromAnOlderSectionsGeneration() {
        // 只有 dm 的分节代际落后时重取那一个文件；没有正文的专辑不算过期，否则会每次都重取。
        assertFalse(isStaleDoujinCacheLine(NdJson.parseObject("""{"i":"RJ1"}""")))
        assertTrue(
            isStaleDoujinCacheLine(NdJson.parseObject("""{"i":"RJ1","x":[["s","标题","正文"]]}"""))
        )
        assertFalse(
            isStaleDoujinCacheLine(
                NdJson.parseObject("""{"i":"RJ1","x":[["s","标题","正文"]],"z":$SECTIONS_GENERATION}""")
            )
        )
        assertTrue(
            isStaleDoujinCacheLine(
                NdJson.parseObject("""{"i":"RJ1","x":[["s","标题","正文"]],"z":1}""")
            )
        )
    }

    @Test
    fun marksCacheLinesWithoutSeriesProvenanceForRefresh() {
        // 回填前抓的 dm 没有 q（series_source）：不丢 dm，只登记作品号让 loader 重取，取到才替换。
        val preBackfill = """{"i":"RJ1","x":[["s","标题","正文"]],"z":$SECTIONS_GENERATION}"""
        assertFalse(isStaleDoujinCacheLine(NdJson.parseObject(preBackfill)))
        assertTrue(isOutdatedDoujinCacheLine(NdJson.parseObject(preBackfill)))
        // 重取到带 provenance 的记录之后就不再算落后：写回的 dm 一定带 q、sv、ai 与 rv。
        assertFalse(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","x":[["s","标题","正文"]],"z":$SECTIONS_GENERATION,"q":"original:RJ2","sv":"$SALE_STATUS_VINTAGE","ai":"$MODEL_PASS_VINTAGE","rv":$SERIES_ROSTER_VINTAGE,"gv":"$GENRES_VINTAGE","smv":"$SERIES_META_VINTAGE"}"""
                )
            )
        )
        // 没有正文的专辑同样靠 q 判定，不能因为 z 是当次构建的戳就当它新。
        assertTrue(isOutdatedDoujinCacheLine(NdJson.parseObject("""{"i":"RJ1"}""")))
        assertFalse(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","q":"none","sv":"$SALE_STATUS_VINTAGE","ai":"$MODEL_PASS_VINTAGE","gv":"$GENRES_VINTAGE","smv":"$SERIES_META_VINTAGE"}"""
                )
            )
        )
        // 缺少 smv 戳的旧缓存需要重读一次 dlsite.json 以捞出 series_id/series_override/orig_release_date
        assertTrue(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","q":"none","sv":"$SALE_STATUS_VINTAGE","ai":"$MODEL_PASS_VINTAGE","gv":"$GENRES_VINTAGE"}"""
                )
            )
        )
        // 销售状态戳：戳之前的行一律把译制版写成 l=0（已下架），所以带 q 但没 sv 的行仍要重取。
        assertTrue(
            isOutdatedDoujinCacheLine(NdJson.parseObject("""{"i":"RJ1","q":"self","l":"0"}"""))
        )
        // 模型产物戳：没有 ai 或代际更旧的行是本次构建之前的缓存，重取一次才能拿到 characters / read_blocks。
        assertTrue(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject("""{"i":"RJ1","q":"self","sv":"$SALE_STATUS_VINTAGE"}""")
            )
        )
        assertTrue(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","q":"self","sv":"$SALE_STATUS_VINTAGE","ai":"0"}"""
                )
            )
        )
        // 旧构建把 `ai` 写成 JSON 数字，读回是数值；按文本比才认得出它已经是当代缓存，
        // 否则每次冷启动都会把整库当成落后代数重取一遍。
        assertFalse(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","q":"self","sv":1,"ai":$MODEL_PASS_VINTAGE,"rv":$SERIES_ROSTER_VINTAGE,"gv":"$GENRES_VINTAGE","smv":"$SERIES_META_VINTAGE"}"""
                )
            )
        )
        // 名册内容戳：q 说明「这一步判过系列」，但名册内容换过几轮（换号/去重/补全）字段一个没变，
        // 只有 rv 能分出新旧。读到的是旧名册就带着旧号码继续判旧，下次冷启动再问，直到云盘追上。
        assertTrue(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","q":"self","sv":"$SALE_STATUS_VINTAGE","ai":"$MODEL_PASS_VINTAGE"}"""
                )
            )
        )
        assertTrue(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","q":"self","sv":"$SALE_STATUS_VINTAGE","ai":"$MODEL_PASS_VINTAGE","rv":1}"""
                )
            )
        )
        // 没这类作品的部（q=none）没有名册可读，缺 rv 不该让它每次启动都白问一遍。
        assertFalse(
            isOutdatedDoujinCacheLine(
                NdJson.parseObject(
                    """{"i":"RJ1","q":"none","sv":"$SALE_STATUS_VINTAGE","ai":"$MODEL_PASS_VINTAGE","gv":"$GENRES_VINTAGE","smv":"$SERIES_META_VINTAGE"}"""
                )
            )
        )
        // 整段正文的史前记录走 stale 那条路径：dm 直接不渲染，loader 看到没 dm 就会重取，
        // 所以 readRecords 只在还能渲染的行上问这个判据，两者不会重复登记。
        assertTrue(isStaleDoujinCacheLine(NdJson.parseObject("""{"i":"RJ1","x":"旧缓存的整段正文"}""")))
    }

    @Test
    fun keepsTheLatestReadableGenerationWhenTheFolderHasNoFileToFetch() {
        // 素材库的同步盘副本里没有 dlsite.json，重取必定 404。2 代记录正文分节和社团四键都在，
        // 缺的只是 series_works，所以直接用它渲染，别把人物/简介/社团/系列整块藏掉。
        assertFalse(
            isStaleDoujinCacheLine(
                NdJson.parseObject("""{"i":"RJ1","x":[["s","标题","正文"]],"z":2}""")
            )
        )
        val fromTwo =
            decodeDoujinMeta(
                NdJson.parseObject(
                    """
                    {"i":"RJ1","t":"作品","x":[["c","キャラクター","・名字 : 村前 巳春"]],"z":2}
                    """
                        .trimIndent()
                )
            )
        assertEquals(1, fromTwo?.sections?.size)
        assertTrue(fromTwo?.seriesWorks?.isEmpty() == true)
        assertEquals(listOf("村前 巳春"), fromTwo?.albumCharacterNames)
    }

    @Test
    fun refusesAnythingWithoutANumber() {
        assertNull(parseDoujinJson("""{"title":"no id"}"""))
        assertNull(parseDoujinJson("""[{"product_id":"RJ1"}]"""))
        assertNull(parseDoujinJson("""{"product_id":"  "}"""))
        assertNull(parseDoujinJson("not json at all"))
        assertNull(parseDoujinJson(""))
    }

    @Test
    fun normalizeAgreesWithThePcOnEveryPunctuatedName() {
        // Real names whose first normalization attempt split the circle into its own group.
        assertEquals("cobaye:", normalizeCircleKey("cobaye："))
        assertEquals("[love×seed]", normalizeCircleKey("【LOVE×SEED】"))
        assertEquals("なおと。[koekoe投稿者]", normalizeCircleKey("なおと。【koekoe投稿者】"))
        assertEquals("a-chromaticcolor", normalizeCircleKey("A-chromatic color"))
        assertEquals("ばぶたん", normalizeCircleKey("ばぶ　たん "))
        assertEquals("", normalizeCircleKey("   "))
    }

    @Test
    fun splitsACombinedCvEntryIntoOneNamePerPerson() {
        // 同一格里的全角斜杠、顿号、加号混用；拆开后两人都要能各自命中同一张专辑。
        assertEquals(listOf("三橋渡", "葵", "村前 巳春"), splitCvNames(listOf("三橋渡／葵", " 村前 巳春 ", "三橋渡")))
        assertEquals(emptyList<String>(), splitCvNames(listOf("", " ", "/")))
    }

    @Test
    fun groupKeyFallsBackToTheSeller() {
        val meta =
            meta(
                productId = "RJ2",
                origCircle = "",
                origCircleNormkey = "",
                sellerCircle = "Vue shell",
            )
        assertEquals("vueshell", meta.groupKey)
    }

    @Test
    fun relationGroupKeyExcludesTranslationSellerAndLooseCvDoesNotCrossMatch() {
        val translated =
            meta(
                productId = "RJ01335448",
                origCircle = "",
                origCircleNormkey = "",
                sellerCircle = "大家一起来翻译",
            )
        assertEquals("", translated.relationGroupKey)

        assertFalse(cvNamesLooselyMatch("不知火蓮", "蓮"))
        assertFalse(cvNamesLooselyMatch("恋津田蓮也", "蓮"))
        assertTrue(cvNamesLooselyMatch("蓮", "蓮"))
        assertTrue(cvNamesLooselyMatch("六条银", "六条銀"))
        assertTrue(cvNamesLooselyMatch("三橋渡(CV)", "三橋渡"))
    }

    @Test
    fun officialSeriesListIsReadEvenForATranslationEdition() {
        val meta =
            requireNotNull(
                parseDoujinJson(
                    """
                    {
                      "product_id": "RJ01432958",
                      "title": "【简体中文版】续篇",
                      "series_id": "SRI0000060025",
                      "series_name": "狂愛お兄ちゃんに執着されて逃げられない話",
                      "series_works_vintage": 2,
                      "series_works": [
                        {"product_id": "RJ01629000", "title": "续 日文版",
                         "release_date": "2026-06-10",
                         "cover_url": "https://img.dlsite.jp/RJ01629000.jpg"},
                        {"product_id": "RJ01417605", "title": "日文版",
                         "release_date": "2025-07-19"}
                      ]
                    }
                    """
                        .trimIndent()
                )
            )
        assertEquals("狂愛お兄ちゃんに執着されて逃げられない話", meta.seriesName)
        assertEquals(SERIES_ROSTER_VINTAGE, meta.seriesWorksVintage)
        assertEquals(listOf("RJ01629000", "RJ01417605"), meta.seriesWorks.map { it.productId })
        assertEquals("https://img.dlsite.jp/RJ01629000.jpg", meta.seriesWorks.first().coverUrl)
        assertEquals("", meta.seriesWorks.last().coverUrl)
    }

    @Test
    fun seriesWorksDeduplicateByProductId() {
        val meta =
            requireNotNull(
                parseDoujinJson(
                    """
                    {
                      "product_id": "RJ1",
                      "series_works": [
                        {"product_id": "RJ2", "title": "first"},
                        {"product_id": "rj2", "title": "duplicate"}
                      ]
                    }
                    """
                        .trimIndent()
                )
            )
        assertEquals(listOf("RJ2"), meta.seriesWorks.map { it.productId })
        assertEquals("first", meta.seriesWorks.single().title)
    }

    @Test
    fun cacheCodecRoundTrips() {
        val original =
            DoujinMeta(
                productId = "RJ294700",
                title = "2周目男友～也难以忍受～",
                sellerCircle = "A-chromatic color",
                origCircle = "A-chromatic color",
                origCircleNormkey = "a-chromaticcolor",
                origCircleId = "RG46142",
                cv = listOf("深川緑", "第二人\"引号\""),
                releaseDate = "2020-08-11",
                purchaseDate = "2022-05-01",
                officialPriceJpy = 1980,
                paidJpy = 1500,
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "ストーリー",
                            "第一行\n第二行 with \"quotes\" and \\backslash",
                        ),
                        DoujinSection(DoujinSectionKind.TRACKS, "", "01 本編\n02 free talk"),
                        DoujinSection(DoujinSectionKind.CAST, "キャラクター", "アレックス・ウォルター：声優"),
                    ),
                castNames = listOf("アレックス・ウォルター", "あなた \"quote\""),
                seriesName = "系列 \"名\"",
                workType = "音声・ASMR",
                onSale = true,
                circleWorkCount = 66,
                seriesWorks =
                    listOf(
                        DoujinSeriesWork(
                            productId = "RJ01629000",
                            title = "续 \"quote\"",
                            releaseDate = "2026-06-10",
                            coverUrl = "https://img.dlsite.jp/a.jpg",
                        ),
                        DoujinSeriesWork("RJ01417605", "前作", "2025-07-19", ""),
                    ),
                characters =
                    listOf(
                        DoujinCharacter("アレックス・ウォルター", "傲慢な御曹司。\n身高185cm，with \"quotes\""),
                        DoujinCharacter("深川 緑", ""),
                    ),
                readBlocks =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "剧情简介",
                            "第一行\n第二行 with \"quotes\" and \\backslash",
                        ),
                        DoujinSection(DoujinSectionKind.TRACKS, "", "01 本編\n02 free talk"),
                    ),
                seriesWorksVintage = SERIES_ROSTER_VINTAGE,
                seriesId = "SRI000001",
                seriesOverride = "手改系列",
                origProductId = "RJ294600",
                origReleaseDate = "2019-12-20",
            )
        val encoded = encodeDoujinMeta(original)
        assertEquals(original, decodeDoujinMeta(NdJson.parseObject(encoded)))
    }

    @Test
    fun cacheCodecKeepsOptionality() {
        val sparse =
            meta(
                productId = "RJ3",
                intro = "",
                officialPriceJpy = null,
                paidJpy = null,
                onSale = false,
            )
        val decoded = decodeDoujinMeta(NdJson.parseObject(encodeDoujinMeta(sparse)))
        assertEquals(sparse, decoded)
        assertFalse(decoded?.onSale == true)
        assertNull(decoded?.spendJpy)

        assertNull(decodeDoujinMeta(null))
        assertNull(decodeDoujinMeta(NdJson.parseObject("""{"t":"x"}""")))
        assertNull(decodeDoujinMeta(NdJson.parseObject("""{"i":""}""")))
    }

    @Test
    fun aggregationsSkipAlbumsWithoutMetadata() {
        val key = "circlekey"
        val paid =
            meta(
                productId = "RJ10",
                origCircleNormkey = key,
                paidJpy = 1500,
                officialPriceJpy = 1980,
            )
        val listed =
            meta(
                productId = "RJ11",
                origCircleNormkey = key,
                paidJpy = null,
                officialPriceJpy = 900,
            )
        val free =
            meta(productId = "RJ12", origCircleNormkey = key, paidJpy = null, officialPriceJpy = 0)
        val other = meta(productId = "RJ13", origCircleNormkey = "elsewhere", paidJpy = 5000)
        val albums: List<Album> =
            listOf(
                webDavAlbum(paid),
                webDavAlbum(listed),
                webDavAlbum(free),
                webDavAlbum(other),
                webDavAlbum(null),
            )

        assertEquals(
            mapOf(key to 3, "elsewhere" to 1),
            DoujinAggregator.groupByCircle(albums).mapValues { it.value.size },
        )
        assertEquals(3, DoujinAggregator.circleAlbumCount(albums, key))
        assertEquals(1, DoujinAggregator.circleAlbumCount(albums, "elsewhere"))
        assertEquals(0, DoujinAggregator.circleAlbumCount(albums, "missing"))

        val stats = DoujinAggregator.circleStats(albums, key)
        assertEquals(2400, stats.spendJpy)
        assertEquals(3, stats.pricedAlbums)
        assertEquals(1, stats.estimatedAlbums)
        assertTrue(stats.hasEstimate)
        assertFalse(DoujinAggregator.circleStats(albums, "elsewhere").hasEstimate)
        assertNull(DoujinAggregator.metaOf(mockk<Album>(relaxed = true)))
    }

    @Test
    fun languageSwitchNeedsBothSides() {
        val japaneseBody = listOf(DoujinSection(DoujinSectionKind.CAST, "", "名前：夜宮色\nあまあま"))
        val chineseBody = listOf(DoujinSection(DoujinSectionKind.STORY, "", "剧情完全是中文的"))
        val intro = listOf(DoujinCharacter("夜宫色", "29岁/公司职员。"))

        val both = meta(productId = "RJ20").copy(sections = japaneseBody, characters = intro)
        assertTrue(both.hasChineseIntro)
        assertTrue(both.hasJapaneseBody)

        // 持有中文版且正文已被翻成中文：没有假名就不存在可切换的日文档
        val zhOnly = meta(productId = "RJ21").copy(sections = chineseBody, characters = intro)
        assertTrue(zhOnly.hasChineseIntro)
        assertFalse(zhOnly.hasJapaneseBody)

        // 只有页面原文、模型没写介绍：中文侧不成立
        val jaOnly = meta(productId = "RJ22").copy(sections = japaneseBody)
        assertFalse(jaOnly.hasChineseIntro)
        assertTrue(jaOnly.hasJapaneseBody)

        // 空介绍不算中文资料；半角假名也是日文证据
        val blankIntro =
            meta(productId = "RJ23")
                .copy(
                    sections = listOf(DoujinSection(DoujinSectionKind.OTHER, "", "ｺﾒﾝﾄ")),
                    characters = listOf(DoujinCharacter("夜宫色", "")),
                )
        assertFalse(blankIntro.hasChineseIntro)
        assertTrue(blankIntro.hasJapaneseBody)
    }

    @Test
    fun effectiveCircleAndGroupKey_ignoreTranslationGroupAndUnknownPlaceholders() {
        val translationSeller =
            meta(
                productId = "RJ01335448",
                origCircle = "",
                origCircleNormkey = "",
                sellerCircle = "大家一起来翻译",
            )
        assertEquals("", translationSeller.effectiveCircle)
        assertEquals("", translationSeller.groupKey)
        assertEquals("", translationSeller.relationGroupKey)

        val jpTranslationSeller =
            meta(
                productId = "RJ01335449",
                origCircle = "",
                origCircleNormkey = "",
                sellerCircle = "みんなで翻訳",
            )
        assertEquals("", jpTranslationSeller.effectiveCircle)
        assertEquals("", jpTranslationSeller.groupKey)

        val unknownOrigWithTranslationSeller =
            meta(
                productId = "RJ01335450",
                origCircle = "UNKNOWN",
                origCircleNormkey = "unknown",
                sellerCircle = "大家一起来翻译",
            )
        assertEquals("", unknownOrigWithTranslationSeller.effectiveCircle)
        assertEquals("", unknownOrigWithTranslationSeller.groupKey)

        val validOrigWithTranslationSeller =
            meta(
                productId = "RJ01542979",
                origCircle = "Black Prince With Rose",
                origCircleNormkey = "blackprincewithrose",
                sellerCircle = "大家一起来翻译",
            )
        assertEquals("Black Prince With Rose", validOrigWithTranslationSeller.effectiveCircle)
        assertEquals("blackprincewithrose", validOrigWithTranslationSeller.groupKey)
    }

    private fun webDavAlbum(doujinMeta: DoujinMeta?): Album {
        val album = mockk<WebDavAlbum>(relaxed = true)
        every { album.doujinMeta } returns doujinMeta
        return album
    }

    private fun meta(
        productId: String,
        origCircle: String = "circle name",
        origCircleNormkey: String = "circlename",
        sellerCircle: String = "seller",
        intro: String = "body",
        officialPriceJpy: Int? = 1000,
        paidJpy: Int? = 800,
        onSale: Boolean? = true,
    ) =
        DoujinMeta(
            productId = productId,
            title = "title of $productId",
            sellerCircle = sellerCircle,
            origCircle = origCircle,
            origCircleNormkey = origCircleNormkey,
            origCircleId = "RG00000",
            cv = listOf("CV A"),
            releaseDate = "2024-01-01",
            purchaseDate = "",
            officialPriceJpy = officialPriceJpy,
            paidJpy = paidJpy,
            sections =
                if (intro.isEmpty()) {
                    emptyList()
                } else {
                    listOf(DoujinSection(DoujinSectionKind.OTHER, "", intro))
                },
            castNames = emptyList(),
            seriesName = "",
            workType = "音声・ASMR",
            onSale = onSale,
            circleWorkCount = 1,
        )
}
