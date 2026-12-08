/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavDiscOverrideManagerTest.kt is part of Auxio.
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
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oxycblt.musikr.Music

/**
 * 单曲音轨号/碟号覆盖的键规则与读写。用一个最小的内存 [SharedPreferences] 假对象，验证两类
 * 覆盖共存于同一份 prefs 且互不干扰——这是备份只需一个条目就能带全两类的前提。
 */
class WebDavDiscOverrideManagerTest {
    private class FakePrefs : SharedPreferences by mockk(relaxed = true) {
        val map = linkedMapOf<String, Int>()

        init {
            every { getInt(any(), any()) } answers {
                map[arg(0)] ?: arg(1)
            }
            every { contains(any()) } answers { map.containsKey(arg(0)) }
            every { all } answers { map.mapValues { it.value } }
            every { edit() } answers {
                val self = this@FakePrefs
                mockk<SharedPreferences.Editor>(relaxed = true).also { ed ->
                    every { ed.putInt(any(), any()) } answers {
                        self.map[arg(0)] = arg(1)
                        ed
                    }
                    every { ed.remove(any()) } answers {
                        self.map.remove(arg(0))
                        ed
                    }
                    every { ed.apply() } answers { Unit }
                }
            }
        }
    }

    private fun fixture(): FakePrefs {
        WebDavDiscOverrideManager.resetForTest()
        val prefs = FakePrefs()
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every {
            context.getSharedPreferences(WebDavDiscOverrideManager.PREFS_NAME, any())
        } returns prefs
        // manager 是进程级单例，每次测试重新注入 prefs。
        WebDavDiscOverrideManager.init(context)
        return prefs
    }

    @After
    fun tearDown() = WebDavDiscOverrideManager.resetForTest()

    /** 键生成只用 UID.toString()，用 mock 固定字符串即可，免去真实 UID 的格式约束。 */
    private fun uid(seed: Int): Music.UID =
        mockk<Music.UID>(relaxed = true).also { every { it.toString() } returns "uid-$seed" }

    @Test
    fun `track and disc overrides coexist under distinct keys`() {
        val prefs = fixture()
        val album = uid(1)
        val song = uid(11)

        WebDavDiscOverrideManager.setTrackOverride(album, song, 7)
        WebDavDiscOverrideManager.setDiscOverride(album, song, 2)

        assertEquals(7, WebDavDiscOverrideManager.getTrackOverride(album, song))
        assertEquals(2, WebDavDiscOverrideManager.getDiscOverride(album, song))
        assertEquals(2, prefs.map.size)
        assert(prefs.map.keys.any { it.startsWith(WebDavDiscOverrideManager.TRACK_PREFIX) })
        assert(prefs.map.keys.any { !it.startsWith(WebDavDiscOverrideManager.TRACK_PREFIX) })
    }

    @Test
    fun `zero clears only the targeted override`() {
        fixture()
        val album = uid(1)
        val song = uid(11)
        WebDavDiscOverrideManager.setTrackOverride(album, song, 7)
        WebDavDiscOverrideManager.setDiscOverride(album, song, 2)

        WebDavDiscOverrideManager.setTrackOverride(album, song, 0)

        assertNull(WebDavDiscOverrideManager.getTrackOverride(album, song))
        assertEquals(2, WebDavDiscOverrideManager.getDiscOverride(album, song))
    }

    @Test
    fun `per-song overrides are independent`() {
        fixture()
        val album = uid(1)
        val a = uid(12)
        val b = uid(13)
        WebDavDiscOverrideManager.setTrackOverride(album, a, 3)
        WebDavDiscOverrideManager.setTrackOverride(album, b, 9)

        assertEquals(3, WebDavDiscOverrideManager.getTrackOverride(album, a))
        assertEquals(9, WebDavDiscOverrideManager.getTrackOverride(album, b))
    }

    @Test
    fun `non positive stored values read back as null`() {
        val prefs = fixture()
        val album = uid(1)
        val song = uid(11)
        prefs.map["${WebDavDiscOverrideManager.TRACK_PREFIX}${album}:${song}"] = 0

        assertNull(WebDavDiscOverrideManager.getTrackOverride(album, song))
    }
}
