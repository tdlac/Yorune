/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteFetcherTest.kt is part of Auxio.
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

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.NdJson

/**
 * The API response and the page are both verbatim captures of RJ01742637 (2026-11-19): a Chinese
 * translated edition whose seller is 大家一起来翻译, whose series fields are empty, and whose page is the
 * Nuxt template. Only the transport is mocked.
 */
class DlsiteFetcherTest {

    private fun resource(name: String): String =
        javaClass.getResourceAsStream("/dlsite/$name")!!.use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    private val apiProduct = NdJson.parseObject(resource("api_RJ01742637.json"))
    private val pageHtml = resource("fixture_RJ01742637.html")

    /** 日文原版：系列与人物都挂在它身上，译制版的 API 记录只给一个桥号。 */
    private val originalProduct =
        mapOf(
            "product_id" to "RJ01712295",
            "maker_name" to "もらるはざーど",
            "maker_id" to "RG01074344",
            "series_id" to null,
            "title_id" to null,
            "genres" to listOf(mapOf("name" to "マニアック/変態"), mapOf("name" to "ヤンデレ")),
        )

    /** RJ335090 的日文原版：官方分类挂在这个 listing 上，译制版自己的 genres 是空的。 */
    private val japaneseOriginal =
        mapOf(
            "product_id" to "RJ315330",
            "maker_name" to "Evangelist ASMR",
            "maker_id" to "RG46632",
            "series_id" to "SRI0000022914",
            "title_id" to "SRI0000022914",
            "genres" to listOf(mapOf("name" to "マニアック/変態"), mapOf("name" to "ヤンデレ")),
        )

    private fun client(
        product: Map<String, Any?>? = apiProduct,
        original: Map<String, Any?>? = originalProduct,
        page: DlsiteClient.Result = DlsiteClient.Result(200, pageHtml),
    ): DlsiteClient {
        val client = mockk<DlsiteClient>()
        coEvery { client.apiProduct(any(), any()) } returns (product to "girls")
        coEvery { client.apiProduct("RJ01712295", any()) } returns (original to "girls")
        coEvery { client.apiProduct("RJ315330", any()) } returns (japaneseOriginal to "girls")
        coEvery { client.apiSearch(any(), any(), any()) } returns emptyList()
        coEvery { client.get(any(), any()) } returns page
        return client
    }

    @Test
    fun translatedEditionBuildsThePcFileShape() = runBlocking {
        val record =
            DlsiteFetcher(client()).fetch("RJ01742637", dirName = "【生父】让我继续当你的爸爸吧 RJ01742637")
        assertNotNull(record)
        record!!
        assertEquals(2, record["schema"])
        assertEquals("RJ01742637", record["product_id"])
        assertEquals("【简体中文版】【生父】让我继续当你的爸爸吧【扭曲的爱】", record["title"])
        assertEquals("大家一起来翻译", record["circle"])
        assertEquals(true, record["circle_is_translation_group"])
        assertEquals("RG60289", record["circle_id"])
        assertEquals(listOf("指永拷人"), record["cv"])
        assertEquals("2026-10-31", record["release_date"])
        assertEquals("2026-10-30", record["update_date"])
        assertEquals(1100, record["official_price_jpy"])
        assertEquals(60, record["point_jpy"])
        assertEquals("音声・ASMR", record["work_type"])
        assertEquals("adult", record["age_category"])
        assertEquals("api", record["fetch_via"])
        assertEquals(0, record["circle_work_count"])
        assertEquals(
            "https://www.dlsite.com/girls/work/=/product_id/RJ01742637.html",
            record["source_url"],
        )
        assertEquals(
            "https://img.dlsite.jp/modpub/images2/work/doujin/RJ01713000/RJ01712295_img_main.jpg",
            record["cover_url"],
        )
        assertEquals(emptyList<String>(), record["fetch_missing_fields"])
        // 译制版的 on_sale 恒 0，不是售卖状态；页面 JSON-LD 的 InStock 才是。
        assertEquals(true, record["on_sale"])
        assertEquals("RJ01712295", record["orig_product_id"])
        assertNull(record["series_id"])
        assertNull(record["series_name"])
        // 原版查到了但官方没挂系列：写 none，这一步的结论要落盘，否则每次冷启动都重问一遍。
        assertEquals("none", record["series_source"])
        assertEquals("もらるはざーど", record["orig_circle"])
        assertEquals("RG01074344", record["orig_circle_id"])
        assertEquals("原版反查", record["orig_circle_source"])
        assertEquals(normalizeCircleKey("もらるはざーど"), record["orig_circle_normkey"])
        assertEquals(
            listOf("RJ01712295", "RJ01742637", "RJ01742639", "RJ01744124"),
            (record["language_editions"] as List<*>).map { (it as Map<*, *>)["workno"] },
        )
        // 名册是 PC 的活：手机写日文原号只会造出一排本库没有的灰卡。
        assertFalse(record.containsKey("series_works"))
        assertFalse(record.containsKey("characters"))
        assertFalse(record.containsKey("raw_api"))
        val core = record["raw_api_core"] as Map<*, *>
        assertEquals(0, core["on_sale"])
        assertEquals("RJ01712295", (core["translation_info"] as Map<*, *>)["original_workno"])
    }

