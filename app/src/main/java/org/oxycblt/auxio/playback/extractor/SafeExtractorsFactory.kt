/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SafeExtractorsFactory.kt is part of Auxio.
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

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser

/**
 * A delegating [Mp4Extractor] wrapper that intercepts [read] calls and wraps the incoming
 * [ExtractorInput] with [UdtaMaskingExtractorInput] to prevent crashes from malformed udta metadata
 * atoms.
 */
@OptIn(UnstableApi::class)
class SafeMp4Extractor(
    private val delegate: Mp4Extractor = Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
) : Extractor {

    private var wrappingInput: UdtaMaskingExtractorInput? = null
    private var lastRawInput: ExtractorInput? = null

    override fun init(output: ExtractorOutput) {
        delegate.init(output)
    }

    override fun sniff(input: ExtractorInput): Boolean {
        return delegate.sniff(input)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val safeInput =
            if (input === lastRawInput && wrappingInput != null) {
                wrappingInput!!
            } else {
                lastRawInput = input
                UdtaMaskingExtractorInput(input).also { wrappingInput = it }
            }
        return delegate.read(safeInput, seekPosition)
    }

    override fun seek(position: Long, timeUs: Long) {
        delegate.seek(position, timeUs)
    }

    override fun release() {
        delegate.release()
        wrappingInput = null
        lastRawInput = null
    }

    override fun getUnderlyingImplementation(): Extractor {
        return delegate.underlyingImplementation
    }
}

/**
 * An [ExtractorsFactory] that wraps another factory and replaces any [Mp4Extractor] instance with
 * [SafeMp4Extractor] to protect against malformed metadata crashes.
 */
@OptIn(UnstableApi::class)
class SafeExtractorsFactory(
    private val delegateFactory: ExtractorsFactory = DefaultExtractorsFactory()
) : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> {
        return wrapExtractors(delegateFactory.createExtractors())
    }

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> {
        return wrapExtractors(delegateFactory.createExtractors(uri, responseHeaders))
    }

    override fun experimentalSetTextTrackTranscodingEnabled(
        textTrackTranscodingEnabled: Boolean
    ): ExtractorsFactory {
        delegateFactory.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory
    ): ExtractorsFactory {
        delegateFactory.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    private fun wrapExtractors(extractors: Array<Extractor>): Array<Extractor> {
        return Array(extractors.size) { i ->
            val extractor = extractors[i]
            if (extractor is Mp4Extractor) {
                SafeMp4Extractor(extractor)
            } else {
                extractor
            }
        }
    }
}
