/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PdfViewerDialogFragment.kt is part of Auxio.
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

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogPdfViewerBinding
import org.oxycblt.auxio.databinding.ItemPdfPageBinding
import timber.log.Timber as L

class PdfViewerDialogFragment : DialogFragment() {

    private var _binding: DialogPdfViewerBinding? = null
    private val binding
        get() = _binding!!

    private var item: ExtraMediaItem? = null
    private var pfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var localPdfFile: File? = null
    /** 仅指本次为渲染而复制进 cacheDir 的副本；本地 file:// 的原本绝不删除。 */
    private var tempPdfFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_Auxio)
        runCatching { item = currentItem ?: arguments?.getParcelable(ARG_ITEM) }
            .onFailure { item = null }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogPdfViewerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setWindowAnimations(R.style.Animation_Auxio_FullscreenDialog)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(this, false)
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
        _binding?.root?.let(ViewCompat::requestApplyInsets)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val currentItem = item ?: return dismiss()

        val toolbarLeft = binding.pdfToolbar.paddingLeft
        val toolbarTop = binding.pdfToolbar.paddingTop
        val toolbarRight = binding.pdfToolbar.paddingRight
        val recyclerLeft = binding.pdfRecycler.paddingLeft
        val recyclerRight = binding.pdfRecycler.paddingRight
        val recyclerBottom = binding.pdfRecycler.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            binding.pdfToolbar.updatePadding(
                left = toolbarLeft + safe.left,
                top = toolbarTop + safe.top,
                right = toolbarRight + safe.right,
            )
            binding.pdfRecycler.updatePadding(
                left = recyclerLeft + safe.left,
                right = recyclerRight + safe.right,
                bottom = recyclerBottom + safe.bottom,
            )
            WindowInsetsCompat.CONSUMED
        }

        binding.pdfToolbar.title = currentItem.name
        binding.pdfToolbar.setNavigationOnClickListener { dismiss() }
        binding.pdfBtnOpenExternal.setOnClickListener { openInExternalApp() }

        binding.pdfRecycler.layoutManager = LinearLayoutManager(requireContext())
        loadPdf(currentItem)
    }

    private fun loadPdf(mediaItem: ExtraMediaItem) {
        binding.pdfProgress.visibility = View.VISIBLE
        binding.pdfError.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { resolvePdfFile(mediaItem) }
            if (_binding == null) return@launch
            localPdfFile = file
            if (file != null && file.exists()) {
                try {
                    val descriptor =
                        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    pfd = descriptor
                    val renderer = PdfRenderer(descriptor)
                    pdfRenderer = renderer
                    binding.pdfProgress.visibility = View.GONE
                    binding.pdfRecycler.adapter = PdfPageAdapter(renderer)
                } catch (e: Exception) {
                    L.e(e, "Failed to initialize PdfRenderer")
                    binding.pdfProgress.visibility = View.GONE
                    binding.pdfError.visibility = View.VISIBLE
                    binding.pdfError.text =
                        e.localizedMessage ?: getString(R.string.msg_webdav_browser_open_failed)
                }
            } else {
                binding.pdfProgress.visibility = View.GONE
                binding.pdfError.visibility = View.VISIBLE
                binding.pdfError.text = getString(R.string.msg_webdav_browser_open_failed)
            }
        }
    }

    private suspend fun resolvePdfFile(mediaItem: ExtraMediaItem): File? =
        withContext(Dispatchers.IO) {
            val uri = mediaItem.uri
            val scheme = uri.scheme?.lowercase()

            if (scheme == "file") {
                // filePath 是原始路径；uri.path 在 # / ? / % 这类文件名上会被 URI 语义改写
                (mediaItem.filePath ?: uri.path)
                    ?.let { File(it) }
                    ?.takeIf { it.exists() }
                    ?.let {
                        return@withContext it
                    }
            }

            try {
                val cacheDir = context?.cacheDir ?: return@withContext null
                // 每次打开都会换一个时间戳文件名，历史版本从不回收，先把遗留的孤儿副本收掉
                cacheDir
                    .listFiles { f -> f.isFile && f.name.startsWith("temp_pdf_") }
                    ?.forEach { it.delete() }
                val tempFile = File(cacheDir, "temp_pdf_${System.currentTimeMillis()}.pdf")
                tempPdfFile = tempFile

                val rawUriStr = uri.toString()
                if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(rawUriStr)) {
                    val reader =
                        org.oxycblt.auxio.webdav.zip.RemoteZipReader.instance
                            ?: return@withContext null
                    val archiveUrl =
                        org.oxycblt.auxio.webdav.zip.ZipUrl.extractArchiveUrl(rawUriStr)
                            ?: return@withContext null
                    val entryPath =
                        org.oxycblt.auxio.webdav.zip.ZipUrl.extractEntryPath(rawUriStr)
                            ?: return@withContext null
                    val index = reader.loadIndex(archiveUrl)
                    val entry = index.findEntry(entryPath) ?: return@withContext null
                    return@withContext reader.getOrExtractCachedFile(archiveUrl, entry)
                }

                if (scheme == "http" || scheme == "https") {
                    val rawUrl = uri.toString()
                    if (org.oxycblt.auxio.webdav.smb.SmbUrl.isSmbUrl(rawUrl)) {
                        val share =
                            org.oxycblt.auxio.webdav.smb.SmbUrl.extractShare(rawUrl)
                                ?: return@withContext null
                        val relPath =
                            org.oxycblt.auxio.webdav.smb.SmbUrl.extractRelativePath(rawUrl)
                        val smb =
                            org.oxycblt.auxio.webdav.smb.SmbClient.instance
                                ?: return@withContext null
                        smb.copyToFile(share, relPath, tempFile)
                        return@withContext tempFile
                    }
                    val isCloud139 =
                        org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(rawUrl)
                    val isQuark =
                        org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(rawUrl)
                    val isVirtualRemote = isCloud139 || isQuark
                    val client =
                        org.oxycblt.auxio.playback.service.WebDavDataSource.defaultOkHttpClient
                    var fetched = false
                    for (attempt in 0..1) {
                        val targetUrl =
                            when {
                                isCloud139 ->
                                    org.oxycblt.auxio.webdav.cloud139.Cloud139Client
                                        .resolveUrlSuspend(rawUrl, forceRefresh = attempt > 0)
                                        ?: return@withContext null
                                isQuark ->
                                    org.oxycblt.auxio.webdav.quark.QuarkClient
                                        .resolveUrlSuspend(rawUrl, forceRefresh = attempt > 0)
                                        ?: return@withContext null
                                else -> rawUrl
                            }
                        val reqBuilder = Request.Builder().url(targetUrl)
                        if (isQuark) {
                            for (
                                (k, v) in
                                org.oxycblt.auxio.webdav.quark.QuarkClient.currentDownloadHeaders()
                            ) {
                                reqBuilder.header(k, v)
                            }
                        } else if (!isVirtualRemote && !mediaItem.authHeader.isNullOrBlank()) {
                            reqBuilder.header("Authorization", mediaItem.authHeader)
                        }
                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            if (resp.isSuccessful) {
                                resp.body?.byteStream()?.use { input ->
                                    FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                                }
                                fetched = true
                            } else if (
                                isVirtualRemote &&
                                    attempt == 0 &&
                                    (resp.code == 401 || resp.code == 403)
                            ) {
                                if (isCloud139) {
                                    org.oxycblt.auxio.webdav.cloud139.Cloud139Client
                                        .invalidateVirtualUrl(rawUrl)
                                } else {
                                    org.oxycblt.auxio.webdav.quark.QuarkClient
                                        .invalidateVirtualUrl(rawUrl)
                                }
                            } else {
                                return@withContext null
                            }
                        }
                        if (fetched || !isVirtualRemote) break
                    }
                    if (!fetched) return@withContext null
                } else {
                    val context = context ?: return@withContext null
                    var input: InputStream? = null
                    try {
                        input = context.contentResolver.openInputStream(uri)
                        if (input != null) {
                            FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                        } else return@withContext null
                    } finally {
                        input?.close()
                    }
                }
                return@withContext tempFile
            } catch (e: Exception) {
                L.e(e, "Error resolving PDF file")
                null
            }
        }

    private fun openInExternalApp() {
        val file = localPdfFile ?: return
        val context = context ?: return
        try {
            val contentUri =
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, "application/pdf")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            startActivity(Intent.createChooser(intent, getString(R.string.lbl_open_external)))
        } catch (e: Exception) {
            L.e(e, "Failed to open PDF in external app")
            android.widget.Toast.makeText(
                    context,
                    R.string.msg_webdav_browser_no_app,
                    android.widget.Toast.LENGTH_SHORT,
                )
                .show()
        }
    }

    override fun onDestroyView() {
        _binding?.root?.let { ViewCompat.setOnApplyWindowInsetsListener(it, null) }
        try {
            pdfRenderer?.close()
            pdfRenderer = null
            pfd?.close()
            pfd = null
        } catch (e: Exception) {
            L.w(e, "Error closing PdfRenderer")
        }
        // 渲染句柄已释放，副本没有留存价值；一本特典 PDF 动辄几十 MB
        try {
            tempPdfFile?.delete()
        } catch (e: Exception) {
            L.w(e, "Error deleting temporary PDF")
        }
        tempPdfFile = null
        localPdfFile = null
        _binding = null
        super.onDestroyView()
    }

    private class PdfPageAdapter(private val renderer: PdfRenderer) :
        RecyclerView.Adapter<PdfPageAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemPdfPageBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding =
                ItemPdfPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.binding.pdfPageNumber.text = "- ${position + 1} / ${renderer.pageCount} -"
            try {
                val page = renderer.openPage(position)
                val width = page.width * 2
                val height = page.height * 2
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                holder.binding.pdfPageImage.setImageBitmap(bitmap)
            } catch (e: Exception) {
                L.w(e, "Error rendering PDF page $position")
            }
        }

        override fun getItemCount() = renderer.pageCount
    }

    companion object {
        const val TAG = "PdfViewerDialogFragment"
        private const val ARG_ITEM = "arg_item"

        @Volatile var currentItem: ExtraMediaItem? = null

        fun newInstance(item: ExtraMediaItem): PdfViewerDialogFragment {
            currentItem = item
            return PdfViewerDialogFragment().apply {
                arguments = Bundle().apply { putParcelable(ARG_ITEM, item) }
            }
        }
    }
}