    @Test
    fun bodyAndCastComeFromThePageNotTheApi() = runBlocking {
        val record = DlsiteFetcher(client()).fetch("RJ01742637")!!
        val expected = NdJson.parseObject(resource("expected_RJ01742637.json"))
        @Suppress("UNCHECKED_CAST") val want = expected["sections"] as List<Map<String, Any?>>
        val got = record["sections"] as List<*>
        assertEquals(want.size, got.size)
        for ((index, section) in got.withIndex()) {
            val row = section as Map<*, *>
            assertEquals(want[index]["heading"], row["heading"])
            assertEquals(want[index]["kind"], row["kind"])
            assertEquals(want[index]["text"], row["text"])
        }
        assertEquals(listOf("垂水 優"), record["cast_names"])
        // 正文真能顶掉简介时才不写 intro，判据与展示端的 sectionsFrom 一致。
        assertFalse(record.containsKey("intro"))
        assertEquals(apiProduct["intro_s"], record["intro_s"])
    }

    @Test
    fun writtenRecordIsReadableAndNotStale() = runBlocking {
        val record =
            DlsiteFetcher(client()).fetch("RJ01742637", dirName = "【生父】让我继续当你的爸爸吧 RJ01742637")!!
        val meta = parseDoujinJson(DlsiteRecord.encode(record))
        assertNotNull(meta)
        assertEquals(5, meta!!.sections.size)
        assertEquals(listOf("垂水 優"), meta.castNames)
        assertEquals("none", meta.seriesSource)
        assertEquals(true, meta.onSale)
        assertEquals("もらるはざーど", meta.origCircle)
        val line = NdJson.parseObject(encodeDoujinMeta(meta))
        // 手机写的文件必须自带 series_source，否则这一行每次冷启动都被判旧、白重取一次。
        assertFalse(isOutdatedDoujinCacheLine(line))
    }

    @Test
    fun translatedEditionWithSeriesButNoGenresStillInheritsFromOriginal() = runBlocking {
        // RJ335090（简体中文官方翻译，原作 RJ315330）这类译制版有三个要命的特征：
        // ① API 自带 series_id（有系列），所以反查 original 的常规路径
        //    （seriesId.isEmpty() || needCircle）不会触发；
        // ② 自己的 genres 是空的（官方分类挂在原作 listing 上）；
        // ③ translation_info.original_workno 是 null——DLsite 自己就把译制版当独立作品
        //    （is_original=true），原作号只出现在 language_editions 的 JPN 那条里。
        // 三条叠在一起，分类继承必须走 language_editions 才拿得到。
        @Suppress("UNCHECKED_CAST")
        val product =
            (apiProduct.toMap() +
                ("product_id" to "RJ335090") +
                ("series_id" to "SRI0000022914") +
                ("title_id" to "SRI0000022914") +
                ("title_name" to "binaural■バイノーラル耳責めASMR") +
                ("genres" to emptyList<Any>()) +
                ("translation_info" to mapOf("original_workno" to null, "is_original" to true)) +
                ("language_editions" to
                    listOf(
                        mapOf(
                            "workno" to "RJ315330",
                            "lang" to "JPN",
                            "edition_type" to "language",
                        ),
                        mapOf(
                            "workno" to "RJ335081",
                            "lang" to "ENG",
                            "edition_type" to "language",
                        ),
                        mapOf(
                            "workno" to "RJ335090",
                            "lang" to "CHI_HANS",
                            "edition_type" to "language",
                        ),
                    )))
        val record = DlsiteFetcher(client(product = product)).fetch("RJ335090")!!
        // 原作号只能从 language_editions 的 JPN 那条来
        assertEquals("RJ315330", record["orig_product_id"])
        // 分类继承自原作 RJ315330 的 8 个日文分类
        assertEquals(listOf("マニアック/変態", "ヤンデレ"), record["genres"])
        assertEquals("SRI0000022914", record["series_id"])
        assertEquals("self", record["series_source"])
    }

