/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LocalStoresBatch1Test.kt is part of Auxio.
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

package org.oxycblt.auxio.playback

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Comparator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.detail.CustomTagStore
import org.oxycblt.auxio.playback.lyrics.LyricQuoteStore
import org.oxycblt.auxio.playback.lyrics.SavedLyricQuote
import org.oxycblt.auxio.webdav.NdJson

/**
 * Pure JVM compatibility tests for the first batch of local persisted stores migrated onto
 * [NdJson]. The exact encoded strings pin down the on-disk schema so old files keep
 * decoding and new files stay readable by the previous format.
 */
class LocalStoresBatch1Test {
    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        for (dir in tempDirs) {
            Files.walk(dir.toPath()).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
        tempDirs.clear()
    }

    private fun newTempDir(): File =
        Files.createTempDirectory("local-stores-batch1").toFile().also { tempDirs.add(it) }

    private fun contextWithFiles(dir: File): Context = mockk { every { filesDir } returns dir }

    private class InMemoryPrefs(initial: Map<String, String> = emptyMap()) {
        val data = linkedMapOf<String, Any?>().apply { putAll(initial) }
        val editor: SharedPreferences.Editor = mockk(relaxed = true)
        val prefs: SharedPreferences = mockk()

        init {
            every { editor.putString(any(), any()) } answers {
                data[arg(0)] = arg<String?>(1)
                editor
            }
            every { prefs.all } answers { data.toMap() }
            every { prefs.getString(any(), any()) } answers {
                data[arg(0)] as? String ?: arg<String?>(1)
            }
            every { prefs.edit() } returns editor
        }

        fun context(): Context =
            mockk {
                every { getSharedPreferences(BookmarkStore.PREFS_NAME, Context.MODE_PRIVATE) } returns
                    prefs
            }
    }

    // --- BookmarkStore ---

    @Test
    fun `bookmark codec round trips special characters and extreme longs`() {
        val bookmarks =
            listOf(
                BookmarkStore.Bookmark(
                    id = "id-1",
                    songUid = "s:中文\"曲\\线\n第二行",
                    positionMs = 0L,
                    note = "告白\t\"开始\"\r从这里",
                    createdAt = Long.MAX_VALUE,
                ),
                BookmarkStore.Bookmark(
                    id = "id-2",
                    songUid = "s:track-2",
                    positionMs = 123L,
                    note = "",
                    createdAt = 1_700_000_000_000L,
                ),
            )

        val encoded = BookmarkStore.encodeBookmarks(bookmarks)

        assertEquals(
            "[{\"id\":\"id-1\",\"song\":\"s:中文\\\"曲\\\\线\\n第二行\",\"pos\":0," +
                "\"note\":\"告白\\t\\\"开始\\\"\\r从这里\",\"at\":9223372036854775807}," +
                "{\"id\":\"id-2\",\"song\":\"s:track-2\",\"pos\":123,\"note\":\"\",\"at\":1700000000000}]",
            encoded,
        )
        assertEquals(bookmarks, BookmarkStore.decodeBookmarks(encoded))

        @Suppress("UNCHECKED_CAST")
        val parsed = NdJson.parseTyped(encoded) as List<Map<String, Any?>>
        assertEquals(
            setOf(
                BookmarkStore.KEY_ID,
                BookmarkStore.KEY_SONG,
                BookmarkStore.KEY_POSITION,
                BookmarkStore.KEY_NOTE,
                BookmarkStore.KEY_CREATED,
            ),
            parsed[0].keys,
        )
        assertEquals(0L, (parsed[0][BookmarkStore.KEY_POSITION] as? Number)?.toLong())
        assertEquals(Long.MAX_VALUE, (parsed[0][BookmarkStore.KEY_CREATED] as? Number)?.toLong())
    }

