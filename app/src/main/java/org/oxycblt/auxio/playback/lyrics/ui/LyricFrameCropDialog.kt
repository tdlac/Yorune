/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricFrameCropDialog.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.size.Scale
import coil3.toBitmap
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogLyricFrameCropBinding
import org.oxycblt.auxio.image.coil.addHeader
import org.oxycblt.auxio.playback.lyrics.LyricFrameFocus
import org.oxycblt.auxio.playback.lyrics.LyricFrameImageSource
import org.oxycblt.auxio.playback.lyrics.LyricFrameRatio
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.systemBarInsetsCompat
import timber.log.Timber as L

/**
 * 图片框全屏取景界面：固定比例框 + 拖动/双指缩放，确认时回传归一化焦点 + 缩放 + 比例。
 *
 * inset 处理按坑 #18/#22：onViewCreated 监听 systemBars|displayCutout，onStart 设
 * setDecorFitsSystemWindows(false) + cutout ALWAYS，仅改 dialog?.window 状态栏外观，顶栏 clickable。
 */
@AndroidEntryPoint
class LyricFrameCropDialog : DialogFragment() {

    private var _binding: DialogLyricFrameCropBinding? = null
    private val binding get() = _binding!!

    @Inject lateinit var imageLoader: ImageLoader

    private var source: LyricFrameImageSource? = null
    private var initialFocus = LyricFrameFocus()
    private var initialRatio = LyricFrameRatio.SCREEN
    private var ratio = LyricFrameRatio.SCREEN
    // 加载到的 bitmap 真实宽高比，供 ORIGINAL 档按原图比例取景（加载前为 0）。
    private var imageAspect = 0f
    // 固定的可用取景区尺寸：只在初始 0dp(match_constraint) 撑满时读取一次。
    // applyFrameAspect 会把 frame 改成固定 px，下次切比例不能再读回被改小的尺寸，否则「越切越小」。
    private var cropAreaW = 0
    private var cropAreaH = 0

