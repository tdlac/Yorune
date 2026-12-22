/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteClient.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav.doujin

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.webdav.NdJson

/** Thrown when every site and every retry failed; the caller reports it instead of a blank card. */
internal class DlsiteFetchException(message: String) : Exception(message)

/**
 * DLsite's public API and work pages, with the identity the PC's fetcher uses.
 *
 * This client never carries the WebDAV Authorization header: it talks to dlsite.com, not to the
 * user's share, and sending the share's credentials to a third party would leak them.
 */
internal class DlsiteClient(
    private val http: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
) {
    /**
     * @param finalUrl DLsite 跟随 3xx 后的最终地址。发售后换号的作品会把旧 product_id 重定向到 新号（实测 RJ01735453 →
     *   RJ01716374），调用方据此把旧号关联到新号再取完整数据。
     */
    class Result(val code: Int, val body: String, val finalUrl: String = "")

    private val throttle = Mutex()
    private var lastRequestAt = 0L

    /**
     * One GET, retried on 429/5xx. DLsite rate limits by IP and the phone shares it with nothing
     * else, so a single sequential lane with a one-second floor is enough.
     */
    suspend fun get(url: String, acceptJson: Boolean = false): Result {
        val (code, bytes, finalUrl) = fetchRaw(url, acceptJson)
        return Result(code, bytes?.toString(Charsets.UTF_8).orEmpty(), finalUrl)
    }

    /** The same GET, but the raw bytes — the cover image is not text. */
    suspend fun getBytes(url: String): Pair<Int, ByteArray?> {
        val (code, bytes, _) = fetchRaw(url, acceptJson = false)
        return code to bytes
    }

    private suspend fun fetchRaw(
        url: String,
        acceptJson: Boolean,
    ): Triple<Int, ByteArray?, String> =
        withContext(Dispatchers.IO) {
            var lastError = "unknown"
            for (attempt in 0 until MAX_RETRIES) {
                throttle.withLock {
                    val wait = MIN_INTERVAL_MS - (System.currentTimeMillis() - lastRequestAt)
                    if (wait > 0) {
                        delay(wait)
                    }
                    lastRequestAt = System.currentTimeMillis()
                }
                val request =
                    Request.Builder()
                        .url(url)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", if (acceptJson) ACCEPT_JSON else ACCEPT_HTML)
                        .header("Accept-Language", "zh-CN,zh;q=0.9,ja;q=0.8,en;q=0.7")
                        .header("Cache-Control", "max-age=0")
                        .header("Referer", "https://www.dlsite.com/")
                        .header("Cookie", "adultchecked=1; locale=zh-cn")
                        .build()
                var retryDelay = BACKOFF_MS * (1 shl attempt)
                val result: Triple<Int, ByteArray?, String>? =
                    try {
                        http.newCall(request).execute().use { response ->
                            val code = response.code
                            if (code == 429 || code in 500..599) {
                                lastError = "HTTP $code"
                                val retryAfter = response.header("Retry-After")?.toLongOrNull()
                                if (retryAfter != null) {
                                    retryDelay = minOf(retryAfter, 60L) * 1000
                                }
                                null
                            } else {
                                // 跟随重定向后的 request.url 才是作品真正所在的 product_id。
                                Triple(
                                    code,
                                    response.body?.bytes(),
                                    response.request.url.toString(),
                                )
                            }
                        }
                    } catch (e: Exception) {
                        lastError = e.message ?: e.javaClass.simpleName
                        null
                    }
                if (result != null) {
                    return@withContext result
                }
                if (attempt < MAX_RETRIES - 1) {
                    delay(retryDelay)
                }
            }
            throw DlsiteFetchException("$lastError $url")
        }

    /**
     * `product.json` only honors `keyword` and `title_id`; anything else is ignored and the
     * response falls back to the newest 50 works. `keyword=<RJ>` also treats the number as a number
     * and returns neighbours, so a hit is decided by [apiProduct] comparing product_id character by
     * character -- never by "the response was non-empty".
     */
    suspend fun apiSearch(
        queries: Map<String, String>,
        site: String,
        limit: Int,
    ): List<Map<String, Any?>> {
        val builder = "https://www.dlsite.com/$site/api/=/product.json".toHttpUrl().newBuilder()
        for ((key, value) in queries) {
            builder.addQueryParameter(key, value)
        }
        builder.addQueryParameter("limit", limit.toString()).addQueryParameter("page", "1")
        val result = get(builder.build().toString(), acceptJson = true)
        if (result.code != 200) {
            throw DlsiteFetchException("HTTP ${result.code} ${builder.build()}")
        }
        return asList(parseJson(result.body, builder.build().toString()))
    }

    /**
     * The authoritative record for one code, or null when at least one site responded without an
     * exact match. Throws [DlsiteFetchException] when every site fails at the transport/HTTP layer.
     */
    suspend fun apiProduct(
        code: String,
        log: (String) -> Unit = {},
    ): Pair<Map<String, Any?>?, String?> {
        var anyHttpResponse = false
        var lastError: String? = null
        for (site in SITES) {
            val items =
                try {
                    apiSearch(mapOf("keyword" to code), site, 50)
                } catch (e: DlsiteFetchException) {
                    lastError = e.message
                    log("API [$site] 失败：${e.message}")
                    continue
                }
            anyHttpResponse = true
            val exact =
                items.firstOrNull {
                    (it["product_id"] as? String).orEmpty().uppercase() == code.uppercase()
                }
            if (exact != null) {
                return exact to site
            }
            if (items.isNotEmpty() && items.size != 50) {
                log("[$site] 返回 ${items.size} 条但无精确回显，视为未命中")
            }
        }
        val err = lastError
        if (!anyHttpResponse && err != null) {
            throw DlsiteFetchException(err)
        }
        return null to null
    }

    private fun parseJson(body: String, url: String): Any? {
        val direct = runCatching { NdJson.parse(body) }.getOrNull()
        if (direct != null) {
            return direct
        }
        // DLsite sometimes wraps the JSON in an HTML error page; the payload is still in there.
        val embedded = EMBEDDED_JSON.find(body)?.value
        if (embedded != null) {
            val parsed = runCatching { NdJson.parse(embedded) }.getOrNull()
            if (parsed != null) {
                return parsed
            }
        }
        throw DlsiteFetchException("响应不是 JSON（$url）")
    }

    private fun asList(data: Any?): List<Map<String, Any?>> {
        val raw: List<Any?> =
            when (data) {
                is List<*> -> data
                is Map<*, *> -> {
                    var inner: Any? = null
                    for (key in listOf("product", "results", "data", "work_list")) {
                        val value = data[key]
                        if (value is List<*> || value is Map<*, *>) {
                            inner = value
                            break
                        }
                    }
                    when (inner) {
                        is List<*> -> inner
                        is Map<*, *> -> listOf(inner)
                        else -> listOf(data)
                    }
                }
                else -> emptyList<Any?>()
            }
        return raw.filterIsInstance<Map<*, *>>().map { entry ->
            @Suppress("UNCHECKED_CAST")
            entry as Map<String, Any?>
        }
    }

    companion object {
        val SITES = listOf("girls", "home", "maniax")
        private const val MAX_RETRIES = 3
        private const val MIN_INTERVAL_MS = 1000L
        private const val BACKOFF_MS = 1500L
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Safari/537.36"
        private const val ACCEPT_HTML =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp," +
                "image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7"
        private const val ACCEPT_JSON = "application/json,text/plain;q=0.9,*/*;q=0.8"
        private val EMBEDDED_JSON =
            Regex("[\\[{][^\\x00-\\x08\\x0B-\\x1F]{200,}[\\]}]", RegexOption.DOT_MATCHES_ALL)

        fun workUrl(code: String, site: String): String =
            "https://www.dlsite.com/$site/work/=/product_id/$code.html"

        /** 从作品页/API 的最终 URL 里取出 product_id（RJ/BJ…）；取不到返回 null。 */
        fun codeFromUrl(url: String): String? =
            Regex("""(?:RJ|BJ|VJ|RE)\d{6,8}""", RegexOption.IGNORE_CASE)
                .find(url)
                ?.value
                ?.uppercase()
    }
}
