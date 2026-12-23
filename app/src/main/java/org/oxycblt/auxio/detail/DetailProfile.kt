/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DetailProfile.kt is part of Auxio.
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

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.R as AppCompatR
import androidx.core.content.ContextCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.shape.ShapeAppearanceModel
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.formatArtistDuration
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album

/**
 * 资料标签的内容由代码拼装：艺术家页与社团页都只列已经落盘的 DLsite 抓取结果， 条目既可能是纯文本，也可能是点开专辑或就地套用筛选的入口。
 *
 * 这一页过去只有「小标题 + 同字号文本行」一种排版，几十个条目铺开就是一片墙；现在按 概览、年份分布、可展开分组、标签云四级来搭，层级差靠字号和缩进表达，不再靠重复的计数行。
 */
class DetailProfile(private val context: Context, private val container: LinearLayout) {
    private val spacing = context.getDimenPixels(R.dimen.spacing_small)
    private val tiny = context.getDimenPixels(R.dimen.spacing_tiny)

    /** 标签云里的一个标签：计数写在标签内，点击为空时只显示、不可交互。 */
    data class Tag(val label: String, val count: String? = null, val onClick: (() -> Unit)? = null)

    /** 可展开分组里的一条作品行。 */
    data class GroupEntry(
        val primary: String,
        val secondary: String? = null,
        val onClick: (() -> Unit)? = null,
    )

    /** 分组内部的一个系列块：同系列的作品聚在一块底色里，块头写系列名与张数，可选顺序连播按钮。 */
    data class SeriesBlock(
        val name: String,
        val entries: List<GroupEntry>,
        val onPlay: (() -> Unit)? = null,
    )

    /** 一个可展开分组：社团或系列。badge 区分种类，meta 写年份跨度， 点组头展开/收起下面的作品行；seriesBlocks 是组内按系列聚色的子块。 */
    data class CollapsibleGroup(
        val label: String,
        val badge: String,
        val meta: String? = null,
        val count: Int,
        val badgeEmphasized: Boolean = false,
        val entries: List<GroupEntry>,
        val seriesBlocks: List<SeriesBlock> = emptyList(),
    )

    /** 清空重来；切到资料标签、数据变化或筛选生效时都重新拼一遍。 */
    fun reset() {
        container.removeAllViews()
    }

    /** 这个页面确实没有可展示的资料 —— 比留一片空白说得清楚。 */
    fun showEmpty(@StringRes messageRes: Int) {
        container.addView(
            text(context.getString(messageRes)).apply { setPadding(0, spacing * 2, 0, 0) }
        )
    }

    /** 一组条目的标题，右侧顺带写上这组有多少条，省掉「共 X 个」单独占一行。 */
    fun addHeading(title: CharSequence, count: CharSequence? = null) {
        val row = headingRow(title)
        if (count != null) {
            row.addView(text(count.toString(), colorAttr = MaterialR.attr.colorOutline))
        }
        container.addView(row)
    }

