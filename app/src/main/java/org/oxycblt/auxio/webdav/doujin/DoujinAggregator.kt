/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinAggregator.kt is part of Auxio.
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

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import org.oxycblt.auxio.detail.albumCharacterNames
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.model.AlbumImpl

/**
 * Circle level aggregations computed over the albums Auxio already holds, so no second database is
 * needed. Works on [Album]s whose [WebDavAlbum.doujinMeta] has been filled; albums without it are
 * skipped rather than counted as a zero spend circle.
 */
object DoujinAggregator {

    /**
     * 本地曲库的记录来源。云端专辑自己带着 [WebDavAlbum.doujinMeta]，本地专辑没有这个字段 （musikr 的 Album 是只读模型、且模块不能反向依赖
     * app），记录只能从这份私有索引里按 文件夹查。由 [org.oxycblt.auxio.music.MusicRepositoryImpl] 在启动时挂上。
     */
    @Volatile internal var localStore: LocalDoujinStore? = null

    /** 还没写回云盘的实付金额。云盘没起来时记在这里，读的时候叠加上去——不然用户刚记下的钱 在自己机器上反而看不见，要等云盘恢复才「出现」。 */
    @Volatile internal var pendingPaid: PendingPaidStore? = null

    /**
     * 手机手改的三个字段（实付/购入日/系列归属）的独立叠加层。读取时盖在云盘最新底稿上，
     * 替代旧方案「整条快照写进 LocalDoujinStore 遮蔽云盘」。由仓库启动时挂上。
     */
    @Volatile internal var manualOverrides: ManualOverrideStore? = null

    /** 无底稿专辑按 productId 缓存最小 DoujinMeta 种子，避免热路径反复 JSON 编解码。 */
    private val minimalMetaCache = ConcurrentHashMap<String, DoujinMeta>()

    fun metaOf(album: Album?): DoujinMeta? {
        if (album == null) {
            return null
        }
        val base =
            (album as? WebDavAlbum)?.doujinMeta
                ?: localStore?.lookup(album)
                ?: (album as? AlbumImpl)?.sidecarMetadata as? DoujinMeta
        if (base == null) {
            return synthesizeFromManualOverride(album)
        }
        // 若该专辑已存在新版 ManualOverride，由 Overlay 权威接管，不再叠旧版 PendingPaid，
        // 避免离线仅改系列归属时，待补写队列里的占位 amount=0 把底稿原有实付金额抹成 null。
        val override = findManualOverride(album, base.productId)
        return if (override != null) {
            applyManualOverride(base, override)
        } else {
            withPendingPaid(album, base)
        }
    }

    private fun findManualOverride(album: Album, productId: String?): ManualOverride? {
        val store = manualOverrides ?: return null
        if (store.isEmpty) {
            return null
        }
        val folder = localStore?.folderKey(album) ?: PendingPaidStore.folderOf(album)
        return store.find(folder, productId)
    }

    /**
     * 把用户手改字段盖到底稿上。只有 [ManualOverride.fields] 里列出的字段才覆盖，
     * 空值表示用户主动清空（盖掉底稿旧值），未列出的字段完全沿用底稿。
     */
    private fun applyManualOverride(meta: DoujinMeta, override: ManualOverride): DoujinMeta {
        var result = meta
        if (ManualOverrideStore.FIELD_PAID in override.fields) {
            result = result.copy(paidJpy = override.paidJpy)
        }
        if (ManualOverrideStore.FIELD_DATE in override.fields) {
            result = result.copy(purchaseDate = override.purchaseDate)
        }
        if (ManualOverrideStore.FIELD_SERIES in override.fields) {
            result = result.copy(seriesOverride = override.seriesOverride)
        }
        return result
    }

    /**
     * 尚未抓取过任何 `dlsite.json` 底稿的专辑，直接从 Overlay 内存合成最小展示记录，
     * 不再往 `LocalDoujinStore` 写空壳，避免日后 PC 补齐云盘底稿时被空壳遮蔽。
     */
    private fun synthesizeFromManualOverride(album: Album): DoujinMeta? {
        val store = manualOverrides ?: return null
        if (store.isEmpty) {
            return null
        }
        val folder = localStore?.folderKey(album) ?: PendingPaidStore.folderOf(album)
        val override = store.find(folder, null) ?: return null
        val productId =
            override.productId.ifBlank {
                (PendingPaidStore.folderOf(album) ?: folder.orEmpty())
                    .let { RjCodeExtractor.extractFromText(it) }
                    .orEmpty()
            }
        if (productId.isBlank()) {
            return null
        }
        val normalizedId = productId.uppercase()
        val seed =
            minimalMetaCache[normalizedId]
                ?: parseDoujinJson(DlsiteRecord.encode(mapOf("product_id" to productId)))
                    ?.also { minimalMetaCache[normalizedId] = it }
                ?: return null
        return applyManualOverride(seed, override)
    }

    /** 这张专辑的手改是不是还躺在待补写队列里（界面据此标「待同步」）。 */
    fun isPaidPending(album: Album?): Boolean {
        if (album == null) {
            return false
        }
        val store = pendingPaid ?: return false
        val productId =
            (album as? WebDavAlbum)?.doujinMeta?.productId
                ?: findManualOverride(album, null)?.productId
        val localKey = localStore?.folderKey(album)
        val legacyFolder = PendingPaidStore.folderOf(album)
        return (localKey != null && store.find(localKey, null) != null) ||
            store.find(legacyFolder, productId) != null
    }

