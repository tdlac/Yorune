/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeViewModelFavoriteTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home

import android.content.Context
import androidx.lifecycle.ViewModelStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.lang.Runnable
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.home.modules.HomeModuleLayoutCodec
import org.oxycblt.auxio.home.modules.HomeModuleRepository
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.SongFilter
import org.oxycblt.auxio.list.SongViewConfig
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.playback.BookmarkStore
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.WorkProgressStore
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.review.UserReview
import org.oxycblt.auxio.stats.ListenStatsStore
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

class HomeViewModelFavoriteTest {
    private val viewModelStore = ViewModelStore()
    private var favoriteSongs = emptyList<Song>()

    @Before
    fun setUp() {
        mockkStatic(Dispatchers::class)
        every { Dispatchers.Main } returns UnconfinedMainDispatcher
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        unmockkStatic(Dispatchers::class)
    }

    @Test
    fun `empty invalidation refreshes favorite filtering on favorite and unfavorite`() {
        val first = song("first")
        val second = song("second")
        val model = createModel(SongFilter.FAVORITE, listOf(first, second))
        model.invalidateMusic(MusicType.SONGS, UpdateInstructions.Diff)
        assertNull(model.songInstructions.consume())

        favoriteSongs = listOf(first)
        model.invalidateEmpty()

        assertEquals(setOf(first.uid), model.favoriteSongUids.value)
        assertEquals(listOf(first), model.songList.value)
        assertEquals(UpdateInstructions.Replace(0), model.songInstructions.consume())

        favoriteSongs = emptyList()
        model.invalidateEmpty()

        assertEquals(emptySet<Music.UID>(), model.favoriteSongUids.value)
        assertEquals(emptyList<Song>(), model.songList.value)
        assertEquals(UpdateInstructions.Replace(0), model.songInstructions.consume())
    }

    @Test
    fun `playlist invalidation refreshes favorite filtering on favorite and unfavorite`() {
        val first = song("first")
        val second = song("second")
        favoriteSongs = listOf(first)
        val model = createModel(SongFilter.FAVORITE, listOf(first, second))
        model.invalidateMusic(MusicType.SONGS, UpdateInstructions.Diff)
        assertNull(model.songInstructions.consume())

        model.invalidateMusic(MusicType.PLAYLISTS, UpdateInstructions.Diff)

        assertEquals(setOf(first.uid), model.favoriteSongUids.value)
        assertEquals(listOf(first), model.songList.value)
        assertEquals(UpdateInstructions.Replace(0), model.songInstructions.consume())
        assertEquals(UpdateInstructions.Diff, model.playlistInstructions.consume())

        favoriteSongs = emptyList()
        model.invalidateMusic(MusicType.PLAYLISTS, UpdateInstructions.Diff)

        assertEquals(emptySet<Music.UID>(), model.favoriteSongUids.value)
        assertEquals(emptyList<Song>(), model.songList.value)
        assertEquals(UpdateInstructions.Replace(0), model.songInstructions.consume())
    }

    @Test
    fun `favorite changes outside loaded songs do not emit song instructions`() {
        val first = song("first")
        val second = song("second")
        val outsideFirst = song("outside-first")
        val outsideSecond = song("outside-second")
        val model = createModel(SongFilter.FAVORITE, listOf(first, second))
        model.invalidateMusic(MusicType.SONGS, UpdateInstructions.Diff)
        assertNull(model.songInstructions.consume())

        favoriteSongs = listOf(outsideFirst)
        model.invalidateEmpty()

        assertEquals(setOf(outsideFirst.uid), model.favoriteSongUids.value)
        assertEquals(emptyList<Song>(), model.songList.value)
        assertNull(model.songInstructions.consume())

        favoriteSongs = listOf(outsideSecond)
        model.invalidateMusic(MusicType.PLAYLISTS, UpdateInstructions.Diff)

        assertEquals(setOf(outsideSecond.uid), model.favoriteSongUids.value)
        assertEquals(emptyList<Song>(), model.songList.value)
        assertNull(model.songInstructions.consume())
        assertEquals(UpdateInstructions.Diff, model.playlistInstructions.consume())
    }

