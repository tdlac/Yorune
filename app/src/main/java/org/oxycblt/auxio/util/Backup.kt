/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Backup.kt is part of Auxio.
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
import androidx.preference.PreferenceManager
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.playback.lyrics.LyricFrameStore
import org.oxycblt.auxio.playback.lyrics.LyricQuoteStore
import org.oxycblt.auxio.playback.lyrics.ai.LocalSubtitleStore
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.stats.ListenStatsStore
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.WebDavCoverCache
import org.oxycblt.auxio.webdav.WebDavDiscOverrideManager
import org.oxycblt.auxio.webdav.WebDavLibraryBackup
import org.oxycblt.auxio.webdav.WebDavLibraryCache
import org.oxycblt.auxio.webdav.doujin.LocalDoujinStore
import org.oxycblt.auxio.webdav.doujin.ManualOverrideStore
import org.oxycblt.auxio.webdav.doujin.PendingPaidStore
import org.oxycblt.auxio.webdav.doujin.SeriesRosterCache
import timber.log.Timber as L

/**
 * The local backup package: one zip holding everything this fork accumulates that the media files
 * themselves cannot rebuild.
 *
 * Android's own backup is not usable here (it is capped at 25 MB per app, and the library index
 * alone is bigger than that), so the archive is written through SAF to wherever the user points it.
 * Covers are opt-in: they are re-downloadable, but re-downloading means the server has to be
 * reachable again, so the choice is left open per export.
 */
object Backup {
    private const val MANIFEST_NAME = "backup_info.txt"
    private const val SETTINGS_NAME = "settings.json"
    private const val REVIEWS_NAME = "reviews.json"
    private const val LOCAL_DOUJIN_NAME = LocalDoujinStore.FILE_NAME
    private const val MANUAL_OVERRIDE_NAME = ManualOverrideStore.FILE_NAME
    private const val LYRIC_FRAME_NAME = LyricFrameStore.FILE_NAME
    private const val LYRIC_QUOTE_NAME = LyricQuoteStore.FILE_NAME
    private const val WORK_COLLECTIONS_NAME = "work_collections.json"
    private const val AUDIO_CLIPS_NAME = "audio_clips.json"
    private const val CUSTOM_METADATA_NAME = "custom_metadata.json"
    private const val NEW_RELEASE_TRACKER_NAME = "new_release_tracker.json"
    private const val PENDING_PAID_NAME = PendingPaidStore.FILE_NAME
    private const val SERIES_ROSTER_NAME = SeriesRosterCache.FILE_NAME
    private const val DISC_NAME = "disc_overrides.json"
    private const val STATS_PREFIX = "stats/"
    private const val COVERS_PREFIX = "covers/"
    private const val SUBTITLES_PREFIX = "subtitles/"

    /** Bumped whenever the archive layout changes. */
    private const val FORMAT = 2

    /** Preference keys matching one of these never leave the device. */
    private val SECRET_KEY_PARTS =
        listOf("password", "token", "secret", "write_auth", "auth_uuid", "cookie", "api_key")

    /**
     * 这些设置**跟着设备走**，备份到另一台设备上会让那边出问题，所以既不导出也不导入。
     *
     * `auxio_library_revision` 是本地 SAF 封面目录的版本戳（`MusicSettings.revision`），
     * 它决定封面目录改名时按哪个版本搬家。跨设备搬过去等于让平板按手机的封面目录版本走， 触发一次无谓的目录换代重命名。
     */
    private val DEVICE_LOCAL_KEYS = listOf("auxio_library_revision")

    /** WebDAV 服务器地址在设置里的键名。 */
    private const val SERVER_URL_KEY = "auxio_webdav_server_url"

    /** WebDAV 口令在设置里的键名。它永远不进包（见 [SECRET_KEY_PARTS]），恢复后要单独催用户补。 */
    private const val PASSWORD_KEY = "auxio_webdav_password"

    /** 曲库索引的文件名。它跟着设备走（WebDAV 曲库就存这一个文件），备份时整份带过去。 名字取自 [WebDavLibraryCache]，两边共用一个来源。 */
    private const val LIBRARY_FILE_NAME = WebDavLibraryCache.CACHE_FILE_NAME
    private const val LYRICS_FILE_NAME = WebDavLibraryCache.LYRICS_FILE_NAME
    private const val LYRICS_ENTRY_NAME = "lyrics.ndjson"

