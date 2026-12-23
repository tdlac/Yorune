/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteRecordTest.kt is part of Auxio.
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.NdJson

/**
 * A phone re-fetch must not erase what the PC's other jobs wrote into the same file. These pin the
 * keep-old rules of `write_dlsite_json`, which is the only other writer of `dlsite.json`.
 */
class DlsiteRecordTest {

    private fun section(kind: String, text: String) =
        mapOf("heading" to "h", "text" to text, "kind" to kind)

    private val fresh =
        mapOf(
            "schema" to 2,
            "product_id" to "RJ01742637",
            "title" to "新标题",
            "circle" to "大家一起来翻译",
            "circle_is_translation_group" to true,
            "sections" to listOf(section("story", "新正文。")),
            "cast_names" to listOf("垂水 優"),
            "series_source" to "none",
            "fetch_missing_fields" to emptyList<String>(),
        )

    @Test
    fun protectedKeysAlwaysComeFromTheOldFile() {
        val old =
            mapOf(
                "purchase_date" to "2026-11-01",
                "paid_jpy" to 880,
                "manual_fields" to listOf("orig_circle"),
                "series_override" to "手改系列",
                "note" to "备注",
            )
        val bumped =
            fresh +
                mapOf(
                    "purchase_date" to "",
                    "paid_jpy" to null,
                    "manual_fields" to emptyList<String>(),
                    "series_override" to "",
                    "note" to "",
                )
        val merged = DlsiteRecord.mergeKeepOld(old, bumped)
        assertEquals("2026-11-01", merged["purchase_date"])
        assertEquals(880, merged["paid_jpy"])
        assertEquals(listOf("orig_circle"), merged["manual_fields"])
        assertEquals("手改系列", merged["series_override"])
        assertEquals("备注", merged["note"])
    }

    @Test
    fun derivedKeysKeepOldOnlyWhenTheFetchCameBackEmpty() {
        val old =
            mapOf(
                "orig_circle" to "もらるはざーど",
                "orig_circle_normkey" to "もらるはざーど",
                "orig_circle_id" to "RG01074344",
                "orig_circle_source" to "原版反查",
                "orig_product_id" to "RJ01712295",
                "orig_release_date" to "2025-08-15",
                "series_id" to "RG01074344",
                "series_name" to "生父系列",
                "series_source" to "original:RJ01712295",
            )
        val empty =
            fresh +
                mapOf(
                    "orig_circle" to "",
                    "orig_circle_id" to "",
                    "orig_product_id" to "",
                    "orig_release_date" to "",
                    "series_id" to null,
                    "series_name" to null,
                    "series_source" to "",
                )
        val kept = DlsiteRecord.mergeKeepOld(old, empty)
        for (key in old.keys) {
            assertEquals("$key 应沿用旧值", old[key], kept[key])
        }
        val refetched =
            fresh + mapOf("series_id" to "RG999", "series_name" to "新系列", "series_source" to "self")
        val won = DlsiteRecord.mergeKeepOld(old, refetched)
        assertEquals("RG999", won["series_id"])
        assertEquals("新系列", won["series_name"])
        assertEquals("self", won["series_source"])
        // 抓到了新值就不沿用旧值，但别的派生键仍然各自判断。
        assertEquals("もらるはざーど", won["orig_circle"])
    }

    @Test
    fun pcOnlyBlocksAreNotSlimmedAway() {
        val old =
            mapOf(
                "raw_api" to mapOf("on_sale" to 1),
                "circle_works" to listOf(mapOf("product_id" to "RJ1")),
            )
        val merged = DlsiteRecord.mergeKeepOld(old, fresh)
        assertEquals(old["raw_api"], merged["raw_api"])
        assertEquals(old["circle_works"], merged["circle_works"])
    }

    @Test
    fun coverUrlKeepsOldWhenTheFetchCameBackEmpty() {
        val old = mapOf("cover_url" to "https://img.dlsite.jp/old.jpg")
        val empty = fresh + mapOf("cover_url" to "")
        assertEquals(
            "https://img.dlsite.jp/old.jpg",
            DlsiteRecord.mergeKeepOld(old, empty)["cover_url"],
        )
        val refetched = fresh + mapOf("cover_url" to "https://img.dlsite.jp/new.jpg")
        assertEquals(
            "https://img.dlsite.jp/new.jpg",
            DlsiteRecord.mergeKeepOld(old, refetched)["cover_url"],
        )
    }

