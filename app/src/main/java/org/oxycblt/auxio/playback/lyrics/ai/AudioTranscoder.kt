/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioTranscoder.kt is part of Auxio.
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

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException
import timber.log.Timber as L

/**
 * 方案 A：基于 Android 系统原生 `MediaExtractor + MediaCodec + MediaMuxer` 的轻量音频预处理。
 *
 * 对标 `otome/tingwu/client.py` 的 `_prepare_upload_audio`：
 * - 仅针对无损音频（`.wav` / `.flac` / `.aiff`）：
 *   1. 若检测到高位深/浮点 PCM（>24-bit 或 `PCM_FLOAT`，听悟云端不支持直接解码），强制转为 128kbps AAC `.m4a`；
 *   2. 若无损文件体积超过 150MB，转为 128kbps AAC `.m4a` 加速上传；若转码失败则回退直传原文件。
 * - 非无损格式（`.mp3` / `.m4a` / `.aac` / `.ogg` 等）直接透传，不增加任何耗时与 APK 体积。
 */
object AudioTranscoder {

    private val LOSSLESS_EXTS = setOf("wav", "flac", "aiff", "aif")
    private const val LARGE_LOSSLESS_BYTES = 150L * 1024L * 1024L
    private const val TARGET_BITRATE = 128_000
    private const val DEQUEUE_TIMEOUT_US = 10_000L

    data class PreparedUpload(
        val uploadFile: File,
        val tempFile: File?,
        val durationSec: Double,
    )

    fun prepareForTingwu(
        sourceFile: File,
        tempDir: File,
        onStatus: (String) -> Unit,
        checkCancelled: () -> Boolean,
    ): PreparedUpload {
        val ext = sourceFile.extension.lowercase()
        val probe = probeAudio(sourceFile)
        val durationSec = probe.durationSec

        if (ext !in LOSSLESS_EXTS) {
            return PreparedUpload(sourceFile, null, durationSec)
        }

        val isHighDepth = probe.isHighDepthOrFloat
        val isLarge = sourceFile.length() > LARGE_LOSSLESS_BYTES

        if (!isHighDepth && !isLarge) {
            return PreparedUpload(sourceFile, null, durationSec)
        }

        if (!tempDir.exists()) tempDir.mkdirs()
        val outFile = File(tempDir, "tingwu_transcode_${System.currentTimeMillis()}.m4a")

        if (isHighDepth) {
            onStatus("检测到高位深/浮点无损音频，正在转为 M4A 上传…")
        } else {
            val mb = sourceFile.length() / (1024 * 1024)
            onStatus("无损文件较大（${mb}MB），正在转为 M4A 加速上传…")
        }

        return try {
            transcodeToM4a(
                inputFile = sourceFile,
                outputFile = outFile,
                durationUs = probe.durationUs,
                onProgress = { pct -> onStatus("正在转码 M4A：$pct%") },
                checkCancelled = checkCancelled,
            )
            PreparedUpload(outFile, outFile, durationSec)
        } catch (e: CancellationException) {
            outFile.delete()
            throw e
        } catch (e: Throwable) {
            outFile.delete()
            if (isHighDepth) {
                throw RuntimeException("高位深无损音频转码失败：${e.message ?: e.javaClass.simpleName}", e)
            }
            L.w(e, "Large lossless transcode failed, falling back to original upload")
            onStatus("临时转码跳过，改用原文件上传…")
            PreparedUpload(sourceFile, null, durationSec)
        }
    }

    private data class ProbeInfo(
        val durationUs: Long,
        val isHighDepthOrFloat: Boolean,
    ) {
        val durationSec: Double
            get() = if (durationUs > 0L) durationUs / 1_000_000.0 else 0.0
    }