    @Test
    fun `bookmark decode tolerates corrupt json non array roots and incomplete entries`() {
        assertTrue(BookmarkStore.decodeBookmarks("{not json").isEmpty())
        assertTrue(BookmarkStore.decodeBookmarks("{\"id\":\"x\"}").isEmpty())
        assertTrue(BookmarkStore.decodeBookmarks("[]").isEmpty())

        val decoded =
            BookmarkStore.decodeBookmarks(
                "[123,null,\"str\"," +
                    "{\"id\":\"\",\"song\":\"s:1\",\"pos\":1}," +
                    "{\"id\":\"i1\",\"song\":\"\",\"pos\":1}," +
                    "{\"id\":\"i2\",\"song\":\"s:2\",\"pos\":1.5e3,\"at\":1.7e12}," +
                    "{\"id\":\"i3\",\"song\":\"s:3\",\"pos\":\"42\",\"note\":\"保留\"}]"
            )
        assertEquals(2, decoded.size)
        assertEquals(
            BookmarkStore.Bookmark("i2", "s:2", 1500L, "", 1_700_000_000_000L),
            decoded[0],
        )
        assertEquals(BookmarkStore.Bookmark("i3", "s:3", 42L, "保留", 0L), decoded[1])
    }

    @Test
    fun `bookmark store add remove restore and index updates on in memory prefs`() {
        val legacy =
            BookmarkStore.Bookmark("legacy-1", "s:old", 555L, "旧书签", 100L)
        val prefs =
            InMemoryPrefs(mapOf("a:legacy" to BookmarkStore.encodeBookmarks(listOf(legacy))))
        val store = BookmarkStore(prefs.context())

        assertEquals(mapOf("a:legacy" to 1), store.countMap.value)
        assertEquals(listOf(legacy), store.songBookmarksMap.value["s:old"])

        val added = store.add("a:work", "s:1", -10L, "  告白  ")
        assertEquals(0L, added.positionMs)
        assertEquals("告白", added.note)
        assertNotNull(added.id)
        assertEquals(listOf(added), store.bookmarksOf("a:work"))
        assertEquals(1, store.countMap.value["a:work"])
        assertEquals(listOf(added), store.songBookmarksMap.value["s:1"])
        assertEquals(
            BookmarkStore.decodeBookmarks(prefs.data["a:work"] as String),
            store.bookmarksOf("a:work"),
        )

        // Restoring the same id must not create a duplicate.
        store.restore("a:work", added)
        assertEquals(1, store.bookmarksOf("a:work").size)
        assertEquals(1, store.countMap.value["a:work"])

        val older =
            BookmarkStore.Bookmark("older", "s:2", 0L, "更早", added.createdAt - 1_000L)
        store.restore("a:work", older)
        assertEquals(listOf(older, added), store.bookmarksOf("a:work"))
        assertEquals(2, store.countMap.value["a:work"])
        assertEquals(listOf(older), store.songBookmarksMap.value["s:2"])

        store.remove("a:work", older.id)
        assertEquals(listOf(added), store.bookmarksOf("a:work"))
        assertEquals(1, store.countMap.value["a:work"])
        assertFalse(store.songBookmarksMap.value.containsKey("s:2"))
        assertEquals(1, store.countMap.value["a:legacy"])

        store.remove("a:work", added.id)
        assertTrue(store.bookmarksOf("a:work").isEmpty())
        assertFalse(store.countMap.value.containsKey("a:work"))
        assertFalse(store.songBookmarksMap.value.containsKey("s:1"))
    }

    @Test
    fun `bookmark store caps one work at five hundred entries`() {
        val prefs = InMemoryPrefs()
        val store = BookmarkStore(prefs.context())

        repeat(505) { index -> store.add("a:cap", "s:track", index.toLong(), "note-$index") }

        val stored = store.bookmarksOf("a:cap")
        assertEquals(BookmarkStore.MAX_BOOKMARKS, stored.size)
        assertEquals(500, store.countMap.value["a:cap"])
        assertEquals("note-5", stored.first().note)
        assertEquals("note-504", stored.last().note)
        assertEquals(500, BookmarkStore.decodeBookmarks(prefs.data["a:cap"] as String).size)
        assertEquals(500, store.songBookmarksMap.value.getValue("s:track").size)
    }

    // --- CustomTagStore ---

