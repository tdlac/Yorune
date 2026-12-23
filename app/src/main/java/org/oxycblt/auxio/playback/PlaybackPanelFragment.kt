/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * PlaybackPanelFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.dynamicanimation.animation.SpringForce
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentPlaybackPanelHostBinding
import org.oxycblt.auxio.databinding.ItemPlaybackBottomActionBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.image.CoverView
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.music.AudioFormatHelper
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.lyrics.FloatingLyricsManager
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.ui.FullscreenLyricsDialog
import org.oxycblt.auxio.playback.lyrics.ui.LyricTrackSheetDialog
import org.oxycblt.auxio.playback.lyrics.ui.PlaybackLyricsView
import org.oxycblt.auxio.playback.queue.QueueViewModel
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.playback.ui.StyledSeekBar
import org.oxycblt.auxio.playback.ui.button.ScaledPlaybackButton
import org.oxycblt.auxio.playback.ui.stepper.Direction
import org.oxycblt.auxio.playback.ui.stepper.StepperOverlay
import org.oxycblt.auxio.playback.ui.swiper.CarouselTransformer
import org.oxycblt.auxio.playback.ui.swiper.CoverPagerAdapter
import org.oxycblt.auxio.playback.ui.swiper.UserAwarePagerCallback
import org.oxycblt.auxio.ui.attachPressScale
import org.oxycblt.auxio.ui.performCausalHaptic
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.ui.accent.AccentThemer
import org.oxycblt.auxio.ui.accent.PlaybackAccent
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.dampen
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.recycler
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.smoothScrollByPageTo
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] showing information about the currently playing song alongside all
 * available controls, supporting Cover-First, Lyrics-First, and Compact-Info layout presets.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class PlaybackPanelFragment :
    ViewBindingFragment<FragmentPlaybackPanelHostBinding>(),
    Toolbar.OnMenuItemClickListener,
    StyledSeekBar.Listener,
    StepperOverlay.Listener,
    MusicRepository.UpdateListener {
    private val coverPagerAdapter = CoverPagerAdapter(this)
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val queueModel: QueueViewModel by viewModels()
    @Inject lateinit var musicRepository: MusicRepository
    @Inject lateinit var floatingLyricsManager: FloatingLyricsManager
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var workProgressStore: WorkProgressStore
    @Inject lateinit var bookmarkStore: BookmarkStore

    private var actionController: PlaybackBottomActionController? = null
    private var actionButtons = linkedMapOf<PlaybackBottomAction, MaterialButton>()
    private var userAwarePagerCallback: UserAwarePagerCallback? = null
    private var views: PlaybackPanelViews? = null
    private var activePreset: PlaybackLayoutPreset? = null
    private var isLyricsShowing = false
    private var baselineConstraints: ConstraintSet? = null
    private var hasAudioSpec = false
    private var audioSpecTiers: List<String> = emptyList()
    private val audioSpecLayoutListener =
        View.OnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                views?.audioSpec?.post { updateAdaptiveAudioSpec() }
            }
        }
    private var hasLyrics = false
    private var isLyricsLoading = false
    private var lastPlayingState: Boolean? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackPanelHostBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackPanelHostBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        isLyricsShowing = savedInstanceState?.getBoolean(STATE_LYRICS_SHOWING) ?: false

        // Register ActivityResultLauncher once before STARTED so dynamic layout swaps remain safe.
        actionController =
            PlaybackBottomActionController(
                this,
                playbackModel,
                lyricsAction = {
                    if (activePreset == PlaybackLayoutPreset.LYRICS_FIRST) {
                        showFullscreenLyrics()
                    } else {
                        toggleLyrics()
                    }
                },
            )

        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.systemBarInsetsCompat
            val isDualPane =
                requireActivity().findViewById<View>(R.id.queue_sheet) != null &&
                    resources.configuration.smallestScreenWidthDp >= 600 &&
                    resources.configuration.screenWidthDp >= 720
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = if (isDualPane) 0 else bars.right,
                bottom = bars.bottom,
            )
            insets
        }

        musicRepository.addUpdateListener(this)

        // Mount the active layout preset before subscribing to state flows.
        collectImmediately(playbackModel.layoutPreset, ::applyLayoutPreset)
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.parent, ::updateParent)
        collectImmediately(playbackModel.positionDs, ::updatePosition)
        collectImmediately(playbackModel.durationMs, ::updateDuration)
        collectImmediately(playbackModel.repeatMode, ::updateRepeat)
        collectImmediately(playbackModel.isShuffled) { actionController?.updateShuffled(it) }
        collectImmediately(playbackModel.isPlaying, ::updatePlaying)
        collectImmediately(playbackModel.isSpeakerMuted, ::updateSpeakerMuted)
        collectImmediately(playbackModel.pagerQueue, ::updatePager)
        collectImmediately(playbackModel.bottomActions, ::applyBottomActions)
        collectImmediately(playbackModel.compactMetaFields) {
            updateCompactMeta(playbackModel.song.value)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    playbackModel.playbackAccent.collect {
                        views?.let { applyAccent(it.root) }
                        updateCompactMeta(playbackModel.song.value)
                    }
                }
                launch {
                    playbackModel.isLyricsLoading.collect { loading ->
                        isLyricsLoading = loading
                        views?.lyricsView?.setLoading(loading)
                        updateLyricsEmptyState()
                    }
                }
                launch {
                    playbackModel.currentLyric.collect { lyrics ->
                        Log.d(
                            "LyricUI",
                            "Observed lyric update, size: ${lyrics?.lines?.size}, isNull: ${lyrics == null}",
                        )
                        hasLyrics = lyrics != null && lyrics.lines.isNotEmpty()
                        views?.lyricsView?.setLyric(lyrics, playbackModel.currentLyricLine.value)
                        updateLyricsEmptyState()
                        updateLiveLyric(playbackModel.currentLyricLine.value)
                    }
                }
                launch {
                    playbackModel.resolvedLyric.collect { resolved ->
                        updateLyricsLanguageBadge(resolved)
                    }
                }
                launch {
                    playbackModel.subtitleTaskState.collect {
                        updateLyricsLanguageBadge(playbackModel.resolvedLyric.value)
                    }
                }
                launch {
                    playbackModel.currentLyricLine.collect { line ->
                        views?.lyricsView?.setCurrentLine(line)
                        updateLiveLyric(line)
                    }
                }
                launch {
                    playbackModel.inlineLyrics.flow.collect { command ->
                        if (command != null) {
                            playbackModel.inlineLyrics.consume()
                            if (activePreset != PlaybackLayoutPreset.LYRICS_FIRST) {
                                toggleLyrics(show = true)
                            }
                        }
                    }
                }
                launch {
                    playbackModel.closeInlineLyrics.flow.collect { command ->
                        if (command != null) {
                            playbackModel.closeInlineLyrics.consume()
                            if (activePreset != PlaybackLayoutPreset.LYRICS_FIRST && isLyricsShowing) {
                                toggleLyrics(show = false)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Refresh bookmark / work progress counts when returning from dialogs.
        updateCompactMeta(playbackModel.song.value)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LYRICS_SHOWING, isLyricsShowing)
    }

    override fun onDestroyBinding(binding: FragmentPlaybackPanelHostBinding) {
        musicRepository.removeUpdateListener(this)
        playbackModel.setInlineLyricsOpen(false)
        teardownViews()
        actionController?.release()
        actionController = null
        activePreset = null
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.userLibrary) {
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
                val song = playbackModel.song.value
                updateFavorite(song)
                updateCompactMeta(song)
            }
        }
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_toggle_lyrics) {
            toggleLyrics()
            return true
        }

        if (item.itemId == R.id.action_toggle_floating_lyrics) {
            floatingLyricsManager.toggleFromUi(requireContext())
            return true
        }

        if (item.itemId == R.id.action_open_equalizer) {
            actionController?.perform(PlaybackBottomAction.EQUALIZER)
            return true
        }

        return false
    }

    override fun onSeekConfirmed(positionDs: Long) {
        playbackModel.seekTo(positionDs)
    }

    private fun applyLayoutPreset(preset: PlaybackLayoutPreset) {
        if (activePreset == preset && views != null) return
        val binding = binding ?: return
        val controller = actionController ?: return
        val previousPreset = activePreset

        teardownViews()
        activePreset = preset
        binding.playbackPanelHost.removeAllViews()

        val layoutRes =
            when (preset) {
                PlaybackLayoutPreset.COVER_FIRST -> R.layout.fragment_playback_panel
                PlaybackLayoutPreset.LYRICS_FIRST -> R.layout.fragment_playback_panel_lyrics
                PlaybackLayoutPreset.COMPACT_INFO -> R.layout.fragment_playback_panel_compact
            }
        val inflated =
            LayoutInflater.from(requireContext())
                .inflate(layoutRes, binding.playbackPanelHost, false) as ConstraintLayout
        binding.playbackPanelHost.addView(inflated)

        val v = PlaybackPanelViews.bind(inflated)
        views = v
        baselineConstraints =
            if (preset == PlaybackLayoutPreset.COVER_FIRST) {
                ConstraintSet().apply { clone(v.root) }
            } else {
                null
            }

        // Bind configurable action buttons present in this layout.
        val boundButtons = linkedMapOf<PlaybackBottomAction, MaterialButton>()
        v.repeat?.let {
            boundButtons[PlaybackBottomAction.REPEAT] =
                controller.bind(PlaybackBottomAction.REPEAT, it)
        }
        v.equalizer?.let {
            boundButtons[PlaybackBottomAction.EQUALIZER] =
                controller.bind(PlaybackBottomAction.EQUALIZER, it)
        }
        v.lyricsToggle?.let {
            boundButtons[PlaybackBottomAction.LYRICS] =
                controller.bind(PlaybackBottomAction.LYRICS, it)
        }
        v.queueToggle?.let {
            boundButtons[PlaybackBottomAction.QUEUE] =
                controller.bind(PlaybackBottomAction.QUEUE, it)
        }
        actionButtons = boundButtons

        // Top bar actions
        v.collapse.setOnClickListener { playbackModel.openMain() }
        v.more.setOnClickListener {
            playbackModel.song.value?.let {
                listModel.openMenu(R.menu.playback_song, it, PlaySong.ByItself)
            }
        }
        if (preset == PlaybackLayoutPreset.COMPACT_INFO) {
            v.topTitle?.setOnClickListener { navigateToCurrentSong() }
        }
        v.topTitle?.isSelected = true

        // Cover carousel (Cover-First only)
        v.pager?.apply {
            adapter = coverPagerAdapter
            userAwarePagerCallback =
                UserAwarePagerCallback(this) { post { queueModel.goto(it) } }.also { it.attach() }
            setPageTransformer(CarouselTransformer())
            recycler().apply {
                isNestedScrollingEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            dampen()
            offscreenPageLimit = 1
        }

        // Mini cover (Lyrics-First & Compact-Info)
        v.miniCover?.apply {
            setOnClickListener { navigateToCurrentSong() }
            setOnLongClickListener {
                showFullscreenLyrics()
                true
            }
        }
        v.lyricsEmptyCover?.apply {
            setOnClickListener { navigateToCurrentSong() }
            setOnLongClickListener {
                showFullscreenLyrics()
                true
            }
        }

        // Track info actions
        v.song.apply {
            isSelected = preset != PlaybackLayoutPreset.COMPACT_INFO
            setOnClickListener { navigateToCurrentSong() }
            setOnLongClickListener {
                playbackModel.song.value?.let { detailModel.showSong(it) }
                true
            }
        }
        v.artist.apply {
            isSelected = preset != PlaybackLayoutPreset.COMPACT_INFO
            setOnClickListener { navigateToCurrentArtist() }
        }

        v.seekBar.listener = this
        v.skipPrev.apply {
            attachPressScale(0.92f)
            setOnClickListener {
                performCausalHaptic(strong = false)
                playbackModel.prev()
            }
        }
        v.playPause.apply {
            attachPressScale(0.93f)
            @SuppressLint("RestrictedApi")
            setCornerSpringForce(
                SpringForce().apply {
                    stiffness = 700f
                    dampingRatio = 0.9f
                }
            )
            setOnClickListener {
                performCausalHaptic(strong = true)
                playbackModel.togglePlaying()
            }
        }
        v.skipNext.apply {
            attachPressScale(0.92f)
            setOnClickListener {
                performCausalHaptic(strong = false)
                playbackModel.next()
            }
        }
        v.favorite.apply {
            attachPressScale(0.90f)
            setOnClickListener {
                performCausalHaptic(strong = true)
                toggleFavorite()
            }
        }

        v.audioBadge?.apply {
            attachPressScale(0.96f)
            setOnClickListener {
                playbackModel.song.value?.let { detailModel.showSong(it) }
            }
        }
        (v.audioBadge?.parent as? View)?.addOnLayoutChangeListener(audioSpecLayoutListener)
        v.bottomActions?.addOnLayoutChangeListener(audioSpecLayoutListener)
        v.lyricsToggle?.setOnLongClickListener {
            floatingLyricsManager.toggleFromUi(requireContext())
            true
        }
        v.speakerMuted.setOnClickListener { playbackModel.allowSpeakerAudio() }

        // Lyrics callbacks
        v.lyricsView?.apply {
            onLyricClicked = { line -> playbackModel.seekToMs(line.timeMs) }
            onBackgroundClicked =
                if (preset == PlaybackLayoutPreset.LYRICS_FIRST) {
                    null
                } else {
                    { toggleLyrics(show = false) }
                }
            onLyricsLongClicked = { showFullscreenLyrics() }
            onLanguageButtonClicked = { showLyricTrackSheet() }
        }
        v.liveLyricLine?.setOnClickListener { showFullscreenLyrics() }

        // Synchronize current ViewModel state into the freshly inflated preset.
        if (preset == PlaybackLayoutPreset.LYRICS_FIRST) {
            isLyricsShowing = true
        } else if (previousPreset != null && previousPreset != preset) {
            isLyricsShowing = false
        }
        playbackModel.setInlineLyricsOpen(
            isLyricsShowing && preset != PlaybackLayoutPreset.LYRICS_FIRST
        )

        updateSong(playbackModel.song.value)
        updateDuration(playbackModel.durationMs.value)
        updatePosition(playbackModel.positionDs.value)
        updateRepeat(playbackModel.repeatMode.value)
        actionController?.updateShuffled(playbackModel.isShuffled.value)
        updatePlaying(playbackModel.isPlaying.value)
        updateSpeakerMuted(playbackModel.isSpeakerMuted.value)
        applyBottomActions(playbackModel.bottomActions.value)
        playbackModel.pagerQueue.value.let(::updatePager)

        val currentLyrics = playbackModel.currentLyric.value
        isLyricsLoading = playbackModel.isLyricsLoading.value
        hasLyrics = currentLyrics != null && currentLyrics.lines.isNotEmpty()
        v.lyricsView?.setLoading(isLyricsLoading)
        v.lyricsView?.setLyric(currentLyrics, playbackModel.currentLyricLine.value)
        v.lyricsView?.setCurrentLine(playbackModel.currentLyricLine.value)
        updateLyricsLanguageBadge(playbackModel.resolvedLyric.value)
        updateLyricsEmptyState()
        updateLiveLyric(playbackModel.currentLyricLine.value)
        if (preset == PlaybackLayoutPreset.COVER_FIRST) {
            applyCoverFirstLayout()
        } else if (preset == PlaybackLayoutPreset.COMPACT_INFO) {
            updateCompactLyricsVisibility()
        }
        applyAccent(v.root)
    }

    private fun teardownViews() {
        val v = views ?: return
        org.oxycblt.auxio.ui.Effect.cancel(v.lyricsView)
        org.oxycblt.auxio.ui.Effect.cancel(v.coverGlow)
        org.oxycblt.auxio.ui.Effect.cancel(v.pager)
        org.oxycblt.auxio.ui.Effect.cancel(v.metaCard)
        org.oxycblt.auxio.ui.Effect.cancel(v.playPause)
        org.oxycblt.auxio.ui.Effect.cancel(v.skipPrev)
        org.oxycblt.auxio.ui.Effect.cancel(v.skipNext)
        org.oxycblt.auxio.ui.Effect.cancel(v.favorite)
        org.oxycblt.auxio.ui.Effect.cancel(v.audioBadge)
        v.topTitle?.let {
            it.isSelected = false
            org.oxycblt.auxio.ui.Effect.cancel(it)
        }
        lastPlayingState = null
        actionController?.clearBindings()
        actionButtons.values.forEach { it.setOnLongClickListener(null) }
        actionButtons.clear()
        v.collapse.setOnClickListener(null)
        v.more.setOnClickListener(null)
        v.topTitle?.setOnClickListener(null)
        v.audioBadge?.setOnClickListener(null)
        (v.audioBadge?.parent as? View)?.removeOnLayoutChangeListener(audioSpecLayoutListener)
        v.bottomActions?.removeOnLayoutChangeListener(audioSpecLayoutListener)
        v.lyricsToggle?.setOnLongClickListener(null)
        v.speakerMuted.setOnClickListener(null)
        v.favorite.setOnClickListener(null)
        v.skipPrev.setOnClickListener(null)
        v.playPause.setOnClickListener(null)
        v.skipNext.setOnClickListener(null)
        v.seekBar.listener = null
        v.song.isSelected = false
        v.song.setOnClickListener(null)
        v.song.setOnLongClickListener(null)
        v.artist.isSelected = false
        v.artist.setOnClickListener(null)
        v.miniCover?.setOnClickListener(null)
        v.miniCover?.setOnLongClickListener(null)
        v.lyricsEmptyCover?.setOnClickListener(null)
        v.lyricsEmptyCover?.setOnLongClickListener(null)
        userAwarePagerCallback?.release()
        userAwarePagerCallback = null
        v.pager?.adapter = null
        v.lyricsView?.onLyricClicked = null
        v.lyricsView?.onBackgroundClicked = null
        v.lyricsView?.onLyricsLongClicked = null
        v.lyricsView?.onLanguageButtonClicked = null
        v.liveLyricLine?.setOnClickListener(null)
        baselineConstraints = null
        views = null
    }

    private fun applyAccent(root: View) {
        val ctx = requireContext()
        val isNight = ctx.isNight
        val raw =
            playbackModel.playbackAccent.value ?: AccentThemer.playbackAccent(uiSettings, isNight)
        PlaybackAccent.applyForSurface(root, raw, dark = isNight)
        updateCoverAmbientGlow(raw, isNight)
    }

    /** 在大封面背后铺一层极克制的封面主色径向光晕，拉开封面与哑光底面的空间层次。 */
    private fun updateCoverAmbientGlow(rawAccent: Int, isNight: Boolean) {
        val glow = views?.coverGlow ?: return
        val centerAlpha = if (isNight) 38 else 24
        val midAlpha = if (isNight) 16 else 10
        val centerColor = androidx.core.graphics.ColorUtils.setAlphaComponent(rawAccent, centerAlpha)
        val midColor = androidx.core.graphics.ColorUtils.setAlphaComponent(rawAccent, midAlpha)
        val transparent = androidx.core.graphics.ColorUtils.setAlphaComponent(rawAccent, 0)
        val drawable =
            android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(centerColor, midColor, transparent),
                )
                .apply {
                    gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                    setGradientCenter(0.5f, 0.5f)
                    val radiusPx =
                        (maxOf(glow.width, glow.height).takeIf { it > 0 }
                            ?: (220f * resources.displayMetrics.density).toInt()) * 0.58f
                    gradientRadius = radiusPx
                }
        glow.background = drawable
        glow.alpha = if (isLyricsShowing) 0f else 1f
        if (glow.width == 0 || glow.height == 0) {
            glow.post {
                val bg = glow.background as? android.graphics.drawable.GradientDrawable ?: return@post
                val r = maxOf(glow.width, glow.height) * 0.58f
                if (r > 0f) {
                    bg.gradientRadius = r
                    glow.invalidate()
                }
            }
        }
    }

    private fun updateDuration(durationMs: Long) {
        if (durationMs > 0) {
            views?.seekBar?.durationDs = durationMs.msToDs()
        }
    }

    private fun updateSong(song: Song?) {
        if (song == null) return
        val v = views ?: return
        val context = requireContext()
        L.d("Updating song display: $song")
        v.song.text = song.name.resolve(context)
        v.artist.text = playbackSubtitle(context, song)
        v.topTitle?.text =
            if (activePreset == PlaybackLayoutPreset.COMPACT_INFO) {
                DoujinAggregator.displayName(song.album, context)
            } else {
                song.name.resolve(context)
            }
        v.miniCover?.bind(song)
        v.lyricsEmptyCover?.bind(song)

        val effDurationMs = song.durationMs.takeIf { it > 0 } ?: playbackModel.durationMs.value
        v.seekBar.durationDs = effDurationMs.msToDs()

        audioSpecTiers = AudioFormatHelper.formatAudioSpecTiers(song)
        val fullSpec = audioSpecTiers.firstOrNull().orEmpty()
        v.audioBadge?.contentDescription = context.getString(R.string.lbl_spec) + " " + fullSpec
        hasAudioSpec = fullSpec.isNotBlank()
        updateAdaptiveAudioSpec()

        if (activePreset == PlaybackLayoutPreset.COVER_FIRST) {
            updateCoverFirstVisibility()
        }
        updateFavorite(song)
        updateLiveLyric(playbackModel.currentLyricLine.value)
        updateCompactMeta(song)
    }

    private fun updateCompactMeta(song: Song?) {
        val v = views ?: return
        val container = v.metaContainer ?: return
        if (activePreset != PlaybackLayoutPreset.COMPACT_INFO) return
        val ctx = context ?: return

        container.removeAllViews()
        if (song == null) return

        val items =
            CompactMetaFormatter.buildItems(
                context = ctx,
                song = song,
                fields = playbackModel.compactMetaFields.value,
                workProgressStore = workProgressStore,
                bookmarkStore = bookmarkStore,
                libraryAlbums = musicRepository.library?.albums,
            )

        val inflater = LayoutInflater.from(ctx)
        val rawAccent =
            playbackModel.playbackAccent.value
                ?: AccentThemer.playbackAccent(uiSettings, ctx.isNight)
        val surfaceBg = androidx.core.content.ContextCompat.getColor(ctx, R.color.playback_surface)
        val accentColor =
            org.oxycblt.auxio.ui.accent.AccentPalette.playbackColorsForSurface(
                    rawAccent,
                    dark = ctx.isNight,
                    background = surfaceBg,
                )
                .accent

        if (items.isEmpty()) {
            v.metaCard?.isVisible = false
            return
        }
        if (!isLyricsShowing) {
            v.metaCard?.isVisible = true
        }

        items.forEach { item ->
            val row = inflater.inflate(R.layout.item_compact_meta_row, container, false)
            row.findViewById<TextView>(R.id.compact_meta_label).text = item.label
            val valueView = row.findViewById<TextView>(R.id.compact_meta_value)
            valueView.text = item.value
            if (item.accentValue) {
                valueView.setTextColor(accentColor)
            }
            when (item.action) {
                CompactMetaAction.OPEN_ALBUM -> {
                    row.isClickable = true
                    row.isFocusable = true
                    row.setOnClickListener { navigateToCurrentSong() }
                }
                CompactMetaAction.OPEN_ARTIST -> {
                    row.isClickable = true
                    row.isFocusable = true
                    row.setOnClickListener { navigateToCurrentArtist() }
                }
                CompactMetaAction.OPEN_BOOKMARKS -> {
                    row.isClickable = true
                    row.isFocusable = true
                    row.setOnClickListener { showBookmarks(song) }
                }
                CompactMetaAction.OPEN_SONG_DETAIL -> {
                    row.isClickable = true
                    row.isFocusable = true
                    row.setOnClickListener { detailModel.showSong(song) }
                }
                CompactMetaAction.NONE -> {
                    row.isClickable = false
                    row.isFocusable = false
                }
            }
            container.addView(row)
        }
    }

    private fun showBookmarks(song: Song) {
        if (parentFragmentManager.findFragmentByTag(BookmarkListDialogFragment.TAG) == null) {
            BookmarkListDialogFragment.newInstance(song.album.uid.toString())
                .show(parentFragmentManager, BookmarkListDialogFragment.TAG)
        }
    }

    private fun updateLyricsEmptyState() {
        val v = views ?: return
        if (activePreset != PlaybackLayoutPreset.LYRICS_FIRST) return
        val showLyricsView = hasLyrics || isLyricsLoading
        v.lyricsView?.isVisible = showLyricsView
        v.lyricsEmptyContainer?.isVisible = !showLyricsView
        if (hasLyrics) {
            v.lyricsView?.onShow()
        }
    }

    private fun updateLiveLyric(line: LyricLine?) {
        val v = views ?: return
        val liveView = v.liveLyricLine ?: return
        val context = context ?: return
        val currentSong = playbackModel.song.value
        val text =
            if (line != null && line.text.isNotBlank()) {
                if (!line.translation.isNullOrBlank()) {
                    "${line.text} (${line.translation})"
                } else {
                    line.text
                }
            } else if (currentSong != null) {
                val albumArtist = currentSong.album.artists.resolveNames(context)
                val songArtist = currentSong.artists.resolveNames(context)
                val albumName = currentSong.album.name.resolve(context)
                when {
                    albumArtist.isNotBlank() && albumArtist != songArtist -> albumArtist
                    albumName.isNotBlank() && albumName != currentSong.name.resolve(context) ->
                        albumName
                    else -> albumArtist.ifBlank { songArtist }
                }
            } else {
                ""
            }
        liveView.text = text
    }

    private fun getFavoritesPlaylist(): Playlist? {
        val library = musicRepository.library ?: return null
        val ctx = context ?: return null
        return library.findFavoritesPlaylist(ctx)
    }

    private fun isSongFavorite(song: Song?): Boolean {
        if (song == null) return false
        val library = musicRepository.library ?: return false
        val ctx = context ?: return false
        return library.isSongFavorite(ctx, song)
    }

    private fun updateFavorite(song: Song?) {
        val isFav = isSongFavorite(song)
        val v = views ?: return
        v.favorite.apply {
            isActivated = isFav
            isSelected = isFav
            contentDescription =
                if (isFav) {
                    getString(R.string.msg_favorite_removed)
                } else {
                    getString(R.string.msg_favorite_added)
                }
        }
    }

    private fun toggleFavorite() {
        val song = playbackModel.song.value ?: return
        val favName = getString(R.string.lbl_favorite_playlist)
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val favPlaylist = getFavoritesPlaylist()
            if (favPlaylist != null) {
                val isFav = favPlaylist.songs.any { it.uid == song.uid }
                if (isFav) {
                    val remaining = favPlaylist.songs.filter { it.uid != song.uid }
                    musicRepository.rewritePlaylist(favPlaylist, remaining)
                    withContext(Dispatchers.Main) { updateFavorite(song) }
                } else {
                    musicRepository.addToPlaylist(listOf(song), favPlaylist)
                    withContext(Dispatchers.Main) { updateFavorite(song) }
                }
            } else {
                musicRepository.createPlaylist(favName, listOf(song))
                withContext(Dispatchers.Main) { updateFavorite(song) }
            }
        }
    }

    private fun updateParent(parent: MusicParent?) {
        // Parent context can be utilized if needed
    }

    private fun updatePosition(positionDs: Long) {
        views?.seekBar?.positionDs = positionDs
    }

    private fun updateRepeat(repeatMode: RepeatMode) {
        actionController?.updateRepeat(repeatMode)
    }

    private fun updatePlaying(isPlaying: Boolean) {
        val v = views ?: return
        v.playPause.isChecked = isPlaying
        if (lastPlayingState != null && lastPlayingState != isPlaying) {
            v.playPause.scaleX = 0.90f
            v.playPause.scaleY = 0.90f
            org.oxycblt.auxio.ui.Spatial.FAST.scale(v.playPause, 1f)
        }
        lastPlayingState = isPlaying
        v.seekBar.setWaveEnabled(isPlaying)
    }

    private fun updateSpeakerMuted(muted: Boolean) {
        views?.speakerMuted?.isVisible = muted
    }

    private fun applyCoverFirstLayout() {
        val v = views ?: return
        val baseline = baselineConstraints ?: return
        val constraints = ConstraintSet().apply { clone(baseline) }
        if (isLyricsShowing) {
            val margin = dp(16)
            constraints.connect(
                R.id.playback_lyrics_view,
                ConstraintSet.TOP,
                R.id.playback_top_bar,
                ConstraintSet.BOTTOM,
                margin,
            )
            constraints.connect(
                R.id.playback_lyrics_view,
                ConstraintSet.BOTTOM,
                R.id.playback_seek_bar,
                ConstraintSet.TOP,
                margin,
            )
            constraints.connect(
                R.id.playback_lyrics_view,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                margin,
            )
            constraints.connect(
                R.id.playback_lyrics_view,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
                margin,
            )
            constraints.setDimensionRatio(R.id.playback_lyrics_view, null)
        }
        constraints.applyTo(v.root)
        updateCoverFirstVisibility()
    }

    private fun updateCoverFirstVisibility() {
        val v = views ?: return
        val showLyrics = isLyricsShowing
        v.topTitle?.let { titleView ->
            org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(
                titleView,
                if (showLyrics) 1f else 0f,
                View.GONE,
            )
        }
        v.infoContainer?.isVisible = !showLyrics
        v.favorite.isVisible = !showLyrics
        v.audioBadge?.isVisible = hasAudioSpec
        v.liveLyricLine?.isVisible = !showLyrics
        val lyricsBtn = actionButtons[PlaybackBottomAction.LYRICS] ?: v.lyricsToggle
        lyricsBtn?.setIconResource(
            if (showLyrics) R.drawable.ic_album_24 else R.drawable.ic_lyrics_24
        )
        lyricsBtn?.contentDescription =
            getString(if (showLyrics) R.string.desc_toggle_cover else R.string.desc_toggle_lyrics)
        // Avoid duplicate cover-return buttons when the bottom bar already has the lyrics/cover toggle.
        v.lyricsView?.showCloseButton =
            PlaybackBottomAction.LYRICS !in playbackModel.bottomActions.value
    }

    private fun updateCompactLyricsVisibility() {
        val v = views ?: return
        val showLyrics = isLyricsShowing
        v.metaCard?.isVisible = !showLyrics
        v.lyricsView?.isVisible = showLyrics
        v.lyricsView?.alpha = if (showLyrics) 1f else 0f
        val lyricsBtn = actionButtons[PlaybackBottomAction.LYRICS] ?: v.lyricsToggle
        lyricsBtn?.setIconResource(
            if (showLyrics) R.drawable.ic_details_24 else R.drawable.ic_lyrics_24
        )
        lyricsBtn?.contentDescription =
            getString(if (showLyrics) R.string.desc_toggle_cover else R.string.desc_toggle_lyrics)
    }

    private fun getOrCreateActionButton(
        action: PlaybackBottomAction,
        parent: ViewGroup,
    ): MaterialButton {
        val controller = requireNotNull(actionController)
        val existing = actionButtons[action]
        if (existing != null) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            controller.bind(action, existing)
            if (action == PlaybackBottomAction.LYRICS) {
                existing.setOnLongClickListener {
                    floatingLyricsManager.toggleFromUi(requireContext())
                    true
                }
            }
            return existing
        }
        val created =
            ItemPlaybackBottomActionBinding.inflate(
                    LayoutInflater.from(requireContext()),
                    parent,
                    false,
                )
                .root
        created.id = View.generateViewId()
        controller.bind(action, created)
        if (action == PlaybackBottomAction.LYRICS) {
            created.setOnLongClickListener {
                floatingLyricsManager.toggleFromUi(requireContext())
                true
            }
        }
        actionButtons[action] = created
        return created
    }

    private fun isDualPaneQueueVisible(): Boolean =
        requireActivity().findViewById<View>(R.id.queue_sheet) != null &&
            resources.configuration.smallestScreenWidthDp >= 600 &&
            resources.configuration.screenWidthDp >= 720

    private fun applyBottomActions(actions: List<PlaybackBottomAction>) {
        val v = views ?: return
        val controller = actionController ?: return
        val dualPane = isDualPaneQueueVisible()
        val effectiveActions =
            if (dualPane) actions.filter { it != PlaybackBottomAction.QUEUE } else actions
        if (dualPane) {
            v.queueToggle?.isVisible = false
        }
        if (activePreset == PlaybackLayoutPreset.LYRICS_FIRST) {
            if (effectiveActions.size <= 2) {
                v.bottomActions?.apply {
                    removeAllViews()
                    isVisible = false
                }
                v.lyricsLeftSlot?.let { slot ->
                    slot.isVisible = true
                    val act = effectiveActions.getOrNull(0)
                    val btn = controller.renderSlot(slot, act)
                    if (act == PlaybackBottomAction.LYRICS) {
                        btn?.setOnLongClickListener {
                            floatingLyricsManager.toggleFromUi(requireContext())
                            true
                        }
                    }
                }
                v.lyricsRightSlot?.let { slot ->
                    slot.isVisible = true
                    val act = effectiveActions.getOrNull(1)
                    val btn = controller.renderSlot(slot, act)
                    if (act == PlaybackBottomAction.LYRICS) {
                        btn?.setOnLongClickListener {
                            floatingLyricsManager.toggleFromUi(requireContext())
                            true
                        }
                    }
                }
            } else {
                v.lyricsLeftSlot?.let { slot ->
                    controller.renderSlot(slot, null)
                    slot.isVisible = false
                }
                v.lyricsRightSlot?.let { slot ->
                    controller.renderSlot(slot, null)
                    slot.isVisible = false
                }
                v.bottomActions?.let { row ->
                    row.isVisible = true
                    row.removeAllViews()
                    val sizePx = dp(if (effectiveActions.size >= 7) 38 else 40)
                    val gapPx = dp(if (effectiveActions.size > 6) 2 else 6)
                    effectiveActions.forEachIndexed { index, action ->
                        val btn = getOrCreateActionButton(action, row)
                        btn.layoutParams =
                            LinearLayout.LayoutParams(sizePx, sizePx).apply {
                                marginStart = if (index == 0) 0 else gapPx
                            }
                        row.addView(btn)
                    }
                }
            }
            controller.updateRepeat(playbackModel.repeatMode.value)
            controller.updateShuffled(playbackModel.isShuffled.value)
            applyAccent(v.root)
            updateSpeakerMuted(playbackModel.isSpeakerMuted.value)
            return
        }

        val bottomActions = v.bottomActions
        if (bottomActions != null) {
            bottomActions.removeAllViews()
            val sizePx =
                dp(
                    when {
                        effectiveActions.size >= 7 -> 38
                        else -> 40
                    }
                )
            val gapPx = dp(2)
            effectiveActions.forEachIndexed { index, action ->
                val btn = getOrCreateActionButton(action, bottomActions)
                btn.layoutParams =
                    LinearLayout.LayoutParams(sizePx, sizePx).apply {
                        marginStart = if (index == 0) 0 else gapPx
                    }
                bottomActions.addView(btn)
            }
            (v.speakerMuted.parent as? ViewGroup)?.removeView(v.speakerMuted)
            bottomActions.addView(v.speakerMuted)
        } else {
            v.controls?.let { controls ->
                controls.removeAllViews()
                val available = effectiveActions.map { getOrCreateActionButton(it, controls) }
                val split = (available.size + 1) / 2
                available.take(split).forEach(controls::addView)
                controls.addView(weightedSpace())
                controls.addView(v.skipPrev)
                controls.addView(weightedSpace())
                controls.addView(v.playPause)
                controls.addView(weightedSpace())
                controls.addView(v.skipNext)
                controls.addView(weightedSpace())
                available.drop(split).forEach(controls::addView)
                controls.addView(weightedSpace())
                (v.speakerMuted.parent as? ViewGroup)?.removeView(v.speakerMuted)
                controls.addView(v.speakerMuted)
            }
        }
        controller.updateRepeat(playbackModel.repeatMode.value)
        controller.updateShuffled(playbackModel.isShuffled.value)
        if (activePreset == PlaybackLayoutPreset.COVER_FIRST) {
            updateCoverFirstVisibility()
        }
        applyAccent(v.root)
        updateSpeakerMuted(playbackModel.isSpeakerMuted.value)
        v.bottomActions?.post { updateAdaptiveAudioSpec() }
    }

    private fun updateAdaptiveAudioSpec() {
        val v = views ?: return
        val specView = v.audioSpec ?: return
        val badge = v.audioBadge ?: return
        if (audioSpecTiers.isEmpty()) {
            specView.text = ""
            return
        }
        val bottomBar = badge.parent as? View
        val actionsRow = v.bottomActions
        val chosen =
            if (
                bottomBar != null &&
                    bottomBar.width > 0 &&
                    actionsRow != null &&
                    actionsRow.parent === bottomBar
            ) {
                val badgeMargins =
                    (badge.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                        it.marginStart + it.marginEnd
                    } ?: 0
                val innerPadding = dp(16)
                val maxTextWidth =
                    (bottomBar.width - actionsRow.width - badgeMargins - innerPadding - dp(2))
                        .coerceAtLeast(0)
                val fit =
                    audioSpecTiers.firstOrNull { candidate ->
                        specView.paint.measureText(candidate) <= maxTextWidth
                    }
                if (fit == null) {
                    badge.isVisible = false
                    return
                }
                badge.isVisible = true
                fit
            } else {
                badge.isVisible = true
                audioSpecTiers.first()
            }
        if (specView.text?.toString() != chosen) {
            specView.text = chosen
        }
    }

    private fun weightedSpace() =
        Space(requireContext()).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun updatePager(queue: PagerQueue) {
        val pager = views?.pager ?: return
        pager.apply {
            if (!isAttachedToWindow) {
                post { updatePagerImpl(queue) }
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isHardwareAccelerated) {
                viewTreeObserver.registerFrameCommitCallback {
                    post { postOnAnimation { updatePagerImpl(queue) } }
                }
                postInvalidateOnAnimation()
            } else {
                postOnAnimation { postOnAnimation { updatePagerImpl(queue) } }
            }
        }
    }

    private fun updatePagerImpl(queue: PagerQueue) {
        val pager = views?.pager ?: return

        val command = playbackModel.pagerCommand.consume()
        if (command == null) {
            coverPagerAdapter.update(queue.queue, null)
            pager.setCurrentItem(queue.index, false)
            return
        }

        if (command.update != null) {
            coverPagerAdapter.update(queue.queue, command.update)
        }

        if (command.scroll != null) {
            val delta = pager.currentItem - command.scroll
            if (delta == 0) {
                return
            }
            if (command.update == null && abs(delta) == 1) {
                pager.smoothScrollByPageTo(command.scroll)
            } else {
                pager.setCurrentItem(command.scroll, false)
            }
        }
    }

    private fun navigateToCurrentSong() {
        playbackModel.song.value?.let(detailModel::showAlbum)
    }

    private fun navigateToCurrentArtist() {
        playbackModel.song.value?.let(detailModel::showArtist)
    }

    override fun seek(direction: Direction) {
        when (direction) {
            Direction.FORWARDS -> playbackModel.stepForward()
            Direction.BACKWARDS -> playbackModel.stepBackwards()
        }
    }

    override fun onSingleTap() {
        toggleLyrics()
    }

    override fun onLongPress() {
        showFullscreenLyrics()
    }

    private fun showFullscreenLyrics() {
        if (childFragmentManager.findFragmentByTag(FullscreenLyricsDialog.TAG) == null) {
            FullscreenLyricsDialog.newInstance()
                .show(childFragmentManager, FullscreenLyricsDialog.TAG)
        }
    }

    private fun showLyricTrackSheet() {
        if (playbackModel.song.value == null) return
        if (childFragmentManager.findFragmentByTag(LyricTrackSheetDialog.TAG) == null) {
            LyricTrackSheetDialog.newInstance()
                .show(childFragmentManager, LyricTrackSheetDialog.TAG)
        }
    }

    private fun updateLyricsLanguageBadge(
        resolved: org.oxycblt.auxio.playback.lyrics.ResolvedLyric
    ) {
        val ctx = context ?: return
        val song = playbackModel.song.value
        val taskState = playbackModel.subtitleTaskState.value
        val badge =
            when {
                taskState.isRunningFor(song) && !taskState.badgeText.isNullOrBlank() ->
                    taskState.badgeText
                playbackModel.currentLyricBundle.value.hasMultipleTracks ->
                    resolved.formatLanguageBadge(ctx)
                playbackModel.currentLyricBundle.value.isNotEmpty ->
                    ctx.getString(R.string.lbl_badge_ai_translate)
                song != null ->
                    ctx.getString(R.string.lbl_badge_generate_sub)
                else -> null
            }
        views?.lyricsView?.setLanguageBadge(badge)
    }

    private fun toggleLyrics(show: Boolean = !isLyricsShowing) {
        val preset = activePreset ?: return
        if (preset == PlaybackLayoutPreset.LYRICS_FIRST) {
            // Lyrics are always on screen in Lyrics-First; open immersive fullscreen on explicit
            // request.
            showFullscreenLyrics()
            return
        }
        if (isLyricsShowing == show) return
        isLyricsShowing = show
        playbackModel.setInlineLyricsOpen(show)

        val v = views ?: return
        val lyricsView = v.lyricsView ?: return

        if (preset == PlaybackLayoutPreset.COMPACT_INFO) {
            val metaCard = v.metaCard ?: return
            if (show) {
                lyricsView.onShow()
                org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(lyricsView, 1f, View.GONE)
                org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(metaCard, 0f, View.INVISIBLE)
            } else {
                org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(metaCard, 1f, View.INVISIBLE)
                org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(lyricsView, 0f, View.GONE)
            }
            v.lyricsToggle?.setIconResource(
                if (show) R.drawable.ic_details_24 else R.drawable.ic_lyrics_24
            )
            return
        }

        val pager = v.pager ?: return
        androidx.transition.TransitionManager.beginDelayedTransition(
            v.root,
            androidx.transition.ChangeBounds().apply {
                duration =
                    resources
                        .getInteger(
                            com.google.android.material.R.integer.m3_sys_motion_duration_short4
                        )
                        .toLong()
            },
        )
        applyCoverFirstLayout()
        if (show) {
            lyricsView.onShow()
            org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(lyricsView, 1f, View.GONE)
            org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(pager, 0f, View.INVISIBLE)
            v.coverGlow?.let { org.oxycblt.auxio.ui.Effect.DEFAULT.alpha(it, 0f) }
        } else {
            org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(pager, 1f, View.INVISIBLE)
            org.oxycblt.auxio.ui.Effect.DEFAULT.alphaVisibility(lyricsView, 0f, View.GONE)
            v.coverGlow?.let { org.oxycblt.auxio.ui.Effect.DEFAULT.alpha(it, 1f) }
        }
    }

    /** Unified view contract shared across Cover-First, Lyrics-First, and Compact-Info XMLs. */
    private class PlaybackPanelViews(
        val root: ConstraintLayout,
        val collapse: MaterialButton,
        val more: MaterialButton,
        val topTitle: TextView?,
        val coverGlow: View?,
        val pager: ViewPager2?,
        val miniCover: CoverView?,
        val lyricsView: PlaybackLyricsView?,
        val lyricsEmptyContainer: View?,
        val lyricsEmptyCover: CoverView?,
        val infoContainer: View?,
        val song: TextView,
        val artist: TextView,
        val favorite: MaterialButton,
        val liveLyricLine: TextView?,
        val metaCard: View?,
        val metaContainer: LinearLayout?,
        val seekBar: StyledSeekBar,
        val skipPrev: ScaledPlaybackButton,
        val playPause: ScaledPlaybackButton,
        val skipNext: ScaledPlaybackButton,
        val audioBadge: View?,
        val audioSpec: TextView?,
        val bottomActions: LinearLayout?,
        val controls: LinearLayout?,
        val repeat: MaterialButton?,
        val equalizer: MaterialButton?,
        val lyricsToggle: MaterialButton?,
        val queueToggle: MaterialButton?,
        val lyricsLeftSlot: FrameLayout?,
        val lyricsRightSlot: FrameLayout?,
        val speakerMuted: MaterialButton,
    ) {
        companion object {
            fun bind(root: ConstraintLayout) =
                PlaybackPanelViews(
                    root = root,
                    collapse = root.findViewById(R.id.playback_collapse),
                    more = root.findViewById(R.id.playback_more),
                    topTitle = root.findViewById(R.id.playback_top_title),
                    coverGlow = root.findViewById(R.id.playback_cover_glow),
                    pager = root.findViewById(R.id.playback_pager),
                    miniCover = root.findViewById(R.id.playback_mini_cover),
                    lyricsView = root.findViewById(R.id.playback_lyrics_view),
                    lyricsEmptyContainer = root.findViewById(R.id.playback_lyrics_empty_container),
                    lyricsEmptyCover = root.findViewById(R.id.playback_lyrics_empty_cover),
                    infoContainer = root.findViewById(R.id.playback_info_container),
                    song = root.findViewById(R.id.playback_song),
                    artist = root.findViewById(R.id.playback_artist),
                    favorite = root.findViewById(R.id.playback_favorite),
                    liveLyricLine = root.findViewById(R.id.playback_live_lyric_line),
                    metaCard = root.findViewById(R.id.playback_meta_card),
                    metaContainer = root.findViewById(R.id.playback_meta_container),
                    seekBar = root.findViewById(R.id.playback_seek_bar),
                    skipPrev = root.findViewById(R.id.playback_skip_prev),
                    playPause = root.findViewById(R.id.playback_play_pause),
                    skipNext = root.findViewById(R.id.playback_skip_next),
                    audioBadge = root.findViewById(R.id.playback_audio_badge),
                    audioSpec = root.findViewById(R.id.playback_audio_spec),
                    bottomActions = root.findViewById(R.id.playback_bottom_actions),
                    controls = null,
                    repeat = root.findViewById(R.id.playback_repeat),
                    equalizer = root.findViewById(R.id.playback_equalizer),
                    lyricsToggle = root.findViewById(R.id.playback_lyrics_toggle),
                    queueToggle = root.findViewById(R.id.playback_queue_toggle),
                    lyricsLeftSlot = root.findViewById(R.id.playback_lyrics_left_slot),
                    lyricsRightSlot = root.findViewById(R.id.playback_lyrics_right_slot),
                    speakerMuted = root.findViewById(R.id.playback_speaker_muted),
                )
        }
    }

    private companion object {
        const val STATE_LYRICS_SHOWING = "auxio.playback_panel.lyrics_showing"
    }
}
