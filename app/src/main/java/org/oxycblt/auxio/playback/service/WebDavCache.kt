/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavCache.kt is part of Auxio.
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
import android.os.StatFs
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber as L

private const val CACHE_DIR_NAME = "media3_cache"

/**
 * Which album deliberately asked for these bytes. Stored in the span ledger, so a download and the
 * listening residue behind the same URL are told apart without a second bookkeeping file.
 */
private val DOWNLOAD_OWNER_KEY = ContentMetadata.KEY_CUSTOM_PREFIX + "auxio_download_owner"

/**
 * The byte cache that WebDAV playback writes into, and that manual downloads will later reuse.
 *
 * Deliberately created lazily and never evicted on its own: [SimpleCache]'s constructor lists the
 * cache directory and opens the span ledger, which must not happen while Hilt builds this singleton
 * on the main thread — the playback holder is constructed from a fragment field initializer. And an
 * [androidx.media3.datasource.cache.CacheEvictor] would silently drop spans of albums the user
 * explicitly downloaded once the directory grew, which contradicts "downloads happen only when
 * asked". Space is reclaimed through the explicit entries instead.
 */
@Singleton
@OptIn(UnstableApi::class)
class WebDavCache @Inject constructor(@ApplicationContext private val context: Context) {

    @Volatile private var cache: SimpleCache? = null

    private var initFailed = false

    /**
     * The directory holding the span files. Falls back to internal storage when there is no app
     * external directory.
     */
    val dir: File by lazy {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        File(base, CACHE_DIR_NAME).apply {
            if (!exists() && !mkdirs()) {
                L.w("Cannot create WebDAV cache directory at %s", absolutePath)
            }
        }
    }

    /**
     * The SQLite ledger behind both the span index and the download index. Shared on purpose: two
     * [StandaloneDatabaseProvider] instances would open two helpers on the same database file.
     */
    val databaseProvider: DatabaseProvider by lazy { StandaloneDatabaseProvider(context) }

    /**
     * The shared cache, or null when it could not be opened. Callers must keep working without it:
     * a missing cache costs bytes on the network, whereas crashing costs the user their playback.
     *
     * [SimpleCache] defers its directory scan and ledger load to [SimpleCache.checkInitialization],
     * which the read path does *not* trigger. Run it here so that a non-null [cacheIfOpen] answer
     * really means "the span index is loaded and metadata reads are cheap map lookups".
     */
    fun cacheOrNull(): Cache? {
        cache?.let {
            return it
        }
        if (initFailed) return null
        synchronized(this) {
            cache?.let {
                return it
            }
            val created =
                runCatching {
                        SimpleCache(dir, NoOpCacheEvictor(), databaseProvider).apply {
                            checkInitialization()
                        }
                    }
                    .onFailure {
                        initFailed = true
                        L.e(it, "Failed to open WebDAV byte cache at %s", dir.absolutePath)
                    }
                    .getOrNull()
            cache = created
            if (created != null) {
                L.i(
                    "WebDAV byte cache opened at %s (%d bytes cached)",
                    dir.absolutePath,
                    created.cacheSpace,
                )
            }
            return created
        }
    }

    /**
     * The cache, but only if something already opened it. Use this from UI code: [cacheOrNull]
     * would run the directory scan and the ledger load on whatever thread asked, and a menu opening
     * is the wrong place to pay for it.
     */
    fun cacheIfOpen(): Cache? = if (initFailed) null else cache

    /**
     * Wrap [upstream] so that every WebDAV read is served from, and written into, [cacheOrNull].
     * Returns [upstream] unchanged when the cache is unavailable.
     */
    fun dataSourceFactory(upstream: DataSource.Factory): DataSource.Factory =
        cacheDataSourceFactory(
            upstream,
            CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
        ) ?: upstream

