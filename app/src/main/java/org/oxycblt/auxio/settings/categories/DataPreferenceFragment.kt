/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DataPreferenceFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.settings.categories

import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.collection.WorkCollectionStore
import org.oxycblt.auxio.detail.CustomMetadataStore
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.clip.AudioClipStore
import org.oxycblt.auxio.playback.lyrics.LyricFrameStore
import org.oxycblt.auxio.playback.lyrics.LyricQuoteStore
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.settings.BasePreferenceFragment
import org.oxycblt.auxio.stats.ListenStatsStore
import org.oxycblt.auxio.util.Backup
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.WebDavCoverCache
import org.oxycblt.auxio.webdav.WebDavDownload
import org.oxycblt.auxio.webdav.doujin.LocalDoujinStore
import org.oxycblt.auxio.webdav.doujin.ManualOverrideStore
import org.oxycblt.auxio.webdav.doujin.NewReleaseTracker
import org.oxycblt.auxio.webdav.doujin.PendingPaidStore
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.SeriesRosterCache
import org.oxycblt.auxio.webdav.zip.RemoteZipReader
import timber.log.Timber as L

/**
 * Backup, cache, and listening data settings interface.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class DataPreferenceFragment : BasePreferenceFragment(R.xml.preferences_data) {
    @Inject lateinit var webDavCoverCache: WebDavCoverCache
    @Inject lateinit var webDavDownload: WebDavDownload
    @Inject lateinit var reviewStore: ReviewStore
    @Inject lateinit var listenStats: ListenStatsStore
    @Inject lateinit var localDoujinStore: LocalDoujinStore
    @Inject lateinit var manualOverrideStore: ManualOverrideStore
    @Inject lateinit var lyricFrameStore: LyricFrameStore
    @Inject lateinit var remoteZipReader: RemoteZipReader
    @Inject lateinit var newReleaseTracker: NewReleaseTracker
    @Inject lateinit var workCollectionStore: WorkCollectionStore
    @Inject lateinit var audioClipStore: AudioClipStore
    @Inject lateinit var customMetadataStore: CustomMetadataStore
    @Inject lateinit var lyricQuoteStore: LyricQuoteStore
    @Inject lateinit var seriesRosterCache: SeriesRosterCache
    @Inject lateinit var pendingPaidStore: PendingPaidStore

    private val musicModel: MusicViewModel by activityViewModels()

    private var coverCacheBytes: Long = 0L
    private var zipCacheBytes: Long = 0L
    private var backupIncludeCovers = false
    private var backupLauncher: ActivityResultLauncher<String>? = null
    private var restoreLauncher: ActivityResultLauncher<Array<String>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        backupLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument(MIME_ZIP)) { uri ->
                if (uri != null) {
                    exportBackup(uri)
                }
            }
        restoreLauncher =
            registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    inspectBackup(uri)
                }
            }
    }

    override fun onResume() {
        super.onResume()
        updateCoverCacheSummary()
        updateResidueSummary()
        updateZipCacheSummary()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            getString(R.string.set_key_manage_downloads) ->
                findNavController().navigateSafe(DataPreferenceFragmentDirections.downloadManage())
            getString(R.string.set_key_clear_covers) -> confirmClearCoverCache()
            getString(R.string.set_key_clear_residue) -> confirmClearResidue()
            getString(R.string.set_key_clear_zip_cache) -> confirmClearZipCache()
            getString(R.string.set_key_rebuild_cache) -> confirmRebuildCache()
            getString(R.string.set_key_backup) -> confirmBackup()
            getString(R.string.set_key_restore) -> restoreLauncher?.launch(arrayOf(MIME_ANY))
            else -> return super.onPreferenceTreeClick(preference)
        }

        return true
    }

    private fun updateCoverCacheSummary() {
        val preference =
            findPreference<Preference>(getString(R.string.set_key_clear_covers)) ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { webDavCoverCache.cacheSizeBytes() }
            coverCacheBytes = bytes
            preference.summary =
                if (bytes > 0L) {
                    getString(R.string.set_clear_covers_desc, coverCacheSizeText(bytes))
                } else {
                    getString(R.string.set_clear_covers_desc_empty)
                }
        }
    }

    private fun coverCacheSizeText(bytes: Long): String =
        Formatter.formatFileSize(requireContext(), bytes)

    /** Keeps the residue summary and the passive low-space line in step with real device state. */
    private fun updateResidueSummary() {
        val residuePreference =
            findPreference<Preference>(getString(R.string.set_key_clear_residue)) ?: return
        val lowSpacePreference =
            findPreference<Preference>(getString(R.string.set_key_low_space)) ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) { webDavDownload.residueReport() }
            val bytes = report?.bytes ?: 0L
            residuePreference.summary =
                if (bytes > 0L) {
                    getString(R.string.set_clear_residue_desc, coverCacheSizeText(bytes))
                } else {
                    getString(R.string.set_clear_residue_desc_empty)
                }
            val free = withContext(Dispatchers.IO) { webDavDownload.freeBytes() }
            val lowSpace = free < WebDavDownload.LOW_SPACE_THRESHOLD_BYTES
            lowSpacePreference.isVisible = lowSpace
            if (lowSpace) {
                lowSpacePreference.summary =
                    getString(R.string.set_low_space_desc, coverCacheSizeText(free))
            }
        }
    }

    private fun confirmClearResidue() {
        viewLifecycleOwner.lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) { webDavDownload.residueReport() }
            val bytes = report?.bytes ?: 0L
            val message =
                when {
                    bytes <= 0L -> getString(R.string.msg_clear_residue_confirm_empty)
                    report != null && report.fullyListenedAlbums > 0 ->
                        getString(
                            R.string.msg_clear_residue_confirm_albums,
                            coverCacheSizeText(bytes),
                            report.fullyListenedAlbums,
                        )
                    else -> getString(R.string.msg_clear_residue_confirm, coverCacheSizeText(bytes))
                }
            val builder = MaterialAlertDialogBuilder(requireContext()).setMessage(message)
            if (bytes <= 0L) {
                builder.setPositiveButton(R.string.lbl_ok, null).show()
            } else {
                builder
                    .setPositiveButton(R.string.lbl_clear_residue) { _, _ -> clearResidue() }
                    .setNegativeButton(R.string.lbl_cancel, null)
                    .show()
            }
        }
    }

    private fun clearResidue() {
        viewLifecycleOwner.lifecycleScope.launch {
            val freed = withContext(Dispatchers.IO) { webDavDownload.clearResidue() }
            requireContext()
                .showToast(getString(R.string.msg_residue_cleared, coverCacheSizeText(freed)))
            updateResidueSummary()
        }
    }

    private fun updateZipCacheSummary() {
        val preference =
            findPreference<Preference>(getString(R.string.set_key_clear_zip_cache)) ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { remoteZipReader.streamCacheSizeBytes() }
            zipCacheBytes = bytes
            preference.summary =
                if (bytes > 0L) {
                    getString(R.string.set_clear_zip_cache_desc, coverCacheSizeText(bytes))
                } else {
                    getString(R.string.set_clear_zip_cache_desc_empty)
                }
        }
    }

    private fun confirmClearZipCache() {
        val bytes = zipCacheBytes
        val builder = MaterialAlertDialogBuilder(requireContext())
        if (bytes <= 0L) {
            builder
                .setMessage(R.string.msg_clear_zip_cache_confirm_empty)
                .setPositiveButton(R.string.lbl_ok, null)
                .show()
        } else {
            builder
                .setMessage(getString(R.string.msg_clear_zip_cache_confirm, coverCacheSizeText(bytes)))
                .setPositiveButton(R.string.lbl_clear) { _, _ -> clearZipCache() }
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        }
    }

    private fun clearZipCache() {
        viewLifecycleOwner.lifecycleScope.launch {
            val freed = withContext(Dispatchers.IO) { remoteZipReader.clearStreamCache() }
            requireContext()
                .showToast(getString(R.string.msg_zip_cache_cleared, coverCacheSizeText(freed)))
            updateZipCacheSummary()
        }
    }

    private fun confirmRebuildCache() {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.msg_rebuild_cache_confirm)
            .setPositiveButton(R.string.lbl_rebuild) { _, _ -> rebuildCache() }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun rebuildCache() {
        viewLifecycleOwner.lifecycleScope.launch {
            val rebuilt = withContext(Dispatchers.IO) { webDavDownload.rebuildCache() }
            requireContext()
                .showToast(
                    if (rebuilt) R.string.msg_rebuild_cache_done
                    else R.string.msg_rebuild_cache_failed
                )
            updateCoverCacheSummary()
            updateResidueSummary()
        }
    }

    private fun confirmClearCoverCache() {
        val message =
            if (coverCacheBytes > 0L) {
                getString(R.string.msg_clear_covers_confirm, coverCacheSizeText(coverCacheBytes))
            } else {
                getString(R.string.msg_clear_covers_confirm_empty)
            }
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(message)
            .setPositiveButton(R.string.lbl_clear) { _, _ -> clearCoverCache() }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun clearCoverCache() {
        L.d("Clearing WebDAV cover cache")
        viewLifecycleOwner.lifecycleScope.launch {
            val freed =
                withContext(Dispatchers.IO) {
                    val bytes = webDavCoverCache.cacheSizeBytes()
                    webDavCoverCache.clearCache()
                    bytes
                }
            requireContext()
                .showToast(getString(R.string.msg_covers_cleared, coverCacheSizeText(freed)))
            updateCoverCacheSummary()
        }
    }

    private fun confirmBackup() {
        val label =
            arrayOf(
                getString(R.string.set_backup_include_covers, coverCacheSizeText(coverCacheBytes))
            )
        backupIncludeCovers = false
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.set_backup)
            .setMultiChoiceItems(label, booleanArrayOf(false)) { _, _, checked ->
                backupIncludeCovers = checked
            }
            .setPositiveButton(R.string.lbl_export) { _, _ ->
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                backupLauncher?.launch("yorune_backup_$stamp.zip")
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun exportBackup(uri: Uri) {
        val includeCovers = backupIncludeCovers
        viewLifecycleOwner.lifecycleScope.launch {
            val exported =
                // 同 restoreBackup：整包能写上一分钟，期间切走页面时取消不能被当成「导出失败」继续碰视图。
                withContext(Dispatchers.IO) {
                    runCatching {
                            val output =
                                requireContext().contentResolver.openOutputStream(uri)
                                    ?: return@withContext false
                            Backup.export(requireContext(), output, includeCovers)
                        }
                        .getOrDefault(false)
                }
            requireContext()
                .showToast(
                    if (exported) R.string.msg_backup_exported
                    else R.string.err_backup_export_failed
                )
        }
    }

    private fun inspectBackup(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            val manifest =
                runCatching {
                        withContext(Dispatchers.IO) {
                            val input =
                                requireContext().contentResolver.openInputStream(uri)
                                    ?: return@withContext null
                            input.use { Backup.peek(it) }
                        }
                    }
                    .getOrNull()
            if (manifest == null) {
                requireContext().showToast(R.string.err_backup_invalid)
                return@launch
            }
            MaterialAlertDialogBuilder(requireContext())
                .setMessage(getString(R.string.msg_restore_confirm, manifest))
                .setPositiveButton(R.string.lbl_restore) { _, _ -> restoreBackup(uri) }
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        }
    }

    private fun restoreBackup(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            val result =
                // runCatching 要在 withContext 里面：包在外面会把协程的取消也当成「恢复失败」吞下来，
                // 然后接着往下碰已经销毁的视图（恢复期间切走页面直接 FATAL）。
                withContext(Dispatchers.IO) {
                    runCatching {
                            val input =
                                requireContext().contentResolver.openInputStream(uri)
                                    ?: return@withContext null
                            val restored = input.use { Backup.restore(requireContext(), it) }
                            // 图片框配置是独立条目，整包 restore 消耗了同一个流，这里重开一次补回；
                            // 它失败不应把整包恢复判为失败，故单独 runCatching 吞掉。
                            runCatching {
                                requireContext().contentResolver.openInputStream(uri)?.use { frameInput ->
                                    Backup.restoreLyricFrame(requireContext(), frameInput)
                                }
                            }.onFailure { L.e(it, "Failed to restore lyric frame config") }
                            restored
                        }
                        .getOrNull()
                }
            if (result == null) {
                requireContext().showToast(R.string.err_backup_restore_failed)
            } else {
                // 恢复只动盘上的文件。评价和收听统计在内存里还握着恢复之前那份，下一次写入就把刚恢复
                // 的内容整份顶掉，所以这里立刻让它们重读盘。
                runCatching { reviewStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload reviews after restore") }
                runCatching { listenStats.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload listen stats after restore") }
                runCatching { localDoujinStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload local DLsite metadata after restore") }
                runCatching { manualOverrideStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload manual overrides after restore") }
                // 恢复的本地记录可能只改了 editionIds/seriesWorks（系列签名不含这些字段），
                // 不显式失效的话系列页会继续用恢复前的旧索引。
                SeriesResolver.invalidateCache()
                // 图片框配置刚写到盘上，立即重读内存，否则下一次写入会把刚恢复的内容顶掉。
                runCatching { lyricFrameStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload lyric frame config after restore") }
                runCatching { lyricQuoteStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload lyric quotes after restore") }
                runCatching { newReleaseTracker.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload new release tracker after restore") }
                runCatching { workCollectionStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload work collections after restore") }
                runCatching { audioClipStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload audio clips after restore") }
                runCatching { customMetadataStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload custom metadata after restore") }
                runCatching { seriesRosterCache.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload series roster cache after restore") }
                runCatching { pendingPaidStore.reloadAfterRestore() }
                    .onFailure { L.e(it, "Failed to reload pending paid queue after restore") }
                // 曲库同理：文件刚写到盘上，内存里那份多半是空的（平板从没扫过库）。
                // 不重建的话界面仍然是空的，看着就像恢复没生效。
                if (result.songs > 0) {
                    runCatching { musicModel.reloadWebDavLibraryFromDisk() }
                        .onFailure { L.e(it, "Failed to reload the WebDAV library after restore") }
                }
                requireContext()
                    .showToast(
                        getString(
                            R.string.msg_backup_restored,
                            result.settings,
                            result.shards,
                            result.covers,
                        )
                    )
                if (result.needsWebDavPassword) {
                    promptWebDavPassword()
                }
            }
            updateCoverCacheSummary()
        }
    }

    /**
     * 备份包里从不含 WebDAV 口令（[Backup] 的 SECRET_KEY_PARTS），恢复回来的设备只有地址和用户名，之后 每个请求都是
     * 401。清单里「密码类已打码」那一行太安静，这里直接把用户带去配置框。
     */
    private fun promptWebDavPassword() {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.msg_restore_needs_webdav_password)
            .setPositiveButton(R.string.lbl_fill_webdav_password) { _, _ ->
                findNavController()
                    .navigateSafe(DataPreferenceFragmentDirections.webdavPasswordSettings())
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private companion object {
        const val MIME_ZIP = "application/zip"

        /** Backup files are zips, but not every document provider reports them as one. */
        const val MIME_ANY = "*/*"
    }
}
