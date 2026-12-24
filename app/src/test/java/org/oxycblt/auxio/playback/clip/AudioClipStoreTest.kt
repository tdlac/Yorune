/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioClipStoreTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.clip

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.R

/**
 * 纯 JVM 单测：以 [TemporaryFolder] 隔离 `filesDir`，直接验证 `AudioClipStore` 的真实
 * `audio_clips.json` 落盘编解码、重载与纯逻辑。
 */
class AudioClipStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun context(): Context =
        mockk<Context>().also {
            every { it.filesDir } returns temporaryFolder.root
            every { it.getString(any()) } answers {
                when (firstArg<Int>()) {
                    R.string.lbl_untitled_clip -> "Untitled Clip"
                    R.string.lbl_default_clip_playlist -> "Favorite Clips"
                    else -> ""
                }
            }
        }

    private fun store(): AudioClipStore = AudioClipStore(context())

    private fun diskFile(): File = File(temporaryFolder.root, "audio_clips.json")

    private fun clip(
        id: String = "clip_1",
        songUid: String = "song-1",
        startMs: Long = 0L,
        endMs: Long = 20_000L,
        playlistId: String = AudioClipStore.DEFAULT_PLAYLIST_ID,
        title: String = "Clip $id",
    ) = AudioClip(id, songUid, "album-1", title, startMs, endMs, playlistId)

    // --- 1. 片段创建与区间合法性 ---

    @Test
    fun addClip_rejectsTooShortZeroAndInvertedRanges() {
        val store = store()

        assertNull(store.addClip("song-1", "album-1", "Short", 0L, AudioClipStore.MIN_CLIP_DURATION_MS - 1L))
        assertNull(store.addClip("song-1", "album-1", "Zero", 10_000L, 10_000L))
        assertNull(store.addClip("song-1", "album-1", "Inverted", 25_000L, 10_000L))
        assertNull(store.addClip("song-1", "album-1", "Negative span", -5_000L, 4_000L))

        assertTrue(store.clips.value.isEmpty())
        assertFalse(diskFile().exists())
    }

    @Test
    fun addClip_acceptsExactMinimumDurationAndClampsNegativeStart() {
        val store = store()

        val clipped =
            store.addClip("song-1", "album-1", "  Intro  ", -3_000L, 7_000L)
        assertNotNull(clipped)
        assertTrue(clipped!!.id.startsWith("clip_"))
        assertEquals("Intro", clipped.title)
        assertEquals(0L, clipped.startMs)
        assertEquals(7_000L, clipped.endMs)
        assertEquals(7_000L, clipped.durationMs)
        assertEquals(AudioClipStore.DEFAULT_PLAYLIST_ID, clipped.playlistId)
        assertEquals("song-1", clipped.songUid)
        assertEquals("album-1", clipped.albumUid)

        val exact = store.addClip("song-1", "album-1", "Minimum", 5_000L, 5_000L + AudioClipStore.MIN_CLIP_DURATION_MS)
        assertNotNull(exact)
        assertEquals(AudioClipStore.MIN_CLIP_DURATION_MS, exact!!.durationMs)
        assertEquals(listOf(exact.id, clipped.id), store.clips.value.map { it.id })
    }

    @Test
    fun addClip_blankTitleFallsBackToDefaultNameAndHonorsPlaylistId() {
        val store = store()

        val clip = store.addClip("song-1", "album-1", "   \t ", 1_000L, 30_000L, "cpl_custom")

        assertNotNull(clip)
        assertEquals("Untitled Clip", clip!!.title)
        assertEquals("cpl_custom", clip.playlistId)
        assertEquals(29_000L, clip.durationMs)
    }

    @Test
    fun audioClipAndActiveClipSession_exposeDurationAndCurrentClip() {
        val first = clip("a", startMs = 5_000L, endMs = 25_000L)
        val second = clip("b", startMs = 10_000L, endMs = 15_000L)
        val inverted = clip("c", startMs = 40_000L, endMs = 12_000L)

        assertEquals(20_000L, first.durationMs)
        assertEquals(5_000L, second.durationMs)
        assertEquals(0L, inverted.durationMs)
        assertEquals(AudioClipStore.DEFAULT_PLAYLIST_ID, first.playlistId)

        val session = ActiveClipSession(listOf(first, second), 0)
        assertEquals(first, session.currentClip)
        assertFalse(session.loopSingle)
        assertNull(ActiveClipSession(listOf(first, second), -1).currentClip)
        assertNull(ActiveClipSession(listOf(first, second), 2).currentClip)
        assertNull(ActiveClipSession(emptyList(), 0).currentClip)
    }

    // --- 2. 持久化读写与重载 ---

    @Test
    fun addClip_persistsToDiskAndReloadsInNewStoreInstance() {
        val store = store()
        val first = store.addClip("song-A", "album-A", "A", 0L, 15_000L)!!
        val second = store.addClip("song-B", "album-B", "B", 20_000L, 45_000L, "cpl_fav")!!

        assertTrue(diskFile().isFile)
        val raw = diskFile().readText(StandardCharsets.UTF_8)
        assertTrue(raw.contains("\"clips\""))
        assertTrue(raw.contains("\"playlists\""))

        val reloaded = store()
        assertEquals(listOf(second, first), reloaded.clips.value)
        assertEquals(
            listOf(ClipPlaylist(AudioClipStore.DEFAULT_PLAYLIST_ID, "Favorite Clips", true)),
            reloaded.playlists.value,
        )
    }

    @Test
    fun exportJsonAndRestoreJson_roundTripAndBlankInputIsNoOp() {
        val source = store()
        val clip = source.addClip("song-1", "album-1", "Chorus", 10_000L, 35_000L, "cpl_fav")!!
        val playlist = source.createPlaylist("Road Trip")!!
        val json = source.exportJson()

        val target = store()
        target.restoreJson(json)
        assertEquals(listOf(clip), target.clips.value)
        assertEquals(source.playlists.value, target.playlists.value)
        assertTrue(target.playlists.value.contains(playlist))

        target.restoreJson(null)
        target.restoreJson("   \n ")
        assertEquals(listOf(clip), target.clips.value)
        assertEquals(source.playlists.value, target.playlists.value)

        target.restoreJson("""{"playlists":[],"clips":[]}""")
        assertTrue(target.clips.value.isEmpty())
        assertEquals(1, target.playlists.value.size)
        assertEquals(AudioClipStore.DEFAULT_PLAYLIST_ID, target.playlists.value.single().id)
    }

    @Test
    fun reloadAfterRestore_reloadsDiskAndClearsActiveSession() {
        val source = store()
        val clip = source.addClip("song-1", "album-1", "Saved", 0L, 25_000L)!!
        val playlist = source.createPlaylist("Mix")!!

        val restored = store()
        restored.startSession(listOf(clip("stale")), 0)
        assertNotNull(restored.activeSession.value)

        restored.reloadAfterRestore()

        assertNull(restored.activeSession.value)
        assertEquals(listOf(clip), restored.clips.value)
        assertEquals(source.playlists.value, restored.playlists.value)
        assertTrue(restored.playlists.value.contains(playlist))
    }

    @Test
    fun createPlaylist_trimsNameRejectsBlankAndEnsuresDefaultPlaylist() {
        val store = store()
        assertEquals(
            listOf(ClipPlaylist(AudioClipStore.DEFAULT_PLAYLIST_ID, "Favorite Clips", true)),
            store.playlists.value,
        )

        assertNull(store.createPlaylist("   "))
        assertEquals(1, store.playlists.value.size)

        val created = store.createPlaylist("  Road Trip  ")
        assertNotNull(created)
        assertEquals("Road Trip", created!!.name)
        assertTrue(created.id.startsWith("cpl_"))
        assertFalse(created.isDefault)
        assertEquals(AudioClipStore.DEFAULT_PLAYLIST_ID, store.playlists.value.first().id)
        assertEquals(2, store.playlists.value.size)

        val reloaded = store()
        assertEquals(store.playlists.value, reloaded.playlists.value)
    }

    // --- 3. 按曲目/歌单筛选 ---

    @Test
    fun clips_canBeFilteredBySongUidAndPlaylistId() {
        val store = store()
        val a1 = store.addClip("song-A", "album-A", "A1", 0L, 12_000L, "cpl_fav")!!
        val a2 = store.addClip("song-A", "album-A", "A2", 20_000L, 40_000L)!!
        val b1 = store.addClip("song-B", "album-B", "B1", 0L, 18_000L, "cpl_fav")!!

        assertEquals(setOf(a1.id, a2.id), store.clips.value.filter { it.songUid == "song-A" }.map { it.id }.toSet())
        assertEquals(setOf("album-A"), store.clips.value.filter { it.songUid == "song-A" }.map { it.albumUid }.toSet())
        assertEquals(setOf(a1.id, b1.id), store.clips.value.filter { it.playlistId == "cpl_fav" }.map { it.id }.toSet())
        assertEquals(listOf(a1.id), store.clips.value.filter { it.songUid == "song-A" && it.playlistId == "cpl_fav" }.map { it.id })
        assertTrue(store.clips.value.filter { it.songUid == "song-missing" }.isEmpty())
    }

    // --- 4. 更新/删除与空集边界 ---

    @Test
    fun addClipAndCreatePlaylist_generateUniqueIdsForRapidConsecutiveCalls() {
        val store = store()

        val clips = List(10) { store.addClip("song-1", "album-1", "Clip $it", 0L, 20_000L)!! }
        assertEquals(clips.size, clips.map { it.id }.toSet().size)
        assertTrue(clips.all { it.id.startsWith("clip_") })

        val playlists = List(10) { store.createPlaylist("Playlist $it")!! }
        assertEquals(playlists.size, playlists.map { it.id }.toSet().size)
        assertTrue(playlists.all { it.id.startsWith("cpl_") })
    }

    @Test
    fun deleteClip_removesOnlyTargetClearsActiveSessionAndPersists() {
        val store = store()
        val first = store.addClip("song-1", "album-1", "First", 0L, 12_000L)!!
        val second = store.addClip("song-1", "album-1", "Second", 15_000L, 30_000L)!!
        val third = store.addClip("song-2", "album-2", "Third", 0L, 20_000L)!!
        store.startSession(listOf(first, second, third), startIndex = 1)

        store.deleteClip(first.id)
        assertEquals(setOf(second.id, third.id), store.clips.value.map { it.id }.toSet())
        assertEquals(second, store.activeSession.value?.currentClip)

        store.deleteClip(second.id)
        assertEquals(listOf(third.id), store.clips.value.map { it.id })
        assertNull(store.activeSession.value)

        store.deleteClip("clip_does_not_exist")
        assertEquals(listOf(third.id), store.clips.value.map { it.id })

        assertEquals(listOf(third), store().clips.value)
    }

    @Test
    fun sessionNavigation_advanceLoopSingleAndClear() {
        val store = store()
        val clips = listOf(clip("a"), clip("b"), clip("c"))

        store.startSession(clips)
        assertEquals(clips[0], store.activeSession.value?.currentClip)
        assertEquals(clips[1], store.advanceSession())
        assertEquals(1, store.activeSession.value?.currentIndex)
        assertEquals(clips[2], store.advanceSession())
        assertNull(store.advanceSession())
        assertNull(store.activeSession.value)
        assertNull(store.advanceSession())

        store.startSession(clips, startIndex = 1, loopSingle = true)
        assertEquals(clips[1], store.activeSession.value?.currentClip)
        assertEquals(clips[1], store.advanceSession())
        assertEquals(clips[1], store.advanceSession())
        assertEquals(1, store.activeSession.value?.currentIndex)
        assertTrue(store.activeSession.value?.loopSingle == true)

        store.clearSession()
        assertNull(store.activeSession.value)
    }

    @Test
    fun startSession_emptyOrOutOfRangeIndexClearsSessionAndEmptyStoreIsSafe() {
        val store = store()
        val clips = listOf(clip("a"), clip("b"))

        store.startSession(clips, startIndex = 0)
        store.startSession(emptyList())
        assertNull(store.activeSession.value)

        store.startSession(clips, startIndex = -1)
        assertNull(store.activeSession.value)
        store.startSession(clips, startIndex = clips.size)
        assertNull(store.activeSession.value)

        assertTrue(store.clips.value.isEmpty())
        store.deleteClip("any")
        store.clearSession()
        assertNull(store.advanceSession())
        assertEquals(1, store.playlists.value.size)
        assertEquals(AudioClipStore.DEFAULT_PLAYLIST_ID, store.playlists.value.single().id)
    }

    // --- 5. 磁盘异常与非法条目容错 ---

    @Test
    fun loadFromDisk_ignoresInvalidClipAndPlaylistEntriesAndSurvivesCorruptFile() {
        diskFile().writeText(
            """
            {"playlists":[{"id":"cpl_good","name":"Good","default":false},{"id":"","name":"Ignored"}],
             "clips":[
               {"id":"keep","songUid":"song-1","albumUid":"album-1","title":"Keep","startMs":1000,"endMs":20000,"playlistId":"cpl_good"},
               {"id":"","songUid":"song-1","albumUid":"album-1","title":"No id","startMs":0,"endMs":20000},
               {"id":"no_song","songUid":"  ","albumUid":"album-1","title":"No song","startMs":0,"endMs":20000},
               {"id":"negative","songUid":"song-1","albumUid":"album-1","title":"Negative","startMs":-5000,"endMs":20000},
               {"id":"inverted","songUid":"song-1","albumUid":"album-1","title":"Inverted","startMs":20000,"endMs":10000}
             ]}
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val store = store()
        assertEquals(listOf("keep"), store.clips.value.map { it.id })
        assertEquals(19_000L, store.clips.value.single().durationMs)
        assertEquals("cpl_good", store.clips.value.single().playlistId)
        assertEquals(
            setOf(AudioClipStore.DEFAULT_PLAYLIST_ID, "cpl_good"),
            store.playlists.value.map { it.id }.toSet(),
        )

        diskFile().writeText("{not valid json", StandardCharsets.UTF_8)
        val corrupt = store()
        assertTrue(corrupt.clips.value.isEmpty())
        assertEquals(1, corrupt.playlists.value.size)
        assertEquals(AudioClipStore.DEFAULT_PLAYLIST_ID, corrupt.playlists.value.single().id)
    }
}
