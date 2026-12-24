/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumExtraMediaResolverTest.kt is part of Auxio.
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

package org.oxycblt.auxio.detail.extra

import android.content.Context
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.interpret.SimpleNaming

class AlbumExtraMediaResolverTest {

    private val context: Context = mockk(relaxed = true)

    private fun uriOf(value: String): Uri =
        mockk<Uri>(relaxed = true).also { every { it.toString() } returns value }

    private fun extra(
        url: String,
        name: String,
        type: ExtraMediaItem.MediaType,
        parentDirName: String = "",
    ) = ExtraMediaItem(name, uriOf(url), type, 1024L, parentDirName)

    private fun songAt(url: String): Song {
        val uri =
            mockk<Uri>(relaxed = true).also {
                every { it.toString() } returns url
                every { it.scheme } returns url.substringBefore(':')
            }
        return mockk<Song>(relaxed = true).also { every { it.uri } returns uri }
    }

    private fun albumOf(
        extras: List<ExtraMediaItem> = emptyList(),
        songs: List<Song> = emptyList(),
    ) =
        WebDavAlbum(
            uid = createMusicUid('a', "resolver_extra_test"),
            name = SimpleNaming.name("Test Album", null),
            songs = songs,
            artists = emptyList(),
            extraMedia = extras,
        )

    /** 直接调用 object 里的私有归属判定，避免为了测边界去伪造网络探测。 */
    private fun isUnderRelativeDir(fileRelPath: String, probeRelDir: String): Boolean {
        val method =
            AlbumExtraMediaResolver::class.java.getDeclaredMethod(
                "isUnderRelativeDir",
                String::class.java,
                String::class.java,
            )
        method.isAccessible = true
        return method.invoke(AlbumExtraMediaResolver, fileRelPath, probeRelDir) as Boolean
    }

    @Test
    fun testIsUnderRelativeDir_emptyProbeRelDirNeverMatches() {
        // 空相对目录代表整个云盘根，必须一刀切拒绝，否则探测会穿透到兄弟专辑
        assertFalse(isUnderRelativeDir("", ""))
        assertFalse(isUnderRelativeDir("RJ01234567/01.png", ""))
        assertFalse(isUnderRelativeDir("/同步盘/RJ01234567/特典/01.png", ""))
        assertFalse(isUnderRelativeDir("anything/else.pdf", ""))
    }

    @Test
    fun testIsUnderRelativeDir_rejectsSamePrefixSiblingDirectories() {
        assertTrue(isUnderRelativeDir("dir1/01.png", "dir1"))
        assertTrue(isUnderRelativeDir("dir1/特典/01.png", "dir1"))
        assertFalse(isUnderRelativeDir("dir10/01.png", "dir1"))
        assertFalse(isUnderRelativeDir("dir1x/01.png", "dir1"))
        assertFalse(isUnderRelativeDir("dir1", "dir1"))
        assertFalse(isUnderRelativeDir("dir2/01.png", "dir1"))
    }

    @Test
    fun testIsUnderRelativeDir_requiresSlashBoundaryAndIsCaseStrict() {
        val dir = "works/RJ01234567"
        assertTrue(isUnderRelativeDir("$dir/01.png", dir))
        assertTrue(isUnderRelativeDir("$dir/特典/插画/01.png", dir))
        assertFalse(isUnderRelativeDir("works/RJ01234568/01.png", dir))
        // 归属判定本身不做大小写/斜杠归一化，调用方必须传规范化的相对路径
        assertFalse(isUnderRelativeDir("WORKS/RJ01234567/01.png", dir))
        assertFalse(isUnderRelativeDir("$dir/01.png", "$dir/"))
        assertFalse(isUnderRelativeDir("$dir/01.png", "/$dir"))
        // resolveAsync 的调用方先 trim('/') 再判定：斜杠规范化后正确命中
        assertTrue(isUnderRelativeDir("/$dir/01.png".trim('/'), "/$dir/".trim('/')))
    }

