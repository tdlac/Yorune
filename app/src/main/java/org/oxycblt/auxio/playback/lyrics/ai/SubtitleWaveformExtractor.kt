/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleWaveformExtractor.kt is part of Auxio.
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

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.playback.service.WebDavCache
import org.oxycblt.auxio.playback.service.canonicalCacheKey
import timber.log.Timber as L

/**
 * 轻量级音频包络采样器（供可视化时间轴底部波形轨展示）。
 *
 * 支持两种零网络本地数据源：
 * 1. 本地曲目（`file://` / `content://`）；
 * 2. 已离线下载或已播放过的远端曲目：直接复用 [WebDavCache]（Media3 `SimpleCache`）中的本地缓存分片，
 *    0 网络流量、0 临时文件，单分片直读文件，多分片通过 [MediaDataSource] 随机读取。
 */
object SubtitleWaveformExtractor {

    const val SAMPLES_PER_SECOND = 10
    private const val MIN_CACHED_BYTES = 16L * 1024L

    @OptIn(UnstableApi::class)
    suspend fun extractForSong(
        context: Context,
        uri: Uri,
        durationMs: Long,
        webDavCache: WebDavCache?,
    ): FloatArray =
        withContext(Dispatchers.IO) {
            if (durationMs <= 0L) return@withContext FloatArray(0)
            val scheme = uri.scheme?.lowercase().orEmpty()

            // 1) 本地文件 / MediaStore / SAF
            if (scheme == "file" || scheme == "content") {
                return@withContext extractFromLocalUri(context, uri, durationMs)
            }

            // 2) 已离线下载或已播放过的远端曲目：复用 Media3 SimpleCache 本地分片
            val cache = webDavCache?.cacheOrNull() ?: return@withContext FloatArray(0)
            val key = canonicalCacheKey(uri.toString())
            val spans =
                runCatching { cache.getCachedSpans(key) }
                    .getOrNull()
                    ?.filter { it.isCached && it.file != null && it.file!!.isFile && it.length > 0L }
                    ?.sortedBy { it.position }
                    .orEmpty()
            if (spans.isEmpty()) return@withContext FloatArray(0)

            val totalCached = spans.sumOf { it.length }
            if (totalCached < MIN_CACHED_BYTES) return@withContext FloatArray(0)

            val metaLen =
                runCatching { ContentMetadata.getContentLength(cache.getContentMetadata(key)) }
                    .getOrDefault(-1L)
            val maxSpanEnd = spans.maxOf { it.position + it.length }
            val totalSize = if (metaLen > 0L) metaLen else maxSpanEnd

            // 若整首歌在一个从 0 开始的完整分片文件内，直接按普通本地文件喂给 MediaExtractor（兼容性最佳）
            if (spans.size == 1 && spans[0].position == 0L && spans[0].length >= totalSize) {
                val singleFile = spans[0].file!!
                return@withContext extractWithExtractor(durationMs) { extractor ->
                    extractor.setDataSource(singleFile.absolutePath)
                }
            }

            // 多分片或部分缓存：通过自定义 MediaDataSource 零拷贝随机读已缓存分片
            val dataSource = SimpleCacheMediaDataSource(spans, totalSize)
            return@withContext try {
                extractWithExtractor(durationMs) { extractor ->
                    extractor.setDataSource(dataSource)
                }
            } finally {
                runCatching { dataSource.close() }
            }
        }

    private fun extractFromLocalUri(context: Context, uri: Uri, durationMs: Long): FloatArray {
        val scheme = uri.scheme?.lowercase().orEmpty()
        return extractWithExtractor(durationMs) { extractor ->
            if (scheme == "file" && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (!f.isFile || !f.canRead()) throw IllegalStateException("File unreadable")
                extractor.setDataSource(f.absolutePath)
            } else {
                extractor.setDataSource(context, uri, null)
            }
        }
    }

    private fun extractWithExtractor(
        durationMs: Long,
        bindSource: (MediaExtractor) -> Unit,
    ): FloatArray {
        val totalBins = ((durationMs / 100L).toInt()).coerceIn(10, 36_000)
        val extractor = MediaExtractor()
        return try {
            bindSource(extractor)

            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    break
                }
            }
            if (audioTrack < 0) return FloatArray(0)
            extractor.selectTrack(audioTrack)

            val bins = FloatArray(totalBins)
            val counts = IntArray(totalBins)
            val buf = ByteBuffer.allocate(32 * 1024)
            val isRaw =
                extractor
                    .getTrackFormat(audioTrack)
                    .getString(MediaFormat.KEY_MIME)
                    .equals(MediaFormat.MIMETYPE_AUDIO_RAW, ignoreCase = true)

            // 长音频按步长抽样，控制在 ~2500 次读帧以内（<200ms 完成）
            val stepUs =
                if (durationMs > 300_000L) {
                    ((durationMs * 1000L) / 2500L).coerceAtLeast(100_000L)
                } else {
                    0L
                }

