/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavModel.kt is part of Auxio.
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

import android.net.Uri
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.ReplayGainAdjustment

data class WebDavFileInfo(
    val url: String,
    val name: String,
    val size: Long,
    val parentDirName: String,
    val modifiedMs: Long = System.currentTimeMillis(),
    val coverUrl: String? = null,
    val coverStamp: String? = null,
    val etag: String? = null,
    val path: String = extractPathFromUrl(url),
    val extraMedia: List<ExtraMediaItem> = emptyList(),
    val doujinMeta: DoujinMeta? = null,
    val doujinStamp: String? = null,
    val scannedDoujinUrl: String? = null,
    val scannedDoujinStamp: String? = null,
    /** 首次入库时间；null 表示这份缓存条目还没有记录过（老缓存），由构建时种成当天。 */
    val addedMs: Long? = null,
) {
    companion object {
        /** 同一张专辑的歌只差最后一段，整条路径逐首解码等于把同一个目录解几千遍；目录段解一次存下来。 */
        private const val DECODED_DIR_LIMIT = 20000

        private val decodedDirs = ConcurrentHashMap<String, String>()

        fun extractPathFromUrl(url: String): String {
            return runCatching {
                    val pathOnly =
                        if (url.contains("://")) {
                            url.substringAfter("://").substringAfter('/', "")
                        } else {
                            url
                        }
                    val cut = pathOnly.lastIndexOf('/')
                    if (cut < 0) {
                        java.net.URLDecoder.decode(pathOnly, "UTF-8")
                    } else {
                        val dir = pathOnly.substring(0, cut)
                        val decodedDir =
                            decodedDirs[dir]
                                ?: java.net.URLDecoder.decode(dir, "UTF-8").also {
                                    if (decodedDirs.size < DECODED_DIR_LIMIT) {
                                        decodedDirs[dir] = it
                                    }
                                }
                        // '/' 不可能出现在转义序列里，所以分段解码与整条解码逐字符等价
                        decodedDir + java.net.URLDecoder.decode(pathOnly.substring(cut), "UTF-8")
                    }
                }
                .getOrDefault(url)
        }
    }
}

data class WebDavParsedMetadata(
    val title: String,
    val artist: String,
    val artists: List<String> = emptyList(),
    val album: String,
    val track: Int? = null,
    val durationMs: Long = 0L,
    val lyrics: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val trackNo: Int = 0,
    val trackTotal: Int = 0,
    val discNo: Int = 0,
    val discTotal: Int = 0,
    val bitrateKbps: Int = 320,
    val sampleRateHz: Int = 44100,
    val format: String? = null,
    val comment: String? = null,
    val description: String? = null,
    val summary: String? = null,
    val rjCode: String? = null,
)

fun createMusicUid(itemChar: Char, key: String): Music.UID {
    val validItemChar =
        when (itemChar) {
            's',
            'S' -> 's' // Song
            'a',
            'A' -> 'a' // Album
            'r',
            'R' -> 'r' // Artist
            'g',
            'G' -> 'g' // Genre
            'p',
            'P' -> 'p' // Playlist
            'c',
            'C' -> 'r' // Circle / Album Artist -> 规范映射为 Artist ('r')
            else -> 's'
        }
    return try {
        val uuid = UUID.nameUUIDFromBytes(key.toByteArray())
        Music.UID.fromString("ua$validItemChar$uuid")
            ?: run {
                val fallbackUuid =
                    UUID.nameUUIDFromBytes(
                        "fallback:$validItemChar:${key.hashCode()}".toByteArray()
                    )
                Music.UID.fromString("ua$validItemChar$fallbackUuid")!!
            }
    } catch (e: Exception) {
        val fallbackUuid =
            UUID.nameUUIDFromBytes("fallback:$validItemChar:${key.hashCode()}".toByteArray())
        Music.UID.fromString("ua$validItemChar$fallbackUuid")!!
    }
}

fun createMusicUid(key: String): Music.UID {
    val (itemChar, pureKey) =
        when {
            key.startsWith("song:") -> 's' to key.removePrefix("song:")
            key.startsWith("album:") -> 'a' to key.removePrefix("album:")
            key.startsWith("artist:") -> 'r' to key.removePrefix("artist:")
            key.startsWith("circle:") -> 'r' to key.removePrefix("circle:")
            key.startsWith("albumArtist:") ->
                'r' to "circle_${key.removePrefix("albumArtist:").trim().lowercase()}"
            key.startsWith("genre:") -> 'g' to key.removePrefix("genre:")
            key.startsWith("playlist:") -> 'p' to key.removePrefix("playlist:")
            else -> 's' to key
        }
    return createMusicUid(itemChar, pureKey)
}

