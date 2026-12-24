/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricRepository.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import android.content.Context
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.lyrics.ai.LocalSubtitleStore
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleSplitter
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavLibraryCache
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.browse.BrowseEntry
import org.oxycblt.auxio.webdav.browse.WebDavBrowser
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Item
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkItem
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbEntry
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.musikr.Song
import timber.log.Timber as L

@Singleton
class LyricRepository
internal constructor(
    private val webDavSettings: WebDavSettings,
    private val webDavLibraryCache: WebDavLibraryCache,
    private val playbackSettings: PlaybackSettings,
    private val cloud139Client: Cloud139Client,
    private val diskCache: LyricDiskCache?,
    private val localSubtitleStore: LocalSubtitleStore? = null,
    private val smbClient: SmbClient = SmbClient(webDavSettings, registerAsGlobal = false),
    private val quarkClient: QuarkClient = QuarkClient(webDavSettings, registerAsGlobal = false),
) : PlaybackSettings.Listener {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        webDavSettings: WebDavSettings,
        webDavLibraryCache: WebDavLibraryCache,
        playbackSettings: PlaybackSettings,
        cloud139Client: Cloud139Client,
        localSubtitleStore: LocalSubtitleStore,
        smbClient: SmbClient,
        quarkClient: QuarkClient,
    ) : this(
        webDavSettings = webDavSettings,
        webDavLibraryCache = webDavLibraryCache,
        playbackSettings = playbackSettings,
        cloud139Client = cloud139Client,
        diskCache = LyricDiskCache(File(context.filesDir, LYRICS_CACHE_DIR_NAME)),
        localSubtitleStore = localSubtitleStore,
        smbClient = smbClient,
        quarkClient = quarkClient,
    )

    private val client =
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

    private data class CachedDir<T>(val entries: T, val fetchedAtMs: Long)

    private data class FetchOutcome(val tracks: List<LyricTrack>, val succeeded: Boolean)

    private data class RemoteBytesResult(val bytes: ByteArray?, val networkError: Boolean)

    // 内存缓存：Key 为 Song 的 uid 字符串，最大缓存 100 首歌曲的多轨歌词包
    private val bundleCache = LruCache<String, LyricBundle>(100)
    private val inFlightFetches = ConcurrentHashMap<String, CompletableDeferred<LyricBundle>>()
    private val cloud139DirCache = LruCache<String, CachedDir<List<Cloud139Item>>>(32)
    private val webDavDirCache = LruCache<String, CachedDir<List<BrowseEntry>>>(32)
    private val propfindUnsupportedDirs = ConcurrentHashMap.newKeySet<String>()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _currentLyricBundle = MutableStateFlow(LyricBundle())
    val currentLyricBundle: StateFlow<LyricBundle> = _currentLyricBundle.asStateFlow()

    private val _displayMode = MutableStateFlow(playbackSettings.lyricDisplayMode)
    val displayMode: StateFlow<LyricDisplayMode> = _displayMode.asStateFlow()

    private val _selectedTrackId = MutableStateFlow<String?>(null)
    val selectedTrackId: StateFlow<String?> = _selectedTrackId.asStateFlow()

    private val _resolvedLyric =
        MutableStateFlow(ResolvedLyric(Lyric(), playbackSettings.lyricDisplayMode, null, null, null))
    val resolvedLyric: StateFlow<ResolvedLyric> = _resolvedLyric.asStateFlow()

    private val _currentLyric = MutableStateFlow<Lyric?>(null)
    val currentLyric: StateFlow<Lyric?> = _currentLyric.asStateFlow()

    private val _currentLyricLine = MutableStateFlow<LyricLine?>(null)
    val currentLyricLine: StateFlow<LyricLine?> = _currentLyricLine.asStateFlow()

    private val _nextLyricLine = MutableStateFlow<LyricLine?>(null)
    val nextLyricLine: StateFlow<LyricLine?> = _nextLyricLine.asStateFlow()

    init {
        playbackSettings.registerListener(this)
    }

    override fun onLyricDisplayModeChanged() {
        val nextMode = playbackSettings.lyricDisplayMode
        if (_displayMode.value != nextMode) {
            _displayMode.value = nextMode
            _selectedTrackId.value = null
            recomputeActiveLyric()
        }
    }

    fun updateCurrentLyric(lyric: Lyric?) {
        _currentLyric.value = lyric
    }

    fun beginLoading() {
        _isLoading.value = true
        _currentLyricBundle.value = LyricBundle()
        _selectedTrackId.value = null
        _resolvedLyric.value = ResolvedLyric(Lyric(), _displayMode.value, null, null, null)
        _currentLyric.value = null
        _currentLyricLine.value = null
        _nextLyricLine.value = null
    }

    fun setCurrentBundle(bundle: LyricBundle) {
        _currentLyricBundle.value = bundle
        _selectedTrackId.value = null
        recomputeActiveLyric()
        _isLoading.value = false
    }

    fun clearCurrentLyric() {
        _isLoading.value = false
        _currentLyricBundle.value = LyricBundle()
        _selectedTrackId.value = null
        _resolvedLyric.value = ResolvedLyric(Lyric(), _displayMode.value, null, null, null)
        _currentLyric.value = null
        _currentLyricLine.value = null
        _nextLyricLine.value = null
    }

    fun getCachedBundle(song: Song): LyricBundle? = bundleCache.get(song.uid.toString())

    fun invalidateSong(song: Song) {
        bundleCache.remove(song.uid.toString())
    }

    /** 清空单曲内存缓存并重新加载；若 [updateCurrent] 为 true，则立即刷新当前展示的歌词状态。 */
    suspend fun reloadSong(song: Song, updateCurrent: Boolean = true): LyricBundle {
        bundleCache.remove(song.uid.toString())
        val bundle = getLyricBundle(song)
        if (updateCurrent) {
            setCurrentBundle(bundle)
        }
        return bundle
    }

    fun clearMemoryCache() {
        bundleCache.evictAll()
    }

    /** 读取单曲时间轴偏移量（毫秒，正值延后、负值提前）。 */
    fun getSongOffsetMs(song: Song): Long = localSubtitleStore?.getOffsetMs(song) ?: 0L

    /** 更新单曲时间轴偏移量（无损持久化在 App 私有字幕库），并立即刷新当前歌词。 */
    suspend fun setSongOffsetMs(song: Song, offsetMs: Long, updateCurrent: Boolean = true): Long {
        val clamped = offsetMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
        localSubtitleStore?.setOffsetMs(song, clamped)
        reloadSong(song, updateCurrent = updateCurrent)
        return clamped
    }

    data class ResplitOutcome(
        val originalLines: Int,
        val resultLines: Int,
        val changed: Boolean,
    )

    /**
     * 对当前曲目字幕执行纯本地 0 Token 长句重切分，并将结果保存到 App 私有字幕库（不改原文件/云端文件）。
     */
    suspend fun resplitSongSubtitles(
        song: Song,
        maxChars: Int = 26,
        updateCurrent: Boolean = true,
    ): ResplitOutcome =
        withContext(Dispatchers.IO) {
            val store = localSubtitleStore ?: return@withContext ResplitOutcome(0, 0, false)
            // 先拿带偏移的 bundle，再用逆偏移还原出原始时间轴，避免把 offsetMs 烘焙进切分文件造成二次叠加
            val offsetMs = store.getOffsetMs(song)
            val bundle = getLyricBundle(song)
            if (bundle.isEmpty) return@withContext ResplitOutcome(0, 0, false)

            val rawBundle =
                if (offsetMs != 0L) applyOffsetToBundle(bundle, -offsetMs) else bundle
            val (primary, secondary) = rawBundle.pairPrimaryAndSecondary()
            val meta = store.getMeta(song)

            var origTotal = 0
            var resTotal = 0
            var anyChanged = false

            if (primary != null) {
                val res = SubtitleSplitter.splitLyricToSrt(primary.lyric, maxChars = maxChars)
                origTotal += res.originalCount
                resTotal += res.resultCount
                if (res.changed) {
                    anyChanged = true
                    val kind =
                        meta?.sourceKind?.takeIf { it.isNotBlank() }
                            ?: LocalSubtitleStore.SOURCE_KIND_SPLIT
                    store.saveSource(
                        song = song,
                        ext = "srt",
                        content = res.srtText,
                        sourceKind = kind,
                        sourceLang = primary.language.code,
                    )
                }
            }

            if (secondary != null) {
                val res = SubtitleSplitter.splitLyricToSrt(secondary.lyric, maxChars = maxChars)
                origTotal += res.originalCount
                resTotal += res.resultCount
                if (res.changed) {
                    anyChanged = true
                    store.saveTranslation(
                        song = song,
                        srtContent = res.srtText,
                        model = meta?.translationModel.orEmpty(),
                    )
                }
            }

            if (anyChanged) {
                reloadSong(song, updateCurrent = updateCurrent)
            }
            ResplitOutcome(origTotal, resTotal, anyChanged)
        }

    private fun applyOffsetToBundle(bundle: LyricBundle, offsetMs: Long): LyricBundle {
        if (offsetMs == 0L || bundle.isEmpty) return bundle
        return LyricBundle(
            bundle.tracks.map { track ->
                track.copy(lyric = SubtitleSplitter.applyOffset(track.lyric, offsetMs))
            }
        )
    }

    /**
     * 为 AI 翻译准备原文轨道：
     * - 优先使用 App 私有库中已有的原文底稿；
     * - 否则加载当前歌曲字幕，选出主原文轨；若是云端曲目，将其落地保存到 App 私有字幕库（原云端只读不改）。
     */
    suspend fun prepareSourceTrackForTranslation(song: Song): LyricTrack? =
        withContext(Dispatchers.IO) {
            val store = localSubtitleStore
            val localTracks = store?.readTracks(song).orEmpty()
            localTracks.firstOrNull { it.id == LocalSubtitleStore.TRACK_ID_SOURCE }?.let {
                return@withContext it
            }

            val offsetMs = store?.getOffsetMs(song) ?: 0L
            val bundle = getLyricBundle(song)
            if (bundle.isEmpty) return@withContext null
            val rawBundle =
                if (offsetMs != 0L) applyOffsetToBundle(bundle, -offsetMs) else bundle
            val nonAiTracks =
                rawBundle.tracks.filter { it.id != LocalSubtitleStore.TRACK_ID_TRANSLATION }
            val candidate =
                LyricBundle(nonAiTracks).pairPrimaryAndSecondary().first
                    ?: nonAiTracks.firstOrNull()
                    ?: return@withContext null

            val uriString = song.uri.toString()
            val rootUri =
                org.oxycblt.auxio.webdav.zip.ZipUrl.extractRootArchiveUrl(uriString) ?: uriString
            val isRemote =
                Cloud139Url.isCloud139Url(rootUri) ||
                    QuarkUrl.isQuarkUrl(rootUri) ||
                    SmbUrl.isSmbUrl(rootUri) ||
                    rootUri.startsWith("http://", ignoreCase = true) ||
                    rootUri.startsWith("https://", ignoreCase = true)
            if (isRemote && store != null && store.readSourceRaw(song) == null) {
                val srtText = lyricToSrtText(candidate.lyric)
                if (srtText.isNotBlank()) {
                    store.saveSource(
                        song = song,
                        ext = "srt",
                        content = srtText,
                        sourceKind = LocalSubtitleStore.SOURCE_KIND_CLOUD_COPY,
                        sourceLang = candidate.language.code,
                    )
                }
            }
            candidate
        }

    suspend fun prefetchLyricBundle(song: Song) {
        runCatching { getLyricBundle(song) }
            .onFailure { L.w(it, "Failed to prefetch lyrics for ${song.name.raw}") }
    }

    fun setDisplayMode(mode: LyricDisplayMode) {
        if (playbackSettings.lyricDisplayMode != mode) {
            playbackSettings.lyricDisplayMode = mode
        }
        _displayMode.value = mode
        _selectedTrackId.value = null
        recomputeActiveLyric()
    }

    fun selectSingleTrack(trackId: String) {
        val bundle = _currentLyricBundle.value
        val (primary, secondary) = bundle.pairPrimaryAndSecondary()
        when (trackId) {
            primary?.id -> setDisplayMode(LyricDisplayMode.ORIGINAL_ONLY)
            secondary?.id -> setDisplayMode(LyricDisplayMode.TRANSLATION_ONLY)
            else -> {
                _selectedTrackId.value = trackId
                recomputeActiveLyric()
            }
        }
    }

    private fun recomputeActiveLyric() {
        val bundle = _currentLyricBundle.value
        if (bundle.isEmpty) {
            _resolvedLyric.value = ResolvedLyric(Lyric(), _displayMode.value, null, null, null)
            _currentLyric.value = Lyric()
            return
        }
        val resolved = bundle.resolve(_displayMode.value, _selectedTrackId.value)
        _resolvedLyric.value = resolved
        _currentLyric.value = resolved.lyric
    }

    fun updateCurrentLine(current: LyricLine?, next: LyricLine? = null) {
        _currentLyricLine.value = current
        _nextLyricLine.value = next
    }

    suspend fun getLyric(song: Song): Lyric =
        getLyricBundle(song).resolve(_displayMode.value, _selectedTrackId.value).lyric

    suspend fun getLyricBundle(song: Song): LyricBundle =
        withContext(Dispatchers.IO) {
            val cacheKey = song.uid.toString()
            bundleCache.get(cacheKey)?.let {
                return@withContext it
            }

            inFlightFetches[cacheKey]?.let { existing ->
                return@withContext existing.await()
            }

            val deferred = CompletableDeferred<LyricBundle>()
            val raced = inFlightFetches.putIfAbsent(cacheKey, deferred)
            if (raced != null) {
                return@withContext raced.await()
            }

            try {
                val uriString = song.uri.toString()
                val isCloud139 = Cloud139Url.isCloud139Url(uriString)
                val isQuark = QuarkUrl.isQuarkUrl(uriString)
                val isSmb = SmbUrl.isSmbUrl(uriString)
                val isZip = org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(uriString)
                val isNetwork =
                    !isCloud139 &&
                        !isQuark &&
                        !isSmb &&
                        !isZip &&
                        (uriString.startsWith("http://", ignoreCase = true) ||
                            uriString.startsWith("https://", ignoreCase = true))

                // App 私有持久化字幕库（通义听悟 SRT / 云端落盘原文 / AI 译文）优先读取
                val offsetMs = localSubtitleStore?.getOffsetMs(song) ?: 0L
                val privateTracks = localSubtitleStore?.readTracks(song).orEmpty()
                val hasPrivateSource =
                    privateTracks.any { it.id == LocalSubtitleStore.TRACK_ID_SOURCE }
                val hasPrivateTranslation =
                    privateTracks.any { it.id == LocalSubtitleStore.TRACK_ID_TRANSLATION }
                if (hasPrivateSource && hasPrivateTranslation) {
                    val merged =
                        applyOffsetToBundle(LyricBundle(deduplicateTracks(privateTracks)), offsetMs)
                    bundleCache.put(cacheKey, merged)
                    deferred.complete(merged)
                    return@withContext merged
                }

                // 远端曲目优先命中本地磁盘缓存（<5ms）
                if (isCloud139 || isQuark || isSmb || isNetwork) {
                    diskCache?.read(uriString)?.let { cached ->
                        val rawMerged =
                            if (privateTracks.isEmpty()) {
                                cached
                            } else {
                                LyricBundle(deduplicateTracks(privateTracks + cached.tracks))
                            }
                        val merged = applyOffsetToBundle(rawMerged, offsetMs)
                        bundleCache.put(cacheKey, merged)
                        deferred.complete(merged)
                        return@withContext merged
                    }
                }

                val tracks = mutableListOf<LyricTrack>()
                var fetchSucceeded = true

                // 策略 0：移动云盘直连多轨同名字幕
                if (isCloud139) {
                    val outcome = fetchCloud139SidecarLyrics(uriString, song.name.raw)
                    tracks.addAll(outcome.tracks)
                    fetchSucceeded = outcome.succeeded
                }

                // 策略 0.1：ZIP 压缩包内同目录/跨目录同名字幕（.vtt/.lrc/.srt）
                if (isZip) {
                    val outcome = fetchZipSidecarLyrics(uriString, song.name.raw)
                    tracks.addAll(outcome.tracks)
                    fetchSucceeded = outcome.succeeded
                }

                // 策略 0.25：夸克网盘直连同目录多轨同名字幕
                if (isQuark) {
                    val outcome = fetchQuarkSidecarLyrics(uriString, song.name.raw)
                    tracks.addAll(outcome.tracks)
                    fetchSucceeded = outcome.succeeded
                }

                // 策略 0.5：局域网 SMB / NAS 同目录多轨同名字幕
                if (isSmb) {
                    val outcome = fetchSmbSidecarLyrics(uriString, song.name.raw)
                    tracks.addAll(outcome.tracks)
                    fetchSucceeded = outcome.succeeded
                }

                // 策略 1：WebDAV / HTTP 同目录多轨字幕（优先 PROPFIND 列目录，失败回退逐后缀探测）
                if (isNetwork) {
                    val outcome = fetchNetworkSidecarLyrics(uriString, song.name.raw)
                    tracks.addAll(outcome.tracks)
                    fetchSucceeded = outcome.succeeded
                }

                // 策略 2：本地同目录多轨字幕文件
                if (!isNetwork && !isCloud139 && !isQuark && !isSmb && !isZip && song.uri.scheme == "file") {
                    tracks.addAll(fetchLocalSidecarLyrics(song.uri.path, song.name.raw))
                }

                // 策略 3：内嵌歌词回退
                if (tracks.isEmpty()) {
                    val embeddedLyrics =
                        (song as? WebDavSong)?.let { webDavLibraryCache.readLyrics(it) }
                    if (!embeddedLyrics.isNullOrBlank()) {
                        val parsed = LrcParser.parse(embeddedLyrics)
                        if (parsed.isNotEmpty) {
                            val lang =
                                LyricLanguageDetector.detect(LyricLanguage.UNKNOWN, parsed.lines)
                            tracks.add(
                                LyricTrack(
                                    id = "embedded",
                                    fileName = null,
                                    ext = "lrc",
                                    language = lang,
                                    lyric = parsed,
                                )
                            )
                            L.d(
                                "Loaded embedded lyrics for ${song.name.raw} (${parsed.lines.size} lines)"
                            )
                        }
                    }
                }

                val remoteOrLocalDeduplicated = deduplicateTracks(tracks)
                if (remoteOrLocalDeduplicated.isNotEmpty() && (isCloud139 || isQuark || isSmb || isNetwork)) {
                    diskCache?.write(uriString, LyricBundle(remoteOrLocalDeduplicated))
                }
                val combined = deduplicateTracks(privateTracks + remoteOrLocalDeduplicated)
                val bundle = applyOffsetToBundle(LyricBundle(combined), offsetMs)
                if (bundle.isNotEmpty) {
                    bundleCache.put(cacheKey, bundle)
                } else if (fetchSucceeded) {
                    // 仅在确认拉取成功且确实无歌词时写入本次会话内存缓存；网络失败不污染缓存
                    bundleCache.put(cacheKey, bundle)
                }
                deferred.complete(bundle)
                bundle
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
                throw t
            } finally {
                inFlightFetches.remove(cacheKey, deferred)
            }
        }

    private val smbDirCache = LruCache<String, CachedDir<List<SmbEntry>>>(64)
    private val quarkDirCache = LruCache<String, CachedDir<List<QuarkItem>>>(32)

    private suspend fun fetchQuarkSidecarLyrics(
        virtualUri: String,
        songName: String?,
    ): FetchOutcome {
        val relPath = QuarkUrl.extractRelativePath(virtualUri).trim('/')
        if (relPath.isEmpty()) return FetchOutcome(emptyList(), succeeded = true)
        val audioFileName = relPath.substringAfterLast('/')
        val relDir = relPath.substringBeforeLast('/', "")
        val rootPrefix = webDavSettings.quarkRootPath.trim().trim('/')
        val fullDir =
            listOf(rootPrefix, relDir)
                .filter { it.isNotEmpty() }
                .joinToString("/")
                .let { if (it.isEmpty()) "/" else "/$it" }

        val now = System.currentTimeMillis()
        val cached = quarkDirCache.get(fullDir)
        val entries =
            if (cached != null && now - cached.fetchedAtMs <= DIR_CACHE_TTL_MS) {
                cached.entries
            } else {
                val loaded =
                    try {
                        val folderId = quarkClient.resolvePathToFolderId(fullDir)
                        quarkClient.listAllEntries(folderId)
                    } catch (e: Exception) {
                        L.w(e, "Failed to list Quark directory for lyrics: $fullDir")
                        null
                    }
                if (loaded != null) {
                    quarkDirCache.put(fullDir, CachedDir(loaded, now))
                }
                loaded ?: return FetchOutcome(emptyList(), succeeded = false)
            }

        val entryByLowerName =
            entries
                .asSequence()
                .filter { !it.isFolder }
                .associateBy { it.name.lowercase(Locale.ROOT) }
        val matchedFiles =
            matchSidecarLyricFiles(audioFileName, entries.filter { !it.isFolder }.map { it.name })
        if (matchedFiles.isEmpty()) return FetchOutcome(emptyList(), succeeded = true)

        var anyDownloadError = false
        val headers = quarkClient.buildDownloadHeaders()
        val tracks = coroutineScope {
            matchedFiles
                .map { matched ->
                    async(Dispatchers.IO) {
                        val item =
                            entryByLowerName[matched.fileName.lowercase(Locale.ROOT)]
                                ?: return@async null
                        val downloadUrl =
                            runCatching { quarkClient.getDownloadUrl(item.fid) }
                                .onFailure { anyDownloadError = true }
                                .getOrNull() ?: return@async null
                        val result = fetchRemoteBytes(downloadUrl, auth = null, extraHeaders = headers)
                        if (result.networkError) {
                            anyDownloadError = true
                        }
                        val bytes = result.bytes ?: return@async null
                        buildTrack(matched.fileName, matched.ext, matched.languageHint, bytes, songName, "Quark")
                    }
                }
                .awaitAll()
                .filterNotNull()
        }
        return FetchOutcome(tracks, succeeded = tracks.isNotEmpty() || !anyDownloadError)
    }

    private suspend fun fetchSmbSidecarLyrics(
        virtualUri: String,
        songName: String?,
    ): FetchOutcome {
        val share = SmbUrl.extractShare(virtualUri) ?: return FetchOutcome(emptyList(), succeeded = true)
        val relPath = SmbUrl.extractRelativePath(virtualUri).trim('/')
        if (relPath.isEmpty()) return FetchOutcome(emptyList(), succeeded = true)
        val fileName = relPath.substringAfterLast('/')
        val relDir = relPath.substringBeforeLast('/', "")
        val cacheKey = "$share|$relDir"
        val now = System.currentTimeMillis()
        val cached = smbDirCache.get(cacheKey)
        val entries =
            if (cached != null && now - cached.fetchedAtMs < DIR_CACHE_TTL_MS) {
                cached.entries
            } else {
                val loaded =
                    try {
                        smbClient.listDirectory(relDir, smbClient.currentConfig(share))
                    } catch (e: Throwable) {
                        L.w(e, "Failed to list SMB directory for lyrics: $share/$relDir")
                        return FetchOutcome(emptyList(), succeeded = false)
                    }
                smbDirCache.put(cacheKey, CachedDir(loaded, now))
                loaded
            }

        val fileEntries = entries.filter { !it.isFolder }
        val matchedFiles = matchSidecarLyricFiles(fileName, fileEntries.map { it.name })
        if (matchedFiles.isEmpty()) return FetchOutcome(emptyList(), succeeded = true)

        var anyError = false
        val tracks = coroutineScope {
            matchedFiles
                .map { matched ->
                    async(Dispatchers.IO) {
                        val itemRelPath =
                            if (relDir.isEmpty()) matched.fileName else "$relDir/${matched.fileName}"
                        val bytes =
                            runCatching {
                                    smbClient.readAllBytes(share, itemRelPath, 2 * 1024 * 1024)
                                }
                                .onFailure { anyError = true }
                                .getOrNull() ?: return@async null
                        buildTrack(
                            matched.fileName,
                            matched.ext,
                            matched.languageHint,
                            bytes,
                            songName,
                            "SMB",
                        )
                    }
                }
                .awaitAll()
                .filterNotNull()
        }
        return FetchOutcome(tracks, succeeded = tracks.isNotEmpty() || !anyError)
    }

    private suspend fun fetchCloud139SidecarLyrics(
        virtualUri: String,
        songName: String?,
    ): FetchOutcome {
        val relPath = Cloud139Url.extractRelativePath(virtualUri).trim('/')
        if (relPath.isEmpty()) return FetchOutcome(emptyList(), succeeded = true)
        val fileName = relPath.substringAfterLast('/')
        val relDir = relPath.substringBeforeLast('/', "")
        val rootPrefix = webDavSettings.cloud139RootPath.trim().trim('/')
        val fullDir =
            listOf(rootPrefix, relDir).filter { it.isNotEmpty() }.joinToString("/").let {
                if (it.isEmpty()) "/" else "/$it"
            }

        val now = System.currentTimeMillis()
        val cached = cloud139DirCache.get(fullDir)
        val entries =
            if (cached != null && now - cached.fetchedAtMs < DIR_CACHE_TTL_MS) {
                cached.entries
            } else {
                val loaded =
                    try {
                        val folderId = cloud139Client.resolvePathToFolderId(fullDir)
                        try {
                            cloud139Client.listAllEntries(folderId)
                        } catch (e: Throwable) {
                            // 缓存的 folderId 可能因云端目录重命名/重建而失效，清除路径缓存后强制重解析重试一次
                            cloud139Client.invalidateFolderPath(fullDir)
                            val refreshedId =
                                cloud139Client.resolvePathToFolderId(fullDir, forceRefresh = true)
                            cloud139Client.listAllEntries(refreshedId)
                        }
                    } catch (e: Throwable) {
                        L.w(e, "Failed to list Cloud139 directory for lyrics: $fullDir")
                        return FetchOutcome(emptyList(), succeeded = false)
                    }
                cloud139DirCache.put(fullDir, CachedDir(loaded, now))
                loaded
            }

        val fileEntries = entries.filter { !it.isFolder }
        val entryByLowerName = fileEntries.associateBy { it.name.lowercase(Locale.ROOT) }
        val matchedFiles =
            matchSidecarLyricFiles(fileName, fileEntries.map { it.name })
        if (matchedFiles.isEmpty()) return FetchOutcome(emptyList(), succeeded = true)

        var anyDownloadError = false
        val tracks = coroutineScope {
            matchedFiles
                .map { matched ->
                    async(Dispatchers.IO) {
                        val item = entryByLowerName[matched.fileName.lowercase(Locale.ROOT)]
                            ?: return@async null
                        val downloadUrl =
                            runCatching { cloud139Client.getDownloadUrl(item.fileId) }
                                .onFailure { anyDownloadError = true }
                                .getOrNull() ?: return@async null
                        val result = fetchRemoteBytes(downloadUrl, auth = null)
                        if (result.networkError) {
                            anyDownloadError = true
                        }
                        val bytes = result.bytes ?: return@async null
                        buildTrack(matched.fileName, matched.ext, matched.languageHint, bytes, songName, "Cloud139")
                    }
                }
                .awaitAll()
                .filterNotNull()
        }
        return FetchOutcome(tracks, succeeded = tracks.isNotEmpty() || !anyDownloadError)
    }

    private suspend fun fetchNetworkSidecarLyrics(
        uriString: String,
        songName: String?,
    ): FetchOutcome {
        val auth = resolveAuthHeader()
        val httpUrl = uriString.toHttpUrlOrNull()
        if (httpUrl != null && httpUrl.encodedPathSegments.isNotEmpty()) {
            val encodedSegments = httpUrl.encodedPathSegments
            val rawLastSeg = encodedSegments.last()
            val decodedAudioName =
                runCatching { URLDecoder.decode(rawLastSeg, "UTF-8") }.getOrDefault(rawLastSeg)
            val parentSegments = encodedSegments.dropLast(1)
            val parentDirUrl =
                httpUrl
                    .newBuilder()
                    .encodedPath("/" + parentSegments.joinToString("/") + if (parentSegments.isEmpty()) "" else "/")
                    .query(null)
                    .fragment(null)
                    .build()
                    .toString()

            if (!propfindUnsupportedDirs.contains(parentDirUrl)) {
                val now = System.currentTimeMillis()
                val cached = webDavDirCache.get(parentDirUrl)
                val entries =
                    if (cached != null && now - cached.fetchedAtMs < DIR_CACHE_TTL_MS) {
                        cached.entries
                    } else {
                        val listResult = runCatching { WebDavBrowser.list(parentDirUrl, auth, client) }
                        val listed = listResult.getOrNull()
                        if (listed != null) {
                            webDavDirCache.put(parentDirUrl, CachedDir(listed, now))
                            listed
                        } else {
                            val err = listResult.exceptionOrNull()
                            val msg = err?.message
                            if (err is IllegalStateException && (msg == "HTTP 405" || msg == "HTTP 501")) {
                                propfindUnsupportedDirs.add(parentDirUrl)
                            }
                            null
                        }
                    }

                if (entries != null) {
                    val fileEntries = entries.filter { !it.isDirectory }
                    val entryByLowerName = fileEntries.associateBy { it.name.lowercase(Locale.ROOT) }
                    val matchedFiles =
                        matchSidecarLyricFiles(decodedAudioName, fileEntries.map { it.name })
                    if (matchedFiles.isEmpty()) return FetchOutcome(emptyList(), succeeded = true)

                    var anyDownloadError = false
                    val tracks = coroutineScope {
                        matchedFiles
                            .map { matched ->
                                async(Dispatchers.IO) {
                                    val entry =
                                        entryByLowerName[matched.fileName.lowercase(Locale.ROOT)]
                                            ?: return@async null
                                    val result = fetchRemoteBytes(entry.url, auth)
                                    if (result.networkError) {
                                        anyDownloadError = true
                                    }
                                    val bytes = result.bytes ?: return@async null
                                    buildTrack(
                                        matched.fileName,
                                        matched.ext,
                                        matched.languageHint,
                                        bytes,
                                        songName,
                                        "WebDAV",
                                    )
                                }
                            }
                            .awaitAll()
                            .filterNotNull()
                    }
                    return FetchOutcome(tracks, succeeded = tracks.isNotEmpty() || !anyDownloadError)
                }
            }
        }

        // 回退：无法列目录（普通 HTTP 直链或服务器禁用 PROPFIND）时探测候选后缀，收集所有不同扩展名
        val foundByExt = LinkedHashMap<String, LyricTrack>()
        var hadNetworkError = false
        for ((url, ext) in deriveLyricCandidates(uriString)) {
            if (foundByExt.containsKey(ext)) continue
            val result = fetchRemoteBytes(url, auth)
            if (result.networkError) {
                hadNetworkError = true
            }
            val bytes = result.bytes ?: continue
            val fileName = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull()
                ?: url.substringAfterLast('/')
            val track =
                buildTrack(fileName, ext, LyricLanguage.UNKNOWN, bytes, songName, "Remote")
            if (track != null) {
                foundByExt[ext] = track
            }
        }
        val tracks = foundByExt.values.toList()
        return FetchOutcome(tracks, succeeded = tracks.isNotEmpty() || !hadNetworkError)
    }

    private fun fetchLocalSidecarLyrics(path: String?, songName: String?): List<LyricTrack> {
        if (path == null) return emptyList()
        val audioFile = java.io.File(path)
        val parent = audioFile.parentFile ?: return emptyList()
        val dirFiles = parent.listFiles()?.filter { it.isFile } ?: return emptyList()
        val fileByLowerName = dirFiles.associateBy { it.name.lowercase(Locale.ROOT) }
        val matchedFiles = matchSidecarLyricFiles(audioFile.name, dirFiles.map { it.name })
        if (matchedFiles.isEmpty()) return emptyList()

        val tracks = mutableListOf<LyricTrack>()
        for (matched in matchedFiles) {
            val lyricFile = fileByLowerName[matched.fileName.lowercase(Locale.ROOT)] ?: continue
            try {
                val bytes = lyricFile.readBytes()
                val track =
                    buildTrack(
                        matched.fileName,
                        matched.ext,
                        matched.languageHint,
                        bytes,
                        songName,
                        "Local",
                    )
                if (track != null) tracks.add(track)
            } catch (e: Exception) {
                L.w(e, "Failed to read local lyric: ${lyricFile.path}")
            }
        }
        return tracks
    }

    private fun fetchRemoteBytes(
        url: String,
        auth: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): RemoteBytesResult {
        val req =
            Request.Builder()
                .url(url)
                .apply {
                    if (auth != null) header("Authorization", auth)
                    for ((k, v) in extraHeaders) header(k, v)
                }
                .build()
        return try {
            client.newCall(req).execute().use { resp ->
                when {
                    resp.isSuccessful -> RemoteBytesResult(resp.body?.bytes(), networkError = false)
                    resp.code == 404 || resp.code == 410 ->
                        RemoteBytesResult(null, networkError = false)
                    else -> RemoteBytesResult(null, networkError = true)
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to fetch remote lyric from $url")
            RemoteBytesResult(null, networkError = true)
        }
    }

    private fun buildTrack(
        fileName: String?,
        ext: String,
        languageHint: LyricLanguage,
        bytes: ByteArray,
        songName: String?,
        sourceTag: String,
    ): LyricTrack? {
        if (bytes.isEmpty()) return null
        val body = decodeLyricBytes(bytes, languageHint)
        if (body.isBlank()) return null
        val parsed = parseLyricBody(body, ext)
        if (parsed.isEmpty) return null
        val detectedLang = LyricLanguageDetector.detect(languageHint, parsed.lines)
        val id = fileName?.lowercase(Locale.ROOT) ?: "$sourceTag:$ext:${detectedLang.code}"
        L.d(
            "Loaded $sourceTag .$ext [$detectedLang] for $songName from $fileName (${parsed.lines.size} lines)"
        )
        return LyricTrack(
            id = id,
            fileName = fileName,
            ext = ext,
            language = detectedLang,
            lyric = parsed,
        )
    }

    private fun deduplicateTracks(tracks: List<LyricTrack>): List<LyricTrack> {
        if (tracks.size <= 1) return tracks
        val seenSignatures = HashSet<String>()
        val result = ArrayList<LyricTrack>(tracks.size)
        for (track in tracks) {
            val sig =
                track.lyric.lines
                    .take(10)
                    .joinToString("|") { "${it.timeMs}:${it.text.trim()}" } +
                    "#${track.lyric.lines.size}"
            if (seenSignatures.add(sig)) {
                result.add(track)
            }
        }
        return result
    }

    private fun resolveAuthHeader(): String? {
        val u = webDavSettings.username
        val p = webDavSettings.password
        return if (u.isNotBlank() || p.isNotBlank()) {
            Credentials.basic(u, p)
        } else null
    }

    /**
     * Fetches `.vtt` / `.lrc` / `.srt` sidecar subtitles from inside a ZIP archive.
     * Matches same-directory files first, then falls back to any subfolder (e.g. `字幕/` or `vtt/`).
     */
    private fun fetchZipSidecarLyrics(zipUri: String, songName: String?): FetchOutcome {
        val archiveUrl =
            org.oxycblt.auxio.webdav.zip.ZipUrl.extractArchiveUrl(zipUri)
                ?: return FetchOutcome(emptyList(), succeeded = true)
        val entryPath =
            org.oxycblt.auxio.webdav.zip.ZipUrl.extractEntryPath(zipUri)
                ?: return FetchOutcome(emptyList(), succeeded = true)
        val reader =
            org.oxycblt.auxio.webdav.zip.RemoteZipReader.instance
                ?: return FetchOutcome(emptyList(), succeeded = false)
        return try {
            val index = reader.loadIndex(archiveUrl)
            val audioName = entryPath.substringAfterLast('/')
            val audioParent = entryPath.substringBeforeLast('/', "")
            val audioStem = audioName.substringBeforeLast('.').lowercase(Locale.ROOT)
            val songStem = songName?.substringBeforeLast('.')?.lowercase(Locale.ROOT)
            val subtitleExts = setOf("vtt", "lrc", "srt")

            fun isMatch(entry: org.oxycblt.auxio.webdav.zip.ZipEntryMeta): Boolean {
                if (entry.isDirectory) return false
                val ext = entry.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext !in subtitleExts) return false
                val stem = entry.fileName.substringBeforeLast('.').lowercase(Locale.ROOT)
                return stem == audioStem ||
                    stem.startsWith("$audioStem.") ||
                    stem.startsWith("${audioStem}_") ||
                    (songStem != null && (stem == songStem || stem.startsWith("$songStem.")))
            }

            val sameDirMatches = index.entries.filter { it.parentDir == audioParent && isMatch(it) }
            val candidates =
                sameDirMatches.ifEmpty { index.entries.filter { isMatch(it) } }.take(6)

            val out = mutableListOf<LyricTrack>()
            for (cand in candidates) {
                val bytes =
                    runCatching {
                            reader.readEntryBytes(archiveUrl, cand, maxBytes = 2L * 1024L * 1024L)
                        }
                        .getOrNull() ?: continue
                val ext = cand.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val track =
                    buildTrack(
                        fileName = cand.fileName,
                        ext = ext,
                        languageHint = LyricLanguage.UNKNOWN,
                        bytes = bytes,
                        songName = songName,
                        sourceTag = "zip",
                    )
                if (track != null) out += track
            }
            FetchOutcome(tracks = out, succeeded = true)
        } catch (e: Exception) {
            L.w(e, "Failed to read sidecar subtitles inside ZIP: $entryPath")
            FetchOutcome(emptyList(), succeeded = false)
        }
    }

    private companion object {
        const val DIR_CACHE_TTL_MS = 120_000L
        const val LYRICS_CACHE_DIR_NAME = "lyrics_cache"
        const val MAX_OFFSET_MS = 60_000L
    }
}

