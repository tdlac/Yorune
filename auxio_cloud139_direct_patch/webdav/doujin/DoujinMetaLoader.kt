/*
 * Copyright (c) 2026 Auxio Project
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
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavLibrary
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
    private val cloud139Client: Cloud139Client,
    private val cloud139PersonalNewWriter: Cloud139PersonalNewWriter,
) {
    /** 仅在移动云盘直连模式下决定 dlsite.json 写入去向；AList/WebDAV 模式不使用此枚举。 */
    enum class Cloud139WriteTarget {
        PERSONAL_NEW,
        LOCAL_ONLY,
    }

    private val cloud139DirIdCache = ConcurrentHashMap<String, String>()

    fun isCloud139Album(album: Album?): Boolean {
        if (album !is WebDavAlbum || webDavSettings.backendMode != RemoteBackendMode.CLOUD139) {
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
        // 回溯到 WebDAV 挂载点为止，别把主机名当目录名去匹配作品号。
        val pathBegin = root.indexOf('/', schemeEnd + 3)
        if (pathBegin < 0) {
            return root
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

    /**
     * GET and parse one album's `dlsite.json`. Returns null when the file is absent, unreachable or
     * not a record. Only a definite 404 or an unparsable body marks the directory as missing, so a
     * transport error does not blacklist the album for the whole session.
     */
    suspend fun fetch(album: Album?): DoujinMeta? {
        val root = albumRootUrl(album) ?: return null
        val meta = fetchAt(root)
        if (meta != null) {
            return meta
        }
        val alt = metadataRootUrl(album)
        val altMeta = if (alt != null && alt != root) fetchAt(alt) else null
        if (altMeta != null) {
            return altMeta
        }
        return if (album != null && isCloud139Album(album)) {
            localDoujinStore.lookup(album)
        } else {
            null
        }
    }

    private suspend fun fetchAt(root: String): DoujinMeta? {
        if (mutex.withLock { root in missingRoots }) {
            return null
        }
        val (status, body) = readText("$root/$FILE_NAME") ?: return null
        if (status == 404) {
            mutex.withLock { missingRoots.add(root) }
            return null
        }
        if (body.isNullOrBlank()) {
            return null
        }
        val meta = parseDoujinJson(body)
        if (meta == null) {
            mutex.withLock { missingRoots.add(root) }
        }
        return meta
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
                (isCloud139Album(album) && cloud139WriteTarget == Cloud139WriteTarget.LOCAL_ONLY)
        ) {
            val localMeta = writeBackLocal(album, wanted, log)
            if (localMeta != null && album is WebDavAlbum) {
                album.doujinMeta = localMeta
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
        val fresh = fetcher.fetch(wanted, dirName, log)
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
        (album as? WebDavAlbum)?.doujinMeta = meta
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
        val dirName = album.songs.firstOrNull()?.path?.directory?.name.orEmpty()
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
        val fresh = fetcher.fetch(wanted, dirName, log)
        if (fresh == null) {
            log("DLsite 三个分区都查不到 $wanted")
            return null
        }
        val merged = DlsiteRecord.mergeKeepOld(old, fresh, dirName)
        val meta = localDoujinStore.put(album, DlsiteRecord.encode(merged))
        if (meta == null) {
            log("抓到了，但本地记录写不进去")
            return null
        }
        log("已保存到本地记录")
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
     * 手动录入实付金额与购入日期。`paid_jpy`、`purchase_date` 与 `manual_fields` 都在 [DlsiteRecord] 的受保护键里，之后无论手机还是
     * PC 重抓，合并时都会原样留下， 所以补一次资料不会把手填的钱冲掉。
     *
     * @param paidJpy 实付金额；null 或非正数表示清除这条记录（回到按原价估算）。
     * @param purchaseDate 购入日期（`yyyy-MM-dd`）；null 或空白表示清除（含清除实付时一并清掉）。
     */
    suspend fun updatePaid(album: Album, paidJpy: Int?, purchaseDate: String? = null): PaidUpdate =
        writePaid(album, paidJpy, purchaseDate, queue = true)

    /**
     * [queue] 为真时，云盘连不上就把金额先存在手机上（见 [PendingPaidStore]），
     * 补写时（[flushPendingPaid]）必须为假，否则一次失败又入队、循环不出去。
     */
    private suspend fun writePaid(
        album: Album,
        paidJpy: Int?,
        purchaseDate: String?,
        queue: Boolean,
    ): PaidUpdate {
        val record =
            when (val read = readRecord(album)) {
                RecordRead.Missing -> LinkedHashMap()
                is RecordRead.Found -> read.record.toMutableMap()
                // 读不到旧记录就别写：dlsite.json 里还有 PC 端抓来的几十个字段，
                // 拿空记录去覆盖等于把它们全删了，只能留下一个金额。
                RecordRead.Unavailable ->
                    return queueUnreachable(album, paidJpy, purchaseDate, queue)
            }
        val manual =
            (record["manual_fields"] as? List<*>).orEmpty().map { it.toString() }.toMutableSet()
        if (paidJpy == null || paidJpy <= 0) {
            record.remove("paid_jpy")
            manual.remove("paid_jpy")
        } else {
            record["paid_jpy"] = paidJpy
            manual.add("paid_jpy")
        }
        val date = purchaseDate?.trim().orEmpty()
        if (date.isEmpty()) {
            record.remove("purchase_date")
            manual.remove("purchase_date")
        } else {
            record["purchase_date"] = date
            manual.add("purchase_date")
        }
        // 空数组和「没有这个键」对 PC 的合并是同一个意思，不留下无用的空壳
        if (manual.isEmpty()) {
            record.remove("manual_fields")
        } else {
            record["manual_fields"] = manual.toList()
        }
        return when (val written = writeRecord(album, DlsiteRecord.encode(record))) {
            PaidUpdate.Unreachable -> queueUnreachable(album, paidJpy, purchaseDate, queue)
            else -> written
        }
    }

    private fun queueUnreachable(
        album: Album,
        paidJpy: Int?,
        purchaseDate: String?,
        queue: Boolean,
    ): PaidUpdate {
        // 本地专辑本来就走 App 私有索引，入队没有意义
        val folder = PendingPaidStore.folderOf(album)
        if (!queue || album !is WebDavAlbum || folder == null) {
            return PaidUpdate.Unreachable
        }
        val productId = (album.doujinMeta ?: readCachedMeta(album))?.productId.orEmpty()
        pendingPaid.note(folder, productId, paidJpy?.coerceAtLeast(0) ?: 0, purchaseDate)
        L.d("Cloud storage unreachable, queued paid amount for %s", folder)
        scheduleFlush()
        return PaidUpdate.Queued
    }

    /** 缓存里的元数据（本轮还没从云盘读过文件时用它取作品号）。 */
    private fun readCachedMeta(album: Album): DoujinMeta? = (album as? WebDavAlbum)?.doujinMeta

    /** 把待补写的金额按顺序补写回云盘：读到的旧记录仍然是「读 → 合并 → 原地 PUT 同一路径」， 不会新建文件。遇到连不上立刻停（后面的也一样写不进），剩下的留给下一轮。 */
    suspend fun flushPendingPaid(albums: Collection<Album>): Int {
        if (pendingPaid.isEmpty) {
            return 0
        }
        var saved = 0
        for (pending in pendingPaid.all()) {
            val album =
                albums.firstOrNull { candidate ->
                    candidate is WebDavAlbum &&
                        PendingPaidStore.folderOf(candidate).let { folder ->
                            folder != null &&
                                (folder == pending.folder ||
                                    (pending.productId.isNotBlank() &&
                                        candidate.doujinMeta
                                            ?.productId
                                            .equals(pending.productId, ignoreCase = true)))
                        }
                } as? WebDavAlbum
            if (album == null) {
                // 专辑不在当前曲库里（被删了/还没同步到缓存），留着等下次
                continue
            }
            when (val result = writePaid(album, pending.paidJpy, pending.date, queue = false)) {
                is PaidUpdate.Saved -> {
                    pendingPaid.remove(pending.folder)
                    album.doujinMeta = result.meta
                    saved++
                }
                PaidUpdate.Unreachable -> return saved
                else -> {
                    // 鉴权失败之类，重试也没用，留着等用户处理或下次启动
                    L.w("Pending paid amount for %s rejected", pending.folder)
                }
            }
        }
        if (saved > 0) {
            L.d("Flushed %d pending paid amounts", saved)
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

    /** 现有的 dlsite 记录。 */
    private suspend fun readRecord(album: Album): RecordRead {
        val text =
            if (album !is WebDavAlbum) {
                localDoujinStore.rawOf(album).orEmpty()
            } else {
                val dir = metadataRootUrl(album) ?: return RecordRead.Unavailable
                val (status, body) = readText("$dir/$FILE_NAME") ?: return RecordRead.Unavailable
                when {
                    status in 200..299 -> body.orEmpty()
                    status == 404 -> ""
                    else -> {
                        L.w("Cannot read dlsite.json (http %d), not writing", status)
                        return RecordRead.Unavailable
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
        if (album !is WebDavAlbum) {
            val meta = localDoujinStore.put(album, text) ?: return PaidUpdate.Rejected
            return PaidUpdate.Saved(meta)
        }
        val dir = metadataRootUrl(album) ?: return PaidUpdate.Rejected
        when (putText("$dir/$FILE_NAME", text)) {
            WriteOutcome.UNREACHABLE -> return PaidUpdate.Unreachable
            WriteOutcome.REJECTED -> return PaidUpdate.Rejected
            WriteOutcome.OK -> Unit
        }
        mutex.withLock {
            missingRoots.remove(dir)
            albumRootUrl(album)?.let { missingRoots.remove(it) }
        }
        val meta = parseDoujinJson(text) ?: return PaidUpdate.Rejected
        album.doujinMeta = meta
        onPaidSaved?.invoke()
        return PaidUpdate.Saved(meta)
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
        return true
    }

    /**
     * Fetch the albums of [library] that have no metadata yet, plus the [refreshProductIds] whose
     * cached record is renderable but outdated, [concurrency] at a time, and report progress.
     * [onSaved] fires once at the end so the caller persists the library cache a single time
     * instead of after every album. A run that is already going is not restarted.
     */
    fun fillLibrary(
        library: WebDavLibrary,
        refreshProductIds: Set<String> = emptySet(),
        concurrency: Int = CONCURRENCY,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onSaved: (filled: Int) -> Unit = {},
    ) {
        if (filling?.isActive == true) {
            return
        }
        filling =
            scope.launch {
                val pending =
                    library.albums.filter {
                        if (it !is WebDavAlbum || albumRootUrl(it) == null) {
                            false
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
                L.d("Fetching dlsite.json for ${pending.size} albums")
                val gate = Semaphore(concurrency)
                val done = AtomicInteger()
                val filled = AtomicInteger()
                coroutineScope {
                    pending.map { album ->
                        launch {
                            gate.withPermit {
                                if (loadInto(album, allowReplace = true)) {
                                    filled.incrementAndGet()
                                }
                            }
                            onProgress(done.incrementAndGet(), pending.size)
                        }
                    }
                }
                L.d("Doujin metadata filled for ${filled.get()}/${pending.size} albums")
                if (filled.get() > 0) {
                    onSaved(filled.get())
                }
            }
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
    private suspend fun readText(url: String): Pair<Int, String?>? =
        withContext(Dispatchers.IO) {
            if (Cloud139Url.isCloud139Url(url)) {
                return@withContext readTextCloud139(url)
            }
            val builder = Request.Builder().url(url).get()
            authHeader()?.let { builder.header("Authorization", it) }
            try {
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful && response.code != 404) {
                        L.d("dlsite.json unavailable at %s (http %d)", url, response.code)
                    }
                    response.code to if (response.isSuccessful) response.body?.string() else null
                }
            } catch (e: Exception) {
                L.d("Failed to fetch %s: %s", url, e.message)
                null
            }
        }

    private suspend fun readTextCloud139(virtualUrl: String): Pair<Int, String?>? {
        val (folderId, fileName) = resolveCloud139DirId(virtualUrl) ?: return null
        val entries = runCatching { cloud139Client.listAllEntries(folderId) }.getOrNull() ?: return null
        val item = entries.firstOrNull { !it.isFolder && it.name == fileName } ?: return (404 to null)
        val downloadUrl =
            runCatching { cloud139Client.getDownloadUrl(item.fileId) }.getOrNull() ?: return null
        return try {
            client.newCall(Request.Builder().url(downloadUrl).get().build()).execute().use { resp ->
                resp.code to if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            L.d("Failed to fetch Cloud139 %s: %s", virtualUrl, e.message)
            null
        }
    }

    /** 写入结局。连不上和「连上了但被拒」要分开报，提示语完全不同。 */
    private enum class WriteOutcome {
        OK,
        UNREACHABLE,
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
                    Cloud139PersonalNewWriter.UploadResult.OK -> WriteOutcome.OK
                    Cloud139PersonalNewWriter.UploadResult.UNREACHABLE -> WriteOutcome.UNREACHABLE
                    Cloud139PersonalNewWriter.UploadResult.AUTH_EXPIRED,
                    Cloud139PersonalNewWriter.UploadResult.REJECTED -> WriteOutcome.REJECTED
                }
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
                return target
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
        return if (putBytes(target, bytes)) {
            log("已写回 ${decodeSegment(dir.substringAfterLast('/'))}/$COVER_NAME")
            target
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
            val isCloud139 = Cloud139Url.isCloud139Url(url)
            val targetUrl =
                if (isCloud139) {
                    runCatching { cloud139Client.resolveVirtualUrl(url) }.getOrNull()
                        ?: return@withContext null
                } else {
                    url
                }
            val builder = Request.Builder().url(targetUrl).get()
            if (!isCloud139) {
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
        withContext(Dispatchers.IO) {
            if (Cloud139Url.isCloud139Url(url)) {
                val (folderId, fileName) = resolveCloud139DirId(url) ?: return@withContext false
                return@withContext cloud139PersonalNewWriter.uploadOrReplaceFile(
                    parentFolderId = folderId,
                    fileName = fileName,
                    bytes = bytes,
                    contentType = "image/jpeg",
                ) == Cloud139PersonalNewWriter.UploadResult.OK
            }
            val builder = Request.Builder().url(url).put(bytes.toRequestBody(JPEG_TYPE))
            authHeader()?.let { builder.header("Authorization", it) }
            try {
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        L.w("Failed to write %s (http %d)", url, response.code)
                    }
                    response.isSuccessful
                }
            } catch (e: Exception) {
                L.w(e, "Failed to write %s", url)
                false
            }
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
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val JPEG_TYPE = "image/jpeg".toMediaType()
    }
}
