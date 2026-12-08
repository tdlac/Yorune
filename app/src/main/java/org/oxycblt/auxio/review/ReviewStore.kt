/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ReviewStore.kt is part of Auxio.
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
 
package org.oxycblt.auxio.review

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.round
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A rating and free-form note written by the user about an [Album] or a [Song].
 *
 * @param key The stable [ReviewKeys] identifier of the reviewed media.
 * @param title The name of the reviewed media at the time of writing, kept so an entry can still be
 *   recognized if the media itself disappears.
 * @param rating Overall stars in the range 0.0..5.0, in half star steps. Zero means unrated.
 * @param text The listening impression, possibly blank.
 * @param cvRating Voice acting (CV) stars in the range 0.0..5.0, in half star steps.
 * @param scriptRating Script/scenario stars in the range 0.0..5.0, in half star steps.
 * @param seRating Sound effects (SE) stars in the range 0.0..5.0, in half star steps.
 */
data class UserReview(
    val key: String,
    val title: String,
    val rating: Float,
    val text: String,
    val updatedMs: Long,
    val cvRating: Float = 0f,
    val scriptRating: Float = 0f,
    val seRating: Float = 0f,
) {
    val isRated: Boolean
        get() = rating > 0f

    val hasAnyRating: Boolean
        get() = rating > 0f || cvRating > 0f || scriptRating > 0f || seRating > 0f

    val hasSubRatings: Boolean
        get() = cvRating > 0f || scriptRating > 0f || seRating > 0f

    /**
     * Representative score for badges, sorting, and smart filters: uses the explicit overall
     * [rating] when set, otherwise falls back to the half-star-rounded mean of rated sub-dimensions.
     */
    val effectiveRating: Float
        get() {
            if (rating > 0f) return rating
            var sum = 0f
            var count = 0
            if (cvRating > 0f) {
                sum += cvRating
                count++
            }
            if (scriptRating > 0f) {
                sum += scriptRating
                count++
            }
            if (seRating > 0f) {
                sum += seRating
                count++
            }
            if (count == 0) return 0f
            return round((sum / count) * 2f) / 2f
        }
}

/**
 * Identifiers for [UserReview]s. Both are derived the same way the WebDAV library derives the
 * media's UID, so they survive a rescan of the server.
 */
object ReviewKeys {
    fun album(album: Album): String = "a:${album.uid}"

    fun song(song: Song): String = "s:${song.uid}"
}

/**
 * Stores the user's own ratings and listening impressions. Streamed media cannot be tagged back on
 * the server, so this lives in the app's own files instead of the audio metadata.
 */
@Singleton
class ReviewStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val storageFile: File
        get() = File(context.filesDir, FILE_NAME)

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false

    private val _reviews = MutableStateFlow<Map<String, UserReview>>(emptyMap())

    /** Every stored review, keyed by [ReviewKeys]. */
    val reviews: StateFlow<Map<String, UserReview>> = _reviews.asStateFlow()

    private val _loadState = MutableStateFlow(false)

    /**
     * Whether the initial disk read has finished. A consumer must not interpret an empty [reviews]
     * map as "no ratings" before this is true.
     */
    val loadState: StateFlow<Boolean> = _loadState.asStateFlow()

    init {
        scope.launch { mutex.withLock { ensureLoaded() } }
    }

    /**
     * The review of the given media, if any. Reads the in-memory map only, so it is safe to call
     * while binding a list item. Returns null before the initial load completes.
     */
    fun peek(key: String): UserReview? = _reviews.value[key]

    /** Store a multi-dimension rating/note set, or drop the entry when all fields are empty. */
    suspend fun set(
        key: String,
        title: String,
        rating: Float,
        text: String,
        cvRating: Float = 0f,
        scriptRating: Float = 0f,
        seRating: Float = 0f,
    ) =
        mutex.withLock {
            ensureLoaded()
            val cleanedText = text.trim()
            val cleanedRating = sanitizeRating(rating)
            val cleanedCv = sanitizeRating(cvRating)
            val cleanedScript = sanitizeRating(scriptRating)
            val cleanedSe = sanitizeRating(seRating)
            val next = HashMap(_reviews.value)
            if (
                cleanedRating <= 0f &&
                    cleanedCv <= 0f &&
                    cleanedScript <= 0f &&
                    cleanedSe <= 0f &&
                    cleanedText.isEmpty()
            ) {
                next.remove(key)
            } else {
                next[key] =
                    UserReview(
                        key = key,
                        title = title,
                        rating = cleanedRating,
                        text = cleanedText,
                        updatedMs = System.currentTimeMillis(),
                        cvRating = cleanedCv,
                        scriptRating = cleanedScript,
                        seRating = cleanedSe,
                    )
            }
            _reviews.value = next
            persist()
        }

    suspend fun clear(key: String) = set(key, "", 0f, "", 0f, 0f, 0f)

    private fun sanitizeRating(value: Float): Float =
        ((value.coerceIn(0f, MAX_RATING) * 2f).toInt() / 2f)

    /** 备份恢复之后重读盘。内存里那份还是恢复之前的，而 [set] 是把整张表写回文件——不重新读，下一条 评价就会把刚恢复进来的内容整份顶掉。 */
    suspend fun reloadAfterRestore() =
        mutex.withLock {
            loaded = false
            _loadState.value = false
            _reviews.value = emptyMap()
            ensureLoaded()
        }

    private suspend fun ensureLoaded() {
        if (loaded) {
            return
        }
        loaded = true
        _loadState.value = true
        val file = storageFile
        if (!file.exists()) {
            return
        }
        _reviews.value =
            withContext(Dispatchers.IO) {
                runCatching { file.readText(StandardCharsets.UTF_8).let(::decodeReviews) }
                    .onFailure { L.e(it, "Failed to read $FILE_NAME") }
                    .getOrDefault(emptyMap())
            }
        L.d("Loaded ${_reviews.value.size} user reviews")
    }

    private suspend fun persist() {
        val file = storageFile
        val content = encodeReviews(_reviews.value.values)
        withContext(Dispatchers.IO) {
            runCatching {
                    val temp = File(context.filesDir, "$FILE_NAME.tmp")
                    temp.writeText(content, StandardCharsets.UTF_8)
                    if (!temp.renameTo(file)) {
                        temp.copyTo(file, overwrite = true)
                        temp.delete()
                    }
                }
                .onFailure { L.e(it, "Failed to write $FILE_NAME") }
        }
    }

    internal companion object {
        const val FILE_NAME = "user_reviews.json"
    }
}

