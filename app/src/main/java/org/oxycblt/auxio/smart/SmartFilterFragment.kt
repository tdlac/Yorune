/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmartFilterFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.smart

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Filter
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ChipSmartFilterBinding
import org.oxycblt.auxio.databinding.DialogPlaylistNameBinding
import org.oxycblt.auxio.databinding.DialogSmartFilterBinding
import org.oxycblt.auxio.databinding.FragmentSmartFilterBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.detail.Show
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.list.menu.Menu
import org.oxycblt.auxio.list.recycler.SongViewHolder
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.music.PlaylistDecision
import org.oxycblt.auxio.music.PlaylistMessage
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.enableLongClickToHome
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.musikr.Song

/**
 * A live query page: the rule on top, whatever currently matches underneath.
 *
 * Saved rules are chips. Editing any rule and applying stores it back only when a chip is selected;
 * an unsaved rule stays in memory until "Save as smart list" is used, so experimenting does not
 * silently rewrite a list the user already named.
 */
@AndroidEntryPoint
class SmartFilterFragment : ViewBindingFragment<FragmentSmartFilterBinding>() {
    private val model: SmartFilterViewModel by viewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    @Inject lateinit var playbackSettings: PlaybackSettings

    private lateinit var adapter: SongAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentSmartFilterBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentSmartFilterBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.smartFilterToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.smartFilterToolbar.enableLongClickToHome { findNavController() }
        binding.smartFilterToolbar.inflateMenu(R.menu.smart_filter)
        binding.smartFilterToolbar.setOnMenuItemClickListener(this::onMenuItemClick)

        adapter = SongAdapter(Listener())
        binding.smartFilterList.layoutManager = LinearLayoutManager(requireContext())
        binding.smartFilterList.adapter = adapter

        binding.smartFilterEdit.setOnClickListener { showFilterEditor() }
        binding.smartFilterPlay.setOnClickListener {
            val songs = model.songs.value
            if (songs.isNotEmpty()) {
                playbackModel.play(songs)
            }
        }
        binding.smartFilterShuffle.setOnClickListener {
            val songs = model.songs.value
            if (songs.isNotEmpty()) {
                playbackModel.shuffle(songs)
            }
        }

        collectImmediately(model.savedFilters, model.selectedId, ::updateChips)
        collectImmediately(model.filter, model.songs, ::updateResults)
        collectImmediately(model.loading, ::updateLoading)
        collectImmediately(playbackModel.song, playbackModel.isPlaying, ::updatePlayback)
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collectImmediately(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
    }

    override fun onDestroyBinding(binding: FragmentSmartFilterBinding) {
        super.onDestroyBinding(binding)
        binding.smartFilterList.adapter = null
        binding.smartFilterToolbar.setOnMenuItemClickListener(null)
    }

    private fun onMenuItemClick(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_smart_filter_new -> {
                model.select(null)
                showFilterEditor()
                true
            }
            R.id.action_smart_filter_save -> {
                promptSave()
                true
            }
            R.id.action_smart_filter_delete -> {
                model.deleteSelected()
                requireContext().showToast(R.string.msg_smart_filter_deleted)
                true
            }
            else -> false
        }

    private fun updateChips(saved: List<SavedSmartFilter>, selectedId: String?) {
        val binding = requireBinding()
        val group = binding.smartFilterChips
        group.removeAllViews()
        for (filter in saved) {
            val chip = ChipSmartFilterBinding.inflate(layoutInflater, group, false).root
            chip.text = filter.filter.name
            chip.isChecked = filter.id == selectedId
            chip.setOnClickListener {
                model.select(if (filter.id == model.selectedId.value) null else filter.id)
            }
            group.addView(chip)
        }
        binding.smartFilterToolbar.menu.findItem(R.id.action_smart_filter_delete)?.isVisible =
            selectedId != null
    }

    private fun updateResults(filter: SmartFilter, songs: List<Song>) {
        val binding = requireBinding()
        adapter.update(songs, UpdateInstructions.Replace(0))
        binding.smartFilterEmpty.isVisible = songs.isEmpty() && !model.loading.value
        binding.smartFilterSummary.text =
            getString(R.string.fmt_smart_filter_summary, songs.size, describe(filter))
    }

    private fun updateLoading(loading: Boolean) {
        val binding = requireBinding()
        binding.smartFilterLoading.isVisible = loading && adapter.currentList.isEmpty()
        binding.smartFilterEmpty.isVisible = !loading && adapter.currentList.isEmpty()
    }

    private fun updatePlayback(song: Song?, isPlaying: Boolean) {
        adapter.setPlaying(song, isPlaying)
    }

