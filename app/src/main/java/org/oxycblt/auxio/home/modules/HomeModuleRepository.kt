/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleRepository.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.modules

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.PlaybackHistoryManager
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.stats.ListenStatsReader
import org.oxycblt.auxio.stats.TrackPlayStats
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import timber.log.Timber as L

/** The per-module state the UI renders. */
enum class HomeModuleState {
    LOADING,
    CONTENT,
    EMPTY,
    ERROR,
}

/** Where a module's "More" button leads. */
sealed interface HomeModuleMoreAction {
    data object None : HomeModuleMoreAction

    data object AlbumsTab : HomeModuleMoreAction

    data class Results(val type: HomeModuleType, val value: String, val title: String) :
        HomeModuleMoreAction
}

/** Everything a module needs to know, shared by all providers in one recompute. */
data class HomeModuleSnapshot(
    val albums: List<Album>,
    val library: Library?,
    val recentSongUids: List<Music.UID>,
    val ratings: Map<String, Float>,
    val daySeed: Long,
    val albumsTabAvailable: Boolean,
    /** Lifetime play counts, read at most once per recompute and only if a provider asks. */
    val trackPlays: Lazy<Map<String, TrackPlayStats>>,
    val workCollections: List<org.oxycblt.auxio.collection.WorkCollection> = emptyList(),
)

/** Input and output of one module provider. A null [limit] returns every matching album. */
interface HomeModuleProvider {
    val type: HomeModuleType

    fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int? = config.maxItems,
    ): List<Album>
}

private fun List<Album>.limited(limit: Int?) = limit?.let(::take) ?: this

/** Today's picks: a date-seeded shuffle, so the list is stable within one day. */
object DailyModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.DAILY

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> = snapshot.albums.shuffled(Random(snapshot.daySeed)).limited(limit)
}

/** Newest albums, ranked by the newest track inside each album. */
object RecentAddedModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.RECENT_ADDED

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> =
        snapshot.albums
            .sortedByDescending { album -> album.songs.maxOfOrNull { it.addedMs } ?: album.addedMs }
            .limited(limit)
}

/**
 * Albums reverse-mapped from the recent song history. No history means an empty module; it must
 * never pretend to be "recently added" content.
 */
object RecentListenedModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.RECENT_LISTENED

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val library = snapshot.library ?: return emptyList()
        return snapshot.recentSongUids
            .mapNotNull { uid -> library.findSong(uid)?.album }
            .distinctBy { it.uid }
            .limited(limit)
    }
}

/** Rated albums, highest score first. Unrated albums never enter this module. */
object TopRatedModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.TOP_RATED

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> =
        snapshot.albums
            .filter { (snapshot.ratings[ReviewKeys.album(it)] ?: 0f) > 0f }
            .sortedByDescending { snapshot.ratings[ReviewKeys.album(it)] ?: 0f }
            .limited(limit)
}

/** Albums with no play records at all, newest first. */
object UnplayedModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.UNPLAYED

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val plays = snapshot.trackPlays.value
        return snapshot.albums
            .filter { album -> album.songs.none { (plays[it.uid.toString()]?.plays ?: 0) > 0 } }
            .sortedByDescending { album -> album.songs.maxOfOrNull { it.addedMs } ?: album.addedMs }
            .limited(limit)
    }
}

/** Albums from one bound circle. */
object CircleModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.CIRCLE

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val bound = config.params.value
        if (bound.isBlank()) return emptyList()
        return snapshot.albums
            .filter { DoujinAggregator.circleOf(it) == bound }
            .sortedByDescending { album -> album.songs.maxOfOrNull { it.addedMs } ?: album.addedMs }
            .limited(limit)
    }
}

/** Albums crediting one bound CV. */
object CvModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.CV

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val bound = config.params.value
        if (bound.isBlank()) return emptyList()
        return snapshot.albums
            .filter { bound in DoujinAggregator.cvsOf(it) }
            .sortedByDescending { album -> album.songs.maxOfOrNull { it.addedMs } ?: album.addedMs }
            .limited(limit)
    }
}

