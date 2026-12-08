/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * PlaybackHistoryManager.kt is part of Auxio.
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
import androidx.core.content.edit
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oxycblt.musikr.Music

object PlaybackHistoryManager {
    private const val PREFS_NAME = "auxio_playback_history"
    private const val KEY_HISTORY = "history_song_uids"
    private const val MAX_HISTORY_SIZE = 100

    private val cachedUids = CopyOnWriteArrayList<Music.UID>()
    @Volatile private var isLoaded = false

    private val _revision = MutableStateFlow(0)
    /** Incremented after each write so home modules can follow the recent-listened list. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun ensureLoaded(context: Context) {
        if (!isLoaded) {
            synchronized(this) {
                if (!isLoaded) {
                    val raw = getPrefs(context).getString(KEY_HISTORY, null)
                    if (!raw.isNullOrEmpty()) {
                        val parsed =
                            raw.split(",")
                                .filter { it.isNotBlank() }
                                .mapNotNull { Music.UID.fromString(it) }
                        cachedUids.clear()
                        cachedUids.addAll(parsed)
                    }
                    isLoaded = true
                }
            }
        }
    }

    fun recordSong(context: Context, songUid: Music.UID) {
        ensureLoaded(context)
        synchronized(this) {
            cachedUids.remove(songUid)
            cachedUids.add(0, songUid)
            while (cachedUids.size > MAX_HISTORY_SIZE) {
                cachedUids.removeAt(cachedUids.size - 1)
            }
            val serialized = cachedUids.joinToString(",") { it.toString() }
            getPrefs(context).edit { putString(KEY_HISTORY, serialized) }
            _revision.value = _revision.value + 1
        }
    }

    fun getRecentSongUids(context: Context): List<Music.UID> {
        ensureLoaded(context)
        return cachedUids.toList()
    }
}
