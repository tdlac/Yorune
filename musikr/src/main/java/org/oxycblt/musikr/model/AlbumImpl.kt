/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * AlbumImpl.kt is part of Auxio.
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
 
package org.oxycblt.musikr.model

import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.interpret.PreAlbum

internal interface AlbumCore {
    val preAlbum: PreAlbum
    val songs: Set<Song>

    fun resolveArtists(): List<Artist>
}

/**
 * Library-backed implementation of [Album].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class AlbumImpl internal constructor(private val core: AlbumCore) : Album {
    private val preAlbum = core.preAlbum

    override val uid = preAlbum.uid

    /**
     * 外部资料（DLsite 记录）带来的显示名与封面。
     *
     * 只能覆盖这两项，绝不动 [preAlbum]：它参与 [hashCode]/[equals]，是 Library 里 Set/Map
     * 的键，换掉等于把整个曲库索引打散。覆盖值本身不进哈希，所以改名换图不影响歌单、 播放历史与评分的关联。
     */
    var nameOverride: Name? = null
    var coversOverride: CoverCollection? = null

    /** app 侧挂 DLsite 记录用；musikr 不依赖它的具体类型。 */
    var sidecarMetadata: Any? = null

    override val name: Name
        get() = nameOverride ?: preAlbum.name

    override val releaseType = preAlbum.releaseType
    override val durationMs = core.songs.sumOf { it.durationMs }
    override val addedMs = core.songs.minOf { it.addedMs }

    private val derivedCovers by lazy { CoverCollection.from(core.songs.mapNotNull { it.cover }) }

    override val covers: CoverCollection
        get() = coversOverride ?: derivedCovers

    override val dates: Date.Range? =
        core.songs.mapNotNull { it.date }.ifEmpty { null }?.run { Date.Range(min(), max()) }

    override val artists: List<Artist>
        get() = core.resolveArtists()

    override val songs = core.songs

    private val hashCode = 31 * (31 * uid.hashCode() + preAlbum.hashCode()) + songs.hashCode()

    override fun hashCode() = hashCode

    override fun equals(other: Any?) =
        other is AlbumImpl && uid == other.uid && preAlbum == other.preAlbum && songs == other.songs

    override fun toString() = "Album(uid=$uid, name=$name)"

    fun a(other: AlbumImpl) = uid == other.uid
}
