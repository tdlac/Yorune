/*
 * Copyright (c) 2026 Auxio Project
 * Modified by tdlac, 2026
 * SongDetailDialog.kt is part of Auxio.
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

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.text.format.Formatter
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.google.android.material.bottomsheet.BackportBottomSheetBehavior
import com.google.android.material.bottomsheet.BackportBottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import java.net.URLDecoder
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogSongDetailBinding
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.AudioFormatHelper
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.review.ReviewCard
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getSystemServiceCompat
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.webdav.GenreSplitter
import org.oxycblt.auxio.webdav.WebDavLibraryCache
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.rjCode
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/** 曲目属性底部抽屉：采用 Auxio 原生 M3 主题配色、单行音频规格胶囊与可自定义流派标签。 */
@AndroidEntryPoint
class SongDetailDialog : ViewBindingBottomSheetDialogFragment<DialogSongDetailBinding>() {
    private val detailModel: DetailViewModel by activityViewModels()
    private val args: SongDetailDialogArgs by navArgs()
    @Inject lateinit var reviewStore: ReviewStore
    @Inject lateinit var webDavLibraryCache: WebDavLibraryCache
    @Inject lateinit var customTagStore: CustomTagStore

    /** 当前展示的是哪首歌。歌词是异步读回来的，回来时得确认这首歌没被换掉。 */
    private var shownSongUid: Music.UID? = null
    private var currentSong: Song? = null
    private var currentSummaryText: String = ""

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogSongDetailBinding.inflate(inflater)

    override fun onStart() {
        super.onStart()
        val sheetDialog = dialog as? BackportBottomSheetDialog ?: return
        val maxHeightPx = (resources.displayMetrics.heightPixels * 0.88f).toInt()
        sheetDialog.behavior.maxHeight = maxHeightPx
        sheetDialog.behavior.skipCollapsed = true
        sheetDialog.behavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
    }

    override fun onBindingCreated(binding: DialogSongDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.btnCloseSheet.setOnClickListener { dismiss() }
        binding.btnConfirm.setOnClickListener { dismiss() }
        binding.btnCopyAll.setOnClickListener {
            if (currentSummaryText.isNotBlank()) {
                copyToClipboard(getString(R.string.lbl_props), currentSummaryText)
                requireContext().showToast(R.string.lbl_copied)
            }
        }

        detailModel.setSong(args.songUid)
        detailModel.toShow.consume()
        collectImmediately(detailModel.currentSong, ::updateSong)
        collectImmediately(customTagStore.tags) {
            currentSong?.let { song -> bindGenreTags(song) }
        }
    }

