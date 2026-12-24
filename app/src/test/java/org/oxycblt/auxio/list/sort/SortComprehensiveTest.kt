/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SortComprehensiveTest.kt is part of Auxio.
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

import android.net.Uri
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlin.random.Random
import org.junit.After
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.webdav.WebDavDiscOverrideManager
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.Placeholder

/**
 * Contract-level coverage of [Sort]: every [Sort.Mode] under both [Sort.Direction]s must induce a
 * strict weak order (so TimSort can never raise "Comparison method violates its general
 * contract!"), integer codes must round-trip, and missing/CJK/English metadata must degrade
 * deterministically.
 *
 * The modes expose mutating sort methods rather than a [Comparator], so the pairwise order oracle
 * below reconstructs a comparison sign from two 2-element stable sorts: if `a` wins in both
 * `[a, b]` and `[b, a]` they are equivalent (0), if each wins only when it comes first the relation
 * is non-antisymmetric (rejected). On top of that, large shuffled lists with many tied keys exercise
 * TimSort's merge paths directly.
 */
class SortComprehensiveTest {
    @Before
    fun isolateSingletons() {
        fixture = buildFixture()
        mockkObject(DoujinAggregator)
        every { DoujinAggregator.metaOf(any()) } answers
            { fixture.metaByUid[firstArg<Album>().uid.toString()] }
        every { DoujinAggregator.circleOf(any()) } answers
            { fixture.circlesByUid[firstArg<Album>().uid.toString()] }
        // ByDisc / ByTrack / ByNatural go through the natural comparator, which asks the override
        // manager before falling back to embedded tags and filenames.
        mockkObject(WebDavDiscOverrideManager)
        every { WebDavDiscOverrideManager.getTrackOverride(any(), any(), any()) } returns null
    }

    @After
    fun restoreSingletons() {
        unmockkObject(DoujinAggregator)
        unmockkObject(WebDavDiscOverrideManager)
        clearAllMocks()
    }

    @Test
    fun intCode_roundTripsEveryModeAndDirection() {
        assertEquals(15, ALL_MODES.size)
        for (mode in ALL_MODES) {
            assertEquals(mode, Sort.Mode.fromIntCode(mode.intCode))
            for (direction in Sort.Direction.entries) {
                val sort = Sort(mode, direction)
                assertEquals("Round-trip failed for $sort", sort, Sort.fromIntCode(sort.intCode))
            }
        }
    }

    @Test
    fun intCode_allModeAndSortCodesAreUnique() {
        val modeCodes = ALL_MODES.map { it.intCode }
        assertEquals(modeCodes.size, modeCodes.toSet().size)
        val sortCodes = ALL_MODES.flatMap { mode ->
            Sort.Direction.entries.map { Sort(mode, it).intCode }
        }
        assertEquals(sortCodes.size, sortCodes.toSet().size)
        for (mode in ALL_MODES) {
            assertEquals(
                mode.intCode.shl(1) or 1,
                Sort(mode, Sort.Direction.ASCENDING).intCode,
            )
            assertEquals(
                mode.intCode.shl(1),
                Sort(mode, Sort.Direction.DESCENDING).intCode,
            )
        }
        // Every mode referenced by any UI vocabulary must be decodable.
        val vocabulary =
            listOf(
                Sort.Mode.SONG_MODES,
                Sort.Mode.ALBUM_MODES,
                Sort.Mode.GROUP_MODES,
                Sort.Mode.CIRCLE_MODES,
                Sort.Mode.UNIFIED_MODES,
            ).flatten().toSet()
        assertTrue(vocabulary.all { it in ALL_MODES })
    }

