/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ZipCrypto.kt is part of Auxio.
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

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal const val MAX_EXTRACT_HARD_CAP_BYTES = 4L * 1024L * 1024L * 1024L

/**
 * Computes a safe upper bound on decompressed bytes written for a single ZIP entry to block
 * decompression bombs or corrupt infinite DEFLATE streams from filling device storage.
 */
internal fun maxAllowedExtractedBytes(declaredUncompressedSize: Long): Long {
    val base = declaredUncompressedSize.coerceAtLeast(0L)
    val doubled = if (base > Long.MAX_VALUE / 2L) MAX_EXTRACT_HARD_CAP_BYTES else base * 2L
    val margin = 64L * 1024L * 1024L
    val plusMargin = if (base > Long.MAX_VALUE - margin) MAX_EXTRACT_HARD_CAP_BYTES else base + margin
    return maxOf(doubled, plusMargin).coerceAtMost(MAX_EXTRACT_HARD_CAP_BYTES)
}

/** Thrown when an encrypted ZIP entry requires a password or the supplied password is wrong. */
class ZipPasswordException(message: String) : IOException(message)

/** Thrown when a file with a `.zip` extension is actually another archive format (e.g. RAR / 7z). */
class ZipFormatNotSupportedException(
    val detectedFormat: String,
    message: String,
) : IOException(message)

/**
 * Inspects the leading magic bytes of a non-ZIP file to give a clear error when users have
 * renamed RAR or 7z archives to `.zip`.
 */
internal fun detectUnsupportedArchiveMagic(header: ByteArray): ZipFormatNotSupportedException? {
    if (
        header.size >= 4 &&
            header[0] == 0x52.toByte() && // 'R'
            header[1] == 0x61.toByte() && // 'a'
            header[2] == 0x72.toByte() && // 'r'
            header[3] == 0x21.toByte() // '!'
    ) {
        return ZipFormatNotSupportedException(
            detectedFormat = "RAR",
            message = "该文件实际为 RAR 格式（仅后缀为 .zip），暂仅支持标准 ZIP 压缩包",
        )
    }
    if (
        header.size >= 6 &&
            header[0] == 0x37.toByte() && // '7'
            header[1] == 0x7A.toByte() && // 'z'
            header[2] == 0xBC.toByte() &&
            header[3] == 0xAF.toByte() &&
            header[4] == 0x27.toByte() &&
            header[5] == 0x1C.toByte()
    ) {
        return ZipFormatNotSupportedException(
            detectedFormat = "7z",
            message = "该文件实际为 7z 格式（仅后缀为 .zip），暂仅支持标准 ZIP 压缩包",
        )
    }
    return null
}

/**
 * Returns candidate byte encodings for Traditional ZipCrypto passwords.
 * ASCII passwords only need UTF-8; non-ASCII passwords (Chinese / Japanese) may have been
 * packed on Windows with GBK or Shift-JIS (MS932) instead of UTF-8.
 */
internal fun zipCryptoPasswordCandidates(password: String): List<ByteArray> {
    val utf8 = password.toByteArray(StandardCharsets.UTF_8)
    if (password.all { it.code <= 0x7F }) return listOf(utf8)
    val result = mutableListOf(utf8)
    for (charsetName in listOf("GBK", "MS932")) {
        val bytes =
            runCatching { password.toByteArray(java.nio.charset.Charset.forName(charsetName)) }
                .getOrNull() ?: continue
        if (result.none { it.contentEquals(bytes) }) {
            result += bytes
        }
    }
    return result
}

/**
 * Pure-Kotlin PKWARE Traditional ZipCrypto streaming decryptor.
 * Verifies the 12-byte encryption header immediately in the constructor and throws
 * [ZipPasswordException] on mismatch.
 */
