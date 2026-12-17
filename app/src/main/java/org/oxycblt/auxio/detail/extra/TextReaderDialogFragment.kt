/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * TextReaderDialogFragment.kt is part of Auxio.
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

import android.content.DialogInterface
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogTextReaderBinding
import timber.log.Timber as L

class TextReaderDialogFragment : DialogFragment() {

    private var _binding: DialogTextReaderBinding? = null
    private val binding
        get() = _binding!!

    private var item: ExtraMediaItem? = null
    private var rawBytes: ByteArray? = null
    private var currentCharset: Charset = StandardCharsets.UTF_8
    private var currentFontSizeSp: Float = 15f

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
        _binding = DialogTextReaderBinding.inflate(inflater, container, false)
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

        val toolbarLeft = binding.readerToolbar.paddingLeft
        val toolbarTop = binding.readerToolbar.paddingTop
        val toolbarRight = binding.readerToolbar.paddingRight
        val scrollLeft = binding.readerScroll.paddingLeft
        val scrollRight = binding.readerScroll.paddingRight
        val scrollBottom = binding.readerScroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            binding.readerToolbar.updatePadding(
                left = toolbarLeft + safe.left,
                top = toolbarTop + safe.top,
                right = toolbarRight + safe.right,
            )
            binding.readerScroll.updatePadding(
                left = scrollLeft + safe.left,
                right = scrollRight + safe.right,
                bottom = scrollBottom + safe.bottom,
            )
            WindowInsetsCompat.CONSUMED
        }

        binding.readerToolbar.title = currentItem.name
        binding.readerToolbar.setNavigationOnClickListener { dismiss() }

        binding.readerBtnFontMinus.setOnClickListener {
            if (currentFontSizeSp > 11f) {
                currentFontSizeSp -= 1.5f
                binding.readerText.textSize = currentFontSizeSp
            }
        }

        binding.readerBtnFontPlus.setOnClickListener {
            if (currentFontSizeSp < 28f) {
                currentFontSizeSp += 1.5f
                binding.readerText.textSize = currentFontSizeSp
            }
        }

        binding.readerBtnEncoding.setOnClickListener { showEncodingPicker() }

        loadContent(currentItem)
    }

    private fun loadContent(mediaItem: ExtraMediaItem) {
        binding.readerProgress.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { readBytes(mediaItem) }
            if (_binding == null) return@launch
            rawBytes = bytes
            binding.readerProgress.visibility = View.GONE
            if (bytes != null) {
                currentCharset = detectCharset(bytes)
                binding.readerBtnEncoding.text = currentCharset.displayName()
                renderText(bytes, currentCharset)
            } else {
                binding.readerText.text = getString(R.string.msg_webdav_browser_open_failed)
            }
        }
    }

    private suspend fun readBytes(mediaItem: ExtraMediaItem): ByteArray? =
        withContext(Dispatchers.IO) {
            try {
                val uri = mediaItem.uri
                val scheme = uri.scheme?.lowercase()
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
                    return@withContext reader.readEntryBytes(
                        archiveUrl,
                        entry,
                        maxBytes = MAX_TEXT_BYTES.toLong(),
                    )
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
                        val (code, bytes) = smb.readTextBounded(share, relPath, MAX_TEXT_BYTES)
                        return@withContext if (code == 200) bytes else null
                    }
                    val isCloud139 =
                        org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(rawUrl)
                    val isQuark =
                        org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(rawUrl)
                    val isVirtualRemote = isCloud139 || isQuark
                    val client =
                        org.oxycblt.auxio.playback.service.WebDavDataSource.defaultOkHttpClient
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
                                return@withContext resp.body?.byteStream()?.use { stream ->
                                    readStreamBounded(stream, MAX_TEXT_BYTES)
                                }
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
                        if (!isVirtualRemote) break
                    }
                } else if (mediaItem.filePath != null) {
                    // 本地特典按原始路径读，别走 URI：# 之后的部分会被当作 fragment 丢掉
                    return@withContext File(mediaItem.filePath).inputStream().use { it.readBytes() }
                } else {
                    val context = context ?: return@withContext null
                    var stream: InputStream? = null
                    try {
                        stream = context.contentResolver.openInputStream(uri)
                        return@withContext stream?.readBytes()
                    } finally {
                        stream?.close()
                    }
                }
            } catch (e: Exception) {
                L.e(e, "Failed to read text content: ${mediaItem.uri}")
            }
            null
        }

    private fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read <= 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun renderText(bytes: ByteArray, charset: Charset) {
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
            val text =
                runCatching { String(bytes, charset) }
                    .getOrElse { String(bytes, StandardCharsets.UTF_8) }
            withContext(Dispatchers.Main) {
                if (_binding != null) {
                    binding.readerText.text = text
                    binding.readerScroll.scrollTo(0, 0)
                }
            }
        }
    }

    private fun detectCharset(bytes: ByteArray): Charset {
        if (isValidUtf8(bytes)) return StandardCharsets.UTF_8
        if (canDecode(bytes, Charset.forName("Shift_JIS"))) return Charset.forName("Shift_JIS")
        if (canDecode(bytes, Charset.forName("GB18030"))) return Charset.forName("GB18030")
        return StandardCharsets.UTF_8
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        val decoder = StandardCharsets.UTF_8.newDecoder()
        decoder.onMalformedInput(CodingErrorAction.REPORT)
        decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: CharacterCodingException) {
            false
        }
    }

    private fun canDecode(bytes: ByteArray, charset: Charset): Boolean {
        return try {
            val decoder = charset.newDecoder()
            decoder.onMalformedInput(CodingErrorAction.REPORT)
            decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun showEncodingPicker() {
        val charsets =
            arrayOf(
                StandardCharsets.UTF_8.name(),
                "Shift_JIS",
                "GB18030",
                "EUC-JP",
                StandardCharsets.ISO_8859_1.name(),
            )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_encoding)
            .setItems(charsets) { _: DialogInterface, which: Int ->
                val chosen = Charset.forName(charsets[which])
                currentCharset = chosen
                binding.readerBtnEncoding.text = chosen.displayName()
                rawBytes?.let { renderText(it, chosen) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        _binding?.root?.let { ViewCompat.setOnApplyWindowInsetsListener(it, null) }
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "TextReaderDialogFragment"
        private const val ARG_ITEM = "arg_item"
        private const val MAX_TEXT_BYTES = 10 * 1024 * 1024

        @Volatile var currentItem: ExtraMediaItem? = null

        fun newInstance(item: ExtraMediaItem): TextReaderDialogFragment {
            currentItem = item
            return TextReaderDialogFragment().apply {
                arguments = Bundle().apply { putParcelable(ARG_ITEM, item) }
            }
        }
    }
}
