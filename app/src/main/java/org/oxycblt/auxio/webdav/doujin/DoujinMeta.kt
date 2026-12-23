/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinMeta.kt is part of Auxio.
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

import org.oxycblt.auxio.webdav.NdJson
import timber.log.Timber as L

/**
 * One `work_parts` block of the DLsite page, as the PC classified it.
 *
 * @param kind What the block is, so the UI can give 人物 and 音轨 their own surfaces and fold the rest.
 * @param heading The page's own section title, already localized by the circle; empty on shell
 *   pages.
 * @param text The block body, newlines preserved.
 */
data class DoujinSection(val kind: DoujinSectionKind, val heading: String, val text: String)

/**
 * One main character the PC's model pass wrote, with the introduction it compiled from the page.
 *
 * @param name The name as the model read it; 简繁/异体 spellings of one person are already merged.
 * @param description Simplified-Chinese introduction, empty when the material had nothing to say.
 */
data class DoujinCharacter(
    val name: String,
    val description: String,
    val aliases: List<String> = emptyList(),
)

/**
 * One work DLsite lists under the same series as [DoujinMeta]. It may or may not be in the library;
 * the detail page uses [coverUrl] for works the user does not own.
 *
 * @param productId The DLsite number, the key used to match a local album.
 * @param title The store title; empty only when the PC record predates this field.
 * @param releaseDate ISO date, empty when the store did not publish one.
 * @param coverUrl Absolute DLsite image URL, empty when unknown.
 */
data class DoujinSeriesWork(
    val productId: String,
    val title: String,
    val releaseDate: String,
    val coverUrl: String,
    /** 该作品的所有跨语言版本 RJ 号（来自 DLsite API `language_editions`），用于精确按 ID 匹配与去重。 */
    val editionIds: List<String> = emptyList(),
)

/**
 * What a [DoujinSection] holds. [PROMO] is deliberately absent: the store's own 导购 blocks (其他作品、SNS
 * 链接) are the PC's business and never reach the phone.
 */
enum class DoujinSectionKind(val code: String) {
    STORY("s"),
    CAST("c"),
    TRACKS("t"),
    CREDIT("r"),
    NOTICE("n"),
    OTHER("o");

    companion object {
        /** The page's own label wins over a code; anything unrecognized lands on [OTHER]. */
        fun fromLabel(label: String?): DoujinSectionKind =
            when (label) {
                "story" -> STORY
                "cast" -> CAST
                "tracks" -> TRACKS
                "credit" -> CREDIT
                "notice" -> NOTICE
                else -> values().firstOrNull { it.code == label } ?: OTHER
            }
    }
}

/**
 * What the cached `dm` sections are able to show. Bump it when the PC changes the *content* it
 * sends -- a re-classified block, a field the phone only learns from `dlsite.json`. Deliberately
 * not the cache header's `v`: that one invalidates the whole library and forces a rescan. A line
 * below [MIN_READABLE_SECTIONS_GENERATION] stops drawing; a bump inside the readable range only
 * re-stamps records this build actually fetches, so pair it with the one-shot
 * `DoujinMetaLoader.FORCE_FULL_DOUJIN_REFILL` to make the phone re-read the sidecars it has cached.
 *
 * 1 = the split (sections travel as triples). 2 = the PC's 分类 pass, which marks 导购 and staff blocks
 * it used to leave unknown, and the restored `orig_circle*` that grouping falls back on. 3 = the
 * official series list from `series_works`, so a translated edition can show the works DLsite
 * groups with its original. 4 = the PC's offline 人物 re-extract, which widens the character glyphs
 * it accepts (extension A) and reads 简体 age tables; every sidecar's `cast_names` changes, and the
 * 人物 row and the actor-matched works are drawn from it. 5 = the model pass' 人物介绍 (`characters`) and
 * its curated 阅读分块 (`read_blocks`): the detail page shows the introductions in full and the reader
 * prefers the curated blocks over the page's own `sections`.
 */
internal const val SECTIONS_GENERATION = 5

/**
 * Oldest cache line this build can still draw. Generations 2 and 3 differ only by `series_works`,
 * and its readers fall back to the library's own metas when the list is absent, so a 2 line keeps
 * every block except the official series strip. Generation 4 only has more 人物 names than 3, and
 * every block renders either way. Dropping them instead would hide 人物/简介/社团/系列 outright whenever
 * the album folder has no `dlsite.json` to re-fetch from.
 */
internal const val MIN_READABLE_SECTIONS_GENERATION = 2

/**
 * Stamped on every cache line since the PC stopped reporting DLsite's API `on_sale` flag as the
 * work's sale status (it is 0 for every translated edition, on sale or not). A line without it can
 * carry 已下架 for a work that is still being sold, so [isOutdatedDoujinCacheLine] re-fetches those.
 */
internal const val SALE_STATUS_VINTAGE = "1"

/**
 * Stamped on every cache line written after the phone learned to draw the model pass' 人物介绍 (`ch`)
 * and 阅读分块 (`rb`). The fields themselves are absent whenever the PC has not run that pass, so their
 * absence can't mark a cache line as old; this build-written stamp can. A line stamped by an older
 * generation is re-fetched once, which is how the sidecars the PC has already rewritten reach the
 * phone without a rescan or a global force flag.
 *
 * 1 = the phone learned the two fields. 2 = the first batch of sidecars was already cached as 1
 * when the PC's model pass wrote them, so the phone re-reads every sidecar once. 3 = the cloud
 * mirror still served the pre-model copies when generation 2 refilled, so every sidecar is read
 * once more; each bump only costs the phone a re-fetch, never a rescan.
 * 4 = the phone now reads `read_blocks[].text_zh` (Chinese translation) when present, so cached
 * sidecars re-fetch once to pick up existing translations.
 */
internal const val MODEL_PASS_VINTAGE = "4"

/**
 * Stamped on every cache line written after the phone split DLsite's classification into the
 * official `genres` (`ge`) and the custom tags (`cg`). The first genre build merged `custom_genres`
 * into `genres` before caching, so a line without this stamp carries a polluted `ge` and
 * [isOutdatedDoujinCacheLine] re-fetches that one `dlsite.json`; the merge cost is one request per
 * album, never a rescan.
 *
 * 1 = the split. 2 = the phone learned to backfill an empty `ge` from the work page's
 * `c-productInfo` block or from the Japanese original (the product.json search API returns no
 * `genres` for translated/some works, so a line fetched before this bump can carry a complete
 * circle/CV but no classification and the 流派 page misses it). 3 = the 2 bump re-stamped lines as 2
 * without actually re-fetching them (the outdated check compared `gv` for presence, not value), so
 * a few translated works kept an empty `ge`; this bump re-fetches every line stamped 2 once with
 * the value comparison now fixed. The stamp is written unconditionally, so works that still have no
 * classification are not re-fetched again.
 */
internal const val GENRES_VINTAGE = "3"

