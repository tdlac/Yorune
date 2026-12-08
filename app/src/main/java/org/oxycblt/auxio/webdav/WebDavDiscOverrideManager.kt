/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavDiscOverrideManager.kt is part of Auxio.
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

import android.content.Context
import android.content.SharedPreferences
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song

/** 管理同人音声/音乐专辑中音轨号、碟号的手动纠偏覆盖与本地持久化。 键规则：碟号 [album_uid]:[song_uid] -> Int；音轨号 t:[album_uid]:[song_uid] -> Int。 音轨号用 t: 前缀与碟号共存于同一份 prefs，备份因此只用一个条目就能带全两类覆盖。 */
object WebDavDiscOverrideManager {
    /** 备份层按这个名字整份导出/恢复，所以留出内部可见性。 */
    internal const val PREFS_NAME = "auxio_disc_override_prefs"
    internal const val TRACK_PREFIX = "t:"
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs =
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    private fun resolvePrefs(context: Context? = null): SharedPreferences? {
        if (prefs == null && context != null) {
            prefs =
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
        return prefs
    }

    /** 仅测试用：清空单例持有的 prefs 引用，让每个用例能注入独立假对象。 */
    internal fun resetForTest() {
        prefs = null
    }

    /** 获取指定专辑中特定曲目的光盘编号覆盖值（若未手动调整则返回 null） */
    fun getDiscOverride(albumUid: Music.UID, songUid: Music.UID, context: Context? = null): Int? {
        val sp = resolvePrefs(context) ?: return null
        val key = "${albumUid}:${songUid}"
        val value = sp.getInt(key, -1)
        return if (value > 0) value else null
    }

    /** 单独设置某曲目的光盘编号 */
    fun setDiscOverride(
        albumUid: Music.UID,
        songUid: Music.UID,
        discNo: Int,
        context: Context? = null,
    ) {
        val sp = resolvePrefs(context) ?: return
        val key = "${albumUid}:${songUid}"
        if (discNo > 0) {
            sp.edit().putInt(key, discNo).apply()
        } else {
            sp.edit().remove(key).apply()
        }
    }

    /** 获取指定专辑中特定曲目的音轨号覆盖值（若未手动调整则返回 null）。 */
    fun getTrackOverride(albumUid: Music.UID, songUid: Music.UID, context: Context? = null): Int? {
        val sp = resolvePrefs(context) ?: return null
        val value = sp.getInt(trackKey(albumUid, songUid), -1)
        return if (value > 0) value else null
    }

    /** 设置/清除某曲目的音轨号覆盖（<=0 表示清除）。 */
    fun setTrackOverride(
        albumUid: Music.UID,
        songUid: Music.UID,
        trackNo: Int,
        context: Context? = null,
    ) {
        val sp = resolvePrefs(context) ?: return
        val key = trackKey(albumUid, songUid)
        if (trackNo > 0) sp.edit().putInt(key, trackNo).apply() else sp.edit().remove(key).apply()
    }

    private fun trackKey(albumUid: Music.UID, songUid: Music.UID) =
        "$TRACK_PREFIX${albumUid}:${songUid}"

    /** 批量将一组曲目的光盘编号重设为新的 Disc 编号 */
    fun setDiscOverrides(
        albumUid: Music.UID,
        songs: List<Song>,
        discNo: Int,
        context: Context? = null,
    ) {
        val sp = resolvePrefs(context) ?: return
        val editor = sp.edit()
        for (song in songs) {
            val key = "${albumUid}:${song.uid}"
            if (discNo > 0) {
                editor.putInt(key, discNo)
            } else {
                editor.remove(key)
            }
        }
        editor.apply()
    }
}
