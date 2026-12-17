/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryBuilder.kt is part of Auxio.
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
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.interpret.Naming
import timber.log.Timber as L

object WebDavLibraryBuilder {
    private val naming = Naming.simple()
    private val NORM_REGEX = Regex("""[\s~ーー・—_－\-]""")

    /** A parsed remote file on its way to becoming a [org.oxycblt.musikr.Song]. */
    private class Candidate(
        val file: WebDavFileInfo,
        var meta: WebDavParsedMetadata,
        val uid: Music.UID,
    ) {
        var trackArtists: List<String> = emptyList()
        var trackAlbumArtists: List<String> = emptyList()
        var songArtists: List<String> = emptyList()
        var albumPrimaryArtists: List<String> = emptyList()
        /** 该候选最终采用的流派名（DLsite 官方分类优先，标签兜底），聚合与回填两阶段共用。 */
        var effectiveGenres: List<String> = emptyList()
    }

    private fun splitArtistNames(rawNames: List<String>): List<String> =
        rawNames
            .flatMap { raw -> ArtistSplitter.splitAndNormalize(raw) }
            .distinct()
            .filter { it.isNotEmpty() }

    /**
     * 标签兜底会把纯 RJ 号目录名当成 CV（如 "RJ01735453"）。有 dlsite 记录的真声优时， 这类占位值不该留在声优列表里，否则 CV 页会出现一个点进去空空的 RJ
     * 号条目。
     */
    private fun String.isRjCodePlaceholder(): Boolean =
        RjCodeExtractor.extractFromText(this)?.uppercase() == this.trim().uppercase()

