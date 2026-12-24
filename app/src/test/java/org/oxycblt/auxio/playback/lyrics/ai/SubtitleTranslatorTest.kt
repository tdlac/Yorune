/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleTranslatorTest.kt is part of Auxio.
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

import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.lyricToSrtText

class SubtitleTranslatorTest {

    private val settings: SubtitleAiSettings = mockk(relaxed = true)
    private val translator = SubtitleTranslator(settings)

    @Suppress("UNCHECKED_CAST")
    private fun <T> callPrivate(name: String, vararg args: Any?): T {
        val method =
            SubtitleTranslator::class.java.declaredMethods.firstOrNull { it.name == name }
                ?: error("Missing private method: $name")
        method.isAccessible = true
        return method.invoke(translator, *args) as T
    }

    private fun thrownByClassify(code: Int, body: String): Throwable? =
        runCatching { callPrivate<Unit>("classifyAndThrow", code, body) }
            .exceptionOrNull()
            ?.let { it.cause ?: it }

    @Test
    fun normalizeBaseUrl_trimsSlashesAndStripsChatCompletionsCaseInsensitively() {
        assertEquals(
            "https://api.example.com/v1",
            translator.normalizeBaseUrl("  https://api.example.com/v1///  "),
        )
        assertEquals(
            "https://api.example.com/v1",
            translator.normalizeBaseUrl("https://api.example.com/v1/Chat/Completions/"),
        )
        assertEquals(
            "https://api.example.com/v1",
            translator.normalizeBaseUrl("https://api.example.com/v1/chat/completions"),
        )
    }

    @Test
    fun normalizeBaseUrl_handlesBlankAndInvalidUrls() {
        assertEquals("", translator.normalizeBaseUrl(""))
        assertEquals("", translator.normalizeBaseUrl("   /  "))

        val invalid = runCatching { translator.normalizeBaseUrl("api.example.com/v1") }
        assertTrue(invalid.isFailure)
        assertTrue(invalid.exceptionOrNull() is TranslateFatalException)
        assertTrue(invalid.exceptionOrNull().orEmptyMessage().contains("格式无效"))

        val ftp = runCatching { translator.normalizeBaseUrl("ftp://api.example.com/v1") }
        assertTrue(ftp.exceptionOrNull() is TranslateFatalException)

        assertEquals(
            "https://api.example.com/v1",
            translator.normalizeBaseUrl("https://api.example.com/v1"),
        )
    }

    @Test
    fun normalizeBaseUrl_allowsHttpOnlyForPrivateOrLocalHosts() {
        assertEquals(
            "http://10.0.0.5:11434/v1",
            translator.normalizeBaseUrl("http://10.0.0.5:11434/v1/"),
        )
        assertEquals(
            "http://[::1]:8080/v1",
            translator.normalizeBaseUrl("http://[::1]:8080/v1"),
        )
        assertEquals(
            "http://nas.local:8080/v1",
            translator.normalizeBaseUrl("http://nas.local:8080/v1"),
        )
        assertEquals(
            "http://LOCALHOST:8080/v1",
            translator.normalizeBaseUrl("http://LOCALHOST:8080/v1"),
        )

        val publicHttp = runCatching { translator.normalizeBaseUrl("http://api.example.com/v1") }
        assertTrue(publicHttp.exceptionOrNull() is TranslateFatalException)
        assertTrue(publicHttp.exceptionOrNull().orEmptyMessage().contains("HTTPS"))
    }

    @Test
    fun isPrivateOrLocalHost_recognizesPrivateRangesAndLocalhostForms() {
        val privateHosts =
            listOf(
                "localhost",
                "LOCALHOST",
                "127.0.0.1",
                "::1",
                "[::1]",
                "nas.local",
                "10.0.0.1",
                "10.255.255.254",
                "192.168.0.1",
                "192.168.1.100",
                "172.16.0.1",
                "172.31.255.255",
            )
        for (host in privateHosts) {
            assertTrue("应识别为内网/本机：$host", translator.isPrivateOrLocalHost(host))
        }
    }

