/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AndroidSmbSecurityProvider.kt is part of Auxio.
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

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher
import com.hierynomus.security.DerivationFunction
import com.hierynomus.security.Mac
import com.hierynomus.security.MessageDigest
import com.hierynomus.security.SecurityException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.jce.JceSecurityProvider
import java.io.ByteArrayOutputStream
import java.security.MessageDigest as JcaMessageDigest
import java.util.Arrays
import javax.crypto.Cipher as JcaCipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 基于 Android JCA/JCE 与轻量纯 Kotlin 算法实现的 SMBJ [SecurityProvider]。
 *
 * 覆盖 SMB 2.0.2–3.1.1 所需的全部摘要、MAC、流密码与 AEAD 加密算法：
 * - 摘要：`MD4`（SMBJ 内置纯 Java）、`MD5`、`SHA-256`（兼容 `"SHA256"`）、`SHA-512`
 * - MAC：`HMACT64`、`HMACMD5`、`HMACSHA256`、`AESCMAC`（RFC 4493）
 * - 密码：`DES/ECB/NoPadding`、`RC4` / `ARC4`
 * - AEAD：`AES/GCM/NoPadding`、`AES/CCM/NoPadding`（RFC 3610）
 * - KDF：`KDF/Counter/HMACSHA256`（SMBJ 内置纯 JCA）
 */
class AndroidSmbSecurityProvider : SecurityProvider {
    private val jce = JceSecurityProvider()

    @Throws(SecurityException::class)
    override fun getDigest(name: String): MessageDigest {
        val normalized = if (name.equals("SHA256", ignoreCase = true)) "SHA-256" else name
        return jce.getDigest(normalized)
    }

    @Throws(SecurityException::class)
    override fun getMac(name: String): Mac =
        if (name.equals("AESCMAC", ignoreCase = true)) {
            AesCmacMac()
        } else {
            jce.getMac(name)
        }

    @Throws(SecurityException::class)
    override fun getCipher(name: String): Cipher =
        if (name.equals("RC4", ignoreCase = true) || name.equals("ARC4", ignoreCase = true)) {
            Rc4Cipher()
        } else {
            jce.getCipher(name)
        }

    @Throws(SecurityException::class)
    override fun getAEADBlockCipher(name: String): AEADBlockCipher =
        if (name.equals("AES/CCM/NoPadding", ignoreCase = true)) {
            AesCcmCipher()
        } else {
            jce.getAEADBlockCipher(name)
        }

    @Throws(SecurityException::class)
    override fun getDerivationFunction(name: String): DerivationFunction =
        jce.getDerivationFunction(name)
}

/**
 * RFC 4493 AES-CMAC 实现（用于 SMB 3.0 签名）。
 */
private class AesCmacMac : Mac {
    private val aes: JcaCipher =
        try {
            JcaCipher.getInstance("AES/ECB/NoPadding")
        } catch (e: Exception) {
            throw SecurityException(e)
        }

    private var k1 = ByteArray(BLOCK_SIZE)
    private var k2 = ByteArray(BLOCK_SIZE)
    private val macState = ByteArray(BLOCK_SIZE)
    private val buffer = ByteArray(BLOCK_SIZE)
    private var bufOff = 0
    private var initialized = false