    private fun updateSong(song: Song?) {
        if (song == null) {
            L.d("No song to show, navigating away")
            findNavController().navigateUp()
            return
        }
        val context = requireContext()
        val binding = requireBinding()
        shownSongUid = song.uid
        currentSong = song

        // 1. RJ / BJ Code Chip
        val rj = song.rjCode
        if (!rj.isNullOrBlank()) {
            binding.chipRjCode.isVisible = true
            binding.textRjCode.text = rj
            binding.chipRjCode.setOnClickListener {
                copyToClipboard("RJ Code", rj)
                val msg = getString(R.string.lbl_copied_rj, rj)
                Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
            }
        } else {
            binding.chipRjCode.isVisible = false
        }

        // 2. Audio Specification Chip (严格单行，不折行)
        val specText = AudioFormatHelper.formatAudioSpec(song)
        if (specText.isNotBlank()) {
            binding.chipAudioSpec.isVisible = true
            binding.textAudioSpec.text = specText
        } else {
            binding.chipAudioSpec.isVisible = false
        }
        binding.scrollChips.isVisible = binding.chipRjCode.isVisible || binding.chipAudioSpec.isVisible

        // 3. Track # & Disc #
        val trackText =
            if (song is WebDavSong) {
                val tNo = if (song.trackNo > 0) song.trackNo else song.track ?: 0
                if (tNo > 0) {
                    if (song.trackTotal > 0) "$tNo / ${song.trackTotal}" else "$tNo"
                } else null
            } else {
                song.track?.let { context.getString(R.string.fmt_number, it) }
            }
        binding.rowTrack.isVisible = !trackText.isNullOrBlank()
        if (!trackText.isNullOrBlank()) {
            binding.textTrack.text = trackText
        }

        val discText =
            if (song is WebDavSong) {
                val dNo = if (song.discNo > 0) song.discNo else song.disc?.number ?: 0
                if (dNo > 0) {
                    if (song.discTotal > 0) "$dNo / ${song.discTotal}" else "$dNo"
                } else null
            } else {
                song.disc?.let {
                    val num = context.getString(R.string.fmt_number, it.number)
                    if (it.name != null) context.getString(R.string.fmt_zipped_names, num, it.name)
                    else num
                }
            }
        binding.rowDisc.isVisible = !discText.isNullOrBlank()
        if (!discText.isNullOrBlank()) {
            binding.textDisc.text = discText
        }
        val showTrackDisc = binding.rowTrack.isVisible || binding.rowDisc.isVisible
        binding.rowTrackDisc.isVisible = showTrackDisc
        binding.dividerTrackDisc.isVisible = showTrackDisc

        // Title + Copy
        val title = song.name.resolve(context)
        binding.textTitle.text = title
        binding.btnCopyTitle.setOnClickListener {
            copyToClipboard(getString(R.string.lbl_song), title)
            requireContext().showToast(R.string.lbl_copied)
        }

        // CV
        val cvText =
            DoujinAggregator.cvsOf(song.album).takeIf { it.isNotEmpty() }?.joinToString(" · ")
                ?: song.artists.resolveNames(context)
        binding.rowArtists.isVisible = cvText.isNotBlank()
        if (cvText.isNotBlank()) {
            binding.textArtists.text = cvText
        }

        // Circle / Studio
        val albumArtist =
            DoujinAggregator.circleOf(song.album)
                ?: if (song is WebDavSong) {
                    song.albumArtist?.takeIf { it.isNotBlank() }
                } else {
                    song.album.artists
                        .takeIf { it.isNotEmpty() && it != song.artists }
                        ?.resolveNames(context)
                }
        binding.rowAlbumArtist.isVisible = !albumArtist.isNullOrBlank()
        if (!albumArtist.isNullOrBlank()) {
            binding.textAlbumArtist.text = albumArtist
        }

        // Album / Work
        val album = song.album.name.resolve(context)
        binding.textAlbum.text = album

        // Release / Added / Purchased Dates
        val releaseText = SortBasis.displayStoreDate(SortBasis.releaseDateOf(context, song.album))
        binding.rowYear.isVisible = releaseText.isNotBlank()
        if (releaseText.isNotBlank()) {
            binding.textYear.text = releaseText
        }

        val addedText = SortBasis.displayDate(SortBasis.formatDay(song.addedMs))
        binding.rowAdded.isVisible = addedText != null
        if (addedText != null) {
            binding.textAdded.text = addedText
        }

        val purchasedText =
            SortBasis.displayStoreDate(DoujinAggregator.metaOf(song.album)?.purchaseDate)
        binding.rowPurchased.isVisible = purchasedText.isNotBlank()
        if (purchasedText.isNotBlank()) {
            binding.textPurchased.text = purchasedText
        }

        binding.rowDates.isVisible = binding.rowYear.isVisible || binding.rowAdded.isVisible
        binding.dividerDates.isVisible = binding.rowDates.isVisible || binding.rowPurchased.isVisible

        // Duration & Size
        val durationText = song.durationMs.formatDurationMs(true)
        val sizeText = Formatter.formatFileSize(context, song.size)
        binding.textDuration.text = durationText
        binding.textSize.text = sizeText

        // Genres & Custom Tags
        bindGenreTags(song)

        // Path + Source Badge + Copy
        binding.textStorageSource.setText(
            if (song is WebDavSong) R.string.lbl_props_source_cloud
            else R.string.lbl_props_source_local
        )
        val rawPath = song.path.resolve(context)
        val decodedPath =
            if (rawPath.contains('%')) {
                runCatching { URLDecoder.decode(rawPath, "UTF-8") }.getOrDefault(rawPath)
            } else {
                rawPath
            }
        binding.textPath.text = decodedPath
        var pathExpanded = false
        binding.rowPath.setOnClickListener {
            pathExpanded = !pathExpanded
            if (pathExpanded) {
                binding.textPath.maxLines = Int.MAX_VALUE
                binding.textPath.ellipsize = null
            } else {
                binding.textPath.maxLines = 1
                binding.textPath.ellipsize = TextUtils.TruncateAt.END
            }
        }
        binding.rowPath.setOnLongClickListener {
            copyToClipboard(getString(R.string.lbl_path), decodedPath)
            requireContext().showToast(R.string.lbl_copied)
            true
        }
        binding.btnCopyPath.setOnClickListener {
            copyToClipboard(getString(R.string.lbl_path), decodedPath)
            requireContext().showToast(R.string.lbl_copied)
        }

        // Build full summary for "复制属性"
        rebuildSummaryText(
            song = song,
            rj = rj,
            specText = specText,
            trackText = trackText,
            discText = discText,
            title = title,
            cvText = cvText,
            albumArtist = albumArtist,
            album = album,
            releaseText = releaseText,
            durationText = durationText,
            sizeText = sizeText,
            decodedPath = decodedPath,
        )

        // Collapsible Sections (Lyrics, Comment, Description, Summary)
        val lyrics = (song as? WebDavSong)?.lyrics
        bindLyricsCard(binding, lyrics)
        if (lyrics.isNullOrBlank() && song is WebDavSong) {
            fillLyricsFromCache(song)
        }

        val comment = (song as? WebDavSong)?.comment
        setupCollapsibleCard(
            card = binding.cardComment,
            header = binding.headerComment,
            textView = binding.textComment,
            expandIcon = binding.iconExpandComment,
            copyBtn = binding.btnCopyComment,
            label = getString(R.string.lbl_comment),
            content = comment,
        )

        val description = (song as? WebDavSong)?.description
        setupCollapsibleCard(
            card = binding.cardDescription,
            header = binding.headerDescription,
            textView = binding.textDescription,
            expandIcon = binding.iconExpandDescription,
            copyBtn = binding.btnCopyDescription,
            label = getString(R.string.lbl_description),
            content = description,
        )

        val summary = (song as? WebDavSong)?.summary
        setupCollapsibleCard(
            card = binding.cardSummary,
            header = binding.headerSummary,
            textView = binding.textSummary,
            expandIcon = binding.iconExpandSummary,
            copyBtn = binding.btnCopySummary,
            label = getString(R.string.lbl_summary),
            content = summary,
        )

        ReviewCard.bind(
            binding.songReviewCard,
            reviewStore,
            ReviewKeys.song(song),
            title,
            this,
        )
    }

