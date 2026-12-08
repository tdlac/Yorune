/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WorkProgressStoreTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song

class WorkProgressStoreTest {
    @Test
    fun `all heard tracks are retained for albums longer than the old cap`() {
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putString(any(), any()) } returns editor
        every { editor.apply() } returns Unit
        val prefs = mockk<SharedPreferences>()
        every { prefs.all } returns emptyMap<String, Any>()
        every { prefs.edit() } returns editor
        val context = mockk<Context>()
        every { context.getSharedPreferences("auxio_work_progress", Context.MODE_PRIVATE) } returns
            prefs
        val store = WorkProgressStore(context)
        val albumUid = createMusicUid('a', "long_album")
        val album = mockk<Album> { every { uid } returns albumUid }
        val songs =
            (1..301).map { index ->
                mockk<Song> { every { uid } returns createMusicUid('s', "track_$index") }
            }

        songs.forEach { store.markHeard(album, it) }

        val progress = store.progressMap.value.getValue(albumUid.toString())
        assertEquals(songs.map { it.uid.toString() }.toSet(), progress.heard)
        verify(atLeast = 301) { editor.putString(albumUid.toString(), any()) }
    }
}
