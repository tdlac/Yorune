/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * QuarkUrlAndClientTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.quark

import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.settings.WebDavSettings

class QuarkUrlAndClientTest {

    @Test
    fun quarkUrl_roundTripsUnicodeAndRjPaths() {
        val fid = "ab12cd34ef56"
        val relPath = "Circle/[RJ123456] 日本語 タイトル/Disc 1/01 音声.flac"
        val built = QuarkUrl.buildFileUrl(fid, relPath)

        assertTrue(QuarkUrl.isQuarkUrl(built))
        assertEquals(fid, QuarkUrl.extractFileId(built))
        assertEquals("/$relPath", QuarkUrl.extractRelativePath(built))

        val dirUrl = QuarkUrl.buildDirUrl(fid, "Circle/Work")
        assertTrue(QuarkUrl.isQuarkUrl(dirUrl))
        assertEquals(fid, QuarkUrl.extractFileId(dirUrl))
        assertEquals("/Circle/Work", QuarkUrl.extractRelativePath(dirUrl))
        assertFalse(QuarkUrl.isQuarkUrl("https://cmcloud139.internal/f/1/a.mp3"))
        assertFalse(QuarkUrl.isQuarkUrl("https://smb.internal/f/Music/a.mp3"))
    }

    @Test
    fun quarkUrl_normalizeRootPathHandlesSlashes() {
        assertEquals("/", QuarkUrl.normalizeRootPath(""))
        assertEquals("/", QuarkUrl.normalizeRootPath(" / \\ "))
        assertEquals("/Music/Doujin", QuarkUrl.normalizeRootPath("Music\\Doujin/"))
        assertEquals("/音声", QuarkUrl.normalizeRootPath("/./音声/"))
    }

    @Test
    fun quarkClient_normalizeCookieValidatesAndNormalizes() {
        assertNull(QuarkClient.normalizeCookie(null))
        assertNull(QuarkClient.normalizeCookie("   "))
        assertNull(QuarkClient.normalizeCookie("__guid=abc; foo=bar"))

        val withPrefix = "Cookie: __guid=111;\n __puus=puus_val_123 ; __pus=pus_val_456; "
        assertEquals(
            "__guid=111; __puus=puus_val_123; __pus=pus_val_456",
            QuarkClient.normalizeCookie(withPrefix),
        )

        val onlyPus = "__pus=only_pus_tok"
        assertEquals("__pus=only_pus_tok", QuarkClient.normalizeCookie(onlyPus))
    }

    @Test
    fun quarkClient_mergeCookieHeaderUpdatesPuusAndDetectsNoChange() {
        val initial = "__guid=g1; __pus=pus1; __puus=old_puus"

        assertNull(QuarkClient.mergeCookieHeader(initial, emptyList()))
        assertNull(
            QuarkClient.mergeCookieHeader(
                initial,
                listOf("__puus=old_puus; Path=/; Domain=.quark.cn; HttpOnly"),
            )
        )

        val merged =
            QuarkClient.mergeCookieHeader(
                initial,
                listOf(
                    "__puus=new_puus_999; Path=/; Domain=.quark.cn; HttpOnly",
                    "ctoken=ct_123; Path=/",
                ),
            )
        assertEquals(
            "__guid=g1; __pus=pus1; __puus=new_puus_999; ctoken=ct_123",
            merged,
        )
    }

    @Test
    fun quarkClient_nonGlobalConstructorDoesNotOverwriteSingletonInstance() {
        val settings = mockk<WebDavSettings>(relaxed = true)
        val prev = QuarkClient.instance
        try {
            val global = QuarkClient(settings, dirCacheFile = null, registerAsGlobal = true)
            assertSame(global, QuarkClient.instance)

            val local = QuarkClient(settings, registerAsGlobal = false)
            assertNotSame(global, local)
            assertSame(global, QuarkClient.instance)
        } finally {
            QuarkClient.instance = prev
        }
    }

    @Test
    fun quarkFolderNavigator_navigatesAndFiltersCorrectly() {
        val nav = QuarkFolderNavigator()
        assertEquals("/", nav.currentPath)
        assertFalse(nav.canNavigateUp)

        val folderB = QuarkItem("fidB", "0", "beta", isFolder = true, size = 0L, modifiedMs = 0L)
        val folderA = QuarkItem("fidA", "0", "Alpha", isFolder = true, size = 0L, modifiedMs = 0L)
        val audioFile = QuarkItem("fidF", "0", "01.flac", isFolder = false, size = 100L, modifiedMs = 0L)

        val sorted = QuarkFolderNavigator.filterAndSortFolders(listOf(folderB, audioFile, folderA))
        assertEquals(listOf(folderA, folderB), sorted)

        nav.enter(folderA)
        assertEquals("/Alpha", nav.currentPath)
        assertTrue(nav.canNavigateUp)

        nav.enter(folderB)
        assertEquals("/Alpha/beta", nav.currentPath)

        nav.navigateUp()
        assertEquals("/Alpha", nav.currentPath)

        nav.resetToRoot()
        assertEquals("/", nav.currentPath)
        assertFalse(nav.canNavigateUp)
    }
}