    @Test
    fun `tag codec round trips cleans whitespace and drops non list values`() {
        val map =
            linkedMapOf(
                "s:uid" to listOf("中文标签", "\"引号\"", "反斜杠\\路径", "第一行\n第二行"),
                "a:uid" to listOf("tag3"),
            )
        val encoded = CustomTagStore.encodeTags(map)

        assertEquals(
            "{\"s:uid\":[\"中文标签\",\"\\\"引号\\\"\",\"反斜杠\\\\路径\",\"第一行\\n第二行\"]," +
                "\"a:uid\":[\"tag3\"]}",
            encoded,
        )
        assertEquals(map, CustomTagStore.decodeTags(encoded))

        val dirty =
            """{"s:a":[" 标签 ","标签","","  ","  另一个 "],"a:b":123,"a:c":null}"""
        assertEquals(
            mapOf("s:a" to listOf("标签", "另一个")),
            CustomTagStore.decodeTags(dirty),
        )
        assertNull(CustomTagStore.decodeTags("{broken"))
        assertNull(CustomTagStore.decodeTags("[]"))
        assertEquals(emptyMap<String, List<String>>(), CustomTagStore.decodeTags("{}"))
    }

    @Test
    fun `parse input splits every supported separator`() {
        assertEquals(
            listOf("中文", "英文", "日语", "韩语", "法语", "西语", "德语", "俄语"),
            CustomTagStore.parseInput(
                "中文,英文，日语、韩语;法语；西语\n德语\r俄语, 中文 ,   "
            ),
        )
    }

    @Test
    fun `custom tag store persists to disk restores in a new instance and clears override`() =
        runBlocking {
            val dir = newTempDir()
            val first = CustomTagStore(contextWithFiles(dir))
            first.setTags("s:uid", listOf(" 恋爱 ", "恋爱", "  ", "推理"))

            val file = File(dir, "custom_tags.json")
            assertTrue(file.exists())
            assertEquals("{\"s:uid\":[\"恋爱\",\"推理\"]}", file.readText(StandardCharsets.UTF_8))

            // A fresh store's init launches on its own scope; a suspend call goes through the same
            // mutex and therefore waits for the initial disk load to finish.
            val second = CustomTagStore(contextWithFiles(dir))
            second.clearOverride("s:missing")
            assertEquals(listOf("恋爱", "推理"), second.peekOverride("s:uid"))
            assertEquals(listOf("恋爱", "推理"), second.tags.value["s:uid"])

            second.setTags("a:album", listOf("标签\"引号", "标签\\斜杠"))
            val saved = CustomTagStore.decodeTags(file.readText(StandardCharsets.UTF_8))
            assertEquals(listOf("标签\"引号", "标签\\斜杠"), saved?.get("a:album"))
            assertEquals(listOf("恋爱", "推理"), saved?.get("s:uid"))

            second.clearOverride("s:uid")
            assertNull(second.peekOverride("s:uid"))
            assertFalse(second.tags.value.containsKey("s:uid"))
            assertEquals(
                mapOf("a:album" to listOf("标签\"引号", "标签\\斜杠")),
                CustomTagStore.decodeTags(file.readText(StandardCharsets.UTF_8)),
            )

            second.clearOverride("a:album")
            assertEquals("{}", file.readText(StandardCharsets.UTF_8))
        }

    // --- LyricQuoteStore ---