/**
 * The newest `series_works` content this build wants, compared against the `rv` field the PC writes
 * into every sidecar as `series_works_vintage`. The 2026-11 roster pass changed *content* without
 * changing shape: Japanese editions were swapped for the ones this library holds, two editions of
 * one work collapsed to one entry, and works beyond the API's 50-entry cap were appended. Every key
 * it writes already existed, and `q` only says which step attached the series, not which roster it
 * produced -- so the PC stamps a number and the phone stores it in [DoujinMeta.seriesWorksVintage].
 * A line that read an older roster keeps the file's old number and is re-fetched again on the next
 * launch; the fetch only replaces it with what the share actually serves, so a cloud copy that lags
 * behind keeps the line outdated until it catches up. That is what replaces the one-shot
 * `DoujinMetaLoader.FORCE_FULL_DOUJIN_REFILL`. Bump together with the PC's
 * `dlsite_meta.SERIES_WORKS_VINTAGE`.
 */
internal const val SERIES_ROSTER_VINTAGE = 2

/**
 * Stamped on every cache line written after the phone started preserving `series_id`,
 * `series_override`, `orig_product_id`, `orig_release_date` and `language_editions` (`ed`)
 * in the `dm` cache record.
 * 1 = `series_id` / `series_override` / `orig_product_id` / `orig_release_date`.
 * 2 = `editionIds` (`ed`) from `language_editions` so every sibling language RJ code is matched
 *     precisely by ID rather than title heuristics.
 */
internal const val SERIES_META_VINTAGE = "2"

/**
 * The DLsite record of one doujin audio work, as published by the material library's own
 * `dlsite.json`. Only the fields the detail page and the circle aggregations need are kept: the raw
 * API dump, the per-work `circle_works` list and the language editions stay on the PC, since
 * grouping happens over the albums Auxio already knows about.
 *
 * @param productId The DLsite number of this work, the authoritative one from the album directory.
 * @param origCircle The publishing circle, which is not the seller when the work is translated.
 * @param origCircleNormkey Grouping key for [origCircle]; empty means the PC could not recover it.
 * @param officialPriceJpy The list price in JPY, null when unknown, zero when the work is free.
 * @param paidJpy The price actually paid in JPY, null until the user records it on the PC.
 * @param sections The page body split by what each block is; the only copy of the text the phone
 *   holds.
 * @param castNames The story's characters, read off the 人物 block by the PC; empty when it had no
 *   shape.
 * @param characters The model's per-character introductions, empty until the PC's model pass runs.
 * @param readBlocks The model's reading layout over the same body: merged blocks with readable
 *   headings, original text untouched. Empty when the pass did not run or returned no partition, in
 *   which case the reader falls back to [sections].
 * @param seriesWorks DLsite's own list of works in this series, including ones the library lacks.
 * @param seriesWorksVintage The PC's `series_works_vintage`, zero when the sidecar predates it.
 *   Kept per record so [isOutdatedDoujinCacheLine] can tell a roster read from the current pass
 *   from one read out of a lagging copy, without inventing a cache-side stamp that would hide the
 *   difference.
 * @param seriesSource How the PC attached this work to a series (`self` / `original:<id>` /
 *   `library:<id>` / `none`). Every record published after the 2026-11 series backfill carries it,
 *   so a cache line without it is older than that pass and [isOutdatedDoujinCacheLine] uses it as
 *   the data-vintage stamp the build-numbered `z` can't be.
 * @param onSale Whether DLsite still sells the work, null when the PC could not tell. DLsite's API
 *   `on_sale` flag is *not* this: measured over the 562 records of the material library it is 1
 *   exactly when the listing is the original-language one (`translation_info.is_original`), so all
 *   266 translated editions carry 0 while their pages still render a working 加入购物车 with a live
 *   discounted price. DLsite's own buy area is conditioned on `translation_info.is_parent ||
 *   on_sale || is_bought`, which confirms 0 says nothing about being delisted. The PC therefore
 *   leaves it null for translated editions and for the HTML/microdata fallbacks that never read a
 *   status at all, and the card shows nothing rather than 已下架.
 */