    @Test
    fun translatedEditionRecordsOriginalJapaneseReleaseDate() = runBlocking {
        val origWithDate = originalProduct + ("regist_date" to "2025-08-15 00:00:00")
        val record =
            DlsiteFetcher(client(original = origWithDate))
                .fetch("RJ01742637", dirName = "【生父】让我继续当你的爸爸吧 RJ01742637")!!
        assertEquals("2026-10-31", record["release_date"])
        assertEquals("2025-08-15", record["orig_release_date"])
    }

    @Test
    fun originalWorknoComesFromTranslationInfoOrTheJapaneseEdition() {
        // ① translation_info 有 original_workno 时以它为准
        assertEquals(
            "RJ01354578",
            DlsiteFetcher.originalWorknoOf(
                mapOf(
                    "translation_info" to mapOf("original_workno" to "RJ01354578"),
                    "language_editions" to listOf(mapOf("workno" to "RJ99999999", "lang" to "JPN")),
                )
            ),
        )
        // ② translation_info 是 null 时回落到 language_editions 的 JPN 条
        assertEquals(
            "RJ315330",
            DlsiteFetcher.originalWorknoOf(
                mapOf(
                    "translation_info" to mapOf("original_workno" to null, "is_original" to true),
                    "language_editions" to
                        listOf(
                            mapOf("workno" to "RJ335081", "lang" to "ENG"),
                            mapOf("workno" to "RJ315330", "lang" to "JPN"),
                        ),
                )
            ),
        )
        // ③ 两个来源都没有 → 空串（该作品确实没有官方分类，如 RJ01326029）
        assertEquals(
            "",
            DlsiteFetcher.originalWorknoOf(
                mapOf("translation_info" to mapOf("original_workno" to null))
            ),
        )
        // ④ language_editions 是对象形态时也要认（实测 RJ364951）
        assertEquals(
            "RJ315330",
            DlsiteFetcher.originalWorknoOf(
                mapOf(
                    "language_editions" to
                        mapOf(
                            "1" to mapOf("workno" to "RJ315330", "lang" to "JPN"),
                            "3" to mapOf("workno" to "RJ335090", "lang" to "CHI_HANS"),
                        )
                )
            ),
        )
        // ⑤ JPN 那条就是自己（实测原版 RJ315330 的 edition 表第一条）：不能把自己当原作反查
        assertEquals(
            "",
            DlsiteFetcher.originalWorknoOf(
                mapOf(
                    "product_id" to "RJ315330",
                    "language_editions" to
                        listOf(
                            mapOf("workno" to "RJ315330", "lang" to "JPN"),
                            mapOf("workno" to "RJ335090", "lang" to "CHI_HANS"),
                        ),
                )
            ),
        )
    }

    @Test
    fun directoryBracketDefersTheCircleToWriteTime() = runBlocking {
        val dirName = "[もらるはざーど][RJ01742637] 让我继续当你的爸爸吧"
        val record = DlsiteFetcher(client()).fetch("RJ01742637", dirName = dirName)!!
        // 目录名推得出的译制版不反查原社团，落盘推导免费解决；系列继承照旧搭原版那次请求。
        assertEquals("", record["orig_circle"])
        assertFalse(record.containsKey("orig_circle_source"))
        assertEquals("none", record["series_source"])
        val merged = DlsiteRecord.mergeKeepOld(null, record, dirName)
        assertEquals("もらるはざーど", merged["orig_circle"])
        assertEquals("目录名", merged["orig_circle_source"])
    }

