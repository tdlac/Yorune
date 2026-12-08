/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DetailTabBar.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail

import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout

/**
 * 艺术家/流派/社团页共用的标签条：建标签、切页、左右滑动换页。专辑页用的是自己那套 （页头内标签条加一份常驻副本），这三页的标签条直接钉在 AppBarLayout 上，不需要副本。
 *
 * tabs 为 null 表示分栏布局：那里全部区段同屏，标签没有意义，整个控件不存在。
 *
 * @param titles 标签文字，顺序即标签顺序
 * @param onSelect 选中的标签序号；点标签、滑动、代码选中都汇到这一条路径
 * @param swipeEnabled 换页手势是否接管，多选进行中应当关掉
 */
class DetailTabBar(
    private val tabs: TabLayout?,
    private val recycler: RecyclerView?,
    private val profile: DetailProfileScrollView?,
    private val titles: IntArray,
    private val onSelect: (Int) -> Unit,
    private val swipeEnabled: () -> Boolean = { true },
) {
    var currentTab = 0
        private set

    private var swipe: DetailTabSwipeListener? = null

    private val tabSelectedListener =
        object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = applyTab(tab.position)

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit

            override fun onTabReselected(tab: TabLayout.Tab) {
                recycler?.scrollToPosition(0)
            }
        }

    /** 装好标签条并落到 [initialTab]。越界（区段增减后恢复旧状态）回落到第一个标签。 */
    fun install(initialTab: Int) {
        val tabs = tabs ?: return
        tabs.removeAllTabs()
        // 监听先挂上：removeAllTabs 之后没有选中项，下面 selectTab 必定回调一次，
        // 初始页和之后的点选、滑动因此走的是同一条路径。
        tabs.addOnTabSelectedListener(tabSelectedListener)
        // 标签必须在代码里建，不能用 <TabItem>：主题里的 android:layout
        // （= fragment_preferences）会被 TabItem 当作自定义视图塞进每个标签。
        for (title in titles) {
            tabs.addTab(tabs.newTab().setText(title), false)
        }
        tabs.isVisible = true
        val swipe = DetailTabSwipeListener(tabs.context, swipeEnabled, ::swapBy)
        this.swipe = swipe
        recycler?.addOnItemTouchListener(swipe)
        // 资料标签把列表藏了起来，那份判定在这一页收不到触摸，所以列表和资料页各挂一份
        profile?.attachSwipe(swipeEnabled, ::swapBy)
        tabs.selectTab(tabs.getTabAt(initialTab.coerceIn(0, titles.lastIndex)))
    }

    fun uninstall() {
        tabs?.removeOnTabSelectedListener(tabSelectedListener)
        swipe?.let { recycler?.removeOnItemTouchListener(it) }
        swipe = null
        profile?.detachSwipe()
    }

    /** 由代码切到某个标签（资料页点了 CV，要回到列表那一页），走的还是点标签那条路径。 */
    fun select(index: Int) {
        val tabs = tabs ?: return
        if (index != currentTab) tabs.getTabAt(index)?.select()
    }

    /** 当前标签的序号变化后把新页交给页面，并把列表回到顶部。 */
    private fun applyTab(index: Int) {
        currentTab = index
        onSelect(index)
        recycler?.scrollToPosition(0)
    }

    private fun swapBy(delta: Int) {
        val tabs = tabs ?: return
        val target = (currentTab + delta).coerceIn(0, titles.lastIndex)
        if (target != currentTab) tabs.getTabAt(target)?.select()
    }
}
