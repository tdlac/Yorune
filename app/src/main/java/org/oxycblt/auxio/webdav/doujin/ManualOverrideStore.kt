/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ManualOverrideStore.kt is part of Auxio.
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
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.musikr.Album
import timber.log.Timber as L

/**
 * 用户在手机上手改的三个字段的独立叠加层：`paid_jpy`、`purchase_date`、`series_override`。
 *
 * 这三个字段住在云盘 `dlsite.json` 里，由 PC 母本的 `PROTECTED_KEYS` 保护。手机以前把它们和整份
 * 记录一起写进 [LocalDoujinStore]，导致那一部作品的整条快照永久遮蔽云盘新底稿（PC 之后补的
 * 人物介绍/阅读分块/语言版再也进不来）。现在手改只落这份 Overlay，读取时在 [DoujinAggregator]
 * 里以「云盘最新底稿 + 这三个手改字段」动态叠加，云盘更新照常生效。
 *
 * 三态语义（[fields] 记录哪些字段被用户改过）：
 * - 字段不在 [fields] 里 = 从未改过，完全沿用底稿。
 * - 字段在 [fields] 里但值为空 = 用户主动清空，盖掉底稿里的旧值（防止云盘同步后旧值复活）。
 * - 字段在 [fields] 里且值非空 = 用户设的值，盖掉底稿。
 * 这个区分是必需的：只靠「值为空」无法分辨「清空」与「未覆盖」，就无法正确盖掉底稿。
 *
 * 键与 [LocalDoujinStore.folderKey] 一致（同一部作品的目录键）；[find] 在目录改名后用
 * productId 兜底匹配，与 [PendingPaidStore] 的认领规则相同。
 *
 * 文件是 NDJSON，一行 `{"k":目录键,"j":作品号,"f":"p,d,s","p":金额,"d":日期,"s":系列名}`；
 * `f` 列出被覆盖的字段，值键只在非空时出现。先写临时文件再改名，掉电不会留下半截。
 */
@Singleton
class ManualOverrideStore @Inject constructor(@ApplicationContext context: Context) {

    private class Snapshot(
        val byFolder: Map<String, ManualOverride>,
        val byProductId: Map<String, ManualOverride>,
    )

    private val file = File(context.filesDir, FILE_NAME)
    private val lock = Any()

    private var loaded = false
    private val entries = LinkedHashMap<String, ManualOverride>()
    @Volatile private var snapshot: Snapshot? = null

    private fun currentSnapshot(): Snapshot {
        snapshot?.let { return it }
        synchronized(lock) {
            snapshot?.let { return it }
            ensureLoaded()
            return rebuildSnapshotLocked()
        }
    }

    private fun rebuildSnapshotLocked(): Snapshot {
        val byFolder = LinkedHashMap<String, ManualOverride>(entries.size)
        val byProductId = HashMap<String, ManualOverride>(entries.size)
        for ((k, v) in entries) {
            byFolder[k] = v
            val pid = v.productId.trim()
            if (pid.isNotEmpty()) {
                byProductId.putIfAbsent(pid.uppercase(), v)
            }
        }
        return Snapshot(byFolder = byFolder, byProductId = byProductId).also { snapshot = it }
    }

    val isEmpty: Boolean
        get() = currentSnapshot().byFolder.isEmpty()

    fun all(): List<ManualOverride> = currentSnapshot().byFolder.values.toList()

    /** 记一条手改覆盖；三个字段都没被覆盖时删除该条。 */
    fun put(
        album: Album,
        folder: String,
        paidJpy: Int?,
        purchaseDate: String,
        seriesOverride: String,
        fields: Set<String>,
    ) {
        if (folder.isBlank()) {
            return
        }
        synchronized(lock) {
            ensureLoaded()
            if (fields.isEmpty()) {
                entries.remove(folder)
            } else {
                entries[folder] =
                    ManualOverride(
                        folder = folder,
                        productId = productIdOf(album, folder),
                        paidJpy = paidJpy,
                        purchaseDate = purchaseDate,
                        seriesOverride = seriesOverride,
                        fields = fields,
                    )
            }
            rebuildSnapshotLocked()
            runCatching { save() }.onFailure { L.w(it, "手改字段 Overlay 落盘失败") }
        }
    }

