/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139AuthClient.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import android.os.Build
import android.util.Base64
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.oxycblt.auxio.settings.WebDavSettings
import timber.log.Timber as L

/**
 * 中国移动云盘官方 IDaaS 授权与取票客户端（基于官方 cm-cloud-manage v2.0.4 / IDaaS_AUT_KMS_v3.1.1 协议）。
 *
 * 授权流程：
 * 1. 首次调用 [ensureTicket] 时，如本机无 `accessToken`，服务端返回 `103001` 与 `authPageUrl` + `uuid`。
 * 2. 设置页打开 `authPageUrl` 让用户在浏览器 / 移动云盘 App 中点击同意授权。
 * 3. 用户确认后再次调用 [ensureTicket]，携带保存的 `uuid` 换取长期 `accessToken` 与短期 `creditToken`。
 * 4. 后续每次业务调用自动复用有效 `creditToken`，到期前 60 秒或遇鉴权失效码时静默刷新，无需重复扫码或手抄 Cookie。
 */
class Cloud139AuthClient(
    private val webDavSettings: WebDavSettings,
    private val httpClient: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build(),
) {
    sealed interface AuthResult {
        data class Authorized(
            val creditToken: String,
            val expiresAtMs: Long,
            val clawUid: String,
        ) : AuthResult

        data class NeedsUserAuth(
            val authPageUrl: String,
            val uuid: String,
        ) : AuthResult

        data class Error(
            val code: String,
            val message: String,
        ) : AuthResult
    }

    private val mutex = Mutex()
    private val random = SecureRandom()

    private val rsaPublicKey: PublicKey by lazy {
        val cleaned =
            EMBEDDED_PUBLIC_KEY_PEM
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("\\s".toRegex(), "")
        val decoded = Base64.decode(cleaned, Base64.DEFAULT)
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(decoded))
    }

    /**
     * 获取当前可用的短期业务票据 `creditToken`。
     *
     * @param forceRefresh 为 true 时忽略本地缓存的短期票据，强制通过 `preAuth` 重新换票。
     * @param forcedAuth 为 true 时强制重新发起用户授权流程（用于切换账号或重新授权）。
     */
    suspend fun ensureTicket(
        forceRefresh: Boolean = false,
        forcedAuth: Boolean = false,
    ): AuthResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val clawUid = webDavSettings.getOrCreateCloud139ClawUid()
                val nowMs = System.currentTimeMillis()

                if (!forceRefresh && !forcedAuth) {
                    val cachedToken = webDavSettings.cloud139CreditToken
                    val cachedExpiry = webDavSettings.cloud139CreditTokenExpiresAtMs
                    if (
                        cachedToken.isNotBlank() &&
                            cachedExpiry > nowMs + TICKET_REFRESH_MARGIN_MS
                    ) {
                        return@withContext AuthResult.Authorized(
                            creditToken = cachedToken,
                            expiresAtMs = cachedExpiry,
                            clawUid = clawUid,
                        )
                    }
                }

                val traceId = UUID.randomUUID().toString()
                val timestamp = makeTimestamp()
                val sign =
                    sha256Base64(
                        CLIENT_ID +
                            INTERFACE_VERSION +
                            timestamp +
                            traceId +
                            clawUid +
                            SKILL_ID +
                            SKILL_NAME +
                            DEV_ID
                    )

                val accessToken = webDavSettings.cloud139AccessToken
                val authUuid = webDavSettings.cloud139AuthUuid
                val params = resolvePreAuthParams(accessToken, authUuid, forcedAuth)

                val payload =
                    JSONObject().apply {
                        put("clawUid", clawUid)
                        put("skillId", SKILL_ID)
                        put("skillName", SKILL_NAME)
                        put("devId", DEV_ID)
                        put("strategyId", STRATEGY_ID)
                        put("templateId", TEMPLATE_ID)
                        put("scopeIds", DEFAULT_SCOPE_IDS.joinToString(","))
                        put("sign", sign)
                        if (params.sendAccessToken != null) {
                            put("accessToken", params.sendAccessToken)
                        } else if (params.sendUuid != null) {
                            put("uuid", params.sendUuid)
                        }
                        put("osType", "linux")
                        put("osVersion", "Android ${Build.VERSION.RELEASE ?: "14"}")
                        put("hostName", (Build.MODEL ?: "ANDROID").uppercase(Locale.ROOT))
                        put("cpuId", Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
                        put("agentPlatformPath", "")
                        put("agentPlatform", "")
                        put("forcedAuth", params.wireForcedAuth)
                    }

                val envelope =
                    runCatching { encryptEnvelope(payload) }
                        .getOrElse { e ->
                            L.e(e, "Cloud139 digital envelope encryption failed")
                            return@withContext AuthResult.Error("200013", "数字信封加密失败: ${e.message}")
                        }

                val reqBody = envelope.toString().toRequestBody(JSON_MEDIA_TYPE)
                val req =
                    Request.Builder()
                        .url(TOKEN_SERVICE_BASE_URL + PRE_AUTH_PATH)
                        .post(reqBody)
                        .header("clientId", CLIENT_ID)
                        .header("timestamp", timestamp)
                        .header("interfaceVersion", INTERFACE_VERSION)
                        .header("sdkVersion", SDK_VERSION)
                        .header("traceId", traceId)
                        .header("encryptType", "SHA-256")
                        .header("Content-Type", "application/json")
                        .build()

                val responseBody =
                    try {
                        httpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                return@withContext AuthResult.Error(
                                    resp.code.toString(),
                                    "IDaaS 请求失败 (HTTP ${resp.code})",
                                )
                            }
                            resp.body?.string().orEmpty()
                        }
                    } catch (e: Exception) {
                        L.w(e, "Cloud139 preAuth network error")
                        return@withContext AuthResult.Error("200005", "网络异常: ${e.message}")
                    }

                val json =
                    runCatching { JSONObject(responseBody) }
                        .getOrElse {
                            return@withContext AuthResult.Error("200007", "IDaaS 响应解析失败")
                        }

                val resultCode = json.optString("resultCode")
                val desc = json.optString("desc", "")
                val data = json.optJSONObject("data")

                when (resultCode) {
                    "103000" -> {
                        val serverAccessToken = data?.optString("accessToken").orEmpty()
                        val creditToken = data?.optString("creditToken").orEmpty().trim()
                        if (creditToken.isBlank()) {
                            return@withContext AuthResult.Error("200007", "取票响应缺少 creditToken")
                        }
                        val expireSec = parseExpireSeconds(data?.opt("expireTime"))
                        val cappedMs =
                            minOf(expireSec * 1000L, TICKET_MAX_AGE_MS)
                                .coerceAtLeast(60_000L)
                        val expiresAtMs = System.currentTimeMillis() + cappedMs

                        val finalAccessToken =
                            serverAccessToken.ifBlank { webDavSettings.cloud139AccessToken }
                        webDavSettings.saveCloud139Auth(
                            accessToken = finalAccessToken,
                            authUuid = "",
                            creditToken = creditToken,
                            creditTokenExpiresAtMs = expiresAtMs,
                        )
                        AuthResult.Authorized(
                            creditToken = creditToken,
                            expiresAtMs = expiresAtMs,
                            clawUid = clawUid,
                        )
                    }

                    "103001" -> {
                        val newUuid = data?.optString("uuid").orEmpty()
                        val authPageUrl = data?.optString("authPageUrl").orEmpty()
                        if (newUuid.isBlank() || authPageUrl.isBlank()) {
                            return@withContext AuthResult.Error("103001", "服务端未返回授权链接")
                        }
                        webDavSettings.saveCloud139Auth(
                            accessToken = "",
                            authUuid = newUuid,
                            creditToken = "",
                            creditTokenExpiresAtMs = 0L,
                        )
                        AuthResult.NeedsUserAuth(authPageUrl = authPageUrl, uuid = newUuid)
                    }

                    RESULT_CODE_AUTH_PENDING -> {
                        AuthResult.Error(
                            RESULT_CODE_AUTH_PENDING,
                            "授权尚未完成，请在浏览器中完成移动云盘授权或重新打开授权页",
                        )
                    }

                    else -> {
                        if (params.checkingPendingUuid) {
                            // 待确认的 authUuid 已被服务端拒绝（如已过期），自动清理避免再次登录卡死
                            webDavSettings.saveCloud139Auth(
                                accessToken = "",
                                authUuid = "",
                                creditToken = "",
                                creditTokenExpiresAtMs = 0L,
                            )
                        }
                        AuthResult.Error(
                            resultCode.ifBlank { "200008" },
                            desc.ifBlank { "IDaaS 授权失败 ($resultCode)" },
                        )
                    }
                }
            }
        }

    /** 仅清除本地短期票据缓存，保留长期 accessToken。 */
    fun invalidateShortTicket() {
        webDavSettings.saveCloud139Auth(
            accessToken = webDavSettings.cloud139AccessToken,
            authUuid = webDavSettings.cloud139AuthUuid,
            creditToken = "",
            creditTokenExpiresAtMs = 0L,
        )
    }

    /** 解除远端授权绑定并清理本地凭据（对应官方 auth revoke -> logout 顺序）。 */
    suspend fun unbindAndLogout(): Boolean =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val accessToken = webDavSettings.cloud139AccessToken
                val clawUid = webDavSettings.getOrCreateCloud139ClawUid()
                var remoteOk = false
                if (accessToken.isNotBlank()) {
                    runCatching {
                        val traceId = UUID.randomUUID().toString()
                        val timestamp = makeTimestamp()
                        val sign =
                            sha256Base64(
                                CLIENT_ID +
                                    INTERFACE_VERSION +
                                    timestamp +
                                    traceId +
                                    clawUid +
                                    SKILL_ID +
                                    DEV_ID
                            )
                        val payload =
                            JSONObject().apply {
                                put("clawUid", clawUid)
                                put("skillId", SKILL_ID)
                                put("devId", DEV_ID)
                                put("strategyId", STRATEGY_ID)
                                put("accessToken", accessToken)
                                put("scopeIds", DEFAULT_SCOPE_IDS.joinToString(","))
                                put("sign", sign)
                            }
                        val envelope = encryptEnvelope(payload)
                        val req =
                            Request.Builder()
                                .url(TOKEN_SERVICE_BASE_URL + UNBINDING_PATH)
                                .post(envelope.toString().toRequestBody(JSON_MEDIA_TYPE))
                                .header("clientId", CLIENT_ID)
                                .header("timestamp", timestamp)
                                .header("interfaceVersion", INTERFACE_VERSION)
                                .header("sdkVersion", SDK_VERSION)
                                .header("traceId", traceId)
                                .header("encryptType", "SHA-256")
                                .header("Content-Type", "application/json")
                                .build()
                        httpClient.newCall(req).execute().use { resp ->
                            remoteOk = resp.isSuccessful
                        }
                    }.onFailure { L.w(it, "Cloud139 remote unbind failed; clearing local auth anyway") }
                }
                webDavSettings.clearCloud139Auth()
                remoteOk
            }
        }

    private fun encryptEnvelope(payload: JSONObject): JSONObject {
        val aesKey = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val plaintext = payload.toString().toByteArray(Charsets.UTF_8)

        val aesCipher = Cipher.getInstance("AES/GCM/NoPadding")
        aesCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        val encryptedData = aesCipher.doFinal(plaintext)

        val encryptedKey = rsaOaepEncrypt(aesKey)
        val encryptedIv = rsaOaepEncrypt(iv)

        return JSONObject().apply {
            put("reqdata", Base64.encodeToString(encryptedData, Base64.NO_WRAP))
            put("encrypted", Base64.encodeToString(encryptedKey, Base64.NO_WRAP))
            put("encryptedIV", Base64.encodeToString(encryptedIv, Base64.NO_WRAP))
        }
    }

    private fun rsaOaepEncrypt(input: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
        val spec =
            OAEPParameterSpec(
                "SHA-256",
                "MGF1",
                MGF1ParameterSpec.SHA256,
                PSource.PSpecified.DEFAULT,
            )
        cipher.init(Cipher.ENCRYPT_MODE, rsaPublicKey, spec)
        return cipher.doFinal(input)
    }

    private fun sha256Base64(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    private fun makeTimestamp(): String {
        val now = System.currentTimeMillis()
        val prefix = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date(now))
        val millis = (now % 1000).toString().padStart(3, '0')
        return prefix + millis
    }

    private fun parseExpireSeconds(raw: Any?): Long {
        val parsed =
            when (raw) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull()
                else -> null
            }
        return if (parsed != null && parsed > 0L) parsed else (TICKET_MAX_AGE_MS / 1000L)
    }

    internal data class PreAuthParams(
        val sendAccessToken: String?,
        val sendUuid: String?,
        val wireForcedAuth: Boolean,
        val checkingPendingUuid: Boolean,
    )

    companion object {
        const val RESULT_CODE_AUTH_PENDING = "130088"

        internal fun resolvePreAuthParams(
            accessToken: String,
            authUuid: String,
            forcedAuth: Boolean,
        ): PreAuthParams {
            val cleanAccess = accessToken.trim()
            val cleanUuid = authUuid.trim()
            if (forcedAuth) {
                return PreAuthParams(
                    sendAccessToken = null,
                    sendUuid = null,
                    wireForcedAuth = cleanAccess.isNotEmpty(),
                    checkingPendingUuid = false,
                )
            }
            return when {
                cleanAccess.isNotEmpty() ->
                    PreAuthParams(
                        sendAccessToken = cleanAccess,
                        sendUuid = null,
                        wireForcedAuth = false,
                        checkingPendingUuid = false,
                    )
                cleanUuid.isNotEmpty() ->
                    PreAuthParams(
                        sendAccessToken = null,
                        sendUuid = cleanUuid,
                        wireForcedAuth = false,
                        checkingPendingUuid = true,
                    )
                else ->
                    PreAuthParams(
                        sendAccessToken = null,
                        sendUuid = null,
                        wireForcedAuth = false,
                        checkingPendingUuid = false,
                    )
            }
        }

        const val TOKEN_SERVICE_BASE_URL = "https://idaas.cmpassport.com"
        const val PRE_AUTH_PATH = "/keyManage/custody/preAuth"
        const val UNBINDING_PATH = "/keyManage/custody/sdkUnbinding"
        const val INTERFACE_VERSION = "3.1"
        const val SDK_VERSION = "IDaaS_AUT_KMS_v3.1.1"

        // 来自官方 cm-cloud-manage v2.0.4 scripts/auth_profiles.json
        const val DEV_ID = "1403"
        const val CLIENT_ID = "8d9bae50e6b8439aae62ed8148e1967e"
        const val SKILL_ID = "5b00f72c4709f27dc9abd117763e0cb6"
        const val SKILL_NAME = "中国移动云盘skill"
        const val STRATEGY_ID = "d872deb58067415daf2c4e1883aff777"
        const val TEMPLATE_ID = "4jqgxa3ofp6acetcuues9a8psdmexuk1"
        val DEFAULT_SCOPE_IDS = listOf("10008", "10009")

        // 官方临时票据本地上限 29 分钟，提前 60 秒换票
        private const val TICKET_MAX_AGE_MS = 29L * 60L * 1000L
        private const val TICKET_REFRESH_MARGIN_MS = 60L * 1000L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        // 来自官方 IDaaS_AUT_KMS_v3.1.1/token_service.py 内嵌业务公钥
        private const val EMBEDDED_PUBLIC_KEY_PEM =
            """-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCJp+9qWjK4Z9luY/0musMaRV4x
Jyfsn3EQ1OQqgI+2ZaNsqbl5PZWlrp57WfirfZ4Y/9+xVmC2H4rE08Jo4hXjubCI
h3iJdZuVNtrlgYVZ7tyA8yELsbcaFg31fNRfWlp7tZRE5YKnO7Oe3ag2Tt3lHI9z
BC98i9bSXBD1u0TQrwIDAQAB
-----END PUBLIC KEY-----"""
    }
}