    private fun describe(filter: SmartFilter): String {
        val parts = ArrayList<String>()
        filter.query
            .takeIf { it.isNotBlank() }
            ?.let { parts += getString(R.string.smart_cond_query, it) }
        if (filter.rating != SmartRating.ANY) {
            parts += getString(R.string.smart_cond_rating, filter.rating.minimum.formatStars())
        }
        if (filter.listened != SmartListened.ANY) {
            parts += getString(SmartListenedLabels.getValue(filter.listened))
        }
        if (filter.addedWindow != SmartAddedWindow.ANY) {
            parts += getString(SmartAddedLabels.getValue(filter.addedWindow))
        }
        if (filter.downloadedOnly) {
            parts += getString(R.string.smart_cond_downloaded)
        }
        if (filter.onSaleOnly) {
            parts += getString(R.string.smart_cond_on_sale)
        }
        filter.circle
            .takeIf { it.isNotBlank() }
            ?.let { parts += getString(R.string.smart_cond_circle, it) }
        filter.cv.takeIf { it.isNotBlank() }?.let { parts += getString(R.string.smart_cond_cv, it) }
        filter.series
            .takeIf { it.isNotBlank() }
            ?.let { parts += getString(R.string.smart_cond_series, it) }
        val min = filter.minMinutes
        val max = filter.maxMinutes
        when {
            min != null && max != null -> parts += getString(R.string.smart_cond_minutes, min, max)
            min != null -> parts += getString(R.string.smart_cond_min_minutes, min)
            max != null -> parts += getString(R.string.smart_cond_max_minutes, max)
        }
        return if (parts.isEmpty()) getString(R.string.lbl_smart_filter_all)
        else parts.joinToString(" · ")
    }

    private fun showFilterEditor() {
        val binding = DialogSmartFilterBinding.inflate(layoutInflater)
        val current = model.filter.value
        val suggestions = model.suggestions.value
        binding.smartFilterQuery.setText(current.query)
        binding.smartFilterCircle.bindSuggestions(suggestions.circles, current.circle)
        binding.smartFilterCv.bindSuggestions(suggestions.cvs, current.cv)
        binding.smartFilterSeries.bindSuggestions(suggestions.series, current.series)
        binding.smartFilterMin.setText(current.minMinutes?.toString().orEmpty())
        binding.smartFilterMax.setText(current.maxMinutes?.toString().orEmpty())
        binding.smartFilterDownloaded.isChecked = current.downloadedOnly
        binding.smartFilterOnSale.isChecked = current.onSaleOnly

        binding.smartFilterRating.setOptions(
            SmartRating.entries,
            SmartRating.entries.map { getString(SmartRatingLabels.getValue(it)) },
            current.rating,
        )
        binding.smartFilterListened.setOptions(
            SmartListened.entries,
            SmartListened.entries.map { getString(SmartListenedLabels.getValue(it)) },
            current.listened,
        )
        binding.smartFilterAdded.setOptions(
            SmartAddedWindow.entries,
            SmartAddedWindow.entries.map { getString(SmartAddedLabels.getValue(it)) },
            current.addedWindow,
        )
        binding.smartFilterSort.setOptions(
            SmartSort.entries,
            SmartSort.entries.map { getString(SmartSortLabels.getValue(it)) },
            current.sort,
        )

        val dialog =
            MaterialAlertDialogBuilder(requireContext())
                .setView(binding.root)
                .create()
        binding.smartFilterCloseBtn.setOnClickListener { dialog.dismiss() }
        binding.smartFilterCancelBtn.setOnClickListener { dialog.dismiss() }
        binding.smartFilterResetBtn.setOnClickListener {
            binding.smartFilterQuery.setText("")
            binding.smartFilterCircle.setText("", false)
            binding.smartFilterCv.setText("", false)
            binding.smartFilterSeries.setText("", false)
            binding.smartFilterMin.setText("")
            binding.smartFilterMax.setText("")
            binding.smartFilterDownloaded.isChecked = false
            binding.smartFilterOnSale.isChecked = false
            binding.smartFilterRating.setOptions(
                SmartRating.entries,
                SmartRating.entries.map { getString(SmartRatingLabels.getValue(it)) },
                SmartRating.ANY,
            )
            binding.smartFilterListened.setOptions(
                SmartListened.entries,
                SmartListened.entries.map { getString(SmartListenedLabels.getValue(it)) },
                SmartListened.ANY,
            )
            binding.smartFilterAdded.setOptions(
                SmartAddedWindow.entries,
                SmartAddedWindow.entries.map { getString(SmartAddedLabels.getValue(it)) },
                SmartAddedWindow.ANY,
            )
            binding.smartFilterSort.setOptions(
                SmartSort.entries,
                SmartSort.entries.map { getString(SmartSortLabels.getValue(it)) },
                SmartSort.ADDED_DESC,
            )
        }
        binding.smartFilterApplyBtn.setOnClickListener {
            model.apply(readFilter(binding, current))
            dialog.dismiss()
        }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            @Suppress("DEPRECATION")
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val dm = resources.displayMetrics
            val widthPx = (dm.widthPixels * 0.92f).toInt().coerceAtMost((440 * dm.density).toInt())
            val maxHeightPx = (dm.heightPixels * 0.84f).toInt()
            setLayout(widthPx, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            binding.root.post {
                if (binding.root.height > maxHeightPx) {
                    setLayout(widthPx, maxHeightPx)
                }
            }
        }
    }