// 候选顺序：复合后缀全名（Track1.wav.lrc/.vtt/.srt/.txt）→ 去后缀同名（Track1.lrc/…）。
// 只改写最后一个路径段；必须走 encodedPathSegments + encodedPath，解码后再编码会把 %25/%20 二次编码
internal fun deriveLyricCandidates(uriString: String): List<Pair<String, String>> {
    val httpUrl =
        uriString.toHttpUrlOrNull()
            ?: return lyricCandidateNames(uriString.substringAfterLast('/')).map { (name, ext) ->
                uriString.substringBeforeLast('/', "") + "/" + name to ext
            }
    val encodedSegments = httpUrl.encodedPathSegments
    if (encodedSegments.isEmpty()) return emptyList()
    val lastSeg = encodedSegments.last()
    val dotIdx = lastSeg.lastIndexOf('.')
    val stem = if (dotIdx > 0) lastSeg.substring(0, dotIdx) else lastSeg
    val prefix = encodedSegments.dropLast(1)
    val candidates = mutableListOf<Pair<String, String>>()
    if (dotIdx > 0) {
        for (ext in LYRIC_EXTS) candidates.add("$lastSeg.$ext" to ext)
    }
    for (ext in LYRIC_EXTS) candidates.add("$stem.$ext" to ext)
    return candidates
        .distinctBy { it.first }
        .map { (name, ext) ->
            httpUrl
                .newBuilder()
                .encodedPath("/" + (prefix + name).joinToString("/"))
                .build()
                .toString() to ext
        }
}

internal val LYRIC_EXTS = listOf("lrc", "vtt", "srt", "txt")

internal fun lyricCandidateNames(audioFileName: String): List<Pair<String, String>> {
    val dotIdx = audioFileName.lastIndexOf('.')
    val stem = if (dotIdx > 0) audioFileName.substring(0, dotIdx) else audioFileName
    val candidates = mutableListOf<Pair<String, String>>()
    if (dotIdx > 0) {
        for (ext in LYRIC_EXTS) candidates.add("$audioFileName.$ext" to ext)
    }
    for (ext in LYRIC_EXTS) candidates.add("$stem.$ext" to ext)
    return candidates.distinctBy { it.first }
}