    private fun probeAudio(file: File): ProbeInfo {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var durationUs = 0L
            var highDepth = false
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("audio/")) continue
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = fmt.getLong(MediaFormat.KEY_DURATION)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ) {
                    val enc = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    if (enc == AudioFormat.ENCODING_PCM_FLOAT) {
                        highDepth = true
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        enc == AudioFormat.ENCODING_PCM_32BIT
                    ) {
                        highDepth = true
                    }
                }
                break
            }
            ProbeInfo(durationUs, highDepth)
        } catch (e: Throwable) {
            L.w(e, "MediaExtractor probe failed for ${file.name}")
            ProbeInfo(0L, false)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun transcodeToM4a(
        inputFile: File,
        outputFile: File,
        durationUs: Long,
        onProgress: (Int) -> Unit,
        checkCancelled: () -> Boolean,
    ) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                throw IllegalStateException("未在文件中找到音频轨")
            }
            extractor.selectTrack(audioTrackIndex)

            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            var pcmEncoding =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ) {
                    inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }

            val needDecoder = inputMime != MediaFormat.MIMETYPE_AUDIO_RAW
            if (needDecoder) {
                decoder = MediaCodec.createDecoderByType(inputMime)
                decoder.configure(inputFormat, null, null, 0)
                decoder.start()
            }

            val encodeFormat =
                MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    sampleRate,
                    channelCount,
                )
                    .apply {
                        setInteger(
                            MediaFormat.KEY_AAC_PROFILE,
                            MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, TARGET_BITRATE)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
                    }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encodeFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerTrackIndex = -1

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var extractorDone = false
            var decoderDone = !needDecoder
            var encoderInputDone = false
            var encoderOutputDone = false
            var lastReportedPct = -1

            val rawReadBuf = if (!needDecoder) ByteBuffer.allocateDirect(64 * 1024) else null
            // 暂存待送入编码器的 16-bit PCM 队列块
            val pendingPcm = ArrayDeque<Pair<ByteArray, Long>>()
            var pendingOffset = 0

            while (!encoderOutputDone) {
                if (checkCancelled()) {
                    throw CancellationException("用户已取消转码")
                }

                // 1) 送数据进解码器（或直接从 WAV/RAW 读 PCM）
                if (needDecoder && !extractorDone) {
                    val inIdx = decoder!!.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            extractorDone = true
                        } else {
                            val pts = extractor.sampleTime.coerceAtLeast(0L)
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                } else if (!needDecoder && !extractorDone && pendingPcm.size < 4) {
                    val buf = rawReadBuf!!
                    buf.clear()
                    val sampleSize = extractor.readSampleData(buf, 0)
                    if (sampleSize < 0) {
                        extractorDone = true
                    } else {
                        val pts = extractor.sampleTime.coerceAtLeast(0L)
                        buf.limit(sampleSize)
                        val pcm16 = convertToPcm16(buf, sampleSize, pcmEncoding)
                        if (pcm16.isNotEmpty()) {
                            pendingPcm.addLast(pcm16 to pts)
                        }
                        extractor.advance()
                    }
                }

                // 2) 从解码器取出 PCM
                if (needDecoder && !decoderDone && pendingPcm.size < 4) {
                    val outIdx = decoder!!.dequeueOutputBuffer(decInfo, DEQUEUE_TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                                outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ) {
                                pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && decInfo.size > 0) {
                                outBuf.position(decInfo.offset)
                                outBuf.limit(decInfo.offset + decInfo.size)
                                val pcm16 = convertToPcm16(outBuf, decInfo.size, pcmEncoding)
                                if (pcm16.isNotEmpty()) {
                                    pendingPcm.addLast(pcm16 to decInfo.presentationTimeUs)
                                }
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                decoderDone = true
                            }
                        }
                    }
                }

                // 3) 送 16-bit PCM 进 AAC 编码器
                if (!encoderInputDone) {
                    val encInIdx = encoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (encInIdx >= 0) {
                        val encInBuf = encoder.getInputBuffer(encInIdx)!!
                        encInBuf.clear()
                        if (pendingPcm.isNotEmpty()) {
                            val (chunk, pts) = pendingPcm.first()
                            val remaining = chunk.size - pendingOffset
                            val toCopy = minOf(remaining, encInBuf.capacity())
                            encInBuf.put(chunk, pendingOffset, toCopy)
                            pendingOffset += toCopy
                            if (pendingOffset >= chunk.size) {
                                pendingPcm.removeFirst()
                                pendingOffset = 0
                            }
                            encoder.queueInputBuffer(encInIdx, 0, toCopy, pts, 0)
                        } else if (extractorDone && decoderDone) {
                            encoder.queueInputBuffer(
                                encInIdx,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            encoderInputDone = true
                        } else {
                            encoder.queueInputBuffer(encInIdx, 0, 0, 0L, 0)
                        }
                    }
                }

                // 4) 从 AAC 编码器取出帧写入 Muxer
                var encOutIdx = encoder.dequeueOutputBuffer(encInfo, DEQUEUE_TIMEOUT_US)
                while (encOutIdx >= 0 || encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            muxerTrackIndex = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    } else {
                        val outBuf = encoder.getOutputBuffer(encOutIdx)
                        val isConfig = encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (outBuf != null && !isConfig && encInfo.size > 0 && muxerStarted) {
                            outBuf.position(encInfo.offset)
                            outBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxerTrackIndex, outBuf, encInfo)
                            if (durationUs > 0L) {
                                val pct =
                                    ((encInfo.presentationTimeUs * 100L) / durationUs)
                                        .toInt()
                                        .coerceIn(0, 99)
                                if (pct != lastReportedPct && (pct - lastReportedPct >= 3 || pct == 0)) {
                                    lastReportedPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            encoderOutputDone = true
                            break
                        }
                    }
                    encOutIdx = encoder.dequeueOutputBuffer(encInfo, 0L)
                }
            }

            if (!outputFile.isFile || outputFile.length() <= 0L) {
                throw IllegalStateException("转码产物为空")
            }
            onProgress(100)
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /** 将 16-bit / 24-bit / 32-bit / float PCM 统一规整为 Little-Endian 16-bit PCM。 */
    private fun convertToPcm16(src: ByteBuffer, size: Int, pcmEncoding: Int): ByteArray {
        if (size <= 0) return ByteArray(0)
        val raw = ByteArray(size)
        src.get(raw, 0, size)
        return when {
            pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT -> {
                val samples = size / 4
                val out = ByteArray(samples * 2)
                val inBb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until samples) {
                    val f = inBb.float.coerceIn(-1f, 1f)
                    val s = (f * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    outBb.putShort(s.toShort())
                }
                out
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                pcmEncoding == AudioFormat.ENCODING_PCM_32BIT -> {
                val samples = size / 4
                val out = ByteArray(samples * 2)
                for (i in 0 until samples) {
                    // 取高 16 位（Little-Endian 下是 byte[2], byte[3]）
                    out[i * 2] = raw[i * 4 + 2]
                    out[i * 2 + 1] = raw[i * 4 + 3]
                }
                out
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                pcmEncoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                val samples = size / 3
                val out = ByteArray(samples * 2)
                for (i in 0 until samples) {
                    out[i * 2] = raw[i * 3 + 1]
                    out[i * 2 + 1] = raw[i * 3 + 2]
                }
                out
            }
            else -> raw
        }
    }
}
