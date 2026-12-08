/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsitePage.kt is part of Auxio.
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

/** NdJson hands numbers back as digit strings and booleans as Boolean; both shapes arrive here. */
internal fun jsonInt(value: Any?): Int? =
    when (value) {
        is Number -> value.toInt()
        is Boolean -> if (value) 1 else 0
        is String -> value.replace(",", "").toDoubleOrNull()?.toInt()
        else -> null
    }

internal fun jsonText(value: Any?): String =
    when (value) {
        is String -> value
        is Number,
        is Boolean -> value.toString()
        else -> ""
    }

/**
 * What a work page can still tell us when the API does not echo the code back: the legacy 作品情報
 * table, the schema.org microdata, and whether the work is still on sale.
 *
 * Measured on 2026-11-19 against four live pages, DLsite serves none of the old markers anymore --
 * these are fallbacks for pages that still do, and the sale-status test is the one that still runs
 * on every fetch, because the API's `on_sale` flag is not a sale status at all.
 */
internal object DlsitePage {
    private val MAKER_ID = Regex("maker_id/((?:RG|BG|RE)\\d+)")
    private val DATE = Regex("(\\d{4})年(\\d{1,2})月(\\d{1,2})日")
    private val PRICE = uRegex("([\\d,]{2,10})\\s*円")
    private val CV_IN_DESC = uRegex("CV[:：]\\s*(.+?)(?:「|$)")
    private val BTN_CART = Regex("btn_cart")

    /** 作品情報表：下架/换号/邻近号冲突时 API 搜不到，老模板页还能还原最小可用集。 */
    fun legacyTable(root: HtmlNode, code: String, site: String): Map<String, Any?>? {
        val rows = LinkedHashMap<String, String>()
        for (th in root.findAll { it.tag == "th" }) {
            val label = th.text(" ", strip = true)
            val siblings = th.parent?.children ?: continue
            val td = siblings.drop(siblings.indexOf(th) + 1).firstOrNull { it.tag == "td" }
            if (label.isNotEmpty() && td != null) {
                rows[label] = td.text(" ", strip = true)
            }
        }
        val maker = root.find { (it.tag == "span" || it.tag == "a") && it.hasClass("maker_name") }
        val circle = maker?.text(" ", strip = true).orEmpty()
        if (rows.isEmpty() && circle.isEmpty()) {
            return null
        }
        val date = DATE.find(rowValue(rows, listOf("販売日", "贩卖日", "发售日")))
        val price = PRICE.find(root.text(" "))
        val cv = rowValue(rows, listOf("声優", "声优", "CV", "出演者")).trim()
        val seriesName = rowValue(rows, listOf("シリーズ名", "系列名", "系列名称", "シリーズ")).trim()
        val title = root.find { it.tag == "title" }?.text().orEmpty().substringBefore("|").trim()
        return mapOf(
            "product_id" to code.uppercase(),
            "work_name" to title,
            "maker_name" to circle,
            "maker_id" to makerIdOf(root),
            "regist_date" to
                if (date != null) {
                    "${date.groupValues[1]}-${date.groupValues[2].padStart(2, '0')}-${date.groupValues[3].padStart(2, '0')}"
                } else {
                    ""
                },
            "series_name" to seriesName.ifEmpty { null },
            "official_price" to jsonInt(price?.groupValues?.get(1)),
            "creaters" to
                mapOf(
                    "voice_by" to
                        if (cv.isEmpty()) emptyList<Any?>() else listOf(mapOf("name" to cv))
                ),
            "genres" to
                rowValue(rows, listOf("分类", "ジャンル", "类型"))
                    .split(Regex("[;；]"))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { mapOf("name" to it) },
            "_source" to "html_fallback",
            "_site" to site,
        )
    }

