/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinMetaLoader.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav.doujin

import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.oxycblt.auxio.detail.extra.AlbumExtraMediaResolver
import java.util.concurrent.ConcurrentHashMap
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139PersonalNewWriter
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavLibrary
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Album
import timber.log.Timber as L

/**
 * One-shot rollout switch: re-fetch every album's `dlsite.json` on startup, including the ones
 * whose cached record this build can still draw. Flip back to false once the pass has run, or the
 * whole library is requested again on every launch.
 *
 * A PC pass that changes what a sidecar *says* no longer needs this: it bumps
 * `dlsite_meta.SERIES_WORKS_VINTAGE` (or the equivalent stamp written into the file), the phone
 * compares it in `isOutdatedDoujinCacheLine`, and only the albums whose copy is older are
 * re-fetched — once, and again only while the share still serves the old copy. This flag remains
 * for the case with no such signal at all: rewriting the cache format itself, or re-reading every
 * file on demand.
 *
 * Off: the PC-side 人物 re-extract and the 2026-11-11 series-roster rewrite have both run and their
 * output is on the share, so every sidecar the phone can already draw has been re-read once.
 * Turning this back on costs 600+ requests and a full 42.8MB cache rewrite on every cold start.
 */
private const val FORCE_FULL_DOUJIN_REFILL = false

/**
 * Fetches the `dlsite.json` the PC batch job leaves in every work directory, and writes the phone's
 * own RJ fetch back to that same file ([writeBack]) so both sides keep one copy. The URL is derived
 * from any track of the album — see [metadataRootUrl] for which directory level actually holds it —
 * so the scanner does not need to record it.
 *
 * A directory that has no such file is remembered for the rest of the process, otherwise every
 * album without metadata would be requested again on each launch.
 */
