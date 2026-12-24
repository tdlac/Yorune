/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * TingwuClientTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ai

import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.formatSrtTimeMs
import org.oxycblt.auxio.playback.lyrics.lyricToSrtText

/**
 * 通义听悟链路的纯 JVM 单测：Cookie 白名单与解析、SRT 时间轴格式化与拼接、
 * 转写字幕行切分以及登录态短路守卫。
 *
 * 严格不触碰 `org.json.JSONObject` 真实行为（mockable android.jar 下为桩），
 * 也不触碰 OkHttp 网络调用与 Android Framework。
 */
class TingwuClientTest {

    @Test
    fun isAllowedTingwuCookieName_acceptsWhitelistAndPrefixes_rejectsInvalidNames() {
        val exactAllowed =
            listOf(
                "login_aliyunid_ticket",
                "aliyungm_t",
                "XSRF-TOKEN",
                "JSESSIONID",
                "_tb_token_",
                "cna",
            )
        val prefixAllowed =
            listOf(
                "login_aliyunid_pk_extra",
                "aliyun_session",
                "tingwu_session",
                "tw_token",
                "ssxmod_abc",
                "csrf_token",
                "CSRF_X",
            )
        exactAllowed.forEach { assertTrue("精确白名单应放行: $it", TingwuWebLoginDialog.isAllowedTingwuCookieName(it)) }
        prefixAllowed.forEach { assertTrue("前缀白名单应放行: $it", TingwuWebLoginDialog.isAllowedTingwuCookieName(it)) }

        val rejected =
            listOf(
                "",
                "billing_console_sid",
                "bad name",
                "bad=name",
                "bad;name",
                "bad\nkey",
                "a".repeat(129),
            )
        rejected.forEach { assertFalse("非法或非白名单 Cookie 名必须拒绝: $it", TingwuWebLoginDialog.isAllowedTingwuCookieName(it)) }
        assertTrue(
            "128 字符为名称长度上界",
            TingwuWebLoginDialog.isAllowedTingwuCookieName("tingwu_" + "a".repeat(121)),
        )
    }

    @Test
    fun parseManualCookies_deduplicatesByNameAndPreservesOrderAndEqualsInValue() {
        val raw =
            "  cna = first ; login_aliyunid_ticket = tk=with=equals ; cna=second ; tingwu_session =  "
        val entries = TingwuWebLoginDialog.parseManualCookies(raw)

        assertEquals(listOf("cna", "login_aliyunid_ticket", "tingwu_session"), entries.map { it.name })
        assertEquals("second", entries[0].value)
        assertEquals("tk=with=equals", entries[1].value)
        assertEquals("", entries[2].value)
        assertTrue(entries.all { it.domain == "tingwu.aliyun.com" && it.path == "/" })
    }

    @Test
    fun parseManualCookies_rejectsControlCharsMalformedPairsAndOversizedBoundary() {
        assertTrue(TingwuWebLoginDialog.parseManualCookies("").isEmpty())
        assertTrue(TingwuWebLoginDialog.parseManualCookies("   ; =value ; no_equals ;").isEmpty())
        assertTrue(TingwuWebLoginDialog.parseManualCookies("cna=abc\r\ndef").isEmpty())
        assertTrue(TingwuWebLoginDialog.parseManualCookies("cna=abc\u007Fdel").isEmpty())

        val atLimit = "cna=" + "a".repeat(16_380)
        assertEquals(16_384, atLimit.length)
        val accepted = TingwuWebLoginDialog.parseManualCookies(atLimit)
        assertEquals(1, accepted.size)
        assertEquals(16_380, accepted[0].value.length)

        val overLimit = "cna=" + "a".repeat(16_381)
        assertTrue("超过 16384 字符上限必须整体拒绝", TingwuWebLoginDialog.parseManualCookies(overLimit).isEmpty())
    }

