/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * GenreSongSortDialog.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail.sort

import android.os.Bundle
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import dagger.hilt.android.AndroidEntryPoint
import org.oxycblt.auxio.databinding.DialogSortBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.detail.SectionKind
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortDialog
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.musikr.Genre
import timber.log.Timber as L

/**
 * A [SortDialog] that controls the [Sort] of the Genre detail view.
 *
 * 流派页有三个标签（专辑 / 艺术家 / 曲目），排序入口却只有一个：工具栏上那个排序按钮。 所以这个弹窗按当前露在屏幕上的那一段决定词表，并把结果写到那一份设置里——
 * 之前它只认曲目那一份，用户在专辑或艺术家标签下改排序，看着就是完全没反应。
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class GenreSongSortDialog : SortDialog() {
    private val detailModel: DetailViewModel by activityViewModels()

    /**
     * 此刻要排的那一段。打开弹窗时就定下，不再随标签变化——弹窗开着的时候用户改不了标签， 但这一段必须与「按哪个按钮进来的」一致，否则会排错段。
     *
     * 注意：不能在属性初始化时就读 [detailModel]（那时 Fragment 还没 attach，会崩）， 必须延迟到 [onBindingCreated] 之后首次访问时才解析。
     */
    private val target: SectionKind by lazy { detailModel.genreSortTarget.value }

    override fun onBindingCreated(binding: DialogSortBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- VIEWMODEL SETUP ---
        collectImmediately(detailModel.currentGenre, ::updateGenre)
    }

    override fun getInitialSort() =
        when (target) {
            SectionKind.Albums -> detailModel.genreAlbumSort
            SectionKind.Artists -> detailModel.genreArtistSort
            else -> detailModel.genreSongSort
        }

    override fun applyChosenSort(sort: Sort) {
        when (target) {
            SectionKind.Albums -> detailModel.applyGenreAlbumSort(sort)
            SectionKind.Artists -> detailModel.applyGenreArtistSort(sort)
            else -> detailModel.applyGenreSongSort(sort)
        }
    }

    override fun getModeChoices() = Sort.Mode.UNIFIED_MODES

    private fun updateGenre(genre: Genre?) {
        if (genre == null) {
            L.d("No genre to sort, navigating away")
            findNavController().navigateUp()
        }
    }
}
