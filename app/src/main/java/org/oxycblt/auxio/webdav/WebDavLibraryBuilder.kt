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
import org.oxycblt.auxio.webdav.doujin.personIdentityKey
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
        val anchorKey: String,
        val isSigned: Boolean,
    ) {
        var clusterKey: String = ""
        var song: WebDavSong? = null
        var trackArtists: List<String> = emptyList()
        var trackAlbumArtists: List<String> = emptyList()
        var songArtists: List<String> = emptyList()
        var albumPrimaryArtists: List<String> = emptyList()
        /** 该候选最终采用的流派名（DLsite 官方分类优先，标签兜底），聚合与回填两阶段共用。 */
        var effectiveGenres: List<String> = emptyList()
    }

    private class ClusterTables(
        val albumMap: LinkedHashMap<String, MutableList<Candidate>>,
        val artistMap: LinkedHashMap<String, MutableList<Candidate>>,
        val artistNameVotes: HashMap<String, LinkedHashMap<String, Int>>,
        val albumArtistMap: LinkedHashMap<String, MutableList<Candidate>>,
        val genreMap: LinkedHashMap<String, MutableList<Candidate>>,
        val circleKeyByCluster: HashMap<String, String>,
        val circleNameByKey: HashMap<String, String>,
    )

    private fun splitArtistNames(
        rawNames: List<String>,
        splitCache: HashMap<String, List<String>>? = null,
    ): List<String> {
        if (rawNames.isEmpty()) return emptyList()
        if (rawNames.size == 1) {
            val single = rawNames[0]
            if (single.isBlank()) return emptyList()
            val parts =
                if (splitCache != null) {
                    splitCache.getOrPut(single) { ArtistSplitter.splitAndNormalize(single) }
                } else {
                    ArtistSplitter.splitAndNormalize(single)
                }
            if (parts.isEmpty()) return emptyList()
            if (parts.size == 1) return if (parts[0].isNotEmpty()) parts else emptyList()
            val seen = HashSet<String>(parts.size * 2)
            val out = ArrayList<String>(parts.size)
            for (p in parts) {
                if (p.isNotEmpty() && seen.add(artistKeyOf(p))) {
                    out.add(p)
                }
            }
            return out
        }
        val seen = HashSet<String>(rawNames.size * 2)
        val out = ArrayList<String>(rawNames.size)
        for (raw in rawNames) {
            val parts =
                if (splitCache != null) {
                    splitCache.getOrPut(raw) { ArtistSplitter.splitAndNormalize(raw) }
                } else {
                    ArtistSplitter.splitAndNormalize(raw)
                }
            for (p in parts) {
                if (p.isNotEmpty() && seen.add(artistKeyOf(p))) {
                    out.add(p)
                }
            }
        }
        return out
    }

    private fun artistKeyOf(name: String): String =
        personIdentityKey(name).ifEmpty { name.trim().lowercase() }

    /**
     * 标签兜底会把纯 RJ 号目录名当成 CV（如 "RJ01735453"）。有 dlsite 记录的真声优时， 这类占位值不该留在声优列表里，否则 CV 页会出现一个点进去空空的 RJ
     * 号条目。
     */
    private fun String.isRjCodePlaceholder(): Boolean {
        val trimmed = this.trim()
        if (trimmed.length !in 8..10) return false
        val c0 = trimmed[0]
        if (c0 != 'R' && c0 != 'r' && c0 != 'B' && c0 != 'b' && c0 != 'V' && c0 != 'v') {
            return false
        }
        return RjCodeExtractor.extractFromText(trimmed)?.uppercase() == trimmed.uppercase()
    }

    fun build(
        list: List<Pair<WebDavFileInfo, WebDavParsedMetadata>>,
        authHeader: String? = null,
    ): WebDavLibrary {
        val buildStart = System.currentTimeMillis()
        if (list.isEmpty()) {
            return WebDavLibrary(emptyList(), emptyList(), emptyList())
        }

        val (candidates, candidatesByAnchor) = buildCandidatesAndAnchors(list)
        val tPhase1Start = System.currentTimeMillis()

        val tables = clusterCandidates(candidatesByAnchor)
        val tPhase2Start = System.currentTimeMillis()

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
        val coverByUrl = HashMap<Pair<String, String?>, WebDavCover>(1024)
        val songs = buildSongs(candidates, dummyAlbum, authHeader, buildStart, coverByUrl)
        val tPhase3Start = System.currentTimeMillis()

        val library =
            buildMusicGraph(
                candidates = candidates,
                songs = songs,
                tables = tables,
                dummyAlbum = dummyAlbum,
                dummyArtist = dummyArtist,
                authHeader = authHeader,
                buildStart = buildStart,
                coverByUrl = coverByUrl,
            )
        val buildEnd = System.currentTimeMillis()
        L.d(
            "WebDavLibraryBuilder.build took ${buildEnd - buildStart}ms (candidates: ${candidates.size}, " +
                "uid+anchor=${tPhase1Start - buildStart}ms, cluster=${tPhase2Start - tPhase1Start}ms, " +
                "songs=${tPhase3Start - tPhase2Start}ms, graph=${buildEnd - tPhase3Start}ms)"
        )
        return library
    }

    private fun buildCandidatesAndAnchors(
        list: List<Pair<WebDavFileInfo, WebDavParsedMetadata>>
    ): Pair<ArrayList<Candidate>, LinkedHashMap<String, ArrayList<Candidate>>> {
        val dedupedList = LinkedHashMap<String, Pair<WebDavFileInfo, WebDavParsedMetadata>>(list.size * 4 / 3 + 16)
        for (pair in list) {
            dedupedList[pair.first.url] = pair
        }

        val anchorCache = HashMap<String, Pair<String, Boolean>>(1024)
        val candidates = ArrayList<Candidate>(dedupedList.size)
        val candidatesByAnchor = LinkedHashMap<String, ArrayList<Candidate>>(1024)
        for ((file, meta) in dedupedList.values) {
            try {
                val uid = file.precomputedUid ?: createMusicUid('s', file.url)
                val cachedAnchorKey = file.precomputedAnchorKey
                val anchorKey: String
                val isSigned: Boolean
                if (cachedAnchorKey != null) {
                    anchorKey = cachedAnchorKey
                    isSigned = file.precomputedIsSigned
                } else {
                    val resolved = anchorPath(file, anchorCache)
                    anchorKey = resolved.first
                    isSigned = resolved.second
                }
                val c = Candidate(file, meta, uid, anchorKey, isSigned)
                candidates.add(c)
                val bucket = candidatesByAnchor[anchorKey]
                if (bucket != null) {
                    bucket.add(c)
                } else {
                    val created = ArrayList<Candidate>(8)
                    created.add(c)
                    candidatesByAnchor[anchorKey] = created
                }
            } catch (e: Throwable) {
                L.w(e, "Failed to create candidate for %s", file.url)
            }
        }
        return candidates to candidatesByAnchor
    }

    private fun clusterCandidates(
        candidatesByAnchor: Map<String, List<Candidate>>
    ): ClusterTables {
        val albumMap = LinkedHashMap<String, MutableList<Candidate>>(candidatesByAnchor.size * 4 / 3 + 16)
        val artistMap = LinkedHashMap<String, MutableList<Candidate>>(512)
        val artistNameVotes = HashMap<String, LinkedHashMap<String, Int>>(512)
        val albumArtistMap = LinkedHashMap<String, MutableList<Candidate>>(512)
        val genreMap = LinkedHashMap<String, MutableList<Candidate>>(256)
        /** [normalizeCircleKey] of each album cluster's circle, and the spelling to show for it. */
        val circleKeyByCluster = HashMap<String, String>(candidatesByAnchor.size * 4 / 3 + 16)
        val circleNameByKey = HashMap<String, String>(512)
        // 同一张专辑的所有曲目共享同一个 DoujinMeta 实例与相同的艺人/流派文本，缓存切分结果避免重复跑正则
        val dmCvCache = java.util.IdentityHashMap<org.oxycblt.auxio.webdav.doujin.DoujinMeta, List<String>>()
        val dmGenresCache = java.util.IdentityHashMap<org.oxycblt.auxio.webdav.doujin.DoujinMeta, List<String>>()
        val artistSplitCache = HashMap<String, List<String>>(512)
        val genreSplitCache = HashMap<String?, List<String>>(256)

        for ((anchorKey, groupCandidates) in candidatesByAnchor) {
            var isSigned = false
            for (c in groupCandidates) {
                if (c.isSigned) {
                    isSigned = true
                    break
                }
            }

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
            // 翻译组卖方（如「大家一起来翻译」）与 Unknown 占位绝不当作真实社团，两者都没有时不建社团条目。
            val recordCircle =
                groupCandidates
                    .firstNotNullOfOrNull { it.file.doujinMeta }
                    ?.effectiveCircle
                    .orEmpty()
                    .trim()
            val safeTagCircle =
                tagCircle.takeUnless {
                    org.oxycblt.auxio.webdav.doujin.isPlaceholderCircleName(it)
                }.orEmpty()
            val circleName = recordCircle.ifBlank { safeTagCircle }
            // "Unknown" 与「大家一起来翻译」等翻译组卖方不是真实社团名：只过滤社团实体，
            // canonicalAlbumArtist 不动——它决定专辑 uid。
            val circleKey =
                if (org.oxycblt.auxio.webdav.doujin.isPlaceholderCircleName(circleName)) {
                    ""
                } else {
                    normalizeCircleKey(circleName)
                }
            if (circleKey.isNotEmpty()) {
                circleKeyByCluster[albumClusterKey] = circleKey
                if (recordCircle.isNotEmpty() || !circleNameByKey.containsKey(circleKey)) {
                    circleNameByKey[circleKey] = circleName
                }
                albumArtistMap.getOrPut(circleKey) { ArrayList() }.addAll(groupCandidates)
            }

            val albumBucket = albumMap.getOrPut(albumClusterKey) { ArrayList(groupCandidates.size) }
            for (c in groupCandidates) {
                c.clusterKey = albumClusterKey
                albumBucket.add(c)

                // 语义 1（:111 与 :154）：artists 非空用之，否则 [artist]
                val tagArtists =
                    splitArtistNames(
                        if (c.meta.artists.isNotEmpty()) {
                            c.meta.artists
                        } else {
                            listOfNotNull(c.meta.artist.takeIf { it.isNotBlank() })
                        },
                        artistSplitCache,
                    )
                // otome 整理的专辑把 CV 写进 TPE1 标签，手机端新加的只有 dlsite.json 的 cv 字段。
                // 两者合并去重（不丢弃标签里可能多出来的声优），但标签兜底出来的「RJ 号假 CV」
                // 在有真声优时必须剔除，否则 CV 页会多一个 RJ 号幽灵条目。uid 规则与 TPE1 派生的
                // 一致，故新专辑的声优能与同 CV 的其他作品聚合到同一个艺术家页。
                val dm = c.file.doujinMeta
                val dmCv =
                    if (dm == null) {
                        emptyList()
                    } else {
                        dmCvCache.getOrPut(dm) {
                            splitArtistNames(dm.cv, artistSplitCache)
                        }
                    }
                val tagArtistsReal =
                    if (dmCv.isEmpty()) tagArtists
                    else tagArtists.filterNot { it.isRjCodePlaceholder() }
                val effectiveArtists =
                    if (dmCv.isEmpty()) {
                        tagArtistsReal
                    } else if (tagArtistsReal.isEmpty()) {
                        dmCv.distinctBy { artistKeyOf(it) }
                    } else {
                        (tagArtistsReal + dmCv).distinctBy { artistKeyOf(it) }
                    }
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

                // 声优列表（CV）：按统一身份键聚类，合并全半角空格与繁简异体写法，展示名取出现频次最高者
                for (artistName in c.trackArtists) {
                    val key = artistKeyOf(artistName)
                    artistMap.getOrPut(key) { ArrayList() }.add(c)
                    val votes = artistNameVotes.getOrPut(key) { LinkedHashMap() }
                    votes[artistName] = (votes[artistName] ?: 0) + 1
                }

                // 流派口径统一（与属性弹窗、DoujinMeta 的注释一致）：DLsite 官方分类优先，
                // 音频标签只在记录没带分类时兜底。手动 RJ 抓取的专辑因此能进流派页——
                // 与社团/CV 的注入路径同构。custom_genres 译制标签不参与，别混进来。
                val dmGenres =
                    if (dm == null) {
                        emptyList()
                    } else {
                        dmGenresCache.getOrPut(dm) {
                            dm.genres
                                .filter { it.isNotBlank() }
                                .flatMap { GenreSplitter.split(it) }
                                .distinct()
                        }
                    }
                val effectiveGenres =
                    if (dmGenres.isNotEmpty()) {
                        dmGenres
                    } else {
                        genreSplitCache.getOrPut(c.meta.genre) { GenreSplitter.split(c.meta.genre) }
                    }
                c.effectiveGenres = effectiveGenres
                for (genreName in effectiveGenres) {
                    genreMap.getOrPut(genreName) { ArrayList() }.add(c)
                }
            }
        }

        return ClusterTables(
            albumMap = albumMap,
            artistMap = artistMap,
            artistNameVotes = artistNameVotes,
            albumArtistMap = albumArtistMap,
            genreMap = genreMap,
            circleKeyByCluster = circleKeyByCluster,
            circleNameByKey = circleNameByKey,
        )
    }

    private fun buildSongs(
        candidates: List<Candidate>,
        dummyAlbum: WebDavAlbum,
        authHeader: String?,
        buildStart: Long,
        coverByUrl: HashMap<Pair<String, String?>, WebDavCover>,
    ): ArrayList<WebDavSong> {
        val parentComponentsCache = HashMap<String, Components>(1024)
        val songs = ArrayList<WebDavSong>(candidates.size)
        for (c in candidates) {
            try {
                val uri = Uri.parse(c.file.url)
                // c.file.path 已在解析/快缓存阶段完成目录级缓存解码，避免每首歌重复触发 uri.path 的全量 URLDecode
                val components =
                    if (ZipUrl.isZipUrl(c.file.url)) {
                        Components.root()
                    } else {
                        val rawPath = c.file.path.ifEmpty { uri?.path ?: "/${c.file.name}" }
                        val lastSlash = rawPath.lastIndexOf('/')
                        if (lastSlash > 0 && lastSlash < rawPath.length - 1) {
                            val dirPart = rawPath.substring(0, lastSlash)
                            val leafPart = rawPath.substring(lastSlash + 1)
                            val parentComp =
                                parentComponentsCache.getOrPut(dirPart) {
                                    Components.parseUnix(dirPart)
                                }
                            parentComp.child(leafPart)
                        } else {
                            Components.parseUnix(rawPath)
                        }
                    }
                val path = Path(Volume.ThirdParty(uri), components)
                val coverUrl = c.file.coverUrl
                val songCover =
                    if (coverUrl != null) {
                        val coverKey = coverUrl to c.file.coverStamp
                        coverByUrl[coverKey]
                            ?: run {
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
                                WebDavCover(coverUrl, effectiveAuth, c.file.coverStamp).also {
                                    coverByUrl[coverKey] = it
                                }
                            }
                    } else {
                        null
                    }
                val effTrack = if (c.meta.trackNo > 0) c.meta.trackNo else c.meta.track
                val song =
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
                c.song = song
                songs.add(song)
            } catch (e: Throwable) {
                L.w(e, "Failed to build song for %s", c.file.url)
            }
        }
        return songs
    }

    private fun buildMusicGraph(
        candidates: List<Candidate>,
        songs: List<WebDavSong>,
        tables: ClusterTables,
        dummyAlbum: WebDavAlbum,
        dummyArtist: WebDavArtist,
        authHeader: String?,
        buildStart: Long,
        coverByUrl: HashMap<Pair<String, String?>, WebDavCover>,
    ): WebDavLibrary {
        // 合并因目录拆分导致的同专辑多份：按 (社团, 去碟片号后的专辑名) 归并，同时更新候选的 clusterKey
        val mergedAlbumMap = mergeSplitAlbums(tables.albumMap)

        val albumsWithKey = ArrayList<Pair<String, WebDavAlbum>>(mergedAlbumMap.size)
        val albumByClusterKey = HashMap<String, WebDavAlbum>(mergedAlbumMap.size * 4 / 3 + 16)
        var totalSanitizedExtrasRemoved = 0
        var sanitizedAlbumsCount = 0
        for ((clusterKey, cList) in mergedAlbumMap) {
            try {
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
                val albumSongs = cList.mapNotNull { it.song }
                val albumUid = createMusicUid('a', "album:$clusterKey")
                val albumCoverCounts = LinkedHashMap<Pair<String, String?>, Int>(4)
                for (c in cList) {
                    val u = c.file.coverUrl ?: continue
                    val pair = u to c.file.coverStamp
                    albumCoverCounts[pair] = (albumCoverCounts[pair] ?: 0) + 1
                }
                val albumCoverPairs = albumCoverCounts.keys.toList()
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
                        val primaryPair =
                            if (albumCoverPairs.size == 1) {
                                albumCoverPairs[0]
                            } else {
                                selectCanonicalCoverPair(albumCoverCounts)
                            }
                        val (url, stamp) = primaryPair
                        val primaryCover =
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
                        // 同专辑不同子目录（如正篇与特典）各带封面时，全专辑曲目统一对齐到规范主封面，
                        // 防止网格/详情页与播放页显示两张不同封面或切轨跳比例（特典图仍保留在特典画册）。
                        if (albumCoverPairs.size > 1) {
                            for (song in albumSongs) {
                                song.cover = primaryCover
                            }
                        }
                        listOf(primaryCover)
                    } else {
                        albumSongs.mapNotNull { it.cover }
                    }
                val albumCovers = CoverCollection.from(resolvedAlbumCovers)
                val albumRjCode = cList.firstNotNullOfOrNull { it.meta.rjCode }
                // 同专辑所有歌曲通常共享同一份 extraMedia 引用，先按引用去重再按 URI 去重，避免 20 首歌把 50 个特典展开成 1000 份
                val distinctExtraLists = ArrayList<List<org.oxycblt.auxio.detail.extra.ExtraMediaItem>>(2)
                for (c in cList) {
                    val list = c.file.extraMedia
                    if (list.isNotEmpty() && distinctExtraLists.none { it === list }) {
                        distinctExtraLists.add(list)
                    }
                }
                val albumExtras =
                    if (distinctExtraLists.isEmpty()) {
                        emptyList()
                    } else if (distinctExtraLists.size == 1 && authHeader == null) {
                        val single = distinctExtraLists[0]
                        if (single.size <= 1) {
                            single
                        } else {
                            val seen = HashSet<String>(single.size * 4 / 3 + 4)
                            var hasDup = false
                            for (item in single) {
                                if (!seen.add(item.uri.toString())) {
                                    hasDup = true
                                    break
                                }
                            }
                            if (!hasDup) single else single.distinctBy { it.uri.toString() }
                        }
                    } else {
                        distinctExtraLists
                            .flatten()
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
                    }
                val sanitizedExtrasResult =
                    if (albumExtras.isEmpty()) {
                        AlbumExtraSanitizer.SanitizeResult(emptyList(), 0)
                    } else {
                        // 同一张专辑同目录下的多首歌曲作用域完全相同，按父目录/zip归档去重后传入，减少 8~10× 重复解码
                        val sampleUrls = ArrayList<String>(4)
                        val samplePaths = ArrayList<String>(4)
                        val seenDirs = HashSet<String>(8)
                        for (c in cList) {
                            val dirSig =
                                if (ZipUrl.isZipUrl(c.file.url)) {
                                    c.file.url.substringBefore("&path=")
                                } else {
                                    c.file.path.substringBeforeLast('/', "")
                                }
                            if (seenDirs.add(dirSig)) {
                                sampleUrls.add(c.file.url)
                                samplePaths.add(c.file.path)
                            }
                        }
                        AlbumExtraSanitizer.sanitize(
                            songUrls = sampleUrls,
                            songDecodedPaths = samplePaths,
                            albumRjCode = albumRjCode,
                            extras = albumExtras,
                        )
                    }
                if (sanitizedExtrasResult.removedCount > 0) {
                    totalSanitizedExtrasRemoved += sanitizedExtrasResult.removedCount
                    sanitizedAlbumsCount++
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
                        extraMedia = sanitizedExtrasResult.extras,
                        doujinMeta = cList.firstNotNullOfOrNull { it.file.doujinMeta },
                        doujinStamp = cList.firstNotNullOfOrNull { it.file.doujinStamp },
                        scannedDoujinUrl = cList.firstNotNullOfOrNull { it.file.scannedDoujinUrl },
                        scannedDoujinStamp = cList.firstNotNullOfOrNull { it.file.scannedDoujinStamp },
                    )
                albumsWithKey.add(clusterKey to album)
                albumByClusterKey[clusterKey] = album
            } catch (e: Throwable) {
                L.w(e, "Failed to build album for %s", clusterKey)
            }
        }
        val albums = albumsWithKey.map { it.second }

        // 关键：在构建 Artist 之前，立即将真实的 Album 实体赋给每个歌曲，避免 artist.explicitAlbums 引用 dummyAlbum("WebDAV")
        for (c in candidates) {
            val song = c.song ?: continue
            song.album = albumByClusterKey[c.clusterKey] ?: dummyAlbum
        }

        val artists = ArrayList<WebDavArtist>(tables.artistMap.size)
        val artistByKey = HashMap<String, WebDavArtist>(tables.artistMap.size * 4 / 3 + 16)
        for ((artistKey, cList) in tables.artistMap) {
            val votes = tables.artistNameVotes[artistKey].orEmpty()
            val canonicalName = votes.entries.maxByOrNull { it.value }?.key ?: artistKey
            try {
                val artistSongs = cList.mapNotNull { it.song }.distinctBy { it.uid }
                val artistUid = createMusicUid('r', "artist:$canonicalName")
                val artistAlbums =
                    artistSongs
                        .map { it.album }
                        .filter {
                            it != dummyAlbum && (it.name as? Name.Known)?.raw != "WebDAV"
                        }
                        .distinctBy { it.uid }
                val artist =
                    WebDavArtist(
                        uid = artistUid,
                        name = naming.name(canonicalName, null),
                        songs = artistSongs,
                        explicitAlbums = artistAlbums,
                        implicitAlbums = emptyList(),
                    )
                artists.add(artist)
                artistByKey[artistKey] = artist
            } catch (e: Throwable) {
                L.w(e, "Failed to build artist for %s", canonicalName)
            }
        }

        for (c in candidates) {
            val song = c.song ?: continue
            val arts =
                c.songArtists
                    .mapNotNull { artistByKey[artistKeyOf(it)] }
                    .distinctBy { it.uid }
                    .ifEmpty { listOf(dummyArtist) }
            song.artists = arts
        }

        val genres = ArrayList<WebDavGenre>(tables.genreMap.size)
        val genreByName = HashMap<String, WebDavGenre>(tables.genreMap.size * 4 / 3 + 16)
        for ((genreName, cList) in tables.genreMap) {
            try {
                val genreSongs = cList.mapNotNull { it.song }
                val genreUid = createMusicUid('g', "genre:$genreName")
                val genreArtists =
                    genreSongs
                        .flatMap { it.artists }
                        .filter { it != dummyArtist }
                        .distinctBy { it.uid }
                val genre =
                    WebDavGenre(
                        uid = genreUid,
                        name = naming.name(genreName, null),
                        songs = genreSongs,
                        artists = genreArtists,
                    )
                genres.add(genre)
                genreByName[genre.name.raw] = genre
            } catch (e: Throwable) {
                L.w(e, "Failed to build genre for %s", genreName)
            }
        }

        for (c in candidates) {
            val song = c.song ?: continue
            val songGenres = c.effectiveGenres.mapNotNull { genreByName[it] }
            if (songGenres.isNotEmpty()) {
                song.genres = songGenres
            }
        }

        for ((clusterKey, album) in albumsWithKey) {
            val cList = tables.albumMap[clusterKey] ?: emptyList()
            val primaryArtistNames =
                cList.flatMap { it.albumPrimaryArtists }.distinctBy { artistKeyOf(it) }
            val primaryArtists =
                primaryArtistNames.mapNotNull { artistByKey[artistKeyOf(it)] }.distinctBy { it.uid }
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

        val albumArtistsByKey = HashMap<String, WebDavArtist>(tables.albumArtistMap.size * 4 / 3 + 16)
        val albumArtists = ArrayList<WebDavArtist>(tables.albumArtistMap.size)
        for ((circleKey, cList) in tables.albumArtistMap) {
            try {
                val circleName = tables.circleNameByKey[circleKey].orEmpty()
                val circleSongs = cList.mapNotNull { it.song }
                val circleUid = createMusicUid('r', "artist:circle_$circleKey")
                val circleAlbums =
                    circleSongs
                        .map { it.album }
                        .filter {
                            it != dummyAlbum && (it.name as? Name.Known)?.raw != "WebDAV"
                        }
                        .distinctBy { it.uid }
                val circleArtist =
                    WebDavArtist(
                        uid = circleUid,
                        name = naming.name(circleName, null),
                        songs = circleSongs,
                        explicitAlbums = circleAlbums,
                        implicitAlbums = emptyList(),
                    )
                albumArtistsByKey[circleKey] = circleArtist
                albumArtists.add(circleArtist)
            } catch (e: Throwable) {
                L.w(e, "Failed to build albumArtist for %s", circleKey)
            }
        }
        for ((clusterKey, album) in albumsWithKey) {
            album.albumArtist = tables.circleKeyByCluster[clusterKey]?.let { albumArtistsByKey[it] }
        }

        if (totalSanitizedExtrasRemoved > 0) {
            L.i(
                "Sanitized $totalSanitizedExtrasRemoved cross-album extraMedia entries across $sanitizedAlbumsCount albums"
            )
        }
        return WebDavLibrary(
            songs,
            albums,
            artists,
            genres,
            emptyList(),
            albumArtists,
            sanitizedExtraRemovedCount = totalSanitizedExtrasRemoved,
        )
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
            val archiveKey = file.url.substringBefore("&path=")
            if (cache != null) {
                val cached = cache[archiveKey]
                if (cached != null) return cached
            }
            val archiveUrl = ZipUrl.extractRootArchiveUrl(file.url)
            if (!archiveUrl.isNullOrEmpty()) {
                val res = "zip:$archiveUrl" to false
                cache?.put(archiveKey, res)
                return res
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
        albumMap: Map<String, MutableList<Candidate>>
    ): Map<String, MutableList<Candidate>> {
        if (albumMap.size <= 1) return albumMap

        // 解析每个 clusterKey 的 (artist, albumName)
        val parsed =
            albumMap.map { (key, _) ->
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
                    // 更新候选的 clusterKey，让被合并的歌曲指向主 key
                    if (key != primaryKey) {
                        for (candidate in list) {
                            candidate.clusterKey = primaryKey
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

    private val STANDARD_COVER_STEMS = setOf("cover", "folder", "front", "jacket")
    private val BONUS_COVER_DIR_KEYWORDS =
        listOf("特典", "bonus", "extra", "omake", "イラスト", "illustration", "wallpaper", "壁紙")

    /**
     * 当同一张专辑下存在多个不同目录/曲目封面时（如正篇 7 轨挂 `cover.jpg`、特典 1 轨挂插图），
     * 按「标准封面名 > 非特典子目录 > 覆盖曲目频次 > 浅路径」选出唯一规范主封面。
     */
    private fun selectCanonicalCoverPair(
        counts: Map<Pair<String, String?>, Int>
    ): Pair<String, String?> {
        return counts.entries
            .minWith(
                compareBy<Map.Entry<Pair<String, String?>, Int>>(
                    { if (isStandardCoverFileName(it.key.first)) 0 else 1 },
                    { if (isBonusCoverSubDir(it.key.first)) 1 else 0 },
                    { -it.value },
                    { it.key.first.count { ch -> ch == '/' } },
                )
            )
            .key
    }

    private fun decodeUrlSegmentSafe(segment: String): String =
        runCatching { java.net.URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8") }
            .getOrDefault(segment)

    private fun isStandardCoverFileName(url: String): Boolean {
        val clean = url.substringBefore('?').substringBefore('#')
        val fileName = decodeUrlSegmentSafe(clean.substringAfterLast('/'))
        val stem = fileName.substringBeforeLast('.', fileName).trim().lowercase()
        return stem in STANDARD_COVER_STEMS
    }

    private fun isBonusCoverSubDir(url: String): Boolean {
        val clean = url.substringBefore('?').substringBefore('#')
        val parentPath = clean.substringBeforeLast('/', "")
        val parentDir = decodeUrlSegmentSafe(parentPath.substringAfterLast('/')).lowercase()
        if (parentDir.isEmpty()) return false
        return BONUS_COVER_DIR_KEYWORDS.any { it in parentDir }
    }
}
