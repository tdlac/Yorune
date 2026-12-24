/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricTracksTest.kt is part of Auxio.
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

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.R

class LyricTracksTest {

    private fun track(
        id: String,
        fileName: String,
        ext: String,
        language: LyricLanguage,
        text: String,
    ): LyricTrack =
        LyricTrack(
            id = id,
            fileName = fileName,
            ext = ext,
            language = language,
            lyric = Lyric(listOf(LyricLine(1000L, text))),
        )

    private fun extOrder(ext: String): Int =
        when (ext) {
            "lrc" -> 0
            "vtt" -> 1
            "srt" -> 2
            else -> 3
        }

    @Test
    fun languageTags_recognizeSimplifiedAndTraditionalChinese() {
        val dirFiles =
            listOf(
                "Song.zh-CN.lrc",
                "Song.zh_hans.vtt",
                "Song.zh-Hant.srt",
                "Song.zh_tw.txt",
                "Song.简中.lrc",
                "Song.繁中.vtt",
                "Song.chs.srt",
                "Song.cht.txt",
                "Song.中文.srt",
                "Song.汉化.lrc",
            )
        val matched = matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 12)
        assertEquals(10, matched.size)
        assertTrue(matched.all { it.languageHint == LyricLanguage.CHINESE })
        assertTrue(matched.all { !it.isCompoundMatch })
        assertTrue(matched.all { it.priority == 30 + extOrder(it.ext) })
    }

    @Test
    fun languageTags_recognizeJapaneseVariants() {
        val dirFiles =
            listOf(
                "Song.ja.srt",
                "Song.jp.vtt",
                "Song.jpn.lrc",
                "Song.japanese.txt",
                "Song.日.lrc",
                "Song.日文.vtt",
                "Song.日语.srt",
                "Song.日語.txt",
                "Song.原文.lrc",
                "Song.orig.srt",
                "Song.original.vtt",
            )
        val matched = matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 12)
        assertEquals(11, matched.size)
        assertTrue(matched.all { it.languageHint == LyricLanguage.JAPANESE })
        assertTrue(matched.all { !it.isCompoundMatch })
    }

    @Test
    fun languageTags_recognizeEnglishAndUntaggedFiles() {
        val dirFiles =
            listOf(
                "Song.en.srt",
                "Song.eng.vtt",
                "Song.english.lrc",
                "Song.英文.txt",
                "Song.英语.lrc",
                "Song.lrc",
                "Song.srt",
                "Song.vtt",
                "Song.txt",
                "Song.remix.srt",
                "Song.双语.lrc",
            )
        val matched = matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 12)
        assertEquals(9, matched.size)
        assertEquals(5, matched.count { it.languageHint == LyricLanguage.ENGLISH })
        val untagged = matched.filter { it.languageHint == LyricLanguage.UNKNOWN }
        assertEquals(4, untagged.size)
        assertTrue(untagged.all { !it.isCompoundMatch })
        val byName = matched.associateBy { it.fileName }
        assertEquals(10, byName.getValue("Song.lrc").priority)
        assertEquals(11, byName.getValue("Song.vtt").priority)
        assertEquals(12, byName.getValue("Song.srt").priority)
        assertEquals(13, byName.getValue("Song.txt").priority)
        assertEquals(33, byName.getValue("Song.英文.txt").priority)
        assertFalse(byName.containsKey("Song.remix.srt"))
        assertFalse(byName.containsKey("Song.双语.lrc"))
    }

    @Test
    fun extensions_acceptLrcVttSrtTxtAndRejectAss() {
        val dirFiles =
            listOf(
                "Song.lrc",
                "Song.vtt",
                "Song.srt",
                "Song.txt",
                "Song.ja.SRT",
                "Song.ass",
                "Song.ssa",
                "Song.sub",
                "Song.ja.ass",
                "Song",
                "Song.",
                ".lrc",
                "Song.lrc.bak",
            )
        val matched = matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 12)
        assertEquals(
            setOf("Song.lrc", "Song.vtt", "Song.srt", "Song.txt", "Song.ja.SRT"),
            matched.map { it.fileName }.toSet(),
        )
        assertEquals(5, matched.size)
        assertEquals("srt", matched.first { it.fileName == "Song.ja.SRT" }.ext)
        assertTrue(matched.none { it.ext == "ass" })
    }

    @Test
    fun bilingualTags_recognizeSimplifiedTraditionalAndJapaneseCoexisting() {
        val dirFiles =
            listOf(
                "Song.zh-Hans.srt",
                "Song.zh-Hant.srt",
                "Song.ja.srt",
                "Song.简中.vtt",
                "Song.繁中.lrc",
            )
        val matched = matchSidecarLyricFiles("Song.wav", dirFiles, maxFiles = 4)
        assertEquals(
            listOf("Song.繁中.lrc", "Song.简中.vtt", "Song.ja.srt", "Song.zh-Hans.srt"),
            matched.map { it.fileName },
        )
        val byName = matched.associateBy { it.fileName }
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Song.繁中.lrc").languageHint)
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Song.简中.vtt").languageHint)
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("Song.ja.srt").languageHint)
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Song.zh-Hans.srt").languageHint)

        val all = matchSidecarLyricFiles("Song.wav", dirFiles, maxFiles = 5)
        assertEquals("Song.zh-Hant.srt", all.last().fileName)
        assertEquals(LyricLanguage.CHINESE, all.last().languageHint)
    }

    @Test
    fun noTag_fullNameCompoundMatchPrecedesStemMatch() {
        val dirFiles = listOf("Song.srt", "Song.wav.srt", "Song.lrc", "Song.wav.lrc")
        val matched = matchSidecarLyricFiles("Song.wav", dirFiles, maxFiles = 10)
        assertEquals(
            listOf("Song.wav.lrc", "Song.wav.srt", "Song.lrc", "Song.srt"),
            matched.map { it.fileName },
        )
        assertEquals(listOf(true, true, false, false), matched.map { it.isCompoundMatch })
        assertEquals(listOf(0, 2, 10, 12), matched.map { it.priority })
        assertTrue(matched.all { it.languageHint == LyricLanguage.UNKNOWN })
    }

    @Test
    fun matchSidecar_caseInsensitiveDedupAndMaxFilesBoundaries() {
        val dirFiles =
            listOf(
                "Song.ja.SRT",
                "song.ja.srt",
                "Song.zh-CN.lrc",
                "Song.tc.lrc",
                "Song.en.vtt",
                "Song.eng.txt",
            )
        val matched = matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 10)
        assertEquals(
            listOf("Song.tc.lrc", "Song.zh-CN.lrc", "Song.en.vtt", "Song.ja.SRT", "Song.eng.txt"),
            matched.map { it.fileName },
        )
        assertEquals(
            listOf("Song.tc.lrc", "Song.zh-CN.lrc"),
            matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 2).map { it.fileName },
        )
        assertTrue(matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 0).isEmpty())
        assertTrue(matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = -1).isEmpty())
        assertTrue(matchSidecarLyricFiles("  ", dirFiles).isEmpty())
        assertTrue(matchSidecarLyricFiles("Song.flac", emptyList()).isEmpty())
    }

    @Test
    fun bundlePairing_prefersJapaneseThenEnglishThenUnknownThenChineseAsPrimary() {
        val ja = track("ja", "Song.ja.srt", "srt", LyricLanguage.JAPANESE, "おはよう")
        val en = track("en", "Song.en.srt", "srt", LyricLanguage.ENGLISH, "Hello")
        val unk = track("unk", "Song.srt", "srt", LyricLanguage.UNKNOWN, "...")
        val zh = track("zh", "Song.zh.srt", "srt", LyricLanguage.CHINESE, "早上好")

        val (allPrimary, allSecondary) = LyricBundle(listOf(zh, unk, en, ja)).pairPrimaryAndSecondary()
        assertEquals("ja", allPrimary?.id)
        assertEquals("zh", allSecondary?.id)

        val (noJaPrimary, noJaSecondary) = LyricBundle(listOf(zh, unk, en)).pairPrimaryAndSecondary()
        assertEquals("en", noJaPrimary?.id)
        assertEquals("zh", noJaSecondary?.id)

        val (onlyZhUnkPrimary, onlyZhUnkSecondary) =
            LyricBundle(listOf(zh, unk)).pairPrimaryAndSecondary()
        assertEquals("unk", onlyZhUnkPrimary?.id)
        assertEquals("zh", onlyZhUnkSecondary?.id)
    }

    @Test
    fun bundlePairing_usesOriginalTagHintAndBundleExtPriority() {
        val jaSrt = track("ja-srt", "Song.ja.srt", "srt", LyricLanguage.JAPANESE, "おはよう")
        val jaOrig = track("ja-orig", "Song.ORIG.srt", "srt", LyricLanguage.JAPANESE, "おはよう")
        val jaLrc = track("ja-lrc", "Song.ja.lrc", "lrc", LyricLanguage.JAPANESE, "おはよう")
        val jaYuanwen =
            track("ja-yuanwen", "Song(原文).srt", "srt", LyricLanguage.JAPANESE, "おはよう")

        val (primary, secondary) = LyricBundle(listOf(jaSrt, jaOrig, jaLrc)).pairPrimaryAndSecondary()
        assertEquals("ja-orig", primary?.id)
        assertEquals("ja-srt", secondary?.id)

        val (yuanwenPrimary, _) = LyricBundle(listOf(jaSrt, jaYuanwen)).pairPrimaryAndSecondary()
        assertEquals("ja-yuanwen", yuanwenPrimary?.id)

        val (srtPrimary, lrcSecondary) = LyricBundle(listOf(jaLrc, jaSrt)).pairPrimaryAndSecondary()
        assertEquals("ja-srt", srtPrimary?.id)
        assertEquals("ja-lrc", lrcSecondary?.id)
    }

    @Test
    fun bundleResolve_defaultSelectionAndSelectedTrackModes() {
        val ja = track("ja", "Song.ja.srt", "srt", LyricLanguage.JAPANESE, "おはよう")
        val zh = track("zh", "Song.zh.lrc", "lrc", LyricLanguage.CHINESE, "早上好")
        val en = track("en", "Song.en.vtt", "vtt", LyricLanguage.ENGLISH, "Good morning")
        val bundle = LyricBundle(listOf(zh, en, ja))

        val bilingual = bundle.resolve(LyricDisplayMode.BILINGUAL)
        assertEquals("おはよう", bilingual.lyric.lines[0].text)
        assertEquals("早上好", bilingual.lyric.lines[0].translation)
        assertEquals(LyricDisplayMode.BILINGUAL, bilingual.effectiveMode)
        assertEquals("ja", bilingual.primaryTrack?.id)
        assertEquals("zh", bilingual.secondaryTrack?.id)
        assertNull(bilingual.activeTrack)

        val original = bundle.resolve(LyricDisplayMode.ORIGINAL_ONLY)
        assertEquals("おはよう", original.lyric.lines[0].text)
        assertNull(original.lyric.lines[0].translation)
        assertEquals("ja", original.activeTrack?.id)

        val translation = bundle.resolve(LyricDisplayMode.TRANSLATION_ONLY)
        assertEquals("早上好", translation.lyric.lines[0].text)
        assertNull(translation.lyric.lines[0].translation)
        assertEquals("zh", translation.activeTrack?.id)

        val selectedEn = bundle.resolve(LyricDisplayMode.BILINGUAL, selectedTrackId = "en")
        assertEquals("Good morning", selectedEn.lyric.lines[0].text)
        assertEquals(LyricDisplayMode.BILINGUAL, selectedEn.effectiveMode)
        assertEquals("en", selectedEn.activeTrack?.id)

        val selectedPrimary = bundle.resolve(LyricDisplayMode.TRANSLATION_ONLY, selectedTrackId = "ja")
        assertEquals(LyricDisplayMode.ORIGINAL_ONLY, selectedPrimary.effectiveMode)
        assertEquals("ja", selectedPrimary.activeTrack?.id)

        val selectedSecondary = bundle.resolve(LyricDisplayMode.ORIGINAL_ONLY, selectedTrackId = "zh")
        assertEquals(LyricDisplayMode.TRANSLATION_ONLY, selectedSecondary.effectiveMode)
        assertEquals("zh", selectedSecondary.activeTrack?.id)

        val missingSelection = bundle.resolve(LyricDisplayMode.BILINGUAL, selectedTrackId = "missing")
        assertEquals("早上好", missingSelection.lyric.lines[0].translation)
        assertNull(missingSelection.activeTrack)

        assertEquals(LyricDisplayMode.BILINGUAL, LyricDisplayMode.fromIntCode(0))
        assertEquals(LyricDisplayMode.ORIGINAL_ONLY, LyricDisplayMode.fromIntCode(1))
        assertEquals(LyricDisplayMode.TRANSLATION_ONLY, LyricDisplayMode.fromIntCode(2))
        assertNull(LyricDisplayMode.fromIntCode(3))
        assertNull(LyricDisplayMode.fromIntCode(-1))

        val context = mockk<Context>()
        every { context.getString(R.string.lbl_lyric_badge_bilingual) } returns "双语"
        every { context.getString(R.string.lbl_lyric_lang_ja) } returns "日语"
        every { context.getString(R.string.lbl_lyric_lang_zh) } returns "中文"
        assertEquals("双语", bilingual.formatLanguageBadge(context))
        assertEquals("日语", original.formatLanguageBadge(context))
        assertEquals("中文", translation.formatLanguageBadge(context))
        val unknown = track("unk", "Song.srt", "srt", LyricLanguage.UNKNOWN, "...")
        val unknownActive =
            ResolvedLyric(unknown.lyric, LyricDisplayMode.ORIGINAL_ONLY, ja, zh, unknown)
        assertEquals("SRT", unknownActive.formatLanguageBadge(context))
    }

    @Test
    fun bundleResolve_emptyAndSingleTrackFallbacks() {
        val empty = LyricBundle()
        assertTrue(empty.isEmpty)
        assertFalse(empty.isNotEmpty)
        assertFalse(empty.hasMultipleTracks)
        assertEquals(null to null, empty.pairPrimaryAndSecondary())
        val emptyResolved = empty.resolve(LyricDisplayMode.BILINGUAL)
        assertTrue(emptyResolved.lyric.isEmpty)
        assertEquals(LyricDisplayMode.BILINGUAL, emptyResolved.effectiveMode)
        assertNull(emptyResolved.primaryTrack)
        assertNull(emptyResolved.secondaryTrack)
        assertNull(emptyResolved.activeTrack)
        assertNull(emptyResolved.formatLanguageBadge(mockk<Context>()))

        val ja = track("ja", "Song.ja.srt", "srt", LyricLanguage.JAPANESE, "おはよう")
        val single = LyricBundle(listOf(ja))
        assertFalse(single.isEmpty)
        assertTrue(single.isNotEmpty)
        assertFalse(single.hasMultipleTracks)
        assertEquals(ja to null, single.pairPrimaryAndSecondary())
        val singleResolved =
            single.resolve(LyricDisplayMode.TRANSLATION_ONLY, selectedTrackId = "missing")
        assertEquals("おはよう", singleResolved.lyric.lines[0].text)
        assertEquals(LyricDisplayMode.ORIGINAL_ONLY, singleResolved.effectiveMode)
        assertEquals(ja, singleResolved.primaryTrack)
        assertNull(singleResolved.secondaryTrack)
        assertEquals(ja, singleResolved.activeTrack)
        assertNull(singleResolved.formatLanguageBadge(mockk<Context>()))
    }

    @Test
    fun bundlePairing_deduplicatesTracksWithRepeatedIds() {
        val ja = track("dup-ja", "Song.ja.srt", "srt", LyricLanguage.JAPANESE, "おはよう")
        val jaClone = track("dup-ja", "Song.ja.lrc", "lrc", LyricLanguage.JAPANESE, "おはよう複製")
        val zh = track("zh", "Song.zh.vtt", "vtt", LyricLanguage.CHINESE, "早上好")
        val zhClone = track("zh", "Song.zh.txt", "txt", LyricLanguage.CHINESE, "早上好複製")

        val bundle = LyricBundle(listOf(ja, zh, jaClone, zhClone))
        val (primary, secondary) = bundle.pairPrimaryAndSecondary()
        assertEquals("dup-ja", primary?.id)
        assertEquals("zh", secondary?.id)
        assertNotEquals(primary?.id, secondary?.id)
        val resolved = bundle.resolve(LyricDisplayMode.BILINGUAL)
        assertEquals("おはよう", resolved.lyric.lines[0].text)
        assertEquals("早上好", resolved.lyric.lines[0].translation)
        assertNull(resolved.activeTrack)

        val onlySameId = LyricBundle(listOf(ja, jaClone))
        val (onlyPrimary, onlySecondary) = onlySameId.pairPrimaryAndSecondary()
        assertEquals("dup-ja", onlyPrimary?.id)
        assertNull(onlySecondary)
        val onlyResolved = onlySameId.resolve(LyricDisplayMode.BILINGUAL)
        assertEquals("おはよう", onlyResolved.lyric.lines[0].text)
        assertNull(onlyResolved.activeTrack)
    }

    @Test
    fun fullWidthBrackets_recognizeJapaneseAndChineseTags() {
        val dirFiles =
            listOf(
                "Song（日文）.srt",
                "Song【繁中】.lrc",
                "Song（原文）.vtt",
                "Song【chs】.txt",
                "Song（未收录）.lrc",
                "Song【v2】.srt",
                "Song(日文).srt",
                "Song[zh-TW].vtt",
            )
        val matched = matchSidecarLyricFiles("Song.flac", dirFiles, maxFiles = 10)
        assertEquals(6, matched.size)
        val byName = matched.associateBy { it.fileName }
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("Song（日文）.srt").languageHint)
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Song【繁中】.lrc").languageHint)
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("Song（原文）.vtt").languageHint)
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Song【chs】.txt").languageHint)
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("Song(日文).srt").languageHint)
        assertEquals(LyricLanguage.CHINESE, byName.getValue("Song[zh-TW].vtt").languageHint)
        assertFalse(byName.containsKey("Song（未收录）.lrc"))
        assertFalse(byName.containsKey("Song【v2】.srt"))
    }

    @Test
    fun versionNumbers_doNotMatchAsLanguageTagsAndAudioVersionIsPreserved() {
        val dirFiles =
            listOf(
                "Song_v2.srt",
                "Song_v2.ja.lrc",
                "Song_v2.wav.vtt",
                "Song.srt",
                "Song_v3.lrc",
                "Song_v2.tags.lrc",
            )
        val matched = matchSidecarLyricFiles("Song_v2.flac", dirFiles, maxFiles = 10)
        assertEquals(listOf("Song_v2.srt", "Song_v2.ja.lrc"), matched.map { it.fileName })
        assertEquals(LyricLanguage.UNKNOWN, matched[0].languageHint)
        assertEquals(LyricLanguage.JAPANESE, matched[1].languageHint)
        assertFalse(matched[0].isCompoundMatch)
        assertFalse(matched[1].isCompoundMatch)
        assertEquals(12, matched[0].priority)
        assertEquals(30, matched[1].priority)

        val unversioned =
            matchSidecarLyricFiles(
                "Song.flac",
                listOf("Song.lrc", "Song_v2.lrc", "Song.wav.srt", "Song.v2.srt"),
            )
        assertEquals(listOf("Song.lrc"), unversioned.map { it.fileName })
    }

    @Test
    fun sequencePrefixes_matchExactTrackAndRejectNeighborNumbers() {
        val dirFiles =
            listOf(
                "01. おはよう.srt",
                "01. おはよう.lrc",
                "01. おはよう.ja.vtt",
                "01. おはよう（繁中）.srt",
                "10. おはよう.srt",
                "01. おはよう02.srt",
                "01. おはよう_instrumental.lrc",
                "01. おはよう.wav.srt",
            )
        val matched = matchSidecarLyricFiles("01. おはよう.flac", dirFiles, maxFiles = 10)
        assertEquals(
            listOf(
                "01. おはよう.lrc",
                "01. おはよう.srt",
                "01. おはよう.ja.vtt",
                "01. おはよう（繁中）.srt",
            ),
            matched.map { it.fileName },
        )
        val byName = matched.associateBy { it.fileName }
        assertEquals(LyricLanguage.UNKNOWN, byName.getValue("01. おはよう.lrc").languageHint)
        assertEquals(LyricLanguage.UNKNOWN, byName.getValue("01. おはよう.srt").languageHint)
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("01. おはよう.ja.vtt").languageHint)
        assertEquals(
            LyricLanguage.CHINESE,
            byName.getValue("01. おはよう（繁中）.srt").languageHint,
        )
    }

    @Test
    fun pathPrefixes_requireMatchingDirectoryPrefix() {
        val dirFiles =
            listOf(
                "Music/Album/Track1.srt",
                "Music/Album/Track1.flac.lrc",
                "Music/Album/Track1.ja.vtt",
                "Music/Album/Track1.zh-CN.txt",
                "Music/Album/Track1.wav.lrc",
                "Track1.lrc",
                "Other/Album/Track1.srt",
                "Music/Album/Track10.srt",
            )
        val matched = matchSidecarLyricFiles("Music/Album/Track1.flac", dirFiles, maxFiles = 10)
        assertEquals(
            listOf(
                "Music/Album/Track1.flac.lrc",
                "Music/Album/Track1.srt",
                "Music/Album/Track1.ja.vtt",
                "Music/Album/Track1.zh-CN.txt",
            ),
            matched.map { it.fileName },
        )
        val byName = matched.associateBy { it.fileName }
        assertEquals(
            LyricLanguage.UNKNOWN,
            byName.getValue("Music/Album/Track1.flac.lrc").languageHint,
        )
        assertTrue(byName.getValue("Music/Album/Track1.flac.lrc").isCompoundMatch)
        assertEquals(LyricLanguage.JAPANESE, byName.getValue("Music/Album/Track1.ja.vtt").languageHint)
        assertEquals(
            LyricLanguage.CHINESE,
            byName.getValue("Music/Album/Track1.zh-CN.txt").languageHint,
        )
        assertFalse(byName.getValue("Music/Album/Track1.srt").isCompoundMatch)
    }
}
