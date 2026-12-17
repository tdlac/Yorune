/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FloatingLyricsScrollTest.kt is part of Auxio.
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
import android.content.res.Resources
import android.text.Layout
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.w3c.dom.Element

class FloatingLyricsScrollTest {
    @Test
    fun fallbackScrollRecoversWhenProgressionMovesBeforeItsStart() {
        val context = mockk<Context>()
        val resources = mockk<Resources>()
        every { context.getSystemService(Context.WINDOW_SERVICE) } returns mockk<WindowManager>()
        every { context.resources } returns resources
        every { resources.displayMetrics } returns DisplayMetrics().apply { density = 1f }
        every { context.getString(R.string.lbl_no_lyrics) } returns "An overflowing fallback title"
        val repository = mockk<LyricRepository>()
        every { repository.currentLyricLine } returns MutableStateFlow<LyricLine?>(null)
        every { repository.nextLyricLine } returns MutableStateFlow<LyricLine?>(null)
        val playback = mockk<PlaybackStateManager>()
        val progression = mockk<Progression>()
        var positionMs = 180000L
        every { playback.currentSong } returns null
        every { playback.progression } returns progression
        every { progression.calculateElapsedPositionMs() } answers { positionMs }
        every { progression.isPlaying } returns false

        val root = mockk<View>(relaxed = true)
        val primary = mockk<TextView>(relaxed = true)
        val secondary = mockk<TextView>(relaxed = true)
        val textLayout = mockk<Layout>()
        every { root.findViewById<TextView>(R.id.floating_lyric_primary) } returns primary
        every { root.findViewById<TextView>(R.id.floating_lyric_secondary) } returns secondary
        every { primary.visibility } returns View.VISIBLE
        every { secondary.visibility } returns View.GONE
        every { primary.width } returns 200
        every { primary.layout } returns textLayout
        every { textLayout.lineCount } returns 1
        every { textLayout.getLineLeft(0) } returns 0f
        every { textLayout.getLineRight(0) } returns 600f
        every { textLayout.getParagraphDirection(0) } returns 1
        val frame = slot<Runnable>()
        every { root.post(capture(frame)) } returns true
        val manager =
            FloatingLyricsManager(
                context,
                repository,
                mockk<PlaybackSettings>(relaxed = true),
                playback,
            )
        FloatingLyricsManager::class.java.getDeclaredField("floatingView").apply {
            isAccessible = true
            set(manager, root)
        }

        manager.onIndexMoved(1, manual = false)
        positionMs = 0L
        manager.onProgressionChanged(progression)
        frame.captured.run()
        verify { primary.scrollTo(0, 0) }

        positionMs = 3000L
        manager.onProgressionChanged(progression)
        frame.captured.run()
        verify { primary.scrollTo(48, 0) }
    }

    @Test
    fun floatingLayoutExplicitlyDisablesSingleLineEllipsis() {
        val document =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/layout/view_floating_lyrics.xml"))
        val textViews = document.getElementsByTagName("TextView")
        assertEquals(2, textViews.length)
        for (index in 0 until textViews.length) {
            val textView = textViews.item(index) as Element
            assertEquals("none", textView.getAttribute("android:ellipsize"))
            assertEquals("true", textView.getAttribute("android:singleLine"))
            assertEquals("true", textView.getAttribute("android:scrollHorizontally"))
        }
    }

    @Test
    fun fullscreenCoverIsAmbientBackground() {
        val document =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/layout/dialog_fullscreen_lyrics.xml"))
        // 封面融底：氛围封面铺满整页（match_parent×match_parent，centerCrop），
        // 上面压一层 scrim，歌词视口直接铺满——封面不再占独立布局块。
        val covers = document.getElementsByTagName("org.oxycblt.auxio.image.CoverView")
        val ambient =
            (0 until covers.length)
                .map { covers.item(it) as Element }
                .first { it.getAttribute("android:id") == "@+id/lyric_ambient_cover" }
        assertEquals("match_parent", ambient.getAttribute("android:layout_width"))
        assertEquals("match_parent", ambient.getAttribute("android:layout_height"))
        assertEquals("centerCrop", ambient.getAttribute("android:scaleType"))

        // 压暗 scrim 存在，把封面雾化成氛围底。
        val views = document.getElementsByTagName("View")
        val scrim =
            (0 until views.length)
                .map { views.item(it) as Element }
                .find { it.getAttribute("android:id") == "@+id/lyric_ambient_scrim" }
        assertNotNull(scrim)

        // 展开态覆盖层仍在，fitCenter 完整显示封面。
        val expanded =
            (0 until covers.length)
                .map { covers.item(it) as Element }
                .first { it.getAttribute("android:id") == "@+id/expanded_cover" }
        assertEquals("fitCenter", expanded.getAttribute("android:scaleType"))
    }

