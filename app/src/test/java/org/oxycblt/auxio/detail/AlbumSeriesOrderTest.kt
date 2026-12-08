/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumSeriesOrderTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail

import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumSeriesOrderTest {
    @Test
    fun readsTheNumberThePageGivesTheWork() {
        assertEquals(0, seriesOrdinal("【简体中文版】【理性崩溃◆淫魔教育】Case.0「今后你要…」"))
        assertEquals(10, seriesOrdinal("【理性崩壊♦がるまにラジオ】 Case.10「銀子の取り合い」"))
        assertEquals(10, seriesOrdinal("【简体中文版】Monochrome \"SEX\" NO'10"))
        assertEquals(2, seriesOrdinal("【简体中文版】某系列 Vol.2 ～続き～"))
        assertEquals(3, seriesOrdinal("某系列 第3話「…」"))
        assertEquals(Int.MAX_VALUE, seriesOrdinal("濃蜜ささやきセックス～テストが終わったご褒美に～"))
    }

    @Test
    fun secondPartSortsAfterTheFirstEvenWhenItRestartsNumbering() {
        val titles =
            listOf(
                "【理性崩壊♦淫魔教育Ⅱ】Case.1",
                "【理性崩壊♦淫魔教育】Case.5",
                "【理性崩壊♦淫魔教育Ⅱ】Case.8",
                "【理性崩壊♦淫魔教育】Case.0",
            )
        val sorted = titles.sortedBy { seriesOrderKey(it, "") }
        assertEquals(
            listOf(
                "【理性崩壊♦淫魔教育】Case.0",
                "【理性崩壊♦淫魔教育】Case.5",
                "【理性崩壊♦淫魔教育Ⅱ】Case.1",
                "【理性崩壊♦淫魔教育Ⅱ】Case.8",
            ),
            sorted,
        )
    }

    @Test
    fun translatedEditionDatesDoNotDecideTheOrder() {
        val shelf =
            listOf("Case.2" to "2024-10-18", "Case.0" to "2024-10-22", "Case.4" to "2024-11-17")
                .sortedBy { seriesOrderKey(it.first, it.second) }
        assertEquals(listOf("Case.0", "Case.2", "Case.4"), shelf.map { it.first })
    }
}