    @Test
    fun formatSrtTimeMs_formatsTimelineAndClampsNegativeValues() {
        assertEquals("00:00:00,000", formatSrtTimeMs(0L))
        assertEquals("00:00:00,999", formatSrtTimeMs(999L))
        assertEquals("00:00:01,000", formatSrtTimeMs(1_000L))
        assertEquals("00:00:59,999", formatSrtTimeMs(59_999L))
        assertEquals("01:00:00,000", formatSrtTimeMs(3_600_000L))
        assertEquals("01:01:01,234", formatSrtTimeMs(3_661_234L))
        assertEquals("02:46:40,000", formatSrtTimeMs(10_000_000L))
        assertEquals("00:00:00,000", formatSrtTimeMs(-1L))
        assertEquals("00:00:00,000", formatSrtTimeMs(Long.MIN_VALUE))
    }

    @Test
    fun lyricToSrtText_derivesConsecutiveEndTimesAndAppendsBlankLines() {
        val lyric =
            Lyric(
                listOf(
                    LyricLine(1_000L, "こんにちは"),
                    LyricLine(4_000L, "世界"),
                    LyricLine(9_000L, "終わり"),
                )
            )

        assertEquals(
            "1\n00:00:01,000 --> 00:00:03,990\nこんにちは\n\n" +
                "2\n00:00:04,000 --> 00:00:08,990\n世界\n\n" +
                "3\n00:00:09,000 --> 00:00:13,000\n終わり\n\n",
            lyricToSrtText(lyric),
        )
    }

    @Test
    fun lyricToSrtText_handlesEmptyExplicitEndsAndNegativeTimestamps() {
        assertEquals("", lyricToSrtText(Lyric(emptyList())))

        val lyric =
            Lyric(
                listOf(
                    LyricLine(-500L, "  A  ", endTimeMs = 100L),
                    LyricLine(0L, "B", endTimeMs = -1L),
                )
            )
        assertEquals(
            "1\n00:00:00,000 --> 00:00:00,100\nA\n\n" +
                "2\n00:00:00,000 --> 00:00:04,000\nB\n\n",
            lyricToSrtText(lyric),
        )

        val backwards = Lyric(listOf(LyricLine(5_000L, "先"), LyricLine(1_000L, "後")))
        assertEquals(
            "1\n00:00:05,000 --> 00:00:08,000\n先\n\n" +
                "2\n00:00:01,000 --> 00:00:05,000\n後\n\n",
            lyricToSrtText(backwards),
        )
    }

    @Test
    fun tingwuSrtBuilder_returnsEmptyForNullAndUnsupportedResultTypes() {
        assertTrue(TingwuSrtBuilder.buildEntries(null).isEmpty())
        assertTrue(TingwuSrtBuilder.buildEntries(42).isEmpty())
        assertTrue(TingwuSrtBuilder.buildEntries(emptyList<Any>()).isEmpty())
        assertEquals("", TingwuSrtBuilder.resultToSrt(null))
        assertEquals("", TingwuSrtBuilder.resultToSrt(emptyList<Any>(), wordLevel = true))
    }

    @Test
    fun tingwuModelsAndExceptions_carryExpectedPayloads() {
        val info =
            TingwuClient.PutLinkInfo(
                transId = "T-123",
                putLink = "https://oss.example/put",
                getLink = "https://oss.example/get",
                fileSize = 4096L,
                accessKeyId = "AK",
                accessKeySecret = "SK",
                securityToken = "ST",
                endpoint = "oss-cn-hangzhou.aliyuncs.com",
                bucket = "tw-bucket",
                fileKey = "audio/01.mp3",
            )
        assertEquals("T-123", info.transId)
        assertEquals(4096L, info.fileSize)
        assertEquals("audio/01.mp3", info.fileKey)

        val entry = TingwuSrtBuilder.Entry(100L, 450L, "你好", 2, "1")
        assertEquals(100L to 450L, entry.startMs to entry.endMs)
        assertEquals("你好", entry.text)

        val stalled = TingwuStalledException("排队超时", "T-123")
        assertEquals("排队超时", stalled.message)
        assertEquals("T-123", stalled.transId)
        assertEquals("听悟登录失效", TingwuAuthExpiredException("听悟登录失效").message)
        assertEquals("无声", TingwuSilentException("无声").message)
        assertTrue(stalled is RuntimeException)
        assertTrue(TingwuAuthExpiredException("x") is RuntimeException)
        assertTrue(TingwuSilentException("y") is RuntimeException)
    }