    /**
     * 新版作品页（Nuxt）的官方分类：`div.c-productInfo__item` 里 `*[class~=c-productInfo__key]` 是
     * 标签、`*[class~=c-productInfo__value]` 是值。分类/声优/社团的值是一排 `<a>` 链接，每个链接 文字就是一个分类名，与 PC 端 page.py 的
     * `product_info` + `info_values` 同源。
     *
     * DLsite 的 product.json 搜索接口对译制版/部分作品返回的 `genres` 字段是空的（官方分类挂在 原作 listing 上），所以 API
     * 命中了也得回页面上补这一格，否则流派页找不到这些专辑。
     */
    fun productInfoGenres(root: HtmlNode): List<String> {
        val labels = listOf("ジャンル", "类型", "類型", "分类", "分類")
        for (item in root.findByClass("c-productInfo__item")) {
            val key =
                item.find { it.hasClass("c-productInfo__key") }?.text(" ", strip = true).orEmpty()
            if (labels.none { it in key }) {
                continue
            }
            val value = item.find { it.hasClass("c-productInfo__value") } ?: continue
            val links =
                value
                    .findAll { it.tag == "a" }
                    .map { it.text(" ", strip = true) }
                    .filter { it.isNotEmpty() }
            val names =
                links.ifEmpty { listOf(value.text(" ", strip = true)) }.filter { it.isNotEmpty() }
            if (names.isNotEmpty()) {
                return names
            }
        }
        return emptyList()
    }

    /** 新版作品页（Nuxt）的系列名：`c-productInfo__item` 中键为「シリーズ名 / 系列名」的值。 */
    fun productInfoSeries(root: HtmlNode): String {
        val labels = listOf("シリーズ名", "系列名", "系列名称", "シリーズ")
        for (item in root.findByClass("c-productInfo__item")) {
            val key =
                item.find { it.hasClass("c-productInfo__key") }?.text(" ", strip = true).orEmpty()
            if (labels.none { it in key }) {
                continue
            }
            val value = item.find { it.hasClass("c-productInfo__value") } ?: continue
            val text =
                value
                    .findAll { it.tag == "a" }
                    .map { it.text(" ", strip = true) }
                    .firstOrNull { it.isNotEmpty() }
                    ?: value.text(" ", strip = true)
            if (text.isNotEmpty()) {
                return text
            }
        }
        return ""
    }

    /** 新模板壳页没有作品情報表，但 meta + schema.org 微数据是齐的（老版 Vue 壳页实测靠它救回）。 */
    fun microdata(root: HtmlNode, code: String, site: String): Map<String, Any?>? {
        fun prop(name: String): String {
            val node = root.find { it.attr("itemprop") == name } ?: return ""
            return node.attr("content").ifEmpty { node.text(" ", strip = true) }
        }

        val brand = root.find { it.attr("itemprop") == "brand" }
        val circle =
            if (brand == null) {
                ""
            } else {
                val inner = brand.find { it.attr("itemprop") == "name" }
                (inner
                        ?.attr("content")
                        .orEmpty()
                        .ifEmpty { inner?.text(" ", strip = true).orEmpty() }
                        .ifEmpty { brand.text(" ", strip = true) })
                    .trim()
            }
        val names =
            root
                .findAll { it.attr("itemprop") == "name" }
                .filter { node -> brand == null || node.findParent { it === brand } == null }
                .map { it.attr("content").ifEmpty { it.text(" ", strip = true) } }
        val desc = prop("description").replace(Regex("\n{3,}"), "\n\n").trim()
        if (names.isEmpty() && desc.isEmpty()) {
            return null
        }
        val metaDescription =
            root
                .find { it.tag == "meta" && it.attr("name") == "description" }
                ?.attr("content")
                .orEmpty()
        val cvMatch = CV_IN_DESC.find(metaDescription)
        val cv =
            cvMatch
                ?.groupValues
                ?.get(1)
                .orEmpty()
                .split(Regex("[、,，]"))
                .map { it.replace(uRegex("(さん|様)\\s*$"), "").trim() }
                .filter { it.isNotEmpty() }
        val availability = prop("availability")
        val price = prop("price")
        return mapOf(
            "product_id" to code.uppercase(),
            "work_name" to
                (names.firstOrNull()
                    ?: root
                        .find { it.tag == "meta" && it.attr("property") == "og:title" }
                        ?.attr("content")
                        .orEmpty()
                        .substringBefore("|")
                        .trim()),
            "maker_name" to circle,
            "maker_id" to makerIdOf(root),
            "regist_date" to "",
            "official_price" to jsonInt(price),
            // availability 缺席时别写 false：判不准就是 null，留给购买区补判
            "on_sale" to
                if (availability.isEmpty()) null else !availability.contains("Discontinued"),
            "age_category_string" to
                root
                    .find { it.tag == "meta" && it.attr("name") == "rating" }
                    ?.attr("content")
                    .orEmpty(),
            "creaters" to mapOf("voice_by" to cv.map { mapOf("name" to it) }),
            "genres" to productInfoGenres(root).map { mapOf("name" to it) },
            "_source" to "microdata",
            "_site" to site,
            "_intro" to desc,
        )
    }

