/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleProviderTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.modules

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.stats.TrackPlayStats
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song

class HomeModuleProviderTest {
    @Before
    fun setUp() {
        mockkObject(DoujinAggregator)
    }

    @After
    fun tearDown() {
        unmockkObject(DoujinAggregator)
    }

    private fun uid(seed: Int): Music.UID =
        requireNotNull(
            Music.UID.fromString(
                "uas00000000-0000-0000-0000-0000000000${seed.toString().padStart(2, '0')}"
            )
        )

    private fun album(seed: Int, addedMs: Long): Album =
        mockk<Album>(relaxed = true).also {
            every { it.uid } returns uid(seed)
            every { it.addedMs } returns addedMs
            every { it.songs } returns emptyList<Song>()
        }

    private fun snapshot(
        albums: List<Album>,
        library: Library? = null,
        uids: List<Music.UID> = emptyList(),
        ratings: Map<String, Float> = emptyMap(),
        plays: Map<String, TrackPlayStats> = emptyMap(),
    ) =
        HomeModuleSnapshot(
            albums = albums,
            library = library,
            recentSongUids = uids,
            ratings = ratings,
            daySeed = 20261127L,
            albumsTabAvailable = true,
            trackPlays = lazy { plays },
        )

    private fun assertFullResults(
        provider: HomeModuleProvider,
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        expected: List<Album>,
    ) {
        val preview = provider.load(config, snapshot)
        val full = provider.load(config, snapshot, limit = null)
        assertEquals(expected, full)
        assertEquals(expected.take(config.maxItems), preview)
        assertTrue(full.size > config.maxItems)
    }

    @Test
    fun `daily module is deterministic and respects max items`() {
        val albums = (1..5).map { album(it, it.toLong()) }
        val config = HomeModuleConfig("d", HomeModuleType.DAILY, maxItems = 3)
        val first = DailyModuleProvider.load(config, snapshot(albums))
        val second = DailyModuleProvider.load(config, snapshot(albums))
        assertEquals(3, first.size)
        assertEquals(first.map { it.uid }, second.map { it.uid })
        assertTrue(first.all { it in albums })
    }

    @Test
    fun `recent added sorts newest first`() {
        val oldest = album(1, 100)
        val newest = album(2, 300)
        val middle = album(3, 200)
        val config = HomeModuleConfig("a", HomeModuleType.RECENT_ADDED, maxItems = 2)
        val result =
            RecentAddedModuleProvider.load(config, snapshot(listOf(oldest, newest, middle)))
        assertEquals(listOf(newest, middle), result)
    }

    @Test
    fun `recent listened maps history to albums, de-duplicating and keeping order`() {
        val first = album(1, 1)
        val second = album(2, 2)
        val song1 =
            mockk<Song>(relaxed = true).also {
                every { it.uid } returns uid(11)
                every { it.album } returns first
            }
        val song2 =
            mockk<Song>(relaxed = true).also {
                every { it.uid } returns uid(12)
                every { it.album } returns second
            }
        val library = mockk<Library>(relaxed = true)
        every { library.findSong(uid(12)) } returns song2
        every { library.findSong(uid(11)) } returns song1
        val config = HomeModuleConfig("r", HomeModuleType.RECENT_LISTENED, maxItems = 5)
        val result =
            RecentListenedModuleProvider.load(
                config,
                snapshot(listOf(first, second), library, listOf(uid(12), uid(11), uid(12))),
            )
        assertEquals(listOf(second, first), result)
    }

    @Test
    fun `recent listened has no fallback when there is no history`() {
        val config = HomeModuleConfig("r", HomeModuleType.RECENT_LISTENED)
        val result = RecentListenedModuleProvider.load(config, snapshot(listOf(album(1, 1))))
        assertTrue(result.isEmpty())
    }

    @Test
    fun `top rated excludes unrated albums and sorts by score`() {
        val low = album(1, 1)
        val high = album(2, 2)
        val unrated = album(3, 3)
        val ratings =
            mapOf(
                org.oxycblt.auxio.review.ReviewKeys.album(low) to 3f,
                org.oxycblt.auxio.review.ReviewKeys.album(high) to 4.5f,
            )
        val config = HomeModuleConfig("t", HomeModuleType.TOP_RATED, maxItems = 2)
        val result =
            TopRatedModuleProvider.load(
                config,
                snapshot(listOf(low, high, unrated), ratings = ratings),
            )
        assertEquals(listOf(high, low), result)
    }

    @Test
    fun `unplayed keeps only albums whose songs have zero plays`() {
        val played = album(1, 100)
        val song1 = mockk<Song>(relaxed = true).also { every { it.uid } returns uid(21) }
        every { played.songs } returns listOf(song1)
        val fresh = album(2, 200)
        val song2 = mockk<Song>(relaxed = true).also { every { it.uid } returns uid(22) }
        every { fresh.songs } returns listOf(song2)
        val plays = mapOf("uas00000000-0000-0000-0000-000000000021" to TrackPlayStats(2, 1L))
        val config = HomeModuleConfig("u", HomeModuleType.UNPLAYED, maxItems = 5)
        val result =
            UnplayedModuleProvider.load(config, snapshot(listOf(played, fresh), plays = plays))
        assertEquals(listOf(fresh), result)
    }

