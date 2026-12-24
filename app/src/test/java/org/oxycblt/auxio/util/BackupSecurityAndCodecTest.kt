/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BackupSecurityAndCodecTest.kt is part of Auxio.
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
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.playback.lyrics.ai.LocalSubtitleStore
import org.oxycblt.auxio.stats.ListenStatsStore
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.WebDavCoverCache
import org.oxycblt.auxio.webdav.WebDavDiscOverrideManager
import org.oxycblt.auxio.webdav.doujin.LocalDoujinStore
import org.oxycblt.auxio.webdav.doujin.ManualOverrideStore

/**
 * 补充单测：凭据脱敏的全覆盖、恶意/损坏 ZIP 的恢复防护，以及本地附加数据的打包还原一致性。
 * 纯 JVM 环境（无 Robolectric），依赖真实 JDK ZIP 实现与内存 FakePrefs。
 */
class BackupSecurityAndCodecTest {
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

    private class Fixture(
        val sourceContext: Context,
        val targetContext: Context,
        val targetRoot: File,
        val sourcePrefs: FakePrefs,
        val targetPrefs: FakePrefs,
        val sourceOverrides: FakePrefs,
        val targetOverrides: FakePrefs,
        val sourceFiles: File,
        val sourceCache: File,
        val targetFiles: File,
        val targetCache: File,
    )

    @Before
    fun setUp() {
        mockkStatic(PreferenceManager::class)
    }

    @After
    fun tearDown() {
        unmockkStatic(PreferenceManager::class)
    }

    // --- 1. SECRET_KEY_PARTS 全覆盖与明文泄露防护 ---

    @Test
    fun `every secret key part is redacted under mixed case keys`() {
        val fixture = fixture()
        val secrets =
            linkedMapOf(
                "auxio_WebDAV_Password" to "P@ssw0rd-MixedCase",
                "AUXIO_SONG_TOKEN" to "t0ken-MixedCase",
                "auxio_Client_Secret" to "s3cret-MixedCase",
                "auxio_Cloud139_Write_Auth" to "write-auth-MixedCase",
                "AUXIO_CLOUD139_AUTH_UUID" to "auth-uuid-MixedCase",
                "auxio_TingWu_Cookie" to "cookie-MixedCase",
                "auxio_TRANSLATE_API_KEY" to "api-key-MixedCase",
            )
        fixture.sourcePrefs.map.putAll(secrets)
        fixture.sourcePrefs.map["auxio_display_name"] = "Public Name"

        val archive = export(fixture.sourceContext)
        val entries = zipEntries(archive)
        val decoded = entries.values.joinToString("\n") { it.toString(StandardCharsets.UTF_8) }
        val values = settingsValues(archive)

        for ((key, secret) in secrets) {
            assertEquals(listOf("R", null), values[key])
            assertFalse("Secret plaintext leaked in ZIP entry: $key", decoded.contains(secret))
            assertFalse(
                "Secret plaintext leaked in raw archive: $key",
                String(archive, StandardCharsets.UTF_8).contains(secret),
            )
        }
        assertEquals(listOf("S", "Public Name"), values["auxio_display_name"])
    }

    @Test
    fun `real production credential keys never leave the device in any archive entry`() {
        val fixture = fixture()
        val realSecrets =
            linkedMapOf(
                "auxio_webdav_password" to "dav-pass-9999",
                "auxio_quark_cookie" to "quark-cookie-8888",
                "auxio_cloud139_access_token" to "cloud139-token-7777",
                "auxio_subtitle_translate_api_key" to "translate-api-key-6666",
                "auxio_tingwu_cookie_json" to "tingwu-cookie-5555",
                "auxio_cloud139_write_auth" to "cloud139-write-auth-4444",
                "auxio_cloud139_auth_uuid" to "cloud139-auth-uuid-3333",
            )
        fixture.sourcePrefs.map.putAll(realSecrets)
        fixture.sourcePrefs.map["auxio_webdav_server_url"] = "https://dav.example.com/dav"
        fixture.sourcePrefs.map["auxio_subtitle_translate_enabled"] = true

        val archive = export(fixture.sourceContext)
        val decoded =
            zipEntries(archive).values.joinToString("\n") {
                it.toString(StandardCharsets.UTF_8)
            }
        val manifest = requireNotNull(Backup.peek(ByteArrayInputStream(archive)))
        val values = settingsValues(archive)

        for ((key, secret) in realSecrets) {
            assertEquals(listOf("R", null), values[key])
            assertFalse("Secret leaked in ZIP: $key", decoded.contains(secret))
            assertFalse("Secret leaked in manifest: $key", manifest.contains(secret))
        }
        assertEquals(listOf("S", "https://dav.example.com/dav"), values["auxio_webdav_server_url"])
        assertEquals(listOf("B", true), values["auxio_subtitle_translate_enabled"])
    }

