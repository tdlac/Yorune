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
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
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
            group.addView(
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
            )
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
