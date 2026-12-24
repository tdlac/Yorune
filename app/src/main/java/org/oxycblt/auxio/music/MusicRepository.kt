/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * MusicRepository.kt is part of Auxio.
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
 
package org.oxycblt.auxio.music

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.oxycblt.auxio.R
import org.oxycblt.auxio.image.covers.SettingCovers
import org.oxycblt.auxio.music.MusicRepository.IndexingWorker
import org.oxycblt.auxio.music.locations.LocationMode
import org.oxycblt.auxio.music.shim.WriteOnlyMutableCache
import org.oxycblt.auxio.webdav.ArtistSplitter
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavArtist
import org.oxycblt.auxio.webdav.WebDavCover
import org.oxycblt.auxio.webdav.WebDavCoverCache
import org.oxycblt.auxio.webdav.WebDavLibrary
import org.oxycblt.auxio.webdav.WebDavLibraryCache
import org.oxycblt.auxio.webdav.WebDavSyncProgress
import org.oxycblt.auxio.webdav.WebDavSyncState
import org.oxycblt.auxio.webdav.WebDavSyncer
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.DoujinAugmentedLibrary
import org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader
import org.oxycblt.auxio.webdav.doujin.LocalDoujinStore
import org.oxycblt.auxio.webdav.doujin.ManualOverrideStore
import org.oxycblt.auxio.webdav.doujin.PendingPaidStore
import org.oxycblt.auxio.webdav.doujin.RemoteCover
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Config
import org.oxycblt.musikr.IndexingProgress
import org.oxycblt.musikr.Interpretation
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Musikr
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.Storage
import org.oxycblt.musikr.cache.MutableCache
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.mediastore.MediaStore
import org.oxycblt.musikr.fs.saf.SAF
import org.oxycblt.musikr.model.AlbumImpl
import org.oxycblt.musikr.playlist.db.StoredPlaylists
import org.oxycblt.musikr.tag.interpret.Naming
import org.oxycblt.musikr.tag.interpret.Separators
import timber.log.Timber as L

/**
 * Primary manager of music information and loading.
 *
 * Music information is loaded in-memory by this repository using an [IndexingWorker]. Changes in
 * music (loading) can be reacted to with [UpdateListener] and [IndexingListener].
 *
 * @author Alexander Capehart (OxygenCobalt)
 *
 * TODO: Switch listeners to set when you can confirm there are no order-dependent listener
 *   configurations
 */
interface MusicRepository {
    /** The current library */
    val library: Library?

    /** The current state of music loading. Null if no load has occurred yet. */
    val indexingState: IndexingState?

    /**
     * Add an [UpdateListener] to receive updates from this instance.
     *
     * @param listener The [UpdateListener] to add.
     */
    fun addUpdateListener(listener: UpdateListener)

    /**
     * Remove an [UpdateListener] such that it does not receive any further updates from this
     * instance.
     *
     * @param listener The [UpdateListener] to remove.
     */
    fun removeUpdateListener(listener: UpdateListener)

    /**
     * Add an [IndexingListener] to receive updates from this instance.
     *
     * @param listener The [UpdateListener] to add.
     */
    fun addIndexingListener(listener: IndexingListener)

    /**
     * Remove an [IndexingListener] such that it does not receive any further updates from this
     * instance.
     *
     * @param listener The [IndexingListener] to remove.
     */
    fun removeIndexingListener(listener: IndexingListener)

    /**
     * Register an [IndexingWorker] to handle loading operations. Will do nothing if one is already
     * registered.
     *
     * @param worker The [IndexingWorker] to register.
     */
    fun registerWorker(worker: IndexingWorker)

    /**
     * Unregister an [IndexingWorker] and drop any work currently being done by it. Does nothing if
     * given [IndexingWorker] is not the currently registered instance.
     *
     * @param worker The [IndexingWorker] to unregister.
     */
    fun unregisterWorker(worker: IndexingWorker)

    /**
     * Generically search for the [Music] associated with the given [Music.UID]. Note that this
     * method is much slower that type-specific find implementations, so this should only be used if
     * the type of music being searched for is entirely unknown.
     *
     * @param uid The [Music.UID] to search for.
     * @return The expected [Music] information, or null if it could not be found.
     */
    fun find(uid: Music.UID): Music?

    /**
     * Create a new [Playlist] of the given [Song]s.
     *
     * @param name The name of the new [Playlist].
     * @param songs The songs to populate the new [Playlist] with.
     */
    suspend fun createPlaylist(name: String, songs: List<Song>)

    /**
     * Rename a [Playlist].
     *
     * @param playlist The [Playlist] to rename.
     * @param name The name of the new [Playlist].
     */
    suspend fun renamePlaylist(playlist: Playlist, name: String)

    /**
     * Delete a [Playlist].
     *
     * @param playlist The playlist to delete.
     */
    suspend fun deletePlaylist(playlist: Playlist)

