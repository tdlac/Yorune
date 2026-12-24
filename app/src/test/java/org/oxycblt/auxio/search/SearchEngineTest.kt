/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SearchEngineTest.kt is part of Auxio.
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

package org.oxycblt.auxio.search

import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.tag.Name

class SearchEngineTest {
    private val engine = SearchEngineImpl(mockk(relaxed = true))

    @Before
    fun setUp() {
        SeriesResolver.invalidateCache()
    }

    // --- Minimal test doubles ---

    private fun knownName(raw: String, sort: String? = null) =
        mockk<Name.Known>(relaxed = true) {
            every { this@mockk.raw } returns raw
            every { this@mockk.sort } returns sort
        }

    private fun song(raw: String, sort: String? = null, fileName: String? = null) =
        mockk<Song>(relaxed = true) {
            every { this@mockk.name } returns knownName(raw, sort)
            every { path } returns
                mockk<Path>(relaxed = true) { every { this@mockk.name } returns fileName }
        }

    private fun artist(raw: String, sort: String? = null) =
        mockk<Artist>(relaxed = true) { every { this@mockk.name } returns knownName(raw, sort) }

    private fun genre(raw: String) =
        mockk<Genre>(relaxed = true) { every { this@mockk.name } returns knownName(raw) }

    private fun playlist(raw: String) =
        mockk<Playlist>(relaxed = true) { every { this@mockk.name } returns knownName(raw) }

    private fun meta(
        productId: String = "RJ00000001",
        rjAliases: List<String> = emptyList(),
        cv: List<String> = emptyList(),
        castNames: List<String> = emptyList(),
        characters: List<DoujinCharacter> = emptyList(),
        seriesName: String = "",
    ) =
        DoujinMeta(
            productId = productId,
            rjAliases = rjAliases,
            title = "",
            sellerCircle = "",
            origCircle = "",
            origCircleNormkey = normalizeCircleKey(""),
            origCircleId = "",
            cv = cv,
            releaseDate = "",
            purchaseDate = "",
            officialPriceJpy = null,
            paidJpy = null,
            sections = emptyList(),
            castNames = castNames,
            seriesName = seriesName,
            workType = "",
            onSale = null,
            circleWorkCount = 0,
            characters = characters,
        )

    private fun album(
        raw: String,
        meta: DoujinMeta? = null,
        rjCode: String? = null,
        sort: String? = null,
    ): Album =
        mockk<WebDavAlbum>(relaxed = true) {
            every { this@mockk.uid } returns
                (Music.UID.auxio('a', UUID.randomUUID()) ?: error("UID creation failed"))
            every { this@mockk.name } returns knownName(raw, sort)
            every { this@mockk.dates } returns null
            every { this@mockk.doujinMeta } returns meta
            every { this@mockk.rjCode } returns rjCode
        }

    private fun fullItems() =
        SearchEngine.Items(
            songs = listOf(song("Moonlight Sonata", fileName = "moon.mp3"), song("Sunshine")),
            albums = listOf(album("Moonlight Album"), album("Sunshine Album")),
            artists = listOf(artist("Moonlight Artist"), artist("Sunshine Artist")),
            albumArtists = listOf(artist("Moonlight Circle"), artist("Sunshine Circle")),
            genres = listOf(genre("Moonlight Genre"), genre("Sunshine Genre")),
            playlists = listOf(playlist("Moonlight Playlist"), playlist("Sunshine Playlist")),
        )

    private fun assertAllEmpty(result: SearchEngine.Items) {
        assertNull(result.songs)
        assertNull(result.albums)
        assertNull(result.artists)
        assertNull(result.albumArtists)
        assertNull(result.genres)
        assertNull(result.playlists)
    }

    // --- Blank queries and empty libraries ---

    @Test
    fun empty_library_with_empty_query_returns_empty_results() =
        runBlocking {
            assertAllEmpty(engine.search(SearchEngine.Items(), ""))
            assertAllEmpty(
                engine.search(
                    SearchEngine.Items(
                        songs = emptyList(),
                        albums = emptyList(),
                        artists = emptyList(),
                        albumArtists = emptyList(),
                        genres = emptyList(),
                        playlists = emptyList(),
                    ),
                    "anything",
                )
            )
        }

    @Test
    fun whitespace_only_query_returns_no_matches() =
        runBlocking {
            val result = engine.search(fullItems(), "   ")
            assertAllEmpty(result)
        }

    @Test
    fun empty_query_returns_all_items_unchanged() =
        runBlocking {
            val result = engine.search(fullItems(), "")
            assertEquals(2, result.songs?.size)
            assertEquals(2, result.albums?.size)
            assertEquals(2, result.artists?.size)
            assertEquals(2, result.albumArtists?.size)
            assertEquals(2, result.genres?.size)
            assertEquals(2, result.playlists?.size)
        }

