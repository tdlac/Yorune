/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SortBasisTest.kt is part of Auxio.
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

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.formatArtistDuration
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Name

/**
 * Covers what each [Sort.Mode] echoes onto a row's subtitle: the value, the ` · ` append, and the
 * two ways a value must stay off the line (a badge that already shows it, the line already showing
 * it).
 */
class SortBasisTest {
    /** Strings are stubbed to the zh forms the fork shows, so the assertions read like the UI. */
    private val context =
        mockk<Context> {
            every { getString(any(), *anyVararg()) } answers
                {
                    // mockk hands a Java vararg method's arguments as one array element, not
                    // separate ones
                    val rest =
                        args
                            .drop(1)
                            .flatMap { if (it is Array<*>) it.toList() else listOf(it) }
                            .joinToString(",")
                    when (firstArg<Int>()) {
                        R.string.desc_track_number -> "第${rest}首"
                        R.string.fmt_number -> rest
                        else -> "res(${firstArg<Int>()}:$rest)"
                    }
                }
            every { resources } returns
                mockk {
                    every { getQuantityString(any(), any(), *anyVararg()) } answers
                        {
                            "${secondArg<Int>()}首"
                        }
                }
        }

    private fun name(text: String) = mockk<Name.Known> { every { raw } returns text }

    private fun artist(text: String) =
        mockk<Artist> {
            every { name } returns name(text)
            every { songs } returns emptyList()
            every { durationMs } returns null
        }

    /** A record with only the date filled in: the rest of the fields play no part here. */
    private fun doujinMeta(releaseDate: String) =
        DoujinMeta(
            productId = "RJ00000001",
            title = "",
            sellerCircle = "",
            origCircle = "",
            origCircleNormkey = "",
            origCircleId = "",
            cv = emptyList(),
            releaseDate = releaseDate,
            purchaseDate = "",
            officialPriceJpy = null,
            paidJpy = null,
            sections = emptyList(),
            castNames = emptyList(),
            seriesName = "",
            workType = "",
            onSale = false,
            circleWorkCount = 0,
        )

    private fun album(
        songCount: Int = 15,
        durationMs: Long = 0L,
        addedMs: Long = 0L,
        artists: List<String> = listOf("社团A"),
        tagDate: Date? = null,
        releaseFromRecord: String? = null,
    ) =
        mockk<WebDavAlbum> {
            every { songs } returns List(songCount) { mockk<Song>() }
            every { this@mockk.durationMs } returns durationMs
            every { this@mockk.addedMs } returns addedMs
            every { this@mockk.artists } returns artists.map { artist(it) }
            every { dates } returns tagDate?.let { Date.Range(it, it) }
            every { this@mockk.doujinMeta } returns releaseFromRecord?.let { doujinMeta(it) }
        }

    @Test
    fun albumLine_appendsCountAndLeavesCircleNameFirst() {
        val line = SortBasis.albumLine(context, album(), Sort.Mode.ByCount, "社团A")

        // 追加，不替换：社团名仍在最前，依据挂在最后
        assertEquals("社团A · 15首", line)
    }

    @Test
    fun albumLine_skipsCountWhenBadgeAlreadyShowsIt() {
        val line =
            SortBasis.albumLine(
                context,
                album(),
                Sort.Mode.ByCount,
                "社团A",
                SortBasis.Shown.SongCount,
            )

        assertEquals("社团A", line)
    }

    @Test
    fun albumLine_usesStoreReleaseDateWithDayPrecision() {
        val line =
            SortBasis.albumLine(
                context,
                album(releaseFromRecord = "2024/3/5", tagDate = Date.from(2019)),
                Sort.Mode.ByDate,
                "社团A",
            )

        // 素材库的 dlsite.json 带日，标签只剩年：带日的那份说了算。日期不带前缀，卡面才放得下
        assertEquals("社团A · 2024/03/05", line)
    }

    @Test
    fun albumLine_fallsBackToTagYearWhenRecordHasNoDate() {
        val line =
            SortBasis.albumLine(context, album(tagDate = Date.from(2024)), Sort.Mode.ByDate, "社团A")

        assertEquals("社团A · 2024", line)
    }

    @Test
    fun albumLine_dateAddedIsDayPrecise() {
        val line =
            SortBasis.albumLine(
                context,
                album(addedMs = 1700000000000L),
                Sort.Mode.ByDateAdded,
                "社团A",
            )

        assertTrue(Regex("· \\d{4}/\\d{2}/\\d{2}$").containsMatchIn(line))
    }