data class DoujinMeta(
    val productId: String,
    /** 旧号/改号别名：发售后换号的作品，旧 RJ 号也归到同一部作品下。 */
    val rjAliases: List<String> = emptyList(),
    val title: String,
    val sellerCircle: String,
    val origCircle: String,
    val origCircleNormkey: String,
    val origCircleId: String,
    val cv: List<String>,
    val releaseDate: String,
    val purchaseDate: String,
    val officialPriceJpy: Int?,
    val paidJpy: Int?,
    val sections: List<DoujinSection>,
    val castNames: List<String>,
    val seriesName: String,
    val workType: String,
    val onSale: Boolean?,
    val circleWorkCount: Int,
    val seriesWorks: List<DoujinSeriesWork> = emptyList(),
    val seriesSource: String = "",
    val characters: List<DoujinCharacter> = emptyList(),
    val readBlocks: List<DoujinSection> = emptyList(),
    val seriesWorksVintage: Int = 0,
    /** DLsite 的官方分类（`genres`，保持页面顺序）；空表示记录里没有。与 [customGenres] 分开存。 */
    val genres: List<String> = emptyList(),
    /**
     * DLsite 的自定义标签（`custom_genres`，保持页面顺序）；译制组加的优惠券、翻译说明也在这里。 按 PC 的归类原样保存、不与 [genres]
     * 混用：显示流派只用官方分类，自定义标签留给需要的表面。
     */
    val customGenres: List<String> = emptyList(),
    /** DLsite 封面图地址；本地专辑没有 cover.jpg，靠它给实体挂封面。 */
    val coverUrl: String = "",
    /** 官方系列主键（`series_id`），用于合并跨语言译制版与日文原版。 */
    val seriesId: String = "",
    /** 人工/PC 端手改的系列归属（`series_override`），非空时优先级最高。 */
    val seriesOverride: String = "",
    /** 日文原版作品号（`orig_product_id`），用于追溯日版发售日与同内容版本。 */
    val origProductId: String = "",
    /** 日文原版发售日（`orig_release_date`），用于统一系列时间线与排序。 */
    val origReleaseDate: String = "",
    /** 同一作品的所有其他语言版本 RJ 号（来自 `language_editions`），用于按精确 ID 去重与归并。 */
    val editionIds: List<String> = emptyList(),
) {
    /** The body as one run, for the surfaces that show it unsegmented. */
    val intro: String
        get() = sections.joinToString("\n") { it.text }

    /**
     * The 简介 the card previews: the plot block when the page had one, otherwise the first prose
     * block. 音轨 tables and 人物 lists have their own rows, and a ご注意 disclaimer is a poor first
     * impression of a work.
     *
     * The PC's kind is only a hint: a block titled 「あらすじ」 that the page never classified still
     * introduces the work, so the heading words are tried first and the kind only backs them up.
     */
    val preview: DoujinSection?
        get() =
            longestByHeading()
                ?: prose(DoujinSectionKind.STORY)
                ?: longestProse(DoujinSectionKind.OTHER)
                ?: sections.firstOrNull {
                    it.kind != DoujinSectionKind.CAST &&
                        it.kind != DoujinSectionKind.TRACKS &&
                        it.text.isNotBlank()
                }

    private fun prose(kind: DoujinSectionKind) =
        sections.firstOrNull { it.kind == kind && it.text.isNotBlank() }

    private fun longestByHeading(): DoujinSection? =
        visibleProse()
            .filter { it.kind != DoujinSectionKind.TRACKS && it.kind != DoujinSectionKind.NOTICE }
            .filter { section ->
                STORY_HEADING_WORDS.any { word ->
                    section.heading.contains(word, ignoreCase = true)
                }
            }
            .maxByOrNull { it.text.length }

    /**
     * Blocks of the given kind that could pass for 简介: not a store notice, not a track list. Among
     * them a sentence wins over a table -- the unclassified tail of a page is usually a staff list
     * or a character sheet, and those run longer than the paragraph they sit under while saying
     * nothing about the work. Measured on the material library, this is what keeps 「原作:…」 out of
     * the card.
     */
    private fun longestProse(kind: DoujinSectionKind) =
        visibleProse()
            .filter { it.kind == kind && !opensLikeNotice(it.text) && !trackShaped(it.text) }
            .let { candidates ->
                val sentences = candidates.filter { it.text.take(PROSE_WINDOW).contains('。') }
                (sentences.ifEmpty { candidates }).maxByOrNull { it.text.length }
            }

    private fun visibleProse() = sections.filter { it.text.isNotBlank() }

    /** What the user paid, or the list price when nothing was recorded yet. */
    val spendJpy: Int?
        get() = paidJpy ?: officialPriceJpy

    /**
     * True when [spendJpy] is an estimate, so the UI can say so instead of presenting it as fact. A
     * free work is not an estimate: its zero list price is exactly what was paid.
     */
    val spendIsEstimated: Boolean
        get() = paidJpy == null && officialPriceJpy != null && officialPriceJpy != 0

    /** Free works carry a zero price; a missing price is not the same thing. */
    val isFree: Boolean
        get() = (paidJpy ?: officialPriceJpy) == 0

    /** 有效社团名：原社团优先，其次非翻译组且非 Unknown 占位的贩卖社团；否则返回空串，绝不把「大家一起来翻译」当真社团。 */
    val effectiveCircle: String
        get() {
            val orig = origCircle.trim()
            if (!isPlaceholderCircleName(orig)) return orig
            val seller = sellerCircle.trim()
            if (!isPlaceholderCircleName(seller)) return seller
            return ""
        }

    /** Where the album grouping lives; skips translation-group sellers and Unknown placeholders. */
    val groupKey: String
        get() {
            val orig = origCircle.trim()
            if (!isPlaceholderCircleName(orig)) {
                return origCircleNormkey.ifBlank { normalizeCircleKey(orig) }
            }
            val origKey = origCircleNormkey.trim()
            if (origKey.isNotEmpty() && origKey != "unknown" && !isTranslationCircleName(origKey)) {
                return origKey
            }
            val seller = sellerCircle.trim()
            if (!isPlaceholderCircleName(seller)) {
                return normalizeCircleKey(seller)
            }
            return ""
        }

    /**
     * 用于社团内系列/人物关系推理的归一化社团键：
     * 优先使用原社团；若仅落入「大家一起来翻译」等翻译组卖方且未反查出原社团，返回空串，
     * 避免不同原社团的译制版在同一个翻译组桶里互相触发人物/系列推断。
     */
    val relationGroupKey: String
        get() = groupKey

    /** 有效系列名：人工覆盖 `series_override` 优先，其次官方 `series_name`。 */
    val effectiveSeriesName: String
        get() = seriesOverride.trim().ifEmpty { seriesName.trim() }

    /** 中文资料 = 模型写的人物介绍，或阅读分块已被翻译为中文（不含日文假名）。 */
    val hasChineseIntro: Boolean
        get() =
            characters.any { it.description.isNotBlank() } ||
                readBlocks.any { it.text.isNotBlank() && !KANA.containsMatchIn(it.text) }

    /** 日文资料 = 页面原文里确实有假名。持有中文版的记录正文可能已被翻译组翻成中文， 没有假名就不存在可切换的日文档，不能只凭「有正文」立一个假日文入口。 */
    val hasJapaneseBody: Boolean
        get() = sections.any { KANA.containsMatchIn(it.text) }
}

private val KANA = Regex("[぀-ヿｦ-ﾝ]")

/** DLsite 的 CV 栏常把多人写进同一个字符串，分隔符各家社团并不统一。 */
val CV_NAME_SPLIT = Regex("[/／、,，;；+＋]")

/**
 * Split the CV column into one entry per person. Every surface that groups or matches people needs
 * this shape: an entry like 「三橋渡／葵」 must be indexed under both names, not under one combined string
 * the user can never select from a roster.
 */
fun splitCvNames(entries: List<String>): List<String> =
    entries
        .flatMap { CV_NAME_SPLIT.split(it) }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { personIdentityKey(it).ifEmpty { it } }

private val TRANSLATION_CIRCLE_MARKERS = listOf("大家一起来翻译", "大家一起來翻譯", "みんなで翻訳")

/** 判断社团名是否属于 DLsite 翻译组卖方（而非真正的制作社团）。 */
fun isTranslationCircleName(name: String): Boolean {
    val trimmed = name.trim()
    return trimmed.isNotEmpty() && TRANSLATION_CIRCLE_MARKERS.any { it in trimmed }
}

/** 判断社团名是否为无效占位（空串、Unknown 马甲或翻译组卖方），不应据此建出独立社团实体。 */
fun isPlaceholderCircleName(name: String): Boolean {
    val trimmed = name.trim()
    return trimmed.isEmpty() ||
        isTranslationCircleName(trimmed) ||
        normalizeCircleKey(trimmed) == "unknown"
}

/** 社团页的 CV 名册和本地专辑出自同一批抓取，归一化并折叠异体字后相等即可。 */
fun cvNamesMatch(entry: String, name: String): Boolean {
    val a = foldCjkVariants(normalizeCircleKey(entry))
    val b = foldCjkVariants(normalizeCircleKey(name))
    return a.isNotEmpty() && a == b
}

/**
 * 艺术家标签认的是 DLsite 写在 CV 栏里的名字，和本地标签可能在简繁/异体字、空白或括号附注上有差异
 * （如 `六条銀` vs `六条银`、`三橋渡(CV)` vs `三橋渡`）。剥离括号附注并折叠简繁异体后要求精确相等，
 * 严禁再用子串包含（否则 `蓮` 会误吞 `不知火蓮` / `恋津田蓮也`）。
 */
fun cvNamesLooselyMatch(entry: String, name: String): Boolean {
    val a = foldCjkVariants(normalizeCircleKey(stripCvAnnotation(entry)))
    val b = foldCjkVariants(normalizeCircleKey(stripCvAnnotation(name)))
    return a.isNotEmpty() && a == b
}

private fun stripCvAnnotation(value: String): String =
    value.substringBefore('(').substringBefore('（').substringBefore('[').substringBefore('【').trim()