    @Test
    fun `uppercase secret keys with non string values are still redacted and not imported`() {
        val fixture = fixture()
        val secrets =
            linkedMapOf<String, Any>(
                "AUXIO_PASSWORD_INT" to 12345678,
                "AUXIO_TOKEN_FLAG" to true,
                "AUXIO_SECRET_SET" to setOf("s3cr3t-A", "s3cr3t-B"),
                "AUXIO_WRITE_AUTH_LONG" to 9876543210L,
                "AUXIO_AUTH_UUID_FLOAT" to 3.14159f,
                "AUXIO_COOKIE_BOOLEAN" to false,
                "AUXIO_API_KEY_STRING" to "UPPER-API-KEY-VALUE",
            )
        fixture.sourcePrefs.map.putAll(secrets)

        val archive = export(fixture.sourceContext)
        val settingsText =
            zipEntries(archive).getValue("settings.json").toString(StandardCharsets.UTF_8)
        val values = settingsValues(archive)

        for (key in secrets.keys) {
            assertEquals(listOf("R", null), values[key])
        }
        for (leak in listOf("12345678", "s3cr3t-A", "s3cr3t-B", "9876543210", "UPPER-API-KEY-VALUE")) {
            assertFalse("Non-string secret leaked: $leak", settingsText.contains(leak))
        }

        val result = Backup.restore(fixture.targetContext, ByteArrayInputStream(archive))
        assertNotNull(result)
        for (key in secrets.keys) {
            assertFalse(fixture.targetPrefs.map.containsKey(key))
        }
    }

