/*
 * Copyright (c) 2026 tdlac / Yorune contributors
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
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.service.WebDavDataSource
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.NetworkMonitor
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.musikr.Song
import timber.log.Timber as L

enum class BrowseSearchScope {
    CURRENT_DIR,
    SUBDIRECTORIES,
}

data class DeepSearchStatus(
    val searching: Boolean,
    val scannedDirs: Int,
    val matchedCount: Int,
    val truncated: Boolean = false,
)

/**
 * Paged read-only view of the configured WebDAV or China Mobile Cloud (139) root.
 *
 * The page only asks for one directory at a time, so opening the browser never triggers a library
 * scan. Audio rows play against [MusicRepository], while images, documents, videos, and other
 * files open through the built-in viewers or external app handoff.
 */
@HiltViewModel
class WebDavBrowserViewModel
@Inject
constructor(
    private val webDavSettings: WebDavSettings,
    private val networkMonitor: NetworkMonitor,
    private val musicRepository: MusicRepository,
    private val cloud139Client: Cloud139Client,
    private val quarkClient: QuarkClient,
    private val smbClient: SmbClient,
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

    private val _searchActive = MutableStateFlow(false)
    val searchActive: StateFlow<Boolean>
        get() = _searchActive

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String>
        get() = _searchQuery

    private val _searchScope = MutableStateFlow(BrowseSearchScope.CURRENT_DIR)
    val searchScope: StateFlow<BrowseSearchScope>
        get() = _searchScope

    private val _deepSearchStatus = MutableStateFlow<DeepSearchStatus?>(null)
    val deepSearchStatus: StateFlow<DeepSearchStatus?>
        get() = _deepSearchStatus

    private var loadJob: Job? = null
    private var deepSearchJob: Job? = null
    private var rawEntries: List<BrowseEntry> = emptyList()
    private var songsByUrl: Map<String, Song> = emptyMap()
    private val cloud139FolderIdStack = ArrayList<String>()

    init {
        load()
    }

    private fun activeBrowserMode(): RemoteBackendMode {
        val preferred = webDavSettings.backendMode
        if (
            preferred.key in webDavSettings.enabledCloudProviders &&
                webDavSettings.isModeConfigured(preferred)
        ) {
            return preferred
        }
        return webDavSettings.activeCloudModes.firstOrNull() ?: preferred
    }

    fun open(entry: BrowseEntry) {
        if (!entry.isDirectory) {
            return
        }
        val mode = activeBrowserMode()
        if (mode == RemoteBackendMode.CLOUD139) {
            val folderId = Cloud139Url.extractFileId(entry.url) ?: return
            for (parentId in entry.parentFolderIds) {
                cloud139FolderIdStack.add(parentId)
            }
            cloud139FolderIdStack.add(folderId)
        } else if (mode == RemoteBackendMode.QUARK) {
            val folderId = QuarkUrl.extractFileId(entry.url) ?: return
            for (parentId in entry.parentFolderIds) {
                cloud139FolderIdStack.add(parentId)
            }
            cloud139FolderIdStack.add(folderId)
        }
        _path.value = _path.value + entry.parentSubPath + entry.name
        resetSearchStateSilently()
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
        resetSearchStateSilently()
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
        resetSearchStateSilently()
        load()
        return true
    }

    fun reload() {
        load(forceRefresh = true)
    }

    fun openSearch() {
        _searchActive.value = true
    }

    fun closeSearch() {
        resetSearchStateSilently()
        _entries.value = rawEntries
    }

    fun setSearchQuery(query: String) {
        if (_searchQuery.value == query) return
        _searchQuery.value = query
        applySearch()
    }

    fun setSearchScope(scope: BrowseSearchScope) {
        if (_searchScope.value == scope) return
        _searchScope.value = scope
        applySearch(immediate = true)
    }

    private fun resetSearchStateSilently() {
        deepSearchJob?.cancel()
        deepSearchJob = null
        _searchActive.value = false
        _searchQuery.value = ""
        _searchScope.value = BrowseSearchScope.CURRENT_DIR
        _deepSearchStatus.value = null
    }

    private fun applySearch(immediate: Boolean = false) {
        deepSearchJob?.cancel()
        deepSearchJob = null
        _deepSearchStatus.value = null

        if (!_searchActive.value || _searchQuery.value.isBlank()) {
            _entries.value = rawEntries
            return
        }

        if (_searchScope.value == BrowseSearchScope.CURRENT_DIR) {
            _entries.value = WebDavBrowser.filterEntries(rawEntries, _searchQuery.value)
            return
        }

        val querySnapshot = _searchQuery.value.trim()
        val basePathSnapshot = _path.value
        val baseEntriesSnapshot = rawEntries
        val mode = activeBrowserMode()
        val isCloud139 = mode == RemoteBackendMode.CLOUD139
        val isQuark = mode == RemoteBackendMode.QUARK
        val isSmb = mode == RemoteBackendMode.SMB
        val smbShare = webDavSettings.smbShare.trim()
        val authHeader =
            if (!isCloud139 && !isQuark && !isSmb) {
                WebDavBrowser.authHeader(webDavSettings.username, webDavSettings.password)
            } else {
                null
            }

        deepSearchJob =
            viewModelScope.launch {
                if (!immediate) {
                    delay(DEEP_SEARCH_DEBOUNCE_MS)
                }

                val initialMatches = WebDavBrowser.filterEntries(baseEntriesSnapshot, querySnapshot)
                _entries.value = initialMatches

                val queue = ArrayDeque<BfsDirNode>()
                for (entry in baseEntriesSnapshot) {
                    if (entry.isDirectory) {
                        val target =
                            when {
                                isCloud139 -> Cloud139Url.extractFileId(entry.url) ?: continue
                                isQuark -> QuarkUrl.extractFileId(entry.url) ?: continue
                                isSmb -> SmbUrl.extractRelativePath(entry.url).trim('/')
                                else -> entry.url
                            }
                        val folderIds =
                            if (isCloud139 || isQuark) listOf(target) else emptyList()
                        queue.add(
                            BfsDirNode(
                                subPath = listOf(entry.name),
                                folderIds = folderIds,
                                target = target,
                            )
                        )
                    }
                }

                if (queue.isEmpty()) {
                    _deepSearchStatus.value =
                        DeepSearchStatus(
                            searching = false,
                            scannedDirs = 0,
                            matchedCount = initialMatches.size,
                            truncated = false,
                        )
                    return@launch
                }

                val matches = ArrayList<BrowseEntry>(initialMatches)
                var scannedDirs = 0
                var truncated = false
                var lastPublishMs = SystemClock.elapsedRealtime()
                val concurrency =
                    if (isCloud139 && !cloud139Client.usesPersonalNew) 1 else DEEP_SEARCH_CONCURRENCY
                val semaphore = Semaphore(concurrency)
                val stateLock = Any()

                _deepSearchStatus.value =
                    DeepSearchStatus(
                        searching = true,
                        scannedDirs = 0,
                        matchedCount = matches.size,
                    )

                withContext(Dispatchers.IO) {
                    while (isActive) {
                        val batch =
                            synchronized(stateLock) {
                                val taken = ArrayList<BfsDirNode>(concurrency)
                                while (taken.size < concurrency && queue.isNotEmpty()) {
                                    if (scannedDirs + taken.size >= MAX_SEARCH_DIRS) {
                                        truncated = true
                                        break
                                    }
                                    taken.add(queue.removeFirst())
                                }
                                taken
                            }
                        if (batch.isEmpty()) break

                        val fetched =
                            coroutineScope {
                                batch
                                    .map { node ->
                                        async {
                                            semaphore.withPermit {
                                                val children =
                                                    runCatching {
                                                            when {
                                                                isCloud139 ->
                                                                    listCloud139Children(
                                                                        node = node,
                                                                        basePath = basePathSnapshot,
                                                                    )
                                                                isQuark ->
                                                                    listQuarkChildren(
                                                                        node = node,
                                                                        basePath = basePathSnapshot,
                                                                    )
                                                                isSmb ->
                                                                    listSmbChildren(
                                                                        node = node,
                                                                        share = smbShare,
                                                                    )
                                                                else ->
                                                                    WebDavBrowser.list(
                                                                        node.target,
                                                                        authHeader,
                                                                    ).map { child ->
                                                                        child.copy(
                                                                            parentSubPath = node.subPath
                                                                        )
                                                                    }
                                                            }
                                                        }
                                                        .getOrElse { emptyList() }
                                                node to children
                                            }
                                        }
                                    }
                                    .awaitAll()
                            }

                        var snapshotToPublish: List<BrowseEntry>? = null
                        var statusToPublish: DeepSearchStatus? = null
                        synchronized(stateLock) {
                            for ((node, children) in fetched) {
                                scannedDirs++
                                for (child in children) {
                                    if (WebDavBrowser.matchesQuery(child, querySnapshot)) {
                                        matches.add(child)
                                    }
                                    if (child.isDirectory && scannedDirs + queue.size < MAX_SEARCH_DIRS) {
                                        val nextTarget =
                                            when {
                                                isCloud139 ->
                                                    Cloud139Url.extractFileId(child.url) ?: continue
                                                isQuark ->
                                                    QuarkUrl.extractFileId(child.url) ?: continue
                                                isSmb ->
                                                    SmbUrl.extractRelativePath(child.url).trim('/')
                                                else -> child.url
                                            }
                                        val nextFolderIds =
                                            if (isCloud139 || isQuark) {
                                                node.folderIds + nextTarget
                                            } else {
                                                emptyList()
                                            }
                                        queue.addLast(
                                            BfsDirNode(
                                                subPath = node.subPath + child.name,
                                                folderIds = nextFolderIds,
                                                target = nextTarget,
                                            )
                                        )
                                    }
                                }
                            }
                            if (queue.isNotEmpty() && scannedDirs >= MAX_SEARCH_DIRS) {
                                truncated = true
                            }
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastPublishMs >= DEEP_SEARCH_PUBLISH_INTERVAL_MS) {
                                lastPublishMs = now
                                snapshotToPublish = sortEntries(matches)
                                statusToPublish =
                                    DeepSearchStatus(
                                        searching = true,
                                        scannedDirs = scannedDirs,
                                        matchedCount = matches.size,
                                        truncated = truncated,
                                    )
                            }
                        }
                        if (snapshotToPublish != null) {
                            _entries.value = snapshotToPublish!!
                            _deepSearchStatus.value = statusToPublish
                        }
                        if (truncated) break
                    }
                }

                if (isActive) {
                    val finalSorted = synchronized(stateLock) { sortEntries(matches) }
                    _entries.value = finalSorted
                    _deepSearchStatus.value =
                        DeepSearchStatus(
                            searching = false,
                            scannedDirs = scannedDirs,
                            matchedCount = finalSorted.size,
                            truncated = truncated,
                        )
                }
            }
    }

    private fun listSmbChildren(
        node: BfsDirNode,
        share: String,
    ): List<BrowseEntry> {
        val cfg = smbClient.currentConfig(share)
        return smbClient.listDirectory(node.target, cfg).map { item ->
            val relPath = if (node.target.isEmpty()) item.name else "${node.target}/${item.name}"
            val virtualUrl =
                if (item.isFolder) {
                    SmbUrl.buildDirUrl(share, relPath)
                } else {
                    SmbUrl.buildFileUrl(share, relPath)
                }
            BrowseEntry(
                name = item.name,
                url = virtualUrl,
                isDirectory = item.isFolder,
                size = item.size,
                modifiedMs = item.modifiedMs,
                parentSubPath = node.subPath,
            )
        }
    }

    private suspend fun listCloud139Children(
        node: BfsDirNode,
        basePath: List<String>,
    ): List<BrowseEntry> {
        val fullPrefix = (basePath + node.subPath).joinToString("/")
        return cloud139Client
            .listAllEntries(node.target, forceRefresh = false)
            .map { item ->
                val relPath = if (fullPrefix.isEmpty()) item.name else "$fullPrefix/${item.name}"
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
                    parentSubPath = node.subPath,
                    parentFolderIds = node.folderIds,
                )
            }
    }

    private suspend fun listQuarkChildren(
        node: BfsDirNode,
        basePath: List<String>,
    ): List<BrowseEntry> {
        val fullPrefix = (basePath + node.subPath).joinToString("/")
        return quarkClient
            .listAllEntries(node.target, forceRefresh = false)
            .map { item ->
                val relPath = if (fullPrefix.isEmpty()) item.name else "$fullPrefix/${item.name}"
                val virtualUrl =
                    if (item.isFolder) {
                        QuarkUrl.buildDirUrl(item.fid, relPath)
                    } else {
                        QuarkUrl.buildFileUrl(item.fid, relPath)
                    }
                BrowseEntry(
                    name = item.name,
                    url = virtualUrl,
                    isDirectory = item.isFolder,
                    size = item.size,
                    modifiedMs = item.modifiedMs,
                    parentSubPath = node.subPath,
                    parentFolderIds = node.folderIds,
                )
            }
    }

    private fun sortEntries(list: List<BrowseEntry>): List<BrowseEntry> =
        list.sortedWith(
            compareBy<BrowseEntry> { !it.isDirectory }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )

    /**
     * The library song behind an audio row, or null when the file is not in the current library.
     */
    fun songFor(entry: BrowseEntry): Song? = songsByUrl[urlKey(entry.url)]

    /** Basic authorization header for WebDAV viewers, or null in Cloud139 / anonymous mode. */
    fun authHeader(): String? =
        if (activeBrowserMode() != RemoteBackendMode.WEBDAV) {
            null
        } else {
            WebDavBrowser.authHeader(webDavSettings.username, webDavSettings.password)
        }

    /** Download a remote file into a temporary cache directory for external app viewing. */
    suspend fun downloadToCache(cacheDir: File, entry: BrowseEntry): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val targetDir = File(cacheDir, EXTERNAL_OPEN_CACHE_DIR).apply { mkdirs() }
                targetDir.listFiles()?.forEach { old -> if (old.isFile) old.delete() }

                val safeName =
                    entry.name
                        .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_")
                        .trim()
                        .ifEmpty { "file" }
                val destFile = File(targetDir, "${System.currentTimeMillis()}_$safeName")

                val rawUrl = entry.url
                if (SmbUrl.isSmbUrl(rawUrl)) {
                    val share =
                        SmbUrl.extractShare(rawUrl) ?: throw IOException("Invalid SMB share")
                    val relPath = SmbUrl.extractRelativePath(rawUrl)
                    smbClient.copyToFile(share, relPath, destFile)
                    return@runCatching destFile
                }
                val isCloud139 = Cloud139Url.isCloud139Url(rawUrl)
                val isQuark = QuarkUrl.isQuarkUrl(rawUrl)
                val isVirtualRemote = isCloud139 || isQuark
                val auth = if (isVirtualRemote) null else authHeader()
                val client = WebDavDataSource.defaultOkHttpClient

                var downloaded = false
                try {
                    for (attempt in 0..1) {
                        val targetUrl =
                            when {
                                isCloud139 ->
                                    Cloud139Client.resolveUrlSuspend(
                                        rawUrl,
                                        forceRefresh = attempt > 0,
                                    ) ?: throw IOException("Failed to resolve Cloud139 URL")
                                isQuark ->
                                    QuarkClient.resolveUrlSuspend(
                                        rawUrl,
                                        forceRefresh = attempt > 0,
                                    ) ?: throw IOException("Failed to resolve Quark URL")
                                else -> rawUrl
                            }
                        val reqBuilder = Request.Builder().url(targetUrl)
                        if (isQuark) {
                            for ((k, v) in QuarkClient.currentDownloadHeaders()) {
                                reqBuilder.header(k, v)
                            }
                        } else if (!auth.isNullOrBlank()) {
                            reqBuilder.header("Authorization", auth)
                        }
                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val body =
                                    resp.body ?: throw IOException("Empty response body")
                                body.byteStream().use { input ->
                                    FileOutputStream(destFile).use { output -> input.copyTo(output) }
                                }
                                downloaded = true
                            } else if (
                                isVirtualRemote &&
                                    attempt == 0 &&
                                    (resp.code == 401 || resp.code == 403)
                            ) {
                                if (isCloud139) {
                                    Cloud139Client.invalidateVirtualUrl(rawUrl)
                                } else {
                                    QuarkClient.invalidateVirtualUrl(rawUrl)
                                }
                            } else {
                                throw IOException("HTTP ${resp.code}")
                            }
                        }
                        if (downloaded || !isVirtualRemote) break
                    }
                    if (!downloaded || !destFile.exists()) {
                        throw IOException("Failed to download file")
                    }
                    destFile
                } catch (e: Throwable) {
                    destFile.delete()
                    throw e
                }
            }
        }

    private fun load(forceRefresh: Boolean = false) {
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch {
                _loading.value = true
                _error.value = null
                rawEntries = emptyList()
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
                    when (activeBrowserMode()) {
                        RemoteBackendMode.CLOUD139 ->
                            withContext(Dispatchers.IO) {
                                runCatching { loadCloud139Directory(forceRefresh) }
                            }
                        RemoteBackendMode.QUARK ->
                            withContext(Dispatchers.IO) {
                                runCatching { loadQuarkDirectory(forceRefresh) }
                            }
                        RemoteBackendMode.SMB ->
                            withContext(Dispatchers.IO) {
                                runCatching { loadSmbDirectory() }
                            }
                        RemoteBackendMode.WEBDAV -> {
                            val dirUrl =
                                WebDavBrowser.buildDirUrl(webDavSettings.serverUrl, _path.value)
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
                    }

                result
                    .onSuccess { listing ->
                        songsByUrl = buildSongMap()
                        rawEntries = listing
                        if (_searchActive.value && _searchQuery.value.isNotBlank()) {
                            applySearch(immediate = true)
                        } else {
                            _entries.value = listing
                        }
                    }
                    .onFailure { e ->
                        L.w(e, "Failed to list remote directory: ${_path.value}")
                        _error.value = R.string.msg_webdav_browser_failed
                    }
                _loading.value = false
            }
    }

    private fun loadSmbDirectory(): List<BrowseEntry> {
        val share = webDavSettings.smbShare.trim()
        val rootPrefix = webDavSettings.smbRootPath.trim().trim('/')
        val subPrefix = _path.value.joinToString("/")
        val fullRelDir =
            listOf(rootPrefix, subPrefix).filter { it.isNotEmpty() }.joinToString("/")
        val cfg = smbClient.currentConfig(share)
        return smbClient
            .listDirectory(fullRelDir, cfg)
            .map { item ->
                val childRelPath =
                    if (fullRelDir.isEmpty()) item.name else "$fullRelDir/${item.name}"
                val virtualUrl =
                    if (item.isFolder) {
                        SmbUrl.buildDirUrl(share, childRelPath)
                    } else {
                        SmbUrl.buildFileUrl(share, childRelPath)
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

    private suspend fun loadCloud139Directory(forceRefresh: Boolean): List<BrowseEntry> {
        val currentFolderId =
            cloud139FolderIdStack.lastOrNull()
                ?: cloud139Client.resolvePathToFolderId(
                    webDavSettings.cloud139RootPath,
                    forceRefresh = forceRefresh,
                )
        val relPrefix = _path.value.joinToString("/")
        return cloud139Client
            .listAllEntries(currentFolderId, forceRefresh = forceRefresh)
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

    private suspend fun loadQuarkDirectory(forceRefresh: Boolean): List<BrowseEntry> {
        val currentFolderId =
            cloud139FolderIdStack.lastOrNull()
                ?: quarkClient.resolvePathToFolderId(
                    webDavSettings.quarkRootPath,
                    forceRefresh = forceRefresh,
                )
        val relPrefix = _path.value.joinToString("/")
        return quarkClient
            .listAllEntries(currentFolderId, forceRefresh = forceRefresh)
            .map { item ->
                val relPath = if (relPrefix.isEmpty()) item.name else "$relPrefix/${item.name}"
                val virtualUrl =
                    if (item.isFolder) {
                        QuarkUrl.buildDirUrl(item.fid, relPath)
                    } else {
                        QuarkUrl.buildFileUrl(item.fid, relPath)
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

    private data class BfsDirNode(
        val subPath: List<String>,
        val folderIds: List<String>,
        val target: String,
    )

    companion object {
        const val MAX_SEARCH_DIRS = 300
        private const val DEEP_SEARCH_CONCURRENCY = 4
        private const val DEEP_SEARCH_DEBOUNCE_MS = 300L
        private const val DEEP_SEARCH_PUBLISH_INTERVAL_MS = 150L
        private const val EXTERNAL_OPEN_CACHE_DIR = "browser_open"
    }
}