    /**
     * A disk-only read path for when the Wi-Fi-only gate is closed. No upstream factory is set, so
     * [CacheDataSource] falls back to [androidx.media3.datasource.PlaceholderDataSource] on any
     * cache miss and its open() throws: an un-downloaded track can never reach the network over
     * mobile data, while a fully downloaded one still plays from the span files. Returns null when
     * the cache is unavailable; the caller must then refuse remote reads too rather than fall
     * through upstream.
     */
    fun readOnlyDataSourceFactory(): DataSource.Factory? {
        val cache = cacheOrNull() ?: return null
        return CacheDataSource.Factory()
            .setCache(cache)
            .setCacheKeyFactory(CACHE_KEY_FACTORY)
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
    }

    /**
     * A [CacheDataSource.Factory] over [upstream] with [flags], or null when the cache is
     * unavailable. Downloads need this concrete type
     * ([androidx.media3.exoplayer.offline.DefaultDownloaderFactory] takes it directly) and
     * different flags than playback: a downloader must not block on the cache it is busy filling.
     */
    fun cacheDataSourceFactory(upstream: DataSource.Factory, flags: Int): CacheDataSource.Factory? {
        val cache = cacheOrNull() ?: return null
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory(CACHE_KEY_FACTORY)
            .setFlags(flags)
            .setEventListener(
                object : CacheDataSource.EventListener {
                    override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytes: Long) = Unit

                    // Playback continues straight from the network; the bytes it re-fetches are the
                    // visible cost, so this has to leave a trace rather than degrade quietly.
                    override fun onCacheIgnored(reason: Int) {
                        L.w("WebDAV byte cache bypassed (reason=%d)", reason)
                    }
                }
            )
    }

    /**
     * Record that the bytes behind [keys] belong to a deliberate download of the album [owner].
     * Returns how many keys actually got tagged; a smaller-than-expected count means the cache
     * failed to open or the ledger rejected the write.
     */
    fun markDownloaded(keys: Collection<String>, owner: String): Int {
        val cache = cacheOrNull() ?: return 0
        var tagged = 0
        for (key in keys) {
            val result = runCatching {
                cache.applyContentMetadataMutations(
                    key,
                    ContentMetadataMutations().set(DOWNLOAD_OWNER_KEY, owner),
                )
            }
            if (result.isSuccess) {
                tagged++
            } else {
                L.e(result.exceptionOrNull(), "Failed to tag WebDAV download for %s", key)
            }
        }
        return tagged
    }

    /** Undo [markDownloaded] for [keys]. */
    fun clearDownloaded(keys: Collection<String>) {
        val cache = cacheOrNull() ?: return
        for (key in keys) {
            runCatching {
                    cache.applyContentMetadataMutations(
                        key,
                        ContentMetadataMutations().remove(DOWNLOAD_OWNER_KEY),
                    )
                }
                .onFailure { L.e(it, "Failed to untag WebDAV download for %s", key) }
        }
    }

    /**
     * True when [key]'s bytes were asked for by a download, rather than merely listened to. Answers
     * false while the cache is still closed; whatever opens it will make the real answer available
     * a moment later.
     */
    fun isDownloaded(key: String): Boolean {
        val cache = cacheIfOpen() ?: return false
        return runCatching {
                // The null default needs an explicit type: ContentMetadata.get() is overloaded for
                // both String and ByteArray payloads.
                cache.getContentMetadata(key).get(DOWNLOAD_OWNER_KEY, null as String?) != null
            }
            .onFailure { L.e(it, "Failed to read WebDAV download tag for %s", key) }
            .getOrDefault(false)
    }

    /**
     * Every key that carries a download tag, read straight from the ledger. Opens the cache, so
     * this belongs off the main thread; [isDownloaded] then answers from memory.
     *
     * Returns null when the cache could not be opened, which is not the same as an empty answer:
     * callers must not report "nothing was downloaded" based on a failed read.
     */
    fun downloadedKeys(): Set<String>? {
        val cache = cacheOrNull() ?: return null
        val keys = runCatching { cache.keys }.getOrNull() ?: return null
        val tagged = HashSet<String>(keys.size)
        for (key in keys) {
            if (isDownloaded(key)) tagged += key
        }
        return tagged
    }

    /** How many of [key]'s bytes are physically present. Zero while the cache is closed. */
    fun cachedBytes(key: String): Long {
        val cache = cacheIfOpen() ?: return 0L
        return runCatching { cache.getCachedSpans(key).sumOf { span -> span.length } }
            .onFailure { L.e(it, "Failed to measure WebDAV cache bytes for %s", key) }
            .getOrDefault(0L)
    }

    /**
     * Real free space on the volume holding the cache, not a quota. Zero when it cannot be read.
     */
    fun freeBytes(): Long =
        runCatching { StatFs(dir.absolutePath).availableBytes }
            .onFailure { L.w(it, "Failed to stat WebDAV cache volume") }
            .getOrDefault(0L)

    /** Total bytes physically in the cache (downloads plus listening residue). Opens the cache. */
    fun cachedSpace(): Long = cacheOrNull()?.cacheSpace ?: 0L

    /**
     * Keys whose bytes were merely listened to, i.e. carry no download tag. These are the only
     * bytes [removeResources] may reclaim as residue; tagged downloads are never residue. Opens the
     * cache, so call off the main thread. Null when the cache could not be opened.
     */
    fun untaggedKeys(): Set<String>? {
        val cache = cacheOrNull() ?: return null
        val keys = runCatching { cache.keys }.getOrNull() ?: return null
        val tagged = downloadedKeys() ?: return null
        return keys - tagged
    }

    /** Delete the spans behind [keys], returning the bytes freed. Skips keys with no bytes. */
    fun removeResources(keys: Collection<String>): Long {
        val cache = cacheOrNull() ?: return 0L
        var freed = 0L
        for (key in keys) {
            val bytes = cachedBytes(key)
            runCatching { cache.removeResource(key) }
                .onSuccess { freed += bytes }
                .onFailure { L.e(it, "Failed to remove WebDAV cache resource %s", key) }
        }
        return freed
    }

    /**
     * Last-resort recovery for a cache that will not open at all (corrupt ledger / span files).
     * Only safe while no [SimpleCache] instance is live: an open cache holds the ledger and span
     * handles, so deleting under it would corrupt a working cache. When [cacheOrNull] already
     * failed there is no live instance, so the directory can be wiped and reopened fresh.
     */
    fun tryRebuild(): Boolean {
        synchronized(this) {
            if (cache != null) return false
            runCatching { dir.deleteRecursively() }
                .onFailure {
                    L.e(it, "Failed to wipe WebDAV cache directory for rebuild")
                    return false
                }
            initFailed = false
            val reopened = cacheOrNull() != null
            L.i("WebDAV cache rebuild %s", if (reopened) "succeeded" else "failed")
            return reopened
        }
    }

    companion object {
        /**
         * Prefer an explicit key when the caller supplied one (downloads do), so that
         * [androidx.media3.exoplayer.offline.DownloadRequest.customCacheKey] is respected; fall
         * back to the URL for playback, which never sets one.
         */
        private val CACHE_KEY_FACTORY = CacheKeyFactory { dataSpec ->
            dataSpec.key ?: canonicalCacheKey(dataSpec.uri.toString())
        }
    }
}

/**
 * The cache key for a media URL.
 *
 * Returned unchanged in the ordinary case on purpose: AList paths arrive percent-encoded, and some
 * of them carry a literal `%` as `%25`. Re-encoding through an HTTP parser could collapse two
 * distinct resources onto one key, which would serve the wrong bytes. Only credentials are removed,
 * so that a `user:pass@host` URL typed into the WebDAV settings neither lands in the span ledger
 * nor invalidates the whole cache when the password changes.
 */
internal fun canonicalCacheKey(rawUrl: String): String =
    rawUrl.replaceFirst(CREDENTIALS_IN_AUTHORITY, "$1")

private val CREDENTIALS_IN_AUTHORITY = Regex("^(https?://)[^/@]+@", RegexOption.IGNORE_CASE)
