/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LibraryViewSheet.kt is part of Auxio.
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

package org.oxycblt.auxio.home.list

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.SheetLibraryViewBinding
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.list.AlbumCardField
import org.oxycblt.auxio.list.AlbumGroupBy
import org.oxycblt.auxio.list.AlbumListenFilter
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.AlbumViewDensity
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.SongFilter
import org.oxycblt.auxio.list.SongViewConfig
import org.oxycblt.auxio.list.labelRes
import org.oxycblt.auxio.list.libraryFieldsFor
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat

/** In-place editor for the density, filters, subtitles, and badges of a library tab. */
@AndroidEntryPoint
class LibraryViewSheet : ViewBindingBottomSheetDialogFragment<SheetLibraryViewBinding>() {
    private val homeModel: HomeViewModel by activityViewModels()
    private val subtitleChips = mutableListOf<Pair<AlbumCardField, Chip>>()
    private val badgeChips = mutableListOf<Pair<AlbumCardField, Chip>>()
    private val songFilterChips = mutableListOf<Pair<SongFilter, Chip>>()
    private val albumFilterChips = mutableListOf<Pair<AlbumListenFilter, Chip>>()
    private val albumGroupChips = mutableListOf<Pair<AlbumGroupBy, Chip>>()

    private val tabType: MusicType
        get() =
            MusicType.fromIntCode(requireArguments().getInt(ARG_TAB_TYPE))
                ?: error("Invalid library tab")

    private val isLandscape: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    override fun onCreateBinding(inflater: LayoutInflater) = SheetLibraryViewBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: SheetLibraryViewBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.libraryViewReset.setOnClickListener { confirmReset() }
        binding.libraryViewTitle.text =
            getString(R.string.fmt_customize_view, getString(tabType.nameRes))

        val columns =
            listOf(
                R.id.library_column_1 to 1,
                R.id.library_column_2 to 2,
                R.id.library_column_3 to 3,
                R.id.library_column_4 to 4,
                R.id.library_column_5 to 5,
                R.id.library_column_6 to 6,
            )
        columns.forEach { (id, span) ->
            val chip = binding.libraryColumnGroup.findViewById<Chip>(id) ?: return@forEach
            if (span > 1) chip.text = getString(R.string.fmt_grid_columns, span)
            chip.setOnClickListener { setGridSpan(span) }
        }
        binding.libraryDensityGroup
            .findViewById<Chip>(R.id.library_density_comfortable)
            ?.setOnClickListener { setDensity(AlbumViewDensity.COMFORTABLE) }
        binding.libraryDensityGroup
            .findViewById<Chip>(R.id.library_density_compact)
            ?.setOnClickListener { setDensity(AlbumViewDensity.COMPACT) }

        binding.libraryColumnSection.isVisible = tabType != MusicType.SONGS
        binding.libraryBadgeSection.isVisible = tabType != MusicType.SONGS
        binding.libraryGroupSection.isVisible = tabType == MusicType.ALBUMS
        binding.libraryFilterSection.isVisible =
            tabType == MusicType.SONGS || tabType == MusicType.ALBUMS
        when (tabType) {
            MusicType.SONGS -> {
                binding.libraryFilterLabel.setText(R.string.lbl_song_filter)
                SongFilter.entries.forEach { filter ->
                    songFilterChips +=
                        filter to
                            addChip(binding.libraryFilterGroup, getString(filter.labelRes)) {
                                homeModel.updateSongViewConfig { it.copy(filter = filter) }
                            }
                }
            }
            MusicType.ALBUMS -> {
                AlbumGroupBy.entries.forEach { groupBy ->
                    albumGroupChips +=
                        groupBy to
                            addChip(binding.libraryGroupGroup, getString(groupBy.labelRes)) {
                                homeModel.updateAlbumViewConfig { it.copy(groupBy = groupBy) }
                            }
                }
                binding.libraryFilterLabel.setText(R.string.lbl_album_listen_filter)
                AlbumListenFilter.entries.forEach { filter ->
                    albumFilterChips +=
                        filter to
                            addChip(binding.libraryFilterGroup, getString(filter.labelRes)) {
                                homeModel.updateAlbumViewConfig {
                                    it.copy(listenFilter = filter)
                                }
                            }
                }
            }
            else -> Unit
        }

