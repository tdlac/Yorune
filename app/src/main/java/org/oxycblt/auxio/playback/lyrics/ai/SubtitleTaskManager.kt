/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleTaskManager.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ai

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.lyrics.LyricDisplayMode
import org.oxycblt.auxio.playback.lyrics.LyricRepository
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.doujin.LocalDoujinStore
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.musikr.Song
import timber.log.Timber as L

enum class SubtitleTaskPhase {
    IDLE,
    RUNNING,
    SUCCESS,
    ERROR,
}

enum class SubtitleTaskKind {
    NONE,
    TINGWU,
    TRANSLATE,
    TINGWU_AND_TRANSLATE,
}

data class SubtitleTaskState(
    val phase: SubtitleTaskPhase = SubtitleTaskPhase.IDLE,
    val kind: SubtitleTaskKind = SubtitleTaskKind.NONE,
    val songUid: String? = null,
    val songTitle: String = "",
    val statusText: String = "",
    val badgeText: String? = null,
    val errorMessage: String? = null,
) {
    val isRunning: Boolean
        get() = phase == SubtitleTaskPhase.RUNNING

    fun isRunningFor(song: Song?): Boolean =
        isRunning && song != null && songUid == song.uid.toString()
}

/**
 * 单曲通义听悟与 AI 字幕翻译后台任务管理器。
 *
 * 使用应用级长生命周期协程运行，切歌或切后台不中断；任务完成后自动落盘至
 * [LocalSubtitleStore] 并刷新 [LyricRepository]，立即驱动播放页/全屏歌词/悬浮歌词更新。
 */