    @Test
    fun localizedRosterSurvivesWhileTheSeriesIsUnchanged() {
        val roster = listOf(mapOf("product_id" to "RJ01742637", "title" to "本库持有的中文版"))
        val old =
            mapOf(
                "series_id" to "RG01074344",
                "series_works" to roster,
                "series_works_localized" to true,
                "series_works_vintage" to 2,
            )
        val same = fresh + mapOf("series_id" to "RG01074344")
        val merged = DlsiteRecord.mergeKeepOld(old, same)
        assertEquals(roster, merged["series_works"])
        assertEquals(true, merged["series_works_localized"])
        assertEquals(2, merged["series_works_vintage"])
        val changed = DlsiteRecord.mergeKeepOld(old, fresh + mapOf("series_id" to "RG999"))
        // 换了系列，旧名册就是别的系列的作品，不能跟着写进去。
        assertFalse(changed.containsKey("series_works"))
        assertFalse(changed.containsKey("series_works_vintage"))
    }

    @Test
    fun promoOnlyBodyDoesNotReplaceTheOldIntro() {
        val old =
            mapOf(
                "intro" to "旧简介。",
                "sections" to listOf(section("story", "旧正文。")),
                "cast_names" to listOf("旧名字"),
            )
        val promoFresh = fresh + mapOf("sections" to listOf(section("promo", "おすすめ作品")))
        val merged = DlsiteRecord.mergeKeepOld(old, promoFresh)
        assertEquals("旧简介。", merged["intro"])
        assertEquals(old["sections"], merged["sections"])
        assertEquals(listOf("旧名字"), merged["cast_names"])
        assertEquals(listOf("intro"), merged["fetch_missing_fields"])
    }

    @Test
    fun compactOldSectionsWithoutIntroSurviveAnEmptyRefetch() {
        val old =
            mapOf(
                "sections" to listOf(section("story", "瘦身态正文。")),
                "cast_names" to listOf("旧名字"),
                "rj_aliases" to listOf("RJ01742637", "RJ01600000"),
                "listener_pov" to mapOf("version" to 4),
            )
        val emptyFresh =
            fresh +
                mapOf(
                    "sections" to emptyList<Any?>(),
                    "cast_names" to emptyList<String>(),
                    "rj_aliases" to listOf("RJ01742637"),
                )
        val merged = DlsiteRecord.mergeKeepOld(old, emptyFresh)
        assertEquals(old["sections"], merged["sections"])
        assertEquals(listOf("旧名字"), merged["cast_names"])
        assertEquals(listOf("RJ01600000", "RJ01742637"), merged["rj_aliases"])
        assertEquals(old["listener_pov"], merged["listener_pov"])
    }

    @Test
    fun usableBodyWinsOverTheOldIntro() {
        val old = mapOf("intro" to "旧简介。", "sections" to listOf(section("story", "旧正文。")))
        val merged = DlsiteRecord.mergeKeepOld(old, fresh)
        assertFalse(merged.containsKey("intro"))
        assertEquals(fresh["sections"], merged["sections"])
        assertEquals(emptyList<String>(), merged["fetch_missing_fields"])
    }

    @Test
    fun characterPassProductsAreAlwaysOld() {
        val old =
            mapOf(
                "characters" to listOf(mapOf("name" to "垂水 優", "description" to "模型写的")),
                "read_blocks" to emptyList<Any?>(),
                "character_recognition" to mapOf("status" to "ok"),
                "cast_names" to listOf("模型认的名字"),
            )
        val merged = DlsiteRecord.mergeKeepOld(old, fresh)
        assertEquals(old["characters"], merged["characters"])
        assertEquals(old["read_blocks"], merged["read_blocks"])
        assertEquals(old["character_recognition"], merged["character_recognition"])
        // 人物识别跑过之后，cast_names 归它管，普通重抓不许覆盖。
        assertEquals(listOf("模型认的名字"), merged["cast_names"])
    }

    @Test
    fun castNamesStayFreshWithoutACharacterPass() {
        val merged = DlsiteRecord.mergeKeepOld(mapOf("characters" to emptyList<Any?>()), fresh)
        assertEquals(listOf("垂水 優"), merged["cast_names"])
    }

    @Test
    fun manualCastNamesAreProtected() {
        val old = mapOf("manual_fields" to listOf("cast_names"), "cast_names" to listOf("手填名字"))
        val merged = DlsiteRecord.mergeKeepOld(old, fresh)
        assertEquals(listOf("手填名字"), merged["cast_names"])
    }

    @Test
    fun directoryNameUpgradesTheCircleEvenOnAFirstWrite() {
        val dirName = "[もらるはざーど][RJ01742637] 让我继续当你的爸爸吧"
        val merged = DlsiteRecord.mergeKeepOld(null, fresh, dirName)
        assertEquals("もらるはざーど", merged["orig_circle"])
        assertEquals("目录名", merged["orig_circle_source"])
        assertEquals(normalizeCircleKey("もらるはざーど"), merged["orig_circle_normkey"])
        // 新建文件也要带上 PROTECTED_KEYS 的空值，否则 PC 下次重抓读不到它们。
        assertEquals("", merged["purchase_date"])
        assertEquals(emptyList<Any?>(), merged["manual_fields"])
    }