/** Render the whole store as the line-delimited file body. Visible for testing. */
internal fun encodeReviews(reviews: Collection<UserReview>): String {
    val sb = StringBuilder()
    sb.append('{')
        .append(field("t", NdJson.quote(REC_HEADER)))
        .append(',')
        .append(field("v", NdJson.quote(STORE_VERSION)))
        .append(',')
        .append(field("savedAt", NdJson.quote(System.currentTimeMillis().toString())))
        .append("}\n")
    for (review in reviews.sortedBy { it.key }) {
        sb.append('{')
            .append(field("t", NdJson.quote(REC_REVIEW)))
            .append(',')
            .append(field("k", NdJson.quote(review.key)))
            .append(',')
            .append(field("n", NdJson.quote(review.title)))
            .append(',')
            .append(field("r", NdJson.quote(review.rating.toString())))
            .append(',')
            .append(field("x", NdJson.quote(review.text)))
            .append(',')
            .append(field("u", NdJson.quote(review.updatedMs.toString())))
        if (review.cvRating > 0f) {
            sb.append(',').append(field("rc", NdJson.quote(review.cvRating.toString())))
        }
        if (review.scriptRating > 0f) {
            sb.append(',').append(field("rs", NdJson.quote(review.scriptRating.toString())))
        }
        if (review.seRating > 0f) {
            sb.append(',').append(field("re", NdJson.quote(review.seRating.toString())))
        }
        sb.append("}\n")
    }
    return sb.toString()
}

/**
 * Read back [encodeReviews]. Anything unparseable is skipped rather than failing the whole store:
 * losing one note is preferable to losing every note the user wrote.
 */
internal fun decodeReviews(text: String): Map<String, UserReview> {
    val out = LinkedHashMap<String, UserReview>()
    for (line in text.lineSequence()) {
        if (line.isBlank()) {
            continue
        }
        val record = runCatching { NdJson.parseObject(line) }.getOrNull() ?: continue
        if (record["t"] != REC_REVIEW) {
            continue
        }
        val key = record["k"] as? String
        if (key.isNullOrBlank()) {
            continue
        }
        val rating = (record["r"] as? String)?.toFloatOrNull() ?: 0f
        val cvRating = (record["rc"] as? String)?.toFloatOrNull() ?: 0f
        val scriptRating = (record["rs"] as? String)?.toFloatOrNull() ?: 0f
        val seRating = (record["re"] as? String)?.toFloatOrNull() ?: 0f
        val note = record["x"] as? String ?: ""
        if (
            rating <= 0f &&
                cvRating <= 0f &&
                scriptRating <= 0f &&
                seRating <= 0f &&
                note.isBlank()
        ) {
            continue
        }
        out[key] =
            UserReview(
                key = key,
                title = record["n"] as? String ?: "",
                rating = rating.coerceIn(0f, MAX_RATING),
                text = note,
                updatedMs = (record["u"] as? String)?.toLongOrNull() ?: 0L,
                cvRating = cvRating.coerceIn(0f, MAX_RATING),
                scriptRating = scriptRating.coerceIn(0f, MAX_RATING),
                seRating = seRating.coerceIn(0f, MAX_RATING),
            )
    }
    return out
}

private fun field(name: String, rawValue: String): String = NdJson.quote(name) + ":" + rawValue

private const val STORE_VERSION = "1"
private const val REC_HEADER = "h"
private const val REC_REVIEW = "r"
private const val MAX_RATING = 5f
