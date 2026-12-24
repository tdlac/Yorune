/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PrivacyStoreTest.kt is part of Auxio.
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

package org.oxycblt.auxio.privacy

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music

/** 内存版 [SharedPreferences] 上验证隐私开关、隐藏列表与重建恢复。 */
class PrivacyStoreTest {
    private class FakePrefs(initial: Map<String, Any?> = emptyMap()) :
        SharedPreferences by mockk(relaxed = true) {
        val map = linkedMapOf<String, Any?>().apply { putAll(initial) }

        init {
            every { getBoolean(any(), any()) } answers
                {
                    map[arg(0)] as? Boolean ?: arg<Boolean>(1)
                }
            every { getString(any(), any()) } answers
                {
                    map[arg(0)] as? String ?: arg<String?>(1)
                }
            every { getStringSet(any(), any()) } answers
                {
                    (map[arg(0)] as? Set<*>)?.filterIsInstance<String>()?.toSet()
                        ?: arg<Set<String>>(1)
                }
            every { edit() } answers
                {
                    val self = this@FakePrefs
                    mockk<SharedPreferences.Editor>(relaxed = true).also { editor ->
                        every { editor.putBoolean(any(), any()) } answers
                            {
                                self.map[arg(0)] = arg<Boolean>(1)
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

    private lateinit var prefs: FakePrefs
    private lateinit var context: Context
    private val componentStates = mutableListOf<Int>()

    @Before
    fun setUp() {
        prefs = FakePrefs()
        val pm = mockk<PackageManager>(relaxed = true)
        every { pm.setComponentEnabledSetting(any(), any(), any()) } answers
            {
                componentStates += arg<Int>(1)
                Unit
            }
        context = mockk<Context>(relaxed = true)
        every { context.packageManager } returns pm
        every { context.packageName } returns "org.oxycblt.auxio"
        every { context.getSharedPreferences(PREFS_NAME, any()) } returns prefs
    }

    @Test
    fun `initial state exposes all defaults and an empty hidden list`() {
        val store = store()

        assertFalse(store.lockscreenPrivacy.value)
        assertFalse(store.recentsBlur.value)
        assertEquals(emptySet<String>(), store.hiddenAlbumIds.value)
        assertEquals(AppIconOption.DEFAULT, store.appIcon.value)
        assertEquals(emptyList<String>(), store.exportHiddenIds())
        assertFalse(store.isAlbumManuallyHidden(album("ua-1")))
        assertFalse(store.isAlbumHidden(album("ua-1")))
        assertTrue(prefs.map.isEmpty())
    }

    @Test
    fun `lockscreen privacy toggles on and off and is written through to prefs`() {
        val store = store()

        store.setLockscreenPrivacy(true)
        assertTrue(store.lockscreenPrivacy.value)
        assertEquals(true, prefs.map[KEY_LOCKSCREEN_PRIVACY])

        store.setLockscreenPrivacy(true)
        assertTrue(store.lockscreenPrivacy.value)
        assertEquals(true, prefs.map[KEY_LOCKSCREEN_PRIVACY])

        store.setLockscreenPrivacy(false)
        assertFalse(store.lockscreenPrivacy.value)
        assertEquals(false, prefs.map[KEY_LOCKSCREEN_PRIVACY])
    }

    @Test
    fun `recents blur toggles independently of lockscreen privacy`() {
        val store = store()

        store.setRecentsBlur(true)
        assertTrue(store.recentsBlur.value)
        assertEquals(true, prefs.map[KEY_RECENTS_BLUR])
        assertFalse(store.lockscreenPrivacy.value)
        assertNull(prefs.map[KEY_LOCKSCREEN_PRIVACY])

        store.setLockscreenPrivacy(true)
        assertTrue(store.lockscreenPrivacy.value)
        assertTrue(store.recentsBlur.value)
        assertEquals(true, prefs.map[KEY_LOCKSCREEN_PRIVACY])
        assertEquals(true, prefs.map[KEY_RECENTS_BLUR])

        store.setRecentsBlur(false)
        assertFalse(store.recentsBlur.value)
        assertTrue(store.lockscreenPrivacy.value)
        assertEquals(false, prefs.map[KEY_RECENTS_BLUR])
        assertEquals(true, prefs.map[KEY_LOCKSCREEN_PRIVACY])
    }

    @Test
    fun `app icon switch enables only the chosen component and persists the id`() {
        val store = store()

        assertTrue(store.setAppIcon(AppIconOption.CLOUD))
        assertEquals(AppIconOption.CLOUD, store.appIcon.value)
        assertEquals("cloud", prefs.map[KEY_APP_ICON])
        assertEquals(
            listOf(
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
            componentStates,
        )

        assertTrue(store.setAppIcon(AppIconOption.PASTEL))
        assertEquals(AppIconOption.PASTEL, store.appIcon.value)
        assertEquals("pastel", prefs.map[KEY_APP_ICON])

        prefs.map[KEY_APP_ICON] = "not-a-real-icon"
        assertEquals(AppIconOption.DEFAULT, store().appIcon.value)
    }

    @Test
    fun `hideAlbum stores the album uid string in flow and prefs`() {
        val store = store()
        val a1 = album("ua-1")

        store.hideAlbum(a1)

        assertEquals(setOf("ua-1"), store.hiddenAlbumIds.value)
        assertEquals(setOf("ua-1"), prefs.map[KEY_HIDDEN_ALBUMS])
        assertTrue(store.isAlbumManuallyHidden(a1))
        assertTrue(store.isAlbumHidden(a1))
        assertFalse(store.isAlbumHidden(album("ua-2")))
        assertEquals(listOf("ua-1"), store.exportHiddenIds())
    }

    @Test
    fun `hiding several albums and circles keeps every uid and reports them hidden`() {
        val store = store()
        val keys = listOf("ua-work-1", "ua-work-2", "ur-circle-a", "ur-circle-b")
        val albums = keys.map { album(it) }

        albums.forEach { store.hideAlbum(it) }

        assertEquals(keys.toSet(), store.hiddenAlbumIds.value)
        assertEquals(keys.toSet(), prefs.map[KEY_HIDDEN_ALBUMS])
        albums.forEach { assertTrue(store.isAlbumHidden(it)) }
        assertEquals(keys.sorted(), store.exportHiddenIds())
    }

    @Test
    fun `hideAlbum is idempotent for a repeated album uid`() {
        val store = store()

        repeat(3) { store.hideAlbum(album("ua-1")) }
        assertEquals(setOf("ua-1"), store.hiddenAlbumIds.value)
        assertEquals(setOf("ua-1"), prefs.map[KEY_HIDDEN_ALBUMS])

        val before = store.hiddenAlbumIds.value
        store.hideAlbum(album("ua-1"))
        assertSame(before, store.hiddenAlbumIds.value)
        assertEquals(setOf("ua-1"), prefs.map[KEY_HIDDEN_ALBUMS])
    }

    @Test
    fun `unhideAlbum removes one key and keeps the others`() {
        val store = store()
        listOf("ua-1", "ua-2", "ua-3").forEach { store.hideAlbum(album(it)) }

        store.unhideAlbum("ua-2")

        assertEquals(setOf("ua-1", "ua-3"), store.hiddenAlbumIds.value)
        assertEquals(setOf("ua-1", "ua-3"), prefs.map[KEY_HIDDEN_ALBUMS])
        assertFalse(store.isAlbumHidden(album("ua-2")))
        assertTrue(store.isAlbumHidden(album("ua-1")))
        assertEquals(listOf("ua-1", "ua-3"), store.exportHiddenIds())
    }

    @Test
    fun `unhideAlbum on an unknown key is a no-op`() {
        val store = store()
        store.hideAlbum(album("ua-1"))
        val before = store.hiddenAlbumIds.value

        store.unhideAlbum("ua-missing")
        assertSame(before, store.hiddenAlbumIds.value)
        assertEquals(setOf("ua-1"), prefs.map[KEY_HIDDEN_ALBUMS])

        store.clearHiddenAlbums()
        store.unhideAlbum("ua-missing")
        assertEquals(emptySet<String>(), store.hiddenAlbumIds.value)
        assertEquals(emptySet<String>(), prefs.map[KEY_HIDDEN_ALBUMS])
    }

    @Test
    fun `clearHiddenAlbums empties both flow and persisted set`() {
        val store = store()
        listOf("ua-1", "ua-2").forEach { store.hideAlbum(album(it)) }

        store.clearHiddenAlbums()

        assertEquals(emptySet<String>(), store.hiddenAlbumIds.value)
        assertEquals(emptySet<String>(), prefs.map[KEY_HIDDEN_ALBUMS])
        assertEquals(emptyList<String>(), store.exportHiddenIds())
        assertFalse(store.isAlbumHidden(album("ua-1")))
    }

    @Test
    fun `exportHiddenIds returns a sorted independent snapshot`() {
        val store = store()
        listOf("ua-c", "ua-a", "ua-b").forEach { store.hideAlbum(album(it)) }

        val snapshot = store.exportHiddenIds()
        assertEquals(listOf("ua-a", "ua-b", "ua-c"), snapshot)

        store.hideAlbum(album("ua-d"))
        assertEquals(listOf("ua-a", "ua-b", "ua-c"), snapshot)
        assertEquals(listOf("ua-a", "ua-b", "ua-c", "ua-d"), store.exportHiddenIds())
    }

    @Test
    fun `restoreHiddenIds dedups drops blanks and persists`() {
        val store = store()

        store.restoreHiddenIds(listOf("ua-b", "", "  ", "ua-a", "ua-b"))

        assertEquals(setOf("ua-a", "ua-b"), store.hiddenAlbumIds.value)
        assertEquals(setOf("ua-a", "ua-b"), prefs.map[KEY_HIDDEN_ALBUMS])
        assertEquals(listOf("ua-a", "ua-b"), store.exportHiddenIds())
        assertEquals(setOf("ua-a", "ua-b"), store().hiddenAlbumIds.value)

        store.restoreHiddenIds(emptyList())
        assertEquals(emptySet<String>(), store.hiddenAlbumIds.value)
        assertEquals(emptySet<String>(), prefs.map[KEY_HIDDEN_ALBUMS])
    }

    @Test
    fun `a fresh PrivacyStore reads every setting back from the same prefs`() {
        val first = store()
        first.setLockscreenPrivacy(true)
        first.setRecentsBlur(true)
        assertTrue(first.setAppIcon(AppIconOption.RHYTHM))
        listOf("ua-1", "ua-2").forEach { first.hideAlbum(album(it)) }

        val second = store()

        assertTrue(second.lockscreenPrivacy.value)
        assertTrue(second.recentsBlur.value)
        assertEquals(AppIconOption.RHYTHM, second.appIcon.value)
        assertEquals(setOf("ua-1", "ua-2"), second.hiddenAlbumIds.value)
        assertEquals(listOf("ua-1", "ua-2"), second.exportHiddenIds())
        assertTrue(second.isAlbumHidden(album("ua-1")))
        assertFalse(second.isAlbumHidden(album("ua-3")))
    }

    @Test
    fun `state flows update synchronously and a fresh store is independent`() {
        val first = store()
        val lockscreen = first.lockscreenPrivacy
        val blur = first.recentsBlur
        val hidden = first.hiddenAlbumIds
        val icon = first.appIcon

        assertFalse(lockscreen.value)
        first.setLockscreenPrivacy(true)
        assertTrue(lockscreen.value)
        first.setRecentsBlur(true)
        assertTrue(blur.value)
        first.hideAlbum(album("ua-1"))
        assertEquals(setOf("ua-1"), hidden.value)
        assertTrue(first.setAppIcon(AppIconOption.CLOUD))
        assertEquals(AppIconOption.CLOUD, icon.value)

        val second = store()
        assertEquals(lockscreen.value, second.lockscreenPrivacy.value)
        assertEquals(blur.value, second.recentsBlur.value)
        assertEquals(hidden.value, second.hiddenAlbumIds.value)
        assertEquals(icon.value, second.appIcon.value)

        second.setLockscreenPrivacy(false)
        second.unhideAlbum("ua-1")
        assertFalse(second.lockscreenPrivacy.value)
        assertEquals(emptySet<String>(), second.hiddenAlbumIds.value)
        assertTrue(first.lockscreenPrivacy.value)
        assertEquals(setOf("ua-1"), first.hiddenAlbumIds.value)
        assertEquals(false, prefs.map[KEY_LOCKSCREEN_PRIVACY])
        assertEquals(emptySet<String>(), prefs.map[KEY_HIDDEN_ALBUMS])
    }

    private fun store(): PrivacyStore = PrivacyStore(context)

    private fun album(uid: String): Album {
        val uidMock = mockk<Music.UID>(relaxed = true)
        every { uidMock.toString() } returns uid
        return mockk<Album>(relaxed = true).also { every { it.uid } returns uidMock }
    }

    private companion object {
        const val PREFS_NAME = "yorune_privacy"
        const val KEY_LOCKSCREEN_PRIVACY = "lockscreen_privacy"
        const val KEY_RECENTS_BLUR = "recents_blur"
        const val KEY_HIDDEN_ALBUMS = "hidden_albums"
        const val KEY_APP_ICON = "app_icon"
    }
}