/** 将常见人名/系列名中的繁体与日文新旧字体汉字折叠为简体，供实体归一化共用。 */
internal fun foldCjkVariants(value: String): String =
    buildString(value.length) {
        for (c in value) {
            append(CJK_VARIANT_MAP[c] ?: c)
        }
    }

/**
 * 人名的唯一身份键：全角标点折叠、去除所有空白（含全角空格）、繁体/异体字折叠、小写。
 *
 * 一个人物在不同作品里常被写成不同形态——「高畠 雷斗」与「高畠雷斗」、「小宫 郁」与
 * 「小宮 郁」——它们是同一个人。所有把人名当身份使用的地方（展示去重、搜索、CV 匹配、
 * 跨作品关联）都必须走这同一个键，否则同一个人物会在曲库里裂成多份。展示时仍保留原始写法，
 * 只有比较/分组才用这个键。
 */
private val PERSON_ID_CACHE = java.util.concurrent.ConcurrentHashMap<String, String>()
private val CIRCLE_KEY_CACHE = java.util.concurrent.ConcurrentHashMap<String, String>()
private const val NORM_CACHE_LIMIT = 30000

internal fun personIdentityKey(value: String): String {
    if (value.isEmpty()) return ""
    PERSON_ID_CACHE[value]?.let { return it }
    val computed = foldCjkVariants(normalizeCircleKey(value))
    if (PERSON_ID_CACHE.size < NORM_CACHE_LIMIT) {
        PERSON_ID_CACHE[value] = computed
    }
    return computed
}

private const val CJK_VARIANT_PAIRS =
    "宮宫瀬濑瀨濑戸户戶户觀观観观陽阳葉叶籠笼蒼苍櫻樱桜樱澤泽沢泽黒黑橋桥蓮莲邊边辺边島岛嶋岛濱浜浜浜廣广広广龍龙竜龙" +
        "齊齐斉齐齋斋斎斋亞亚亜亚優优眞真國国學学淺浅瀧滝滝滝涼凉陸陆誠诚樹树輝辉聖圣藍蓝響响颯飒駿骏凜凛遙遥暁晓曉晓" +
        "鈴铃銀银鐵铁鉄铁長长門门開开間间關关関关雲云電电風风飛飞馬马鳥鸟鶴鹤鷹鹰鳴鸣鳳凤麗丽華华萬万東东樂乐楽乐雙双" +
        "發发発发變变変变夢梦實实実实寶宝將将專专専专對对対对導导師师張张強强愛爱慶庆憂忧憐怜應应応应懷怀懐怀戀恋" +
        "戰战戦战時时會会條条來来楊杨楓枫極极榮荣栄荣樣样様样橫横權权権权歡欢歓欢歲岁歳岁歸归帰归氣气気气溫温滿满満满" +
        "潔洁潤润濃浓濤涛靈灵霊灵點点熱热燈灯燦灿獨独獸兽獣兽現现瑤瑶環环畫画禮礼離离稱称穩稳穏稳紅红紀纪純纯紗纱" +
        "細细紳绅紹绍終终組组結结絕绝絶绝絢绚統统絲丝繪绘絵绘經经経经綠绿緑绿維维綺绮綾绫綿绵緋绯緒绪線线緣缘縁缘" +
        "編编練练織织繼继継继續续続续羅罗義义聰聪聲声聽听聴听臨临興兴艶艳豔艳藝艺芸艺節节藏藏蔵藏蘇苏蘭兰螢萤蛍萤" +
        "衛卫裡里裏里見见親亲覺觉覚觉話话詩诗語语謙谦謹谨豐丰豊丰貞贞貴贵賀贺賢贤賴赖頼赖趙赵軒轩輕轻軽轻輪轮轉转転转" +
        "達达連连進进遊游運运遠远遼辽鄉乡郷乡鄭郑醉醉酔醉銳锐鋭锐錦锦鐘钟鍾钟鎮镇鏡镜閃闪陰阴陳陈隱隐隠隐難难霧雾" +
        "靜静韓韩韻韵順顺領领頭头顏颜顔颜願愿顧顾顯显顕显飄飘館馆舘馆騎骑驚惊髪发髮发魚鱼鮮鲜鴻鸿黃黄龜龟亀龟園园輩辈執执醫医護护員员" +
        "壊坏壞坏墮堕惡恶悪恶弾弹彈弹巻卷処处處处監监縛缚鎖锁調调誘诱囁嗫姉姐學学産产產产歳岁売卖賣卖買买無无雑杂雜杂瑠琉"

private val CJK_VARIANT_MAP: Map<Char, Char> by lazy {
    HashMap<Char, Char>(CJK_VARIANT_PAIRS.length / 2).apply {
        var i = 0
        while (i + 1 < CJK_VARIANT_PAIRS.length) {
            put(CJK_VARIANT_PAIRS[i], CJK_VARIANT_PAIRS[i + 1])
            i += 2
        }
    }
}

/**
 * Normalize a circle name the way the PC does, so a key computed here can be compared with the
 * `orig_circle_normkey` written next to it: fold the full width punctuation the DLsite pages use,
 * drop every whitespace, then lowercase. Verified against all 239 circle names of the material
 * library -- a rule that also folded full width latin would split 4 of them into their own group.
 */
fun normalizeCircleKey(name: String): String {
    if (name.isEmpty()) return ""
    CIRCLE_KEY_CACHE[name]?.let { return it }
    val computed =
        buildString(name.length) {
            for (i in name.indices) {
                val raw = name[i]
                if (raw.isWhitespace()) continue
                val folded =
                    when (raw) {
                        '：' -> ':'
                        '，' -> ','
                        '！' -> '!'
                        '？' -> '?'
                        '’',
                        '‘' -> '\''
                        '“',
                        '”' -> '"'
                        '（' -> '('
                        '）' -> ')'
                        '【' -> '['
                        '】' -> ']'
                        else -> raw.lowercaseChar()
                    }
                append(folded)
            }
        }
    if (CIRCLE_KEY_CACHE.size < NORM_CACHE_LIMIT) {
        CIRCLE_KEY_CACHE[name] = computed
    }
    return computed
}

private val PUNCT_FOLD =
    mapOf(
        '：' to ':',
        '，' to ',',
        '！' to '!',
        '？' to '?',
        '’' to '\'',
        '‘' to '\'',
        '“' to '"',
        '”' to '"',
        '（' to '(',
        '）' to ')',
        '【' to '[',
        '】' to ']',
    )

/**
 * Section-title words that mean "this is the story", across the three languages the material
 * library's pages come in. Mirrors the PC's own story heading list; the localized copies (剧情/故事/大纲)
 * are what Chinese-translated pages put in the heading.
 */
private val STORY_HEADING_WORDS =
    listOf(
        "あらすじ",
        "ストーリー",
        "見どころ",
        "見所",
        "ポイント",
        "内容紹介",
        "作品紹介",
        "作品概要",
        "story",
        "synopsis",
        "introduction",
        "剧情",
        "劇情",
        "故事",
        "大纲",
        "大綱",
        "梗概",
        "简介",
        "簡介",
    )

