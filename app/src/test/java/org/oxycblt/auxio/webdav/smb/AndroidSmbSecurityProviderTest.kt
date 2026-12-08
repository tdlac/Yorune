/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AndroidSmbSecurityProviderTest.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.smb

import com.hierynomus.security.Cipher
import com.hierynomus.security.SecurityException
import com.hierynomus.security.jce.derivationfunction.CounterDerivationParameters
import com.hierynomus.smbj.SmbConfig
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidSmbSecurityProviderTest {
    private val provider = AndroidSmbSecurityProvider()

    @Test
    fun aesCmac_matchesRfc4493TestVectors() {
        val key = hex("2b7e151628aed2a6abf7158809cf4f3c")
        val msg =
            hex(
                "6bc1bee22e409f96e93d7e117393172a" +
                    "ae2d8a571e03ac9c9eb76fac45af8e51" +
                    "30c81c46a35ce411e5fbc1191a0a52ef" +
                    "f69f2445df4f9b17ad2b417be66c3710"
            )

        // Example 1: Mlen = 0
        val mac = provider.getMac("AESCMAC")
        mac.init(key)
        assertArrayEquals(hex("bb1d6929e95937287fa37d129b756746"), mac.doFinal())

        // Example 2: Mlen = 16
        mac.update(msg, 0, 16)
        assertArrayEquals(hex("070a16b46b4d4144f79bdd9dd04a287c"), mac.doFinal())

        // Example 3: Mlen = 40 (split across byte + array updates)
        mac.update(msg[0])
        mac.update(msg.copyOfRange(1, 20))
        mac.update(msg, 20, 20)
        assertArrayEquals(hex("dfa66747de9ae63030ca32611497c827"), mac.doFinal())

        // Example 4: Mlen = 64
        mac.update(msg)
        assertArrayEquals(hex("51f0bebf7e3b9d92fc49741779363cfe"), mac.doFinal())
    }

    @Test
    fun aesCcm_matchesRfc3610Vector1_andRejectsTamper() {
        // RFC 3610 Section 8, Packet Vector #1
        val key = hex("C0C1C2C3C4C5C6C7C8C9CACBCCCDCECF")
        val nonce = hex("00000003020100A0A1A2A3A4A5")
        val aad = hex("0001020304050607")
        val pt = hex("08090A0B0C0D0E0F101112131415161718191A1B1C1D1E")
        val expectedCtAndTag =
            hex("588C979A61C663D2F066D0C2C0F989806D5F6B61DAC38417E8D12CFDF926E0")

        val enc = provider.getAEADBlockCipher("AES/CCM/NoPadding")
        enc.init(Cipher.CryptMode.ENCRYPT, key, GCMParameterSpec(8 * 8, nonce))
        enc.updateAAD(aad, 0, aad.size)
        val out = enc.doFinal(pt, 0, pt.size)
        assertArrayEquals(expectedCtAndTag, out)

        val dec = provider.getAEADBlockCipher("AES/CCM/NoPadding")
        dec.init(Cipher.CryptMode.DECRYPT, key, GCMParameterSpec(8 * 8, nonce))
        dec.updateAAD(aad, 0, aad.size)
        val recovered = dec.doFinal(out, 0, out.size)
        assertArrayEquals(pt, recovered)

        // Tamper ciphertext -> must throw SecurityException
        val tampered = out.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0x01).toByte()
        dec.init(Cipher.CryptMode.DECRYPT, key, GCMParameterSpec(8 * 8, nonce))
        dec.updateAAD(aad, 0, aad.size)
        assertThrows(SecurityException::class.java) { dec.doFinal(tampered, 0, tampered.size) }
    }

    @Test
    fun rc4_matchesStandardVector() {
        val rc4 = provider.getCipher("RC4")
        rc4.init(Cipher.CryptMode.ENCRYPT, "Key".toByteArray())
        val pt = "Plaintext".toByteArray()
        val ct = ByteArray(pt.size)
        val written = rc4.update(pt, 0, pt.size, ct, 0)
        assertEquals(pt.size, written)
        assertArrayEquals(hex("BBF316E8D940AF0AD3"), ct)

        rc4.init(Cipher.CryptMode.DECRYPT, "Key".toByteArray())
        val dec = ByteArray(ct.size)
        rc4.update(ct, 0, ct.size, dec, 0)
        assertArrayEquals(pt, dec)
    }

    @Test
    fun digestsMacsGcmKdfAndSmbConfig_workWithoutBouncyCastle() {
        val md4 = provider.getDigest("MD4")
        md4.update("abc".toByteArray())
        assertArrayEquals(hex("a448017aaf21d8525fc10ae87aa6729d"), md4.digest())

        val sha256 = provider.getDigest("SHA256")
        sha256.update("abc".toByteArray())
        assertEquals(32, sha256.digestLength)
        assertEquals(32, sha256.digest().size)

        val hmacT64 = provider.getMac("HMACT64")
        hmacT64.init(ByteArray(16) { 1 })
        hmacT64.update("hello".toByteArray())
        assertEquals(16, hmacT64.doFinal().size)

        val kdf = provider.getDerivationFunction("KDF/Counter/HMACSHA256")
        kdf.init(CounterDerivationParameters(ByteArray(16) { 2 }, ByteArray(8) { 3 }, 32))
        val derived = ByteArray(16)
        assertEquals(16, kdf.generateBytes(derived, 0, 16))

        val slice = org.bouncycastle.util.Arrays.copyOfRange(byteArrayOf(1, 2, 3), 1, 5)
        assertArrayEquals(byteArrayOf(2, 3, 0, 0), slice)

        val config = SmbConfig.builder().withSecurityProvider(provider).build()
        assertEquals(AndroidSmbSecurityProvider::class.java, config.securityProvider.javaClass)
    }

    private fun hex(s: String): ByteArray {
        val len = s.length / 2
        return ByteArray(len) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