    // --- Exact / fuzzy name matches ---

    @Test
    fun album_name_matches_exact_and_partial_queries() =
        runBlocking {
            val target = album("月と猫の約束")
            val other = album("夏の海の記録")
            val input = SearchEngine.Items(albums = listOf(target, other))

            assertEquals(listOf(target), engine.search(input, "月と猫の約束").albums)
            assertEquals(listOf(target), engine.search(input, "猫の約束").albums)
            assertNull(engine.search(input, "冬の街").albums)
        }

    @Test
    fun song_matches_by_name_sort_name_and_filename() =
        runBlocking {
            val byTitle = song("夜明けのメロディ", fileName = "01.mp3")
            val byFile = song("Untitled", fileName = "RJ01234567_track02.mp3")
            val bySort = song("Track A", sort = "Hidden Sort Key", fileName = "a.mp3")
            val other = song("Silence", fileName = "z.mp3")
            val input = SearchEngine.Items(songs = listOf(byTitle, byFile, bySort, other))

            assertEquals(listOf(byTitle), engine.search(input, "メロディ").songs)
            assertEquals(listOf(byFile), engine.search(input, "RJ01234567").songs)
            assertEquals(listOf(bySort), engine.search(input, "hidden sort").songs)
        }

    @Test
    fun artists_genres_and_playlists_match_their_names() =
        runBlocking {
            val artistHit = artist("Hikari")
            val genreHit = genre("Synthwave")
            val playlistHit = playlist("Night Drive")
            val input =
                SearchEngine.Items(
                    artists = listOf(artistHit, artist("Nocturne")),
                    genres = listOf(genreHit, genre("Ambient")),
                    playlists = listOf(playlistHit, playlist("Morning")),
                )

            val byArtist = engine.search(input, "hikari")
            assertEquals(listOf(artistHit), byArtist.artists)
            assertNull(byArtist.genres)
            assertNull(byArtist.playlists)

            val byGenre = engine.search(input, "SYNTH")
            assertEquals(listOf(genreHit), byGenre.genres)
            assertNull(byGenre.artists)

            val byPlaylist = engine.search(input, "drive")
            assertEquals(listOf(playlistHit), byPlaylist.playlists)
            assertNull(byPlaylist.genres)
        }

    @Test
    fun circle_name_matches_album_artists() =
        runBlocking {
            val circle = artist("夜の工房")
            val other = artist("星屑堂")
            val input = SearchEngine.Items(albumArtists = listOf(circle, other))

            assertEquals(listOf(circle), engine.search(input, "工房").albumArtists)
            assertEquals(listOf(circle), engine.search(input, "夜の").albumArtists)
            assertNull(engine.search(input, "不存在").albumArtists)
        }

    // --- Doujin metadata matches ---

    @Test
    fun rj_code_product_id_and_aliases_match_albums() =
        runBlocking {
            val target =
                album(
                    "WorkFolder",
                    meta =
                        meta(
                            productId = "RJ01716374",
                            rjAliases = listOf("RJ01735453", "RJ01716374"),
                        ),
                    rjCode = "RJ01735453",
                )
            val other = album("OtherFolder", meta = meta(productId = "RJ09999999"))
            val input = SearchEngine.Items(albums = listOf(target, other))

            assertEquals(listOf(target), engine.search(input, "RJ01735453").albums)
            assertEquals(listOf(target), engine.search(input, "RJ01716374").albums)
            assertEquals(listOf(target), engine.search(input, "1735453").albums)
            assertNull(engine.search(input, "RJ00000000").albums)
        }

    @Test
    fun cv_matches_with_whitespace_fullwidth_and_case_variants() =
        runBlocking {
            val target =
                album(
                    "A",
                    meta =
                        meta(
                            productId = "RJ10000001",
                            cv = listOf("三橋 渡", "小宮　郁", "KAITO"),
                        ),
                )
            val other =
                album("B", meta = meta(productId = "RJ10000002", cv = listOf("不知火 蓮")))
            val input = SearchEngine.Items(albums = listOf(target, other))

            assertEquals(listOf(target), engine.search(input, "三橋渡").albums)
            assertEquals(listOf(target), engine.search(input, "小宮郁").albums)
            assertEquals(listOf(target), engine.search(input, "小宮　郁").albums)
            assertEquals(listOf(target), engine.search(input, "kaito").albums)
            assertEquals(listOf(other), engine.search(input, "不知火莲").albums)
        }

