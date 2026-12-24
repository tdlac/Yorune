/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavDownloadTest.kt is part of Auxio.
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.service.WebDavCache
import org.oxycblt.auxio.playback.service.canonicalCacheKey
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.zip.RemoteZipReader
import org.oxycblt.auxio.webdav.zip.ZipPasswordStore
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song

/**
 * Pure JVM tests for the WebDAV download key/cache behavior.
 *
 * No Robolectric: `org.json` is never invoked, disk state lives in [TemporaryFolder], and every
 * Android type is either a MockK stub or used only through its `returnDefaultValues` behavior.
 * The private `Song.remoteCacheKey()` extension is exercised through the public [WebDavDownload]
 * APIs that depend on it (`isRemote`, `missingBytes`, `stateOf`, `residueReport`).
 */
class WebDavDownloadTest {

    @get:Rule val temp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var settings: WebDavSettings
    private lateinit var cache: WebDavCache
    private lateinit var networkMonitor: NetworkMonitor
    private lateinit var musicRepository: MusicRepository
    private lateinit var zipReader: RemoteZipReader
    private lateinit var download: WebDavDownload
    private lateinit var cacheRoot: File

    @Before
    fun setUp() {
        cacheRoot = temp.newFolder("auxio-cache")
        context =
            mockk<Context>(relaxed = true) {
                every { this@mockk.cacheDir } returns cacheRoot
                every { this@mockk.filesDir } returns cacheRoot
                every { this@mockk.getExternalFilesDir(null) } returns null
            }
        settings = mockk(relaxed = true)
        cache = mockk(relaxed = true)
        networkMonitor = mockk(relaxed = true)
        every { networkMonitor.isOnWifi } returns MutableStateFlow(true)
        musicRepository = mockk(relaxed = true)
        zipReader = mockk(relaxed = true)
        download =
            WebDavDownload(context, settings, cache, networkMonitor, musicRepository, zipReader)
    }

    @After
    fun tearDown() {
        // Neither singleton constructor should leak into other test classes in the same JVM.
        WebDavCoverCache.instance = null
        RemoteZipReader.instance = null
    }

    // ------------------------------------------------------------------------------------------
    // remoteCacheKey / canonicalCacheKey: supported schemes and yorune-zip:// keys
    // ------------------------------------------------------------------------------------------

    @Test
    fun isRemote_acceptsEveryDownloadableSchemeAndRejectsLocalOrZipPlaceholders() {
        val supported =
            listOf(
                "http://dav.example.com/a.flac",
                "https://dav.example.com/a.flac",
                "cloud139://f/123/a.flac",
                "quark://p/456/a.flac",
                "smb://nas/share/a.flac",
                ZipUrl.build("https://dav.example.com/pack.zip", "CD/01.flac"),
            )
        for (url in supported) {
            assertTrue("Expected remote key for $url", download.isRemote(albumOf(songOf(url))))
        }

        val rejected =
            listOf(
                "file:///storage/emulated/0/Music/a.flac",
                "content://media/external/audio/media/12",
                // Unexpanded nested .zip placeholder is not a playable track.
                ZipUrl.build("https://dav.example.com/pack.zip", "CD/inner.zip"),
            )
        for (url in rejected) {
            assertFalse("Expected no remote key for $url", download.isRemote(albumOf(songOf(url))))
        }
        assertFalse(download.isRemote(albumOf()))
    }

    @Test
    fun canonicalCacheKey_staysStableAcrossProtocolsCredentialsAndPercentEscapes() {
        val path = "/dir/%E8%92%B8/[RJ123456]/01.flac"
        val httpKey = canonicalCacheKey("http://dav.example.com$path")
        val httpsKey = canonicalCacheKey("https://dav.example.com$path")
        assertEquals("http://dav.example.com$path", httpKey)
        assertEquals("https://dav.example.com$path", httpsKey)
        assertEquals(httpsKey, canonicalCacheKey("https://u:pw@dav.example.com$path"))
        assertEquals(
            canonicalCacheKey("https://u:old@dav.example.com$path"),
            canonicalCacheKey("https://u:new@dav.example.com$path"),
        )
        assertEquals(httpKey, canonicalCacheKey(httpKey))

        // Non-http schemes and yorune-zip URIs pass through untouched, which is what lets
        // playback and downloads agree on the same key.
        val untouched =
            listOf(
                "cloud139://f/123/a.flac",
                "quark://p/456/a.flac",
                "smb://nas/share/a.flac",
                ZipUrl.build("https://dav.example.com/pack.zip", "CD/01.flac"),
            )
        for (url in untouched) assertEquals(url, canonicalCacheKey(url))

        // A literal '%' (%25) must never collapse onto a space (%20), and '@' in the path is kept.
        assertNotEquals(
            canonicalCacheKey("https://dav.example.com/dir/a%25b.flac"),
            canonicalCacheKey("https://dav.example.com/dir/a%20b.flac"),
        )
        assertTrue(
            canonicalCacheKey("https://dav.example.com/社团@分部/01.flac")
                .endsWith("/社团@分部/01.flac")
        )
    }

