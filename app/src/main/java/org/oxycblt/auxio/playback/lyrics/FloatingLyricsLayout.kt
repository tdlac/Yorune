/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FloatingLyricsLayout.kt is part of Auxio.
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
import android.content.res.Configuration
import android.util.AttributeSet
import android.widget.LinearLayout

/**
 * 悬浮窗根容器。
 *
 * `TYPE_APPLICATION_OVERLAY` 的窗口由前台服务持有，不属于任何 Activity 的窗口令牌，转屏与分屏时没人 替它重算尺寸，所以在这里把配置变更回灌给
 * [FloatingLyricsManager]，由它刷新长句宽度上限并夹紧坐标。
 */
class FloatingLyricsLayout
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    LinearLayout(context, attrs, defStyleAttr) {
    /** Called when the screen geometry this window lives in may have changed. */
    var onScreenSizeChanged: (() -> Unit)? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onScreenSizeChanged?.invoke()
    }
}
