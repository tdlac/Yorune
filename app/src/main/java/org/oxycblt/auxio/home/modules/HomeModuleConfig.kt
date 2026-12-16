/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleConfig.kt is part of Auxio.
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

import org.oxycblt.auxio.webdav.NdJson

/** The kind of a module shown on the Discover page. */
enum class HomeModuleType(val key: String) {
    DAILY("daily"),
    RECENT_ADDED("recent_added"),
    RECENT_LISTENED("recent_listened"),
    TOP_RATED("top_rated"),
    UNPLAYED("unplayed"),
    CIRCLE("circle"),
    CV("cv"),
    SERIES("series"),
    GENRE("genre"),
    LISTEN_LATER("listen_later"),
    COLLECTION("collection"),
    ;

    /** Whether an instance must be bound to one concrete library value. */
    val isParameterized: Boolean
        get() =
            when (this) {
                CIRCLE, CV, SERIES, GENRE, COLLECTION -> true
                else -> false
            }

    companion object {
        fun from(key: String?): HomeModuleType? = entries.firstOrNull { it.key == key }
    }
}

/** How a module lays out its albums. */
enum class ModulePresentation(val key: String) {
    CAROUSEL("carousel"),
    GRID("grid"),
    ;

    companion object {
        fun from(key: String?): ModulePresentation? = entries.firstOrNull { it.key == key }
    }
}

/** The bound value of a parameterized module (a circle name, a CV name, or a series name). */
data class HomeModuleParams(val value: String = "") {
    companion object {
        val NONE = HomeModuleParams()
    }
}

/**
 * One configurable Discover module. [id] is the stable identity used for diffing and for saving
 * the inner scroll position; the list order in [HomeLayout.modules] is the display order.
 */
data class HomeModuleConfig(
    val id: String,
    val type: HomeModuleType,
    val titleOverride: String? = null,
    val visible: Boolean = true,
    val maxItems: Int = DEFAULT_MAX_ITEMS,
    val presentation: ModulePresentation = ModulePresentation.CAROUSEL,
    val params: HomeModuleParams = HomeModuleParams.NONE,
) {
    companion object {
        const val MIN_MAX_ITEMS = 1
        const val MAX_MAX_ITEMS = 20
        const val DEFAULT_MAX_ITEMS = 10
    }
}

/** The full persisted Discover page configuration. */
data class HomeLayout(
    val version: Int = CURRENT_VERSION,
    val modules: List<HomeModuleConfig>,
) {
    companion object {
        /** v2 adds module params; v1 records are migrated on read. */
        const val CURRENT_VERSION = 2
        const val LEGACY_VERSION = 1
        const val MAX_MODULES = 20
    }
}

/**
 * Versioned, pure-JDK serialization of [HomeLayout].
 *
 * Android's JSON reader/writer is a stub in JVM unit tests, so this uses the same line-delimited
 * format and the same [NdJson] helper as the library cache. Every value is written as a string to
 * keep the parser simple and stable across versions.
 */
object HomeModuleLayoutCodec {
    private const val HEADER = "h"
    private const val MODULE = "m"

    /** Mirrors the three sections the Discover page showed before modules existed. */
    val DEFAULT =
        HomeLayout(
            modules =
                listOf(
                    HomeModuleConfig("builtin:daily", HomeModuleType.DAILY, maxItems = 10),
                    HomeModuleConfig(
                        "builtin:recent_added",
                        HomeModuleType.RECENT_ADDED,
                        maxItems = 15,
                    ),
                    HomeModuleConfig(
                        "builtin:recent_listened",
                        HomeModuleType.RECENT_LISTENED,
                        maxItems = 15,
                    ),
                ),
        )

    fun encode(layout: HomeLayout): String {
        val sb = StringBuilder()
        sb.append('{')
            .append(field("t", NdJson.quote(HEADER)))
            .append(',')
            .append(field("v", NdJson.quote(layout.version.toString())))
            .append("}\n")
        for (module in layout.modules) {
            sb.append('{')
                .append(field("t", NdJson.quote(MODULE)))
                .append(',')
                .append(field("i", NdJson.quote(module.id)))
                .append(',')
                .append(field("y", NdJson.quote(module.type.key)))
                .append(',')
                .append(field("n", NdJson.quote(module.titleOverride.orEmpty())))
                .append(',')
                .append(field("s", NdJson.quote(if (module.visible) "1" else "0")))
                .append(',')
                .append(field("c", NdJson.quote(module.maxItems.toString())))
                .append(',')
                .append(field("p", NdJson.quote(module.presentation.key)))
                .append(',')
                .append(field("b", NdJson.quote(module.params.value)))
                .append("}\n")
        }
        return sb.toString()
    }

    /**
     * Returns null for anything unusable: unknown version, duplicate ids, unknown types, illegal
     * counts, or no visible module. v1 records are migrated into v2 by filling in an empty param.
     * The caller keeps the original text and falls back to [DEFAULT] instead of silently
     * overwriting it.
     */
    fun decode(text: String): HomeLayout? {
        val lines =
            text.lineSequence().filter { it.isNotBlank() }.toList().ifEmpty { return null }
        val header =
            runCatching { NdJson.parseObject(lines[0]) }.getOrNull() ?: return null
        val version = (header["t"] as? String)?.let { t ->
            if (t != HEADER) null else (header["v"] as? String)?.toIntOrNull()
        }
        if (version != HomeLayout.CURRENT_VERSION && version != HomeLayout.LEGACY_VERSION) {
            return null
        }

        val modules = mutableListOf<HomeModuleConfig>()
        val ids = HashSet<String>()
        for (line in lines.drop(1)) {
            val record = runCatching { NdJson.parseObject(line) }.getOrNull() ?: return null
            if (record["t"] != MODULE) {
                continue
            }
            val id = record["i"] as? String
            val type = HomeModuleType.from(record["y"] as? String)
            val presentation = ModulePresentation.from(record["p"] as? String)
            val maxItems = (record["c"] as? String)?.toIntOrNull()
            if (id.isNullOrBlank() || type == null || presentation == null || maxItems == null) {
                return null
            }
            if (!ids.add(id)) {
                return null
            }
            if (maxItems !in HomeModuleConfig.MIN_MAX_ITEMS..HomeModuleConfig.MAX_MAX_ITEMS) {
                return null
            }
            val title = (record["n"] as? String)?.trim().orEmpty().ifEmpty { null }
            val bound =
                (record["b"] as? String)?.trim().orEmpty().ifEmpty {
                    // v1 had no params field; no P0.2 module existed then.
                    null
                }
            modules +=
                HomeModuleConfig(
                    id = id,
                    type = type,
                    titleOverride = title,
                    visible = record["s"] == "1",
                    maxItems = maxItems,
                    presentation = presentation,
                    params = bound?.let { HomeModuleParams(it) } ?: HomeModuleParams.NONE,
                )
            if (modules.size > HomeLayout.MAX_MODULES) {
                return null
            }
        }
        if (modules.isEmpty() || modules.none { it.visible }) {
            return null
        }
        // Always surface v2 to callers; the migration is a read-time normalization.
        return HomeLayout(modules = modules)
    }

    private fun field(name: String, rawValue: String) = NdJson.quote(name) + ":" + rawValue
}
