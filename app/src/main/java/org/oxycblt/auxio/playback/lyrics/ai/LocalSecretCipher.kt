/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LocalSecretCipher.kt is part of Auxio.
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

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import timber.log.Timber as L

/**
 * 基于 Android Keystore（AES-256-GCM）的本地敏感凭据加解密器（零第三方依赖）。
 *
 * 密文格式：`enc:v1:<ivBase64>:<cipherBase64>`；
 * 加密失败时严禁回退为明文落盘，返回 `null` 由调用方拒绝保存并提示用户；
 * 读取时若发现未加密的历史旧值（不带 `enc:v1:` 前缀），原样透明返回，调用方可尝试静默升级为密文。
 */
internal object LocalSecretCipher {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "yorune_subtitle_ai_secret_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "enc:v1:"
    private const val GCM_TAG_BITS = 128

    /** 仅用于单测注入自定义密钥提供者，生产环境恒走 AndroidKeyStore。 */
    @androidx.annotation.VisibleForTesting
    internal var keyProviderOverride: (() -> SecretKey)? = null

    private fun getOrCreateKey(): SecretKey {
        keyProviderOverride?.let { return it() }
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec =
            KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        gen.init(spec)
        return gen.generateKey()
    }

    fun isEncrypted(stored: String): Boolean = stored.startsWith(PREFIX)

    /**
     * 加密敏感文本。空串返回 `""`；Keystore 不可用或加密异常时返回 `null`（绝不返回明文）。
     */
    fun encryptOrNull(plain: String): String? {
        if (plain.isEmpty()) return ""
        return runCatching {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
                val iv = cipher.iv
                val encrypted = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
                val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
                val ctB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
                "$PREFIX$ivB64:$ctB64"
            }
            .onFailure { L.e(it, "Keystore encrypt failed; refusing plaintext fallback") }
            .getOrNull()
    }

    fun decrypt(stored: String): String {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(PREFIX)) {
            // 兼容历史明文值
            return stored
        }
        return runCatching {
                val body = stored.removePrefix(PREFIX)
                val sep = body.indexOf(':')
                if (sep <= 0) return ""
                val iv = Base64.decode(body.substring(0, sep), Base64.NO_WRAP)
                val ct = Base64.decode(body.substring(sep + 1), Base64.NO_WRAP)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
                String(cipher.doFinal(ct), StandardCharsets.UTF_8)
            }
            .onFailure { L.w(it, "Keystore decrypt failed") }
            .getOrDefault("")
    }
}
