/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ReviewStoreTest.kt is part of Auxio.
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
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewStoreTest {
    private val reviews =
        listOf(
            UserReview(
                "a:album_uid",
                "作品名",
                4.5f,
                "第一行\n第二行\t制表",
                1_700_000_000_000L,
                cvRating = 5f,
                scriptRating = 4f,
                seRating = 3.5f,
            ),
            UserReview("s:song_uid", "Track \"One\"", 3f, "", 1_700_000_000_001L),
        )

    @Test
    fun `reviews survive an encode decode round trip`() {
        val decoded = decodeReviews(encodeReviews(reviews))
        assertEquals(reviews.size, decoded.size)
        assertEquals(reviews[0], decoded["a:album_uid"])
        assertEquals(reviews[1], decoded["s:song_uid"])
    }

    @Test
    fun `keys are ordered so the file stays stable`() {
        val encoded = encodeReviews(reviews.reversed())
        assertTrue(
            "Expected album key first: $encoded",
            encoded.indexOf("a:album_uid") < encoded.indexOf("s:song_uid"),
        )
    }

    @Test
    fun `a header-only file decodes to nothing`() {
        assertTrue(decodeReviews(encodeReviews(emptyList())).isEmpty())
    }

    @Test
    fun `a damaged line is skipped instead of losing every review`() {
        val body =
            encodeReviews(reviews) + "{not json}\n" + "{\"t\":\"r\",\"k\":\"\",\"r\":\"4\"}\n"
        val decoded = decodeReviews(body)
        assertEquals(2, decoded.size)
        assertEquals(reviews[0], decoded["a:album_uid"])
        assertEquals(reviews[1], decoded["s:song_uid"])
    }

    @Test
    fun `a rating alone is still a review`() {
        val decoded = decodeReviews(encodeReviews(reviews))
        assertEquals("", decoded["s:song_uid"]?.text)
        assertTrue(decoded["s:song_uid"]?.isRated == true)
        assertFalse(UserReview("s:x", "", 0f, "", 0L).isRated)
    }

    @Test
    fun `stars are formatted for a compact badge`() {
        assertEquals("4", formatStars(4f))
        assertEquals("4.5", formatStars(4.5f))
        assertEquals("★4.5", ratingBadgeText(4.5f))
    }

    @Test
    fun `a stored review is read back by a fresh store`() {
        val dir = File.createTempFile("reviews", "").apply { delete() }.apply { mkdirs() }
        try {
            val first = storeIn(dir)
            runBlocking { first.set("a:album_uid", "作品名", 4.5f, "  很棒  ") }
            assertEquals(4.5f, first.peek("a:album_uid")?.rating)
            assertEquals("很棒", first.peek("a:album_uid")?.text)

            // A second store reads the same file; clearing an unknown key forces the load to
            // finish.
            val second = storeIn(dir)
            runBlocking { second.clear("s:missing") }
            val restored = second.peek("a:album_uid")
            assertEquals(4.5f, restored?.rating)
            assertEquals("作品名", restored?.title)

            runBlocking { second.set("a:album_uid", "作品名", 0f, "") }
            assertNull(second.peek("a:album_uid"))
            assertTrue(decodeReviews(dir.resolve("user_reviews.json").readText()).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `ratings are clamped and rounded to half stars`() {
        val dir = File.createTempFile("reviews", "").apply { delete() }.apply { mkdirs() }
        try {
            val store = storeIn(dir)
            runBlocking { store.set("s:a", "A", 6.4f, "") }
            assertEquals(5f, store.peek("s:a")?.rating)
            runBlocking { store.set("s:b", "B", 3.2f, "") }
            assertEquals(3f, store.peek("s:b")?.rating)
            runBlocking { store.set("s:c", "C", -1f, "") }
            assertNull(store.peek("s:c"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `legacy single-rating ndjson decodes with zero sub-dimensions`() {
        val legacyLine =
            """{"t":"h","v":"1","savedAt":"1700000000000"}""" +
                "\n" +
                """{"t":"r","k":"a:legacy","n":"Legacy","r":"4.5","x":"old note","u":"123"}"""
        val decoded = decodeReviews(legacyLine)
        val entry = decoded["a:legacy"]
        assertEquals(4.5f, entry?.rating)
        assertEquals(0f, entry?.cvRating)
        assertEquals(0f, entry?.scriptRating)
        assertEquals(0f, entry?.seRating)
        assertEquals(4.5f, entry?.effectiveRating)
    }

    @Test
    fun `sub-dimension only review persists and derives half-star effectiveRating`() {
        val dir = File.createTempFile("reviews", "").apply { delete() }.apply { mkdirs() }
        try {
            val store = storeIn(dir)
            runBlocking {
                store.set(
                    key = "a:sub_only",
                    title = "SubOnly",
                    rating = 0f,
                    text = "",
                    cvRating = 5f,
                    scriptRating = 4f,
                    seRating = 4f,
                )
            }
            val saved = store.peek("a:sub_only")
            assertEquals(0f, saved?.rating)
            assertEquals(5f, saved?.cvRating)
            assertEquals(4f, saved?.scriptRating)
            assertEquals(4f, saved?.seRating)
            // (5 + 4 + 4) / 3 = 4.333... -> rounded to nearest 0.5 = 4.5
            assertEquals(4.5f, saved?.effectiveRating)

            // Reload from disk and verify sub-dimensions survive
            val reloaded = storeIn(dir)
            runBlocking { reloaded.clear("s:missing") }
            val restored = reloaded.peek("a:sub_only")
            assertEquals(5f, restored?.cvRating)
            assertEquals(4.5f, restored?.effectiveRating)

            // Explicit overall rating takes precedence over sub-dimensions
            runBlocking {
                reloaded.set(
                    key = "a:sub_only",
                    title = "SubOnly",
                    rating = 3f,
                    text = "",
                    cvRating = 5f,
                    scriptRating = 5f,
                    seRating = 5f,
                )
            }
            assertEquals(3f, reloaded.peek("a:sub_only")?.effectiveRating)

            // Sub-dimensions are clamped & rounded to half stars, and clear removes everything
            runBlocking {
                reloaded.set("a:clamp", "Clamp", 0f, "", cvRating = 6.2f, scriptRating = 2.8f, seRating = -1f)
            }
            val clamped = reloaded.peek("a:clamp")
            assertEquals(5f, clamped?.cvRating)
            assertEquals(2.5f, clamped?.scriptRating)
            assertEquals(0f, clamped?.seRating)

            runBlocking { reloaded.clear("a:clamp") }
            assertNull(reloaded.peek("a:clamp"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun storeIn(dir: File): ReviewStore {
        val context = mockk<Context>()
        every { context.filesDir } returns dir
        return ReviewStore(context)
    }
}
