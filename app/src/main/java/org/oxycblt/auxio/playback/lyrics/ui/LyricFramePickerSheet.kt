/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricFramePickerSheet.kt is part of Auxio.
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

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.crossfade
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.launch
import okhttp3.Credentials
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemLyricFrameChoiceBinding
import org.oxycblt.auxio.databinding.SheetLyricFramePickerBinding
import org.oxycblt.auxio.detail.extra.AlbumExtraMediaResolver
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.image.coil.addHeader
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.lyrics.LyricFrameImageSource
import org.oxycblt.auxio.playback.lyrics.LyricFrameRatio
import org.oxycblt.auxio.playback.lyrics.LyricFrameStore
import org.oxycblt.auxio.playback.lyrics.LyricFrameStyle
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.responsiveGridSpan
import org.oxycblt.auxio.webdav.normalizeRemoteUrl
import org.oxycblt.musikr.Album
import timber.log.Timber as L

/**
 * 沉浸歌词图片框选图弹窗：数据源 = 专辑封面 + IMAGE 类特典图。
 *
 * 先 `resolveSync` 快取，进入后后台 `resolveAsync` 深探（沿用 AlbumDetailFragment 参数），
 * 深探结果以 diff 追加、不阻塞选图。本地文件优先走 [File]，避免 `#`/`?` 文件名丢失。
 */
@AndroidEntryPoint
class LyricFramePickerSheet : ViewBindingBottomSheetDialogFragment<SheetLyricFramePickerBinding>() {
    private val playbackModel: PlaybackViewModel by activityViewModels()

    @Inject lateinit var lyricFrameStore: LyricFrameStore
    @Inject lateinit var webDavSettings: WebDavSettings
    @Inject lateinit var imageLoader: ImageLoader

    private var album: Album? = null
    private var style = LyricFrameStyle.OVERLAY
    private var ratio = LyricFrameRatio.SCREEN
    private var selectedImageKey: String? = null
    private var probedUid: org.oxycblt.musikr.Music.UID? = null

    private lateinit var adapter: ChoiceAdapter

    /** 选图回调；宿主 FullscreenLyricsDialog 设置为打开裁剪界面。 */
    var onPick: ((LyricFrameImageSource) -> Unit)? = null

    /** 已有图片配置时，仅切样式/比例直接应用的回调。 */
    var onApplyStyleOnly: ((LyricFrameStyle, LyricFrameRatio) -> Unit)? = null

