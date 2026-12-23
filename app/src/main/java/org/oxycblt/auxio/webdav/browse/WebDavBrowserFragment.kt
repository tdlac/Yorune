/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavBrowserFragment.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.browse

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.core.view.postDelayed
import androidx.core.view.updatePadding
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ChipWebdavPathBinding
import org.oxycblt.auxio.databinding.FragmentWebdavBrowserBinding
import org.oxycblt.auxio.databinding.ItemWebdavBrowseBinding
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.detail.extra.ImageViewerDialogFragment
import org.oxycblt.auxio.detail.extra.PdfViewerDialogFragment
import org.oxycblt.auxio.detail.extra.TextReaderDialogFragment
import org.oxycblt.auxio.detail.extra.VideoPlayerDialogFragment
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.enableLongClickToHome
import org.oxycblt.auxio.util.getSystemServiceCompat
import org.oxycblt.auxio.util.imeBottomInsetCompat
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat

/**
 * A read-only file tree over the configured WebDAV or Cloud139 root.
 *
 * Folders are listed one level at a time; the breadcrumb chips jump back up without re-walking the
 * tree. Audio rows play directly when in the library, while images, documents, videos, and other
 * files open via the built-in viewers or external app handoff.
 */
@AndroidEntryPoint
class WebDavBrowserFragment : ViewBindingFragment<FragmentWebdavBrowserBinding>() {
    private val model: WebDavBrowserViewModel by viewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    @Inject lateinit var playbackSettings: PlaybackSettings

    private lateinit var adapter: BrowseAdapter
    private var imm: InputMethodManager? = null
    private var externalOpenJob: Job? = null
    private var isOpeningExternal = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentWebdavBrowserBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentWebdavBrowserBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        imm = requireContext().getSystemServiceCompat(InputMethodManager::class)

        binding.webdavBrowserToolbar.setNavigationOnClickListener { navigateUpOrOut() }
        binding.webdavBrowserToolbar.enableLongClickToHome {
            hideKeyboard()
            findNavController()
        }
        binding.webdavBrowserToolbar.inflateMenu(R.menu.webdav_browser)
        binding.webdavBrowserToolbar.setOnMenuItemClickListener(this::onMenuItemClick)