    @Test
    fun `top rated full results keep score order beyond the preview limit`() {
        val low = album(1, 1)
        val high = album(2, 2)
        val middle = album(3, 3)
        val unrated = album(4, 4)
        val ratings =
            mapOf(
                ReviewKeys.album(low) to 3f,
                ReviewKeys.album(high) to 5f,
                ReviewKeys.album(middle) to 4f,
            )
        val config = HomeModuleConfig("t", HomeModuleType.TOP_RATED, maxItems = 2)
        assertFullResults(
            TopRatedModuleProvider,
            config,
            snapshot(listOf(low, unrated, middle, high), ratings = ratings),
            listOf(high, middle, low),
        )
    }

    @Test
    fun `unplayed full results keep newest first order beyond the preview limit`() {
        val oldest = album(1, 100)
        val newest = album(2, 400)
        val middle = album(3, 200)
        val recent = album(4, 300)
        val played = album(5, 500)
        val playedSong = mockk<Song>(relaxed = true).also { every { it.uid } returns uid(21) }
        every { played.songs } returns listOf(playedSong)
        val plays = mapOf(uid(21).toString() to TrackPlayStats(2, 1L))
        val config = HomeModuleConfig("u", HomeModuleType.UNPLAYED, maxItems = 2)
        assertFullResults(
            UnplayedModuleProvider,
            config,
            snapshot(listOf(oldest, newest, middle, recent, played), plays = plays),
            listOf(newest, recent, middle, oldest),
        )
    }

    @Test
    fun `parameterized full results preserve exact binding and newest first order`() {
        val matching = listOf(album(1, 100), album(2, 400), album(3, 200), album(4, 300))
        val other = album(9, 900)
        val circle = "Circle & Co."
        val cv = "山田 太郎"
        val series = "シリーズ「α」"
        for (album in matching) {
            every { DoujinAggregator.circleOf(album) } returns circle
            every { DoujinAggregator.cvsOf(album) } returns listOf("別の CV", cv)
            every { DoujinAggregator.metaOf(album) } returns
                mockk<DoujinMeta>(relaxed = true) { every { seriesName } returns series }
        }
        every { DoujinAggregator.circleOf(other) } returns "Other circle"
        every { DoujinAggregator.cvsOf(other) } returns listOf("Other CV")
        every { DoujinAggregator.metaOf(other) } returns null

        val snapshot = snapshot(matching + other)
        val expected = listOf(matching[1], matching[3], matching[2], matching[0])
        assertFullResults(
            CircleModuleProvider,
            HomeModuleConfig(
                "c",
                HomeModuleType.CIRCLE,
                maxItems = 2,
                params = HomeModuleParams(circle),
            ),
            snapshot,
            expected,
        )
        assertFullResults(
            CvModuleProvider,
            HomeModuleConfig("v", HomeModuleType.CV, maxItems = 2, params = HomeModuleParams(cv)),
            snapshot,
            expected,
        )
        assertFullResults(
            SeriesModuleProvider,
            HomeModuleConfig(
                "s",
                HomeModuleType.SERIES,
                maxItems = 2,
                params = HomeModuleParams(series),
            ),
            snapshot,
            expected,
        )
    }

    @Test
    fun `P0_1 modules keep album tab navigation and P0_2 modules open results`() {
        for (type in
            listOf(
                HomeModuleType.DAILY,
                HomeModuleType.RECENT_ADDED,
                HomeModuleType.RECENT_LISTENED,
            )) {
            val config = HomeModuleConfig("old", type)
            assertEquals(
                HomeModuleMoreAction.AlbumsTab,
                moreActionFor(config, "Old", albumsTabAvailable = true, hasContent = true),
            )
            assertEquals(
                HomeModuleMoreAction.None,
                moreActionFor(config, "Old", albumsTabAvailable = false, hasContent = true),
            )
        }

        for (type in
            listOf(
                HomeModuleType.TOP_RATED,
                HomeModuleType.UNPLAYED,
                HomeModuleType.CIRCLE,
                HomeModuleType.CV,
                HomeModuleType.SERIES,
            )) {
            val value = if (type.isParameterized) "Bound value" else ""
            val config = HomeModuleConfig("new", type, params = HomeModuleParams(value))
            assertEquals(
                HomeModuleMoreAction.Results(type, value, "Custom title"),
                moreActionFor(config, "Custom title", albumsTabAvailable = false, hasContent = true),
            )
            assertEquals(
                HomeModuleMoreAction.None,
                moreActionFor(config, "Custom title", albumsTabAvailable = true, hasContent = false),
            )
        }
    }

    @Test
    fun `parameterized modules with no bound value are empty`() {
        val config = HomeModuleConfig("c", HomeModuleType.CIRCLE)
        assertTrue(CircleModuleProvider.load(config, snapshot(listOf(album(1, 1)))).isEmpty())
        val cvConfig = HomeModuleConfig("v", HomeModuleType.CV)
        assertTrue(CvModuleProvider.load(cvConfig, snapshot(listOf(album(1, 1)))).isEmpty())
        val seriesConfig = HomeModuleConfig("s", HomeModuleType.SERIES)
        assertTrue(SeriesModuleProvider.load(seriesConfig, snapshot(listOf(album(1, 1)))).isEmpty())
    }
}