    var onConfirm: ((LyricFrameFocus, LyricFrameRatio) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_Auxio)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)
        return dialog
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            window.setWindowAnimations(R.style.Animation_Auxio_FullscreenDialog)
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            window.setBackgroundDrawable(ColorDrawable(ContextCompat.getColor(requireContext(), R.color.playback_surface)))
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                window.attributes =
                    window.attributes.apply {
                        layoutInDisplayCutoutMode =
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                            } else {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                            }
                    }
            }
            val isLight = !requireContext().isNight
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = isLight
                isAppearanceLightNavigationBars = isLight
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogLyricFrameCropBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applyInsets()
        ratio = initialRatio
        syncRatioChip()
        binding.lyricFrameCropStage.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val padX = binding.lyricFrameCropStage.paddingLeft + binding.lyricFrameCropStage.paddingRight
            val padY = binding.lyricFrameCropStage.paddingTop + binding.lyricFrameCropStage.paddingBottom
            val newW = (right - left - padX).coerceAtLeast(0)
            val newH = (bottom - top - padY).coerceAtLeast(0)
            if (newW > 0 && newH > 0 && (newW != cropAreaW || newH != cropAreaH)) {
                cropAreaW = newW
                cropAreaH = newH
                applyFrameAspect()
            }
        }
        applyFrameAspect()

        binding.lyricFrameCropCancel.setOnClickListener { dismiss() }
        binding.lyricFrameCropConfirm.setOnClickListener {
            onConfirm?.invoke(binding.lyricFrameCropImage.getFocus(), ratio)
            dismiss()
        }
        binding.lyricFrameCropRatioGroup.setOnCheckedStateChangeListener { _, checked ->
            ratio =
                when {
                    checked.contains(R.id.lyric_frame_crop_ratio_4_3) -> LyricFrameRatio.RATIO_4_3
                    checked.contains(R.id.lyric_frame_crop_ratio_1_1) -> LyricFrameRatio.RATIO_1_1
                    checked.contains(R.id.lyric_frame_crop_ratio_original) -> LyricFrameRatio.ORIGINAL
                    else -> LyricFrameRatio.SCREEN
                }
            applyFrameAspect()
        }

        loadImage()
    }

    private fun applyInsets() {
        val topPad = binding.lyricFrameCropTopbar.paddingTop
        val bottomPad = binding.lyricFrameCropRatioGroup.paddingBottom
        val startPad = binding.lyricFrameCropTopbar.paddingStart
        val endPad = binding.lyricFrameCropTopbar.paddingEnd
        binding.root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.systemBarInsetsCompat
            binding.lyricFrameCropTopbar.updatePadding(
                left = startPad + bars.left,
                right = endPad + bars.right,
                top = topPad + bars.top,
            )
            binding.lyricFrameCropRatioGroup.updatePadding(bottom = bottomPad + bars.bottom)
            insets
        }
        binding.root.requestApplyInsets()
    }

    /**
     * SCREEN 取景框按当前可用视口比例；4:3/1:1 固定宽高比；ORIGINAL 按 bitmap 真实比例。
     * ORIGINAL 在图片尚未加载（imageAspect=0）时先回退视口比例，loadImage 后再重算修正。
     */
    private fun applyFrameAspect() {
        val frame = binding.lyricFrameCropFrame
        frame.post {
            // 用缓存的固定可用区，不再读 frame.width/height（那已是上次写回的固定 px，会逐次缩小）。
            val availableW = cropAreaW
            val availableH = cropAreaH
            if (availableW <= 0 || availableH <= 0) return@post
            val dm = resources.displayMetrics
            val screenAspect = dm.widthPixels.toFloat() / dm.heightPixels.coerceAtLeast(1)
            val aspect =
                when {
                    ratio == LyricFrameRatio.ORIGINAL ->
                        imageAspect.takeIf { it > 0f } ?: screenAspect
                    ratio == LyricFrameRatio.SCREEN -> screenAspect
                    else -> ratio.aspect
                }
            val w: Int
            val h: Int
            if (availableW.toFloat() / availableH.toFloat() > aspect) {
                h = availableH
                w = (h * aspect).toInt()
            } else {
                w = availableW
                h = (w / aspect).toInt()
            }
            val lp = frame.layoutParams
            lp.width = w
            lp.height = h
            frame.layoutParams = lp
            // 重新按新宽高比 + 源图真实比例夹取焦点（保留已加载的 bitmap）
            binding.lyricFrameCropImage.setFocus(
                org.oxycblt.auxio.playback.lyrics.clampFocus(
                    binding.lyricFrameCropImage.getFocus(), aspect, imageAspect
                )
            )
        }
    }

    private fun syncRatioChip() {
        binding.lyricFrameCropRatioGroup.check(
            when (ratio) {
                LyricFrameRatio.RATIO_4_3 -> R.id.lyric_frame_crop_ratio_4_3
                LyricFrameRatio.RATIO_1_1 -> R.id.lyric_frame_crop_ratio_1_1
                LyricFrameRatio.ORIGINAL -> R.id.lyric_frame_crop_ratio_original
                else -> R.id.lyric_frame_crop_ratio_screen
            }
        )
    }

    private fun loadImage() {
        val src = source ?: return
        val context = requireContext()
        binding.lyricFrameCropLoading.isVisible = true
        // 超大特典图限制解码尺寸（参考 ImageViewerDialogFragment 的 2.5×短边 cap）。
        val cap =
            with(context.resources.displayMetrics) { minOf(widthPixels, heightPixels) * 5 / 2 }
        val request =
            ImageRequest.Builder(context)
                .data(src.data)
                .size(cap, cap)
                .scale(Scale.FIT)
                .apply { if (!src.authHeader.isNullOrEmpty()) addHeader("Authorization", src.authHeader) }
                .build()
        viewLifecycleOwner.lifecycleScope.launch {
            val result = imageLoader.execute(request)
            val bitmap =
                (result as? coil3.request.SuccessResult)?.image?.toBitmap()
            binding.lyricFrameCropLoading.isVisible = false
            if (bitmap == null) {
                L.w("Failed to decode lyric frame crop source")
                dismiss()
                return@launch
            }
            imageAspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
            binding.lyricFrameCropImage.setImage(bitmap, initialFocus)
            // ORIGINAL 档的真实比例此时才拿到，重算取景框尺寸（加载前的 onViewCreated 调用比例还是 0）。
            if (ratio == LyricFrameRatio.ORIGINAL) applyFrameAspect()
        }
    }

    override fun onDestroyView() {
        onConfirm = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "LyricFrameCropDialog"

        fun newInstance(
            source: LyricFrameImageSource,
            focus: LyricFrameFocus,
            ratio: LyricFrameRatio,
        ) =
            LyricFrameCropDialog().apply {
                this.source = source
                this.initialFocus = focus
                this.initialRatio = ratio
            }
    }
}
