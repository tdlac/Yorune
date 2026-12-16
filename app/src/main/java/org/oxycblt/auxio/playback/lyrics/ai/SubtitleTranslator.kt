/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleTranslator.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ai

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.lyricToSrtText

class TranslateFatalException(message: String) : RuntimeException(message)

/**
 * OpenAI 兼容 API 字幕翻译引擎（针对女性向 / 乙女抓马特化，采用行号保轴分批协议）。
 */
@Singleton
class SubtitleTranslator @Inject constructor(private val settings: SubtitleAiSettings) {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followSslRedirects(false)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** 拉取服务端可用模型列表（`GET {baseUrl}/models`）。 */
    fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> = runCatching {
        val cleanBase = normalizeBaseUrl(baseUrl)
        require(cleanBase.isNotEmpty()) { "请先填写 API 地址" }
        val reqBuilder = Request.Builder().url("$cleanBase/models").get()
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw TranslateFatalException("认证失败（HTTP ${resp.code}），请检查 API Key")
            }
            if (!resp.isSuccessful) {
                throw IOException("拉取模型列表失败（HTTP ${resp.code}）：${body.take(180)}")
            }
            val obj = JSONObject(body)
            val data = obj.optJSONArray("data") ?: JSONArray()
            val models = ArrayList<String>(data.length())
            for (i in 0 until data.length()) {
                val id = data.optJSONObject(i)?.optString("id")?.trim().orEmpty()
                if (id.isNotEmpty()) models.add(id)
            }
            models.distinct().sorted()
        }
    }

    /** 发送最小测试请求校验 API 地址、Key 与模型连通性。 */
    fun testConnection(baseUrl: String, apiKey: String, model: String): Result<String> =
        runCatching {
            val cleanBase = normalizeBaseUrl(baseUrl)
            require(cleanBase.isNotEmpty()) { "请先填写 API 地址" }
            require(apiKey.isNotBlank()) { "请先填写 API Key" }
            require(model.isNotBlank()) { "请先填写或选择模型名称" }
            val reply =
                callChatCompletion(
                    baseUrl = cleanBase,
                    apiKey = apiKey.trim(),
                    model = model.trim(),
                    systemPrompt = "你是一个翻译助手。",
                    userPrompt = "只回复“连接正常”四个字。",
                    maxTokens = 32,
                )
            reply.trim().ifBlank { "连接正常" }
        }

    /**
     * 将原文 [Lyric] 分批保轴翻译为简体中文 SRT 文本。
     *
     * @param workContext 可选的作品简介/声优/角色参考信息（来自 DLsite 本地元数据）。
     */
    suspend fun translateToSrt(
        source: Lyric,
        workContext: String?,
        onProgress: (doneLines: Int, totalLines: Int, statusText: String) -> Unit,
        checkCancelled: () -> Boolean,
    ): String {
        val baseUrl = normalizeBaseUrl(settings.translateBaseUrl)
        val apiKey = settings.translateApiKey.trim()
        val model = settings.translateModel.trim()
        if (baseUrl.isEmpty() || apiKey.isEmpty() || model.isEmpty()) {
            throw TranslateFatalException("尚未配置翻译 API（地址、Key 或模型为空），请先前往设置页配置")
        }

        val lines = source.lines
        if (lines.isEmpty()) {
            throw TranslateFatalException("原字幕内容为空，无法翻译")
        }

        val systemPrompt = settings.effectiveSystemPrompt
        val batches = buildBatches(lines)
        val translatedMap = HashMap<Int, String>(lines.size)

        for ((batchIdx, range) in batches.withIndex()) {
            if (checkCancelled()) throw CancellationException("用户已取消翻译")
            onProgress(
                translatedMap.size,
                lines.size,
                "AI 翻译中（第 ${batchIdx + 1}/${batches.size} 批）…",
            )

            val userPrompt =
                buildBatchUserPrompt(
                    allLines = lines,
                    startIdx = range.first,
                    endExclusive = range.last + 1,
                    workContext = workContext,
                )
            val rawReply =
                callWithRetry(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    checkCancelled = checkCancelled,
                    onRetryStatus = { msg -> onProgress(translatedMap.size, lines.size, msg) },
                )
            val parsed = parseIndexedOutput(rawReply, range.first + 1, range.last + 1)
            translatedMap.putAll(parsed)

            // 缺失行自动小批补翻 1 次
            val missing = (range.first..range.last).filter { !translatedMap.containsKey(it + 1) }
            if (missing.isNotEmpty() && !checkCancelled()) {
                onProgress(
                    translatedMap.size,
                    lines.size,
                    "补全第 ${batchIdx + 1}/${batches.size} 批遗漏台词（${missing.size} 行）…",
                )
                val repairPrompt = buildRepairPrompt(lines, missing, workContext)
                runCatching {
                    val repairReply =
                        callWithRetry(
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            model = model,
                            systemPrompt = systemPrompt,
                            userPrompt = repairPrompt,
                            checkCancelled = checkCancelled,
                            onRetryStatus = { msg -> onProgress(translatedMap.size, lines.size, msg) },
                        )
                    for ((lineNo, text) in parseIndexedOutput(repairReply, 1, lines.size)) {
                        if (lineNo - 1 in missing) {
                            translatedMap[lineNo] = text
                        }
                    }
                }
            }
        }

        onProgress(lines.size, lines.size, "翻译完成，正在生成字幕…")

        val translatedLines =
            lines.mapIndexed { idx, line ->
                val trans = translatedMap[idx + 1]?.trim()
                val finalText =
                    if (!trans.isNullOrEmpty()) trans else line.text.trim()
                LyricLine(timeMs = line.timeMs, text = finalText)
            }
        return lyricToSrtText(Lyric(translatedLines))
    }

    private fun buildBatches(lines: List<LyricLine>): List<IntRange> {
        val result = ArrayList<IntRange>()
        var start = 0
        while (start < lines.size) {
            var end = start
            var chars = 0
            while (end < lines.size && (end - start) < MAX_LINES_PER_BATCH) {
                val len = lines[end].text.length
                if (end > start && chars + len > MAX_CHARS_PER_BATCH) break
                chars += len
                end++
            }
            result.add(start until end)
            start = end
        }
        return result
    }

    private fun buildBatchUserPrompt(
        allLines: List<LyricLine>,
        startIdx: Int,
        endExclusive: Int,
        workContext: String?,
    ): String {
        val sb = StringBuilder()
        if (!workContext.isNullOrBlank()) {
            sb.append("【作品参考信息（仅供理解人设与听写纠错，切勿输出）】\n")
            sb.append(workContext.trim()).append("\n\n")
        }

        val prevStart = (startIdx - CONTEXT_LINES).coerceAtLeast(0)
        if (prevStart < startIdx) {
            sb.append("【只读上文参考（切勿输出）】\n")
            for (i in prevStart until startIdx) {
                sb.append(allLines[i].text.trim()).append('\n')
            }
            sb.append('\n')
        }

        sb.append("【待翻译台词（请逐行按 `行号|简体中文译文` 输出）】\n")
        for (i in startIdx until endExclusive) {
            sb.append(i + 1).append('|').append(allLines[i].text.trim()).append('\n')
        }

        val nextEnd = (endExclusive + CONTEXT_LINES).coerceAtMost(allLines.size)
        if (endExclusive < nextEnd) {
            sb.append("\n【只读下文参考（切勿输出）】\n")
            for (i in endExclusive until nextEnd) {
                sb.append(allLines[i].text.trim()).append('\n')
            }
        }
        return sb.toString()
    }

    private fun buildRepairPrompt(
        allLines: List<LyricLine>,
        missingIndices: List<Int>,
        workContext: String?,
    ): String {
        val sb = StringBuilder()
        if (!workContext.isNullOrBlank()) {
            sb.append("【作品参考信息（仅供理解，切勿输出）】\n")
            sb.append(workContext.trim()).append("\n\n")
        }
        sb.append("【请补全以下缺失行号的简体中文翻译，严格按 `行号|译文` 输出】\n")
        for (idx in missingIndices) {
            sb.append(idx + 1).append('|').append(allLines[idx].text.trim()).append('\n')
        }
        return sb.toString()
    }

    private fun parseIndexedOutput(raw: String, minLineNo: Int, maxLineNo: Int): Map<Int, String> {
        val out = LinkedHashMap<Int, String>()
        val cleaned =
            raw.replace("\r\n", "\n")
                .replace('\r', '\n')
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("```") }

        for (line in cleaned) {
            val match = INDEXED_LINE_RE.matchEntire(line) ?: continue
            val no = match.groupValues[1].toIntOrNull() ?: continue
            if (no !in minLineNo..maxLineNo) continue
            val text = match.groupValues[2].trim()
            if (text.isNotEmpty()) {
                out[no] = text
            }
        }
        return out
    }

    private suspend fun callWithRetry(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        checkCancelled: () -> Boolean,
        onRetryStatus: (String) -> Unit,
    ): String {
        var lastError: Throwable? = null
        for (attempt in 0..MAX_RETRIES) {
            if (checkCancelled()) throw CancellationException("用户已取消翻译")
            try {
                return callChatCompletion(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: TranslateFatalException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                if (attempt < MAX_RETRIES) {
                    val waitSec = (attempt + 1) * 3
                    onRetryStatus("接口波动/限流，${waitSec}s 后自动重试（${attempt + 1}/$MAX_RETRIES）…")
                    var waited = 0L
                    while (waited < waitSec * 1000L) {
                        if (checkCancelled()) throw CancellationException("用户已取消翻译")
                        delay(250L)
                        waited += 250L
                    }
                }
            }
        }
        throw lastError ?: IOException("翻译请求失败")
    }

    private fun callChatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int? = null,
    ): String {
        val messages =
            JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))

        val payload =
            JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("temperature", 0.35)
                .put("stream", false)
        if (maxTokens != null) {
            payload.put("max_tokens", maxTokens)
        }

        val req =
            Request.Builder()
                .url("$baseUrl/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

        httpClient.newCall(req).execute().use { resp ->
            val code = resp.code
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                classifyAndThrow(code, rawBody)
            }
            val obj =
                runCatching { JSONObject(rawBody) }
                    .getOrElse { throw IOException("API 返回非 JSON：${rawBody.take(160)}") }
            val err = obj.optJSONObject("error")
            if (err != null) {
                classifyAndThrow(code, err.toString())
            }
            val choices = obj.optJSONArray("choices")
            val content =
                choices
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
            if (content.isBlank()) {
                throw IOException("模型返回内容为空")
            }
            return content
        }
    }

    private fun classifyAndThrow(code: Int, rawBody: String): Nothing {
        val lower = rawBody.lowercase(Locale.ROOT)
        if (code == 401 || code == 403 || AUTH_MARKERS.any { lower.contains(it) }) {
            throw TranslateFatalException("API 认证失败（HTTP $code），请检查 API Key 是否有效")
        }
        if (code == 451 || INSPECTION_MARKERS.any { lower.contains(it) }) {
            throw TranslateFatalException("内容触发平台安全审核拦截，建议更换其他翻译平台或模型")
        }
        if (QUOTA_MARKERS.any { lower.contains(it) }) {
            throw TranslateFatalException("平台余额/额度已耗尽，已自动停止翻译以防风控")
        }
        if (code in 400..499 && code != 408 && code != 429) {
            throw TranslateFatalException("API 请求参数或模型错误（HTTP $code）：${rawBody.take(180)}")
        }
        throw IOException("API 响应异常（HTTP $code）：${rawBody.take(180)}")
    }

    internal fun normalizeBaseUrl(raw: String): String {
        var s = raw.trim().trimEnd('/')
        if (s.endsWith("/chat/completions", ignoreCase = true)) {
            s = s.substring(0, s.length - "/chat/completions".length).trimEnd('/')
        }
        if (s.isEmpty()) return ""
        val parsed =
            s.toHttpUrlOrNull()
                ?: throw TranslateFatalException("API 地址格式无效，请检查是否包含 https://")
        if (parsed.scheme.equals("http", ignoreCase = true) && !isPrivateOrLocalHost(parsed.host)) {
            throw TranslateFatalException(
                "出于安全考虑，公网翻译 API 仅允许 HTTPS 地址（局域网/本机地址允许 HTTP）"
            )
        }
        return s
    }

    internal fun isPrivateOrLocalHost(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT).trim('[', ']')
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local")) return true
        val parts = h.split('.')
        if (parts.size == 4) {
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val (a, b, _, _) = octets
            if (a == 10) return true
            if (a == 192 && b == 168) return true
            if (a == 172 && b in 16..31) return true
        }
        return false
    }

    companion object {
        private const val MAX_LINES_PER_BATCH = 45
        private const val MAX_CHARS_PER_BATCH = 1400
        private const val CONTEXT_LINES = 4
        private const val MAX_RETRIES = 3

        private val INDEXED_LINE_RE = Regex("^\\s*(\\d+)\\s*[|｜]\\s*(.+)$")

        private val AUTH_MARKERS =
            listOf("invalid_api_key", "invalid api key", "incorrect api key", "authentication failed")
        private val INSPECTION_MARKERS =
            listOf("data_inspection_failed", "inappropriate content", "content_filter")
        private val QUOTA_MARKERS =
            listOf(
                "insufficient_quota",
                "insufficient balance",
                "quota exceeded",
                "arrearage",
                "额度不足",
                "余额不足",
            )
    }
}