            var iter = 0
            while (iter < 60_000) {
                iter++
                val ptsUs = extractor.sampleTime
                if (ptsUs < 0L) break
                val binIdx = ((ptsUs / 100_000L).toInt()).coerceIn(0, totalBins - 1)
                val read =
                    try {
                        extractor.readSampleData(buf, 0)
                    } catch (_: Throwable) {
                        -1
                    }
                if (read > 0) {
                    val energy =
                        if (isRaw) {
                            computePcm16Rms(buf, read)
                        } else {
                            computeCompressedEnergy(buf, read)
                        }
                    bins[binIdx] += energy
                    counts[binIdx]++
                }
                if (stepUs > 0L) {
                    val nextUs = ptsUs + stepUs
                    if (nextUs >= durationMs * 1000L) break
                    extractor.seekTo(nextUs, MediaExtractor.SEEK_TO_NEXT_SYNC)
                    if (extractor.sampleTime <= ptsUs) {
                        if (!extractor.advance()) break
                    }
                } else {
                    if (!extractor.advance()) break
                }
            }

            var maxVal = 0f
            for (i in bins.indices) {
                if (counts[i] > 0) {
                    bins[i] = bins[i] / counts[i]
                    if (bins[i] > maxVal) maxVal = bins[i]
                }
            }
            if (maxVal <= 1e-6f) return FloatArray(0)

            // 线性插值补齐抽样间隙（仅在相邻采样点间隔合理时插值，保留未缓存区间的平滑低基线）
            var lastKnown = -1
            for (i in bins.indices) {
                if (counts[i] > 0) {
                    val norm = (bins[i] / maxVal).coerceIn(0.06f, 1f)
                    bins[i] = norm
                    if (lastKnown in 0 until i - 1 && (i - lastKnown) <= 25) {
                        val startVal = bins[lastKnown]
                        val span = (i - lastKnown).toFloat()
                        for (k in lastKnown + 1 until i) {
                            val t = (k - lastKnown) / span
                            bins[k] = startVal + (norm - startVal) * t
                        }
                    }
                    lastKnown = i
                }
            }
            bins
        } catch (e: Throwable) {
            L.w(e, "Lightweight waveform extraction skipped")
            FloatArray(0)
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** 只读封装 Media3 SimpleCache 的本地分片集合，供 [MediaExtractor] 随机读取。 */
    @OptIn(UnstableApi::class)
    private class SimpleCacheMediaDataSource(
        private val spans: List<CacheSpan>,
        private val totalSize: Long,
    ) : MediaDataSource() {

        private val openFiles = HashMap<File, RandomAccessFile>()

        override fun getSize(): Long = totalSize

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position < 0L || position >= totalSize || size <= 0) return -1
            val span = findSpan(position) ?: return -1
            val file = span.file ?: return -1
            val localOffset = position - span.position
            val available = (span.length - localOffset).coerceAtMost(size.toLong()).toInt()
            if (available <= 0) return -1
            return try {
                val raf = synchronized(openFiles) {
                    openFiles.getOrPut(file) { RandomAccessFile(file, "r") }
                }
                synchronized(raf) {
                    raf.seek(localOffset)
                    raf.read(buffer, offset, available)
                }
            } catch (_: Throwable) {
                -1
            }
        }

        private fun findSpan(pos: Long): CacheSpan? {
            var lo = 0
            var hi = spans.lastIndex
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val s = spans[mid]
                when {
                    pos < s.position -> hi = mid - 1
                    pos >= s.position + s.length -> lo = mid + 1
                    else -> return s
                }
            }
            return null
        }

        override fun close() {
            synchronized(openFiles) {
                for (raf in openFiles.values) {
                    runCatching { raf.close() }
                }
                openFiles.clear()
            }
        }
    }

    private fun computePcm16Rms(buf: ByteBuffer, size: Int): Float {
        val step = (size / 256).coerceAtLeast(2) and 0xFFFE
        var sumSq = 0.0
        var n = 0
        var i = 0
        while (i + 1 < size) {
            val lo = buf.get(i).toInt() and 0xFF
            val hi = buf.get(i + 1).toInt()
            val sample = (hi shl 8) or lo
            sumSq += sample * sample
            n++
            i += step
        }
        return if (n > 0) sqrt(sumSq / n).toFloat() / 32768f else 0f
    }

    private fun computeCompressedEnergy(buf: ByteBuffer, size: Int): Float {
        val sampleCount = minOf(size, 64)
        var acc = 0
        val stride = (size / sampleCount).coerceAtLeast(1)
        var i = 0
        var prev = 0
        while (i < size) {
            val v = buf.get(i).toInt() and 0xFF
            acc += kotlin.math.abs(v - prev)
            prev = v
            i += stride
        }
        return (size.toFloat() * 0.6f) + (acc.toFloat() / sampleCount.coerceAtLeast(1))
    }
}