    @Test
    fun directoryNameCannotDowngradeAHandPickedCircle() {
        val old = mapOf("orig_circle" to "手改社团", "orig_circle_source" to "目录名")
        val merged = DlsiteRecord.mergeKeepOld(old, fresh, "[别的社团][RJ01742637] 作品")
        assertEquals("手改社团", merged["orig_circle"])
    }

    @Test
    fun translationMarkerDirectoryFallsBackToTheReverseLookup() {
        val old = mapOf("orig_circle" to "もらるはざーど", "orig_circle_source" to "原版反查")
        val merged = DlsiteRecord.mergeKeepOld(old, fresh, "[大家一起来翻译][RJ01742637] 作品")
        assertEquals("もらるはざーど", merged["orig_circle"])
        assertEquals("原版反查", merged["orig_circle_source"])
    }

    @Test
    fun mergeKeepOldDropsDirtyPlaceholderOrigCircle() {
        val dirtyOld =
            mapOf(
                "orig_circle" to "大家一起来翻译",
                "orig_circle_normkey" to "大家一起来翻译",
                "orig_circle_source" to "circle",
            )
        val merged = DlsiteRecord.mergeKeepOld(dirtyOld, fresh, dirName = "")
        assertEquals("", merged["orig_circle"])
        assertEquals("", merged["orig_circle_normkey"])
        assertFalse(merged.containsKey("orig_circle_source"))
    }

    @Test
    fun encodeMatchesThePcFileFormat() {
        val record =
            mapOf(
                "title" to "让我继续当你的爸爸吧",
                "cv" to listOf("指永拷人"),
                "on_sale" to true,
                "official_price_jpy" to 1100,
                "series_id" to null,
                "sections" to listOf(section("story", "正文。")),
            )
        val text = DlsiteRecord.encode(record)
        assertTrue(text.startsWith("{\n  \"title\": \"让我继续当你的爸爸吧\",\n"))
        assertTrue(text.contains("\"cv\": [\n    \"指永拷人\"\n  ]"))
        assertTrue(text.contains("\"on_sale\": true"))
        assertTrue(text.contains("\"official_price_jpy\": 1100"))
        assertTrue(text.contains("\"series_id\": null"))
        assertFalse(text.contains("\\u"))
        val back = NdJson.parseObject(text)
        assertEquals("让我继续当你的爸爸吧", back["title"])
        assertEquals(listOf("指永拷人"), back["cv"])
        assertEquals(true, back["on_sale"])
        assertEquals(1100, jsonInt(back["official_price_jpy"]))
        assertNull(back["series_id"])
        assertEquals(1, (back["sections"] as List<*>).size)
    }

    @Test
    fun encodeEscapesWhatJsonRequires() {
        val value = "a\"b\\c\nd\te"
        val text = DlsiteRecord.encode(mapOf("t" to value))
        assertEquals(value, NdJson.parseObject(text)["t"])
        // 值里的换行必须转义：一份记录被撑成多行，PC 的逐行读法就断了。
        assertEquals(3, text.lines().size)
    }

    @Test
    fun readingTheOldFileKeepsItsNumbersNumeric() {
        // 旧文件是读回来再写出去的：数字一旦被读成字符串，实付金额与名册版本就会从 1500 变成 "1500"，
        // PC 的离线 job 认的是数字，这一份文件就等于被手机写坏了。
        val oldText =
            """
            {"schema":2,"product_id":"RJ01742637","paid_jpy":1500,"series_id":"RG01074344",
             "series_works":["RJ01742637"],"series_works_localized":true,"series_works_vintage":2}
            """
                .trimIndent()
        @Suppress("UNCHECKED_CAST") val old = NdJson.parseTyped(oldText) as Map<String, Any?>
        val kept =
            DlsiteRecord.mergeKeepOld(
                old,
                mapOf("schema" to 2, "product_id" to "RJ01742637", "series_id" to "RG01074344"),
            )
        val text = DlsiteRecord.encode(kept)
        assertTrue(text.contains("\"paid_jpy\": 1500"))
        assertTrue(text.contains("\"series_works_vintage\": 2"))
        assertFalse(text.contains("\"1500\""))
        val back = NdJson.parseTyped(text) as Map<*, *>
        assertEquals(1500L, back["paid_jpy"])
        assertEquals(2L, back["series_works_vintage"])
    }
}