    @Test
    fun character_names_and_extracted_aliases_match_albums() =
        runBlocking {
            val target =
                album(
                    "A",
                    meta =
                        meta(
                            productId = "RJ20000001",
                            characters =
                                listOf(DoujinCharacter("KAITO（本郷快斗）", "歌い手")),
                            castNames = listOf("高畠 雷斗"),
                        ),
                )
            val other =
                album(
                    "B",
                    meta =
                        meta(
                            productId = "RJ20000002",
                            characters = listOf(DoujinCharacter("霧島 咲", "主人公")),
                        ),
                )
            val input = SearchEngine.Items(albums = listOf(target, other))

            assertEquals(listOf(target), engine.search(input, "KAITO").albums)
            assertEquals(listOf(target), engine.search(input, "本郷快斗").albums)
            assertEquals(listOf(target), engine.search(input, "本乡 快斗").albums)
            assertEquals(listOf(target), engine.search(input, "高畠雷斗").albums)
            assertEquals(listOf(other), engine.search(input, "霧島咲").albums)
        }

    @Test
    fun series_name_matches_with_identity_key_variants() =
        runBlocking {
            val target =
                album("A", meta = meta(productId = "RJ30000001", seriesName = "小宮 郁の物語"))
            val other =
                album("B", meta = meta(productId = "RJ30000002", seriesName = "別の物語"))
            val input = SearchEngine.Items(albums = listOf(target, other))

            assertEquals(listOf(target), engine.search(input, "小宮郁").albums)
            assertEquals(listOf(target), engine.search(input, "小宫　郁").albums)
            assertNull(engine.search(input, "未知系列").albums)
        }

    // --- Mode isolation, normalization, special characters ---

    @Test
    fun music_type_selection_returns_only_the_target_collection() =
        runBlocking {
            val modes =
                listOf(
                    MusicType.SONGS,
                    MusicType.ALBUMS,
                    MusicType.ALBUM_ARTISTS,
                    MusicType.ARTISTS,
                    MusicType.GENRES,
                    MusicType.PLAYLISTS,
                )
            val all = fullItems()

            for (mode in modes) {
                val input =
                    SearchEngine.Items(
                        songs = all.songs.takeIf { mode == MusicType.SONGS },
                        albums = all.albums.takeIf { mode == MusicType.ALBUMS },
                        albumArtists = all.albumArtists.takeIf { mode == MusicType.ALBUM_ARTISTS },
                        artists = all.artists.takeIf { mode == MusicType.ARTISTS },
                        genres = all.genres.takeIf { mode == MusicType.GENRES },
                        playlists = all.playlists.takeIf { mode == MusicType.PLAYLISTS },
                    )
                val result = engine.search(input, "Moonlight")
                assertEquals(if (mode == MusicType.SONGS) 1 else 0, result.songs?.size ?: 0)
                assertEquals(if (mode == MusicType.ALBUMS) 1 else 0, result.albums?.size ?: 0)
                assertEquals(if (mode == MusicType.ALBUM_ARTISTS) 1 else 0, result.albumArtists?.size ?: 0)
                assertEquals(if (mode == MusicType.ARTISTS) 1 else 0, result.artists?.size ?: 0)
                assertEquals(if (mode == MusicType.GENRES) 1 else 0, result.genres?.size ?: 0)
                assertEquals(if (mode == MusicType.PLAYLISTS) 1 else 0, result.playlists?.size ?: 0)
                assertEquals(mode == MusicType.SONGS, result.songs != null)
                assertEquals(mode == MusicType.ALBUMS, result.albums != null)
                assertEquals(mode == MusicType.ALBUM_ARTISTS, result.albumArtists != null)
                assertEquals(mode == MusicType.ARTISTS, result.artists != null)
                assertEquals(mode == MusicType.GENRES, result.genres != null)
                assertEquals(mode == MusicType.PLAYLISTS, result.playlists != null)
            }
        }

    @Test
    fun case_insensitive_and_normalized_name_matches() =
        runBlocking {
            val cafe = album("Café Noir")
            val hyphenated = album("A-B")
            val input = SearchEngine.Items(albums = listOf(cafe, hyphenated))

            assertEquals(listOf(cafe), engine.search(input, "CAFÉ").albums)
            assertEquals(listOf(cafe), engine.search(input, "cafe").albums)
            assertEquals(listOf(hyphenated), engine.search(input, "ab").albums)
        }

    @Test
    fun special_character_queries_do_not_crash_and_return_no_matches() =
        runBlocking {
            val input =
                SearchEngine.Items(
                    songs = listOf(song("Plain Song", fileName = "plain.mp3")),
                    albums = listOf(album("Plain Album", meta = meta(productId = "RJ12345678"))),
                    artists = listOf(artist("Plain Artist")),
                )

            for (query in listOf("[", "(.*)", "&&&", "\\", "%%%")) {
                assertAllEmpty(engine.search(input, query))
            }
        }
}
