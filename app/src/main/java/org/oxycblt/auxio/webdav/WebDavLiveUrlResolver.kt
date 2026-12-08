/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLiveUrlResolver.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav

import java.net.URLDecoder
import java.text.Normalizer
import java.time.Duration
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber as L

object WebDavLiveUrlResolver {
    private val RJ_CODE_REGEX = Regex("""(?i)(?:RJ|BJ|VJ|RE)\d{6,8}""")
    private val CONFLICT_SUFFIX_REGEX = Regex("""\s*\(\d+\)\s*$""")

    private const val SCORE_EXACT = 0
    private const val SCORE_UNICODE_FORM = 1
    private const val SCORE_CONFLICT_SUFFIX = 2
    private const val SCORE_REPACKAGED = 3

    val resolverOkHttpClient: OkHttpClient by lazy {
        org.oxycblt.auxio.playback.service.WebDavDataSource.defaultOkHttpClient
            .newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .readTimeout(Duration.ofSeconds(5))
            .callTimeout(Duration.ofSeconds(6))
            .build()
    }

    data class PropfindEntry(val href: String, val isCollection: Boolean)

    internal fun unescapeXml(s: String): String =
        s.replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace(Regex("&(#[0-9]+|#x[0-9a-fA-F]+);")) { m ->
                val g = m.value.removeSurrounding("&", ";").removePrefix("#")
                runCatching {
                        if (g.startsWith("x", ignoreCase = true)) {
                            String(Character.toChars(Integer.parseInt(g.substring(1), 16)))
                        } else {
                            String(Character.toChars(g.toInt()))
                        }
                    }
                    .getOrDefault(m.value)
            }
            .replace("&amp;", "&") // 必须最后

    fun parsePropfindXml(xml: String): List<PropfindEntry> {
        val responses =
            Regex("""(?s)<(?:[a-zA-Z0-9]+:)?response[\s>](.*?)<\/(?:[a-zA-Z0-9]+:)?response>""")
                .findAll(xml)
        val list = mutableListOf<PropfindEntry>()
        for (res in responses) {
            val content = res.groupValues[1]
            val hrefMatch =
                Regex("""(?s)<(?:[a-zA-Z0-9]+:)?href>(.*?)<\/(?:[a-zA-Z0-9]+:)?href>""")
                    .find(content)
            val rawHref = hrefMatch?.groupValues?.get(1)?.trim() ?: continue
            val href = unescapeXml(rawHref)
            val isCollection =
                Regex("""<(?:[a-zA-Z0-9]+:)?collection[\s\/>]""").containsMatchIn(content)
            list.add(PropfindEntry(href, isCollection))
        }
        return list
    }

    /**
     * 文件名与目标名的一致程度，越小越可信；null 表示不相干。
     *
     * 网盘同步客户端把冲突文件改名而不是覆盖，于是同一个目录里会同时留下 `曲名.flac` 与 `曲名 (1).flac`；
     * 作者重新封装时又会把整张专辑换成别的容器。这两类改名都不是「这首歌没了」，所以认，但排在同名之后， 免得目录里真有同名兄弟时抢掉精确匹配。
     */
    internal fun fileNameScore(entryName: String, targetName: String): Int? {
        if (entryName == targetName) return SCORE_EXACT
        if (sameUnderUnicode(entryName, targetName)) return SCORE_UNICODE_FORM

        val (entryStem, entryExt) = splitFileName(entryName)
        val (targetStem, targetExt) = splitFileName(targetName)
        val entryBase = stripConflictSuffix(entryStem)
        val targetBase = stripConflictSuffix(targetStem)
        if (entryBase.isEmpty() || targetBase.isEmpty()) return null
        if (entryBase != targetBase && !sameUnderUnicode(entryBase, targetBase)) return null

        return if (entryExt.equals(targetExt, ignoreCase = true)) {
            SCORE_CONFLICT_SUFFIX
        } else if (entryExt.isNotEmpty() && targetExt.isNotEmpty()) {
            SCORE_REPACKAGED
        } else {
            null
        }
    }