    @Test
    fun testMergeProbedExtras_emptyProbeRelDirDoesNotEvictCachedItems() {
        val zipUrl = ZipUrl.build("https://host/RJ01234567.zip", "特典/01.png")
        val cached = listOf(extra(zipUrl, "01.png", ExtraMediaItem.MediaType.IMAGE, "特典"))
        val merged =
            AlbumExtraMediaResolver.mergeProbedExtras(
                cached = cached,
                probed = emptyList(),
                isInProbedSubtree = { item ->
                    isUnderRelativeDir(item.uri.toString().trim('/'), "")
                },
            )
        assertEquals(listOf("01.png"), merged.map { it.name })
        assertTrue(ZipUrl.isZipUrl(merged.single().uri.toString()))
    }

    @Test
    fun testResolveSync_keepsSingleZipSchemeBonusImage() {
        val zipUrl = ZipUrl.build("https://host/RJ01234567.zip", "特典/01.png")
        val album = albumOf(listOf(extra(zipUrl, "01.png", ExtraMediaItem.MediaType.IMAGE, "特典")))

        val resolved = AlbumExtraMediaResolver.resolveSync(album, context)

        assertEquals(1, resolved.size)
        assertEquals("01.png", resolved[0].name)
        assertEquals(ExtraMediaItem.MediaType.IMAGE, resolved[0].type)
        assertEquals("特典", resolved[0].parentDirName)
        assertTrue(ZipUrl.isZipUrl(resolved[0].uri.toString()))
        assertEquals(listOf(ExtraMediaItem.Category.IMAGES), extraMediaCategories(resolved))
    }

    @Test
    fun testResolveSync_dropsLegacyLrcButKeepsSingleZipImage() {
        val zipUrl = ZipUrl.build("https://host/RJ01234567.zip", "01.png")
        val album =
            albumOf(
                listOf(
                    extra("file:///x/lyrics.lrc", "lyrics.lrc", ExtraMediaItem.MediaType.TXT),
                    extra(zipUrl, "01.png", ExtraMediaItem.MediaType.IMAGE),
                    extra("file:///x/README", "README", ExtraMediaItem.MediaType.TXT),
                )
            )

        val resolved = AlbumExtraMediaResolver.resolveSync(album, context)

        assertEquals(listOf("01.png", "README"), resolved.map { it.name })
        assertTrue(ZipUrl.isZipUrl(resolved[0].uri.toString()))
    }

    @Test
    fun testMergeProbedExtras_offlineProbeKeepsSingleZipImage() {
        val zipUrl = ZipUrl.build("https://host/RJ01234567.zip", "特典/01.png")
        val cached = listOf(extra(zipUrl, "01.png", ExtraMediaItem.MediaType.IMAGE, "特典"))

        val offline =
            AlbumExtraMediaResolver.mergeProbedExtras(
                cached = cached,
                probed = null,
                isInProbedSubtree = { true },
            )

        assertEquals(1, offline.size)
        assertEquals("01.png", offline[0].name)
        assertTrue(ZipUrl.isZipUrl(offline[0].uri.toString()))
    }

    @Test
    fun testMergeProbedExtras_classifiesSortsAndDedupesAcrossSources() {
        val root = "http://host/dav/RJ01234567"
        val pdf = extra("$root/a.pdf", "a.pdf", ExtraMediaItem.MediaType.PDF)
        val imgA = extra("$root/a.png", "a.png", ExtraMediaItem.MediaType.IMAGE)
        val imgZ = extra("$root/Z.png", "Z.png", ExtraMediaItem.MediaType.IMAGE)
        val txt = extra("$root/readme.txt", "readme.txt", ExtraMediaItem.MediaType.TXT)
        val video = extra("$root/pv.mp4", "pv.mp4", ExtraMediaItem.MediaType.VIDEO)
        val imgOutside = extra("http://host/dav/other/b.png", "b.png", ExtraMediaItem.MediaType.IMAGE)
        val staleCached = extra("$root/a.pdf", "a-copy.pdf", ExtraMediaItem.MediaType.PDF)

        val merged =
            AlbumExtraMediaResolver.mergeProbedExtras(
                cached = listOf(staleCached, imgOutside),
                probed = listOf(video, txt, imgZ, imgA, pdf),
                isInProbedSubtree = { it.uri.toString().startsWith("$root/") },
            )

        assertEquals(
            listOf("a.pdf", "a.png", "b.png", "Z.png", "readme.txt", "pv.mp4"),
            merged.map { it.name },
        )
        assertEquals(
            listOf(
                ExtraMediaItem.MediaType.PDF,
                ExtraMediaItem.MediaType.IMAGE,
                ExtraMediaItem.MediaType.IMAGE,
                ExtraMediaItem.MediaType.IMAGE,
                ExtraMediaItem.MediaType.TXT,
                ExtraMediaItem.MediaType.VIDEO,
            ),
            merged.map { it.type },
        )
        assertTrue(merged.size == merged.distinctBy { it.uri.toString() }.size)
        assertFalse(merged.any { it.name == "a-copy.pdf" })
        assertEquals(
            listOf(
                ExtraMediaItem.Category.DOCS,
                ExtraMediaItem.Category.IMAGES,
                ExtraMediaItem.Category.VIDEOS,
            ),
            extraMediaCategories(merged),
        )
    }

