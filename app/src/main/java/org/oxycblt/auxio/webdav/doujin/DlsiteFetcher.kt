/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteFetcher.kt is part of Auxio.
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

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Fetches one work's `dlsite.json` content from DLsite, on the phone, with the same chain the PC
 * batch job uses: product.json API → legacy 作品情報 table → schema.org microdata, then the page body
 * split into sections and the 人物 names read off it.
 *
 * The result is the PC's own file shape (schema 2, compact form), so writing it back to the share
 * leaves a record the PC's offline jobs can still read. Nothing here runs the PC's model pass:
 * `characters` / `read_blocks` stay whatever the existing file already had.
 */
internal class DlsiteFetcher(private val client: DlsiteClient = DlsiteClient()) {

    /**
     * @param dirName The album directory as the library sees it. A translated edition whose
     *   directory name does not carry the original circle needs the Japanese original looked up
     *   right away, exactly like the PC's fetch does; without it the card would group under
     *   大家一起来翻译.
     * @return The record, or null when no site knows this code at all.
     */
    suspend fun fetch(
        code: String,
        dirName: String = "",
        log: (String) -> Unit = {},
    ): Map<String, Any?>? {
        val wanted = code.uppercase()
        // 发售后换号的作品：旧号的作品页会 301 到新号，keyword 搜索也回显新号 product_id。
        // 记录当前真正有效的号；抓到后写进 rj_aliases，旧号就能关联到新号记录。
        var effectiveCode = wanted
        var anyHttpResponse = false
        var lastError: String? = null
        var (product, site) =
            try {
                client.apiProduct(wanted, log).also { anyHttpResponse = true }
            } catch (e: DlsiteFetchException) {
                lastError = e.message
                null to null
            }
        var viaFallback = ""
        val pages = LinkedHashMap<String, Pair<Int, HtmlNode?>>()
        val failedPageKeys = HashSet<String>()

        suspend fun pageOf(target: String, forCode: String): Pair<Int, HtmlNode?>? {
            val key = "$forCode@$target"
            pages[key]?.let {
                return it
            }
            if (key in failedPageKeys) {
                return null
            }
            val result =
                try {
                    client.get(DlsiteClient.workUrl(forCode, target))
                } catch (e: DlsiteFetchException) {
                    failedPageKeys.add(key)
                    lastError = e.message
                    log("页面 [$target] 失败：${e.message}")
                    return null
                }
            anyHttpResponse = true
            val root = if (result.code == 200) Html.parse(result.body) else null
            val fetched = result.code to root
            pages[key] = fetched
            return fetched
        }

        // pages 的键是 "作品号@分区"，按分区取时忽略号的前缀（换号前后抓的页都算）。
        fun pageFor(site: String): HtmlNode? =
            pages.firstNotNullOfOrNull { (key, value) ->
                value.second.takeIf { key.substringAfter('@') == site }
            }

        // API 未精确命中时，先用旧号访问作品页：DLsite 会把换号作品的旧 product_id 重定向到新号。
        // 从跟随重定向后的最终 URL 解析出新号，再用新号重查 API —— 这样拿到的是完整字段
        // （社团/CV/发售日/价格），而不是旧号壳页只剩标题与正文的残缺数据。
        if (product == null) {
            for (target in DlsiteClient.SITES) {
                val result =
                    try {
                        client.get(DlsiteClient.workUrl(wanted, target))
                    } catch (e: DlsiteFetchException) {
                        failedPageKeys.add("$wanted@$target")
                        lastError = e.message
                        log("页面 [$target] 失败：${e.message}")
                        continue
                    }
                anyHttpResponse = true
                // 这页即使不为改号判断所用，也存下来给正文/on_sale/封面兜底复用。
                pages["$wanted@$target"] =
                    result.code to (if (result.code == 200) Html.parse(result.body) else null)
                val redirected = DlsiteClient.codeFromUrl(result.finalUrl)
                if (redirected != null && redirected != wanted) {
                    log("作品号已变更：$wanted → $redirected，改用新号取完整资料")
                    effectiveCode = redirected
                    val (byNew, newSite) =
                        try {
                            client.apiProduct(redirected, log).also { anyHttpResponse = true }
                        } catch (e: DlsiteFetchException) {
                            lastError = e.message
                            null to null
                        }
                    if (byNew != null) {
                        product = byNew
                        site = newSite ?: target
                        break
                    }
                }
            }
        }

        if (product == null) {
            log("API 未精确命中，回落 HTML 作品页")
            // 先老模板（有发售日/分类），再壳页的 schema.org 微数据（只有价格/剧情）
            for (target in DlsiteClient.SITES) {
                val root = pageOf(target, effectiveCode)?.second ?: continue
                val legacy = DlsitePage.legacyTable(root, effectiveCode, target)
                if (legacy != null) {
                    product = legacy
                    viaFallback = "html_fallback"
                    site = target
                    break
                }
            }
            if (product == null) {
                for (target in DlsiteClient.SITES) {
                    val root = pageOf(target, effectiveCode)?.second ?: continue
                    val micro = DlsitePage.microdata(root, effectiveCode, target)
                    if (micro != null) {
                        product = micro
                        viaFallback = "microdata"
                        site = target
                        break
                    }
                }
            }
        }
        if (product == null) {
            val networkErr = lastError
            if (!anyHttpResponse && networkErr != null) {
                throw DlsiteFetchException(networkErr)
            }
            return null
        }

        val productId = jsonText(product["product_id"]).ifEmpty { effectiveCode }.uppercase()
        val makersName = jsonText(product["maker_name"])
        val isTranslationCircle = TRANSLATION_MARKERS.any { it in makersName }
        // 原作号有两个来源，得合起来看：
        // ① translation_info.original_workno —— 只在部分译制版里有（RJ01363633 有）；
        // ② language_editions 里 lang=JPN 的那条 —— 官方翻译版的原作一律在列（RJ335090 只有这条）。
        // 实测 RJ335090 的 translation_info 是 original_workno=null、is_original=true，DLsite 自己
        // 就把译制版当独立作品，只靠 ① 永远拿不到原作号，分类也就继承不过来。
        val originalWorkno = originalWorknoOf(product)
        var seriesId = jsonText(product["series_id"]).ifEmpty { jsonText(product["title_id"]) }
        var seriesName =
            jsonText(product["title_name"]).ifEmpty { jsonText(product["series_name"]) }
        val circleNow =
            mapOf("circle" to makersName, "circle_is_translation_group" to isTranslationCircle)
        val needCircle =
            isTranslationCircle &&
                dirName.isNotEmpty() &&
                origCircleOf(dirName, circleNow).first.isEmpty()

        var original: Map<String, Any?>? = null
        if (originalWorkno.isNotEmpty() && viaFallback.isEmpty()) {
            // 翻译版的 API 记录常把系列、原社团、日文原版发售日或官方分类留空，而 translation_info /
            // language_editions 指向日文原作；统一反查一次原作，系列/原社团/日文发售日/分类共用这份结果。
            original =
                try {
                    client.apiProduct(originalWorkno, log).first
                } catch (e: DlsiteFetchException) {
                    log("原作信息抓取失败：${e.message}")
                    null
                }
        }
        var seriesSource = ""
        if (seriesId.isNotEmpty()) {
            seriesSource = "self"
        }
        if (original != null && (seriesId.isEmpty() || seriesName.isEmpty())) {
            val origSeriesId =
                jsonText(original["series_id"]).ifEmpty { jsonText(original["title_id"]) }
            val origSeriesName =
                jsonText(original["title_name"]).ifEmpty { jsonText(original["series_name"]) }
            if (seriesId.isEmpty() && origSeriesId.isNotEmpty()) {
                seriesId = origSeriesId
            }
            if (seriesName.isEmpty() && origSeriesName.isNotEmpty()) {
                seriesName = origSeriesName
            }
            if (seriesSource.isEmpty()) {
                if (seriesId.isNotEmpty()) {
                    seriesSource = "original:$originalWorkno"
                    log("翻译版无系列字段，已从原作 $originalWorkno 继承")
                } else {
                    seriesSource = "none"
                }
            }
        } else if (
            original == null &&
                seriesId.isEmpty() &&
                originalWorkno.isEmpty() &&
                viaFallback.isEmpty()
        ) {
            seriesSource = "none"
        }

        val origCircle = LinkedHashMap<String, Any?>()
        if (original != null && needCircle) {
            val maker = jsonText(original["maker_name"]).trim()
            // 实测 RJ01298831 的原版 maker_name 是字面 UNKNOWN（匿名上传的马甲）：不建幽灵社团
            if (
                maker.isNotEmpty() &&
                    normalizeCircleKey(maker) != "unknown" &&
                    TRANSLATION_MARKERS.none { it in maker }
            ) {
                origCircle["orig_circle"] = maker
                origCircle["orig_circle_normkey"] = normalizeCircleKey(maker)
                origCircle["orig_circle_id"] = jsonText(original["maker_id"])
                origCircle["orig_circle_source"] = "原版反查"
                log("原社团反查自原版 $originalWorkno：$maker")
            } else {
                log("原版 $originalWorkno 卖方匿名或仍是翻译组，原社团留空")
            }
        }

        val realSite = site ?: jsonText(product["_site"]).ifEmpty { "girls" }
        var circleWorkCount = 0
        val makerId = jsonText(product["maker_id"])
        if (makerId.isNotEmpty() && viaFallback.isEmpty() && !isTranslationCircle) {
            circleWorkCount =
                try {
                    client.apiSearch(mapOf("keyword" to makerId), realSite, 200).count {
                        jsonText(it["maker_id"]) == makerId
                    }
                } catch (e: DlsiteFetchException) {
                    log("社团作品检索失败：${e.message}")
                    0
                }
        } else if (isTranslationCircle) {
            log("卖方是翻译社团，跳过同社团作品检索")
        }

        // 正文：API 的 intro/work_parts 恒为空，只能从页面取。壳页没有分节容器时 itemprop /
        // JSON-LD 的 description 就是剧情整段，只是没有结构。
        var sections: List<DlsiteSection> = emptyList()
        var allNotFound = true
        for (target in listOf(realSite) + DlsiteClient.SITES.filter { it != realSite }) {
            val fetched = pageOf(target, effectiveCode)
            if (fetched == null) {
                // 网络错误不算 404：判不准就是判不准，不能写成「已下架」
                allNotFound = false
                continue
            }
            if (fetched.first != 404) {
                allNotFound = false
            }
            val root = fetched.second ?: continue
            sections = extractSections(root)
            if (sections.isNotEmpty()) {
                break
            }
        }
        if (sections.isEmpty()) {
            val intro = jsonText(product["_intro"])
            if (intro.isNotEmpty()) {
                sections = listOf(DlsiteSection("", intro, classifySection("", intro)))
            }
        }
        val intro = joinSections(sections)

        var status = DlsitePage.apiSaleStatus(product, viaFallback)
        if (status == null) {
            val microSale = product["on_sale"] as? Boolean
            if (viaFallback == "microdata" && microSale != null) {
                // 微数据兜底刚在同一页读过 availability，不必再判一次
                status = microSale
            } else {
                val root = pageFor(realSite) ?: pages.values.firstNotNullOfOrNull { it.second }
                status = if (root != null) DlsitePage.pageSaleStatus(root) else null
                if (status == null && allNotFound && pages.isNotEmpty()) {
                    // 各分区全 404：页面已删就是买不到了。网络错误不算 404。
                    status = false
                }
            }
        }

        val creators = product["creaters"] as? Map<*, *> ?: emptyMap<String, Any?>()
        fun names(key: String): List<String> =
            (creators[key] as? List<*>)
                .orEmpty()
                .mapNotNull { (it as? Map<*, *>)?.get("name") }
                .map { jsonText(it) }
                .filter { it.isNotEmpty() }

        val cv = names("voice_by")
        val missing = ArrayList<String>()
        if (makersName.isEmpty()) missing.add("circle")
        if (jsonText(product["regist_date"]).isEmpty()) missing.add("release_date")
        if (jsonInt(product["official_price"]) == null) missing.add("official_price")
        if (cv.isEmpty()) missing.add("cv")
        if (intro.isEmpty()) missing.add("intro")

        val coverUrl =
            coverUrlOf(product).ifEmpty {
                val root = pageFor(realSite) ?: pages.values.firstNotNullOfOrNull { it.second }
                ogImageUrl(root)
            }

        val record = LinkedHashMap<String, Any?>()
        record["schema"] = SCHEMA_VERSION
        record["product_id"] = productId
        record["title"] =
            jsonText(product["work_name"]).ifEmpty { jsonText(product["product_name"]) }
        record["circle"] = makersName
        record["orig_circle"] = jsonText(origCircle["orig_circle"])
        record["orig_circle_normkey"] = jsonText(origCircle["orig_circle_normkey"])
        record["orig_circle_id"] = jsonText(origCircle["orig_circle_id"])
        record["cv"] = cv
        record["release_date"] = jsonText(product["regist_date"]).take(10)
        record["official_price_jpy"] = jsonInt(product["official_price"])
        record["sections"] =
            sections.map { mapOf("heading" to it.heading, "text" to it.text, "kind" to it.kind) }
        // sections 真能顶掉 intro 时才不写它：Auxio 的 sectionsFrom 滤掉空文本与 promo，
        // 滤完为空才回落 intro，判据必须一致，否则「全篇只有一个促销块」的记录简介会空白。
        if (sections.none { it.text.isNotBlank() && it.kind != "promo" }) {
            record["intro"] = intro
        }
        record["intro_s"] = jsonText(product["intro_s"])
        record["cast_names"] = DlsiteCast.derive(sections)
        if (seriesName.isEmpty()) {
            val seriesPage = pageFor(realSite) ?: pages.values.firstNotNullOfOrNull { it.second }
            if (seriesPage != null) {
                val pageSeries = DlsitePage.productInfoSeries(seriesPage)
                if (pageSeries.isNotEmpty()) {
                    seriesName = pageSeries
                    if (seriesSource.isEmpty() || seriesSource == "none") {
                        seriesSource = "self"
                    }
                    log("API 未给系列名，已从作品页补抓：$pageSeries")
                }
            }
        }
        record["series_name"] = seriesName.ifEmpty { null }
        record["work_type"] = jsonText(product["work_type_string"])
        record["on_sale"] = status
        // 名册不在这里写：API 给的是日文原号，直接落盘就是一排本库没有的灰卡。本地化要按本库
        // 持有的版本号换号去重，那是 PC 名册 job 的活；旧文件里的名册由 mergeKeepOld 原样保住。
        record["circle_work_count"] = circleWorkCount

        record["fetched_at"] = utcNow()
        record["fetch_via"] = viaFallback.ifEmpty { "api" }
        record["update_date"] = jsonText(product["update_date"]).take(10)
        record["fetch_missing_fields"] = missing
        record["series_id"] = seriesId.ifEmpty { null }
        if (originalWorkno.isNotEmpty() && originalWorkno != productId) {
            record["orig_product_id"] = originalWorkno
        }
        val origReleaseDate =
            original?.let { jsonText(it["regist_date"]).take(10) }.orEmpty()
        if (origReleaseDate.isNotEmpty()) {
            record["orig_release_date"] = origReleaseDate
        }
        if (seriesSource.isNotEmpty()) {
            record["series_source"] = seriesSource
        }
        origCircle["orig_circle_source"]?.let { record["orig_circle_source"] = it }
        // 旧号、改号探测到的新号、以及记录里的 product_id 都收进别名集合：这样旧号文件夹
        // （RJ01735453）也能关联到以新号（RJ01716374）落盘的完整记录。
        record["rj_aliases"] = (setOf(wanted, effectiveCode, productId) - "").sorted()
        val editions =
            editionList(product["language_editions"]).ifEmpty {
                editionList(original?.get("language_editions"))
            }
        record["language_editions"] = editions
        record["source_url"] = DlsiteClient.workUrl(productId, realSite)
        record["cover_url"] = coverUrl
        record["circle_id"] = makerId
        record["circle_is_translation_group"] = isTranslationCircle
        record["staff"] =
            mapOf(
                "scenario_by" to names("scenario_by"),
                "illust_by" to names("illust_by"),
                "music_by" to names("music_by"),
                "created_by" to names("created_by"),
            )
        var genres = nameList(product["genres"])
        // API 的 product.json 搜索接口对译制版/部分作品返回空 genres（官方分类挂在原作上），
        // 但社团/CV/发售日都完整，用户手动输 RJ 号抓的就是这类：流派页因此找不到它们。
        // 页面已在上面按分区抓过（pageFor/pages），这里从新版作品頁的 c-productInfo 补官方分类。
        if (genres.isEmpty()) {
            val genrePage = pageFor(realSite) ?: pages.values.firstNotNullOfOrNull { it.second }
            if (genrePage != null) {
                val pageGenres = DlsitePage.productInfoGenres(genrePage)
                if (pageGenres.isNotEmpty()) {
                    genres = pageGenres
                    log("API 未给官方分类，已从作品页补抓 ${pageGenres.size} 个")
                }
            }
        }
        // 译制版的官方分类也可能连作品页都不带（listing 分类完全挂在日文原作上）。
        // 上面反查原作的 original 只为补系列/原社团而设，有系列且非翻译组的译制版
        // （如 RJ335090）根本不会去抓原作，genres 继承不能依赖它——这里独立反查一次原作取分类。
        //
        // 反查要走两条路：原作的 API 与原作的作品页。两条路取并集，哪条先到用哪条。
        // 原作的 API 对译制版同样可能是空的，但它的作品页「分类」行一直在——实测
        // RJ01182943 的日文原作 RJ01169761，译制版自己的 API 与作品页一个分类都没有，
        // 原作那边却有 8 个，只查译制版就永远拿不到。
        if (genres.isEmpty() && originalWorkno.isNotEmpty()) {
            val originalForGenres =
                original
                    ?: try {
                        client.apiProduct(originalWorkno, log).first
                    } catch (e: DlsiteFetchException) {
                        log("反查原作 $originalWorkno 的分类失败：${e.message}")
                        null
                    }
            val originalGenres =
                originalForGenres?.let { nameList(it["genres"]) }.orEmpty().toMutableList()
            if (originalGenres.isEmpty()) {
                // API 没给就上作品页：原作页面的「分类」行是同一份数据的另一个出口。
                val originalPage = pageOf(realSite, originalWorkno)?.second
                if (originalPage != null) {
                    originalGenres += DlsitePage.productInfoGenres(originalPage)
                }
            }
            if (originalGenres.isNotEmpty()) {
                genres = originalGenres.distinct()
                log("译制版分类继承自原作 $originalWorkno：${genres.size} 个")
            } else {
                log(
                    "原作 $originalWorkno 也无官方分类（genres 键=${
                    (originalForGenres?.get("genres") as? List<*>)?.size ?: "缺"}）"
                )
            }
        }
        record["genres"] = genres
        record["custom_genres"] = nameList(product["custom_genres"])
        record["age_category"] = jsonText(product["age_category_string"])
        record["point_jpy"] = jsonInt(product["point"])
        record["circle_normkey"] = normalizeCircleKey(makersName)
        if (viaFallback.isEmpty()) {
            rawApiCore(product)?.let { record["raw_api_core"] = it }
        }
        return record
    }

    /** 封面图字节：走抓 DLsite 的同一个客户端（不带云盘鉴权），失败返回 null 让调用方跳过。 */
    suspend fun coverBytes(url: String, log: (String) -> Unit = {}): ByteArray? =
        try {
            val (code, bytes) = client.getBytes(url)
            if (code == 200 && bytes != null && bytes.isNotEmpty()) {
                bytes
            } else {
                log("封面下载失败（HTTP $code）")
                null
            }
        } catch (e: DlsiteFetchException) {
            log("封面下载失败：${e.message}")
            null
        }

    /** PC 的 _cover_url：image_main 优先，其次 image_thumb；dict 取 url，// 补 https:。 */
    private fun coverUrlOf(product: Map<String, Any?>): String {
        val url = imageUrl(product["image_main"]).ifEmpty { imageUrl(product["image_thumb"]) }
        return if (url.startsWith("//")) "https:$url" else url
    }

    private fun imageUrl(value: Any?): String =
        when (value) {
            is Map<*, *> -> jsonText(value["url"])
            else -> jsonText(value)
        }

    /** API 没给图时（HTML 兜底），页面 og:image 就是封面，与 PC 的 meta.py 同源。 */
    private fun ogImageUrl(root: HtmlNode?): String {
        val url =
            root
                ?.find { it.tag == "meta" && it.attr("property") == "og:image" }
                ?.attr("content")
                .orEmpty()
        return if (url.startsWith("//")) "https:$url" else url
    }

    private fun nameList(value: Any?): List<String> =
        (value as? List<*>)
            .orEmpty()
            .mapNotNull { (it as? Map<*, *>)?.get("name") }
            .map { jsonText(it) }
            .filter { it.isNotEmpty() }

    private fun rawApiCore(product: Map<String, Any?>): Map<String, Any?>? {
        val core = LinkedHashMap<String, Any?>()
        // NdJson 把 JSON 数字读成字符串；这一块是 PC 的离线 job 要回头读的，数字就按数字写回去。
        product["on_sale"]?.let { core["on_sale"] = jsonInt(it) ?: it }
        val translation = product["translation_info"] as? Map<*, *>
        if (translation != null) {
            val subset = LinkedHashMap<String, Any?>()
            for (key in listOf("original_workno", "is_original", "is_parent", "is_child")) {
                translation[key]?.let { subset[key] = it }
            }
            if (subset.isNotEmpty()) {
                core["translation_info"] = subset
            }
        }
        return core.ifEmpty { null }
    }

    companion object {
        /** v2：正文是整页分节，intro 不再是正文第一块。与 PC 的 SCHEMA_VERSION 同步。 */
        const val SCHEMA_VERSION = 2

        /** 实测 61% 的中文 edition 作品，API 的卖方社团是翻译组而非原社团。 */
        private val TRANSLATION_MARKERS = listOf("大家一起来翻译")

        private val CIRCLE_SOURCE_RANK = mapOf("目录名" to 3, "circle" to 2, "原版反查" to 1)

        fun circleSourceRank(source: String): Int = CIRCLE_SOURCE_RANK[source] ?: 0

        /**
         * 原社团名：优先目录名首括号，其次不是翻译组的 circle，最后是已落盘的原版反查值。 staff 不参与——DLsite 的 creaters
         * 是人物条目，把脚本名当社团会做出一个人名社团。
         */
        fun origCircleOf(dirName: String, meta: Map<String, Any?>): Pair<String, String> {
            val bracket =
                uRegex("^\\s*\\[([^\\]]+)\\]").find(dirName)?.groupValues?.get(1)?.trim().orEmpty()
            if (
                bracket.isNotEmpty() &&
                    normalizeCircleKey(bracket) != "unknown" &&
                    TRANSLATION_MARKERS.none { it in bracket }
            ) {
                return bracket to "目录名"
            }
            val circle = jsonText(meta["circle"]).trim()
            if (
                circle.isNotEmpty() &&
                    normalizeCircleKey(circle) != "unknown" &&
                    meta["circle_is_translation_group"] != true
            ) {
                return circle to "circle"
            }
            val prev = jsonText(meta["orig_circle"]).trim()
            val prevSource = jsonText(meta["orig_circle_source"])
            if (prev.isNotEmpty() && circleSourceRank(prevSource) >= 1) {
                return prev to prevSource
            }
            return "" to ""
        }

        /**
         * 日文原版的作品号：译制版的官方分类挂在原版 listing 上，拿到它才能继承流派。
         *
         * 两个来源互补，缺一不可：
         * - `translation_info.original_workno`：只在一部分译制版里有（实测 RJ01363633 有）；
         * - `language_editions` 里 `lang=JPN` 的那条：官方翻译版的日文原版一律在列 （实测 RJ335090/RJ337538/RJ334581
         *   都只有这条；它们的 translation_info 是 `original_workno=null` 且 `is_original=true`，DLsite
         *   自己把译制版当独立作品）。
         *
         * 两者都拿不到时返回空串（该作品确实没有官方分类，如 RJ01326029）。
         *
         * 指回自己就返回空串：原版自己的 `language_editions` 第一条就是它本身（实测 RJ315330）， 拿它反查等于白问一遍站点（apiProduct
         * 没有缓存，最坏三个分区），还会打出一条把自身称作 假想原作的误导日志。与 PC 的 dlsite_meta.original_workno_of 同构。
         */
        fun originalWorknoOf(product: Map<String, Any?>): String {
            val own = jsonText(product["product_id"]).uppercase()
            val translation = product["translation_info"] as? Map<*, *>
            val declared = jsonText(translation?.get("original_workno")).uppercase()
            if (declared.isNotEmpty() && declared != own && !declared.equals("NULL", ignoreCase = true)) {
                return declared
            }
            val jpn =
                editionList(product["language_editions"]).firstOrNull {
                    SeriesRosterCache.isJapaneseLanguageEdition(
                        label = jsonText(it["label"]),
                        lang = jsonText(it["lang"]),
                    )
                }
            val workno = jsonText(jpn?.get("workno")).uppercase()
            return if (workno.isEmpty() || workno == own) "" else workno
        }

        /** language_editions 两种形态：数组，或按 display_order 建键的对象（实测 RJ364951）。 */
        fun editionList(value: Any?): List<Map<String, Any?>> =
            when (value) {
                is List<*> ->
                    value.filterIsInstance<Map<*, *>>().map {
                        @Suppress("UNCHECKED_CAST")
                        it as Map<String, Any?>
                    }
                is Map<*, *> ->
                    value.keys
                        .map { it.toString() }
                        .sortedWith(compareBy({ it.length }, { it }))
                        .mapNotNull { value[it] as? Map<*, *> }
                        .map {
                            @Suppress("UNCHECKED_CAST")
                            it as Map<String, Any?>
                        }
                else -> emptyList()
            }

        private fun utcNow(): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date())
    }
}