    @Test
    fun missingBytes_chargesOnlyMissingSpanBytesWithCanonicalKeys() {
        val httpsWithAuth = "https://user:pass@dav.example.com/dir/01.flac"
        val canonicalHttps = "https://dav.example.com/dir/01.flac"
        val smb = "smb://nas/share/02.flac"
        val local = "file:///storage/emulated/0/03.flac"
        val zipPlaceholder = ZipUrl.build("https://dav.example.com/pack.zip", "CD/inner.zip")
        val album =
            albumOf(
                songOf(httpsWithAuth, size = 1000L),
                songOf(smb, size = 500L),
                songOf(local, size = 700L),
                songOf(zipPlaceholder, size = 900L),
            )

        val queried = mutableListOf<String>()
        val keySlot = slot<String>()
        every { cache.cachedBytes(capture(keySlot)) } answers {
            val key = keySlot.captured
            queried += key
            if (key == canonicalHttps) 400L else 1000L
        }

        // 1000-400 = 600; 500-1000 is clamped to 0; local and .zip placeholder are skipped.
        assertEquals(600L, download.missingBytes(album))
        assertEquals(listOf(canonicalHttps, smb), queried)
    }

    @Test
    fun missingBytes_usesYoruneZipEntryUriAsKeyAndSkipsNestedZipFileName() {
        val archive = "https://user:pw@dav.example.com/lib/pack.zip"
        val entryPath = "CD/01.flac"
        val track = ZipUrl.build(archive, entryPath)
        val nestedZip = ZipUrl.build(archive, "CD/inner.zip")
        val album = albumOf(songOf(track, size = 2000L), songOf(nestedZip, size = 3000L))

        val queried = mutableListOf<String>()
        val keySlot = slot<String>()
        every { cache.cachedBytes(capture(keySlot)) } answers {
            queried += keySlot.captured
            500L
        }

        assertEquals(1500L, download.missingBytes(album))
        assertEquals(listOf(track), queried)
        assertEquals(entryPath, ZipUrl.extractEntryPath(track))
        assertEquals(archive, ZipUrl.extractArchiveUrl(track))
        assertEquals(archive, ZipUrl.extractRootArchiveUrl(track))
        assertTrue(ZipUrl.isZipFileName("INNER.ZIP"))
        assertFalse(ZipUrl.isZipFileName("track.zip.mp3"))
    }

    // ------------------------------------------------------------------------------------------
    // Ledger, download state, and space gate
    // ------------------------------------------------------------------------------------------

    @Test
    fun ensureLedgerLoaded_andStateOf_distinguishUnknownNotDownloadedAndDownloaded() {
        val key = "https://dav.example.com/dir/01.flac"
        val album = albumOf(songOf(key, size = 1000L))
        assertEquals(AlbumDownloadState.Unknown, download.stateOf(album))
        assertNull(download.stateOf(albumOf(songOf("file:///storage/a.flac"))))

        every { cache.downloadedKeys() } returns setOf(key)
        download.ensureLedgerLoaded()
        val loaded =
            runBlocking {
                withTimeoutOrNull(2000) { download.downloadedKeys.filterNotNull().first() }
            }
        assertEquals(setOf(key), loaded)

        every { cache.cachedBytes(key) } returns 1000L
        assertEquals(AlbumDownloadState.Downloaded(1000L), download.stateOf(album))

        // Ledger tags a key whose spans disappeared externally -> offer a re-download.
        every { cache.cachedBytes(key) } returns 0L
        assertEquals(AlbumDownloadState.NotDownloaded, download.stateOf(album))
        assertEquals(
            AlbumDownloadState.NotDownloaded,
            download.stateOf(albumOf(songOf("https://dav.example.com/dir/02.flac"))),
        )
    }