/** Albums belonging to one bound series, ordered in series reading order. */
object SeriesModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.SERIES

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val bound = config.params.value
        if (bound.isBlank()) return emptyList()
        val boundKey = SeriesResolver.seriesKey(bound)
        val index = SeriesResolver.resolveIndex(snapshot.albums)
        val matched =
            snapshot.albums.filter { album ->
                val resolved = index.seriesOf(album)
                val metaName = DoujinAggregator.metaOf(album)?.effectiveSeriesName.orEmpty()
                resolved?.name == bound ||
                    (boundKey.isNotEmpty() &&
                        resolved != null &&
                        SeriesResolver.seriesKey(resolved.name) == boundKey) ||
                    metaName == bound
            }
        return matched
            .sortedWith(
                compareBy<Album> { album ->
                        val meta = DoujinAggregator.metaOf(album)
                        val title = meta?.title?.ifBlank { null } ?: album.name.toString()
                        val jpDate =
                            index.japaneseReleaseDateOf(album).orEmpty().ifBlank {
                                meta?.releaseDate.orEmpty()
                            }
                        SeriesResolver.seriesOrderKey(title, jpDate)
                    }
                    .thenBy { index.japaneseReleaseDateOf(it).orEmpty().ifBlank { "9999" } }
            )
            .limited(limit)
    }
}

/** Albums tagged with one bound genre. */
object GenreModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.GENRE

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val bound = config.params.value.trim()
        if (bound.isBlank()) return emptyList()
        val library = snapshot.library ?: return emptyList()
        val matchingGenre =
            library.genres.firstOrNull { genre ->
                val raw = genre.name.toString()
                raw.equals(bound, ignoreCase = true) ||
                    (genre.name is org.oxycblt.musikr.tag.Name.Known &&
                        (genre.name as org.oxycblt.musikr.tag.Name.Known)
                            .raw
                            .equals(bound, ignoreCase = true))
            }
        val albumUids = matchingGenre?.songs?.map { it.album.uid }?.toSet()
        return snapshot.albums
            .filter { album ->
                if (albumUids != null) {
                    album.uid in albumUids
                } else {
                    album.songs.any { song ->
                        song.genres.any { g ->
                            g.name is org.oxycblt.musikr.tag.Name.Known &&
                                (g.name as org.oxycblt.musikr.tag.Name.Known)
                                    .raw
                                    .equals(bound, ignoreCase = true)
                        }
                    }
                }
            }
            .sortedByDescending { album -> album.songs.maxOfOrNull { it.addedMs } ?: album.addedMs }
            .limited(limit)
    }
}

/** Albums queued in the built-in "Listen Later" list. */
object ListenLaterModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.LISTEN_LATER

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val ids =
            snapshot.workCollections
                .firstOrNull { it.id == org.oxycblt.auxio.collection.WorkCollectionStore.ID_LISTEN_LATER }
                ?.albumIds
                .orEmpty()
        if (ids.isEmpty()) return emptyList()
        val byUid = snapshot.albums.associateBy { it.uid.toString() }
        return ids.mapNotNull { byUid[it] }.limited(limit)
    }
}

/** Albums inside one user-created Work Collection. */
object CollectionModuleProvider : HomeModuleProvider {
    override val type = HomeModuleType.COLLECTION

    override fun load(
        config: HomeModuleConfig,
        snapshot: HomeModuleSnapshot,
        limit: Int?,
    ): List<Album> {
        val bound = config.params.value.trim()
        if (bound.isBlank()) return emptyList()
        val col =
            snapshot.workCollections.firstOrNull {
                it.id == bound || it.name.equals(bound, ignoreCase = true)
            } ?: return emptyList()
        val byUid = snapshot.albums.associateBy { it.uid.toString() }
        return col.albumIds.mapNotNull { byUid[it] }.limited(limit)
    }
}

object HomeModuleRegistry {
    private val providers =
        HomeModuleType.entries.associateWith { type ->
            when (type) {
                HomeModuleType.DAILY -> DailyModuleProvider
                HomeModuleType.RECENT_ADDED -> RecentAddedModuleProvider
                HomeModuleType.RECENT_LISTENED -> RecentListenedModuleProvider
                HomeModuleType.TOP_RATED -> TopRatedModuleProvider
                HomeModuleType.UNPLAYED -> UnplayedModuleProvider
                HomeModuleType.CIRCLE -> CircleModuleProvider
                HomeModuleType.CV -> CvModuleProvider
                HomeModuleType.SERIES -> SeriesModuleProvider
                HomeModuleType.GENRE -> GenreModuleProvider
                HomeModuleType.LISTEN_LATER -> ListenLaterModuleProvider
                HomeModuleType.COLLECTION -> CollectionModuleProvider
            }
        }

