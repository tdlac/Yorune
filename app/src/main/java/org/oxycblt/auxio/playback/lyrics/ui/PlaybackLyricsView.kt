/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackLyricsView.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.lyrics.ui

import android.content.Context
import android.graphics.Outline
import android.graphics.RectF
import android.util.AttributeSet
import android.util.Log
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.shape.ShapeAppearanceModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.util.getDimenPixels

@AndroidEntryPoint
class PlaybackLyricsView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleRes: Int = 0) :
    FrameLayout(context, attrs, defStyleRes) {

    @Inject lateinit var uiSettings: UISettings

    private val rootContainer: View
    private val recyclerView: RecyclerView
    private val loadingContainer: View
    private val emptyView: TextView
    private val closeButton: View
    private val expandButton: View
    private val languageButton: com.google.android.material.button.MaterialButton
    private val layoutManager: LinearLayoutManager
    private val adapter: LyricAdapter

    private var currentLyric: Lyric? = null
    private var lastCurrentLine: LyricLine? = null
    private var isLoading = false
    private var isUserScrolling = false
    private lateinit var scrollController: LyricScrollController

    var onLyricClicked: ((LyricLine) -> Unit)? = null
    var onLanguageButtonClicked: (() -> Unit)? = null
    var showCloseButton: Boolean = true
        set(value) {
            field = value
            updateCornerButtons()
        }
    var onBackgroundClicked: (() -> Unit)? = null
        set(value) {
            field = value
            updateCornerButtons()
        }
    var onLyricsLongClicked: (() -> Unit)? = null
        set(value) {
            field = value
            updateCornerButtons()
        }

    init {
        LayoutInflater.from(context).inflate(R.layout.view_playback_lyrics, this, true)

        rootContainer = findViewById(R.id.lyrics_root_container)
        recyclerView = findViewById(R.id.lyrics_recycler)
        loadingContainer = findViewById(R.id.lyrics_loading_container)
        emptyView = findViewById(R.id.lyrics_empty_view)
        closeButton = findViewById(R.id.lyrics_close_button)
        expandButton = findViewById(R.id.lyrics_expand_button)
        languageButton = findViewById(R.id.lyrics_language_button)
        languageButton.setOnClickListener { onLanguageButtonClicked?.invoke() }
        expandButton.setOnClickListener { onLyricsLongClicked?.invoke() }

        layoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
        recyclerView.layoutManager = layoutManager
        scrollController = LyricScrollController(recyclerView, layoutManager)

        // 默认显示兜底空状态，防止两者同时为 GONE 的死锁
        recyclerView.isVisible = false
        emptyView.isVisible = true
        closeButton.isVisible = false

        clipToOutline = true
        outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val cornerScale =
                        if (::uiSettings.isInitialized) uiSettings.cornerScale
                        else org.oxycblt.auxio.ui.CornerScale.DEFAULT
                    if (
                        cornerScale != org.oxycblt.auxio.ui.CornerScale.NONE &&
                            view.width > 0 &&
                            view.height > 0
                    ) {
                        val baseRadius =
                            ShapeAppearanceModel.builder(
                                    context,
                                    com.google.android.material.R.style
                                        .ShapeAppearance_Material3_Corner_ExtraLarge,
                                    0,
                                )
                                .build()
                                .topLeftCornerSize
                                .getCornerSize(
                                    RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                                )
                        val maxRadius = minOf(view.width, view.height) / 2f
                        val radius = cornerScale.scaleRadius(baseRadius, maxRadius)
                        outline.setRoundRect(0, 0, view.width, view.height, radius)
                    } else {
                        outline.setRect(0, 0, view.width, view.height)
                    }
                }
            }

        adapter = LyricAdapter { line ->
            // 点行即表态「跟着这里看」，交还给自动跟读。
            isUserScrolling = false
            onLyricClicked?.invoke(line)
            val index = currentLyric?.lines?.indexOfFirst { it.timeMs == line.timeMs } ?: -1
            if (index >= 0) {
                scrollController.followTo(index) { applyHighlight(index) }
            }
        }
        recyclerView.adapter = adapter

        // 用户拖动期间不抢列表；只有当前行彻底滑出视口后才悄悄恢复跟读。
        recyclerView.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        isUserScrolling = true
                        scrollController.stop()
                    }
                }
            }
        )

        // 点击空白处切回封面：自身容器、空状态视图、背景容器、关闭按钮
        isClickable = true
        isFocusable = true
        setOnClickListener { onBackgroundClicked?.invoke() }
        rootContainer.setOnClickListener { onBackgroundClicked?.invoke() }
        loadingContainer.setOnClickListener { onBackgroundClicked?.invoke() }
        emptyView.setOnClickListener { onBackgroundClicked?.invoke() }
        closeButton.setOnClickListener { onBackgroundClicked?.invoke() }

        val longClickListener = OnLongClickListener {
            onLyricsLongClicked?.invoke()
            true
        }
        setOnLongClickListener(longClickListener)
        rootContainer.setOnLongClickListener(longClickListener)
        loadingContainer.setOnLongClickListener(longClickListener)
        emptyView.setOnLongClickListener(longClickListener)

        // 通过手势监听器捕获 RecyclerView 空白区域（如垂直 padding 或行间隙）的轻触单击与长按
        val gestureDetector =
            GestureDetector(
                context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onLongPress(e: MotionEvent) {
                        onLyricsLongClicked?.invoke()
                    }

                    override fun onSingleTapUp(e: MotionEvent): Boolean {
                        if (!isUserScrolling) {
                            val child = recyclerView.findChildViewUnder(e.x, e.y)
                            if (child == null) {
                                Log.d(
                                    "LyricUI",
                                    "Single tap on blank area detected, dismissing lyrics",
                                )
                                onBackgroundClicked?.invoke()
                                return true
                            }
                        }
                        return false
                    }
                },
            )

        recyclerView.addOnItemTouchListener(
            object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    gestureDetector.onTouchEvent(e)
                    return false
                }

                override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
                    gestureDetector.onTouchEvent(e)
                }
            }
        )

        // 动态计算顶部和底部内边距，确保第一行和最后一行都可以完美垂直居中
        addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val height = bottom - top
            if (height > 0) {
                val approxItemHalfHeight = context.getDimenPixels(R.dimen.spacing_large)
                val verticalPadding = (height / 2 - approxItemHalfHeight).coerceAtLeast(0)
                if (recyclerView.paddingTop != verticalPadding) {
                    recyclerView.setPadding(0, verticalPadding, 0, verticalPadding)
                }
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        Log.d("LyricUI", "LyricsView measured size: ${w}x${h}, visibility: $visibility")
        invalidateOutline()
    }

    fun setLanguageBadge(label: String?) {
        if (label.isNullOrBlank()) {
            languageButton.isVisible = false
        } else {
            languageButton.text = label
            languageButton.isVisible = true
        }
    }

    fun setLoading(loading: Boolean) {
        if (isLoading == loading) return
        isLoading = loading
        updateContentState()
    }

    private fun updateCornerButtons() {
        val showClose = showCloseButton && onBackgroundClicked != null
        closeButton.isVisible = showClose
        val hasLines = !currentLyric?.lines.isNullOrEmpty()
        expandButton.isVisible = onLyricsLongClicked != null && hasLines && !isLoading
        val lp = expandButton.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            val baseMargin = (10 * resources.displayMetrics.density).toInt()
            val offsetMargin = (54 * resources.displayMetrics.density).toInt()
            val targetEnd = if (showClose) offsetMargin else baseMargin
            if (lp.marginEnd != targetEnd) {
                lp.marginEnd = targetEnd
                expandButton.layoutParams = lp
            }
        }
    }

    private fun updateContentState() {
        val hasLines = !currentLyric?.lines.isNullOrEmpty()
        recyclerView.isVisible = hasLines
        loadingContainer.isVisible = !hasLines && isLoading
        emptyView.isVisible = !hasLines && !isLoading
        updateCornerButtons()
    }

    fun setLyric(lyric: Lyric?, currentLine: LyricLine? = lastCurrentLine) {
        currentLyric = lyric
        if (currentLine != null) {
            lastCurrentLine = currentLine
        }
        val lines = lyric?.lines
        Log.d("LyricUI", "setLyric called, lines size: ${lines?.size}, isNull: ${lyric == null}")

        if (lines.isNullOrEmpty()) {
            adapter.setHighlightedIndex(-1)
            scrollController.setHighlightedIndex(-1)
            adapter.submitList(emptyList())
            updateContentState()
            Log.d(
                "LyricUI",
                "Adapter item count: ${adapter.itemCount}, lines size: ${lines?.size} (empty/loading state: isLoading=$isLoading)",
            )
        } else {
            adapter.submitList(ArrayList(lines)) {
                updateContentState()
                Log.d(
                    "LyricUI",
                    "Adapter item count: ${adapter.itemCount}, lines size: ${lines.size}",
                )
                val targetLine = currentLine ?: lastCurrentLine
                if (targetLine != null) {
                    val idx = findLineIndex(lines, targetLine)
                    if (idx >= 0) {
                        applyHighlight(idx)
                    }
                }
                if (!isUserScrolling) {
                    scrollToCurrentLine()
                }
                scrollController.invalidateDepth()
            }
        }
    }

    fun setCurrentLine(line: LyricLine?) {
        lastCurrentLine = line
        val lines = currentLyric?.lines
        if (lines.isNullOrEmpty() || line == null) {
            adapter.setHighlightedIndex(-1)
            scrollController.setHighlightedIndex(-1)
            return
        }

        val index = findLineIndex(lines, line)

        if (index >= 0) {
            if (adapter.getHighlightedIndex() == index) {
                scrollController.setHighlightedIndex(index)
                return
            }
            if (isUserScrolling && !scrollController.needsTravel(index)) {
                // 用户在读别处，新句就在可见范围内：只点亮，不动列表。
                applyHighlight(index)
                return
            }
            // 新句已经不在布局范围内，继续跟读只能瞬时定位——走同一条「淡出→定位→点亮→淡回」，
            // 不要先点亮再瞬移（plate 会亮在视口另一头）。
            isUserScrolling = false
            scrollController.followTo(index) { applyHighlight(index) }
        }
    }

    private fun findLineIndex(lines: List<LyricLine>, line: LyricLine): Int {
        return lines.indexOf(line).takeIf { it >= 0 }
            ?: lines
                .indexOfFirst { it.timeMs == line.timeMs && it.text == line.text }
                .takeIf { it >= 0 }
            ?: lines.indexOfFirst { it.timeMs == line.timeMs }
    }

    private fun applyHighlight(index: Int) {
        adapter.setHighlightedIndex(index)
        scrollController.setHighlightedIndex(index)
    }

    fun onShow() {
        isUserScrolling = false
        scrollToCurrentLine()
    }

    fun scrollToCurrentLine() {
        val index = adapter.getHighlightedIndex()
        if (index >= 0) {
            scrollController.snapTo(index)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        scrollController.release()
    }
}