    @Test
    fun checkAuth_returnsNotLoggedInWithoutTriggeringNetworkOrPreferences() {
        val settings = mockk<SubtitleAiSettings>(relaxed = true)
        every { settings.isTingwuLoggedIn } returns false

        val result = TingwuClient(settings).checkAuth()

        assertEquals(false to "尚未登录通义听悟", result)
        verify(exactly = 1) { settings.isTingwuLoggedIn }
        confirmVerified(settings)
    }

    @Test
    fun transcribeToSrt_rejectsLoggedOutCallerBeforeTranscoding() {
        val settings = mockk<SubtitleAiSettings>(relaxed = true)
        every { settings.isTingwuLoggedIn } returns false
        val client = TingwuClient(settings)

        val error =
            assertThrows(TingwuAuthExpiredException::class.java) {
                runBlocking {
                    client.transcribeToSrt(
                        audioFile = File("unused.mp3"),
                        displayName = "Demo",
                        parentFolderName = "Album",
                        tempDir = File("tmp"),
                        lang = "ja",
                        onStatus = {},
                        checkCancelled = { throw AssertionError("不应进入取消检查") },
                    )
                }
                Unit
            }
        assertEquals("尚未登录通义听悟，请先登录", error.message)
        verify(exactly = 1) { settings.isTingwuLoggedIn }
        confirmVerified(settings)
    }

    @Test
    fun splitLongSegmentText_breaksOnStrongPunctuationAndHandlesShortInputs() {
        assertEquals(emptyList<String>(), SubtitleSplitter.splitLongSegmentText("   "))
        assertEquals(listOf("短い文"), SubtitleSplitter.splitLongSegmentText("  短い文  "))

        val clauses =
            SubtitleSplitter.splitLongSegmentText(
                "あいうえおかきくけこ。さしすせそたちつてと。なにぬねのはひふへほ。",
                maxChars = 26,
                minChars = 8,
            )
        assertEquals(
            listOf(
                "あいうえおかきくけこ。",
                "さしすせそたちつてと。",
                "なにぬねのはひふへほ。",
            ),
            clauses,
        )
    }

    @Test
    fun splitLongSegmentText_fallsBackToWeakPunctuationNearMiddle() {
        val original = "あいうえおかきくけこさしすせそたちつてとなにぬねの、はひふへほまみむめもやゆよ"
        val parts = SubtitleSplitter.splitLongSegmentText(original, maxChars = 26, minChars = 8)

        assertEquals(2, parts.size)
        assertEquals(26, parts[0].length)
        assertTrue(parts[0].endsWith("、"))
        assertTrue(parts[1].startsWith("はひふへほ"))
        assertEquals(original, parts.joinToString(""))
    }

    @Test
    fun splitTimedEntries_skipsBlankTextAndKeepsShortDurationOverlongLines() {
        val overlong = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほ"
        val entries =
            listOf(
                SubtitleSplitter.TimedEntry(0L, 2_000L, "  \t "),
                SubtitleSplitter.TimedEntry(2_000L, 2_300L, overlong),
                SubtitleSplitter.TimedEntry(2_300L, 2_000L, overlong),
            )

        val result = SubtitleSplitter.splitTimedEntries(entries)
        assertEquals(listOf(entries[1], entries[2]), result)
    }

    @Test
    fun splitLyricToSrt_concatenatesStandardSrtAndApplyOffsetClampsToZero() {
        val lyric = Lyric(listOf(LyricLine(1_000L, "こんにちは"), LyricLine(4_000L, "世界")))
        val result = SubtitleSplitter.splitLyricToSrt(lyric)

        assertEquals(2, result.originalCount)
        assertEquals(2, result.resultCount)
        assertFalse(result.changed)
        assertEquals(
            "1\n00:00:01,000 --> 00:00:03,990\nこんにちは\n\n" +
                "2\n00:00:04,000 --> 00:00:08,500\n世界\n\n",
            result.srtText,
        )

        val shifted =
            SubtitleSplitter.applyOffset(
                Lyric(listOf(LyricLine(1_000L, "前", "before"), LyricLine(4_000L, "後", "after"))),
                -2_000L,
            )
        assertEquals(0L, shifted.lines[0].timeMs)
        assertEquals("before", shifted.lines[0].translation)
        assertEquals(2_000L, shifted.lines[1].timeMs)
        assertEquals("after", shifted.lines[1].translation)
    }
}
