/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * VideoPlayerDialogFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail.extra

import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogVideoPlayerBinding
import org.oxycblt.auxio.databinding.ItemVideoPlaylistBinding
import org.oxycblt.auxio.playback.extractor.SafeExtractorsFactory
import org.oxycblt.auxio.playback.service.WebDavDataSource
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.zip.ZipUrl
import timber.log.Timber

@AndroidEntryPoint
@OptIn(UnstableApi::class)
class VideoPlayerDialogFragment : DialogFragment() {

    private var _binding: DialogVideoPlayerBinding? = null
    private val binding
        get() = _binding!!

    @Inject lateinit var webDavSettings: WebDavSettings

    /** 自然正序（A→Z / 1→2→10）基础列表，切换正序/倒序时基于此翻转 */
    private var baseItems: List<ExtraMediaItem> = emptyList()
    private var items: List<ExtraMediaItem> = emptyList()
    private var currentIndex = 0
    private var isDescending = false
    private var isReorderingQueue = false
    private var player: ExoPlayer? = null
    private var playlistAdapter: VideoPlaylistAdapter? = null
    private var isFullScreen = false
    private var isPlaylistVisible = false
    private var playlistUserToggled = false
    private var resumePositionMs = 0L
    private var resumePlayWhenReady = true
    private var playbackSpeed = 1.0f

