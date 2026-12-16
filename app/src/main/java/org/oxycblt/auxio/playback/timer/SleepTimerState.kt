/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SleepTimerState.kt is part of Auxio.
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

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oxycblt.musikr.Music
import timber.log.Timber as L

/**
 * 睡眠定时器配置模型（吸收 namida 规格表）
 *
 * @param enableAfterMins 是否启用分钟倒计时模式
 * @param sleepAfterMin 设定的分钟数 (0..180)
 * @param enableAfterItems 是否启用曲目数量模式
 * @param sleepAfterItems 设定的剩余曲目数 (0..40)
 */
data class SleepTimerConfig(
    val enableAfterMins: Boolean = false,
    val sleepAfterMin: Int = 0,
    val enableAfterItems: Boolean = false,
    val sleepAfterItems: Int = 0,
) {
    /** 当前定时器是否处于激活状态 */
    val isActive: Boolean
        get() = (enableAfterMins && sleepAfterMin > 0) || (enableAfterItems && sleepAfterItems > 0)
}

/**
 * namida §4 纯函数： 计算对于队列中的目标曲目索引 [targetIndex]，在当前播放曲目索引 [currentIndex] 下，需要播放几首后停止。 停止点 = items +
 * current - 1 => items = targetIndex - currentIndex + 1
 *
 * @return 若 [targetIndex] 小于 [currentIndex] 或索引超界返回 null； 当 targetIndex == currentIndex 时返回
 *   1（播完当前首后停止）。
 */
fun sleepAfterItemsForIndex(targetIndex: Int, currentIndex: Int, queueSize: Int): Int? {
    if (currentIndex !in 0 until queueSize || targetIndex !in 0 until queueSize) return null
    if (targetIndex < currentIndex) return null
    return targetIndex - currentIndex + 1
}

/**
 * namida §4 纯函数： 根据当前正在播放的曲目索引 [currentIndex] 与设定的曲目数 [sleepAfterItems]，计算停止点的队列绝对索引。 停止点 = items +
 * current - 1
 */
fun stopIndex(currentIndex: Int, sleepAfterItems: Int): Int {
    return currentIndex + sleepAfterItems - 1
}

/** namida §4 纯函数： 判定目标索引 [targetIndex] 是否等于当前的停止点。 */
fun isSelected(targetIndex: Int, currentIndex: Int, sleepAfterItems: Int): Boolean {
    if (sleepAfterItems <= 0) return false
    return targetIndex == stopIndex(currentIndex, sleepAfterItems)
}

/**
 * 队列变化后重锚停止点：在（可能已增删的）键序列 [keys] 中，自 [fromIndex] 起向后查找锚点 [anchor] 的新绝对索引。锚点被删除或其新位置已落在当前播放曲之前时返回
 * null。
 */
fun <T> reanchorStopIndex(anchor: T, keys: List<T>, fromIndex: Int): Int? {
    for (i in fromIndex.coerceAtLeast(0) until keys.size) {
        if (keys[i] == anchor) return i
    }
    return null
}

/**
 * 进程级单例：睡眠定时器状态中心（Hilt @Singleton） 供后台播放服务（PlaybackServiceFragment）与前台
 * UI（Dialog、Preference、Queue、Menu）共享。
 */