    /** 区块标题那一行：标题吃掉剩余宽度，右侧留给可选的计数。 */
    private fun headingRow(title: CharSequence) =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, spacing * 2, 0, spacing / 2)
            addView(
                text(
                        title.toString(),
                        appearanceRes = R.style.TextAppearance_Auxio_TitleSmall_Emphasized,
                        colorAttr = MaterialR.attr.colorSecondary,
                    )
                    .apply {
                        layoutParams =
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
            )
        }

    /** 概览：整页的总量与时间跨度。用轻量语义卡片托底，放在最前面当这一页的落点。 */
    fun addSummary(primary: String, secondary: String) {
        val surfaceColor =
            context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerLow).defaultColor
        val strokeColor =
            context.getAttrColorCompat(MaterialR.attr.colorOutlineVariant).defaultColor
        container.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background =
                    GradientDrawable().apply {
                        setColor(surfaceColor)
                        setStroke(dp(1), strokeColor)
                        cornerRadius = dp(16).toFloat()
                    }
                setPadding(dp(16), dp(16), dp(16), dp(16))
                layoutParams =
                    LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { topMargin = tiny }
                addView(
                    text(
                        primary,
                        appearanceRes = R.style.TextAppearance_Auxio_BodyLarge,
                        colorAttr = MaterialR.attr.colorOnSurface,
                    )
                )
                if (secondary.isNotBlank()) {
                    addView(
                        text(secondary, colorAttr = MaterialR.attr.colorOnSurfaceVariant).apply {
                            setPadding(0, dp(4), 0, 0)
                        }
                    )
                }
            }
        )
    }

    /**
     * 年份分布：一年一列，柱高按该年张数相对峰值缩放。
     *
     * 只有一年时柱子没有可比性，摘要行里的时间跨度已经把这件事说完了，直接不画。
     */
    fun addHistogram(columns: List<Pair<String, Int>>) {
        if (columns.size < 2) {
            return
        }
        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                setPadding(0, spacing, 0, 0)
            }
        val accent = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val peak = columns.maxOf { it.second }.coerceAtLeast(1)
        for ((label, count) in columns) {
            val column =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            column.addView(
                View(context).apply {
                    alpha = if (count == peak) 1f else 0.5f
                    background =
                        GradientDrawable().apply {
                            setColor(accent)
                            cornerRadius = dp(2).toFloat()
                        }
                },
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(6) + dp(BAR_AREA_DP) * count / peak,
                    )
                    .apply {
                        marginStart = tiny
                        marginEnd = tiny
                    },
            )
            column.addView(text(count.toString(), colorAttr = MaterialR.attr.colorOnSurface))
            column.addView(text(label, colorAttr = MaterialR.attr.colorOutline))
            row.addView(
                column,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        container.addView(row)
    }

    /**
     * 可展开分组列表：组头一行写名字、种类徽章、年份跨度与张数，点一下展开作品明细。
     *
     * 默认全部收起，几十个社团也只占几十行组头；社团组的第一条明细是「查看社团页」 入口，保住原来标签云承担的跳转，作品行本身点开进专辑。
     */
    fun addCollapsibleGroups(groups: List<CollapsibleGroup>) {
        for (group in groups) {
            val body =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    setPadding(spacing, 0, 0, tiny)
                }
            for (block in group.seriesBlocks) {
                body.addView(seriesBlockView(block))
            }
            for (entry in group.entries) {
                body.addView(entryRow(entry.primary, entry.secondary, true, entry.onClick))
            }
            val chevron =
                text("▸", colorAttr = MaterialR.attr.colorOutline).apply { textSize = 10f }
            val header =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, spacing, 0, spacing)
                    isClickable = true
                    background = ripple()
                    addView(
                        chevron,
                        LinearLayout.LayoutParams(dp(14), LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                    addView(
                        text(
                            group.label,
                            appearanceRes = R.style.TextAppearance_Auxio_BodyMedium_Emphasized,
                            colorAttr = MaterialR.attr.colorOnSurface,
                            maxLines = 1,
                        ),
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { marginStart = tiny / 2 },
                    )
                    addView(badge(group.badge, group.badgeEmphasized))
                    if (!group.meta.isNullOrBlank()) {
                        addView(
                            text(group.meta, colorAttr = MaterialR.attr.colorOutline, maxLines = 1)
                                .apply { textSize = 10f },
                            LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                )
                                .apply { marginStart = tiny },
                        )
                    }
                    addView(
                        text(
                            context.getPlural(R.plurals.fmt_album_count, group.count),
                            colorAttr = MaterialR.attr.colorOutline,
                            maxLines = 1,
                        ),
                        LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { marginStart = tiny },
                    )
                    setOnClickListener {
                        val expanded = body.visibility == View.VISIBLE
                        body.visibility = if (expanded) View.GONE else View.VISIBLE
                        chevron.text = if (expanded) "▸" else "▾"
                    }
                }
            container.addView(header)
            container.addView(body)
        }
    }

    /** 种类徽章：强调的用主色容器（社团），其余用中性容器（系列），胶囊形态混排也分得清。 */
    private fun badge(label: String, emphasized: Boolean) =
        text(
                label,
                colorAttr =
                    if (emphasized) MaterialR.attr.colorOnPrimaryContainer
                    else MaterialR.attr.colorOnSurfaceVariant,
            )
            .apply {
                textSize = 10f
                background =
                    GradientDrawable().apply {
                        setColor(
                            context
                                .getAttrColorCompat(
                                    if (emphasized) MaterialR.attr.colorPrimaryContainer
                                    else MaterialR.attr.colorSurfaceContainerHigh
                                )
                                .defaultColor
                        )
                        cornerRadius = dp(999).toFloat()
                    }
                setPadding(dp(8), dp(2), dp(8), dp(2))
            }

    /**
     * 系列子块：统一采用低饱和语义表面卡片 + 1dp 描边，告别高饱和彩虹杂色，
     * 与全站 Editorial MD3 视觉语言保持克制一致。
     */
    private fun seriesBlockView(block: SeriesBlock): View {
        val surfaceColor =
            context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerLow).defaultColor
        val strokeColor =
            context.getAttrColorCompat(MaterialR.attr.colorOutlineVariant).defaultColor
        val accentColor = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background =
                GradientDrawable().apply {
                    setColor(surfaceColor)
                    setStroke(dp(1), strokeColor)
                    cornerRadius = dp(14).toFloat()
                }
            setPadding(dp(12), dp(12), dp(12), dp(8))
            val head =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, 0, dp(4))
                }
            head.addView(
                View(context).apply {
                    background =
                        GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(accentColor)
                        }
                },
                LinearLayout.LayoutParams(dp(6), dp(6)),
            )
            head.addView(
                text(
                    block.name,
                    colorAttr = MaterialR.attr.colorOnSurface,
                    appearanceRes = R.style.TextAppearance_Auxio_BodyMedium_Emphasized,
                    maxLines = 1,
                ),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8)
                },
            )
            head.addView(
                badge(context.getString(R.string.lbl_profile_badge_series), emphasized = false),
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = tiny },
            )
            head.addView(
                text(
                    context.getPlural(R.plurals.fmt_album_count, block.entries.size),
                    colorAttr = MaterialR.attr.colorOutline,
                    maxLines = 1,
                ),
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = tiny },
            )
            block.onPlay?.let { onPlay ->
                head.addView(
                    playSeriesActionChip(onPlay),
                    LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { marginStart = dp(8) },
                )
            }
            addView(head)
            for (entry in block.entries) {
                addView(entryRow(entry.primary, entry.secondary, false, entry.onClick))
            }
            layoutParams =
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { bottomMargin = dp(8) }
        }
    }

    /**
     * 分组标题：比区块标题低一级，左边一条竖线说明「下面几行属于这一组」。
     *
     * @param onClick 非空时整行可点，用来把系列名或专辑名本身也变成入口。
     * @param onPlay 非空时在右侧提供克制的主色顺序连播按钮。
     */
    fun addGroupHeading(
        title: String,
        meta: String? = null,
        onClick: (() -> Unit)? = null,
        onPlay: (() -> Unit)? = null,
    ) {
        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, spacing, 0, tiny)
            }
        row.addView(
            View(context).apply {
                background =
                    GradientDrawable().apply {
                        setColor(
                            context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
                        )
                        cornerRadius = dp(1).toFloat()
                    }
            },
            LinearLayout.LayoutParams(dp(2), dp(13)),
        )
        row.addView(
            text(
                    title,
                    appearanceRes = R.style.TextAppearance_Auxio_BodyMedium_Emphasized,
                    colorAttr =
                        if (onClick != null) AppCompatR.attr.colorPrimary
                        else MaterialR.attr.colorOnSurface,
                    maxLines = 1,
                )
                .apply {
                    layoutParams =
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { marginStart = tiny + tiny / 2 }
                }
        )
        if (!meta.isNullOrBlank()) {
            row.addView(text(meta, colorAttr = MaterialR.attr.colorOutline, maxLines = 1))
        }
        if (onPlay != null) {
            row.addView(
                playSeriesActionChip(onPlay),
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = dp(8) },
            )
        }
        if (onClick != null) {
            row.isClickable = true
            row.background = ripple()
            row.setOnClickListener { onClick() }
        }
        container.addView(row)
    }

    private fun playSeriesActionChip(onPlay: () -> Unit): View =
        text(
                context.getString(R.string.action_play_series),
                colorAttr = AppCompatR.attr.colorPrimary,
                appearanceRes = R.style.TextAppearance_Auxio_LabelSmall,
                maxLines = 1,
            )
            .apply {
                background =
                    GradientDrawable().apply {
                        setColor(
                            context
                                .getAttrColorCompat(MaterialR.attr.colorPrimaryContainer)
                                .defaultColor
                        )
                        cornerRadius = dp(999).toFloat()
                    }
                setPadding(dp(10), dp(4), dp(10), dp(4))
                isClickable = true
                isFocusable = true
                contentDescription = context.getString(R.string.action_play_series)
                setOnClickListener { onPlay() }
            }

    /** 「按作品」视角下用于展示的单张专辑人物分组。 */
    internal data class WorkCharacterGroup<T>(
        val album: T,
        val title: String,
        val shortLine: String,
        val characters: List<CharacterProfileNames>,
        val isCoStarWork: Boolean,
    )

    /** 社团页「本社团的系列」与 CV 页「其他系列」共用的可折叠系列行数据。 */
    internal data class SeriesCardItem(
        val name: String,
        val canonicalWorkCount: Int,
        val yearSpan: String? = null,
        val entries: List<GroupEntry>,
        val onPlay: (() -> Unit)? = null,
    )

    /** CV 页常驻合作社团行展开后的明细负载。 */
    internal data class CircleExpandPayload(
        val openCircleLabel: String,
        val onOpenCircle: () -> Unit,
        val seriesBlocks: List<SeriesBlock>,
        val standaloneEntries: List<GroupEntry>,
    )

    /** 社团资料页常驻合作 CV 横向比例条卡片：支持 Top 6 默认折叠与原地展开全部，点任意行仅就地筛选本社团作品。 */
    internal fun addCvStatsCard(
        stats: List<CircleCvStat>,
        onSelectCv: (String) -> Unit,
        initialLimit: Int = DetailProfileAggregator.DEFAULT_FREQUENT_VISIBLE_LIMIT,
    ) {
        if (stats.isEmpty()) return
        val peak = stats.maxOf { it.workCount }.coerceAtLeast(1)
        val primaryColor = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val trackColor =
            context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerHigh).defaultColor
        val host =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
            }
        var showAll = false

        fun renderCard() {
            host.removeAllViews()
            val card = semanticCardContainer()
            val visible = if (showAll) stats else stats.take(initialLimit)

            visible.forEachIndexed { index, stat ->
                if (index > 0) {
                    card.addView(cardHairlineDivider())
                }
                val row =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                        isClickable = true
                        background = ripple()
                        setOnClickListener { onSelectCv(stat.name) }
                    }

                val topLine =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                topLine.addView(
                    text(
                        stat.name,
                        appearanceRes = R.style.TextAppearance_Auxio_BodyMedium_Emphasized,
                        colorAttr = MaterialR.attr.colorOnSurface,
                        maxLines = 1,
                    ),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                val metricText =
                    context.getString(
                        if (stat.workCount == 1) R.string.fmt_profile_cv_share_one
                        else R.string.fmt_profile_cv_share,
                        stat.workCount,
                        stat.sharePercent,
                    )
                topLine.addView(
                    text(
                        metricText,
                        appearanceRes = R.style.TextAppearance_Auxio_Mono_Semibold,
                        colorAttr = AppCompatR.attr.colorPrimary,
                        maxLines = 1,
                    ),
                    LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { marginStart = dp(12) },
                )
                row.addView(topLine)

                stat.yearSpanLabel?.let { span ->
                    row.addView(
                        text(
                                span,
                                appearanceRes = R.style.TextAppearance_Auxio_Mono,
                                colorAttr = MaterialR.attr.colorOutline,
                                maxLines = 1,
                            )
                            .apply { textSize = 11f },
                        LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { topMargin = dp(2) },
                    )
                }

                row.addView(
                    buildProportionBar(stat.workCount, peak, primaryColor, trackColor),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply {
                        topMargin = dp(8)
                    },
                )
                card.addView(row)
            }

            if (stats.size > initialLimit) {
                card.addView(cardHairlineDivider())
                card.addView(
                    buildCardFooterToggle(
                        label =
                            if (showAll) context.getString(R.string.lbl_profile_collapse)
                            else
                                context.getString(
                                    R.string.fmt_profile_show_all_frequent_cvs,
                                    stats.size,
                                ),
                        onClick = {
                            showAll = !showAll
                            renderCard()
                        },
                    )
                )
            }
            host.addView(card)
        }

        renderCard()
        container.addView(host)
    }

    /** 社团页「本社团的系列」/ CV 页「其他系列」折叠语义卡片：默认每条收起，点行原地展开明细，支持连播按钮与 Top 6 折叠。 */
    internal fun addSeriesCard(
        items: List<SeriesCardItem>,
        initialLimit: Int = DetailProfileAggregator.DEFAULT_FREQUENT_VISIBLE_LIMIT,
    ) {
        if (items.isEmpty()) return
        val host =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
            }
        var showAll = false

        fun renderCard() {
            host.removeAllViews()
            val card = semanticCardContainer()
            val visible = if (showAll) items else items.take(initialLimit)

            visible.forEachIndexed { index, item ->
                if (index > 0) {
                    card.addView(cardHairlineDivider())
                }
                val row =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                        isClickable = true
                        background = ripple()
                    }
                val topLine =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                val chevron =
                    text("▸", colorAttr = MaterialR.attr.colorOutline).apply { textSize = 10f }
                topLine.addView(
                    chevron,
                    LinearLayout.LayoutParams(dp(14), LinearLayout.LayoutParams.WRAP_CONTENT),
                )
                topLine.addView(
                    text(
                        item.name,
                        appearanceRes = R.style.TextAppearance_Auxio_BodyMedium_Emphasized,
                        colorAttr = MaterialR.attr.colorOnSurface,
                        maxLines = 1,
                    ),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                item.onPlay?.let { onPlay ->
                    topLine.addView(
                        playSeriesActionChip(onPlay),
                        LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { marginStart = dp(8) },
                    )
                }
                row.addView(topLine)

                val metaText =
                    listOfNotNull(
                            context.getString(
                                R.string.fmt_profile_work_count_short,
                                item.canonicalWorkCount,
                            ),
                            item.yearSpan,
                        )
                        .joinToString(" · ")
                row.addView(
                    text(
                            metaText,
                            appearanceRes = R.style.TextAppearance_Auxio_Mono,
                            colorAttr = MaterialR.attr.colorOutline,
                            maxLines = 1,
                        )
                        .apply {
                            textSize = 11f
                            setPadding(dp(14), dp(3), 0, 0)
                        }
                )

                val body =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        visibility = View.GONE
                        setPadding(dp(14), dp(8), 0, 0)
                    }
                for (entry in item.entries) {
                    body.addView(compactAlbumLinkRow(entry))
                }
                row.addView(body)

                var expanded = false
                row.setOnClickListener {
                    expanded = !expanded
                    chevron.text = if (expanded) "▾" else "▸"
                    body.visibility = if (expanded) View.VISIBLE else View.GONE
                }
                card.addView(row)
            }

            if (items.size > initialLimit) {
                card.addView(cardHairlineDivider())
                card.addView(
                    buildCardFooterToggle(
                        label =
                            if (showAll) context.getString(R.string.lbl_profile_collapse)
                            else context.getString(R.string.fmt_profile_show_all_series, items.size),
                        onClick = {
                            showAll = !showAll
                            renderCard()
                        },
                    )
                )
            }
            host.addView(card)
        }

        renderCard()
        container.addView(host)
    }

    /**
     * CV 资料页「常驻合作社团」比例条可展开卡片：
     * - 展示合作 ≥ 2 作的常驻社团，每行含年份跨度、Maple Mono 独立作品占比与横向细进度条；
     * - 点整行原地展开「查看社团页」+ 系列子块（带顺序连播）+ 独立作品明细；
     * - 超过 6 个常驻社团时默认收起，点卡片底栏一次展开全部。
     */
    internal fun addFrequentCirclesCard(
        stats: List<ArtistCircleStat<CircleExpandPayload>>,
        initialLimit: Int = DetailProfileAggregator.DEFAULT_FREQUENT_VISIBLE_LIMIT,
    ) {
        if (stats.isEmpty()) return
        val peak = stats.maxOf { it.canonicalWorkCount }.coerceAtLeast(1)
        val primaryColor = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val trackColor =
            context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerHigh).defaultColor
        val host =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
            }
        var showAll = false

        fun renderCard() {
            host.removeAllViews()
            val card = semanticCardContainer()
            val visible = if (showAll) stats else stats.take(initialLimit)

            visible.forEachIndexed { index, stat ->
                if (index > 0) {
                    card.addView(cardHairlineDivider())
                }
                val row =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                        isClickable = true
                        background = ripple()
                    }
                val topLine =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                val chevron =
                    text("▸", colorAttr = MaterialR.attr.colorOutline).apply { textSize = 10f }
                topLine.addView(
                    chevron,
                    LinearLayout.LayoutParams(dp(14), LinearLayout.LayoutParams.WRAP_CONTENT),
                )
                topLine.addView(
                    text(
                        stat.name,
                        appearanceRes = R.style.TextAppearance_Auxio_BodyMedium_Emphasized,
                        colorAttr = MaterialR.attr.colorOnSurface,
                        maxLines = 1,
                    ),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                val metricText =
                    context.getString(
                        if (stat.canonicalWorkCount == 1) R.string.fmt_profile_cv_share_one
                        else R.string.fmt_profile_cv_share,
                        stat.canonicalWorkCount,
                        stat.sharePercent,
                    )
                topLine.addView(
                    text(
                        metricText,
                        appearanceRes = R.style.TextAppearance_Auxio_Mono_Semibold,
                        colorAttr = AppCompatR.attr.colorPrimary,
                        maxLines = 1,
                    ),
                    LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { marginStart = dp(12) },
                )
                row.addView(topLine)

                stat.yearSpanLabel?.let { span ->
                    row.addView(
                        text(
                                span,
                                appearanceRes = R.style.TextAppearance_Auxio_Mono,
                                colorAttr = MaterialR.attr.colorOutline,
                                maxLines = 1,
                            )
                            .apply {
                                textSize = 11f
                                setPadding(dp(14), dp(2), 0, 0)
                            }
                    )
                }

                row.addView(
                    buildProportionBar(stat.canonicalWorkCount, peak, primaryColor, trackColor),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply {
                        marginStart = dp(14)
                        topMargin = dp(8)
                    },
                )

                val body =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        visibility = View.GONE
                        setPadding(dp(14), dp(10), 0, 0)
                    }
                val payload = stat.payload
                body.addView(
                    compactAlbumLinkRow(
                        GroupEntry(payload.openCircleLabel, onClick = payload.onOpenCircle)
                    )
                )
                for (block in payload.seriesBlocks) {
                    body.addView(seriesBlockView(block))
                }
                for (entry in payload.standaloneEntries) {
                    body.addView(compactAlbumLinkRow(entry))
                }
                row.addView(body)

                var expanded = false
                row.setOnClickListener {
                    expanded = !expanded
                    chevron.text = if (expanded) "▾" else "▸"
                    body.visibility = if (expanded) View.VISIBLE else View.GONE
                }
                card.addView(row)
            }

            if (stats.size > initialLimit) {
                card.addView(cardHairlineDivider())
                card.addView(
                    buildCardFooterToggle(
                        label =
                            if (showAll) context.getString(R.string.lbl_profile_collapse)
                            else
                                context.getString(
                                    R.string.fmt_profile_show_all_frequent_circles,
                                    stats.size,
                                ),
                        onClick = {
                            showAll = !showAll
                            renderCard()
                        },
                    )
                )
            }
            host.addView(card)
        }

        renderCard()
        container.addView(host)
    }

    private fun buildProportionBar(
        count: Int,
        peak: Int,
        primaryColor: Int,
        trackColor: Int,
    ): LinearLayout {
        val ratio = (count.toFloat() / peak.coerceAtLeast(1).toFloat()).coerceIn(0.06f, 1f)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background =
                GradientDrawable().apply {
                    setColor(trackColor)
                    cornerRadius = dp(999).toFloat()
                }
            addView(
                View(context).apply {
                    background =
                        GradientDrawable().apply {
                            setColor(primaryColor)
                            cornerRadius = dp(999).toFloat()
                        }
                    alpha = if (count == peak) 1f else 0.72f
                },
                LinearLayout.LayoutParams(0, dp(4), ratio),
            )
            if (ratio < 1f) {
                addView(View(context), LinearLayout.LayoutParams(0, dp(4), 1f - ratio))
            }
        }
    }

    private fun compactAlbumLinkRow(entry: GroupEntry): View {
        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(6), dp(2), dp(6))
                if (entry.onClick != null) {
                    isClickable = true
                    background = ripple()
                    setOnClickListener { entry.onClick.invoke() }
                }
            }
        val col =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
        col.addView(
            text(
                entry.primary,
                colorAttr =
                    if (entry.onClick != null) AppCompatR.attr.colorPrimary
                    else MaterialR.attr.colorOnSurface,
                appearanceRes = R.style.TextAppearance_Auxio_BodySmall,
                maxLines = 1,
            )
        )
        if (!entry.secondary.isNullOrBlank()) {
            col.addView(
                text(
                        entry.secondary,
                        appearanceRes = R.style.TextAppearance_Auxio_Mono,
                        colorAttr = MaterialR.attr.colorOutline,
                        maxLines = 1,
                    )
                    .apply { textSize = 11f }
            )
        }
        row.addView(col)
        if (entry.onClick != null) {
            row.addView(
                text("›", colorAttr = MaterialR.attr.colorOutline).apply { textSize = 14f },
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = dp(6) },
            )
        }
        return row
    }

    /** 轻量二级小标题（如常驻卡片下方的「其余合作（各 1 作）」）。 */
    fun addSubheading(title: CharSequence) {
        container.addView(
            text(
                    title.toString(),
                    appearanceRes = R.style.TextAppearance_Auxio_LabelMedium,
                    colorAttr = MaterialR.attr.colorOnSurfaceVariant,
                    maxLines = 1,
                )
                .apply { setPadding(0, dp(14), 0, dp(4)) }
        )
    }

    /**
     * 可折叠胶囊标签云：长尾 CV 超过 [initialLimit] 位时默认折叠，点击「展开其余 N 位」平滑展开。
     */
    fun addCollapsibleTags(tags: List<Tag>, initialLimit: Int = 12) {
        if (tags.isEmpty()) return
        if (tags.size <= initialLimit) {
            addTags(tags)
            return
        }
        val group = ChipGroup(context)
        val containerColor =
            ColorStateList.valueOf(
                context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerHigh).defaultColor
            )
        val toggleBg =
            ColorStateList.valueOf(
                context.getAttrColorCompat(MaterialR.attr.colorPrimaryContainer).defaultColor
            )
        val toggleFg =
            ColorStateList.valueOf(
                context.getAttrColorCompat(MaterialR.attr.colorOnPrimaryContainer).defaultColor
            )
        val pillShape =
            ShapeAppearanceModel.builder().setAllCornerSizes(dp(999).toFloat()).build()
        var expanded = false

        fun renderChips() {
            group.removeAllViews()
            val shown = if (expanded) tags else tags.take(initialLimit)
            for (tag in shown) {
                group.addView(buildTagChip(tag, containerColor, pillShape))
            }
            val hiddenCount = tags.size - initialLimit
            group.addView(
                Chip(context).apply {
                    id = View.generateViewId()
                    isCheckable = false
                    isClickable = true
                    textSize = 12f
                    shapeAppearanceModel = pillShape
                    chipStrokeWidth = 0f
                    chipBackgroundColor = toggleBg
                    setTextColor(toggleFg)
                    setEnsureMinTouchTargetSize(false)
                    chipMinHeight = dp(34).toFloat()
                    text =
                        if (expanded) {
                            context.getString(R.string.lbl_profile_collapse)
                        } else {
                            context.getString(R.string.fmt_profile_expand_more, hiddenCount)
                        }
                    setOnClickListener {
                        expanded = !expanded
                        renderChips()
                    }
                }
            )
        }
        renderChips()
        container.addView(
            group,
            LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                .apply { topMargin = tiny / 2 },
        )
    }

    /**
     * CV 资料页「登场人物」双视角目录：
     * - 标题人数仅统计可确信归属该 CV 的 [confirmed] 角色，不被多人共演剧里其他声优的角色虚高；
     * - 默认「按角色」：主卡展示 [confirmed] 角色（前 8 位 + 展开全部），纯多人共演角色 [coStarOnly] 收进下方默认折叠的独立子块；
     * - 可切「按作品」：按独立作品分组展示卡司与跳转入口，切换状态经 [onModeChanged] 交由宿主页面持久化。
     */
    internal fun <T> addCharacterDirectory(
        title: CharSequence,
        confirmed: List<MergedArtistCharacter<T>>,
        coStarOnly: List<MergedArtistCharacter<T>>,
        workGroups: List<WorkCharacterGroup<T>>,
        onOpenAlbum: (T) -> Unit,
        initialByCharacter: Boolean = true,
        onModeChanged: (Boolean) -> Unit = {},
        initialLimit: Int = 8,
    ) {
        if (confirmed.isEmpty() && coStarOnly.isEmpty() && workGroups.isEmpty()) return

        var byCharacter = initialByCharacter
        val headerRow = headingRow(title)
        if (confirmed.isNotEmpty()) {
            headerRow.addView(
                text(confirmed.size.toString(), colorAttr = MaterialR.attr.colorOutline).apply {
                    layoutParams =
                        LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { marginEnd = dp(10) }
                }
            )
        }

        val toggleContainer =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(2), dp(2), dp(2))
                background =
                    GradientDrawable().apply {
                        setColor(
                            context
                                .getAttrColorCompat(MaterialR.attr.colorSurfaceContainerHigh)
                                .defaultColor
                        )
                        cornerRadius = dp(999).toFloat()
                    }
            }
        val activeBgColor =
            context.getAttrColorCompat(MaterialR.attr.colorPrimaryContainer).defaultColor
        val activeTextColor =
            context.getAttrColorCompat(MaterialR.attr.colorOnPrimaryContainer).defaultColor
        val inactiveTextColor =
            context.getAttrColorCompat(MaterialR.attr.colorOnSurfaceVariant).defaultColor

        fun makeSegmentTab(labelRes: Int): TextView =
            TextView(context).apply {
                setTextAppearance(R.style.TextAppearance_Auxio_LabelSmall)
                textSize = 11f
                text = context.getString(labelRes)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                isClickable = true
            }

        val tabByChar = makeSegmentTab(R.string.lbl_profile_view_by_character)
        val tabByWork = makeSegmentTab(R.string.lbl_profile_view_by_work)
        toggleContainer.addView(tabByChar)
        toggleContainer.addView(tabByWork)
        headerRow.addView(toggleContainer)
        container.addView(headerRow)

        val bodyHost =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
            }
        container.addView(bodyHost)

        fun styleTabs() {
            val charDrawable =
                if (byCharacter) {
                    GradientDrawable().apply {
                        setColor(activeBgColor)
                        cornerRadius = dp(999).toFloat()
                    }
                } else null
            val workDrawable =
                if (!byCharacter) {
                    GradientDrawable().apply {
                        setColor(activeBgColor)
                        cornerRadius = dp(999).toFloat()
                    }
                } else null
            tabByChar.background = charDrawable
            tabByChar.setTextColor(if (byCharacter) activeTextColor else inactiveTextColor)
            tabByWork.background = workDrawable
            tabByWork.setTextColor(if (!byCharacter) activeTextColor else inactiveTextColor)
        }

        var showAllChars = false
        var showCoStarSection = false
        var showAllWorks = false

        fun renderBody() {
            bodyHost.removeAllViews()
            if (byCharacter) {
                if (confirmed.isNotEmpty()) {
                    bodyHost.addView(
                        buildCharactersCard(
                            characters = confirmed,
                            showAll = showAllChars,
                            initialLimit = initialLimit,
                            onOpenAlbum = onOpenAlbum,
                            onToggleShowAll = {
                                showAllChars = !showAllChars
                                renderBody()
                            },
                        )
                    )
                }
                if (coStarOnly.isNotEmpty()) {
                    bodyHost.addView(
                        buildCoStarDisclosureCard(
                            coStarOnly = coStarOnly,
                            expanded = showCoStarSection,
                            hasMainCardAbove = confirmed.isNotEmpty(),
                            onOpenAlbum = onOpenAlbum,
                            onToggleExpand = {
                                showCoStarSection = !showCoStarSection
                                renderBody()
                            },
                        )
                    )
                }
            } else {
                bodyHost.addView(
                    buildWorkCharactersCard(
                        workGroups = workGroups,
                        showAll = showAllWorks,
                        initialLimit = initialLimit,
                        onOpenAlbum = onOpenAlbum,
                        onToggleShowAll = {
                            showAllWorks = !showAllWorks
                            renderBody()
                        },
                    )
                )
            }
        }

        tabByChar.setOnClickListener {
            if (!byCharacter) {
                byCharacter = true
                onModeChanged(true)
                styleTabs()
                renderBody()
            }
        }
        tabByWork.setOnClickListener {
            if (byCharacter) {
                byCharacter = false
                onModeChanged(false)
                styleTabs()
                renderBody()
            }
        }
        styleTabs()
        renderBody()
    }

    /** 纯多人共演作品登场人物的独立默认折叠子块：与主计数隔离，点一行展开完整列表。 */
    private fun <T> buildCoStarDisclosureCard(
        coStarOnly: List<MergedArtistCharacter<T>>,
        expanded: Boolean,
        hasMainCardAbove: Boolean,
        onOpenAlbum: (T) -> Unit,
        onToggleExpand: () -> Unit,
    ): View {
        val card = semanticCardContainer()
        (card.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
            if (hasMainCardAbove) dp(10) else dp(4)
        val header =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = true
                background = ripple()
                setOnClickListener { onToggleExpand() }
            }
        header.addView(
            text(if (expanded) "▾" else "▸", colorAttr = MaterialR.attr.colorOutline).apply {
                textSize = 10f
            },
            LinearLayout.LayoutParams(dp(14), LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        header.addView(
            text(
                context.getString(R.string.fmt_profile_costar_characters_header, coStarOnly.size),
                appearanceRes = R.style.TextAppearance_Auxio_BodySmall,
                colorAttr = MaterialR.attr.colorOnSurfaceVariant,
                maxLines = 1,
            ),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        card.addView(header)

        if (expanded) {
            val mutedColor =
                context.getAttrColorCompat(MaterialR.attr.colorOnSurfaceVariant).defaultColor
            for (ch in coStarOnly) {
                card.addView(cardHairlineDivider())
                card.addView(
                    buildCharacterRow(
                        ch = ch,
                        mutedColor = mutedColor,
                        showCoStarBadge = false,
                        onOpenAlbum = onOpenAlbum,
                    )
                )
            }
        }
        return card
    }

    private fun <T> buildCharactersCard(
        characters: List<MergedArtistCharacter<T>>,
        showAll: Boolean,
        initialLimit: Int,
        onOpenAlbum: (T) -> Unit,
        onToggleShowAll: () -> Unit,
    ): View {
        val card = semanticCardContainer()
        val visible = if (showAll) characters else characters.take(initialLimit)
        val mutedColor =
            context.getAttrColorCompat(MaterialR.attr.colorOnSurfaceVariant).defaultColor

        visible.forEachIndexed { index, ch ->
            if (index > 0) {
                card.addView(cardHairlineDivider())
            }
            card.addView(
                buildCharacterRow(
                    ch = ch,
                    mutedColor = mutedColor,
                    showCoStarBadge = ch.isCoStarOnly,
                    onOpenAlbum = onOpenAlbum,
                )
            )
        }

        if (characters.size > initialLimit) {
            card.addView(cardHairlineDivider())
            card.addView(
                buildCardFooterToggle(
                    label =
                        if (showAll) context.getString(R.string.lbl_profile_collapse)
                        else context.getString(R.string.fmt_profile_show_all_characters, characters.size),
                    onClick = onToggleShowAll,
                )
            )
        }
        return card
    }

    private fun <T> buildCharacterRow(
        ch: MergedArtistCharacter<T>,
        mutedColor: Int,
        showCoStarBadge: Boolean,
        onOpenAlbum: (T) -> Unit,
    ): View {
        val canExpand = ch.albums.size > 1 || ch.description.isNotBlank()
        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = true
                background = ripple()
            }

        val topLine =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        val chevronView =
            if (canExpand) {
                text("▸", colorAttr = MaterialR.attr.colorOutline).apply { textSize = 10f }
            } else null
        if (chevronView != null) {
            topLine.addView(
                chevronView,
                LinearLayout.LayoutParams(dp(14), LinearLayout.LayoutParams.WRAP_CONTENT),
            )
        }

        val nameSpannable = SpannableStringBuilder(ch.primaryName)
        val firstAlias = ch.aliases.firstOrNull()
        if (!firstAlias.isNullOrBlank() && !ch.primaryName.contains('（') && !ch.primaryName.contains('(')) {
            val start = nameSpannable.length
            nameSpannable.append("（").append(firstAlias).append("）")
            nameSpannable.setSpan(
                ForegroundColorSpan(mutedColor),
                start,
                nameSpannable.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        val nameView =
            TextView(context).apply {
                setTextAppearance(R.style.TextAppearance_Auxio_BodyMedium_Emphasized)
                setTextColor(context.getAttrColorCompat(MaterialR.attr.colorOnSurface))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                text = nameSpannable
            }
        topLine.addView(
            nameView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )

        if (ch.canonicalWorkCount >= 2) {
            topLine.addView(
                badge(
                    context.getString(R.string.fmt_profile_work_count_short, ch.canonicalWorkCount),
                    emphasized = true,
                ),
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = dp(6) },
            )
        }
        if (showCoStarBadge) {
            topLine.addView(
                badge(
                    context.getString(R.string.lbl_profile_badge_costar),
                    emphasized = false,
                ),
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = dp(6) },
            )
        }
        if (!canExpand) {
            topLine.addView(
                text("›", colorAttr = MaterialR.attr.colorOutline).apply { textSize = 14f },
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = dp(6) },
            )
        }
        row.addView(topLine)

        val contentIndent = if (canExpand) dp(14) else 0
        val descView =
            if (ch.description.isNotBlank()) {
                text(
                        ch.description,
                        colorAttr = MaterialR.attr.colorOnSurfaceVariant,
                        appearanceRes = R.style.TextAppearance_Auxio_BodySmall,
                        maxLines = 2,
                    )
                    .apply {
                        setLineSpacing(dp(2).toFloat(), 1f)
                        setPadding(contentIndent, dp(4), 0, 0)
                    }
            } else null
        if (descView != null) {
            row.addView(descView)
        }

        val sourceBase =
            when {
                ch.albums.size > 1 -> {
                    val rawAnchor = ch.seriesLabel ?: ch.albums.first().title
                    val anchor =
                        if (rawAnchor.length > 16) rawAnchor.take(16) + "…" else rawAnchor
                    context.getString(
                        R.string.fmt_profile_character_from_multi,
                        anchor,
                        ch.albums.size,
                    )
                }
                else -> "《${ch.albums.first().title}》"
            }
        val sourceLine = listOfNotNull(sourceBase, ch.yearSpanLabel).joinToString(" · ")
        val sourceView =
            text(sourceLine, colorAttr = MaterialR.attr.colorOutline, maxLines = 1).apply {
                textSize = 11f
                setPadding(contentIndent, dp(4), 0, 0)
            }
        row.addView(sourceView)

        if (canExpand) {
            val expandedBox =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    setPadding(contentIndent, dp(8), 0, 0)
                }
            for (ref in ch.albums) {
                expandedBox.addView(
                    compactAlbumLinkRow(
                        GroupEntry(ref.title, ref.detailLine) { onOpenAlbum(ref.album) }
                    )
                )
            }
            row.addView(expandedBox)

            var isExpanded = false
            row.setOnClickListener {
                isExpanded = !isExpanded
                chevronView?.text = if (isExpanded) "▾" else "▸"
                descView?.maxLines = if (isExpanded) Int.MAX_VALUE else 2
                descView?.ellipsize = if (isExpanded) null else TextUtils.TruncateAt.END
                sourceView.visibility = if (isExpanded) View.GONE else View.VISIBLE
                expandedBox.visibility = if (isExpanded) View.VISIBLE else View.GONE
            }
        } else {
            val targetAlbum = ch.albums.first().album
            row.setOnClickListener { onOpenAlbum(targetAlbum) }
        }
        return row
    }

    private fun <T> buildWorkCharactersCard(
        workGroups: List<WorkCharacterGroup<T>>,
        showAll: Boolean,
        initialLimit: Int,
        onOpenAlbum: (T) -> Unit,
        onToggleShowAll: () -> Unit,
    ): View {
        val card = semanticCardContainer()
        val visible = if (showAll) workGroups else workGroups.take(initialLimit)
        val chipBg =
            ColorStateList.valueOf(
                context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerHigh).defaultColor
            )
        val pillShape =
            ShapeAppearanceModel.builder().setAllCornerSizes(dp(999).toFloat()).build()

        visible.forEachIndexed { index, wg ->
            if (index > 0) {
                card.addView(cardHairlineDivider())
            }
            val block =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
            val head =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    background = ripple()
                    setOnClickListener { onOpenAlbum(wg.album) }
                }
            val titleCol =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams =
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
            titleCol.addView(
                text(
                    wg.title,
                    appearanceRes = R.style.TextAppearance_Auxio_BodyMedium_Emphasized,
                    colorAttr = AppCompatR.attr.colorPrimary,
                    maxLines = 1,
                )
            )
            if (wg.shortLine.isNotBlank()) {
                titleCol.addView(
                    text(
                            wg.shortLine,
                            appearanceRes = R.style.TextAppearance_Auxio_Mono,
                            colorAttr = MaterialR.attr.colorOutline,
                            maxLines = 1,
                        )
                        .apply { textSize = 11f }
                )
            }
            head.addView(titleCol)
            if (wg.isCoStarWork) {
                head.addView(
                    badge(context.getString(R.string.lbl_profile_badge_costar), emphasized = false),
                    LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { marginStart = dp(6) },
                )
            }
            head.addView(
                text("›", colorAttr = MaterialR.attr.colorOutline).apply { textSize = 14f },
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { marginStart = dp(6) },
            )
            block.addView(head)

            val chipGroup = ChipGroup(context).apply { chipSpacingVertical = dp(4) }
            for (ch in wg.characters) {
                chipGroup.addView(
                    buildTagChip(Tag(ch.displayName), chipBg, pillShape)
                )
            }
            block.addView(
                chipGroup,
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { topMargin = dp(6) },
            )
            card.addView(block)
        }

        if (workGroups.size > initialLimit) {
            card.addView(cardHairlineDivider())
            card.addView(
                buildCardFooterToggle(
                    label =
                        if (showAll) context.getString(R.string.lbl_profile_collapse)
                        else context.getString(
                            R.string.fmt_profile_expand_more,
                            workGroups.size - initialLimit,
                        ),
                    onClick = onToggleShowAll,
                )
            )
        }
        return card
    }

    private fun semanticCardContainer(): LinearLayout {
        val surfaceColor =
            context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerLow).defaultColor
        val strokeColor =
            context.getAttrColorCompat(MaterialR.attr.colorOutlineVariant).defaultColor
        val radiusPx = dp(16).toFloat()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background =
                GradientDrawable().apply {
                    setColor(surfaceColor)
                    setStroke(dp(1), strokeColor)
                    cornerRadius = radiusPx
                }
            outlineProvider =
                object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                    }
                }
            clipToOutline = true
            layoutParams =
                LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    .apply { topMargin = dp(4) }
        }
    }

    private fun cardHairlineDivider(): View =
        View(context).apply {
            setBackgroundColor(
                context.getAttrColorCompat(MaterialR.attr.colorOutlineVariant).defaultColor
            )
            alpha = 0.55f
            layoutParams =
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    marginStart = dp(16)
                    marginEnd = dp(16)
                }
        }

    private fun buildCardFooterToggle(label: String, onClick: () -> Unit): View =
        TextView(context).apply {
            setTextAppearance(R.style.TextAppearance_Auxio_LabelLarge)
            textSize = 13f
            setTextColor(context.getAttrColorCompat(AppCompatR.attr.colorPrimary))
            gravity = Gravity.CENTER
            text = label
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            background = ripple()
            setOnClickListener { onClick() }
        }

    private fun buildTagChip(
        tag: Tag,
        containerColor: ColorStateList,
        pillShape: ShapeAppearanceModel,
    ): Chip =
        Chip(context).apply {
            id = View.generateViewId()
            isCheckable = false
            isClickable = tag.onClick != null
            textSize = 13f
            shapeAppearanceModel = pillShape
            chipStrokeWidth = 0f
            chipBackgroundColor = containerColor
            setEnsureMinTouchTargetSize(false)
            chipMinHeight = dp(34).toFloat()
            text =
                if (tag.count != null) {
                    context.getString(R.string.fmt_tag_count, tag.label, tag.count)
                } else {
                    tag.label
                }
            tag.onClick?.let { handler -> setOnClickListener { handler() } }
        }

    /** 标签云：十几个社团或 CV 不再一人一行，计数直接写进标签。 */
    fun addTags(tags: List<Tag>) {
        if (tags.isEmpty()) {
            return
        }
        val group = ChipGroup(context)
        val containerColor =
            ColorStateList.valueOf(
                context.getAttrColorCompat(MaterialR.attr.colorSurfaceContainerHigh).defaultColor
            )
        val pillShape =
            ShapeAppearanceModel.builder().setAllCornerSizes(dp(999).toFloat()).build()
        for (tag in tags) {
            group.addView(buildTagChip(tag, containerColor, pillShape))
        }
        container.addView(
            group,
            LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                .apply { topMargin = tiny / 2 },
        )
    }

    /**
     * 一行条目：主标题加可选的副标题。
     *
     * @param indent 分组成员向左缩进，读起来才挂在上一行的分组标题下面。
     * @param onClick 非空时整行可点，主标题换成强调色并带水波纹，免得留下看不出能点的入口。
     */
    fun addEntry(
        primary: String,
        secondary: String? = null,
        indent: Boolean = false,
        onClick: (() -> Unit)? = null,
    ) {
        container.addView(entryRow(primary, secondary, indent, onClick))
    }

    private fun entryRow(
        primary: String,
        secondary: String?,
        indent: Boolean,
        onClick: (() -> Unit)?,
    ) =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(if (indent) spacing else 0, 0, 0, spacing / 2)
            addView(
                text(
                    primary,
                    if (onClick != null) AppCompatR.attr.colorPrimary
                    else MaterialR.attr.colorOnSurface,
                    maxLines = 1,
                )
            )
            if (!secondary.isNullOrBlank()) {
                addView(text(secondary, maxLines = 1))
            }
            if (onClick != null) {
                isClickable = true
                background = ripple()
                setOnClickListener { onClick() }
            }
        }

    /** 资料页的一行文字：默认正文小字，需要时换字号、颜色并截断。 */
    private fun text(
        text: String,
        colorAttr: Int = MaterialR.attr.colorOnSurfaceVariant,
        appearanceRes: Int = R.style.TextAppearance_Auxio_BodySmall,
        maxLines: Int = Int.MAX_VALUE,
    ) =
        TextView(context).apply {
            setTextAppearance(appearanceRes)
            setTextColor(context.getAttrColorCompat(colorAttr))
            this.maxLines = maxLines
            if (maxLines < Int.MAX_VALUE) {
                ellipsize = TextUtils.TruncateAt.END
            }
            this.text = text
        }

    private fun ripple() =
        TypedValue().let { value ->
            if (
                !context.theme.resolveAttribute(
                    android.R.attr.selectableItemBackground,
                    value,
                    true,
                ) || value.resourceId == 0
            ) {
                return null
            }
            ContextCompat.getDrawable(context, value.resourceId)
        }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        /** 柱状图里最高那根柱子的高度（dp）。 */
        const val BAR_AREA_DP = 52
    }
}

