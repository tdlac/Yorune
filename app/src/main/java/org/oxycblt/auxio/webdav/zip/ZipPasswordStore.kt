/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ZipPasswordStore.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.zip

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import org.oxycblt.auxio.playback.lyrics.ai.LocalSecretCipher

/**
 * Stores passwords for encrypted remote/local ZIP archives, encrypted at rest via
 * [LocalSecretCipher] (AndroidKeyStore AES-256-GCM). Keys include "password_" so backups
 * never export them in plaintext.
 */
@Singleton
class ZipPasswordStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getPassword(archiveUrl: String): String? {
        val stored = prefs.getString(keyFor(archiveUrl), null) ?: return null
        val plain = LocalSecretCipher.decrypt(stored)
        return plain.ifEmpty { null }
    }

    fun hasPassword(archiveUrl: String): Boolean = !getPassword(archiveUrl).isNullOrEmpty()

    fun savePassword(archiveUrl: String, password: String): Boolean {
        if (password.isEmpty()) {
            removePassword(archiveUrl)
            return true
        }
        val encrypted = LocalSecretCipher.encryptOrNull(password) ?: return false
        prefs.edit { putString(keyFor(archiveUrl), encrypted) }
        return true
    }

    fun removePassword(archiveUrl: String) {
        prefs.edit { remove(keyFor(archiveUrl)) }
    }

    private fun keyFor(archiveUrl: String): String {
        val digest =
            MessageDigest.getInstance("SHA-256")
                .digest(archiveUrl.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        return "zip_password_$digest"
    }

    private companion object {
        const val PREFS_NAME = "yorune_zip_passwords"
    }
}