    @Test
    fun testMergeProbedExtras_authHeaderOnlyFillsKeptOutsideItems() {
        val outside = extra("http://host/other/note.txt", "note.txt", ExtraMediaItem.MediaType.TXT)
        val outsideWithHeader =
            ExtraMediaItem(
                "keep.pdf",
                uriOf("http://host/other/keep.pdf"),
                ExtraMediaItem.MediaType.PDF,
                1024L,
                "",
                "old-header",
            )
        val inside = extra("http://host/root/a.png", "a.png", ExtraMediaItem.MediaType.IMAGE)
        val probed = extra("http://host/root/new.png", "new.png", ExtraMediaItem.MediaType.IMAGE)

        val merged =
            AlbumExtraMediaResolver.mergeProbedExtras(
                cached = listOf(outside, outsideWithHeader, inside),
                probed = listOf(probed),
                isInProbedSubtree = { it.uri.toString().startsWith("http://host/root/") },
                authHeader = "Bearer token",
            )

        val byName = merged.associateBy { it.name }
        assertEquals("Bearer token", byName["note.txt"]?.authHeader)
        assertEquals("old-header", byName["keep.pdf"]?.authHeader)
        assertNull(byName["new.png"]?.authHeader)
        assertFalse(byName.containsKey("a.png"))
    }

    @Test
    fun testMergeProbedExtras_probeRootIsAlbumRootDiscardsStaleCachedImages() {
        val stale = extra("http://host/dav/01.png", "stale.png", ExtraMediaItem.MediaType.IMAGE)
        val fresh = extra("http://host/dav/RJ01234567/01.png", "01.png", ExtraMediaItem.MediaType.IMAGE)
        val duplicate =
            extra("http://host/dav/RJ01234567/01.png", "01-dup.png", ExtraMediaItem.MediaType.IMAGE)

        val merged =
            AlbumExtraMediaResolver.mergeProbedExtras(
                cached = listOf(stale),
                probed = listOf(fresh, duplicate),
                isInProbedSubtree = { true },
                probeRootIsAlbumRoot = true,
            )

        assertEquals(listOf("01.png"), merged.map { it.name })
    }

