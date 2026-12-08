/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * MetadataExtractor.kt is part of Auxio.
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
 
package org.oxycblt.musikr.metadata

import android.content.Context
import android.media.MediaMetadataRetriever
import java.io.FileInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oxycblt.musikr.fs.File

internal interface MetadataExtractor {
    suspend fun extract(deviceFile: File): MetadataResult

    companion object {
        fun from(context: Context): MetadataExtractor = MetadataExtractorImpl(context)
    }
}

sealed interface MetadataResult {
    data class Success(val metadata: Metadata?) : MetadataResult

    data object NoMetadata : MetadataResult

    data object NotAudio : MetadataResult

    data object ProviderFailed : MetadataResult
}

private class MetadataExtractorImpl(private val context: Context) : MetadataExtractor {
    override suspend fun extract(deviceFile: File): MetadataResult =
        withContext(Dispatchers.IO) {
            if (TagLibJNI.isAvailable) {
                context.contentResolver.openFileDescriptor(deviceFile.uri, "r")?.use { fd ->
                    val fis = FileInputStream(fd.fileDescriptor)
                    TagLibJNI.open(deviceFile, fis).also { fis.close() }
                } ?: MetadataResult.ProviderFailed
            } else {
                extractWithMediaMetadataRetriever(deviceFile)
            }
        }

    // Fallback for builds without TagLib. MMR covers the common containers (FLAC/MP3/OGG/MP4)
    // but misses exotic tags; the tag interpreter's filename/dirname fallback covers that gap.
    private fun extractWithMediaMetadataRetriever(deviceFile: File): MetadataResult {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, deviceFile.uri)
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "no") {
                return MetadataResult.NotAudio
            }
            val xiph = mutableMapOf<String, List<String>>()
            fun put(key: String, value: String?) {
                if (!value.isNullOrBlank()) {
                    xiph[key] = listOf(value)
                }
            }
            put("TITLE", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE))
            put("ALBUM", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM))
            put("ARTIST", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST))
            put(
                "ALBUMARTIST",
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
            )
            put("GENRE", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE))
            put(
                "TRACKNUMBER",
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
            )
            put(
                "DISCNUMBER",
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
            )
            put(
                "DATE",
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR),
            )
            put("COMPOSER", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER))
            put(
                "COMPILATION",
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPILATION),
            )
            val durationMs =
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            // BITRATE/SAMPLERATE are API 31+ keys; on older platforms they simply return null.
            val bitrateKbps =
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toIntOrNull()
                    ?.div(1000)
                    ?: if (durationMs > 0) (deviceFile.size * 8 / durationMs).toInt() else 0
            val sampleRateHz =
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull() ?: 0
            val properties =
                Properties(
                    mimeType =
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                            ?: deviceFile.mimeType,
                    durationMs = durationMs,
                    bitrateKbps = bitrateKbps,
                    sampleRateHz = sampleRateHz,
                )
            return MetadataResult.Success(
                Metadata(emptyMap(), xiph, emptyMap(), retriever.embeddedPicture, properties)
            )
        } catch (e: SecurityException) {
            return MetadataResult.ProviderFailed
        } catch (e: RuntimeException) {
            // setDataSource throws for unreadable, corrupt, or non-media files.
            return MetadataResult.NotAudio
        } finally {
            retriever.release()
        }
    }
}
