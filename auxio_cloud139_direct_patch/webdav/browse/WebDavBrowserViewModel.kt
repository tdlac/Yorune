/*
 * Copyright (c) 2026 Auxio Project
 * WebDavBrowserViewModel.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.browse

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.NetworkMonitor
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Paged read-only view of the configured WebDAV or China Mobile Cloud (139) root.
 *
 * The page only asks for one directory at a time, so opening the browser never triggers a library
 * scan. Audio rows are matched against [MusicRepository] by URL; anything else is shown but not
 * opened, because the app has no generic file viewer outside album extras.
 */
@HiltViewModel
class WebDavBrowserViewModel
@Inject
constructor(
    private val webDavSettings: WebDavSettings,
    private val networkMonitor: NetworkMonitor,
    private val musicRepository: MusicRepository,
    private val cloud139Client: Cloud139Client,
) : ViewModel() {
    private val _path = MutableStateFlow<List<String>>(emptyList())

    /** Directory names below the remote root, outermost first. Empty means the root itself. */
    val path: StateFlow<List<String>>
        get() = _path

    private val _entries = MutableStateFlow<List<BrowseEntry>>(emptyList())
    val entries: StateFlow<List<BrowseEntry>>
        get() = _entries

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean>
        get() = _loading

    private val _error = MutableStateFlow<Int?>(null)

    /** A string resource explaining why the list is empty, or null while everything is fine. */
    val error: StateFlow<Int?>
        get() = _error

    private var loadJob: Job? = null
    private var songsByUrl: Map<String, Song> = emptyMap()
    private val cloud139FolderIdStack = ArrayList<String>()

    init {
        load()
    }

    fun open(entry: BrowseEntry) {
        if (!entry.isDirectory) {
            return
        }
        if (webDavSettings.backendMode == RemoteBackendMode.CLOUD139) {
            val folderId = Cloud139Url.extractFileId(entry.url) ?: return
            cloud139FolderIdStack.add(folderId)
        }
        _path.value = _path.value + entry.name
        load()
    }

    /** Jump to a breadcrumb: [depth] 0 is the root, 1 the first directory, and so on. */
    fun openPath(depth: Int) {
        if (depth < 0 || depth >= _path.value.size) {
            return
        }
        _path.value = _path.value.take(depth)
        while (cloud139FolderIdStack.size > depth) {
            cloud139FolderIdStack.removeAt(cloud139FolderIdStack.lastIndex)
        }
        load()
    }

    /** Step out of the current directory. Returns false when already at the root. */
    fun up(): Boolean {
        val current = _path.value
        if (current.isEmpty()) {
            return false
        }
        _path.value = current.dropLast(1)
        if (cloud139FolderIdStack.isNotEmpty()) {
            cloud139FolderIdStack.removeAt(cloud139FolderIdStack.lastIndex)
        }
        load()
        return true
    }

    fun reload() {
        load()
    }

    /**
     * The library song behind an audio row, or null when the file is not in the current library.
     */
    fun songFor(entry: BrowseEntry): Song? = songsByUrl[urlKey(entry.url)]

    private fun load() {
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch {
                _loading.value = true
                _error.value = null
                _entries.value = emptyList()

                if (!webDavSettings.isConfigured) {
                    _error.value = R.string.msg_webdav_browser_not_configured
                    _loading.value = false
                    return@launch
                }
                if (webDavSettings.wifiOnly && !networkMonitor.isOnWifi.value) {
                    _error.value = R.string.msg_webdav_browser_wifi_required
                    _loading.value = false
                    return@launch
                }

                val result =
                    if (webDavSettings.backendMode == RemoteBackendMode.CLOUD139) {
                        withContext(Dispatchers.IO) {
                            runCatching { loadCloud139Directory() }
                        }
                    } else {
                        val dirUrl = WebDavBrowser.buildDirUrl(webDavSettings.serverUrl, _path.value)
                        if (dirUrl == null) {
                            _error.value = R.string.msg_webdav_browser_not_configured
                            _loading.value = false
                            return@launch
                        }
                        val auth =
                            WebDavBrowser.authHeader(
                                webDavSettings.username,
                                webDavSettings.password,
                            )
                        withContext(Dispatchers.IO) {
                            runCatching { WebDavBrowser.list(dirUrl.toString(), auth) }
                        }
                    }

                result
                    .onSuccess { listing ->
                        songsByUrl = buildSongMap()
                        _entries.value = listing
                    }
                    .onFailure { e ->
                        L.w(e, "Failed to list remote directory: ${_path.value}")
                        _error.value = R.string.msg_webdav_browser_failed
                    }
                _loading.value = false
            }
    }

    private suspend fun loadCloud139Directory(): List<BrowseEntry> {
        val currentFolderId =
            cloud139FolderIdStack.lastOrNull()
                ?: cloud139Client.resolvePathToFolderId(webDavSettings.cloud139RootPath)
        val relPrefix = _path.value.joinToString("/")
        return cloud139Client
            .listAllEntries(currentFolderId)
            .map { item ->
                val relPath = if (relPrefix.isEmpty()) item.name else "$relPrefix/${item.name}"
                val virtualUrl =
                    if (item.isFolder) {
                        Cloud139Url.buildDirUrl(item.fileId, relPath)
                    } else {
                        Cloud139Url.buildFileUrl(item.fileId, relPath)
                    }
                BrowseEntry(
                    name = item.name,
                    url = virtualUrl,
                    isDirectory = item.isFolder,
                    size = item.size,
                    modifiedMs = item.modifiedMs,
                )
            }
            .sortedWith(
                compareBy<BrowseEntry> { !it.isDirectory }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
    }

    private fun buildSongMap(): Map<String, Song> =
        musicRepository.library?.songs.orEmpty().associateBy { urlKey(it.uri.toString()) }

    /** Compare URLs after decoding, so a name with a space or a kana does not miss its song. */
    private fun urlKey(url: String): String =
        runCatching { Uri.decode(url).trimEnd('/') }.getOrDefault(url.trimEnd('/'))
}