/**
 * Store notices open with a bullet or a bare link, never with prose. The PC already marks most of
 * them [DoujinSectionKind.NOTICE]; this catches the ones that arrive as unclassified text, e.g. the
 * 「※本作品は架空のものです」 disclaimers that share a block with the plot.
 */
private fun opensLikeNotice(text: String): Boolean {
    val first =
        text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.trimStart('＊', '*', ' ')
            ?: return true
    return first.startsWith("http", ignoreCase = true) ||
        (first.isNotEmpty() && first[0] in NOTICE_LEAD_MARKS) ||
        NOTICE_WORDS.any { first.contains(it) }
}

private val NOTICE_LEAD_MARKS =
    charArrayOf('※', '■', '●', '▲', '▼', '◆', '◇', '☆', '★', '⚠', '＼', '\\')

private val NOTICE_WORDS = listOf("ご注意", "注意喚起", "著作権", "免责声明", "免責")

/**
 * How far into a block the sentence test looks -- enough to clear a heading line and its first
 * breath.
 */
private const val PROSE_WINDOW = 200

/**
 * A line that opens like a track row: `01`, `1:23`, `Tr.2`, `TRACK 00`, `第1話`. Two of them in the
 * head of a block means it is a 音轨表 even when the PC left it unclassified, and those run longer
 * than the plot paragraph beside them (measured on RJ01398252, RJ01440259, RJ01499164).
 */
private val TRACK_LINE =
    Regex(
        "^[\\s\\u3000\\[［【(（◉●・.]*+(?:track\\.?\\s*\\d*|tr\\.?\\s*\\d*|\\d{1,3}[:：]\\d{2}|第\\s*\\d+)",
        RegexOption.IGNORE_CASE,
    )

private fun trackShaped(text: String): Boolean =
    text
        .lineSequence()
        .filter { it.isNotBlank() }
        .take(14)
        .count { TRACK_LINE.containsMatchIn(it.trim()) } >= 2

/**
 * A line made only of ornament: `----------`, `￣￣￣`, `◤◢◢`, `ー`×N. DLsite circles use them as rules
 * between blocks and the whole run survives inside one section's text, so a card would open on a
 * line of dashes. Measured over the material library: 1228 such lines in 228 albums, none of them
 * carrying a letter or a digit. `ー` is a letter to Unicode but a dash to a page, so it is the one
 * named exception; three characters is the floor, which keeps a lone `…` or `→` as text.
 */
private fun isDividerLine(line: String): Boolean {
    var ornaments = 0
    for (c in line) {
        if (c.isWhitespace()) {
            continue
        }
        if (!c.isOrnament()) {
            return false
        }
        ornaments++
    }
    return ornaments >= 3
}

private fun Char.isOrnament(): Boolean = this == 'ー' || !isLetterOrDigit()

private fun trimSectionText(text: String): String {
    val trimmed = text.trim()
    if (!trimmed.contains('\n')) {
        return trimmed
    }
    return trimmed.lineSequence().filterNot { isDividerLine(it) }.joinToString("\n").trim()
}

/**
 * Read a `dlsite.json` body. Returns null only when the text is not a JSON object at all: a work
 * whose record is missing fields still produces a card with the fields that are there, which is the
 * common case for the works whose page no longer has the 作品情報 table (a 换号 page, a Vue shell).
 */
fun parseDoujinJson(text: String): DoujinMeta? {
    val json =
        runCatching { NdJson.parseObject(text) }
            .onFailure { L.w(it, "Malformed dlsite.json") }
            .getOrNull() ?: return null
    return doujinMetaFrom(json).onFailure { L.w(it, "Unusable dlsite.json shape") }.getOrNull()
}

private fun doujinMetaFrom(json: Map<String, Any?>): Result<DoujinMeta> = runCatching {
    val productId = json.str("product_id").orEmpty()
    require(productId.isNotBlank()) { "dlsite.json without product_id" }
    val cv = json.list("cv").mapNotNull { it as? String }.filter { it.isNotBlank() }
    DoujinMeta(
        productId = productId.uppercase(),
        rjAliases =
            (json.list("rj_aliases").mapNotNull { it as? String } + productId)
                .map { it.trim().uppercase() }
                .filter { it.isNotBlank() }
                .distinct(),
        title = json.str("title").orEmpty(),
        sellerCircle = json.str("circle").orEmpty(),
        origCircle = json.str("orig_circle").orEmpty(),
        origCircleNormkey =
            json.str("orig_circle_normkey").orEmpty().ifBlank {
                normalizeCircleKey(json.str("orig_circle").orEmpty())
            },
        origCircleId = json.str("orig_circle_id").orEmpty(),
        cv = cv,
        releaseDate = json.str("release_date").orEmpty(),
        purchaseDate = json.str("purchase_date").orEmpty(),
        officialPriceJpy = json.money("official_price_jpy"),
        paidJpy = json.money("paid_jpy"),
        sections = sectionsFrom(json),
        castNames = json.list("cast_names").mapNotNull { it as? String }.filter { it.isNotBlank() },
        seriesName = json.str("series_name").orEmpty(),
        seriesSource = json.str("series_source").orEmpty(),
        workType = json.str("work_type").orEmpty(),
        onSale = json["on_sale"] as? Boolean,
        // 下发到手机的瘦身副本把整张全员表换成一个数（那 1.7MB 只为取长度），母本仍是数组
        circleWorkCount = json.money("circle_work_count") ?: json.list("circle_works").size,
        seriesWorks = seriesWorksFrom(json),
        characters = charactersFrom(json),
        readBlocks = readBlocksFrom(json),
        seriesWorksVintage = json.money("series_works_vintage") ?: 0,
        genres = doujinGenreList(json, "genres"),
        customGenres = doujinGenreList(json, "custom_genres"),
        coverUrl = json.str("cover_url").orEmpty(),
        seriesId = json.str("series_id").orEmpty().trim().uppercase(),
        seriesOverride = json.str("series_override").orEmpty().trim(),
        origProductId = json.str("orig_product_id").orEmpty().trim().uppercase(),
        origReleaseDate = json.str("orig_release_date").orEmpty().trim().take(10),
        editionIds = editionIdsFrom(json),
    )
}

/** 提取 `language_editions` 与 `translation_info` 中所有同作品跨语言 RJ 号。 */
private fun editionIdsFrom(json: Map<String, Any?>): List<String> {
    val ids = LinkedHashSet<String>()
    for (entry in json.list("language_editions")) {
        when (entry) {
            is String -> SeriesRosterCache.normalizeWorkId(entry)?.let { ids.add(it) }
            is Map<*, *> -> {
                val raw = (entry["workno"] as? String) ?: (entry["product_id"] as? String)
                SeriesRosterCache.normalizeWorkId(raw)?.let { ids.add(it) }
            }
        }
    }
    val trans = json["translation_info"] as? Map<*, *>
    if (trans != null) {
        SeriesRosterCache.normalizeWorkId(trans["original_workno"] as? String)?.let { ids.add(it) }
        SeriesRosterCache.normalizeWorkId(trans["parent_workno"] as? String)?.let { ids.add(it) }
        (trans["child_worknos"] as? List<*>)?.forEach { child ->
            SeriesRosterCache.normalizeWorkId(child as? String)?.let { ids.add(it) }
        }
    }
    return ids.toList()
}