    private fun defaultTagsFor(song: Song): List<String> {
        val context = requireContext()
        val metaGenres =
            DoujinAggregator.metaOf(song.album)
                ?.genres
                ?.flatMap { GenreSplitter.split(it) }
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                .orEmpty()
        if (metaGenres.isNotEmpty()) return metaGenres

        val songGenres =
            if (song.genres.isNotEmpty()) {
                song.genres.flatMap { GenreSplitter.split(it.name.resolve(context)) }
            } else if (song is WebDavSong && !song.genre.isNullOrBlank()) {
                GenreSplitter.split(song.genre)
            } else {
                emptyList()
            }
        return CustomTagStore.normalizeTags(songGenres)
    }

    private fun effectiveTagsFor(song: Song): List<String> {
        val key = customTagStore.keyFor(song)
        return customTagStore.peekOverride(key) ?: defaultTagsFor(song)
    }

    private fun bindGenreTags(song: Song) {
        val binding = binding ?: return
        val context = requireContext()
        val tags = effectiveTagsFor(song)

        binding.labelGenreCount.text =
            if (tags.isNotEmpty()) {
                getString(R.string.fmt_props_genres_tags_count, tags.size)
            } else {
                getString(R.string.lbl_props_genres_tags)
            }
        binding.btnEditGenres.setOnClickListener { showEditAllTagsDialog(song) }

        val group = binding.chipGroupGenres
        group.removeAllViews()
        val density = resources.displayMetrics.density
        val padH = (10 * density).toInt()
        val padV = (5 * density).toInt()

        for ((index, tag) in tags.withIndex()) {
            val pill =
                TextView(context).apply {
                    text = tag
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(
                        context.getAttrColorCompat(
                            com.google.android.material.R.attr.colorOnSurfaceVariant
                        )
                    )
                    setBackgroundResource(R.drawable.bg_props_tag_chip)
                    setPadding(padH, padV, padH, padV)
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { showEditSingleTagDialog(song, index, tag) }
                }
            group.addView(pill)
        }

        // 末尾内联「+ 添加标签」胶囊，点一下即可快速新增
        val addPill =
            TextView(context).apply {
                text = "+ ${getString(R.string.lbl_props_add_tag)}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary))
                setBackgroundResource(R.drawable.bg_props_add_tag_chip)
                setPadding(padH, padV, padH, padV)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setOnClickListener { showAddTagDialog(song) }
            }
        group.addView(addPill)
    }