    @Test
    fun isPrivateOrLocalHost_rejectsPublicAndMalformedHosts() {
        val publicOrInvalid =
            listOf(
                "8.8.8.8",
                "172.15.0.1",
                "172.32.0.1",
                "192.169.1.1",
                "11.0.0.1",
                "10.999.0.1",
                "10.-1.0.1",
                "10.1.2",
                "10.1.2.3.4",
                "127.0.0.999",
                "example.com",
                "abc",
                "",
            )
        for (host in publicOrInvalid) {
            assertTrue("不应误判为内网：$host", !translator.isPrivateOrLocalHost(host))
        }
    }

    @Test
    fun buildBatches_splitsByLineAndCharLimitsWithoutDroppingLines() {
        val shortLines = List(50) { LyricLine(it * 1000L, "a".repeat(10)) }
        val shortBatches: List<IntRange> = callPrivate("buildBatches", shortLines)
        assertEquals(listOf(0 until 45, 45 until 50), shortBatches)
        assertEquals(shortLines.indices.toList(), shortBatches.flatMap { it.toList() })

        val longLines = List(4) { LyricLine(it * 1000L, "b".repeat(500)) }
        val charBatches: List<IntRange> = callPrivate("buildBatches", longLines)
        assertEquals(listOf(0 until 2, 2 until 4), charBatches)

        val oversized = listOf(LyricLine(0L, "c".repeat(2000)), LyricLine(1000L, "短句"))
        val oversizedBatches: List<IntRange> = callPrivate("buildBatches", oversized)
        assertEquals(listOf(0 until 1, 1 until 2), oversizedBatches)

        val emptyBatches: List<IntRange> = callPrivate("buildBatches", emptyList<LyricLine>())
        assertTrue(emptyBatches.isEmpty())
    }

    @Test
    fun buildBatchUserPrompt_includesTrimmedContextAndOneBasedTargets() {
        val lines = List(10) { LyricLine(it * 1000L, "L$it") }
        val prompt: String =
            callPrivate("buildBatchUserPrompt", lines, 4, 6, "  角色A，温柔  ")

        assertEquals(
            "【作品参考信息（仅供理解人设与听写纠错，切勿输出）】\n" +
                "角色A，温柔\n\n" +
                "【只读上文参考（切勿输出）】\n" +
                "L0\nL1\nL2\nL3\n\n" +
                "【待翻译台词（请逐行按 `行号|简体中文译文` 输出）】\n" +
                "5|L4\n6|L5\n\n" +
                "【只读下文参考（切勿输出）】\n" +
                "L6\nL7\nL8\nL9\n",
            prompt,
        )
    }

    @Test
    fun buildBatchUserPrompt_omitsContextHeadersWhenNoNeighborsOrWorkContext() {
        val lines = listOf(LyricLine(0L, "  A  "), LyricLine(1000L, "B"), LyricLine(2000L, "C"))
        val prompt: String = callPrivate("buildBatchUserPrompt", lines, 0, 3, "   ")

        assertEquals(
            "【待翻译台词（请逐行按 `行号|简体中文译文` 输出）】\n" +
                "1|A\n2|B\n3|C\n",
            prompt,
        )
    }

    @Test
    fun buildRepairPrompt_listsOnlyMissingOneBasedLineNumbers() {
        val lines = listOf("A", "B", "C", "D").mapIndexed { i, t -> LyricLine(i * 1000L, " $t ") }
        val prompt: String = callPrivate("buildRepairPrompt", lines, listOf(1, 3), " 角色设定 ")

        assertEquals(
            "【作品参考信息（仅供理解，切勿输出）】\n" +
                "角色设定\n\n" +
                "【请补全以下缺失行号的简体中文翻译，严格按 `行号|译文` 输出】\n" +
                "2|B\n4|D\n",
            prompt,
        )

        val noContext: String = callPrivate("buildRepairPrompt", lines, listOf(0), null)
        assertEquals(
            "【请补全以下缺失行号的简体中文翻译，严格按 `行号|译文` 输出】\n" +
                "1|A\n",
            noContext,
        )
    }

    @Test
    fun parseIndexedOutput_normalizesSeparatorsFencesAndKeepsLastDuplicate() {
        val raw =
            "```text\r\n" +
                "1|  你好  \r\n" +
                "2｜世界\r" +
                "  3 | 第三行\n" +
                "```\n" +
                "junk line\n" +
                "5|重复第一行\n" +
                "5|重复第二行"

        val parsed: Map<Int, String> = callPrivate("parseIndexedOutput", raw, 1, 5)
        assertEquals(
            linkedMapOf(1 to "你好", 2 to "世界", 3 to "第三行", 5 to "重复第二行"),
            parsed,
        )
    }