/**
 * The model's per-character introductions. The PC already merged 简繁 spellings of one person, so
 * only blank rows and exact repeats from an older hand edit are dropped here.
 */
private fun charactersFrom(json: Map<String, Any?>): List<DoujinCharacter> =
    json
        .list("characters")
        .mapNotNull { entry ->
            val character = entry as? Map<*, *> ?: return@mapNotNull null
            val name = (character["name"] as? String).orEmpty().trim()
            if (name.isEmpty()) {
                return@mapNotNull null
            }
            val aliases =
                (character["aliases"] as? List<*>)
                    ?.filterIsInstance<String>()
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.distinctBy { personIdentityKey(it).ifEmpty { it } }
                    .orEmpty()
            DoujinCharacter(
                name = name,
                description = (character["description"] as? String).orEmpty().trim(),
                aliases = aliases,
            )
        }
        .distinctBy { normalizeCircleKey(it.name) }

/**
 * The model's reading layout: merged blocks that point back into the page's own `sections`.
 * Prefer the simplified-Chinese translation (`text_zh`) when the PC's model pass wrote one, and
 * fall back to the original `text` for records without `text_zh`.
 */
private fun readBlocksFrom(json: Map<String, Any?>): List<DoujinSection> =
    json.list("read_blocks").mapNotNull { entry ->
        val block = entry as? Map<*, *> ?: return@mapNotNull null
        val textZh = trimSectionText((block["text_zh"] as? String).orEmpty())
        val text = textZh.ifEmpty { trimSectionText((block["text"] as? String).orEmpty()) }
        if (text.isEmpty()) {
            return@mapNotNull null
        }
        DoujinSection(
            kind = DoujinSectionKind.fromLabel(block["kind"] as? String),
            heading = (block["heading"] as? String).orEmpty().trim(),
            text = text,
        )
    }

/**
 * The official series list. Only the fields a card needs survive; a record whose PC version
 * predates `series_works`/`cover_url` simply yields an empty list or a placeholder cover.
 */
private fun seriesWorksFrom(json: Map<String, Any?>): List<DoujinSeriesWork> =
    json
        .list("series_works")
        .mapNotNull { entry ->
            val work = entry as? Map<*, *> ?: return@mapNotNull null
            val productId = (work["product_id"] as? String).orEmpty().uppercase()
            if (productId.isBlank()) {
                return@mapNotNull null
            }
            DoujinSeriesWork(
                productId = productId,
                title = (work["title"] as? String).orEmpty(),
                releaseDate = (work["release_date"] as? String).orEmpty().take(10),
                coverUrl = (work["cover_url"] as? String).orEmpty(),
                editionIds =
                    (work["edition_ids"] as? List<*>)
                        ?.filterIsInstance<String>()
                        ?.mapNotNull { SeriesRosterCache.normalizeWorkId(it) }
                        ?.distinct()
                        .orEmpty(),
            )
        }
        .distinctBy { it.productId }

/**
 * The page body, block by block. A record that predates the split (`intro` only, no `sections`)
 * still produces one [DoujinSectionKind.OTHER] block, so a card never goes blank because the PC has
 * not re-fetched that work yet.
 */
private fun sectionsFrom(json: Map<String, Any?>): List<DoujinSection> {
    val blocks =
        json.list("sections").mapNotNull { entry ->
            val section = entry as? Map<*, *> ?: return@mapNotNull null
            val text = trimSectionText((section["text"] as? String).orEmpty())
            if (text.isEmpty() || section["kind"] as? String == "promo") {
                return@mapNotNull null
            }
            DoujinSection(
                kind = DoujinSectionKind.fromLabel(section["kind"] as? String),
                heading = (section["heading"] as? String).orEmpty().trim(),
                text = text,
            )
        }
    if (blocks.isNotEmpty()) {
        return blocks
    }
    val legacy =
        trimSectionText(json.str("intro").orEmpty().ifBlank { json.str("intro_s").orEmpty() })
    if (legacy.isBlank()) {
        return emptyList()
    }
    return listOf(DoujinSection(DoujinSectionKind.OTHER, "", legacy))
}

private fun Map<String, Any?>.str(key: String): String? = this[key] as? String

/** 一列分类标签：trim 掉空白与空行，其余原样（PC 抓来的顺序即页面顺序），不做内容筛选。 */
private fun doujinGenreList(json: Map<String, Any?>, key: String): List<String> =
    json.list(key).mapNotNull { it as? String }.map { it.trim() }.filter { it.isNotBlank() }

private fun Map<String, Any?>.list(key: String): List<Any?> =
    this[key] as? List<Any?> ?: emptyList()

/** Prices arrive as JSON numbers, which [NdJson] hands back as digit strings, or as absent/null. */
private fun Map<String, Any?>.money(key: String): Int? = (this[key] as? String)?.toIntOrNull()

/**
 * Render one album's metadata for the `dm` field of the library cache's album record. Compact keys
 * because every album line is re-parsed on each launch.
 */