    private val COVER_NAME = Regex("^[0-9a-f]{32}\\.[a-z0-9]{1,4}$")
    private val SHARD_NAME = Regex("^[a-z]+/[0-9]{4}-[0-9]{2}-[0-9]{2}\\.ndjson$")
    private val EXTRA_JSON_FILES =
        setOf(
            WORK_COLLECTIONS_NAME,
            AUDIO_CLIPS_NAME,
            CUSTOM_METADATA_NAME,
            NEW_RELEASE_TRACKER_NAME,
            PENDING_PAID_NAME,
            SERIES_ROSTER_NAME,
        )

    /** How much a restore actually put back. */
    class Result(
        val settings: Int,
        val shards: Int,
        val covers: Int,
        val discOverrides: Int = 0,
        val songs: Int = 0,
        /**
         * 恢复完这台设备有 WebDAV 地址却没有口令。备份从不打包口令，从空设置恢复回来的机器因此只有半套 凭据：`WebDavSettings.isConfigured`
         * 只看地址，会照样判定「已配置」，之后每个请求都吃 401。
         */
        val needsWebDavPassword: Boolean = false,
    )

    /**
     * Write the archive into [output], which is expected to come from a user-picked SAF document.
     *
     * @return True if the archive was written completely.
     */
    fun export(context: Context, output: OutputStream, includeCovers: Boolean): Boolean {
        return try {
            val shards = statShards(context)
            val reviews = File(context.filesDir, ReviewStore.FILE_NAME)
            val localDoujin = File(context.filesDir, LocalDoujinStore.FILE_NAME)
            val manualOverride = File(context.filesDir, ManualOverrideStore.FILE_NAME)
            val lyricFrame = File(context.filesDir, LYRIC_FRAME_NAME)
            val lyricQuotes = File(context.filesDir, LYRIC_QUOTE_NAME)
            val covers = if (includeCovers) WebDavCoverCache.coverFiles(context) else emptyList()
            val library = File(context.filesDir, LIBRARY_FILE_NAME)
            ZipOutputStream(output).use { zip ->
                putText(
                    zip,
                    MANIFEST_NAME,
                    manifest(context, shards, reviews.isFile, localDoujin, lyricFrame, covers, library),
                )
                putText(zip, SETTINGS_NAME, settingsJson(context))
                putText(zip, DISC_NAME, discOverridesJson(context))
                if (reviews.isFile) putFile(zip, REVIEWS_NAME, reviews)
                if (localDoujin.isFile && localDoujin.length() > 0L) {
                    putFile(zip, LOCAL_DOUJIN_NAME, localDoujin)
                }
                if (manualOverride.isFile && manualOverride.length() > 0L) {
                    putFile(zip, MANUAL_OVERRIDE_NAME, manualOverride)
                }
                if (lyricFrame.isFile && lyricFrame.length() > 0L) {
                    putFile(zip, LYRIC_FRAME_NAME, lyricFrame)
                }
                if (lyricQuotes.isFile && lyricQuotes.length() > 0L) {
                    putFile(zip, LYRIC_QUOTE_NAME, lyricQuotes)
                }
                for (extraName in EXTRA_JSON_FILES) {
                    val extraFile = File(context.filesDir, extraName)
                    if (extraFile.isFile && extraFile.length() > 0L) {
                        putFile(zip, extraName, extraFile)
                    }
                }
                for ((relative, file) in shards) putFile(zip, STATS_PREFIX + relative, file)
                val subtitleFiles = LocalSubtitleStore(context).allBackupFiles()
                for ((relative, file) in subtitleFiles) {
                    putFile(zip, SUBTITLES_PREFIX + relative, file)
                }
                // 曲库索引是恢复后「平板上有东西可听」的关键：少了它，恢复完只有统计和评价，曲库是空的。
                // 44.9MB 压到 13.2MB，代价可以接受。
                WebDavLibraryBackup.export(zip, library)
                val externalLyrics = File(context.filesDir, LYRICS_FILE_NAME)
                if (externalLyrics.isFile && externalLyrics.length() > 0L) {
                    putFile(zip, LYRICS_ENTRY_NAME, externalLyrics)
                }
                for (cover in covers) putFile(zip, COVERS_PREFIX + cover.name, cover)
            }
            true
        } catch (e: Exception) {
            L.e(e, "Unable to write backup archive")
            runCatching { output.close() }
            false
        }
    }