@Singleton
class DoujinMetaLoader
@Inject
constructor(
    private val webDavSettings: WebDavSettings,
    private val localDoujinStore: LocalDoujinStore,
    private val pendingPaid: PendingPaidStore,
    private val manualOverrides: ManualOverrideStore,
    private val cloud139Client: Cloud139Client,
    private val cloud139PersonalNewWriter: Cloud139PersonalNewWriter,
    private val smbClient: SmbClient,
    private val quarkClient: QuarkClient,
) {
    internal constructor(
        webDavSettings: WebDavSettings,
        localDoujinStore: LocalDoujinStore,
        pendingPaid: PendingPaidStore,
        manualOverrides: ManualOverrideStore,
        cloud139Client: Cloud139Client,
        cloud139PersonalNewWriter: Cloud139PersonalNewWriter,
    ) : this(
        webDavSettings = webDavSettings,
        localDoujinStore = localDoujinStore,
        pendingPaid = pendingPaid,
        manualOverrides = manualOverrides,
        cloud139Client = cloud139Client,
        cloud139PersonalNewWriter = cloud139PersonalNewWriter,
        smbClient = SmbClient(webDavSettings, registerAsGlobal = false),
        quarkClient = QuarkClient(webDavSettings, registerAsGlobal = false),
    )
    /** 仅在移动云盘直连模式下决定 dlsite.json 写入去向；AList/WebDAV 模式不使用此枚举。 */
    enum class Cloud139WriteTarget {
        PERSONAL_NEW,
        LOCAL_ONLY,
    }

    private val cloud139DirIdCache = ConcurrentHashMap<String, String>()

    fun isCloud139Album(album: Album?): Boolean {
        if (album !is WebDavAlbum) {
            return false
        }
        val firstUri = album.songs.firstOrNull()?.uri?.toString() ?: return false
        return Cloud139Url.isCloud139Url(firstUri)
    }

    fun hasCloud139WriteCredential(): Boolean = webDavSettings.hasCloud139WriteCredential

    fun saveCloud139WriteCredential(raw: String): Boolean {
        val normalized = Cloud139PersonalNewWriter.normalizeAuthorizationCookie(raw) ?: return false
        webDavSettings.saveCloud139WriteCredential(normalized)
        return true
    }
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    private val mutex = Mutex()
    private val missingRoots = mutableSetOf<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var filling: Job? = null
    private var flushing: Job? = null

    /** 补写时要知道现在曲库里有哪些专辑；由仓库挂上，拿不到就跳过这一轮。 */
    @Volatile internal var albumSource: (() -> Collection<Album>)? = null

    /** 金额写进云盘成功后由仓库落曲库缓存；没有这个钩子，重启后界面又回到「按原价估算」。 */
    @Volatile internal var onPaidSaved: (() -> Unit)? = null

    // 共用一个抓取器：DLsite 的限速间隔记在客户端里，每次新建一个就等于把间隔绕过去了。
    private val fetcher = DlsiteFetcher()

    /** The album directory that should contain `dlsite.json`, or null for non-http media. */
    fun albumRootUrl(album: Album?): String? {
        val songUri = album?.songs?.firstOrNull()?.uri ?: return null
        val scheme = songUri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return null
        }
        val parent = songUri.toString().substringBeforeLast('/').trimEnd('/')
        val lastSegment = parent.substringAfterLast('/')
        return if (AlbumExtraMediaResolver.isDiscSubDir(lastSegment)) {
            parent.substringBeforeLast('/').trimEnd('/')
        } else {
            parent
        }
    }

    /**
     * `dlsite.json` 该住在哪一层目录。曲目常常躺在作品目录下面的「正篇」「特典」里，而 PC 把文件写在
     * 带作品号的那一层：只按曲目目录找，手机写进去的文件下次启动就读不回来（读的是另一层）。 给了 [code] 就找名字里带这个号的那层，没给就找最近的一个带号祖先，都没有才退回曲目目录。
     */
    fun metadataRootUrl(album: Album?, code: String = ""): String? {
        val root = albumRootUrl(album) ?: return null
        val schemeEnd = root.indexOf("://")
        if (schemeEnd < 0) {
            return root
        }
        // 回溯到 WebDAV 挂载点为止，别把主机名当目录名去匹配作品号；
        // Cloud139 虚拟地址形如 https://cmcloud139.internal/f/<fileId>/<relDir>，不能回溯进 <fileId> 或 /f。
        val hostSlash = root.indexOf('/', schemeEnd + 3)
        if (hostSlash < 0) {
            return root
        }
        val pathBegin =
            if (Cloud139Url.isCloud139Url(root) || SmbUrl.isSmbUrl(root)) {
                val afterKind = root.indexOf('/', hostSlash + 1)
                val afterFileId = if (afterKind >= 0) root.indexOf('/', afterKind + 1) else -1
                if (afterFileId < 0) return root else afterFileId
            } else {
                hostSlash
            }
        val wanted = code.trim().uppercase()
        var dir = root
        var otherCode: String? = null
        while (true) {
            val found = RjCodeExtractor.extractFromText(dir.substringAfterLast('/'))
            if (found != null) {
                if (wanted.isEmpty() || found == wanted) {
                    return dir
                }
                if (otherCode == null) {
                    otherCode = dir
                }
            }
            val cut = dir.lastIndexOf('/')
            if (cut <= pathBegin) {
                break
            }
            dir = dir.substring(0, cut)
        }
        return otherCode ?: root
    }

    private sealed interface RemoteFetchResult {
        data class Found(val meta: DoujinMeta, val rawText: String) : RemoteFetchResult

        data object NotFound : RemoteFetchResult

        data object Unavailable : RemoteFetchResult
    }

    suspend fun clearMissingRoots() {
        mutex.withLock { missingRoots.clear() }
    }

    /**
     * GET and parse one album's `dlsite.json`. Returns null when the file is absent, unreachable or
     * not a record. Only a definite 404 or an unparsable body marks the directory as missing, so a
     * transport error does not blacklist the album for the whole session.
     */
    suspend fun fetch(album: Album?): DoujinMeta? =
        (fetchInternal(album, directUrl = null, preferRemote = false) as? RemoteFetchResult.Found)
            ?.meta

    private suspend fun fetchInternal(
        album: Album?,
        directUrl: String?,
        preferRemote: Boolean,
    ): RemoteFetchResult {
        if (album != null && !preferRemote) {
            localDoujinStore.lookup(album)?.let {
                return RemoteFetchResult.Found(it, localDoujinStore.rawOf(album).orEmpty())
            }
        }
        val remote =
            if (!directUrl.isNullOrBlank()) {
                fetchFile(
                    directUrl,
                    rootToBlacklist = directUrl.substringBeforeLast('/').trimEnd('/'),
                    allowDirectCloud139FileId = true,
                )
            } else {
                val root = albumRootUrl(album) ?: return RemoteFetchResult.NotFound
                when (val first = fetchAtResult(root)) {
                    is RemoteFetchResult.Found -> first
                    RemoteFetchResult.Unavailable -> return RemoteFetchResult.Unavailable
                    RemoteFetchResult.NotFound -> {
                        val alt = metadataRootUrl(album)
                        if (alt != null && alt != root) fetchAtResult(alt) else RemoteFetchResult.NotFound
                    }
                }
            }
        if (remote is RemoteFetchResult.Found && album != null && preferRemote) {
            val merged = mergeRemoteWithLocalPaid(album, remote.rawText)
            if (merged != null) {
                return RemoteFetchResult.Found(merged, remote.rawText)
            }
        }
        return remote
    }

    private fun mergeRemoteWithLocalPaid(album: Album, remoteRawText: String): DoujinMeta? {
        val localRaw = localDoujinStore.rawOf(album) ?: return null
        val localMap = runCatching { NdJson.parseTyped(localRaw) }.getOrNull() as? Map<*, *> ?: return null
        val remoteMap =
            (runCatching { NdJson.parseTyped(remoteRawText) }.getOrNull() as? Map<*, *>)
                ?.entries
                ?.associate { it.key.toString() to it.value }
                ?.toMutableMap()
                ?: return null
        val manual =
            (localMap["manual_fields"] as? List<*>).orEmpty().map { it.toString() }.toMutableSet()
        if (manual.isEmpty() && localMap["paid_jpy"] == null && localMap["purchase_date"] == null) {
            return null
        }
        localMap["paid_jpy"]?.let {
            remoteMap["paid_jpy"] = it
            manual.add("paid_jpy")
        }
        localMap["purchase_date"]?.let {
            remoteMap["purchase_date"] = it
            manual.add("purchase_date")
        }
        if (manual.isNotEmpty()) {
            val existingManual =
                (remoteMap["manual_fields"] as? List<*>).orEmpty().map { it.toString() }
            remoteMap["manual_fields"] = (existingManual + manual).distinct()
        }
        remoteMap.remove("raw_api")
        remoteMap.remove("circle_works")
        val merged = localDoujinStore.put(album, DlsiteRecord.encode(remoteMap))
        // 云盘底稿带新字段（editionIds/seriesWorks 等）合并进本地索引后，系列签名可能没变，
        // 必须显式让 SeriesIndex 重算，否则要重启 App 才看得到新的系列关联。
        SeriesResolver.invalidateCache()
        return merged
    }

    private suspend fun fetchAtResult(root: String): RemoteFetchResult {
        if (mutex.withLock { root in missingRoots }) {
            return RemoteFetchResult.NotFound
        }
        return fetchFile("$root/$FILE_NAME", rootToBlacklist = root, allowDirectCloud139FileId = false)
    }

    private suspend fun fetchFile(
        fileUrl: String,
        rootToBlacklist: String?,
        allowDirectCloud139FileId: Boolean = false,
    ): RemoteFetchResult {
        val (status, body) =
            readText(fileUrl, allowDirectCloud139FileId = allowDirectCloud139FileId)
                ?: return RemoteFetchResult.Unavailable
        if (status == 404) {
            if (rootToBlacklist != null) {
                mutex.withLock { missingRoots.add(rootToBlacklist) }
            }
            return RemoteFetchResult.NotFound
        }
        if (status !in 200..299 || body.isNullOrBlank()) {
            return RemoteFetchResult.Unavailable
        }
        val meta = parseDoujinJson(body)
        if (meta == null) {
            if (rootToBlacklist != null) {
                mutex.withLock { missingRoots.add(rootToBlacklist) }
            }
            return RemoteFetchResult.NotFound
        }
        return RemoteFetchResult.Found(meta, body)
    }

    /**
     * 按 [code] 抓 DLsite，把结果写回云盘那一份 `dlsite.json`，并当场挂到专辑上。合并走 PC 的留旧
     * 规则：购买信息、手填项、人物识别产物一律沿用旧文件，手机只补它抓得到的字段。 [log] 收的是给用户看的进度话：查不到、读不出旧文件、写不进去都要说清原因，不能静默失败。
     */
    suspend fun writeBack(
        album: Album,
        code: String,
        log: (String) -> Unit = {},
        onCoverReady: (coverUrl: String) -> Unit = {},
        cloud139WriteTarget: Cloud139WriteTarget = Cloud139WriteTarget.PERSONAL_NEW,
    ): DoujinMeta? {
        val wanted = code.trim().uppercase()
        if (wanted.isEmpty()) {
            log("先填一个作品号")
            return null
        }
        if (
            album !is WebDavAlbum ||
                cloud139WriteTarget == Cloud139WriteTarget.LOCAL_ONLY
        ) {
            val localMeta = writeBackLocal(album, wanted, log)
            if (localMeta != null && album is WebDavAlbum) {
                album.doujinMeta = localMeta
                onPaidSaved?.invoke()
                // 抓取 DLsite 资料后，默认应用 DLsite 原网页官方封面（特典内图片作为可选项保留在画册中）
                if (localMeta.coverUrl.isNotBlank()) {
                    log("已自动应用 DLsite 作品封面")
                    onCoverReady(localMeta.coverUrl)
                }
            }
            return localMeta
        }
        val dir = metadataRootUrl(album, wanted)
        if (dir == null) {
            log("这张专辑不在云盘上，没有可写的目录")
            return null
        }
        val dirName = decodeSegment(dir.substringAfterLast('/'))
        val url = "$dir/$FILE_NAME"
        val read = readText(url)
        if (read == null) {
            log("云盘连不上，先不写")
            return null
        }
        val (status, oldText) = read
        val old: Map<String, Any?>? =
            when {
                status == 404 -> null
                status !in 200..299 -> {
                    log("现有 dlsite.json 读失败（HTTP $status），先不写")
                    return null
                }
                oldText.isNullOrBlank() -> null
                else -> {
                    val parsed =
                        runCatching { NdJson.parseTyped(oldText) }.getOrNull() as? Map<*, *>
                    if (parsed == null) {
                        log("现有 dlsite.json 读不出来，先不动它，免得覆盖 PC 写的内容")
                        return null
                    }
                    @Suppress("UNCHECKED_CAST")
                    parsed as Map<String, Any?>
                }
            }
        log("正在查 $wanted …")
        val fresh =
            try {
                fetcher.fetch(wanted, dirName, log)
            } catch (e: DlsiteFetchException) {
                L.w(e, "DLsite 网络请求全部失败: $wanted")
                log("无法连接 DLsite（请检查网络或代理设置）")
                return null
            }
        if (fresh == null) {
            log("DLsite 三个分区都查不到 $wanted")
            return null
        }
        val merged = DlsiteRecord.mergeKeepOld(old, fresh, dirName)
        val text = DlsiteRecord.encode(merged)
        when (putText(url, text)) {
            WriteOutcome.OK -> Unit
            WriteOutcome.UNREACHABLE -> {
                log("云盘连不上，抓到的资料没写回去")
                return null
            }
            WriteOutcome.AUTH_EXPIRED -> {
                log("同步盘写入凭据已过期，请重新登录或改存本地")
                return null
            }
            WriteOutcome.REJECTED -> {
                log("抓到了，但写回云盘失败")
                return null
            }
        }
        // 这一层刚才可能因为「没有文件」被记进黑名单，现在文件有了，本进程内也得让它重新可读。
        mutex.withLock {
            missingRoots.remove(dir)
            albumRootUrl(album)?.let { missingRoots.remove(it) }
        }
        val meta = parseDoujinJson(text)
        album.doujinMeta = meta
        album.doujinStamp = null
        SeriesResolver.invalidateCache()
        log("已写回 $dirName/$FILE_NAME")
        writeCover(dir, merged, log)?.let { onCoverReady(it) }
        return meta
    }

    /**
     * 本地专辑的写回：没有可写的共享目录（MediaStore 模式连目录权限都没有），记录进 App 私有索引（见
     * [LocalDoujinStore]）。合并规则与云端逐字一致——旧记录优先，手机只补 自己抓得到的那几个字段——所以 PC 端写过的购买信息、手填项不会因为手机补抓而丢失。
     */
    private suspend fun writeBackLocal(
        album: Album,
        wanted: String,
        log: (String) -> Unit,
    ): DoujinMeta? {
        if (localDoujinStore.folderKey(album) == null) {
            log("找不到这张专辑的目录，记录存不下来")
            return null
        }
        val dirName =
            if (album is WebDavAlbum) {
                val firstUri = album.songs.firstOrNull()?.uri?.toString().orEmpty()
                val rootZipUrl =
                    if (ZipUrl.isZipUrl(firstUri)) ZipUrl.extractRootArchiveUrl(firstUri) else null
                val rawSegment =
                    rootZipUrl?.substringAfterLast('/')
                        ?: metadataRootUrl(album, wanted)?.substringAfterLast('/')
                rawSegment?.let(::decodeSegment).orEmpty()
            } else {
                album.songs.firstOrNull()?.path?.directory?.name.orEmpty()
            }
        val old =
            localDoujinStore.rawOf(album)?.let { text ->
                when (val parsed = runCatching { NdJson.parseTyped(text) }.getOrNull()) {
                    is Map<*, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        parsed as Map<String, Any?>
                    }
                    else -> null
                }
            }
        log("正在查 $wanted …")
        val fresh =
            try {
                fetcher.fetch(wanted, dirName, log)
            } catch (e: DlsiteFetchException) {
                L.w(e, "DLsite 网络请求全部失败: $wanted")
                log("无法连接 DLsite（请检查网络或代理设置）")
                return null
            }
        if (fresh == null) {
            log("DLsite 三个分区都查不到 $wanted")
            return null
        }
        val merged = DlsiteRecord.mergeKeepOld(old, fresh, dirName).toMutableMap()
        // 本地持久化仅保留展示所需字段，剔除 PC 专用大块冗余数据以保持索引轻量
        merged.remove("raw_api")
        merged.remove("circle_works")
        val meta = localDoujinStore.put(album, DlsiteRecord.encode(merged))
        if (meta == null) {
            log("抓到了，但本地记录写不进去")
            return null
        }
        log("已保存到本地资料库")
        SeriesResolver.invalidateCache()
        return meta
    }

    /** 实付金额录入的结果。分开报是因为「云盘没开」和「云盘拒绝写入」对用户是两件事。 */
    sealed interface PaidUpdate {
        data class Saved(val meta: DoujinMeta) : PaidUpdate

        /** 云盘没响应（服务没在跑、断网、域名解析失败）：记录一个字都没动，恢复后直接重试即可。 */
        data object Unreachable : PaidUpdate

        /** 云盘有响应但写不进去（鉴权失败、只读、服务端报错）。 */
        data object Rejected : PaidUpdate

        /** 云盘没响应，金额已存在手机上，等它恢复后自动补写。 */
        data object Queued : PaidUpdate
    }

    /** 旧记录读回来的三种结局。读不到不能当「没有旧记录」，否则一写就把整份记录换成残本。 */
    private sealed interface RecordRead {
        data class Found(val record: Map<String, Any?>) : RecordRead

        /** 目录里确实没有 dlsite.json，可以从空记录起步。 */
        data object Missing : RecordRead

        /** 这次没读到：连不上、鉴权失败、服务端 5xx、内容坏。 */
        data object Unavailable : RecordRead
    }

    /**
     * 手动录入实付金额与购入日期。手改只落 [ManualOverrideStore]（本地立即生效），
     * 云盘母本由后台尽力回写，失败入队、绝不阻断本次保存。
     *
     * @param paidJpy 实付金额；null 或非正数表示清除这条记录（回到按原价估算）。
     * @param purchaseDate 购入日期（`yyyy-MM-dd`）；null 或空白表示清除（含清除实付时一并清掉）。
     */
    suspend fun updatePaid(album: Album, paidJpy: Int?, purchaseDate: String? = null): PaidUpdate =
        writeManualOverride(
            album,
            paidJpy = paidJpy?.takeIf { it > 0 },
            purchaseDate = purchaseDate?.trim().orEmpty(),
            // 金额与日期成对提交，两者都要标记覆盖——日期传空代表用户主动清空，不能漏标，
            // 否则 Overlay 不会盖掉底稿里的旧日期，云盘同步后旧值复活。
            fields = setOf(ManualOverrideStore.FIELD_PAID, ManualOverrideStore.FIELD_DATE),
        )

    /**
     * 更新或清除人工指定的所属系列（`series_override`）。与金额一样落 Overlay 后后台回写。
     *
     * @param seriesOverride 非空字符串表示手动指定系列名；null 或空白表示清除手动覆盖。
     */
    suspend fun updateSeriesOverride(album: Album, seriesOverride: String?): PaidUpdate =
        writeManualOverride(
            album,
            seriesOverride = seriesOverride?.trim().orEmpty(),
            fields = setOf(ManualOverrideStore.FIELD_SERIES),
        )

    /**
     * 写手改 Overlay 的唯一入口。三个参数都是"本次要设的值"（可为空表示清空），[fields] 指明
     * 本次改了哪几个字段——未改的字段沿用既有 Overlay，不被清掉。
     *
     * 本地 Overlay 一定先落盘并刷新内存，UI 立刻看到结果；云盘回写是后台尽力而为：
     * - 本地专辑 / 只读源（139 无写凭据、夸克）：只留本地 Overlay + 备份，不尝试回写。
     * - 可写 WebDAV：后台读云盘最新底稿 → 合并三字段 → 原地 PUT；失败入 [PendingPaidStore] 待补写。
     */
    private fun writeManualOverride(
        album: Album,
        paidJpy: Int? = null,
        purchaseDate: String = "",
        seriesOverride: String = "",
        fields: Set<String>,
    ): PaidUpdate {
        val folder = localDoujinStore.folderKey(album) ?: PendingPaidStore.folderOf(album)
        if (folder.isNullOrBlank()) {
            return PaidUpdate.Rejected
        }
        val productId =
            (album as? WebDavAlbum)?.doujinMeta?.productId.orEmpty().ifBlank {
                (PendingPaidStore.folderOf(album) ?: folder)
                    .let { RjCodeExtractor.extractFromText(it) }
                    .orEmpty()
            }
        val prev = manualOverrides.find(folder, productId)
        val mergedPaid = if (ManualOverrideStore.FIELD_PAID in fields) paidJpy else prev?.paidJpy
        val mergedDate =
            if (ManualOverrideStore.FIELD_DATE in fields) purchaseDate else prev?.purchaseDate.orEmpty()
        val mergedSeries =
            if (ManualOverrideStore.FIELD_SERIES in fields) seriesOverride else prev?.seriesOverride.orEmpty()
        val mergedFields = prev?.fields.orEmpty() + fields
        manualOverrides.put(album, folder, mergedPaid, mergedDate, mergedSeries, mergedFields)

        // 内存立即刷新：已有云盘底稿时同步更新 doujinMeta，无底稿时不写假空壳（由 DoujinAggregator.metaOf 动态合成）。
        // 三字段已原子落盘到 manual_overrides.ndjson 并由 metaOf 动态叠加，无需触发全库 webdav_library.json 重写。
        if (album is WebDavAlbum && album.doujinMeta != null) {
            DoujinAggregator.metaOf(album)?.let { album.doujinMeta = it }
        }
        SeriesResolver.invalidateCache()

        // 回写云盘：仅可写源后台异步尝试，失败入待补写队列；本地专辑/只读源/压缩包只留 Overlay + 备份，不挂待同步。
        if (album is WebDavAlbum && folderWritable(album)) {
            scheduleOverrideWriteBack(album)
        }
        val shown = DoujinAggregator.metaOf(album)
            ?: return PaidUpdate.Rejected // 连最小底稿都造不出来（定位不到作品号），无法展示
        return PaidUpdate.Saved(shown)
    }

    /** 可写源：标准 WebDAV / SMB / 有写凭据的 139；夸克、无凭据 139 与压缩包只读，不尝试回写。 */
    private fun folderWritable(album: WebDavAlbum): Boolean {
        val rawUri = album.songs.firstOrNull()?.uri?.toString() ?: return false
        if (ZipUrl.isZipUrl(rawUri)) {
            // 压缩包专辑无对应独立可写 dlsite.json 路径，手改留本地 Overlay + 备份即可
            return false
        }
        return when {
            QuarkUrl.isQuarkUrl(rawUri) -> false
            Cloud139Url.isCloud139Url(rawUri) -> webDavSettings.hasCloud139WriteCredential
            SmbUrl.isSmbUrl(rawUri) -> true
            else ->
                rawUri.startsWith("http://", ignoreCase = true) ||
                    rawUri.startsWith("https://", ignoreCase = true)
        }
    }

    /** 可写源回写失败时入待补写队列，等云盘恢复后由 [flushPendingPaid] 重试；Overlay 本身已是本地权威。 */
    private fun queueOverrideFallback(album: WebDavAlbum, folder: String, productId: String) {
        if (folder.isBlank()) {
            return
        }
        val overlay = manualOverrides.find(folder, productId) ?: return
        val amount = if (ManualOverrideStore.FIELD_PAID in overlay.fields) overlay.paidJpy ?: 0 else 0
        pendingPaid.note(folder, productId, amount, overlay.purchaseDate.ifBlank { null })
        scheduleFlush()
    }

    /** 后台把三字段覆盖回写云盘母本；成功即清掉待补写队列对应条目。 */
    private fun scheduleOverrideWriteBack(album: WebDavAlbum) {
        scope.launch {
            val folder = localDoujinStore.folderKey(album) ?: PendingPaidStore.folderOf(album)
            when (writeOverrideBack(album)) {
                WriteOutcome.OK -> {
                    folder?.let { pendingPaid.remove(it) }
                    PendingPaidStore.folderOf(album)?.let { pendingPaid.remove(it) }
                }
                WriteOutcome.UNREACHABLE,
                WriteOutcome.AUTH_EXPIRED,
                WriteOutcome.REJECTED,
                ->
                    if (!folder.isNullOrBlank()) {
                        queueOverrideFallback(
                            album,
                            folder,
                            album.doujinMeta?.productId.orEmpty().ifBlank {
                                manualOverrides.find(folder, null)?.productId.orEmpty()
                            },
                        )
                    }
            }
        }
    }

    /**
     * 读云盘最新 `dlsite.json` → 按 Overlay 覆盖三字段 → 原地 PUT 回同一路径。
     * 与 [writeBack] 一样绝不新建文件：移动云盘里同名新建会落成带时间戳的副本，端上永远读旧的。
     * 严禁删除 `raw_api` / `circle_works` 等 PC 母本独有大块。
     */
    private suspend fun writeOverrideBack(album: WebDavAlbum): WriteOutcome {
        val dir = metadataRootUrl(album) ?: return WriteOutcome.REJECTED
        val url = "$dir/$FILE_NAME"
        val (status, body) = readText(url) ?: return WriteOutcome.UNREACHABLE
        val remoteMap =
            when {
                status in 200..299 -> {
                    val parsed =
                        (runCatching { NdJson.parseTyped(body.orEmpty()) }.getOrNull() as? Map<*, *>)
                            ?: return WriteOutcome.REJECTED
                    parsed.entries.associate { it.key.toString() to it.value }.toMutableMap()
                }
                // 云盘原本无 dlsite.json 时绝不新建残缺空壳，手改字段留在本机 Overlay 与备份中即可
                status == 404 -> return WriteOutcome.OK
                else -> return WriteOutcome.UNREACHABLE
            }
        val folder = localDoujinStore.folderKey(album) ?: PendingPaidStore.folderOf(album) ?: return WriteOutcome.REJECTED
        val overlay = manualOverrides.find(folder, remoteMap["product_id"]?.toString()) ?: return WriteOutcome.OK
        val manual =
            (remoteMap["manual_fields"] as? List<*>).orEmpty().map { it.toString() }.toMutableSet()

        if (ManualOverrideStore.FIELD_PAID in overlay.fields) {
            val paid = overlay.paidJpy
            if (paid == null || paid <= 0) {
                remoteMap.remove("paid_jpy")
                manual.remove("paid_jpy")
            } else {
                // 保持与 PC 母本一致的整型字段，绝不序列化成字符串
                remoteMap["paid_jpy"] = paid
                manual.add("paid_jpy")
            }
        }
        fun applyString(field: String, key: String, value: String) {
            if (field !in overlay.fields) return
            if (value.isBlank()) {
                remoteMap.remove(key)
                manual.remove(key)
            } else {
                remoteMap[key] = value
                manual.add(key)
            }
        }
        applyString(ManualOverrideStore.FIELD_DATE, "purchase_date", overlay.purchaseDate)
        applyString(ManualOverrideStore.FIELD_SERIES, "series_override", overlay.seriesOverride)
        if (manual.isEmpty()) remoteMap.remove("manual_fields") else remoteMap["manual_fields"] = manual.toList()
        return putText(url, DlsiteRecord.encode(remoteMap))
    }

    /**
     * 云盘恢复后把待补写队列里的手改 Overlay 回写母本：读云盘最新底稿 → 合并三字段 → 原地 PUT。
     * 不新建文件，遇到连不上立刻停，剩下的留给下一轮。返回本轮成功清掉的条数供 UI 刷新。
     */
    suspend fun flushPendingPaid(albums: Collection<Album>): Int {
        if (pendingPaid.isEmpty) {
            return 0
        }
        var saved = 0
        for (pending in pendingPaid.all()) {
            val album =
                albums.firstOrNull { candidate ->
                    candidate is WebDavAlbum &&
                        (localDoujinStore.folderKey(candidate) == pending.folder ||
                            PendingPaidStore.folderOf(candidate) == pending.folder ||
                            (pending.productId.isNotBlank() &&
                                candidate.doujinMeta
                                    ?.productId
                                    .equals(pending.productId, ignoreCase = true)))
                } as? WebDavAlbum
            if (album == null) {
                // 专辑不在当前曲库里（被删了/还没同步到缓存），留着等下次
                continue
            }
            // 升级兼容：旧版把待补写金额存在 pending_paid.ndjson，新版改用 manual_overrides.ndjson。
            // 若条目还没对应的 Overlay，先用 pending 的金额/日期补建一份，再走正常回写。
            // 否则 writeOverrideBack 找不到 Overlay 会返回假的 OK，pending 被当成补写成功清掉，
            // 钱既没写进云盘、也不在本地显示——这是真正的数据丢失。
            // folder 用与 writeOverrideBack 完全相同的算法，保证补建后 find 能命中。
            val overrideFolder =
                localDoujinStore.folderKey(album) ?: PendingPaidStore.folderOf(album)
            if (overrideFolder != null &&
                manualOverrides.find(overrideFolder, pending.productId) == null
            ) {
                val fields =
                    buildSet {
                        // pending 存在本身就代表用户改过金额，必须标记；
                        // amount=0 → paidJpy=null + 标记，正好表示「主动清空、盖掉底稿」。
                        add(ManualOverrideStore.FIELD_PAID)
                        if (pending.date.isNotBlank()) {
                            add(ManualOverrideStore.FIELD_DATE)
                        }
                    }
                manualOverrides.put(
                    album = album,
                    folder = overrideFolder,
                    paidJpy = pending.paidJpy,
                    purchaseDate = pending.date,
                    seriesOverride = "",
                    fields = fields,
                )
                if (album.doujinMeta != null) {
                    DoujinAggregator.metaOf(album)?.let { album.doujinMeta = it }
                }
                L.d("Migrated legacy pending paid for %s into manual override", overrideFolder)
            }
            if (!folderWritable(album)) {
                // 只读源已在 Overlay 落盘，清理历史残留队列避免界面永久显示「待同步」
                pendingPaid.remove(pending.folder)
                continue
            }
            when (writeOverrideBack(album)) {
                WriteOutcome.OK -> {
                    pendingPaid.remove(pending.folder)
                    if (album.doujinMeta != null) {
                        DoujinAggregator.metaOf(album)?.let { album.doujinMeta = it }
                    }
                    saved++
                }
                WriteOutcome.UNREACHABLE -> return saved
                else -> {
                    // 鉴权失败/只读之类，重试也没用，留着等用户处理或下次启动
                    L.w("Pending manual override for %s rejected", pending.folder)
                }
            }
        }
        if (saved > 0) {
            L.d("Flushed %d pending manual overrides", saved)
        }
        return saved
    }

    /** 云盘恢复后自动补写：没补完就隔一会儿再来，补完即停。 */
    private fun scheduleFlush() {
        if (flushing?.isActive == true) {
            return
        }
        flushing =
            scope.launch {
                var rounds = 0
                while (rounds < MAX_FLUSH_ROUNDS) {
                    val albums = albumSource?.invoke().orEmpty()
                    if (albums.isNotEmpty()) {
                        flushPendingPaid(albums)
                    }
                    if (pendingPaid.isEmpty) {
                        return@launch
                    }
                    rounds++
                    delay(FLUSH_RETRY_MS)
                }
            }
    }

    /** 仓库启动/重建曲库时调一次，把上次没补完的金额补上。 */
    fun schedulePendingFlush() {
        if (!pendingPaid.isEmpty) {
            scheduleFlush()
        }
    }

    /** 现有的 dlsite 记录。优先读本地索引，再回退云盘已有文件。 */
    private suspend fun readRecord(album: Album): RecordRead {
        val localRaw = localDoujinStore.rawOf(album)
        val text =
            if (!localRaw.isNullOrBlank() || album !is WebDavAlbum || isCloud139Album(album)) {
                localRaw.orEmpty()
            } else {
                val dir = metadataRootUrl(album) ?: return RecordRead.Missing
                val (status, body) = readText("$dir/$FILE_NAME") ?: return RecordRead.Missing
                when {
                    status in 200..299 -> body.orEmpty()
                    status == 404 -> ""
                    else -> {
                        L.w("Cannot read dlsite.json (http %d), falling back to local", status)
                        ""
                    }
                }
            }
        if (text.isBlank()) {
            return RecordRead.Missing
        }
        val parsed = runCatching { NdJson.parseTyped(text) }.getOrNull()
        if (parsed !is Map<*, *>) {
            L.w("dlsite.json is not a record, leaving it alone")
            return RecordRead.Unavailable
        }
        @Suppress("UNCHECKED_CAST")
        return RecordRead.Found(parsed as Map<String, Any?>)
    }

    private suspend fun writeRecord(album: Album, text: String): PaidUpdate {
        val localMeta = localDoujinStore.put(album, text) ?: return PaidUpdate.Rejected
        if (album is WebDavAlbum) {
            album.doujinMeta = localMeta
            onPaidSaved?.invoke()
        }
        SeriesResolver.invalidateCache()
        return PaidUpdate.Saved(localMeta)
    }

    /**
     * Fill [WebDavAlbum.doujinMeta] in place; returns true when this call produced metadata.
     * [allowReplace] is for albums whose cached record still renders but comes from an older
     * generation: the old one stays until a fetch actually returns a newer record, so a folder
     * without `dlsite.json` costs one request instead of the whole card.
     */
    suspend fun loadInto(album: Album?, allowReplace: Boolean = false): Boolean {
        val target = album as? WebDavAlbum ?: return false
        if (target.doujinMeta != null && !allowReplace) {
            return false
        }
        val meta = fetch(album) ?: return false
        target.doujinMeta = meta
        SeriesResolver.invalidateCache()
        return true
    }

    /**
     * Fetch the albums of [library] that have no metadata yet, plus the [refreshProductIds] whose
     * cached record is renderable but outdated, [concurrency] at a time, and report progress.
     * [onSaved] fires once at the end so the caller persists the library cache a single time
     * instead of after every album. A run that is already going is not restarted.
     */
    /**
     * 在应用级单例协程域中执行 DLsite 抓取：关闭弹窗或离开详情页后仍继续在后台完成，
     * 完成后通过 [onComplete] 回调通知（在主线程/调用方处理刷新与提示）。
     */
    fun launchBackgroundFetch(
        album: Album,
        code: String,
        log: (String) -> Unit = {},
        onComplete: suspend (meta: DoujinMeta?, coverUrl: String?) -> Unit,
    ) {
        scope.launch {
            var coverUrl: String? = null
            val meta =
                writeBack(
                    album = album,
                    code = code,
                    log = log,
                    onCoverReady = { url -> coverUrl = url },
                    cloud139WriteTarget = Cloud139WriteTarget.LOCAL_ONLY,
                )
            onComplete(meta, coverUrl)
        }
    }

    /** 批量补全库内尚未拉取过 DLsite 资料的专辑。 */
    fun fillLibrary(
        library: WebDavLibrary,
        refreshProductIds: Set<String> = emptySet(),
        fromSync: Boolean = false,
        concurrency: Int = CONCURRENCY,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onSaved: (filled: Int) -> Unit = {},
    ) {
        if (filling?.isActive == true) {
            return
        }
        filling =
            scope.launch {
                if (fromSync) {
                    clearMissingRoots()
                }
                val pending =
                    library.albums.filter {
                        if (it !is WebDavAlbum || albumRootUrl(it) == null) {
                            false
                        } else if (fromSync) {
                            shouldRefreshInSync(it, refreshProductIds)
                        } else {
                            val meta = it.doujinMeta
                            FORCE_FULL_DOUJIN_REFILL ||
                                meta == null ||
                                meta.productId in refreshProductIds
                        }
                    }
                if (pending.isEmpty()) {
                    return@launch
                }
                L.d("Fetching dlsite.json for ${pending.size} albums (fromSync=$fromSync)")
                val gate = Semaphore(concurrency)
                val done = AtomicInteger()
                val filled = AtomicInteger()
                coroutineScope {
                    pending.map { album ->
                        launch {
                            gate.withPermit {
                                val changed =
                                    if (fromSync) {
                                        syncAlbum(album as WebDavAlbum, refreshProductIds)
                                    } else {
                                        loadInto(album, allowReplace = true)
                                    }
                                if (changed) {
                                    filled.incrementAndGet()
                                }
                            }
                            onProgress(done.incrementAndGet(), pending.size)
                        }
                    }
                }
                L.d("Doujin metadata filled for ${filled.get()}/${pending.size} albums")
                if (filled.get() > 0) {
                    // syncAlbum 的多条分支直接替换 album.doujinMeta 而不经过 loadInto，
                    // 批量回填结束时统一失效一次，覆盖这些分支。
                    SeriesResolver.invalidateCache()
                    onSaved(filled.get())
                }
            }
    }

    internal fun shouldRefreshInSync(
        album: WebDavAlbum,
        refreshProductIds: Set<String>,
    ): Boolean {
        val meta = album.doujinMeta
        if (FORCE_FULL_DOUJIN_REFILL || (meta != null && meta.productId in refreshProductIds)) {
            return true
        }
        if (album.scannedDoujinUrl != null) {
            return meta == null ||
                album.doujinStamp == null ||
                album.scannedDoujinStamp == null ||
                album.doujinStamp != album.scannedDoujinStamp
        }
        return meta != null && album.doujinStamp == null && localDoujinStore.lookup(album) == null
    }

    internal suspend fun syncAlbum(
        album: WebDavAlbum,
        refreshProductIds: Set<String> = emptySet(),
    ): Boolean {
        val scannedUrl = album.scannedDoujinUrl
        if (!scannedUrl.isNullOrBlank()) {
            return when (
                val result = fetchInternal(album, directUrl = scannedUrl, preferRemote = true)
            ) {
                is RemoteFetchResult.Found -> {
                    album.doujinMeta = result.meta
                    album.doujinStamp = album.scannedDoujinStamp
                    true
                }
                RemoteFetchResult.NotFound -> {
                    if (localDoujinStore.lookup(album) == null && album.doujinMeta != null) {
                        album.doujinMeta = null
                        album.doujinStamp = null
                        true
                    } else {
                        album.doujinStamp = null
                        false
                    }
                }
                RemoteFetchResult.Unavailable -> false
            }
        }
        if (album.doujinMeta != null && album.doujinStamp == null && localDoujinStore.lookup(album) == null) {
            return when (val result = fetchInternal(album, directUrl = null, preferRemote = true)) {
                is RemoteFetchResult.Found -> {
                    album.doujinMeta = result.meta
                    album.doujinStamp = null
                    true
                }
                RemoteFetchResult.NotFound -> {
                    album.doujinMeta = null
                    album.doujinStamp = null
                    true
                }
                RemoteFetchResult.Unavailable -> false
            }
        }
        if (
            FORCE_FULL_DOUJIN_REFILL ||
                (album.doujinMeta != null && album.doujinMeta!!.productId in refreshProductIds)
        ) {
            return loadInto(album, allowReplace = true)
        }
        return false
    }

    fun cancelFill() {
        filling?.cancel()
        filling = null
    }

    private suspend fun resolveCloud139DirId(virtualFileUrl: String): Pair<String, String>? {
        val relPath = Cloud139Url.extractRelativePath(virtualFileUrl).trim('/')
        val fileName = relPath.substringAfterLast('/', "")
        if (fileName.isBlank()) return null
        val relDir = if (relPath.contains('/')) relPath.substringBeforeLast('/') else ""
        val rootPrefix = webDavSettings.cloud139RootPath.trim().trim('/')
        val fullCloudDir =
            listOf(rootPrefix, relDir).filter { it.isNotEmpty() }.joinToString("/")
        val normalizedDirPath = if (fullCloudDir.isEmpty()) "/" else "/$fullCloudDir"
        val folderId =
            cloud139DirIdCache[normalizedDirPath]
                ?: runCatching { cloud139Client.resolvePathToFolderId(normalizedDirPath) }
                    .getOrNull()
                    ?.also { cloud139DirIdCache[normalizedDirPath] = it }
                ?: return null
        return folderId to fileName
    }

    /** HTTP 状态码与正文；连不上返回 null（与「服务器说没有」是两回事，不能当成 404 记账）。 */
    private suspend fun readText(
        url: String,
        allowDirectCloud139FileId: Boolean = false,
    ): Pair<Int, String?>? =
        withContext(Dispatchers.IO) {
            if (Cloud139Url.isCloud139Url(url)) {
                return@withContext readTextCloud139(url, allowDirectCloud139FileId)
            }
            if (QuarkUrl.isQuarkUrl(url)) {
                return@withContext readTextQuark(url, allowDirectCloud139FileId)
            }
            if (SmbUrl.isSmbUrl(url)) {
                val share = SmbUrl.extractShare(url) ?: return@withContext null
                val relPath = SmbUrl.extractRelativePath(url)
                return@withContext try {
                    val (code, bytes) = smbClient.readTextBounded(share, relPath, 512 * 1024)
                    val text =
                        if (code == 200 && bytes != null) {
                            bytes.toString(Charsets.UTF_8)
                        } else null
                    code to text
                } catch (e: Exception) {
                    L.d("Failed to fetch SMB %s: %s", url, e.message)
                    null
                }
            }
            val builder = Request.Builder().url(url).get()
            authHeader()?.let { builder.header("Authorization", it) }
            try {
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful && response.code != 404) {
                        L.d("dlsite.json unavailable at %s (http %d)", url, response.code)
                    }
                    response.code to if (response.isSuccessful) readBoundedText(response.body) else null
                }
            } catch (e: Exception) {
                L.d("Failed to fetch %s: %s", url, e.message)
                null
            }
        }

    private suspend fun readTextCloud139(
        virtualUrl: String,
        allowDirectFileId: Boolean = false,
    ): Pair<Int, String?>? {
        val directFileId =
            if (allowDirectFileId) Cloud139Url.extractFileId(virtualUrl) else null
        val downloadUrl =
            if (!directFileId.isNullOrBlank()) {
                runCatching { cloud139Client.getDownloadUrl(directFileId) }.getOrNull()
            } else {
                val (folderId, fileName) = resolveCloud139DirId(virtualUrl) ?: return null
                val entries =
                    runCatching { cloud139Client.listAllEntries(folderId) }.getOrNull()
                        ?: return null
                val item =
                    entries.firstOrNull { !it.isFolder && it.name == fileName }
                        ?: return (404 to null)
                runCatching { cloud139Client.getDownloadUrl(item.fileId) }.getOrNull()
            } ?: return null
        return try {
            client.newCall(Request.Builder().url(downloadUrl).get().build()).execute().use { resp ->
                resp.code to if (resp.isSuccessful) readBoundedText(resp.body) else null
            }
        } catch (e: Exception) {
            L.d("Failed to fetch Cloud139 %s: %s", virtualUrl, e.message)
            null
        }
    }

    private suspend fun readTextQuark(
        virtualUrl: String,
        allowDirectFileId: Boolean = false,
    ): Pair<Int, String?>? {
        val directFid = if (allowDirectFileId) QuarkUrl.extractFileId(virtualUrl) else null
        val downloadUrl =
            if (!directFid.isNullOrBlank()) {
                runCatching { quarkClient.getDownloadUrl(directFid) }.getOrNull()
            } else {
                val relPath = QuarkUrl.extractRelativePath(virtualUrl).trim('/')
                val fileName = relPath.substringAfterLast('/')
                val relDir = relPath.substringBeforeLast('/', "")
                val rootPrefix = webDavSettings.quarkRootPath.trim().trim('/')
                val fullDir =
                    listOf(rootPrefix, relDir)
                        .filter { it.isNotEmpty() }
                        .joinToString("/")
                        .let { if (it.isEmpty()) "/" else "/$it" }
                val folderId =
                    runCatching { quarkClient.resolvePathToFolderId(fullDir) }.getOrNull()
                        ?: return null
                val entries =
                    runCatching { quarkClient.listAllEntries(folderId) }.getOrNull()
                        ?: return null
                val item =
                    entries.firstOrNull { !it.isFolder && it.name == fileName }
                        ?: return (404 to null)
                runCatching { quarkClient.getDownloadUrl(item.fid) }.getOrNull()
            } ?: return null
        return try {
            val req =
                Request.Builder()
                    .url(downloadUrl)
                    .get()
                    .apply { for ((k, v) in quarkClient.buildDownloadHeaders()) header(k, v) }
                    .build()
            client.newCall(req).execute().use { resp ->
                resp.code to if (resp.isSuccessful) readBoundedText(resp.body) else null
            }
        } catch (e: Exception) {
            L.d("Failed to fetch Quark %s: %s", virtualUrl, e.message)
            null
        }
    }

    private fun readBoundedText(body: okhttp3.ResponseBody?): String? {
        if (body == null) return null
        val contentLength = body.contentLength()
        if (contentLength > MAX_JSON_BYTES) {
            L.w("Refusing oversized dlsite.json response (%d bytes)", contentLength)
            return null
        }
        val source = body.source()
        source.request(MAX_JSON_BYTES + 1L)
        if (source.buffer.size > MAX_JSON_BYTES) {
            L.w("Refusing oversized dlsite.json stream (>%d bytes)", MAX_JSON_BYTES)
            return null
        }
        return source.readUtf8()
    }

    /** 写入结局。连不上和「连上了但被拒 / 凭据失效」要分开报，提示语完全不同。 */
    private enum class WriteOutcome {
        OK,
        UNREACHABLE,
        AUTH_EXPIRED,
        REJECTED,
    }

    private suspend fun putText(url: String, text: String): WriteOutcome =
        withContext(Dispatchers.IO) {
            if (Cloud139Url.isCloud139Url(url)) {
                val (folderId, fileName) =
                    resolveCloud139DirId(url) ?: return@withContext WriteOutcome.UNREACHABLE
                return@withContext when (
                    cloud139PersonalNewWriter.uploadOrReplaceFile(
                        parentFolderId = folderId,
                        fileName = fileName,
                        bytes = text.toByteArray(Charsets.UTF_8),
                        contentType = "application/json; charset=utf-8",
                    )
                ) {
                    Cloud139PersonalNewWriter.UploadResult.OK -> {
                        cloud139Client.invalidateDirectoryCache(folderId)
                        WriteOutcome.OK
                    }
                    Cloud139PersonalNewWriter.UploadResult.UNREACHABLE -> WriteOutcome.UNREACHABLE
                    Cloud139PersonalNewWriter.UploadResult.AUTH_EXPIRED -> WriteOutcome.AUTH_EXPIRED
                    Cloud139PersonalNewWriter.UploadResult.REJECTED -> WriteOutcome.REJECTED
                }
            }
            if (SmbUrl.isSmbUrl(url)) {
                val share = SmbUrl.extractShare(url) ?: return@withContext WriteOutcome.REJECTED
                val relPath = SmbUrl.extractRelativePath(url)
                return@withContext try {
                    smbClient.writeBytes(share, relPath, text.toByteArray(Charsets.UTF_8))
                    WriteOutcome.OK
                } catch (e: Exception) {
                    L.w(e, "Failed to write SMB %s", url)
                    if (
                        e is ConnectException ||
                            e is UnknownHostException ||
                            e is SocketTimeoutException ||
                            e is InterruptedIOException
                    ) {
                        WriteOutcome.UNREACHABLE
                    } else {
                        WriteOutcome.REJECTED
                    }
                }
            }
            if (QuarkUrl.isQuarkUrl(url)) {
                return@withContext WriteOutcome.REJECTED
            }
            val builder =
                try {
                    Request.Builder().url(url).put(text.toRequestBody(JSON_TYPE))
                } catch (e: IllegalArgumentException) {
                    // 目录名里带未转义的字符时 URL 拼不出来，属于确定写不了
                    L.w(e, "Bad URL %s", url)
                    return@withContext WriteOutcome.REJECTED
                }
            authHeader()?.let { builder.header("Authorization", it) }
            try {
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        L.w("Failed to write %s (http %d)", url, response.code)
                    }
                    if (response.isSuccessful) WriteOutcome.OK else WriteOutcome.REJECTED
                }
            } catch (e: Exception) {
                L.w(e, "Failed to write %s", url)
                if (
                    e is ConnectException ||
                        e is UnknownHostException ||
                        e is SocketTimeoutException ||
                        e is InterruptedIOException
                ) {
                    WriteOutcome.UNREACHABLE
                } else {
                    WriteOutcome.REJECTED
                }
            }
        }

    /**
     * 封面跟 PC 的 apply_folder_icon 一样：只在目录没有 cover.jpg 时写，已有的不覆盖。地址取本次 落盘记录里的 cover_url（API 的
     * image_main，或兜底页的 og:image）。封面写失败不影响已写好的元数据。
     */
    private suspend fun writeCover(
        dir: String,
        record: Map<String, Any?>,
        log: (String) -> Unit,
    ): String? {
        val target = "$dir/$COVER_NAME"
        when (val status = coverExists(target)) {
            null -> {
                log("云盘连不上，封面先不写")
                return null
            }
            in 200..299 -> {
                log("已有 cover.jpg，保留不覆盖")
                // 已存在也要告诉 UI：本进程内存里可能还挂着旧封面或空封面，需要就地重绑。
                // Cloud139 下需用 cover.jpg 真实 fileId 重构虚拟地址，避免继续沿用音频文件的 fileId。
                return resolveCloud139FileUrl(target)
            }
            404 -> Unit
            else -> {
                log("cover.jpg 状态查不准（HTTP $status），先不写")
                return null
            }
        }
        val coverUrl = jsonText(record["cover_url"])
        if (coverUrl.isEmpty()) {
            log("DLsite 没给封面地址，跳过 cover.jpg")
            return null
        }
        val bytes = fetcher.coverBytes(coverUrl, log) ?: return null
        val writtenUrl = putBytesAndResolveUrl(target, bytes)
        return if (writtenUrl != null) {
            log("已写回 ${decodeSegment(dir.substringAfterLast('/'))}/$COVER_NAME")
            writtenUrl
        } else {
            log("封面下载到了，但写回云盘失败")
            null
        }
    }

    /** 只取状态码判 cover.jpg 在不在，不读正文（GET 不消费 body，.use 直接关连接）。 */
    private suspend fun coverExists(url: String): Int? =
        withContext(Dispatchers.IO) {
            if (Cloud139Url.isCloud139Url(url)) {
                val (folderId, fileName) = resolveCloud139DirId(url) ?: return@withContext null
                val entries =
                    runCatching { cloud139Client.listAllEntries(folderId) }.getOrNull()
                        ?: return@withContext null
                val exists = entries.any { !it.isFolder && it.name.equals(fileName, ignoreCase = true) }
                return@withContext if (exists) 200 else 404
            }
            if (SmbUrl.isSmbUrl(url)) {
                val share = SmbUrl.extractShare(url) ?: return@withContext null
                val relPath = SmbUrl.extractRelativePath(url)
                return@withContext try {
                    if (smbClient.fileExists(share, relPath)) 200 else 404
                } catch (e: Exception) {
                    L.d("Failed to check SMB %s: %s", url, e.message)
                    null
                }
            }
            if (QuarkUrl.isQuarkUrl(url)) {
                return@withContext null
            }
            val builder = Request.Builder().url(url).get()
            authHeader()?.let { builder.header("Authorization", it) }
            try {
                client.newCall(builder.build()).execute().use { response -> response.code }
            } catch (e: Exception) {
                L.d("Failed to check %s: %s", url, e.message)
                null
            }
        }

    /** 取一张云盘图片的完整字节；[auth] 为空时回落到 WebDAV 账号。手动设封面用它取原图。 */
    suspend fun downloadImage(url: String, auth: String? = null): ByteArray? =
        withContext(Dispatchers.IO) {
            if (SmbUrl.isSmbUrl(url)) {
                val share = SmbUrl.extractShare(url) ?: return@withContext null
                val relPath = SmbUrl.extractRelativePath(url)
                return@withContext runCatching {
                    smbClient.readAllBytes(share, relPath, 20 * 1024 * 1024)
                }.getOrNull()
            }
            val isCloud139 = Cloud139Url.isCloud139Url(url)
            val isQuark = QuarkUrl.isQuarkUrl(url)
            val targetUrl =
                when {
                    isCloud139 ->
                        runCatching { cloud139Client.resolveVirtualUrl(url) }.getOrNull()
                            ?: return@withContext null
                    isQuark ->
                        runCatching { quarkClient.resolveVirtualUrl(url) }.getOrNull()
                            ?: return@withContext null
                    else -> url
                }
            val builder = Request.Builder().url(targetUrl).get()
            if (isQuark) {
                for ((k, v) in quarkClient.buildDownloadHeaders()) {
                    builder.header(k, v)
                }
            } else if (!isCloud139) {
                (auth ?: authHeader())?.let { builder.header("Authorization", it) }
            }
            try {
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        L.w("Failed to download %s (http %d)", url, response.code)
                    }
                    if (response.isSuccessful) response.body?.bytes() else null
                }
            } catch (e: Exception) {
                L.w(e, "Failed to download %s", url)
                null
            }
        }

    suspend fun putBytes(url: String, bytes: ByteArray): Boolean =
        putBytesAndResolveUrl(url, bytes) != null

    /**
     * 写回图片字节并返回可直接加载的地址：
     * - WebDAV 模式原样返回 [url]；
     * - Cloud139 模式返回携带云端真实 `fileId` 的虚拟 URL，确保 [WebDavCoverCache] 下载到的是刚写入的封面图而不是音频文件。
     */
    suspend fun putBytesAndResolveUrl(url: String, bytes: ByteArray): String? =
        withContext(Dispatchers.IO) {
            if (Cloud139Url.isCloud139Url(url)) {
                val (folderId, fileName) = resolveCloud139DirId(url) ?: return@withContext null
                val outcome =
                    cloud139PersonalNewWriter.uploadOrReplaceFileWithId(
                        parentFolderId = folderId,
                        fileName = fileName,
                        bytes = bytes,
                        contentType = "image/jpeg",
                    )
                if (outcome.result != Cloud139PersonalNewWriter.UploadResult.OK) {
                    return@withContext null
                }
                cloud139Client.invalidateDirectoryCache(folderId)
                return@withContext resolveCloud139FileUrl(url, outcome.fileId)
            }
            if (SmbUrl.isSmbUrl(url)) {
                val share = SmbUrl.extractShare(url) ?: return@withContext null
                val relPath = SmbUrl.extractRelativePath(url)
                return@withContext try {
                    smbClient.writeBytes(share, relPath, bytes)
                    url
                } catch (e: Exception) {
                    L.w(e, "Failed to write SMB %s", url)
                    null
                }
            }
            if (QuarkUrl.isQuarkUrl(url)) {
                return@withContext null
            }
            val builder = Request.Builder().url(url).put(bytes.toRequestBody(JPEG_TYPE))
            authHeader()?.let { builder.header("Authorization", it) }
            try {
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        L.w("Failed to write %s (http %d)", url, response.code)
                    }
                    if (response.isSuccessful) url else null
                }
            } catch (e: Exception) {
                L.w(e, "Failed to write %s", url)
                null
            }
        }

    /** 将指向目标目录的 Cloud139 虚拟路径替换为该文件的真实 `fileId` 虚拟地址；非 Cloud139 原样返回。 */
    suspend fun resolveCloud139FileUrl(
        virtualUrl: String,
        knownFileId: String? = null,
    ): String? {
        if (!Cloud139Url.isCloud139Url(virtualUrl)) {
            return virtualUrl
        }
        val relPath = Cloud139Url.extractRelativePath(virtualUrl).trimStart('/')
        if (!knownFileId.isNullOrBlank()) {
            return Cloud139Url.buildFileUrl(knownFileId.trim(), relPath)
        }
        val (folderId, fileName) = resolveCloud139DirId(virtualUrl) ?: return null
        val entries =
            runCatching { cloud139Client.listAllEntries(folderId) }.getOrNull() ?: return null
        val found =
            entries.firstOrNull { !it.isFolder && it.name.equals(fileName, ignoreCase = true) }
                ?: return null
        return Cloud139Url.buildFileUrl(found.fileId, relPath)
    }

    private fun decodeSegment(segment: String): String =
        runCatching { URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)

    private fun authHeader(): String? {
        val username = webDavSettings.username
        val password = webDavSettings.password
        return if (username.isNotBlank() || password.isNotBlank()) {
            Credentials.basic(username, password)
        } else null
    }

    companion object {
        const val FILE_NAME = "dlsite.json"
        private const val COVER_NAME = "cover.jpg"
        private const val CONCURRENCY = 4

        /** 待补写金额的重试节奏：一分钟一轮，最多试半小时，还没成就等下次启动。 */
        private const val FLUSH_RETRY_MS = 60_000L
        private const val MAX_FLUSH_ROUNDS = 30
        private const val MAX_JSON_BYTES = 4 * 1024 * 1024
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val JPEG_TYPE = "image/jpeg".toMediaType()
    }
}
