/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * HomeSettings.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.home.modules.HomeLayout
import org.oxycblt.auxio.home.modules.HomeModuleLayoutCodec
import org.oxycblt.auxio.home.tabs.Tab
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.settings.Settings
import org.oxycblt.auxio.util.unlikelyToBeNull
import timber.log.Timber as L

/**
 * User configuration specific to the home UI.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
interface HomeSettings : Settings<HomeSettings.Listener> {
    /** The tabs to show in the home UI. */
    var homeTabs: Array<Tab>
    /** The modules shown on the Discover page. */
    var homeModules: HomeLayout
    /** Whether to hide artists considered "collaborators" from the home UI. */
    val shouldHideCollaborators: Boolean

    interface Listener {
        /** Called when the [homeTabs] configuration changes. */
        fun onTabsChanged() {}

        /** Called when the [homeModules] configuration changes. */
        fun onHomeModulesChanged() {}

        /** Called when the [shouldHideCollaborators] configuration changes. */
        fun onHideCollaboratorsChanged() {}
    }
}

class HomeSettingsImpl @Inject constructor(@ApplicationContext context: Context) :
    Settings.Impl<HomeSettings.Listener>(context), HomeSettings {
    override var homeTabs: Array<Tab>
        get() {
            val tabs =
                Tab.fromIntCode(
                    sharedPreferences.getInt(
                        getString(R.string.set_key_home_tabs),
                        Tab.SEQUENCE_DEFAULT,
                    )
                )
            // A sequence with no visible tab is as unusable as a corrupt one.
            return tabs?.takeIf { it.any { tab -> tab is Tab.Visible } }
                ?: unlikelyToBeNull(Tab.fromIntCode(Tab.SEQUENCE_DEFAULT))
        }
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_home_tabs), Tab.toIntCode(value))
                apply()
            }
        }

    @Volatile private var badLayoutCache: HomeLayout? = null

    override var homeModules: HomeLayout
        get() {
            val key = getString(R.string.set_key_home_modules)
            val raw = sharedPreferences.getString(key, null)
            if (raw == null) {
                val default = HomeModuleLayoutCodec.DEFAULT
                sharedPreferences.edit { putString(key, HomeModuleLayoutCodec.encode(default)) }
                return default
            }
            val decoded = HomeModuleLayoutCodec.decode(raw)
            if (decoded != null) {
                badLayoutCache = null
                return decoded
            }
            L.w("Home module configuration was invalid, falling back to the default layout")
            // Keep the original text for diagnostics, but only write the backup once.
            if (!sharedPreferences.contains(BROKEN_MODULES_KEY)) {
                sharedPreferences.edit { putString(BROKEN_MODULES_KEY, raw) }
            }
            return badLayoutCache ?: HomeModuleLayoutCodec.DEFAULT.also { badLayoutCache = it }
        }
        set(value) {
            badLayoutCache = null
            sharedPreferences.edit {
                putString(getString(R.string.set_key_home_modules), HomeModuleLayoutCodec.encode(value))
            }
        }

    override val shouldHideCollaborators: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_hide_collaborators), false)

    override fun migrate() {
        if (sharedPreferences.contains(OLD_KEY_LIB_TABS)) {
            L.d("Migrating tab setting")
            val oldTabs =
                Tab.fromIntCode(sharedPreferences.getInt(OLD_KEY_LIB_TABS, Tab.SEQUENCE_DEFAULT))
                    ?: unlikelyToBeNull(Tab.fromIntCode(Tab.SEQUENCE_DEFAULT))
            L.d("Old tabs: $oldTabs")

            // The playlist tab is now parsed, but it needs to be made visible.
            val playlistIndex = oldTabs.indexOfFirst { it.type == MusicType.PLAYLISTS }
            check(playlistIndex > -1) // This should exist, otherwise we are in big trouble
            oldTabs[playlistIndex] = Tab.Visible(MusicType.PLAYLISTS)
            L.d("New tabs: $oldTabs")

            sharedPreferences.edit {
                putInt(getString(R.string.set_key_home_tabs), Tab.toIntCode(oldTabs))
                remove(OLD_KEY_LIB_TABS)
            }
        }
        if (!sharedPreferences.contains(getString(R.string.set_key_home_modules))) {
            sharedPreferences.edit {
                putString(
                    getString(R.string.set_key_home_modules),
                    HomeModuleLayoutCodec.encode(HomeModuleLayoutCodec.DEFAULT),
                )
            }
        }
    }

    override fun onSettingChanged(key: String, listener: HomeSettings.Listener) {
        when (key) {
            getString(R.string.set_key_home_tabs) -> {
                L.d("Dispatching tab setting change")
                listener.onTabsChanged()
            }
            getString(R.string.set_key_home_modules) -> {
                L.d("Dispatching home module setting change")
                listener.onHomeModulesChanged()
            }
            getString(R.string.set_key_hide_collaborators) -> {
                L.d("Dispatching collaborator setting change")
                listener.onHideCollaboratorsChanged()
            }
        }
    }

    companion object {
        const val OLD_KEY_LIB_TABS = "auxio_lib_tabs"
        const val BROKEN_MODULES_KEY = "auxio_home_modules_broken"
    }
}