@Singleton
class SubtitleTaskManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val settings: SubtitleAiSettings,
    private val store: LocalSubtitleStore,
    private val lyricRepository: LyricRepository,
    private val tingwuClient: TingwuClient,
    private val translator: SubtitleTranslator,
    private val playbackManager: PlaybackStateManager,
    private val webDavSettings: WebDavSettings,
    private val cloud139Client: Cloud139Client,
    private val quarkClient: QuarkClient,
    private val smbClient: SmbClient,
    private val localDoujinStore: LocalDoujinStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(SubtitleTaskState())
    val state: StateFlow<SubtitleTaskState> = _state.asStateFlow()

    @Volatile private var activeJob: Job? = null

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private val tempDir: File
        get() = File(context.cacheDir, "subtitle_ai_tmp")

    fun cancelTask() {
        activeJob?.cancel()
        activeJob = null
        _state.value = SubtitleTaskState()
    }

    fun clearFinishedState() {
        if (!_state.value.isRunning) {
            _state.value = SubtitleTaskState()
        }
    }

    /** 启动单曲通义听悟语音识别（可选完成后自动衔接 AI 翻译）。 */
    fun startTingwu(song: Song, autoTranslate: Boolean = settings.tingwuAutoTranslate) {
        if (_state.value.isRunning) return
        val uid = song.uid.toString()
        val title = song.name.raw ?: "当前曲目"
        val kind =
            if (autoTranslate && settings.isTranslateConfigured) {
                SubtitleTaskKind.TINGWU_AND_TRANSLATE
            } else {
                SubtitleTaskKind.TINGWU
            }
        _state.value =
            SubtitleTaskState(
                phase = SubtitleTaskPhase.RUNNING,
                kind = kind,
                songUid = uid,
                songTitle = title,
                statusText = "正在准备音频…",
                badgeText = "听悟中…",
            )

        activeJob =
            scope.launch {
                var downloadedTemp: File? = null
                try {
                    val checkCancelled = { !isActive }
                    val (audioFile, isTemp, displayName, parentName) =
                        prepareLocalAudioFile(
                            song = song,
                            onStatus = { msg ->
                                updateRunning(uid, title, kind, msg, "下载中…")
                            },
                            checkCancelled = checkCancelled,
                        )
                    if (isTemp) downloadedTemp = audioFile

                    val srt =
                        tingwuClient.transcribeToSrt(
                            audioFile = audioFile,
                            displayName = displayName,
                            parentFolderName = parentName,
                            tempDir = tempDir,
                            lang = settings.tingwuSourceLang,
                            durationHintSec = song.durationMs / 1000.0,
                            onStatus = { msg ->
                                updateRunning(uid, title, kind, msg, "听悟中…")
                            },
                            checkCancelled = checkCancelled,
                        )

                    store.saveSource(
                        song = song,
                        ext = "srt",
                        content = srt,
                        sourceKind = LocalSubtitleStore.SOURCE_KIND_TINGWU,
                        sourceLang = settings.tingwuSourceLang,
                    )
                    reloadIfCurrent(song)

                    if (kind == SubtitleTaskKind.TINGWU_AND_TRANSLATE) {
                        updateRunning(uid, title, kind, "听悟完成，正在启动 AI 翻译…", "翻译中…")
                        runTranslationInternal(song, uid, title, kind, checkCancelled)
                        _state.value =
                            SubtitleTaskState(
                                phase = SubtitleTaskPhase.SUCCESS,
                                kind = kind,
                                songUid = uid,
                                songTitle = title,
                                statusText = "听悟识别与中文翻译已完成",
                            )
                    } else {
                        _state.value =
                            SubtitleTaskState(
                                phase = SubtitleTaskPhase.SUCCESS,
                                kind = kind,
                                songUid = uid,
                                songTitle = title,
                                statusText = "通义听悟字幕已生成并保存至 App",
                            )
                    }
                } catch (_: CancellationException) {
                    _state.value = SubtitleTaskState()
                } catch (e: Throwable) {
                    L.w(e, "Tingwu task failed for $title")
                    _state.value =
                        SubtitleTaskState(
                            phase = SubtitleTaskPhase.ERROR,
                            kind = kind,
                            songUid = uid,
                            songTitle = title,
                            statusText = "任务失败",
                            errorMessage = e.message ?: e.javaClass.simpleName,
                        )
                } finally {
                    downloadedTemp?.delete()
                    if (activeJob === coroutineContext[Job]) {
                        activeJob = null
                    }
                }
            }
    }

    /** 启动单曲 AI 字幕翻译（云端字幕自动落盘到 App 私有库，本地字幕直接读取原文）。 */
    fun startTranslate(song: Song) {
        if (_state.value.isRunning) return
        val uid = song.uid.toString()
        val title = song.name.raw ?: "当前曲目"
        val kind = SubtitleTaskKind.TRANSLATE
        _state.value =
            SubtitleTaskState(
                phase = SubtitleTaskPhase.RUNNING,
                kind = kind,
                songUid = uid,
                songTitle = title,
                statusText = "正在读取原字幕…",
                badgeText = "翻译中…",
            )

        activeJob =
            scope.launch {
                try {
                    val checkCancelled = { !isActive }
                    runTranslationInternal(song, uid, title, kind, checkCancelled)
                    _state.value =
                        SubtitleTaskState(
                            phase = SubtitleTaskPhase.SUCCESS,
                            kind = kind,
                            songUid = uid,
                            songTitle = title,
                            statusText = "中文翻译已完成并保存至 App",
                        )
                } catch (_: CancellationException) {
                    _state.value = SubtitleTaskState()
                } catch (e: Throwable) {
                    L.w(e, "Translate task failed for $title")
                    _state.value =
                        SubtitleTaskState(
                            phase = SubtitleTaskPhase.ERROR,
                            kind = kind,
                            songUid = uid,
                            songTitle = title,
                            statusText = "翻译失败",
                            errorMessage = e.message ?: e.javaClass.simpleName,
                        )
                } finally {
                    if (activeJob === coroutineContext[Job]) {
                        activeJob = null
                    }
                }
            }
    }

    private suspend fun runTranslationInternal(
        song: Song,
        uid: String,
        title: String,
        kind: SubtitleTaskKind,
        checkCancelled: () -> Boolean,
    ) {
        val sourceTrack =
            lyricRepository.prepareSourceTrackForTranslation(song)
                ?: throw TranslateFatalException("未找到可翻译的字幕，请先使用通义听悟生成字幕")

        val workContext = buildDoujinWorkContext(song)
        val translatedSrt =
            translator.translateToSrt(
                source = sourceTrack.lyric,
                workContext = workContext,
                onProgress = { done, total, status ->
                    val pct = if (total > 0) (done * 100 / total).coerceIn(0, 99) else 0
                    updateRunning(uid, title, kind, status, "翻译 $pct%")
                },
                checkCancelled = checkCancelled,
            )

        store.saveTranslation(song, translatedSrt, settings.translateModel)
        reloadIfCurrent(song, switchToBilingual = true)
    }

    private suspend fun reloadIfCurrent(song: Song, switchToBilingual: Boolean = false) {
        val current = playbackManager.currentSong
        val isCurrent = current != null && current.uid == song.uid
        lyricRepository.reloadSong(song, updateCurrent = isCurrent)
        if (isCurrent && switchToBilingual) {
            if (lyricRepository.displayMode.value == LyricDisplayMode.ORIGINAL_ONLY) {
                lyricRepository.setDisplayMode(LyricDisplayMode.BILINGUAL)
            }
        }
    }

    private fun updateRunning(
        uid: String,
        title: String,
        kind: SubtitleTaskKind,
        statusText: String,
        badgeText: String,
    ) {
        _state.value =
            SubtitleTaskState(
                phase = SubtitleTaskPhase.RUNNING,
                kind = kind,
                songUid = uid,
                songTitle = title,
                statusText = statusText,
                badgeText = badgeText,
            )
    }

    /** 从本地 DLsite 元数据中提取作品名、社团、声优、角色设定与简介，提升乙女抓马翻译准确率。 */
    private fun buildDoujinWorkContext(song: Song): String? {
        val album = song.album
        val meta = runCatching { localDoujinStore.lookup(album) }.getOrNull() ?: return null
        val parts = ArrayList<String>()
        meta.title.takeIf { it.isNotBlank() }?.let { parts.add("作品名：$it") }
        meta.effectiveCircle.takeIf { it.isNotBlank() }?.let {
            parts.add("社团：$it")
        }
        if (meta.cv.isNotEmpty()) {
            parts.add("声优：${meta.cv.joinToString("、")}")
        }
        if (meta.characters.isNotEmpty()) {
            val charDesc =
                meta.characters.take(6).joinToString("；") { ch ->
                    listOf(ch.name, ch.description.take(60))
                        .filter { it.isNotBlank() }
                        .joinToString("：")
                }
            if (charDesc.isNotBlank()) parts.add("角色：$charDesc")
        }
        meta.intro.takeIf { it.isNotBlank() }?.let {
            parts.add("简介：${it.replace('\n', ' ').take(360)}")
        }
        return if (parts.isEmpty()) null else parts.joinToString("\n")
    }

    private data class PreparedAudio(
        val file: File,
        val isTemp: Boolean,
        val displayName: String,
        val parentName: String,
    )

    private suspend fun prepareLocalAudioFile(
        song: Song,
        onStatus: (String) -> Unit,
        checkCancelled: () -> Boolean,
    ): PreparedAudio {
        val uri = song.uri
        val uriStr = uri.toString()

        // 1) 本地 file://
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.isFile && f.canRead()) {
                return PreparedAudio(
                    file = f,
                    isTemp = false,
                    displayName = f.name,
                    parentName = f.parentFile?.name.orEmpty(),
                )
            }
        }

        if (!tempDir.exists()) tempDir.mkdirs()

        // 1.5) 压缩包内虚拟音频（yorune-zip://）—— 仅按需提取当前这一首单曲供通义听悟/AI翻译
        if (org.oxycblt.auxio.webdav.zip.ZipUrl.isZipUrl(uriStr)) {
            val archiveUrl =
                org.oxycblt.auxio.webdav.zip.ZipUrl.extractArchiveUrl(uriStr)
                    ?: throw IOException("无法解析 ZIP 归档地址")
            val entryPath =
                org.oxycblt.auxio.webdav.zip.ZipUrl.extractEntryPath(uriStr)
                    ?: throw IOException("无法解析 ZIP 内音频路径")
            val reader =
                org.oxycblt.auxio.webdav.zip.RemoteZipReader.instance
                    ?: throw IOException("ZIP 读取器尚未初始化")
            onStatus("正在从压缩包提取当前单曲…")
            val index = reader.loadIndex(archiveUrl)
            val entry = index.findEntry(entryPath) ?: throw IOException("压缩包中未找到该音轨")
            val cached =
                reader.getOrExtractCachedFile(
                    archiveUrl = archiveUrl,
                    entry = entry,
                    checkCancelled = checkCancelled,
                )
            return PreparedAudio(
                file = cached,
                isTemp = false,
                displayName = entry.fileName,
                parentName = song.album.name.resolve(context),
            )
        }

        // 2) 本地 content:// (MediaStore / SAF)
        if (uri.scheme == "content") {
            val ext = inferAudioExtension(song.name.raw, uriStr)
            val tmp = File(tempDir, "local_${System.currentTimeMillis()}.$ext")
            onStatus("正在读取本地音频…")
            context.contentResolver.openInputStream(uri)?.use { inp ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (checkCancelled()) {
                            tmp.delete()
                            throw CancellationException("用户已取消")
                        }
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            } ?: throw IOException("无法读取本地音频文件")
            return PreparedAudio(
                file = tmp,
                isTemp = true,
                displayName = song.name.raw ?: tmp.name,
                parentName = song.album.name.resolve(context),
            )
        }

        // 3) 中国移动云盘直连
        if (Cloud139Url.isCloud139Url(uriStr)) {
            val fileId =
                Cloud139Url.extractFileId(uriStr)
                    ?: throw IOException("无法解析移动云盘文件 ID")
            val rel = Cloud139Url.extractRelativePath(uriStr)
            val fileName = rel.substringAfterLast('/').ifBlank { song.name.raw ?: "audio.mp3" }
            val parent = rel.substringBeforeLast('/', "").substringAfterLast('/')
            onStatus("正在获取移动云盘音频下载链接…")
            val url = cloud139Client.getDownloadUrl(fileId)
            val tmp = downloadHttpToTemp(url, emptyMap(), fileName, onStatus, checkCancelled)
            return PreparedAudio(tmp, true, fileName, parent)
        }

        // 4) 夸克网盘直连
        if (QuarkUrl.isQuarkUrl(uriStr)) {
            val fid =
                QuarkUrl.extractFileId(uriStr)
                    ?: throw IOException("无法解析夸克网盘文件 ID")
            val rel = QuarkUrl.extractRelativePath(uriStr)
            val fileName = rel.substringAfterLast('/').ifBlank { song.name.raw ?: "audio.mp3" }
            val parent = rel.substringBeforeLast('/', "").substringAfterLast('/')
            onStatus("正在获取夸克网盘音频下载链接…")
            val url = quarkClient.getDownloadUrl(fid)
            val headers = quarkClient.buildDownloadHeaders()
            val tmp = downloadHttpToTemp(url, headers, fileName, onStatus, checkCancelled)
            return PreparedAudio(tmp, true, fileName, parent)
        }

        // 5) 局域网 SMB / NAS
        if (SmbUrl.isSmbUrl(uriStr)) {
            val share = SmbUrl.extractShare(uriStr) ?: throw IOException("无法解析 SMB 共享名")
            val rel = SmbUrl.extractRelativePath(uriStr)
            val fileName = rel.substringAfterLast('/').ifBlank { song.name.raw ?: "audio.mp3" }
            val parent = rel.substringBeforeLast('/', "").substringAfterLast('/')
            val ext = inferAudioExtension(fileName, uriStr)
            val tmp = File(tempDir, "smb_${System.currentTimeMillis()}.$ext")
            onStatus("正在从 SMB 下载音频…")
            val opened = smbClient.openSeekableStream(share, rel, 0L, -1L)
            try {
                val total = opened.contentLength.coerceAtLeast(1L)
                var copied = 0L
                var lastPct = -1
                val buf = ByteArray(64 * 1024)
                FileOutputStream(tmp).use { out ->
                    while (true) {
                        if (checkCancelled()) {
                            tmp.delete()
                            throw CancellationException("用户已取消")
                        }
                        val n = opened.stream.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        copied += n
                        val pct = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct && pct - lastPct >= 3) {
                            lastPct = pct
                            onStatus("正在从 SMB 下载音频：$pct%")
                        }
                    }
                }
            } finally {
                runCatching { opened.closeable.close() }
            }
            return PreparedAudio(tmp, true, fileName, parent)
        }

        // 6) WebDAV / HTTP（严格校验同源后才附带 WebDAV Basic 凭据，防止凭据越界外发）
        if (uriStr.startsWith("http://", ignoreCase = true) ||
            uriStr.startsWith("https://", ignoreCase = true)
        ) {
            val targetUrl =
                uriStr.toHttpUrlOrNull() ?: throw IOException("无效的音频下载地址：$uriStr")
            val headers = HashMap<String, String>()
            val configuredServer = webDavSettings.serverUrl.trim().toHttpUrlOrNull()
            val sameWebDavOrigin =
                configuredServer != null &&
                    configuredServer.scheme.equals(targetUrl.scheme, ignoreCase = true) &&
                    configuredServer.host.equals(targetUrl.host, ignoreCase = true) &&
                    configuredServer.port == targetUrl.port
            if (sameWebDavOrigin) {
                val u = webDavSettings.username
                val p = webDavSettings.password
                if (u.isNotBlank() || p.isNotBlank()) {
                    headers["Authorization"] = Credentials.basic(u, p)
                }
            }
            val fileName =
                uriStr.substringBefore('?').substringAfterLast('/').ifBlank {
                    song.name.raw ?: "audio.mp3"
                }
            val parent = song.album.name.resolve(context)
            val tmp = downloadHttpToTemp(uriStr, headers, fileName, onStatus, checkCancelled)
            return PreparedAudio(tmp, true, fileName, parent)
        }

        throw IOException("暂不支持该音频来源：$uriStr")
    }

    private fun downloadHttpToTemp(
        url: String,
        headers: Map<String, String>,
        fileName: String,
        onStatus: (String) -> Unit,
        checkCancelled: () -> Boolean,
    ): File {
        val ext = inferAudioExtension(fileName, url)
        val tmp = File(tempDir, "dl_${System.currentTimeMillis()}.$ext")
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) reqBuilder.header(k, v)
        downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("下载云端音频失败（HTTP ${resp.code}）")
            }
            val body = resp.body ?: throw IOException("下载响应为空")
            val total = body.contentLength()
            var readTotal = 0L
            var lastPct = -1
            val buf = ByteArray(64 * 1024)
            body.byteStream().use { inp ->
                FileOutputStream(tmp).use { out ->
                    while (true) {
                        if (checkCancelled()) {
                            tmp.delete()
                            throw CancellationException("用户已取消")
                        }
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readTotal += n
                        if (total > 0L) {
                            val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct && (pct - lastPct >= 3 || pct == 100)) {
                                lastPct = pct
                                onStatus("正在下载云端音频：$pct%")
                            }
                        } else {
                            val mb = readTotal / (1024 * 1024)
                            onStatus("正在下载云端音频：${mb}MB")
                        }
                    }
                }
            }
        }
        return tmp
    }

    private fun inferAudioExtension(fileName: String?, fallbackUrl: String): String {
        val candidates = listOfNotNull(fileName, fallbackUrl.substringBefore('?').substringAfterLast('/'))
        for (c in candidates) {
            val dot = c.lastIndexOf('.')
            if (dot > 0 && dot < c.length - 1) {
                val ext = c.substring(dot + 1).lowercase()
                if (ext.length in 2..5 && ext.all { it.isLetterOrDigit() }) {
                    return ext
                }
            }
        }
        return "mp3"
    }
}