    private fun showAddTagDialog(song: Song) {
        val context = requireContext()
        val inputLayout = createTagInputLayout(getString(R.string.hint_props_edit_tags), "")
        val edit = inputLayout.editText!!
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_props_add_tag)
            .setView(wrapDialogInput(inputLayout))
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                val added = CustomTagStore.parseInput(edit.text?.toString().orEmpty())
                if (added.isEmpty()) return@setPositiveButton
                val merged = CustomTagStore.normalizeTags(effectiveTagsFor(song) + added)
                val key = customTagStore.keyFor(song)
                lifecycleScope.launch {
                    customTagStore.setTags(key, merged)
                    requireContext().showToast(R.string.msg_props_tags_saved)
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun showEditSingleTagDialog(song: Song, index: Int, oldTag: String) {
        val context = requireContext()
        val inputLayout = createTagInputLayout(getString(R.string.lbl_props_edit_single_tag), oldTag)
        val edit = inputLayout.editText!!
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_props_edit_single_tag)
            .setView(wrapDialogInput(inputLayout))
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                val updatedText = edit.text?.toString()?.trim().orEmpty()
                val nextList = effectiveTagsFor(song).toMutableList()
                if (index in nextList.indices) {
                    if (updatedText.isEmpty()) {
                        nextList.removeAt(index)
                    } else {
                        nextList[index] = updatedText
                    }
                }
                val key = customTagStore.keyFor(song)
                lifecycleScope.launch {
                    customTagStore.setTags(key, nextList)
                    requireContext().showToast(R.string.msg_props_tags_saved)
                }
            }
            .setNeutralButton(R.string.lbl_delete) { _, _ ->
                val nextList = effectiveTagsFor(song).toMutableList()
                if (index in nextList.indices) {
                    nextList.removeAt(index)
                }
                val key = customTagStore.keyFor(song)
                lifecycleScope.launch {
                    customTagStore.setTags(key, nextList)
                    requireContext().showToast(R.string.msg_props_tags_saved)
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun showEditAllTagsDialog(song: Song) {
        val context = requireContext()
        val key = customTagStore.keyFor(song)
        val hasOverride = customTagStore.peekOverride(key) != null
        val initial = effectiveTagsFor(song).joinToString("、")
        val inputLayout =
            createTagInputLayout(getString(R.string.hint_props_edit_tags), initial, multiline = true)
        val edit = inputLayout.editText!!

        val builder =
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.lbl_props_edit_tags_title)
                .setView(wrapDialogInput(inputLayout))
                .setPositiveButton(R.string.lbl_save) { _, _ ->
                    val parsed = CustomTagStore.parseInput(edit.text?.toString().orEmpty())
                    lifecycleScope.launch {
                        customTagStore.setTags(key, parsed)
                        requireContext().showToast(R.string.msg_props_tags_saved)
                    }
                }
                .setNegativeButton(R.string.lbl_cancel, null)

        if (hasOverride) {
            builder.setNeutralButton(R.string.lbl_props_reset_tags) { _, _ ->
                lifecycleScope.launch {
                    customTagStore.clearOverride(key)
                    requireContext().showToast(R.string.msg_props_tags_reset)
                }
            }
        }
        builder.show()
    }

    private fun createTagInputLayout(
        hint: String,
        initial: String,
        multiline: Boolean = false,
    ): TextInputLayout {
        val context = requireContext()
        val edit =
            TextInputEditText(context).apply {
                setText(initial)
                setSelection(initial.length)
                if (multiline) {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    minLines = 2
                    maxLines = 5
                } else {
                    inputType = InputType.TYPE_CLASS_TEXT
                    maxLines = 2
                }
            }
        return TextInputLayout(context).apply {
            this.hint = hint
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            addView(
                edit,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun wrapDialogInput(inputLayout: TextInputLayout): View {
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padTop = (12 * density).toInt()
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padTop, padH, 0)
            addView(
                inputLayout,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun rebuildSummaryText(
        song: Song,
        rj: String?,
        specText: String,
        trackText: String?,
        discText: String?,
        title: String,
        cvText: String,
        albumArtist: String?,
        album: String,
        releaseText: String,
        durationText: String,
        sizeText: String,
        decodedPath: String,
    ) {
        val tags = effectiveTagsFor(song)
        currentSummaryText =
            buildList {
                    add("${getString(R.string.lbl_props_song_title)}: $title")
                    if (!rj.isNullOrBlank()) add("RJ: $rj")
                    if (cvText.isNotBlank()) add("${getString(R.string.lbl_props_cv)}: $cvText")
                    if (!albumArtist.isNullOrBlank()) {
                        add("${getString(R.string.lbl_props_circle)}: $albumArtist")
                    }
                    add("${getString(R.string.lbl_props_album_work)}: $album")
                    if (!trackText.isNullOrBlank()) {
                        add("${getString(R.string.lbl_props_track_no)}: $trackText")
                    }
                    if (!discText.isNullOrBlank()) {
                        add("${getString(R.string.lbl_props_disc_no)}: $discText")
                    }
                    if (specText.isNotBlank()) add(specText)
                    if (releaseText.isNotBlank()) {
                        add("${getString(R.string.lbl_props_released)}: $releaseText")
                    }
                    add("${getString(R.string.lbl_props_audio_duration)}: $durationText")
                    add("${getString(R.string.lbl_props_file_size)}: $sizeText")
                    if (tags.isNotEmpty()) {
                        add("${getString(R.string.lbl_props_genres_tags)}: ${tags.joinToString(" / ")}")
                    }
                    add("${getString(R.string.lbl_props_storage_path)}: $decodedPath")
                }
                .joinToString("\n")
    }

    private fun bindLyricsCard(binding: DialogSongDetailBinding, content: String?) {
        setupCollapsibleCard(
            card = binding.cardLyrics,
            header = binding.headerLyrics,
            textView = binding.textLyrics,
            expandIcon = binding.iconExpandLyrics,
            copyBtn = binding.btnCopyLyrics,
            label = getString(R.string.lbl_lyrics),
            content = content,
        )
    }

    /** 冷启动恢复的库只带歌词字节位置，正文按 span 读回来再填这张卡。 */
    private fun fillLyricsFromCache(song: WebDavSong) {
        lifecycleScope.launch {
            val content = webDavLibraryCache.readLyrics(song)
            // 读回来时窗口可能已经关了，也可能用户已经切到别的歌
            if (content.isNullOrBlank() || shownSongUid != song.uid) {
                return@launch
            }
            val binding = binding ?: return@launch
            bindLyricsCard(binding, content)
        }
    }

    private fun setupCollapsibleCard(
        card: MaterialCardView,
        header: View,
        textView: TextView,
        expandIcon: ImageView,
        copyBtn: ImageView,
        label: String,
        content: String?,
    ) {
        if (content.isNullOrBlank()) {
            card.isVisible = false
            return
        }
        card.isVisible = true
        textView.text = content
        var isExpanded = false
        textView.maxLines = 3
        expandIcon.setImageResource(R.drawable.drop_down_24)

        header.setOnClickListener {
            isExpanded = !isExpanded
            val transition =
                AutoTransition().apply {
                    duration =
                        resources
                            .getInteger(com.google.android.material.R.integer.m3_sys_motion_duration_short4)
                            .toLong()
                }
            TransitionManager.beginDelayedTransition(card.parent as? ViewGroup ?: card, transition)
            if (isExpanded) {
                textView.maxLines = Int.MAX_VALUE
                expandIcon.setImageResource(R.drawable.drop_up_24)
            } else {
                textView.maxLines = 3
                expandIcon.setImageResource(R.drawable.drop_down_24)
            }
        }

        copyBtn.setOnClickListener {
            copyToClipboard(label, content)
            requireContext().showToast(R.string.lbl_copied)
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = requireContext().getSystemServiceCompat(ClipboardManager::class)
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            requireContext().showToast(R.string.lbl_copied)
        }
    }
}
