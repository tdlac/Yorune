/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinPaidDialog.kt is part of Auxio.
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
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import androidx.appcompat.R as AppCompatR
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogDoujinPaidBinding
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.ui.applyCenteredModalWindow
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * 录入/修改购买信息弹窗：居中 28dp Editorial Audio MD3 三段式模态卡片，
 * 支持作品上下文摘要、快捷折扣/日期胶囊、实时折扣计算与 MD3 日期选择器。
 */
object DoujinPaidDialog {

    private val PAID_DATE_SHAPE = Regex("\\d{4}-\\d{2}-\\d{2}")
    private const val DATE_PICKER_TAG = "doujin_purchase_date_picker"

    fun show(
        host: Fragment,
        meta: DoujinMeta,
        albumTitle: String,
        paidPending: Boolean,
        onCommit: suspend (paidJpy: Int?, purchaseDate: String?) -> DoujinMetaLoader.PaidUpdate,
        onCommitted: (DoujinMetaLoader.PaidUpdate) -> Unit,
    ) {
        val context = host.context ?: return
        val binding = DialogDoujinPaidBinding.inflate(LayoutInflater.from(context))
        val hasExistingRecord = meta.paidJpy != null || meta.purchaseDate.isNotBlank()

        bindHeader(context, binding, meta, hasExistingRecord, paidPending)
        bindSummary(context, binding, meta, albumTitle)

        val officialPrice = meta.officialPriceJpy?.takeIf { it > 0 && !meta.isFree }
        val amountPresets =
            if (officialPrice != null) {
                listOf(
                    binding.doujinPaidPresetFull to officialPrice,
                    binding.doujinPaidPreset70 to (officialPrice * 70 / 100).coerceAtLeast(1),
                    binding.doujinPaidPreset50 to (officialPrice * 50 / 100).coerceAtLeast(1),
                    binding.doujinPaidPreset30 to (officialPrice * 30 / 100).coerceAtLeast(1),
                )
            } else {
                emptyList()
            }
        binding.doujinPaidQuickRow.isVisible = amountPresets.isNotEmpty()
        amountPresets.forEach { (button, amount) ->
            button.setOnClickListener {
                val formatted = amount.toString()
                binding.doujinPaidInput.setText(formatted)
                binding.doujinPaidInput.setSelection(formatted.length)
            }
        }

        val todayIso = LocalDate.now().toIsoDateString()
        val releaseIso =
            SortBasis.normalizeIsoDate(meta.releaseDate)?.takeIf { PAID_DATE_SHAPE.matches(it) }
        binding.doujinDateRelease.isVisible = releaseIso != null
        binding.doujinDateToday.setOnClickListener {
            binding.doujinDateInput.setText(todayIso)
            binding.doujinDateInput.setSelection(todayIso.length)
        }
        binding.doujinDateRelease.setOnClickListener {
            val target = releaseIso ?: return@setOnClickListener
            binding.doujinDateInput.setText(target)
            binding.doujinDateInput.setSelection(target.length)
        }
        binding.doujinDateClear.setOnClickListener { binding.doujinDateInput.setText("") }

        val refreshAmountState = {
            val currentPaid = parsePaidInput(binding.doujinPaidInput.text?.toString())
            amountPresets.forEach { (button, target) ->
                styleChipButton(context, button, currentPaid != null && currentPaid == target)
            }
            binding.doujinPaidAmountLayout.helperText =
                buildAmountHelperText(context, currentPaid, officialPrice)
        }

        val refreshDateState = {
            val currentDate = binding.doujinDateInput.text?.toString()?.trim().orEmpty()
            binding.doujinDateLayout.error = null
            binding.doujinDateClear.isVisible = currentDate.isNotEmpty()
            styleChipButton(context, binding.doujinDateToday, currentDate == todayIso)
            styleChipButton(
                context,
                binding.doujinDateRelease,
                releaseIso != null && currentDate == releaseIso,
            )
            styleChipButton(context, binding.doujinDateClear, false)
        }

        binding.doujinPaidInput.doAfterTextChanged { refreshAmountState() }
        binding.doujinDateInput.doAfterTextChanged { refreshDateState() }

        binding.doujinPaidInput.setText(meta.paidJpy?.toString().orEmpty())
        binding.doujinPaidInput.setSelection(binding.doujinPaidInput.text?.length ?: 0)
        binding.doujinDateInput.setText(meta.purchaseDate)
        refreshAmountState()
        refreshDateState()

        binding.doujinDateLayout.setEndIconOnClickListener {
            openDatePicker(host, binding)
        }

        val dialog = MaterialAlertDialogBuilder(context).setView(binding.root).create()
        dialog.show()
        applyCenteredModalWindow(
            dialog = dialog,
            root = binding.root,
            maxWidthDp = 420,
            widthFraction = 0.90f,
            maxHeightFraction = 0.84f,
        )

        binding.doujinPaidClose.setOnClickListener { dialog.dismiss() }
        binding.doujinPaidCancel.setOnClickListener { dialog.dismiss() }
        binding.doujinPaidClear.isVisible = hasExistingRecord

        val submit: (paidJpy: Int?, purchaseDate: String?) -> Unit = { paidJpy, purchaseDate ->
            binding.doujinPaidSave.isEnabled = false
            binding.doujinPaidClear.isEnabled = false
            host.viewLifecycleOwner.lifecycleScope.launch {
                val result = onCommit(paidJpy, purchaseDate)
                if (
                    result is DoujinMetaLoader.PaidUpdate.Saved ||
                        result == DoujinMetaLoader.PaidUpdate.Queued
                ) {
                    dialog.dismiss()
                } else {
                    binding.doujinPaidSave.isEnabled = true
                    binding.doujinPaidClear.isEnabled = true
                }
                onCommitted(result)
            }
        }

        val saveAction = {
            val paidJpy = parsePaidInput(binding.doujinPaidInput.text?.toString())
            val date = binding.doujinDateInput.text?.toString()?.trim().orEmpty()
            if (date.isNotEmpty() && !PAID_DATE_SHAPE.matches(date)) {
                binding.doujinDateLayout.error = context.getString(R.string.msg_doujin_date_invalid)
            } else {
                binding.doujinDateLayout.error = null
                submit(paidJpy, date.ifEmpty { null })
            }
        }

        binding.doujinPaidSave.setOnClickListener { saveAction() }
        binding.doujinDateInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveAction()
                true
            } else {
                false
            }
        }
        binding.doujinPaidClear.setOnClickListener { submit(null, null) }
    }

    private fun bindHeader(
        context: Context,
        binding: DialogDoujinPaidBinding,
        meta: DoujinMeta,
        hasExistingRecord: Boolean,
        paidPending: Boolean,
    ) {
        binding.doujinPaidTitle.setText(
            if (meta.paidJpy != null) {
                R.string.lbl_doujin_edit_paid_change
            } else {
                R.string.lbl_doujin_edit_paid
            }
        )

        val (bgAttr, fgAttr, labelRes) =
            when {
                paidPending ->
                    Triple(
                        MaterialR.attr.colorTertiaryContainer,
                        MaterialR.attr.colorOnTertiaryContainer,
                        R.string.lbl_doujin_paid_status_pending,
                    )
                hasExistingRecord ->
                    Triple(
                        MaterialR.attr.colorSecondaryContainer,
                        MaterialR.attr.colorOnSecondaryContainer,
                        R.string.lbl_doujin_paid_status_recorded,
                    )
                meta.officialPriceJpy != null && !meta.isFree ->
                    Triple(
                        MaterialR.attr.colorSurfaceContainerHigh,
                        MaterialR.attr.colorOnSurfaceVariant,
                        R.string.lbl_doujin_paid_status_estimated,
                    )
                else ->
                    Triple(
                        MaterialR.attr.colorSurfaceContainerHigh,
                        MaterialR.attr.colorOnSurfaceVariant,
                        R.string.lbl_doujin_paid_status_unrecorded,
                    )
            }

        binding.doujinPaidStatusCard.setCardBackgroundColor(
            context.getAttrColorCompat(bgAttr).defaultColor
        )
        binding.doujinPaidStatus.setTextColor(context.getAttrColorCompat(fgAttr))
        binding.doujinPaidStatus.setText(labelRes)
    }

    private fun bindSummary(
        context: Context,
        binding: DialogDoujinPaidBinding,
        meta: DoujinMeta,
        albumTitle: String,
    ) {
        val productId = meta.productId.trim()
        binding.doujinPaidProductId.isVisible = productId.isNotEmpty()
        binding.doujinPaidProductId.text = productId

        binding.doujinPaidWorkTitle.text = meta.title.ifBlank { albumTitle }

        val parts = ArrayList<String>(2)
        when {
            meta.isFree -> parts.add(context.getString(R.string.lbl_doujin_free))
            meta.officialPriceJpy != null ->
                parts.add(
                    context.getString(R.string.fmt_doujin_list_price, formatJpy(meta.officialPriceJpy))
                )
        }
        val release = SortBasis.displayStoreDate(meta.releaseDate)
        if (release.isNotBlank()) {
            parts.add(context.getString(R.string.fmt_doujin_release, release))
        }
        val refMeta = parts.joinToString(" · ")
        binding.doujinPaidRefMeta.isVisible = refMeta.isNotEmpty()
        binding.doujinPaidRefMeta.text = refMeta
    }

    private fun openDatePicker(host: Fragment, binding: DialogDoujinPaidBinding) {
        val fm = host.childFragmentManager
        if (fm.findFragmentByTag(DATE_PICKER_TAG) != null) return

        val existing = binding.doujinDateInput.text?.toString()?.trim().orEmpty()
        val initialDate = runCatching { LocalDate.parse(existing) }.getOrNull() ?: LocalDate.now()
        val initialUtcMs = initialDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

        val picker =
            MaterialDatePicker.Builder.datePicker()
                .setTitleText(R.string.lbl_doujin_date_pick)
                .setSelection(initialUtcMs)
                .build()
        picker.addOnPositiveButtonClickListener { selectionMs ->
            val selected =
                Instant.ofEpochMilli(selectionMs).atZone(ZoneOffset.UTC).toLocalDate()
            val formatted = selected.toIsoDateString()
            binding.doujinDateInput.setText(formatted)
            binding.doujinDateInput.setSelection(formatted.length)
        }
        picker.show(fm, DATE_PICKER_TAG)
    }

    private fun styleChipButton(context: Context, button: MaterialButton, selected: Boolean) {
        val bgAttr =
            if (selected) MaterialR.attr.colorPrimaryContainer
            else MaterialR.attr.colorSurfaceContainerLow
        val strokeAttr =
            if (selected) AppCompatR.attr.colorPrimary else MaterialR.attr.colorOutlineVariant
        val textAttr =
            if (selected) MaterialR.attr.colorOnPrimaryContainer
            else MaterialR.attr.colorOnSurface

        button.backgroundTintList = context.getAttrColorCompat(bgAttr)
        button.strokeColor = context.getAttrColorCompat(strokeAttr)
        button.setTextColor(context.getAttrColorCompat(textAttr))
    }

    private fun buildAmountHelperText(
        context: Context,
        paidJpy: Int?,
        officialPrice: Int?,
    ): CharSequence? {
        if (paidJpy == null) {
            return if (officialPrice != null) {
                context.getString(R.string.msg_doujin_paid_helper_empty)
            } else {
                null
            }
        }
        if (officialPrice == null || officialPrice <= 0) return null
        return when {
            paidJpy == officialPrice -> context.getString(R.string.msg_doujin_paid_helper_full)
            paidJpy < officialPrice -> {
                val saved = formatJpy(officialPrice - paidJpy)
                val isZh = context.resources.configuration.locales[0].language == "zh"
                val discountArg =
                    if (isZh) {
                        val fold = paidJpy * 10.0 / officialPrice
                        String.format(Locale.US, "%.1f", fold).removeSuffix(".0")
                    } else {
                        val offPct = ((officialPrice - paidJpy) * 100.0 / officialPrice).toInt()
                        offPct.toString()
                    }
                context.getString(R.string.fmt_doujin_paid_helper_discount, discountArg, saved)
            }
            else ->
                context.getString(
                    R.string.fmt_doujin_paid_helper_above,
                    formatJpy(paidJpy - officialPrice),
                )
        }
    }

    private fun parsePaidInput(raw: String?): Int? =
        raw.orEmpty().replace(",", "").replace("¥", "").trim().toIntOrNull()?.takeIf { it > 0 }

    private fun formatJpy(amount: Int): String = String.format(Locale.getDefault(), "%,d", amount)

    private fun LocalDate.toIsoDateString(): String =
        String.format(Locale.US, "%04d-%02d-%02d", year, monthValue, dayOfMonth)
}