    /**
     * 这部作品现在还在卖吗：true / false / null（判不准，卡片就不显示这一格）。
     *
     * API 的 `on_sale` 不是售卖状态：对素材库 562 份记录实测它恰好等于 `translation_info.is_original` ——224 个原版全 1、266
     * 个译制版全 0，而译制版页面照样有可用的加入购物车与在效折扣价。 DLsite 自己购买区的渲染条件就是 `is_parent || on_sale || is_bought`，可见 0
     * 只意味着 「这不是原版那条 listing」。兜底抓取根本读不到状态，过去 bool(None) 一律写 false 也是错的。
     */
    fun apiSaleStatus(product: Map<String, Any?>?, viaFallback: String): Boolean? {
        if (product == null || viaFallback.isNotEmpty()) {
            return null
        }
        val flag = jsonInt(product["on_sale"]) ?: return null
        if (flag != 0) {
            return true
        }
        val translation = product["translation_info"] as? Map<*, *> ?: emptyMap<String, Any?>()
        if (
            translation["is_original"] == false ||
                translation["is_parent"] == true ||
                translation["is_child"] == true
        ) {
            return null
        }
        return false
    }

    /**
     * 从购买区补判在售。判据按可靠度排序：JSON-LD / 微数据的 availability，服务端渲染出的购物车 按钮或「販売終了」告示。Vue 壳页的原始 HTML 把未渲染的
     * `<template>` 分支也带在里头—— 「販売終了しました」就躺在 v-else-if 模板里，每个页面都有，所以必须排除 template 内的节点。
     */
    fun pageSaleStatus(root: HtmlNode): Boolean? {
        var availability =
            jsonText((productJsonLd(root)?.get("offers") as? Map<*, *>)?.get("availability"))
        if (availability.isEmpty()) {
            val node = root.find { it.attr("itemprop") == "availability" }
            availability =
                node?.attr("content").orEmpty().ifEmpty { node?.text(strip = true).orEmpty() }
        }
        if (availability.isNotEmpty()) {
            if (availability.contains("Discontinued")) {
                return false
            }
            if (availability.contains("InStock")) {
                return true
            }
        }
        val rendered = { node: HtmlNode -> node.findParent { it.tag == "template" } == null }
        if (root.findAll { it.classMatches(BTN_CART) }.any(rendered)) {
            return true
        }
        if (root.findAll { it.hasClass("work_sales_end") }.any(rendered)) {
            return false
        }
        return null
    }

    private fun makerIdOf(root: HtmlNode): String {
        for (a in root.findAll { it.tag == "a" }) {
            val match = MAKER_ID.find(a.attr("href"))
            if (match != null) {
                return match.groupValues[1]
            }
        }
        val brandUrl = jsonText((productJsonLd(root)?.get("brand") as? Map<*, *>)?.get("url"))
        return MAKER_ID.find(brandUrl)?.groupValues?.get(1).orEmpty()
    }

    private fun rowValue(rows: Map<String, String>, keywords: List<String>): String =
        rows.entries.firstOrNull { entry -> keywords.any { it in entry.key } }?.value.orEmpty()
}