    /** 恢复默认回调。 */
    var onReset: (() -> Unit)? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        SheetLyricFramePickerBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: SheetLyricFramePickerBinding,
        savedInstanceState: Bundle?,
    ) {
        album = playbackModel.song.value?.album
        val current = album?.let { lyricFrameStore.resolve(it) }
        val hasActive =
            current != null && current.enabled && current.style != LyricFrameStyle.DEFAULT
        if (hasActive && current != null) {
            style = current.style
            ratio = current.ratio
            selectedImageKey = current.imageKey.ifEmpty { LyricFrameImageSource.KEY_COVER }
        }
        binding.lyricFrameApply.isVisible = hasActive
        syncChips(binding)

        adapter =
            ChoiceAdapter(imageLoader, selectedImageKey) { source -> onPick?.invoke(source) }
        val span = requireContext().responsiveGridSpan(3)
        binding.lyricFramePickerRecycler.layoutManager = GridLayoutManager(requireContext(), span)
        binding.lyricFramePickerRecycler.adapter = adapter

        loadSync()
        deepProbe()

        binding.lyricFrameStyleGroup.setOnCheckedStateChangeListener { _, checked ->
            val nextStyle =
                when {
                    checked.contains(R.id.lyric_frame_style_top_bottom) ->
                        LyricFrameStyle.TOP_BOTTOM
                    checked.contains(R.id.lyric_frame_style_phone_call) ->
                        LyricFrameStyle.PHONE_CALL
                    else -> LyricFrameStyle.OVERLAY
                }
            if (nextStyle != style) {
                style = nextStyle
                // 浮层/通话默认切屏幕比例；上下样式不支持屏幕比例，自动落到 4:3
                if (style == LyricFrameStyle.TOP_BOTTOM && ratio == LyricFrameRatio.SCREEN) {
                    ratio = LyricFrameRatio.RATIO_4_3
                } else if (style == LyricFrameStyle.OVERLAY || style == LyricFrameStyle.PHONE_CALL) {
                    ratio = LyricFrameRatio.SCREEN
                }
                syncRatioAvailability(binding)
            }
        }
        binding.lyricFrameRatioGroup.setOnCheckedStateChangeListener { _, checked ->
            ratio =
                when {
                    checked.contains(R.id.lyric_frame_ratio_4_3) -> LyricFrameRatio.RATIO_4_3
                    checked.contains(R.id.lyric_frame_ratio_1_1) -> LyricFrameRatio.RATIO_1_1
                    checked.contains(R.id.lyric_frame_ratio_original) -> LyricFrameRatio.ORIGINAL
                    else -> LyricFrameRatio.SCREEN
                }
        }
        binding.lyricFrameReset.setOnClickListener { onReset?.invoke() }
        binding.lyricFrameApply.setOnClickListener {
            onApplyStyleOnly?.invoke(style, ratio)
            dismissAllowingStateLoss()
        }
    }

    override fun onDestroyBinding(binding: SheetLyricFramePickerBinding) {
        onPick = null
        onApplyStyleOnly = null
        onReset = null
    }

    fun currentStyle(): LyricFrameStyle = style

    fun currentRatio(): LyricFrameRatio = ratio

    private fun syncChips(binding: SheetLyricFramePickerBinding) {
        binding.lyricFrameStyleGroup.check(
            when (style) {
                LyricFrameStyle.TOP_BOTTOM -> R.id.lyric_frame_style_top_bottom
                LyricFrameStyle.PHONE_CALL -> R.id.lyric_frame_style_phone_call
                else -> R.id.lyric_frame_style_overlay
            }
        )
        syncRatioAvailability(binding)
    }

    private fun syncRatioAvailability(binding: SheetLyricFramePickerBinding) {
        val isTopBottom = style == LyricFrameStyle.TOP_BOTTOM
        binding.lyricFrameRatioScreen.isEnabled = !isTopBottom
        binding.lyricFrameRatioScreen.alpha = if (isTopBottom) 0.42f else 1f
        binding.lyricFrameRatioGroup.check(
            when (ratio) {
                LyricFrameRatio.RATIO_4_3 -> R.id.lyric_frame_ratio_4_3
                LyricFrameRatio.RATIO_1_1 -> R.id.lyric_frame_ratio_1_1
                LyricFrameRatio.ORIGINAL -> R.id.lyric_frame_ratio_original
                else -> R.id.lyric_frame_ratio_screen
            }
        )
    }

    fun resolveSource(item: ExtraMediaItem?): LyricFrameImageSource {
        if (item == null) return coverSource()
        val data: Any =
            item.coilData
                ?: item.filePath?.let { File(it) }
                ?: normalizeRemoteUrl(item.uri.toString())
                ?: item.uri
        val auth = if (item.coilData == null) item.authHeader ?: currentAuthHeader() else null
        return LyricFrameImageSource(item.uri.toString(), item.name, data, auth)
    }

    fun currentAuthHeader(): String? =
        webDavSettings.configFlow.value.run {
            if (username.isNotEmpty() || password.isNotEmpty()) {
                Credentials.basic(username, password)
            } else null
        }

    private fun loadSync() {
        val a = album ?: return
        val sources = buildList {
            add(coverSource())
            AlbumExtraMediaResolver.resolveSync(a, requireContext())
                .filter { it.type == ExtraMediaItem.MediaType.IMAGE }
                .forEach { add(resolveSource(it)) }
        }
        submit(sources)
    }

    private fun deepProbe() {
        val a = album ?: return
        if (probedUid == a.uid) return
        probedUid = a.uid
        viewLifecycleOwner.lifecycleScope.launch {
            val detected =
                AlbumExtraMediaResolver.resolveAsync(
                    album = a,
                    context = requireContext(),
                    authHeader = currentAuthHeader(),
                    cloud139RootPath = webDavSettings.cloud139RootPath,
                    quarkRootPath = webDavSettings.quarkRootPath,
                    serverRootUrl = webDavSettings.serverUrl,
                )
            if (
                !viewLifecycleOwner.lifecycle.currentState.isAtLeast(
                    androidx.lifecycle.Lifecycle.State.STARTED
                )
            ) {
                return@launch
            }
            if (playbackModel.song.value?.album?.uid != a.uid) return@launch
            val sources = buildList {
                add(coverSource())
                detected
                    .filter { it.type == ExtraMediaItem.MediaType.IMAGE }
                    .forEach { add(resolveSource(it)) }
            }
            submit(sources)
        }
    }

    private fun coverSource(): LyricFrameImageSource {
        val song = playbackModel.song.value
        val cover: Any =
            song?.cover ?: album?.covers?.covers?.firstOrNull() ?: song ?: error("No cover")
        return LyricFrameImageSource(
            key = LyricFrameImageSource.KEY_COVER,
            label = getString(R.string.lbl_lyric_frame_cover),
            data = cover,
            authHeader = null,
        )
    }

    private fun submit(sources: List<LyricFrameImageSource>) {
        binding?.let {
            it.lyricFramePickerEmpty.visibility = if (sources.isEmpty()) View.VISIBLE else View.GONE
        }
        adapter.submitList(sources)
    }

    companion object {
        const val TAG = "LyricFramePickerSheet"

        fun newInstance() = LyricFramePickerSheet()
    }
}

