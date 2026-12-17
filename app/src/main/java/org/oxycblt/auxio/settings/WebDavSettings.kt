/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * WebDavSettings.kt is part of Auxio.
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

package org.oxycblt.auxio.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R

/** 远程曲库连接方式：支持 WebDAV（AList）、中国移动云盘官方 API 直连、夸克网盘直连与局域网 SMB / NAS 直连。 */
enum class RemoteBackendMode(val key: String) {
    WEBDAV("webdav"),
    CLOUD139("cloud139"),
    QUARK("quark"),
    SMB("smb");

    companion object {
        val DISPLAY_ORDER = listOf(CLOUD139, QUARK, WEBDAV, SMB)

        fun fromKey(raw: String?): RemoteBackendMode =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: WEBDAV

        fun fromUrl(url: String?): RemoteBackendMode {
            val effective =
                if (url != null && org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(url)) {
                    org.oxycblt.auxio.webdav.zip.ZipUrl.extractRootArchiveUrl(url) ?: url
                } else {
                    url
                }
            return when {
                org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(effective) -> CLOUD139
                org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(effective) -> QUARK
                org.oxycblt.auxio.webdav.smb.SmbUrl.isSmbUrl(effective) -> SMB
                else -> WEBDAV
            }
        }
    }
}

/** Settings and credentials for WebDAV storage and China Mobile Cloud (139) direct mode. */
interface WebDavSettings : Settings<WebDavSettings.Listener> {
    /** Active remote backend: WebDAV (AList) or China Mobile Cloud direct API. */
    val backendMode: RemoteBackendMode

    /** Remote WebDAV server endpoint URL (e.g. http://192.168.1.100:5244/dav). */
    val serverUrl: String

    /** Username for WebDAV Basic Authentication. */
    val username: String

    /** Password for WebDAV Basic Authentication. */
    val password: String

    /** Cloud139 library root path inside personal cloud (default "/"). */
    val cloud139RootPath: String

    /** Cloud139 IDaaS long-term accessToken (persisted after browser/app authorization). */
    val cloud139AccessToken: String

    /** Cloud139 IDaaS pending authorization session uuid. */
    val cloud139AuthUuid: String

    /** Cloud139 short-term business creditToken (auto-refreshed via IDaaS preAuth). */
    val cloud139CreditToken: String

    /** Expiration epoch millis of [cloud139CreditToken]. */
    val cloud139CreditTokenExpiresAtMs: Long

    /** Whether China Mobile Cloud direct mode has a persisted authorization token. */
    val isCloud139Authorized: Boolean
        get() = hasCloud139WriteCredential || cloud139AccessToken.isNotBlank()

    /** Optional web `authorization` token (without "Basic ") used ONLY for sync-drive write-back. */
    val cloud139WriteAuthorization: String

    /** Cached personal_new gateway host (e.g. https://personal-kd-njs.yun.139.com/hcy). */
    val cloud139PersonalHost: String

    /** Whether a valid personal_new full-access/write credential is currently stored. */
    val hasCloud139WriteCredential: Boolean
        get() =
            org.oxycblt.auxio.webdav.cloud139.Cloud139PersonalNewWriter
                .normalizeAuthorizationCookie(cloud139WriteAuthorization) != null

    /** Flow emitting the latest remote storage configuration. */
    val configFlow: StateFlow<WebDavConfig>

    /** Restrict WebDAV/Cloud139 downloads and playback to Wi-Fi (strict transport, not "unmetered"). */
    val wifiOnly: Boolean

    /** Live value of [wifiOnly] so the network policy can react to the switch without a poll. */
    val wifiOnlyFlow: StateFlow<Boolean>

    /** Whether WebDAV endpoint URL is configured. */
    val isWebDavConfigured: Boolean
        get() =
            serverUrl.trim().let {
                it.isNotEmpty() &&
                    (it.startsWith("http://", ignoreCase = true) ||
                        it.startsWith("https://", ignoreCase = true))
            }

    /** Multi-source parallel enabled provider keys (e.g. "cloud139", "webdav"). */
    val enabledCloudProviders: Set<String>

    /** Enable or disable a cloud provider in multi-source parallel mode. */
    fun setCloudProviderEnabled(providerKey: String, enabled: Boolean)

