/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ArtistNormalizer.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav

import java.util.concurrent.ConcurrentHashMap

/** 声优繁简/异体字规范化映射器。 解决同人音声场景下声优简繁体、日文异体字导致的分类割裂问题（如 六条银 vs 六条銀）。 */
object ArtistNormalizer {

    // 预置静态映射字典（支持动态扩展）
    private val canonicalMap =
        ConcurrentHashMap<String, String>().apply {
            // 用户明确指定与常见音声声优映射
            put("六条银", "六条銀")
            put("恋津田莲也", "恋津田蓮也")
            put("河村真人", "河村眞人")
            put("三桥渡", "三橋渡")
            put("冬之熊", "冬ノ熊")
            put("茶介", "茶介")
            put("刺草ネトル", "刺草ネトル")
            put("土门热", "土門熱")
            put("佐和真中", "佐和真中")
            put("四ツ谷サイダー", "四ツ谷サイダー")
            put("须贺纪哉", "須賀紀哉")
            put("深川绿", "深川緑")
            put("魁皇乐", "魁皇楽")
            put("切木Lee", "切木Lee")
            put("昼间真昼", "昼間真昼")
            put("皇帝", "皇帝")
            put("舌纯", "舌純")
            put("紫原遥", "紫原遥")
            put("犬神帝", "犬神帝")
            put("黄金原胜马", "黄金原勝馬")
            put("汤町驱", "湯町駆")
            put("青梅ゆっけ", "青梅ゆっけ")
            put("真野大", "真野大")
            put("西野真人", "西野真人")
            put("テトラポット登", "テトラポット登")
            put("黑井勇", "黒井勇")
            put("黒井勇", "黒井勇")
            put("井伊筋肉", "井伊筋肉")
            put("切木李", "切木Lee")
            put("二回战中", "二回戦中")
            put("二回戦中", "二回戦中")
        }

    // 常用异体字/繁简字级逐字替换映射表
    private val charReplacements =
        mapOf(
            '战' to '戦',
            '银' to '銀',
            '莲' to '蓮',
            '桥' to '橋',
            '热' to '熱',
            '纪' to '紀',
            '绿' to '緑',
            '乐' to '楽',
            '胜' to '勝',
            '马' to '馬',
            '驱' to '駆',
            '泽' to '澤',
            '门' to '門',
            '仓' to '倉',
            '岛' to '島',
            '广' to '廣',
            '叶' to '葉',
            '龙' to '龍',
            '纯' to '純',
            '黑' to '黒',
            '冈' to '岡',
            '滨' to '濱',
            '绘' to '絵',
            '风' to '風',
            '鸟' to '鳥',
            '飞' to '飛',
        )

    /** 动态注册或扩充声优映射关系，方便后续维护。 */
    fun registerMapping(alias: String, canonical: String) {
        if (alias.isNotBlank() && canonical.isNotBlank()) {
            canonicalMap[alias.trim()] = canonical.trim()
        }
    }

    /**
     * 将输入的声优名称进行规范化处理：
     * 1. 优先词典精确匹配；
     * 2. 逐字应用常见繁简/异体字规范化；
     * 3. 再次在词典中检索。
     */
    fun normalize(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val trimmed = name.trim()

        // 1. 查静态字典
        canonicalMap[trimmed]?.let {
            return it
        }

        // 2. 逐字异体字替换
        val sb = StringBuilder(trimmed.length)
        var changed = false
        for (ch in trimmed) {
            val rep = charReplacements[ch]
            if (rep != null) {
                sb.append(rep)
                changed = true
            } else {
                sb.append(ch)
            }
        }
        val charNormalized = if (changed) sb.toString() else trimmed

        // 3. 替换后二次检索字典
        return canonicalMap[charNormalized] ?: charNormalized
    }
}
