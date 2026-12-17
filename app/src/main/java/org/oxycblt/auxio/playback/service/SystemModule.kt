/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * SystemModule.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.service

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import org.oxycblt.auxio.playback.extractor.SafeMp4Extractor
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.NetworkMonitor

@Module
@InstallIn(SingletonComponent::class)
@OptIn(UnstableApi::class)
class SystemModule {
    @Provides
    fun mediaSourceFactory(
        dataSourceFactory: DataSource.Factory,
        extractorsFactory: ExtractorsFactory,
    ): MediaSource.Factory = ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)

    @Provides
    fun dataSourceFactory(
        @ApplicationContext context: Context,
        webDavSettings: WebDavSettings,
        webDavCache: WebDavCache,
        networkMonitor: NetworkMonitor,
        remoteZipReader: org.oxycblt.auxio.webdav.zip.RemoteZipReader,
    ): DataSource.Factory =
        DataSource.Factory {
            // Ensure RemoteZipReader singleton is initialized before any yorune-zip:// playback
            @Suppress("UNUSED_VARIABLE") val zipReaderRef = remoteZipReader
            val contentDataSource = ContentDataSource(context)
            // Only the network branch is cached; content:// (local and SAF) keeps its old path.
            val webDavDataSource =
                webDavCache
                    .dataSourceFactory(WebDavDataSource.Factory(webDavSettings = webDavSettings))
                    .createDataSource()
            // Off Wi-Fi with the switch on, remote reads come from disk only: no upstream means a
            // cache miss throws instead of streaming over mobile data. A missing cache refuses too.
            val readOnlyDataSource =
                webDavCache.readOnlyDataSourceFactory()?.createDataSource()
                    ?: PlaceholderDataSource.INSTANCE
            object : DataSource {
                private var currentDataSource: DataSource? = null

                override fun addTransferListener(transferListener: TransferListener) {
                    contentDataSource.addTransferListener(transferListener)
                    webDavDataSource.addTransferListener(transferListener)
                    readOnlyDataSource.addTransferListener(transferListener)
                }

                override fun open(dataSpec: DataSpec): Long {
                    val scheme = dataSpec.uri.scheme?.lowercase()
                    val selected =
                        if (
                            scheme == "http" ||
                                scheme == "https" ||
                                scheme == org.oxycblt.auxio.webdav.zip.ZipUrl.SCHEME
                        ) {
                            val blocked = webDavSettings.wifiOnly && !networkMonitor.isOnWifi.value
                            if (blocked) readOnlyDataSource else webDavDataSource
                        } else {
                            contentDataSource
                        }
                    currentDataSource = selected
                    return selected.open(dataSpec)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val ds = currentDataSource ?: return C.RESULT_END_OF_INPUT
                    return ds.read(buffer, offset, length)
                }

                override fun getUri(): Uri? = currentDataSource?.uri

                override fun getResponseHeaders(): Map<String, List<String>> =
                    currentDataSource?.responseHeaders ?: emptyMap()

                override fun close() {
                    try {
                        currentDataSource?.close()
                    } finally {
                        currentDataSource = null
                    }
                }
            }
        }

    @Provides
    fun extractorsFactory() = ExtractorsFactory {
        // Define our own extractors so we can exclude non-audio parsers.
        // Ordering is derived from the DefaultExtractorsFactory's optimized ordering:
        // https://docs.google.com/document/d/1w2mKaWMxfz2Ei8-LdxqbPs1VLe_oudB-eryXXw9OvQQ.
        arrayOf(
            FlacExtractor(),
            WavExtractor(),
            FragmentedMp4Extractor(DefaultSubtitleParserFactory.UNSUPPORTED),
            SafeMp4Extractor(
                androidx.media3.extractor.mp4.Mp4Extractor(DefaultSubtitleParserFactory.UNSUPPORTED)
            ),
            OggExtractor(),
            MatroskaExtractor(DefaultSubtitleParserFactory.UNSUPPORTED),
            // Enable constant bitrate seeking so that certain MP3s/AACs are seekable
            AdtsExtractor(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING),
            Mp3Extractor(Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING),
        )
    }
}
