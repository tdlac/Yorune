/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavCacheKeyTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WebDavCacheKeyTest {

    @Test
    fun leavesPlainUrlByteIdentical() {
        val url = "https://dav.example.com/%E8%92%B8/%5BRJ123456%5D%20%E4%BD%9C%E5%93%81/01.flac"
        assertEquals(url, canonicalCacheKey(url))
    }

    @Test
    fun keepsDoubleEncodedPercentLiteral() {
        // AList 目录里真实的文件名带 %，落进 URL 就是 %25；改写它会让两个资源撞成同一个键
        val a = "https://dav.example.com/dir/a%25b.flac"
        val b = "https://dav.example.com/dir/a%20b.flac"
        assertEquals(a, canonicalCacheKey(a))
        assertNotEquals(canonicalCacheKey(a), canonicalCacheKey(b))
    }

    @Test
    fun keepsQueryWhenPresent() {
        val url = "https://dav.example.com/dir/01.flac?sign=abc123&expires=1800000000"
        assertEquals(url, canonicalCacheKey(url))
    }

    @Test
    fun stripsCredentialsFromUrl() {
        assertEquals(
            "https://dav.example.com/dir/01.flac",
            canonicalCacheKey("https://otome:hunter2@dav.example.com/dir/01.flac"),
        )
    }

    @Test
    fun passwordChangeDoesNotSplitTheKey() {
        assertEquals(
            canonicalCacheKey("https://otome:old@dav.example.com/dir/01.flac"),
            canonicalCacheKey("https://otome:new@dav.example.com/dir/01.flac"),
        )
    }

    @Test
    fun applyingTheKeyTwiceChangesNothing() {
        val withAuth = "https://otome:hunter2@dav.example.com/dir/01.flac"
        assertEquals(canonicalCacheKey(withAuth), canonicalCacheKey(canonicalCacheKey(withAuth)))
    }

    @Test
    fun passesNonHttpUrlsThrough() {
        val content = "content://media/external/audio/media/12"
        val file = "file:///storage/emulated/0/Music/01.mp3"
        assertEquals(content, canonicalCacheKey(content))
        assertEquals(file, canonicalCacheKey(file))
    }

    @Test
    fun keepsAtSignInsideThePath() {
        // 剥凭据的正则只允许 authority 段出现 @；目录名里带 @ 的 AList 路径必须原样保留
        val url = "https://dav.example.com/社团@分部/01.flac"
        assertEquals(url, canonicalCacheKey(url))
    }
}