    @Throws(SecurityException::class)
    override fun init(key: ByteArray) {
        try {
            aes.init(JcaCipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            val l = aes.doFinal(ByteArray(BLOCK_SIZE))
            k1 = doubleSubkey(l)
            k2 = doubleSubkey(k1)
            initialized = true
            reset()
        } catch (e: Exception) {
            throw SecurityException(e)
        }
    }

    override fun update(b: Byte) {
        ensureInitialized()
        if (bufOff == BLOCK_SIZE) {
            processBlock(buffer, 0)
            bufOff = 0
        }
        buffer[bufOff++] = b
    }

    override fun update(input: ByteArray) {
        update(input, 0, input.size)
    }

    override fun update(input: ByteArray, offset: Int, len: Int) {
        ensureInitialized()
        if (len <= 0) return
        var srcOff = offset
        var remaining = len
        if (bufOff > 0) {
            val space = BLOCK_SIZE - bufOff
            if (remaining <= space) {
                System.arraycopy(input, srcOff, buffer, bufOff, remaining)
                bufOff += remaining
                return
            }
            System.arraycopy(input, srcOff, buffer, bufOff, space)
            processBlock(buffer, 0)
            bufOff = 0
            srcOff += space
            remaining -= space
        }
        while (remaining > BLOCK_SIZE) {
            processBlock(input, srcOff)
            srcOff += BLOCK_SIZE
            remaining -= BLOCK_SIZE
        }
        System.arraycopy(input, srcOff, buffer, 0, remaining)
        bufOff = remaining
    }

    override fun doFinal(): ByteArray {
        ensureInitialized()
        val lastBlock = ByteArray(BLOCK_SIZE)
        if (bufOff == BLOCK_SIZE) {
            for (i in 0 until BLOCK_SIZE) {
                lastBlock[i] = (buffer[i].toInt() xor k1[i].toInt()).toByte()
            }
        } else {
            System.arraycopy(buffer, 0, lastBlock, 0, bufOff)
            lastBlock[bufOff] = 0x80.toByte()
            for (i in 0 until BLOCK_SIZE) {
                lastBlock[i] = (lastBlock[i].toInt() xor k2[i].toInt()).toByte()
            }
        }
        processBlock(lastBlock, 0)
        val out = macState.copyOf()
        reset()
        return out
    }

    override fun reset() {
        Arrays.fill(macState, 0.toByte())
        Arrays.fill(buffer, 0.toByte())
        bufOff = 0
    }

    private fun processBlock(input: ByteArray, offset: Int) {
        val x = ByteArray(BLOCK_SIZE)
        for (i in 0 until BLOCK_SIZE) {
            x[i] = (macState[i].toInt() xor input[offset + i].toInt()).toByte()
        }
        val y = aes.doFinal(x)
        System.arraycopy(y, 0, macState, 0, BLOCK_SIZE)
    }

    private fun ensureInitialized() {
        check(initialized) { "AES-CMAC not initialized" }
    }

    private companion object {
        const val BLOCK_SIZE = 16
        const val RB = 0x87

        fun doubleSubkey(input: ByteArray): ByteArray {
            val out = ByteArray(BLOCK_SIZE)
            var carry = 0
            for (i in BLOCK_SIZE - 1 downTo 0) {
                val b = input[i].toInt() and 0xFF
                out[i] = (((b shl 1) or carry) and 0xFF).toByte()
                carry = (b ushr 7) and 1
            }
            if ((input[0].toInt() and 0x80) != 0) {
                out[BLOCK_SIZE - 1] = (out[BLOCK_SIZE - 1].toInt() xor RB).toByte()
            }
            return out
        }
    }
}

/**
 * 标准 RC4 (ARC4) 流密码实现（用于 NTLM/SMB 会话密钥加解密）。
 */
private class Rc4Cipher : Cipher {
    private val s = IntArray(256)
    private var i = 0
    private var j = 0
    private var keyBytes: ByteArray? = null

    @Throws(SecurityException::class)
    override fun init(cryptMode: Cipher.CryptMode, bytes: ByteArray) {
        if (bytes.isEmpty()) {
            throw SecurityException("RC4 key must not be empty")
        }
        keyBytes = bytes.copyOf()
        reset()
    }

    @Throws(SecurityException::class)
    override fun update(
        `in`: ByteArray,
        inOff: Int,
        bytes: Int,
        out: ByteArray,
        outOff: Int,
    ): Int {
        if (keyBytes == null) {
            throw SecurityException("RC4 cipher not initialized")
        }
        for (k in 0 until bytes) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
            val keystream = s[(s[i] + s[j]) and 0xFF]
            out[outOff + k] = ((`in`[inOff + k].toInt() and 0xFF) xor keystream).toByte()
        }
        return bytes
    }

    override fun doFinal(out: ByteArray, outOff: Int): Int = 0