    /** Whether [mode] has valid credentials/configuration. */
    fun isModeConfigured(mode: RemoteBackendMode): Boolean =
        when (mode) {
            RemoteBackendMode.CLOUD139 -> isCloud139Authorized
            RemoteBackendMode.WEBDAV -> isWebDavConfigured
            RemoteBackendMode.QUARK -> isQuarkAuthorized
            RemoteBackendMode.SMB -> isSmbConfigured
        }

    /** Ordered list of all currently enabled and configured cloud storage modes. */
    val activeCloudModes: List<RemoteBackendMode>
        get() {
            val enabled = enabledCloudProviders
            return RemoteBackendMode.DISPLAY_ORDER.filter { mode ->
                mode.key in enabled && isModeConfigured(mode)
            }
        }

    /** Whether at least one enabled remote storage source is configured and usable. */
    val isConfigured: Boolean
        get() = activeCloudModes.isNotEmpty()

    /** Quark Drive session cookie captured from WebView or pasted manually. */
    val quarkCookie: String

    /** Quark Drive root folder path (default "/"). */
    val quarkRootPath: String

    /** Cached Quark account nickname. */
    val quarkNickname: String

    /** Cached Quark VIP tier label (e.g. "88VIP" / "SVIP" / "普通用户"). */
    val quarkVipLabel: String

    /** Whether a usable Quark Drive cookie (`__puus` / `__pus`) is persisted. */
    val isQuarkAuthorized: Boolean
        get() =
            org.oxycblt.auxio.webdav.quark.QuarkClient.normalizeCookie(quarkCookie) != null

    /** Persist Quark Drive authorization cookie and account info. */
    fun saveQuarkAuth(cookie: String, nickname: String = "", vipLabel: String = "")

    /** Silently update Quark cookie when API responses return refreshed Set-Cookie values. */
    fun updateQuarkCookie(cookie: String)

    /** Update Quark root folder path (e.g. "/Music"). */
    fun setQuarkRootPath(rootPath: String)

    /** Clear Quark Drive authorization state. */
    fun clearQuarkAuth()

    /** SMB/NAS server host or LAN IP. */
    val smbHost: String

    /** SMB/NAS port (default 445). */
    val smbPort: Int

    /** SMB share name. */
    val smbShare: String

    /** Optional SMB domain/workgroup. */
    val smbDomain: String

    /** SMB username. */
    val smbUsername: String

    /** SMB password. */
    val smbPassword: String

    /** Whether to connect to SMB share as guest/anonymous. */
    val smbGuest: Boolean

    /** Root folder path inside SMB share (default "/"). */
    val smbRootPath: String

    /** Whether minimum SMB server & share parameters are configured. */
    val isSmbConfigured: Boolean
        get() = smbHost.trim().isNotEmpty() && smbShare.trim().isNotEmpty()

    /** Persist SMB/NAS connection settings. */
    fun saveSmbConfig(
        host: String,
        port: Int,
        share: String,
        username: String,
        password: String,
        domain: String = "",
        guest: Boolean = false,
        rootPath: String = "/",
    )

    /** Update SMB root folder path inside the configured share. */
    fun setSmbRootPath(rootPath: String)

    /** Clear SMB/NAS configuration. */
    fun clearSmbConfig()

    /** Asynchronously save the WebDAV configuration. */
    suspend fun save(serverUrl: String, username: String, password: String)

    /** Synchronously update the WebDAV configuration in SharedPreferences. */
    fun setCredentialsSync(serverUrl: String, username: String, password: String)

    /** Switch between WebDAV (AList) and Cloud139 direct mode. */
    fun setBackendMode(mode: RemoteBackendMode)

    /** Update the root folder path scanned in Cloud139 personal cloud (e.g. "/Music"). */
    fun setCloud139RootPath(rootPath: String)

    /** Return the persistent device instance ID (`clawUid`), generating one on first use. */
    fun getOrCreateCloud139ClawUid(): String

    /** Persist Cloud139 IDaaS authorization state. */
    fun saveCloud139Auth(
        accessToken: String,
        authUuid: String,
        creditToken: String,
        creditTokenExpiresAtMs: Long,
    )

    /** Persist optional `personal_new` sync-drive write authorization token & host. */
    fun saveCloud139WriteCredential(authorization: String, personalHost: String = "")

    /** Clear only the optional `personal_new` write credential. */
    fun clearCloud139WriteCredential()