    fun providerOf(type: HomeModuleType): HomeModuleProvider? = providers[type]
}

/**
 * The immutable render model for one module. [ratings] is part of the model so that a rating change
 * is a real DiffUtil content change instead of relying on a bind-time peek.
 */
data class HomeModuleUiModel(
    val id: String,
    val title: String,
    val type: HomeModuleType,
    val state: HomeModuleState,
    val albums: List<Album> = emptyList(),
    val ratings: Map<String, Float> = emptyMap(),
    val moreAction: HomeModuleMoreAction = HomeModuleMoreAction.None,
    val presentation: ModulePresentation = ModulePresentation.CAROUSEL,
    val error: String? = null,
)

/** An unlimited album query and the ratings captured in the same snapshot. */
data class HomeModuleResults(val albums: List<Album>, val ratings: Map<String, Float>)

/**
 * Runs module providers off the main thread. A failure in one module is isolated: the rest of the
 * page still renders and the failed module gets a retry state.
 */
@Singleton
class HomeModuleRepository
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val musicRepository: MusicRepository,
    private val listSettings: ListSettings,
    private val reviewStore: ReviewStore,
    private val listenStatsReader: ListenStatsReader,
    private val privacyStore: org.oxycblt.auxio.privacy.PrivacyStore,
    private val workCollectionStore: org.oxycblt.auxio.collection.WorkCollectionStore,
) {
    suspend fun load(layout: HomeLayout, albumsTabAvailable: Boolean): List<HomeModuleUiModel> =
        withContext(Dispatchers.IO) {
            val snapshot = snapshot(albumsTabAvailable)
            layout.modules.filter { it.visible }.map { loadOne(it, snapshot) }
        }

    /** Loads every album matched by a P0.2 module, independently of any module instance. */
    suspend fun loadResults(type: HomeModuleType, value: String): HomeModuleResults =
        withContext(Dispatchers.IO) {
            require(type in RESULTS_TYPES) { "Module type $type has no results page" }
            val config =
                HomeModuleConfig(id = "results", type = type, params = HomeModuleParams(value))
            val snapshot = snapshot(albumsTabAvailable = false)
            val provider = checkNotNull(HomeModuleRegistry.providerOf(type))
            HomeModuleResults(
                albums = provider.load(config, snapshot, limit = null),
                ratings = snapshot.ratings,
            )
        }

    private fun snapshot(albumsTabAvailable: Boolean): HomeModuleSnapshot {
        // Read the live library directly: HomeViewModel's album StateFlow starts empty and is
        // only pushed on a repository change, which would leave a cold start with no modules.
        val library = musicRepository.library
        val albums =
            library
                ?.let { listSettings.albumSort.albums(it.albums) }
                .orEmpty()
                .filterNot { privacyStore.isAlbumHidden(it) }
        val ratings =
            if (reviewStore.loadState.value) {
                reviewStore.reviews.value.mapValues { it.value.effectiveRating }
            } else {
                emptyMap()
            }
        return HomeModuleSnapshot(
            albums = albums,
            library = library,
            recentSongUids = PlaybackHistoryManager.getRecentSongUids(context),
            ratings = ratings,
            daySeed = localDaySeed(),
            albumsTabAvailable = albumsTabAvailable,
            trackPlays = lazy(LazyThreadSafetyMode.NONE) { listenStatsReader.readTrackPlays() },
            workCollections = workCollectionStore.collections.value,
        )
    }

    /** Live library values for the parameterized module editors, sorted for stable display. */
    suspend fun availableValues(type: HomeModuleType): List<String> =
        withContext(Dispatchers.IO) {
            if (!type.isParameterized) return@withContext emptyList()
            val library = musicRepository.library ?: return@withContext emptyList()
            if (type == HomeModuleType.SERIES) {
                return@withContext SeriesResolver.resolveIndex(library.albums)
                    .groups
                    .map { it.name }
                    .distinct()
            }
            if (type == HomeModuleType.GENRE) {
                return@withContext library.genres
                    .mapNotNull { (it.name as? org.oxycblt.musikr.tag.Name.Known)?.raw }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sorted()
            }
            if (type == HomeModuleType.COLLECTION) {
                return@withContext workCollectionStore.collections.value
                    .filterNot { it.isSystem }
                    .map { it.name }
                    .distinct()
            }
            library.albums
                .flatMap { album ->
                    when (type) {
                        HomeModuleType.CIRCLE ->
                            DoujinAggregator.circleOf(album)?.let { listOf(it) }.orEmpty()
                        HomeModuleType.CV -> DoujinAggregator.cvsOf(album)
                        else -> emptyList()
                    }
                }
                .distinct()
                .sorted()
        }

    private fun loadOne(config: HomeModuleConfig, snapshot: HomeModuleSnapshot): HomeModuleUiModel {
        val title =
            config.titleOverride
                ?: config.params.value
                    .takeIf { it.isNotBlank() }
                    .takeIf { config.type.isParameterized }
                ?: defaultTitle(config.type)
        val provider = HomeModuleRegistry.providerOf(config.type)
        if (provider == null) {
            return HomeModuleUiModel(
                id = config.id,
                title = title,
                type = config.type,
                state = HomeModuleState.ERROR,
                ratings = snapshot.ratings,
                presentation = config.presentation,
                error = context.getString(R.string.lbl_module_error),
            )
        }
        val albums =
            runCatching { provider.load(config, snapshot) }
                .onFailure { L.w(it, "Failed to load home module ${config.id}") }
                .getOrNull()
                ?: return HomeModuleUiModel(
                    id = config.id,
                    title = title,
                    type = config.type,
                    state = HomeModuleState.ERROR,
                    ratings = snapshot.ratings,
                    presentation = config.presentation,
                    error = context.getString(R.string.lbl_module_error),
                )
        return HomeModuleUiModel(
            id = config.id,
            title = title,
            type = config.type,
            state = if (albums.isEmpty()) HomeModuleState.EMPTY else HomeModuleState.CONTENT,
            albums = albums,
            ratings = snapshot.ratings,
            moreAction =
                moreActionFor(
                    config,
                    title,
                    snapshot.albumsTabAvailable,
                    hasContent = albums.isNotEmpty(),
                ),
            presentation = config.presentation,
        )
    }

    private fun defaultTitle(type: HomeModuleType) =
        context.getString(
            when (type) {
                HomeModuleType.DAILY -> R.string.lbl_daily_recommend
                HomeModuleType.RECENT_ADDED -> R.string.lbl_recently_added
                HomeModuleType.RECENT_LISTENED -> R.string.lbl_recently_played
                HomeModuleType.TOP_RATED -> R.string.lbl_top_rated
                HomeModuleType.UNPLAYED -> R.string.lbl_unplayed
                HomeModuleType.CIRCLE -> R.string.lbl_circle_module
                HomeModuleType.CV -> R.string.lbl_cv_module
                HomeModuleType.SERIES -> R.string.lbl_series_module
                HomeModuleType.GENRE -> R.string.lbl_genre_module
                HomeModuleType.LISTEN_LATER -> R.string.lbl_listen_later
                HomeModuleType.COLLECTION -> R.string.lbl_work_collections
            }
        )

    private fun localDaySeed(): Long {
        val calendar = Calendar.getInstance()
        return calendar.get(Calendar.YEAR).toLong() * 10000L +
            (calendar.get(Calendar.MONTH) + 1).toLong() * 100L +
            calendar.get(Calendar.DAY_OF_MONTH).toLong()
    }
}

