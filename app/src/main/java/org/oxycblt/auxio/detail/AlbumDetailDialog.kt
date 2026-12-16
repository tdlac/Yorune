/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumDetailDialog.kt is part of Auxio.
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
import android.text.format.Formatter
import android.view.LayoutInflater
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogAlbumDetailBinding
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.review.ReviewCard
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.getSystemServiceCompat
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.GenreSplitter
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.rjCode
import org.oxycblt.musikr.Album
import timber.log.Timber as L

/**
 * A [ViewBindingMaterialDialogFragment] that displays album-level properties: the store record
 * (work title, CV, circle, release/purchase dates) plus library-level facts (genre, the day the
 * album entered the library). Track-level facts stay in [SongDetailDialog].
 */
@AndroidEntryPoint
class AlbumDetailDialog : ViewBindingMaterialDialogFragment<DialogAlbumDetailBinding>() {
    private val args: AlbumDetailDialogArgs by navArgs()

    @Inject lateinit var musicRepository: MusicRepository

    @Inject lateinit var reviewStore: ReviewStore

    @Inject lateinit var customTagStore: CustomTagStore

    private var currentAlbum: Album? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogAlbumDetailBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        super.onConfigDialog(builder)
        builder.setTitle(R.string.lbl_album_props).setPositiveButton(R.string.lbl_ok, null)
    }

    override fun onBindingCreated(binding: DialogAlbumDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val album = musicRepository.library?.findAlbum(args.albumUid)
        if (album == null) {
            L.w("Given album UID was invalid")
            findNavController().navigateUp()
            return
        }
        currentAlbum = album
        updateAlbum(album)
        collectImmediately(customTagStore.tags) {
            currentAlbum?.let { album -> bindGenreTags(album) }
        }
    }

    private fun updateAlbum(album: Album) {
        val context = requireContext()
        val binding = requireBinding()
        val meta = DoujinAggregator.metaOf(album)

        // 1. RJ / BJ Code Chip: the store record first, the track path as fallback.
        val rj =
            meta?.productId?.takeIf { it.isNotBlank() }
                ?: (album.songs.firstOrNull() as? WebDavSong)?.rjCode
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

        // 2. Summary Chip: track count, total duration, total size.
        val totalSize = album.songs.sumOf { it.size }
        binding.textSummary.text =
            getString(
                R.string.fmt_props_album_summary,
                album.songs.size,
                album.durationMs.formatDurationMs(true),
                Formatter.formatFileSize(context, totalSize),
            )

        // 3. Tabular Properties
        // Album name: official store title first, folder-derived name as fallback.
        binding.textTitle.text = DoujinAggregator.displayName(album, context)

        // CV: split official voice actor names first, album artists as fallback.
        val cv =
            DoujinAggregator.cvsOf(album).takeIf { it.isNotEmpty() }?.joinToString(" · ")
                ?: album.artists.resolveNames(context)
        if (cv.isNotBlank()) {
            binding.rowCv.isVisible = true
            binding.textCv.text = cv
        } else {
            binding.rowCv.isVisible = false
        }

        // Circle: official DLsite name first, album artists as fallback.
        val circle = DoujinAggregator.circleOf(album) ?: album.artists.resolveNames(context)
        if (circle.isNotBlank()) {
            binding.rowCircle.isVisible = true
            binding.textCircle.text = circle
        } else {
            binding.rowCircle.isVisible = false
        }

        // Genres & tags: same editable chip UI as the song properties dialog.
        bindGenreTags(album)

        // Release date: DLsite record first (it carries the day), tag date as fallback.
        val release = SortBasis.displayStoreDate(SortBasis.releaseDateOf(context, album))
        if (release.isNotBlank()) {
            binding.rowRelease.isVisible = true
            binding.textRelease.text = release
        } else {
            binding.rowRelease.isVisible = false
        }

        // Purchase date: straight from the store record; hidden when nothing was recorded.
        val purchased = SortBasis.displayStoreDate(meta?.purchaseDate)
        if (purchased.isNotBlank()) {
            binding.rowPurchased.isVisible = true
            binding.textPurchased.text = purchased
        } else {
            binding.rowPurchased.isVisible = false
        }

        // The day the album entered the library (earliest track).
        val added = SortBasis.displayDate(SortBasis.formatDay(album.addedMs))
        if (added != null) {
            binding.rowAdded.isVisible = true
            binding.textAdded.text = added
        } else {
            binding.rowAdded.isVisible = false
        }

        // 4. Review card: same widget as the song properties dialog, keyed by album UID so the
        // rating entered here is the one shown on the album page.
        ReviewCard.bind(
            binding.albumReviewCard,
            reviewStore,
            ReviewKeys.album(album),
            DoujinAggregator.displayName(album, context),
            this,
        )
    }

    /** 专辑默认标签：商店分类优先，没有则汇总该专辑下所有曲目的标签。 */
    private fun defaultTagsFor(album: Album): List<String> {
        val context = requireContext()
        val metaGenres =
            DoujinAggregator.metaOf(album)
                ?.genres
                ?.flatMap { GenreSplitter.split(it) }
                .orEmpty()
        if (metaGenres.isNotEmpty()) return CustomTagStore.normalizeTags(metaGenres)

        val songGenres =
            album.songs.flatMap { song ->
                if (song.genres.isNotEmpty()) {
                    song.genres.flatMap { GenreSplitter.split(it.name.resolve(context)) }
                } else if (song is WebDavSong && !song.genre.isNullOrBlank()) {
                    GenreSplitter.split(song.genre)
                } else {
                    emptyList()
                }
            }
        return CustomTagStore.normalizeTags(songGenres)
    }

    /** 与曲目属性共用同一套渲染与编辑逻辑，只是持久化键换成专辑 UID。 */
    private fun bindGenreTags(album: Album) {
        val binding = binding ?: return
        CustomTagEditor(
            fragment = this,
            store = customTagStore,
            key = customTagStore.keyFor(album),
            defaultTags = { defaultTagsFor(album) },
        ).bind(binding.labelGenreCount, binding.btnEditGenres, binding.chipGroupGenres)
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = requireContext().getSystemServiceCompat(ClipboardManager::class)
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            requireContext().showToast(R.string.lbl_copied)
        }
    }
}
