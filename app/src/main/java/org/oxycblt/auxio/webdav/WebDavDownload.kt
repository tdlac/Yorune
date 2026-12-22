/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavDownload.kt is part of Auxio.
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

import android.app.Notification
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.Formatter
import androidx.annotation.OptIn
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.service.WebDavCache
import org.oxycblt.auxio.playback.service.WebDavDataSource
import org.oxycblt.auxio.playback.service.canonicalCacheKey
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * What the album page shows for one album.
 *
 * [Unknown] is a state rather than a gap: the ledger lives in a SQLite file that must be opened off
 * the main thread, and until it has been an honest page can only say it does not know yet.
 * Reporting [NotDownloaded] there would offer to re-fetch an album already sitting on the storage.
 */
sealed interface AlbumDownloadState {
    data object Unknown : AlbumDownloadState

    data object NotDownloaded : AlbumDownloadState

    data class Downloading(
        val completed: Int,
        val total: Int,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val totalKnown: Boolean,
        val bytesPerSecond: Long,
        val failed: Boolean,
        val paused: Boolean = false,
    ) : AlbumDownloadState

    data class Downloaded(val bytes: Long) : AlbumDownloadState
}

/** What a residue sweep would reclaim, for the confirm dialog and the settings summary. */
data class ResidueReport(val bytes: Long, val albumCount: Int, val fullyListenedAlbums: Int)

/**
 * Manual WebDAV downloads.
 *
 * Downloads write into the same byte cache that playback reads from, which is what lets an album
 * the user already half-listened to cost only the missing bytes. Nothing is fetched without an
 * explicit request, and the cache keeps [androidx.media3.datasource.cache.NoOpCacheEvictor] so
 * listening can't push those bytes out again. Which bytes were *asked for* lives in the span ledger
 * itself (see [WebDavCache.markDownloaded]), so residue and downloads stay separable.
 */
