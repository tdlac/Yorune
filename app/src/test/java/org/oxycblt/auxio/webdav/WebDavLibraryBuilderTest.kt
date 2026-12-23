/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryBuilderTest.kt is part of Auxio.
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

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.musikr.tag.Name

class WebDavLibraryBuilderTest {

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers
            {
                val raw = firstArg<String>()
                mockk<Uri>(relaxed = true).also {
                    every { it.toString() } returns raw
                    every { it.path } returns
                        if (raw.contains("://"))
                            "/" + raw.substringAfter("://").substringAfter('/', "")
                        else raw
                }
            }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
    }

    @Test
    fun anchorPathMerge_singleAlbumProducedWithExtrasUnion() {
        // 同一 anchorPath 下候选 album 串为 "作品名"×3 与 "购入特典"×1
        val extra1 =
            ExtraMediaItem(
                name = "cover.jpg",
                uri = Uri.parse("https://h/[社团名][RJ12345678] 作品名 (CV 声优)/cover.jpg"),
                type = ExtraMediaItem.MediaType.IMAGE,
                sizeBytes = 1000L,
                parentDirName = "[社团名][RJ12345678] 作品名 (CV 声优)",
            )
        val extra2 =
            ExtraMediaItem(
                name = "bonus.txt",
                uri = Uri.parse("https://h/[社团名][RJ12345678] 作品名 (CV 声优)/购入特典/bonus.txt"),
                type = ExtraMediaItem.MediaType.TXT,
                sizeBytes = 500L,
                parentDirName = "购入特典",
            )

        val tracks =
            (1..3).map { i ->
                val file =
                    WebDavFileInfo(
                        url = "https://h/[社团名][RJ12345678] 作品名 (CV 声优)/0$i.wav",
                        name = "0$i.wav",
                        size = 10000L,
                        parentDirName = "[社团名][RJ12345678] 作品名 (CV 声优)",
                        extraMedia = listOf(extra1),
                    )
                val meta =
                    WebDavParsedMetadata(
                        title = "Track $i",
                        artist = "声优",
                        album = "作品名",
                        albumArtist = "社团名",
                    )
                file to meta
            }

        val bonusTrack = run {
            val file =
                WebDavFileInfo(
                    url = "https://h/[社团名][RJ12345678] 作品名 (CV 声优)/购入特典/pv.m4a",
                    name = "pv.m4a",
                    size = 5000L,
                    parentDirName = "购入特典",
                    extraMedia = listOf(extra2),
                )
            val meta =
                WebDavParsedMetadata(
                    title = "PV",
                    artist = "声优",
                    album = "购入特典",
                    albumArtist = "社团名",
                )
            file to meta
        }

        val candidates = tracks + bonusTrack
        val library = WebDavLibraryBuilder.build(candidates)

        // 断言：产出 1 个 clusterKey、1 个 album uid、album 名取 "作品名"、extraMedia 是并集
        assertEquals(1, library.albums.size)
        val album = library.albums.first() as WebDavAlbum
        assertEquals("作品名", album.name.raw)
        assertEquals(4, album.songs.size)
        assertEquals(2, album.extraMedia.size)
        assertEquals(setOf("cover.jpg", "bonus.txt"), album.extraMedia.map { it.name }.toSet())

        // 验证每首歌的 album 属性均指向该 album
        for (song in library.songs) {
            assertEquals(album.uid, song.album.uid)
        }
    }

    private val org.oxycblt.musikr.tag.Name.rawName: String
        get() = (this as org.oxycblt.musikr.tag.Name.Known).raw

    @Test
    fun nestedSignedDir_splitIntoIndependentAlbum_withFolderMetadata() {
        // 4. 嵌套+署名+目录名与标签名互不包含 → 拆成 2 张，子专辑名/CV/RJ 取目录，主专辑名与 CV 不变
        val mainFile =
            WebDavFileInfo(
                url = "https://h/[社团名][RJ00000001] 主作品名 (CV 主声优)/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "[社团名][RJ00000001] 主作品名 (CV 主声优)",
            )
        val mainMeta =
            WebDavParsedMetadata(
                title = "Track 1",
                artist = "主声优",
                album = "主作品名",
                albumArtist = "社团名",
                rjCode = "RJ00000001",
            )

        // 嵌套导购目录（前缀式 CV.主水Ash_子作品名 [RJ00000002]）
        val subFile =
            WebDavFileInfo(
                url = "https://h/[社团名][RJ00000001] 主作品名 (CV 主声优)/CV.主水Ash_子作品名 [RJ00000002]/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "CV.主水Ash_子作品名 [RJ00000002]",
            )
        // 压制方错误地将内嵌标签填成了主作品名和主声优
        val subMeta =
            WebDavParsedMetadata(
                title = "Sub Track 1",
                artist = "主声优",
                album = "主作品名",
                albumArtist = "社团名",
                rjCode = "RJ00000001",
            )

        val library = WebDavLibraryBuilder.build(listOf(mainFile to mainMeta, subFile to subMeta))

        assertEquals(2, library.albums.size)
        val mainAlbum = library.albums.first { it.name.rawName == "主作品名" } as WebDavAlbum
        val subAlbum = library.albums.first { it.name.rawName == "子作品名" } as WebDavAlbum

        assertEquals("RJ00000001", mainAlbum.rjCode)
        assertEquals("RJ00000002", subAlbum.rjCode)

        val mainSong = library.songs.first { it.album.uid == mainAlbum.uid }
        val subSong = library.songs.first { it.album.uid == subAlbum.uid }

        assertEquals("主声优", mainSong.artists.first().name.rawName)
        assertEquals("主水Ash", subSong.artists.first().name.rawName)
    }

    @Test
    fun nestedDir_withTruncatedVariantName_doesNotSplit() {
        // 5. 嵌套+目录名与标签名互含（截断变体）→ 不拆
        val mainFile =
            WebDavFileInfo(
                url = "https://h/[社团名][RJ00000001] 保证溺爱疗程 (CV 主水Ash)/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "[社团名][RJ00000001] 保证溺爱疗程 (CV 主水Ash)",
            )
        val mainMeta =
            WebDavParsedMetadata(
                title = "Track 1",
                artist = "主水Ash",
                album = "【※保证溺爱…】保证溺爱疗程",
                albumArtist = "社团名",
            )

        val subFile =
            WebDavFileInfo(
                url = "https://h/[社团名][RJ00000001] 保证溺爱疗程 (CV 主水Ash)/【CV.主水Ash】保证溺爱疗程/02.mp3",
                name = "02.mp3",
                size = 1000L,
                parentDirName = "【CV.主水Ash】保证溺爱疗程",
            )
        val subMeta =
            WebDavParsedMetadata(
                title = "Track 2",
                artist = "主水Ash",
                album = "【※保证溺爱…】保证溺爱疗程",
                albumArtist = "社团名",
            )

        val library = WebDavLibraryBuilder.build(listOf(mainFile to mainMeta, subFile to subMeta))
        // 互含截断变体不拆，保持 1 张专辑
        assertEquals(1, library.albums.size)
        assertEquals("【※保证溺爱…】保证溺爱疗程", library.albums.first().name.rawName)
    }

    @Test
    fun bonusAndDiscDirs_remainMergedWithMainAlbum() {
        // 6. 鬧鐘語音RJ01386005、RJ01512367 Free Talk、Disc 1、05_PV → 与兄弟目录仍合并，不拆（守住五.1）
        val rootPath = "https://h/[社团名][RJ00000001] 主作品名"
        val pairs =
            listOf(
                    WebDavFileInfo("$rootPath/01.mp3", "01.mp3", 100L, "[社团名][RJ00000001] 主作品名"),
                    WebDavFileInfo(
                        "$rootPath/鬧鐘語音RJ01386005/02.mp3",
                        "02.mp3",
                        100L,
                        "鬧鐘語音RJ01386005",
                    ),
                    WebDavFileInfo(
                        "$rootPath/RJ01512367 Free Talk/03.mp3",
                        "03.mp3",
                        100L,
                        "RJ01512367 Free Talk",
                    ),
                    WebDavFileInfo("$rootPath/Disc 1/04.mp3", "04.mp3", 100L, "Disc 1"),
                    WebDavFileInfo("$rootPath/05_PV/05.mp3", "05.mp3", 100L, "05_PV"),
                )
                .map { file ->
                    val meta =
                        WebDavParsedMetadata(
                            title = file.name,
                            artist = "社团名",
                            album = "主作品名",
                            albumArtist = "社团名",
                        )
                    file to meta
                }

        val library = WebDavLibraryBuilder.build(pairs)
        assertEquals(1, library.albums.size)
        assertEquals(5, library.songs.size)
    }

    @Test
    fun topLevelDirectory_evenIfSigned_neverDemoted() {
        // 7. 顶层专辑目录（无外层 std 目录）即使署名也不降级（爆炸半径回归锁）
        val file =
            WebDavFileInfo(
                url = "https://h/CV.主水Ash_独立作品名/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "CV.主水Ash_独立作品名",
            )
        val meta =
            WebDavParsedMetadata(
                title = "Track 1",
                artist = "真实标签声优",
                album = "真实标签专辑名",
                albumArtist = "社团名",
            )

        val library = WebDavLibraryBuilder.build(listOf(file to meta))
        assertEquals(1, library.albums.size)
        // 顶层目录不触发导购拆分与强制元数据覆盖，保留真实标签
        assertEquals("真实标签专辑名", library.albums.first().name.rawName)
    }

    @Test
    fun idempotence_rebuildingWithOverriddenMetaProducesSameResult() {
        // 8. 幂等：对已覆盖过的 meta 再跑一次 build，album/artist 不再变化（模拟缓存二次读取）
        val mainFile =
            WebDavFileInfo(
                url = "https://h/[社团名][RJ00000001] 主作品名 (CV 主声优)/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "[社团名][RJ00000001] 主作品名 (CV 主声优)",
            )
        val mainMeta =
            WebDavParsedMetadata(
                title = "Track 1",
                artist = "主声优",
                album = "主作品名",
                albumArtist = "社团名",
                rjCode = "RJ00000001",
            )

        val subFile =
            WebDavFileInfo(
                url = "https://h/[社团名][RJ00000001] 主作品名 (CV 主声优)/CV.主水Ash_子作品名/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "CV.主水Ash_子作品名",
            )
        val subMeta =
            WebDavParsedMetadata(
                title = "Sub Track 1",
                artist = "主声优",
                album = "主作品名",
                albumArtist = "社团名",
                rjCode = "RJ00000001",
            )

        // 第一次 build
        val library1 = WebDavLibraryBuilder.build(listOf(mainFile to mainMeta, subFile to subMeta))
        assertEquals(2, library1.albums.size)

        // 从第一次 build 后的 song 状态构造二次输入（模拟缓存再次读取）
        val pairs2 =
            library1.songs.map { song ->
                val f = if (song.name.rawName == "Track 1") mainFile else subFile
                val m =
                    WebDavParsedMetadata(
                        title = song.name.rawName,
                        artist = song.artists.first().name.rawName,
                        artists = song.artists.map { it.name.rawName },
                        album = song.album.name.rawName,
                        albumArtist = "社团名",
                        rjCode = song.rjCode,
                    )
                f to m
            }

        // 第二次 build
        val library2 = WebDavLibraryBuilder.build(pairs2)
        assertEquals(2, library2.albums.size)
        val albNames1 = library1.albums.map { it.name.rawName }.sorted()
        val albNames2 = library2.albums.map { it.name.rawName }.sorted()
        assertEquals(albNames1, albNames2)

        val artists1 = library1.songs.map { it.artists.first().name.rawName }.sorted()
        val artists2 = library2.songs.map { it.artists.first().name.rawName }.sorted()
        assertEquals(artists1, artists2)
    }

    @Test
    fun addedMs_usesFileValueOrSeedsBuildTime_andAlbumAggregatesMin() {
        val earlyMs = 1600000000000L
        val lateMs = 1700000000000L

        fun file(url: String, addedMs: Long?) =
            WebDavFileInfo(
                url = url,
                name = url.substringAfterLast('/'),
                size = 1000L,
                parentDirName = "[社团名][RJ00000001] 合集",
                addedMs = addedMs,
            )

        val entries =
            listOf(
                file("https://h/[社团名][RJ00000001] 合集/01.mp3", lateMs) to
                    WebDavParsedMetadata(
                        title = "T1",
                        artist = "声优",
                        album = "合集",
                        albumArtist = "社团名",
                    ),
                file("https://h/[社团名][RJ00000001] 合集/02.mp3", earlyMs) to
                    WebDavParsedMetadata(
                        title = "T2",
                        artist = "声优",
                        album = "合集",
                        albumArtist = "社团名",
                    ),
                // 老缓存条目：没有 ad，必须种成本次构建时刻
                file("https://h/[社团名][RJ00000001] 合集/03.mp3", null) to
                    WebDavParsedMetadata(
                        title = "T3",
                        artist = "声优",
                        album = "合集",
                        albumArtist = "社团名",
                    ),
            )

        val before = System.currentTimeMillis()
        val library = WebDavLibraryBuilder.build(entries)
        val after = System.currentTimeMillis()

        val songByTitle =
            library.songs.associateBy { (it.name as org.oxycblt.musikr.tag.Name.Known).raw }
        assertEquals(lateMs, songByTitle["T1"]!!.addedMs)
        assertEquals(earlyMs, songByTitle["T2"]!!.addedMs)
        val seeded = songByTitle["T3"]!!.addedMs
        assertTrue("缺 ad 的条目应种成构建时刻，实际 $seeded 不在 [$before, $after]", seeded in before..after)

        assertEquals(earlyMs, library.albums.first().addedMs)
    }

    @Test
    fun circle_punctuationInNameStaysOneCircleAndBindsToAlbum() {
        // 这三个名字来自真机库：旧逻辑把社团名当 CV 名单切，逗号拆成两个社团、括号被吃掉右半边，
        // 专辑挂不上社团，艺术家页第二行于是回退显示 CV
        for (circle in listOf("がるまにオリジナル(乙女)", "HoneyParfum (ハニパル)", "NO YOU, NO LIFE!")) {
            val dir = "[$circle][RJ00000001] 作品"
            val entries =
                (1..2).map { i ->
                    WebDavFileInfo(
                        url = "https://h/$dir/0$i.mp3",
                        name = "0$i.mp3",
                        size = 1000L,
                        parentDirName = dir,
                    ) to
                        WebDavParsedMetadata(
                            title = "T$i",
                            artist = "声优A",
                            album = "作品",
                            albumArtist = circle,
                        )
                }

            val library = WebDavLibraryBuilder.build(entries)

            assertEquals(listOf(circle), library.albumArtists.map { (it.name as Name.Known).raw })
            assertEquals(
                circle,
                ((library.albums.single() as WebDavAlbum).albumArtist as WebDavArtist).name.raw,
            )
        }
    }

    @Test
    fun circle_dlsiteRecordSpellingWinsAndFoldsTagVariantsIntoOneCircle() {
        fun entry(dir: String, tagCircle: String, meta: DoujinMeta?) =
            WebDavFileInfo(
                url = "https://h/$dir/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = dir,
                doujinMeta = meta,
            ) to
                WebDavParsedMetadata(
                    title = "T1",
                    artist = "声优A",
                    album = "作品",
                    albumArtist = tagCircle,
                )

        val library =
            WebDavLibraryBuilder.build(
                listOf(
                    entry("[カナリアレコード][RJ00000001] 作品甲", "[カナリアレコード]", doujin("カナリアレコード")),
                    entry("[カナリアレコード][RJ00000002] 作品乙", "カナリアレコード", doujin("カナリアレコード")),
                )
            )

        assertEquals(1, library.albumArtists.size)
        assertEquals("カナリアレコード", (library.albumArtists.single().name as Name.Known).raw)
        assertTrue(
            library.albums.map { (it as WebDavAlbum).albumArtist }.distinct().single() != null
        )
        assertEquals(2, library.albumArtists.single().explicitAlbums.size)
    }

    @Test
    fun circle_placeholderUnknownTagCreatesNoCircleEntity() {
        // 素材库实测有专辑把 albumartist 标成字面 "Unknown"（占位值）。认了就会在艺术家页造一个
        // 叫 Unknown 的幽灵社团并把作品吸进去；不认时专辑照常产出，只是不挂社团。
        val dir = "[UNKNOWN][RJ00000003] 作品丙"

        fun entry(tagCircle: String, meta: DoujinMeta?) =
            WebDavFileInfo(
                url = "https://h/$dir/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = dir,
                doujinMeta = meta,
            ) to
                WebDavParsedMetadata(
                    title = "T1",
                    artist = "声优A",
                    album = "作品丙",
                    albumArtist = tagCircle,
                )

        val withoutMeta = WebDavLibraryBuilder.build(listOf(entry("Unknown", null)))
        assertEquals(1, withoutMeta.albums.size)
        assertTrue(withoutMeta.albumArtists.isEmpty())

        val withMeta = WebDavLibraryBuilder.build(listOf(entry("UNKNOWN", doujin("匿名希望の背徳"))))
        assertEquals("匿名希望の背徳", (withMeta.albumArtists.single().name as Name.Known).raw)
    }

    @Test
    fun doujinMetaNamesAlbumAndJoinsCircleAndCv() {
        // 复刻 RJ01735453 的场景：裸目录（无标签），解析兜底成 RJ 号，随后抓取到了正式的 dlsite 记录。
        // 期望：专辑名变成正式作品名、社团与真声优都建出实体（从而进入社团页/CV 页），RJ 号假 CV 被剔除。
        val dm =
            DoujinMeta(
                productId = "RJ01716374",
                rjAliases = listOf("RJ01716374", "RJ01735453"),
                title = "【简体中文版】那是，命中注定的恋爱。",
                sellerCircle = "大家一起来翻译",
                origCircle = "Love Fatal",
                origCircleNormkey = normalizeCircleKey("Love Fatal"),
                origCircleId = "RG00000009",
                cv = listOf("金森幸雅"),
                releaseDate = "2026-10-27",
                purchaseDate = "",
                officialPriceJpy = 1980,
                paidJpy = null,
                sections = emptyList(),
                castNames = emptyList(),
                seriesName = "",
                workType = "音声・ASMR",
                onSale = true,
                circleWorkCount = 0,
            )
        val file =
            WebDavFileInfo(
                url = "https://h/RJ01735453/01.wav",
                name = "01.wav",
                size = 10000L,
                parentDirName = "RJ01735453",
                doujinMeta = dm,
            )
        // 无 ID3 标签：album/artist 都兜底成目录号
        val parsed =
            WebDavParsedMetadata(
                title = "01",
                artist = "RJ01735453",
                album = "RJ01735453",
                albumArtist = null,
            )

        val library = WebDavLibraryBuilder.build(listOf(file to parsed), authHeader = null)
        val album = library.albums.single()

        // 专辑显示名 = 正式作品名，不是 RJ 号
        assertEquals("【简体中文版】那是，命中注定的恋爱。", (album.name as Name.Known).raw)
        // 社团实体存在，专辑挂到它上面
        val circle = library.albumArtists.single()
        assertEquals("Love Fatal", (circle.name as Name.Known).raw)
        assertEquals(circle.uid, (album as WebDavAlbum).albumArtist?.uid)
        // CV 实体 = 真声优；RJ 号假 CV 不出现
        assertEquals(listOf("金森幸雅"), album.artists.map { (it.name as Name.Known).raw })
        assertEquals(listOf("金森幸雅"), library.artists.map { (it.name as Name.Known).raw })
        // 歌曲也挂到真声优上，CV 页才能列出这张专辑
        assertEquals(
            listOf("金森幸雅"),
            library.songs.single().artists.map { (it.name as Name.Known).raw },
        )
    }

    private fun doujin(origCircle: String) =
        DoujinMeta(
            productId = "RJ00000001",
            title = "作品",
            sellerCircle = origCircle,
            origCircle = origCircle,
            origCircleNormkey = normalizeCircleKey(origCircle),
            origCircleId = "ca00000001",
            cv = listOf("声优A"),
            releaseDate = "2026-01-01",
            purchaseDate = "2026-01-02",
            officialPriceJpy = 1000,
            paidJpy = 1000,
            sections = emptyList(),
            castNames = emptyList(),
            seriesName = "",
            workType = "",
            onSale = true,
            circleWorkCount = 1,
        )

    @Test
    fun genre_dlsiteRecordWithoutTagGenresFeedsGenrePage() {
        // 复刻手动输 RJ 号抓取的场景：音频文件无流派标签，dlsite.json 带官方分类。
        // 期望：流派实体建出来（流派页能找到这张专辑），song.genres 挂上官方分类，
        // 与社团/CV 的注入路径同构——这是「手动抓取后流派页找不到」的回归锁。
        val dm = doujin("Love Fatal").copy(genres = listOf("オーディオドラマ", "乙女ゲーム"))
        val dir = "[Love Fatal][RJ00000001] 作品"
        val entries =
            (1..2).map { i ->
                WebDavFileInfo(
                    url = "https://h/$dir/0$i.mp3",
                    name = "0$i.mp3",
                    size = 1000L,
                    parentDirName = dir,
                    doujinMeta = dm,
                ) to
                    WebDavParsedMetadata(
                        title = "T$i",
                        artist = "声优A",
                        album = "作品",
                        albumArtist = "Love Fatal",
                    )
            }

        val library = WebDavLibraryBuilder.build(entries)

        val genreNames = library.genres.map { (it.name as Name.Known).raw }.sorted()
        assertEquals(listOf("オーディオドラマ", "乙女ゲーム"), genreNames)
        for (song in library.songs) {
            assertEquals(genreNames, song.genres.map { (it.name as Name.Known).raw }.sorted())
        }
        val genre = library.genres.first()
        assertEquals(2, genre.songs.size)
        assertEquals(listOf("作品"), genre.songs.map { it.album.name.rawName }.distinct())
    }

    @Test
    fun genre_dlsiteRecordWinsOverTagGenre_andTagIsFallback() {
        // 记录带官方分类时标签流派不进流派页（口径统一：官方分类优先）；记录没带时标签兜底。
        val dir = "[Love Fatal][RJ00000001] 作品"

        fun entry(meta: DoujinMeta?, tagGenre: String) =
            WebDavFileInfo(
                url = "https://h/$dir/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = dir,
                doujinMeta = meta,
            ) to
                WebDavParsedMetadata(
                    title = "T1",
                    artist = "声优A",
                    album = "作品",
                    albumArtist = "Love Fatal",
                    genre = tagGenre,
                )

        val withRecord =
            WebDavLibraryBuilder.build(
                listOf(entry(doujin("Love Fatal").copy(genres = listOf("オーディオドラマ")), "TagGenre"))
            )
        assertEquals(listOf("オーディオドラマ"), withRecord.genres.map { (it.name as Name.Known).raw })
        assertEquals("オーディオドラマ", withRecord.songs.single().genres.single().name.rawName)

        val withoutRecordGenres =
            WebDavLibraryBuilder.build(
                listOf(entry(doujin("Love Fatal").copy(genres = emptyList()), "TagGenre"))
            )
        assertEquals(
            listOf("TagGenre"),
            withoutRecordGenres.genres.map { (it.name as Name.Known).raw },
        )
        assertEquals("TagGenre", withoutRecordGenres.songs.single().genres.single().name.rawName)

        val withoutMeta = WebDavLibraryBuilder.build(listOf(entry(null, "TagGenre")))
        assertEquals(listOf("TagGenre"), withoutMeta.genres.map { (it.name as Name.Known).raw })
    }

    @Test
    fun circle_translationGroupSellerNeverCreatesGhostCircle() {
        val dmOnlyTranslation =
            doujin(origCircle = "").copy(
                origCircle = "",
                origCircleNormkey = "",
                sellerCircle = "大家一起来翻译",
            )
        val zipTrackWithRealTag =
            WebDavFileInfo(
                url = "yorune-zip://https%3A%2F%2Fh%2F%5BYou%E2%89%92Tr%C3%A4ncey%5D%5BRJ01687120%5D.zip!/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "",
                doujinMeta = dmOnlyTranslation,
            ) to
                WebDavParsedMetadata(
                    title = "T1",
                    artist = "ゆうvoice",
                    album = "作品A",
                    albumArtist = "You≒Träncey",
                )
        val unknownOrigNoValidTag =
            WebDavFileInfo(
                url = "https://h/[UNKNOWN][RJ01335448] 作品B/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "[UNKNOWN][RJ01335448] 作品B",
                doujinMeta = dmOnlyTranslation,
            ) to
                WebDavParsedMetadata(
                    title = "T2",
                    artist = "杏くん",
                    album = "作品B",
                    albumArtist = "大家一起来翻译",
                )

        val library = WebDavLibraryBuilder.build(listOf(zipTrackWithRealTag, unknownOrigNoValidTag))
        val circleNames = library.albumArtists.map { (it.name as Name.Known).raw }
        assertEquals(listOf("You≒Träncey"), circleNames)
    }

    @Test
    fun albumCover_canonicalCoverWinsOverSingleBonusTrackAndUnifiesAllSongs() {
        val bonusCoverUrl = "https://h/RJ01753389/%E7%89%B9%E5%85%B8/%E9%AB%98%E6%B8%85%E6%8F%92%E5%9C%96.png"
        val mainCoverUrl = "https://h/RJ01753389/cover.jpg"
        // 故意把仅 1 首的特典轨排在列表最前，模拟 RJ01753389 原本被 distinct() 抢走主封面的场景
        val bonusTrack =
            WebDavFileInfo(
                url = "https://h/RJ01753389/%E7%89%B9%E5%85%B8/bonus.flac",
                name = "bonus.flac",
                size = 1000L,
                parentDirName = "特典",
                coverUrl = bonusCoverUrl,
            ) to
                WebDavParsedMetadata(
                    title = "Bonus",
                    artist = "一介",
                    album = "惡霸領主",
                    albumArtist = "繁星祭話",
                    rjCode = "RJ01753389",
                )
        val mainTracks =
            (1..7).map { i ->
                WebDavFileInfo(
                    url = "https://h/RJ01753389/0$i.flac",
                    name = "0$i.flac",
                    size = 1000L,
                    parentDirName = "RJ01753389",
                    coverUrl = mainCoverUrl,
                ) to
                    WebDavParsedMetadata(
                        title = "Track $i",
                        artist = "一介",
                        album = "惡霸領主",
                        albumArtist = "繁星祭話",
                        rjCode = "RJ01753389",
                    )
            }

        val library = WebDavLibraryBuilder.build(listOf(bonusTrack) + mainTracks)
        assertEquals(1, library.albums.size)
        val album = library.albums.single()
        val albumCoverUrls = album.covers.covers.filterIsInstance<WebDavCover>().map { it.url }
        assertEquals(listOf(mainCoverUrl), albumCoverUrls)
        // 所有 8 首曲目（含特典轨）统一使用规范主封面，详情页与播放页不再封面割裂
        val songCoverUrls = library.songs.mapNotNull { (it.cover as? WebDavCover)?.url }.distinct()
        assertEquals(listOf(mainCoverUrl), songCoverUrls)
    }
}