    fun build(
        list: List<Pair<WebDavFileInfo, WebDavParsedMetadata>>,
        authHeader: String? = null,
    ): WebDavLibrary {
        val buildStart = System.currentTimeMillis()
        if (list.isEmpty()) {
            return WebDavLibrary(emptyList(), emptyList(), emptyList())
        }

        val dedupedList = LinkedHashMap<String, Pair<WebDavFileInfo, WebDavParsedMetadata>>(list.size)
        for (pair in list) {
            dedupedList[pair.first.url] = pair
        }

        val candidates =
            dedupedList.values.mapNotNull { (file, meta) ->
                runCatching { Candidate(file, meta, createMusicUid('s', file.url)) }
                    .getOrElse { e ->
                        L.w(e, "Failed to create candidate for %s", file.url)
                        null
                    }
            }

        val anchorCache = mutableMapOf<String, Pair<String, Boolean>>()
        val anchorResultMap = candidates.associate { it.uid to anchorPath(it.file, anchorCache) }
        val candidatesByAnchor =
            candidates.groupBy { anchorResultMap[it.uid]?.first ?: it.file.parentDirName }
        val candidateClusterKeyMap = mutableMapOf<Music.UID, String>()
        val albumMap = mutableMapOf<String, MutableList<Candidate>>()
        val artistMap = mutableMapOf<String, MutableList<Candidate>>()
        val albumArtistMap = mutableMapOf<String, MutableList<Candidate>>()
        val genreMap = mutableMapOf<String, MutableList<Candidate>>()
        /** [normalizeCircleKey] of each album cluster's circle, and the spelling to show for it. */
        val circleKeyByCluster = mutableMapOf<String, String>()
        val circleNameByKey = mutableMapOf<String, String>()

        for ((anchorKey, groupCandidates) in candidatesByAnchor) {
            val isSigned = groupCandidates.any { anchorResultMap[it.uid]?.second == true }

            if (isSigned) {
                val anchorDirName = anchorKey.substringAfterLast('/')
                val parsedFolder = WebDavMetadataParser.parseDoujinFolderName(anchorDirName)

                val folderAlbum = parsedFolder.albumName
                val folderCv = parsedFolder.cvs
                val folderRj = parsedFolder.rjCode

                val tagAlbum =
                    mode(
                        groupCandidates.mapNotNull { it.meta.album.takeIf { s -> s.isNotBlank() } }
                    ) ?: ""

                val normFolder = norm(folderAlbum)
                val normTag = norm(tagAlbum)

                // 覆盖前判定：目录作品名与标签专辑名规范化后互不包含才覆盖（防止目录名只是标签名的截断/翻译变体时被误改）
                val shouldOverride =
                    normFolder.isNotEmpty() &&
                        normTag.isNotEmpty() &&
                        !normFolder.contains(normTag) &&
                        !normTag.contains(normFolder)

                if (shouldOverride) {
                    val normCv = norm(folderCv)
                    val splitCv =
                        if (normCv.isNotEmpty() && !folderCv.isNullOrBlank()) {
                            ArtistSplitter.splitAndNormalize(folderCv)
                        } else {
                            emptyList()
                        }
                    for (c in groupCandidates) {
                        var newMeta = c.meta
                        if (!folderAlbum.isNullOrBlank()) {
                            newMeta = newMeta.copy(album = folderAlbum)
                        }
                        if (!folderRj.isNullOrBlank()) {
                            newMeta = newMeta.copy(rjCode = folderRj)
                        }
                        if (normCv.isNotEmpty() && !folderCv.isNullOrBlank()) {
                            val normArtist = norm(c.meta.artist)
                            if (normCv != normArtist) {
                                newMeta = newMeta.copy(artist = folderCv, artists = splitCv)
                            }
                        }
                        // albumArtist 保持标签值（同一社团），不用目录里解析出的 circle
                        c.meta = newMeta
                    }
                }
            }

            val canonicalAlbum =
                mode(groupCandidates.mapNotNull { it.meta.album.takeIf { s -> s.isNotBlank() } })
                    ?: ""
            val tagCircle =
                mode(
                        groupCandidates.mapNotNull {
                            it.meta.albumArtist?.takeIf { s -> s.isNotBlank() }
                        }
                    )
                    .orEmpty()
                    .trim()
            val canonicalAlbumArtist =
                tagCircle.ifBlank {
                    mode(
                        groupCandidates.mapNotNull { it.meta.artist.takeIf { s -> s.isNotBlank() } }
                    ) ?: ""
                }
            val albumClusterKey = clusterKey(canonicalAlbumArtist, canonicalAlbum)

            // 社团是单一实体，不能走 CV 切分器：「NO YOU, NO LIFE!」「がるまにオリジナル(乙女)」这类
            // 带逗号/括号/空格的社团名会被切成两半或掉右括号。写法以 DLsite 记录为准，标签只是兜底；
            // 两者都没有时不建社团条目，宁可让页面回退显示 CV。
            val recordCircle =
                groupCandidates
                    .firstNotNullOfOrNull { it.file.doujinMeta }
                    ?.let { it.origCircle.ifBlank { it.sellerCircle } }
                    .orEmpty()
                    .trim()
            val circleName = recordCircle.ifBlank { tagCircle }
            // "Unknown" 是标签里的占位值（实测 RJ01146981 的 albumartist 就是它），不是社团名：
            // 认了会在艺术家页造一个叫 Unknown 的幽灵社团并把作品吸进去。PC 侧的社团阶梯同样只认
            // 归一化后不等于 unknown 的名字。只过滤社团实体，canonicalAlbumArtist 不动——它决定专辑 uid。
            val circleKey = normalizeCircleKey(circleName).takeUnless { it == "unknown" }.orEmpty()
            if (circleKey.isNotEmpty()) {
                circleKeyByCluster[albumClusterKey] = circleKey
                if (recordCircle.isNotEmpty() || !circleNameByKey.containsKey(circleKey)) {
                    circleNameByKey[circleKey] = circleName
                }
                albumArtistMap.getOrPut(circleKey) { mutableListOf() }.addAll(groupCandidates)
            }

            for (c in groupCandidates) {
                candidateClusterKeyMap[c.uid] = albumClusterKey
                albumMap.getOrPut(albumClusterKey) { mutableListOf() }.add(c)

                // 语义 1（:111 与 :154）：artists 非空用之，否则 [artist]
                val tagArtists =
                    splitArtistNames(
                        if (c.meta.artists.isNotEmpty()) {
                            c.meta.artists
                        } else {
                            listOfNotNull(c.meta.artist.takeIf { it.isNotBlank() })
                        }
                    )
                // otome 整理的专辑把 CV 写进 TPE1 标签，手机端新加的只有 dlsite.json 的 cv 字段。
                // 两者合并去重（不丢弃标签里可能多出来的声优），但标签兜底出来的「RJ 号假 CV」
                // 在有真声优时必须剔除，否则 CV 页会多一个 RJ 号幽灵条目。uid 规则与 TPE1 派生的
                // 一致，故新专辑的声优能与同 CV 的其他作品聚合到同一个艺术家页。
                val dmCv = c.file.doujinMeta?.cv.orEmpty().flatMap { splitArtistNames(listOf(it)) }
                val tagArtistsReal =
                    if (dmCv.isEmpty()) tagArtists
                    else tagArtists.filterNot { it.isRjCodePlaceholder() }
                val effectiveArtists = (tagArtistsReal + dmCv).distinct()
                val hasDmCv = dmCv.isNotEmpty()
                c.trackArtists = effectiveArtists

                // 语义 2：社团整串保留，只做首尾空白清理
                val tAlbumArtists =
                    listOfNotNull(c.meta.albumArtist?.trim()?.takeIf { it.isNotEmpty() })
                c.trackAlbumArtists = tAlbumArtists

                // 语义 3（:279）：artists → 否则 [artist] → 仍空则 [albumArtist]
                c.songArtists =
                    if (hasDmCv || c.meta.artists.isNotEmpty() || !c.meta.artist.isNullOrBlank()) {
                        effectiveArtists
                    } else {
                        tAlbumArtists
                    }

                // 语义 4（:324）：artists → 否则 split([albumArtist 非空 ? albumArtist : artist])
                c.albumPrimaryArtists =
                    if (hasDmCv || c.meta.artists.isNotEmpty()) {
                        effectiveArtists
                    } else if (!c.meta.albumArtist.isNullOrBlank()) {
                        tAlbumArtists
                    } else {
                        effectiveArtists
                    }

                // 声优列表（CV）：只由 track 自身的 artist 聚合，确保不混入社团名
                for (artistName in c.trackArtists) {
                    artistMap.getOrPut(artistName) { mutableListOf() }.add(c)
                }

                // 流派口径统一（与属性弹窗、DoujinMeta 的注释一致）：DLsite 官方分类优先，
                // 音频标签只在记录没带分类时兜底。手动 RJ 抓取的专辑因此能进流派页——
                // 与社团/CV 的注入路径同构。custom_genres 译制标签不参与，别混进来。
                val dmGenres = c.file.doujinMeta?.genres.orEmpty().filter { it.isNotBlank() }
                val effectiveGenres =
                    if (dmGenres.isNotEmpty()) {
                        dmGenres.flatMap { GenreSplitter.split(it) }.distinct()
                    } else {
                        GenreSplitter.split(c.meta.genre)
                    }
                c.effectiveGenres = effectiveGenres
                for (genreName in effectiveGenres) {
                    genreMap.getOrPut(genreName) { mutableListOf() }.add(c)
                }
            }
        }

        val dummyAlbum =
            WebDavAlbum(
                createMusicUid('a', "placeholder:WebDAV"),
                naming.name("WebDAV", null),
                emptyList(),
                emptyList(),
            )
        val dummyArtist =
            WebDavArtist(
                createMusicUid('r', "placeholder:WebDAV"),
                naming.name("WebDAV", null),
                emptyList(),
                emptyList(),
            )

        // 同一张专辑的歌共用一个封面地址，而每个 WebDavCover 构造都要对地址做一次 MD5
        val coverByUrl = HashMap<Pair<String, String?>, WebDavCover>()
        val songs =
            candidates.mapNotNull { c ->
                runCatching {
                        val uri = Uri.parse(c.file.url)
                        val path =
                            Path(
                                Volume.ThirdParty(uri),
                                Components.parseUnix(uri?.path ?: "/${c.file.name}"),
                            )
                        val songCover =
                            c.file.coverUrl?.let { coverUrl ->
                                coverByUrl.getOrPut(coverUrl to c.file.coverStamp) {
                                    val effectiveAuth =
                                        if (
                                            authHeader != null &&
                                                RemoteBackendMode.fromUrl(coverUrl) ==
                                                    RemoteBackendMode.WEBDAV
                                        ) {
                                            authHeader
                                        } else {
                                            null
                                        }
                                    WebDavCover(coverUrl, effectiveAuth, c.file.coverStamp)
                                }
                            }
                        val effTrack = if (c.meta.trackNo > 0) c.meta.trackNo else c.meta.track
                        WebDavSong(
                            uid = c.uid,
                            name = naming.name(c.meta.title, null),
                            track = effTrack,
                            uri = uri,
                            path = path,
                            format = inferFormat(c.file.name),
                            size = c.file.size,
                            durationMs = c.meta.durationMs,
                            album = dummyAlbum,
                            artists = emptyList(),
                            genres = emptyList(),
                            bitrateKbps = c.meta.bitrateKbps,
                            sampleRateHz = c.meta.sampleRateHz,
                            modifiedMs = c.file.modifiedMs,
                            addedMs = c.file.addedMs ?: buildStart,
                            cover = songCover,
                            lyrics = c.meta.lyrics,
                            albumArtist = c.meta.albumArtist,
                            genre = c.meta.genre,
                            year = c.meta.year,
                            trackNo = c.meta.trackNo,
                            trackTotal = c.meta.trackTotal,
                            discNo = c.meta.discNo,
                            discTotal = c.meta.discTotal,
                            audioFormat = c.meta.format,
                            comment = c.meta.comment,
                            description = c.meta.description,
                            summary = c.meta.summary,
                            rjCode = c.meta.rjCode,
                            etag = c.file.etag,
                        )
                    }
                    .getOrElse { e ->
                        L.w(e, "Failed to build song for %s", c.file.url)
                        null
                    }
            }

        val songByUid = songs.associateBy { it.uid }
        val candidateByUid = candidates.associateBy { it.uid }

        // 合并因目录拆分导致的同专辑多份：按 (社团, 去碟片号后的专辑名) 归并
        // 同时更新 candidateClusterKeyMap，让被合并的歌曲指向主专辑 key
        val mergedAlbumMap = mergeSplitAlbums(albumMap, candidateClusterKeyMap)

        val albumsWithKey =
            mergedAlbumMap.mapNotNull { (clusterKey, cList) ->
                runCatching {
                        // 显示名优先用 dlsite.json 的正式作品名，取代 RJ 号/目录名这类兜底值——这正是
                        // otome 写进 TALB 标签的效果。只改显示名，不动 clusterKey，album.uid 因此不变，
                        // 专辑评分/播放历史/歌单关联全部保全。
                        val recordTitle =
                            cList
                                .firstNotNullOfOrNull { it.file.doujinMeta }
                                ?.title
                                ?.trim()
                                .takeUnless { it.isNullOrBlank() }
                        val albumName = recordTitle ?: albumNameFromKey(clusterKey)
                        val albumSongs = cList.mapNotNull { songByUid[it.uid] }
                        val albumUid = createMusicUid('a', "album:$clusterKey")
                        val albumCoverPairs =
                            cList.mapNotNull { c -> c.file.coverUrl?.let { it to c.file.coverStamp } }.distinct()
                        val dlsiteCoverUrl =
                            cList.firstNotNullOfOrNull { c ->
                                c.file.doujinMeta
                                    ?.coverUrl
                                    ?.trim()
                                    ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                            }
                        // 若当前封面仅来自压缩包内自动猜图，优先采用 DLsite 原网页官方封面；特典图片作为可选项保留在画册中
                        val onlyAutoGuessedZipCover =
                            albumCoverPairs.isNotEmpty() &&
                                albumCoverPairs.all { (u, _) -> ZipUrl.isZipUrl(u) }
                        val resolvedAlbumCovers =
                            if (dlsiteCoverUrl != null && (albumCoverPairs.isEmpty() || onlyAutoGuessedZipCover)) {
                                val official =
                                    coverByUrl.getOrPut(dlsiteCoverUrl to null) {
                                        WebDavCover(dlsiteCoverUrl, null, null)
                                    }
                                for (song in albumSongs) {
                                    song.cover = official
                                }
                                listOf(official)
                            } else if (albumCoverPairs.isNotEmpty()) {
                                albumCoverPairs.map { (url, stamp) ->
                                    coverByUrl.getOrPut(url to stamp) {
                                        val effectiveAuth =
                                            if (
                                                authHeader != null &&
                                                    RemoteBackendMode.fromUrl(url) ==
                                                        RemoteBackendMode.WEBDAV &&
                                                    !url.contains("dlsite.jp", ignoreCase = true)
                                            ) {
                                                authHeader
                                            } else {
                                                null
                                            }
                                        WebDavCover(url, effectiveAuth, stamp)
                                    }
                                }
                            } else {
                                albumSongs.mapNotNull { it.cover }
                            }
                        val albumCovers = CoverCollection.from(resolvedAlbumCovers)
                        val albumRjCode = cList.mapNotNull { it.meta.rjCode }.firstOrNull()
                        val albumExtras =
                            cList
                                .flatMap { it.file.extraMedia }
                                .distinctBy { it.uri.toString() }
                                .map {
                                    if (
                                        authHeader != null &&
                                            it.authHeader == null &&
                                            RemoteBackendMode.fromUrl(it.uri.toString()) ==
                                                RemoteBackendMode.WEBDAV
                                    ) {
                                        it.copy(authHeader = authHeader)
                                    } else {
                                        it
                                    }
                                }
                        val album =
                            WebDavAlbum(
                                uid = albumUid,
                                name = naming.name(albumName, null),
                                songs = albumSongs,
                                artists = emptyList(),
                                // 专辑没有独立的首次入库记录：取成员歌曲里最早的 addedMs。
                                addedMs = albumSongs.minOfOrNull { it.addedMs } ?: buildStart,
                                covers = albumCovers,
                                rjCode = albumRjCode,
                                extraMedia = albumExtras,
                                doujinMeta = cList.firstNotNullOfOrNull { it.file.doujinMeta },
                                doujinStamp = cList.firstNotNullOfOrNull { it.file.doujinStamp },
                                scannedDoujinUrl = cList.firstNotNullOfOrNull { it.file.scannedDoujinUrl },
                                scannedDoujinStamp = cList.firstNotNullOfOrNull { it.file.scannedDoujinStamp },
                            )
                        clusterKey to album
                    }
                    .getOrElse { e ->
                        L.w(e, "Failed to build album for %s", clusterKey)
                        null
                    }
            }
        val albums = albumsWithKey.map { it.second }
        val albumByClusterKey = albumsWithKey.toMap()

        // 关键：在构建 Artist 之前，立即将真实的 Album 实体赋给每个歌曲，避免 artist.explicitAlbums 引用 dummyAlbum("WebDAV")
        for (song in songs) {
            val clusterKey = candidateClusterKeyMap[song.uid]
            val alb =
                if (clusterKey != null) albumByClusterKey[clusterKey] ?: dummyAlbum else dummyAlbum
            song.album = alb
        }

        val artists =
            artistMap.mapNotNull { (artistName, cList) ->
                runCatching {
                        val artistSongs = cList.mapNotNull { songByUid[it.uid] }
                        val artistUid = createMusicUid('r', "artist:$artistName")
                        // 此时 song.album 已经是真实专辑，过滤掉 dummyAlbum 和 "WebDAV" 假专辑
                        val artistAlbums =
                            artistSongs
                                .map { it.album }
                                .filter {
                                    it != dummyAlbum && (it.name as? Name.Known)?.raw != "WebDAV"
                                }
                                .distinctBy { it.uid }
                        WebDavArtist(
                            uid = artistUid,
                            name = naming.name(artistName, null),
                            songs = artistSongs,
                            explicitAlbums = artistAlbums,
                            implicitAlbums = emptyList(),
                        )
                    }
                    .getOrElse { e ->
                        L.w(e, "Failed to build artist for %s", artistName)
                        null
                    }
            }
        val artistByName = artists.associateBy { it.name.raw }

        for (song in songs) {
            val c = candidateByUid[song.uid] ?: continue
            val arts = c.songArtists.mapNotNull { artistByName[it] }.ifEmpty { listOf(dummyArtist) }
            song.artists = arts
        }

        val genres =
            genreMap.mapNotNull { (genreName, cList) ->
                runCatching {
                        val genreSongs = cList.mapNotNull { songByUid[it.uid] }
                        val genreUid = createMusicUid('g', "genre:$genreName")
                        val genreArtists =
                            genreSongs
                                .flatMap { it.artists }
                                .filter { it != dummyArtist }
                                .distinctBy { it.uid }
                        WebDavGenre(
                            uid = genreUid,
                            name = naming.name(genreName, null),
                            songs = genreSongs,
                            artists = genreArtists,
                        )
                    }
                    .getOrElse { e ->
                        L.w(e, "Failed to build genre for %s", genreName)
                        null
                    }
            }
        val genreByName = genres.associateBy { it.name.raw }

        for (song in songs) {
            val c = candidateByUid[song.uid] ?: continue
            // 与聚合阶段同一份 effectiveGenres，保证流派实体回填与 genreMap 一致
            val songGenres = c.effectiveGenres.mapNotNull { genreByName[it] }
            if (songGenres.isNotEmpty()) {
                song.genres = songGenres
            }
        }

        for ((clusterKey, album) in albumsWithKey) {
            val cList = albumMap[clusterKey] ?: emptyList()
            val primaryArtistNames = cList.flatMap { it.albumPrimaryArtists }.distinct()
            val primaryArtists = primaryArtistNames.mapNotNull { artistByName[it] }
            album.artists =
                if (primaryArtists.isNotEmpty()) {
                    primaryArtists
                } else {
                    album.songs
                        .flatMap { it.artists }
                        .filter { it != dummyArtist }
                        .distinctBy { it.uid }
                }
        }

        val albumArtistsByKey =
            albumArtistMap
                .mapNotNull { (circleKey, cList) ->
                    runCatching {
                            val circleName = circleNameByKey[circleKey].orEmpty()
                            val circleSongs = cList.mapNotNull { songByUid[it.uid] }
                            val circleUid = createMusicUid('r', "artist:circle_$circleKey")
                            val circleAlbums =
                                circleSongs
                                    .map { it.album }
                                    .filter {
                                        it != dummyAlbum &&
                                            (it.name as? Name.Known)?.raw != "WebDAV"
                                    }
                                    .distinctBy { it.uid }
                            circleKey to
                                WebDavArtist(
                                    uid = circleUid,
                                    name = naming.name(circleName, null),
                                    songs = circleSongs,
                                    explicitAlbums = circleAlbums,
                                    implicitAlbums = emptyList(),
                                )
                        }
                        .getOrElse { e ->
                            L.w(e, "Failed to build albumArtist for %s", circleKey)
                            null
                        }
                }
                .toMap()
        val albumArtists = albumArtistsByKey.values.toList()
        for ((clusterKey, album) in albumsWithKey) {
            album.albumArtist = circleKeyByCluster[clusterKey]?.let { albumArtistsByKey[it] }
        }

        val buildDuration = System.currentTimeMillis() - buildStart
        L.d("WebDavLibraryBuilder.build took ${buildDuration}ms (candidates: ${candidates.size})")
        return WebDavLibrary(songs, albums, artists, genres, emptyList(), albumArtists)
    }