    private fun withPendingPaid(album: Album, meta: DoujinMeta): DoujinMeta {
        val store = pendingPaid ?: return meta
        val pending = store.find(PendingPaidStore.folderOf(album), meta.productId) ?: return meta
        if (pending.paidJpy == meta.paidJpy) {
            return meta
        }
        return meta.copy(paidJpy = pending.paidJpy)
    }

    /** 专辑标题：有 DLsite 记录时用正式作品名，裸目录才不至于一直顶着 RJ 号。 */
    fun displayName(album: Album, context: Context): String =
        metaOf(album)?.title.orEmpty().trim().ifEmpty { album.name.resolve(context) }

    /** 官方社团名（原社团优先、非翻译组贩卖社团兜底）；无有效社团返回 null，交由调用方回退。 */
    fun circleOf(album: Album?): String? {
        val meta = metaOf(album) ?: return null
        return meta.effectiveCircle.takeIf { it.isNotEmpty() }
    }

    /**
     * 聚合与统计口径的有效社团名：优先取 [DoujinMeta.effectiveCircle]，若历史本地记录未反查出原社团
     * （如旧压缩包记录 `orig_circle=""` 且卖方为翻译组），则回退至曲库已识别的非占位 `albumArtist`。
     */
    fun effectiveCircleOf(album: Album?, context: Context): String {
        if (album == null) return ""
        val fromMeta = metaOf(album)?.effectiveCircle.orEmpty()
        if (fromMeta.isNotEmpty()) return fromMeta
        val fromArtist =
            (album as? WebDavAlbum)?.albumArtist?.name?.resolve(context)?.trim().orEmpty()
        return if (isPlaceholderCircleName(fromArtist)) "" else fromArtist
    }

    /** 与 [effectiveCircleOf] 同口径的归一化社团分组键。 */
    fun effectiveCircleKeyOf(album: Album?, context: Context): String {
        if (album == null) return ""
        val metaKey = metaOf(album)?.groupKey.orEmpty()
        if (metaKey.isNotEmpty()) return metaKey
        val fallback = effectiveCircleOf(album, context)
        return if (fallback.isEmpty()) "" else normalizeCircleKey(fallback)
    }

    /** 官方 CV 名单（DLsite voice_by），按仓库既有分隔符拆成一人一条；无记录返回空表。 */
    fun cvsOf(album: Album?): List<String> {
        val meta = metaOf(album) ?: return emptyList()
        return splitCvNames(meta.cv)
    }

    /**
     * 曲目的作品级副标题：这个位置按 CV（声优）识别并展示，而不是作品名。
     *
     * 作品名里常带【扭曲的爱】这类系列/副题片段，曾被误当成副标题的主信息；但它是标题字段， 不是这个位置该显示的内容。真正的 CV 在 [DoujinMeta.cv]（来自 DLsite 的
     * voice_by）， 人物名 [albumCharacterNames] 是另一个维度——两者都可能非空，因此不能用 else-if 让其一 挤掉另一个。这里 CV
     * 优先、人物名次之，再补社团；三者皆无才回退到文件夹名派生的 [fallback]。
     *
     * 抓取写回后 dlsite.json 挂在同一个专辑实例上，显示层只读这里的正式信息，不再暴露文件夹名 兜底值。曲名（主标题）保持轨名不变——dlsite.json 不含逐轨曲名，且
     * Name.raw 不可原地改。
     */
    fun dlsiteSubtitle(context: Context, song: Song, fallback: String): String {
        val meta = metaOf(song.album) ?: return fallback
        val cv = meta.cv.joinToString(" / ").trim()
        val characters = meta.albumCharacterNames.joinToString("・").trim()
        val circle = meta.effectiveCircle
        val parts = linkedMapOf<String, String>()
        if (cv.isNotEmpty()) parts["cv"] = cv
        if (characters.isNotEmpty()) parts["characters"] = characters
        if (circle.isNotEmpty()) parts["circle"] = circle
        return parts.values.joinToString(" · ").ifBlank { fallback }
    }

    /** Albums that have a DLsite record, grouped by the circle they were bought from. */
    fun groupByCircle(albums: Collection<Album>): Map<String, List<Album>> =
        albums.filter { metaOf(it) != null }.groupBy { metaOf(it)!!.groupKey }

    /** How many works of this circle are in the library, including the album itself. */
    fun circleAlbumCount(albums: Collection<Album>, groupKey: String): Int =
        albums.count { metaOf(it)?.groupKey == groupKey }

    /**
     * JPY spent on one circle. [DoujinMeta.spendJpy] falls back to the list price, so a circle with
     * unrecorded purchases still contributes its cover price and [CircleStats.estimated] says so.
     */
    fun circleStats(albums: Collection<Album>, groupKey: String): CircleStats {
        var spend = 0
        var counted = 0
        var estimated = 0
        for (album in albums) {
            val meta = metaOf(album) ?: continue
            if (meta.groupKey != groupKey) {
                continue
            }
            val price = meta.spendJpy ?: continue
            spend += price
            counted += 1
            if (meta.spendIsEstimated) {
                estimated += 1
            }
        }
        return CircleStats(spendJpy = spend, pricedAlbums = counted, estimatedAlbums = estimated)
    }

    data class CircleStats(val spendJpy: Int, val pricedAlbums: Int, val estimatedAlbums: Int) {
        /** True when at least one work's price is the list price rather than a recorded payment. */
        val hasEstimate: Boolean
            get() = estimatedAlbums > 0
    }
}
