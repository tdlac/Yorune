/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioClipStore.kt is part of Auxio.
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
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.R
import timber.log.Timber as L

data class AudioClip(
    val id: String,
    val songUid: String,
    val albumUid: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val playlistId: String = AudioClipStore.DEFAULT_PLAYLIST_ID,
) {
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(0L)
}

data class ClipPlaylist(
    val id: String,
    val name: String,
    val isDefault: Boolean = false,
)

data class ActiveClipSession(
    val clips: List<AudioClip>,
    val currentIndex: Int,
    val loopSingle: Boolean = false,
) {
    val currentClip: AudioClip?
        get() = clips.getOrNull(currentIndex)
}

/**
 * Persists non-destructive audio clip ranges (startMs..endMs) and clip playlists,
 * and coordinates active clip playback / A-B looping with [ExoPlaybackStateHolder].
 */
@Singleton
class AudioClipStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val file = File(context.filesDir, FILE_NAME)

    private val _playlists = MutableStateFlow<List<ClipPlaylist>>(emptyList())
    val playlists: StateFlow<List<ClipPlaylist>> = _playlists.asStateFlow()

    private val _clips = MutableStateFlow<List<AudioClip>>(emptyList())
    val clips: StateFlow<List<AudioClip>> = _clips.asStateFlow()

    private val _activeSession = MutableStateFlow<ActiveClipSession?>(null)
    val activeSession: StateFlow<ActiveClipSession?> = _activeSession.asStateFlow()

    init {
        loadFromDisk()
    }

    @Synchronized
    fun addClip(
        songUid: String,
        albumUid: String,
        title: String,
        startMs: Long,
        endMs: Long,
        playlistId: String = DEFAULT_PLAYLIST_ID,
    ): AudioClip? {
        if (endMs - startMs < MIN_CLIP_DURATION_MS) return null
        val clip =
            AudioClip(
                id = "clip_${System.currentTimeMillis()}",
                songUid = songUid,
                albumUid = albumUid,
                title = title.trim().ifEmpty { context.getString(R.string.lbl_untitled_clip) },
                startMs = startMs.coerceAtLeast(0L),
                endMs = endMs,
                playlistId = playlistId,
            )
        _clips.value = listOf(clip) + _clips.value
        persist()
        return clip
    }

    @Synchronized
    fun deleteClip(clipId: String) {
        _clips.value = _clips.value.filterNot { it.id == clipId }
        if (_activeSession.value?.currentClip?.id == clipId) {
            _activeSession.value = null
        }
        persist()
    }

    @Synchronized
    fun createPlaylist(name: String): ClipPlaylist? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val created = ClipPlaylist(id = "cpl_${System.currentTimeMillis()}", name = trimmed)
        _playlists.value = _playlists.value + created
        persist()
        return created
    }

    fun startSession(clips: List<AudioClip>, startIndex: Int = 0, loopSingle: Boolean = false) {
        if (clips.isEmpty() || startIndex !in clips.indices) {
            _activeSession.value = null
            return
        }
        _activeSession.value = ActiveClipSession(clips, startIndex, loopSingle)
    }

    fun advanceSession(): AudioClip? {
        val session = _activeSession.value ?: return null
        if (session.loopSingle) return session.currentClip
        val nextIndex = session.currentIndex + 1
        return if (nextIndex in session.clips.indices) {
            _activeSession.value = session.copy(currentIndex = nextIndex)
            session.clips[nextIndex]
        } else {
            _activeSession.value = null
            null
        }
    }

    fun clearSession() {
        _activeSession.value = null
    }

    fun exportJson(): String = encode(_playlists.value, _clips.value)

    @Synchronized
    fun restoreJson(raw: String?) {
        if (raw.isNullOrBlank()) return
        decode(raw)
        persist()
    }

    @Synchronized
    fun reloadAfterRestore() {
        _activeSession.value = null
        _playlists.value = emptyList()
        _clips.value = emptyList()
        loadFromDisk()
    }

    private fun loadFromDisk() {
        if (file.isFile) {
            runCatching { decode(file.readText(StandardCharsets.UTF_8)) }
                .onFailure { L.w(it, "Failed to read audio clips") }
        }
        ensureDefaultPlaylist()
    }

    private fun ensureDefaultPlaylist() {
        val current = _playlists.value
        if (current.none { it.id == DEFAULT_PLAYLIST_ID }) {
            _playlists.value =
                listOf(
                    ClipPlaylist(
                        id = DEFAULT_PLAYLIST_ID,
                        name = context.getString(R.string.lbl_default_clip_playlist),
                        isDefault = true,
                    )
                ) + current
        }
    }

    private fun persist() {
        ensureDefaultPlaylist()
        runCatching {
                val json = encode(_playlists.value, _clips.value)
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(json, StandardCharsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(json, StandardCharsets.UTF_8)
                    tmp.delete()
                }
            }
            .onFailure { L.e(it, "Failed to persist audio clips") }
    }

    private fun encode(playlists: List<ClipPlaylist>, clips: List<AudioClip>): String {
        val root = JSONObject()
        val pArr = JSONArray()
        for (p in playlists) {
            pArr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("default", p.isDefault)
                }
            )
        }
        val cArr = JSONArray()
        for (c in clips) {
            cArr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("songUid", c.songUid)
                    put("albumUid", c.albumUid)
                    put("title", c.title)
                    put("startMs", c.startMs)
                    put("endMs", c.endMs)
                    put("playlistId", c.playlistId)
                }
            )
        }
        root.put("playlists", pArr)
        root.put("clips", cArr)
        return root.toString()
    }

    private fun decode(raw: String) {
        val root = JSONObject(raw)
        val pArr = root.optJSONArray("playlists")
        val pOut = mutableListOf<ClipPlaylist>()
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                val o = pArr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                val name = o.optString("name").trim()
                if (id.isNotEmpty() && name.isNotEmpty()) {
                    pOut += ClipPlaylist(id, name, o.optBoolean("default", id == DEFAULT_PLAYLIST_ID))
                }
            }
        }
        val cArr = root.optJSONArray("clips")
        val cOut = mutableListOf<AudioClip>()
        if (cArr != null) {
            for (i in 0 until cArr.length()) {
                val o = cArr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                val songUid = o.optString("songUid").trim()
                val startMs = o.optLong("startMs", -1L)
                val endMs = o.optLong("endMs", -1L)
                if (id.isNotEmpty() && songUid.isNotEmpty() && endMs > startMs && startMs >= 0L) {
                    cOut +=
                        AudioClip(
                            id = id,
                            songUid = songUid,
                            albumUid = o.optString("albumUid"),
                            title = o.optString("title"),
                            startMs = startMs,
                            endMs = endMs,
                            playlistId = o.optString("playlistId", DEFAULT_PLAYLIST_ID),
                        )
                }
            }
        }
        _playlists.value = pOut
        _clips.value = cOut
        ensureDefaultPlaylist()
    }

    companion object {
        const val DEFAULT_PLAYLIST_ID = "default_clips"
        const val MIN_CLIP_DURATION_MS = 10_000L
        private const val FILE_NAME = "audio_clips.json"
    }
}
