/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinAugmentedLibrary.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav.doujin

import org.oxycblt.auxio.webdav.WebDavArtist
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

/**
 * 把本地专辑的 DLsite 社团/CV 合成成真实体，挂到曲库上。
 *
 * 本地曲库由 musikr 从标签建出来，`albumArtists` 天生为空、`artists` 只有标签里的名字，所以 「社团」「艺术家」两个标签页永远看不到靠作品号抓来的本地专辑。这里不改
 * musikr 的图，只在 外面包一层，把合成实体并进去：
 * - 社团/ CV 的 uid 用与 [org.oxycblt.auxio.webdav.WebDavLibraryBuilder] 完全相同的规则生成，
 *   同名的云端社团或声优会与本地那一条**合并成同一个页面**，而不是各占一格。
 * - 同名实体的歌曲与专辑取并集，点进去能看到云端与本地两边的作品。
 *
 * 播放列表的增删改都返回新实例，所以要重新包一层，否则一次改动就把合成实体丢了。
 */
internal class DoujinAugmentedLibrary(
    private val delegate: MutableLibrary,
    private val extraArtists: List<Artist>,
    private val extraAlbumArtists: List<Artist>,
) : MutableLibrary by delegate {

    private val mergedArtists: Collection<Artist> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (extraArtists.isEmpty()) delegate.artists else mergeArtists(delegate.artists, extraArtists)
    }

    private val mergedAlbumArtists: Collection<Artist> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (extraAlbumArtists.isEmpty()) delegate.albumArtists
        else mergeArtists(delegate.albumArtists, extraAlbumArtists)
    }

    private val mergedArtistByUid: Map<Music.UID, Artist> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mergedArtists.associateBy { it.uid }
    }

    private val mergedAlbumArtistByUid: Map<Music.UID, Artist> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mergedAlbumArtists.associateBy { it.uid }
    }

    override val artists: Collection<Artist>
        get() = mergedArtists

    override val albumArtists: Collection<Artist>
        get() = mergedAlbumArtists

    override fun findArtist(uid: Music.UID): Artist? =
        if (extraArtists.isEmpty()) delegate.findArtist(uid) else mergedArtistByUid[uid]

    override fun findAlbumArtist(uid: Music.UID): Artist? =
        if (extraAlbumArtists.isEmpty()) delegate.findAlbumArtist(uid) else mergedAlbumArtistByUid[uid]

    override suspend fun createPlaylist(name: String, songs: List<Song>) =
        wrap(delegate.createPlaylist(name, songs))

    override suspend fun renamePlaylist(playlist: Playlist, name: String) =
        wrap(delegate.renamePlaylist(playlist, name))

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>) =
        wrap(delegate.addToPlaylist(playlist, songs))

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) =
        wrap(delegate.rewritePlaylist(playlist, songs))

    override suspend fun deletePlaylist(playlist: Playlist) =
        wrap(delegate.deletePlaylist(playlist))

    private fun wrap(next: MutableLibrary) =
        DoujinAugmentedLibrary(next, extraArtists, extraAlbumArtists)

    /** 同 uid 的两条合并成一条；名字沿用原有那条（云端/标签的说法优先于本地记录）。 */
    private fun mergeArtists(base: Collection<Artist>, extra: List<Artist>): List<Artist> {
        if (extra.isEmpty()) {
            return base.toList()
        }
        val byUid = LinkedHashMap<Music.UID, MutableList<Artist>>()
        for (artist in base) {
            byUid.getOrPut(artist.uid) { mutableListOf() }.add(artist)
        }
        for (artist in extra) {
            byUid.getOrPut(artist.uid) { mutableListOf() }.add(artist)
        }
        return byUid.map { (uid, group) ->
            val first = group.first()
            val knownName = first.name as? Name.Known
            when {
                group.size == 1 -> first
                knownName == null -> first
                else ->
                    WebDavArtist(
                        uid = uid,
                        name = knownName,
                        songs = group.flatMap { it.songs }.distinctBy { it.uid },
                        explicitAlbums = group.flatMap { it.explicitAlbums }.distinctBy { it.uid },
                        implicitAlbums = group.flatMap { it.implicitAlbums }.distinctBy { it.uid },
                    )
            }
        }
    }
}
