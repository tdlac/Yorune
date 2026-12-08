/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NamidaSpecMetadataTest.kt is part of Auxio.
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

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NamidaSpecMetadataTest {

    @Test
    fun genreSplitter_splitsAndDeduplicatesDelimitedGenreString() {
        val genres = GenreSplitter.split("ASMR；舔耳/双声道/纯爱")
        assertEquals(listOf("ASMR", "舔耳/双声道/纯爱"), genres)

        val genres2 = GenreSplitter.split("  ASMR ; 舔耳 、 双声道 , 纯爱 \\ 治愈 ")
        assertEquals(listOf("ASMR", "舔耳", "双声道", "纯爱", "治愈"), genres2)

        val genresEmpty = GenreSplitter.split("   ")
        assertEquals(emptyList<String>(), genresEmpty)

        // 真库 RJ01460553：分类格没有链接时整格被按空格拼成一条，斜杠仍是同义词
        val mergedCell = GenreSplitter.split("连续高潮 亲热/甜蜜 命令/强迫 潮吹 执着攻 内射/中出 舔耳 处女")
        assertEquals(listOf("连续高潮", "亲热/甜蜜", "命令/强迫", "潮吹", "执着攻", "内射/中出", "舔耳", "处女"), mergedCell)

        // 日文原作页用全角空格拼接，\s 盖不住，\p{Zs} 才拆得开
        val fullWidth = GenreSplitter.split("幼馴染　恋人　年下　ゴム描写あり　外出し　お風呂")
        assertEquals(listOf("幼馴染", "恋人", "年下", "ゴム描写あり", "外出し", "お風呂"), fullWidth)
    }

    @Test
    fun rjCodeExtractor_detectsVariousPrefixesAndFormats() {
        assertEquals(
            "RJ01296930",
            RjCodeExtractor.extract("https://webdav.com/[Circle][RJ01296930] Title/01.mp3"),
        )
        assertEquals("RJ123456", RjCodeExtractor.extract("[RJ123456] Drama CD.flac"))
        assertEquals("BJ01020304", RjCodeExtractor.extract("Folder/bj01020304 - Subtitle.wav"))
        assertEquals("VJ999888", RjCodeExtractor.extract("vj999888_sample.m4a"))
        assertEquals("RE112233", RjCodeExtractor.extract("http://example.com/RE112233/audio.ogg"))
        assertNull(RjCodeExtractor.extract("Regular Song Without Code.mp3"))
        assertNull(RjCodeExtractor.extract("RJ123")) // Too short
    }

    @Test
    fun artistSplitter_splitsAndNormalizesMultipleCv() {
        val split1 = ArtistSplitter.splitAndNormalize("CV: 六条银、恋津田莲也")
        assertEquals(listOf("六条銀", "恋津田蓮也"), split1)

        val split2 = ArtistSplitter.splitAndNormalize("三桥渡 冬之熊 土门热")
        assertEquals(listOf("三橋渡", "冬ノ熊", "土門熱"), split2)

        val split3 = ArtistSplitter.splitAndNormalize("CAST: 佐和真中 / 刺草ネトル + 茶介")
        assertEquals(listOf("佐和真中", "刺草ネトル", "茶介"), split3)

        val split4 = ArtistSplitter.splitAndNormalize("三桥渡; 二回战中")
        assertEquals(listOf("三橋渡", "二回戦中"), split4)

        val split5 = ArtistSplitter.splitAndNormalize("三橋渡 / 二回戦中")
        assertEquals(listOf("三橋渡", "二回戦中"), split5)

        val split6 = ArtistSplitter.splitAndNormalize("土門熱 悠輝タクト")
        assertEquals(listOf("土門熱", "悠輝タクト"), split6)

        val split7 = ArtistSplitter.splitAndNormalize("悠輝タクト 土門熱")
        assertEquals(listOf("悠輝タクト", "土門熱"), split7)

        val split8 = ArtistSplitter.splitAndNormalize("(CV 小鸟游紫音)")
        assertEquals(listOf("小鳥游紫音"), split8)

        val split9 = ArtistSplitter.splitAndNormalize("cv: 小鸟游紫音")
        assertEquals(listOf("小鳥游紫音"), split9)
    }

    @Test
    fun artistNormalizer_replacesKnownAndGenericKanji() {
        assertEquals("六条銀", ArtistNormalizer.normalize("六条银"))
        assertEquals("三橋渡", ArtistNormalizer.normalize("三桥渡"))
        assertEquals("土門熱", ArtistNormalizer.normalize("土门热"))
        assertEquals("河村眞人", ArtistNormalizer.normalize("河村真人"))
        assertEquals("冬ノ熊", ArtistNormalizer.normalize("冬之熊"))
    }

    @Test
    fun parser_decouplesCircleAndArtistsProperly() {
        val parser = WebDavMetadataParser()
        val file =
            WebDavFileInfo(
                url = "https://example.com/dav/[MyCircle][RJ01296930] Voice Drama (CV: 六条银)/01.mp3",
                name = "01.mp3",
                size = 10000L,
                parentDirName = "[MyCircle][RJ01296930] Voice Drama (CV: 六条银)",
            )
        val meta = parser.parseTags(file, ByteArray(0))
        assertEquals("MyCircle", meta.albumArtist)
        assertEquals(listOf("六条銀"), meta.artists)
        assertEquals("六条銀", meta.artist)
        assertEquals("RJ01296930", meta.rjCode)
        assertEquals("Voice Drama", meta.album)
    }

    @Test
    fun parser_cleansDirNameToPureAlbumName() {
        val parser = WebDavMetadataParser()
        val dirName = "(全年龄)[カナリアレコード][BJ290580] 部下、拾いました。(CV テトラポット登)"
        val meta = parser.parseDirectoryFallback(dirName)
        assertEquals("カナリアレコード", meta.albumArtist)
        assertEquals("BJ290580", meta.rjCode)
        assertEquals("部下、拾いました。", meta.album)
        assertEquals(listOf("テトラポット登"), meta.artists)
    }

    @Test
    fun parser_parsesComplexSpecialCharDirName() {
        val parser = WebDavMetadataParser()
        val dirName =
            "[HoneyParfum (ハニパル)][RJ01508560] 完美前辈甘太君展现真心的溺爱SEX♡为了让你喜欢上自己，明明努力从废柴员 (CV 小鸟游紫音)"
        val meta = parser.parseDirectoryFallback(dirName)
        assertEquals("HoneyParfum (ハニパル)", meta.albumArtist)
        assertEquals("RJ01508560", meta.rjCode)
        assertEquals("完美前辈甘太君展现真心的溺爱SEX♡为了让你喜欢上自己，明明努力从废柴员", meta.album)
        assertEquals(listOf("小鳥游紫音"), meta.artists)
    }

    @Test
    fun parser_flacMetadata_extractsExtendedFields() {
        val parser = WebDavMetadataParser()
        val file =
            WebDavFileInfo(
                url = "https://example.com/dav/[RJ111222] Flac Drama/01.flac",
                name = "01.flac",
                size = 50000L,
                parentDirName = "[RJ111222] Flac Drama",
            )
        val flacBytes =
            createFlacBytesWithVorbisComment(
                listOf(
                    "TITLE=Flac Chapter 1",
                    "ARTIST=六条银",
                    "ALBUM=Flac Drama",
                    "ALBUMARTIST=Studio Gold",
                    "GENRE=ASMR",
                    "TRACKNUMBER=1",
                    "TRACKTOTAL=5",
                    "DISCNUMBER=1",
                    "DISCTOTAL=2",
                    "DESCRIPTION=Story description line",
                    "COMMENT=Track comment line",
                )
            )
        val meta = parser.parseTags(file, flacBytes)
        assertEquals("Flac Chapter 1", meta.title)
        assertEquals(listOf("六条銀"), meta.artists)
        assertEquals("Studio Gold", meta.albumArtist)
        assertEquals("ASMR", meta.genre)
        assertEquals(1, meta.trackNo)
        assertEquals(5, meta.trackTotal)
        assertEquals(1, meta.discNo)
        assertEquals(2, meta.discTotal)
        assertEquals("Story description line", meta.description)
        assertEquals("Track comment line", meta.comment)
        assertEquals("RJ111222", meta.rjCode)
    }

    @Test
    fun discNumber_parsing_handlesSkipAndLeadingZerosAndFormats() {
        val parser = WebDavMetadataParser()

        // 验证 "5/5"
        val flacBytes55 =
            createFlacBytesWithVorbisComment(
                listOf("DISCNUMBER=5/5", "DISCTOTAL=5", "TITLE=Track 5")
            )
        val meta55 =
            parser.parseTags(
                WebDavFileInfo("https://ex.com/5.flac", "5.flac", 100L, "albumDir"),
                flacBytes55,
            )
        assertEquals(5, meta55.discNo)
        assertEquals(5, meta55.discTotal)

        // 验证 "05" (带前置0)
        val flacBytes05 =
            createFlacBytesWithVorbisComment(listOf("DISCNUMBER=05", "TITLE=Track 05"))
        val meta05 =
            parser.parseTags(
                WebDavFileInfo("https://ex.com/05.flac", "05.flac", 100L, "albumDir"),
                flacBytes05,
            )
        assertEquals(5, meta05.discNo)

        // 验证 "Disc 5 of 5"
        val flacBytesOf =
            createFlacBytesWithVorbisComment(listOf("DISCNUMBER=Disc 5 of 5", "TITLE=Track Of"))
        val metaOf =
            parser.parseTags(
                WebDavFileInfo("https://ex.com/of.flac", "of.flac", 100L, "albumDir"),
                flacBytesOf,
            )
        assertEquals(5, metaOf.discNo)
        assertEquals(5, metaOf.discTotal)
    }

    @Test
    fun discGrouping_handlesDiscontinuousDiscsWithoutResetOrLoss() {
        // 模拟非连续跳号碟片：Disc 1, Disc 2, Disc 5（特典碟）
        data class TestTrack(val title: String, val track: Int, val discNo: Int)

        val tracks =
            listOf(
                TestTrack("Track 5-1 (Bonus)", 1, 5),
                TestTrack("Track 1-1", 1, 1),
                TestTrack("Track 2-1", 1, 2),
                TestTrack("Track 1-2", 2, 1),
            )

        // 动态分组并按 Disc 排序
        val grouped = tracks.groupBy { it.discNo }.toSortedMap()

        assertEquals(3, grouped.size)
        assertEquals(listOf(1, 2, 5), grouped.keys.toList())
        assertEquals(
            listOf("Track 1-1", "Track 1-2"),
            grouped[1]?.sortedBy { it.track }?.map { it.title },
        )
        assertEquals(listOf("Track 2-1"), grouped[2]?.map { it.title })
        assertEquals(listOf("Track 5-1 (Bonus)"), grouped[5]?.map { it.title })
    }

    @Test
    fun parser_unknownFallback_resolvesAncestorInfoWithoutUnknown() {
        val parser = WebDavMetadataParser()
        val file =
            WebDavFileInfo(
                url =
                    "https://example.com/dav/[CircleGold][RJ999999] Secret Drama (CV: 土门热)/CD1/01.wav",
                name = "01.wav",
                size = 1000000L,
                parentDirName = "CD1",
            )
        // 模拟生肉/标签全为 Unknown
        val meta = parser.parseTags(file, ByteArray(0))
        assertEquals("Secret Drama", meta.album)
        assertEquals("CircleGold", meta.albumArtist)
        assertEquals(listOf("土門熱"), meta.artists)
        assertEquals("RJ999999", meta.rjCode)
        org.junit.Assert.assertFalse(meta.album.contains("Unknown", ignoreCase = true))
        org.junit.Assert.assertFalse(meta.artist.contains("Unknown", ignoreCase = true))
    }

    private fun createFlacBytesWithVorbisComment(comments: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(0) // STREAMINFO block
        out.write(0)
        out.write(0)
        out.write(34)
        out.write(ByteArray(34))

        val vcOut = ByteArrayOutputStream()
        val vendor = "reference libFLAC".toByteArray(StandardCharsets.UTF_8)
        vcOut.write(intToLittleEndian(vendor.size))
        vcOut.write(vendor)

        vcOut.write(intToLittleEndian(comments.size))
        for (c in comments) {
            val cBytes = c.toByteArray(StandardCharsets.UTF_8)
            vcOut.write(intToLittleEndian(cBytes.size))
            vcOut.write(cBytes)
        }
        val vcBytes = vcOut.toByteArray()

        out.write(0x84) // VORBIS_COMMENT block (last)
        out.write((vcBytes.size shr 16) and 0xFF)
        out.write((vcBytes.size shr 8) and 0xFF)
        out.write(vcBytes.size and 0xFF)
        out.write(vcBytes)
        return out.toByteArray()
    }

    private fun intToLittleEndian(value: Int): ByteArray {
        return byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte(),
        )
    }
}
