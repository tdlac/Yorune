/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * MiuiStatusBarLyricEmitter.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.lyrics

import android.content.Context
import android.content.Intent
import android.util.Log

/** 适配小米 HyperOS / MIUI 及第三方状态栏歌词模块的广播发射器。 遵循 com.miui.player.lyric 广播协议，支持高刷防抖与清空重置。 */
class MiuiStatusBarLyricEmitter(private val context: Context) {

    private var lastLyric: String? = null
    private var lastPlaying: Boolean? = null
    private var lastTitle: String? = null
    private var lastArtist: String? = null

    /** 发送状态栏歌词广播。 当内容与播放状态未发生改变时，自动拦截避免多余 IPC。 */
    fun emit(lyric: String, isPlaying: Boolean, title: String = "", artist: String = "") {
        val normalizedLyric = if (isPlaying) lyric.trim() else ""
        if (
            normalizedLyric == lastLyric &&
                isPlaying == lastPlaying &&
                title == lastTitle &&
                artist == lastArtist
        ) {
            return
        }

        lastLyric = normalizedLyric
        lastPlaying = isPlaying
        lastTitle = title
        lastArtist = artist

        val hasLyric = normalizedLyric.isNotBlank()
        val intent =
            Intent("com.miui.player.lyric").apply {
                // Android 8.0+ 后台广播必须附带 FLAG_RECEIVER_INCLUDE_BACKGROUND，否则后台 Receiver 无法接收
                addFlags(FLAG_RECEIVER_INCLUDE_BACKGROUND)
                putExtra("command", "lyric")
                putExtra("lyric", normalizedLyric)
                putExtra("extra_status", isPlaying && hasLyric)
                putExtra("has_lyric", hasLyric)
                putExtra("package", context.packageName)
                putExtra("title", title)
                putExtra("artist", artist)
            }

        Log.d("MiuiStatusBarLyricEmitter", "Broadcasting lyric: $normalizedLyric")

        try {
            context.sendBroadcast(intent)
        } catch (e: Exception) {
            Log.w("MiuiStatusBarLyricEmitter", "Failed to send broadcast", e)
        }
    }

    /** 清除状态栏歌词显示（如切歌或退出时）。 */
    fun clear() {
        emit(lyric = "", isPlaying = false, title = "", artist = "")
    }

    private companion object {
        private const val FLAG_RECEIVER_INCLUDE_BACKGROUND = 0x01000000
    }
}
