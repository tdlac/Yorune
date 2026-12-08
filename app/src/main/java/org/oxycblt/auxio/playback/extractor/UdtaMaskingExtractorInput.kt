/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * UdtaMaskingExtractorInput.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.extractor

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.mp4.Mp4Extractor

/**
 * An [ExtractorInput] wrapper that monitors atom headers read by [Mp4Extractor] and masks 'udta'
 * (0x75647461) atom headers into 'free' (0x66726565).
 *
 * This prevents [Mp4Extractor] from attempting to parse potentially malformed metadata (e.g.
 * invalid 'meta' / 'ilst' child atoms) which would otherwise cause unrecoverable playback
 * exceptions / crashes.
 */
@OptIn(UnstableApi::class)
class UdtaMaskingExtractorInput(input: ExtractorInput) : ForwardingExtractorInput(input) {

    override fun readFully(
        target: ByteArray,
        offset: Int,
        length: Int,
        allowEndOfInput: Boolean,
    ): Boolean {
        val success = super.readFully(target, offset, length, allowEndOfInput)
        if (success) {
            maskUdtaIfNeeded(target, offset, length)
        }
        return success
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int) {
        super.readFully(target, offset, length)
        maskUdtaIfNeeded(target, offset, length)
    }

    /**
     * Checks if the data just read starts with an atom header with type 'udta'. In MP4, standard
     * atom headers are 8 bytes: 4 bytes length, followed by 4 bytes type. When reading standard
     * atom headers, [Mp4Extractor.readAtomHeader] calls: `input.readFully(atomHeader.getData(), 0,
     * Atom.HEADER_SIZE, true)` where Atom.HEADER_SIZE == 8.
     *
     * If bytes [offset + 4 .. offset + 7] match 'u','d','t','a', we replace 'udta' with 'free' so
     * that [Mp4Extractor] cleanly skips the atom.
     */
    private fun maskUdtaIfNeeded(target: ByteArray, offset: Int, length: Int) {
        if (length >= 8 && target.size >= offset + 8) {
            if (
                target[offset + 4] == 'u'.code.toByte() &&
                    target[offset + 5] == 'd'.code.toByte() &&
                    target[offset + 6] == 't'.code.toByte() &&
                    target[offset + 7] == 'a'.code.toByte()
            ) {
                target[offset + 4] = 'f'.code.toByte()
                target[offset + 5] = 'r'.code.toByte()
                target[offset + 6] = 'e'.code.toByte()
                target[offset + 7] = 'e'.code.toByte()
            }
        }
    }
}