        binding.webdavBrowserSearchToolbar.setNavigationOnClickListener { exitSearchMode() }
        binding.webdavBrowserSearchInput.addTextChangedListener { text ->
            val query = text?.toString().orEmpty()
            binding.webdavBrowserSearchClear.isVisible = query.isNotEmpty()
            model.setSearchQuery(query)
        }
        binding.webdavBrowserSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else {
                false
            }
        }
        binding.webdavBrowserSearchClear.setOnClickListener {
            binding.webdavBrowserSearchInput.text?.clear()
        }
        binding.webdavBrowserScopeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val scope =
                if (R.id.webdav_browser_scope_sub in checkedIds) {
                    BrowseSearchScope.SUBDIRECTORIES
                } else {
                    BrowseSearchScope.CURRENT_DIR
                }
            model.setSearchScope(scope)
        }
        binding.webdavBrowserDeepSearchBtn.setOnClickListener {
            hideKeyboard()
            binding.webdavBrowserScopeSub.isChecked = true
            model.setSearchScope(BrowseSearchScope.SUBDIRECTORIES)
        }

        adapter = BrowseAdapter(::onEntryClicked)
        binding.webdavBrowserList.layoutManager = LinearLayoutManager(requireContext())
        binding.webdavBrowserList.adapter = adapter
        val baseBottom = binding.webdavBrowserList.paddingBottom
        binding.webdavBrowserList.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(bottom = baseBottom + maxOf(bars.bottom, insets.imeBottomInsetCompat))
            insets
        }
        val baseStatusBottom = binding.webdavBrowserStatusContainer.paddingBottom
        binding.webdavBrowserStatusContainer.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(
                bottom = baseStatusBottom + maxOf(bars.bottom, insets.imeBottomInsetCompat)
            )
            insets
        }
        binding.webdavBrowserStatus.setOnClickListener {
            if (!model.searchActive.value) {
                model.reload()
            }
        }

        // In-page back exits search first, then steps up one directory; registered on MainFragment's
        // ChildBackHost so Playback/Queue sheet always takes priority and root never self-disables.
        val backHost =
            generateSequence(parentFragment) { it.parentFragment }
                .filterIsInstance<org.oxycblt.auxio.ChildBackHost>()
                .firstOrNull()
        backHost?.setChildBackHandler(
            owner = viewLifecycleOwner,
            enabled = { model.searchActive.value || model.canGoUp },
            onBack = {
                if (model.searchActive.value) {
                    exitSearchMode()
                } else {
                    model.up()
                }
            },
        )

        collectImmediately(model.path) { path ->
            updatePath(path)
            backHost?.invalidateChildBack()
        }
        collectImmediately(
            model.searchActive,
            model.searchQuery,
            model.searchScope,
        ) { active, query, scope ->
            updateSearchUi(active, query, scope)
            backHost?.invalidateChildBack()
        }
        collectImmediately(model.deepSearchStatus, ::updateDeepSearchStatus)
        // The status text must be driven by the same snapshot as the list: ListAdapter applies
        // diffs asynchronously, so reading adapter.currentList here would see the previous
        // (empty) directory and leave the "empty folder" text on top of a loaded list.
        collectImmediately(model.entries, model.loading, model.error, ::updateContent)
        collectImmediately(model.zipPasswordPrompt, ::updateZipPasswordPrompt)
    }

    private var activePasswordDialog: androidx.appcompat.app.AlertDialog? = null

    private fun updateZipPasswordPrompt(prompt: ZipPasswordPrompt?) {
        activePasswordDialog?.dismiss()
        activePasswordDialog = null
        if (prompt == null || !isAdded) return
        val ctx = requireContext()
        val input =
            com.google.android.material.textfield.TextInputEditText(ctx).apply {
                inputType =
                    android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                setSingleLine(true)
            }
        val layout =
            com.google.android.material.textfield.TextInputLayout(
                    ctx,
                    null,
                    com.google.android.material.R.attr.textInputOutlinedStyle,
                )
                .apply {
                    hint = ctx.getString(R.string.hint_zip_password)
                    endIconMode =
                        com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
                    if (prompt.wrongPassword) {
                        error = ctx.getString(R.string.err_zip_wrong_password)
                    }
                    addView(input)
                }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container =
            android.widget.FrameLayout(ctx).apply {
                setPadding(pad, pad / 2, pad, 0)
                addView(layout)
            }
        activePasswordDialog =
            com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.fmt_zip_password_title, prompt.archiveName))
                .setView(container)
                .setPositiveButton(R.string.lbl_unlock) { _, _ ->
                    model.submitZipPassword(input.text?.toString().orEmpty())
                }
                .setNegativeButton(R.string.lbl_cancel) { _, _ ->
                    model.dismissZipPasswordPrompt()
                }
                .setOnCancelListener { model.dismissZipPasswordPrompt() }
                .show()
    }

    override fun onDestroyBinding(binding: FragmentWebdavBrowserBinding) {
        super.onDestroyBinding(binding)
        externalOpenJob?.cancel()
        externalOpenJob = null
        activePasswordDialog?.dismiss()
        activePasswordDialog = null
        isOpeningExternal = false
        hideKeyboard()
        binding.webdavBrowserList.adapter = null
        binding.webdavBrowserToolbar.setOnMenuItemClickListener(null)
    }

    private fun onMenuItemClick(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_webdav_browser_search -> {
                model.openSearch()
                showKeyboard(requireBinding().webdavBrowserSearchInput)
                true
            }
            R.id.action_webdav_browser_refresh -> {
                model.reload()
                true
            }
            else -> false
        }

    private fun exitSearchMode() {
        hideKeyboard()
        model.closeSearch()
    }

    private fun navigateUpOrOut() {
        if (model.searchActive.value) {
            exitSearchMode()
            return
        }
        if (!model.up()) {
            findNavController().navigateUp()
        }
    }

    private fun updateSearchUi(active: Boolean, query: String, scope: BrowseSearchScope) {
        val binding = requireBinding()
        binding.webdavBrowserMultiToolbar.setVisible(
            if (active) R.id.webdav_browser_search_toolbar else R.id.webdav_browser_toolbar
        )
        binding.webdavBrowserPathScroll.isVisible = !active
        binding.webdavBrowserSearchControls.isVisible = active

        if (binding.webdavBrowserSearchInput.text?.toString() != query) {
            binding.webdavBrowserSearchInput.setText(query)
            binding.webdavBrowserSearchInput.setSelection(query.length)
        }
        binding.webdavBrowserSearchClear.isVisible = query.isNotEmpty()

        val targetChipId =
            if (scope == BrowseSearchScope.SUBDIRECTORIES) {
                R.id.webdav_browser_scope_sub
            } else {
                R.id.webdav_browser_scope_current
            }
        if (binding.webdavBrowserScopeGroup.checkedChipId != targetChipId) {
            binding.webdavBrowserScopeGroup.check(targetChipId)
        }
    }

    private fun updateDeepSearchStatus(status: DeepSearchStatus?) {
        val binding = requireBinding()
        if (status == null || !model.searchActive.value) {
            binding.webdavBrowserDeepStatusRow.isVisible = false
        } else {
            binding.webdavBrowserDeepStatusRow.isVisible = true
            binding.webdavBrowserDeepProgress.isVisible = status.searching
            binding.webdavBrowserDeepStatusText.text =
                when {
                    status.searching ->
                        getString(
                            R.string.fmt_webdav_browser_deep_searching,
                            status.scannedDirs,
                            status.matchedCount,
                        )
                    status.truncated ->
                        getString(
                            R.string.fmt_webdav_browser_deep_truncated,
                            status.matchedCount,
                            WebDavBrowserViewModel.MAX_SEARCH_DIRS,
                        )
                    else ->
                        getString(
                            R.string.fmt_webdav_browser_deep_done,
                            status.matchedCount,
                            status.scannedDirs,
                        )
                }
        }
        updateStatusAndLoading(model.entries.value, model.loading.value, model.error.value, status)
    }

    private fun updatePath(path: List<String>) {
        val binding = requireBinding()
        val group = binding.webdavBrowserPath
        group.removeAllViews()
        val root =
            ChipWebdavPathBinding.inflate(layoutInflater, group, false).root.apply {
                text = getString(R.string.lbl_webdav_browser_root)
                isChecked = path.isEmpty()
                setOnClickListener { model.openPath(0) }
            }
        group.addView(root)
        path.forEachIndexed { index, name ->
            val chip =
                ChipWebdavPathBinding.inflate(layoutInflater, group, false).root.apply {
                    text = name
                    isChecked = index == path.lastIndex
                    setOnClickListener { model.openPath(index + 1) }
                }
            group.addView(chip)
        }
    }

    private fun updateContent(entries: List<BrowseEntry>, loading: Boolean, error: Int?) {
        adapter.submitList(entries)
        updateStatusAndLoading(entries, loading, error, model.deepSearchStatus.value)
    }

    private fun updateStatusAndLoading(
        entries: List<BrowseEntry>,
        loading: Boolean,
        error: Int?,
        deepStatus: DeepSearchStatus?,
    ) {
        val binding = requireBinding()
        val isDeepSearching = deepStatus?.searching == true
        binding.webdavBrowserLoading.isVisible =
            loading || (isDeepSearching && entries.isEmpty()) || isOpeningExternal

        val searchingWithQuery = model.searchActive.value && model.searchQuery.value.isNotBlank()
        val showStatus = !loading && !isDeepSearching && (error != null || entries.isEmpty())
        binding.webdavBrowserStatusContainer.isVisible = showStatus
        if (showStatus) {
            binding.webdavBrowserStatus.text =
                when {
                    error != null -> getString(error)
                    searchingWithQuery -> getString(R.string.msg_webdav_browser_no_matches)
                    else -> getString(R.string.msg_webdav_browser_empty)
                }
            binding.webdavBrowserDeepSearchBtn.isVisible =
                error == null &&
                    searchingWithQuery &&
                    model.searchScope.value == BrowseSearchScope.CURRENT_DIR
        }
    }

    private fun onEntryClicked(entry: BrowseEntry) {
        when (entry.fileKind) {
            BrowseFileKind.DIRECTORY -> {
                hideKeyboard()
                model.open(entry)
            }
            BrowseFileKind.ARCHIVE -> {
                hideKeyboard()
                model.openZipArchive(entry)
            }
            BrowseFileKind.AUDIO -> {
                if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(entry.url)) {
                    model.ensureZipEntryUnlocked(entry) {
                        val zipSong = model.buildVirtualSongForZip(entry)
                        if (zipSong == null) {
                            context?.showToast(R.string.err_zip_open_failed)
                            return@ensureZipEntryUnlocked
                        }
                        playbackModel.play(zipSong, org.oxycblt.auxio.playback.PlaySong.FromAlbum)
                    }
                    return
                }
                val song = model.songFor(entry)
                if (song == null) {
                    requireContext().showToast(R.string.msg_webdav_browser_not_in_library)
                    return
                }
                playbackModel.play(song, playbackSettings.playInListWith)
            }
            BrowseFileKind.VIDEO -> openVideoPlaylist(entry)
            BrowseFileKind.IMAGE -> openImageGallery(entry)
            BrowseFileKind.PDF -> openPdf(entry)
            BrowseFileKind.TEXT -> openText(entry)
            BrowseFileKind.OTHER -> openExternalFile(entry)
        }
    }

    private fun BrowseEntry.toExtraMediaItem(type: ExtraMediaItem.MediaType): ExtraMediaItem {
        val dirName = parentSubPath.lastOrNull() ?: model.path.value.lastOrNull().orEmpty()
        return ExtraMediaItem(
            name = name,
            uri = Uri.parse(url),
            type = type,
            sizeBytes = size,
            parentDirName = dirName,
            authHeader = model.authHeader(),
        )
    }

    private fun openVideoPlaylist(selected: BrowseEntry) {
        if (!isAdded || parentFragmentManager.isStateSaved) return
        hideKeyboard()
        val videoEntries = model.entries.value.filter { it.fileKind == BrowseFileKind.VIDEO }
        if (videoEntries.isEmpty()) return
        val videoItems =
            ArrayList(videoEntries.map { it.toExtraMediaItem(ExtraMediaItem.MediaType.VIDEO) })
        val initialPos = videoEntries.indexOfFirst { it.url == selected.url }.coerceAtLeast(0)
        VideoPlayerDialogFragment.newInstance(videoItems, initialPos)
            .show(parentFragmentManager, VideoPlayerDialogFragment.TAG)
    }

    private fun openImageGallery(selected: BrowseEntry) {
        if (!isAdded || parentFragmentManager.isStateSaved) return
        hideKeyboard()
        if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(selected.url)) {
            openZipSingleExtra(selected, ExtraMediaItem.MediaType.IMAGE)
            return
        }
        val imageEntries = model.entries.value.filter { it.fileKind == BrowseFileKind.IMAGE }
        if (imageEntries.isEmpty()) return
        val imageItems =
            ArrayList(imageEntries.map { it.toExtraMediaItem(ExtraMediaItem.MediaType.IMAGE) })
        val initialPos = imageEntries.indexOfFirst { it.url == selected.url }.coerceAtLeast(0)
        ImageViewerDialogFragment.newInstance(imageItems, initialPos, albumUid = null)
            .show(parentFragmentManager, ImageViewerDialogFragment.TAG)
    }

    private fun openPdf(entry: BrowseEntry) {
        if (!isAdded || parentFragmentManager.isStateSaved) return
        hideKeyboard()
        if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(entry.url)) {
            openZipSingleExtra(entry, ExtraMediaItem.MediaType.PDF)
            return
        }
        PdfViewerDialogFragment.newInstance(entry.toExtraMediaItem(ExtraMediaItem.MediaType.PDF))
            .show(parentFragmentManager, PdfViewerDialogFragment.TAG)
    }

    private fun openText(entry: BrowseEntry) {
        if (!isAdded || parentFragmentManager.isStateSaved) return
        hideKeyboard()
        if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(entry.url)) {
            openZipSingleExtra(entry, ExtraMediaItem.MediaType.TXT)
            return
        }
        TextReaderDialogFragment.newInstance(entry.toExtraMediaItem(ExtraMediaItem.MediaType.TXT))
            .show(parentFragmentManager, TextReaderDialogFragment.TAG)
    }

    private fun openZipSingleExtra(entry: BrowseEntry, type: ExtraMediaItem.MediaType) {
        model.ensureZipEntryUnlocked(entry) {
            if (!isAdded) return@ensureZipEntryUnlocked
            requireContext().showToast(R.string.msg_webdav_browser_opening_file)
            viewLifecycleOwner.lifecycleScope.launch {
                val res = model.extractZipEntryToLocalFile(entry)
                val file = res.getOrElse {
                    context?.showToast(R.string.err_zip_open_failed)
                    return@launch
                }
                if (!isAdded || parentFragmentManager.isStateSaved) return@launch
                val item =
                    ExtraMediaItem(
                        name = entry.name,
                        uri = Uri.fromFile(file),
                        type = type,
                        sizeBytes = file.length(),
                        parentDirName = model.path.value.lastOrNull().orEmpty(),
                        authHeader = null,
                    )
                when (type) {
                    ExtraMediaItem.MediaType.IMAGE ->
                        ImageViewerDialogFragment.newInstance(arrayListOf(item), 0, albumUid = null)
                            .show(parentFragmentManager, ImageViewerDialogFragment.TAG)
                    ExtraMediaItem.MediaType.PDF ->
                        PdfViewerDialogFragment.newInstance(item)
                            .show(parentFragmentManager, PdfViewerDialogFragment.TAG)
                    ExtraMediaItem.MediaType.TXT ->
                        TextReaderDialogFragment.newInstance(item)
                            .show(parentFragmentManager, TextReaderDialogFragment.TAG)
                    else -> {}
                }
            }
        }
    }

    private fun openExternalFile(entry: BrowseEntry) {
        if (!isAdded) return
        hideKeyboard()
        val appContext = requireContext().applicationContext
        requireContext().showToast(R.string.msg_webdav_browser_opening_file)

        externalOpenJob?.cancel()
        isOpeningExternal = true
        updateStatusAndLoading(
            model.entries.value,
            model.loading.value,
            model.error.value,
            model.deepSearchStatus.value,
        )

        externalOpenJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val result = model.downloadToCache(appContext.cacheDir, entry)
                isOpeningExternal = false
                if (binding != null) {
                    updateStatusAndLoading(
                        model.entries.value,
                        model.loading.value,
                        model.error.value,
                        model.deepSearchStatus.value,
                    )
                }
                val ctx = context ?: return@launch
                result
                    .onSuccess { file ->
                        val contentUri =
                            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                        val mime =
                            WebDavBrowser.mimeTypeFor(entry.name)
                                ?: MimeTypeMap.getSingleton()
                                    .getMimeTypeFromExtension(WebDavBrowser.extensionOf(entry.name))
                                ?: "*/*"
                        val intent =
                            Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(contentUri, mime)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                        try {
                            startActivity(
                                Intent.createChooser(intent, getString(R.string.lbl_open_external))
                            )
                        } catch (_: ActivityNotFoundException) {
                            ctx.showToast(R.string.msg_webdav_browser_no_app)
                        }
                    }
                    .onFailure { ctx.showToast(R.string.msg_webdav_browser_open_failed) }
            }
    }

    private fun showKeyboard(view: View) {
        view.requestFocus()
        view.postDelayed(120L) {
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        val view = view ?: return
        imm?.hideSoftInputFromWindow(view.windowToken, InputMethodManager.HIDE_NOT_ALWAYS)
    }

    private inner class BrowseAdapter(private val onClick: (BrowseEntry) -> Unit) :
        ListAdapter<BrowseEntry, BrowseViewHolder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            BrowseViewHolder(
                ItemWebdavBrowseBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )

        override fun onBindViewHolder(holder: BrowseViewHolder, position: Int) {
            holder.bind(getItem(position), onClick)
        }
    }

    private inner class BrowseViewHolder(private val binding: ItemWebdavBrowseBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(entry: BrowseEntry, onClick: (BrowseEntry) -> Unit) {
            binding.browseName.text = entry.name
            binding.browseIcon.setImageResource(
                when (entry.fileKind) {
                    BrowseFileKind.DIRECTORY -> R.drawable.ic_folder_24
                    BrowseFileKind.ARCHIVE -> R.drawable.ic_archive_24
                    BrowseFileKind.AUDIO -> R.drawable.ic_song_24
                    BrowseFileKind.VIDEO -> R.drawable.ic_movie_24
                    BrowseFileKind.IMAGE -> R.drawable.ic_image_24
                    BrowseFileKind.PDF -> R.drawable.ic_picture_as_pdf_24
                    BrowseFileKind.TEXT -> R.drawable.ic_text_snippet_24
                    BrowseFileKind.OTHER -> R.drawable.ic_file_24
                }
            )
            val baseInfo =
                when {
                    entry.isDirectory ->
                        binding.root.context.getString(R.string.lbl_webdav_browser_folder)
                    entry.size > 0L -> Formatter.formatFileSize(binding.root.context, entry.size)
                    else -> binding.root.context.getString(R.string.lbl_webdav_browser_file)
                }
            binding.browseInfo.text =
                if (entry.parentSubPath.isNotEmpty()) {
                    "${entry.parentSubPath.joinToString(" / ")} · $baseInfo"
                } else {
                    baseInfo
                }
            binding.root.setOnClickListener { onClick(entry) }
        }
    }

    private companion object {
        val DIFF =
            object : DiffUtil.ItemCallback<BrowseEntry>() {
                override fun areItemsTheSame(oldItem: BrowseEntry, newItem: BrowseEntry) =
                    oldItem.url == newItem.url

                override fun areContentsTheSame(oldItem: BrowseEntry, newItem: BrowseEntry) =
                    oldItem == newItem
            }
    }
}
