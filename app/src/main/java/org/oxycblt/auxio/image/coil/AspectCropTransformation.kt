/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AspectCropTransformation.kt is part of Auxio.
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

package org.oxycblt.auxio.image.coil

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.roundToInt

/** Center-crops a bitmap to a target width/height [aspectRatio] (e.g. 4f / 3f). */
class AspectCropTransformation(private val aspectRatio: Float) : Transformation() {
    override val cacheKey: String = "AspectCropTransformation:$aspectRatio"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val srcW = input.width
        val srcH = input.height
        if (srcW <= 0 || srcH <= 0) return input

        val srcRatio = srcW.toFloat() / srcH.toFloat()
        val dstW: Int
        val dstH: Int
        if (srcRatio > aspectRatio) {
            dstH = srcH
            dstW = (srcH * aspectRatio).roundToInt().coerceIn(1, srcW)
        } else {
            dstW = srcW
            dstH = (srcW / aspectRatio).roundToInt().coerceIn(1, srcH)
        }
        val x = ((srcW - dstW) / 2).coerceAtLeast(0)
        val y = ((srcH - dstH) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(input, x, y, dstW, dstH)
    }

    companion object {
        val RATIO_4_3 = AspectCropTransformation(4f / 3f)
    }
}