    fun fileNameMatches(entryName: String, targetName: String): Boolean =
        fileNameScore(entryName, targetName) != null

    private fun sameUnderUnicode(a: String, b: String): Boolean =
        Normalizer.normalize(a, Normalizer.Form.NFC) ==
            Normalizer.normalize(b, Normalizer.Form.NFC) ||
            Normalizer.normalize(a, Normalizer.Form.NFD) ==
                Normalizer.normalize(b, Normalizer.Form.NFD)

    /** 扩展名从最后一个点起；开头的点属于文件名（`.hidden`），不当成扩展名。 */
    private fun splitFileName(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot + 1)
    }

    /** 网盘冲突尾缀：`曲名 (1)`；不带空格的 `曲名(2)` 也认，连套两层的也剥干净。 */
    private fun stripConflictSuffix(stem: String): String {
        var current = stem
        while (true) {
            val stripped = current.replace(CONFLICT_SUFFIX_REGEX, "")
            if (stripped == current) return current
            current = stripped
        }
    }

    /** 从路径段列表中正向查找第一个（最外层）包含 RJ 码的目录段，返回 (段索引, RJ 码大写) */
    fun findAlbumSegment(segments: List<String>): Pair<Int, String>? {
        val dirSegments = segments.dropLast(1)
        for (i in dirSegments.indices) {
            val decodedSeg =
                runCatching { URLDecoder.decode(dirSegments[i], "UTF-8") }
                    .getOrDefault(dirSegments[i])
            val match = RJ_CODE_REGEX.find(decodedSeg)
            if (match != null) {
                if (i != segments.size - 2) {
                    L.w(
                        "findAlbumSegment: selected non-immediate album segment $i ($decodedSeg) out of ${segments.size} segments (expected ${segments.size - 2}) for RJ code ${match.value}"
                    )
                }
                return Pair(i, match.value.uppercase())
            }
        }
        return null
    }

    fun matchAlbumEntry(entries: List<PropfindEntry>, rjCode: String): PropfindEntry? {
        return entries.firstOrNull { entry ->
            entry.isCollection &&
                RJ_CODE_REGEX.find(
                        runCatching { URLDecoder.decode(entry.href, "UTF-8") }
                            .getOrDefault(entry.href)
                    )
                    ?.value
                    ?.equals(rjCode, ignoreCase = true) == true
        }
    }

    fun matchFileEntry(entries: List<PropfindEntry>, targetFileName: String): PropfindEntry? {
        var best: PropfindEntry? = null
        var bestScore = Int.MAX_VALUE
        for (entry in entries) {
            if (entry.isCollection) continue
            val entryFileName =
                runCatching {
                        URLDecoder.decode(entry.href.trimEnd('/').substringAfterLast('/'), "UTF-8")
                    }
                    .getOrDefault("")
            val score = fileNameScore(entryFileName, targetFileName) ?: continue
            if (score < bestScore) {
                bestScore = score
                best = entry
            }
        }
        return best
    }

    fun resolveUrlFromXml(
        cachedUrl: String,
        parentListingXml: String,
        targetDirListingXml: String,
    ): String? {
        val httpUrl = cachedUrl.toHttpUrlOrNull() ?: return null
        val segments = httpUrl.pathSegments
        if (segments.size < 2) return null

        val targetFileName =
            runCatching { URLDecoder.decode(segments.last(), "UTF-8") }
                .getOrDefault(segments.last())

        val (albumSegIndex, rjCode) = findAlbumSegment(segments) ?: return null

        val parentEntries = parsePropfindXml(parentListingXml)
        val matchedAlbumEntry = matchAlbumEntry(parentEntries, rjCode) ?: return null

        val realAlbumUrl = httpUrl.resolve(matchedAlbumEntry.href) ?: return null

        val subDirs = segments.subList(albumSegIndex + 1, segments.size - 1)
        var resolvedParentDirUrl = realAlbumUrl
        for (sub in subDirs) {
            val subClean = runCatching { URLDecoder.decode(sub, "UTF-8") }.getOrDefault(sub)
            resolvedParentDirUrl =
                resolvedParentDirUrl.newBuilder().addPathSegment(subClean).build()
        }

        val targetEntries = parsePropfindXml(targetDirListingXml)
        val matchedFileEntry = matchFileEntry(targetEntries, targetFileName) ?: return null

        val finalFileName =
            runCatching {
                    URLDecoder.decode(
                        matchedFileEntry.href.trimEnd('/').substringAfterLast('/'),
                        "UTF-8",
                    )
                }
                .getOrDefault(targetFileName)

        return resolvedParentDirUrl.newBuilder().addPathSegment(finalFileName).build().toString()
    }

    private fun fetchPropfindXml(url: String, authHeader: String?, client: OkHttpClient): String? {
        val req =
            Request.Builder()
                .url(url)
                .method("PROPFIND", ByteArray(0).toRequestBody(null))
                .header("Depth", "1")
                .apply { if (authHeader != null) header("Authorization", authHeader) }
                .build()
        return runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 207 || resp.isSuccessful) {
                        resp.body?.string()
                    } else null
                }
            }
            .getOrNull()
    }

    suspend fun resolveLiveUrl(
        url: String,
        authHeader: String?,
        client: OkHttpClient = resolverOkHttpClient,
    ): String? {
        return runCatching {
                val httpUrl = url.toHttpUrlOrNull() ?: return null
                val segments = httpUrl.pathSegments
                if (segments.size < 2) return null

                val (albumSegIndex, rjCode) = findAlbumSegment(segments) ?: return null

                val parentBuilder = httpUrl.newBuilder()
                for (i in (segments.size - 1) downTo albumSegIndex) {
                    parentBuilder.removePathSegment(i)
                }
                val parentUrl =
                    parentBuilder.build().toString().let { if (!it.endsWith('/')) "$it/" else it }

                val parentXml =
                    fetchPropfindXml(parentUrl, authHeader, client)
                        ?: run {
                            L.w("Failed to PROPFIND parent dir for 404 URL: $parentUrl")
                            return null
                        }

                val parentEntries = parsePropfindXml(parentXml)
                val matchedAlbumEntry =
                    matchAlbumEntry(parentEntries, rjCode)
                        ?: run {
                            L.w(
                                "No matching album directory found for rjCode $rjCode in $parentUrl"
                            )
                            return null
                        }

                var targetDirHttpUrl = httpUrl.resolve(matchedAlbumEntry.href) ?: return null
                val subDirs = segments.subList(albumSegIndex + 1, segments.size - 1)
                for (sub in subDirs) {
                    val subClean = runCatching { URLDecoder.decode(sub, "UTF-8") }.getOrDefault(sub)
                    targetDirHttpUrl =
                        targetDirHttpUrl.newBuilder().addPathSegment(subClean).build()
                }
                val targetDirUrl =
                    targetDirHttpUrl.toString().let { if (!it.endsWith('/')) "$it/" else it }

                val targetDirXml =
                    fetchPropfindXml(targetDirUrl, authHeader, client)
                        ?: run {
                            L.w("Failed to PROPFIND target dir for 404 URL: $targetDirUrl")
                            return null
                        }

                val finalUrl = resolveUrlFromXml(url, parentXml, targetDirXml)
                if (finalUrl != null && finalUrl != url) {
                    L.i("Successfully resolved 404 URL from $url to $finalUrl")
                }
                finalUrl
            }
            .getOrElse { e ->
                L.w(e, "Exception during live URL resolution for $url")
                null
            }
    }
}
