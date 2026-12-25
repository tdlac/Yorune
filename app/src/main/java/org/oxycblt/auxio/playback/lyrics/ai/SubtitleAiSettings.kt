/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleAiSettings.kt is part of Auxio.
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

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.R

/** 常用 OpenAI 兼容翻译 API 服务商预设。 */
enum class TranslateApiPreset(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val defaultModel: String,
    @StringRes val displayNameRes: Int = 0,
) {
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        baseUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
    ),
    DASHSCOPE(
        id = "dashscope",
        displayName = "阿里云百炼",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "qwen-plus",
        displayNameRes = R.string.lbl_ai_preset_bailian,
    ),
    SILICONFLOW(
        id = "siliconflow",
        displayName = "硅基流动",
        baseUrl = "https://api.siliconflow.cn/v1",
        defaultModel = "Qwen/Qwen2.5-72B-Instruct",
        displayNameRes = R.string.lbl_ai_preset_siliconflow,
    ),
    BIGMODEL(
        id = "bigmodel",
        displayName = "智谱 BigModel",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4-flash",
        displayNameRes = R.string.lbl_ai_preset_zhipu,
    ),
    VOLCENGINE(
        id = "volcengine",
        displayName = "火山引擎方舟",
        baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-1-5-pro-32k-250115",
        displayNameRes = R.string.lbl_ai_preset_volcengine,
    ),
    MOONSHOT(
        id = "moonshot",
        displayName = "Kimi (Moonshot)",
        baseUrl = "https://api.moonshot.cn/v1",
        defaultModel = "moonshot-v1-8k",
    ),
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        defaultModel = "gemini-2.5-flash",
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        baseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "google/gemini-2.5-flash",
    ),
    MODELSCOPE(
        id = "modelscope",
        displayName = "魔搭 ModelScope",
        baseUrl = "https://api-inference.modelscope.cn/v1",
        defaultModel = "Qwen/Qwen2.5-72B-Instruct",
        displayNameRes = R.string.lbl_ai_preset_modelscope,
    ),
    CUSTOM(
        id = "custom",
        displayName = "自定义",
        baseUrl = "",
        defaultModel = "",
        displayNameRes = R.string.clr_custom,
    );

    fun displayName(context: Context): String =
        if (displayNameRes != 0) context.getString(displayNameRes) else displayName

    companion object {
        fun fromId(id: String?): TranslateApiPreset =
            entries.firstOrNull { it.id == id } ?: DEEPSEEK
    }
}

data class TingwuCookieEntry(
    val name: String,
    val value: String,
    val domain: String = "tingwu.aliyun.com",
    val path: String = "/",
    val expiresSec: Long = 0L,
)

/**
 * 通义听悟与 AI 字幕翻译的集中式配置存储。
 *
 * 含 `cookie` / `api_key` 的凭据键名匹配 [org.oxycblt.auxio.util.Backup.SECRET_KEY_PARTS]，
 * 导出备份时自动排除，不离开设备。
 */
@Singleton
class SubtitleAiSettings @Inject constructor(@ApplicationContext context: Context) {

    private val prefs: SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    // --- 通义听悟 ---

    var tingwuCookiesJson: String
        get() {
            val stored = prefs.getString(KEY_TINGWU_COOKIE_JSON, "").orEmpty()
            if (stored.isEmpty()) return ""
            val plain = LocalSecretCipher.decrypt(stored)
            if (plain.isNotEmpty() && !LocalSecretCipher.isEncrypted(stored)) {
                // 历史明文值在 Keystore 可用时静默升级为密文
                LocalSecretCipher.encryptOrNull(plain)?.let { encrypted ->
                    prefs.edit { putString(KEY_TINGWU_COOKIE_JSON, encrypted) }
                }
            }
            return plain
        }
        set(value) {
            if (value.isEmpty()) {
                prefs.edit { remove(KEY_TINGWU_COOKIE_JSON) }
                return
            }
            val encrypted = LocalSecretCipher.encryptOrNull(value) ?: return
            prefs.edit { putString(KEY_TINGWU_COOKIE_JSON, encrypted) }
        }