@Singleton
class SleepTimerState @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(SleepTimerConfig())
    /** 当前生效的睡眠定时器配置 */
    val config: StateFlow<SleepTimerConfig> = _config.asStateFlow()

    /** 上一次成功启动的定时设置（用于一键复开） */
    val lastSavedConfig: SleepTimerConfig?
        get() {
            val mode = prefs.getString(KEY_LAST_MODE, null) ?: return null
            val value = prefs.getInt(KEY_LAST_VALUE, 0)
            if (value <= 0) return null
            return when (mode) {
                MODE_MINS -> SleepTimerConfig(enableAfterMins = true, sleepAfterMin = value)
                MODE_ITEMS -> SleepTimerConfig(enableAfterItems = true, sleepAfterItems = value)
                else -> null
            }
        }

    private val _remainingSeconds = MutableStateFlow(0)
    /** 分钟模式下剩余的秒数（供 UI 动态显示），未处于分钟模式倒计时时为 0 */
    val remainingSeconds: StateFlow<Int> = _remainingSeconds.asStateFlow()

    private val _targetStopIndex = MutableStateFlow<Int?>(null)
    /** 曲目模式下的目标停止点索引（供 QueueAdapter 绘制图标与 Service 越界判定） */
    val targetStopIndex: StateFlow<Int?> = _targetStopIndex.asStateFlow()

    /** 停止点曲目的 UID 锚：队列增删后据此重锚 [targetStopIndex] */
    private var stopUid: Music.UID? = null

    /**
     * 全局唯一写入口：更新睡眠定时器配置（语义“归零=关闭”） 双模式强制互斥：提交时仅允许单侧启用
     *
     * @param newConfig 新的定时器配置
     * @param currentIndex 设置曲目模式时的当前播放索引（用于锚定停止点绝对索引）
     * @param queueUids 当前队列的曲目 UID 列表（用于记录停止点曲目锚）
     */
    fun updateSleepTimer(
        newConfig: SleepTimerConfig,
        currentIndex: Int = 0,
        queueUids: List<Music.UID> = emptyList(),
    ) {
        if (newConfig.enableAfterMins && newConfig.sleepAfterMin > 0) {
            L.d("SleepTimer: enabled minute mode with ${newConfig.sleepAfterMin} mins")
            saveLastConfig(MODE_MINS, newConfig.sleepAfterMin)
            _config.value =
                SleepTimerConfig(
                    enableAfterMins = true,
                    sleepAfterMin = newConfig.sleepAfterMin,
                    enableAfterItems = false,
                    sleepAfterItems = 0,
                )
            _remainingSeconds.value = newConfig.sleepAfterMin * 60
            _targetStopIndex.value = null
            stopUid = null
        } else if (newConfig.enableAfterItems && newConfig.sleepAfterItems > 0) {
            val stop = stopIndex(currentIndex, newConfig.sleepAfterItems)
            L.d(
                "SleepTimer: enabled items mode with ${newConfig.sleepAfterItems} items, current=$currentIndex, stopIndex=$stop"
            )
            saveLastConfig(MODE_ITEMS, newConfig.sleepAfterItems)
            _config.value =
                SleepTimerConfig(
                    enableAfterMins = false,
                    sleepAfterMin = 0,
                    enableAfterItems = true,
                    sleepAfterItems = newConfig.sleepAfterItems,
                )
            _remainingSeconds.value = 0
            _targetStopIndex.value = stop
            stopUid = queueUids.getOrNull(stop)
        } else {
            L.d("SleepTimer: cleared config")
            cancel()
        }
    }

    /** 按上次记住的配置直接一键复开；无历史记录时返回 null。 */
    fun quickStartLast(
        currentIndex: Int = 0,
        queueUids: List<Music.UID> = emptyList(),
    ): SleepTimerConfig? {
        val last = lastSavedConfig ?: return null
        updateSleepTimer(last, currentIndex, queueUids)
        return last
    }

    private fun saveLastConfig(mode: String, value: Int) {
        prefs.edit {
            putString(KEY_LAST_MODE, mode)
            putInt(KEY_LAST_VALUE, value)
        }
    }

    /** 更新分钟倒计时剩余秒数 */
    fun updateRemainingSeconds(seconds: Int) {
        _remainingSeconds.value = seconds.coerceAtLeast(0)
    }

    /** 曲目自然前进时同步剩余首数，保持停止点绝对索引不变 */
    fun onIndexMoved(newIndex: Int) {
        val stop = _targetStopIndex.value ?: return
        if (_config.value.enableAfterItems) {
            val remaining = stop - newIndex + 1
            if (remaining > 0) {
                _config.value = _config.value.copy(sleepAfterItems = remaining)
            }
        }
    }

    /** 队列发生增删或重排时重锚停止点。分钟模式不受队列变化影响，直接忽略。 停止点曲目被删除（或其新位置在当前播放曲之前）时取消定时器。 */
    fun onQueueChanged(queueUids: List<Music.UID>, currentIndex: Int) {
        if (!_config.value.enableAfterItems) return
        val anchor = stopUid ?: return cancel()
        val newStop = reanchorStopIndex(anchor, queueUids, currentIndex)
        if (newStop == null) {
            L.d("SleepTimer: stop anchor lost after queue change, cancelling")
            cancel()
        } else {
            L.d("SleepTimer: re-anchored stop index to $newStop, current=$currentIndex")
            _targetStopIndex.value = newStop
            onIndexMoved(currentIndex)
        }
    }

    /** 取消/重置定时器：无暂停恢复概念，直接置空 */
    fun cancel() {
        _config.value = SleepTimerConfig()
        _remainingSeconds.value = 0
        _targetStopIndex.value = null
        stopUid = null
    }

    private companion object {
        const val PREFS_NAME = "sleep_timer_prefs"
        const val KEY_LAST_MODE = "last_mode"
        const val KEY_LAST_VALUE = "last_value"
        const val MODE_MINS = "mins"
        const val MODE_ITEMS = "items"
    }
}
