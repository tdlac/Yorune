/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * AlbumDiscoveryEngine.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.discover

import android.content.Context
import java.util.Calendar
import kotlin.random.Random
import org.oxycblt.auxio.playback.PlaybackHistoryManager
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Library

object AlbumDiscoveryEngine {

    /** 每日随机推荐专辑（带日期种子的洗牌算法，当天固定、隔日轮转） */
    fun getRandomDailyAlbums(albums: Collection<Album>, count: Int = 10): List<Album> {
        if (albums.isEmpty()) return emptyList()
        val calendar = Calendar.getInstance()
        val year = calendar.get(Calendar.YEAR)
        val month = calendar.get(Calendar.MONTH) + 1
        val day = calendar.get(Calendar.DAY_OF_MONTH)
        val dateSeed = year * 10000L + month * 100L + day
        return albums.shuffled(Random(dateSeed)).take(count)
    }

    /** 最近添加专辑（按专辑内曲目最大 dateAdded 倒排） */
    fun getRecentlyAddedAlbums(albums: Collection<Album>, count: Int = 15): List<Album> {
        if (albums.isEmpty()) return emptyList()
        return albums
            .sortedByDescending { album -> album.songs.maxOfOrNull { it.addedMs } ?: album.addedMs }
            .take(count)
    }

    /** 最近收听专辑（从播放历史曲目反向聚合专辑，去重保序） */
    fun getRecentlyListenedAlbums(
        library: Library?,
        context: Context,
        count: Int = 15,
    ): List<Album> {
        if (library == null || library.empty()) return emptyList()
        val recentSongUids = PlaybackHistoryManager.getRecentSongUids(context)
        val historyAlbums =
            recentSongUids
                .mapNotNull { uid -> library.findSong(uid)?.album }
                .distinctBy { it.uid }
                .take(count)

        if (historyAlbums.isNotEmpty()) {
            return historyAlbums
        }

        // 首次安装或无播放历史时，优雅降级展示最近添加的专辑
        return getRecentlyAddedAlbums(library.albums, count)
    }
}