    /** @return The archive's manifest, or null if [input] is not an Auxio backup. */
    fun peek(input: InputStream): String? {
        return try {
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name == MANIFEST_NAME) {
                        return zip.readBytes().toString(StandardCharsets.UTF_8)
                    }
                    entry = zip.nextEntry
                }
                null
            }
        } catch (e: Exception) {
            L.e(e, "Unable to read backup manifest")
            null
        }
    }

    /**
     * Put everything in [input] back where it came from.
     *
     * Settings and disc overrides land in memory right away (same process shares one
     * SharedPreferences instance), and the caller re-reads the review store and the stats writer
     * afterwards, so nothing here needs a process restart.
     *
     * @return What was restored, or null if the archive could not be read.
     */
    fun restore(context: Context, input: InputStream): Result? {
        return try {
            var settings = 0
            var discOverrides = 0
            var shards = 0
            var covers = 0
            var songs = 0
            // 曲库条目先于封面处理：曲库里的 URL 改写之后，封面文件名要跟着改，
            // 而改名表正是从曲库那一份算出来的。
            val libraryFile = File(context.filesDir, LIBRARY_FILE_NAME)
            val libraryStaged = File(context.filesDir, "$LIBRARY_FILE_NAME.restore")
            val lyricsFile = File(context.filesDir, LYRICS_FILE_NAME)
            val lyricsStaged = File(context.filesDir, "$LYRICS_FILE_NAME.restore")
            var sourcePrefix = ""
            var targetPrefix = ""
            var coverRenames: Map<String, String> = emptyMap()
            var libraryRestored = false
            var lyricsRestored = false
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    when {
                        // 曲库与外置歌词体量较大，不能整个读进内存（手机会 OOM），边读边落暂存文件。
                        entry.name == WebDavLibraryBackup.ENTRY_NAME -> {
                            zip.copyCurrentEntryTo(libraryStaged)
                            libraryRestored = true
                        }
                        entry.name == LYRICS_ENTRY_NAME -> {
                            zip.copyCurrentEntryTo(lyricsStaged)
                            lyricsRestored = true
                        }
                        else -> {
                            val bytes = zip.readBytes()
                            when {
                                entry.name == SETTINGS_NAME ->
                                    settings = applySettings(context, bytes)
                                entry.name == DISC_NAME ->
                                    discOverrides = applyDiscOverrides(context, bytes)
                                entry.name == REVIEWS_NAME ->
                                    writeInto(File(context.filesDir, ReviewStore.FILE_NAME), bytes)
                                entry.name == LOCAL_DOUJIN_NAME ->
                                    writeInto(
                                        File(context.filesDir, LocalDoujinStore.FILE_NAME),
                                        bytes,
                                    )
                                entry.name == MANUAL_OVERRIDE_NAME ->
                                    writeInto(
                                        File(context.filesDir, ManualOverrideStore.FILE_NAME),
                                        bytes,
                                    )
                                entry.name in EXTRA_JSON_FILES ->
                                    writeInto(File(context.filesDir, entry.name), bytes)
                                entry.name.startsWith(STATS_PREFIX) -> {
                                    val relative = entry.name.removePrefix(STATS_PREFIX)
                                    if (SHARD_NAME.matches(relative)) {
                                        val root =
                                            File(context.filesDir, ListenStatsStore.STATS_DIR)
                                        writeInto(File(root, relative), bytes)
                                        shards += 1
                                    } else {
                                        L.w("Skipping unexpected archive entry ${entry.name}")
                                    }
                                }
                                entry.name.startsWith(SUBTITLES_PREFIX) -> {
                                    val relative = entry.name.removePrefix(SUBTITLES_PREFIX)
                                    LocalSubtitleStore(context).restoreBackupFile(relative, bytes)
                                }
                                entry.name.startsWith(COVERS_PREFIX) -> {
                                    val fileName = entry.name.removePrefix(COVERS_PREFIX)
                                    if (COVER_NAME.matches(fileName)) {
                                        writeInto(
                                            File(WebDavCoverCache.coverDir(context), fileName),
                                            bytes,
                                        )
                                        covers += 1
                                    } else {
                                        L.w("Skipping unexpected archive entry ${entry.name}")
                                    }
                                }
                            }
                        }
                    }
                    entry = zip.nextEntry
                }
            }
            if (libraryRestored) {
                // 目标地址取平板自己当前配的服务器地址，而不是手机那台：写回设置时我们会把
                // serverUrl 一并换成本机的，所以曲库里的地址必须跟着换，否则播放会打到别处去。
                targetPrefix =
                    WebDavLibraryBackup.serverPrefixOf(currentServerUrl(context)).orEmpty()
                val meta = WebDavLibraryBackup.readMeta(libraryStaged)
                sourcePrefix = meta.serverPrefix
                coverRenames =
                    WebDavLibraryBackup.restore(
                        libraryStaged,
                        libraryFile,
                        sourcePrefix,
                        targetPrefix,
                    )
                libraryStaged.delete()
                songs = meta.songs
                // 封面改名：地址变了键就变了，不改名的话平板上会一张封面都命不中，只能重下 106MB。
                if (coverRenames.isNotEmpty()) {
                    val dir = WebDavCoverCache.coverDir(context)
                    for ((oldName, newName) in coverRenames) {
                        val old = File(dir, oldName)
                        if (old.exists()) {
                            val target = File(dir, newName)
                            if (!old.renameTo(target)) {
                                old.copyTo(target, overwrite = true)
                                old.delete()
                            }
                        }
                    }
                }
            }
            if (lyricsRestored) {
                WebDavLibraryBackup.restore(
                    lyricsStaged,
                    lyricsFile,
                    sourcePrefix,
                    targetPrefix,
                )
                lyricsStaged.delete()
            }
            Result(settings, shards, covers, discOverrides, songs, needsWebDavPassword(context))
        } catch (e: Exception) {
            L.e(e, "Unable to restore backup archive")
            null
        }
    }

    /**
     * 单独从备份包补回沉浸歌词图片框配置。
     *
     * 图片框配置体量极小（一个 JSON），与整包 [restore] 解耦：调用方在整包恢复之后用同一个 SAF
     * Uri 重开一次输入流再调本方法即可，重复读一次 zip 的成本可忽略。这么做是为了让图片框的
     * 恢复逻辑自洽在一处，不牵动整包恢复的分支结构。
     */
    fun restoreLyricFrame(context: Context, input: InputStream) {
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == LYRIC_FRAME_NAME) {
                    File(context.filesDir, LYRIC_FRAME_NAME).writeBytes(zip.readBytes())
                } else if (entry.name == LYRIC_QUOTE_NAME) {
                    File(context.filesDir, LYRIC_QUOTE_NAME).writeBytes(zip.readBytes())
                }
                entry = zip.nextEntry
            }
        }
    }

    /**
     * 这份备份把 WebDAV 地址带回来了，却没有（也不该有）口令。只在地址像是能用、口令确实为空时才提示。
     *
     * 读的是 [applySettings] 刚写进内存的那份 SharedPreferences：`apply()` 落盘是异步的， 但同一个进程里读到的是新值，不用等闪存。
     */
    private fun needsWebDavPassword(context: Context): Boolean {
        val url = currentServerUrl(context).trim()
        val configured =
            url.startsWith("http://", ignoreCase = true) ||
                url.startsWith("https://", ignoreCase = true)
        if (!configured) return false
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(PASSWORD_KEY, "").isNullOrEmpty()
    }

    /** 本机当前配着的 WebDAV 服务器地址。 */
    private fun currentServerUrl(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(SERVER_URL_KEY, "").orEmpty()
    }

    private fun statShards(context: Context): List<Pair<String, File>> {
        val root = File(context.filesDir, ListenStatsStore.STATS_DIR)
        val out = mutableListOf<Pair<String, File>>()
        for (subdir in listOf(ListenStatsStore.EVENTS_DIR, ListenStatsStore.TIME_DIR)) {
            val files = root.resolve(subdir).listFiles()?.sortedBy { it.name } ?: continue
            for (file in files) {
                if (file.isFile && file.name.endsWith(".ndjson")) {
                    out += "$subdir/${file.name}" to file
                }
            }
        }
        return out
    }

    private fun manifest(
        context: Context,
        shards: List<Pair<String, File>>,
        hasReviews: Boolean,
        localDoujin: File,
        lyricFrame: File,
        covers: List<File>,
        library: File,
    ): String {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val coverBytes = covers.sumOf { it.length() }
        val overridePrefs =
            context.getSharedPreferences(WebDavDiscOverrideManager.PREFS_NAME, Context.MODE_PRIVATE)
        val allOverrides = overridePrefs.all
        val trackOverrides = allOverrides.count { it.key.startsWith(WebDavDiscOverrideManager.TRACK_PREFIX) }
        val discOverrides = allOverrides.size - trackOverrides
        val allSettings = PreferenceManager.getDefaultSharedPreferences(context).all
        // 清单要说明曲库在不在包里 —— 不写这一行的话，用户看到「除歌单都带了」就会以为曲库也在，
        // 恢复完发现是空的就以为恢复失败了。
        val libraryLine =
            if (library.isFile && library.length() > 0L) {
                "曲库索引: 已包含（${library.length()} 字节）"
            } else {
                "曲库索引: 未包含"
            }
        return buildString {
            appendLine("导出时间: $now")
            appendLine("应用版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("备份格式: $FORMAT")
            appendLine(libraryLine)
            appendLine("收听统计: ${shards.size} 个分片")
            appendLine("用户评价: ${if (hasReviews) "有" else "无"}")
            appendLine(
                if (localDoujin.isFile && localDoujin.length() > 0L) {
                    "DLsite 资料库: 已包含（${localDoujin.length()} 字节）"
                } else {
                    "DLsite 资料库: 无"
                }
            )
            val manualOverride = File(context.filesDir, MANUAL_OVERRIDE_NAME)
            appendLine(
                if (manualOverride.isFile && manualOverride.length() > 0L) {
                    "手改字段（金额/日期/系列）: 已包含（${manualOverride.length()} 字节）"
                } else {
                    "手改字段（金额/日期/系列）: 无"
                }
            )
            appendLine(if (lyricFrame.isFile) "歌词图片框配置: 已包含" else "歌词图片框配置: 无")
            appendLine("设置: ${allSettings.size} 项（密码类已打码）")
            appendLine("音轨/碟号纠偏: 碟号 $discOverrides 条 · 音轨号 $trackOverrides 条")
            appendLine(if (covers.isEmpty()) "封面: 未包含" else "封面: ${covers.size} 张（$coverBytes 字节）")
            append("播放列表: 未包含")
        }
    }

    private fun settingsJson(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return buildString {
            append("{\"format\":").append(FORMAT).append(",\"values\":{")
            var first = true
            for ((key, value) in prefs.all.toSortedMap()) {
                // 跟着设备走的设置不进包：另一台设备上它没有意义，还会引发副作用。
                if (key in DEVICE_LOCAL_KEYS) continue
                if (!first) append(',')
                first = false
                append(NdJson.quote(key)).append(':').append(tagged(key, value))
            }
            append("}}")
        }
    }

    /** 手动分碟纠偏存在另一份 SharedPreferences 里，默认那份装不到它，所以单独走一个条目。 键是 `[专辑uid]:[曲目uid]`，值只有 Int。 */
    private fun discOverridesJson(context: Context): String {
        val prefs =
            context.getSharedPreferences(WebDavDiscOverrideManager.PREFS_NAME, Context.MODE_PRIVATE)
        return buildString {
            append("{\"format\":").append(FORMAT).append(",\"values\":{")
            var first = true
            for ((key, value) in prefs.all.toSortedMap()) {
                val disc = value as? Int ?: continue
                if (!first) append(',')
                first = false
                append(NdJson.quote(key)).append(':').append(disc)
            }
            append("}}")
        }
    }

    /** 只覆盖备份里出现过的键，不删备份之后新增的纠偏——和 [applySettings] 一个口径， 恢复不该顺手抹掉它没见过的东西。 */
    private fun applyDiscOverrides(context: Context, bytes: ByteArray): Int {
        val text = bytes.toString(StandardCharsets.UTF_8)
        val values =
            runCatching { NdJson.parseObject(text)["values"] as? Map<*, *> }.getOrNull() ?: return 0
        val editor =
            context
                .getSharedPreferences(WebDavDiscOverrideManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
        var applied = 0
        for ((key, value) in values) {
            // NdJson 把数值留成字面量字符串，这里按字符串取回 Int
            val disc = value?.toString()?.toIntOrNull() ?: continue
            editor.putInt(key.toString(), disc)
            applied += 1
        }
        editor.apply()
        return applied
    }

    private fun isSecretKey(key: String): Boolean =
        SECRET_KEY_PARTS.any { key.lowercase(Locale.US).contains(it) }

    /**
     * Preferences are heterogeneous and typed on the way back in, so every value carries the class
     * it was read as. An untagged number would come back as a Long and break a later getInt.
     */
    private fun tagged(key: String, value: Any?): String {
        if (isSecretKey(key)) return "[\"R\",null]"
        return when (value) {
            is Boolean -> "[\"B\",${if (value) "true" else "false"}]"
            is Int -> "[\"I\",\"$value\"]"
            is Long -> "[\"L\",\"$value\"]"
            is Float -> "[\"F\",\"$value\"]"
            is Set<*> ->
                "[\"T\",[" +
                    value.filterIsInstance<String>().joinToString(",") { NdJson.quote(it) } +
                    "]]"
            is String -> "[\"S\",${NdJson.quote(value)}]"
            else -> "[\"R\",null]"
        }
    }

    private fun applySettings(context: Context, bytes: ByteArray): Int {
        val text = bytes.toString(StandardCharsets.UTF_8)
        val values =
            runCatching { NdJson.parseObject(text)["values"] as? Map<*, *> }.getOrNull() ?: return 0
        val editor = PreferenceManager.getDefaultSharedPreferences(context).edit()
        var applied = 0
        for ((rawKey, rawValue) in values) {
            val key = rawKey.toString()
            // 跟着设备走的设置与敏感凭据键均不导入：防止篡改备份包向设备注入凭据（CWE-522）。
            if (key in DEVICE_LOCAL_KEYS || isSecretKey(key)) continue
            val taggedValue = rawValue as? List<*> ?: continue
            val payload = taggedValue.getOrNull(1)
            when (taggedValue.getOrNull(0)) {
                "B" -> {
                    editor.putBoolean(key, payload == true)
                    applied += 1
                }
                "I" -> {
                    val number = payload?.toString()?.toIntOrNull()
                    if (number != null) {
                        editor.putInt(key, number)
                        applied += 1
                    }
                }
                "L" -> {
                    val number = payload?.toString()?.toLongOrNull()
                    if (number != null) {
                        editor.putLong(key, number)
                        applied += 1
                    }
                }
                "F" -> {
                    val number = payload?.toString()?.toFloatOrNull()
                    if (number != null) {
                        editor.putFloat(key, number)
                        applied += 1
                    }
                }
                "S" -> {
                    if (payload is String) {
                        editor.putString(key, payload)
                        applied += 1
                    }
                }
                "T" -> {
                    if (payload is List<*>) {
                        editor.putStringSet(key, payload.filterIsInstance<String>().toSet())
                        applied += 1
                    }
                }
            }
        }
        editor.apply()
        return applied
    }

    private fun writeInto(file: File, bytes: ByteArray) {
        val dir = file.parentFile
        dir?.mkdirs()
        val temp = File(dir, "${file.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    /**
     * 把 ZIP 里当前这一条目流式写到 [target]。
     *
     * 曲库条目有 44.9MB，`readBytes()` 整个读进内存手机会 OOM，所以这里按块搬。
     */
    private fun ZipInputStream.copyCurrentEntryTo(target: File) {
        target.parentFile?.mkdirs()
        val buffer = ByteArray(64 * 1024)
        target.outputStream().use { out ->
            while (true) {
                val read = read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
        }
    }

    private fun putText(zip: ZipOutputStream, name: String, content: String) =
        putBytes(zip, name, content.toByteArray(StandardCharsets.UTF_8))

    private fun putFile(zip: ZipOutputStream, name: String, file: File) =
        putBytes(zip, name, file.readBytes())

    private fun putBytes(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }
}
