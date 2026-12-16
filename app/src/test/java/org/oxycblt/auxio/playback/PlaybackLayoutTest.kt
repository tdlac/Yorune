/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackLayoutTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackLayoutTest {
    @Test
    fun `bottom action codec preserves order and removes duplicates`() {
        val actions =
            listOf(
                PlaybackBottomAction.QUEUE,
                PlaybackBottomAction.REPEAT,
                PlaybackBottomAction.QUEUE,
                PlaybackBottomAction.LYRICS,
            )

        val encoded = PlaybackBottomActionCodec.encode(actions)
        val decoded = PlaybackBottomActionCodec.decode(encoded)

        assertEquals(
            listOf(
                PlaybackBottomAction.QUEUE,
                PlaybackBottomAction.REPEAT,
                PlaybackBottomAction.LYRICS,
            ),
            decoded,
        )
    }

    @Test
    fun `bottom action codec ignores unknown tokens and falls back when empty`() {
        assertEquals(
            listOf(PlaybackBottomAction.EQUALIZER, PlaybackBottomAction.REPEAT),
            PlaybackBottomActionCodec.decode(
                "999, ${PlaybackBottomAction.EQUALIZER.intCode}, bad, ${PlaybackBottomAction.REPEAT.intCode}"
            ),
        )
        listOf(null, "", " ", "bad,999").forEach { raw ->
            assertEquals(PlaybackBottomAction.DEFAULT, PlaybackBottomActionCodec.decode(raw))
        }
    }

    @Test
    fun `action editor keeps saved order and appends unselected actions`() {
        val saved = listOf(PlaybackBottomAction.LYRICS, PlaybackBottomAction.QUEUE)

        assertEquals(
            listOf(
                PlaybackBottomAction.LYRICS,
                PlaybackBottomAction.QUEUE,
                PlaybackBottomAction.REPEAT,
                PlaybackBottomAction.EQUALIZER,
                PlaybackBottomAction.SHUFFLE,
                PlaybackBottomAction.SLEEP_TIMER,
                PlaybackBottomAction.BOOKMARK,
                PlaybackBottomAction.SPEED,
            ),
            PlaybackBottomAction.withRemaining(saved),
        )
    }

    @Test
    fun `lyrics first actions filter resident actions and preserve order`() {
        assertEquals(
            listOf(PlaybackBottomAction.QUEUE, PlaybackBottomAction.REPEAT),
            effectiveLyricsFirstActions(
                listOf(
                    PlaybackBottomAction.QUEUE,
                    PlaybackBottomAction.LYRICS,
                    PlaybackBottomAction.REPEAT,
                    PlaybackBottomAction.EQUALIZER,
                )
            ),
        )
    }

    @Test
    fun `lyrics first actions handle zero one and overflow`() {
        assertEquals(
            emptyList<PlaybackBottomAction>(),
            effectiveLyricsFirstActions(
                listOf(PlaybackBottomAction.LYRICS, PlaybackBottomAction.EQUALIZER)
            ),
        )
        assertEquals(
            listOf(PlaybackBottomAction.REPEAT),
            effectiveLyricsFirstActions(
                listOf(PlaybackBottomAction.REPEAT, PlaybackBottomAction.QUEUE),
                capacity = 1,
            ),
        )
        assertEquals(
            emptyList<PlaybackBottomAction>(),
            effectiveLyricsFirstActions(PlaybackBottomAction.DEFAULT, capacity = 0),
        )
        assertEquals(
            emptyList<PlaybackBottomAction>(),
            effectiveLyricsFirstActions(PlaybackBottomAction.DEFAULT, capacity = -1),
        )
    }

    @Test
    fun `compact meta codec preserves order and falls back for invalid input`() {
        val fields =
            listOf(CompactMetaField.BOOKMARKS, CompactMetaField.RJ_CODE, CompactMetaField.BOOKMARKS)
        assertEquals(
            listOf(CompactMetaField.BOOKMARKS, CompactMetaField.RJ_CODE),
            CompactMetaFieldCodec.decode(CompactMetaFieldCodec.encode(fields)),
        )
        listOf(null, "", " ", "bad,999").forEach { raw ->
            assertEquals(CompactMetaField.DEFAULT, CompactMetaFieldCodec.decode(raw))
        }
    }

    @Test
    fun `playback layout preset codes round trip and reject unknown values`() {
        PlaybackLayoutPreset.entries.forEach { preset ->
            assertEquals(preset, PlaybackLayoutPreset.fromIntCode(preset.intCode))
        }
        assertNull(PlaybackLayoutPreset.fromIntCode(0))
    }
}
