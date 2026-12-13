/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CallSnapshotExporter.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.lyrics.LyricFrameFocus

/**
 * 离屏合成沉浸通话态「此刻剧照」：仅包含清晰背景画面 + 氛围暗渐变 + 被叫方名/时长 + 当前台词，
 * 排除所有底部按钮与操作控件，直接写入系统相册 `Pictures/Yorune/`。
 */
object CallSnapshotExporter {

    suspend fun exportToGallery(
        context: Context,
        drawable: Drawable?,
        focus: LyricFrameFocus,
        speakerName: String,
        timerText: String,
        lyricText: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                    val outW = 1080
                    val outH = 1920
                    val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    canvas.drawColor(Color.rgb(14, 16, 19))

                    if (drawable != null && drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                        val dw = drawable.intrinsicWidth
                        val dh = drawable.intrinsicHeight
                        val srcBmp = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
                        val srcCanvas = Canvas(srcBmp)
                        drawable.setBounds(0, 0, dw, dh)
                        drawable.draw(srcCanvas)

                        val viewAspect = outW.toFloat() / outH.toFloat()
                        val imageAspect = dw.toFloat() / dh.toFloat()
                        val rect = focus.normalizedRect(viewAspect, imageAspect)
                        val srcL = rect.left * dw
                        val srcT = rect.top * dh
                        val srcW = (rect.width() * dw).coerceAtLeast(1f)
                        val srcH = (rect.height() * dh).coerceAtLeast(1f)
                        val scale = max(outW.toFloat() / srcW, outH.toFloat() / srcH)
                        val dx = -srcL * scale + (outW - srcW * scale) * 0.5f
                        val dy = -srcT * scale + (outH - srcH * scale) * 0.5f
                        val m = Matrix().apply {
                            setScale(scale, scale)
                            postTranslate(dx, dy)
                        }
                        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        canvas.drawBitmap(srcBmp, m, imgPaint)
                        srcBmp.recycle()
                    }

                    // 柔暗氛围渐变（无任何控件入镜）
                    val scrimPaint =
                        Paint().apply {
                            shader =
                                LinearGradient(
                                    0f,
                                    0f,
                                    0f,
                                    outH.toFloat(),
                                    intArrayOf(
                                        Color.argb(128, 8, 10, 12),
                                        Color.argb(18, 8, 10, 12),
                                        Color.argb(24, 8, 10, 12),
                                        Color.argb(165, 8, 10, 12),
                                        Color.argb(228, 8, 10, 12),
                                    ),
                                    floatArrayOf(0f, 0.18f, 0.45f, 0.78f, 1f),
                                    Shader.TileMode.CLAMP,
                                )
                        }
                    canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), scrimPaint)

                    val lyricTypeface =
                        runCatching { ResourcesCompat.getFont(context, R.font.auxio_lyric_sc_bold) }
                            .getOrNull() ?: Typeface.DEFAULT_BOLD

                    // 顶部轻标：男主名 + 通话时长
                    val headerPaint =
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(230, 245, 245, 242)
                            textSize = 42f
                            textAlign = Paint.Align.CENTER
                            typeface = lyricTypeface
                            setShadowLayer(12f, 0f, 2f, Color.argb(140, 0, 0, 0))
                        }
                    if (speakerName.isNotBlank()) {
                        canvas.drawText(speakerName, outW * 0.5f, 148f, headerPaint)
                    }
                    val subPaint =
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(175, 242, 242, 238)
                            textSize = 30f
                            textAlign = Paint.Align.CENTER
                        }
                    canvas.drawText(timerText, outW * 0.5f, 198f, subPaint)

                    // 下部台词
                    if (lyricText.isNotBlank()) {
                        val textPaint =
                            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.rgb(248, 248, 244)
                                textSize = 54f
                                typeface = lyricTypeface
                                setShadowLayer(18f, 0f, 4f, Color.argb(180, 0, 0, 0))
                            }
                        val maxTextW = outW - 144
                        val layout =
                            StaticLayout.Builder.obtain(
                                    lyricText,
                                    0,
                                    lyricText.length,
                                    textPaint,
                                    maxTextW,
                                )
                                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                                .setLineSpacing(0f, 1.35f)
                                .setMaxLines(4)
                                .build()
                        canvas.save()
                        val y = outH - 220f - layout.height
                        canvas.translate(72f, y)
                        layout.draw(canvas)
                        canvas.restore()
                    }

                    val fileName = "Yorune_Call_${System.currentTimeMillis()}.jpg"
                    val values =
                        ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                put(
                                    MediaStore.Images.Media.RELATIVE_PATH,
                                    "${Environment.DIRECTORY_PICTURES}/Yorune",
                                )
                                put(MediaStore.Images.Media.IS_PENDING, 1)
                            }
                        }
                    val resolver = context.contentResolver
                    val uri =
                        resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            ?: run {
                                bmp.recycle()
                                return@runCatching false
                            }
                    resolver.openOutputStream(uri)?.use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    bmp.recycle()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    }
                    true
                }
                .getOrDefault(false)
        }
}
