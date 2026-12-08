/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryBackupTest.kt is part of Auxio.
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

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 备份跨设备恢复的核心：曲库里的地址要换掉，歌词正文要一字不动。
 *
 * 歌词在曲库缓存里占了 64%，而且是按字节位置定位的 —— 所以改写只能动 URL 那几个字节， 整行重新序列化会把正文洗掉。这个测试盯的就是这两件事。
 */
class WebDavLibraryBackupTest {

    private val header = """{"t":"h","v":2,"savedAt":1700000000000,"rev":2}"""

    private val songLine =
        """{"t":"s","url":"http://127.0.0.1:5244/dav/%5B%E6%AD%8C%E5%89%8F%5D/a.flac",""" +
            """"ak":"Artist|||Album","name":"a.flac","size":"1234",""" +
            """"parentDirName":"%5B%E6%AD%8C%E5%89%8F%5D","coverUrl":""" +
            """"http://127.0.0.1:5244/dav/%5B%E6%AD%8C%E5%89%8F%5D/cover.jpg",""" +
            """"title":"a","artist":"Artist","album":"Album","lyrics":"[00:11.81]First line\n""" +
            """[00:13.37]Second \"quoted\" line"}"""

    private val albumLine =
        """{"t":"a","k":"Artist|||Album","e":[{"name":"x.txt",""" +
            """"uri":"http://127.0.0.1:5244/dav/%5B%E6%AD%8C%E5%89%8F%5D/x.txt",""" +
            """"type":"TXT","size":"384","parentDirName":"%5B%E6%AD%8C%E5%89%8F%5D"}]}"""

    @Test
    fun `serverPrefixOf keeps only scheme host and port`() {
        assertEquals(
            "http://127.0.0.1:5244",
            WebDavLibraryBackup.serverPrefixOf("http://127.0.0.1:5244/dav/%5Babc%5D/a.flac"),
        )
        assertEquals("https://host", WebDavLibraryBackup.serverPrefixOf("https://host"))
        assertEquals(null, WebDavLibraryBackup.serverPrefixOf("not-a-url"))
    }

    @Test
    fun `export writes the library into the archive and reports its server prefix`() {
        val source = File.createTempFile("library", ".json").apply { deleteOnExit() }
        source.writeText(header + "\n" + albumLine + "\n" + songLine + "\n")

        val zipBytes = ByteArrayOutputStream()
        val meta = ZipOutputStream(zipBytes).use { out -> WebDavLibraryBackup.export(out, source) }

        assertEquals("http://127.0.0.1:5244", meta!!.serverPrefix)
        assertEquals(1, meta.songs)
        assertEquals(1, meta.albums)

        // 曲库条目确实进了压缩包，且内容逐字节等于原文件。
        val archive = File.createTempFile("backup", ".zip").apply { deleteOnExit() }
        archive.writeBytes(zipBytes.toByteArray())
        val extracted = File.createTempFile("extracted", ".json").apply { deleteOnExit() }
        java.util.zip.ZipInputStream(archive.inputStream()).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                if (entry.name == WebDavLibraryBackup.ENTRY_NAME) {
                    zin.copyTo(extracted.outputStream())
                }
                entry = zin.nextEntry
            }
        }
        assertEquals(source.readText(), extracted.readText())
    }

    @Test
    fun `export reports nothing when the device has no library`() {
        val empty = File.createTempFile("empty", ".json").apply { deleteOnExit() }
        empty.writeText("")
        val meta =
            ZipOutputStream(ByteArrayOutputStream()).use { out ->
                WebDavLibraryBackup.export(out, empty)
            }
        assertEquals(null, meta)
    }

    @Test
    fun `restore rewrites the server address and keeps the lyrics untouched`() {
        val source = File.createTempFile("library", ".json").apply { deleteOnExit() }
        source.writeText(header + "\n" + albumLine + "\n" + songLine + "\n")
        val target = File.createTempFile("library-restored", ".json").apply { deleteOnExit() }

        val renames =
            WebDavLibraryBackup.restore(
                source,
                target,
                "http://127.0.0.1:5244",
                "http://192.168.1.5:5244",
            )

        val restored = target.readText(StandardCharsets.UTF_8)
        // 地址换成了目标设备的。
        assertTrue(restored.contains("http://192.168.1.5:5244/dav/"))
        assertFalse(restored.contains("http://127.0.0.1:5244/dav/"))
        // 歌词正文一个字都没动 —— 含转义引号的那行也要原样保留。
        assertTrue(restored.contains("""[00:11.81]First line"""))
        assertTrue(restored.contains("""[00:13.37]Second \"quoted\" line"""))
        // 专辑行的特典 uri 也要换。
        assertTrue(restored.contains("http://192.168.1.5:5244/dav/%5B%E6%AD%8C%E5%89%8F%5D/x.txt"))
        // 封面改名表：地址变了键就变了。
        assertEquals(1, renames.size)
    }

    @Test
    fun `restore leaves everything alone when the address did not change`() {
        val source = File.createTempFile("library", ".json").apply { deleteOnExit() }
        val original = header + "\n" + albumLine + "\n" + songLine + "\n"
        source.writeText(original)
        val target = File.createTempFile("library-restored", ".json").apply { deleteOnExit() }

        val renames =
            WebDavLibraryBackup.restore(
                source,
                target,
                "http://127.0.0.1:5244",
                "http://127.0.0.1:5244",
            )

        assertTrue(renames.isEmpty())
        assertEquals(original, target.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun `restore keeps the lyric byte offsets stable`() {
        // 改写只动 URL 那几个字节，所以除 URL 外的内容必须逐字节相同。
        val source = File.createTempFile("library", ".json").apply { deleteOnExit() }
        source.writeText(header + "\n" + albumLine + "\n" + songLine + "\n")
        val target = File.createTempFile("library-restored", ".json").apply { deleteOnExit() }

        WebDavLibraryBackup.restore(
            source,
            target,
            "http://127.0.0.1:5244",
            "http://192.168.1.5:5244",
        )

        val before = source.readLines()
        val after = target.readLines()
        assertEquals(before.size, after.size)
        for (i in before.indices) {
            val b = before[i]
            val a = after[i]
            // 把新地址换回旧地址，两行应当完全一致。
            assertEquals(b, a.replace("http://192.168.1.5:5244", "http://127.0.0.1:5244"))
        }
    }
}
