/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StatsFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.stats

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.R as AppCompatR
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import com.google.android.material.R as MaterialR
import com.google.android.material.chip.Chip
import com.google.android.material.tabs.TabLayout
import com.google.android.material.transition.MaterialFadeThrough
import dagger.hilt.android.AndroidEntryPoint
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentStatsBinding
import org.oxycblt.auxio.databinding.ItemStatsRankBinding
import org.oxycblt.auxio.playback.formatDurationSecs
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.applySafeReadingInsets
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.systemBarInsetsCompat

/** Which board the ranking card draws; the ordinal is also the tab index. */
private enum class StatsBoard(val labelRes: Int) {
    CIRCLES(R.string.lbl_album_artists),
    CVS(R.string.lbl_stats_cvs),
    ALBUMS(R.string.lbl_albums),
    TRACKS(R.string.lbl_stats_board_tracks),
}

/** What the boards are ordered and scaled by. */
private enum class StatsMetric {
    SECONDS,
    PLAYS,
}

/**
 * One rendered row: the two lines of copy, the number at the right, and the two values the bar can
 * measure.
 */
private data class RankRow(
    val title: String,
    val subtitle: String,
    val secondsText: String,
    val seconds: Int,
    val plays: Int,
) {
    fun barValue(metric: StatsMetric): Int = if (metric == StatsMetric.SECONDS) seconds else plays
}

/**
 * A [ViewBindingFragment] that draws the listening statistics page.
 *
 * Everything on it comes from one [ListenStatsSnapshot]. The charts are proportional bars rather
 * than a canvas: the widest board is twenty rows and the tallest histogram is fifty-three columns,
 * which is cheap enough to rebuild on every range change and keeps the peak scaling readable
 * without a custom Drawable.
 */
@AndroidEntryPoint
class StatsFragment : ViewBindingFragment<FragmentStatsBinding>() {
    private val model: StatsViewModel by viewModels()

    /** The board the tab row currently holds. */
    private var board = StatsBoard.CIRCLES

    /** The metric the boards are ordered and scaled by. */
    private var metric = StatsMetric.SECONDS