    private var remoteDataSourceFactory: WebDavDataSource.Factory? = null
    private val customAuthHttpFactories = HashMap<String, DefaultHttpDataSource.Factory>()
    private val extractorsFactory = SafeExtractorsFactory()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_Auxio)

        var rawItems: List<ExtraMediaItem> = emptyList()
        var initialPos = 0
        runCatching {
                rawItems =
                    when {
                        currentItems.isNotEmpty() -> currentItems
                        else ->
                            arguments?.getParcelableArrayList<ExtraMediaItem>(ARG_ITEMS)
                                ?: arguments?.getParcelable<ExtraMediaItem>(ARG_ITEM)?.let {
                                    listOf(it)
                                }
                                ?: currentItem?.let { listOf(it) }
                                ?: emptyList()
                    }
                initialPos =
                    arguments?.getInt(ARG_INITIAL_POS, currentInitialPosition)
                        ?: currentInitialPosition
            }
            .onFailure {
                rawItems = emptyList()
                initialPos = 0
            }

        baseItems = rawItems.sortedWith(NATURAL_ITEM_COMPARATOR)

        if (savedInstanceState != null) {
            isFullScreen = savedInstanceState.getBoolean(STATE_FULLSCREEN, false)
            resumePositionMs = savedInstanceState.getLong(STATE_POSITION, 0L)
            resumePlayWhenReady = savedInstanceState.getBoolean(STATE_PLAY_WHEN_READY, true)
            playbackSpeed =
                savedInstanceState.getFloat(STATE_SPEED, 1.0f).coerceIn(0.5f, 3.0f)
            isDescending = savedInstanceState.getBoolean(STATE_DESCENDING, false)
            items = if (isDescending) baseItems.reversed() else baseItems
            val savedIndex = savedInstanceState.getInt(STATE_INDEX, 0)
            currentIndex =
                if (items.isNotEmpty()) savedIndex.coerceIn(0, items.lastIndex) else 0
            isPlaylistVisible = savedInstanceState.getBoolean(STATE_PLAYLIST_VISIBLE, false)
            playlistUserToggled = savedInstanceState.getBoolean(STATE_PLAYLIST_USER_TOGGLED, false)
        } else {
            isDescending = false
            items = baseItems
            val selectedItem =
                if (rawItems.isNotEmpty()) {
                    rawItems[initialPos.coerceIn(0, rawItems.lastIndex)]
                } else null
            currentIndex =
                if (selectedItem != null && items.isNotEmpty()) {
                    items.indexOfFirst { it == selectedItem }.coerceAtLeast(0)
                } else 0
            // 宽屏设备（平板/横屏）在多视频场景下默认展开右侧播放列表，方便直接选集
            val isWideScreen = resources.configuration.screenWidthDp >= WIDE_SCREEN_DP
            isPlaylistVisible = items.size > 1 && isWideScreen && !isFullScreen
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogVideoPlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (items.isEmpty()) {
            dismiss()
            return
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            binding.videoContentRow.updatePadding(
                left = safe.left,
                top = safe.top,
                right = safe.right,
                bottom = safe.bottom,
            )
            WindowInsetsCompat.CONSUMED
        }

        binding.videoBtnBack.setOnClickListener { dismiss() }
        binding.videoBtnSpeed.setOnClickListener { cycleVideoSpeed() }
        binding.videoBtnPlaylist.setOnClickListener {
            setPlaylistVisible(!isPlaylistVisible, fromUser = true)
        }
        binding.videoPlaylistSort.setOnClickListener { toggleSortOrder() }
        binding.videoPlaylistClose.setOnClickListener {
            setPlaylistVisible(false, fromUser = true)
        }

        setupPlaylistPanel()
        updateSpeedButtonUi()
        updateSortButtonUi()
        updateCurrentVideoUi(scrollToActive = true)
        applyPlaylistVisibility()
        prefetchNeighborCloud139Videos(currentIndex)
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setWindowAnimations(R.style.Animation_Auxio_FullscreenDialog)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawableResource(android.R.color.black)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                statusBarColor = Color.TRANSPARENT
                navigationBarColor = Color.TRANSPARENT
            }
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
        applyOrientationAndInsets()
        _binding?.root?.let(ViewCompat::requestApplyInsets)
        if (_binding != null && items.isNotEmpty() && player == null) {
            initializePlayer()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FULLSCREEN, isFullScreen)
        outState.putLong(STATE_POSITION, player?.currentPosition ?: resumePositionMs)
        val shouldResume = if (player?.isPlaying == true) true else resumePlayWhenReady
        outState.putBoolean(STATE_PLAY_WHEN_READY, shouldResume)
        outState.putFloat(STATE_SPEED, playbackSpeed)
        outState.putInt(STATE_INDEX, currentIndex)
        outState.putBoolean(STATE_DESCENDING, isDescending)
        outState.putBoolean(STATE_PLAYLIST_VISIBLE, isPlaylistVisible)
        outState.putBoolean(STATE_PLAYLIST_USER_TOGGLED, playlistUserToggled)
    }

    private fun setupPlaylistPanel() {
        val dm = resources.displayMetrics
        val density = dm.density
        val isWideScreen = resources.configuration.screenWidthDp >= WIDE_SCREEN_DP
        val desiredWidthPx =
            if (isWideScreen) {
                minOf((300 * density).toInt(), (dm.widthPixels * 0.36f).toInt())
            } else {
                minOf((260 * density).toInt(), (dm.widthPixels * 0.72f).toInt())
            }
        binding.videoPlaylistPanel.layoutParams =
            binding.videoPlaylistPanel.layoutParams.apply { width = desiredWidthPx }

        val accentColor =
            MaterialColors.getColor(
                requireContext(),
                androidx.appcompat.R.attr.colorPrimary,
                0xFF64B5F6.toInt(),
            )
        val adapter =
            VideoPlaylistAdapter(
                initialItems = items,
                initialActiveIndex = currentIndex,
                accentColor = accentColor,
                onSelect = { position -> selectVideo(position) },
            )
        playlistAdapter = adapter
        binding.videoPlaylistList.layoutManager = LinearLayoutManager(requireContext())
        binding.videoPlaylistList.itemAnimator = null
        binding.videoPlaylistList.adapter = adapter
    }

    private fun cycleVideoSpeed() {
        val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val idx = speeds.indexOfFirst { kotlin.math.abs(it - playbackSpeed) < 0.01f }
        playbackSpeed = speeds[(idx + 1) % speeds.size]
        player?.setPlaybackSpeed(playbackSpeed)
        updateSpeedButtonUi()
        requireContext()
            .showToast(
                getString(
                    R.string.fmt_playback_speed_toast,
                    org.oxycblt.auxio.playback.PlaybackSpeedDialogFragment.formatPlaybackSpeed(
                        playbackSpeed
                    ),
                )
            )
    }

    private fun updateSpeedButtonUi() {
        val b = _binding ?: return
        b.videoBtnSpeed.text =
            org.oxycblt.auxio.playback.PlaybackSpeedDialogFragment.formatPlaybackSpeed(
                playbackSpeed
            )
        val tintColor = if (kotlin.math.abs(playbackSpeed - 1.0f) > 0.01f) 0x55FFFFFF else 0x33FFFFFF
        b.videoBtnSpeed.backgroundTintList = ColorStateList.valueOf(tintColor)
    }

    private fun updateSortButtonUi() {
        val b = _binding ?: return
        b.videoPlaylistSort.isVisible = items.size > 1
        b.videoPlaylistSort.text =
            getString(
                if (isDescending) R.string.lbl_video_sort_desc else R.string.lbl_video_sort_asc
            )
        val tintColor = if (isDescending) 0x3DFFFFFF else 0x1FFFFFFF
        b.videoPlaylistSort.backgroundTintList = ColorStateList.valueOf(tintColor)
    }

    /**
     * 切换正序 / 倒序：保留当前正在播放的视频不中断、不重载，只重排前后队列，
     * 确保“下一集 / 上一集”与自动连播立刻按新顺序生效。
     */
    private fun toggleSortOrder() {
        if (items.size <= 1) return
        val activeItem = items.getOrNull(currentIndex) ?: return

        isDescending = !isDescending
        val newItems = if (isDescending) baseItems.reversed() else baseItems
        val newActiveIndex = newItems.indexOfFirst { it == activeItem }.coerceAtLeast(0)

        val exo = player
        if (exo != null && exo.mediaItemCount == items.size) {
            isReorderingQueue = true
            try {
                val oldIndex = exo.currentMediaItemIndex
                if (oldIndex in 0 until exo.mediaItemCount) {
                    if (oldIndex + 1 < exo.mediaItemCount) {
                        exo.removeMediaItems(oldIndex + 1, exo.mediaItemCount)
                    }
                    if (oldIndex > 0) {
                        exo.removeMediaItems(0, oldIndex)
                    }
                    val beforeSources = newItems.subList(0, newActiveIndex).map(::buildMediaSource)
                    val afterSources =
                        newItems.subList(newActiveIndex + 1, newItems.size).map(::buildMediaSource)
                    if (beforeSources.isNotEmpty()) {
                        exo.addMediaSources(0, beforeSources)
                    }
                    if (afterSources.isNotEmpty()) {
                        exo.addMediaSources(newActiveIndex + 1, afterSources)
                    }
                }
            } finally {
                isReorderingQueue = false
            }
        }

        items = newItems
        currentIndex = newActiveIndex
        playlistAdapter?.updateItems(items, currentIndex)
        updateSortButtonUi()
        updateCurrentVideoUi(scrollToActive = true)
        prefetchNeighborCloud139Videos(currentIndex)
    }

    private fun setPlaylistVisible(visible: Boolean, fromUser: Boolean) {
        isPlaylistVisible = visible
        if (fromUser) {
            playlistUserToggled = true
        }
        applyPlaylistVisibility()
        if (visible) {
            scrollPlaylistToActive()
        }
    }

    private fun applyPlaylistVisibility() {
        val b = _binding ?: return
        b.videoPlaylistPanel.isVisible = isPlaylistVisible
        val tintColor = if (isPlaylistVisible) 0x59FFFFFF else 0x33FFFFFF
        b.videoBtnPlaylist.backgroundTintList = ColorStateList.valueOf(tintColor)
    }

    private fun scrollPlaylistToActive() {
        val list = _binding?.videoPlaylistList ?: return
        if (currentIndex !in items.indices) return
        list.post {
            val lm = list.layoutManager as? LinearLayoutManager ?: return@post
            val first = lm.findFirstCompletelyVisibleItemPosition()
            val last = lm.findLastCompletelyVisibleItemPosition()
            if (first == RecyclerView.NO_POSITION || currentIndex !in first..last) {
                lm.scrollToPositionWithOffset(
                    currentIndex,
                    (48 * resources.displayMetrics.density).toInt(),
                )
            }
        }
    }

    private fun selectVideo(position: Int) {
        if (position !in items.indices) return
        val exo = player ?: return
        if (position == currentIndex) {
            if (exo.playbackState == Player.STATE_ENDED) {
                exo.seekTo(position, 0L)
            }
            exo.playWhenReady = true
        } else {
            currentIndex = position
            exo.seekTo(position, 0L)
            exo.playWhenReady = true
            updateCurrentVideoUi(scrollToActive = false)
            prefetchNeighborCloud139Videos(position)
        }
        if (resources.configuration.screenWidthDp < WIDE_SCREEN_DP) {
            setPlaylistVisible(false, fromUser = true)
        }
    }

    private fun updateCurrentVideoUi(scrollToActive: Boolean) {
        val b = _binding ?: return
        val current = items.getOrNull(currentIndex) ?: return
        b.videoTitle.text = current.name
        b.videoBtnPlaylist.text =
            if (items.size > 1) {
                getString(R.string.fmt_video_playlist_toggle, currentIndex + 1, items.size)
            } else {
                getString(R.string.lbl_video_playlist)
            }
        b.videoPlaylistSubtitle.text =
            getString(R.string.fmt_video_playlist_subtitle, currentIndex + 1, items.size)
        playlistAdapter?.setActiveIndex(currentIndex)
        if (scrollToActive && isPlaylistVisible) {
            scrollPlaylistToActive()
        }
    }

    private fun prefetchNeighborCloud139Videos(position: Int) {
        if (items.size <= 1) return
        val cloudUrls = mutableListOf<String>()
        val quarkUrls = mutableListOf<String>()
        for (offset in listOf(1, 2, -1)) {
            val idx = position + offset
            if (idx in items.indices) {
                val raw = items[idx].uri.toString()
                val target = org.oxycblt.auxio.webdav.zip.ZipUrl.extractRootArchiveUrl(raw) ?: raw
                if (Cloud139Url.isCloud139Url(target)) {
                    if (target !in cloudUrls) cloudUrls.add(target)
                } else if (org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(target)) {
                    if (target !in quarkUrls) quarkUrls.add(target)
                }
            }
        }
        if (cloudUrls.isNotEmpty() || quarkUrls.isNotEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                if (cloudUrls.isNotEmpty()) {
                    Cloud139Client.prefetchUrlsSuspend(cloudUrls)
                }
                if (quarkUrls.isNotEmpty()) {
                    org.oxycblt.auxio.webdav.quark.QuarkClient.prefetchUrlsSuspend(quarkUrls)
                }
            }
        }
    }

    /**
     * MainActivity 没有声明 configChanges，方向变化会销毁重建本 fragment， 所以方向必须由保存下来的 isFullScreen
     * 重新推导，不能在销毁回调里复位。
     */
    private fun applyOrientationAndInsets() {
        val act = activity ?: return
        act.requestedOrientation =
            if (isFullScreen) {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            }

        val window = dialog?.window ?: act.window
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        dialog?.window?.let { dlgWindow ->
            val dlgController = WindowCompat.getInsetsController(dlgWindow, dlgWindow.decorView)
            dlgController.isAppearanceLightStatusBars = false
            dlgController.isAppearanceLightNavigationBars = false
        }
        if (isFullScreen) {
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
        _binding?.root?.let(ViewCompat::requestApplyInsets)
    }

    private fun releaseOrientationAndInsets() {
        val act = activity ?: return
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val window = dialog?.window ?: act.window
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.show(WindowInsetsCompat.Type.systemBars())
        insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
    }

    private fun updateKeepScreenOn(keepOn: Boolean) {
        val window = dialog?.window ?: return
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun customAuthHttpFactoryFor(authHeader: String): DefaultHttpDataSource.Factory =
        customAuthHttpFactories.getOrPut(authHeader) {
            DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).apply {
                setDefaultRequestProperties(mapOf("Authorization" to authHeader))
            }
        }

    private fun buildMediaSource(mediaItem: ExtraMediaItem): MediaSource {
        val context = requireContext()
        val rawUrl = mediaItem.uri.toString()
        val isZip = ZipUrl.isZipUrl(rawUrl)
        val isCloud139 = Cloud139Url.isCloud139Url(rawUrl)
        val isQuark = org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(rawUrl)
        val isSmb = org.oxycblt.auxio.webdav.smb.SmbUrl.isSmbUrl(rawUrl)
        val isHttp = mediaItem.uri.scheme?.startsWith("http", ignoreCase = true) == true
        val explicitAuth = mediaItem.authHeader?.takeIf { it.isNotBlank() }

        val dataSourceFactory: DataSource.Factory =
            when {
                // 压缩包虚拟 URI、三大网盘/SMB 以及常规 HTTP(S) WebDAV 统一走 WebDavDataSource：
                // 具备压缩包随机读取、404 断链自愈、同源鉴权防护（CWE-522）与连接池复用。
                isZip || isCloud139 || isQuark || isSmb ->
                    remoteDataSourceFactory
                        ?: WebDavDataSource.Factory(webDavSettings = webDavSettings).also {
                            remoteDataSourceFactory = it
                        }
                isHttp && explicitAuth != null -> customAuthHttpFactoryFor(explicitAuth)
                isHttp ->
                    remoteDataSourceFactory
                        ?: WebDavDataSource.Factory(webDavSettings = webDavSettings).also {
                            remoteDataSourceFactory = it
                        }
                else -> DefaultDataSource.Factory(context)
            }

        // 本地视频按原始路径重建 Uri：uri 一旦被 Parcel 的字符串往返重新解析，
        // 文件名里的 # 之后会被当作 fragment 丢掉，ExoPlayer 拿到的就是半个路径。
        val playUri = mediaItem.filePath?.let { Uri.fromFile(File(it)) } ?: mediaItem.uri

        return ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
            .createMediaSource(MediaItem.fromUri(playUri))
    }

    private fun initializePlayer() {
        val context = requireContext()
        val mediaSources: List<MediaSource> = items.map(::buildMediaSource)

        // Media3 默认 DefaultLoadControl 会为视频预分配最高 ~137.5 MB 堆内缓冲，
        // 在大曲库场景下极易突破进程堆上限导致 OOM；这里严格限制目标缓冲字节数，
        // 并以字节上限优先（prioritizeTimeOverSizeThresholds = false）守住内存红线。
        val loadControl =
            DefaultLoadControl.Builder()
                .setAllocator(DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
                .setBufferDurationsMs(
                    /* minBufferMs= */ VIDEO_MIN_BUFFER_MS,
                    /* maxBufferMs= */ VIDEO_MAX_BUFFER_MS,
                    /* bufferForPlaybackMs= */ VIDEO_BUFFER_FOR_PLAYBACK_MS,
                    /* bufferForPlaybackAfterRebufferMs= */ VIDEO_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                )
                .setTargetBufferBytes(VIDEO_TARGET_BUFFER_BYTES)
                .setPrioritizeTimeOverSizeThresholds(false)
                .setBackBuffer(/* backBufferDurationMs= */ 0, /* retainBackBufferFromKeyframe= */ false)
                .build()

        // 开启解码器回退，遇到 10-bit HEVC / 特殊 Profile 硬解报错时自动降级软解
        val renderersFactory = DefaultRenderersFactory(context).setEnableDecoderFallback(true)

        val exoPlayer =
            ExoPlayer.Builder(context, renderersFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus= */ true,
                )
                .build()
        exoPlayer.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (isReorderingQueue || items.isEmpty()) return
                    val newIndex = exoPlayer.currentMediaItemIndex
                    if (newIndex in items.indices && newIndex != currentIndex) {
                        currentIndex = newIndex
                        updateCurrentVideoUi(scrollToActive = true)
                        prefetchNeighborCloud139Videos(newIndex)
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateKeepScreenOn(isPlaying)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    val active =
                        exoPlayer.playWhenReady &&
                            (playbackState == Player.STATE_BUFFERING ||
                                playbackState == Player.STATE_READY)
                    updateKeepScreenOn(active)
                }

                override fun onPlayerError(error: PlaybackException) {
                    updateKeepScreenOn(false)
                    val failedUri = items.getOrNull(currentIndex)?.uri
                    Timber.e(error, "ExoPlayer failed to play extra video: $failedUri")
                    context.showToast(R.string.msg_video_playback_failed)
                }
            }
        )

        player = exoPlayer
        binding.videoPlayerView.player = exoPlayer

        binding.videoPlayerView.setControllerVisibilityListener(
            androidx.media3.ui.PlayerView.ControllerVisibilityListener { visibility ->
                // 控制器淡出动画的结束回调可能晚于 onDestroyView，此时 binding 已空
                _binding?.videoToolbar?.visibility = visibility
            }
        )

        binding.videoPlayerView.setFullscreenButtonClickListener { enterFullScreen ->
            isFullScreen = enterFullScreen
            if (enterFullScreen && isPlaylistVisible) {
                setPlaylistVisible(false, fromUser = false)
            }
            applyOrientationAndInsets()
        }

        val startIndex = currentIndex.coerceIn(0, mediaSources.lastIndex)
        val startPositionMs = resumePositionMs.coerceAtLeast(0L)
        val startPlayWhenReady = resumePlayWhenReady
        resumePositionMs = 0L

        exoPlayer.setPlaybackSpeed(playbackSpeed)
        exoPlayer.setMediaSources(mediaSources, startIndex, startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = startPlayWhenReady
        updateKeepScreenOn(startPlayWhenReady)
    }

    private fun releasePlayer() {
        updateKeepScreenOn(false)
        val exo = player
        if (exo != null) {
            resumePositionMs = exo.currentPosition.coerceAtLeast(0L)
            val activeIdx = exo.currentMediaItemIndex
            if (activeIdx in items.indices) {
                currentIndex = activeIdx
            }
        }
        _binding?.videoPlayerView?.player = null
        exo?.release()
        player = null
    }

    override fun onPause() {
        super.onPause()
        player?.let { exo ->
            resumePlayWhenReady = exo.playWhenReady
            exo.pause()
        }
        updateKeepScreenOn(false)
    }

    override fun onStop() {
        super.onStop()
        // 退后台/锁屏时释放 MediaCodec 硬解实例与缓冲，切回前台 onStart() 自动断点续播
        releasePlayer()
    }

    override fun onDestroyView() {
        _binding?.root?.let { ViewCompat.setOnApplyWindowInsetsListener(it, null) }
        // 控制器淡出动画可能在视图销毁后才结束并回调 listener，先摘掉回调和 player 再释放
        _binding?.videoPlayerView?.apply {
            setControllerVisibilityListener(
                null as androidx.media3.ui.PlayerView.ControllerVisibilityListener?
            )
            setFullscreenButtonClickListener(
                null as androidx.media3.ui.PlayerView.FullscreenButtonClickListener?
            )
        }
        releasePlayer()
        _binding?.videoPlaylistList?.adapter = null
        playlistAdapter = null
        remoteDataSourceFactory = null
        customAuthHttpFactories.clear()
        _binding = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        // 旋转/全屏引起的重建不能撤销刚请求到的方向，只在真正退出时复位
        if (activity?.isChangingConfigurations != true) {
            releaseOrientationAndInsets()
            currentItems = emptyList()
            currentItem = null
            currentInitialPosition = 0
        }
        super.onDestroy()
    }

    private class VideoPlaylistAdapter(
        initialItems: List<ExtraMediaItem>,
        initialActiveIndex: Int,
        private val accentColor: Int,
        private val onSelect: (Int) -> Unit,
    ) : RecyclerView.Adapter<VideoPlaylistAdapter.ViewHolder>() {

        private var items: List<ExtraMediaItem> = initialItems
        private var activeIndex = initialActiveIndex

        class ViewHolder(val binding: ItemVideoPlaylistBinding) :
            RecyclerView.ViewHolder(binding.root)

        fun updateItems(newItems: List<ExtraMediaItem>, newActiveIndex: Int) {
            items = newItems
            activeIndex = newActiveIndex
            notifyDataSetChanged()
        }

        fun setActiveIndex(newIndex: Int) {
            if (newIndex == activeIndex || newIndex !in items.indices) return
            val oldIndex = activeIndex
            activeIndex = newIndex
            if (oldIndex in items.indices) {
                notifyItemChanged(oldIndex)
            }
            notifyItemChanged(newIndex)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return ViewHolder(ItemVideoPlaylistBinding.inflate(inflater, parent, false))
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val b = holder.binding
            val context = b.root.context
            val density = context.resources.displayMetrics.density
            val isActive = position == activeIndex

            val rowRadius = 8f * density
            val rowBg =
                GradientDrawable().apply {
                    cornerRadius = rowRadius
                    if (isActive) {
                        setColor(0x29FFFFFF)
                        setStroke((1f * density).toInt().coerceAtLeast(1), 0x33FFFFFF)
                    } else {
                        setColor(Color.TRANSPARENT)
                    }
                }
            val rowMask =
                GradientDrawable().apply {
                    cornerRadius = rowRadius
                    setColor(Color.WHITE)
                }
            b.videoItemRoot.background =
                RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rowBg, rowMask)

            b.videoItemBadge.background =
                GradientDrawable().apply {
                    cornerRadius = 6f * density
                    setColor(if (isActive) accentColor else 0xFF1E242A.toInt())
                }

            b.videoItemIndex.isVisible = !isActive
            b.videoItemPlayingIcon.isVisible = isActive
            if (!isActive) {
                b.videoItemIndex.text =
                    if (position + 1 < 100) {
                        String.format(Locale.US, "%02d", position + 1)
                    } else {
                        (position + 1).toString()
                    }
            }

            b.videoItemName.text = item.name
            b.videoItemName.setTextColor(if (isActive) Color.WHITE else 0xE6FFFFFF.toInt())
            b.videoItemName.setTypeface(
                null,
                if (isActive) Typeface.BOLD else Typeface.NORMAL,
            )

            val metaParts = buildList {
                if (isActive) {
                    add(context.getString(R.string.lbl_video_now_playing))
                }
                if (item.parentDirName.isNotBlank()) {
                    add(item.parentDirName)
                }
                val sizeStr = item.formattedSize()
                if (sizeStr.isNotEmpty()) {
                    add(sizeStr)
                }
            }
            b.videoItemMeta.isVisible = metaParts.isNotEmpty()
            b.videoItemMeta.text = metaParts.joinToString(" · ")
            b.videoItemMeta.setTextColor(if (isActive) 0xCCFFFFFF.toInt() else 0x80FFFFFF.toInt())

            b.videoItemRoot.setOnClickListener {
                val adapterPos = holder.bindingAdapterPosition
                if (adapterPos != RecyclerView.NO_POSITION) {
                    onSelect(adapterPos)
                }
            }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        const val TAG = "VideoPlayerDialogFragment"
        private const val WIDE_SCREEN_DP = 600
        private const val MAX_BUNDLE_ITEMS = 100
        private const val VIDEO_MIN_BUFFER_MS = 5_000
        private const val VIDEO_MAX_BUFFER_MS = 15_000
        private const val VIDEO_BUFFER_FOR_PLAYBACK_MS = 1_500
        private const val VIDEO_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_500
        private const val VIDEO_TARGET_BUFFER_BYTES = 16 * 1024 * 1024
        private const val ARG_ITEM = "arg_item"
        private const val ARG_ITEMS = "arg_items"
        private const val ARG_INITIAL_POS = "arg_initial_pos"
        private const val STATE_FULLSCREEN = "state_full_screen"
        private const val STATE_POSITION = "state_position"
        private const val STATE_PLAY_WHEN_READY = "state_play_when_ready"
        private const val STATE_SPEED = "state_speed"
        private const val STATE_INDEX = "state_index"
        private const val STATE_DESCENDING = "state_descending"
        private const val STATE_PLAYLIST_VISIBLE = "state_playlist_visible"
        private const val STATE_PLAYLIST_USER_TOGGLED = "state_playlist_user_toggled"

        @Volatile var currentItem: ExtraMediaItem? = null
        @Volatile var currentItems: List<ExtraMediaItem> = emptyList()
        @Volatile var currentInitialPosition: Int = 0

        private val NATURAL_ITEM_COMPARATOR =
            Comparator<ExtraMediaItem> { a, b ->
                val dirCmp = compareNatural(a.parentDirName, b.parentDirName)
                if (dirCmp != 0) dirCmp else compareNatural(a.name, b.name)
            }

        /** 自然排序：按数字段数值大小比较（如 第2集 < 第10集、2026-11-20 < 2026-11-26） */
        private fun compareNatural(a: String, b: String): Int {
            var i = 0
            var j = 0
            val lenA = a.length
            val lenB = b.length
            while (i < lenA && j < lenB) {
                val ca = a[i]
                val cb = b[j]
                if (ca.isDigit() && cb.isDigit()) {
                    val startA = i
                    while (i < lenA && a[i].isDigit()) i++
                    val startB = j
                    while (j < lenB && b[j].isDigit()) j++

                    var nzA = startA
                    while (nzA < i && a[nzA] == '0') nzA++
                    var nzB = startB
                    while (nzB < j && b[nzB] == '0') nzB++

                    val digitsLenA = i - nzA
                    val digitsLenB = j - nzB
                    if (digitsLenA != digitsLenB) {
                        return digitsLenA - digitsLenB
                    }
                    for (k in 0 until digitsLenA) {
                        val diff = a[nzA + k] - b[nzB + k]
                        if (diff != 0) return diff
                    }
                    // 数值相等时，前导零少的排前面（如 1 vs 01）
                    val rawLenDiff = (i - startA) - (j - startB)
                    if (rawLenDiff != 0) return rawLenDiff
                } else {
                    val la = ca.lowercaseChar()
                    val lb = cb.lowercaseChar()
                    if (la != lb) return la - lb
                    i++
                    j++
                }
            }
            return (lenA - i) - (lenB - j)
        }

        fun newInstance(item: ExtraMediaItem): VideoPlayerDialogFragment =
            newInstance(arrayListOf(item), 0)

        fun newInstance(
            items: ArrayList<ExtraMediaItem>,
            initialPosition: Int = 0,
        ): VideoPlayerDialogFragment {
            val safePos =
                if (items.isNotEmpty()) initialPosition.coerceIn(0, items.lastIndex) else 0
            currentItems = items.toList()
            currentItem = items.getOrNull(safePos)
            currentInitialPosition = safePos
            return VideoPlayerDialogFragment().apply {
                arguments =
                    Bundle().apply {
                        putInt(ARG_INITIAL_POS, safePos)
                        if (items.size <= MAX_BUNDLE_ITEMS) {
                            putParcelableArrayList(ARG_ITEMS, items)
                        } else {
                            items.getOrNull(safePos)?.let { putParcelable(ARG_ITEM, it) }
                        }
                    }
            }
        }
    }
}