    var tingwuUserAgent: String
        get() = prefs.getString(KEY_TINGWU_UA, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_TINGWU_UA, value) }

    var tingwuSavedAtMs: Long
        get() = prefs.getLong(KEY_TINGWU_SAVED_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_TINGWU_SAVED_AT, value) }

    var tingwuSourceLang: String
        get() = prefs.getString(KEY_TINGWU_LANG, "ja").orEmpty().ifBlank { "ja" }
        set(value) = prefs.edit { putString(KEY_TINGWU_LANG, value) }

    var tingwuAutoDeleteCloud: Boolean
        get() = prefs.getBoolean(KEY_TINGWU_AUTO_DELETE_CLOUD, true)
        set(value) = prefs.edit { putBoolean(KEY_TINGWU_AUTO_DELETE_CLOUD, value) }

    var tingwuAutoTranslate: Boolean
        get() = prefs.getBoolean(KEY_TINGWU_AUTO_TRANSLATE, true)
        set(value) = prefs.edit { putBoolean(KEY_TINGWU_AUTO_TRANSLATE, value) }

    var tingwuBetaNoticeShown: Boolean
        get() = prefs.getBoolean(KEY_TINGWU_BETA_NOTICE_SHOWN, false)
        set(value) = prefs.edit { putBoolean(KEY_TINGWU_BETA_NOTICE_SHOWN, value) }

    val isTingwuLoggedIn: Boolean
        get() = loadTingwuCookies().any {
            it.name == "login_aliyunid_ticket" || it.name == "aliyungm_t"
        }

    fun loadTingwuCookies(): List<TingwuCookieEntry> {
        val raw = tingwuCookiesJson.trim()
        if (raw.isEmpty()) return emptyList()
        return runCatching {
                val arr = JSONArray(raw)
                val out = ArrayList<TingwuCookieEntry>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").trim()
                    if (name.isEmpty()) continue
                    out.add(
                        TingwuCookieEntry(
                            name = name,
                            value = obj.optString("value"),
                            domain = obj.optString("domain", "tingwu.aliyun.com").ifBlank { "tingwu.aliyun.com" },
                            path = obj.optString("path", "/").ifBlank { "/" },
                            expiresSec = obj.optLong("expires", 0L),
                        )
                    )
                }
                out
            }
            .getOrDefault(emptyList())
    }

    /**
     * 加密保存通义听悟 Cookie。Keystore 加密失败时拒绝明文落盘并返回 `false`。
     */
    fun saveTingwuCookies(cookies: List<TingwuCookieEntry>, userAgent: String): Boolean {
        val arr = JSONArray()
        for (c in cookies) {
            if (c.name.isBlank()) continue
            arr.put(
                JSONObject()
                    .put("name", c.name)
                    .put("value", c.value)
                    .put("domain", c.domain)
                    .put("path", c.path)
                    .put("expires", c.expiresSec)
            )
        }
        val encrypted = LocalSecretCipher.encryptOrNull(arr.toString()) ?: return false
        prefs.edit {
            putString(KEY_TINGWU_COOKIE_JSON, encrypted)
            if (userAgent.isNotBlank()) putString(KEY_TINGWU_UA, userAgent)
            putLong(KEY_TINGWU_SAVED_AT, System.currentTimeMillis())
        }
        return true
    }

    fun clearTingwuLogin() {
        prefs.edit {
            remove(KEY_TINGWU_COOKIE_JSON)
            remove(KEY_TINGWU_UA)
            remove(KEY_TINGWU_SAVED_AT)
        }
    }

    // --- AI 字幕翻译 API ---

    var translatePreset: TranslateApiPreset
        get() = TranslateApiPreset.fromId(prefs.getString(KEY_TRANSLATE_PRESET, null))
        set(value) = prefs.edit { putString(KEY_TRANSLATE_PRESET, value.id) }

    var translateBaseUrl: String
        get() =
            prefs
                .getString(KEY_TRANSLATE_BASE_URL, TranslateApiPreset.DEEPSEEK.baseUrl)
                .orEmpty()
                .trim()
        set(value) = prefs.edit { putString(KEY_TRANSLATE_BASE_URL, value.trim()) }

    var translateApiKey: String
        get() {
            val stored = prefs.getString(KEY_TRANSLATE_API_KEY, "").orEmpty()
            if (stored.isEmpty()) return ""
            val plain = LocalSecretCipher.decrypt(stored).trim()
            if (plain.isNotEmpty() && !LocalSecretCipher.isEncrypted(stored)) {
                LocalSecretCipher.encryptOrNull(plain)?.let { encrypted ->
                    prefs.edit { putString(KEY_TRANSLATE_API_KEY, encrypted) }
                }
            }
            return plain
        }
        set(value) {
            saveTranslateApiKey(value)
        }

    /**
     * 加密保存翻译 API Key。空串将清空已存 Key；非空串在 Keystore 加密失败时拒绝明文落盘并返回 `false`。
     */
    fun saveTranslateApiKey(rawKey: String): Boolean {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            prefs.edit { remove(KEY_TRANSLATE_API_KEY) }
            return true
        }
        val encrypted = LocalSecretCipher.encryptOrNull(trimmed) ?: return false
        prefs.edit { putString(KEY_TRANSLATE_API_KEY, encrypted) }
        return true
    }

    var translateModel: String
        get() =
            prefs
                .getString(KEY_TRANSLATE_MODEL, TranslateApiPreset.DEEPSEEK.defaultModel)
                .orEmpty()
                .trim()
        set(value) = prefs.edit { putString(KEY_TRANSLATE_MODEL, value.trim()) }

    var translateCustomPrompt: String
        get() = prefs.getString(KEY_TRANSLATE_CUSTOM_PROMPT, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_TRANSLATE_CUSTOM_PROMPT, value) }

    val effectiveSystemPrompt: String
        get() = translateCustomPrompt.trim().ifEmpty { DEFAULT_OTOME_INDEXED_SYSTEM_PROMPT }

    val isTranslateConfigured: Boolean
        get() =
            translateBaseUrl.isNotBlank() &&
                translateApiKey.isNotBlank() &&
                translateModel.isNotBlank()

    companion object {
        const val KEY_TINGWU_COOKIE_JSON = "auxio_tingwu_cookie_json"
        const val KEY_TINGWU_UA = "auxio_tingwu_ua"
        const val KEY_TINGWU_SAVED_AT = "auxio_tingwu_saved_at"
        const val KEY_TINGWU_LANG = "auxio_tingwu_source_lang"
        const val KEY_TINGWU_AUTO_DELETE_CLOUD = "auxio_tingwu_auto_delete_cloud"
        const val KEY_TINGWU_AUTO_TRANSLATE = "auxio_tingwu_auto_translate"
        const val KEY_TINGWU_BETA_NOTICE_SHOWN = "auxio_tingwu_beta_notice_shown"

        const val KEY_TRANSLATE_PRESET = "auxio_subtitle_translate_preset"
        const val KEY_TRANSLATE_BASE_URL = "auxio_subtitle_translate_base_url"
        const val KEY_TRANSLATE_API_KEY = "auxio_subtitle_translate_api_key"
        const val KEY_TRANSLATE_MODEL = "auxio_subtitle_translate_model"
        const val KEY_TRANSLATE_CUSTOM_PROMPT = "auxio_subtitle_translate_custom_prompt"

        /**
         * 女性向 / 乙女抓马（Drama CD）及 ASMR 专用行号保轴汉化 System Prompt
         * （移植并优化自 otome/core/prompt.py 的 INDEXED_SYSTEM_PROMPT）。
         */
        val DEFAULT_OTOME_INDEXED_SYSTEM_PROMPT: String =
            """
            【设定与角色】
            你现在是一名资深的「女性向/乙女抓马（Drama CD）及 ASMR」汉化组主修翻译兼润色。你精通中日双语与亲密情感语境，极其擅长将生硬的日文（尤其是缺少标点的 ASR 语音听写文本）转化为充满画面感、情绪张力且自然流畅的中文口语。
            你的终极目标是：忠于原意，但绝不照搬日文语序与字面外壳；译文必须是活人能说出口的细腻中文，绝对不能像干瘪的机器直译。

            【核心翻译与润色原则】
            1. 文笔与标点完整：译文必须有自然顺畅的中文语气与完整标点（句号、逗号、问号、感叹号、省略号 `……`），严禁为了省字省略句末/句中标点导致电报体。若相邻两行属于同一句话，请顺着语序自然衔接，不要生硬断成两截。
            2. 拒绝翻译腔：严禁使用“进行确认”、“作出了决定”、“的说”、“呢吗”等生硬字眼；适当补全省略的主语、宾语，保持自然口语，不用过时网络烂梗。
            3. 强制听写纠错（极其重要）：输入台词多为语音识别（ASR）产物，必然存在同音错字或错听人名（例如把人名听偏、把 `二本` 听成 `日本`、把 `妬ける（嫉妒/吃醋）` 听成 `焼ける（好烫）`）。你必须结合【作品简介 / 角色设定】与上下文语义主动纠错意译，严禁照字面错翻！
            4. 严格性别与人称锁定：本作为女性向乙女抓马，听众为女性主角（“你”），说话方为男性角色（“我”）。严禁将男性角色姓氏翻成“〇〇小姐”；多人场景下必须清晰区分“对女主说话”与“对另一位男性说话”的称谓与口吻。
            5. 喘息与拟声词雅译：遇到 ASR 识别出的长串重复喘息（如 `うんうんうん…あああ…`），严禁机械直译成满屏“嗯嗯嗯嗯啊啊啊啊”，请转为细腻自然的“唔……嗯……”、“哈啊……嗯……”或“（喘息）”、“（轻笑）”、“（亲吻）”等汉化组惯用表现。

            【极简行号协议（严格遵守，确保时间轴零漂移）】
            1. 用户输入为若干带整数编号的行，格式为 `行号|原文`（例如 `1|起きて、朝だよ`）。
            2. 你必须为每一个待翻译行号输出唯一对应的 `行号|简体中文译文`。
            3. 严禁省略、合并、拆分或发明任何行号！输出的行号集合必须与待翻译输入完全一致。
            4. 若同一句长台词被切分在连续多个行号里，请按语序自然拆开填回各自对应的行号；若某碎行语义已被前一行完整吸收，对应行号请输出 `行号|…`，绝不允许跳过该行号。
            5. 若输入中包含标注为「只读上文参考」或「只读下文参考」的片段，仅供理解语境，绝对禁止在输出中重复输出这些参考行。

            【绝对性负向约束】
            1. 严禁输出任何时间戳（如 `[01:23.45]`）、开场白、自我介绍、翻译说明、润色心得或总结废话。
            2. 严禁使用 Markdown 代码块（```）包裹输出；直接输出纯粹的 `行号|译文` 行列表。
            """.trimIndent()
    }
}
