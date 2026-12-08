/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BackupSettingsTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.util

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.home.modules.HomeLayout
import org.oxycblt.auxio.home.modules.HomeModuleConfig
import org.oxycblt.auxio.home.modules.HomeModuleLayoutCodec
import org.oxycblt.auxio.home.modules.HomeModuleParams
import org.oxycblt.auxio.home.modules.HomeModuleType
import org.oxycblt.auxio.home.modules.ModulePresentation
import org.oxycblt.auxio.playback.PlaybackBottomAction
import org.oxycblt.auxio.playback.PlaybackBottomActionCodec
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.WebDavDiscOverrideManager

class BackupSettingsTest {
    @get:Rule val temp = TemporaryFolder()

    private class FakePrefs(initial: Map<String, Any?> = emptyMap()) :
        SharedPreferences by mockk(relaxed = true) {
        val map = linkedMapOf<String, Any?>().apply { putAll(initial) }

        init {
            every { all } answers { map.toMap() }
            every { getString(any(), any()) } answers { map[arg(0)] as? String ?: arg<String?>(1) }
            every { edit() } answers
                {
                    val self = this@FakePrefs
                    mockk<SharedPreferences.Editor>(relaxed = true).also { editor ->
                        every { editor.putBoolean(any(), any()) } answers
                            {
                                self.map[arg(0)] = arg<Boolean>(1)
                                editor
                            }
                        every { editor.putInt(any(), any()) } answers
                            {
                                self.map[arg(0)] = arg<Int>(1)
                                editor
                            }
                        every { editor.putLong(any(), any()) } answers
                            {
                                self.map[arg(0)] = arg<Long>(1)
                                editor
                            }
                        every { editor.putFloat(any(), any()) } answers
                            {
                                self.map[arg(0)] = arg<Float>(1)
                                editor
                            }
                        every { editor.putString(any(), any()) } answers
                            {
                                self.map[arg(0)] = arg<String?>(1)
                                editor
                            }
                        every { editor.putStringSet(any(), any()) } answers
                            {
                                self.map[arg(0)] = arg<Set<String>>(1).toSet()
                                editor
                            }
                        every { editor.apply() } answers { Unit }
                    }
                }
        }
    }

    private data class Fixture(
        val sourceContext: Context,
        val targetContext: Context,
        val sourcePrefs: FakePrefs,
        val targetPrefs: FakePrefs,
        val sourceOverrides: FakePrefs,
        val targetOverrides: FakePrefs,
    )

    @Before
    fun setUp() {
        mockkStatic(PreferenceManager::class)
    }

    @After
    fun tearDown() {
        unmockkStatic(PreferenceManager::class)
    }

    @Test
    fun `P0_2 modules and typed settings survive export and restore`() {
        val fixture = fixture()
        val layout =
            HomeLayout(
                modules =
                    listOf(
                        HomeModuleConfig("top", HomeModuleType.TOP_RATED, maxItems = 12),
                        HomeModuleConfig(
                            "unplayed",
                            HomeModuleType.UNPLAYED,
                            presentation = ModulePresentation.GRID,
                        ),
                        HomeModuleConfig(
                            "circle",
                            HomeModuleType.CIRCLE,
                            titleOverride = "我的 circle \"特别\"",
                            presentation = ModulePresentation.GRID,
                            params = HomeModuleParams("Love Fatal"),
                        ),
                        HomeModuleConfig("cv", HomeModuleType.CV, params = HomeModuleParams("三橋渡")),
                        HomeModuleConfig(
                            "series",
                            HomeModuleType.SERIES,
                            maxItems = 20,
                            presentation = ModulePresentation.GRID,
                            params = HomeModuleParams("系列 / 特别篇"),
                        ),
                    )
            )
        val encoded = HomeModuleLayoutCodec.encode(layout)
        fixture.sourcePrefs.map.apply {
            put("auxio_home_modules", encoded)
            put("auxio_album_grid_span", 4)
            put(
                "auxio_playback_bottom_actions",
                PlaybackBottomActionCodec.encode(
                    listOf(PlaybackBottomAction.QUEUE, PlaybackBottomAction.REPEAT)
                ),
            )
            put("sample_boolean", true)
            put("sample_long", 1234567890123L)
            put("sample_float", 0.75f)
            put("sample_string_set", setOf("one", "two"))
            put("auxio_webdav_server_url", "http://192.168.1.5:5244/dav")
        }
        fixture.sourceOverrides.map["album:song"] = 2

        val archive = export(fixture.sourceContext)
        val result = Backup.restore(fixture.targetContext, ByteArrayInputStream(archive))

        assertNotNull(result)
        assertEquals(encoded, fixture.targetPrefs.map["auxio_home_modules"])
        assertEquals(
            layout,
            HomeModuleLayoutCodec.decode(fixture.targetPrefs.map["auxio_home_modules"] as String),
        )
        assertEquals(4, fixture.targetPrefs.map["auxio_album_grid_span"])
        assertEquals(
            PlaybackBottomActionCodec.encode(
                listOf(PlaybackBottomAction.QUEUE, PlaybackBottomAction.REPEAT)
            ),
            fixture.targetPrefs.map["auxio_playback_bottom_actions"],
        )
        assertEquals(true, fixture.targetPrefs.map["sample_boolean"])
        assertEquals(1234567890123L, fixture.targetPrefs.map["sample_long"])
        assertEquals(0.75f, fixture.targetPrefs.map["sample_float"])
        assertEquals(setOf("one", "two"), fixture.targetPrefs.map["sample_string_set"])
        assertEquals(
            "http://192.168.1.5:5244/dav",
            fixture.targetPrefs.map["auxio_webdav_server_url"],
        )
        assertEquals(2, fixture.targetOverrides.map["album:song"])
    }