@Singleton
@OptIn(UnstableApi::class)
class WebDavDownload
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val webDavSettings: WebDavSettings,
    private val webDavCache: WebDavCache,
    private val networkMonitor: NetworkMonitor,
    private val musicRepository: MusicRepository,
    @Suppress("UNUSED_PARAMETER")
    private val remoteZipReader: org.oxycblt.auxio.webdav.zip.RemoteZipReader,
) {
    private val executor = Executors.newFixedThreadPool(MAX_PARALLEL_DOWNLOADS)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var downloadManager: DownloadManager? = null

    @Volatile private var ledgerLoading = false

    @Volatile private var policyObserving = false

    private val _downloadedKeys = MutableStateFlow<Set<String>?>(null)

    /**
     * The tagged cache keys, or null while the ledger has not been read. See [ensureLedgerLoaded].
     */
    val downloadedKeys: StateFlow<Set<String>?>
        get() = _downloadedKeys

    private val _activeDownloads = MutableStateFlow(mapOf<String, AlbumDownloadState.Downloading>())

    private data class SpeedSample(val timeMs: Long, val bytes: Long, val speed: Long)

    private val speedSamples = HashMap<String, SpeedSample>()

    /** Per-album tallies read from the index; currentDownloads omits terminal entries. */
    data class OwnerCounts(val completed: Int, val total: Int, val completedBytes: Long)

    @Volatile private var ownerCounts = mapOf<String, OwnerCounts>()

    fun countsFor(owner: String): OwnerCounts? = ownerCounts[owner]

    private fun refreshOwnerCounts(manager: DownloadManager) {
        scope.launch {
            val counts = HashMap<String, OwnerCounts>()
            runCatching {
                    manager.downloadIndex.getDownloads().use { cursor ->
                        while (cursor.moveToNext()) {
                            val item = cursor.download
                            if (item.state == Download.STATE_REMOVING) continue
                            val owner = item.request.data?.toString(Charsets.UTF_8) ?: continue
                            val prev = counts[owner] ?: OwnerCounts(0, 0, 0L)
                            counts[owner] =
                                if (item.state == Download.STATE_COMPLETED) {
                                    OwnerCounts(
                                        prev.completed + 1,
                                        prev.total + 1,
                                        prev.completedBytes + item.bytesDownloaded,
                                    )
                                } else {
                                    OwnerCounts(prev.completed, prev.total + 1, prev.completedBytes)
                                }
                        }
                    }
                }
                .onFailure { L.w(it, "Failed to read per-album download counts") }
            withContext(Dispatchers.Main) {
                ownerCounts = counts
                publishActiveDownloads(manager)
            }
        }
    }

    /** Live progress keyed by album UID, rebuilt from every [DownloadManager] callback. */
    val activeDownloads: StateFlow<Map<String, AlbumDownloadState.Downloading>>
        get() = _activeDownloads

    /**
     * The manager, built over the shared cache. [DownloadService] asks for it too, so exactly one
     * [DownloadManager] ever reads the download index in this process.
     */
    fun requireDownloadManager(): DownloadManager {
        downloadManager?.let {
            return it
        }
        synchronized(this) {
            downloadManager?.let {
                return it
            }
            // No FLAG_IGNORE_CACHE_FOR_UNSET_LENGTH_REQUESTS here. A DownloadRequest carries no
            // length until the server answers, so that flag would make every download bypass the
            // cache: the file streams through and the downloader reports COMPLETED with zero bytes
            // written. Playback can afford it because ExoPlayer knows the length before reading.
            val cachedFactory =
                webDavCache.cacheDataSourceFactory(
                    WebDavDataSource.Factory(webDavSettings = webDavSettings),
                    CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
                ) ?: error("Cannot start downloads: WebDAV byte cache is unavailable")
            val created =
                DownloadManager(
                    context,
                    DefaultDownloadIndex(webDavCache.databaseProvider),
                    DefaultDownloaderFactory(cachedFactory, executor),
                )
            created.maxParallelDownloads = MAX_PARALLEL_DOWNLOADS
            created.addListener(downloadListener)
            downloadManager = created
            applyNetworkPolicy()
            return created
        }
    }

    /**
     * True when the Wi-Fi-only switch is on and the default network is not Wi-Fi. This is the
     * single gate for both pausing the queue and (later) refusing playback reads that would hit the
     * network.
     */
    fun isPolicyBlocked(): Boolean = webDavSettings.wifiOnly && !networkMonitor.isOnWifi.value

    /**
     * Push the current policy onto the manager. The manager must be touched on its application
     * looper (the main thread, since it is built from IO), so marshal there when called off-main.
     */
    private fun applyNetworkPolicy() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyNetworkPolicyNow()
        } else {
            mainHandler.post { applyNetworkPolicyNow() }
        }
    }

    /**
     * Guarded by a state comparison: [DownloadManager] fires its listeners on every pause/resume,
     * and re-entering without the guard would loop. A null manager means nothing is queued yet; the
     * first [requireDownloadManager] applies the policy before any transfer can start.
     */
    private fun applyNetworkPolicyNow() {
        val manager = downloadManager ?: return
        val blocked = isPolicyBlocked()
        if (manager.downloadsPaused != blocked) {
            if (blocked) {
                manager.pauseDownloads()
            } else {
                manager.resumeDownloads()
            }
        }
    }

    private val downloadListener =
        object : DownloadManager.Listener {
            /**
             * A process restart with downloads still pending lands here, so the queue is rebuilt.
             */
            override fun onInitialized(downloadManager: DownloadManager) {
                applyNetworkPolicy()
                publishActiveDownloads(downloadManager)
                refreshOwnerCounts(downloadManager)
                if (!isPolicyBlocked() && _activeDownloads.value.isNotEmpty()) {
                    // The index just re-queued transfers a dead process left behind. Bring the
                    // foreground service back so they survive and stay visible; if the app is
                    // backgrounded and Android refuses the FGS start, the manager still runs them
                    // in-process and the next launch retries. Off-WiFi with the switch on we leave
                    // them queued instead: resumeDownloads would only fight the policy gate.
                    runCatching {
                            DownloadService.sendResumeDownloads(
                                context,
                                WebDavDownloadService::class.java,
                                /* foreground= */ true,
                            )
                        }
                        .onFailure {
                            L.w(it, "Download service not foregrounded for resumed transfers")
                        }
                }
            }

            /**
             * [DownloadService.onCreate] resumes the manager unconditionally, and a stray resume
             * action would too. Re-assert the gate so an off-WiFi queue cannot be kicked back into
             * motion behind the policy's back. Safe from loops: pausing fires this again with
             * downloadsPaused=true, which fails the guard.
             */
            override fun onDownloadsPausedChanged(
                downloadManager: DownloadManager,
                downloadsPaused: Boolean,
            ) {
                if (!downloadsPaused && isPolicyBlocked()) {
                    downloadManager.pauseDownloads()
                }
            }

            override fun onDownloadChanged(
                downloadManager: DownloadManager,
                download: Download,
                finalException: Exception?,
            ) {
                when (download.state) {
                    Download.STATE_COMPLETED ->
                        L.i("WebDAV download finished: %s", download.request.id)
                    Download.STATE_FAILED ->
                        L.e(finalException, "WebDAV download failed: %s", download.request.id)
                    else -> {}
                }
                publishActiveDownloads(downloadManager)
                if (download.state != Download.STATE_DOWNLOADING) {
                    refreshOwnerCounts(downloadManager)
                }
            }

            override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                publishActiveDownloads(downloadManager)
                refreshOwnerCounts(downloadManager)
            }
        }

    /**
     * Fold the whole download index into per-album progress. Called from the manager's callbacks,
     * which arrive on the main thread, so this only walks in-memory state.
     *
     * An album whose every entry has completed is deliberately left out: the ledger now holds its
     * bytes, and the page should say so instead of reporting 100% forever.
     */
    private fun publishActiveDownloads(manager: DownloadManager) {
        if (!manager.isInitialized) return
        val grouped = HashMap<String, MutableList<Download>>()
        for (download in manager.currentDownloads) {
            // The album UID rides in the request payload, which is the only thing tying a byte
            // range back to the album the user pressed.
            val owner = download.request.data?.toString(Charsets.UTF_8) ?: continue
            grouped.getOrPut(owner) { mutableListOf() } += download
        }
        val progress = HashMap<String, AlbumDownloadState.Downloading>()
        for ((owner, downloads) in grouped) {
            val counts = ownerCounts[owner]
            var bytesDownloaded = counts?.completedBytes ?: 0L
            var totalBytes = counts?.completedBytes ?: 0L
            var totalKnown = true
            var failed = false
            for (download in downloads) {
                bytesDownloaded += download.bytesDownloaded
                if (download.contentLength > 0) {
                    totalBytes += download.contentLength
                } else {
                    // Queued entries carry no length until the server answers; a percent against
                    // the lengths known so far would read backwards once the rest arrive.
                    totalKnown = false
                }
                if (download.state == Download.STATE_FAILED) {
                    failed = true
                }
            }
            val completed = counts?.completed ?: 0
            val total = counts?.total ?: downloads.size
            if (completed == total && !failed) continue
            val now = SystemClock.elapsedRealtime()
            val prev = speedSamples[owner]
            var speed = prev?.speed ?: 0L
            if (prev == null || now - prev.timeMs >= 500) {
                if (prev != null && now > prev.timeMs) {
                    val instant =
                        ((bytesDownloaded - prev.bytes) * 1000 / (now - prev.timeMs)).coerceAtLeast(
                            0
                        )
                    speed = if (prev.speed > 0) (prev.speed + instant) / 2 else instant
                }
                speedSamples[owner] = SpeedSample(now, bytesDownloaded, speed)
            }
            progress[owner] =
                AlbumDownloadState.Downloading(
                    completed = completed,
                    total = downloads.size,
                    bytesDownloaded = bytesDownloaded,
                    totalBytes = totalBytes,
                    totalKnown = totalKnown,
                    bytesPerSecond = speed,
                    failed = failed,
                    paused = isPolicyBlocked(),
                )
        }
        speedSamples.keys.retainAll(progress.keys)
        _activeDownloads.value = progress
    }

    /** True when [album] has at least one file served over the network, i.e. something to fetch. */
    fun isRemote(album: Album): Boolean = album.remoteCacheKeys().isNotEmpty()

    /**
     * Cold-start hook, off the main thread. Opening the manager re-queues (and restarts) transfers
     * a previous process left unfinished, and publishes them so pages never mistake a half-fetched
     * album for an offline one.
     */
    fun onAppStart() {
        ensureLedgerLoaded()
        scope.launch {
            runCatching { requireDownloadManager() }
                .onFailure { L.e(it, "Failed to open the WebDAV download index at startup") }
        }
        // React to the transport and the switch without polling. applyNetworkPolicy hops to the
        // main
        // thread itself; an emission before the manager exists is a no-op, and
        // requireDownloadManager
        // re-applies the policy once it has built one. The service can be recreated in this
        // process,
        // so start the collectors only once rather than stacking a pair on every attach.
        if (!policyObserving) {
            policyObserving = true
            scope.launch { networkMonitor.isOnWifi.collect { applyNetworkPolicy() } }
            scope.launch { webDavSettings.wifiOnlyFlow.collect { applyNetworkPolicy() } }
        }
    }

    /**
     * Read the download ledger once, away from the main thread. Cheap to ask: the answer is kept
     * for the rest of the process, and a failed read leaves it unset so the next page retries.
     */
    fun ensureLedgerLoaded() {
        if (_downloadedKeys.value != null || ledgerLoading) return
        ledgerLoading = true
        scope.launch {
            val keys = webDavCache.downloadedKeys()
            ledgerLoading = false
            if (keys != null) {
                _downloadedKeys.value = keys
            }
        }
    }

    /**
     * The offline status of [album], flattened into the one value the album page draws. Null when
     * the album has no remote files at all: there is nothing to fetch, so there is nothing to show.
     */
    fun stateOf(album: Album): AlbumDownloadState? {
        val keys = album.remoteCacheKeys()
        if (keys.isEmpty()) return null
        _activeDownloads.value[album.uid.toString()]?.let {
            return it
        }
        val tagged = _downloadedKeys.value ?: return AlbumDownloadState.Unknown
        if (!keys.all { it in tagged }) return AlbumDownloadState.NotDownloaded
        val bytes = keys.sumOf { webDavCache.cachedBytes(it) }
        // The ledger still claims a download but the spans are gone (externally deleted or a
        // corrupt ledger): offer a re-download instead of pretending the bytes are offline.
        if (bytes <= 0L) return AlbumDownloadState.NotDownloaded
        return AlbumDownloadState.Downloaded(bytes)
    }

    /** Real free space on the cache volume. Not a quota; a physical read. */
    fun freeBytes(): Long = webDavCache.freeBytes()

    /**
     * The single physical gate before a transfer: real free space minus a safety margin must cover
     * [bytes]. Filling the volume completely would hurt the system and other apps, so this is a
     * guard, not a user quota.
     */
    fun hasSpaceFor(bytes: Long): Boolean = freeBytes() - SPACE_MARGIN_BYTES >= bytes

    /**
     * Bytes [album] still needs written, so a space check charges only what is actually missing.
     */
    fun missingBytes(album: Album): Long =
        album.songs.sumOf { song ->
            val key = song.remoteCacheKey() ?: return@sumOf 0L
            (song.size - webDavCache.cachedBytes(key)).coerceAtLeast(0L)
        }

    /**
     * What a residue sweep would reclaim. [bytes] counts every untagged span; [albumCount] and
     * [fullyListenedAlbums] map those spans back to albums so the confirm dialog can warn how many
     * fully-streamed albums would need the network again. Null when the cache cannot be read.
     */
    suspend fun residueReport(): ResidueReport? =
        withContext(Dispatchers.IO) {
            val untagged = webDavCache.untaggedKeys() ?: return@withContext null
            val bytesByKey = untagged.associateWith { webDavCache.cachedBytes(it) }
            val residueKeys = bytesByKey.filterValues { it > 0L }.keys
            val totalBytes = bytesByKey.values.sum()
            var albumCount = 0
            var fullyListened = 0
            val library = musicRepository.library
            if (library != null && residueKeys.isNotEmpty()) {
                for (album in library.albums) {
                    val remoteSongs =
                        album.songs.mapNotNull { song -> song.remoteCacheKey()?.let { it to song } }
                    if (remoteSongs.isEmpty()) continue
                    val albumResidue = remoteSongs.filter { it.first in residueKeys }
                    if (albumResidue.isEmpty()) continue
                    albumCount++
                    val wholeAlbumCached =
                        albumResidue.size == remoteSongs.size &&
                            remoteSongs.all { (key, song) ->
                                song.size > 0 && (bytesByKey[key] ?: 0L) >= song.size
                            }
                    if (wholeAlbumCached) fullyListened++
                }
            }
            ResidueReport(totalBytes, albumCount, fullyListened)
        }

    /** Reclaim only listening residue; tagged downloads are never touched. Returns bytes freed. */
    suspend fun clearResidue(): Long =
        withContext(Dispatchers.IO) {
            val untagged = webDavCache.untaggedKeys() ?: return@withContext 0L
            webDavCache.removeResources(untagged)
        }

    /**
     * Last-resort recovery for a cache directory that will not open. See [WebDavCache.tryRebuild].
     */
    suspend fun rebuildCache(): Boolean = withContext(Dispatchers.IO) { webDavCache.tryRebuild() }

    /**
     * Queue every remote file of [album]. Returns false, having queued nothing, when the album has
     * no remote files or the download index could not be opened.
     */
    suspend fun start(album: Album): Boolean =
        withContext(Dispatchers.IO) {
            val keys = album.remoteCacheKeys()
            if (keys.isEmpty()) {
                L.w("Album %s has no remote files to download", album.uid)
                return@withContext false
            }
            if (
                runCatching { requireDownloadManager() }
                    .onFailure { L.e(it, "Failed to open the WebDAV download index") }
                    .isFailure
            ) {
                return@withContext false
            }
            val owner = album.uid.toString()
            // Tag before queueing: from this moment the bytes are wanted, so a cleanup pass must
            // never mistake them for listening residue even if the transfer later fails.
            val tagged = webDavCache.markDownloaded(keys, owner)
            if (tagged != keys.size) {
                L.w("Tagged %d of %d WebDAV download keys for %s", tagged, keys.size, owner)
            }
            _downloadedKeys.value = (_downloadedKeys.value ?: setOf()) + keys
            var queued = 0
            for (song in album.songs) {
                val key = song.remoteCacheKey() ?: continue
                // sendAddDownload is fire-and-forget; the service persists the request into the
                // same
                // index this process reads, so a successful handoff shows up as a Download state
                // change rather than as a return value.
                DownloadService.sendAddDownload(
                    context,
                    WebDavDownloadService::class.java,
                    buildRequest(song, key, owner),
                    /* foreground= */ true,
                )
                queued++
            }
            L.i("Queued %d of %d WebDAV downloads for %s", queued, keys.size, owner)
            if (queued > 0) {
                // The handoff is asynchronous, so claim the queue slot now rather than let the page
                // read the tags we just wrote and announce an album with zero bytes on disk as
                // already offline. The manager's first callback replaces this with real numbers.
                _activeDownloads.value =
                    _activeDownloads.value +
                        (owner to
                            AlbumDownloadState.Downloading(
                                completed = 0,
                                total = queued,
                                bytesDownloaded = 0L,
                                totalBytes = 0L,
                                totalKnown = false,
                                bytesPerSecond = 0L,
                                failed = false,
                                paused = isPolicyBlocked(),
                            ))
            }
            queued > 0
        }

    /**
     * Drop the queue entries and the bytes behind them. Returns false when the download index could
     * not be opened, in which case the tags and bytes are left alone rather than half-cleaned.
     *
     * [DownloadManager.removeDownload] joins the downloader thread before returning, so deleting
     * the resource afterwards can't race a write.
     */
    suspend fun cancel(album: Album): Boolean =
        withContext(Dispatchers.IO) {
            val keys = album.remoteCacheKeys()
            if (keys.isEmpty()) return@withContext false
            val manager =
                runCatching { requireDownloadManager() }
                    .onFailure {
                        L.e(it, "Failed to open the WebDAV download index to cancel %s", album.uid)
                    }
                    .getOrNull() ?: return@withContext false
            val cache = webDavCache.cacheOrNull() ?: return@withContext false
            for (song in album.songs) {
                val key = song.remoteCacheKey() ?: continue
                runCatching { manager.removeDownload(key) }
                    .onFailure { L.e(it, "Failed to cancel WebDAV download %s", key) }
                runCatching { cache.removeResource(key) }
                    .onFailure { L.e(it, "Failed to delete WebDAV download bytes %s", key) }
            }
            webDavCache.clearDownloaded(keys)
            _downloadedKeys.value = _downloadedKeys.value?.minus(keys.toSet())
            _activeDownloads.value = _activeDownloads.value - album.uid.toString()
            L.i("Cancelled %d WebDAV downloads for %s", keys.size, album.uid)
            true
        }

    private fun buildRequest(song: Song, key: String, owner: String): DownloadRequest =
        DownloadRequest.Builder(key, song.uri)
            .setCustomCacheKey(key)
            .setData(owner.toByteArray())
            .build()

    companion object {
        private const val MAX_PARALLEL_DOWNLOADS = 2

        /** Head-room kept free so a download can never fill the volume to the brim. */
        private const val SPACE_MARGIN_BYTES = 512L * 1024 * 1024

        /** Below this free space the data settings page shows a single passive warning line. */
        const val LOW_SPACE_THRESHOLD_BYTES = 5L * 1024 * 1024 * 1024
    }
}

