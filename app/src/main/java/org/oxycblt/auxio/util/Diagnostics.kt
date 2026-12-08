/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Diagnostics.kt is part of Auxio.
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
 
package org.oxycblt.auxio.util

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.preference.PreferenceManager
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.oxycblt.auxio.BuildConfig
import timber.log.Timber as L

/**
 * Everything needed to answer "what actually happened the last time this app died".
 *
 * Logcat is gone by the time a bug is reported and [android.util.Log] cannot be read back
 * afterwards, so the interesting lines are mirrored to `filesDir/logs`. A single file per app
 * version keeps old versions' output out of the way, and the session marker records how the
 * previous process stopped, which is the only signal available when a process is killed without
 * running any of our code.
 */
object Diagnostics {
    /** Prefix of every log file written by this object. */
    private const val LOG_PREFIX = "auxio"

    /** How much the current session may grow before it is dropped on the next startup. */
    private const val MAX_LOG_BYTES = 4L * 1024 * 1024

    /** How many per-version logs to keep once newer versions take over. */
    private const val MAX_LOG_FILES = 5

    /** How many stack frames a throwable chain contributes before the rest is dropped. */
    private const val MAX_FRAMES = 48

    /** Name of the marker describing the currently running session. */
    private const val SESSION_NAME = "session.txt"

    /** Written in place of any preference value that looks like a secret. */
    private const val REDACTED = "<redacted>"

    /** Keys matching this never reach an export; matching is case-insensitive. */
    private val SECRET_KEY_PARTS = listOf("password", "token", "secret", "username")

    private val queue = LinkedBlockingQueue<String>()
    private val drainLock = Any()

    @Volatile private var writer: BufferedWriter? = null
    @Volatile private var writerStarted = false

    /**
     * How the session before this one stopped. Only knowable at startup: the marker on disk
     * describes whatever is running right now once [install] has written a fresh one.
     */
    @Volatile private var previousSession = "未记录（诊断系统未启动）"