    @Test
    fun emptyDirNameStillResolvesOriginalCircleForTranslationGroup() = runBlocking {
        val record = DlsiteFetcher(client()).fetch("RJ01742637", dirName = "")!!
        assertEquals("大家一起来翻译", record["circle"])
        assertEquals(true, record["circle_is_translation_group"])
        assertEquals("もらるはざーど", record["orig_circle"])
        assertEquals("原版反查", record["orig_circle_source"])
    }

    @Test
    fun apiMissFallsBackToTheLegacyTable() = runBlocking {
        val html =
            """
            <html><head><title>某作品 | DLsite</title></head><body>
            <span class="maker_name"><a href="/girls/circle/profile/=/maker_id/RG46142.html">A-chromatic color</a></span>
            <table id="work_outline">
              <tr><th>販売日</th><td>2020年8月11日</td></tr>
              <tr><th>声優</th><td>深川緑</td></tr>
              <tr><th>ジャンル</th><td>音声・ASMR; 癒やし</td></tr>
              <tr><th>価格</th><td>1,980円</td></tr>
            </table>
            </body></html>
            """
                .trimIndent()
        val record =
            DlsiteFetcher(client(product = null, page = DlsiteClient.Result(200, html)))
                .fetch("rj294700")!!
        assertEquals("html_fallback", record["fetch_via"])
        assertEquals("RJ294700", record["product_id"])
        assertEquals("某作品", record["title"])
        assertEquals("A-chromatic color", record["circle"])
        assertEquals("RG46142", record["circle_id"])
        assertEquals("2020-08-11", record["release_date"])
        assertEquals(1980, record["official_price_jpy"])
        assertEquals(listOf("深川緑"), record["cv"])
        assertEquals(listOf("音声・ASMR", "癒やし"), record["genres"])
        // 兜底抓取读不到售卖状态，判不准就留 null，别写成「已下架」。
        assertNull(record["on_sale"])
        assertTrue((record["fetch_missing_fields"] as List<*>).contains("intro"))
    }

    @Test
    fun apiMissFallsBackToMicrodata() = runBlocking {
        val html =
            """
            <html><head>
            <meta name="description" content="あらすじ。CV：あかり、ひなた">
            <meta name="rating" content="adult">
            </head><body>
            <div itemprop="brand"><span itemprop="name">壳页社团</span></div>
            <h1 itemprop="name">壳页作品</h1>
            <div itemprop="description">剧情整段。</div>
            <span itemprop="price" content="1100"></span>
            <span itemprop="availability" content="https://schema.org/InStock"></span>
            </body></html>
            """
                .trimIndent()
        val record =
            DlsiteFetcher(client(product = null, page = DlsiteClient.Result(200, html)))
                .fetch("RJ01006749")!!
        assertEquals("microdata", record["fetch_via"])
        assertEquals("壳页作品", record["title"])
        assertEquals("壳页社团", record["circle"])
        assertEquals(1100, record["official_price_jpy"])
        assertEquals(listOf("あかり", "ひなた"), record["cv"])
        assertEquals("adult", record["age_category"])
        assertEquals(true, record["on_sale"])
        assertEquals(
            listOf("剧情整段。"),
            (record["sections"] as List<*>).map { (it as Map<*, *>)["text"] },
        )
    }

    @Test
    fun everySite404MeansOffSale() = runBlocking {
        val record =
            DlsiteFetcher(client(page = DlsiteClient.Result(404, ""))).fetch("RJ01742637")!!
        assertEquals(false, record["on_sale"])
        assertTrue((record["sections"] as List<*>).isEmpty())
    }

    @Test
    fun transportFailureIsNotOffSale() = runBlocking {
        val client = mockk<DlsiteClient>()
        coEvery { client.apiProduct(any(), any()) } returns (apiProduct to "girls")
        coEvery { client.get(any(), any()) } throws DlsiteFetchException("timeout")
        val record = DlsiteFetcher(client).fetch("RJ01742637")!!
        assertNull(record["on_sale"])
    }

    @Test
    fun unknownCodeYieldsNoRecord() = runBlocking {
        assertNull(
            DlsiteFetcher(client(product = null, page = DlsiteClient.Result(404, "")))
                .fetch("RJ99999999")
        )
    }

