/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmbUrlTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2Packet
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import io.mockk.mockk
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.normalizeRemoteUrl

class SmbUrlTest {

    @Test
    fun buildAndExtractFileUrl_handlesUnicodeSpacesAndPercent() {
        val url =
            SmbUrl.buildFileUrl(
                share = "音声库 100%",
                relativePath = "ASMR/社团 ♡/RJ123456 作品/01 序章 50%.flac",
            )
        assertTrue(SmbUrl.isSmbUrl(url))
        assertNotNull(normalizeRemoteUrl(url))
        assertEquals("音声库 100%", SmbUrl.extractShare(url))
        assertEquals(
            "/ASMR/社团 ♡/RJ123456 作品/01 序章 50%.flac",
            SmbUrl.extractRelativePath(url),
        )
        assertEquals(
            "ASMR\\社团 ♡\\RJ123456 作品\\01 序章 50%.flac",
            SmbUrl.toSmbPath(SmbUrl.extractRelativePath(url)),
        )
    }

    @Test
    fun buildAndExtractDirUrl_handlesRootAndSubDir() {
        val rootDir = SmbUrl.buildDirUrl("Media", "/")
        assertTrue(SmbUrl.isSmbUrl(rootDir))
        assertEquals("Media", SmbUrl.extractShare(rootDir))
        assertEquals("/", SmbUrl.extractRelativePath(rootDir))
        assertEquals("", SmbUrl.toSmbPath(SmbUrl.extractRelativePath(rootDir)))

        val subDir = SmbUrl.buildDirUrl("Media", "/Doujin/CircleA")
        assertEquals("Media", SmbUrl.extractShare(subDir))
        assertEquals("/Doujin/CircleA", SmbUrl.extractRelativePath(subDir))
        assertEquals("Doujin\\CircleA", SmbUrl.toSmbPath(SmbUrl.extractRelativePath(subDir)))
    }

    @Test
    fun nonSmbUrls_returnNullShareAndFalseFlag() {
        assertFalse(SmbUrl.isSmbUrl("https://cmcloud139.internal/f/id/a.flac"))
        assertFalse(SmbUrl.isSmbUrl("http://192.168.1.2:5244/dav/a.flac"))
        assertNull(SmbUrl.extractShare("https://example.com/a.flac"))
    }

    @Test
    fun normalizeRootPath_normalizesSlashesAndBackslashes() {
        assertEquals("/", SmbUrl.normalizeRootPath(""))
        assertEquals("/", SmbUrl.normalizeRootPath("   \\  / "))
        assertEquals("/ASMR/Audio", SmbUrl.normalizeRootPath("\\ASMR\\Audio\\"))
        assertEquals("/Music", SmbUrl.normalizeRootPath("Music/"))
    }

    @Test
    fun ignoredEntryNames_filtersSystemJunkDirectories() {
        assertTrue(SmbClient.isIgnoredEntryName("."))
        assertTrue(SmbClient.isIgnoredEntryName(".."))
        assertTrue(SmbClient.isIgnoredEntryName("@eaDir"))
        assertTrue(SmbClient.isIgnoredEntryName("#recycle"))
        assertTrue(SmbClient.isIgnoredEntryName("\$RECYCLE.BIN"))
        assertTrue(SmbClient.isIgnoredEntryName(".DS_Store"))
        assertTrue(SmbClient.isIgnoredEntryName(".Trash-1000"))
        assertFalse(SmbClient.isIgnoredEntryName("RJ123456"))
        assertFalse(SmbClient.isIgnoredEntryName("cover.jpg"))
    }

    @Test
    fun smbClient_nonGlobalConstructorDoesNotOverwriteSingletonInstance() {
        val settings = mockk<WebDavSettings>(relaxed = true)
        val primary = SmbClient(settings)
        assertSame(primary, SmbClient.instance)

        val secondary = SmbClient(settings, registerAsGlobal = false)
        assertSame(primary, SmbClient.instance)
        assertFalse(primary === secondary)
    }

    @Test
    fun smbClient_shouldResetConnectionDistinguishesBusinessAndTransportErrors() {
        val accessDenied =
            SMBApiException(
                NtStatus.STATUS_ACCESS_DENIED.value,
                SMB2Packet().header.message,
                "access denied",
                null,
            )
        val notFound =
            SMBApiException(
                NtStatus.STATUS_OBJECT_NAME_NOT_FOUND.value,
                SMB2Packet().header.message,
                "not found",
                null,
            )
        val sessionDeleted =
            SMBApiException(
                NtStatus.STATUS_USER_SESSION_DELETED.value,
                SMB2Packet().header.message,
                "session deleted",
                null,
            )

        assertFalse(SmbClient.shouldResetConnection(accessDenied))
        assertFalse(SmbClient.shouldResetConnection(notFound))
        assertTrue(SmbClient.shouldResetConnection(sessionDeleted))
        assertTrue(SmbClient.shouldResetConnection(IOException("broken pipe")))
        assertTrue(SmbClient.shouldResetConnection(SMBRuntimeException("DiskShare closed")))
    }
}