    private fun inferFormat(fileName: String): Format {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "mp3" -> Format.MPEG3
            "flac" -> Format.FLAC
            "m4a",
            "mp4" -> Format.MPEG4(null)
            "aac" -> Format.AAC
            "ogg" -> Format.Ogg(Format.Vorbis)
            "opus" -> Format.Opus
            "wav" -> Format.Wav
            else -> Format.MPEG3
        }
    }

    private val ALBUM_ROOT_REGEX = Regex("""(?i)[rvbj]\d{6,8}""")
    private val RJ_REGEX = Regex("""(?i)\b(?:RJ|BJ|VJ|RE)\d{6,8}\b""")

    private fun isStandardAlbumDir(name: String): Boolean =
        name.startsWith("[") || name.startsWith("【") || ALBUM_ROOT_REGEX.containsMatchIn(name)

    private val CV_PREFIX_REGEX =
        Regex("""(?i)^(?:CV|CAST|出演)\s*[.．:：]?\s*([^\s()\[\]（）【】_、]+?)[_\s]+(.+)$""")
    private val CV_BRACKET_REGEX =
        Regex("""(?i)[(\[（【]\s*(?:CV|CAST|出演)\s*[.．:：、]?\s*([^()\[\]（）【】]+)[)\]）】]""")

    internal fun isSignedFolder(leaf: String, outerDirs: List<String>): Boolean {
        // 硬前提：该目录在路径上存在更外层的标准专辑目录（嵌套在别的专辑里）。顶层专辑目录一律不降级。
        if (outerDirs.none { isStandardAlbumDir(it) }) {
            return false
        }

        // S1：目录名解析出 CV/CAST/出演 署名（前缀式或括号显式标记）
        val hasCvSignature =
            CV_PREFIX_REGEX.containsMatchIn(leaf) || CV_BRACKET_REGEX.containsMatchIn(leaf)
        if (hasCvSignature) {
            return true
        }

        // S2：以 [/【 开头 且目录自带 RJ/BJ 号，且该号 != 祖先专辑目录解析出的 RJ 号
        val isBracketStart = leaf.startsWith("[") || leaf.startsWith("【")
        if (isBracketStart) {
            val leafRj = RJ_REGEX.find(leaf)?.value?.uppercase()
            if (leafRj != null) {
                val ancRj =
                    outerDirs
                        .asReversed()
                        .mapNotNull { RJ_REGEX.find(it)?.value?.uppercase() }
                        .firstOrNull()
                if (ancRj != null && leafRj != ancRj) {
                    return true
                }
            }
        }

        return false
    }

    internal fun anchorPath(
        file: WebDavFileInfo,
        cache: MutableMap<String, Pair<String, Boolean>>? = null,
    ): Pair<String, Boolean> {
        if (ZipUrl.isZipUrl(file.url)) {
            val archiveUrl = ZipUrl.extractRootArchiveUrl(file.url)
            if (!archiveUrl.isNullOrEmpty()) {
                return "zip:$archiveUrl" to false
            }
        }
        val dirKey = file.path.substringBeforeLast('/')
        if (cache != null) {
            val cached = cache[dirKey]
            if (cached != null) return cached
        }
        val segments = file.path.split('/').filter { it.isNotBlank() }
        val dirSegments = if (segments.size > 1) segments.dropLast(1) else segments
        if (dirSegments.isEmpty()) {
            val res = file.parentDirName to false
            cache?.put(dirKey, res)
            return res
        }

        for (i in dirSegments.indices.reversed()) {
            val seg = dirSegments[i].trim()
            val outer = dirSegments.take(i).map { it.trim() }

            if (isSignedFolder(seg, outer)) {
                val res = dirSegments.take(i + 1).joinToString("/") to true
                cache?.put(dirKey, res)
                return res
            }

            if (isStandardAlbumDir(seg)) {
                val res = dirSegments.take(i + 1).joinToString("/") to false
                cache?.put(dirKey, res)
                return res
            }
        }
        val res = file.parentDirName to false
        cache?.put(dirKey, res)
        return res
    }

    internal fun norm(x: String?): String = x?.replace(NORM_REGEX, "")?.lowercase().orEmpty()

    private fun mode(values: List<String>): String? {
        if (values.isEmpty()) return null
        return values
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .firstOrNull()
            ?.key
    }

    private fun clusterKey(canonicalArtist: String, canonicalAlbum: String): String =
        "$canonicalArtist|||$canonicalAlbum"

    private fun albumNameFromKey(clusterKey: String): String = clusterKey.substringAfter("|||")

    /**
     * 合并因目录结构被拆成多份的同一张专辑。
     *
     * 多碟装作品常被放进 Disc 1 / Disc 2 之类的子目录，按目录分组后会产生多张专辑， 其中只有第一份带封面和元数据。这里按 (社团, 去碟片号后的专辑名) 归并，
     * 让所有碟片回到同一张专辑下。
     *
     * @param albumMap 原始的专辑映射
     * @param candidateClusterKeyMap 歌曲到专辑 key 的映射，会被更新以指向合并后的主 key
     * @return 合并后的专辑映射
     */
    private fun mergeSplitAlbums(
        albumMap: Map<String, MutableList<Candidate>>,
        candidateClusterKeyMap: MutableMap<Music.UID, String>,
    ): Map<String, MutableList<Candidate>> {
        if (albumMap.size <= 1) return albumMap

        // 解析每个 clusterKey 的 (artist, albumName)
        val parsed =
            albumMap.map { (key, list) ->
                val artist = key.substringBefore("|||")
                val albumName = key.substringAfter("|||")
                key to (artist to albumName)
            }

        // 按 (artist, 去碟片号后的 albumName) 分组
        val mergeGroups =
            parsed.groupBy { (_, pair) ->
                val (artist, albumName) = pair
                artist to stripDiscIndicator(albumName)
            }

        // 没有需要合并的组，直接返回原 map
        val hasMerges = mergeGroups.any { it.value.size > 1 }
        if (!hasMerges) return albumMap

        // 构建合并后的 map：每组取第一个 key 作为主 key，合并所有 list
        val result = LinkedHashMap<String, MutableList<Candidate>>()
        for ((_, entries) in mergeGroups) {
            val primaryKey = entries.first().first
            val mergedList = mutableListOf<Candidate>()
            for ((key, _) in entries) {
                albumMap[key]?.let { list ->
                    mergedList.addAll(list)
                    // 更新 candidateClusterKeyMap，让被合并的歌曲指向主 key
                    if (key != primaryKey) {
                        for (candidate in list) {
                            candidateClusterKeyMap[candidate.uid] = primaryKey
                        }
                    }
                }
            }
            result[primaryKey] = mergedList
        }
        return result
    }

    /**
     * 去掉专辑名里的碟片标识，用于判断多碟是否属于同一张专辑。
     *
     * 匹配模式：
     * - "Disc 1", "Disc 2", "Disk 1"
     * - "碟片 1", "碟片2"
     * - "CD 1", "CD2"
     * - 末尾的 " - Disc 1" 或 " (Disc 2)"
     */
    private fun stripDiscIndicator(name: String): String {
        val trimmed = name.trim()
        // 去掉末尾的碟片标识（带分隔符）
        val withoutSuffix = DISC_SUFFIX_REGEX.replace(trimmed, "").trim()
        // 去掉开头的碟片标识
        return DISC_PREFIX_REGEX.replace(withoutSuffix, "").trim()
    }

    // 匹配末尾的碟片标识：可选的分隔符 + Disc/Disk/CD/碟片 + 可选空格 + 数字
    private val DISC_SUFFIX_REGEX =
        Regex("""[\s\-–—(（]*\s*(?:Disc|Disk|CD|碟片)\s*\d+\s*[)）]?\s*$""", RegexOption.IGNORE_CASE)
    // 匹配开头的碟片标识：Disc/Disk/CD/碟片 + 可选空格 + 数字 + 可选分隔符
    private val DISC_PREFIX_REGEX =
        Regex("""^\s*(?:Disc|Disk|CD|碟片)\s*\d+\s*[\s\-–—,，]*\s*""", RegexOption.IGNORE_CASE)
}
