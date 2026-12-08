/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavSyncState.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav

/** Progress states during WebDAV music synchronization. */
sealed interface WebDavSyncProgress {
    /**
     * Enumerating folders and audio files from WebDAV server.
     *
     * @param dirs Number of directories scanned so far.
     * @param files Number of audio files discovered so far.
     */
    data class Scanning(val dirs: Int, val files: Int) : WebDavSyncProgress

    /**
     * Comparing remote files against local cache to detect modifications.
     *
     * @param current Monotonically increasing index from 1 to [total].
     * @param total Total number of audio files to compare.
     */
    data class Comparing(val current: Int, val total: Int) : WebDavSyncProgress

    /**
     * Re-extracting audio tags and metadata for new or modified songs.
     *
     * @param current Current item index being parsed.
     * @param total Total items needing re-extraction.
     * @param updatedCount Total number of songs successfully updated so far.
     */
    data class Parsing(val current: Int, val total: Int, val updatedCount: Int) : WebDavSyncProgress
}

/**
 * Top-level synchronization state of the WebDAV music library, matching Auxio's IndexingState
 * pattern.
 */
sealed interface WebDavSyncState {
    /** WebDAV synchronization is actively running. */
    data class Indexing(val progress: WebDavSyncProgress) : WebDavSyncState

    /**
     * WebDAV synchronization has completed.
     *
     * @param totalSongs Total number of songs in the synchronized library.
     * @param updated Number of songs updated or newly added.
     * @param unchanged Number of songs matched from cache without changes.
     * @param scanDurationSec Seconds taken for directory scanning phase.
     * @param isTruncated Whether scanning hit MAX_DIRS threshold and was truncated.
     * @param error Exception encountered during synchronization, or null if successful.
     */
    data class Completed(
        val totalSongs: Int = 0,
        val updated: Int = 0,
        val unchanged: Int = 0,
        val scanDurationSec: Long = 0,
        val isTruncated: Boolean = false,
        val error: Throwable? = null,
    ) : WebDavSyncState
}
