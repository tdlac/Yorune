/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinCard.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav.doujin

import android.content.Context
import androidx.core.view.isVisible
import java.util.Locale
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ViewDoujinCardBinding
import org.oxycblt.auxio.list.sort.SortBasis

/**
 * How much of one circle the library holds, as shown under the work's own dates and price.
 *
 * @param name The circle's display name.
 * @param albumCount Works of that circle present in the library, including the current album.
 * @param spendJpy Sum of [DoujinMeta.spendJpy] over those works.
 * @param estimated True when at least one of them contributes its list price rather than a payment.
 */
data class CircleSummary(
    val name: String,
    val albumCount: Int,
    val spendJpy: Int,
    val estimated: Boolean,
)

/** The DLsite block of the album page. The 按作品号抓取 entry next to it is wired by the page. */
object DoujinCard {

    fun bind(
        card: ViewDoujinCardBinding,
        context: Context,
        meta: DoujinMeta,
        summary: CircleSummary?,
        onReadFull: () -> Unit = {},
        onEditPaid: (() -> Unit)? = null,
        paidPending: Boolean = false,
    ) {
        card.doujinProduct.text = meta.productId
        // 判不准就整块不显示：DLsite 的 API 给每个译制版回 on_sale=0，一律标成「已下架」比留白更糟
        card.doujinSale.isVisible = meta.onSale != null
        if (meta.onSale != null) {
            card.doujinSale.setText(
                if (meta.onSale == true) R.string.lbl_doujin_on_sale
                else R.string.lbl_doujin_sale_ended
            )
        }
        card.doujinPrices.text = priceLine(context, meta, paidPending)
        // 实付金额只有 PC 能填，手机端补一个入口；已录过就变成「修改」
        card.doujinEditPaid.isVisible = onEditPaid != null
        if (onEditPaid != null) {
            card.doujinEditPaid.setText(
                if (meta.paidJpy != null) {
                    R.string.lbl_doujin_edit_paid_change
                } else {
                    R.string.lbl_doujin_edit_paid
                }
            )
            card.doujinEditPaid.setOnClickListener { onEditPaid() }
            // 价格行也能点：录入入口那几个字太窄，手指常常差一点点
            card.doujinPrices.setOnClickListener { onEditPaid() }
        } else {
            card.doujinEditPaid.setOnClickListener(null)
            card.doujinPrices.setOnClickListener(null)
        }
        card.doujinRelated.isVisible = summary != null && summary.albumCount > 0
        if (summary != null) {
            card.doujinRelated.text = summaryLine(context, summary)
        }
        bindCast(card, context, meta)
        bindBody(card, meta, onReadFull)
        card.doujinActionsRow.isVisible = card.doujinEditPaid.isVisible || card.doujinFetch.isVisible
    }

    /**
     * The characters, on their own line: who the story is about is the first thing the user wants
     * from a 音声 page, and it is the one part of the body the PC could not keep structured.
     */
    private fun bindCast(card: ViewDoujinCardBinding, context: Context, meta: DoujinMeta) {
        val names =
            meta.castNames
                .filter { it.isNotBlank() }
                .distinctBy { personIdentityKey(it) }
        card.doujinCast.isVisible = names.isNotEmpty()
        if (names.isNotEmpty()) {
            card.doujinCast.text =
                context.getString(R.string.fmt_doujin_cast, names.joinToString("・"))
        }
    }

    /**
     * The header is a collapsing toolbar, so the preview keeps a fixed height and the rest of the
     * text is read on a surface that scrolls.
     */
    private fun bindBody(card: ViewDoujinCardBinding, meta: DoujinMeta, onReadFull: () -> Unit) {
        val body = meta.preview?.text.orEmpty()
        card.doujinBody.text = body
        card.doujinBody.isVisible = body.isNotBlank()
        card.doujinBody.maxLines = PREVIEW_LINES
        val longEnoughToNeedIt = body.length > PREVIEW_CHARS || meta.sections.size > 1
        card.doujinToggle.isVisible = longEnoughToNeedIt
        if (longEnoughToNeedIt) {
            card.doujinToggle.setOnClickListener { onReadFull() }
        } else {
            card.doujinToggle.setOnClickListener(null)
        }
    }

    /** Dates first, then what was paid, with the estimate called out instead of hidden. */
    private fun priceLine(context: Context, meta: DoujinMeta, paidPending: Boolean): String {
        val parts = ArrayList<String>(4)
        val release = SortBasis.displayStoreDate(meta.releaseDate)
        val purchased = SortBasis.displayStoreDate(meta.purchaseDate)
        if (release.isNotBlank()) {
            parts.add(context.getString(R.string.fmt_doujin_release, release))
        }
        if (purchased.isNotBlank()) {
            parts.add(context.getString(R.string.fmt_doujin_purchased, purchased))
        }
        when {
            meta.paidJpy != null ->
                parts.add(
                    context.getString(
                        // 还没写进云盘的那一笔要标出来，不然用户以为已经同步了
                        if (paidPending) R.string.fmt_doujin_paid_pending
                        else R.string.fmt_doujin_paid,
                        jpy(meta.paidJpy),
                    )
                )
            meta.isFree -> parts.add(context.getString(R.string.lbl_doujin_free))
            meta.officialPriceJpy != null ->
                parts.add(
                    context.getString(R.string.fmt_doujin_list_price, jpy(meta.officialPriceJpy))
                )
        }
        return parts.joinToString(" · ")
    }

    private fun summaryLine(context: Context, summary: CircleSummary): String {
        val resId =
            if (summary.estimated) R.string.fmt_doujin_circle_estimated
            else R.string.fmt_doujin_circle
        return context.getString(resId, summary.name, summary.albumCount, jpy(summary.spendJpy))
    }

    /** Grouping (1,500) comes from the locale, which a hand-rolled separator would get wrong. */
    private fun jpy(amount: Int): String = String.format(Locale.getDefault(), "%,d", amount)

    private const val PREVIEW_CHARS = 120
    private const val PREVIEW_LINES = 3
}
