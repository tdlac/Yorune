/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NewReleaseTrackerDedupTest.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.doujin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 追更（社团/声优）通道多语言版本去重的纯 JVM 单测，网络查询完全由 lambda 注入。 */
class NewReleaseTrackerDedupTest {

    private val japaneseTitle =
        "【執着攻め♡精通秘話】禁断の愛が重すぎ夜神さんは秘密の放課後性活で孕ませたい"
    private val simplifiedChineseTitle = "禁断之爱过于沉重的夜神想在放学后的性生活中让你怀孕"
    private val allEditionIds =
        listOf("RJ01426406", "RJ01443579", "RJ01525378", "RJ01513682")

    private fun japaneseOriginalRoster(): SeriesRosterCache.CollapsedSeriesRoster =
        SeriesRosterCache.CollapsedSeriesRoster(
            works =
                listOf(
                    DoujinSeriesWork(
                        productId = "RJ01426406",
                        title = japaneseTitle,
                        releaseDate = "2025-09-19",
                        coverUrl = "",
                        editionIds = allEditionIds,
                    )
                ),
            excludedIds = emptySet(),
        )

    @Test
    fun `filterCreatorCandidates drops korean english and explicit chinese editions but keeps japanese original`() {
        val filtered =
            filterCreatorCandidates(
                listOf(
                    TrackedWorkEntry("RJ90000001", "한국어 더빙판 외화 타이틀"),
                    TrackedWorkEntry("RJ90000002", "English Dubbed Version Title"),
                    TrackedWorkEntry("RJ90000003", "【簡体中文】禁断の愛が重すぎ夜神さん"),
                    TrackedWorkEntry("RJ01426406", japaneseTitle),
                )
            )

        assertEquals(1, filtered.size)
        assertEquals("RJ01426406", filtered.single().productId)
    }

    @Test
    fun `known japanese original reappearing as simplified chinese edition is recorded but not pushed`() {
        val (fresh, added) =
            resolveFreshCreatorWorks(
                candidates = listOf(TrackedWorkEntry("RJ01443579", simplifiedChineseTitle)),
                knownWorkIds = setOf("RJ01426406"),
                apiLookup = { japaneseOriginalRoster() },
            )

        assertTrue(fresh.isEmpty())
        assertTrue(added.containsAll(allEditionIds))
    }

    @Test
    fun `same batch japanese original and simplified chinese edition push only japanese original`() {
        val (fresh, added) =
            resolveFreshCreatorWorks(
                candidates =
                    listOf(
                        TrackedWorkEntry("RJ01426406", japaneseTitle),
                        TrackedWorkEntry("RJ01443579", simplifiedChineseTitle),
                    ),
                knownWorkIds = emptySet(),
                apiLookup = { japaneseOriginalRoster() },
            )

        assertEquals(1, fresh.size)
        assertEquals("RJ01426406", fresh.single().productId)
        assertTrue(fresh.single().editionIds.containsAll(allEditionIds))
        assertTrue(added.containsAll(allEditionIds))
    }

    @Test
    fun `api exclusion of pure non audio work yields no push and records the id`() {
        val excluded =
            SeriesRosterCache.CollapsedSeriesRoster(
                works = emptyList(),
                excludedIds = setOf("RJ01999999", "RJ01999998"),
            )
        val (fresh, added) =
            resolveFreshCreatorWorks(
                candidates =
                    listOf(TrackedWorkEntry("RJ01999999", "お隣の愛が重すぎ夜神さん 番外純コミック")),
                knownWorkIds = emptySet(),
                apiLookup = { excluded },
            )

        assertTrue(fresh.isEmpty())
        assertTrue(added.contains("RJ01999999"))
    }

    @Test
    fun `mergeCheckedCreators preserves concurrent unfollow and newly added creator`() {
        val kept = TrackedCreator("cv:a", "CV A", CreatorKind.CV, setOf("RJ100"), 100L)
        val unfollowed = TrackedCreator("cv:b", "CV B", CreatorKind.CV, setOf("RJ200"), 100L)
        val newlyAdded = TrackedCreator("cv:c", "CV C", CreatorKind.CV, setOf("RJ300"), 200L)

        // 用户在网络抓取期间取消关注 CV B 并新关注 CV C
        val latest = listOf(kept, newlyAdded)
        val checkedUpdates =
            listOf(
                kept.copy(knownWorkIds = setOf("RJ100", "RJ101"), lastCheckedMs = 500L),
                unfollowed.copy(knownWorkIds = setOf("RJ200", "RJ201"), lastCheckedMs = 500L),
            )

        val merged = mergeCheckedCreators(latest, checkedUpdates)
        assertEquals(listOf("cv:a", "cv:c"), merged.map { it.id })
        assertEquals(setOf("RJ100", "RJ101"), merged[0].knownWorkIds)
        assertEquals(500L, merged[0].lastCheckedMs)
        assertEquals(setOf("RJ300"), merged[1].knownWorkIds)

        val discovered =
            listOf(
                NewReleaseItem("RJ101", "Work A", "CV A", CreatorKind.CV, "url1", 500L, false),
                NewReleaseItem("RJ201", "Work B", "CV B", CreatorKind.CV, "url2", 500L, false),
            )
        val activeDiscovered = filterActiveDiscovered(merged, discovered)
        assertEquals(listOf("RJ101"), activeDiscovered.map { it.productId })
    }
}
