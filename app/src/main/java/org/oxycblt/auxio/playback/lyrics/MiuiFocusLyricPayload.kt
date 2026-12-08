/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * MiuiFocusLyricPayload.kt is part of Auxio.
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

import org.json.JSONObject

/**
 * Builds the `miui.focus.param` JSON payload for the Xiaomi focus notification status bar (ticker)
 * and AOD display.
 *
 * Structure follows the official client-side integration sample
 * (https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2131): the payload lives under a
 * `param_v2` root object; `ticker` carries the status bar text and `aodTitle` the always-on display
 * text; `updatable` marks the notification as a persistent, updatable one so each lyric line
 * refreshes the same island entry instead of stacking new ones.
 *
 * NOTE: OS2/OS3 media scenes are primarily served by the system's media-notification auto-island
 * path (chapter "六、媒体通知接入"), which reads MediaSession metadata rather than this JSON. This payload
 * targets the OS2 focus notification status bar, where explicit ticker fields are still required.
 * Never hand this to non-Xiaomi devices - see [MiuiIslandCapability].
 */
object MiuiFocusLyricPayload {

    /** Notification extras key carrying the island/focus JSON, fixed by the ROM. */
    const val EXTRA_KEY = "miui.focus.param"

    /**
     * @param lyric Current lyric line, shown in the status bar ticker and AOD.
     * @param fallbackTitle Song title used when [lyric] is blank.
     */
    fun build(lyric: String, fallbackTitle: String): String? {
        val displayText = lyric.ifBlank { fallbackTitle }.takeIf { it.isNotBlank() } ?: return null
        val truncated = displayText.take(60)
        return JSONObject()
            .put(
                "param_v2",
                JSONObject()
                    .put("protocol", 1)
                    .put("business", "music")
                    .put("updatable", true)
                    .put("enableFloat", false)
                    .put("islandFirstFloat", false)
                    .put("ticker", truncated)
                    .put("aodTitle", truncated),
            )
            .toString()
    }
}