    @Test
    fun parseIndexedOutput_ignoresBlankOutOfRangeAndMalformedLines() {
        val empty: Map<Int, String> = callPrivate("parseIndexedOutput", "\r\n  \r\n```\r\n", 2, 2)
        assertTrue(empty.isEmpty())

        val raw = "1|一\r\n4|   \r\n0|下界\r\n6|上界\r\nabc|非数字\r\n2|二\r\n3|三"
        val parsed: Map<Int, String> = callPrivate("parseIndexedOutput", raw, 2, 3)
        assertEquals(linkedMapOf(2 to "二", 3 to "三"), parsed)
    }

    @Test
    fun classifyAndThrow_distinguishesFatalErrorsFromRetryableIoErrors() {
        val fatalCases =
            listOf(
                401 to "invalid_api_key" to "认证失败",
                403 to "{\"error\":\"authentication failed\"}" to "认证失败",
                200 to "invalid api key" to "认证失败",
                451 to "blocked" to "安全审核",
                200 to "data_inspection_failed" to "安全审核",
                200 to "content_filter" to "安全审核",
                200 to "insufficient_quota" to "额度",
                200 to "余额不足" to "额度",
                400 to "model not found" to "参数或模型错误",
            )
        for ((codeAndBody, expected) in fatalCases) {
            val error = thrownByClassify(codeAndBody.first, codeAndBody.second)
            assertTrue(error is TranslateFatalException)
            assertTrue(error?.message.orEmpty().contains(expected))
        }

        for ((code, body) in listOf(408 to "timeout", 429 to "rate limit", 500 to "server error")) {
            val error = thrownByClassify(code, body)
            assertTrue(error is IOException)
            assertTrue(error !is TranslateFatalException)
        }
    }

    @Test
    fun translateToSrt_rejectsMissingConfigEmptySourceAndEarlyCancellation() {
        val noConfig =
            runCatching {
                runBlocking {
                    translator.translateToSrt(
                        source = Lyric(listOf(LyricLine(0L, "hello"))),
                        workContext = null,
                        onProgress = { _, _, _ -> Unit },
                        checkCancelled = { false },
                    )
                }
            }.exceptionOrNull()
        assertTrue(noConfig is TranslateFatalException)
        assertTrue(noConfig?.message.orEmpty().contains("尚未配置"))

        every { settings.translateBaseUrl } returns "https://api.example.com/v1"
        every { settings.translateApiKey } returns "sk-test"
        every { settings.translateModel } returns "test-model"

        val emptySource =
            runCatching {
                runBlocking {
                    translator.translateToSrt(
                        source = Lyric(emptyList()),
                        workContext = null,
                        onProgress = { _, _, _ -> Unit },
                        checkCancelled = { false },
                    )
                }
            }.exceptionOrNull()
        assertTrue(emptySource is TranslateFatalException)
        assertTrue(emptySource?.message.orEmpty().contains("原字幕内容为空"))

        val cancelled =
            runCatching {
                runBlocking {
                    translator.translateToSrt(
                        source = Lyric(listOf(LyricLine(0L, "hello"))),
                        workContext = null,
                        onProgress = { _, _, _ -> fail("提前取消时不应触发进度回调") },
                        checkCancelled = { true },
                    )
                }
            }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }

    @Test
    fun lyricToSrtText_restoresTranslatedLinesWithMonotonicTimestamps() {
        val lyric =
            Lyric(
                listOf(
                    LyricLine(timeMs = 1_000L, text = "  第一句  "),
                    LyricLine(timeMs = 3_000L, text = "第二句"),
                    LyricLine(timeMs = 6_500L, text = "第三句"),
                )
            )
        assertEquals(
            "1\n00:00:01,000 --> 00:00:02,990\n第一句\n\n" +
                "2\n00:00:03,000 --> 00:00:06,490\n第二句\n\n" +
                "3\n00:00:06,500 --> 00:00:10,500\n第三句\n\n",
            lyricToSrtText(lyric),
        )
        assertEquals("", lyricToSrtText(Lyric(emptyList())))
    }
}

private fun Throwable?.orEmptyMessage(): String {
    assertNotNull(this)
    return this?.message.orEmpty()
}
