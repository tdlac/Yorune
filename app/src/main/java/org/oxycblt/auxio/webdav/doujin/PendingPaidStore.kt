/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PendingPaidStore.kt is part of Auxio.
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
import org.oxycblt.auxio.detail.extra.AlbumExtraMediaResolver
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.musikr.Album
import timber.log.Timber as L

/** 一条还没写进云盘的购买记录。[amount] 为 0 表示「清除」；[date] 为空表示没有购入日期。 */
data class PendingPaid(
    val folder: String,
    val productId: String,
    val amount: Int,
    val date: String = "",
) {
    val paidJpy: Int?
        get() = amount.takeIf { it > 0 }
}

/**
 * 实付金额的待补写队列。
 *
 * 云盘（手机本机 AList）没起来的时候，`dlsite.json` 是写不进去的，但用户刚掏的钱是真的—— 让他先记在手机上，等云盘恢复再补写，比弹一句「稍后重试」有用得多。
 *
 * 只存金额和作品号，不存整份记录：补写时仍然走 [DoujinMetaLoader.updatePaid] 那条路， 读一遍云盘上的 `dlsite.json`、合并、**原地 PUT
 * 回同一个路径**。绝不能新建文件—— 同名文件在移动云盘里会落成带时间戳的副本，端上永远读旧的。
 *
 * 文件是 NDJSON，一行 `{"d":目录名,"k":作品号,"a":金额,"t":购入日期}`；先写临时文件再改名，掉电不会留半截。
 */
@Singleton
class PendingPaidStore @Inject constructor(@ApplicationContext context: Context) {

    private val file = File(context.filesDir, FILE_NAME)
    private val lock = Any()

    private var loaded = false
    private val entries = LinkedHashMap<String, PendingPaid>()

    val isEmpty: Boolean
        get() =
            synchronized(lock) {
                ensureLoaded()
                entries.isEmpty()
            }

    fun all(): List<PendingPaid> =
        synchronized(lock) {
            ensureLoaded()
            entries.values.toList()
        }

    /** 记一条待补写购买记录；同一张专辑只留最新的一次。 */
    fun note(folder: String, productId: String, amount: Int, date: String? = null) {
        if (folder.isBlank()) {
            return
        }
        synchronized(lock) {
            ensureLoaded()
            entries.remove(folder)
            entries[folder] = PendingPaid(folder, productId, amount, date?.trim().orEmpty())
            runCatching { save() }.onFailure { L.w(it, "待补写购买记录落盘失败") }
        }
    }

    fun remove(folder: String) {
        synchronized(lock) {
            ensureLoaded()
            if (entries.remove(folder) != null) {
                runCatching { save() }.onFailure { L.w(it, "待补写金额落盘失败") }
            }
        }
    }

    /** 找这张专辑的待补写金额：目录名对得上，或作品号对得上（目录被改名也认得出）。 */
    fun find(folder: String?, productId: String?): PendingPaid? {
        if (folder.isNullOrBlank() && productId.isNullOrBlank()) {
            return null
        }
        synchronized(lock) {
            ensureLoaded()
            folder
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    entries[it]?.let { hit ->
                        return hit
                    }
                }
            if (productId.isNullOrBlank()) {
                return null
            }
            return entries.values.firstOrNull {
                it.productId.isNotBlank() && it.productId.equals(productId, ignoreCase = true)
            }
        }
    }

    /** 备份恢复替换了磁盘上的 pending_paid.ndjson 后重读内存队列，防止旧内存写回覆盖恢复结果。 */
    fun reloadAfterRestore() {
        synchronized(lock) {
            entries.clear()
            loaded = false
            ensureLoaded()
        }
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
                    val folder = obj["d"] as? String ?: return@forEachLine
                    val productId = obj["k"] as? String ?: ""
                    val amount =
                        when (val raw = obj["a"]) {
                            is String -> raw.toIntOrNull()
                            is Number -> raw.toInt()
                            else -> null
                        } ?: 0
                    val date = obj["t"] as? String ?: ""
                    entries[folder] = PendingPaid(folder, productId, amount, date)
                }
            }
            .onFailure { L.w(it, "待补写金额读取失败，按空队列继续") }
    }

    private fun save() {
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        tmp.bufferedWriter().use { writer ->
            for (entry in entries.values) {
                writer.write("{\"d\":")
                writer.write(NdJson.quote(entry.folder))
                writer.write(",\"k\":")
                writer.write(NdJson.quote(entry.productId))
                writer.write(",\"a\":")
                writer.write(entry.amount.toString())
                if (entry.date.isNotBlank()) {
                    writer.write(",\"t\":")
                    writer.write(NdJson.quote(entry.date))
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

    companion object {
        /**
         * 作品目录名（`dlsite.json` 所在那一层）。曲目常在「正篇」「特典」这类子目录里， 只取曲目父目录会把同一部作品认成两张，所以按
         * [DoujinMetaLoader.metadataRootUrl] 同一条 规则往上找最近一个带作品号的祖先。非 http(s) 的本地专辑返回 null（不走待补写队列）。
         */
        fun folderOf(album: Album): String? {
            val uri = album.songs.firstOrNull()?.uri ?: return null
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                return null
            }
            val dir = uri.toString().substringBeforeLast('/').trimEnd('/')
            val segments = dir.split('/')
            for (index in segments.indices.reversed()) {
                val segment = segments[index]
                if (segment.isNotBlank() && RjCodeExtractor.extractFromText(segment) != null) {
                    return segment
                }
            }
            val parent = dir.substringAfterLast('/')
            if (AlbumExtraMediaResolver.isDiscSubDir(parent)) {
                return dir.substringBeforeLast('/').trimEnd('/').substringAfterLast('/').takeIf {
                    it.isNotBlank()
                }
            }
            return parent.takeIf { it.isNotBlank() }
        }

        const val FILE_NAME = "pending_paid.ndjson"
    }
}