internal fun encodeDoujinMeta(meta: DoujinMeta): String {
    val parts = ArrayList<String>(16)
    parts.add(djField("i", NdJson.quote(meta.productId)))
    if (meta.rjAliases.isNotEmpty()) {
        parts.add(
            djField(
                "ra",
                meta.rjAliases.joinToString(prefix = "[", postfix = "]") { NdJson.quote(it) },
            )
        )
    }
    parts.add(djField("t", NdJson.quote(meta.title)))
    parts.add(djField("s", NdJson.quote(meta.sellerCircle)))
    parts.add(djField("c", NdJson.quote(meta.origCircle)))
    parts.add(djField("k", NdJson.quote(meta.origCircleNormkey)))
    parts.add(djField("d", NdJson.quote(meta.origCircleId)))
    parts.add(djField("v", meta.cv.joinToString(prefix = "[", postfix = "]") { NdJson.quote(it) }))
    parts.add(djField("r", NdJson.quote(meta.releaseDate)))
    parts.add(djField("p", NdJson.quote(meta.purchaseDate)))
    if (meta.officialPriceJpy != null) {
        parts.add(djField("o", meta.officialPriceJpy.toString()))
    }
    if (meta.paidJpy != null) {
        parts.add(djField("a", meta.paidJpy.toString()))
    }
    if (meta.sections.isNotEmpty()) {
        // One line's worth of body per album, so the sections travel as [kind, heading, text]
        // triples
        // instead of repeating those key names 562 times per launch.
        parts.add(
            djField(
                "x",
                meta.sections.joinToString(prefix = "[", postfix = "]") { section ->
                    "[${NdJson.quote(section.kind.code)},${NdJson.quote(section.heading)}," +
                        NdJson.quote(section.text) +
                        "]"
                },
            )
        )
        parts.add(djField("z", SECTIONS_GENERATION.toString()))
    }
    if (meta.castNames.isNotEmpty()) {
        parts.add(
            djField(
                "g",
                meta.castNames.joinToString(prefix = "[", postfix = "]") { NdJson.quote(it) },
            )
        )
    }
    parts.add(djField("n", NdJson.quote(meta.seriesName)))
    if (meta.seriesId.isNotBlank()) {
        parts.add(djField("si", NdJson.quote(meta.seriesId)))
    }
    if (meta.seriesOverride.isNotBlank()) {
        parts.add(djField("so", NdJson.quote(meta.seriesOverride)))
    }
    if (meta.origProductId.isNotBlank()) {
        parts.add(djField("op", NdJson.quote(meta.origProductId)))
    }
    if (meta.origReleaseDate.isNotBlank()) {
        parts.add(djField("or", NdJson.quote(meta.origReleaseDate)))
    }
    if (meta.editionIds.isNotEmpty()) {
        parts.add(
            djField(
                "ed",
                meta.editionIds.joinToString(prefix = "[", postfix = "]") { NdJson.quote(it) },
            )
        )
    }
    parts.add(djField("smv", NdJson.quote(SERIES_META_VINTAGE)))
    if (meta.coverUrl.isNotBlank()) {
        parts.add(djField("cu", NdJson.quote(meta.coverUrl)))
    }
    if (meta.seriesSource.isNotBlank()) {
        // 数据新旧的戳：PC 的系列回填之后每份 dlsite.json 都带 series_source，
        // 缓存行里没有 "q" 就说明它是回填前抓的，得重取那一个文件。
        parts.add(djField("q", NdJson.quote(meta.seriesSource)))
    }
    if (meta.seriesWorks.isNotEmpty()) {
        parts.add(
            djField(
                "sw",
                meta.seriesWorks.joinToString(prefix = "[", postfix = "]") { work ->
                    val edPart =
                        if (work.editionIds.isNotEmpty()) {
                            "," +
                                work.editionIds.joinToString(prefix = "[", postfix = "]") {
                                    NdJson.quote(it)
                                }
                        } else {
                            ""
                        }
                    "[${NdJson.quote(work.productId)},${NdJson.quote(work.title)}," +
                        "${NdJson.quote(work.releaseDate)},${NdJson.quote(work.coverUrl)}$edPart]"
                },
            )
        )
    }
    if (meta.seriesWorksVintage > 0) {
        // 名册的内容版本（PC 写的 series_works_vintage）：名册换号/去重/补全时字段一个没变，
        // 只有这个数字能说明手上这份名册是哪一轮的，[isOutdatedDoujinCacheLine] 靠它判旧。
        parts.add(djField("rv", meta.seriesWorksVintage.toString()))
    }
    parts.add(djField("w", NdJson.quote(meta.workType)))
    if (meta.genres.isNotEmpty()) {
        parts.add(
            djField(
                "ge",
                meta.genres.joinToString(prefix = "[", postfix = "]") { NdJson.quote(it) },
            )
        )
    }
    if (meta.customGenres.isNotEmpty()) {
        parts.add(
            djField(
                "cg",
                meta.customGenres.joinToString(prefix = "[", postfix = "]") { NdJson.quote(it) },
            )
        )
    }
    // 分类字段的数据版本戳：第一版解析曾把 custom_genres 并进 genres 再写缓存，戳出现前的
    // 缓存行 genres 是脏的，[isOutdatedDoujinCacheLine] 据此让那些行重取一次 dlsite.json。
    parts.add(djField("gv", NdJson.quote(GENRES_VINTAGE)))
    if (meta.characters.isNotEmpty()) {
        // 人物介绍和正文一样每行都要读：键值对重复 562 次不如 [name, description] 二元组。
        parts.add(
            djField(
                "ch",
                meta.characters.joinToString(prefix = "[", postfix = "]") { character ->
                    if (character.aliases.isEmpty()) {
                        "[${NdJson.quote(character.name)},${NdJson.quote(character.description)}]"
                    } else {
                        val aliasesJson =
                            character.aliases.joinToString(prefix = "[", postfix = "]") {
                                NdJson.quote(it)
                            }
                        "[${NdJson.quote(character.name)},${NdJson.quote(character.description)},$aliasesJson]"
                    }
                },
            )
        )
    }
    if (meta.readBlocks.isNotEmpty()) {
        parts.add(
            djField(
                "rb",
                meta.readBlocks.joinToString(prefix = "[", postfix = "]") { block ->
                    "[${NdJson.quote(block.kind.code)},${NdJson.quote(block.heading)}," +
                        NdJson.quote(block.text) +
                        "]"
                },
            )
        )
    }
    if (meta.onSale != null) {
        parts.add(djField("l", if (meta.onSale == true) "1" else "0"))
    }
    // 销售状态的数据版本戳：戳出现之前的缓存行一律把翻译版写成过 "0"（已下架），而那批其实是
    // 在售。带上它，[isOutdatedDoujinCacheLine] 才只让那批老行重取一次 dlsite.json。
    // 版本号按字符串写：早先写成 JSON 数字，读回来是数值，跟常量做值比较永远不等，等于每次启动
    // 都把整库当成落后代数重取一遍。
    parts.add(djField("sv", NdJson.quote(SALE_STATUS_VINTAGE)))
    // 模型产物（人物介绍、阅读分块）的数据版本戳：与其字段是否为空无关，只标记缓存行出自
    // 会解析这两个字段的构建，[isOutdatedDoujinCacheLine] 据此让老行只重取一次 dlsite.json。
    parts.add(djField("ai", NdJson.quote(MODEL_PASS_VINTAGE)))
    parts.add(djField("m", meta.circleWorkCount.toString()))
    return parts.joinToString(prefix = "{", postfix = "}")
}

