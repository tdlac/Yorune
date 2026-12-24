/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmartFilterStoreTest.kt is part of Auxio.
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

package org.oxycblt.auxio.smart

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 纯 JVM 单测：以 [TemporaryFolder] 隔离 `filesDir`，直接验证 [SmartFilterStore] 的真实
 * `smart_filters.ndjson` 落盘、重载、增删改与损坏数据的防御性降级。
 */
class SmartFilterStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun context(): Context =
        mockk<Context>().also { every { it.filesDir } returns temporaryFolder.root }

    private fun store(): SmartFilterStore = SmartFilterStore(context())

    private fun diskFile(): File = File(temporaryFolder.root, SmartFilterStore.FILE_NAME)

    private fun readDisk(): String = diskFile().readText(StandardCharsets.UTF_8)

    private fun writeDisk(text: String) = diskFile().writeText(text, StandardCharsets.UTF_8)

    private fun headerLine() = """{"t":"h","v":"1","savedAt":"1"}"""

    @Test
    fun `empty disk initializes to no rules and creates no file`() {
        val store = store()
        runBlocking { store.reloadAfterRestore() }

        assertTrue(store.filters.value.isEmpty())
        assertNull(store.peek("missing"))
        assertFalse(diskFile().exists())
    }

    @Test
    fun `save generates a fresh id and writes header plus filter record`() {
        val store = store()
        val saved =
            runBlocking { store.save(null, SmartFilter(name = "  New Rule  ", query = " 催眠  ")) }

        assertTrue(saved.id.isNotBlank())
        assertTrue(saved.updatedMs > 0L)
        assertEquals("New Rule", saved.filter.name)
        assertEquals("催眠", saved.filter.query)
        assertEquals(saved, store.peek(saved.id))

        val lines = readDisk().lineSequence().filter { it.isNotBlank() }.toList()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains(""""t":"h""""))
        assertTrue(lines[0].contains(""""v":"1""""))
        assertTrue(lines[1].contains(""""t":"f""""))
        assertEquals(listOf(saved), decodeSmartFilters(readDisk()))

        val another = runBlocking { store.save(null, SmartFilter(name = "Another")) }
        assertNotEquals(saved.id, another.id)
    }

    @Test
    fun `saving with the same explicit id updates in place instead of duplicating`() {
        val store = store()
        val first = runBlocking { store.save("fixed", SmartFilter(name = "First", query = "old")) }
        val second =
            runBlocking { store.save("fixed", SmartFilter(name = "Second", query = "new")) }

        assertEquals("fixed", second.id)
        assertTrue(second.updatedMs >= first.updatedMs)
        assertEquals(listOf(second), store.filters.value)
        assertEquals(second, store.peek("fixed"))
        assertEquals(2, readDisk().lineSequence().count { it.isNotBlank() })
        assertEquals(listOf(second), decodeSmartFilters(readDisk()))
    }

    @Test
    fun `save trims text fields and clamps negative duration bounds to zero`() {
        val store = store()
        val saved =
            runBlocking {
                store.save(
                    "norm",
                    SmartFilter(
                        name = " \t Padded \n ",
                        query = " 催眠  音声 ",
                        circle = "  Black Lilith  ",
                        cv = "  三橋渡  ",
                        series = "  シリーズ\t",
                        minMinutes = -5,
                        maxMinutes = -1,
                    ),
                )
            }

        assertEquals(
            SmartFilter(
                name = "Padded",
                query = "催眠  音声",
                circle = "Black Lilith",
                cv = "三橋渡",
                series = "シリーズ",
                minMinutes = 0,
                maxMinutes = 0,
            ),
            saved.filter,
        )

        val reloaded = store()
        runBlocking { reloaded.reloadAfterRestore() }
        assertEquals(saved, reloaded.peek("norm"))
    }

    @Test
    fun `saved rules are ordered case insensitively by name in memory and after reload`() {
        val store = store()
        runBlocking {
            store.save("z", SmartFilter(name = "zeta"))
            store.save("a", SmartFilter(name = "Alpha"))
            store.save("b", SmartFilter(name = "beta"))
        }

        assertEquals(listOf("Alpha", "beta", "zeta"), store.filters.value.map { it.filter.name })

        val reloaded = store()
        runBlocking { reloaded.reloadAfterRestore() }
        assertEquals(listOf("a", "b", "z"), reloaded.filters.value.map { it.id })
    }

    @Test
    fun `delete removes only the targeted rule and persists the removal`() {
        val store = store()
        val a = runBlocking { store.save("a", SmartFilter(name = "Alpha")) }
        val b = runBlocking { store.save("b", SmartFilter(name = "Beta")) }
        val c = runBlocking { store.save("c", SmartFilter(name = "Gamma")) }

        runBlocking { store.delete("b") }

        assertEquals(listOf(a, c), store.filters.value)
        assertNull(store.peek("b"))
        assertEquals(listOf(a, c), decodeSmartFilters(readDisk()))
    }

    @Test
    fun `deleting an unknown id leaves existing rules untouched`() {
        val store = store()
        val a = runBlocking { store.save("a", SmartFilter(name = "Alpha")) }
        val b = runBlocking { store.save("b", SmartFilter(name = "Beta")) }

        runBlocking { store.delete("does-not-exist") }

        assertEquals(listOf(a, b), store.filters.value)
        assertEquals(listOf(a, b), decodeSmartFilters(readDisk()))
    }

    @Test
    fun `reloadAfterReplace picks up an externally restored ndjson file`() {
        val store = store()
        val stale = runBlocking { store.save("stale", SmartFilter(name = "Stale")) }
        val restored =
            SavedSmartFilter("restored", SmartFilter(name = "Restored", query = "催眠"), 1_700_000_000_000L)
        writeDisk(encodeSmartFilters(listOf(restored)))

        runBlocking { store.reloadAfterRestore() }

        assertEquals(listOf(restored), store.filters.value)
        assertEquals(restored, store.peek("restored"))
        assertNull(store.peek(stale.id))
    }

    @Test
    fun `all condition fields and escaped text survive a fresh store reload`() {
        val store = store()
        val saved =
            runBlocking {
                store.save(
                    "rich",
                    SmartFilter(
                        name = """Quotes " & slash \""",
                        query = "\"雨\"\n\t第二行",
                        rating = SmartRating.FIVE,
                        listened = SmartListened.RECENT,
                        addedWindow = SmartAddedWindow.QUARTER,
                        downloadedOnly = true,
                        onSaleOnly = true,
                        circle = "Black Lilith",
                        cv = "三橋渡／葵",
                        series = "催眠シリーズ",
                        minMinutes = 5,
                        maxMinutes = 90,
                        sort = SmartSort.RATING_DESC,
                    ),
                )
            }

        val reloaded = store()
        runBlocking { reloaded.reloadAfterRestore() }
        assertEquals(saved, reloaded.peek("rich"))
        assertEquals(saved.filter, reloaded.peek("rich")?.filter)
    }

    @Test
    fun `every enum variant survives disk persistence`() {
        val store = store()
        val saved = mutableListOf<SavedSmartFilter>()
        runBlocking {
            for (rating in SmartRating.entries) {
                saved +=
                    store.save(
                        "r-${rating.id}",
                        SmartFilter(name = "R ${rating.id}", rating = rating),
                    )
            }
            for (listened in SmartListened.entries) {
                saved +=
                    store.save(
                        "l-${listened.id}",
                        SmartFilter(name = "L ${listened.id}", listened = listened),
                    )
            }
            for (window in SmartAddedWindow.entries) {
                saved +=
                    store.save(
                        "w-${window.id}",
                        SmartFilter(name = "W ${window.id}", addedWindow = window),
                    )
            }
            for (sort in SmartSort.entries) {
                saved +=
                    store.save("z-${sort.id}", SmartFilter(name = "Z ${sort.id}", sort = sort))
            }
        }

        val reloaded = store()
        runBlocking { reloaded.reloadAfterRestore() }
        assertEquals(saved.size, reloaded.filters.value.size)
        for (expected in saved) {
            assertEquals(expected, reloaded.peek(expected.id))
        }
    }

    @Test
    fun `a filter record missing every optional field decodes to defaults`() {
        writeDisk(headerLine() + "\n" + """{"t":"f","i":"minimal","n":"Minimal"}""" + "\n")

        val loaded = store()
        runBlocking { loaded.reloadAfterRestore() }

        assertEquals(
            listOf(SavedSmartFilter("minimal", SmartFilter(name = "Minimal"), 0L)),
            loaded.filters.value,
        )
        assertEquals(SmartFilter(name = "Minimal"), loaded.peek("minimal")?.filter)
    }

    @Test
    fun `garbage lines blank lines and header records do not break valid rules`() {
        writeDisk(
            listOf(
                    headerLine(),
                    """{"t":"f","i":"beta","u":"22","n":"Beta"}""",
                    "{broken json",
                    "[1, 2, 3]",
                    "",
                    "   \t  ",
                    """{"t":"h","v":"1","savedAt":"1"}""",
                    """{"t":"f","i":"alpha","u":"11","n":"Alpha"}""",
                )
                .joinToString("\n") + "\n"
        )

        val loaded = store()
        runBlocking { loaded.reloadAfterRestore() }

        assertEquals(
            listOf(
                SavedSmartFilter("alpha", SmartFilter(name = "Alpha"), 11L),
                SavedSmartFilter("beta", SmartFilter(name = "Beta"), 22L),
            ),
            loaded.filters.value,
        )
    }

    @Test
    fun `bad ids and wrong typed fields degrade gracefully instead of throwing`() {
        writeDisk(
            listOf(
                    headerLine(),
                    """{"t":"f","n":"missing id"}""",
                    """{"t":"f","i":"   ","n":"blank id"}""",
                    """{"t":"f","i":true,"n":"boolean id"}""",
                    """{"t":"f","i":"bad-types","n":true,"q":null,"r":{},"l":[],"w":false,"d":true,"o":null,"c":{},"v":[],"s":true,"a":null,"b":{},"z":false,"u":[]}""",
                )
                .joinToString("\n") + "\n"
        )

        val loaded = store()
        runBlocking { loaded.reloadAfterRestore() }

        assertEquals(1, loaded.filters.value.size)
        assertEquals("bad-types", loaded.filters.value.single().id)
        assertEquals(SmartFilter(), loaded.filters.value.single().filter)
        assertEquals(0L, loaded.filters.value.single().updatedMs)
    }

    @Test
    fun `a blank name is trimmed and accepted without breaking ordering or reload`() {
        val store = store()
        val blank = runBlocking { store.save(null, SmartFilter(name = "  \t\n  ", circle = "A")) }
        val named = runBlocking { store.save(null, SmartFilter(name = "Zeta")) }

        assertEquals("", blank.filter.name)
        assertEquals(listOf("", "Zeta"), store.filters.value.map { it.filter.name })

        val reloaded = store()
        runBlocking { reloaded.reloadAfterRestore() }
        assertEquals(blank, reloaded.peek(blank.id))
        assertEquals(named, reloaded.peek(named.id))
    }

    @Test
    fun `duplicate ids on disk collapse to one rule when resaved`() {
        writeDisk(
            listOf(
                    headerLine(),
                    """{"t":"f","i":"dup","u":"10","n":"Alpha","q":"old"}""",
                    """{"t":"f","i":"dup","u":"20","n":"Beta","q":"new"}""",
                    """{"t":"f","i":"other","u":"30","n":"Other"}""",
                )
                .joinToString("\n") + "\n"
        )
        val store = store()
        runBlocking { store.reloadAfterRestore() }

        assertEquals(3, store.filters.value.size)
        assertEquals(listOf("Alpha", "Beta"), store.filters.value.filter { it.id == "dup" }.map { it.filter.name })
        assertEquals("Alpha", store.peek("dup")?.filter?.name)

        runBlocking { store.save("dup", SmartFilter(name = "Merged")) }
        assertEquals(2, store.filters.value.size)
        assertEquals("Merged", store.peek("dup")?.filter?.name)
        assertEquals(1, decodeSmartFilters(readDisk()).count { it.id == "dup" })

        runBlocking { store.delete("dup") }
        assertEquals(1, store.filters.value.size)
        assertNull(store.peek("dup"))
        assertEquals("other", store.filters.value.single().id)
    }
}