    override fun reset() {
        val key = keyBytes ?: return
        for (idx in 0 until 256) {
            s[idx] = idx
        }
        var k = 0
        for (idx in 0 until 256) {
            k = (k + s[idx] + (key[idx % key.size].toInt() and 0xFF)) and 0xFF
            val tmp = s[idx]
            s[idx] = s[k]
            s[k] = tmp
        }
        i = 0
        j = 0
    }
}

/**
 * RFC 3610 AES-CCM AEAD 实现（用于 SMB 3.0 / 3.0.2 传输加密 `AES/CCM/NoPadding`）。
 */
private class AesCcmCipher : AEADBlockCipher {
    private val aes: JcaCipher =
        try {
            JcaCipher.getInstance("AES/ECB/NoPadding")
        } catch (e: Exception) {
            throw SecurityException(e)
        }

    private var mode: Cipher.CryptMode? = null
    private var nonce: ByteArray = ByteArray(0)
    private var macSize = 0
    private val aadBuffer = ByteArrayOutputStream()
    private val payloadBuffer = ByteArrayOutputStream()

    @Throws(SecurityException::class)
    override fun init(
        cryptMode: Cipher.CryptMode,
        key: ByteArray,
        paramSpec: GCMParameterSpec,
    ) {
        val tLenBits = paramSpec.tLen
        if (tLenBits % 8 != 0) {
            throw SecurityException("Invalid CCM tag length in bits: $tLenBits")
        }
        val tagBytes = tLenBits / 8
        if (tagBytes < 4 || tagBytes > 16 || tagBytes % 2 != 0) {
            throw SecurityException("Unsupported CCM tag size: $tagBytes bytes")
        }
        val iv = paramSpec.iv
        if (iv.size < 7 || iv.size > 13) {
            throw SecurityException("Invalid CCM nonce length: ${iv.size} bytes")
        }
        try {
            aes.init(JcaCipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        } catch (e: Exception) {
            throw SecurityException(e)
        }
        this.mode = cryptMode
        this.nonce = iv.copyOf()
        this.macSize = tagBytes
        reset()
    }

    override fun updateAAD(aad: ByteArray, off: Int, len: Int) {
        if (len > 0) {
            aadBuffer.write(aad, off, len)
        }
    }

    override fun update(`in`: ByteArray, inOff: Int, len: Int): ByteArray {
        if (len > 0) {
            payloadBuffer.write(`in`, inOff, len)
        }
        return ByteArray(0)
    }

    @Throws(SecurityException::class)
    override fun doFinal(`in`: ByteArray, inOff: Int, len: Int): ByteArray {
        val currentMode = mode ?: throw SecurityException("AES-CCM cipher not initialized")
        if (len > 0) {
            payloadBuffer.write(`in`, inOff, len)
        }
        val input = payloadBuffer.toByteArray()
        val aad = aadBuffer.toByteArray()
        return try {
            when (currentMode) {
                Cipher.CryptMode.ENCRYPT -> encrypt(input, aad)
                Cipher.CryptMode.DECRYPT -> decrypt(input, aad)
            }
        } finally {
            reset()
        }
    }

    override fun reset() {
        aadBuffer.reset()
        payloadBuffer.reset()
    }

    private fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val tag = computeCbcMac(plaintext, aad)
        val s0 = encryptCounterBlock(0)
        val out = ByteArray(plaintext.size + macSize)
        ctrXor(plaintext, 0, plaintext.size, out, 0)
        for (i in 0 until macSize) {
            out[plaintext.size + i] = (tag[i].toInt() xor s0[i].toInt()).toByte()
        }
        return out
    }

    @Throws(SecurityException::class)
    private fun decrypt(ciphertextWithTag: ByteArray, aad: ByteArray): ByteArray {
        if (ciphertextWithTag.size < macSize) {
            throw SecurityException("AES-CCM ciphertext shorter than MAC tag")
        }
        val dataLen = ciphertextWithTag.size - macSize
        val plaintext = ByteArray(dataLen)
        ctrXor(ciphertextWithTag, 0, dataLen, plaintext, 0)

        val s0 = encryptCounterBlock(0)
        val receivedTag = ByteArray(macSize)
        for (i in 0 until macSize) {
            receivedTag[i] = (ciphertextWithTag[dataLen + i].toInt() xor s0[i].toInt()).toByte()
        }

        val expectedTag = computeCbcMac(plaintext, aad)
        if (!JcaMessageDigest.isEqual(receivedTag, expectedTag)) {
            Arrays.fill(plaintext, 0.toByte())
            throw SecurityException("AES-CCM mac check failed")
        }
        return plaintext
    }