    @Test
    fun fromIntCode_returnsNullForInvalidCodesAndSupportsSafeFallback() {
        val invalid = listOf(0, 1, 2, -1, -2, Int.MIN_VALUE, Int.MAX_VALUE, 0x1234, 0xFFFF)
        for (code in invalid) {
            assertNull("Sort.fromIntCode($code)", Sort.fromIntCode(code))
            assertNull("Mode.fromIntCode($code)", Sort.Mode.fromIntCode(code))
        }
        for (mode in ALL_MODES) {
            assertNull(Sort.fromIntCode(-mode.intCode.shl(1) or 1))
            assertNull(Sort.Mode.fromIntCode(-mode.intCode))
        }
        // Callers fall back to a known-good sort when persisted state is corrupt.
        val fallback = Sort.fromIntCode(0xDEADBEEF.toInt()) ?: Sort(
            Sort.Mode.ByName,
            Sort.Direction.ASCENDING,
        )
        assertEquals(Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING), fallback)
    }

    @Test
    fun allSongModes_satisfyStrictWeakOrderInBothDirections() {
        for (mode in ALL_MODES) {
            for (direction in Sort.Direction.entries) {
                assertStrictWeakOrder("songs/$mode/$direction", fixture.songs) {
                    Sort(mode, direction).songs(it)
                }
            }
        }
    }

    @Test
    fun allAlbumModes_satisfyStrictWeakOrderInBothDirections() {
        assertEquals(
            ALL_MODES.toSet() - setOf(
                Sort.Mode.ByAlbum,
                Sort.Mode.ByDisc,
                Sort.Mode.ByTrack,
                Sort.Mode.ByNatural,
            ),
            ALBUM_MODES.toSet(),
        )
        for (mode in ALBUM_MODES) {
            for (direction in Sort.Direction.entries) {
                assertStrictWeakOrder("albums/$mode/$direction", fixture.albums) {
                    Sort(mode, direction).albums(it)
                }
            }
        }
    }

    @Test
    fun groupModes_satisfyStrictWeakOrderForArtistsGenresPlaylists() {
        for (mode in GROUP_MODES) {
            for (direction in Sort.Direction.entries) {
                assertStrictWeakOrder("artists/$mode/$direction", fixture.artists) {
                    Sort(mode, direction).artists(it)
                }
                assertStrictWeakOrder("genres/$mode/$direction", fixture.genres) {
                    Sort(mode, direction).genres(it)
                }
                assertStrictWeakOrder("playlists/$mode/$direction", fixture.playlists) {
                    Sort(mode, direction).playlists(it)
                }
            }
        }
    }

    @Test
    fun doujinArtistModes_satisfyStrictWeakOrderInBothDirections() {
        assertEquals(
            ARTIST_MODES.toSet() - GROUP_MODES.toSet(),
            setOf(Sort.Mode.BySpend, Sort.Mode.ByWorkCount),
        )
        for (mode in listOf(Sort.Mode.BySpend, Sort.Mode.ByWorkCount)) {
            for (direction in Sort.Direction.entries) {
                assertStrictWeakOrder("songs/$mode/$direction", fixture.songs) {
                    Sort(mode, direction).songs(it)
                }
                assertStrictWeakOrder("albums/$mode/$direction", fixture.albums) {
                    Sort(mode, direction).albums(it)
                }
                assertStrictWeakOrder("artists/$mode/$direction", fixture.artists) {
                    Sort(mode, direction).artists(it)
                }
            }
        }
    }

    @Test
    fun timSort_neverThrowsOnLargeTiedInputsForEverySupportedMode() {
        // 36+ items exceeds TimSort's MIN_MERGE=32 threshold so merge paths run without bloating
        // MockK's call-recording heap across 30+ sort passes.
        val songs = (0 until 4).flatMap { copy ->
            fixture.songs.mapIndexed { index, s ->
                song(
                    text = (s.name as Name.Known).raw,
                    parent = s.album,
                    trackNo = s.track,
                    discNo = s.disc,
                    duration = s.durationMs,
                    added = s.addedMs,
                    artists = s.artists,
                    fileName = s.uri.toString().substringAfterLast('/'),
                    tag = "big-song-$copy-$index",
                )
            }
        }
        val albums = (0 until 9).flatMap { copy ->
            fixture.albums.mapIndexed { index, a ->
                album(
                    text = labels(listOf(a)).single(),
                    dates = a.dates,
                    tracks = a.songs.toList(),
                    duration = a.durationMs,
                    added = a.addedMs,
                    artists = a.artists,
                    tag = "big-album-$copy-$index",
                )
            }
        }
        val artists = (0 until 7).flatMap { copy ->
            fixture.artists.mapIndexed { index, a ->
                artist(
                    text = labels(listOf(a)).single(),
                    tracks = a.songs.toList(),
                    duration = a.durationMs,
                    explicit = a.explicitAlbums.toList(),
                    implicit = a.implicitAlbums.toList(),
                    tag = "big-artist-$copy-$index",
                )
            }
        }
        for (direction in Sort.Direction.entries) {
            for (mode in ALL_MODES) {
                assertTimSortStable("songs/$mode/$direction", songs) {
                    Sort(mode, direction).songs(it)
                }
                clearAllMocks(answers = false, recordedCalls = true, childMocks = false)
            }
            for (mode in ALBUM_MODES) {
                assertTimSortStable("albums/$mode/$direction", albums) {
                    Sort(mode, direction).albums(it)
                }
                clearAllMocks(answers = false, recordedCalls = true, childMocks = false)
            }
            for (mode in ARTIST_MODES) {
                assertTimSortStable("artists/$mode/$direction", artists) {
                    Sort(mode, direction).artists(it)
                }
                clearAllMocks(answers = false, recordedCalls = true, childMocks = false)
            }
        }
    }

    @Test
    fun unsupportedModes_throwNotImplementedError() {
        assertEquals(ARTIST_MODES.size + 5, ALL_MODES.size)
        for (direction in Sort.Direction.entries) {
            for (mode in ALL_MODES - ALBUM_MODES.toSet()) {
                assertThrows(NotImplementedError::class.java) {
                    Sort(mode, direction).albums(fixture.albums)
                }
            }
            for (mode in ALL_MODES - ARTIST_MODES.toSet()) {
                assertThrows(NotImplementedError::class.java) {
                    Sort(mode, direction).artists(fixture.artists)
                }
            }
            for (mode in ALL_MODES - GROUP_MODES.toSet()) {
                assertThrows(NotImplementedError::class.java) {
                    Sort(mode, direction).genres(fixture.genres)
                }
                assertThrows(NotImplementedError::class.java) {
                    Sort(mode, direction).playlists(fixture.playlists)
                }
            }
        }
    }

    @Test
    fun missingDatesAndTracks_sortDeterministicallyInBothDirections() {
        val undated = fixture.albums.first { it.dates == null }
        val dated = fixture.albums.first { it.dates != null }
        val albumPair = listOf(dated, undated)
        // compareValues treats null as smaller than any non-null key.
        assertEquals(
            listOf(undated, dated),
            Sort(Sort.Mode.ByDate, Sort.Direction.ASCENDING).albums(albumPair),
        )
        assertEquals(
            listOf(dated, undated),
            Sort(Sort.Mode.ByDate, Sort.Direction.DESCENDING).albums(albumPair),
        )

        val discTwo = Disc(2, null)
        val withDisc = song("With disc", dated, discNo = discTwo, tag = "with-disc")
        val noDisc = song("No disc", dated, trackNo = 3, discNo = null, tag = "no-disc")
        val discOne = song("Disc one", undated, discNo = Disc(1, null), tag = "disc-one")
        val discCases = listOf(withDisc, noDisc, discOne)
        for (mode in listOf(Sort.Mode.ByDisc, Sort.Mode.ByTrack, Sort.Mode.ByNatural)) {
            for (direction in Sort.Direction.entries) {
                val sorted = Sort(mode, direction).songs(discCases)
                // The final stable `sortBy { it.disc }` is direction-independent: null disc always leads.
                assertNull(sorted.first().disc)
                assertEquals(discTwo, sorted.last().disc)
            }
        }

        val untagged = listOf(
            song("A", dated, trackNo = null, fileName = "01_A.mp3", tag = "nt1"),
            song("B", dated, trackNo = null, fileName = "02_B.mp3", tag = "nt2"),
            song("C", dated, trackNo = null, fileName = "03_C.mp3", tag = "nt3"),
        )
        val asc = Sort(Sort.Mode.ByTrack, Sort.Direction.ASCENDING).songs(untagged.reversed())
        val desc = Sort(Sort.Mode.ByTrack, Sort.Direction.DESCENDING).songs(untagged)
        assertEquals(asc.reversed(), desc)
    }

    @Test
    fun missingAlbumAndUnknownNames_neverBreakAnySongMode() {
        val bareAlbum =
            album("Ignored", unknownName = true, tag = "bare-album")
        val deficient = listOf(
            song("", bareAlbum, fileName = "a.mp3", tag = "d1"),
            song("English Title", bareAlbum, fileName = "b.mp3", tag = "d2"),
            song("日本語タイトル", bareAlbum, fileName = "c.mp3", tag = "d3"),
            song("中文曲目", bareAlbum, fileName = "d.mp3", tag = "d4"),
            song("Track99", bareAlbum, fileName = "e.mp3", tag = "d5"),
            song("Zzz", bareAlbum, fileName = "f.mp3", tag = "d6"),
        )
        for (mode in ALL_MODES) {
            for (direction in Sort.Direction.entries) {
                assertStrictWeakOrder("deficient/$mode/$direction", deficient) {
                    Sort(mode, direction).songs(it)
                }
                assertTimSortStable("deficient-list/$mode/$direction", deficient + deficient + deficient) {
                    Sort(mode, direction).songs(it)
                }
            }
        }
    }

    @Test
    fun mixedCjkEnglishAndNumericNames_sortConsistentlyInBothDirections() {
        val titles =
            listOf("Album 10", "Album 2", "社团B", "あらすじ", "English Mix", "中文标题", "Zzz", "α-beta")
        val sortedTitles = titles.sorted()
        val testAlbums = titles.map { album(it, tag = "name-$it") }
        val testArtists = titles.map { artist(it, tag = "name-$it") }
        val testGenres = titles.map { genre(it, tag = "name-$it") }
        val testPlaylists = titles.map { playlist(it, tag = "name-$it") }
        val testSongs = titles.map { song(it, testAlbums[0], tag = "name-$it") }

        for (direction in Sort.Direction.entries) {
            val expected = if (direction == Sort.Direction.ASCENDING) sortedTitles else sortedTitles.reversed()
            assertEquals(expected, labels(Sort(Sort.Mode.ByName, direction).albums(testAlbums)))
            assertEquals(expected, labels(Sort(Sort.Mode.ByName, direction).artists(testArtists)))
            assertEquals(expected, labels(Sort(Sort.Mode.ByName, direction).genres(testGenres)))
            assertEquals(expected, labels(Sort(Sort.Mode.ByName, direction).playlists(testPlaylists)))
            assertEquals(expected, labels(Sort(Sort.Mode.ByName, direction).songs(testSongs)))
        }
    }

    @Test
    fun ascendingAndDescending_reverseUniquePrimaryKeysAndKeepTieBreaks() {
        // Distinct primary keys (durations 120s, 180s, 60s, 0s, 300s, 240s).
        val varied = listOf(
            fixture.songs[0],
            fixture.songs[1],
            fixture.songs[2],
            fixture.songs[4],
            fixture.songs[5],
            fixture.songs[7],
        )
        val ascDuration = Sort(Sort.Mode.ByDuration, Sort.Direction.ASCENDING).songs(varied)
        val descDuration = Sort(Sort.Mode.ByDuration, Sort.Direction.DESCENDING).songs(varied)
        assertEquals(ascDuration.reversed(), descDuration)

        val defA = song("A", fixture.albums[0], duration = 60_000L, tag = "tie-a")
        val defB = song("B", fixture.albums[0], duration = 60_000L, tag = "tie-b")
        for (direction in Sort.Direction.entries) {
            // Stable primary sort preserves the name tie-break in both directions.
            assertEquals(
                listOf("A", "B"),
                labels(Sort(Sort.Mode.ByDuration, direction).songs(listOf(defB, defA))),
            )
        }

        val sameDate = Date.from("2020-01-01")!!
        val albumLow = album("Alpha", dates = Date.Range(sameDate, sameDate), tag = "tb-low")
        val albumHigh = album("Beta", dates = Date.Range(sameDate, sameDate), tag = "tb-high")
        val sLow = song("X", albumLow, tag = "tb-x")
        val sHigh = song("X", albumHigh, tag = "tb-y")
        for (direction in Sort.Direction.entries) {
            // ByDate's secondary key is `sortByDescending { it.album.name }` in both directions.
            assertEquals(
                listOf(sHigh, sLow),
                Sort(Sort.Mode.ByDate, direction).songs(listOf(sLow, sHigh)),
            )
        }
    }

    @Test
    fun parentDateAndDateAdded_foldMissingMetadataConsistently() {
        val earlyAlbum = album("Early", dates = dateRange("2018-05-01"), tag = "p-early")
        val lateAlbum = album("Late", dates = dateRange("2024-01-02"), tag = "p-late")
        val earlySong = song("Early song", earlyAlbum, added = 1_000L, tag = "p-early-s")
        val lateSong = song("Late song", lateAlbum, added = 9_000L, tag = "p-late-s")

        val emptyArtist = artist("无曲", tag = "p-empty-a")
        val earlyArtist = artist("早", tracks = listOf(earlySong), tag = "p-early-a")
        val lateArtist = artist("晚", tracks = listOf(lateSong), tag = "p-late-a")
        val emptyGenre = genre("空流派", tag = "p-empty-g")
        val earlyGenre = genre("早流派", tracks = listOf(earlySong), tag = "p-early-g")
        val lateGenre = genre("晚流派", tracks = listOf(lateSong), tag = "p-late-g")
        val emptyPlaylist = playlist("空歌单", tag = "p-empty-p")
        val earlyPlaylist = playlist("早歌单", tracks = listOf(earlySong), tag = "p-early-p")
        val latePlaylist = playlist("晚歌单", tracks = listOf(lateSong), tag = "p-late-p")

        for (direction in Sort.Direction.entries) {
            val expectedDates = if (direction == Sort.Direction.ASCENDING) {
                listOf("无曲", "早", "晚")
            } else {
                listOf("晚", "早", "无曲")
            }
            assertEquals(
                expectedDates,
                labels(Sort(Sort.Mode.ByDate, direction).artists(listOf(lateArtist, earlyArtist, emptyArtist))),
            )
            assertEquals(
                expectedDates.map { it.replace("无曲", "空流派").replace("早", "早流派").replace("晚", "晚流派") },
                labels(Sort(Sort.Mode.ByDate, direction).genres(listOf(lateGenre, earlyGenre, emptyGenre))),
            )
            assertEquals(
                expectedDates.map { it.replace("无曲", "空歌单").replace("早", "早歌单").replace("晚", "晚歌单") },
                labels(Sort(Sort.Mode.ByDate, direction).playlists(listOf(latePlaylist, earlyPlaylist, emptyPlaylist))),
            )
            // earliestAddedMs() returns 0 for an empty parent, so it also leads ascending.
            assertEquals(
                expectedDates,
                labels(
                    Sort(Sort.Mode.ByDateAdded, direction).artists(
                        listOf(lateArtist, earlyArtist, emptyArtist),
                    ),
                ),
            )
        }
    }

    @Test
    fun doujinMetaModes_placeMissingRecordsConsistentlyInBothDirections() {
        val alpha = fixture.albums.first { it.uid == uid("alpha") }
        val beta = fixture.albums.first { it.uid == uid("beta") }
        val gamma = fixture.albums.first { it.uid == uid("gamma") }
        val unknown = fixture.albums.first { it.uid == uid("unknown") }
        val inOrder = listOf(alpha, beta, gamma, unknown)

        // ByPurchaseDate does not pre-sort by name; missing dates (null) lead ascending and trail
        // descending, while ties keep the input order.
        assertEquals(
            listOf(beta, gamma, unknown, alpha),
            Sort(Sort.Mode.ByPurchaseDate, Sort.Direction.ASCENDING).albums(inOrder),
        )
        assertEquals(
            listOf(alpha, beta, gamma, unknown),
            Sort(Sort.Mode.ByPurchaseDate, Sort.Direction.DESCENDING).albums(inOrder),
        )
        // ByCircle pre-sorts by name, then puts null circles first ascending / last descending.
        assertEquals(
            listOf(unknown, gamma, beta, alpha),
            Sort(Sort.Mode.ByCircle, Sort.Direction.ASCENDING).albums(inOrder),
        )
        assertEquals(
            listOf(alpha, beta, gamma, unknown),
            Sort(Sort.Mode.ByCircle, Sort.Direction.DESCENDING).albums(inOrder),
        )
        // BySpend falls back to 0 when there is no doujin record; ties keep the ascending name
        // order (unknown < "Alpha Works" < "Circle 丙" < "社团B") in both directions.
        assertEquals(
            listOf(unknown, gamma, beta, alpha),
            Sort(Sort.Mode.BySpend, Sort.Direction.ASCENDING).albums(inOrder),
        )
        assertEquals(
            listOf(alpha, unknown, gamma, beta),
            Sort(Sort.Mode.BySpend, Sort.Direction.DESCENDING).albums(inOrder),
        )
    }

    private lateinit var fixture: Fixture

    /** Pairwise strict-weak-order oracle derived from the mutating sort methods. */
    private fun <T : Any> assertStrictWeakOrder(
        label: String,
        items: List<T>,
        sort: (List<T>) -> List<T>,
    ) {
        // Reflexivity: duplicates of a single element are stable and never trip TimSort.
        for (item in items) {
            assertEquals("$label: duplicate sort", listOf(item, item), sort(listOf(item, item)))
        }
        val n = items.size
        val cmp = Array(n) { IntArray(n) }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val a = items[i]
                val b = items[j]
                val aWinsAB = sort(listOf(a, b))[0] === a
                val bWinsBA = sort(listOf(b, a))[0] === b
                val sign =
                    when {
                        aWinsAB && bWinsBA -> 0
                        aWinsAB && !bWinsBA -> -1
                        !aWinsAB && bWinsBA -> 1
                        else -> throw AssertionError("$label: antisymmetry violated at $i,$j")
                    }
                cmp[i][j] = sign
                cmp[j][i] = -sign
            }
        }
        clearAllMocks(answers = false, recordedCalls = true, childMocks = false)
        for (a in 0 until n) {
            for (b in 0 until n) {
                for (c in 0 until n) {
                    if (cmp[a][b] <= 0 && cmp[b][c] <= 0) {
                        assertTrue("$label: transitivity violated at $a,$b,$c", cmp[a][c] <= 0)
                    }
                    if (cmp[a][b] == 0 && cmp[b][c] == 0) {
                        assertEquals("$label: equivalence transitivity at $a,$b,$c", 0, cmp[a][c])
                    }
                    if (cmp[a][b] < 0 && cmp[b][c] < 0) {
                        assertTrue("$label: strict transitivity at $a,$b,$c", cmp[a][c] < 0)
                    }
                }
            }
        }
    }

    /** Directly exercises TimSort's merge paths on many shuffled items with repeated keys. */
    private fun <T : Any> assertTimSortStable(
        label: String,
        items: List<T>,
        sort: (List<T>) -> List<T>,
    ) {
        val shuffled = items.shuffled(Random(2026))
        val once = sort(shuffled)
        assertEquals("$label: size changed", items.size, once.size)
        assertEquals("$label: re-sorting changed the result", once, sort(once))
    }

    private fun labels(items: List<Music>) =
        items.map { item ->
            when (val n = item.name) {
                is Name.Known -> n.raw
                is Name.Unknown -> "<unknown>"
            }
        }

    private fun name(text: String): Name.Known =
        mockk<Name.Known>(relaxed = true) {
            every { raw } returns text
            // Deterministic total order over the fixture strings; avoids ICU/Collator on the JVM.
            every { compareTo(any()) } answers
                {
                    val other = firstArg<Name>()
                    if (other is Name.Known) text.compareTo(other.raw) else 1
                }
        }

    private fun uid(tag: String): Music.UID =
        Music.UID.auxio('a', UUID.nameUUIDFromBytes(tag.toByteArray()))!!

    private fun uri(fileName: String): Uri =
        mockk<Uri>(relaxed = true) {
            every { this@mockk.toString() } returns "https://example.com/$fileName"
        }

    private fun dateRange(start: String?): Date.Range? =
        start?.let { Date.from(it)!! }.let { date -> date?.let { Date.Range(it, it) } }

    private fun album(
        text: String,
        dates: Date.Range? = null,
        tracks: Collection<Song> = emptyList(),
        duration: Long = 0L,
        added: Long = 0L,
        artists: List<Artist> = emptyList(),
        tag: String = text,
        unknownName: Boolean = false,
    ): Album =
        mockk<Album>(relaxed = true) {
            every { uid } returns uid(tag)
            every { name } returns if (unknownName) Name.Unknown(Placeholder.ALBUM) else name(text)
            every { this@mockk.dates } returns dates
            every { songs } returns tracks
            every { durationMs } returns duration
            every { addedMs } returns added
            every { this@mockk.artists } returns artists
        }

    private fun artist(
        text: String,
        tracks: Collection<Song> = emptyList(),
        duration: Long? = null,
        explicit: Collection<Album> = emptyList(),
        implicit: Collection<Album> = emptyList(),
        tag: String = text,
    ): Artist =
        mockk<Artist>(relaxed = true) {
            every { uid } returns uid(tag)
            every { name } returns name(text)
            every { songs } returns tracks
            every { durationMs } returns duration
            every { explicitAlbums } returns explicit
            every { implicitAlbums } returns implicit
        }

    private fun genre(
        text: String,
        tracks: Collection<Song> = emptyList(),
        duration: Long = 0L,
        tag: String = text,
    ): Genre =
        mockk<Genre>(relaxed = true) {
            every { uid } returns uid(tag)
            every { name } returns name(text)
            every { songs } returns tracks
            every { durationMs } returns duration
        }

    private fun playlist(
        text: String,
        tracks: List<Song> = emptyList(),
        duration: Long = 0L,
        tag: String = text,
    ): Playlist =
        mockk<Playlist>(relaxed = true) {
            every { uid } returns uid(tag)
            every { name } returns name(text)
            every { songs } returns tracks
            every { durationMs } returns duration
        }

    private fun song(
        text: String,
        parent: Album,
        trackNo: Int? = null,
        discNo: Disc? = null,
        duration: Long = 0L,
        added: Long = 0L,
        artists: List<Artist> = emptyList(),
        fileName: String = "$text.mp3",
        tag: String = text,
    ): Song =
        mockk<Song>(relaxed = true) {
            every { uid } returns uid(tag)
            every { name } returns name(text)
            every { uri } returns uri(fileName)
            every { album } returns parent
            every { track } returns trackNo
            every { disc } returns discNo
            every { durationMs } returns duration
            every { addedMs } returns added
            every { this@mockk.artists } returns artists
        }

    private fun doujinMeta(price: Int?, purchase: String, circle: String) =
        DoujinMeta(
            productId = "RJ00000001",
            title = "",
            sellerCircle = circle,
            origCircle = circle,
            origCircleNormkey = "",
            origCircleId = "",
            cv = emptyList(),
            releaseDate = "",
            purchaseDate = purchase,
            officialPriceJpy = price,
            paidJpy = null,
            sections = emptyList(),
            castNames = emptyList(),
            seriesName = "",
            workType = "",
            onSale = false,
            circleWorkCount = 0,
        )

    private data class Fixture(
        val songs: List<Song>,
        val albums: List<Album>,
        val artists: List<Artist>,
        val genres: List<Genre>,
        val playlists: List<Playlist>,
        val metaByUid: Map<String, DoujinMeta>,
        val circlesByUid: Map<String, String>,
    )

    private fun buildFixture(): Fixture {
        val metaByUid = mutableMapOf<String, DoujinMeta>()
        val circlesByUid = mutableMapOf<String, String>()

        val arASongs = mutableListOf<Song>()
        val arBSongs = mutableListOf<Song>()
        val arDSongs = mutableListOf<Song>()
        val arESongs = mutableListOf<Song>()
        val arAExplicit = mutableListOf<Album>()
        val arAImplicit = mutableListOf<Album>()
        val arBExplicit = mutableListOf<Album>()
        val arBImplicit = mutableListOf<Album>()
        val arDExplicit = mutableListOf<Album>()
        val arDImplicit = mutableListOf<Album>()
        val arEExplicit = mutableListOf<Album>()
        val arEImplicit = mutableListOf<Album>()
        val arA = artist(
            "社团甲", tracks = arASongs, explicit = arAExplicit, implicit = arAImplicit, tag = "arA",
        )
        val arB = artist(
            "CV乙", tracks = arBSongs, explicit = arBExplicit, implicit = arBImplicit, tag = "arB",
        )
        val arC = artist("Artist C", tag = "arC")
        val arD = artist(
            "声优丁", tracks = arDSongs, explicit = arDExplicit, implicit = arDImplicit, tag = "arD",
        )
        val arE = artist(
            "ZZ Circle", tracks = arESongs, explicit = arEExplicit, implicit = arEImplicit, tag = "arE",
        )

        val alphaSongs = mutableListOf<Song>()
        val betaSongs = mutableListOf<Song>()
        val gammaSongs = mutableListOf<Song>()
        val unknownSongs = mutableListOf<Song>()
        val alpha = album(
            "Alpha Works", dates = dateRange("2018-05-01"), tracks = alphaSongs,
            duration = 540_000L, added = 100L, artists = listOf(arA), tag = "alpha",
        )
        val beta = album(
            "社团B", dates = dateRange("2021-11-30"), tracks = betaSongs,
            duration = 300_000L, added = 200L, artists = listOf(arB), tag = "beta",
        )
        val gamma = album(
            "Circle 丙", dates = null, tracks = gammaSongs,
            duration = 420_000L, added = 300L, tag = "gamma",
        )
        val unknown = album(
            "Unknown", dates = null, tracks = unknownSongs,
            duration = 0L, added = 0L, unknownName = true, tag = "unknown",
        )
        arAExplicit += listOf(alpha, beta)
        arAImplicit += listOf(gamma)
        arBImplicit += listOf(beta, gamma)
        arDExplicit += listOf(alpha)
        arDImplicit += listOf(gamma, unknown)
        arEExplicit += listOf(unknown)

        metaByUid[alpha.uid.toString()] = doujinMeta(1200, "2024-03-05", "社团甲")
        circlesByUid[alpha.uid.toString()] = "社团甲"
        metaByUid[beta.uid.toString()] = doujinMeta(0, "  ", "社团B")
        circlesByUid[beta.uid.toString()] = "社团B"
        circlesByUid[gamma.uid.toString()] = "Circle 丙"

        val s1 = song(
            "01_Intro", alpha, trackNo = 1, discNo = Disc(1, null),
            duration = 120_000L, added = 1_000L, artists = listOf(arA),
            fileName = "01_Intro.mp3", tag = "s1",
        )
        val s2 = song(
            "02_会話", alpha, trackNo = 2, discNo = Disc(1, null),
            duration = 180_000L, added = 1_001L, artists = listOf(arA),
            fileName = "02_会話.mp3", tag = "s2",
        )
        val s3 = song(
            "Track3(R18)", beta, trackNo = null, discNo = Disc(2, null),
            duration = 60_000L, added = 2_000L, artists = listOf(arB),
            fileName = "Track3(R18).wav", tag = "s3",
        )
        val s4 = song(
            "Alpha Track", gamma, trackNo = 3, discNo = null,
            duration = 180_000L, added = 3_000L,
            fileName = "Alpha_Track.flac", tag = "s4",
        )
        val s5 = song(
            "English Mix", unknown, trackNo = null, discNo = null,
            duration = 0L, added = 0L, fileName = "English_Mix.mp3", tag = "s5",
        )
        val s6 = song(
            "あらすじ", gamma, trackNo = null, discNo = Disc(1, null),
            duration = 300_000L, added = 4_000L, artists = listOf(arA, arB),
            fileName = "資料.wav", tag = "s6",
        )
        val s7 = song(
            "中文标题", beta, trackNo = 1, discNo = Disc(1, null),
            duration = 60_000L, added = 5_000L, artists = listOf(arB),
            fileName = "中文标题.mp3", tag = "s7",
        )
        val s8 = song(
            "Zzz Outro", alpha, trackNo = 4, discNo = null,
            duration = 240_000L, added = 6_000L, fileName = "Zzz_Outro.mp3", tag = "s8",
        )
        val s9 = song(
            "B-Box", gamma, trackNo = 2, discNo = Disc(1, null),
            duration = 120_000L, added = 7_000L, fileName = "B-Box.mp3", tag = "s9",
        )
        alphaSongs += listOf(s1, s2, s8)
        betaSongs += listOf(s3, s7)
        gammaSongs += listOf(s4, s6, s9)
        unknownSongs += s5
        arASongs += listOf(s1, s6)
        arBSongs += listOf(s3, s7)
        arDSongs += listOf(s2, s4)
        arESongs += s5

        val songs = listOf(s1, s2, s3, s4, s5, s6, s7, s8, s9)
        val albums = listOf(alpha, beta, gamma, unknown)
        val artists = listOf(arA, arB, arC, arD, arE)
        val genres = listOf(
            genre("J-Pop", tracks = listOf(s1, s2, s6), duration = 600_000L, tag = "g1"),
            genre("同人音声", tracks = listOf(s3, s4, s7), duration = 300_000L, tag = "g2"),
            genre("Empty", duration = 0L, tag = "g3"),
            genre("Ambient", tracks = listOf(s5, s8, s9), duration = 360_000L, tag = "g4"),
        )
        val playlists = listOf(
            playlist("Playlist A", tracks = listOf(s1, s3, s9), duration = 480_000L, tag = "p1"),
            playlist("深夜聆聴", tracks = listOf(s2, s6, s7), duration = 540_000L, tag = "p2"),
            playlist("Empty List", duration = 0L, tag = "p3"),
            playlist("Z-Side", tracks = listOf(s4, s5, s8), duration = 240_000L, tag = "p4"),
        )
        return Fixture(songs, albums, artists, genres, playlists, metaByUid, circlesByUid)
    }

    private companion object {
        val ALL_MODES =
            listOf(
                Sort.Mode.ByName,
                Sort.Mode.ByAlbum,
                Sort.Mode.ByArtist,
                Sort.Mode.ByDate,
                Sort.Mode.ByDuration,
                Sort.Mode.ByCount,
                Sort.Mode.ByAlbumCount,
                Sort.Mode.BySpend,
                Sort.Mode.ByWorkCount,
                Sort.Mode.ByPurchaseDate,
                Sort.Mode.ByCircle,
                Sort.Mode.ByDisc,
                Sort.Mode.ByTrack,
                Sort.Mode.ByNatural,
                Sort.Mode.ByDateAdded,
            )
        val ALBUM_MODES =
            listOf(
                Sort.Mode.ByName,
                Sort.Mode.ByArtist,
                Sort.Mode.ByDate,
                Sort.Mode.ByDuration,
                Sort.Mode.ByCount,
                Sort.Mode.ByAlbumCount,
                Sort.Mode.BySpend,
                Sort.Mode.ByWorkCount,
                Sort.Mode.ByPurchaseDate,
                Sort.Mode.ByCircle,
                Sort.Mode.ByDateAdded,
            )
        val ARTIST_MODES = ALBUM_MODES - Sort.Mode.ByArtist
        val GROUP_MODES =
            listOf(
                Sort.Mode.ByName,
                Sort.Mode.ByDate,
                Sort.Mode.ByDuration,
                Sort.Mode.ByCount,
                Sort.Mode.ByAlbumCount,
                Sort.Mode.ByPurchaseDate,
                Sort.Mode.ByCircle,
                Sort.Mode.ByDateAdded,
            )
    }
}
