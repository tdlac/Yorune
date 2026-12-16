/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SleepTimerTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.timer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {

    @Test
    fun testSleepAfterItemsForIndex() {
        val queueSize = 10

        // 1. 越界测试
        assertNull(sleepAfterItemsForIndex(-1, 0, queueSize))
        assertNull(sleepAfterItemsForIndex(0, -1, queueSize))
        assertNull(sleepAfterItemsForIndex(10, 0, queueSize))
        assertNull(sleepAfterItemsForIndex(0, 10, queueSize))

        // 2. 目标在当前曲之前，无效
        assertNull(sleepAfterItemsForIndex(1, 3, queueSize))
        assertNull(sleepAfterItemsForIndex(0, 5, queueSize))

        // 3. 目标为当前曲，播放 1 首后停止（当前曲播完即停）
        assertEquals(1, sleepAfterItemsForIndex(3, 3, queueSize))
        assertEquals(1, sleepAfterItemsForIndex(0, 0, queueSize))
        assertEquals(1, sleepAfterItemsForIndex(9, 9, queueSize))

        // 4. 目标在当前曲之后
        assertEquals(2, sleepAfterItemsForIndex(4, 3, queueSize))
        assertEquals(5, sleepAfterItemsForIndex(7, 3, queueSize))
        assertEquals(10, sleepAfterItemsForIndex(9, 0, queueSize))
    }

    @Test
    fun testStopIndex() {
        // stopIndex = items + current - 1
        assertEquals(0, stopIndex(currentIndex = 0, sleepAfterItems = 1))
        assertEquals(4, stopIndex(currentIndex = 2, sleepAfterItems = 3))
        assertEquals(9, stopIndex(currentIndex = 5, sleepAfterItems = 5))
    }

    @Test
    fun testIsSelected() {
        // 目标是当前曲停止点
        assertTrue(isSelected(targetIndex = 4, currentIndex = 2, sleepAfterItems = 3))
        assertFalse(isSelected(targetIndex = 3, currentIndex = 2, sleepAfterItems = 3))
        assertFalse(isSelected(targetIndex = 5, currentIndex = 2, sleepAfterItems = 3))

        // sleepAfterItems <= 0 时始终为 false
        assertFalse(isSelected(targetIndex = 2, currentIndex = 2, sleepAfterItems = 0))
        assertFalse(isSelected(targetIndex = 1, currentIndex = 2, sleepAfterItems = -1))
    }

    @Test
    fun testSleepTimerConfigIsActive() {
        assertFalse(SleepTimerConfig().isActive)
        assertFalse(SleepTimerConfig(enableAfterMins = true, sleepAfterMin = 0).isActive)
        assertFalse(SleepTimerConfig(enableAfterItems = true, sleepAfterItems = 0).isActive)

        assertTrue(SleepTimerConfig(enableAfterMins = true, sleepAfterMin = 30).isActive)
        assertTrue(SleepTimerConfig(enableAfterItems = true, sleepAfterItems = 3).isActive)
    }

    @Test
    fun testReanchorStopIndex() {
        val keys = listOf("a", "b", "c", "d", "e")

        // 锚点仍在当前曲之后：返回其绝对索引
        assertEquals(4, reanchorStopIndex("e", keys, 2))
        assertEquals(2, reanchorStopIndex("c", keys, 0))

        // 队列删曲后重锚：b 被删，d 的新位置为 2
        val shrunk = listOf("a", "c", "d", "e")
        assertEquals(2, reanchorStopIndex("d", shrunk, 1))

        // 锚点已被删除：null
        assertNull(reanchorStopIndex("x", keys, 0))

        // 锚点新位置落在当前曲之前：null（定时器应被取消）
        assertNull(reanchorStopIndex("a", keys, 2))

        // fromIndex 越界防御
        assertNull(reanchorStopIndex("a", keys, 10))
    }

    @Test
    fun testSleepTimerStateMutualExclusionAndClear() {
        val state = SleepTimerState(io.mockk.mockk(relaxed = true))

        // 1. 设置分钟模式
        state.updateSleepTimer(SleepTimerConfig(enableAfterMins = true, sleepAfterMin = 20))
        assertEquals(20, state.config.value.sleepAfterMin)
        assertTrue(state.config.value.enableAfterMins)
        assertFalse(state.config.value.enableAfterItems)
        assertEquals(0, state.config.value.sleepAfterItems)
        assertEquals(20 * 60, state.remainingSeconds.value)
        assertNull(state.targetStopIndex.value)

        // 2. 切换为曲目模式（互斥覆盖）
        state.updateSleepTimer(
            SleepTimerConfig(enableAfterItems = true, sleepAfterItems = 4),
            currentIndex = 2,
        )
        assertFalse(state.config.value.enableAfterMins)
        assertEquals(0, state.config.value.sleepAfterMin)
        assertTrue(state.config.value.enableAfterItems)
        assertEquals(4, state.config.value.sleepAfterItems)
        assertEquals(0, state.remainingSeconds.value)
        // 停止点 = 2 + 4 - 1 = 5
        assertEquals(5, state.targetStopIndex.value)

        // 3. 曲目自然前进：index 从 2 变为 3
        state.onIndexMoved(3)
        // 停止点保持为 5 不变
        assertEquals(5, state.targetStopIndex.value)
        // 剩余首数更新为 5 - 3 + 1 = 3
        assertEquals(3, state.config.value.sleepAfterItems)

        // 4. 归零即关闭
        state.updateSleepTimer(SleepTimerConfig())
        assertFalse(state.config.value.isActive)
        assertEquals(0, state.remainingSeconds.value)
        assertNull(state.targetStopIndex.value)
    }
}
