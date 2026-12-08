/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * MiuiIslandCapability.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.lyrics

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * Runtime detection of Xiaomi HyperOS island / focus notification support.
 *
 * Query interfaces follow the official documentation
 * (https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2131, chapter "五、查询接口"):
 * - `Settings.System "notification_focus_protocol"`: 1 = OS1 focus notification, 2 = OS2 focus
 *   notification templates, 3 = OS3 Xiaomi island templates. Island (摘要态) rendering itself is OS3
 *   only.
 * - `persist.sys.feature.island`: system property gate for island rendering.
 * - `content://miui.statusbar.notification.public` + `canShowFocus`: per-app focus notification
 *   permission. This is a content provider call and can be slow, so callers should not invoke it on
 *   every lyric tick.
 *
 * All entry points are stateless and take a [Context] directly. On non-Xiaomi devices, or when the
 * underlying APIs are absent, every check degrades to false/0 and nothing is injected.
 */
object MiuiIslandCapability {

    /** Focus notification protocol version reported by the ROM. 0 when unsupported or unknown. */
    fun focusProtocolVersion(context: Context): Int =
        try {
            Settings.System.getInt(context.contentResolver, KEY_FOCUS_PROTOCOL, 0)
        } catch (e: Exception) {
            0
        }

    /** Whether the device looks like a Xiaomi HyperOS / MIUI build. */
    fun isMiuiRom(): Boolean =
        Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
            Build.MANUFACTURER.equals("Redmi", ignoreCase = true) ||
            readSystemPropertyString("ro.miui.ui.version.name") != null ||
            readSystemPropertyString("ro.mi.os.version.name") != null

    /**
     * True when the running ROM can render OS3 island content. When this returns true, media
     * notifications are expected to be pulled into the island automatically by the system (see the
     * official "六、媒体通知接入" note), so no hand-written island JSON is required.
     */
    fun supportsIsland(context: Context): Boolean =
        isMiuiRom() &&
            focusProtocolVersion(context) >= 3 &&
            readSystemPropertyBoolean("persist.sys.feature.island", false)

    /**
     * True when the ROM understands OS2-style `miui.focus.param` status bar ticker fields. Only
     * then is it worth writing focus notification extras: on other systems the payload is ignored
     * by SystemUI.
     */
    fun supportsOs2Ticker(context: Context): Boolean =
        isMiuiRom() && focusProtocolVersion(context) == 2

    /**
     * Whether the user has granted this app the focus notification permission. Content provider
     * based and potentially slow - call sparingly (e.g. on song change), not on every lyric line.
     */
    fun hasFocusPermission(context: Context): Boolean {
        if (!isMiuiRom() || focusProtocolVersion(context) < 1) return false
        return try {
            val extras = Bundle().apply { putString("package", context.packageName) }
            val result =
                context.contentResolver.call(
                    Uri.parse("content://miui.statusbar.notification.public"),
                    "canShowFocus",
                    null,
                    extras,
                )
            result?.getBoolean("canShowFocus", false) ?: false
        } catch (e: Exception) {
            // Provider missing (non-Xiaomi ROM variant, or permission revoked): treat as denied.
            false
        }
    }

    private fun readSystemPropertyBoolean(key: String, defaultValue: Boolean): Boolean =
        try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method =
                clazz.getDeclaredMethod(
                    "getBoolean",
                    String::class.java,
                    Boolean::class.javaPrimitiveType,
                )
            method.invoke(null, key, defaultValue) as? Boolean ?: defaultValue
        } catch (e: Exception) {
            defaultValue
        }

    private fun readSystemPropertyString(key: String): String? =
        try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getDeclaredMethod("get", String::class.java)
            method.invoke(null, key) as? String
        } catch (e: Exception) {
            null
        }

    private const val KEY_FOCUS_PROTOCOL = "notification_focus_protocol"
}