    /** Clear local Cloud139 tokens while keeping the stable device `clawUid`. */
    fun clearCloud139Auth()

    interface Listener {
        fun onWebDavSettingsChanged() {}
    }
}

data class WebDavConfig(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val backendMode: RemoteBackendMode = RemoteBackendMode.WEBDAV,
    val enabledCloudProviders: Set<String> = emptySet(),
    val cloud139RootPath: String = "/",
    val isCloud139Authorized: Boolean = false,
    val quarkRootPath: String = "/",
    val isQuarkAuthorized: Boolean = false,
    val quarkNickname: String = "",
    val quarkVipLabel: String = "",
    val smbHost: String = "",
    val smbPort: Int = 445,
    val smbShare: String = "",
    val smbRootPath: String = "/",
    val isSmbConfigured: Boolean = false,
)

@Singleton
class WebDavSettingsImpl @Inject constructor(@ApplicationContext context: Context) :
    Settings.Impl<WebDavSettings.Listener>(context), WebDavSettings {

    private val keyServerUrl
        get() = getString(R.string.set_key_webdav_server_url)

    private val keyUsername
        get() = getString(R.string.set_key_webdav_username)

    private val keyPassword
        get() = getString(R.string.set_key_webdav_password)

    private val keyWifiOnly
        get() = getString(R.string.set_key_webdav_wifi_only)

    override val backendMode: RemoteBackendMode
        get() = RemoteBackendMode.fromKey(sharedPreferences.getString(KEY_BACKEND_MODE, null))

    override val serverUrl: String
        get() = sharedPreferences.getString(keyServerUrl, "") ?: ""

    override val username: String
        get() = sharedPreferences.getString(keyUsername, "") ?: ""

    override val password: String
        get() = sharedPreferences.getString(keyPassword, "") ?: ""

    override val cloud139RootPath: String
        get() =
            (sharedPreferences.getString(KEY_CLOUD139_ROOT_PATH, "/") ?: "/")
                .trim()
                .ifEmpty { "/" }

    override val cloud139AccessToken: String
        get() = sharedPreferences.getString(KEY_CLOUD139_ACCESS_TOKEN, "") ?: ""

    override val cloud139AuthUuid: String
        get() = sharedPreferences.getString(KEY_CLOUD139_AUTH_UUID, "") ?: ""

    override val cloud139CreditToken: String
        get() = sharedPreferences.getString(KEY_CLOUD139_CREDIT_TOKEN, "") ?: ""

    override val cloud139CreditTokenExpiresAtMs: Long
        get() = sharedPreferences.getLong(KEY_CLOUD139_CREDIT_TOKEN_EXPIRES_AT, 0L)

    override val cloud139WriteAuthorization: String
        get() = sharedPreferences.getString(KEY_CLOUD139_WRITE_AUTH, "") ?: ""

    override val cloud139PersonalHost: String
        get() = sharedPreferences.getString(KEY_CLOUD139_PERSONAL_HOST, "") ?: ""

    override val quarkCookie: String
        get() = sharedPreferences.getString(KEY_QUARK_COOKIE, "") ?: ""

    override val quarkRootPath: String
        get() =
            (sharedPreferences.getString(KEY_QUARK_ROOT_PATH, "/") ?: "/")
                .trim()
                .ifEmpty { "/" }

    override val quarkNickname: String
        get() = sharedPreferences.getString(KEY_QUARK_NICKNAME, "") ?: ""

    override val quarkVipLabel: String
        get() = sharedPreferences.getString(KEY_QUARK_VIP_LABEL, "") ?: ""

    override val smbHost: String
        get() = sharedPreferences.getString(KEY_SMB_HOST, "") ?: ""

    override val smbPort: Int
        get() = sharedPreferences.getInt(KEY_SMB_PORT, 445).takeIf { it in 1..65535 } ?: 445

    override val smbShare: String
        get() = sharedPreferences.getString(KEY_SMB_SHARE, "") ?: ""

    override val smbDomain: String
        get() = sharedPreferences.getString(KEY_SMB_DOMAIN, "") ?: ""

    override val smbUsername: String
        get() = sharedPreferences.getString(KEY_SMB_USERNAME, "") ?: ""

    override val smbPassword: String
        get() = sharedPreferences.getString(KEY_SMB_PASSWORD, "") ?: ""

    override val smbGuest: Boolean
        get() = sharedPreferences.getBoolean(KEY_SMB_GUEST, false)

    override val smbRootPath: String
        get() =
            (sharedPreferences.getString(KEY_SMB_ROOT_PATH, "/") ?: "/")
                .trim()
                .ifEmpty { "/" }

    override val wifiOnly: Boolean
        get() = sharedPreferences.getBoolean(keyWifiOnly, false)

    private val _wifiOnlyFlow = MutableStateFlow(sharedPreferences.getBoolean(keyWifiOnly, false))
    override val wifiOnlyFlow: StateFlow<Boolean> = _wifiOnlyFlow.asStateFlow()

    // SharedPreferences keeps listeners weakly; a strong field or the toggle stops updating.
    private val wifiOnlyListener =
        SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == keyWifiOnly) _wifiOnlyFlow.value = prefs.getBoolean(keyWifiOnly, false)
        }

    init {
        sharedPreferences.registerOnSharedPreferenceChangeListener(wifiOnlyListener)
    }

    private fun currentConfig(): WebDavConfig =
        WebDavConfig(
            serverUrl = serverUrl,
            username = username,
            password = password,
            backendMode = backendMode,
            enabledCloudProviders = enabledCloudProviders,
            cloud139RootPath = cloud139RootPath,
            isCloud139Authorized = isCloud139Authorized,
            quarkRootPath = quarkRootPath,
            isQuarkAuthorized = isQuarkAuthorized,
            quarkNickname = quarkNickname,
            quarkVipLabel = quarkVipLabel,
            smbHost = smbHost,
            smbPort = smbPort,
            smbShare = smbShare,
            smbRootPath = smbRootPath,
            isSmbConfigured = isSmbConfigured,
        )

    private val _configFlow = MutableStateFlow(currentConfig())
    override val configFlow: StateFlow<WebDavConfig> = _configFlow.asStateFlow()

    override suspend fun save(serverUrl: String, username: String, password: String) {
        withContext(Dispatchers.IO) { setCredentialsSync(serverUrl, username, password) }
    }

    override fun setCredentialsSync(serverUrl: String, username: String, password: String) {
        val trimmedUrl = serverUrl.trim()
        val trimmedUsername = username.trim()
        sharedPreferences.edit {
            putString(keyServerUrl, trimmedUrl)
            putString(keyUsername, trimmedUsername)
            putString(keyPassword, password)
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun setBackendMode(mode: RemoteBackendMode) {
        sharedPreferences.edit { putString(KEY_BACKEND_MODE, mode.key) }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun setCloud139RootPath(rootPath: String) {
        val normalized =
            rootPath.trim().let { raw ->
                when {
                    raw.isEmpty() -> "/"
                    raw.startsWith("/") -> raw
                    else -> "/$raw"
                }
            }
        sharedPreferences.edit { putString(KEY_CLOUD139_ROOT_PATH, normalized) }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun getOrCreateCloud139ClawUid(): String {
        val existing = sharedPreferences.getString(KEY_CLOUD139_CLAW_UID, null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val generated = UUID.randomUUID().toString()
        sharedPreferences.edit { putString(KEY_CLOUD139_CLAW_UID, generated) }
        return generated
    }

    override fun saveCloud139Auth(
        accessToken: String,
        authUuid: String,
        creditToken: String,
        creditTokenExpiresAtMs: Long,
    ) {
        sharedPreferences.edit {
            putString(KEY_CLOUD139_ACCESS_TOKEN, accessToken)
            putString(KEY_CLOUD139_AUTH_UUID, authUuid)
            putString(KEY_CLOUD139_CREDIT_TOKEN, creditToken)
            putLong(KEY_CLOUD139_CREDIT_TOKEN_EXPIRES_AT, creditTokenExpiresAtMs)
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun saveCloud139WriteCredential(authorization: String, personalHost: String) {
        sharedPreferences.edit {
            putString(KEY_CLOUD139_WRITE_AUTH, authorization.trim())
            if (personalHost.isNotBlank()) {
                putString(KEY_CLOUD139_PERSONAL_HOST, personalHost.trim())
            }
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun clearCloud139WriteCredential() {
        sharedPreferences.edit {
            remove(KEY_CLOUD139_WRITE_AUTH)
            remove(KEY_CLOUD139_PERSONAL_HOST)
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override val enabledCloudProviders: Set<String>
        get() {
            val saved = sharedPreferences.getStringSet(KEY_ENABLED_PROVIDERS, null)
            if (saved != null) {
                return saved.toSet()
            }
            val inferred = linkedSetOf<String>()
            if (isCloud139Authorized) inferred.add(RemoteBackendMode.CLOUD139.key)
            if (isWebDavConfigured) inferred.add(RemoteBackendMode.WEBDAV.key)
            if (isQuarkAuthorized) inferred.add(RemoteBackendMode.QUARK.key)
            if (isSmbConfigured) inferred.add(RemoteBackendMode.SMB.key)
            return inferred
        }

    override fun setCloudProviderEnabled(providerKey: String, enabled: Boolean) {
        val next = HashSet(enabledCloudProviders)
        if (enabled) next.add(providerKey) else next.remove(providerKey)
        val currentBackend = backendMode
        sharedPreferences.edit {
            putStringSet(KEY_ENABLED_PROVIDERS, next)
            if (enabled) {
                val validProvider =
                    RemoteBackendMode.entries.any { it.key == providerKey }
                if (
                    validProvider &&
                        (currentBackend.key !in next || !isModeConfigured(currentBackend))
                ) {
                    putString(KEY_BACKEND_MODE, providerKey)
                }
            } else if (currentBackend.key == providerKey) {
                val fallback =
                    RemoteBackendMode.DISPLAY_ORDER.firstOrNull {
                        it.key in next && isModeConfigured(it)
                    } ?: RemoteBackendMode.DISPLAY_ORDER.firstOrNull { it.key in next }
                if (fallback != null) {
                    putString(KEY_BACKEND_MODE, fallback.key)
                }
            }
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun saveQuarkAuth(cookie: String, nickname: String, vipLabel: String) {
        sharedPreferences.edit {
            putString(KEY_QUARK_COOKIE, cookie.trim())
            putString(KEY_QUARK_NICKNAME, nickname.trim())
            putString(KEY_QUARK_VIP_LABEL, vipLabel.trim())
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun updateQuarkCookie(cookie: String) {
        val trimmed = cookie.trim()
        if (trimmed.isEmpty() || trimmed == quarkCookie) return
        sharedPreferences.edit { putString(KEY_QUARK_COOKIE, trimmed) }
    }

    override fun setQuarkRootPath(rootPath: String) {
        val normalized = org.oxycblt.auxio.webdav.quark.QuarkUrl.normalizeRootPath(rootPath)
        sharedPreferences.edit { putString(KEY_QUARK_ROOT_PATH, normalized) }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun clearQuarkAuth() {
        sharedPreferences.edit {
            remove(KEY_QUARK_COOKIE)
            remove(KEY_QUARK_NICKNAME)
            remove(KEY_QUARK_VIP_LABEL)
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun saveSmbConfig(
        host: String,
        port: Int,
        share: String,
        username: String,
        password: String,
        domain: String,
        guest: Boolean,
        rootPath: String,
    ) {
        val cleanHost = host.trim().removePrefix("smb://").trimEnd('/')
        val cleanPort = port.takeIf { it in 1..65535 } ?: 445
        val cleanShare = share.trim().trim('/', '\\')
        val cleanDomain = domain.trim()
        val cleanUser = username.trim()
        val normalizedRoot =
            rootPath.trim().replace('\\', '/').let { raw ->
                when {
                    raw.isEmpty() -> "/"
                    raw.startsWith("/") -> raw
                    else -> "/$raw"
                }
            }
        sharedPreferences.edit {
            putString(KEY_SMB_HOST, cleanHost)
            putInt(KEY_SMB_PORT, cleanPort)
            putString(KEY_SMB_SHARE, cleanShare)
            putString(KEY_SMB_DOMAIN, cleanDomain)
            putString(KEY_SMB_USERNAME, cleanUser)
            putString(KEY_SMB_PASSWORD, password)
            putBoolean(KEY_SMB_GUEST, guest)
            putString(KEY_SMB_ROOT_PATH, normalizedRoot)
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun setSmbRootPath(rootPath: String) {
        val normalized =
            rootPath.trim().replace('\\', '/').let { raw ->
                when {
                    raw.isEmpty() -> "/"
                    raw.startsWith("/") -> raw
                    else -> "/$raw"
                }
            }
        sharedPreferences.edit { putString(KEY_SMB_ROOT_PATH, normalized) }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun clearSmbConfig() {
        sharedPreferences.edit {
            remove(KEY_SMB_HOST)
            remove(KEY_SMB_PORT)
            remove(KEY_SMB_SHARE)
            remove(KEY_SMB_DOMAIN)
            remove(KEY_SMB_USERNAME)
            remove(KEY_SMB_PASSWORD)
            remove(KEY_SMB_GUEST)
            remove(KEY_SMB_ROOT_PATH)
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun clearCloud139Auth() {
        sharedPreferences.edit {
            remove(KEY_CLOUD139_ACCESS_TOKEN)
            remove(KEY_CLOUD139_AUTH_UUID)
            remove(KEY_CLOUD139_CREDIT_TOKEN)
            remove(KEY_CLOUD139_CREDIT_TOKEN_EXPIRES_AT)
            remove(KEY_CLOUD139_WRITE_AUTH)
            remove(KEY_CLOUD139_PERSONAL_HOST)
        }
        _configFlow.value = currentConfig()
        listener?.onWebDavSettingsChanged()
    }

    override fun onSettingChanged(key: String, listener: WebDavSettings.Listener) {
        if (
            key == keyServerUrl ||
                key == keyUsername ||
                key == keyPassword ||
                key == KEY_BACKEND_MODE ||
                key == KEY_CLOUD139_ROOT_PATH ||
                key == KEY_CLOUD139_ACCESS_TOKEN ||
                key == KEY_CLOUD139_WRITE_AUTH ||
                key == KEY_QUARK_COOKIE ||
                key == KEY_QUARK_ROOT_PATH ||
                key == KEY_QUARK_NICKNAME ||
                key == KEY_QUARK_VIP_LABEL ||
                key == KEY_ENABLED_PROVIDERS ||
                key == KEY_SMB_HOST ||
                key == KEY_SMB_PORT ||
                key == KEY_SMB_SHARE ||
                key == KEY_SMB_DOMAIN ||
                key == KEY_SMB_USERNAME ||
                key == KEY_SMB_PASSWORD ||
                key == KEY_SMB_GUEST ||
                key == KEY_SMB_ROOT_PATH
        ) {
            _configFlow.value = currentConfig()
            listener.onWebDavSettingsChanged()
        }
    }

    companion object {
        const val KEY_BACKEND_MODE = "auxio_remote_backend_mode"
        const val KEY_ENABLED_PROVIDERS = "auxio_cloud_enabled_providers"
        const val KEY_CLOUD139_ROOT_PATH = "auxio_cloud139_root_path"
        private const val KEY_CLOUD139_CLAW_UID = "auxio_cloud139_claw_uid"
        private const val KEY_CLOUD139_ACCESS_TOKEN = "auxio_cloud139_access_token"
        private const val KEY_CLOUD139_AUTH_UUID = "auxio_cloud139_auth_uuid"
        private const val KEY_CLOUD139_CREDIT_TOKEN = "auxio_cloud139_credit_token"
        private const val KEY_CLOUD139_CREDIT_TOKEN_EXPIRES_AT =
            "auxio_cloud139_credit_token_expires_at"
        private const val KEY_CLOUD139_WRITE_AUTH = "auxio_cloud139_write_auth"
        private const val KEY_CLOUD139_PERSONAL_HOST = "auxio_cloud139_personal_host"
        const val KEY_QUARK_COOKIE = "auxio_quark_cookie"
        const val KEY_QUARK_ROOT_PATH = "auxio_quark_root_path"
        const val KEY_QUARK_NICKNAME = "auxio_quark_nickname"
        const val KEY_QUARK_VIP_LABEL = "auxio_quark_vip_label"
        const val KEY_SMB_HOST = "auxio_smb_host"
        const val KEY_SMB_PORT = "auxio_smb_port"
        const val KEY_SMB_SHARE = "auxio_smb_share"
        const val KEY_SMB_DOMAIN = "auxio_smb_domain"
        const val KEY_SMB_USERNAME = "auxio_smb_username"
        const val KEY_SMB_PASSWORD = "auxio_smb_password"
        const val KEY_SMB_GUEST = "auxio_smb_guest"
        const val KEY_SMB_ROOT_PATH = "auxio_smb_root_path"
    }
}