    /**
     * Add the given [Song]s to a [Playlist].
     *
     * @param songs The [Song]s to add to the [Playlist].
     * @param playlist The [Playlist] to add to.
     */
    suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist)

    /**
     * Update the [Song]s of a [Playlist].
     *
     * @param playlist The [Playlist] to update.
     * @param songs The new [Song]s to be contained in the [Playlist].
     */
    suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>)

    /** The current WebDAV library, if any. */
    val webDavLibrary: org.oxycblt.auxio.webdav.WebDavLibrary?

    /** Updates and merges the WebDAV library into the overall library. */
    suspend fun updateWebDavLibrary(webDavLibrary: org.oxycblt.auxio.webdav.WebDavLibrary?)

    /** Updates the duration of a song and persists the update if it belongs to WebDAV. */
    suspend fun updateSongDuration(song: Song, durationMs: Long)

    /** Updates the URL of a song and persists the update if it belongs to WebDAV. */
    suspend fun updateSongUrl(song: Song, newUrl: String)

    /**
     * Persist the in-memory WebDAV library, debounced. For callers that changed an album in place
     * (a phone-side DLsite fetch filling its `doujinMeta`), so the change survives the next cold
     * start instead of living only in this process.
     */
    fun persistWebDavLibrary()

    /**
     * Replaces an unexpanded nested `.zip` placeholder song in [albumUid] with its real expanded
     * tracks and extra media, updates the in-memory library immediately, and persists to disk so
     * restart resume, search, playlists, and offline downloads work permanently.
     */
    suspend fun replaceZipPlaceholderSongs(
        albumUid: Music.UID,
        placeholderUri: String,
        expandedSongs: List<Song>,
        extraMedia: List<org.oxycblt.auxio.detail.extra.ExtraMediaItem> = emptyList(),
    )

    /**
     * Rebuild the WebDAV library from the cache and emit it. Used after a phone-side DLsite fetch
     * fills an album's `doujinMeta`: a rebuild is required for the official work title to replace a
     * RJ-number folder name and for the work to enter the circle/CV artist entities. Persists the
     * in-memory library first so the newly fetched record is on disk before the rebuild reads it.
     */
    suspend fun reloadWebDavLibrary()

    /**
     * 从磁盘上的曲库缓存重建内存曲库并派发，不写回任何东西。
     *
     * 恢复备份后用这个：曲库文件是刚写到盘上的，内存里还握着恢复前那份（多半是空的）， 不重建的话界面仍然是空的，看起来就像恢复没生效。
     *
     * 与 [reloadWebDavLibrary] 的区别在于**不先存**——那份内存曲库是要被恢复结果取代的， 先存等于把刚恢复的文件又覆盖回旧内容。
     */
    suspend fun reloadWebDavLibraryFromDisk()

    /**
     * 本地专辑抓完资料、或改过实付金额后，把它的 DLsite 记录重新贴到实体上：正式作品名与 DLsite 封面立刻生效，不必等下一次曲库重建。只改
     * [org.oxycblt.musikr.model.AlbumImpl] 上不进哈希的覆盖字段，uid 不变。
     */
    suspend fun reapplyLocalDoujinMeta(album: Album)

    /** The current WebDAV synchronization state, if any. */
    val webDavSyncState: StateFlow<WebDavSyncState?>

    /**
     * Request that a WebDAV/cloud synchronization operation is started.
     *
     * @param forceRescan Whether to clear cached metadata/covers and perform a full rescan.
     * @param targetMode Optional specific cloud mode to scan; null scans all enabled sources.
     */
    fun requestWebDavSync(
        forceRescan: Boolean,
        targetMode: org.oxycblt.auxio.settings.RemoteBackendMode? = null,
    )

    /**
     * Called when enabled cloud storage sources or credentials change (without wiping other sources).
     * Re-projects the in-memory library from disk cache for the active modes, optionally clearing
     * a logged-out source or triggering a targeted scan for a newly enabled source with no cache.
     */
    fun onCloudSourcesChanged(
        newlyEnabledMode: org.oxycblt.auxio.settings.RemoteBackendMode? = null,
        clearedMode: org.oxycblt.auxio.settings.RemoteBackendMode? = null,
    )

    /**
     * Request that a music loading operation is started by the current [IndexingWorker]. Does
     * nothing if one is not available.
     *
     * @param withCache Whether to load with the music cache or not.
     */
    fun requestIndex(withCache: Boolean)

    /**
     * Load the music library. Any prior loads will be canceled.
     *
     * @param worker The [IndexingWorker] to perform the work with.
     * @param withCache Whether to load with the music cache or not.
     * @return The top-level music loading [Job] started.
     */
    suspend fun index(worker: IndexingWorker, withCache: Boolean)

    /** A listener for changes to the stored music information. */
    interface UpdateListener {
        /**
         * Called when a change to the stored music information occurs.
         *
         * @param changes The [Changes] that have occurred.
         */
        fun onMusicChanges(changes: Changes)
    }

    /**
     * Flags indicating which kinds of music information changed.
     *
     * @param deviceLibrary Whether the current songs/albums/artists/genres has changed.
     * @param userLibrary Whether the current playlists have changed.
     */
    data class Changes(val deviceLibrary: Boolean, val userLibrary: Boolean)

    /** A listener for events in the music loading process. */
    interface IndexingListener {
        /** Called when the music loading state changed. */
        fun onIndexingStateChanged()
    }

    /** A persistent worker that can load music in the background. */
    interface IndexingWorker {
        /**
         * Request that the music loading process ([index]) should be started. Any prior loads
         * should be canceled.
         *
         * @param withCache Whether to use the music cache when loading.
         */
        fun requestIndex(withCache: Boolean)
    }

    companion object {
        internal fun shouldSaveLibrary(
            newSongCount: Int,
            existingLibraryPresent: Boolean,
        ): Boolean {
            return newSongCount > 0 || !existingLibraryPresent
        }
    }
}

/**
 * Represents the current state of the music loader.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
sealed interface IndexingState {
    /**
     * Music loading is on-going.
     *
     * @param progress The current progress of the music loading.
     */
    data class Indexing(val progress: IndexingProgress) : IndexingState

    /**
     * Music loading has completed.
     *
     * @param error If music loading has failed, the error that occurred will be here. Otherwise, it
     *   will be null.
     */
    data class Completed(val error: Exception?) : IndexingState
}