internal fun moreActionFor(
    config: HomeModuleConfig,
    title: String,
    albumsTabAvailable: Boolean,
    hasContent: Boolean,
): HomeModuleMoreAction =
    when {
        !hasContent -> HomeModuleMoreAction.None
        config.type in P0_1_TYPES && albumsTabAvailable -> HomeModuleMoreAction.AlbumsTab
        config.type in RESULTS_TYPES ->
            HomeModuleMoreAction.Results(config.type, config.params.value, title)
        else -> HomeModuleMoreAction.None
    }

private val P0_1_TYPES =
    setOf(HomeModuleType.DAILY, HomeModuleType.RECENT_ADDED, HomeModuleType.RECENT_LISTENED)

private val RESULTS_TYPES =
    setOf(
        HomeModuleType.TOP_RATED,
        HomeModuleType.UNPLAYED,
        HomeModuleType.CIRCLE,
        HomeModuleType.CV,
        HomeModuleType.SERIES,
        HomeModuleType.GENRE,
        HomeModuleType.LISTEN_LATER,
        HomeModuleType.COLLECTION,
    )

/** Exposed for tests: maps a rating key back to an album without touching the UI layer. */
internal fun ratingsFor(album: Album, ratings: Map<String, Float>): Float =
    ratings[ReviewKeys.album(album)] ?: 0f
