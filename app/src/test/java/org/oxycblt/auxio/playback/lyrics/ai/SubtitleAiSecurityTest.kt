/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleAiSecurityTest.kt is part of Auxio.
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

import io.mockk.mockk
import java.security.KeyStoreException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleAiSecurityTest {

    @After
    fun tearDown() {
        LocalSecretCipher.keyProviderOverride = null
    }

    @Test
    fun encryptOrNull_returnsNullOnKeystoreFailure_neverPlaintext() {
        LocalSecretCipher.keyProviderOverride = { throw KeyStoreException("Keystore unavailable") }
        val result = LocalSecretCipher.encryptOrNull("sk-secret-api-key-12345")
        assertNull("Keystore 加密失败时必须返回 null，严禁回退明文", result)
    }

    @Test
    fun encryptOrNull_emptyStringReturnsEmpty() {
        LocalSecretCipher.keyProviderOverride = { throw KeyStoreException("Should not be called") }
        assertEquals("", LocalSecretCipher.encryptOrNull(""))
    }

    @Test
    fun parseManualCookies_filtersUnknownCookiesAndScopesToTingwuHost() {
        val raw =
            "login_aliyunid_ticket=abc123; billing_console_sid=sensitive999; " +
                "aliyungm_t=gm456; bad\r\nkey=1; tingwu_session=xyz; badval=foo\nbar"
        val entries = TingwuWebLoginDialog.parseManualCookies(raw)
        val names = entries.map { it.name }.toSet()

        assertTrue("login_aliyunid_ticket" in names)
        assertTrue("aliyungm_t" in names)
        assertTrue("tingwu_session" in names)
        assertFalse("无关阿里云服务 Cookie 应被丢弃", "billing_console_sid" in names)
        assertFalse("非法控制字符 Cookie 应被丢弃", "badval" in names)
        assertTrue(
            "所有 Cookie 必须精确限定在 tingwu.aliyun.com",
            entries.all { it.domain == "tingwu.aliyun.com" },
        )
    }

    @Test
    fun parseManualCookies_rejectsOversizedInput() {
        val oversized = "login_aliyunid_ticket=" + "a".repeat(20_000)
        assertTrue(TingwuWebLoginDialog.parseManualCookies(oversized).isEmpty())
    }

    @Test
    fun normalizeBaseUrl_enforcesHttpsForPublicHostsAndValidatesPrivateIpv4() {
        val translator = SubtitleTranslator(mockk(relaxed = true))

        assertEquals(
            "https://api.deepseek.com/v1",
            translator.normalizeBaseUrl("https://api.deepseek.com/v1/chat/completions"),
        )
        assertEquals(
            "http://192.168.1.10:11434/v1",
            translator.normalizeBaseUrl("http://192.168.1.10:11434/v1"),
        )
        assertEquals(
            "http://127.0.0.1:8080/v1",
            translator.normalizeBaseUrl("http://127.0.0.1:8080/v1"),
        )

        val publicHttpRejected =
            runCatching { translator.normalizeBaseUrl("http://api.deepseek.com/v1") }.isFailure
        assertTrue("公网 HTTP 必须被拒绝", publicHttpRejected)

        assertFalse("非法 IPv4 段 999 不可误判为内网", translator.isPrivateOrLocalHost("10.999.0.1"))
        assertFalse("公网 172.32.x.x 不可误判为内网", translator.isPrivateOrLocalHost("172.32.0.1"))
        assertTrue("私网 172.16.0.1 应识别为内网", translator.isPrivateOrLocalHost("172.16.0.1"))
    }
}