    private fun ctrXor(
        src: ByteArray,
        srcOff: Int,
        len: Int,
        dst: ByteArray,
        dstOff: Int,
    ) {
        var offset = 0
        var counter = 1
        while (offset < len) {
            val keystream = encryptCounterBlock(counter++)
            val chunk = minOf(BLOCK_SIZE, len - offset)
            for (i in 0 until chunk) {
                dst[dstOff + offset + i] =
                    (src[srcOff + offset + i].toInt() xor keystream[i].toInt()).toByte()
            }
            offset += chunk
        }
    }

    private fun encryptCounterBlock(counter: Int): ByteArray {
        val l = 15 - nonce.size
        val ctrBlock = ByteArray(BLOCK_SIZE)
        ctrBlock[0] = (l - 1).toByte()
        System.arraycopy(nonce, 0, ctrBlock, 1, nonce.size)
        var c = counter
        for (i in BLOCK_SIZE - 1 downTo BLOCK_SIZE - l) {
            ctrBlock[i] = (c and 0xFF).toByte()
            c = c ushr 8
        }
        return aes.doFinal(ctrBlock)
    }

    private fun computeCbcMac(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val l = 15 - nonce.size
        val b0 = ByteArray(BLOCK_SIZE)
        val aadFlag = if (aad.isNotEmpty()) 0x40 else 0x00
        val mField = ((macSize - 2) / 2) shl 3
        val lField = l - 1
        b0[0] = (aadFlag or mField or lField).toByte()
        System.arraycopy(nonce, 0, b0, 1, nonce.size)
        var q = plaintext.size
        for (i in BLOCK_SIZE - 1 downTo BLOCK_SIZE - l) {
            b0[i] = (q and 0xFF).toByte()
            q = q ushr 8
        }

        var state = aes.doFinal(b0)

        if (aad.isNotEmpty()) {
            val encodedAad = encodeAad(aad)
            var off = 0
            while (off < encodedAad.size) {
                state = xorAndEncrypt(state, encodedAad, off, BLOCK_SIZE)
                off += BLOCK_SIZE
            }
        }

        var off = 0
        while (off < plaintext.size) {
            val chunk = minOf(BLOCK_SIZE, plaintext.size - off)
            state = xorAndEncrypt(state, plaintext, off, chunk)
            off += chunk
        }

        return state.copyOf(macSize)
    }

    private fun xorAndEncrypt(
        state: ByteArray,
        block: ByteArray,
        off: Int,
        len: Int,
    ): ByteArray {
        val x = state.copyOf()
        for (i in 0 until len) {
            x[i] = (x[i].toInt() xor block[off + i].toInt()).toByte()
        }
        return aes.doFinal(x)
    }

    private fun encodeAad(aad: ByteArray): ByteArray {
        val len = aad.size
        val header =
            when {
                len < 0xFF00 -> byteArrayOf(((len ushr 8) and 0xFF).toByte(), (len and 0xFF).toByte())
                else ->
                    byteArrayOf(
                        0xFF.toByte(),
                        0xFE.toByte(),
                        ((len ushr 24) and 0xFF).toByte(),
                        ((len ushr 16) and 0xFF).toByte(),
                        ((len ushr 8) and 0xFF).toByte(),
                        (len and 0xFF).toByte(),
                    )
            }
        val total = header.size + len
        val paddedLen = ((total + BLOCK_SIZE - 1) / BLOCK_SIZE) * BLOCK_SIZE
        val out = ByteArray(paddedLen)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(aad, 0, out, header.size, len)
        return out
    }

    private companion object {
        const val BLOCK_SIZE = 16
    }
}