    @Test
    fun fullscreenViewportFadesEdgesInsteadOfClippingLines() {
        val document =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/layout/dialog_fullscreen_lyrics.xml"))
        val recycler =
            document.getElementsByTagName("androidx.recyclerview.widget.RecyclerView").item(0)
                as Element
        assertEquals("@+id/fullscreen_lyrics_recycler", recycler.getAttribute("android:id"))
        // 上边界正切过一行字：硬裁比淡化刺眼，靠 fading edge 收口。
        assertEquals("vertical", recycler.getAttribute("android:requiresFadingEdge"))
        assertEquals("false", recycler.getAttribute("android:clipToPadding"))
    }

    @Test
    fun fullscreenSeekUsesThemedProjectSeekBar() {
        val document =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/layout/dialog_fullscreen_lyrics.xml"))
        val seek =
            document.getElementsByTagName("org.oxycblt.auxio.playback.ui.StyledSeekBar").item(0)
                as Element
        assertEquals("@+id/fullscreen_progress", seek.getAttribute("android:id"))

        // StyledSeekBar 内部的 ?attr 取色要落到夜色子树，否则浅色主题下会解析出米色轨道。
        val containers =
            document.getElementsByTagName("androidx.constraintlayout.widget.ConstraintLayout")
        val controls =
            (0 until containers.length)
                .map { containers.item(it) as Element }
                .first { it.getAttribute("android:id") == "@+id/fullscreen_controls" }
        assertEquals("@style/ThemeOverlay.Auxio.Playback", controls.getAttribute("android:theme"))
    }

    @Test
    fun fullscreenLyricRowHasPlateButNoViewAlpha() {
        val document =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/layout/item_fullscreen_lyric_line.xml"))
        // 当前句焦点靠亮底 plate 台阶（带描边外框）+ 字色 + 字重；plate 必须存在。
        val plates = document.getElementsByTagName("LinearLayout")
        val plate =
            (0 until plates.length)
                .map { plates.item(it) as Element }
                .find { it.getAttribute("android:id") == "@+id/fullscreen_lyric_line_plate" }
        assertNotNull(plate)
        assertEquals("@drawable/bg_lyric_line_plate", plate!!.getAttribute("android:background"))
        // 焦点只动 plate 背景的 drawable alpha，不动主歌词 view alpha（否则连字一起淡掉）。
        // 翻译行允许静态 alpha 做弱化，它不参与焦点动画。
        val textViews = document.getElementsByTagName("TextView")
        val mainLine =
            (0 until textViews.length)
                .map { textViews.item(it) as Element }
                .first { it.getAttribute("android:id") == "@+id/fullscreen_lyric_line_text" }
        assertEquals("", mainLine.getAttribute("android:alpha"))
        assertEquals("", plate.getAttribute("android:alpha"))
    }

    @Test
    fun fullscreenLyricRowsUseRedistributableCjkFont() {
        val document =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/layout/item_fullscreen_lyric_line.xml"))
        val textViews = document.getElementsByTagName("TextView")
        assertEquals(2, textViews.length)
        for (index in 0 until textViews.length) {
            // 歌词正文的中文字形只能来自随附 OFL 的子集，不能引用系统厂商字体。
            assertEquals(
                "@font/auxio_lyric_sc_bold",
                (textViews.item(index) as Element).getAttribute("android:fontFamily"),
            )
        }
    }

    @Test
    fun everyBundledFontHasLicenseNotice() {
        // 打进 APK 的字体必须随 GPLv3 分发，并在 licenses/ 与 LICENSES.md 中有对应许可。
        // MiSans 是小米专有许可，不是 OFL；其余字体为 SIL OFL 1.1。
        val licenses =
            mapOf(
                "auxio_lyric_sc_bold.otf" to "NotoSansSC-OFL.txt",
                "maple_mono_regular.ttf" to "MapleMono-OFL.txt",
                "maple_mono_semibold.ttf" to "MapleMono-OFL.txt",
                "marcellus_regular.ttf" to "Marcellus-OFL.txt",
                "misans_regular.ttf" to "MiSans-License.txt",
                "misans_semibold.ttf" to "MiSans-License.txt",
            )
        val bundled = File("src/main/res/font").listFiles()?.map { it.name }?.toSet().orEmpty()
        assertEquals(licenses.keys + setOf("misans.xml", "maple_mono.xml"), bundled)
        for (license in licenses.values.distinct()) {
            assertTrue("Missing $license", File("../licenses/$license").exists())
        }
        // MiSans 许可禁止改编/二次开发；子集化版本约 1 MB，官方原文件约 8 MB。
        // 体积下限守卫，防止有人为了减小 APK 又把官方字体裁成子集。
        for (name in listOf("misans_regular.ttf", "misans_semibold.ttf")) {
            val size = File("src/main/res/font/$name").length()
            assertTrue("$name looks subsetted ($size bytes), use the unmodified official file", size > 7_000_000)
        }
    }