    @Test
    fun `secrets are redacted and device-local revision stays on the target`() {
        val fixture = fixture()
        fixture.sourcePrefs.map.apply {
            put("auxio_webdav_password", "source-password")
            put("auxio_webdav_token", "source-token")
            put("auxio_client_secret", "source-secret")
            put("auxio_cloud139_write_auth", "source-cookie")
            put("auxio_cloud139_auth_uuid", "source-uuid")
            put("auxio_library_revision", 11)
            put("sample_setting", "source-value")
        }
        fixture.targetPrefs.map.apply {
            put("auxio_webdav_password", "target-password")
            put("auxio_webdav_token", "target-token")
            put("auxio_client_secret", "target-secret")
            put("auxio_cloud139_write_auth", "target-cookie")
            put("auxio_cloud139_auth_uuid", "target-uuid")
            put("auxio_library_revision", 22)
        }

        val archive = export(fixture.sourceContext)
        val values = settingsValues(archive)

        assertEquals(listOf("R", null), values["auxio_webdav_password"])
        assertEquals(listOf("R", null), values["auxio_webdav_token"])
        assertEquals(listOf("R", null), values["auxio_client_secret"])
        assertEquals(listOf("R", null), values["auxio_cloud139_write_auth"])
        assertEquals(listOf("R", null), values["auxio_cloud139_auth_uuid"])
        assertFalse(values.containsKey("auxio_library_revision"))

        Backup.restore(fixture.targetContext, ByteArrayInputStream(archive))

        assertEquals("source-value", fixture.targetPrefs.map["sample_setting"])
        assertEquals("target-password", fixture.targetPrefs.map["auxio_webdav_password"])
        assertEquals("target-token", fixture.targetPrefs.map["auxio_webdav_token"])
        assertEquals("target-secret", fixture.targetPrefs.map["auxio_client_secret"])
        assertEquals("target-cookie", fixture.targetPrefs.map["auxio_cloud139_write_auth"])
        assertEquals("target-uuid", fixture.targetPrefs.map["auxio_cloud139_auth_uuid"])
        assertEquals(22, fixture.targetPrefs.map["auxio_library_revision"])
    }

    private fun fixture(): Fixture {
        val sourcePrefs = FakePrefs()
        val targetPrefs = FakePrefs()
        val sourceOverrides = FakePrefs()
        val targetOverrides = FakePrefs()
        val sourceContext = context(temp.newFolder("source"), sourcePrefs, sourceOverrides)
        val targetContext = context(temp.newFolder("target"), targetPrefs, targetOverrides)
        every { PreferenceManager.getDefaultSharedPreferences(sourceContext) } returns sourcePrefs
        every { PreferenceManager.getDefaultSharedPreferences(targetContext) } returns targetPrefs
        return Fixture(
            sourceContext,
            targetContext,
            sourcePrefs,
            targetPrefs,
            sourceOverrides,
            targetOverrides,
        )
    }

    private fun context(filesDir: File, prefs: FakePrefs, overrides: FakePrefs): Context =
        mockk<Context>(relaxed = true).also {
            every { it.filesDir } returns filesDir
            every { it.getSharedPreferences(WebDavDiscOverrideManager.PREFS_NAME, any()) } returns
                overrides
        }

    private fun export(context: Context): ByteArray {
        val output = ByteArrayOutputStream()
        assertTrue(Backup.export(context, output, includeCovers = false))
        return output.toByteArray()
    }

    private fun settingsValues(archive: ByteArray): Map<*, *> {
        val text =
            ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
                var entry = zip.nextEntry
                var found: String? = null
                while (entry != null) {
                    if (entry.name == "settings.json") {
                        found = zip.readBytes().toString(StandardCharsets.UTF_8)
                        break
                    }
                    entry = zip.nextEntry
                }
                checkNotNull(found)
            }
        return NdJson.parseObject(text)["values"] as Map<*, *>
    }
}