    @Test
    fun `unchanged filtered songs do not leave a stale instruction`() {
        val first = song("first")
        val second = song("second")
        val model = createModel(SongFilter.ALL, listOf(first, second))

        model.invalidateMusic(MusicType.SONGS, UpdateInstructions.Diff)
        assertEquals(listOf(first, second), model.songList.value)
        assertEquals(UpdateInstructions.Diff, model.songInstructions.consume())

        model.invalidateMusic(MusicType.SONGS, UpdateInstructions.Replace(0))

        assertEquals(listOf(first, second), model.songList.value)
        assertNull(model.songInstructions.consume())
    }

    private fun createModel(filter: SongFilter, songs: List<Song>): HomeViewModel {
        val context = mockk<Context>(relaxed = true)
        val listSettings =
            mockk<ListSettings>(relaxed = true) {
                every { songViewConfig } returns SongViewConfig(filter = filter)
                every { albumViewConfig } returns AlbumViewConfig.DEFAULT
                every { albumArtistViewConfig } returns ParentViewConfig.DEFAULT
                every { artistViewConfig } returns ParentViewConfig.DEFAULT
                every { genreViewConfig } returns ParentViewConfig.DEFAULT
                every { albumGridSpan } returns 2
                every { albumArtistGridSpan } returns 2
                every { artistGridSpan } returns 3
                every { genreGridSpan } returns 2
            }
        val homeSettings =
            mockk<HomeSettings>(relaxed = true) {
                every { homeModules } returns HomeModuleLayoutCodec.DEFAULT
            }
        val moduleRepository =
            mockk<HomeModuleRepository>(relaxed = true) {
                coEvery { load(any(), any()) } returns emptyList()
            }
        val reviewStore =
            mockk<ReviewStore>(relaxed = true) {
                every { reviews } returns MutableStateFlow<Map<String, UserReview>>(emptyMap())
                every { loadState } returns MutableStateFlow(false)
            }
        val listenStatsStore =
            mockk<ListenStatsStore>(relaxed = true) {
                every { revision } returns MutableStateFlow(0)
            }
        val workProgressStore =
            mockk<WorkProgressStore>(relaxed = true) {
                every { progressMap } returns
                    MutableStateFlow<Map<String, WorkProgressStore.Progress>>(emptyMap())
            }
        val bookmarkStore =
            mockk<BookmarkStore>(relaxed = true) {
                every { countMap } returns MutableStateFlow<Map<String, Int>>(emptyMap())
                every { songBookmarksMap } returns
                    MutableStateFlow<Map<String, List<BookmarkStore.Bookmark>>>(emptyMap())
            }
        val favoriteName = mockk<Name.Known> { every { raw } returns "Favorites" }
        val favoritePlaylist =
            mockk<Playlist> {
                every { name } returns favoriteName
                every { this@mockk.songs } answers { favoriteSongs }
            }
        val library =
            mockk<Library> {
                every { empty() } returns false
                every { playlists } returns listOf(favoritePlaylist)
                every { albumArtists } returns emptyList()
                every { artists } returns emptyList()
                every { genres } returns emptyList()
            }
        val musicRepository =
            mockk<MusicRepository> { every { this@mockk.library } returns library }
        val generator =
            mockk<HomeGenerator>(relaxed = true) {
                every { tabs() } returns listOf(MusicType.SONGS)
                every { songs() } returns songs
                every { playlists() } returns emptyList()
            }
        val generatorFactory =
            mockk<HomeGenerator.Factory> { every { create(any()) } returns generator }
        val model =
            HomeViewModel(
                context = context,
                listSettings = listSettings,
                playbackSettings = mockk<PlaybackSettings>(relaxed = true),
                homeSettings = homeSettings,
                moduleRepository = moduleRepository,
                reviewStore = reviewStore,
                listenStatsStore = listenStatsStore,
                workProgressStore = workProgressStore,
                bookmarkStore = bookmarkStore,
                musicRepository = musicRepository,
                homeGeneratorFactory = generatorFactory,
                privacyStore = mockk(relaxed = true),
                workCollectionStore = mockk(relaxed = true),
            )
        viewModelStore.put("home", model)
        return model
    }

    private fun song(key: String) =
        mockk<Song> { every { uid } returns createMusicUid("song:$key") }
}

private object UnconfinedMainDispatcher : MainCoroutineDispatcher() {
    override val immediate: MainCoroutineDispatcher
        get() = this

    override fun isDispatchNeeded(context: CoroutineContext) = false

    override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
}
