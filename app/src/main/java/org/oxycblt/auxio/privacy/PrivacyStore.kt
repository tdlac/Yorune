/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PrivacyStore.kt is part of Auxio.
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

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oxycblt.auxio.R
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import timber.log.Timber as L

enum class AppIconOption(
    val id: String,
    val labelRes: Int,
    val aliasSuffix: String,
) {
    DEFAULT("default", R.string.lbl_app_icon_default, "org.oxycblt.auxio.LauncherDefault"),
    CLOUD("cloud", R.string.lbl_app_icon_cloud, "org.oxycblt.auxio.LauncherCloud"),
    PASTEL("pastel", R.string.lbl_app_icon_pastel, "org.oxycblt.auxio.LauncherPastel"),
    RHYTHM("rhythm", R.string.lbl_app_icon_rhythm, "org.oxycblt.auxio.LauncherRhythm");

    companion object {
        fun fromId(id: String?): AppIconOption =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * Central state & persistence for Yorune's privacy / anti-shoulder-surfing features:
 * - Lockscreen & notification metadata disguise
 * - In-app cover thumbnail blur
 * - Hide R18 works toggle
 * - Manually hidden albums list
 * - Discreet launcher app icon switching
 */
@Singleton
class PrivacyStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _lockscreenPrivacy =
        MutableStateFlow(prefs.getBoolean(KEY_LOCKSCREEN_PRIVACY, false))
    val lockscreenPrivacy: StateFlow<Boolean> = _lockscreenPrivacy.asStateFlow()

    private val _recentsBlur = MutableStateFlow(prefs.getBoolean(KEY_RECENTS_BLUR, false))
    val recentsBlur: StateFlow<Boolean> = _recentsBlur.asStateFlow()

    private val _hiddenAlbumIds =
        MutableStateFlow(prefs.getStringSet(KEY_HIDDEN_ALBUMS, emptySet()).orEmpty().toSet())
    val hiddenAlbumIds: StateFlow<Set<String>> = _hiddenAlbumIds.asStateFlow()

    private val _appIcon =
        MutableStateFlow(AppIconOption.fromId(prefs.getString(KEY_APP_ICON, AppIconOption.DEFAULT.id)))
    val appIcon: StateFlow<AppIconOption> = _appIcon.asStateFlow()

    fun setLockscreenPrivacy(enabled: Boolean) {
        if (_lockscreenPrivacy.value == enabled) return
        _lockscreenPrivacy.value = enabled
        prefs.edit { putBoolean(KEY_LOCKSCREEN_PRIVACY, enabled) }
    }

    fun setRecentsBlur(enabled: Boolean) {
        if (_recentsBlur.value == enabled) return
        _recentsBlur.value = enabled
        prefs.edit { putBoolean(KEY_RECENTS_BLUR, enabled) }
    }

    fun hideAlbum(album: Album) {
        val key = album.uid.toString()
        if (key in _hiddenAlbumIds.value) return
        val next = _hiddenAlbumIds.value + key
        _hiddenAlbumIds.value = next
        prefs.edit { putStringSet(KEY_HIDDEN_ALBUMS, next) }
    }

    fun unhideAlbum(albumKey: String) {
        if (albumKey !in _hiddenAlbumIds.value) return
        val next = _hiddenAlbumIds.value - albumKey
        _hiddenAlbumIds.value = next
        prefs.edit { putStringSet(KEY_HIDDEN_ALBUMS, next) }
    }

    fun clearHiddenAlbums() {
        _hiddenAlbumIds.value = emptySet()
        prefs.edit { putStringSet(KEY_HIDDEN_ALBUMS, emptySet()) }
    }

    fun isAlbumManuallyHidden(album: Album): Boolean =
        album.uid.toString() in _hiddenAlbumIds.value

    fun isAlbumHidden(album: Album): Boolean = isAlbumManuallyHidden(album)

    fun setAppIcon(option: AppIconOption): Boolean {
        val pm = context.packageManager
        val pkg = context.packageName
        return runCatching {
                AppIconOption.entries.forEach { candidate ->
                    val state =
                        if (candidate == option) {
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        } else {
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                        }
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, candidate.aliasSuffix),
                        state,
                        PackageManager.DONT_KILL_APP,
                    )
                }
                _appIcon.value = option
                prefs.edit { putString(KEY_APP_ICON, option.id) }
                true
            }
            .onFailure { L.e(it, "Failed to switch launcher app icon to ${option.id}") }
            .getOrDefault(false)
    }

    fun exportHiddenIds(): List<String> = _hiddenAlbumIds.value.sorted()

    fun restoreHiddenIds(ids: Collection<String>) {
        val next = ids.filter { it.isNotBlank() }.toSet()
        _hiddenAlbumIds.value = next
        prefs.edit { putStringSet(KEY_HIDDEN_ALBUMS, next) }
    }

    private companion object {
        const val PREFS_NAME = "yorune_privacy"
        const val KEY_LOCKSCREEN_PRIVACY = "lockscreen_privacy"
        const val KEY_RECENTS_BLUR = "recents_blur"
        const val KEY_HIDDEN_ALBUMS = "hidden_albums"
        const val KEY_APP_ICON = "app_icon"
    }
}