class MusicRepositoryImpl
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val cache: MutableCache,
    private val storedPlaylists: StoredPlaylists,
    private val settingCovers: SettingCovers,
    private val musicSettings: MusicSettings,
    private val webDavLibraryCache: WebDavLibraryCache,
    private val webDavCoverCache: WebDavCoverCache,
    private val webDavSyncer: WebDavSyncer,
    private val webDavSettings: org.oxycblt.auxio.settings.WebDavSettings,
    private val doujinMetaLoader: DoujinMetaLoader,
    private val localDoujinStore: LocalDoujinStore,
    private val pendingPaidStore: PendingPaidStore,
    private val manualOverrideStore: ManualOverrideStore,
    private val webDavSyncNotificationManager: org.oxycblt.auxio.webdav.WebDavSyncNotificationManager,
) : MusicRepository {
    private val updateListeners = mutableListOf<MusicRepository.UpdateListener>()
    private val indexingListeners = mutableListOf<MusicRepository.IndexingListener>()
    @Volatile private var indexingWorker: IndexingWorker? = null

    @Volatile private var localLibrary: MutableLibrary? = null

    /** 建库时用的命名器；本地专辑补资料后要按同一套规则生成显示名。 */
    @Volatile private var naming: Naming? = null

    /** 本地专辑按 DLsite 记录合成的声优与社团实体，由 [createCompositeLibrary] 并进曲库。 */
    @Volatile private var localDoujinArtists: List<Artist> = emptyList()
    @Volatile private var localDoujinAlbumArtists: List<Artist> = emptyList()
    @Volatile override var webDavLibrary: org.oxycblt.auxio.webdav.WebDavLibrary? = null
    @Volatile override var library: MutableLibrary? = null
    @Volatile private var previousCompletedState: IndexingState.Completed? = null
    @Volatile private var currentIndexingState: IndexingState? = null
    override val indexingState: IndexingState?
        get() = currentIndexingState ?: previousCompletedState

    private var webDavRestoreJob: Job? = null
    private var pendingSaveJob: Job? = null
    private val saveScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val webDavSyncScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var webDavSyncJob: Job? = null
    private val _webDavSyncState = MutableStateFlow<WebDavSyncState?>(null)
    override val webDavSyncState: StateFlow<WebDavSyncState?> = _webDavSyncState.asStateFlow()

    init {
        // 本地专辑没有 doujinMeta 字段，DLsite 记录只能按文件夹从私有索引里查；
        // 挂在这里是因为 UI 侧全部经 DoujinAggregator 读取，而它是 object、无法注入。
        DoujinAggregator.localStore = localDoujinStore
        // 云盘没起来时记在手机上的实付金额，读的时候叠加，并给它一条补写的路。
        DoujinAggregator.pendingPaid = pendingPaidStore
        // 手改三字段的独立 Overlay，读取时盖在云盘最新底稿上，取代旧方案的整条本地快照遮蔽。
        DoujinAggregator.manualOverrides = manualOverrideStore
        doujinMetaLoader.albumSource = { webDavLibrary?.albums.orEmpty() }
        // 金额写进云盘后要跟着落曲库缓存，不然重启后价格行又回到「按原价估算」
        doujinMetaLoader.onPaidSaved = { persistWebDavLibrary() }
        webDavRestoreJob =
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val activeModes = webDavSettings.activeCloudModes.toSet()
                    if (activeModes.isEmpty()) {
                        L.d("No active cloud sources enabled on startup, skipping remote cache restore")
                        return@launch
                    }
                    val loadStart = System.currentTimeMillis()
                    val loaded = webDavLibraryCache.loadLibrary(allowedModes = activeModes)
                    val cached = loaded.library
                    val loadDuration = System.currentTimeMillis() - loadStart
                    L.d("webDavLibraryCache.loadLibrary took ${loadDuration}ms")
                    if (cached != null && !cached.empty()) {
                        L.d("Restoring WebDAV library from cache (${cached.songs.size} songs)")
                        updateWebDavLibrary(cached)
                        // 老缓存没有首次入库时间：本次已按「升级当天」种好，补写一次盘让它固化，
                        // 否则添加日期每次冷启动都会往后漂。走防抖，不挡首屏。
                        if (loaded.seededAddedMsCount > 0) {
                            L.i(
                                "Seeded WebDAV addedMs for ${loaded.seededAddedMsCount} legacy entries, scheduling cache rewrite"
                            )
                            scheduleDebouncedSave()
                        }
                        // 缓存里没有 DLsite 元数据的专辑在后台补齐，稍微延后避开冷启动首屏渲染与封面加载高峰。
                        val outdatedIds = loaded.outdatedDoujinProductIds
                        saveScope.launch {
                            delay(4_000L)
                            doujinMetaLoader.fillLibrary(
                                cached,
                                refreshProductIds = outdatedIds,
                                onSaved = { scheduleDebouncedSave() },
                            )
                        }
                        // 移动云盘 / 夸克直连冷启动后，另起独立后台协程预热首批未落盘封面的 CDN 直链，
                        // 绝不放到 webDavRestoreJob 里，避免阻塞手动触发的同步任务 join()。
                        if (
                            org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139 in activeModes &&
                                org.oxycblt.auxio.webdav.cloud139.Cloud139Client.instance
                                    ?.usesPersonalNew == true
                        ) {
                            val uncachedCloudCovers =
                                cached.albums
                                    .asSequence()
                                    .flatMap { it.covers.covers.asSequence() }
                                    .mapNotNull {
                                        (it as? org.oxycblt.auxio.webdav.WebDavCover)?.url
                                    }
                                    .distinct()
                                    .filterNot { webDavCoverCache.hasCachedCover(it) }
                                    .map {
                                        org.oxycblt.auxio.webdav.zip.ZipUrl.extractRootArchiveUrl(
                                            it
                                        ) ?: it
                                    }
                                    .filter {
                                        org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(
                                            it
                                        )
                                    }
                                    .distinct()
                                    .take(60)
                                    .toList()
                            if (uncachedCloudCovers.isNotEmpty()) {
                                saveScope.launch {
                                    org.oxycblt.auxio.webdav.cloud139.Cloud139Client
                                        .prefetchUrlsSuspend(uncachedCloudCovers)
                                }
                            }
                        }
                        if (org.oxycblt.auxio.settings.RemoteBackendMode.QUARK in activeModes) {
                            val uncachedQuarkCovers =
                                cached.albums
                                    .asSequence()
                                    .flatMap { it.covers.covers.asSequence() }
                                    .mapNotNull {
                                        (it as? org.oxycblt.auxio.webdav.WebDavCover)?.url
                                    }
                                    .distinct()
                                    .filterNot { webDavCoverCache.hasCachedCover(it) }
                                    .map {
                                        org.oxycblt.auxio.webdav.zip.ZipUrl.extractRootArchiveUrl(
                                            it
                                        ) ?: it
                                    }
                                    .filter {
                                        org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(it)
                                    }
                                    .distinct()
                                    .take(60)
                                    .toList()
                            if (uncachedQuarkCovers.isNotEmpty()) {
                                saveScope.launch {
                                    org.oxycblt.auxio.webdav.quark.QuarkClient
                                        .prefetchUrlsSuspend(uncachedQuarkCovers)
                                }
                            }
                        }
                        // 一次性自动回写大批量清洗后的存量缓存（避开冷启动峰值窗口后直接落盘，彻底卸掉几十 MB 错挂特典；
                        // 小于阈值时仅在内存生效，避免极少数边缘专辑导致每次冷启动重复写盘）
                        if (cached.sanitizedExtraRemovedCount >= 50) {
                            saveScope.launch {
                                delay(3_000L)
                                L.i(
                                    "Persisting cleaned WebDAV library after sanitizing ${cached.sanitizedExtraRemovedCount} polluted extraMedia entries"
                                )
                                val currentWebDav = webDavLibrary ?: return@launch
                                webDavLibraryCache.saveLibrary(
                                    currentWebDav,
                                    replacedModes = webDavSettings.activeCloudModes.toSet(),
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    L.e(e, "Failed to restore WebDAV library from cache")
                }
            }

        org.oxycblt.auxio.playback.service.WebDavDataSource.onUrlResolved = { oldUrl, newUrl ->
            saveScope.launch {
                val matchedSong = webDavLibrary?.songs?.firstOrNull { it.uri.toString() == oldUrl }
                if (matchedSong != null) {
                    updateSongUrl(matchedSong, newUrl)
                }
            }
        }
    }

    @Synchronized
    override fun addUpdateListener(listener: MusicRepository.UpdateListener) {
        L.d("Adding $listener to update listeners")
        updateListeners.add(listener)
        listener.onMusicChanges(MusicRepository.Changes(deviceLibrary = true, userLibrary = true))
    }

    @Synchronized
    override fun removeUpdateListener(listener: MusicRepository.UpdateListener) {
        L.d("Removing $listener to update listeners")
        if (!updateListeners.remove(listener)) {
            L.w("Update listener $listener was not added prior, cannot remove")
        }
    }

    @Synchronized
    override fun addIndexingListener(listener: MusicRepository.IndexingListener) {
        L.d("Adding $listener to indexing listeners")
        indexingListeners.add(listener)
        listener.onIndexingStateChanged()
    }

    @Synchronized
    override fun removeIndexingListener(listener: MusicRepository.IndexingListener) {
        L.d("Removing $listener from indexing listeners")
        if (!indexingListeners.remove(listener)) {
            L.w("Indexing listener $listener was not added prior, cannot remove")
        }
    }

    @Synchronized
    override fun registerWorker(worker: IndexingWorker) {
        if (indexingWorker != null) {
            L.w("Worker is already registered")
            return
        }
        L.d("Registering worker $worker")
        indexingWorker = worker
    }

    @Synchronized
    override fun unregisterWorker(worker: IndexingWorker) {
        if (indexingWorker !== worker) {
            L.w("Given worker did not match current worker")
            return
        }
        L.d("Unregistering worker $worker")
        indexingWorker = null
        currentIndexingState = null
    }

    @Synchronized
    override fun find(uid: Music.UID) =
        (library?.run {
            findSong(uid)
                ?: findAlbum(uid)
                // 社团只登记在 albumArtists 里，不查这一步，社团播放上下文重启后就找不回来
                ?: findAlbumArtist(uid)
                ?: findArtist(uid)
                ?: findGenre(uid)
                ?: findPlaylist(uid)
        })

    override suspend fun createPlaylist(name: String, songs: List<Song>) {
        val library = synchronized(this) { library ?: return }
        L.d("Creating playlist $name with ${songs.size} songs")
        val newLibrary = library.createPlaylist(name, songs)
        synchronized(this) { this.library = newLibrary }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun renamePlaylist(playlist: Playlist, name: String) {
        val library = synchronized(this) { library ?: return }
        L.d("Renaming $playlist to $name")
        val newLibrary = library.renamePlaylist(playlist, name)
        synchronized(this) { this.library = newLibrary }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun deletePlaylist(playlist: Playlist) {
        val library = synchronized(this) { library ?: return }
        L.d("Deleting $playlist")
        val newLibrary = library.deletePlaylist(playlist)
        synchronized(this) { this.library = newLibrary }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist) {
        val library = synchronized(this) { library ?: return }
        L.d("Adding ${songs.size} songs to $playlist")
        val newLibrary = library.addToPlaylist(playlist, songs)
        synchronized(this) { this.library = newLibrary }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) {
        val library = synchronized(this) { library ?: return }
        L.d("Rewriting $playlist with ${songs.size} songs")
        val newLibrary = library.rewritePlaylist(playlist, songs)
        synchronized(this) { this.library = newLibrary }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun updateWebDavLibrary(
        webDavLibrary: org.oxycblt.auxio.webdav.WebDavLibrary?
    ) {
        L.d("Updating WebDAV library with ${webDavLibrary?.songs?.size ?: 0} songs")
        synchronized(this) { this.webDavLibrary = webDavLibrary }
        val composite = createCompositeLibrary(localLibrary, webDavLibrary)
        emitLibrary(composite, forceEmit = true)
        // 在后台异步预热全库系列索引，点开任意专辑时直接命中内存缓存，避免首次进专辑等待
        saveScope.launch(Dispatchers.Default) {
            runCatching {
                org.oxycblt.auxio.webdav.doujin.SeriesResolver.resolveIndex(composite.albums)
            }
        }
        pruneCoverCache(webDavLibrary)
        // 曲库就绪才有得比对：把上次没补写完的实付金额接着补（云盘没起来就自动等）
        doujinMetaLoader.schedulePendingFlush()
    }

    override suspend fun reloadWebDavLibrary() {
        val current = webDavLibrary ?: return
        val activeModes = webDavSettings.activeCloudModes.toSet()
        // 先把内存里刚挂上的 doujinMeta 同步写盘，重建读缓存时才能拿到新记录。
        webDavLibraryCache.saveLibrary(current, replacedModes = activeModes)
        val loaded = webDavLibraryCache.loadLibrary(allowedModes = activeModes.ifEmpty { null })
        val rebuilt = loaded.library ?: return
        L.i("Rebuilt WebDAV library from cache after DLsite fetch (${rebuilt.songs.size} songs)")
        updateWebDavLibrary(rebuilt)
    }

    override suspend fun reloadWebDavLibraryFromDisk() {
        // 刻意不先写盘：此刻内存里那份是要被恢复结果取代的旧内容。
        val activeModes = webDavSettings.activeCloudModes.toSet()
        val loaded = webDavLibraryCache.loadLibrary(allowedModes = activeModes.ifEmpty { null })
        val rebuilt = loaded.library ?: return
        L.i("Reloaded WebDAV library from disk (${rebuilt.songs.size} songs)")
        updateWebDavLibrary(rebuilt)
    }

    override suspend fun reapplyLocalDoujinMeta(album: Album) {
        val impl = album as? AlbumImpl ?: return
        val meta = localDoujinStore.lookup(album) ?: return
        val nameFactory = naming ?: return
        impl.sidecarMetadata = meta
        meta.title
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let { impl.nameOverride = nameFactory.name(it, null) }
        meta.coverUrl
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let { impl.coversOverride = CoverCollection.from(listOf(RemoteCover(it))) }
        val local = localLibrary ?: return
        val (artists, albumArtists) = buildLocalDoujinArtists(nameFactory, local)
        localDoujinArtists = artists
        localDoujinAlbumArtists = albumArtists
        // 重新组合并派发一次，社团页/艺术家页才会立刻多出这一条
        updateWebDavLibrary(webDavLibrary)
    }

    /**
     * 把旧曲库里每张专辑的 DLsite 记录按目录搬到同步重建出的新专辑上，返回搬过去的作品号。
     *
     * 用目录而不是作品号配对：记录有没有、指向哪个作品是 PC 侧决定的事，目录才是扫描结果与 dlsite.json 共同的锚点。返回的集合交给
     * [DoujinMetaLoader.fillLibrary] 当作重取名单， 因为搬过来的记录正是要跟云盘核对的那批。
     */
    private fun carryOverDoujinMeta(fresh: WebDavLibrary, previous: WebDavLibrary?): Set<String> {
        if (previous == null) {
            return emptySet()
        }
        val byRoot =
            previous.albums
                .mapNotNull { album ->
                    val meta = (album as? WebDavAlbum)?.doujinMeta ?: return@mapNotNull null
                    val root = doujinMetaLoader.albumRootUrl(album) ?: return@mapNotNull null
                    root to meta
                }
                .toMap()
        if (byRoot.isEmpty()) {
            return emptySet()
        }
        val carried = mutableSetOf<String>()
        for (album in fresh.albums) {
            val target = album as? WebDavAlbum ?: continue
            if (target.doujinMeta != null) {
                continue
            }
            val root = doujinMetaLoader.albumRootUrl(target) ?: continue
            val meta = byRoot[root] ?: continue
            target.doujinMeta = meta
            carried += meta.productId
        }
        return carried
    }

    /**
     * 曲库定稿后，把封面缓存里不再属于任何一张封面的文件删掉。
     *
     * 回收两类：特典图不再落盘之前攒下的存量，和换封面/删专辑留下的孤儿。
     *
     * 曲库为空时不动手，免得把唯一一份缓存清成空白、反而触发全量重下。
     */
    private fun pruneCoverCache(webDavLibrary: org.oxycblt.auxio.webdav.WebDavLibrary?) {
        val library = webDavLibrary ?: return
        if (library.empty()) return
        val coverUrls = hashSetOf<String>()
        for (song in library.songs) {
            val cover = song.cover
            if (cover is WebDavCover) {
                coverUrls += cover.url
            }
        }
        for (album in library.albums) {
            for (cover in album.covers.covers) {
                if (cover is WebDavCover) {
                    coverUrls += cover.url
                }
            }
        }
        saveScope.launch {
            delay(5_000L)
            runCatching { webDavCoverCache.pruneTo(coverUrls) }
                .onFailure { L.w(it, "Failed to prune WebDAV cover cache") }
        }
    }

    private fun scheduleDebouncedSave() {
        val currentWebDav = webDavLibrary ?: return
        val activeModes = webDavSettings.activeCloudModes.toSet()
        pendingSaveJob?.cancel()
        pendingSaveJob =
            saveScope.launch {
                // 8 秒防抖合并：连续浏览多张专辑触发特典刷新/编辑时合并为单次落盘，避免反复重写数十 MB 缓存
                delay(8_000L)
                webDavLibraryCache.saveLibrary(currentWebDav, replacedModes = activeModes)
            }
    }

    override fun persistWebDavLibrary() {
        scheduleDebouncedSave()
    }

    override suspend fun replaceZipPlaceholderSongs(
        albumUid: Music.UID,
        placeholderUri: String,
        expandedSongs: List<Song>,
        extraMedia: List<org.oxycblt.auxio.detail.extra.ExtraMediaItem>,
    ) {
        val current = webDavLibrary ?: return
        val targetAlbum = current.findAlbum(albumUid) as? WebDavAlbum ?: return
        val placeholderSong =
            targetAlbum.songs.firstOrNull { it.uri.toString() == placeholderUri }
        if (extraMedia.isNotEmpty()) {
            targetAlbum.extraMedia =
                (targetAlbum.extraMedia + extraMedia).distinctBy { it.uri.toString() }
        }
        if (placeholderSong == null || expandedSongs.isEmpty()) {
            if (extraMedia.isNotEmpty()) {
                scheduleDebouncedSave()
            }
            return
        }
        for (song in expandedSongs) {
            if (song is org.oxycblt.auxio.webdav.WebDavSong) {
                song.album = targetAlbum
                if (song.artists.isEmpty()) {
                    song.artists = placeholderSong.artists
                }
                if (song.genres.isEmpty()) {
                    song.genres = placeholderSong.genres
                }
                if (song.cover == null) {
                    song.cover = placeholderSong.cover
                }
            }
        }
        targetAlbum.songs =
            targetAlbum.songs
                .flatMap { s -> if (s.uri.toString() == placeholderUri) expandedSongs else listOf(s) }
                .distinctBy { it.uri.toString() }

        val updateArtistSongs: (Artist) -> Unit = { artist ->
            if (artist is org.oxycblt.auxio.webdav.WebDavArtist &&
                artist.songs.any { it.uri.toString() == placeholderUri }
            ) {
                artist.songs =
                    artist.songs
                        .flatMap { s ->
                            if (s.uri.toString() == placeholderUri) expandedSongs else listOf(s)
                        }
                        .distinctBy { it.uri.toString() }
            }
        }
        current.artists.forEach(updateArtistSongs)
        current.albumArtists.forEach(updateArtistSongs)
        for (genre in current.genres) {
            if (genre is org.oxycblt.auxio.webdav.WebDavGenre &&
                genre.songs.any { it.uri.toString() == placeholderUri }
            ) {
                genre.songs =
                    genre.songs
                        .flatMap { s ->
                            if (s.uri.toString() == placeholderUri) expandedSongs else listOf(s)
                        }
                        .distinctBy { it.uri.toString() }
            }
        }

        val newLibrarySongs =
            current.songs
                .flatMap { s -> if (s.uri.toString() == placeholderUri) expandedSongs else listOf(s) }
                .distinctBy { it.uri.toString() }
        val rebuilt =
            org.oxycblt.auxio.webdav.WebDavLibrary(
                songs = newLibrarySongs,
                albums = current.albums,
                artists = current.artists,
                genres = current.genres,
                playlists = current.playlists,
                albumArtists = current.albumArtists,
            )
        L.i(
            "Persisted %d expanded nested ZIP songs for album %s (replaced %s)",
            expandedSongs.size,
            targetAlbum.name.raw,
            placeholderUri,
        )
        updateWebDavLibrary(rebuilt)
        scheduleDebouncedSave()
    }

    override suspend fun updateSongDuration(song: Song, durationMs: Long) {
        if (song is org.oxycblt.auxio.webdav.WebDavSong) {
            if (song.durationMs == durationMs) return
            L.d(
                "Updating WebDAV song ${song.name.raw} duration from ${song.durationMs} to $durationMs"
            )
            song.durationMs = durationMs
            scheduleDebouncedSave()
        }
    }

    override suspend fun updateSongUrl(song: Song, newUrl: String) {
        if (song is org.oxycblt.auxio.webdav.WebDavSong) {
            val oldUrl = song.uri.toString()
            if (oldUrl == newUrl) return
            L.i("WebDAV: self-healing song URL for ${song.name.raw}: $oldUrl -> $newUrl")
            // 这一步之后全世界都只剩新网址，而缓存里的歌词正文按旧网址记账：对应关系在这儿不交出去，
            // 下一轮写盘就没人能把那段正文搬过来（歌词是人工打轴的产物，丢了只能重做）。
            webDavLibraryCache.noteUrlAlias(oldUrl, newUrl)
            song.uri = android.net.Uri.parse(newUrl)
            scheduleDebouncedSave()
        }
    }

    private fun createCompositeLibrary(
        local: MutableLibrary?,
        remote: org.oxycblt.auxio.webdav.WebDavLibrary?,
    ): MutableLibrary {
        val base = local ?: org.oxycblt.auxio.webdav.EmptyMutableLibrary
        val composite =
            if (remote != null && !remote.empty()) {
                org.oxycblt.auxio.webdav.MergedMutableLibrary(base, remote)
            } else {
                base
            }
        // 本地专辑的社团/声优没有 musikr 实体，靠这一层并进去，社团页与艺术家页才看得到它们
        return DoujinAugmentedLibrary(composite, localDoujinArtists, localDoujinAlbumArtists)
    }

    private fun emitWebDavSyncState(state: WebDavSyncState?) {
        _webDavSyncState.value = state
        webDavSyncNotificationManager.update(state)
    }

    @Synchronized
    override fun onCloudSourcesChanged(
        newlyEnabledMode: org.oxycblt.auxio.settings.RemoteBackendMode?,
        clearedMode: org.oxycblt.auxio.settings.RemoteBackendMode?,
    ) {
        val activeModes = webDavSettings.activeCloudModes.toSet()
        L.i(
            "Cloud sources changed: active=${activeModes.map { it.key }}, newlyEnabled=${newlyEnabledMode?.key}, cleared=${clearedMode?.key}"
        )
        if (activeModes.isEmpty()) {
            webDavSyncJob?.cancel()
            webDavSyncJob = null
            emitWebDavSyncState(null)
        }
        saveScope.launch {
            webDavRestoreJob?.join()
            if (clearedMode != null) {
                webDavLibraryCache.clearCacheForMode(clearedMode)
            }
            if (activeModes.isEmpty()) {
                updateWebDavLibrary(null)
                return@launch
            }
            val loaded = webDavLibraryCache.loadLibrary(allowedModes = activeModes)
            updateWebDavLibrary(loaded.library)
            if (
                newlyEnabledMode != null &&
                    newlyEnabledMode in activeModes &&
                    !webDavLibraryCache.hasCachedLibrary(setOf(newlyEnabledMode))
            ) {
                requestWebDavSync(forceRescan = false, targetMode = newlyEnabledMode)
            }
        }
    }

    @Synchronized
    override fun requestWebDavSync(
        forceRescan: Boolean,
        targetMode: org.oxycblt.auxio.settings.RemoteBackendMode?,
    ) {
        if (webDavSyncJob?.isActive == true) {
            L.w("WebDAV sync is already in progress, ignoring duplicate request")
            return
        }
        L.i("Starting WebDAV sync [forceRescan=$forceRescan, targetMode=${targetMode?.key}]")
        webDavSyncJob =
            webDavSyncScope.launch {
                try {
                    emitWebDavSyncState(
                        WebDavSyncState.Indexing(WebDavSyncProgress.Scanning(0, 0))
                    )
                    val targetModes = targetMode?.let { setOf(it) }
                    val result =
                        webDavSyncer.sync(forceRescan, targetModes = targetModes) { progress ->
                            emitWebDavSyncState(WebDavSyncState.Indexing(progress))
                        }
                    // 等待冷启动恢复任务结束，防止在 restore 窗口内误判旧曲库不存在
                    webDavRestoreJob?.join()

                    val checkModes =
                        targetModes ?: webDavSettings.activeCloudModes.toSet().takeIf { it.isNotEmpty() }
                    val existingLibraryPresent =
                        (webDavLibrary?.songs?.isNotEmpty() == true) ||
                            webDavLibraryCache.hasCachedLibrary(checkModes)
                    val shouldSave =
                        MusicRepository.shouldSaveLibrary(
                            result.library.songs.size,
                            existingLibraryPresent,
                        )

                    if (shouldSave) {
                        // 同步按扫描结果重建专辑对象，而 dlsite.json 不在扫描数据里：不把旧记录带过来，
                        // 一次「更新曲库」就会把所有 DLsite 卡片清空，后台重取再碰上云盘那份文件坏了
                        // （实测有写到一半的 dlsite.json），卡片就永久消失。带过来后卡片全程可渲染，
                        // 新数据仍由下面的重取在取到时替换。
                        val carried = carryOverDoujinMeta(result.library, webDavLibrary)
                        for (album in result.library.albums) {
                            val target = album as? WebDavAlbum ?: continue
                            val firstUrl = target.songs.firstOrNull()?.uri?.toString()
                            val albumMode = org.oxycblt.auxio.settings.RemoteBackendMode.fromUrl(firstUrl)
                            if (
                                albumMode in result.syncedModes &&
                                    target.scannedDoujinUrl == null &&
                                    target.doujinMeta != null &&
                                    target.doujinStamp != null
                            ) {
                                if (localDoujinStore.lookup(target) == null) {
                                    target.doujinMeta = null
                                }
                                target.doujinStamp = null
                            }
                        }
                        val replacedModes =
                            (webDavSettings.activeCloudModes + listOfNotNull(targetMode)).toSet()
                        updateWebDavLibrary(result.library)
                        webDavLibraryCache.saveLibrary(result.library, replacedModes = replacedModes)
                        doujinMetaLoader.fillLibrary(
                            result.library,
                            refreshProductIds = carried,
                            fromSync = true,
                            onSaved = { saveScope.launch { reloadWebDavLibrary() } },
                        )
                        val partialFailureError =
                            if (result.failedModes.isNotEmpty()) {
                                val detail =
                                    result.failedModes.entries.joinToString("; ") { (m, e) ->
                                        "${m.key}: ${e.localizedMessage ?: e.javaClass.simpleName}"
                                    }
                                IllegalStateException("部分云端源同步失败（已保留其余源）: $detail")
                            } else {
                                null
                            }
                        emitWebDavSyncState(
                            WebDavSyncState.Completed(
                                totalSongs = result.library.songs.size,
                                updated = result.updatedCount,
                                unchanged = result.unchangedCount,
                                scanDurationSec = result.scanDurationSec,
                                isTruncated = result.isTruncated,
                                error = partialFailureError,
                            )
                        )
                    } else {
                        L.w(
                            "WebDAV sync result is empty while existing library is present, skipping save to prevent data loss"
                        )
                        emitWebDavSyncState(
                            WebDavSyncState.Completed(
                                totalSongs = webDavLibrary?.songs?.size ?: 0,
                                updated = 0,
                                unchanged = 0,
                                scanDurationSec = result.scanDurationSec,
                                isTruncated = result.isTruncated,
                                error =
                                    IllegalStateException(
                                        context.getString(R.string.msg_webdav_no_audio)
                                    ),
                            )
                        )
                    }
                } catch (e: CancellationException) {
                    L.d("WebDAV sync routine was cancelled")
                    emitWebDavSyncState(null)
                    throw e
                } catch (e: Throwable) {
                    L.e(e, "WebDAV sync failed")
                    emitWebDavSyncState(WebDavSyncState.Completed(error = e))
                }
            }
    }

    @Synchronized
    override fun requestIndex(withCache: Boolean) {
        L.d("Requesting index operation [cache=$withCache]")
        indexingWorker?.requestIndex(withCache)
    }

    override suspend fun index(worker: IndexingWorker, withCache: Boolean) {
        L.d("Begin index [cache=$withCache]")
        try {
            indexImpl(withCache)
        } catch (e: CancellationException) {
            // Got cancelled, propagate upwards to top-level co-routine.
            L.d("Loading routine was cancelled")
            throw e
        } catch (e: Exception) {
            // Music loading process failed due to something we have not handled.
            L.e("Music indexing failed")
            L.e(e.stackTraceToString())
            emitIndexingCompletion(e)
        }
    }

    private suspend fun indexImpl(withCache: Boolean) {
        L.d("Index requested, initializing")
        // Obtain configuration information
        val separators = Separators.from(musicSettings.separators)
        L.d("Separators: $separators")
        val nameFactory =
            if (musicSettings.intelligentSorting) {
                Naming.intelligent()
            } else {
                Naming.simple()
            }
        L.d("Names: $nameFactory")
        naming = nameFactory
        val currentRevision = musicSettings.revision
        val newRevision = currentRevision?.takeIf { withCache } ?: UUID.randomUUID()
        L.d("Revisions: cur=$currentRevision, new=$newRevision")
        val cache = if (withCache) cache else WriteOnlyMutableCache(cache)
        L.d("Cache: $cache")
        val covers = settingCovers.mutate(context, newRevision)
        L.d("Covers: $covers")
        val fs =
            when (musicSettings.locationMode) {
                LocationMode.SAF -> SAF.from(context, musicSettings.safQuery)
                LocationMode.MEDIA_STORE -> MediaStore.from(context, musicSettings.mediaStoreQuery)
            }
        L.d("FS: $fs")
        val storage = Storage(cache, covers, storedPlaylists)
        val interpretation = Interpretation(nameFactory, separators)
        val config = Config(fs, storage, interpretation)
        L.d("Running index...")
        val start = System.currentTimeMillis()
        val result = Musikr.new(context, config).run(::emitIndexingProgress)
        L.d("Index finished in ${System.currentTimeMillis() - start}ms")
        // Music loading completed, update the revision right now so we re-use this work
        // later.
        L.d("Revisioning from $currentRevision -> $newRevision")
        musicSettings.revision = newRevision
        // Deliver the library to the rest of the app
        // This will more or less block until all required item translation and
        // cleanup finishes.
        L.d("Emitting new library")
        // 本地专辑的 DLsite 记录要先贴回实体，这样正式作品名才能进排序/搜索/通知
        applyLocalDoujinMeta(nameFactory, result.library)
        localLibrary = result.library
        webDavRestoreJob?.join()
        val composite = createCompositeLibrary(localLibrary, webDavLibrary)
        emitLibrary(composite)
        // Clean up old data that is now impossible for the app to be using.
        L.d("Cleanup")
        result.cleanup()
        // Finish up loading.
        L.d("Indexing complete")
        emitIndexingCompletion(null)
    }

    /**
     * 把本地专辑的 DLsite 记录贴回实体：正式作品名进排序/搜索/媒体通知，封面换成 DLsite 的图。
     *
     * 只写 [AlbumImpl] 上不进 hashCode 的覆盖字段，uid 与 PreAlbum 保持原样，所以歌单、 播放历史、评分的关联都不会断。记录同时挂到
     * `sidecarMetadata`，DoujinAggregator 直接读它，不必每次绑界面都回查索引。
     */
    private fun applyLocalDoujinMeta(naming: Naming, library: Library) {
        for (album in library.albums) {
            val impl = album as? AlbumImpl ?: continue
            val meta = localDoujinStore.lookup(album) ?: continue
            impl.sidecarMetadata = meta
            val title = meta.title.trim()
            if (title.isNotEmpty()) {
                impl.nameOverride = naming.name(title, null)
            }
            val coverUrl = meta.coverUrl.trim()
            if (coverUrl.isNotEmpty()) {
                impl.coversOverride = CoverCollection.from(listOf(RemoteCover(coverUrl)))
            }
        }
        val (artists, albumArtists) = buildLocalDoujinArtists(naming, library)
        localDoujinArtists = artists
        localDoujinAlbumArtists = albumArtists
    }

    /**
     * 按文件夹里的 DLsite 记录合成社团与声优实体。
     *
     * uid 用和 WebDAV 建库完全相同的规则（`artist:circle_<归一化社团名>` / `artist:<声优名>`）， 这样同一个社团/声优在云端与本地各有一条时，会被
     * [DoujinAugmentedLibrary] 合并成同一页， 而不是在「社团」页出现两个同名格子。
     */
    private fun buildLocalDoujinArtists(
        naming: Naming,
        library: Library,
    ): Pair<List<Artist>, List<Artist>> {
        val circles = LinkedHashMap<String, Pair<String, MutableList<Album>>>()
        val cvs = LinkedHashMap<String, MutableList<Album>>()
        for (album in library.albums) {
            val meta = localDoujinStore.lookup(album) ?: continue
            val circleName = meta.effectiveCircle
            if (circleName.isNotEmpty()) {
                val key = normalizeCircleKey(circleName)
                val entry = circles.getOrPut(key) { circleName to mutableListOf() }
                entry.second.add(album)
            }
            for (raw in meta.cv) {
                for (cvName in ArtistSplitter.splitAndNormalize(raw)) {
                    if (cvName.isNotBlank()) {
                        cvs.getOrPut(cvName) { mutableListOf() }.add(album)
                    }
                }
            }
        }
        val albumArtists =
            circles.map { (key, entry) ->
                val (circleName, albums) = entry
                WebDavArtist(
                    uid = createMusicUid('r', "artist:circle_$key"),
                    name = naming.name(circleName, null),
                    songs = albums.flatMap { it.songs }.distinctBy { it.uid },
                    explicitAlbums = albums,
                )
            }
        val artists =
            cvs.map { (cvName, albums) ->
                WebDavArtist(
                    uid = createMusicUid('r', "artist:$cvName"),
                    name = naming.name(cvName, null),
                    songs = albums.flatMap { it.songs }.distinctBy { it.uid },
                    explicitAlbums = albums,
                )
            }
        return artists to albumArtists
    }

    private suspend fun emitIndexingProgress(progress: IndexingProgress) {
        yield()
        synchronized(this) {
            currentIndexingState = IndexingState.Indexing(progress)
            for (listener in indexingListeners) {
                listener.onIndexingStateChanged()
            }
        }
    }

    private suspend fun emitLibrary(
        newLibrary: MutableLibrary,
        forceEmit: Boolean = false,
    ) {
        val emitStart = System.currentTimeMillis()
        val deviceLibraryChanged: Boolean
        val userLibraryChanged: Boolean
        // We want to make sure that all reads and writes are synchronized due to the sheer
        // amount of consumers of MusicRepository.
        synchronized(this) {
            // It's possible that this reload might have changed nothing, so make sure that
            // hasn't happened before dispatching a change to all consumers.

            // This is an old compat shim back when device library and user library were different
            // thinks. For the sake of avoiding drastic changes, it sticks around.
            // TODO: Remove this once you start work on kindred.
            deviceLibraryChanged =
                forceEmit ||
                    this.library?.songs != newLibrary.songs ||
                    this.library?.albums != newLibrary.albums ||
                    this.library?.artists != newLibrary.artists ||
                    this.library?.genres != newLibrary.genres
            userLibraryChanged = this.library?.playlists != newLibrary.playlists
            if (!deviceLibraryChanged && !userLibraryChanged) {
                val emitDuration = System.currentTimeMillis() - emitStart
                L.d("emitLibrary took ${emitDuration}ms (no changes, skipping update)")
                L.d("Library has not changed, skipping update")
                return
            }

            this.library = newLibrary
        }

        // Consumers expect their updates to be on the main thread (notably PlaybackService),
        // so switch to it.
        withContext(Dispatchers.Main) {
            dispatchLibraryChange(deviceLibraryChanged, userLibraryChanged)
        }
        val emitDuration = System.currentTimeMillis() - emitStart
        L.d("emitLibrary took ${emitDuration}ms")
    }

    private suspend fun emitIndexingCompletion(error: Exception?) {
        yield()
        synchronized(this) {
            previousCompletedState = IndexingState.Completed(error)
            currentIndexingState = null
            L.d("Dispatching completion state [error=$error]")
            for (listener in indexingListeners) {
                listener.onIndexingStateChanged()
            }
        }
    }

    @Synchronized
    private fun dispatchLibraryChange(device: Boolean, user: Boolean) {
        val changes = MusicRepository.Changes(device, user)
        L.d("Dispatching library change [changes=$changes]")
        for (listener in updateListeners) {
            listener.onMusicChanges(changes)
        }
    }
}