    @Test
    fun hasSpaceFor_keepsTheSafetyMarginAndExposesLowSpaceThreshold() {
        val margin = 512L * 1024 * 1024
        every { cache.freeBytes() } returns margin + 1000L
        assertEquals(margin + 1000L, download.freeBytes())
        assertTrue(download.hasSpaceFor(1000L))
        assertFalse(download.hasSpaceFor(1001L))
        assertEquals(5L * 1024 * 1024 * 1024, WebDavDownload.LOW_SPACE_THRESHOLD_BYTES)
    }

    @Test
    fun isPolicyBlocked_andCountsFor_reflectWifiGateAndEmptyIndex() {
        val wifi = MutableStateFlow(true)
        every { networkMonitor.isOnWifi } returns wifi
        every { settings.wifiOnly } returns true
        assertFalse(download.isPolicyBlocked())

        wifi.value = false
        assertTrue(download.isPolicyBlocked())

        every { settings.wifiOnly } returns false
        assertFalse(download.isPolicyBlocked())
        assertNull(download.countsFor("unknown-owner"))
    }

    // ------------------------------------------------------------------------------------------
    // Cache size statistics and residue cleanup
    // ------------------------------------------------------------------------------------------

    @Test
    fun residueReport_mapsUntaggedBytesToAlbumsAndFullyListenedCount() {
        val keyA1 = "https://dav.example.com/a/01.flac"
        val keyA2 = "https://dav.example.com/a/02.flac"
        val keyB1 = "https://dav.example.com/b/01.flac"
        val keyB2 = "https://dav.example.com/b/02.flac"
        val albumA = albumOf(songOf(keyA1, size = 100L), songOf(keyA2, size = 200L))
        val albumB = albumOf(songOf(keyB1, size = 500L), songOf(keyB2, size = 300L))
        val library =
            mockk<Library> { every { this@mockk.albums } returns listOf(albumA, albumB) }
        every { musicRepository.library } returns library
        every { cache.untaggedKeys() } returns setOf(keyA1, keyA2, keyB1, keyB2)
        every { cache.cachedBytes(any()) } answers {
            when (firstArg<String>()) {
                keyA1 -> 100L
                keyA2 -> 200L
                keyB1 -> 300L
                else -> 0L
            }
        }

        // 600 residue bytes; album A is fully cached, album B only partially (B2 has 0 spans).
        assertEquals(ResidueReport(600L, 2, 1), runBlocking { download.residueReport() })
        every { cache.untaggedKeys() } returns null
        assertNull(runBlocking { download.residueReport() })
    }

    @Test
    fun clearResidue_removesOnlyUntaggedKeysAndReturnsFreedBytes() {
        val keys =
            setOf("https://dav.example.com/a/01.flac", "https://dav.example.com/b/01.flac")
        every { cache.untaggedKeys() } returns keys
        every { cache.cachedBytes(any()) } returns 256L
        every { cache.removeResources(any()) } returns 512L

        assertEquals(512L, runBlocking { download.clearResidue() })
        verify { cache.removeResources(keys) }

        every { cache.untaggedKeys() } returns null
        assertEquals(0L, runBlocking { download.clearResidue() })
        verify(exactly = 1) { cache.removeResources(any()) }
    }

    @Test
    fun rebuildCache_delegatesRecoveryResultToCache() {
        every { cache.tryRebuild() } returns true
        assertTrue(runBlocking { download.rebuildCache() })
        every { cache.tryRebuild() } returns false
        assertFalse(runBlocking { download.rebuildCache() })
        verify(exactly = 2) { cache.tryRebuild() }
    }

    // ------------------------------------------------------------------------------------------
    // Local cache file location / existence / size / cleanup and filename boundaries
    // ------------------------------------------------------------------------------------------

