/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WorkProgressStore.kt is part of Auxio.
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
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Remembers where each work (album) was left, independent of the single saved playback queue.
 *
 * A drama is listened to over many sittings and often across several works at once; the one queue
 * the app restores on cold start cannot represent that. Entries are keyed by album UID and stored
 * as a compact string in SharedPreferences, so reading one is synchronous and cheap while the write
 * happens on SharedPreferences' own background thread.
 */
@Singleton
class WorkProgressStore @Inject constructor(@ApplicationContext context: Context) {
    /** Where a work was left, plus which of its tracks have actually been heard. */
    data class Progress(val songUid: String, val positionMs: Long, val heard: Set<String>)

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _progressMap =
        MutableStateFlow(
            prefs.all.entries
                .mapNotNull { (key, value) ->
                    val raw = value as? String ?: return@mapNotNull null
                    decode(raw)?.let { key to it }
                }
                .toMap()
        )

    /** Every remembered work, loaded once and updated in place as playback progresses. */
    val progressMap: StateFlow<Map<String, Progress>> = _progressMap.asStateFlow()

    /** The last position of [album], or null if it was never played. */
    fun progressOf(album: Album): Progress? = _progressMap.value[album.uid.toString()]

    /** Record the current [Song] and [positionMs] as the place to resume [album] from. */
    fun recordPosition(album: Album, song: Song, positionMs: Long) {
        val existing = progressOf(album)
        val heard = existing?.heard.orEmpty()
        write(album, song.uid.toString(), positionMs.coerceAtLeast(0L), heard)
    }

    /**
     * Mark [song] as heard within [album]. Called when playback actually starts, so a track that
     * was only scanned past does not count.
     */
    fun markHeard(album: Album, song: Song) {
        val existing = progressOf(album)
        val heard = LinkedHashSet(existing?.heard.orEmpty())
        heard.add(song.uid.toString())
        write(album, existing?.songUid ?: song.uid.toString(), existing?.positionMs ?: 0L, heard)
    }

    private fun write(album: Album, songUid: String, positionMs: Long, heard: Set<String>) {
        val progress = Progress(songUid, positionMs, heard)
        val key = album.uid.toString()
        prefs.edit { putString(key, encode(songUid, positionMs, heard)) }
        _progressMap.value = _progressMap.value + (key to progress)
    }

    private fun encode(songUid: String, positionMs: Long, heard: Set<String>) =
        "$songUid|$positionMs|${heard.joinToString(";")}"

    private fun decode(raw: String): Progress? {
        val parts = raw.split('|', limit = 3)
        if (parts.size != 3) {
            L.w("Dropping malformed work progress entry")
            return null
        }
        val positionMs = parts[1].toLongOrNull() ?: return null
        val heard =
            if (parts[2].isEmpty()) {
                emptySet()
            } else {
                parts[2].split(';').toSet()
            }
        return Progress(parts[0], positionMs, heard)
    }

    private companion object {
        const val PREFS_NAME = "auxio_work_progress"
    }
}
