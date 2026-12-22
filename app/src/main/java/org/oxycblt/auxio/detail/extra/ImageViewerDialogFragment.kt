/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ImageViewerDialogFragment.kt is part of Auxio.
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

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil3.ImageLoader
import coil3.asDrawable
import coil3.request.CachePolicy
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.target
import dagger.hilt.android.AndroidEntryPoint
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogImageViewerBinding
import org.oxycblt.auxio.databinding.ItemImageViewerPageBinding
import org.oxycblt.auxio.image.coil.addHeader
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavCover
import org.oxycblt.auxio.webdav.WebDavCoverSetter
import org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader
import org.oxycblt.auxio.webdav.normalizeRemoteUrl
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music
import timber.log.Timber

@AndroidEntryPoint
class ImageViewerDialogFragment : DialogFragment() {

    private var _binding: DialogImageViewerBinding? = null
    private val binding
        get() = _binding!!

    @Inject lateinit var imageLoader: ImageLoader

    @Inject lateinit var webDavSettings: WebDavSettings

    @Inject lateinit var musicRepository: MusicRepository

    @Inject lateinit var coverSetter: WebDavCoverSetter

    @Inject lateinit var doujinMetaLoader: DoujinMetaLoader

    private var items: List<ExtraMediaItem> = emptyList()
    private var initialPosition: Int = 0
    private var isToolbarVisible = true
    private var album: Album? = null
    private var canSetCover = false

    /** Android 9 及以下写公共相册要先拿到存储权限，授权回调回来后接着执行这一步 */
    private var pendingSaveAction: (() -> Unit)? = null

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = pendingSaveAction
            pendingSaveAction = null
            if (granted) {
                action?.invoke()
            } else {
                context?.showToast(R.string.msg_image_save_failed)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_Auxio)
        runCatching {
                items =
                    if (currentItems.isNotEmpty()) currentItems
                    else (arguments?.getParcelableArrayList(ARG_ITEMS) ?: emptyList())
                initialPosition = arguments?.getInt(ARG_INITIAL_POS, 0) ?: 0
                album =
                    arguments
                        ?.getString(ARG_ALBUM_UID)
                        ?.let { Music.UID.fromString(it) }
                        ?.let { musicRepository.library?.findAlbum(it) }
            }
            .onFailure { items = emptyList() }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogImageViewerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (items.isEmpty()) {
            dismiss()
            return
        }

        binding.imageViewerBtnBack.setOnClickListener { dismiss() }
        binding.imageViewerBtnSetCover.setOnClickListener { setCoverAsAlbumCover() }
        binding.imageViewerBtnSave.setOnClickListener { saveCurrentImage() }
        binding.imageViewerBtnShare.setOnClickListener { shareCurrentImage() }

