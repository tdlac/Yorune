/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteRecord.kt is part of Auxio.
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

/**
 * The `dlsite.json` the phone writes back to the share: same shape as the PC's compact form, and
 * merged with the existing file the same way the PC's `write_dlsite_json` does, so a phone fetch
 * cannot silently erase what the PC's other jobs put there.
 */
internal object DlsiteRecord {

    /** 重抓时永不覆盖的键：购买信息、手填项与手改的系列归属都住在素材库文件里。 */
    private val PROTECTED_KEYS =
        listOf("purchase_date", "paid_jpy", "manual_fields", "series_override", "note")

    /**
     * 别的 job 回写的键：orig_circle* 由社团名册按目录名/staff 推导，orig_product_id / series_* 由 系列回填从日文原版继承（DLsite
     * 不给译制版挂系列，重抓一次又会拿回空值）。抓不到就沿用旧值， 否则一次重抓就把这些 job 的产物静默冲掉（orig_circle 实测丢过 562 份）。
     *
     * genres 也在名单里：DLsite 的分类挂在日文原作上，手机抓译制版时常常拿不到（API 与作品页都是
     * 空的），一抓就把云盘上已有的分类清成空数组，流派页当场少一张专辑。沿用旧值比清空好。
     */
    private val DERIVED_KEYS =
        listOf(
            "orig_circle",
            "orig_circle_normkey",
            "orig_circle_id",
            "orig_circle_source",
            "orig_product_id",
            "orig_release_date",
            "series_id",
            "series_name",
            "series_source",
            "cover_url",
            "genres",
        )

    /** PC 的重抓保险与同社团作品表：手机不读也不产，旧文件里有就原样留着，别把母本削回去。 */
    private val PC_ONLY_BLOCKS = listOf("raw_api", "circle_works")

    private val CHARACTER_KEYS =
        listOf("characters", "read_blocks", "character_recognition", "listener_pov")

    fun mergeKeepOld(
        old: Map<String, Any?>?,
        fresh: Map<String, Any?>,
        dirName: String = "",
    ): Map<String, Any?> {
        val merged = LinkedHashMap(fresh)
        // 没有旧文件也要走完整套落盘推导：目录名首括号是原社团的最高档证据，新建文件同样要当场写上，
        // 否则译制版的第一份文件会挂在翻译组名下。PC 的 write_dlsite_json 也是把缺失当成空记录。
        val existing = old.orEmpty()
        val manualFields = (existing["manual_fields"] as? List<*>).orEmpty().map { it.toString() }
        for (key in PROTECTED_KEYS) {
            merged[key] = existing[key] ?: if (key == "manual_fields") emptyList<Any?>() else ""
        }
        for (key in DERIVED_KEYS) {
            val oldValue = existing[key]
            val skipPlaceholderCircle =
                (key == "orig_circle" || key == "orig_circle_normkey") &&
                    oldValue is String &&
                    isPlaceholderCircleName(oldValue)
            if (isEmptyValue(merged[key]) && !isEmptyValue(oldValue) && !skipPlaceholderCircle) {
                merged[key] = oldValue
            }
        }
        // 清理历史脏数据：若合并后 orig_circle 仍是翻译组卖方或 unknown 占位，直接置空
        if (isPlaceholderCircleName(jsonText(merged["orig_circle"]))) {
            merged["orig_circle"] = ""
            merged["orig_circle_normkey"] = ""
            merged.remove("orig_circle_source")
        }
        for (key in PC_ONLY_BLOCKS) {
            if (!merged.containsKey(key) && existing.containsKey(key)) {
                merged[key] = existing[key]
            }
        }
        // 名册 job 已把 series_works 换成本库实际持有的版本号；手机抓回来的是日文原号，写进去就是
        // 一排灰卡，所以手机根本不产名册。series_id 变了（换号/换系列）才让旧名册失效。
        val oldRoster = existing["series_works"] as? List<*>
        if (
            existing["series_works_localized"] == true &&
                !oldRoster.isNullOrEmpty() &&
                existing["series_id"] == merged["series_id"]
        ) {
            merged["series_works"] = oldRoster
            merged["series_works_localized"] = true
            // 戳跟着名册走：沿用旧名册就必须沿用它的内容版本，否则新文件会冒充当轮名册。
            existing["series_works_vintage"]?.let { merged["series_works_vintage"] = it }
        }
        if (dirName.isNotEmpty()) {
            val (name, source) = DlsiteFetcher.origCircleOf(dirName, merged)
            if (
                name.isNotEmpty() &&
                    DlsiteFetcher.circleSourceRank(source) >
                        DlsiteFetcher.circleSourceRank(jsonText(merged["orig_circle_source"]))
            ) {
                merged["orig_circle"] = name
                merged["orig_circle_normkey"] = normalizeCircleKey(name)
                merged["orig_circle_source"] = source
            }
        }
        // 本次正文抓取为空时保留旧 intro / sections，不覆盖。判据与 Auxio 的 sectionsFrom 一致：
        // 滤掉空文本与 promo 之后还有块，才算新正文顶得上；旧文件若是瘦身态（无 intro 只有 sections），
        // 同样必须保底，否则网络抖动会静默清空 sections 与 cast_names。
        if (
            !hasUsableSection(merged["sections"]) &&
                isEmptyValue(merged["intro"]) &&
                (hasUsableSection(existing["sections"]) || !isEmptyValue(existing["intro"]))
        ) {
            if (!isEmptyValue(existing["intro"])) {
                merged["intro"] = existing["intro"]
            }
            merged["sections"] = existing["sections"] ?: emptyList<Any?>()
            merged["cast_names"] = existing["cast_names"] ?: emptyList<Any?>()
            val missing = (merged["fetch_missing_fields"] as? List<*>).orEmpty().toMutableList()
            if ("intro" !in missing) {
                missing.add("intro")
            }
            merged["fetch_missing_fields"] = missing
        }
        // rj_aliases 取新旧并集，防止历史 --remap / 301 重定向记录的旧号别名在普通重抓时丢失。
        val combinedAliases =
            ((existing["rj_aliases"] as? List<*>).orEmpty() +
                    (merged["rj_aliases"] as? List<*>).orEmpty())
                .mapNotNull { it as? String }
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
        if (combinedAliases.isNotEmpty()) {
            merged["rj_aliases"] = combinedAliases
        }
        // 独立人物识别/人工编辑的产物不属于普通重抓；空结果也必须保留以支持断点续跑。
        val characterKeys = CHARACTER_KEYS.toMutableList()
        if (castNamesProtected(existing, manualFields)) {
            characterKeys.add("cast_names")
        }
        for (key in characterKeys) {
            if (existing.containsKey(key)) {
                merged[key] = existing[key]
            } else if (key in manualFields || key == "cast_names") {
                merged.remove(key)
            }
        }
        return merged
    }

