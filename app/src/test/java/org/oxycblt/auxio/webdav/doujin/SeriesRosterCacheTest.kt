/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SeriesRosterCacheTest.kt is part of Auxio.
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
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesRosterCacheTest {

    @Test
    fun `parses SRI0000045233 real multi-language payload and keeps Japanese originals`() {
        // 复现 RJ01157065 所属系列 SRI0000045233 的真实 DLsite API 结构：
        // 1. translation_info 含 original_workno=null / parent_workno=null / lang=null；
        // 2. RJ01426406 日文原版 lang="JPN,CHI_HANS"，简中版 RJ01443579 排在前面且 lang="CHI_HANS,JPN"；
        // 3. 漫画版 language_editions 为按索引建键的 JSON 对象（非数组）。
        val payload =
            """
            [
              {
                "workno": "RJ01443579",
                "work_name": "禁断之爱过于沉重的夜神想在放学后的性生活中让你怀孕",
                "regist_date": "2025-09-19 00:00:00",
                "image_main": {"url": "//img.dlsite.jp/modpub/images2/work/doujin/RJ01444000/RJ01443579_img_main.jpg"},
                "language_editions": [
                  {"workno": "RJ01426406", "edition_id": 41439, "display_order": 1, "label": "日本語", "lang": "JPN,CHI_HANS"},
                  {"workno": "RJ01443579", "edition_id": 41439, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"},
                  {"workno": "RJ01525378", "edition_id": 41439, "display_order": 7, "label": "繁体中文", "lang": "CHI_HANT"},
                  {"workno": "RJ01513682", "edition_id": 41439, "display_order": 9, "label": "韓国語", "lang": "KO_KR"}
                ],
                "translation_info": {"is_original": true, "original_workno": null, "parent_workno": null, "child_worknos": [], "lang": null}
              },
              {
                "workno": "RJ01426406",
                "work_name": "【執着攻め♡精通秘話】禁断の愛が重すぎ夜神さんは秘密の放課後性活で孕ませたい",
                "regist_date": "2025-09-19 00:00:00",
                "image_main": {"url": "//img.dlsite.jp/modpub/images2/work/doujin/RJ01427000/RJ01426406_img_main.jpg"},
                "language_editions": [
                  {"workno": "RJ01426406", "edition_id": 41439, "display_order": 1, "label": "日本語", "lang": "JPN,CHI_HANS"},
                  {"workno": "RJ01443579", "edition_id": 41439, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"},
                  {"workno": "RJ01525378", "edition_id": 41439, "display_order": 7, "label": "繁体中文", "lang": "CHI_HANT"},
                  {"workno": "RJ01513682", "edition_id": 41439, "display_order": 9, "label": "韓国語", "lang": "KO_KR"}
                ],
                "translation_info": {"is_original": true, "original_workno": null, "parent_workno": null, "child_worknos": [], "lang": null}
              },
              {
                "workno": "RJ01303792",
                "work_name": "【带音频特典豪华版】邻居的爱太过沉重,夜神先生想在监禁的日子里让我怀孕",
                "regist_date": "2024-12-27 00:00:00",
                "language_editions": {
                  "2": {"workno": "RJ01303002", "edition_id": 30697, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  "3": {"workno": "RJ01303792", "edition_id": 30697, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"}
                },
                "translation_info": {"is_original": true, "original_workno": null, "parent_workno": null, "child_worknos": [], "lang": null}
              },
              {
                "workno": "RJ01303002",
                "work_name": "【音声特典付き豪華版】お隣の愛が重すぎ夜神さんは監禁性活で孕ませたい",
                "regist_date": "2024-12-27 00:00:00",
                "language_editions": {
                  "3": {"workno": "RJ01303002", "edition_id": 30697, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  "4": {"workno": "RJ01303792", "edition_id": 30697, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"}
                },
                "translation_info": {"is_original": true, "original_workno": null, "parent_workno": null, "child_worknos": [], "lang": null}
              },
              {
                "workno": "RJ01157065",
                "work_name": "【执着攻势∞沉溺享乐】邻居的爱太过沉重,夜神先生想在监禁的日子里让我怀孕成功",
                "regist_date": "2024-03-07 00:00:00",
                "language_editions": [
                  {"workno": "RJ01137071", "edition_id": 20677, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  {"workno": "RJ01157065", "edition_id": 20677, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"},
                  {"workno": "RJ01283995", "edition_id": 20677, "display_order": 7, "label": "繁体中文", "lang": "CHI_HANT"},
                  {"workno": "RJ01283197", "edition_id": 20677, "display_order": 9, "label": "韓国語", "lang": "KO_KR"}
                ],
                "translation_info": {"is_original": true, "original_workno": null, "parent_workno": null, "child_worknos": [], "lang": null}
              },
              {
                "workno": "RJ01137071",
                "work_name": "【執着攻め∞快楽堕ち】お隣の愛が重すぎ夜神さんは監禁性活で確実に孕ませたい",
                "regist_date": "2024-03-07 00:00:00",
                "language_editions": [
                  {"workno": "RJ01137071", "edition_id": 20677, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  {"workno": "RJ01157065", "edition_id": 20677, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"},
                  {"workno": "RJ01283995", "edition_id": 20677, "display_order": 7, "label": "繁体中文", "lang": "CHI_HANT"},
                  {"workno": "RJ01283197", "edition_id": 20677, "display_order": 9, "label": "韓国語", "lang": "KO_KR"}
                ],
                "translation_info": {"is_original": true, "original_workno": null, "parent_workno": null, "child_worknos": [], "lang": null}
              }
            ]
            """.trimIndent()

        val works = SeriesRosterCache.parseProductsFromApiJson(payload)
        assertEquals(3, works.size)
        assertEquals(listOf("RJ01426406", "RJ01303002", "RJ01137071"), works.map { it.productId })

        val latest = works.first { it.productId == "RJ01426406" }
        assertTrue(latest.title.contains("禁断の愛が重すぎ夜神さん"))
        assertTrue(latest.editionIds.containsAll(listOf("RJ01426406", "RJ01443579", "RJ01525378", "RJ01513682")))
        assertFalse(latest.editionIds.any { it.equals("NULL", ignoreCase = true) })

        val work2 = works.first { it.productId == "RJ01137071" }
        assertTrue(work2.editionIds.containsAll(listOf("RJ01137071", "RJ01157065", "RJ01283995", "RJ01283197")))
    }

    @Test
    fun `transitive union-find merges chained language editions and picks Japanese original`() {
        val raw =
            listOf(
                SeriesRosterCache.RawApiWork(
                    productId = "RJ100002",
                    title = "中文译制版标题",
                    releaseDate = "2025-02-01",
                    coverUrl = "",
                    editionIds = listOf("RJ100002", "RJ100003"),
                    editionGroupId = "",
                    ownDisplayOrder = 2,
                    ownPrimaryLang = "CHI_HANS",
                    isOriginal = false,
                    isJapaneseOriginal = false,
                ),
                SeriesRosterCache.RawApiWork(
                    productId = "RJ100001",
                    title = "日本語の原作タイトル",
                    releaseDate = "2024-10-01",
                    coverUrl = "https://example.com/jp.jpg",
                    editionIds = listOf("RJ100001", "RJ100004"),
                    editionGroupId = "",
                    ownDisplayOrder = 1,
                    ownPrimaryLang = "JPN",
                    isOriginal = true,
                    isJapaneseOriginal = true,
                ),
                SeriesRosterCache.RawApiWork(
                    productId = "RJ100003",
                    title = "English Version",
                    releaseDate = "2025-03-01",
                    coverUrl = "",
                    editionIds = listOf("RJ100003", "RJ100004"),
                    editionGroupId = "",
                    ownDisplayOrder = 3,
                    ownPrimaryLang = "ENG",
                    isOriginal = false,
                    isJapaneseOriginal = false,
                ),
            )

        val collapsed = SeriesRosterCache.collapseRawApiWorks(raw)
        assertEquals(1, collapsed.size)
        assertEquals("RJ100001", collapsed[0].productId)
        assertEquals("日本語の原作タイトル", collapsed[0].title)
        assertTrue(collapsed[0].editionIds.containsAll(listOf("RJ100001", "RJ100002", "RJ100003", "RJ100004")))
    }

    @Test
    fun `mergeWorkLists prefers Japanese original over baseWorks simplified Chinese entry`() {
        val cached =
            listOf(
                DoujinSeriesWork(
                    productId = "RJ01426406",
                    title = "【執着攻め♡精通秘話】禁断の愛が重すぎ夜神さんは秘密の放課後性活で孕ませたい",
                    releaseDate = "2025-09-19",
                    coverUrl = "https://img.example/jp.jpg",
                    editionIds = listOf("RJ01426406", "RJ01443579"),
                )
            )
        val base =
            listOf(
                DoujinSeriesWork(
                    productId = "RJ01443579",
                    title = "禁断之爱过于沉重的夜神想在放学后的性生活中让你怀孕",
                    releaseDate = "2025-09-19",
                    coverUrl = "https://img.example/cn.jpg",
                    editionIds = emptyList(),
                )
            )

        val merged = SeriesRosterCache.mergeWorkLists(cached, base)
        assertEquals(1, merged.size)
        assertEquals("RJ01426406", merged[0].productId)
        assertTrue(merged[0].title.contains("禁断の愛が重すぎ夜神さん"))
        assertTrue(merged[0].editionIds.containsAll(listOf("RJ01426406", "RJ01443579")))
    }

    @Test
    fun `DlsiteFetcher originalWorknoOf detects comma-separated JPN language edition`() {
        val product =
            mapOf(
                "product_id" to "RJ01443579",
                "translation_info" to mapOf("original_workno" to null, "is_original" to true),
                "language_editions" to
                    listOf(
                        mapOf(
                            "workno" to "RJ01426406",
                            "label" to "日本語",
                            "lang" to "JPN,CHI_HANS",
                        ),
                        mapOf(
                            "workno" to "RJ01443579",
                            "label" to "簡体中文",
                            "lang" to "CHI_HANS,JPN",
                        ),
                    ),
            )
        assertEquals("RJ01426406", DlsiteFetcher.originalWorknoOf(product))
    }

    @Test
    fun `merges deluxe audio-bonus manga with standard manga and filters pure standalone manga`() {
        val payload =
            """
            [
              {
                "workno": "RJ01303792",
                "work_type": "MNG",
                "options": "OTM#SND#WPD#CHI_HANS#JPN#DLP#REV",
                "work_name": "【带音频特典豪华版】邻居的爱太过沉重,夜神先生想在监禁的日子里让我怀孕",
                "regist_date": "2024-12-27 00:00:00",
                "language_editions": {
                  "2": {"workno": "RJ01303002", "edition_id": 30697, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  "3": {"workno": "RJ01303792", "edition_id": 30697, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"}
                }
              },
              {
                "workno": "RJ01303002",
                "work_type": "MNG",
                "options": "OTM#SND#WPD#JPN#DLP#REV",
                "work_name": "【音声特典付き豪華版】お隣の愛が重すぎ夜神さんは監禁性活で孕ませたい",
                "regist_date": "2024-12-27 00:00:00",
                "language_editions": {
                  "3": {"workno": "RJ01303002", "edition_id": 30697, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  "4": {"workno": "RJ01303792", "edition_id": 30697, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"}
                }
              },
              {
                "workno": "RJ01303434",
                "work_type": "MNG",
                "options": "OTM#WPD#CHI_HANS#JPN#DLP#REV",
                "work_name": "邻居的爱太过沉重,夜神先生想在监禁的日子里让我怀孕",
                "regist_date": "2024-12-27 00:00:00",
                "language_editions": {
                  "2": {"workno": "RJ01288966", "edition_id": 30696, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  "3": {"workno": "RJ01303434", "edition_id": 30696, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"}
                }
              },
              {
                "workno": "RJ01288966",
                "work_type": "MNG",
                "options": "OTM#WPD#JPN#DLP#REV",
                "work_name": "お隣の愛が重すぎ夜神さんは監禁性活で孕ませたい",
                "regist_date": "2024-12-27 00:00:00",
                "language_editions": {
                  "3": {"workno": "RJ01288966", "edition_id": 30696, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  "4": {"workno": "RJ01303434", "edition_id": 30696, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS,JPN"}
                }
              },
              {
                "workno": "RJ01999999",
                "work_type": "MNG",
                "options": "OTM#WPD#JPN#DLP#REV",
                "work_name": "お隣の愛が重すぎ夜神さん 番外純コミック",
                "regist_date": "2025-05-01 00:00:00",
                "language_editions": [
                  {"workno": "RJ01999999", "edition_id": 99999, "display_order": 1, "label": "日本語", "lang": "JPN"},
                  {"workno": "RJ01999998", "edition_id": 99999, "display_order": 2, "label": "簡体中文", "lang": "CHI_HANS"}
                ]
              }
            ]
            """.trimIndent()

        val collapsed =
            SeriesRosterCache.collapseRawApiWorksWithExclusions(
                SeriesRosterCache.parseRawItemsFromApiJson(payload)
            )
        // 豪华音声特典版 RJ01303002 与普通漫画版 RJ01288966 合并为一条，优先保留含音频特典的日文豪华版
        assertEquals(listOf("RJ01303002"), collapsed.works.map { it.productId })
        assertTrue(
            collapsed.works[0].editionIds.containsAll(
                listOf("RJ01303002", "RJ01303792", "RJ01288966", "RJ01303434")
            )
        )
        // 无音频的独立纯漫画被剔除，且全部语言版 ID 记入 excludedIds，防止旧 dlsite.json 复活
        assertTrue(collapsed.excludedIds.containsAll(listOf("RJ01999999", "RJ01999998")))

        val legacyBase =
            listOf(
                DoujinSeriesWork("RJ01999998", "番外纯漫画中文版", "2025-05-01", "", emptyList()),
                DoujinSeriesWork("RJ01303434", "邻居的爱太过沉重,夜神先生想在监禁的日子里让我怀孕", "2024-12-27", "", emptyList()),
            )
        val merged = SeriesRosterCache.mergeWorkLists(collapsed.works, legacyBase, collapsed.excludedIds)
        assertEquals(listOf("RJ01303002"), merged.map { it.productId })
    }

    @Test
    fun `cross-date standard and complete editions merge keeping Japanese deluxe representative and earliest date`() {
        val payload =
            """
            [
              {
                "workno": "RJ20000001",
                "work_type": "SOU",
                "work_name": "夜神さんの放課後性活 通常版",
                "regist_date": "2024-05-01 00:00:00",
                "language_editions": [
                  {"workno": "RJ20000001", "edition_id": 88001, "display_order": 1, "label": "日本語", "lang": "JPN"}
                ],
                "translation_info": {"is_original": true, "lang": null}
              },
              {
                "workno": "RJ20000002",
                "work_type": "SOU",
                "work_name": "夜神さんの放課後性活 完全版",
                "regist_date": "2024-11-10 00:00:00",
                "language_editions": [
                  {"workno": "RJ20000002", "edition_id": 88002, "display_order": 1, "label": "日本語", "lang": "JPN"}
                ],
                "translation_info": {"is_original": true, "lang": null}
              }
            ]
            """.trimIndent()

        val collapsed =
            SeriesRosterCache.collapseRawApiWorksWithExclusions(
                SeriesRosterCache.parseRawItemsFromApiJson(payload)
            )
        assertEquals(1, collapsed.works.size)
        // 代表条目保留日文完全版，而不是普通版
        assertEquals("RJ20000002", collapsed.works[0].productId)
        assertTrue(collapsed.works[0].title.contains("完全版"))
        // 发售日回退到组内最早的原版日期，维持系列时间线
        assertEquals("2024-05-01", collapsed.works[0].releaseDate)
        assertTrue(
            collapsed.works[0].editionIds.containsAll(listOf("RJ20000001", "RJ20000002"))
        )

        // mergeWorkLists 路径同样要完成跨日期归并
        val merged =
            SeriesRosterCache.mergeWorkLists(
                collapsed.works,
                listOf(
                    DoujinSeriesWork("RJ20000001", "夜神さんの放課後性活 通常版", "2024-05-01", "", emptyList())
                ),
            )
        assertEquals(1, merged.size)
        assertTrue(merged[0].editionIds.containsAll(listOf("RJ20000001", "RJ20000002")))
    }

    @Test
    fun `cross-date editions with conflicting volume numbers are not merged`() {
        val payload =
            """
            [
              {
                "workno": "RJ20000011",
                "work_type": "SOU",
                "work_name": "夜神さんの放課後性活 Vol.1",
                "regist_date": "2024-05-01 00:00:00",
                "language_editions": [
                  {"workno": "RJ20000011", "edition_id": 88011, "display_order": 1, "label": "日本語", "lang": "JPN"}
                ],
                "translation_info": {"is_original": true, "lang": null}
              },
              {
                "workno": "RJ20000012",
                "work_type": "SOU",
                "work_name": "夜神さんの放課後性活 Vol.2【豪華版】",
                "regist_date": "2024-11-10 00:00:00",
                "language_editions": [
                  {"workno": "RJ20000012", "edition_id": 88012, "display_order": 1, "label": "日本語", "lang": "JPN"}
                ],
                "translation_info": {"is_original": true, "lang": null}
              },
              {
                "workno": "RJ20000013",
                "work_type": "SOU",
                "work_name": "夜神さんの放課後性活【Vol.1 豪華版】",
                "regist_date": "2024-05-01 00:00:00",
                "language_editions": [
                  {"workno": "RJ20000013", "edition_id": 88013, "display_order": 1, "label": "日本語", "lang": "JPN"}
                ],
                "translation_info": {"is_original": true, "lang": null}
              },
              {
                "workno": "RJ20000014",
                "work_type": "SOU",
                "work_name": "夜神さんの放課後性活【Vol.2 豪華版】",
                "regist_date": "2024-11-10 00:00:00",
                "language_editions": [
                  {"workno": "RJ20000014", "edition_id": 88014, "display_order": 1, "label": "日本語", "lang": "JPN"}
                ],
                "translation_info": {"is_original": true, "lang": null}
              }
            ]
            """.trimIndent()

        val collapsed =
            SeriesRosterCache.collapseRawApiWorksWithExclusions(
                SeriesRosterCache.parseRawItemsFromApiJson(payload)
            )
        // 四卷/版本各自独立；尤其核心词完全相同的【Vol.1】与【Vol.2】不能被跨日期归并误伤
        assertEquals(4, collapsed.works.size)
        assertFalse(
            collapsed.works.any { it.editionIds.containsAll(listOf("RJ20000011", "RJ20000012")) }
        )
        assertFalse(
            collapsed.works.any { it.editionIds.containsAll(listOf("RJ20000013", "RJ20000014")) }
        )
    }

    @Test
    fun `isCompilationBundleTitle recognizes bundles without hitting reset words or plain volumes`() {
        assertTrue(SeriesRosterCache.isCompilationBundleTitle("総集編"))
        assertTrue(SeriesRosterCache.isCompilationBundleTitle("1～3巻セット"))
        assertTrue(SeriesRosterCache.isCompilationBundleTitle("コンプリートBOX"))
        assertTrue(SeriesRosterCache.isCompilationBundleTitle("合集"))
        assertTrue(SeriesRosterCache.isCompilationBundleTitle("Complete Collection"))

        assertFalse(SeriesRosterCache.isCompilationBundleTitle("リセット"))
        assertFalse(SeriesRosterCache.isCompilationBundleTitle("カセット"))
        assertFalse(SeriesRosterCache.isCompilationBundleTitle("プリセット"))
        assertFalse(SeriesRosterCache.isCompilationBundleTitle("第1弾"))
        assertFalse(SeriesRosterCache.isCompilationBundleTitle("Vol.2"))
        assertFalse(SeriesRosterCache.isCompilationBundleTitle("夜神さんの放課後性活 通常版"))
        assertFalse(SeriesRosterCache.isCompilationBundleTitle("Package Collectibles"))
    }
}
