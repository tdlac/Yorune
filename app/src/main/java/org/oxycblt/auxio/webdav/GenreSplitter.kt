/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * GenreSplitter.kt is part of Auxio.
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

/**
 * 负责解析与拆分多值流派（Genre）标签。 分隔符：分号 (; ；)、顿号 (、)、逗号 (, ，)、反斜杠，以及空白。
 *
 * 斜杠不是分隔符：DLsite 官方分类把同义词写进同一个标签名（「内射/中出」「颓废/背德」）， 音频标签里的 `; ` 串同样来自这套分类。切开会把一张卡拆成两张假流派。
 *
 * 空白是分隔符的另一半：作品页分类格没有 `<a>` 链接时，整格会被当成一条存进 `ge`（中文页用 U+0020 拼接，日文原作页见过 U+3000，所以 `\p{Zs}` 也要算）。真库里
 * 70 张这种合并串，把它们按 空白拆出的 517 个要素里 515 个逐字命中其它专辑的官方原子标签；反过来，官方原子标签（排除
 * 这些合并串本身）没有一个含空白——所以拆空白是逐字还原，不会拆坏任何真标签。
 */
object GenreSplitter {
    private val SPLIT_REGEX = Regex("""[、，；,;\\\s\p{Zs}]+""")

    /** 切分是纯函数，但聚合阶段每首要调两遍，而全库只有几百个不同的流派串；上限只是兜底。 */
    private const val MEMO_LIMIT = 20000

    private val memoized = ConcurrentHashMap<String, List<String>>()

    fun split(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()

        memoized[raw]?.let {
            return it
        }
        val result = raw.split(SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (memoized.size < MEMO_LIMIT) {
            memoized[raw] = result
        }
        return result
    }
}