    private fun readFilter(binding: DialogSmartFilterBinding, base: SmartFilter): SmartFilter {
        val min = binding.smartFilterMin.text?.toString()?.trim()?.toIntOrNull()
        val max = binding.smartFilterMax.text?.toString()?.trim()?.toIntOrNull()
        val (low, high) = if (min != null && max != null && min > max) max to min else min to max
        return SmartFilter(
            name = base.name,
            query = binding.smartFilterQuery.text?.toString().orEmpty(),
            rating = binding.smartFilterRating.selected(SmartRating.ANY),
            listened = binding.smartFilterListened.selected(SmartListened.ANY),
            addedWindow = binding.smartFilterAdded.selected(SmartAddedWindow.ANY),
            downloadedOnly = binding.smartFilterDownloaded.isChecked,
            onSaleOnly = binding.smartFilterOnSale.isChecked,
            circle = binding.smartFilterCircle.text?.toString().orEmpty(),
            cv = binding.smartFilterCv.text?.toString().orEmpty(),
            series = binding.smartFilterSeries.text?.toString().orEmpty(),
            minMinutes = low,
            maxMinutes = high,
            sort = binding.smartFilterSort.selected(SmartSort.ADDED_DESC),
        )
    }

    private fun promptSave() {
        val binding = DialogPlaylistNameBinding.inflate(layoutInflater)
        binding.playlistContainer.hint = getString(R.string.lbl_smart_filter_name)
        binding.playlistName.setText(model.filter.value.name)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_smart_filter_save)
            .setView(binding.root)
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                val name = binding.playlistName.text?.toString().orEmpty()
                if (name.isBlank()) {
                    requireContext().showToast(R.string.msg_smart_filter_name_required)
                } else {
                    model.save(name)
                    requireContext().showToast(R.string.msg_smart_filter_saved)
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun handleShow(show: Show?) {
        when (show) {
            is Show.SongDetails ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showSong(show.song.uid))
            is Show.SongAlbumDetails ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showAlbum(show.song.album.uid))
            is Show.AlbumDetails ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showAlbum(show.album.uid))
            is Show.ArtistDetails ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showArtist(show.artist.uid))
            is Show.SongArtistDecision ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showArtistChoices(show.song.uid))
            is Show.AlbumArtistDecision ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showArtistChoices(show.album.uid))
            is Show.GenreDetails ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showGenre(show.genre.uid))
            is Show.PlaylistDetails ->
                findNavController()
                    .navigateSafe(SmartFilterFragmentDirections.showPlaylist(show.playlist.uid))
            null -> {}
        }
    }

    private fun handleMenu(menu: Menu?) {
        if (menu == null) return
        val directions =
            when (menu) {
                is Menu.ForSong -> SmartFilterFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForAlbum -> SmartFilterFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForArtist -> SmartFilterFragmentDirections.openArtistMenu(menu.parcel)
                is Menu.ForGenre -> SmartFilterFragmentDirections.openGenreMenu(menu.parcel)
                is Menu.ForPlaylist -> SmartFilterFragmentDirections.openPlaylistMenu(menu.parcel)
                is Menu.ForSelection -> SmartFilterFragmentDirections.openSelectionMenu(menu.parcel)
            }
        findNavController().navigateSafe(directions)
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaylistDecision.Add ->
                    SmartFilterFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray()
                    )
                is PlaylistDecision.New,
                is PlaylistDecision.Import,
                is PlaylistDecision.Rename,
                is PlaylistDecision.Delete,
                is PlaylistDecision.Export -> return
            }
        findNavController().navigateSafe(directions)
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private inner class Listener : SelectableListListener<Song> {
        override fun onClick(item: Song, viewHolder: RecyclerView.ViewHolder) {
            playbackModel.play(item, playbackSettings.playInListWith)
        }

        override fun onOpenMenu(item: Song) {
            listModel.openMenu(R.menu.song, item, playbackSettings.playInListWith)
        }

        override fun onSelect(item: Song) {
            onOpenMenu(item)
        }
    }

    private class SongAdapter(private val listener: SelectableListListener<Song>) :
        SelectionIndicatorAdapter<Song, SongViewHolder>(SongViewHolder.DIFF_CALLBACK) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            SongViewHolder.from(parent)

        override fun onBindViewHolder(holder: SongViewHolder, position: Int) {
            holder.bind(getItem(position), listener)
        }
    }

    private companion object {
        val SmartRatingLabels =
            mapOf(
                SmartRating.ANY to R.string.opt_smart_rating_any,
                SmartRating.THREE to R.string.opt_smart_rating_three,
                SmartRating.FOUR to R.string.opt_smart_rating_four,
                SmartRating.FIVE to R.string.opt_smart_rating_five,
            )

        val SmartListenedLabels =
            mapOf(
                SmartListened.ANY to R.string.opt_smart_listened_any,
                SmartListened.UNPLAYED to R.string.opt_smart_listened_unplayed,
                SmartListened.PLAYED to R.string.opt_smart_listened_played,
                SmartListened.RECENT to R.string.opt_smart_listened_recent,
            )

        val SmartAddedLabels =
            mapOf(
                SmartAddedWindow.ANY to R.string.opt_smart_added_any,
                SmartAddedWindow.WEEK to R.string.opt_smart_added_week,
                SmartAddedWindow.MONTH to R.string.opt_smart_added_month,
                SmartAddedWindow.QUARTER to R.string.opt_smart_added_quarter,
                SmartAddedWindow.YEAR to R.string.opt_smart_added_year,
            )

        val SmartSortLabels =
            mapOf(
                SmartSort.ADDED_DESC to R.string.opt_smart_sort_added,
                SmartSort.NAME to R.string.opt_smart_sort_name,
                SmartSort.RATING_DESC to R.string.opt_smart_sort_rating,
                SmartSort.PLAYS_DESC to R.string.opt_smart_sort_plays,
                SmartSort.DURATION_DESC to R.string.opt_smart_sort_duration,
                SmartSort.ALBUM to R.string.opt_smart_sort_album,
            )

        /** "4.5" rather than "4.5 stars"; the surrounding label already says 评分. */
        fun Float.formatStars(): String = if (this % 1f == 0f) toInt().toString() else toString()
    }
}