    @Test
    fun `tampered backup cannot inject secret credential keys on restore`() {
        val fixture = fixture()
        val tamperedSettings =
            """{"format":2,"values":{
                "auxio_webdav_password":["S","injected-pass"],
                "auxio_quark_cookie":["S","injected-cookie"],
                "auxio_cloud139_access_token":["S","injected-token"],
                "auxio_subtitle_translate_api_key":["S","sk-injected"],
                "auxio_tingwu_cookie_json":["S","[{\"name\":\"t\"}]"],
                "auxio_smb_secret_extra":["B",true],
                "safe_pref_key":["S","allowed-value"]
            }}""".trimIndent().toByteArray(StandardCharsets.UTF_8)
        val tamperedZip = zipOf("settings.json" to tamperedSettings)

        val result = requireNotNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(tamperedZip)))
        assertEquals(1, result.settings)
        assertEquals("allowed-value", fixture.targetPrefs.map["safe_pref_key"])
        assertFalse(fixture.targetPrefs.map.containsKey("auxio_webdav_password"))
        assertFalse(fixture.targetPrefs.map.containsKey("auxio_quark_cookie"))
        assertFalse(fixture.targetPrefs.map.containsKey("auxio_cloud139_access_token"))
        assertFalse(fixture.targetPrefs.map.containsKey("auxio_subtitle_translate_api_key"))
        assertFalse(fixture.targetPrefs.map.containsKey("auxio_tingwu_cookie_json"))
        assertFalse(fixture.targetPrefs.map.containsKey("auxio_smb_secret_extra"))
    }

    // --- 2. 恶意 / 异常 ZIP 恢复防护 ---

    @Test
    fun `restore ignores zip slip traversal entries without writing outside target dirs`() {
        val fixture = fixture()
        val settings =
            """{"format":2,"values":{"sample_flag":["B",true]}}""".toByteArray(
                StandardCharsets.UTF_8
            )
        val malicious =
            zipOf(
                "../escaped.txt" to "escape".toByteArray(StandardCharsets.UTF_8),
                "../settings.json" to settings,
                "stats/../../escaped.ndjson" to "escape".toByteArray(StandardCharsets.UTF_8),
                "subtitles/../../escaped.srt" to "escape".toByteArray(StandardCharsets.UTF_8),
                "covers/../../escaped.jpg" to "escape".toByteArray(StandardCharsets.UTF_8),
                "settings.json" to settings,
            )

        val result = requireNotNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(malicious)))

        assertEquals(1, result.settings)
        assertEquals(0, result.shards)
        assertEquals(0, result.covers)
        assertEquals(true, fixture.targetPrefs.map["sample_flag"])
        assertNoFilesOutside(fixture.targetRoot)
    }

    @Test
    fun `restore skips unknown entries and malformed prefixed names`() {
        val fixture = fixture()
        val payload = "evil".toByteArray(StandardCharsets.UTF_8)
        val unknown =
            zipOf(
                "unknown.bin" to payload,
                "nested/settings.json" to payload,
                "settings.json.bak" to payload,
                "backup_info_extra.txt" to payload,
                "stats/events/../evil.ndjson" to payload,
                "stats/events/notes.txt" to payload,
                "subtitles/0123456789abcdef0123456789abcdef/../../evil.srt" to payload,
                "subtitles/0123456789abcdef0123456789abcdef/evil.txt" to payload,
                "covers/../evil.jpg" to payload,
                "covers/evil.txt" to payload,
            )

        val result = requireNotNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(unknown)))

        assertEquals(0, result.settings)
        assertEquals(0, result.shards)
        assertEquals(0, result.covers)
        assertEquals(0, result.discOverrides)
        assertTrue(fixture.targetPrefs.map.isEmpty())
        assertNoFilesOutside(fixture.targetRoot)
    }

    @Test
    fun `empty archive and empty stream restore safely as a no-op`() {
        val fixture = fixture()
        val emptyZip = zipOf()

        assertNull(Backup.peek(ByteArrayInputStream(emptyZip)))
        for (input in listOf(emptyZip, ByteArray(0))) {
            val result = requireNotNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(input)))
            assertEquals(0, result.settings)
            assertEquals(0, result.shards)
            assertEquals(0, result.covers)
            assertEquals(0, result.songs)
            assertFalse(result.needsWebDavPassword)
        }
        Backup.restoreLyricFrame(fixture.targetContext, ByteArrayInputStream(emptyZip))
        assertNoFilesOutside(fixture.targetRoot)
    }

    @Test
    fun `truncated byte streams fail safely without partial writes`() {
        val fixture = fixture()
        File(fixture.sourceFiles, LocalDoujinStore.FILE_NAME).writeBytes(
            "{\"id\":\"RJ1\"}\n".toByteArray(StandardCharsets.UTF_8)
        )
        val valid = export(fixture.sourceContext)

        // 截断在首个本地文件头内部：ZipInputStream 读到 EOF 会直接结束枚举，安全跳过
        val headerTruncated = valid.copyOfRange(0, 20)
        assertNull(Backup.peek(ByteArrayInputStream(headerTruncated)))
        val headerResult =
            Backup.restore(fixture.targetContext, ByteArrayInputStream(headerTruncated))
        assertTrue(
            headerResult == null ||
                (headerResult.settings == 0 &&
                    headerResult.shards == 0 &&
                    headerResult.covers == 0)
        )

        // 截断在单个条目的压缩数据中间
        val name = "settings.json"
        val oneEntry = zipOf(name to paddedSettings(4096).toByteArray(StandardCharsets.UTF_8))
        val dataTruncated = oneEntry.copyOfRange(0, 30 + name.length + 3)
        assertNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(dataTruncated)))

        assertTrue(fixture.targetPrefs.map.isEmpty())
        assertNoFilesOutside(fixture.targetRoot)
    }

    // --- 3. 本地附加数据的导出打包与恢复一致性 ---

    @Test
    fun `local dlsite and manual override files round trip byte for byte`() {
        val fixture = fixture()
        val dlsite =
            "{\"id\":\"RJ123456\",\"title\":\"中文 \\\"标题\\\"\\n第二行\"}\n{\"id\":\"RJ654321\"}\n"
                .toByteArray(StandardCharsets.UTF_8)
        val overrides = "{\"key\":\"album:song\",\"price\":1234}\n".toByteArray(StandardCharsets.UTF_8)
        File(fixture.sourceFiles, LocalDoujinStore.FILE_NAME).writeBytes(dlsite)
        File(fixture.sourceFiles, ManualOverrideStore.FILE_NAME).writeBytes(overrides)

        val archive = export(fixture.sourceContext)
        val entries = zipEntries(archive)
        assertContentEquals(dlsite, entries.getValue(LocalDoujinStore.FILE_NAME))
        assertContentEquals(overrides, entries.getValue(ManualOverrideStore.FILE_NAME))
        assertTrue(Backup.peek(ByteArrayInputStream(archive))!!.contains("DLsite 资料库: 已包含"))

        val result = Backup.restore(fixture.targetContext, ByteArrayInputStream(archive))
        assertNotNull(result)
        assertContentEquals(
            dlsite,
            File(fixture.targetFiles, LocalDoujinStore.FILE_NAME).readBytes(),
        )
        assertContentEquals(
            overrides,
            File(fixture.targetFiles, ManualOverrideStore.FILE_NAME).readBytes(),
        )
    }

    @Test
    fun `extra local json files and reviews round trip with lyric frame restore`() {
        val fixture = fixture()
        val names =
            listOf(
                "user_reviews.json",
                "work_collections.json",
                "audio_clips.json",
                "custom_metadata.json",
                "new_release_tracker.json",
                "pending_paid.ndjson",
                "series_roster_cache.json",
                "lyric_frames.json",
                "lyric_quotes.json",
            )
        val contents =
            names.associateWith { name -> "{\"file\":\"$name\",\"text\":\"歌词 / quotes\"}\n".toByteArray(StandardCharsets.UTF_8) }
        for ((name, bytes) in contents) {
            File(fixture.sourceFiles, name).writeBytes(bytes)
        }

        val archive = export(fixture.sourceContext)
        val entries = zipEntries(archive)
        for ((name, bytes) in contents) {
            val zipName = if (name == "user_reviews.json") "reviews.json" else name
            assertContentEquals(bytes, entries.getValue(zipName))
        }

        val result = Backup.restore(fixture.targetContext, ByteArrayInputStream(archive))
        assertNotNull(result)
        val lyricOnlyNames = setOf("lyric_frames.json", "lyric_quotes.json")
        for ((name, bytes) in contents) {
            if (name in lyricOnlyNames) continue
            assertContentEquals(bytes, File(fixture.targetFiles, name).readBytes())
        }

        // restoreLyricFrame 与整包恢复解耦，单独补回歌词图片框/引用配置
        val lyricOnly = fixture()
        Backup.restoreLyricFrame(lyricOnly.targetContext, ByteArrayInputStream(archive))
        assertContentEquals(
            contents.getValue("lyric_frames.json"),
            File(lyricOnly.targetFiles, "lyric_frames.json").readBytes(),
        )
        assertContentEquals(
            contents.getValue("lyric_quotes.json"),
            File(lyricOnly.targetFiles, "lyric_quotes.json").readBytes(),
        )
        assertFalse(File(lyricOnly.targetFiles, "user_reviews.json").exists())
    }

    @Test
    fun `subtitle files are packed and restored with strict key and filename validation`() {
        val fixture = fixture()
        val key = "a".repeat(32)
        val sourceSrt = "1\n00:00:01,000 --> 00:00:02,000\nJapanese\n".toByteArray(StandardCharsets.UTF_8)
        val translated = "1\n00:00:01,000 --> 00:00:02,000\n中文译文\n".toByteArray(StandardCharsets.UTF_8)
        val meta = "{\"offsetMs\":0}\n".toByteArray(StandardCharsets.UTF_8)
        val dir = File(fixture.sourceFiles, "${LocalSubtitleStore.DIR_NAME}/$key")
        assertTrue(dir.mkdirs())
        File(dir, "source.srt").writeBytes(sourceSrt)
        File(dir, "translated.zh.srt").writeBytes(translated)
        File(dir, "meta.json").writeBytes(meta)
        File(dir, "evil.txt").writeBytes("should not be packed".toByteArray(StandardCharsets.UTF_8))
        File(dir, "empty.srt").writeBytes(ByteArray(0))
        val badKeyDir = File(fixture.sourceFiles, "${LocalSubtitleStore.DIR_NAME}/${"Z".repeat(32)}")
        assertTrue(badKeyDir.mkdirs())
        File(badKeyDir, "source.srt").writeBytes("bad key".toByteArray(StandardCharsets.UTF_8))

        val archive = export(fixture.sourceContext)
        val entries = zipEntries(archive)
        val subtitleNames =
            entries.keys.filter { it.startsWith("subtitles/") }.toSet()
        assertEquals(
            setOf(
                "subtitles/$key/source.srt",
                "subtitles/$key/translated.zh.srt",
                "subtitles/$key/meta.json",
            ),
            subtitleNames,
        )

        assertNotNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(archive)))
        val targetDir = File(fixture.targetFiles, "${LocalSubtitleStore.DIR_NAME}/$key")
        assertContentEquals(sourceSrt, File(targetDir, "source.srt").readBytes())
        assertContentEquals(translated, File(targetDir, "translated.zh.srt").readBytes())
        assertContentEquals(meta, File(targetDir, "meta.json").readBytes())
        assertFalse(File(targetDir, "evil.txt").exists())
        assertFalse(File(targetDir, "empty.srt").exists())
        assertFalse(File(fixture.targetFiles, "${LocalSubtitleStore.DIR_NAME}/${"Z".repeat(32)}").exists())
    }

    @Test
    fun `library and external lyrics entries survive export and restore`() {
        val fixture = fixture()
        val serverUrl = "http://192.168.1.5:5244/dav"
        fixture.sourcePrefs.map["auxio_webdav_server_url"] = serverUrl
        fixture.targetPrefs.map["auxio_webdav_server_url"] = serverUrl
        val library =
            ("{\"t\":\"s\",\"url\":\"$serverUrl/music/a.flac\"," +
                "\"coverUrl\":\"$serverUrl/music/cover.jpg\",\"lyrics\":\"[00:01.00] body\"}\n" +
                "{\"t\":\"a\",\"url\":\"$serverUrl/music\"}\n")
                .toByteArray(StandardCharsets.UTF_8)
        val lyrics = "{\"song\":\"abc\",\"lyrics\":\"external lyrics\"}\n".toByteArray(StandardCharsets.UTF_8)
        File(fixture.sourceFiles, "webdav_library.json").writeBytes(library)
        File(fixture.sourceFiles, "webdav_lyrics.ndjson").writeBytes(lyrics)

        val archive = export(fixture.sourceContext)
        val entries = zipEntries(archive)
        assertContentEquals(library, entries.getValue("library.json"))
        assertContentEquals(lyrics, entries.getValue("lyrics.ndjson"))

        val result = requireNotNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(archive)))
        assertEquals(1, result.songs)
        assertContentEquals(library, File(fixture.targetFiles, "webdav_library.json").readBytes())
        assertContentEquals(lyrics, File(fixture.targetFiles, "webdav_lyrics.ndjson").readBytes())
        assertFalse(File(fixture.targetFiles, "webdav_library.json.restore").exists())
        assertFalse(File(fixture.targetFiles, "webdav_lyrics.ndjson.restore").exists())
    }

    @Test
    fun `covers are opt in and only valid names are restored`() {
        val fixture = fixture()
        val coverName = "0123456789abcdef0123456789abcdef.jpg"
        val coverBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
        val coverDir = WebDavCoverCache.coverDir(fixture.sourceContext)
        File(coverDir, coverName).writeBytes(coverBytes)
        File(coverDir, "evil.txt").writeBytes("not a cover".toByteArray(StandardCharsets.UTF_8))

        val withoutCovers = zipEntries(export(fixture.sourceContext, includeCovers = false))
        assertFalse(withoutCovers.keys.any { it.startsWith("covers/") })

        val withCovers = zipEntries(export(fixture.sourceContext, includeCovers = true))
        assertContentEquals(coverBytes, withCovers.getValue("covers/$coverName"))
        assertTrue(withCovers.containsKey("covers/evil.txt"))

        val result =
            requireNotNull(
                Backup.restore(
                    fixture.targetContext,
                    ByteArrayInputStream(export(fixture.sourceContext, includeCovers = true)),
                )
            )
        assertEquals(1, result.covers)
        val targetCoverDir = WebDavCoverCache.coverDir(fixture.targetContext)
        assertContentEquals(coverBytes, File(targetCoverDir, coverName).readBytes())
        assertFalse(File(targetCoverDir, "evil.txt").exists())
    }

    @Test
    fun `listen stats shards round trip and non ndjson files are ignored`() {
        val fixture = fixture()
        val events =
            "{\"t\":\"e\",\"ts\":1700000000000}\n".toByteArray(StandardCharsets.UTF_8)
        val time = "{\"t\":\"t\",\"ms\":3600000}\n".toByteArray(StandardCharsets.UTF_8)
        val eventsDir =
            File(fixture.sourceFiles, "${ListenStatsStore.STATS_DIR}/${ListenStatsStore.EVENTS_DIR}")
        val timeDir =
            File(fixture.sourceFiles, "${ListenStatsStore.STATS_DIR}/${ListenStatsStore.TIME_DIR}")
        assertTrue(eventsDir.mkdirs())
        assertTrue(timeDir.mkdirs())
        File(eventsDir, "2026-01-02.ndjson").writeBytes(events)
        File(timeDir, "2026-01-02.ndjson").writeBytes(time)
        File(eventsDir, "notes.txt").writeBytes("ignored".toByteArray(StandardCharsets.UTF_8))

        val archive = export(fixture.sourceContext)
        val entries = zipEntries(archive)
        assertContentEquals(events, entries.getValue("stats/events/2026-01-02.ndjson"))
        assertContentEquals(time, entries.getValue("stats/time/2026-01-02.ndjson"))
        assertFalse(entries.containsKey("stats/events/notes.txt"))

        val result = requireNotNull(Backup.restore(fixture.targetContext, ByteArrayInputStream(archive)))
        assertEquals(2, result.shards)
        assertContentEquals(
            events,
            File(fixture.targetFiles, "stats/events/2026-01-02.ndjson").readBytes(),
        )
        assertContentEquals(
            time,
            File(fixture.targetFiles, "stats/time/2026-01-02.ndjson").readBytes(),
        )
        assertFalse(File(fixture.targetFiles, "stats/events/notes.txt").exists())
    }

    // --- 测试夹具 ---

    private fun fixture(): Fixture {
        val root = temp.newFolder()
        val sourceFiles = File(root, "source/files").apply { mkdirs() }
        val sourceCache = File(root, "source/cache").apply { mkdirs() }
        val targetRoot = File(root, "target").apply { mkdirs() }
        val targetFiles = File(targetRoot, "files").apply { mkdirs() }
        val targetCache = File(targetRoot, "cache").apply { mkdirs() }
        val sourcePrefs = FakePrefs()
        val targetPrefs = FakePrefs()
        val sourceOverrides = FakePrefs()
        val targetOverrides = FakePrefs()
        val sourceContext = context(sourceFiles, sourceCache, sourceOverrides)
        val targetContext = context(targetFiles, targetCache, targetOverrides)
        every { PreferenceManager.getDefaultSharedPreferences(sourceContext) } returns sourcePrefs
        every { PreferenceManager.getDefaultSharedPreferences(targetContext) } returns targetPrefs
        return Fixture(
            sourceContext,
            targetContext,
            targetRoot,
            sourcePrefs,
            targetPrefs,
            sourceOverrides,
            targetOverrides,
            sourceFiles,
            sourceCache,
            targetFiles,
            targetCache,
        )
    }

    private fun context(
        filesDir: File,
        cacheDir: File,
        overrides: FakePrefs,
    ): Context =
        mockk<Context>(relaxed = true).also {
            every { it.filesDir } returns filesDir
            every { it.cacheDir } returns cacheDir
            every { it.getSharedPreferences(WebDavDiscOverrideManager.PREFS_NAME, any()) } returns
                overrides
        }

    private fun export(context: Context, includeCovers: Boolean = false): ByteArray {
        val output = ByteArrayOutputStream()
        assertTrue(Backup.export(context, output, includeCovers))
        return output.toByteArray()
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun zipEntries(archive: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                result[entry.name] = zip.readBytes()
            }
        }
        return result
    }

    private fun settingsValues(archive: ByteArray): Map<*, *> {
        val text = zipEntries(archive).getValue("settings.json").toString(StandardCharsets.UTF_8)
        return NdJson.parseObject(text)["values"] as Map<*, *>
    }

    private fun paddedSettings(padding: Int): String =
        "{\"format\":2,\"values\":{\"sample_padding\":[\"S\",\"" +
            "x".repeat(padding) +
            "\"]}}"

    private fun assertContentEquals(expected: ByteArray, actual: ByteArray) {
        assertTrue(
            "Expected ${expected.size} bytes but got ${actual.size}",
            expected.contentEquals(actual),
        )
    }

    private fun assertNoFilesOutside(targetRoot: File) {
        val entries = targetRoot.listFiles()?.toList().orEmpty()
        assertEquals(setOf("files", "cache"), entries.map { it.name }.toSet())
        assertTrue(File(targetRoot, "files").listFiles().isNullOrEmpty())
        assertTrue(File(targetRoot, "cache").listFiles().isNullOrEmpty())
    }
}
