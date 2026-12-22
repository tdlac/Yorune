package org.oxycblt.auxio.webdav.zip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ZipCryptoAndUrlTest {

    @Test
    fun zipUrlRoundtripPreservesNestedUnicodePath() {
        val archive = "https://cloud.example.com/dav/RJ0123456%20作品.zip?token=a&b=1"
        val entryPath = "RJ0123456/MP3/有水声/01_耳かき & 囁き.mp3"

        val built = ZipUrl.build(archive, entryPath)
        assertTrue(ZipUrl.isZipUrl(built))
        assertFalse(ZipUrl.isZipUrl(archive))

        assertEquals(archive, ZipUrl.extractArchiveUrl(built))
        assertEquals(entryPath, ZipUrl.extractEntryPath(built))

        // Nested 2-layer ZIP URL
        val innerZipUrl = ZipUrl.build(archive, "MP3.zip")
        val nestedTrackUrl = ZipUrl.build(innerZipUrl, "有水声/01_耳かき.mp3")
        assertEquals(archive, ZipUrl.extractRootArchiveUrl(nestedTrackUrl))
        assertEquals("MP3/有水声/01_耳かき.mp3", ZipUrl.extractFullNestedPath(nestedTrackUrl))
    }

    @Test
    fun legacyZipCharsetDisambiguatesGbkAndShiftJis() {
        val gbk = java.nio.charset.Charset.forName("GBK")
        val ms932 = java.nio.charset.Charset.forName("MS932")

        val cnSamples =
            listOf(
                "致谢.txt",
                "K56每晚被哥哥同学qj的梦到底是不是真的·剧情部分.wav",
                "109师生互动叫春.mp3",
            )
        val cnBytes = cnSamples.map { it.toByteArray(gbk) }
        val cnGbkScore = cnBytes.sumOf { scoreName(String(it, gbk)) }
        val cnMs932Score = cnBytes.sumOf { scoreName(String(it, ms932)) }
        assertTrue("GBK ($cnGbkScore) should beat MS932 ($cnMs932Score) on CN archive", cnGbkScore > cnMs932Score)

        val jpSamples =
            listOf(
                "おやすみ彼氏_耳かき.mp3",
                "トラック01_ささやき.wav",
            )
        val jpBytes = jpSamples.map { it.toByteArray(ms932) }
        val jpGbkScore = jpBytes.sumOf { scoreName(String(it, gbk)) }
        val jpMs932Score = jpBytes.sumOf { scoreName(String(it, ms932)) }
        assertTrue("MS932 ($jpMs932Score) should beat GBK ($jpGbkScore) on JP archive", jpMs932Score > jpGbkScore)
    }

    private fun scoreName(text: String): Int {
        var score = 0
        for (ch in text) {
            val code = ch.code
            score +=
                when {
                    ch == '\uFFFD' -> -100
                    code < 0x20 || code in 0x7F..0x9F -> -20
                    code in 0xE000..0xF8FF -> -20
                    code in 0xFF61..0xFF9F -> -12
                    code in 0x3040..0x309F -> 6
                    code in 0x30A0..0x30FF -> 6
                    code in 0x4E00..0x9FFF -> 2
                    ch in "【】《》（）·—…、。，！？「」『』〜～" -> 3
                    code in 0x20..0x7E -> 1
                    else -> -2
                }
        }
        return score
    }

    @Test
    fun zipCryptoDecryptsAndRejectsWrongPassword() {
        val plain = "WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nおやすみなさい".toByteArray(StandardCharsets.UTF_8)
        val crc = CRC32().apply { update(plain) }.value
        val password = "yorune-secret-123"
        val checkByte = ((crc ushr 24) and 0xFF).toInt()

        val encrypted = encryptZipCrypto(plain, password, checkByte)

        val decrypted =
            ZipCryptoInputStream(
                    ByteArrayInputStream(encrypted),
                    password,
                    checkByte,
                )
                .use { it.readBytes() }
        assertArrayEquals(plain, decrypted)

        try {
            ZipCryptoInputStream(
                    ByteArrayInputStream(encrypted),
                    "wrong-password",
                    checkByte,
                )
                .use { it.readBytes() }
            fail("Expected ZipPasswordException for wrong password")
        } catch (_: ZipPasswordException) {
            // Expected
        }
    }

    @Test
    fun winZipAes256DecryptsAndRejectsWrongPassword() {
        val plain = ByteArray(1024) { (it * 31 + 7).toByte() }
        val password = "aes-pass-パスワード"
        val strength = 3 // AES-256
        val salt = ByteArray(16) { (it + 1).toByte() }

        val keyLen = 32
        val derived =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                .generateSecret(PBEKeySpec(password.toCharArray(), salt, 1000, (keyLen * 2 + 2) * 8))
                .encoded
        val aesKey = derived.copyOfRange(0, keyLen)
        val verifier = derived.copyOfRange(keyLen * 2, keyLen * 2 + 2)

        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
        val encryptedBody = ByteArray(plain.size)
        val counterBlock = ByteArray(16)
        var counter = 1L
        var offset = 0
        while (offset < plain.size) {
            var c = counter++
            for (i in 0 until 8) {
                counterBlock[i] = (c and 0xFF).toByte()
                c = c ushr 8
            }
            val keystream = cipher.doFinal(counterBlock)
            val chunk = minOf(16, plain.size - offset)
            for (i in 0 until chunk) {
                encryptedBody[offset + i] = (plain[offset + i].toInt() xor keystream[i].toInt()).toByte()
            }
            offset += chunk
        }
        val fakeAuthCode = ByteArray(10)

        val raw =
            ByteArrayOutputStream().apply {
                write(salt)
                write(verifier)
                write(encryptedBody)
                write(fakeAuthCode)
            }.toByteArray()

        val decrypted =
            WinZipAesInputStream(
                    ByteArrayInputStream(raw),
                    password = password,
                    aesStrength = strength,
                    compressedTotalSize = raw.size.toLong(),
                )
                .use { it.readBytes() }
        assertArrayEquals(plain, decrypted)

        try {
            WinZipAesInputStream(
                    ByteArrayInputStream(raw),
                    password = "wrong-password",
                    aesStrength = strength,
                    compressedTotalSize = raw.size.toLong(),
                )
                .use { it.readBytes() }
            fail("Expected ZipPasswordException for wrong AES password")
        } catch (_: ZipPasswordException) {
            // Expected
        }
    }

    @Test
    fun zipCryptoNonAsciiGbkPasswordFallbackDecrypts() {
        val plain = "hello gbk password".toByteArray(StandardCharsets.UTF_8)
        val crc = CRC32().apply { update(plain) }.value
        val checkByte = ((crc ushr 24) and 0xFF).toInt()
        val password = "密码测试"
        val gbkBytes = password.toByteArray(java.nio.charset.Charset.forName("GBK"))

        val encrypted = encryptZipCryptoBytes(plain, gbkBytes, checkByte)
        val candidates = zipCryptoPasswordCandidates(password)
        assertTrue("Non-ASCII password should produce UTF-8 + GBK candidates", candidates.size >= 2)
        assertTrue(candidates.any { it.contentEquals(gbkBytes) })

        var decrypted: ByteArray? = null
        for (cand in candidates) {
            try {
                decrypted =
                    ZipCryptoInputStream(ByteArrayInputStream(encrypted), cand, checkByte).use {
                        it.readBytes()
                    }
                break
            } catch (_: ZipPasswordException) {
                // try next charset
            }
        }
        assertNotNull("Expected GBK candidate to decrypt payload", decrypted)
        assertArrayEquals(plain, decrypted)
    }

    @Test
    fun detectUnsupportedArchiveMagicIdentifiesRarAnd7z() {
        val rarHeader = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        val rarErr = detectUnsupportedArchiveMagic(rarHeader)
        assertNotNull(rarErr)
        assertEquals("RAR", rarErr!!.detectedFormat)

        val sevenZHeader = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0x00, 0x04)
        val sevenZErr = detectUnsupportedArchiveMagic(sevenZHeader)
        assertNotNull(sevenZErr)
        assertEquals("7z", sevenZErr!!.detectedFormat)

        val zipHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)
        assertEquals(null, detectUnsupportedArchiveMagic(zipHeader))
    }

    @Test
    fun maxAllowedExtractedBytesCapsDecompressionBombs() {
        // Small entry gets at least 64 MB safety margin
        assertEquals(64L * 1024L * 1024L + 1024L, maxAllowedExtractedBytes(1024L))
        // 500 MB WAV gets 1000 MB cap
        assertEquals(1000L * 1024L * 1024L, maxAllowedExtractedBytes(500L * 1024L * 1024L))
        // Huge declared size or overflow is clamped at 4 GB hard ceiling
        assertEquals(MAX_EXTRACT_HARD_CAP_BYTES, maxAllowedExtractedBytes(3L * 1024L * 1024L * 1024L))
        assertEquals(MAX_EXTRACT_HARD_CAP_BYTES, maxAllowedExtractedBytes(Long.MAX_VALUE))
    }

    private fun encryptZipCrypto(plain: ByteArray, password: String, checkByte: Int): ByteArray =
        encryptZipCryptoBytes(plain, password.toByteArray(StandardCharsets.UTF_8), checkByte)

    private fun encryptZipCryptoBytes(
        plain: ByteArray,
        passwordBytes: ByteArray,
        checkByte: Int,
    ): ByteArray {
        val keys = intArrayOf(0x12345678, 0x23456789, 0x34567890)
        val crcTable =
            IntArray(256) { n ->
                var c = n
                repeat(8) { c = if ((c and 1) != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
                c
            }

        fun updateKeys(b: Int) {
            keys[0] = crcTable[(keys[0] xor (b and 0xFF)) and 0xFF] xor (keys[0] ushr 8)
            keys[1] = keys[1] + (keys[0] and 0xFF)
            keys[1] = keys[1] * 134775813 + 1
            keys[2] = crcTable[(keys[2] xor (keys[1] ushr 24)) and 0xFF] xor (keys[2] ushr 8)
        }

        fun decryptByte(): Int {
            val temp = (keys[2] and 0xFFFF) or 2
            return ((temp * (temp xor 1)) ushr 8) and 0xFF
        }

        for (b in passwordBytes) {
            updateKeys(b.toInt() and 0xFF)
        }

        val out = ByteArray(12 + plain.size)
        val header = ByteArray(12) { idx -> if (idx == 11) checkByte.toByte() else (idx * 17 + 3).toByte() }
        for (i in 0 until 12) {
            val p = header[i].toInt() and 0xFF
            val c = p xor decryptByte()
            updateKeys(p)
            out[i] = c.toByte()
        }
        for (i in plain.indices) {
            val p = plain[i].toInt() and 0xFF
            val c = p xor decryptByte()
            updateKeys(p)
            out[12 + i] = c.toByte()
        }
        return out
    }
}