    @Test
    fun remoteZipReader_streamCacheDirLocatesFilesMeasuresSizeAndClears() {
        val reader = RemoteZipReader(context, settings, mockk<ZipPasswordStore>(relaxed = true))
        val dir = reader.streamCacheDir()
        assertEquals(File(cacheRoot, "zip_stream_cache"), dir)
        assertFalse(dir.exists())
        assertEquals(0L, reader.streamCacheSizeBytes())
        assertEquals(0L, reader.clearStreamCache())

        assertTrue(dir.mkdirs())
        val stored = File(dir, "abc123.flac").apply { writeBytes(ByteArray(100)) }
        val archive = File(dir, "def456.zip").apply { writeBytes(ByteArray(50)) }
        val part = File(dir, "pending.part").apply { writeBytes(ByteArray(999)) }
        val nested = File(dir, "sub").apply { mkdirs() }
        val nestedFile = File(nested, "nested.bin").apply { writeBytes(ByteArray(777)) }

        assertEquals(100L + 50L + 999L, reader.streamCacheSizeBytes())
        assertEquals(100L + 50L + 999L, reader.clearStreamCache())
        assertFalse(stored.exists())
        assertFalse(archive.exists())
        assertFalse(part.exists())
        assertTrue(nestedFile.exists())
        assertEquals(0L, reader.streamCacheSizeBytes())
    }

    @Test
    fun webDavCoverCache_hasCachedCoverLocatesExpectedFileAndEnforcesMinimumSize() {
        val coverCache = WebDavCoverCache(context, settings)
        val dir = WebDavCoverCache.coverDir(context)
        assertTrue(dir.isDirectory)
        assertTrue(WebDavCoverCache.coverFiles(context).isEmpty())

        val url = "https://dav.example.com/covers/cover.PNG?sign=abc"
        val file = File(dir, WebDavCoverCache.fileNameFor(url))
        assertFalse(coverCache.hasCachedCover(url))

        file.writeBytes(ByteArray(15))
        assertFalse(coverCache.hasCachedCover(url))
        file.writeBytes(ByteArray(32))
        assertTrue(coverCache.hasCachedCover(url))
        assertEquals(32L, coverCache.cacheSizeBytes())
        assertEquals(listOf(file), WebDavCoverCache.coverFiles(context))
        assertFalse(coverCache.hasCachedCover(""))

        coverCache.clearCache()
        assertFalse(file.exists())
        assertEquals(0L, coverCache.cacheSizeBytes())
    }

    @Test
    fun fileNameFor_andZipUrl_keepIllegalPathCharactersOutOfFilenames() {
        val messyUrl = "https://dav.example.com/中文 目录/♡★:名*?<>|.verylongext?token=a/b"
        val fileName = WebDavCoverCache.fileNameFor(messyUrl)
        assertTrue(fileName.matches(Regex("[0-9a-f]{32}\\.[a-z0-9]{1,4}")))
        assertFalse(fileName.any { it in "\\/:*?\"<>|\r\n\t" })
        assertEquals(fileName, WebDavCoverCache.fileNameFor(messyUrl))
        assertNotEquals(fileName, WebDavCoverCache.fileNameFor("$messyUrl&x=1"))
        assertNotEquals(
            fileName,
            WebDavCoverCache.fileNameFor("https://dav.example.com/中文 目录/other.png?token=a/b"),
        )

        // Illegal filename characters live only in the encoded query of a yorune-zip URI.
        val entryName = "CD/曲目:名?*\"<>|01.flac"
        val zipUrl = ZipUrl.build("https://dav.example.com/a/b.zip", entryName)
        assertEquals(entryName, ZipUrl.extractEntryPath(zipUrl))
        assertEquals("https://dav.example.com/a/b.zip", ZipUrl.extractArchiveUrl(zipUrl))
    }

    // ------------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------------

    private fun uriOf(url: String): Uri =
        mockk<Uri> {
            every { this@mockk.toString() } returns url
            every { this@mockk.scheme } returns url.substringBefore("://")
        }

    private fun songOf(url: String, size: Long = 1000L): Song =
        mockk<Song>(relaxed = true) {
            every { this@mockk.uri } returns uriOf(url)
            every { this@mockk.size } returns size
        }

    private fun albumOf(vararg songs: Song): Album =
        mockk<Album>(relaxed = true) {
            every { this@mockk.uid } returns
                Music.UID.auxio('a', UUID.nameUUIDFromBytes(songs.joinToString().toByteArray()))!!
            every { this@mockk.songs } returns songs.toList()
        }
}
