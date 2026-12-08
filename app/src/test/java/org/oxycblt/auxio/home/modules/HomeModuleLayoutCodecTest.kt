/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleLayoutCodecTest.kt is part of Auxio.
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

package org.oxycblt.auxio.home.modules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeModuleLayoutCodecTest {
    @Test
    fun `default layout round trips`() {
        val decoded = HomeModuleLayoutCodec.decode(HomeModuleLayoutCodec.encode(HomeModuleLayoutCodec.DEFAULT))
        assertEquals(HomeModuleLayoutCodec.DEFAULT, decoded)
    }

    @Test
    fun `hidden modules and custom titles survive`() {
        val layout =
            HomeLayout(
                modules =
                    listOf(
                        HomeModuleConfig("a", HomeModuleType.DAILY, visible = false),
                        HomeModuleConfig(
                            "b",
                            HomeModuleType.RECENT_ADDED,
                            titleOverride = "我的 series \"特别\"",
                            maxItems = 20,
                        ),
                    ),
            )
        assertEquals(layout, HomeModuleLayoutCodec.decode(HomeModuleLayoutCodec.encode(layout)))
    }

    @Test
    fun `unknown version is rejected`() {
        val text = HomeModuleLayoutCodec.encode(HomeModuleLayoutCodec.DEFAULT).replace("\"v\":\"2\"", "\"v\":\"99\"")
        assertNull(HomeModuleLayoutCodec.decode(text))
    }

    @Test
    fun `v1 records migrate to v2 with empty params`() {
        val v1 =
            """
            {"t":"h","v":"1"}
            {"t":"m","i":"a","y":"daily","n":"","s":"1","c":"10","p":"carousel"}
            """.trimIndent()
        val decoded = HomeModuleLayoutCodec.decode(v1)
        assertEquals(HomeLayout.CURRENT_VERSION, decoded?.version)
        assertEquals(HomeModuleParams.NONE, decoded?.modules?.first()?.params)
    }

    @Test
    fun `params and grid presentation survive a round trip`() {
        val layout =
            HomeLayout(
                modules =
                    listOf(
                        HomeModuleConfig(
                            "c1",
                            HomeModuleType.CIRCLE,
                            visible = true,
                            maxItems = 12,
                            presentation = ModulePresentation.GRID,
                            params = HomeModuleParams("Love Fatal"),
                        )
                    ),
            )
        assertEquals(layout, HomeModuleLayoutCodec.decode(HomeModuleLayoutCodec.encode(layout)))
    }

    @Test
    fun `duplicate ids are rejected`() {
        val layout =
            HomeLayout(
                modules =
                    listOf(
                        HomeModuleConfig("same", HomeModuleType.DAILY),
                        HomeModuleConfig("same", HomeModuleType.RECENT_ADDED),
                    ),
            )
        assertNull(HomeModuleLayoutCodec.decode(HomeModuleLayoutCodec.encode(layout)))
    }

    @Test
    fun `illegal max item counts are rejected`() {
        val layout =
            HomeLayout(modules = listOf(HomeModuleConfig("a", HomeModuleType.DAILY, maxItems = 0)))
        assertNull(HomeModuleLayoutCodec.decode(HomeModuleLayoutCodec.encode(layout)))
    }

    @Test
    fun `a layout with no visible module is rejected`() {
        val layout =
            HomeLayout(
                modules = listOf(HomeModuleConfig("a", HomeModuleType.DAILY, visible = false))
            )
        assertNull(HomeModuleLayoutCodec.decode(HomeModuleLayoutCodec.encode(layout)))
    }

    @Test
    fun `garbage never crashes`() {
        assertNull(HomeModuleLayoutCodec.decode("{not json"))
        assertNull(HomeModuleLayoutCodec.decode(""))
    }

    @Test
    fun `default modules keep the previous section counts`() {
        val counts = HomeModuleLayoutCodec.DEFAULT.modules.map { it.maxItems }
        assertEquals(listOf(10, 15, 15), counts)
        assertTrue(HomeModuleLayoutCodec.DEFAULT.modules.all { it.visible })
    }
}