    @Test
    fun testScanLocalDirectory_classifiesDedupesAndSortsEveryCategory() {
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers
            {
                val f = firstArg<File>()
                val uriStr = "file://" + f.absolutePath.replace('\\', '/')
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns uriStr }
            }
        val dir = Files.createTempDirectory("auxio_resolver_categories").toFile()
        try {
            listOf(
                    "script.pdf",
                    "a.png",
                    "B.png",
                    "pv.mp4",
                    "readme.txt",
                    "01.flac",
                    "cover.jpg",
                    "lyrics.lrc",
                )
                .forEach { File(dir, it).createNewFile() }
            val bonus = File(dir, "特典").apply { mkdirs() }
            File(bonus, "cover.png").createNewFile()

            val results = AlbumExtraMediaResolver.scanLocalDirectory(dir)

            assertEquals(
                listOf("script.pdf", "a.png", "B.png", "cover.png", "readme.txt", "pv.mp4"),
                results.map { it.name },
            )
            assertEquals(
                listOf(
                    ExtraMediaItem.MediaType.PDF,
                    ExtraMediaItem.MediaType.IMAGE,
                    ExtraMediaItem.MediaType.IMAGE,
                    ExtraMediaItem.MediaType.IMAGE,
                    ExtraMediaItem.MediaType.TXT,
                    ExtraMediaItem.MediaType.VIDEO,
                ),
                results.map { it.type },
            )
            assertEquals("特典", results.first { it.name == "cover.png" }.parentDirName)
            assertTrue(results.size == results.distinctBy { it.uri.toString() }.size)
            assertEquals(
                listOf(
                    ExtraMediaItem.Category.DOCS,
                    ExtraMediaItem.Category.IMAGES,
                    ExtraMediaItem.Category.VIDEOS,
                ),
                extraMediaCategories(results),
            )
            assertTrue(results.all { it.filePath != null })
        } finally {
            unmockkStatic(Uri::class)
            dir.deleteRecursively()
        }
    }

    @Test
    fun testScanLocalDirectory_missingOrNonDirectoryPathsReturnEmpty() {
        assertTrue(AlbumExtraMediaResolver.scanLocalDirectory(null).isEmpty())
        assertTrue(AlbumExtraMediaResolver.scanLocalDirectory(File("auxio-no-such-dir-42")).isEmpty())
        val emptyDir = Files.createTempDirectory("auxio_resolver_empty").toFile()
        val plainFile = Files.createTempFile("auxio_resolver_plain", ".txt").toFile()
        try {
            assertTrue(AlbumExtraMediaResolver.scanLocalDirectory(emptyDir).isEmpty())
            assertTrue(AlbumExtraMediaResolver.scanLocalDirectory(plainFile).isEmpty())
        } finally {
            emptyDir.deleteRecursively()
            plainFile.delete()
        }
    }

    @Test
    fun testResolveSync_nullAlbumAndSongWithoutDirectoryReturnEmpty() {
        assertTrue(AlbumExtraMediaResolver.resolveSync(null, context).isEmpty())
        val noExtras = albumOf(songs = listOf(mockk<Song>(relaxed = true)))
        assertTrue(AlbumExtraMediaResolver.resolveSync(noExtras, context).isEmpty())
    }

    @Test
    fun testProbeResolvers_rootLevelAndPureZipAlbumsNeverProbeWholeDisk() {
        val zipUrl = ZipUrl.build("https://host/RJ01234567.zip", "01.mp3")
        val zipAlbum = albumOf(songs = listOf(songAt(zipUrl)))
        assertNull(AlbumExtraMediaResolver.resolveCloud139ProbeRelDir(zipAlbum))
        assertNull(AlbumExtraMediaResolver.resolveQuarkProbeRelDir(zipAlbum))
        assertNull(AlbumExtraMediaResolver.resolveSmbProbeTarget(zipAlbum))

        val cloudRoot = albumOf(songs = listOf(songAt("https://cmcloud139.internal/f/id1/01.mp3")))
        assertNull(AlbumExtraMediaResolver.resolveCloud139ProbeRelDir(cloudRoot))
        val quarkRoot = albumOf(songs = listOf(songAt("https://quarkdrive.internal/f/fid1/01.mp3")))
        assertNull(AlbumExtraMediaResolver.resolveQuarkProbeRelDir(quarkRoot))

        val davRoot =
            albumOf(
                songs =
                    listOf(songAt("http://host/dav/01.mp3"), songAt("http://host/dav/02.mp3"))
            )
        assertNull(AlbumExtraMediaResolver.resolveWebDavProbeRoot(davRoot, "http://host/dav"))

        val nested = albumOf(songs = listOf(songAt("http://host/dav/RJ01234567/main/01.wav")))
        assertEquals(
            "http://host/dav/RJ01234567",
            AlbumExtraMediaResolver.resolveWebDavProbeRoot(nested, "http://host/dav"),
        )
    }

    @Test
    fun testIsDiscSubDir_normalizesCaseAndSpacing() {
        assertTrue(AlbumExtraMediaResolver.isDiscSubDir("CD1"))
        assertTrue(AlbumExtraMediaResolver.isDiscSubDir(" disc 1 "))
        assertTrue(AlbumExtraMediaResolver.isDiscSubDir("Disk02"))
        assertFalse(AlbumExtraMediaResolver.isDiscSubDir("dir10"))
        assertFalse(AlbumExtraMediaResolver.isDiscSubDir("cd"))
        assertFalse(AlbumExtraMediaResolver.isDiscSubDir(""))
    }
}