    fun remove(folder: String) {
        synchronized(lock) {
            ensureLoaded()
            if (entries.remove(folder) != null) {
                rebuildSnapshotLocked()
                runCatching { save() }.onFailure { L.w(it, "手改字段 Overlay 删除失败") }
            }
        }
    }

    /**
     * 按目录键或作品号找覆盖：目录被改名也认得出。
     * 注意金额 0 是有效覆盖值，不能用 truthy 判断过滤。
     * 读路径完全无锁且双 O(1)，适合在列表滚动与聚合热路径高频调用。
     */
    fun find(folder: String?, productId: String?): ManualOverride? {
        if (folder.isNullOrBlank() && productId.isNullOrBlank()) {
            return null
        }
        val snap = currentSnapshot()
        if (snap.byFolder.isEmpty()) {
            return null
        }
        folder?.takeIf { it.isNotBlank() }?.let { snap.byFolder[it]?.let { return it } }
        val cleanPid = productId?.trim()
        if (cleanPid.isNullOrEmpty()) {
            return null
        }
        return snap.byProductId[cleanPid.uppercase()]
    }

    private fun productIdOf(album: Album, folder: String): String =
        (album as? WebDavAlbum)?.doujinMeta?.productId.orEmpty().ifBlank {
            RjCodeExtractor.extractFromText(PendingPaidStore.folderOf(album) ?: folder).orEmpty()
        }

    private fun ensureLoaded() {
        if (loaded) {
            return
        }
        loaded = true
        if (!file.isFile) {
            return
        }
        runCatching {
                file.forEachLine { line ->
                    if (line.isBlank()) {
                        return@forEachLine
                    }
                    val obj = NdJson.parseObject(line)
                    val folder = obj["k"] as? String ?: return@forEachLine
                    val fieldFlags =
                        (obj["f"] as? String).orEmpty().split(',').filter { it.isNotBlank() }.toSet()
                    val paidJpy =
                        when (val raw = obj["p"]) {
                            is String -> raw.toIntOrNull()
                            is Number -> raw.toInt()
                            else -> null
                        }
                    entries[folder] =
                        ManualOverride(
                            folder = folder,
                            productId = obj["j"] as? String ?: "",
                            paidJpy = paidJpy,
                            purchaseDate = obj["d"] as? String ?: "",
                            seriesOverride = obj["s"] as? String ?: "",
                            fields = fieldFlags,
                        )
                }
            }
            .onFailure { L.w(it, "手改字段 Overlay 读取失败，按空继续") }
    }

    private fun save() {
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        tmp.bufferedWriter().use { writer ->
            for (entry in entries.values) {
                writer.write("{\"k\":")
                writer.write(NdJson.quote(entry.folder))
                writer.write(",\"j\":")
                writer.write(NdJson.quote(entry.productId))
                writer.write(",\"f\":")
                writer.write(NdJson.quote(entry.fields.sorted().joinToString(",")))
                if (FIELD_PAID in entry.fields && entry.paidJpy != null) {
                    writer.write(",\"p\":")
                    writer.write(entry.paidJpy.toString())
                }
                if (FIELD_DATE in entry.fields && entry.purchaseDate.isNotBlank()) {
                    writer.write(",\"d\":")
                    writer.write(NdJson.quote(entry.purchaseDate))
                }
                if (FIELD_SERIES in entry.fields && entry.seriesOverride.isNotBlank()) {
                    writer.write(",\"s\":")
                    writer.write(NdJson.quote(entry.seriesOverride))
                }
                writer.write("}\n")
            }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                throw IllegalStateException("无法替换 $FILE_NAME")
            }
        }
    }

    /** 备份恢复后重新从磁盘读取。 */
    fun reloadAfterRestore() {
        synchronized(lock) {
            entries.clear()
            loaded = false
            snapshot = null
            ensureLoaded()
            rebuildSnapshotLocked()
        }
    }

    companion object {
        const val FILE_NAME = "manual_overrides.ndjson"
        const val FIELD_PAID = "p"
        const val FIELD_DATE = "d"
        const val FIELD_SERIES = "s"
    }
}

/**
 * 一条手改覆盖。[fields] 决定哪些字段生效；字段值本身可以为空，表示用户主动清空该字段。
 */
data class ManualOverride(
    val folder: String,
    val productId: String,
    val paidJpy: Int?,
    val purchaseDate: String,
    val seriesOverride: String,
    val fields: Set<String>,
)
