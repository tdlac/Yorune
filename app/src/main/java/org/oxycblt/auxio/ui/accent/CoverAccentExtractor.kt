/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CoverAccentExtractor.kt is part of Auxio.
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

package org.oxycblt.auxio.ui.accent

import android.graphics.Bitmap
import com.google.android.material.color.utilities.Hct
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** Extracts a readable HCT seed from the dominant colorful region of a cover. */
object CoverAccentExtractor {
    private const val BUCKET_COUNT = 36
    private const val MIN_ALPHA = 200
    private const val MIN_COLOR_RATIO = 0.03
    private const val MIN_TONE = 12.0
    private const val MAX_TONE = 92.0
    private const val MIN_CHROMA = 16.0
    internal const val SAMPLE_EDGE = 64

    fun extractSeed(pixels: IntArray): Int? {
        if (pixels.isEmpty()) return null
        val counts = IntArray(BUCKET_COUNT)
        val chromaSums = DoubleArray(BUCKET_COUNT)
        val hueVectorX = DoubleArray(BUCKET_COUNT)
        val hueVectorY = DoubleArray(BUCKET_COUNT)
        var validCount = 0

        for (pixel in pixels) {
            if (((pixel ushr 24) and 0xFF) < MIN_ALPHA) continue
            val hct = Hct.fromInt(pixel)
            if (hct.tone < MIN_TONE || hct.tone > MAX_TONE || hct.chroma < MIN_CHROMA) continue
            val bucket = floor(hct.hue / 10.0).toInt().coerceIn(0, BUCKET_COUNT - 1)
            counts[bucket]++
            chromaSums[bucket] += hct.chroma
            hueVectorX[bucket] += cos(Math.toRadians(hct.hue))
            hueVectorY[bucket] += sin(Math.toRadians(hct.hue))
            validCount++
        }

        if (validCount.toDouble() / pixels.size < MIN_COLOR_RATIO) return null
        val bucket =
            (0 until BUCKET_COUNT).maxByOrNull { index ->
                val count = counts[index]
                if (count == 0) 0.0 else count * (1.0 + chromaSums[index] / count / 50.0)
            } ?: return null
        if (counts[bucket] == 0) return null

        val hue =
            Math.toDegrees(atan2(hueVectorY[bucket], hueVectorX[bucket])).mod(360.0)
        val chroma = (chromaSums[bucket] / counts[bucket]).coerceIn(24.0, 64.0)
        return Hct.from(hue, chroma, 60.0).toInt()
    }

    fun extractSeed(bitmap: Bitmap): Int? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val software =
            if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            } else {
                bitmap
            }
        val scale =
            minOf(1.0, SAMPLE_EDGE.toDouble() / maxOf(software.width, software.height))
        val sampled =
            if (scale < 1.0) {
                Bitmap.createScaledBitmap(
                    software,
                    (software.width * scale).toInt().coerceAtLeast(1),
                    (software.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                software
            }
        val pixels = IntArray(sampled.width * sampled.height)
        sampled.getPixels(pixels, 0, sampled.width, 0, 0, sampled.width, sampled.height)
        if (sampled !== software) sampled.recycle()
        if (software !== bitmap) software.recycle()
        return extractSeed(pixels)
    }
}