/**
 * Offer [options] as completions while keeping the field editable. The dropdown appears as soon as
 * a character is typed and narrows by substring, so values the user cannot spell from the start are
 * still reachable.
 */
private fun MaterialAutoCompleteTextView.bindSuggestions(options: List<String>, current: String) {
    setAdapter(SuggestionAdapter(context, options))
    threshold = 0
    setText(current, false)
}

/**
 * Filters suggestions by substring rather than prefix: circle and CV names are usually typed from
 * the middle (a family name, a character name), which [ArrayAdapter]'s default filter never finds.
 */
private class SuggestionAdapter(context: Context, private val options: List<String>) :
    ArrayAdapter<String>(context, R.layout.item_smart_filter_suggestion, options.toMutableList()) {
    override fun getFilter() =
        object : Filter() {
            override fun performFiltering(constraint: CharSequence?): FilterResults {
                val needle = constraint?.toString()?.trim().orEmpty()
                val matches =
                    if (needle.isEmpty()) options
                    else options.filter { it.contains(needle, ignoreCase = true) }
                return FilterResults().apply {
                    values = matches
                    count = matches.size
                }
            }

            @Suppress("UNCHECKED_CAST")
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                clear()
                addAll(results?.values as? List<String> ?: emptyList())
            }
        }
}

/**
 * Fill an exposed dropdown and remember which value each label stands for, so [selected] can map
 * the visible choice back without keeping parallel state for every control.
 */
private fun <T> MaterialAutoCompleteTextView.setOptions(
    values: List<T>,
    labels: List<String>,
    selected: T,
) {
    tag = values.zip(labels).toMap()
    setSimpleItems(labels.toTypedArray())
    setText(labels[values.indexOf(selected).coerceAtLeast(0)], false)
}

@Suppress("UNCHECKED_CAST")
private fun <T> MaterialAutoCompleteTextView.selected(fallback: T): T =
    (tag as? Map<String, T>)?.get(text?.toString()) ?: fallback