    private fun castNamesProtected(old: Map<String, Any?>, manualFields: List<String>): Boolean {
        if (manualFields.any { it in CHARACTER_KEYS || it == "cast_names" }) {
            return true
        }
        if (!(old["characters"] as? List<*>).isNullOrEmpty()) {
            return true
        }
        val recognition = old["character_recognition"]
        return recognition is Map<*, *> && recognition["status"] == "ok"
    }

    private fun hasUsableSection(value: Any?): Boolean =
        (value as? List<*>).orEmpty().any { entry ->
            val section = entry as? Map<*, *> ?: return@any false
            jsonText(section["text"]).isNotBlank() && section["kind"] != "promo"
        }

    private fun isEmptyValue(value: Any?): Boolean =
        when (value) {
            null -> true
            is String -> value.isEmpty()
            is Collection<*> -> value.isEmpty()
            is Map<*, *> -> value.isEmpty()
            else -> false
        }

    /** PC 写的是 ensure_ascii=False、indent=2；手机写同一份文件，格式跟着它，云盘对比才看得懂。 */
    fun encode(value: Any?): String {
        val sb = StringBuilder()
        write(sb, value, 0)
        return sb.toString()
    }

    private fun write(sb: StringBuilder, value: Any?, depth: Int) {
        when (value) {
            null -> sb.append("null")
            is String -> sb.append(NdJson.quote(value))
            is Boolean -> sb.append(value.toString())
            is Number -> sb.append(value.toString())
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append("{\n")
                val entries = value.entries.toList()
                for ((index, entry) in entries.withIndex()) {
                    indent(sb, depth + 1)
                    sb.append(NdJson.quote(entry.key.toString())).append(": ")
                    write(sb, entry.value, depth + 1)
                    if (index < entries.size - 1) {
                        sb.append(',')
                    }
                    sb.append('\n')
                }
                indent(sb, depth)
                sb.append('}')
            }
            is List<*> -> {
                if (value.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append("[\n")
                for ((index, entry) in value.withIndex()) {
                    indent(sb, depth + 1)
                    write(sb, entry, depth + 1)
                    if (index < value.size - 1) {
                        sb.append(',')
                    }
                    sb.append('\n')
                }
                indent(sb, depth)
                sb.append(']')
            }
            else -> sb.append(NdJson.quote(value.toString()))
        }
    }

    private fun indent(sb: StringBuilder, depth: Int) {
        repeat(depth) { sb.append("  ") }
    }
}
