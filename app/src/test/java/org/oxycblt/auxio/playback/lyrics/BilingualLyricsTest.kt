/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BilingualLyricsTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BilingualLyricsTest {

    @Test
    fun matchSidecar_findsJapaneseSrtAndChineseLrc() {
        val dirFiles =
            listOf(
                "01. おはよう.wav",
                "01. おはよう.srt",
                "01. おはよう.lrc",
                "02. おやすみ.wav",
                "02. おやすみ.srt",
                "cover.jpg",
            )
        val matched = matchSidecarLyricFiles("01. おはよう.wav", dirFiles)
        assertEquals(listOf("01. おはよう.lrc", "01. おはよう.srt"), matched.map { it.fileName })
    }

    @Test
    fun matchSidecar_supportsCompoundAndLanguageTags() {
        val dirFiles =
            listOf(
                "Track1.wav",
                "Track1.wav.srt",
                "Track1.lrc",
                "Track1.ja.vtt",
                "Track1_中文.lrc",
                "Track1(日文).srt",
                "Track1[chs].vtt",
            )
        val matched = matchSidecarLyricFiles("Track1.wav", dirFiles, maxFiles = 10)
        assertEquals(6, matched.size)
        val byName = matched.associateBy { it.fileName }
        assertTrue(byName.getValue("Track1.wav.srt").isCompoundMatch)
        assertFalse(byName.getValue("Track1.lrc").isCompoundMatch)
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("Track1.ja.vtt").languageHint)
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Track1_中文.lrc").languageHint)
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("Track1(日文).srt").languageHint)
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Track1[chs].vtt").languageHint)
    }

    @Test
    fun matchSidecar_avoidsPrefixCollisions() {
        val dirFiles =
            listOf(
                "Track 1.wav",
                "Track 1.srt",
                "Track 10.lrc",
                "Track 1 bonus.srt",
                "Track 1_unknownTag.lrc",
            )
        val matched = matchSidecarLyricFiles("Track 1.wav", dirFiles)
        assertEquals(listOf("Track 1.srt"), matched.map { it.fileName })
    }

    @Test
    fun detectLanguage_distinguishesJapaneseChineseAndEnglish() {
        val jaLines =
            listOf(
                LyricLine(1000L, "おはようございます、今日はいい天気ですね"),
                LyricLine(3000L, "ゆっくり休んでください"),
            )
        val zhLines =
            listOf(
                LyricLine(1000L, "早上好，今天天气真不错呢"),
                LyricLine(3000L, "请好好休息一下吧"),
            )
        val enLines =
            listOf(
                LyricLine(1000L, "Good morning, the weather is lovely today"),
                LyricLine(3000L, "Please take a good rest now"),
            )

        assertEquals(LyricLanguage.JAPANESE, LyricLanguageDetector.detect(LyricLanguage.UNKNOWN, jaLines))
        assertEquals(LyricLanguage.CHINESE, LyricLanguageDetector.detect(LyricLanguage.UNKNOWN, zhLines))
        assertEquals(LyricLanguage.ENGLISH, LyricLanguageDetector.detect(LyricLanguage.UNKNOWN, enLines))
        assertEquals(LyricLanguage.CHINESE, LyricLanguageDetector.detect(LyricLanguage.CHINESE, jaLines))
    }

    @Test
    fun decodeBytes_handlesUtf8BomUtf16LeShiftJisAndGb18030() {
        val jaText = "おはようございます"
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            jaText.toByteArray(StandardCharsets.UTF_8)
        assertEquals(jaText, decodeLyricBytes(utf8Bom))

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            jaText.toByteArray(StandardCharsets.UTF_16LE)
        assertEquals(jaText, decodeLyricBytes(utf16Le))

        val shiftJisBytes = jaText.toByteArray(Charset.forName("Shift_JIS"))
        assertEquals(jaText, decodeLyricBytes(shiftJisBytes, LyricLanguage.JAPANESE))

        val zhText = "中文歌词测试，请好好休息"
        val gbBytes = zhText.toByteArray(Charset.forName("GB18030"))
        assertEquals(zhText, decodeLyricBytes(gbBytes, LyricLanguage.CHINESE))
    }

    @Test
    fun merge_matchesExactAndSrtToLrcRoundedTimestamps() {
        val ja =
            Lyric(
                listOf(
                    LyricLine(2486L, "ねえ、まだ起きてるの？"),
                    LyricLine(7192L, "早く寝なさい"),
                )
            )
        val zh =
            Lyric(
                listOf(
                    LyricLine(2500L, "喂，你怎么还醒着？"),
                    LyricLine(7200L, "快点去睡吧"),
                )
            )

        val merged = LyricMerger.merge(ja, zh)
        assertEquals(2, merged.lines.size)
        assertEquals("ねえ、まだ起きてるの？", merged.lines[0].text)
        assertEquals("喂，你怎么还醒着？", merged.lines[0].translation)
        assertEquals("早く寝なさい", merged.lines[1].text)
        assertEquals("快点去睡吧", merged.lines[1].translation)
    }

    @Test
    fun merge_keepsOrphanTranslatorNoteWithoutShiftingSubsequentLines() {
        val ja =
            Lyric(
                listOf(
                    LyricLine(10_000L, "第一句原文"),
                    LyricLine(20_000L, "第二句原文"),
                )
            )
        val zh =
            Lyric(
                listOf(
                    LyricLine(0L, "翻译：测试字幕组"),
                    LyricLine(10_050L, "第一句中文"),
                    LyricLine(20_080L, "第二句中文"),
                )
            )

        val merged = LyricMerger.merge(ja, zh)
        assertEquals(3, merged.lines.size)
        assertEquals(0L, merged.lines[0].timeMs)
        assertEquals("翻译：测试字幕组", merged.lines[0].text)
        assertNull(merged.lines[0].translation)

        assertEquals(10_000L, merged.lines[1].timeMs)
        assertEquals("第一句原文", merged.lines[1].text)
        assertEquals("第一句中文", merged.lines[1].translation)

        assertEquals(20_000L, merged.lines[2].timeMs)
        assertEquals("第二句原文", merged.lines[2].text)
        assertEquals("第二句中文", merged.lines[2].translation)
    }

    @Test
    fun merge_combinesMultipleSecondaryLinesForOnePrimaryLine() {
        val ja = Lyric(listOf(LyricLine(5000L, "今日は本当にありがとう")))
        val zh =
            Lyric(
                listOf(
                    LyricLine(5000L, "今天真的"),
                    LyricLine(5400L, "非常感谢你"),
                )
            )

        val merged = LyricMerger.merge(ja, zh)
        assertEquals(1, merged.lines.size)
        assertEquals("今天真的\n非常感谢你", merged.lines[0].translation)
    }

    @Test
    fun merge_untimedStaticScripts() {
        val ja = Lyric(listOf(LyricLine(0L, "台詞一"), LyricLine(0L, "台詞二")))
        val zh = Lyric(listOf(LyricLine(0L, "台词一"), LyricLine(0L, "台词二")))

        val merged = LyricMerger.merge(ja, zh)
        assertEquals(2, merged.lines.size)
        assertEquals("台词一", merged.lines[0].translation)
        assertEquals("台词二", merged.lines[1].translation)
    }

    @Test
    fun bundleResolve_handlesBilingualSingleLanguageAndSingleTrackFallback() {
        val jaTrack =
            LyricTrack(
                id = "track.srt",
                fileName = "Track.srt",
                ext = "srt",
                language = LyricLanguage.JAPANESE,
                lyric = Lyric(listOf(LyricLine(1000L, "おはよう"))),
            )
        val zhTrack =
            LyricTrack(
                id = "track.lrc",
                fileName = "Track.lrc",
                ext = "lrc",
                language = LyricLanguage.CHINESE,
                lyric = Lyric(listOf(LyricLine(1000L, "早上好"))),
            )
        val enTrack =
            LyricTrack(
                id = "track.en.vtt",
                fileName = "Track.en.vtt",
                ext = "vtt",
                language = LyricLanguage.ENGLISH,
                lyric = Lyric(listOf(LyricLine(1000L, "Good morning"))),
            )

        val dualBundle = LyricBundle(listOf(zhTrack, jaTrack))
        val bilingual = dualBundle.resolve(LyricDisplayMode.BILINGUAL)
        assertEquals("おはよう", bilingual.lyric.lines[0].text)
        assertEquals("早上好", bilingual.lyric.lines[0].translation)
        assertNull(bilingual.activeTrack)

        val jaOnly = dualBundle.resolve(LyricDisplayMode.ORIGINAL_ONLY)
        assertEquals("おはよう", jaOnly.lyric.lines[0].text)
        assertNull(jaOnly.lyric.lines[0].translation)
        assertEquals(jaTrack.id, jaOnly.activeTrack?.id)

        val zhOnly = dualBundle.resolve(LyricDisplayMode.TRANSLATION_ONLY)
        assertEquals("早上好", zhOnly.lyric.lines[0].text)
        assertNull(zhOnly.lyric.lines[0].translation)
        assertEquals(zhTrack.id, zhOnly.activeTrack?.id)

        // Single track never becomes empty even when mode is TRANSLATION_ONLY
        val singleBundle = LyricBundle(listOf(jaTrack))
        val singleResolved = singleBundle.resolve(LyricDisplayMode.TRANSLATION_ONLY)
        assertEquals("おはよう", singleResolved.lyric.lines[0].text)

        // 3rd track selection
        val triBundle = LyricBundle(listOf(zhTrack, jaTrack, enTrack))
        val enSelected = triBundle.resolve(LyricDisplayMode.BILINGUAL, selectedTrackId = enTrack.id)
        assertEquals("Good morning", enSelected.lyric.lines[0].text)
        assertEquals(enTrack.id, enSelected.activeTrack?.id)
    }
}