        libraryFieldsFor(tabType).forEach { field ->
            subtitleChips +=
                field to
                    addChip(binding.librarySubtitleGroup, getString(field.labelRes)) { chip ->
                        updateSubtitles(field, chip)
                    }
            if (tabType != MusicType.SONGS) {
                badgeChips +=
                    field to
                        addChip(binding.libraryBadgeGroup, getString(field.labelRes)) { chip ->
                            updateBadges(field, chip)
                        }
            }
        }

        when (tabType) {
            MusicType.SONGS -> collectImmediately(homeModel.songViewConfig) { render() }
            MusicType.ALBUMS -> {
                collectImmediately(homeModel.albumGridSpan) { render() }
                collectImmediately(homeModel.albumViewConfig) { render() }
            }
            MusicType.ALBUM_ARTISTS -> {
                collectImmediately(homeModel.albumArtistGridSpan) { render() }
                collectImmediately(homeModel.albumArtistViewConfig) { render() }
            }
            MusicType.ARTISTS -> {
                collectImmediately(homeModel.artistGridSpan) { render() }
                collectImmediately(homeModel.artistViewConfig) { render() }
            }
            MusicType.GENRES -> {
                collectImmediately(homeModel.genreGridSpan) { render() }
                collectImmediately(homeModel.genreViewConfig) { render() }
            }
            MusicType.DISCOVER, MusicType.PLAYLISTS -> Unit
        }
        render()
    }

    override fun onDestroyBinding(binding: SheetLibraryViewBinding) {
        subtitleChips.clear()
        badgeChips.clear()
        songFilterChips.clear()
        albumFilterChips.clear()
        albumGroupChips.clear()
        super.onDestroyBinding(binding)
    }

    private fun addChip(group: ChipGroup, text: String, onClick: (Chip) -> Unit): Chip {
        val chip =
            LayoutInflater.from(group.context)
                .inflate(R.layout.chip_library_field, group, false) as Chip
        chip.text = text
        chip.id = View.generateViewId()
        chip.setOnClickListener { onClick(chip) }
        group.addView(chip)
        return chip
    }

    private fun render() {
        val binding = binding ?: return
        select(
            binding.libraryDensityGroup,
            when (currentDensity()) {
                AlbumViewDensity.COMFORTABLE -> R.id.library_density_comfortable
                AlbumViewDensity.COMPACT -> R.id.library_density_compact
            },
        )
        if (tabType != MusicType.SONGS) {
            select(
                binding.libraryColumnGroup,
                when (currentSpan()) {
                    1 -> R.id.library_column_1
                    2 -> R.id.library_column_2
                    3 -> R.id.library_column_3
                    4 -> R.id.library_column_4
                    5 -> R.id.library_column_5
                    else -> R.id.library_column_6
                },
            )
        }
        val subtitles = currentSubtitles()
        subtitleChips.forEach { (field, chip) ->
            if (chip.isChecked != (field in subtitles)) chip.isChecked = field in subtitles
        }
        val badges = currentBadges()
        badgeChips.forEach { (field, chip) ->
            if (chip.isChecked != (field in badges)) chip.isChecked = field in badges
        }
        songFilterChips.forEach { (filter, chip) ->
            val checked = homeModel.songViewConfig.value.filter == filter
            if (chip.isChecked != checked) chip.isChecked = checked
        }
        albumFilterChips.forEach { (filter, chip) ->
            val checked = homeModel.albumViewConfig.value.listenFilter == filter
            if (chip.isChecked != checked) chip.isChecked = checked
        }
        albumGroupChips.forEach { (groupBy, chip) ->
            val checked = homeModel.albumViewConfig.value.groupBy == groupBy
            if (chip.isChecked != checked) chip.isChecked = checked
        }
    }

    private fun currentDensity(): AlbumViewDensity =
        when (tabType) {
            MusicType.SONGS -> homeModel.songViewConfig.value.density
            MusicType.ALBUMS -> homeModel.albumViewConfig.value.density
            MusicType.ALBUM_ARTISTS -> homeModel.albumArtistViewConfig.value.density
            MusicType.ARTISTS -> homeModel.artistViewConfig.value.density
            MusicType.GENRES -> homeModel.genreViewConfig.value.density
            MusicType.DISCOVER, MusicType.PLAYLISTS -> AlbumViewDensity.DEFAULT
        }

    private fun currentSpan(): Int =
        when (tabType) {
            MusicType.ALBUMS -> homeModel.albumGridSpan.value
            MusicType.ALBUM_ARTISTS -> homeModel.albumArtistGridSpan.value
            MusicType.ARTISTS -> homeModel.artistGridSpan.value
            MusicType.GENRES -> homeModel.genreGridSpan.value
            else -> 1
        }

    private fun currentSubtitles(): List<AlbumCardField> =
        when (tabType) {
            MusicType.SONGS -> homeModel.songViewConfig.value.subtitleFields
            MusicType.ALBUMS -> homeModel.albumViewConfig.value.subtitleFields
            MusicType.ALBUM_ARTISTS -> homeModel.albumArtistViewConfig.value.subtitleFields
            MusicType.ARTISTS -> homeModel.artistViewConfig.value.subtitleFields
            MusicType.GENRES -> homeModel.genreViewConfig.value.subtitleFields
            MusicType.DISCOVER, MusicType.PLAYLISTS -> emptyList()
        }

    private fun currentBadges(): List<AlbumCardField> =
        when (tabType) {
            MusicType.ALBUMS -> homeModel.albumViewConfig.value.badgeFields
            MusicType.ALBUM_ARTISTS -> homeModel.albumArtistViewConfig.value.badgeFields
            MusicType.ARTISTS -> homeModel.artistViewConfig.value.badgeFields
            MusicType.GENRES -> homeModel.genreViewConfig.value.badgeFields
            else -> emptyList()
        }

    private fun setGridSpan(span: Int) {
        when (tabType) {
            MusicType.ALBUMS -> homeModel.setAlbumGridSpan(span, isLandscape)
            MusicType.ALBUM_ARTISTS -> homeModel.setAlbumArtistGridSpan(span, isLandscape)
            MusicType.ARTISTS -> homeModel.setArtistGridSpan(span, isLandscape)
            MusicType.GENRES -> homeModel.setGenreGridSpan(span, isLandscape)
            else -> Unit
        }
    }

    private fun setDensity(density: AlbumViewDensity) {
        when (tabType) {
            MusicType.SONGS ->
                homeModel.updateSongViewConfig { it.copy(density = density) }
            MusicType.ALBUMS ->
                homeModel.updateAlbumViewConfig { it.copy(density = density) }
            MusicType.ALBUM_ARTISTS ->
                homeModel.updateAlbumArtistViewConfig { it.copy(density = density) }
            MusicType.ARTISTS -> homeModel.updateArtistViewConfig { it.copy(density = density) }
            MusicType.GENRES -> homeModel.updateGenreViewConfig { it.copy(density = density) }
            MusicType.DISCOVER, MusicType.PLAYLISTS -> Unit
        }
    }

    private fun updateSubtitles(field: AlbumCardField, chip: Chip) {
        val current = currentSubtitles()
        val maxCount =
            when (tabType) {
                MusicType.SONGS -> SongViewConfig.MAX_FIELDS
                MusicType.ALBUMS -> AlbumViewConfig.MAX_SUBTITLES
                MusicType.ALBUM_ARTISTS, MusicType.ARTISTS, MusicType.GENRES ->
                    ParentViewConfig.MAX_FIELDS
                MusicType.DISCOVER, MusicType.PLAYLISTS -> return
            }
        val updated = toggleField(current, field, chip.isChecked, maxCount)
        if (updated == null) {
            chip.isChecked = field in current
            return
        }
        when (tabType) {
            MusicType.SONGS ->
                homeModel.updateSongViewConfig { it.copy(subtitleFields = updated) }
            MusicType.ALBUMS ->
                homeModel.updateAlbumViewConfig { it.copy(subtitleFields = updated) }
            MusicType.ALBUM_ARTISTS ->
                homeModel.updateAlbumArtistViewConfig { it.copy(subtitleFields = updated) }
            MusicType.ARTISTS ->
                homeModel.updateArtistViewConfig { it.copy(subtitleFields = updated) }
            MusicType.GENRES -> homeModel.updateGenreViewConfig { it.copy(subtitleFields = updated) }
            MusicType.DISCOVER, MusicType.PLAYLISTS -> Unit
        }
    }

    private fun updateBadges(field: AlbumCardField, chip: Chip) {
        val current = currentBadges()
        val maxCount =
            when (tabType) {
                MusicType.ALBUMS -> AlbumViewConfig.MAX_BADGES
                MusicType.ALBUM_ARTISTS, MusicType.ARTISTS, MusicType.GENRES ->
                    ParentViewConfig.MAX_FIELDS
                MusicType.SONGS, MusicType.DISCOVER, MusicType.PLAYLISTS -> return
            }
        val updated = toggleField(current, field, chip.isChecked, maxCount)
        if (updated == null) {
            chip.isChecked = field in current
            return
        }
        when (tabType) {
            MusicType.ALBUMS ->
                homeModel.updateAlbumViewConfig { it.copy(badgeFields = updated) }
            MusicType.ALBUM_ARTISTS ->
                homeModel.updateAlbumArtistViewConfig { it.copy(badgeFields = updated) }
            MusicType.ARTISTS ->
                homeModel.updateArtistViewConfig { it.copy(badgeFields = updated) }
            MusicType.GENRES -> homeModel.updateGenreViewConfig { it.copy(badgeFields = updated) }
            else -> Unit
        }
    }

    private fun toggleField(
        current: List<AlbumCardField>,
        field: AlbumCardField,
        selected: Boolean,
        maxCount: Int,
    ): List<AlbumCardField>? {
        if (selected && field !in current && current.size >= maxCount) {
            requireContext().showToast(R.string.msg_view_fields_limit)
            return null
        }
        return if (selected) current + field else current.filterNot { it == field }
    }

    private fun select(group: ChipGroup, id: Int) {
        if (group.checkedChipId != id) group.check(id)
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_customize_view)
            .setMessage(R.string.lbl_restore_view_confirm)
            .setNegativeButton(R.string.lbl_cancel, null)
            .setPositiveButton(R.string.lbl_reset) { _, _ ->
                when (tabType) {
                    MusicType.SONGS -> homeModel.setSongViewConfig(SongViewConfig.DEFAULT)
                    MusicType.ALBUMS -> {
                        homeModel.resetAlbumGridSpan(
                            isLandscape,
                            resources.configuration.screenWidthDp,
                        )
                        homeModel.setAlbumViewConfig(AlbumViewConfig.DEFAULT)
                    }
                    MusicType.ALBUM_ARTISTS -> {
                        homeModel.resetAlbumArtistGridSpan(
                            isLandscape,
                            resources.configuration.screenWidthDp,
                        )
                        homeModel.setAlbumArtistViewConfig(ParentViewConfig.DEFAULT)
                    }
                    MusicType.ARTISTS -> {
                        homeModel.resetArtistGridSpan(
                            isLandscape,
                            resources.configuration.screenWidthDp,
                        )
                        homeModel.setArtistViewConfig(ParentViewConfig.DEFAULT)
                    }
                    MusicType.GENRES -> {
                        homeModel.resetGenreGridSpan(
                            isLandscape,
                            resources.configuration.screenWidthDp,
                        )
                        homeModel.setGenreViewConfig(ParentViewConfig.DEFAULT)
                    }
                    MusicType.DISCOVER, MusicType.PLAYLISTS -> Unit
                }
            }
            .show()
    }

    companion object {
        private const val ARG_TAB_TYPE = "tab_type"
        const val TAG = "library_view"

        fun newInstance(tabType: MusicType) =
            LibraryViewSheet().apply {
                arguments = Bundle().apply { putInt(ARG_TAB_TYPE, tabType.intCode) }
            }
    }
}
