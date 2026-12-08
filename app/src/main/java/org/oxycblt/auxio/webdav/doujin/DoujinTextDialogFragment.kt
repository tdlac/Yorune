/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinTextDialogFragment.kt is part of Auxio.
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

import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogTextReaderBinding
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.webdav.NdJson

/**
 * The whole work description on its own scrollable surface, block by block.
 *
 * The detail page header lives inside a collapsing toolbar, so text that is longer than the header
 * can never be read there: growing it only pushes the lines out of the parallax region and leaves a
 * blank header behind. The longest description in the material library is over 8000 characters.
 *
 * The 音轨 block is the longest and the least read, so it starts folded into its own heading and
 * opens on a tap; everything else is laid out in the page's order.
 */
class DoujinTextDialogFragment : DialogFragment() {

    private var _binding: DialogTextReaderBinding? = null
    private val binding
        get() = _binding!!

    private var fontSizeSp = DEFAULT_FONT_SP
    private val expandedTracks = mutableSetOf<Int>()
    private var inJapanese = false

    private val meta: DoujinMeta? by lazy {
        runCatching {
                decodeDoujinMeta(NdJson.parseObject(requireArguments().getString(ARG_DM).orEmpty()))
            }
            .getOrNull()
    }

    private val sections: List<DoujinSection>
        get() {
            val record = meta ?: return emptyList()
            // 中文读模型给出的阅读分块（没有分块就用原分节）；日文读页面原文。
            return if (inJapanese) record.sections
            else record.readBlocks.ifEmpty { record.sections }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_Auxio)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogTextReaderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setWindowAnimations(R.style.Animation_Auxio_FullscreenDialog)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                attributes =
                    attributes.apply {
                        layoutInDisplayCutoutMode =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                            } else {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                            }
                    }
            }
        }
        _binding?.root?.let(ViewCompat::requestApplyInsets)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val toolbarLeft = binding.readerToolbar.paddingLeft
        val toolbarTop = binding.readerToolbar.paddingTop
        val toolbarRight = binding.readerToolbar.paddingRight
        val scrollLeft = binding.readerScroll.paddingLeft
        val scrollRight = binding.readerScroll.paddingRight
        val scrollBottom = binding.readerScroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            binding.readerToolbar.updatePadding(
                left = toolbarLeft + safe.left,
                top = toolbarTop + safe.top,
                right = toolbarRight + safe.right,
            )
            binding.readerScroll.updatePadding(
                left = scrollLeft + safe.left,
                right = scrollRight + safe.right,
                bottom = scrollBottom + safe.bottom,
            )
            WindowInsetsCompat.CONSUMED
        }
        binding.readerToolbar.title = requireArguments().getString(ARG_TITLE)
        binding.readerToolbar.setNavigationOnClickListener { dismiss() }
        // The bytes are already in the arguments; there is nothing to fetch and no charset to pick.
        binding.readerProgress.visibility = View.GONE
        binding.readerBtnEncoding.visibility = View.GONE
        binding.readerText.movementMethod = LinkMovementMethod.getInstance()
        binding.readerBtnFontMinus.setOnClickListener { resize(-FONT_STEP) }
        binding.readerBtnFontPlus.setOnClickListener { resize(FONT_STEP) }
        inJapanese = requireArguments().getBoolean(ARG_JA)
        val record = meta
        val switchable = record != null && record.hasChineseIntro && record.hasJapaneseBody
        binding.readerBtnLang.visibility = if (switchable) View.VISIBLE else View.GONE
        updateLangButton()
        binding.readerBtnLang.setOnClickListener {
            inJapanese = !inJapanese
            // 折叠态记的是当前这份分块的下标，换语言后下标对不上，全部重新折起
            expandedTracks.clear()
            updateLangButton()
            render()
        }
        render()
    }

    /** 按钮写的是点一下会切过去的那套资料，和资料页简介区的入口同一口径。 */
    private fun updateLangButton() {
        binding.readerBtnLang.setText(
            if (inJapanese) R.string.lbl_doujin_lang_zh else R.string.lbl_doujin_lang_ja
        )
    }

    private fun resize(delta: Float) {
        val next = (fontSizeSp + delta).coerceIn(MIN_FONT_SP, MAX_FONT_SP)
        if (next != fontSizeSp) {
            fontSizeSp = next
            render()
        }
    }

    private fun render() {
        val body = SpannableStringBuilder()
        sections.forEachIndexed { index, section ->
            if (body.isNotEmpty()) {
                body.append("\n\n")
            }
            heading(section, index, body)
            if (section.kind == DoujinSectionKind.TRACKS && index !in expandedTracks) {
                return@forEachIndexed
            }
            if (body.isNotEmpty()) {
                body.append("\n")
            }
            body.append(section.text)
        }
        binding.readerText.textSize = fontSizeSp
        binding.readerText.text = body
    }

    /**
     * The page's own heading when it has one, otherwise what the block is; both open the tracks.
     */
    private fun heading(section: DoujinSection, index: Int, body: SpannableStringBuilder) {
        val folded = section.kind == DoujinSectionKind.TRACKS && index !in expandedTracks
        val title =
            if (section.heading.isNotBlank()) {
                section.heading
            } else {
                getString(kindLabel(section.kind))
            }
        val line = if (folded) "$title ${getString(R.string.lbl_doujin_tap_to_expand)}" else title
        val start = body.length
        body.append(line)
        body.setSpan(
            StyleSpan(Typeface.BOLD),
            start,
            body.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        body.setSpan(
            ForegroundColorSpan(
                requireContext()
                    .getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
                    .defaultColor
            ),
            start,
            body.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        if (folded) {
            body.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        expandedTracks.add(index)
                        render()
                    }
                },
                start,
                body.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    private fun kindLabel(kind: DoujinSectionKind): Int =
        when (kind) {
            DoujinSectionKind.STORY -> R.string.lbl_doujin_kind_story
            DoujinSectionKind.CAST -> R.string.lbl_doujin_kind_cast
            DoujinSectionKind.TRACKS -> R.string.lbl_doujin_kind_tracks
            DoujinSectionKind.CREDIT -> R.string.lbl_doujin_kind_credit
            DoujinSectionKind.NOTICE -> R.string.lbl_doujin_kind_notice
            DoujinSectionKind.OTHER -> R.string.lbl_doujin_kind_other
        }

    override fun onDestroyView() {
        _binding?.root?.let { ViewCompat.setOnApplyWindowInsetsListener(it, null) }
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "DoujinTextDialogFragment"
        private const val ARG_TITLE = "arg_title"
        private const val ARG_DM = "arg_dm"
        private const val ARG_JA = "arg_ja"
        private const val DEFAULT_FONT_SP = 15f
        private const val MIN_FONT_SP = 11f
        private const val MAX_FONT_SP = 28f
        private const val FONT_STEP = 1.5f

        fun newInstance(meta: DoujinMeta, inJapanese: Boolean = false): DoujinTextDialogFragment {
            return DoujinTextDialogFragment().apply {
                // The cache already carries the body as one compact object, so the reader decodes
                // that same text instead of re-serializing every section.
                arguments =
                    Bundle().apply {
                        putString(ARG_TITLE, meta.productId)
                        putString(ARG_DM, encodeDoujinMeta(meta))
                        putBoolean(ARG_JA, inJapanese)
                    }
            }
        }

        fun show(manager: FragmentManager, meta: DoujinMeta, inJapanese: Boolean = false) {
            newInstance(meta, inJapanese).show(manager, TAG)
        }
    }
}