class WebDavCover(
    val url: String,
    val authHeader: String? = null,
    val stamp: String? = null,
) : Cover {
    override val id: String =
        if (stamp.isNullOrEmpty()) {
            "webdav_cover:${UUID.nameUUIDFromBytes(url.toByteArray())}"
        } else {
            "webdav_cover:${UUID.nameUUIDFromBytes(url.toByteArray())}:$stamp"
        }

    override suspend fun open(): InputStream? {
        return WebDavCoverCache.openStream(url, authHeader)
    }

    override fun equals(other: Any?) =
        other is WebDavCover && url == other.url && stamp == other.stamp

    override fun hashCode() = 31 * url.hashCode() + (stamp?.hashCode() ?: 0)

    override fun toString() = "WebDavCover(url=$url, stamp=$stamp)"
}

class WebDavSong(
    override val uid: Music.UID,
    override val name: Name.Known,
    override val track: Int?,
    override var uri: Uri,
    override val path: Path,
    override val format: Format,
    override val size: Long,
    override var durationMs: Long,
    override var album: Album,
    override var artists: List<Artist>,
    override var genres: List<Genre> = emptyList(),
    override val bitrateKbps: Int = 320,
    override val sampleRateHz: Int = 44100,
    override val modifiedMs: Long = System.currentTimeMillis(),
    override val addedMs: Long = System.currentTimeMillis(),
    override var cover: Cover? = null,
    val lyrics: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val trackNo: Int = 0,
    val trackTotal: Int = 0,
    val discNo: Int = 0,
    val discTotal: Int = 0,
    val audioFormat: String? = null,
    val comment: String? = null,
    val description: String? = null,
    val summary: String? = null,
    val rjCode: String? = null,
    val etag: String? = null,
) : Song {
    override val disc: Disc? = if (discNo > 0) Disc(discNo, null) else null
    override val date: Date? = year?.toIntOrNull()?.let { Date.from(it) }
    override val replayGainAdjustment = ReplayGainAdjustment(null, null)

    override fun hashCode() = uid.hashCode()

    override fun equals(other: Any?) = other is Song && uid == other.uid

    override fun toString() = "WebDavSong(uid=$uid, name=${name.raw}, uri=$uri)"
}

val Song.rjCode: String?
    get() = (this as? WebDavSong)?.rjCode ?: RjCodeExtractor.extract(this.uri.toString())

class WebDavAlbum(
    override val uid: Music.UID,
    override val name: Name.Known,
    override val songs: Collection<Song>,
    override var artists: List<Artist>,
    override val addedMs: Long = System.currentTimeMillis(),
    override var covers: CoverCollection = CoverCollection.from(songs.mapNotNull { it.cover }),
    val rjCode: String? = null,
    var albumArtist: Artist? = null,
    var extraMedia: List<ExtraMediaItem> = emptyList(),
    var doujinMeta: DoujinMeta? = null,
    var doujinStamp: String? = null,
    var scannedDoujinUrl: String? = null,
    var scannedDoujinStamp: String? = null,
) : Album {
    override val durationMs: Long
        get() = songs.sumOf { it.durationMs }

    override val dates: Date.Range?
        get() = songs.mapNotNull { it.date }.ifEmpty { null }?.run { Date.Range(min(), max()) }

    override val releaseType: ReleaseType = ReleaseType.Album(null)

    override fun hashCode() = uid.hashCode()

    override fun equals(other: Any?) = other is Album && uid == other.uid

    override fun toString() = "WebDavAlbum(uid=$uid, name=${name.raw})"
}

class WebDavArtist(
    override val uid: Music.UID,
    override val name: Name.Known,
    override val songs: Collection<Song>,
    override val explicitAlbums: Collection<Album>,
    override val implicitAlbums: Collection<Album> = emptyList(),
) : Artist {
    override val durationMs: Long?
        get() = songs.sumOf { it.durationMs }

    override val covers: CoverCollection = CoverCollection.from(songs.mapNotNull { it.cover })
    override val genres: List<Genre> = emptyList()

    override fun hashCode() = uid.hashCode()

    override fun equals(other: Any?) = other is Artist && uid == other.uid

    override fun toString() = "WebDavArtist(uid=$uid, name=${name.raw})"
}

class WebDavGenre(
    override val uid: Music.UID,
    override val name: Name.Known,
    override val songs: Collection<Song>,
    override val artists: Collection<Artist>,
) : Genre {
    override val durationMs: Long
        get() = songs.sumOf { it.durationMs }

    override val covers: CoverCollection = CoverCollection.from(songs.mapNotNull { it.cover })

    override fun hashCode() = uid.hashCode()

    override fun equals(other: Any?) = other is Genre && uid == other.uid

    override fun toString() = "WebDavGenre(uid=$uid, name=${name.raw})"
}
