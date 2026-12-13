/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricFrameStore.kt is part of Auxio.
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
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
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
import org.json.JSONObject
import org.oxycblt.auxio.music.resolve
import org.oxycblt.musikr.Album
import timber.log.Timber as L

/**
 * 沉浸歌词页「图片框」按专辑持久化的配置（P1 基础骨架）。
 *
 * 写法沿用 [org.oxycblt.auxio.detail.CustomTagStore]：`@Singleton` + filesDir JSON + `Mutex` +
 * `StateFlow`，主键 `a:${album.uid}`。P1 只落 [enabled] 与两条备用匹配键（报告 56 行）：
 * `album.uid` 由标题/艺术家名等非主观元数据哈希而成（见 `Music.UID.auxio`），曲库重扫后元数据
 * 一变就可能换 uid，因此额外存「专辑标题 + 社团/艺术家」作兜底匹配键。P2/P4 再扩 style /
 * imageKey / ratio / focus / zoom 字段，JSON 采用对象结构以便向后兼容地追加。
 *
 * 备份：文件名为 [FILE_NAME]，由 `Backup.export/restore` 打包；恢复完成后调用
 * [reloadAfterRestore] 立即重读磁盘（规则 7.3）。
 */
data class LyricFrameConfig(
    val enabled: Boolean = false,
    /** 备用匹配键：专辑标题。 */
    val albumTitle: String = "",
    /** 备用匹配键：社团/艺术家名（取专辑 artist 首位）。 */
    val circle: String = "",
    /** 展示样式：默认模糊封面底 / 浮层 / 上下 / 通话态（P4）。 */
    val style: LyricFrameStyle = LyricFrameStyle.DEFAULT,
    /** 选中的图片键：封面为 [LyricFrameImageSource.KEY_COVER]，特典为其 uri 字符串。 */
    val imageKey: String = "",
    /** 框选比例预设。 */
    val ratio: LyricFrameRatio = LyricFrameRatio.SCREEN,
    /** 取景焦点中心 + 缩放。 */
    val focus: LyricFrameFocus = LyricFrameFocus(),
    /** 通话态子形态：false = 面对面视频，true = 深夜语音（按专辑持久化）。 */
    val callVoiceMode: Boolean = false,
)

@Singleton
class LyricFrameStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val storageFile: File
        get() = File(context.filesDir, FILE_NAME)

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false

    private val _configs = MutableStateFlow<Map<String, LyricFrameConfig>>(emptyMap())
    val configs: StateFlow<Map<String, LyricFrameConfig>> = _configs.asStateFlow()

    init {
        scope.launch { mutex.withLock { ensureLoaded() } }
    }

    /** 主键：与 CustomTagStore 的专辑键完全一致。 */
    fun keyFor(album: Album): String = "a:${album.uid}"

    /** 备用匹配键：专辑标题 + 社团，规范化后拼成一个可比较字符串。 */
    fun fallbackKeyFor(album: Album): String {
        val title = album.name.resolve(context)
        val circle = album.artists.firstOrNull()?.name?.resolve(context).orEmpty()
        return "$title\u0000$circle"
    }

    fun peek(key: String): LyricFrameConfig? = _configs.value[key]

    /**
     * 先按 uid 主键取；主键在重扫后失效时按「专辑标题 + 社团」兜底匹配（报告 56 行）。
     * 两边都为空的条目不参与兜底，避免误命中无关专辑。
     */
    fun resolve(album: Album): LyricFrameConfig? {
        _configs.value[keyFor(album)]?.let { return it }
        val fallback = fallbackKeyFor(album)
        if (fallback == "\u0000") return null
        return _configs.value.entries
            .firstOrNull { (_, cfg) ->
                cfg.albumTitle.isNotEmpty() && fallbackKeyOf(cfg) == fallback
            }
            ?.value
    }

    suspend fun setConfig(key: String, config: LyricFrameConfig) =
        mutex.withLock {
            ensureLoaded()
            val next = HashMap(_configs.value)
            next[key] = config
            _configs.value = next
            persist(next)
        }

    suspend fun clearOverride(key: String) =
        mutex.withLock {
            ensureLoaded()
            if (!_configs.value.containsKey(key)) return@withLock
            val next = HashMap(_configs.value)
            next.remove(key)
            _configs.value = next
            persist(next)
        }

    /** 备份恢复后磁盘文件已被替换，清掉内存缓存立即重读（规则 7.3）。 */
    suspend fun reloadAfterRestore() =
        mutex.withLock {
            loaded = false
            _configs.value = emptyMap()
            ensureLoaded()
        }

    private suspend fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val file = storageFile
        if (!file.exists()) return
        val parsed =
            withContext(Dispatchers.IO) {
                runCatching {
                        val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
                        val result = HashMap<String, LyricFrameConfig>()
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = obj.optJSONObject(k) ?: continue
                            result[k] =
                                LyricFrameConfig(
                                    enabled = v.optBoolean("enabled", false),
                                    albumTitle = v.optString("albumTitle", ""),
                                    circle = v.optString("circle", ""),
                                    // 向后兼容：P1 旧记录没有这些键，取默认值。
                                    style = LyricFrameStyle.from(v.optString("style", null)),
                                    imageKey = v.optString("imageKey", ""),
                                    ratio = LyricFrameRatio.from(v.optString("ratio", null)),
                                    focus =
                                        LyricFrameFocus(
                                            fx = v.optDouble("focusX", 0.5).toFloat(),
                                            fy = v.optDouble("focusY", 0.5).toFloat(),
                                            zoom = v.optDouble("zoom", 1.0).toFloat(),
                                        ),
                                    callVoiceMode = v.optBoolean("callVoiceMode", false),
                                )
                        }
                        result
                    }
                    .onFailure { L.w(it, "Failed to read lyric frame config") }
                    .getOrNull()
            }
        if (parsed != null) {
            _configs.value = parsed
        }
    }

    private suspend fun persist(map: Map<String, LyricFrameConfig>) {
        withContext(Dispatchers.IO) {
            runCatching {
                    val obj = JSONObject()
                    for ((key, cfg) in map) {
                        val v = JSONObject()
                        v.put("enabled", cfg.enabled)
                        v.put("albumTitle", cfg.albumTitle)
                        v.put("circle", cfg.circle)
                        v.put("style", cfg.style.key)
                        v.put("imageKey", cfg.imageKey)
                        v.put("ratio", cfg.ratio.key)
                        v.put("focusX", cfg.focus.fx.toDouble())
                        v.put("focusY", cfg.focus.fy.toDouble())
                        v.put("zoom", cfg.focus.zoom.toDouble())
                        v.put("callVoiceMode", cfg.callVoiceMode)
                        obj.put(key, v)
                    }
                    val target = storageFile
                    val tmp = File(target.parentFile, "$FILE_NAME.tmp")
                    tmp.writeText(obj.toString(), StandardCharsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(obj.toString(), StandardCharsets.UTF_8)
                        tmp.delete()
                    }
                }
                .onFailure { L.w(it, "Failed to persist lyric frame config") }
        }
    }

    companion object {
        const val FILE_NAME = "lyric_frames.json"

        private fun fallbackKeyOf(cfg: LyricFrameConfig) = "${cfg.albumTitle}\u0000${cfg.circle}"
    }
}
