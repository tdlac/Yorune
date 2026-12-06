/*
 * Copyright (c) 2026 Auxio Project
 * LyricRepository.kt is part of Auxio.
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

import android.util.LruCache
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavLibraryCache
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.musikr.Song
import timber.log.Timber as L

@Singleton
class LyricRepository
@Inject
constructor(
    private val webDavSettings: WebDavSettings,
    private val webDavLibraryCache: WebDavLibraryCache,
) {
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

    // 内存缓存：Key 为 Song 的 uid 字符串，最大缓存 100 首歌曲的歌词
    private val cache = LruCache<String, Lyric>(100)

    private val _currentLyric = MutableStateFlow<Lyric?>(null)
    val currentLyric: StateFlow<Lyric?> = _currentLyric.asStateFlow()

    private val _currentLyricLine = MutableStateFlow<LyricLine?>(null)
    val currentLyricLine: StateFlow<LyricLine?> = _currentLyricLine.asStateFlow()

    private val _nextLyricLine = MutableStateFlow<LyricLine?>(null)
    val nextLyricLine: StateFlow<LyricLine?> = _nextLyricLine.asStateFlow()

    fun updateCurrentLyric(lyric: Lyric?) {
        _currentLyric.value = lyric
    }

    fun updateCurrentLine(current: LyricLine?, next: LyricLine? = null) {
        _currentLyricLine.value = current
        _nextLyricLine.value = next
    }

    suspend fun getLyric(song: Song): Lyric =
        withContext(Dispatchers.IO) {
            val cacheKey = song.uid.toString()
            cache.get(cacheKey)?.let {
                return@withContext it
            }

            val uriString = song.uri.toString()
            val isCloud139 = Cloud139Url.isCloud139Url(uriString)
            val isNetwork =
                !isCloud139 &&
                    (uriString.startsWith("http://", ignoreCase = true) ||
                        uriString.startsWith("https://", ignoreCase = true))

            var lyric: Lyric? = null

            // 策略 0：移动云盘直连同名字幕（避免向虚拟域名 cmcloud139.internal 发 HTTP 请求）
            if (isCloud139) {
                lyric = fetchCloud139SidecarLyric(uriString, song.name.raw)
            }

            // 策略 1：同名网络字幕优先（复合后缀 Track1.wav.vtt 先于去后缀 Track1.vtt；
            // 全程在 encodedPathSegments 上操作，解码后再编码会把 %25/%20 二次编码）
            if (isNetwork) {
                val auth = resolveAuthHeader()
                for ((url, ext) in deriveLyricCandidates(uriString)) {
                    val req =
                        Request.Builder()
                            .url(url)
                            .apply { if (auth != null) header("Authorization", auth) }
                            .build()

                    try {
                        client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val bodyString = resp.body?.string()
                                if (!bodyString.isNullOrBlank()) {
                                    val parsed = parseLyricBody(bodyString, ext)
                                    if (parsed.isNotEmpty) {
                                        lyric = parsed
                                        L.d(
                                            "Loaded remote .$ext for ${song.name.raw} from $url (${parsed.lines.size} lines)"
                                        )
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        L.w(e, "Failed to fetch remote lyric from $url")
                    }
                    if (lyric != null && lyric!!.isNotEmpty) break
                }
            }

            // 策略 2：本地同名字幕文件
            if (!isNetwork && song.uri.scheme == "file") {
                val path = song.uri.path
                if (path != null) {
                    val audioFile = java.io.File(path)
                    val parent = audioFile.parentFile
                    if (parent != null) {
                        for ((name, ext) in lyricCandidateNames(audioFile.name)) {
                            val lyricFile = java.io.File(parent, name)
                            if (!lyricFile.exists() || !lyricFile.isFile) continue
                            try {
                                val parsed = parseLyricBody(lyricFile.readText(), ext)
                                if (parsed.isNotEmpty) {
                                    lyric = parsed
                                    L.d(
                                        "Loaded local .$ext for ${song.name.raw} from ${lyricFile.path} (${parsed.lines.size} lines)"
                                    )
                                    break
                                }
                            } catch (e: Exception) {
                                L.w(e, "Failed to read local lyric: ${lyricFile.path}")
                            }
                        }
                    }
                }
            }

            // 策略 3：内嵌歌词回退
            if (lyric == null || lyric!!.isEmpty) {
                // 冷启动从缓存恢复的库只带歌词的字节位置，正文按 span 懒读；song.lyrics 只有刚扫完那一次有值
                val embeddedLyrics =
                    (song as? WebDavSong)?.let { webDavLibraryCache.readLyrics(it) }
                if (!embeddedLyrics.isNullOrBlank()) {
                    val parsed = LrcParser.parse(embeddedLyrics)
                    if (parsed.isNotEmpty) {
                        lyric = parsed
                        L.d(
                            "Loaded embedded lyrics for ${song.name.raw} (${parsed.lines.size} lines)"
                        )
                    }
                }
            }

            val result = lyric ?: Lyric(emptyList())
            cache.put(cacheKey, result)
            result
        }

    private suspend fun fetchCloud139SidecarLyric(virtualUri: String, songName: String?): Lyric? {
        val cloud139 = Cloud139Client.instance ?: return null
        val relPath = Cloud139Url.extractRelativePath(virtualUri).trim('/')
        if (relPath.isEmpty()) return null
        val fileName = relPath.substringAfterLast('/')
        val relDir = relPath.substringBeforeLast('/', "")
        val rootPrefix = webDavSettings.cloud139RootPath.trim().trim('/')
        val fullDir =
            listOf(rootPrefix, relDir).filter { it.isNotEmpty() }.joinToString("/").let {
                if (it.isEmpty()) "/" else "/$it"
            }
        val entries =
            runCatching {
                    val folderId = cloud139.resolvePathToFolderId(fullDir)
                    cloud139.listAllEntries(folderId)
                }
                .getOrNull() ?: return null
        val entryByLowerName =
            entries
                .asSequence()
                .filter { !it.isFolder }
                .associateBy { it.name.lowercase() }
        for ((candidateName, ext) in lyricCandidateNames(fileName)) {
            val match = entryByLowerName[candidateName.lowercase()] ?: continue
            val downloadUrl =
                runCatching { cloud139.getDownloadUrl(match.fileId) }.getOrNull() ?: continue
            val bodyString =
                runCatching {
                        client.newCall(Request.Builder().url(downloadUrl).build()).execute().use {
                            resp ->
                            if (resp.isSuccessful) resp.body?.string() else null
                        }
                    }
                    .getOrNull()
            if (!bodyString.isNullOrBlank()) {
                val parsed = parseLyricBody(bodyString, ext)
                if (parsed.isNotEmpty) {
                    L.d("Loaded Cloud139 .$ext for $songName (${parsed.lines.size} lines)")
                    return parsed
                }
            }
        }
        return null
    }

    private fun resolveAuthHeader(): String? {
        val u = webDavSettings.username
        val p = webDavSettings.password
        return if (u.isNotBlank() || p.isNotBlank()) {
            Credentials.basic(u, p)
        } else null
    }
}

// 候选顺序：复合后缀全名（Track1.wav.lrc/.vtt/.srt/.txt）→ 去后缀同名（Track1.lrc/…）。
// 只改写最后一个路径段；必须走 encodedPathSegments + encodedPath，解码后再编码会把 %25/%20 二次编码
internal fun deriveLyricCandidates(uriString: String): List<Pair<String, String>> {
    val httpUrl =
        uriString.toHttpUrlOrNull()
            ?: return lyricCandidateNames(uriString.substringAfterLast('/')).map { (name, ext) ->
                uriString.substringBeforeLast('/', "") + "/" + name to ext
            }
    val encodedSegments = httpUrl.encodedPathSegments
    if (encodedSegments.isEmpty()) return emptyList()
    val lastSeg = encodedSegments.last()
    val dotIdx = lastSeg.lastIndexOf('.')
    val stem = if (dotIdx > 0) lastSeg.substring(0, dotIdx) else lastSeg
    val prefix = encodedSegments.dropLast(1)
    val candidates = mutableListOf<Pair<String, String>>()
    if (dotIdx > 0) {
        for (ext in LYRIC_EXTS) candidates.add("$lastSeg.$ext" to ext)
    }
    for (ext in LYRIC_EXTS) candidates.add("$stem.$ext" to ext)
    return candidates
        .distinctBy { it.first }
        .map { (name, ext) ->
            httpUrl
                .newBuilder()
                .encodedPath("/" + (prefix + name).joinToString("/"))
                .build()
                .toString() to ext
        }
}

internal val LYRIC_EXTS = listOf("lrc", "vtt", "srt", "txt")

internal fun lyricCandidateNames(audioFileName: String): List<Pair<String, String>> {
    val dotIdx = audioFileName.lastIndexOf('.')
    val stem = if (dotIdx > 0) audioFileName.substring(0, dotIdx) else audioFileName
    val candidates = mutableListOf<Pair<String, String>>()
    if (dotIdx > 0) {
        for (ext in LYRIC_EXTS) candidates.add("$audioFileName.$ext" to ext)
    }
    for (ext in LYRIC_EXTS) candidates.add("$stem.$ext" to ext)
    return candidates.distinctBy { it.first }
}
