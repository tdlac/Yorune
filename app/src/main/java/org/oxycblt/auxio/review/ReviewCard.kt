/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ReviewCard.kt is part of Auxio.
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
 
package org.oxycblt.auxio.review

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.R as AR
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.R as MR
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogReviewEditBinding
import org.oxycblt.auxio.databinding.ViewReviewCardBinding
import org.oxycblt.auxio.ui.applyCenteredModalWindow
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.showToast

/** Render a rating as "4" rather than "4.0" so it stays compact enough for a badge. */
fun formatStars(rating: Float): String =
    if ((rating * 2f) % 2f == 0f) rating.toInt().toString() else rating.toString()

/** The compact "★4.5" label shown on album cards. */
fun ratingBadgeText(rating: Float): String = "★" + formatStars(rating)

/** The [ReviewStore]-backed UI pieces shared by the album page and the song properties dialog. */
object ReviewCard {
    /** Wire a review card to the review of [key], opening the editor when tapped. */
    fun bind(
        card: ViewReviewCardBinding,
        store: ReviewStore,
        key: String,
        title: String,
        host: Fragment,
        compact: Boolean = false,
    ) {
        render(card, store.peek(key), compact)
        val open = { edit(host, store, key, title) { render(card, it, compact) } }
        card.root.setOnClickListener { open() }
        card.reviewEdit.setOnClickListener { open() }
    }

    fun render(card: ViewReviewCardBinding, review: UserReview?, compact: Boolean = false) {
        card.reviewStars.rating = review?.rating ?: 0f
        card.reviewStars.isVisible = review?.isRated == true
        bindDimensionBadge(card.reviewDimCv, R.string.lbl_review_dim_cv, review?.cvRating ?: 0f)
        bindDimensionBadge(
            card.reviewDimScript,
            R.string.lbl_review_dim_script,
            review?.scriptRating ?: 0f,
        )
        bindDimensionBadge(card.reviewDimSe, R.string.lbl_review_dim_se, review?.seRating ?: 0f)
        card.reviewDimensions.isVisible = !compact && review?.hasSubRatings == true
        card.reviewText.text = review?.text.orEmpty()
        card.reviewText.isVisible = !compact && !review?.text.isNullOrBlank()
        card.reviewEmpty.isVisible = !compact && review == null
        card.reviewEdit.setText(
            if (review == null) R.string.lbl_review_write else R.string.lbl_edit
        )
    }

    /** Show the rating/note editor, invoking [onSaved] once the store has been updated. */
    fun edit(
        host: Fragment,
        store: ReviewStore,
        key: String,
        title: String,
        onSaved: (UserReview?) -> Unit = {},
    ) {
        val context = host.context ?: return
        val binding = DialogReviewEditBinding.inflate(LayoutInflater.from(context))
        val existing = store.peek(key)

        binding.reviewEditSubtitle.text = title
        binding.reviewEditSubtitle.isVisible = title.isNotBlank()
        binding.reviewEditText.setText(existing?.text.orEmpty())
        binding.reviewEditDeleteBtn.isVisible = existing != null

        setupDimensionRow(
            context,
            binding.reviewEditStarsOverall,
            binding.reviewEditScoreOverall,
            existing?.rating ?: 0f,
        )
        setupDimensionRow(
            context,
            binding.reviewEditStarsCv,
            binding.reviewEditScoreCv,
            existing?.cvRating ?: 0f,
        )
        setupDimensionRow(
            context,
            binding.reviewEditStarsScript,
            binding.reviewEditScoreScript,
            existing?.scriptRating ?: 0f,
        )
        setupDimensionRow(
            context,
            binding.reviewEditStarsSe,
            binding.reviewEditScoreSe,
            existing?.seRating ?: 0f,
        )

        val dialog = MaterialAlertDialogBuilder(context).setView(binding.root).create()
        dialog.show()
        applyCenteredModalWindow(
            dialog = dialog,
            root = binding.root,
            maxWidthDp = 440,
            widthFraction = 0.92f,
            maxHeightFraction = 0.84f,
            isAlive = { dialog.isShowing },
        )

        fun commit(
            overall: Float,
            text: String,
            cv: Float,
            script: Float,
            se: Float,
        ) {
            host.viewLifecycleOwner.lifecycleScope.launch {
                store.set(key, title, overall, text, cv, script, se)
                val saved = store.peek(key)
                context.showToast(
                    if (saved == null) R.string.lbl_review_removed else R.string.lbl_review_saved
                )
                onSaved(saved)
            }
            dialog.dismiss()
        }

        binding.reviewEditCloseBtn.setOnClickListener { dialog.dismiss() }
        binding.reviewEditCancelBtn.setOnClickListener { dialog.dismiss() }
        binding.reviewEditDeleteBtn.setOnClickListener { commit(0f, "", 0f, 0f, 0f) }
        binding.reviewEditSaveBtn.setOnClickListener {
            commit(
                overall = binding.reviewEditStarsOverall.rating,
                text = binding.reviewEditText.text?.toString().orEmpty(),
                cv = binding.reviewEditStarsCv.rating,
                script = binding.reviewEditStarsScript.rating,
                se = binding.reviewEditStarsSe.rating,
            )
        }
    }

    private fun setupDimensionRow(
        context: Context,
        stars: StarRatingBar,
        scoreView: TextView,
        initialRating: Float,
    ) {
        stars.editable = true
        stars.rating = initialRating
        updateScoreText(context, scoreView, initialRating)
        stars.onRatingSet = { updateScoreText(context, scoreView, it) }
    }

    private fun updateScoreText(context: Context, scoreView: TextView, rating: Float) {
        if (rating > 0f) {
            scoreView.text = formatStars(rating)
            scoreView.setTextColor(context.getAttrColorCompat(AR.attr.colorPrimary))
        } else {
            scoreView.setText(R.string.lbl_review_score_none)
            scoreView.setTextColor(context.getAttrColorCompat(MR.attr.colorOutline))
        }
    }

    private fun bindDimensionBadge(badge: TextView, @StringRes labelRes: Int, rating: Float) {
        if (rating <= 0f) {
            badge.isVisible = false
            return
        }
        val context = badge.context
        val label = context.getString(labelRes)
        val score = ratingBadgeText(rating)
        val full = context.getString(R.string.fmt_review_dim_badge, label, formatStars(rating))
        val span = SpannableStringBuilder(full)
        val scoreStart = full.indexOf(score)
        if (scoreStart > 0) {
            span.setSpan(
                ForegroundColorSpan(context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor),
                0,
                scoreStart,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            span.setSpan(
                ForegroundColorSpan(context.getAttrColorCompat(AR.attr.colorPrimary).defaultColor),
                scoreStart,
                full.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            span.setSpan(
                StyleSpan(Typeface.BOLD),
                scoreStart,
                full.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        badge.text = span
        badge.isVisible = true
    }
}