/** 选图网格：3 列 1:1 圆角封面卡片，底部柔暗渐变标签，当前使用项高亮主色边框。 */
private class ChoiceAdapter(
    private val imageLoader: ImageLoader,
    private val selectedKey: String?,
    private val onClick: (LyricFrameImageSource) -> Unit,
) : ListAdapter<LyricFrameImageSource, ChoiceAdapter.ViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding =
            ItemLyricFrameChoiceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding, imageLoader, selectedKey, onClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(getItem(position))

    class ViewHolder(
        private val binding: ItemLyricFrameChoiceBinding,
        private val imageLoader: ImageLoader,
        private val selectedKey: String?,
        private val onClick: (LyricFrameImageSource) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.lyricFrameChoiceScrim.background =
                GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(
                        ColorUtils.setAlphaComponent(Color.BLACK, 184),
                        Color.TRANSPARENT,
                    ),
                )
        }

        fun bind(source: LyricFrameImageSource) {
            val ctx = itemView.context
            binding.lyricFrameChoiceLabel.text = source.label
            binding.lyricFrameChoiceCard.setOnClickListener { onClick(source) }

            val isSelected = selectedKey != null && source.key == selectedKey
            val density = ctx.resources.displayMetrics.density
            binding.lyricFrameChoiceCard.strokeWidth =
                ((if (isSelected) 2f else 1f) * density).toInt()
            binding.lyricFrameChoiceCard.strokeColor =
                if (isSelected) {
                    ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
                } else {
                    ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                        .defaultColor
                }

            val thumbSize = (240 * density).toInt().coerceAtLeast(240)
            val request =
                ImageRequest.Builder(ctx)
                    .data(source.data)
                    .size(thumbSize, thumbSize)
                    .crossfade(true)
                    .apply {
                        if (!source.authHeader.isNullOrEmpty()) {
                            addHeader("Authorization", source.authHeader)
                        }
                    }
                    .target(
                        onSuccess = { image ->
                            binding.lyricFrameChoiceThumb.setImageDrawable(
                                image.asDrawable(ctx.resources)
                            )
                            binding.lyricFrameChoiceThumb.imageTintList = null
                        },
                        onError = { L.w("Failed to load lyric frame choice ${source.label}") },
                    )
                    .build()
            imageLoader.enqueue(request)
        }
    }

    companion object {
        val DIFF =
            object : DiffUtil.ItemCallback<LyricFrameImageSource>() {
                override fun areItemsTheSame(a: LyricFrameImageSource, b: LyricFrameImageSource) =
                    a.key == b.key

                override fun areContentsTheSame(
                    a: LyricFrameImageSource,
                    b: LyricFrameImageSource,
                ) = a == b
            }
    }
}