    @Test
    fun `quote codec round trips multiline lyrics and filters required fields`() {
        val quotes =
            listOf(
                SavedLyricQuote(
                    songUid = "s:uid",
                    albumUid = "a:uid",
                    songTitle = "歌\"名",
                    speakerName = "旁白\\甲",
                    timeMs = 0L,
                    text = "第一行\n\"第二行\"\\结束",
                    savedAtMs = Long.MAX_VALUE,
                ),
                SavedLyricQuote(
                    songUid = "s:uid",
                    albumUid = "a:uid",
                    songTitle = "歌名",
                    speakerName = "乙",
                    timeMs = 42_000L,
                    text = "中文台词",
                    savedAtMs = 1_700_000_000_000L,
                ),
            )
        val encoded = LyricQuoteStore.encodeQuotes(quotes)

        assertEquals(
            "[{\"songUid\":\"s:uid\",\"albumUid\":\"a:uid\",\"songTitle\":\"歌\\\"名\"," +
                "\"speakerName\":\"旁白\\\\甲\",\"timeMs\":0," +
                "\"text\":\"第一行\\n\\\"第二行\\\"\\\\结束\",\"savedAtMs\":9223372036854775807}," +
                "{\"songUid\":\"s:uid\",\"albumUid\":\"a:uid\",\"songTitle\":\"歌名\"," +
                "\"speakerName\":\"乙\",\"timeMs\":42000,\"text\":\"中文台词\"," +
                "\"savedAtMs\":1700000000000}]",
            encoded,
        )

        val decoded = LyricQuoteStore.decodeQuotes(encoded)
        assertNotNull(decoded)
        assertEquals(quotes.map { it.id }, decoded!!.keys.toList())
        assertEquals(quotes[0], decoded[quotes[0].id])
        assertEquals(quotes[1], decoded[quotes[1].id])

        @Suppress("UNCHECKED_CAST")
        val parsed = NdJson.parseTyped(encoded) as List<Map<String, Any?>>
        assertEquals(
            setOf("songUid", "albumUid", "songTitle", "speakerName", "timeMs", "text", "savedAtMs"),
            parsed[0].keys,
        )
        assertEquals(Long.MAX_VALUE, (parsed[0]["savedAtMs"] as? Number)?.toLong())

        val partial =
            "[" +
                "123," +
                "{\"songUid\":\"\",\"text\":\"无 uid\"}," +
                "{\"songUid\":\"s:1\",\"text\":\"\"}," +
                "{\"songUid\":\"s:2\",\"text\":\"保留\",\"timeMs\":1.2e3,\"savedAtMs\":1.7e12}" +
                "]"
        val filtered = LyricQuoteStore.decodeQuotes(partial)
        assertNotNull(filtered)
        assertEquals(1, filtered!!.size)
        assertEquals(
            SavedLyricQuote("s:2", "", "", "", 1200L, "保留", 1_700_000_000_000L),
            filtered["s:2@1200"],
        )
        assertNull(LyricQuoteStore.decodeQuotes("{broken"))
        assertNull(LyricQuoteStore.decodeQuotes("{}"))
    }

    @Test
    fun `lyric quote store toggles bookmarks and reloads after restore`() = runBlocking {
        val dir = newTempDir()
        val store = LyricQuoteStore(contextWithFiles(dir))
        val quote =
            SavedLyricQuote(
                songUid = "s:one",
                albumUid = "a:one",
                songTitle = "标题",
                speakerName = "角色",
                timeMs = 1234L,
                text = "第一行\n\"第二行\"",
                savedAtMs = 1_700_000_000_000L,
            )

        assertTrue(store.toggle(quote))
        assertTrue(store.isSaved("s:one", 1234L))
        assertEquals(quote, store.quotes.value[quote.id])
        val file = File(dir, LyricQuoteStore.FILE_NAME)
        assertTrue(file.exists())
        assertEquals(LyricQuoteStore.encodeQuotes(listOf(quote)), file.readText(StandardCharsets.UTF_8))

        assertFalse(store.toggle(quote))
        assertFalse(store.isSaved("s:one", 1234L))
        assertTrue(store.quotes.value.isEmpty())
        assertEquals("[]", file.readText(StandardCharsets.UTF_8))

        assertTrue(store.toggle(quote))
        val restored =
            SavedLyricQuote(
                songUid = "s:two",
                albumUid = "a:two",
                songTitle = "恢复的歌",
                speakerName = "角色",
                timeMs = 5678L,
                text = "备份恢复的台词",
                savedAtMs = 1_800_000_000_000L,
            )
        file.writeText(LyricQuoteStore.encodeQuotes(listOf(restored)), StandardCharsets.UTF_8)

        store.reloadAfterRestore()
        assertFalse(store.isSaved("s:one", 1234L))
        assertTrue(store.isSaved("s:two", 5678L))
        assertEquals(restored, store.quotes.value[restored.id])

        val fresh = LyricQuoteStore(contextWithFiles(dir))
        fresh.reloadAfterRestore()
        assertTrue(fresh.isSaved("s:two", 5678L))
        assertEquals(restored, fresh.quotes.value[restored.id])
    }
}