    @Test
    fun fittingTextDoesNotScroll() {
        assertEquals(0, floatingLyricScrollOffset(0, 5000L, 10000L, 24f))
        assertEquals(0, floatingLyricScrollOffset(-100, 5000L, 10000L, 24f))
    }

    @Test
    fun timedLineHoldsBeginningForAtMostOneSecond() {
        assertEquals(0, floatingLyricScrollOffset(400, -500L, 10000L, 24f))
        assertEquals(0, floatingLyricScrollOffset(400, 0L, 10000L, 24f))
        assertEquals(0, floatingLyricScrollOffset(400, 1000L, 10000L, 24f))
        assertEquals(50, floatingLyricScrollOffset(400, 2000L, 10000L, 24f))
    }

    @Test
    fun timedLineReachesMiddleAndKeepsTailVisibleBeforeNextLine() {
        assertEquals(200, floatingLyricScrollOffset(400, 5000L, 10000L, 24f))
        assertEquals(400, floatingLyricScrollOffset(400, 9000L, 10000L, 24f))
        assertEquals(400, floatingLyricScrollOffset(400, 12000L, 10000L, 24f))
    }

    @Test
    fun shortLineDurationStillHasTimeToScroll() {
        assertEquals(0, floatingLyricScrollOffset(300, 100L, 1000L, 24f))
        assertEquals(150, floatingLyricScrollOffset(300, 500L, 1000L, 24f))
        assertEquals(300, floatingLyricScrollOffset(300, 800L, 1000L, 24f))
    }

    @Test
    fun oneMillisecondDurationDoesNotDivideByZero() {
        assertEquals(0, floatingLyricScrollOffset(300, 0L, 1L, 24f))
        assertEquals(300, floatingLyricScrollOffset(300, 1L, 1L, 24f))
    }

    @Test
    fun seekingBackwardRecomputesOffsetWithoutAnimationHistory() {
        assertEquals(350, floatingLyricScrollOffset(400, 8000L, 10000L, 24f))
        assertEquals(50, floatingLyricScrollOffset(400, 2000L, 10000L, 24f))
        assertEquals(0, floatingLyricScrollOffset(400, 0L, 10000L, 24f))
    }

    @Test
    fun resizedTextUsesNewOverflowAtSamePlaybackPosition() {
        assertEquals(200, floatingLyricScrollOffset(400, 5000L, 10000L, 24f))
        assertEquals(300, floatingLyricScrollOffset(600, 5000L, 10000L, 24f))
        assertEquals(0, floatingLyricScrollOffset(0, 5000L, 10000L, 24f))
    }

    @Test
    fun unknownEndUsesReadableSpeedInsteadOfHidingTheTail() {
        assertEquals(0, floatingLyricScrollOffset(400, 1000L, null, 24f))
        assertEquals(48, floatingLyricScrollOffset(400, 3000L, null, 24f))
        assertEquals(400, floatingLyricScrollOffset(400, 30000L, null, 24f))
    }

    @Test
    fun invalidEndUsesFallbackSpeed() {
        assertEquals(48, floatingLyricScrollOffset(400, 3000L, 0L, 24f))
        assertEquals(48, floatingLyricScrollOffset(400, 3000L, -100L, 24f))
    }

    @Test
    fun fallbackSpeedScalesWithScreenDensity() {
        assertEquals(48, floatingLyricScrollOffset(400, 3000L, null, 24f))
        assertEquals(144, floatingLyricScrollOffset(1200, 3000L, null, 72f))
    }

    @Test
    fun realLrcTimingUsesNextTimestampAndSongEndForLastLine() {
        val lyric = LrcParser.parse("[00:10.00]相同歌词\n[00:20.00]相同歌词")
        val current = lyric.findCurrentLine(15000L)!!
        val next = lyric.findNextLine(15000L)!!
        assertEquals(
            200,
            floatingLyricScrollOffset(
                400,
                15000L - current.timeMs,
                next.timeMs - current.timeMs,
                24f,
            ),
        )

        val repeated = lyric.findCurrentLine(20000L)!!
        assertEquals(
            0,
            floatingLyricScrollOffset(400, 20000L - repeated.timeMs, 30000L - repeated.timeMs, 24f),
        )
        assertEquals(
            400,
            floatingLyricScrollOffset(400, 29000L - repeated.timeMs, 30000L - repeated.timeMs, 24f),
        )
    }
}