/** The cache key a download of this song must use, matching what playback reads. */
private fun Song.remoteCacheKey(): String? {
    val uriStr = uri.toString()
    val scheme = uri.scheme?.lowercase()
    if (scheme == "yorune-zip") {
        // 排除未展开的嵌套 .zip 占位条目，仅对已解析的真实音轨启用离线下载
        val entryPath = org.oxycblt.auxio.webdav.zip.ZipUrl.extractEntryPath(uriStr).orEmpty()
        if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipFileName(entryPath)) return null
        return canonicalCacheKey(uriStr)
    }
    return if (
        scheme == "http" ||
            scheme == "https" ||
            scheme == "cloud139" ||
            scheme == "quark" ||
            scheme == "smb"
    ) {
        canonicalCacheKey(uriStr)
    } else {
        null
    }
}

private fun Album.remoteCacheKeys(): List<String> = songs.mapNotNull { it.remoteCacheKey() }

/**
 * Keeps downloads running and notified while nothing is playing. The notification carries counts,
 * bytes, and percentages only — these titles are not something to put on a lock screen.
 */
@AndroidEntryPoint
@OptIn(UnstableApi::class)
class WebDavDownloadService : DownloadService(IntegerTable.DOWNLOAD_NOTIFICATION_CODE) {
    @Inject lateinit var download: WebDavDownload