    /** The board the user opened past the [BOARD_ROWS] default; only one is on screen at a time. */
    private var expandedBoard: StatsBoard? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentStatsBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentStatsBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.statsToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.statsToolbar.menu
            .add(0, MENU_ID_RECAP, 0, R.string.lbl_listening_recap)
            .apply {
                setIcon(R.drawable.ic_share_24)
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
        binding.statsToolbar.refreshMenu()
        binding.statsToolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == MENU_ID_RECAP) {
                if (parentFragmentManager.findFragmentByTag(ListeningRecapDialogFragment.TAG) == null) {
                    ListeningRecapDialogFragment()
                        .show(parentFragmentManager, ListeningRecapDialogFragment.TAG)
                }
                true
            } else {
                false
            }
        }
        binding.statsToolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(left = bars.left, right = bars.right)
            insets
        }
        binding.statsContents.setOnApplyWindowInsetsListener { view, insets ->
            view.applySafeReadingInsets(insets, includeBottom = true)
            insets
        }

        bindRangeChips(binding)
        bindBoardTabs(binding)
        bindMetricChips(binding)
        binding.statsBoardFooter.setOnClickListener {
            expandedBoard = if (expandedBoard == board) null else board
            updateSnapshot(model.snapshot.value)
        }

        collectImmediately(model.range, ::updateRanges)
        collectImmediately(model.snapshot, ::updateSnapshot)
        model.refresh()
    }

    /**
     * The tabs are built in code, not with `<TabItem>`: the theme's default `android:layout` is
     * read as a custom tab view, which would inflate a whole preference page into each one.
     */
    private fun bindBoardTabs(binding: FragmentStatsBinding) {
        for (candidate in StatsBoard.entries) {
            binding.statsBoardTabs.addTab(
                binding.statsBoardTabs.newTab().setText(candidate.labelRes)
            )
        }
        binding.statsBoardTabs.addOnTabSelectedListener(
            object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    board = StatsBoard.entries[tab.position]
                    updateSnapshot(model.snapshot.value)
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit

                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            }
        )
    }

    private fun bindMetricChips(binding: FragmentStatsBinding) {
        for (candidate in StatsMetric.entries) {
            metricChip(binding, candidate).setOnClickListener {
                metric = candidate
                updateSnapshot(model.snapshot.value)
            }
        }
    }

    private fun metricChip(binding: FragmentStatsBinding, metric: StatsMetric): Chip =
        when (metric) {
            StatsMetric.SECONDS -> binding.statsMetricSeconds
            StatsMetric.PLAYS -> binding.statsMetricPlays
        }

    private fun bindRangeChips(binding: FragmentStatsBinding) {
        for (range in ListenRange.entries) {
            rangeChip(binding, range).setOnClickListener { model.updateRange(range) }
        }
    }

    private fun updateRanges(range: ListenRange) {
        val binding = binding ?: return
        for (candidate in ListenRange.entries) {
            rangeChip(binding, candidate).isChecked = candidate == range
        }
    }

    /**
     * The chips are declared in [FragmentStatsBinding]'s XML; this is the tie to a [ListenRange].
     */
    private fun rangeChip(binding: FragmentStatsBinding, range: ListenRange): Chip =
        when (range) {
            ListenRange.Week -> binding.statsRangeWeek
            ListenRange.Month -> binding.statsRangeMonth
            ListenRange.Quarter -> binding.statsRangeQuarter
            ListenRange.HalfYear -> binding.statsRangeHalfYear
            ListenRange.Year -> binding.statsRangeYear
            ListenRange.All -> binding.statsRangeAll
        }

    private fun updateSnapshot(snapshot: ListenStatsSnapshot?) {
        val binding = binding ?: return
        if (snapshot == null) {
            return
        }
        updateHead(snapshot)
        updateCharts(binding, snapshot)
        updateBoards(binding, snapshot)
        updateSources(binding, snapshot)
        updateHeat(binding, snapshot)
    }

    private fun updateHead(snapshot: ListenStatsSnapshot) {
        val binding = requireBinding()
        val seconds = snapshot.listenSeconds
        binding.statsTotalDuration.text =
            seconds?.let { durationText(it) } ?: getString(R.string.stats_no_precise_duration)
        binding.statsTotalDetail.text =
            getString(
                R.string.fmt_stats_detail,
                snapshot.totalListens,
                snapshot.activeDays,
                snapshot.currentStreak,
            )
        // A range with no time shard has no busiest day either; the dash says "not recorded" where
        // "0 min" would say "listened for nothing".
        binding.statsCellMaxDay.text =
            if (seconds == null) NO_VALUE else durationText(snapshot.maxDaySeconds)
        binding.statsCellTracks.text =
            getString(R.string.fmt_stats_cell_tracks, snapshot.tracksHeard)
        binding.statsCellAlbums.text =
            getString(R.string.fmt_stats_cell_albums, snapshot.albumsHeard)
        val share = shareText(snapshot)
        binding.statsCellShare.text = share ?: NO_VALUE
        binding.statsSince.isVisible = snapshot.firstRecordDay != null
        binding.statsSince.text =
            snapshot.firstRecordDay?.let { getString(R.string.fmt_stats_since, it.toString()) }
        binding.statsWeeklyNote.isVisible = snapshot.showWeeklyNote
        binding.statsWeeklyNote.text =
            getString(R.string.stats_weekly_note, snapshot.daysToWeeklyNote)
    }

    /**
     * The share of the whole library this range covers, with one decimal: an integer percent rounds
     * a few hours against a library of a thousand to "0%".
     */
    private fun shareText(snapshot: ListenStatsSnapshot): String? {
        val total = snapshot.listenSeconds
        if (total == null || snapshot.libraryTotalSeconds <= 0) {
            return null
        }
        val tenths = total * 1000L / snapshot.libraryTotalSeconds
        val value =
            if (tenths == 0L) {
                getString(R.string.stats_percent_under)
            } else {
                "${tenths / 10}.${tenths % 10}"
            }
        return getString(R.string.fmt_stats_percent, value)
    }

    private fun updateCharts(binding: FragmentStatsBinding, snapshot: ListenStatsSnapshot) {
        // The aggregate layer picks per-day or per-week columns by how long the range is, so the
        // title has to follow what came back rather than what the range asked for.
        val weekly =
            snapshot.dayBuckets.zipWithNext().firstOrNull()?.let { (first, second) ->
                second.from.minusDays(7L) == first.from
            } ?: false
        binding.statsDailyTitle.setText(
            if (weekly) R.string.lbl_stats_weekly else R.string.lbl_stats_daily
        )
        addBars(binding.statsDailyBars, snapshot.dayBuckets) { it.from.toString().substring(5) }
        binding.statsMonthlyCard.isVisible = snapshot.monthBuckets.size >= 2
        addBars(binding.statsMonthlyBars, snapshot.monthBuckets) { it.from.monthValue.toString() }
    }

    /**
     * A row of bars, one column per bucket scaled against the peak, and a matching row of labels
     * under it. The two rows are kept apart on purpose: text inside the column lifts the shorter
     * bars off the axis. Past [LABEL_LIMIT] columns a date no longer fits in each one, so the
     * labels collapse to the two ends of the range plus the peak's own value.
     */
    private fun addBars(
        container: LinearLayout,
        buckets: List<Bucket>,
        labelOf: (Bucket) -> String,
    ) {
        container.removeAllViews()
        if (buckets.size < 2) {
            return
        }
        val context = requireContext()
        val tiny = context.getDimenPixels(R.dimen.spacing_tiny)
        val accent = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val rawPeak = buckets.maxOf { it.seconds }
        val peakScale = rawPeak.coerceAtLeast(1)
        val peakIndex = if (rawPeak > 0) buckets.indexOfFirst { it.seconds == rawPeak } else -1
        val labelled = buckets.size <= LABEL_LIMIT

        val bars =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
            }
        val labels = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for ((index, bucket) in buckets.withIndex()) {
            val isPeak = peakIndex >= 0 && index == peakIndex
            bars.addView(
                View(context).apply {
                    alpha = if (isPeak) 1f else 0.5f
                    background =
                        GradientDrawable().apply {
                            setColor(accent)
                            cornerRadius = dp(2).toFloat()
                        }
                },
                LinearLayout.LayoutParams(
                        0,
                        dp(4) + dp(BAR_AREA_DP) * bucket.seconds / peakScale,
                        1f,
                    )
                    .apply {
                        marginStart = tiny / 2
                        marginEnd = tiny / 2
                    },
            )
            if (labelled) {
                labels.addView(
                    labelText(labelOf(bucket), isPeak),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
        }
        container.addView(
            bars,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(4) + dp(BAR_AREA_DP),
            ),
        )
        if (labelled) {
            container.addView(labels)
        } else {
            container.addView(chartEnds(buckets, peakIndex, rawPeak, labelOf))
        }
    }

    /** What a dense chart can still say about its axis: the first day, the peak, the last day. */
    private fun chartEnds(
        buckets: List<Bucket>,
        peakIndex: Int,
        peak: Int,
        labelOf: (Bucket) -> String,
    ): LinearLayout =
        LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(labelText(labelOf(buckets.first()), false).apply { gravity = Gravity.START })
            val peakBucket = buckets.getOrNull(peakIndex)
            val centerText =
                if (peakBucket != null && peak > 0) {
                    joinNote(labelOf(peakBucket), durationText(peak))
                } else {
                    ""
                }
            addView(
                labelText(centerText, peakBucket != null && peak > 0).apply {
                    gravity = Gravity.CENTER
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(labelText(labelOf(buckets.last()), false).apply { gravity = Gravity.END })
        }

    private fun labelText(text: String, emphasized: Boolean) =
        smallText(
                text,
                if (emphasized) MaterialR.attr.colorOnSurface else MaterialR.attr.colorOutline,
            )
            .apply {
                maxLines = 1
                gravity = Gravity.CENTER
            }

    private fun updateBoards(binding: FragmentStatsBinding, snapshot: ListenStatsSnapshot) {
        // A recreated view restores the tab and chip state it saved, which can disagree with the
        // fields this fragment kept; the fields win, or the copy would describe another board.
        if (binding.statsBoardTabs.selectedTabPosition != board.ordinal) {
            binding.statsBoardTabs.selectTab(binding.statsBoardTabs.getTabAt(board.ordinal))
        }
        for (candidate in StatsMetric.entries) {
            metricChip(binding, candidate).isChecked = candidate == metric
        }

        val rows = boardRows(board, snapshot).sortedByDescending { it.barValue(metric) }
        binding.statsBoardTitle.text =
            getString(
                R.string.fmt_stats_top_title,
                rows.size.coerceAtMost(ListenStatsSnapshot.TOP_COUNT),
                getString(board.labelRes),
            )
        binding.statsBoardNote.setText(
            if (metric == StatsMetric.SECONDS) R.string.stats_metric_seconds_note
            else R.string.stats_metric_plays_note
        )
        binding.statsBoardNote.setTextColor(
            requireContext()
                .getAttrColorCompat(
                    if (metric == StatsMetric.SECONDS) MaterialR.attr.colorOutline
                    else AppCompatR.attr.colorError
                )
        )

        val container = binding.statsBoardRows
        container.removeAllViews()
        if (rows.isEmpty()) {
            container.addView(boardEmptyNote())
            binding.statsBoardFooter.isVisible = false
            return
        }
        val peak = rows.maxOf { it.barValue(metric) }.coerceAtLeast(1)
        val shown =
            if (expandedBoard == board) rows.take(ListenStatsSnapshot.TOP_COUNT)
            else rows.take(BOARD_ROWS)
        for ((idx, row) in shown.withIndex()) {
            container.addView(rankRow(row, metric, peak, rank = idx + 1))
        }
        binding.statsBoardFooter.isVisible = rows.size > BOARD_ROWS
        binding.statsBoardFooter.setText(
            if (expandedBoard == board) R.string.lbl_stats_collapse else R.string.lbl_stats_view_all
        )
    }

    private fun boardRows(board: StatsBoard, snapshot: ListenStatsSnapshot): List<RankRow> =
        when (board) {
            StatsBoard.CIRCLES,
            StatsBoard.CVS -> {
                val entries =
                    when (board) {
                        StatsBoard.CIRCLES -> snapshot.topCircles
                        else -> snapshot.topCvs
                    }
                entries.map { entry ->
                    RankRow(
                        title = entry.label,
                        subtitle =
                            joinNote(
                                getString(R.string.fmt_stats_plays, entry.plays),
                                getString(R.string.fmt_stats_albums_heard, entry.albumsHeard),
                            ),
                        secondsText = durationText(entry.seconds),
                        seconds = entry.seconds,
                        plays = entry.plays,
                    )
                }
            }
            StatsBoard.ALBUMS ->
                snapshot.topAlbums.map { entry ->
                    // The two-track gate is the page's, not the aggregate's: a one-track album is
                    // fully heard by playing that one track, which is not worth a fraction.
                    val coverage =
                        if (entry.tracksTotal >= COVERAGE_MIN_TRACKS) {
                            getString(
                                R.string.fmt_stats_album_coverage,
                                entry.tracksHeard,
                                entry.tracksTotal,
                            )
                        } else {
                            null
                        }
                    RankRow(
                        title = entry.label,
                        subtitle =
                            joinNote(getString(R.string.fmt_stats_plays, entry.plays), coverage),
                        secondsText = durationText(entry.seconds),
                        seconds = entry.seconds,
                        plays = entry.plays,
                    )
                }
            StatsBoard.TRACKS ->
                snapshot.topTracks.map { track ->
                    val heard = track.seconds.toLong().formatDurationSecs(true)
                    RankRow(
                        title = track.title,
                        subtitle =
                            joinNote(
                                getString(R.string.fmt_stats_plays, track.plays),
                                if (track.durationSeconds > 0) {
                                    getString(
                                        R.string.fmt_stats_track_heard,
                                        heard,
                                        track.durationSeconds.toLong().formatDurationSecs(true),
                                    )
                                } else {
                                    heard
                                },
                            ),
                        secondsText = durationText(track.seconds),
                        seconds = track.seconds,
                        plays = track.plays,
                    )
                }
        }

    private fun boardEmptyNote(): TextView =
        smallText(getString(R.string.stats_board_empty), MaterialR.attr.colorOutline).apply {
            setPadding(
                requireContext().getDimenPixels(R.dimen.spacing_medium),
                0,
                requireContext().getDimenPixels(R.dimen.spacing_medium),
                0,
            )
        }

    /**
     * Also draws the two source rows: a source is just a board entry whose label we already know.
     */
    private fun rankRow(
        row: RankRow,
        metric: StatsMetric,
        peak: Int,
        rank: Int? = null,
    ): View {
        val item = ItemStatsRankBinding.inflate(layoutInflater, null, false)
        item.statsRankIndex.isVisible = rank != null
        if (rank != null) {
            item.statsRankIndex.text = rank.toString()
        }
        item.statsRankTitle.text = row.title
        item.statsRankSubtitle.text = row.subtitle
        item.statsRankSubtitle.isVisible = row.subtitle.isNotBlank()
        item.statsRankSeconds.text = row.secondsText
        val ratio = if (peak <= 0) 0f else row.barValue(metric).toFloat() / peak
        item.statsRankBarFill.layoutParams =
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, ratio)
        item.statsRankBarRest.layoutParams =
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f - ratio)
        return item.root
    }

    private fun updateSources(binding: FragmentStatsBinding, snapshot: ListenStatsSnapshot) {
        // The same one-decimal share the head cell shows; an integer percent reads as "0%" against
        // a library of a thousand hours, and a library that is still indexing has no total at all.
        val share = shareText(snapshot)
        binding.statsCoverage.isVisible = share != null
        share?.let { binding.statsCoverage.text = getString(R.string.fmt_stats_library_share, it) }
        val peak = maxOf(snapshot.localSeconds, snapshot.webdavSeconds).coerceAtLeast(1)
        binding.statsSourceBars.removeAllViews()
        binding.statsSourceBars.addView(
            rankRow(
                sourceRow(
                    R.string.lbl_stats_source_local,
                    snapshot.localSeconds,
                    snapshot.localPlays,
                ),
                StatsMetric.SECONDS,
                peak,
            )
        )
        binding.statsSourceBars.addView(
            rankRow(
                sourceRow(
                    R.string.lbl_stats_source_webdav,
                    snapshot.webdavSeconds,
                    snapshot.webdavPlays,
                ),
                StatsMetric.SECONDS,
                peak,
            )
        )
    }

    private fun sourceRow(labelRes: Int, seconds: Int, plays: Int) =
        RankRow(
            title = getString(labelRes),
            subtitle = getString(R.string.fmt_stats_plays, plays),
            secondsText = durationText(seconds),
            seconds = seconds,
            plays = plays,
        )

    private fun updateHeat(binding: FragmentStatsBinding, snapshot: ListenStatsSnapshot) {
        val context = requireContext()
        val container = binding.statsHeatRows
        container.removeAllViews()
        val peak = snapshot.weekHours.max().coerceAtLeast(1)
        val accent = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val idle = context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerHigh).defaultColor
        val cellHeight = context.getDimenPixels(R.dimen.size_stats_heat_cell)
        val gap = context.getDimenPixels(R.dimen.spacing_tiny) / 4

        container.addView(heatAxisRow())
        val days = weekdayLabels()
        for (day in 0 until DAYS_IN_WEEK) {
            val row =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
            row.addView(weekdayLabel(days[day]))
            for (hour in 0 until HOURS_IN_DAY) {
                val count = snapshot.weekHours[day * HOURS_IN_DAY + hour]
                row.addView(
                    View(context).apply {
                        background =
                            GradientDrawable().apply {
                                setColor(
                                    if (count == 0) {
                                        idle
                                    } else {
                                        Color.argb(
                                            (70 + 185 * count / peak).coerceAtMost(255),
                                            Color.red(accent),
                                            Color.green(accent),
                                            Color.blue(accent),
                                        )
                                    }
                                )
                                cornerRadius = dp(2).toFloat()
                            }
                    },
                    LinearLayout.LayoutParams(0, cellHeight, 1f).apply {
                        marginStart = gap
                        marginEnd = gap
                    },
                )
            }
            container.addView(row)
        }
    }

    /** The hour axis has to use the same weighted columns as the cells, or the two drift apart. */
    private fun heatAxisRow(): View {
        val row =
            LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        row.addView(weekdayLabel(""))
        for (hour in 0 until HOURS_IN_DAY) {
            row.addView(
                smallText(if (hour % 6 == 0) hour.toString() else "", MaterialR.attr.colorOutline),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        return row
    }

    /** The weekday column is a fixed width so the twenty-four weighted cells stay equal. */
    private fun weekdayLabel(text: String): TextView =
        smallText(text, MaterialR.attr.colorOutline).apply {
            gravity = Gravity.CENTER
            maxWidth = dp(WEEKDAY_LABEL_DP)
        }

    /**
     * Sunday-first names for the heat grid's axis column. Chinese CLDR renders every narrow weekday
     * as「星期」, which a one-glyph column then collapses into seven identical rows, so fall back to
     * the short forms (周日, 周一) whenever the narrow ones are not distinguishable.
     */
    private fun weekdayLabels(): List<String> {
        val locale = Locale.getDefault()
        val days =
            (0 until DAYS_IN_WEEK).map { DayOfWeek.of(if (it == 0) DayOfWeek.SUNDAY.value else it) }
        val narrow = days.map { it.getDisplayName(TextStyle.NARROW, locale) }
        return if (narrow.distinct().size == narrow.size) {
            narrow
        } else {
            days.map { it.getDisplayName(TextStyle.SHORT, locale) }
        }
    }

    private fun smallText(text: String, colorAttr: Int): TextView {
        val context = requireContext()
        return TextView(context).apply {
            setTextAppearance(R.style.TextAppearance_Auxio_LabelSmall)
            setTextColor(context.getAttrColorCompat(colorAttr))
            this.text = text
        }
    }

    private fun durationText(seconds: Int): String =
        if (seconds < SECONDS_IN_HOUR) {
            getString(R.string.fmt_stats_duration_minutes, seconds / SECONDS_IN_MINUTE)
        } else {
            getString(
                R.string.fmt_stats_duration_hours_minutes,
                seconds / SECONDS_IN_HOUR,
                (seconds % SECONDS_IN_HOUR) / SECONDS_IN_MINUTE,
            )
        }

    private fun joinNote(vararg parts: String?): String =
        parts.filter { !it.isNullOrBlank() }.joinToString(separator = " · ")

    private fun dp(value: Int) = (value * requireContext().resources.displayMetrics.density).toInt()

    private companion object {
        const val MENU_ID_RECAP = 0x7F0A9010
        /** Placeholder for a head cell whose value the range cannot answer. */
        const val NO_VALUE = "—"

        /** Rows each board draws before the「查看全部」footer appears. */
        const val BOARD_ROWS = 5

        /** Albums smaller than this are not worth a「已听 k/n 首」fraction. */
        const val COVERAGE_MIN_TRACKS = 2

        /** The tallest bar in a chart, in dp. */
        const val BAR_AREA_DP = 44

        /** Columns a bar chart may still put a label under; past this the row is too narrow. */
        const val LABEL_LIMIT = 12

        /** Room for the widest weekday name the axis can produce (周日, Sun). */
        const val WEEKDAY_LABEL_DP = 26
        const val DAYS_IN_WEEK = 7
        const val HOURS_IN_DAY = 24
        const val SECONDS_IN_MINUTE = 60
        const val SECONDS_IN_HOUR = 3600
    }
}
