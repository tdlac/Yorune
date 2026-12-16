/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ListeningRecapDialogFragment.kt is part of Auxio.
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

package org.oxycblt.auxio.stats

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogListeningRecapBinding
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import timber.log.Timber as L

/** Monthly / Annual Story-style Listening Recap card with PNG image export. */
@AndroidEntryPoint
class ListeningRecapDialogFragment : ViewBindingMaterialDialogFragment<DialogListeningRecapBinding>() {
    @Inject lateinit var listenStatsReader: ListenStatsReader
    @Inject lateinit var musicRepository: MusicRepository

    private var selectedRange: ListenRange = ListenRange.Month

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogListeningRecapBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered MD3 modal card.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 420, widthFraction = 0.92f)
    }

    override fun onBindingCreated(
        binding: DialogListeningRecapBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.recapCloseBtn.setOnClickListener { dismiss() }
        binding.recapCancelBtn.setOnClickListener { dismiss() }
        binding.recapExportBtn.setOnClickListener { exportCardToGallery() }
        binding.recapPeriodToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedRange =
                if (checkedId == R.id.recap_btn_year) ListenRange.Year else ListenRange.Month
            loadRecap()
        }
        loadRecap()
    }

    private fun loadRecap() {
        val ctx = requireContext()
        val library = musicRepository.library
        viewLifecycleOwner.lifecycleScope.launch {
            val snapshot =
                withContext(Dispatchers.IO) {
                    val factsMap =
                        library?.songs?.associate { song ->
                            val album = song.album
                            val circle =
                                DoujinAggregator.circleOf(album)
                                    ?: album.artists.resolveNames(ctx)
                            val cvs =
                                DoujinAggregator.cvsOf(album).ifEmpty {
                                    song.artists.map { it.name.resolve(ctx) }
                                }
                            song.uid.toString() to
                                TrackFact(
                                    title = song.name.resolve(ctx),
                                    albumUid = album.uid.toString(),
                                    albumName = album.name.resolve(ctx),
                                    circle = circle,
                                    cvs = cvs,
                                    durationSeconds = (song.durationMs / 1000L).toInt().coerceAtLeast(0),
                                    albumTrackCount = album.songs.size,
                                )
                        } ?: emptyMap()
                    val libraryTotal =
                        library?.songs?.sumOf { (it.durationMs / 1000L).toInt().coerceAtLeast(0) } ?: 0
                    listenStatsReader.read(
                        range = selectedRange,
                        attribution = ListenAttribution { factsMap[it] },
                        libraryTotalSeconds = libraryTotal,
                    )
                }
            renderRecap(snapshot)
        }
    }

    private fun renderRecap(snapshot: ListenStatsSnapshot) {
        val b = binding ?: return
        val now = LocalDate.now()
        b.recapBadge.text =
            if (selectedRange == ListenRange.Year) {
                getString(R.string.fmt_recap_badge_year, now.year)
            } else {
                getString(R.string.fmt_recap_badge_month, now.monthValue)
            }

        val totalSec = (snapshot.listenSeconds ?: 0).coerceAtLeast(0)
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        b.recapTotalDuration.text =
            if (hours > 0) {
                getString(R.string.fmt_recap_hours_mins, hours, mins)
            } else {
                getString(R.string.fmt_recap_mins_only, mins)
            }

        // Compute peak hour from 7x24 weekHours
        val hourTotals = IntArray(24)
        snapshot.weekHours.forEachIndexed { idx, count -> hourTotals[idx % 24] += count }
        var peakHour = -1
        var peakCount = 0
        for (h in 0 until 24) {
            if (hourTotals[h] > peakCount) {
                peakCount = hourTotals[h]
                peakHour = h
            }
        }
        b.recapPersona.text =
            if (peakHour >= 0) {
                val persona =
                    when (peakHour) {
                        in 22..23, in 0..4 -> getString(R.string.lbl_recap_persona_night)
                        in 5..11 -> getString(R.string.lbl_recap_persona_morning)
                        in 12..17 -> getString(R.string.lbl_recap_persona_afternoon)
                        else -> getString(R.string.lbl_recap_persona_evening)
                    }
                getString(R.string.fmt_recap_peak_hour, persona, peakHour, (peakHour + 1) % 24)
            } else {
                getString(R.string.msg_recap_no_data)
            }

        b.recapTopWorks.text =
            snapshot.topAlbums.take(3).mapIndexed { i, entry ->
                "${i + 1}. ${entry.label} · ${formatShortTime(entry.seconds)}"
            }.joinToString("\n").ifEmpty { getString(R.string.msg_recap_no_data) }

        b.recapTopCvs.text =
            snapshot.topCvs.take(3).mapIndexed { i, entry ->
                "${i + 1}. ${entry.label} · ${formatShortTime(entry.seconds)}"
            }.joinToString("\n").ifEmpty { getString(R.string.msg_recap_no_data) }
    }

    private fun formatShortTime(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun exportCardToGallery() {
        val card = binding?.recapExportCard ?: return
        if (card.width <= 0 || card.height <= 0) return
        val ctx = requireContext()
        val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        card.draw(canvas)

        viewLifecycleOwner.lifecycleScope.launch {
            val saved =
                withContext(Dispatchers.IO) {
                    runCatching {
                            val fileName = "Yorune_Recap_${System.currentTimeMillis()}.png"
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val values =
                                    ContentValues().apply {
                                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                                        put(
                                            MediaStore.Images.Media.RELATIVE_PATH,
                                            "${Environment.DIRECTORY_PICTURES}/Yorune",
                                        )
                                    }
                                val uri =
                                    ctx.contentResolver.insert(
                                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                        values,
                                    ) ?: return@runCatching false
                                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                } ?: return@runCatching false
                                true
                            } else {
                                val dir =
                                    File(
                                        Environment.getExternalStoragePublicDirectory(
                                            Environment.DIRECTORY_PICTURES
                                        ),
                                        "Yorune",
                                    )
                                dir.mkdirs()
                                FileOutputStream(File(dir, fileName)).use { out ->
                                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                }
                                true
                            }
                        }
                        .onFailure { L.e(it, "Failed to export listening recap card") }
                        .getOrDefault(false)
                }
            bitmap.recycle()
            ctx.showToast(
                if (saved) R.string.msg_recap_card_saved else R.string.msg_recap_card_failed
            )
        }
    }

    companion object {
        const val TAG = "listening_recap_dialog"
    }
}