internal fun decodeDoujinMeta(value: Any?): DoujinMeta? {
    val map = value as? Map<*, *> ?: return null
    val productId = map["i"] as? String ?: return null
    if (productId.isBlank()) {
        return null
    }
    // "ra" 缺席表示这份缓存行写入时还没有别名（老构建），保持空以让 encode/decode 往返一致。
    // 写入端（parseDoujinJson）已把 productId 收进 rj_aliases，这里按原样读回即可，不重排。
    val aliases =
        (map["ra"] as? List<*>)
            ?.filterIsInstance<String>()
            ?.map { it.trim().uppercase() }
            ?.filter { it.isNotBlank() }
            ?.distinct()
    return DoujinMeta(
        productId = productId,
        rjAliases = aliases.orEmpty(),
        title = map["t"] as? String ?: "",
        sellerCircle = map["s"] as? String ?: "",
        origCircle = map["c"] as? String ?: "",
        origCircleNormkey = map["k"] as? String ?: "",
        origCircleId = map["d"] as? String ?: "",
        cv = (map["v"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
        releaseDate = map["r"] as? String ?: "",
        purchaseDate = map["p"] as? String ?: "",
        officialPriceJpy = (map["o"] as? String)?.toIntOrNull(),
        paidJpy = (map["a"] as? String)?.toIntOrNull(),
        sections = decodeSections(map["x"]),
        castNames = (map["g"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
        seriesName = map["n"] as? String ?: "",
        seriesSource = map["q"] as? String ?: "",
        workType = map["w"] as? String ?: "",
        onSale = saleStatusFrom(map["l"]),
        circleWorkCount = (map["m"] as? String)?.toIntOrNull() ?: 0,
        seriesWorks = decodeSeriesWorks(map["sw"]),
        characters = decodeCharacters(map["ch"]),
        readBlocks = decodeSections(map["rb"]),
        seriesWorksVintage = (map["rv"]?.toString())?.toIntOrNull() ?: 0,
        genres = (map["ge"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
        customGenres = (map["cg"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
        coverUrl = map["cu"] as? String ?: "",
        seriesId = (map["si"] as? String).orEmpty().trim().uppercase(),
        seriesOverride = (map["so"] as? String).orEmpty().trim(),
        origProductId = (map["op"] as? String).orEmpty().trim().uppercase(),
        origReleaseDate = (map["or"] as? String).orEmpty().trim().take(10),
        editionIds =
            (map["ed"] as? List<*>)
                ?.filterIsInstance<String>()
                ?.map { it.trim().uppercase() }
                ?.filter { it.isNotBlank() }
                ?.distinct()
                .orEmpty(),
    )
}

private fun decodeCharacters(value: Any?): List<DoujinCharacter> {
    val rows = value as? List<*> ?: return emptyList()
    return rows
        .mapNotNull { entry ->
            val row = entry as? List<*> ?: return@mapNotNull null
            val name = (row.getOrNull(0) as? String).orEmpty().trim()
            if (name.isEmpty()) {
                return@mapNotNull null
            }
            val aliases =
                (row.getOrNull(2) as? List<*>)
                    ?.filterIsInstance<String>()
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.distinctBy { personIdentityKey(it).ifEmpty { it } }
                    .orEmpty()
            DoujinCharacter(
                name = name,
                description = (row.getOrNull(1) as? String).orEmpty().trim(),
                aliases = aliases,
            )
        }
        .distinctBy { normalizeCircleKey(it.name) }
}

/** An absent or unrecognised `l` is 'the PC could not tell', which the card shows as nothing. */
private fun saleStatusFrom(value: Any?): Boolean? =
    when (value) {
        "1" -> true
        "0" -> false
        else -> null
    }

private fun decodeSeriesWorks(value: Any?): List<DoujinSeriesWork> {
    val rows = value as? List<*> ?: return emptyList()
    return rows
        .mapNotNull { entry ->
            val row = entry as? List<*> ?: return@mapNotNull null
            val productId = (row.getOrNull(0) as? String).orEmpty()
            if (productId.isBlank()) {
                return@mapNotNull null
            }
            DoujinSeriesWork(
                productId = productId,
                title = row.getOrNull(1) as? String ?: "",
                releaseDate = row.getOrNull(2) as? String ?: "",
                coverUrl = row.getOrNull(3) as? String ?: "",
                editionIds =
                    (row.getOrNull(4) as? List<*>)
                        ?.filterIsInstance<String>()
                        ?.map { it.trim().uppercase() }
                        ?.filter { it.isNotBlank() }
                        ?.distinct()
                        .orEmpty(),
            )
        }
        .distinctBy { it.productId }
}

/**
 * A cache line written before the split stored `x` as one string. That record cannot show the 人物
 * row or fold the 音轨, so it is dropped instead of rendered: the album keeps its place in the
 * library and only its `dlsite.json` is re-fetched on the next fill pass, which is not a rescan.
 */
private fun decodeSections(value: Any?): List<DoujinSection> =
    when (value) {
        is List<*> ->
            value.mapNotNull { entry ->
                val triple = entry as? List<*> ?: return@mapNotNull null
                val text = triple.getOrNull(2) as? String ?: return@mapNotNull null
                val body = trimSectionText(text)
                if (body.isBlank()) {
                    return@mapNotNull null
                }
                DoujinSection(
                    kind = DoujinSectionKind.fromLabel(triple.getOrNull(0) as? String),
                    heading = triple.getOrNull(1) as? String ?: "",
                    text = body,
                )
            }
        else -> emptyList()
    }

/**
 * True when this line cannot be rendered by this build, so the caller should re-fetch its
 * `dlsite.json`: it predates the split (`x` was one string), or it carries a [SECTIONS_GENERATION]
 * older than [MIN_READABLE_SECTIONS_GENERATION]. Only that one file is re-fetched and the song
 * records stay put, so neither case is a rescan.
 */
internal fun isStaleDoujinCacheLine(value: Any?): Boolean {
    val map = value as? Map<*, *> ?: return false
    val sections = map["x"]
    if (sections is String) {
        return true
    }
    if (sections == null) {
        return false
    }
    return (map["z"]?.toString()?.toIntOrNull() ?: 0) < MIN_READABLE_SECTIONS_GENERATION
}

/**
 * True when this line still draws but predates a PC pass whose values the phone must re-read:
 * [DoujinMeta.seriesSource] travels as `q`, the trustworthy sale status as [SALE_STATUS_VINTAGE] in
 * `sv`, the model pass' 人物介绍/阅读分块 as [MODEL_PASS_VINTAGE] in `ai`, and the 名册 content as `rv`
 * against [SERIES_ROSTER_VINTAGE]. Every `dlsite.json` published after those passes carries the
 * first two, the PC's roster vintage travels in the file itself, and this build stamps the third,
 * so a record without them or with an older generation was written before the phone could read its
 * data. The caller keeps it for rendering *and* re-fetches that one `dlsite.json`, replacing the
 * cached record only when the fetch returns one — which is why this can't use the build-numbered
 * `z`: any whole-cache rewrite re-stamps old records as current and the data vintage disappears.
 */
internal fun isOutdatedDoujinCacheLine(value: Any?): Boolean {
    val map = value as? Map<*, *> ?: return false
    // `ai` 在旧构建里写成了数字，数值和字符串直接比较永远不等；统一按文本比，
    // 免得整库每启动一次都被判成落后代数。
    // 名册只有「这一步判过系列归属」的作品才有：q 为空或 none 的部没有名册可言，
    // 要求它们带 rv 只会让每次冷启动都白问一遍。
    val seriesSource = map["q"]?.toString().orEmpty()
    val rosterOutdated =
        seriesSource.isNotEmpty() &&
            seriesSource != "none" &&
            (map["rv"]?.toString()?.toIntOrNull() ?: 0) < SERIES_ROSTER_VINTAGE
    return map["q"] == null ||
        map["sv"] == null ||
        map["ai"]?.toString() != MODEL_PASS_VINTAGE ||
        // 分类拆分前的缓存行 genres 是合并版（混着 custom_genres），重取一次拿到干净官方分类；
        // GENRES_VINTAGE=2 学会了从作品页/日文原作回填空 genres，旧戳 1 的行也要重取一次（值比较，
        // 与 ai 一致——只判 null 会让 bump 永远不生效）。
        map["gv"]?.toString() != GENRES_VINTAGE ||
        map["smv"]?.toString() != SERIES_META_VINTAGE ||
        rosterOutdated
}

private fun djField(name: String, rawValue: String): String = NdJson.quote(name) + ":" + rawValue