    /** @return The directory holding this app's diagnostic logs. Created if missing. */
    fun logDir(context: Context): File {
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Start mirroring Timber output to disk, record how the previous session ended, and take over
     * uncaught exceptions. Call once, as early as possible.
     *
     * A broken logger must never become the bug it is supposed to catch, so anything that fails
     * here is reported to logcat only.
     */
    fun install(app: Application) {
        try {
            val dir = logDir(app)
            val current = File(dir, "$LOG_PREFIX-${BuildConfig.VERSION_NAME}.txt")
            prune(dir, current)
            val previous = readMarker(File(dir, SESSION_NAME))
            previousSession = describePreviousSession(previous)
            open(current)
            startWriter()
            L.plant(FileLogTree())
            L.i("---------- Auxio ${BuildConfig.VERSION_NAME} 会话开始 ----------")
            L.i("上一次会话：$previousSession")
            writeMarker(
                File(dir, SESSION_NAME),
                "started=${System.currentTimeMillis()} state=background exited=-",
            )
            app.registerActivityLifecycleCallbacks(SessionMarker(File(dir, SESSION_NAME)))
            installCrashHandler()
        } catch (e: Exception) {
            Log.e("AuxioDiagnostics", "Diagnostics are unavailable", e)
        }
    }

    /**
     * Write the logs, device information, and a redacted copy of the settings into [output] as a
     * zip. Suitable for [Context.getContentResolver] streams pointing at a user-picked file.
     *
     * @return True if the archive was written completely.
     */
    fun export(context: Context, output: OutputStream): Boolean {
        return try {
            ZipOutputStream(output).use { zip ->
                putEntry(zip, "device_info.txt", deviceInfo(context))
                putEntry(zip, "settings.txt", redactedSettings(context))
                val logs = logDir(context).listFiles() ?: arrayOf()
                for (log in logs.sortedBy { it.name }) {
                    if (!log.isFile) {
                        continue
                    }
                    putEntry(zip, "logs/${log.name}", log.readTextOrPlaceholder())
                }
            }
            true
        } catch (e: Exception) {
            L.e(e, "Unable to write diagnostics archive")
            runCatching { output.close() }
            false
        }
    }

    /** @return A short, human-readable description of the device and build. */
    fun deviceInfo(context: Context): String {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return buildString {
            appendLine("导出时间: $now")
            appendLine("应用版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("应用包名: ${BuildConfig.APPLICATION_ID}")
            appendLine("调试构建: ${BuildConfig.DEBUG}")
            appendLine("制造商: ${Build.MANUFACTURER}")
            appendLine("品牌: ${Build.BRAND}")
            appendLine("型号: ${Build.MODEL}")
            appendLine("设备: ${Build.DEVICE}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("指纹: ${Build.FINGERPRINT}")
            appendLine("语言: ${Locale.getDefault()}")
            appendLine("上一次会话: $previousSession")
            append("外部存储可用: ${context.externalCacheDir?.usableSpace ?: -1} 字节")
        }
    }

    /**
     * Dump the default shared preferences, masking anything that looks like a credential so the
     * archive can be handed to someone else without leaking the WebDAV account.
     */
    private fun redactedSettings(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return buildString {
            appendLine("说明：值为 $REDACTED 的条目是凭据，导出时有意打码；本包仍含服务器地址，以及日志里每个封面与特典的完整 URL，转交他人前请自行确认。")
            for ((key, value) in prefs.all.toSortedMap()) {
                val secret = SECRET_KEY_PARTS.any { key.lowercase(Locale.US).contains(it) }
                appendLine("$key=${if (secret) REDACTED else value}")
            }
        }
    }

    private fun putEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(StandardCharsets.UTF_8))
        zip.closeEntry()
    }

    private fun File.readTextOrPlaceholder(): String =
        runCatching { readText(StandardCharsets.UTF_8) }.getOrElse { "<无法读取：$it>" }

    /** Drop an oversized log and any files older than the ones we agreed to keep. */
    private fun prune(dir: File, current: File) {
        if (current.length() > MAX_LOG_BYTES) {
            // Truncating instead of rotating: the cap exists to bound disk, not history.
            runCatching { current.delete() }
        }
        val logs =
            dir.listFiles { file ->
                    file.isFile &&
                        file.name.startsWith("$LOG_PREFIX-") &&
                        file.name.endsWith(".txt")
                }
                ?.sortedByDescending { it.lastModified() } ?: return
        for (stale in logs.drop(MAX_LOG_FILES)) {
            runCatching { stale.delete() }
        }
    }

    private fun open(file: File) {
        writer =
            BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), StandardCharsets.UTF_8))
    }

    private fun startWriter() {
        if (writerStarted) {
            return
        }
        writerStarted = true
        Thread {
                var sinceFlush = 0
                while (true) {
                    val line = queue.take()
                    synchronized(drainLock) {
                        val sink = writer
                        if (sink != null) {
                            sink.write(line)
                            sink.write("\n")
                        }
                    }
                    sinceFlush += 1
                    // Flushing on an empty queue keeps a burst cheap while still leaving the disk a
                    // chance to catch up before the process disappears.
                    if (queue.isEmpty() || sinceFlush >= 200) {
                        synchronized(drainLock) { runCatching { writer?.flush() } }
                        sinceFlush = 0
                    }
                }
            }
            .apply {
                isDaemon = true
                name = "AuxioDiagnostics"
                start()
            }
    }

    private fun enqueue(text: String) {
        val timestamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        queue.add("$timestamp $text")
    }

    /** Write [text] before returning, for the case where the process is about to die. */
    private fun writeNow(text: String) {
        enqueue(text)
        val sink = writer ?: return
        val remaining = mutableListOf<String>()
        while (true) {
            val line = queue.poll() ?: break
            remaining.add(line)
        }
        synchronized(drainLock) {
            for (line in remaining) {
                sink.write(line)
                sink.write("\n")
            }
            runCatching { sink.flush() }
        }
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            writeNow("FATAL 线程 ${thread.name}：未捕获异常\n${stackTraceOf(throwable, full = true)}")
            // Hand back over so the framework still does whatever it would have done.
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** A Timber [timber.log.Timber.Tree] that mirrors everything at debug priority and above. */
    private class FileLogTree : L.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (priority < Log.DEBUG) {
                return
            }
            val text =
                StringBuilder()
                    .append(priorityMarker(priority))
                    .append('/')
                    .append(tag ?: "Auxio")
                    .append(": ")
                    .append(message)
            if (t != null) {
                text.append('\n').append(stackTraceOf(t, full = false))
            }
            enqueue(text.toString())
        }

        private fun priorityMarker(priority: Int) =
            when (priority) {
                Log.VERBOSE -> "V"
                Log.DEBUG -> "D"
                Log.INFO -> "I"
                Log.WARN -> "W"
                else -> "E"
            }
    }

    /**
     * Render a throwable chain, cutting it off after [MAX_FRAMES] frames. Fatal traces get the full
     * budget; ordinary logging keeps more room for the lines that follow.
     */
    private fun stackTraceOf(t: Throwable, full: Boolean): String {
        val budget = if (full) MAX_FRAMES else MAX_FRAMES / 2
        val out = StringBuilder()
        var frames = 0
        var trimmed = 0
        for (line in Log.getStackTraceString(t).lineSequence()) {
            if (line.startsWith("at ")) {
                if (frames >= budget) {
                    trimmed += 1
                    continue
                }
                frames += 1
            }
            out.append(line).append('\n')
        }
        if (trimmed > 0) {
            out.append("\tat ... ($trimmed 帧已裁剪)\n")
        }
        return out.toString()
    }

    /** Track whether the current process was visible when it stopped writing. */
    private class SessionMarker(private val file: File) : Application.ActivityLifecycleCallbacks {
        private var visible = 0

        override fun onActivityStarted(activity: Activity) {
            if (visible == 0) {
                update("foreground")
            }
            visible += 1
        }

        override fun onActivityStopped(activity: Activity) {
            visible -= 1
            if (visible == 0) {
                update("background")
            }
        }

        override fun onActivityDestroyed(activity: Activity) {
            // Only a finishing activity means the user is done with this process; a destroyed but
            // not finishing activity is a configuration change.
            if (activity.isFinishing) {
                update("foreground", exited = System.currentTimeMillis())
            }
        }

        private fun update(state: String, exited: Long? = null) {
            val started = field("started") ?: System.currentTimeMillis()
            writeMarker(
                file,
                "started=$started state=$state exited=${exited ?: field("exited") ?: "-"}",
            )
        }

        private fun field(name: String): Long? =
            runCatching {
                    file
                        .readText(StandardCharsets.UTF_8)
                        .split(' ')
                        .firstOrNull { it.startsWith("$name=") }
                        ?.substringAfter('=')
                        ?.takeIf { it != "-" }
                        ?.toLong()
                }
                .getOrNull()

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    private fun writeMarker(file: File, content: String) {
        runCatching { file.writeText(content, StandardCharsets.UTF_8) }
    }

    /** @return The marker's fields, or null when no previous session left a record. */
    private fun readMarker(file: File): Map<String, String>? {
        val text = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return null
        val fields =
            text.trim().split(' ').mapNotNull { part ->
                val index = part.indexOf('=')
                if (index < 0) {
                    null
                } else {
                    part.substring(0, index) to part.substring(index + 1)
                }
            }
        return if (fields.isEmpty()) null else fields.toMap()
    }

    private fun describePreviousSession(marker: Map<String, String>?): String {
        if (marker == null) {
            return "没有记录（首次运行，或日志目录被清理过）"
        }
        val exited = marker["exited"] ?: "-"
        if (exited != "-") {
            return "正常结束（退出时刻 $exited）"
        }
        return when (marker["state"]) {
            "foreground" -> "在前台戛然而止。本文件若没有紧跟着的 FATAL 段落，说明进程是被系统或 native 层杀掉的"
            else -> "在后台戛然而止，通常是系统回收内存，未必是缺陷"
        }
    }
}