        val topPadLeft = binding.imageViewerToolbarContainer.paddingLeft
        val topPadTop = binding.imageViewerToolbarContainer.paddingTop
        val topPadRight = binding.imageViewerToolbarContainer.paddingRight
        val bottomPadLeft = binding.imageViewerBottomContainer.paddingLeft
        val bottomPadRight = binding.imageViewerBottomContainer.paddingRight
        val bottomPadBottom = binding.imageViewerBottomContainer.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            binding.imageViewerToolbarContainer.updatePadding(
                left = topPadLeft + safe.left,
                top = topPadTop + safe.top,
                right = topPadRight + safe.right,
            )
            binding.imageViewerBottomContainer.updatePadding(
                left = bottomPadLeft + safe.left,
                right = bottomPadRight + safe.right,
                bottom = bottomPadBottom + safe.bottom,
            )
            insets
        }

        val adapter =
            ImagePagerAdapter(
                items,
                imageLoader,
                authHeaderProvider = { getWebDavAuthHeader() },
                onSingleTap = { toggleToolbar() },
            )
        binding.imageViewerPager.adapter = adapter
        binding.imageViewerPager.registerOnPageChangeCallback(
            object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    updateIndicator(position)
                    prefetchNeighborCloud139Images(position)
                    val currentChild =
                        (binding.imageViewerPager.getChildAt(0) as? RecyclerView)
                            ?.findViewHolderForAdapterPosition(position)
                            as? ImagePagerAdapter.ViewHolder
                    currentChild?.binding?.pageImage?.resetZoom()
                }
            }
        )

        val safePos = initialPosition.coerceIn(0, items.lastIndex)
        binding.imageViewerPager.setCurrentItem(safePos, false)
        updateIndicator(safePos)
        prefetchNeighborCloud139Images(safePos)
    }

    private fun prefetchNeighborCloud139Images(position: Int) {
        if (items.isEmpty()) return
        val cloudUrls = mutableListOf<String>()
        val quarkUrls = mutableListOf<String>()
        for (offset in listOf(1, 2, 3, -1)) {
            val idx = position + offset
            if (idx in items.indices) {
                val raw = items[idx].uri.toString()
                if (org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(raw)) {
                    cloudUrls.add(raw)
                } else if (org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(raw)) {
                    quarkUrls.add(raw)
                }
            }
        }
        if (cloudUrls.isNotEmpty() || quarkUrls.isNotEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (cloudUrls.isNotEmpty()) {
                    org.oxycblt.auxio.webdav.cloud139.Cloud139Client.prefetchUrlsSuspend(cloudUrls)
                }
                if (quarkUrls.isNotEmpty()) {
                    org.oxycblt.auxio.webdav.quark.QuarkClient.prefetchUrlsSuspend(quarkUrls)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setWindowAnimations(R.style.Animation_Auxio_FullscreenDialog)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawableResource(android.R.color.black)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                statusBarColor = Color.TRANSPARENT
                navigationBarColor = Color.TRANSPARENT
            }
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
            WindowInsetsControllerCompat(this, decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
        _binding?.root?.requestApplyInsets()
    }

    private fun getWebDavAuthHeader(): String? {
        val u = webDavSettings.username
        val p = webDavSettings.password
        return if (u.isNotBlank() || p.isNotBlank()) {
            Credentials.basic(u, p)
        } else null
    }

    private fun updateIndicator(pos: Int) {
        val currentItem = items.getOrNull(pos) ?: return
        binding.imageViewerTitle.text = currentItem.name
        binding.imageViewerIndicator.text = "${pos + 1} / ${items.size}"
        canSetCover =
            album is WebDavAlbum &&
                (currentItem.coilData is WebDavCover ||
                    currentItem.uri.toString().startsWith("http"))
        // 保存/分享对所有图源都可用；「设为封面」只有云盘专辑才有意义
        binding.imageViewerBtnSetCover.isVisible = canSetCover
        binding.imageViewerBottomBar.isVisible = isToolbarVisible
    }

    private fun toggleToolbar() {
        val b = _binding ?: return
        isToolbarVisible = !isToolbarVisible
        val targetAlpha = if (isToolbarVisible) 1.0f else 0.0f
        org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(
            b.imageViewerToolbarContainer,
            targetAlpha,
            View.GONE,
        )
        org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(
            b.imageViewerBottomBar,
            targetAlpha,
            View.GONE,
        )
    }

    private fun setCoverAsAlbumCover() {
        val album = album ?: return
        val item = items.getOrNull(binding.imageViewerPager.currentItem) ?: return
        binding.imageViewerBtnSetCover.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val ok =
                coverSetter.setFromImage(album, item) { msg -> requireContext().showToast(msg) }
            binding.imageViewerBtnSetCover.isEnabled = true
            if (ok) {
                requireContext().showToast(R.string.msg_cover_set)
            }
        }
    }

    // ---------- 保存到相册 / 分享 ----------

    private fun saveCurrentImage() {
        val item = items.getOrNull(binding.imageViewerPager.currentItem) ?: return
        if (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(
                    requireContext(),
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingSaveAction = { performSave(item) }
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        performSave(item)
    }

    private fun performSave(item: ExtraMediaItem) {
        _binding?.imageViewerBtnSave?.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = runCatching { resolveImageBytes(item) }.getOrNull()
            val ok =
                bytes != null &&
                    withContext(Dispatchers.IO) { runCatching { writeToGallery(bytes, item) }.getOrDefault(false) }
            _binding?.imageViewerBtnSave?.isEnabled = true
            val ctx = context ?: return@launch
            ctx.showToast(if (ok) R.string.msg_image_saved else R.string.msg_image_save_failed)
        }
    }

    private fun shareCurrentImage() {
        val item = items.getOrNull(binding.imageViewerPager.currentItem) ?: return
        _binding?.imageViewerBtnShare?.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = runCatching { resolveImageBytes(item) }.getOrNull()
            val ok =
                bytes != null &&
                    withContext(Dispatchers.IO) {
                        runCatching { stageAndShare(bytes, item) }.getOrDefault(false)
                    }
            _binding?.imageViewerBtnShare?.isEnabled = true
            if (!ok) {
                context?.showToast(R.string.msg_image_load_failed)
            }
        }
    }

    /**
     * 取这张图的原始字节，按可靠程度逐级回退：本地文件 > 云盘原图下载 > content URI 流 > 把屏幕上
     * 正在显示的 drawable 渲染成 PNG（本地专辑封面的 Cover 内存对象没有直接的字节入口）。
     */
    private suspend fun resolveImageBytes(item: ExtraMediaItem): ByteArray? {
        item.filePath?.let { path ->
            val file = File(path)
            if (file.isFile) {
                return withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() }
            }
        }
        val webDavCover = item.coilData as? WebDavCover
        val rawUrl = item.uri?.toString().orEmpty()
        if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(rawUrl)) {
            val reader = org.oxycblt.auxio.webdav.zip.RemoteZipReader.instance ?: return null
            val archiveUrl = org.oxycblt.auxio.webdav.zip.ZipUrl.extractArchiveUrl(rawUrl) ?: return null
            val entryPath = org.oxycblt.auxio.webdav.zip.ZipUrl.extractEntryPath(rawUrl) ?: return null
            return runCatching {
                val index = reader.loadIndex(archiveUrl)
                val entry = index.findEntry(entryPath) ?: return null
                reader.readEntryBytes(archiveUrl, entry, maxBytes = 32L * 1024L * 1024L)
            }.getOrNull()
        }
        val urlString = rawUrl
        val remoteUrl =
            webDavCover?.url ?: normalizeRemoteUrl(urlString)?.takeIf { urlString.startsWith("http") }
        if (remoteUrl != null) {
            return doujinMetaLoader.downloadImage(remoteUrl, item.authHeader ?: webDavCover?.authHeader)
        }
        val uri = item.uri
        if (uri != null && uri != Uri.EMPTY && uri.scheme != null) {
            return withContext(Dispatchers.IO) {
                runCatching {
                        context?.contentResolver?.openInputStream(uri)?.use { it.readBytes() }
                    }
                    .getOrNull()
            }
        }
        return withContext(Dispatchers.Main) {
            val drawable =
                (binding.imageViewerPager.getChildAt(0) as? RecyclerView)
                    ?.findViewHolderForAdapterPosition(binding.imageViewerPager.currentItem)
                    ?.let { (it as? ImagePagerAdapter.ViewHolder)?.binding?.pageImage?.drawable }
            drawable?.let { renderDrawableToPng(it) }
        }
    }

    private fun renderDrawableToPng(drawable: Drawable): ByteArray? {
        val w = drawable.intrinsicWidth
        val h = drawable.intrinsicHeight
        if (w <= 0 || h <= 0) return null
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        val out = ByteArrayOutputStream()
        val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        bitmap.recycle()
        return if (ok) out.toByteArray() else null
    }

    /** 写进系统相册的 Pictures/Auxio；Android 10+ 走 Scoped Storage 无需权限，9 及以下由调用方提前拿权限 */
    private fun writeToGallery(bytes: ByteArray, item: ExtraMediaItem): Boolean {
        val context = context ?: return false
        val name = safeFileName(item, bytes)
        val mime = guessMime(name, bytes)
        return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values =
                        ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(MediaStore.Images.Media.MIME_TYPE, mime)
                            put(
                                MediaStore.Images.Media.RELATIVE_PATH,
                                "${Environment.DIRECTORY_PICTURES}/Auxio",
                            )
                        }
                    val inserted =
                        context.contentResolver.insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            values,
                        )
                            ?: return false
                    context.contentResolver
                        .openOutputStream(inserted)
                        ?.use { it.write(bytes) }
                        ?: return false
                } else {
                    @Suppress("DEPRECATION")
                    val dir =
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                    if (!dir.exists()) dir.mkdirs()
                    val dest = File(dir, name)
                    FileOutputStream(dest).use { it.write(bytes) }
                    @Suppress("DEPRECATION")
                    val values =
                        ContentValues().apply {
                            put(MediaStore.Images.Media.DATA, dest.absolutePath)
                            put(MediaStore.Images.Media.MIME_TYPE, mime)
                        }
                    context.contentResolver.insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        values,
                    )
                        ?: return false
                }
                true
            }
            .getOrElse {
                Timber.tag("AuxioExtra").w(it, "Failed to save image %s", item.name)
                false
            }
    }

    /** 落一份到缓存目录，经 FileProvider 授权给接收方，再拉起系统分享面板 */
    private suspend fun stageAndShare(bytes: ByteArray, item: ExtraMediaItem): Boolean {
        val context = context ?: return false
        val name = safeFileName(item, bytes)
        val mime = guessMime(name, bytes)
        val dir = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }
        val file = File(dir, name)
        FileOutputStream(file).use { it.write(bytes) }
        val contentUri =
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        withContext(Dispatchers.Main) {
            startActivity(Intent.createChooser(intent, getString(R.string.lbl_share_image)))
        }
        return true
    }

    /** 特典文件名可能带 Windows 非法字符或没有扩展名，入库/分享前统一收拾 */
    private fun safeFileName(item: ExtraMediaItem, bytes: ByteArray): String {
        val cleaned = item.name.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_").trim().ifEmpty { "image" }
        if (cleaned.substringAfterLast('.', "").lowercase() in IMAGE_EXTS) return cleaned
        return cleaned.substringBeforeLast('.', cleaned) + "." + extensionFor(guessMime(cleaned, bytes))
    }

    private fun guessMime(name: String, bytes: ByteArray): String {
        if (bytes.size >= 12) {
            if (
                bytes[0] == 0x89.toByte() &&
                    bytes[1] == 'P'.code.toByte() &&
                    bytes[2] == 'N'.code.toByte() &&
                    bytes[3] == 'G'.code.toByte()
            )
                return "image/png"
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "image/jpeg"
            if (
                bytes[0] == 'R'.code.toByte() &&
                    bytes[1] == 'I'.code.toByte() &&
                    bytes[2] == 'F'.code.toByte() &&
                    bytes[3] == 'F'.code.toByte() &&
                    bytes[8] == 'W'.code.toByte() &&
                    bytes[9] == 'E'.code.toByte() &&
                    bytes[10] == 'B'.code.toByte() &&
                    bytes[11] == 'P'.code.toByte()
            )
                return "image/webp"
            if (
                bytes[0] == 'G'.code.toByte() &&
                    bytes[1] == 'I'.code.toByte() &&
                    bytes[2] == 'F'.code.toByte()
            )
                return "image/gif"
        }
        return when (name.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }

    private fun extensionFor(mime: String) =
        when (mime) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }

    override fun onDestroyView() {
        _binding?.root?.let { ViewCompat.setOnApplyWindowInsetsListener(it, null) }
        _binding?.let {
            org.oxycblt.auxio.ui.Effect.cancel(it.imageViewerToolbarContainer)
            org.oxycblt.auxio.ui.Effect.cancel(it.imageViewerBottomBar)
            it.imageViewerPager.adapter = null
        }
        _binding = null
        pendingSaveAction = null
        super.onDestroyView()
    }

    private class ImagePagerAdapter(
        private val list: List<ExtraMediaItem>,
        private val imageLoader: ImageLoader,
        private val authHeaderProvider: () -> String?,
        private val onSingleTap: () -> Unit,
    ) : RecyclerView.Adapter<ImagePagerAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemImageViewerPageBinding) :
            RecyclerView.ViewHolder(binding.root) {
            /** 当前页在飞的加载句柄；重新绑定或回收时必须取消，否则旧图会盖到新页上 */
            var request: Disposable? = null
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding =
                ItemImageViewerPageBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false,
                )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = list[position]
            val context = holder.itemView.context
            val binding = holder.binding

            // 复用的页会先取消上一次的加载：不取消的话，上一页的请求可能在下一页绑定之后才完成，
            // 把上一张图画到这一页上，翻页时看起来就是每一页都是同一张图。
            holder.request?.dispose()
            holder.request = null

            // 复用页必须先清掉上一页的位图：加载成功才 setImageDrawable，失败或仍在加载时
            // 旧图会留在原位，翻页看到的每一页就都成了同一张。
            binding.pageImage.setImageDrawable(null)
            binding.pageImage.resetZoom()
            binding.pageImage.onSingleTapListener = onSingleTap
            binding.pageProgress.visibility = View.VISIBLE
            binding.debugErrorText.visibility = View.GONE

            // 封面等内存对象直接交给 Coil（CoverFetcher 自带鉴权）；本地文件交给 File，绕开把路径
            // 当 URI 解析这一步——# 之后会被当作 fragment 丢掉，? 之后会被当作 query 丢掉，%xx 还会
            // 被解码一次，特殊字符文件名就是这样指到不存在的文件上的。云盘地址只剩规范化后的 URL。
            val rawUriStr = item.uri.toString()
            val data: Any =
                item.coilData
                    ?: item.filePath?.let { File(it) }
                    ?: if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(rawUriStr)) {
                        org.oxycblt.auxio.webdav.WebDavCover(rawUriStr, null, null)
                    } else {
                        null
                    }
                    ?: normalizeRemoteUrl(rawUriStr)
                    ?: item.uri
            val authHeader =
                if (item.coilData == null) item.authHeader ?: authHeaderProvider() else null

            // A lambda target has no view to measure, so Coil falls back to decoding at the source
            // dimensions. Library scans reach 70 megapixels (270 MB of ARGB_8888); 2.5 times the
            // short edge is where ZoomableImageView's double-tap lands, so maxed-out zoom stays
            // pixel-exact while the peak becomes tens of MB.
            val cap =
                minOf(
                    with(context.resources.displayMetrics) { minOf(widthPixels, heightPixels) } * 2,
                    2048,
                )

            val request =
                ImageRequest.Builder(context)
                    .data(data)
                    .size(cap, cap)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .apply {
                        if (!authHeader.isNullOrEmpty()) {
                            addHeader("Authorization", authHeader)
                        }
                    }
                    .listener(
                        onError = { _, result ->
                            Timber.tag("AuxioExtra")
                                .e(
                                    result.throwable,
                                    "Coil failed to load extra image ${item.name} " +
                                        "(data: ${data::class.java.simpleName})",
                                )
                            binding.pageProgress.visibility = View.GONE
                            // 原始异常（含完整 URL）只留在日志里，不再铺到界面
                            binding.debugErrorText.apply {
                                text = context.getString(R.string.msg_image_load_failed)
                                visibility = View.VISIBLE
                            }
                        }
                    )
                    .target(
                        onStart = {
                            binding.pageProgress.visibility = View.VISIBLE
                            binding.debugErrorText.visibility = View.GONE
                        },
                        onSuccess = success@{ image ->
                            // 回收竞态兜底：结果回来时这一页要仍是这个条目才落地，否则丢弃
                            if (holder.bindingAdapterPosition != position) {
                                return@success
                            }
                            binding.pageProgress.visibility = View.GONE
                            binding.debugErrorText.visibility = View.GONE
                            val imageView = binding.pageImage
                            imageView.setImageDrawable(image.asDrawable(context.resources))

                            // 核心修复：确保 View 已经历真正的测量绘制阶段再更新 Matrix
                            val resetAction: () -> Unit = { runCatching { imageView.resetZoom() } }

                            if (ViewCompat.isLaidOut(imageView) && !imageView.isLayoutRequested) {
                                imageView.post { resetAction() }
                            } else {
                                imageView.doOnLayout { resetAction() }
                            }
                        },
                        onError = { binding.pageProgress.visibility = View.GONE },
                    )
                    .build()

            holder.request = imageLoader.enqueue(request)
        }

        override fun onViewRecycled(holder: ViewHolder) {
            holder.request?.dispose()
            holder.request = null
            holder.binding.pageImage.setImageDrawable(null)
            super.onViewRecycled(holder)
        }

        override fun getItemCount() = list.size
    }

    companion object {
        const val TAG = "ImageViewerDialogFragment"
        private const val ARG_ITEMS = "arg_items"
        private const val ARG_INITIAL_POS = "arg_initial_pos"
        private const val ARG_ALBUM_UID = "arg_album_uid"
        private const val SHARE_DIR = "shared_images"
        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

        @Volatile var currentItems: List<ExtraMediaItem> = emptyList()

        fun newInstance(
            items: ArrayList<ExtraMediaItem>,
            initialPos: Int = 0,
            albumUid: String? = null,
        ): ImageViewerDialogFragment {
            currentItems = items
            return ImageViewerDialogFragment().apply {
                arguments =
                    Bundle().apply {
                        putInt(ARG_INITIAL_POS, initialPos)
                        if (albumUid != null) putString(ARG_ALBUM_UID, albumUid)
                    }
            }
        }
    }
}
