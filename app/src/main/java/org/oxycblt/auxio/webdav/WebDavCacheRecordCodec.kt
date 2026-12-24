/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavCacheRecordCodec.kt is part of Auxio.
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
import android.net.Uri
import java.nio.charset.StandardCharsets
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.webdav.doujin.DoujinMeta

/** 无状态的缓存行编解码与字节前缀辅助，供 [WebDavLibraryCache] 委托调用。 */
internal object WebDavCacheRecordCodec {
    internal fun songRecordLine(
        context: Context,
        song: org.oxycblt.musikr.Song,
        clusterKey: String,
        passthrough: LyricsSpanReader?,
        inlineLyrics: Boolean = true,
    ): String {
        val webDavSong = song as? WebDavSong
        val url = song.uri.toString()
        val parts = ArrayList<String>(32)

        parts.add(field("t", quote(WebDavLibraryCache.REC_SONG)))
        parts.add(field("url", quote(url)))
        parts.add(field("ak", quote(clusterKey)))

        val fileName =
            webDavSong
                ?.let {
                    val p = it.uri.path ?: ""
                    p.substringAfterLast('/')
                }
                ?.takeIf { it.isNotEmpty() } ?: song.name.resolve(context)
        parts.add(field("name", quote(fileName)))
        parts.add(field("size", song.size.toString()))

        val parentDir =
            song.uri.path?.trimEnd('/')?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""
        parts.add(field("parentDirName", quote(parentDir)))
        parts.add(
            field("modifiedMs", (webDavSong?.modifiedMs ?: System.currentTimeMillis()).toString())
        )
        // 首次入库时间：ByDateAdded 排序与「添加日期」副标题的依据。
        // 老缓存行没有 ad 字段，读回来是 null，由加载方种成当天后补写一次盘。
        parts.add(field("ad", song.addedMs.toString()))

        val webDavCover = webDavSong?.cover as? WebDavCover
        val coverUrl = webDavCover?.url
        if (!coverUrl.isNullOrEmpty()) {
            parts.add(field("coverUrl", quote(coverUrl)))
        }
        val coverStamp = webDavCover?.stamp
        if (!coverStamp.isNullOrEmpty()) {
            parts.add(field("cs", quote(coverStamp)))
        }

        parts.add(field("title", quote(song.name.resolve(context))))
        parts.add(field("artist", quote(song.artists.firstOrNull()?.name?.resolve(context) ?: "")))
        parts.add(field("album", quote(song.album.name.resolve(context))))
        val trackVal = song.track
        if (trackVal != null) {
            parts.add(field("track", trackVal.toString()))
        }
        parts.add(field("durationMs", song.durationMs.toString()))

        if (inlineLyrics) {
            val lyrics = webDavSong?.lyrics?.takeIf { it.isNotEmpty() } ?: passthrough?.read(url)
            if (!lyrics.isNullOrEmpty()) {
                parts.add(field("lyrics", quote(lyrics)))
            }
        }

        if (!webDavSong?.albumArtist.isNullOrEmpty()) {
            parts.add(field("albumArtist", quote(webDavSong.albumArtist)))
        }
        if (!webDavSong?.genre.isNullOrEmpty()) {
            parts.add(field("genre", quote(webDavSong.genre)))
        }
        parts.add(field("trackNo", (webDavSong?.trackNo ?: (song.track ?: 0)).toString()))
        parts.add(field("trackTotal", (webDavSong?.trackTotal ?: 0).toString()))
        parts.add(field("discNo", (webDavSong?.discNo ?: (song.disc?.number ?: 0)).toString()))
        parts.add(field("discTotal", (webDavSong?.discTotal ?: 0).toString()))
        if (!webDavSong?.year.isNullOrEmpty()) {
            parts.add(field("year", quote(webDavSong.year)))
        }
        val audioFmt = webDavSong?.audioFormat
        if (!audioFmt.isNullOrEmpty()) {
            parts.add(field("format", quote(audioFmt)))
        }
        parts.add(field("bitrateKbps", song.bitrateKbps.toString()))
        parts.add(field("sampleRateHz", song.sampleRateHz.toString()))
        if (!webDavSong?.comment.isNullOrEmpty()) {
            parts.add(field("comment", quote(webDavSong.comment)))
        }
        if (!webDavSong?.description.isNullOrEmpty()) {
            parts.add(field("description", quote(webDavSong.description)))
        }
        if (!webDavSong?.summary.isNullOrEmpty()) {
            parts.add(field("summary", quote(webDavSong.summary)))
        }
        val rj = webDavSong?.rjCode ?: RjCodeExtractor.extract(url)
        if (!rj.isNullOrEmpty()) {
            parts.add(field("rjCode", quote(rj)))
        }

        val artistsJson = StringBuilder()
        artistsJson.append('[')
        for ((index, a) in song.artists.withIndex()) {
            if (index > 0) {
                artistsJson.append(',')
            }
            artistsJson.append(quote(a.name.resolve(context)))
        }
        artistsJson.append(']')
        parts.add(field("artists", artistsJson.toString()))

        if (!webDavSong?.etag.isNullOrEmpty()) {
            parts.add(field("etag", quote(webDavSong.etag)))
        }

        return parts.joinToString(prefix = "{", postfix = "}")
    }