internal class ZipCryptoInputStream(
    source: InputStream,
    passwordBytes: ByteArray,
    expectedCheckByte: Int,
    altCheckByte: Int = -1,
) : FilterInputStream(source) {
    constructor(
        source: InputStream,
        password: String,
        expectedCheckByte: Int,
        altCheckByte: Int = -1,
    ) : this(source, password.toByteArray(StandardCharsets.UTF_8), expectedCheckByte, altCheckByte)

    private var key0 = 0x12345678
    private var key1 = 0x23456789
    private var key2 = 0x34567890

    init {
        for (b in passwordBytes) {
            updateKeys(b.toInt() and 0xFF)
        }
        val header = ByteArray(12)
        readFully(source, header)
        for (i in 0 until 12) {
            val dec = (header[i].toInt() and 0xFF) xor decryptByte()
            updateKeys(dec)
            header[i] = dec.toByte()
        }
        val check = header[11].toInt() and 0xFF
        val okPrimary = check == (expectedCheckByte and 0xFF)
        val okAlt = altCheckByte >= 0 && check == (altCheckByte and 0xFF)
        if (!okPrimary && !okAlt) {
            throw ZipPasswordException("ZIP 密码错误")
        }
    }

    override fun read(): Int {
        val raw = `in`.read()
        if (raw == -1) return -1
        val dec = (raw and 0xFF) xor decryptByte()
        updateKeys(dec)
        return dec
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = `in`.read(b, off, len)
        if (n <= 0) return n
        for (i in off until off + n) {
            val dec = (b[i].toInt() and 0xFF) xor decryptByte()
            updateKeys(dec)
            b[i] = dec.toByte()
        }
        return n
    }

    private fun decryptByte(): Int {
        val temp = (key2 or 2) and 0xFFFF
        return ((temp * (temp xor 1)) ushr 8) and 0xFF
    }

    private fun updateKeys(c: Int) {
        key0 = crc32(key0, c)
        key1 = (key1 + (key0 and 0xFF)) * 134775813 + 1
        key2 = crc32(key2, (key1 ushr 24) and 0xFF)
    }

    private companion object {
        private val CRC_TABLE =
            IntArray(256) { i ->
                var c = i
                repeat(8) { c = if ((c and 1) != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
                c
            }

        private fun crc32(crc: Int, b: Int): Int = (crc ushr 8) xor CRC_TABLE[(crc xor b) and 0xFF]

        fun readFully(input: InputStream, buf: ByteArray) {
            var pos = 0
            while (pos < buf.size) {
                val n = input.read(buf, pos, buf.size - pos)
                if (n < 0) throw IOException("ZIP 加密头不完整")
                pos += n
            }
        }
    }
}

/**
 * Pure-Kotlin WinZip AES-128 / AES-192 / AES-256 (AE-1 / AE-2, method 99) streaming decryptor.
 * Uses PBKDF2-HMAC-SHA1 key derivation + little-endian counter AES-CTR per WinZip specification.
 */
internal class WinZipAesInputStream(
    source: InputStream,
    password: String,
    aesStrength: Int,
    compressedTotalSize: Long,
) : FilterInputStream(source) {
    private val keyBytes: Int =
        when (aesStrength) {
            1 -> 16 // AES-128
            2 -> 24 // AES-192
            3 -> 32 // AES-256
            else -> throw IOException("不支持的 WinZip AES 强度: $aesStrength")
        }
    private val saltBytes: Int = keyBytes / 2
    private val cipher: Cipher
    private val counterBlock = ByteArray(16)
    private var keystream = ByteArray(16)
    private var keystreamPos = 16
    private var counter = 1L
    private var payloadRemaining: Long

    init {
        val overhead = saltBytes + 2 + 10
        if (compressedTotalSize < overhead) {
            throw IOException("WinZip AES 数据长度无效")
        }
        payloadRemaining = compressedTotalSize - overhead

        val salt = ByteArray(saltBytes)
        readFully(source, salt)
        val pwdVerify = ByteArray(2)
        readFully(source, pwdVerify)

        val derivedLen = keyBytes * 2 + 2
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        val spec = PBEKeySpec(password.toCharArray(), salt, 1000, derivedLen * 8)
        val derived = factory.generateSecret(spec).encoded

        val expectedVerify0 = derived[keyBytes * 2]
        val expectedVerify1 = derived[keyBytes * 2 + 1]
        if (pwdVerify[0] != expectedVerify0 || pwdVerify[1] != expectedVerify1) {
            throw ZipPasswordException("ZIP 密码错误")
        }

        val aesKey = derived.copyOfRange(0, keyBytes)
        cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
    }

    override fun read(): Int {
        if (payloadRemaining <= 0L) return -1
        val b = `in`.read()
        if (b == -1) return -1
        payloadRemaining--
        return (b and 0xFF) xor (nextKeystreamByte().toInt() and 0xFF)
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (payloadRemaining <= 0L) return -1
        val toRead = minOf(len.toLong(), payloadRemaining).toInt()
        val n = `in`.read(b, off, toRead)
        if (n <= 0) return n
        payloadRemaining -= n
        for (i in off until off + n) {
            b[i] = ((b[i].toInt() and 0xFF) xor (nextKeystreamByte().toInt() and 0xFF)).toByte()
        }
        return n
    }

    private fun nextKeystreamByte(): Byte {
        if (keystreamPos >= 16) {
            // WinZip AES-CTR uses little-endian counter starting at 1
            var c = counter++
            for (i in 0 until 8) {
                counterBlock[i] = (c and 0xFF).toByte()
                c = c ushr 8
            }
            for (i in 8 until 16) counterBlock[i] = 0
            keystream = cipher.doFinal(counterBlock)
            keystreamPos = 0
        }
        return keystream[keystreamPos++]
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var pos = 0
        while (pos < buf.size) {
            val n = input.read(buf, pos, buf.size - pos)
            if (n < 0) throw IOException("WinZip AES 头不完整")
            pos += n
        }
    }
}
