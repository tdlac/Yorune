/*
 * Copyright (c) 2026 Auxio Project
 * Modified by tdlac, 2026
 * CoverCompositionFetcher.kt is part of Auxio.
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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.drawable.toDrawable
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.size.Size
import coil3.size.pxOrElse
import java.io.IOException
import kotlin.math.min
import kotlin.random.Random
import kotlin.random.nextInt
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.oxycblt.musikr.covers.CoverCollection

interface CoverComposition {
    val covers: CoverCollection
    val seed: Int
}

abstract class CoverCompositionFetcher(
    private val context: Context,
    private val data: CoverComposition,
    private val size: Size,
) : Fetcher {
    final override suspend fun fetch(): FetchResult {
        val squareSize =
            min(size.width.pxOrElse { 512 }, size.height.pxOrElse { 512 }).coerceAtLeast(1)
        val bitmaps =
            data.covers.covers
                .asFlow()
                .mapNotNull { cover -> cover.open() }
                .mapNotNull { stream ->
                    val bytes = stream.use { it.readBytes() }
                    if (bytes.isEmpty()) null else decodeSampled(bytes, squareSize)
                }
                .take(4)
                .toList()
        if (bitmaps.size < 4) {
            // 同上：null 会被 Coil 理解成「没有 fetcher 支持这份数据」，把「一张都解不出来」
            // 报成客户端不认识这个组合对象。
            val first =
                bitmaps.firstOrNull()
                    ?: throw IOException("Cover composition has no decodable member")
            return ImageFetchResult(
                image = first.toDrawable(context.resources).asImage(),
                isSampled = true,
                dataSource = DataSource.DISK,
            )
        }

        val random = Random(data.seed)
        for (i in 0..10) {
            // cycle random a few times
            random.nextLong()
        }
        for (i in 0..random.nextInt(1..30)) {
            // then cycle it some more
            random.nextLong()
        }
        return ImageFetchResult(
            image = compose(bitmaps, squareSize, random).toDrawable(context.resources).asImage(),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    /**
     * Decode [bytes] at the largest power-of-two scale whose short edge still covers [target].
     *
     * The composed tiles are drawn into a card-sized square, but library covers reach 70 megapixels
     * (270 MB of ARGB_8888 each), and four of them are held at once. Only the ratio is read from
     * the bitmap, so sampling it down costs no layout and no sharpness at the drawn size.
     */
    private fun decodeSampled(bytes: ByteArray, target: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options =
            BitmapFactory.Options().apply {
                val shortEdge = min(bounds.outWidth, bounds.outHeight)
                if (shortEdge > 0) {
                    var sample = 1
                    while (shortEdge / (sample * 2) >= target) {
                        sample *= 2
                    }
                    inSampleSize = sample
                }
            }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /**
     * Compose the given input cover data into a single FetchResult containing a composed cover
     * bitmap.
     *
     * @param bitmaps The bitmaps to use.
     * @param size The size of the square bitmap you should create.
     */
    protected abstract fun compose(bitmaps: List<Bitmap>, size: Int, random: Random): Bitmap

    protected fun drawBitmapCover(canvas: Canvas, bitmap: Bitmap, dest: RectF, paint: Paint) {
        val bitmapRatio = bitmap.width.toFloat() / bitmap.height.toFloat()
        val destRatio = dest.width() / dest.height()

        val srcRect = Rect(0, 0, bitmap.width, bitmap.height)

        // crop the bitmap if it's not properly 1:1
        if (bitmapRatio > destRatio) {
            val newWidth = (bitmap.height * destRatio).toInt()
            val xOffset = (bitmap.width - newWidth) / 2
            srcRect.left = xOffset
            srcRect.right = xOffset + newWidth
        } else {
            val newHeight = (bitmap.width / destRatio).toInt()
            val yOffset = (bitmap.height - newHeight) / 2
            srcRect.top = yOffset
            srcRect.bottom = yOffset + newHeight
        }

        canvas.drawBitmap(bitmap, srcRect, dest, paint)
    }

    protected fun seededZOrder(n: Int, random: Random): List<Int> =
        (0 until n).toList().shuffled(random)
}