    /** 从旧版他源歌曲 JSON 行里零解析剥离顶层 `"lyrics":"..."` 字段，避免旧他源行把主缓存继续撑大。 */
    internal fun stripInlineLyricsFromSongLine(
        bytes: ByteArray,
        length: Int,
        out: IntArray,
    ): String? {
        if (topLevelStringFields(bytes, length, LYRICS_SCAN_KEYS, out) < 0 || out[0] < 0) {
            return null
        }
        val valueStart = out[0] // 引号内的起点
        val valueEnd = valueStart + out[1] + 1 // 跳过右引号
        // 回溯找到 "lyrics" 键之前的逗号或起始引号
        var keyStart = valueStart - 1
        while (keyStart > 0 && bytes[keyStart] != COLON) keyStart--
        keyStart-- // 跳过 ':'
        while (keyStart > 0 && isJsonSpace(bytes[keyStart])) keyStart--
        if (keyStart <= 0 || bytes[keyStart] != QUOTE) return null
        keyStart--
        while (keyStart > 0 && bytes[keyStart] != QUOTE) keyStart--
        if (keyStart <= 0) return null
        // 决定吃掉前逗号还是后逗号
        var cutStart = keyStart
        var cutEnd = valueEnd
        var probeBefore = keyStart - 1
        while (probeBefore >= 0 && isJsonSpace(bytes[probeBefore])) probeBefore--
        if (probeBefore >= 0 && bytes[probeBefore] == COMMA) {
            cutStart = probeBefore
        } else {
            var probeAfter = valueEnd
            while (probeAfter < length && isJsonSpace(bytes[probeAfter])) probeAfter++
            if (probeAfter < length && bytes[probeAfter] == COMMA) {
                cutEnd = probeAfter + 1
            }
        }
        val sb = StringBuilder(length - (cutEnd - cutStart))
        sb.append(String(bytes, 0, cutStart, StandardCharsets.UTF_8))
        sb.append(String(bytes, cutEnd, length - cutEnd, StandardCharsets.UTF_8))
        return sb.toString()
    }

    /** 缓存行的类型字符（`h`/`a`/`s`），只看行首 8 个字节，绝不把可能带歌词的整行物化成字符串。 */
    internal fun cacheLineType(bytes: ByteArray): Char? {
        if (bytes.size < 8) return null
        if (bytes[0] != OPEN_BRACE || bytes[1] != QUOTE ||
            bytes[2] != 't'.code.toByte() || bytes[3] != QUOTE ||
            bytes[4] != COLON || bytes[5] != QUOTE || bytes[7] != QUOTE
        ) {
            return null
        }
        return bytes[6].toInt().toChar()
    }

    /** 按 [topLevelStringFields] 给出的 (起点, 字节数) 取出一个顶层字符串字段，不触碰同一行的其它正文。 */
    internal fun byteFieldString(bytes: ByteArray, from: Int, length: Int): String? =
        if (from < 0 || length <= 0) null
        else
            runCatching { unescapeJsonStringBytes(bytes.copyOfRange(from, from + length), length) }
                .getOrNull()

