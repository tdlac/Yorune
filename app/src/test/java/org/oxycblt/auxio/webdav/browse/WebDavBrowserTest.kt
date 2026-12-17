/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavBrowserTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavBrowserTest {
    private val listing =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
          <D:response>
            <D:href>/dav/</D:href>
            <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
          </D:response>
          <D:response>
            <D:href>/dav/RJ123456/</D:href>
            <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
          </D:response>
          <D:response>
            <D:href>/dav/%E9%9B%A8.mp3</D:href>
            <D:propstat><D:prop>
              <D:resourcetype/>
              <D:getcontentlength>1234</D:getcontentlength>
              <D:getlastmodified>Mon, 10 Nov 2025 10:00:00 GMT</D:getlastmodified>
            </D:prop></D:propstat>
          </D:response>
          <D:response>
            <D:href>/dav/cover.jpg</D:href>
            <D:propstat><D:prop><D:resourcetype/><D:getcontentlength>99</D:getcontentlength></D:prop></D:propstat>
          </D:response>
        </D:multistatus>
        """
            .trimIndent()

    @Test
    fun `listing skips the directory itself and puts folders first`() {
        val entries = WebDavBrowser.parseListing("http://host/dav/", listing)
        assertEquals(listOf("RJ123456", "cover.jpg", "雨.mp3"), entries.map { it.name })
    }

    @Test
    fun `file metadata and audio detection are kept`() {
        val entries = WebDavBrowser.parseListing("http://host/dav/", listing)
        val song = entries.first { it.name == "雨.mp3" }
        assertFalse(song.isDirectory)
        assertTrue(song.isAudio)
        assertEquals(1234L, song.size)
        assertTrue(song.modifiedMs > 0L)
        assertEquals("http://host/dav/%E9%9B%A8.mp3", song.url)
    }

    @Test
    fun `non-audio files stay browsable but are not audio`() {
        val entry =
            WebDavBrowser.parseListing("http://host/dav/", listing).first { it.name == "cover.jpg" }
        assertFalse(entry.isAudio)
        assertFalse(entry.isDirectory)
    }

    @Test
    fun `a folder lists as a collection`() {
        val folder = WebDavBrowser.parseListing("http://host/dav/", listing).first()
        assertTrue(folder.isDirectory)
        assertFalse(folder.isAudio)
    }

    @Test
    fun `a different base path still resolves relative hrefs`() {
        val entries = WebDavBrowser.parseListing("http://host:5244/dav/", listing)
        assertEquals("http://host:5244/dav/RJ123456/", entries.first().url)
    }

    @Test
    fun `directory urls encode each segment`() {
        val root = WebDavBrowser.buildDirUrl("http://host/dav", emptyList())!!
        assertEquals("/dav/", root.encodedPath)

        val nested = WebDavBrowser.buildDirUrl("http://host/dav", listOf("RJ 123", "特典"))!!
        assertEquals(listOf("dav", "RJ 123", "特典"), nested.pathSegments.filter { it.isNotEmpty() })
    }

    @Test
    fun `a blank or malformed server url cannot be browsed`() {
        assertNull(WebDavBrowser.buildDirUrl("", emptyList()))
        assertNull(WebDavBrowser.buildDirUrl("   ", emptyList()))
        assertNull(WebDavBrowser.buildDirUrl("not a url", listOf("x")))
    }

    @Test
    fun `a damaged response is skipped without losing the rest`() {
        val body =
            """
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat></D:response>
              <D:response><D:href>/dav/a.flac</D:href><D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat></D:response>
            </D:multistatus>
            """
                .trimIndent()
        assertEquals(
            listOf("a.flac"),
            WebDavBrowser.parseListing("http://host/dav/", body).map { it.name },
        )
    }

    @Test
    fun `search query matches case-insensitively with multi-token AND`() {
        val entries = WebDavBrowser.parseListing("http://host/dav/", listing)
        assertEquals(entries, WebDavBrowser.filterEntries(entries, "   "))
        assertEquals(listOf("RJ123456"), WebDavBrowser.filterEntries(entries, "rj123").map { it.name })
        assertEquals(listOf("雨.mp3"), WebDavBrowser.filterEntries(entries, "雨 mp3").map { it.name })
        assertTrue(WebDavBrowser.filterEntries(entries, "雨 flac").isEmpty())
    }

    @Test
    fun `classify covers directory, audio, video, image, pdf, text, and other`() {
        fun entry(name: String, isDir: Boolean = false) =
            BrowseEntry(
                name = name,
                url = "http://host/dav/$name",
                isDirectory = isDir,
                size = 0L,
                modifiedMs = 0L,
            )

        assertEquals(BrowseFileKind.DIRECTORY, entry("特典", isDir = true).fileKind)
        assertEquals(BrowseFileKind.DIRECTORY, entry("folder.jpg", isDir = true).fileKind)
        assertEquals(BrowseFileKind.AUDIO, entry("track01.FLAC").fileKind)
        assertEquals(BrowseFileKind.VIDEO, entry("bonus.MP4").fileKind)
        assertEquals(BrowseFileKind.IMAGE, entry("cover.JPG").fileKind)
        assertEquals(BrowseFileKind.IMAGE, entry("art.WebP").fileKind)
        assertEquals(BrowseFileKind.IMAGE, entry("photo.heic").fileKind)
        assertEquals(BrowseFileKind.PDF, entry("booklet.PDF").fileKind)
        assertEquals(BrowseFileKind.TEXT, entry("script.txt").fileKind)
        assertEquals(BrowseFileKind.TEXT, entry("lyrics.LRC").fileKind)
        assertEquals(BrowseFileKind.TEXT, entry("readme.md").fileKind)
        assertEquals(BrowseFileKind.TEXT, entry("meta.json").fileKind)
        assertEquals(BrowseFileKind.TEXT, entry("sub.srt").fileKind)
        assertEquals(BrowseFileKind.OTHER, entry("notes.docx").fileKind)
        assertEquals(BrowseFileKind.ARCHIVE, entry("archive.zip").fileKind)
        assertEquals(BrowseFileKind.OTHER, entry("README").fileKind)
    }

    @Test
    fun `mimeTypeFor maps common external formats and returns null for unknown`() {
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            WebDavBrowser.mimeTypeFor("script.DOCX"),
        )
        assertEquals("application/zip", WebDavBrowser.mimeTypeFor("bonus.zip"))
        assertEquals("application/epub+zip", WebDavBrowser.mimeTypeFor("novel.epub"))
        assertNull(WebDavBrowser.mimeTypeFor("unknown.xyz"))
    }
}
