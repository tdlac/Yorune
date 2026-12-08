/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryBuilderEquivalenceTest.kt is part of Auxio.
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Test
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.interpret.Naming

class WebDavLibraryBuilderEquivalenceTest {

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers
            {
                val raw = firstArg<String>()
                mockk<Uri>(relaxed = true).also {
                    every { it.toString() } returns raw
                    every { it.path } returns
                        if (raw.contains("://"))
                            "/" + raw.substringAfter("://").substringAfter('/', "")
                        else raw
                }
            }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
    }

    private inline fun measureNanos(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    /** W2/W3 改动前的 baseline 构建算法，用于做 100% 逐字段黄金标准比对。 */
    private fun buildBaseline(
        list: List<Pair<WebDavFileInfo, WebDavParsedMetadata>>,
        authHeader: String? = null,
    ): WebDavLibrary {
        val naming = Naming.simple()

        fun splitArtistNames(rawNames: List<String>): List<String> =
            rawNames
                .flatMap { raw -> ArtistSplitter.splitAndNormalize(raw) }
                .distinct()
                .filter { it.isNotEmpty() }

        fun norm(x: String?): String =
            x?.replace(Regex("""[\s~ーー・—_－\-]"""), "")?.lowercase().orEmpty()

        fun mode(values: List<String>): String? {
            if (values.isEmpty()) return null
            return values
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }
                )
                .firstOrNull()
                ?.key
        }

        fun clusterKey(canonicalArtist: String, canonicalAlbum: String): String =
            "$canonicalArtist|||$canonicalAlbum"

        fun albumNameFromKey(clusterKey: String): String = clusterKey.substringAfter("|||")

        val ALBUM_ROOT_REGEX = Regex("""(?i)[rvbj]\d{6,8}""")
        val RJ_REGEX = Regex("""(?i)\b(?:RJ|BJ|VJ|RE)\d{6,8}\b""")

        fun isStandardAlbumDir(name: String): Boolean =
            name.startsWith("[") || name.startsWith("【") || ALBUM_ROOT_REGEX.containsMatchIn(name)

        val CV_PREFIX_REGEX =
            Regex("""(?i)^(?:CV|CAST|出演)\s*[.．:：]?\s*([^\s()\[\]（）【】_、]+?)[_\s]+(.+)$""")
        val CV_BRACKET_REGEX =
            Regex("""(?i)[(\[（【]\s*(?:CV|CAST|出演)\s*[.．:：、]?\s*([^()\[\]（）【】]+)[)\]）】]""")

        fun isSignedFolder(leaf: String, outerDirs: List<String>): Boolean {
            if (outerDirs.none { isStandardAlbumDir(it) }) return false
            val hasCvSignature =
                CV_PREFIX_REGEX.containsMatchIn(leaf) || CV_BRACKET_REGEX.containsMatchIn(leaf)
            if (hasCvSignature) return true
            val isBracketStart = leaf.startsWith("[") || leaf.startsWith("【")
            if (isBracketStart) {
                val leafRj = RJ_REGEX.find(leaf)?.value?.uppercase()
                if (leafRj != null) {
                    val ancRj =
                        outerDirs
                            .asReversed()
                            .mapNotNull { RJ_REGEX.find(it)?.value?.uppercase() }
                            .firstOrNull()
                    if (ancRj != null && leafRj != ancRj) return true
                }
            }
            return false
        }

        fun anchorPath(file: WebDavFileInfo): Pair<String, Boolean> {
            val segments = file.path.split('/').filter { it.isNotBlank() }
            val dirSegments = if (segments.size > 1) segments.dropLast(1) else segments
            if (dirSegments.isEmpty()) return file.parentDirName to false

            for (i in dirSegments.indices.reversed()) {
                val seg = dirSegments[i].trim()
                val outer = dirSegments.take(i).map { it.trim() }
                if (isSignedFolder(seg, outer))
                    return dirSegments.take(i + 1).joinToString("/") to true
                if (isStandardAlbumDir(seg))
                    return dirSegments.take(i + 1).joinToString("/") to false
            }
            return file.parentDirName to false
        }

        fun inferFormat(fileName: String): Format {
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

        if (list.isEmpty()) return WebDavLibrary(emptyList(), emptyList(), emptyList())

        class BaselineCandidate(
            val file: WebDavFileInfo,
            var meta: WebDavParsedMetadata,
            val uid: Music.UID,
        )

        val candidates =
            list.mapNotNull { (file, meta) ->
                BaselineCandidate(file, meta, createMusicUid('s', file.url))
            }

        val anchorResultMap = candidates.associate { it.uid to anchorPath(it.file) }
        val candidatesByAnchor =
            candidates.groupBy { anchorResultMap[it.uid]?.first ?: it.file.parentDirName }
        val candidateClusterKeyMap = mutableMapOf<Music.UID, String>()
        val albumMap = mutableMapOf<String, MutableList<BaselineCandidate>>()
        val artistMap = mutableMapOf<String, MutableList<BaselineCandidate>>()
        val albumArtistMap = mutableMapOf<String, MutableList<BaselineCandidate>>()
        val genreMap = mutableMapOf<String, MutableList<BaselineCandidate>>()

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

                val shouldOverride =
                    normFolder.isNotEmpty() &&
                        normTag.isNotEmpty() &&
                        !normFolder.contains(normTag) &&
                        !normTag.contains(normFolder)

                if (shouldOverride) {
                    for (c in groupCandidates) {
                        var newMeta = c.meta
                        if (!folderAlbum.isNullOrBlank())
                            newMeta = newMeta.copy(album = folderAlbum)
                        if (!folderRj.isNullOrBlank()) newMeta = newMeta.copy(rjCode = folderRj)
                        if (!folderCv.isNullOrBlank()) {
                            val normCv = norm(folderCv)
                            val normArtist = norm(c.meta.artist)
                            if (normCv.isNotEmpty() && normCv != normArtist) {
                                val splitCv = ArtistSplitter.splitAndNormalize(folderCv)
                                newMeta = newMeta.copy(artist = folderCv, artists = splitCv)
                            }
                        }
                        c.meta = newMeta
                    }
                }
            }

            val canonicalAlbum =
                mode(groupCandidates.mapNotNull { it.meta.album.takeIf { s -> s.isNotBlank() } })
                    ?: ""
            val canonicalAlbumArtist =
                mode(
                    groupCandidates.mapNotNull {
                        it.meta.albumArtist?.takeIf { s -> s.isNotBlank() }
                    }
                )
                    ?: mode(
                        groupCandidates.mapNotNull { it.meta.artist.takeIf { s -> s.isNotBlank() } }
                    )
                    ?: ""
            val albumClusterKey = clusterKey(canonicalAlbumArtist, canonicalAlbum)

            for (c in groupCandidates) {
                candidateClusterKeyMap[c.uid] = albumClusterKey
                albumMap.getOrPut(albumClusterKey) { mutableListOf() }.add(c)

                val trackArtists =
                    splitArtistNames(
                        if (c.meta.artists.isNotEmpty()) c.meta.artists
                        else listOfNotNull(c.meta.artist.takeIf { it.isNotBlank() })
                    )
                for (artistName in trackArtists) {
                    artistMap.getOrPut(artistName) { mutableListOf() }.add(c)
                }

                val trackAlbumArtists =
                    splitArtistNames(listOfNotNull(c.meta.albumArtist?.takeIf { it.isNotBlank() }))
                for (circleName in trackAlbumArtists) {
                    albumArtistMap.getOrPut(circleName) { mutableListOf() }.add(c)
                }

                val splitGenres = GenreSplitter.split(c.meta.genre)
                for (genreName in splitGenres) {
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

        val songs =
            candidates.mapNotNull { c ->
                val uri = Uri.parse(c.file.url)
                val path =
                    Path(
                        Volume.ThirdParty(uri),
                        Components.parseUnix(uri?.path ?: "/${c.file.name}"),
                    )
                val songCover = c.file.coverUrl?.let { WebDavCover(it, authHeader) }
                val effTrack = if (c.meta.trackNo > 0) c.meta.trackNo else c.meta.track
                val resolvedSongArtists =
                    splitArtistNames(
                        if (c.meta.artists.isNotEmpty()) c.meta.artists
                        else listOfNotNull(c.meta.artist.takeIf { it.isNotBlank() })
                    )
                val songArtists =
                    if (resolvedSongArtists.isNotEmpty()) {
                        resolvedSongArtists.map { aName ->
                            WebDavArtist(
                                createMusicUid('r', "artist:$aName"),
                                naming.name(aName, null),
                                emptyList(),
                                emptyList(),
                            )
                        }
                    } else {
                        listOf(dummyArtist)
                    }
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
                    artists = songArtists,
                    genres = emptyList(),
                    bitrateKbps = c.meta.bitrateKbps,
                    sampleRateHz = c.meta.sampleRateHz,
                    modifiedMs = c.file.modifiedMs,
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

        val songByUid = songs.associateBy { it.uid }
        val candidateByUid = candidates.associateBy { it.uid }

        val albumsWithKey =
            albumMap.mapNotNull { (clusterKey, cList) ->
                val albumName = albumNameFromKey(clusterKey)
                val albumSongs = cList.mapNotNull { songByUid[it.uid] }
                val albumUid = createMusicUid('a', "album:$clusterKey")
                val albumCoverUrls = cList.mapNotNull { it.file.coverUrl }.distinct()
                val albumCovers =
                    CoverCollection.from(
                        if (albumCoverUrls.isNotEmpty())
                            albumCoverUrls.map { WebDavCover(it, authHeader) }
                        else albumSongs.mapNotNull { it.cover }
                    )
                val albumRjCode = cList.mapNotNull { it.meta.rjCode }.firstOrNull()
                val albumExtras =
                    cList
                        .flatMap { it.file.extraMedia }
                        .distinctBy { it.uri.toString() }
                        .map {
                            if (authHeader != null && it.authHeader == null)
                                it.copy(authHeader = authHeader)
                            else it
                        }
                val album =
                    WebDavAlbum(
                        uid = albumUid,
                        name = naming.name(albumName, null),
                        songs = albumSongs,
                        artists = emptyList(),
                        covers = albumCovers,
                        rjCode = albumRjCode,
                        extraMedia = albumExtras,
                    )
                clusterKey to album
            }
        val albums = albumsWithKey.map { it.second }
        val albumByClusterKey = albumsWithKey.toMap()

        for (song in songs) {
            val clusterKey = candidateClusterKeyMap[song.uid]
            val alb =
                if (clusterKey != null) albumByClusterKey[clusterKey] ?: dummyAlbum else dummyAlbum
            song.album = alb
        }

        val artists =
            artistMap.mapNotNull { (artistName, cList) ->
                val artistSongs = cList.mapNotNull { songByUid[it.uid] }
                val artistUid = createMusicUid('r', "artist:$artistName")
                val artistAlbums =
                    artistSongs
                        .map { it.album }
                        .filter { it != dummyAlbum && (it.name as? Name.Known)?.raw != "WebDAV" }
                        .distinctBy { it.uid }
                WebDavArtist(
                    uid = artistUid,
                    name = naming.name(artistName, null),
                    songs = artistSongs,
                    explicitAlbums = artistAlbums,
                    implicitAlbums = emptyList(),
                )
            }
        val artistByName = artists.associateBy { it.name.raw }

        for (song in songs) {
            val c = candidateByUid[song.uid] ?: continue
            val trackArtists =
                splitArtistNames(
                    if (c.meta.artists.isNotEmpty()) {
                        c.meta.artists
                    } else {
                        listOfNotNull(c.meta.artist.takeIf { it.isNotBlank() }).ifEmpty {
                            listOfNotNull(c.meta.albumArtist?.takeIf { it.isNotBlank() })
                        }
                    }
                )
            val arts = trackArtists.mapNotNull { artistByName[it] }.ifEmpty { listOf(dummyArtist) }
            song.artists = arts
        }

        val genres =
            genreMap.mapNotNull { (genreName, cList) ->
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
        val genreByName = genres.associateBy { it.name.raw }

        for (song in songs) {
            val c = candidateByUid[song.uid] ?: continue
            val songGenres = GenreSplitter.split(c.meta.genre).mapNotNull { genreByName[it] }
            if (songGenres.isNotEmpty()) song.genres = songGenres
        }

        for ((clusterKey, album) in albumsWithKey) {
            val cList = albumMap[clusterKey] ?: emptyList()
            val primaryArtistNames =
                cList
                    .flatMap {
                        if (it.meta.artists.isNotEmpty()) {
                            it.meta.artists
                        } else {
                            splitArtistNames(
                                listOfNotNull(
                                    it.meta.albumArtist?.takeIf { a -> a.isNotBlank() }
                                        ?: it.meta.artist
                                )
                            )
                        }
                    }
                    .distinct()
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

        val albumArtists =
            albumArtistMap.mapNotNull { (circleName, cList) ->
                val circleSongs = cList.mapNotNull { songByUid[it.uid] }
                val circleUid =
                    createMusicUid('r', "artist:circle_${circleName.trim().lowercase()}")
                val circleAlbums =
                    circleSongs
                        .map { it.album }
                        .filter { it != dummyAlbum && (it.name as? Name.Known)?.raw != "WebDAV" }
                        .distinctBy { it.uid }
                WebDavArtist(
                    uid = circleUid,
                    name = naming.name(circleName, null),
                    songs = circleSongs,
                    explicitAlbums = circleAlbums,
                    implicitAlbums = emptyList(),
                )
            }
        val albumArtistByName = albumArtists.associateBy { it.name.raw }
        for ((clusterKey, album) in albumsWithKey) {
            val circleName = clusterKey.substringBefore("|||")
            album.albumArtist = albumArtistByName[circleName]
        }

        return WebDavLibrary(songs, albums, artists, genres, emptyList(), albumArtists)
    }

    private fun generateSyntheticDataset(
        totalCount: Int = 1200
    ): List<Pair<WebDavFileInfo, WebDavParsedMetadata>> {
        val result = mutableListOf<Pair<WebDavFileInfo, WebDavParsedMetadata>>()

        val circles = listOf("社团Alpha", "社团Beta", "CircleGamma", "同人サークルDelta")
        val artistsList =
            listOf("声优一号", "声优二号; 声优三号", "声优四号、声优五号 & 声优六号", "CV: 声优七号 (CV 八号)", "出演: 声优九号　声优十号")

        var songIndex = 0
        val albumsCount = 40
        val songsPerAlbum = totalCount / albumsCount

        for (a in 0 until albumsCount) {
            val circle = circles[a % circles.size]
            val rj = "RJ%08d".format(100000 + a)
            val albumName = "作品第${a}卷"
            val cvText = artistsList[a % artistsList.size]
            val rootDir = "[$circle][$rj] $albumName (CV $cvText)"

            for (s in 0 until songsPerAlbum) {
                songIndex++
                val isBonusTrack = (s == songsPerAlbum - 1) && (a % 3 == 0)
                val dirPath =
                    if (isBonusTrack) {
                        val subRj = "RJ%08d".format(900000 + a)
                        "$rootDir/CV.特典声优_${albumName}_特典 [$subRj]"
                    } else {
                        rootDir
                    }
                val fileName = "%02d.flac".format(s + 1)
                val fullUrl = "https://webdav.example.com/$dirPath/$fileName"
                val file =
                    WebDavFileInfo(
                        url = fullUrl,
                        name = fileName,
                        size = 10000000L + s,
                        parentDirName = dirPath.substringAfterLast('/'),
                        extraMedia = emptyList(),
                    )

                val meta =
                    when (songIndex % 6) {
                        0 -> {
                            WebDavParsedMetadata(
                                title = "Track $songIndex",
                                artist = "独立歌手$songIndex",
                                albumArtist = circle,
                                artists = emptyList(),
                                album = albumName,
                                rjCode = rj,
                                genre = "ASMR/音声",
                                trackNo = s + 1,
                            )
                        }
                        1 -> {
                            WebDavParsedMetadata(
                                title = "Track $songIndex",
                                artist = "多余歌手",
                                albumArtist = circle,
                                artists = listOf("多歌手A", "多歌手B"),
                                album = albumName,
                                rjCode = rj,
                                genre = "同人音声",
                                trackNo = s + 1,
                            )
                        }
                        2 -> {
                            WebDavParsedMetadata(
                                title = "Track $songIndex",
                                artist = "纯歌手$songIndex",
                                albumArtist = null,
                                artists = emptyList(),
                                album = albumName,
                                rjCode = rj,
                                genre = "耳かき; 囁き",
                                trackNo = s + 1,
                            )
                        }
                        3 -> {
                            WebDavParsedMetadata(
                                title = "Track $songIndex",
                                artist = "",
                                albumArtist = circle,
                                artists = emptyList(),
                                album = albumName,
                                rjCode = rj,
                                genre = "催眠",
                                trackNo = s + 1,
                            )
                        }
                        4 -> {
                            WebDavParsedMetadata(
                                title = "Track $songIndex",
                                artist = "声优甲 / 声优乙、声优丙 & 声优丁",
                                albumArtist = "$circle 社",
                                artists = emptyList(),
                                album = albumName,
                                rjCode = rj,
                                genre = "ASMR",
                                trackNo = s + 1,
                            )
                        }
                        else -> {
                            WebDavParsedMetadata(
                                title = "Track $songIndex",
                                artist = "",
                                albumArtist = null,
                                artists = emptyList(),
                                album = albumName,
                                rjCode = rj,
                                genre = null,
                                trackNo = s + 1,
                            )
                        }
                    }
                result.add(file to meta)
            }
        }
        return result
    }

    @Test
    fun testBuilderEquivalenceOnLargeDataset() {
        val dataset = generateSyntheticDataset(1200)
        assertTrue("数据集必须包含至少 1000 个 candidate", dataset.size >= 1000)

        // 运行改动后的实现
        val actual = WebDavLibraryBuilder.build(dataset)

        // 运行改动前的 baseline 实现
        val expected = buildBaseline(dataset)

        // 1. 验证歌曲总数与每首歌曲的所有字段逐一完全等价
        assertEquals("歌曲总数必须一致", expected.songs.size, actual.songs.size)
        val expectedSongsByUid = expected.songs.associateBy { it.uid }
        val actualSongsByUid = actual.songs.associateBy { it.uid }

        for ((uid, expSong) in expectedSongsByUid) {
            val actSong = actualSongsByUid[uid]
            assertNotNull("歌曲 UID $uid 必须存在于新结果中", actSong)
            actSong!!

            assertEquals(
                "Song $uid: name",
                (expSong.name as? Name.Known)?.raw,
                (actSong.name as? Name.Known)?.raw,
            )
            assertEquals("Song $uid: track", expSong.track, actSong.track)
            assertEquals("Song $uid: format", expSong.format, actSong.format)
            assertEquals("Song $uid: size", expSong.size, actSong.size)
            assertEquals("Song $uid: durationMs", expSong.durationMs, actSong.durationMs)
            assertEquals(
                "Song $uid: albumArtist",
                (expSong as WebDavSong).albumArtist,
                (actSong as WebDavSong).albumArtist,
            )
            assertEquals(
                "Song $uid: rjCode",
                (expSong as WebDavSong).rjCode,
                (actSong as WebDavSong).rjCode,
            )
            assertEquals("Song $uid: album.uid", expSong.album.uid, actSong.album.uid)

            // 关键：验证 song.artists (W2: 初始占位与最后替换，W3: 优先回退)
            val expArtistUids = expSong.artists.map { it.uid }
            val actArtistUids = actSong.artists.map { it.uid }
            assertEquals("Song $uid: artists UIDs 必须逐个一致", expArtistUids, actArtistUids)

            val expArtistNames = expSong.artists.map { (it.name as? Name.Known)?.raw }
            val actArtistNames = actSong.artists.map { (it.name as? Name.Known)?.raw }
            assertEquals("Song $uid: artists Names 必须逐个一致", expArtistNames, actArtistNames)

            // 验证 song.genres
            val expGenreUids = expSong.genres.map { it.uid }
            val actGenreUids = actSong.genres.map { it.uid }
            assertEquals("Song $uid: genres UIDs 必须逐个一致", expGenreUids, actGenreUids)
        }

        // 2. 验证专辑总数与每张专辑的所有字段逐一完全等价
        assertEquals("专辑总数必须一致", expected.albums.size, actual.albums.size)
        val expectedAlbumsByUid = expected.albums.associateBy { it.uid }
        val actualAlbumsByUid = actual.albums.associateBy { it.uid }

        for ((uid, expAlbum) in expectedAlbumsByUid) {
            val actAlbum = actualAlbumsByUid[uid]
            assertNotNull("Album UID $uid 必须存在于新结果中", actAlbum)
            actAlbum!!

            assertEquals(
                "Album $uid: name",
                (expAlbum.name as? Name.Known)?.raw,
                (actAlbum.name as? Name.Known)?.raw,
            )
            assertEquals(
                "Album $uid: rjCode",
                (expAlbum as WebDavAlbum).rjCode,
                (actAlbum as WebDavAlbum).rjCode,
            )
            assertEquals(
                "Album $uid: albumArtist",
                (expAlbum.albumArtist?.name as? Name.Known)?.raw,
                (actAlbum.albumArtist?.name as? Name.Known)?.raw,
            )

            // 关键：验证 album.artists (W3: 语义 4 回退)
            val expAlbumArtists = expAlbum.artists.map { (it.name as? Name.Known)?.raw }
            val actAlbumArtists = actAlbum.artists.map { (it.name as? Name.Known)?.raw }
            assertEquals("Album $uid: artists 必须逐个一致", expAlbumArtists, actAlbumArtists)

            val expSongUids = expAlbum.songs.map { it.uid }
            val actSongUids = actAlbum.songs.map { it.uid }
            assertEquals("Album $uid: songs 必须逐个一致", expSongUids, actSongUids)
        }

        // 3. 验证艺术家总数与每个艺术家实体逐一完全等价
        assertEquals("艺术家总数必须一致", expected.artists.size, actual.artists.size)
        val expectedArtistsByUid = expected.artists.associateBy { it.uid }
        val actualArtistsByUid = actual.artists.associateBy { it.uid }

        for ((uid, expArtist) in expectedArtistsByUid) {
            val actArtist = actualArtistsByUid[uid]
            assertNotNull("Artist UID $uid 必须存在于新结果中", actArtist)
            actArtist!!

            assertEquals(
                "Artist $uid: name",
                (expArtist.name as? Name.Known)?.raw,
                (actArtist.name as? Name.Known)?.raw,
            )
            val expSongs = expArtist.songs.map { it.uid }
            val actSongs = actArtist.songs.map { it.uid }
            assertEquals("Artist $uid: songs 必须逐个一致", expSongs, actSongs)

            val expAlbums = expArtist.explicitAlbums.map { it.uid }
            val actAlbums = actArtist.explicitAlbums.map { it.uid }
            assertEquals("Artist $uid: explicitAlbums 必须逐个一致", expAlbums, actAlbums)
        }

        // 4. 验证流派总数与每个流派实体逐一完全等价
        assertEquals("流派总数必须一致", expected.genres.size, actual.genres.size)
        val expectedGenresByUid = expected.genres.associateBy { it.uid }
        val actualGenresByUid = actual.genres.associateBy { it.uid }

        for ((uid, expGenre) in expectedGenresByUid) {
            val actGenre = actualGenresByUid[uid]
            assertNotNull("Genre UID $uid 必须存在于新结果中", actGenre)
            actGenre!!

            assertEquals(
                "Genre $uid: name",
                (expGenre.name as? Name.Known)?.raw,
                (actGenre.name as? Name.Known)?.raw,
            )
            val expSongs = expGenre.songs.map { it.uid }
            val actSongs = actGenre.songs.map { it.uid }
            assertEquals("Genre $uid: songs 必须逐个一致", expSongs, actSongs)
        }
    }

    /** W3 关键回退语义专项验收： 覆盖 "artist 与 albumArtist 同时存在且 artists 为空" 的用例， 并断言四种输出各自与改动前 100% 一致。 */
    @Test
    fun testArtistAndAlbumArtistBothPresentWithEmptyArtistsFallback() {
        val file1 =
            WebDavFileInfo(
                url = "https://webdav.example.com/test_album/01.mp3",
                name = "01.mp3",
                size = 5000L,
                parentDirName = "test_album",
                extraMedia = emptyList(),
            )
        val meta1 =
            WebDavParsedMetadata(
                title = "Test Track 1",
                artist = "TrackArtistSpecific",
                albumArtist = "AlbumArtistCircle",
                artists = emptyList(),
                album = "Test Album",
            )

        // 情况 A: 仅有该单曲（albumArtist 未出现在 artistMap 中）
        val pairsA = listOf(file1 to meta1)
        val actualA = WebDavLibraryBuilder.build(pairsA)
        val baselineA = buildBaseline(pairsA)

        // 四种输出逐一与改前严格一致
        val actSongA = actualA.songs.first()
        val baseSongA = baselineA.songs.first()
        assertEquals(
            "song.artists 必须与改前一致",
            baseSongA.artists.map { (it.name as? Name.Known)?.raw },
            actSongA.artists.map { (it.name as? Name.Known)?.raw },
        )

        val actAlbumA = actualA.albums.first()
        val baseAlbumA = baselineA.albums.first()
        assertEquals(
            "album.artists 必须与改前一致",
            baseAlbumA.artists.map { (it.name as? Name.Known)?.raw },
            actAlbumA.artists.map { (it.name as? Name.Known)?.raw },
        )

        assertEquals(
            "artistMap 必须与改前一致",
            baselineA.artists.map { (it.name as? Name.Known)?.raw },
            actualA.artists.map { (it.name as? Name.Known)?.raw },
        )
        assertEquals(
            "albumArtistMap 必须与改前一致",
            baselineA.albumArtists.map { (it.name as? Name.Known)?.raw },
            actualA.albumArtists.map { (it.name as? Name.Known)?.raw },
        )

        // 语义断言：
        // 1. song.artists 语义 3 回退: artist > albumArtist -> TrackArtistSpecific
        assertEquals(
            listOf("TrackArtistSpecific"),
            actSongA.artists.map { (it.name as? Name.Known)?.raw },
        )
        // 2. 当 albumArtist 尚未在 artistMap 中注册实体时，album.artists 回退到 song.artists
        assertEquals(
            listOf("TrackArtistSpecific"),
            actAlbumA.artists.map { (it.name as? Name.Known)?.raw },
        )

        // 情况 B: 包含另一首曲目使 AlbumArtistCircle 存在于 artistMap 中
        val file2 =
            WebDavFileInfo(
                url = "https://webdav.example.com/test_album/02.mp3",
                name = "02.mp3",
                size = 6000L,
                parentDirName = "test_album",
                extraMedia = emptyList(),
            )
        val meta2 =
            WebDavParsedMetadata(
                title = "Test Track 2",
                artist = "AlbumArtistCircle",
                albumArtist = "AlbumArtistCircle",
                artists = emptyList(),
                album = "Test Album",
            )
        val pairsB = listOf(file1 to meta1, file2 to meta2)
        val actualB = WebDavLibraryBuilder.build(pairsB)
        val baselineB = buildBaseline(pairsB)

        // 逐一比对四种输出各自与改前完全一致
        val actSongB1 = actualB.songs.first { it.uid == actSongA.uid }
        val baseSongB1 = baselineB.songs.first { it.uid == baseSongA.uid }
        assertEquals(
            "song1.artists 必须与改前一致",
            baseSongB1.artists.map { (it.name as? Name.Known)?.raw },
            actSongB1.artists.map { (it.name as? Name.Known)?.raw },
        )

        val actAlbumB = actualB.albums.first()
        val baseAlbumB = baselineB.albums.first()
        assertEquals(
            "albumB.artists 必须与改前一致",
            baseAlbumB.artists.map { (it.name as? Name.Known)?.raw },
            actAlbumB.artists.map { (it.name as? Name.Known)?.raw },
        )

        assertEquals(
            "artistsB 列表必须与改前一致",
            baselineB.artists.map { (it.name as? Name.Known)?.raw }.toSet(),
            actualB.artists.map { (it.name as? Name.Known)?.raw }.toSet(),
        )
        assertEquals(
            "albumArtistsB 列表必须与改前一致",
            baselineB.albumArtists.map { (it.name as? Name.Known)?.raw }.toSet(),
            actualB.albumArtists.map { (it.name as? Name.Known)?.raw }.toSet(),
        )

        // 语义断言：
        // 此时 primaryArtists 匹配成功，album.artists 优先采用 albumArtist
        assertEquals(
            listOf("AlbumArtistCircle"),
            actAlbumB.artists.map { (it.name as? Name.Known)?.raw },
        )
    }

    /** JVM 合成数据性能对比实测 (1200 条 Candidate) */
    @Ignore("Wall-clock benchmark is flaky on CI; move to JMH later")
    @Test
    fun benchmarkBaselineVsOptimized() {
        val dataset = generateSyntheticDataset(1200)

        // 预热 JVM：JIT 编译 + 让两个实现都进入稳态。
        repeat(5) {
            buildBaseline(dataset)
            WebDavLibraryBuilder.build(dataset)
        }

        // 毫秒级计时在 CI 上抖动很大（GC、CPU 抢占、调度），用 2 轮严格比较优化前后
        // 会出现 -5% 这类纯噪声导致的假失败。改为多轮交错采样、取各自最小值
        // （最小值对偶发抖动最不敏感），并允许 20% 容差：只在性能出现明显退化时才失败。
        val samples = 7
        val baselineTimes = mutableListOf<Long>()
        val optimizedTimes = mutableListOf<Long>()
        repeat(samples) { round ->
            // 交替先后次序，抵消"先跑的一方吃亏"的顺序偏差。
            if (round % 2 == 0) {
                baselineTimes += measureNanos { buildBaseline(dataset) }
                optimizedTimes += measureNanos { WebDavLibraryBuilder.build(dataset) }
            } else {
                optimizedTimes += measureNanos { WebDavLibraryBuilder.build(dataset) }
                baselineTimes += measureNanos { buildBaseline(dataset) }
            }
        }
        val baselineBest = baselineTimes.min() / 1_000_000.0
        val optimizedBest = optimizedTimes.min() / 1_000_000.0

        println("=== JVM Synthetic Benchmark (1200 Candidates, $samples rounds) ===")
        println("Baseline best (改动前): %.1f ms".format(baselineBest))
        println("Optimized best (改动后): %.1f ms".format(optimizedBest))
        println(
            "相对变化: %.1f%%".format((baselineBest - optimizedBest) / baselineBest * 100),
        )

        assertTrue(
            "改动后性能明显退化: optimized %.1f ms vs baseline %.1f ms".format(
                optimizedBest,
                baselineBest,
            ),
            optimizedBest <= baselineBest * 1.2,
        )
    }
}