    /** 快速判断是否为专辑行（{"t":"a"...）或头行（{"t":"h"...），避免对 20KB+ 专辑行做无意义歌词字节扫描。 */
    internal fun isNonSongPrefix(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        return bytes[0] == OPEN_BRACE &&
            bytes[1] == QUOTE &&
            bytes[2] == 't'.code.toByte() &&
            bytes[3] == QUOTE &&
            bytes[4] == COLON &&
            bytes[5] == QUOTE &&
            (bytes[6] == 'a'.code.toByte() || bytes[6] == 'h'.code.toByte()) &&
            bytes[7] == QUOTE
    }

    /** 把读到的歌曲三元组落成对外可见的条目：专辑行里的 extras 与 `dm` 按 clusterKey 回填到各自专辑。 */
    internal fun mapSongRecords(
        songs: List<Triple<WebDavFileInfo, WebDavParsedMetadata, String?>>,
        albumExtraMap: Map<String, List<ExtraMediaItem>>,
        albumDoujinMap: Map<String, DoujinMeta>,
        albumDoujinStampMap: Map<String, String>,
    ): List<Pair<WebDavFileInfo, WebDavParsedMetadata>> {
        return songs.map { (fileInfo, meta, albumKey) ->
            val extras = albumExtraMap[albumKey].orEmpty()
            val withExtras =
                if (extras.isNotEmpty() && fileInfo.extraMedia.isEmpty()) {
                    fileInfo.copy(extraMedia = extras)
                } else {
                    fileInfo
                }
            val doujin = albumDoujinMap[albumKey]
            val doujinStamp = albumDoujinStampMap[albumKey]
            val withDoujin =
                if (
                    (doujin != null && withExtras.doujinMeta == null) ||
                        (doujinStamp != null && withExtras.doujinStamp == null)
                ) {
                    withExtras.copy(
                        doujinMeta = withExtras.doujinMeta ?: doujin,
                        doujinStamp = withExtras.doujinStamp ?: doujinStamp,
                    )
                } else {
                    withExtras
                }
            withDoujin to meta
        }
    }

    internal fun extraMediaFrom(map: Map<*, *>): ExtraMediaItem? {
        val uriStr = map.str("uri")
        if (uriStr.isNullOrEmpty()) {
            return null
        }
        val type =
            runCatching { ExtraMediaItem.MediaType.valueOf(map.str("type").orEmpty()) }
                .getOrDefault(ExtraMediaItem.MediaType.TXT)
        return ExtraMediaItem(
            name = map.str("name").orEmpty(),
            uri = Uri.parse(uriStr),
            type = type,
            sizeBytes = map.lng("size") ?: 0L,
            parentDirName = map.str("parentDirName").orEmpty(),
        )
    }

    internal fun songFrom(
        record: Map<String, Any?>
    ): Triple<WebDavFileInfo, WebDavParsedMetadata, String?>? {
        val url = record.str("url") ?: return null
        val albumKey = record.str("ak")
        val rawArtists = record["artists"]
        val artistsList =
            if (rawArtists is List<*>) {
                rawArtists.mapNotNull { it as? String }
            } else {
                emptyList()
            }

        val pair =
            buildParsedSong(
                url = url,
                rawName = record.str("name").orEmpty(),
                size = record.lng("size") ?: 0L,
                parentDir = record.str("parentDirName").orEmpty(),
                modifiedMs = record.lng("modifiedMs") ?: 0L,
                addedMs = record.lng("ad"),
                coverUrl = record.str("coverUrl")?.takeIf { it.isNotEmpty() && it != "null" },
                coverStamp = record.str("cs")?.takeIf { it.isNotEmpty() && it != "null" },
                etag = record.str("etag")?.takeIf { it.isNotEmpty() && it != "null" },
                rawTitle = record.str("title").orEmpty(),
                artist = record.str("artist").orEmpty(),
                album = record.str("album").orEmpty(),
                track = record.int("track"),
                durationMs = record.lng("durationMs") ?: 0L,
                albumArtist = record.str("albumArtist")?.takeIf { it.isNotBlank() && it != "null" },
                genre = record.str("genre")?.takeIf { it.isNotBlank() && it != "null" },
                trackNo = record.int("trackNo") ?: 0,
                trackTotal = record.int("trackTotal") ?: 0,
                discNo = record.int("discNo") ?: 0,
                discTotal = record.int("discTotal") ?: 0,
                year = record.str("year")?.takeIf { it.isNotBlank() && it != "null" },
                format = record.str("format")?.takeIf { it.isNotBlank() && it != "null" },
                bitrateKbps = record.int("bitrateKbps") ?: 320,
                sampleRateHz = record.int("sampleRateHz") ?: 44100,
                comment = record.str("comment")?.takeIf { it.isNotBlank() && it != "null" },
                description = record.str("description")?.takeIf { it.isNotBlank() && it != "null" },
                summary = record.str("summary")?.takeIf { it.isNotBlank() && it != "null" },
                rawRjCode = record.str("rjCode")?.takeIf { it.isNotBlank() && it != "null" },
                rawArtistsList = artistsList,
            )
        return Triple(pair.first, pair.second, albumKey)
    }

