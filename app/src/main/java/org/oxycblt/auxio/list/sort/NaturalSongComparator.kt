/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NaturalSongComparator.kt is part of Auxio.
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
 
package org.oxycblt.auxio.list.sort

import java.net.URLDecoder
import org.oxycblt.auxio.webdav.WebDavDiscOverrideManager
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

object NaturalSongComparator {
    // 音轨号前缀：数字后跟任意非数字或结尾都算，"Track3(R18)" 这种括号紧跟数字的也要认，否则漏判落到末尾。
    private val PREFIX_TRACK_REGEX =
        Regex("""^(?:Tr\.?|Track|特典|CD\d*[-_]?)?\s*(\d+)(?:[^0-9]|$)""", RegexOption.IGNORE_CASE)

    fun extractNaturalTrackIndex(song: Song): Int {
        // 0. 用户手动纠偏的音轨号最高优先：专辑页显示号、专辑排序、播放队列顺序统一从这里取值。
        WebDavDiscOverrideManager.getTrackOverride(song.album.uid, song.uid)?.let {
            return it
        }

        // 1. 若音频内嵌有效且大于 1 的音轨号，优先采用
        val explicitTrack = song.track
        if (explicitTrack != null && explicitTrack > 1) {
            return explicitTrack
        }

        // 2. 提取真实文件名（必须做 URL 解码）
        val rawUri = runCatching { song.uri.toString() }.getOrDefault("")
        val decodedUri = runCatching { URLDecoder.decode(rawUri, "UTF-8") }.getOrDefault(rawUri)
        val fileName = decodedUri.substringAfterLast('/').substringBeforeLast('.')

        val fileMatch = PREFIX_TRACK_REGEX.find(fileName)
        if (fileMatch != null) {
            val num = fileMatch.groupValues[1].toIntOrNull()
            if (num != null) return num
        }

        // 3. 提取曲目标题
        val rawTitle = (song.name as? Name.Known)?.raw ?: ""
        val titleMatch = PREFIX_TRACK_REGEX.find(rawTitle)
        if (titleMatch != null) {
            val num = titleMatch.groupValues[1].toIntOrNull()
            if (num != null) return num
        }

        // 兜底返回原生 track 或极大值，保证提取出数字的曲目永远排在前面
        return explicitTrack ?: 9999
    }

    val COMPARATOR: Comparator<Song> = Comparator { s1, s2 ->
        val idx1 = extractNaturalTrackIndex(s1)
        val idx2 = extractNaturalTrackIndex(s2)
        if (idx1 != idx2) {
            idx1.compareTo(idx2)
        } else {
            // 序号相同或无序号时，按自然文件名字典序排序
            val n1 =
                runCatching { URLDecoder.decode(s1.uri.toString(), "UTF-8") }
                    .getOrDefault(s1.name.toString())
            val n2 =
                runCatching { URLDecoder.decode(s2.uri.toString(), "UTF-8") }
                    .getOrDefault(s2.name.toString())
            n1.compareTo(n2, ignoreCase = true)
        }
    }
}