/**
 * 抓取记录里的发售日优先，缺失时退回专辑自身的日期，两者都没有则为空。
 *
 * 年份条和明细行都读它：同一个页面里两处口径不一致，柱子就会跟下面的日期打架。
 */
internal fun Album.profileReleaseDay(): String? =
    DoujinAggregator.metaOf(this)?.releaseDate?.takeIf { it.isNotBlank() }
        ?: dates?.min?.toString()?.takeIf { it.isNotBlank() }

/** 明细行的副行只放短字段：编号、日期、时长。整张专辑名留给主行，不再每行重抄一遍。 */
internal fun Album.profileDetailLine(): String =
    listOfNotNull(
            DoujinAggregator.metaOf(this)?.productId?.takeIf { it.isNotBlank() },
            profileReleaseDay(),
            formatArtistDuration(durationMs),
        )
        .joinToString(" · ")

/** 分组标题右侧的说明，比明细行再短一档：时长在这种位置没有意义。 */
internal fun Album.profileShortLine(): String =
    listOfNotNull(
            DoujinAggregator.metaOf(this)?.productId?.takeIf { it.isNotBlank() },
            profileReleaseDay(),
        )
        .joinToString(" · ")

/** 时间跨度，只有一年时直接写那一年；一年都没有就不显示。 */
internal fun Map<String, Int>.yearSpan(context: Context): String? =
    when (size) {
        0 -> null
        1 -> keys.first()
        else -> context.getString(R.string.fmt_date_range, keys.first(), keys.last())
    }

/** 按发售日排序，没有日期的排到最后但不剔除：年份条只是少一根柱子，明细行还得有它。 */
internal fun List<Album>.sortedByProfileRelease(): List<Album> =
    sortedWith(compareBy({ it.profileReleaseDay() == null }, { it.profileReleaseDay().orEmpty() }))