    internal fun buildParsedSong(
        url: String,
        rawName: String,
        size: Long,
        parentDir: String,
        modifiedMs: Long,
        addedMs: Long?,
        coverUrl: String?,
        coverStamp: String?,
        etag: String?,
        rawTitle: String,
        artist: String,
        album: String,
        track: Int?,
        durationMs: Long,
        albumArtist: String?,
        genre: String?,
        trackNo: Int,
        trackTotal: Int,
        discNo: Int,
        discTotal: Int,
        year: String?,
        format: String?,
        bitrateKbps: Int,
        sampleRateHz: Int,
        comment: String?,
        description: String?,
        summary: String?,
        rawRjCode: String?,
        rawArtistsList: List<String>,
    ): Pair<WebDavFileInfo, WebDavParsedMetadata> {
        var name = rawName
        if (name.isEmpty() && url.isNotEmpty()) {
            name = url.substringAfterLast('/')
        }
        val title = if (rawTitle.isEmpty()) name else rawTitle
        val rjCode = if (rawRjCode.isNullOrEmpty()) RjCodeExtractor.extract(url) else rawRjCode

        val artistsList = mutableListOf<String>()
        for (a in rawArtistsList) {
            for (norm in ArtistSplitter.splitAndNormalize(a)) {
                if (!artistsList.contains(norm)) {
                    artistsList.add(norm)
                }
            }
        }
        if (artistsList.isEmpty() && artist.isNotBlank() && artist != "Unknown Artist") {
            for (norm in ArtistSplitter.splitAndNormalize(artist)) {
                if (!artistsList.contains(norm)) {
                    artistsList.add(norm)
                }
            }
        }

        val fileInfo =
            WebDavFileInfo(
                url = url,
                name = name,
                size = size,
                parentDirName = parentDir,
                modifiedMs = if (modifiedMs != 0L) modifiedMs else System.currentTimeMillis(),
                coverUrl = coverUrl,
                coverStamp = coverStamp,
                etag = etag,
                extraMedia = emptyList(),
                addedMs = addedMs,
            )

        val meta =
            WebDavParsedMetadata(
                title = title,
                artist = artist,
                artists = artistsList,
                album = album,
                track = if (trackNo > 0) trackNo else track,
                durationMs = durationMs,
                // 缓存读取这一路永远不给歌词正文：正文只留在文件里，位置由 lyricsSpans 交出去。
                // 扫描路径（WebDavMetadataParser）才往这个字段填真内容。
                lyrics = null,
                albumArtist = albumArtist,
                genre = genre,
                year = year,
                trackNo = trackNo,
                trackTotal = trackTotal,
                discNo = discNo,
                discTotal = discTotal,
                bitrateKbps = bitrateKbps,
                sampleRateHz = sampleRateHz,
                format = format,
                comment = comment,
                description = description,
                summary = summary,
                rjCode = rjCode,
            )

        return fileInfo to meta
    }

    internal fun field(name: String, rawValue: String): String = NdJson.quote(name) + ":" + rawValue

    internal fun quote(value: String): String = NdJson.quote(value)

    internal fun Map<*, *>.str(key: String): String? = this[key] as? String

    internal fun Map<*, *>.lng(key: String): Long? = (this[key] as? String)?.toLongOrNull()

    internal fun Map<*, *>.int(key: String): Int? = (this[key] as? String)?.toIntOrNull()
}