    @Test
    fun allTransportsFailThrowsFetchExceptionInsteadOfNotFound() = runBlocking {
        val client = mockk<DlsiteClient>()
        coEvery { client.apiProduct(any(), any()) } throws DlsiteFetchException("connect timeout")
        coEvery { client.get(any(), any()) } throws DlsiteFetchException("connect timeout")
        var thrown: DlsiteFetchException? = null
        try {
            DlsiteFetcher(client).fetch("RJ01742637")
        } catch (e: DlsiteFetchException) {
            thrown = e
        }
        assertNotNull("网络全部失败应抛出 DlsiteFetchException 而非误报查无此作", thrown)
    }

    @Test
    fun coverFallsBackToOgImageWhenTheApiHasNoImage() = runBlocking {
        val html =
            """
            <html><head>
            <meta property="og:image" content="//img.dlsite.jp/modpub/images2/work/doujin/RJ01007000/RJ01006749_img_main.jpg">
            <meta name="description" content="あらすじ。">
            </head><body>
            <div itemprop="brand"><span itemprop="name">壳页社团</span></div>
            <h1 itemprop="name">壳页作品</h1>
            <div itemprop="description">剧情整段。</div>
            </body></html>
            """
                .trimIndent()
        val record =
            DlsiteFetcher(client(product = null, page = DlsiteClient.Result(200, html)))
                .fetch("RJ01006749")!!
        assertEquals("microdata", record["fetch_via"])
        assertEquals(
            "https://img.dlsite.jp/modpub/images2/work/doujin/RJ01007000/RJ01006749_img_main.jpg",
            record["cover_url"],
        )
    }

    @Test
    fun redirectedOldCodeFetchesNewCodeWithFullRecordAndKeepsBothAliases() = runBlocking {
        // 旧号 RJ01735453 已改号为 RJ01716374：旧号 API 查不到精确回显，旧号作品页被重定向到
        // 新号，新号 API 才有完整字段（社团/CV/发售日/价格）。这是 2026-11-19 的实测数据。
        val oldCode = "RJ01735453"
        val newCode = "RJ01716374"
        val newApiProduct = apiProduct.toMap() + ("product_id" to newCode)
        val client = mockk<DlsiteClient>()
        coEvery { client.apiProduct(any(), any()) } returns (null to null)
        coEvery { client.apiProduct(newCode, any()) } returns (newApiProduct to "girls")
        coEvery { client.apiSearch(any(), any(), any()) } returns emptyList()
        // 旧号作品页跟随重定向后的最终 URL 指向新号。
        coEvery { client.get(any(), any()) } returns
            DlsiteClient.Result(
                200,
                pageHtml,
                "https://www.dlsite.com/girls/work/=/product_id/$newCode.html",
            )

        val record = DlsiteFetcher(client).fetch(oldCode, dirName = "那是，命中注定的恋爱。")!!

        // 记录挂新号，且新旧号都进别名集合，旧号目录也能关联到这份完整记录。
        assertEquals(newCode, record["product_id"])
        assertEquals(
            listOf(newCode, oldCode),
            (record["rj_aliases"] as List<*>).map { it as String }.sorted(),
        )
        assertEquals("大家一起来翻译", record["circle"])
        assertEquals(listOf("指永拷人"), record["cv"])
        assertEquals("2026-10-31", record["release_date"])
        assertEquals(1100, record["official_price_jpy"])
        assertEquals("api", record["fetch_via"])
        assertEquals(
            "https://www.dlsite.com/girls/work/=/product_id/$newCode.html",
            record["source_url"],
        )
    }

    @Test
    fun coverBytesReturnsTheImageOn200AndNullOtherwise() = runBlocking {
        val client = mockk<DlsiteClient>()
        val image = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        coEvery { client.getBytes("https://img/ok.jpg") } returns (200 to image)
        coEvery { client.getBytes("https://img/missing.jpg") } returns (404 to null)
        coEvery { client.getBytes("https://img/boom.jpg") } throws DlsiteFetchException("timeout")
        val fetcher = DlsiteFetcher(client)
        assertTrue(fetcher.coverBytes("https://img/ok.jpg")!!.contentEquals(image))
        assertNull(fetcher.coverBytes("https://img/missing.jpg"))
        assertNull(fetcher.coverBytes("https://img/boom.jpg"))
    }
}