    @Test
    fun albumLine_skipsValuesTheCardAlreadyHasSlotsFor() {
        val subject = album(releaseFromRecord = "2024/3/5", artists = listOf("CV甲", "CV乙"))

        // 角标显示过日期、第三行显示过 CV，第二行就只留社团名
        val withBadges =
            SortBasis.albumLine(
                context,
                subject,
                Sort.Mode.ByDate,
                "社团A",
                SortBasis.Shown.Date,
                SortBasis.Shown.ArtistNames,
            )
        assertEquals("社团A", withBadges)

        val byArtist =
            SortBasis.albumLine(
                context,
                subject,
                Sort.Mode.ByArtist,
                "社团A",
                SortBasis.Shown.ArtistNames,
            )
        assertEquals("社团A", byArtist)

        // 宽网格把 CV 行收掉时，依据回到文本行顶上
        val withoutCvLine = SortBasis.albumLine(context, subject, Sort.Mode.ByArtist, "社团A")
        assertEquals("社团A · CV甲 / CV乙", withoutCvLine)
    }

    @Test
    fun displayDate_passesThroughWhatIsNotADate() {
        assertEquals("2024/03/05", SortBasis.displayDate("2024-03-05"))
        assertEquals("2024", SortBasis.displayDate("2024"))
        assertNull(SortBasis.displayDate(null))
        // 标签里的年份区间不是 ISO 日期，连字符不能被当成日期分隔符改掉
        assertEquals("2019 - 2024", SortBasis.displayDate("2019 - 2024"))
    }

    @Test
    fun storeDate_keepsNotesAndBlanksAsWritten() {
        // 卡片与相关作品行都走这条：认得出才改形，认不出原样留着
        assertEquals("2024/03/05", SortBasis.displayStoreDate("2024年3月5日"))
        assertEquals("2024/03/05", SortBasis.displayStoreDate("2024-03-05"))
        assertEquals("", SortBasis.displayStoreDate(""))
        assertEquals("未定", SortBasis.displayStoreDate("未定"))
        assertEquals("", SortBasis.displayStoreDate(null))
    }

    @Test
    fun albumLine_nameSortEchoesNothing() {
        assertEquals("社团A", SortBasis.albumLine(context, album(), Sort.Mode.ByName, "社团A"))
    }

    @Test
    fun albumLine_skipsValueTheLineAlreadyCarries() {
        val subject = album(durationMs = 3 * 3600 * 1000L)
        val composed = "社团A · ${formatArtistDuration(3 * 3600 * 1000L)}"

        val line = SortBasis.albumLine(context, subject, Sort.Mode.ByDuration, composed)

        assertEquals(composed, line)
    }

    @Test
    fun artistLine_appendsDurationToTheCountsLine() {
        val subject =
            mockk<Artist> {
                every { songs } returns List(4) { mockk<Song>() }
                every { durationMs } returns 90 * 60 * 1000L
            }

        val line = SortBasis.artistLine(context, subject, Sort.Mode.ByDuration, "3张专辑")

        assertEquals("3张专辑 · 1h 30min", line)
    }

    @Test
    fun emptyLine_carriesTheValueAlone() {
        val line = SortBasis.albumLine(context, album(songCount = 7), Sort.Mode.ByCount, "")

        assertEquals("7首", line)
    }

    @Test
    fun normalizeIsoDate_keepsThePrecisionTheStringActuallyCarries() {
        assertEquals("2024-03-05", SortBasis.normalizeIsoDate("2024-03-05"))
        assertEquals("2024-03-05", SortBasis.normalizeIsoDate("2024-3-5"))
        assertEquals("2024-03-15", SortBasis.normalizeIsoDate("2024年3月15日"))
        assertEquals("2024-03-05", SortBasis.normalizeIsoDate("20240305"))
        assertEquals("2024-03-05", SortBasis.normalizeIsoDate("2024-03-05T12:30:00"))
        assertEquals("2024-03", SortBasis.normalizeIsoDate("2024-03"))
        assertEquals("2024-03", SortBasis.normalizeIsoDate("202403"))
        assertEquals("2024", SortBasis.normalizeIsoDate("2024"))
    }

    @Test
    fun normalizeIsoDate_rejectsWhatIsNotADate() {
        assertNull(SortBasis.normalizeIsoDate(null))
        assertNull(SortBasis.normalizeIsoDate("  "))
        assertNull(SortBasis.normalizeIsoDate("未定"))
        // 月日越界的串不能当成真日期混进排序与显示
        assertNull(SortBasis.normalizeIsoDate("2024-13-01"))
        assertNull(SortBasis.normalizeIsoDate("2024-03-32"))
    }
}