    override fun getDownloadManager(): DownloadManager = download.requireDownloadManager()

    override fun getScheduler(): Scheduler =
        PlatformScheduler(this, IntegerTable.DOWNLOAD_NOTIFICATION_CODE)

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        val context = applicationContext
        createChannel(context)
        var downloadedBytes = 0L
        var totalBytes = 0L
        var totalKnown = true
        val owners = mutableSetOf<String>()
        for (item in downloads) {
            item.request.data?.toString(Charsets.UTF_8)?.let { owners += it }
            downloadedBytes += item.bytesDownloaded
            if (item.contentLength > 0) {
                totalBytes += item.contentLength
            } else {
                totalKnown = false
            }
        }
        // The list omits completed entries; their counts and bytes live in the index snapshot.
        var completed = 0
        var total = 0
        for (owner in owners) {
            val counts = download.countsFor(owner) ?: continue
            completed += counts.completed
            total += counts.total
            downloadedBytes += counts.completedBytes
            totalBytes += counts.completedBytes
        }
        if (total == 0) {
            total = downloads.size
        }
        val pending = (total - completed).coerceAtLeast(0)
        val waiting = notMetRequirements and Requirements.NETWORK != 0
        val builder =
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download_24)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentTitle(context.getString(R.string.lbl_download))
                .setContentText(
                    if (waiting) {
                        context.getString(R.string.fmt_download_waiting_network, pending)
                    } else {
                        context.getString(
                            R.string.fmt_download_progress,
                            completed,
                            downloads.size,
                            Formatter.formatFileSize(context, downloadedBytes),
                        )
                    }
                )
        if (totalKnown && totalBytes > 0) {
            builder
                .setProgress(
                    100,
                    ((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100),
                    false,
                )
                .setSubText(
                    Formatter.formatFileSize(context, downloadedBytes) +
                        " / " +
                        Formatter.formatFileSize(context, totalBytes)
                )
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun createChannel(context: Context) {
        NotificationManagerCompat.from(context)
            .createNotificationChannel(
                NotificationChannelCompat.Builder(
                        CHANNEL_ID,
                        NotificationManagerCompat.IMPORTANCE_LOW,
                    )
                    .setName(context.getString(R.string.lbl_download))
                    .setLightsEnabled(false)
                    .setVibrationEnabled(false)
                    .setShowBadge(false)
                    .build()
            )
    }

    companion object {
        private const val CHANNEL_ID = "auxio.webdav.download"
    }
}
