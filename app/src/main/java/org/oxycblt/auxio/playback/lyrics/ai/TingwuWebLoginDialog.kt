/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * TingwuWebLoginDialog.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.oxycblt.auxio.R

/**
 * 通义听悟内置 WebView 登录弹窗（参考 [org.oxycblt.auxio.webdav.cloud139.Cloud139WebLoginDialog]）。
 *
 * 打开 `https://tingwu.aliyun.com/home`，登录成功后自动通过 [CookieManager] 提取
 * `login_aliyunid_ticket` / `aliyungm_t` 及完整域名 Cookie 与当前 UA 并保存到 [SubtitleAiSettings]；
 * 同时提供「手动粘贴 Cookie」入口作为兜底。
 */
object TingwuWebLoginDialog {
    private const val LOGIN_URL = "https://tingwu.aliyun.com/home"
    private const val TINGWU_COOKIE_HOST = "tingwu.aliyun.com"
    private const val MAX_MANUAL_COOKIE_LENGTH = 16_384
    private val COOKIE_NAME_RE = Regex("^[A-Za-z0-9!#$%&'*+\\-.^_`|~]{1,128}$")
    private val ALLOWED_COOKIE_NAMES =
        setOf(
            "login_aliyunid_ticket",
            "aliyungm_t",
            "login_aliyunid_pk",
            "login_aliyunid_pks",
            "login_aliyunid_sc",
            "login_aliyunid",
            "login_current_pk",
            "hssid",
            "cna",
            "tfstk",
            "isg",
            "l",
            "x5sec",
            "acw_tc",
            "XSRF-TOKEN",
            "JSESSIONID",
            "csrf_token",
            "_tb_token_",
        )
    private val ALLOWED_COOKIE_PREFIXES =
        listOf("login_aliyunid", "aliyun_", "tingwu_", "tw_", "ssxmod_", "csrf")

    internal fun isAllowedTingwuCookieName(name: String): Boolean {
        if (!COOKIE_NAME_RE.matches(name)) return false
        if (name in ALLOWED_COOKIE_NAMES) return true
        val lower = name.lowercase()
        return ALLOWED_COOKIE_PREFIXES.any { lower.startsWith(it) }
    }

    internal fun parseManualCookies(raw: String): List<TingwuCookieEntry> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_MANUAL_COOKIE_LENGTH) return emptyList()
        val dedup = LinkedHashMap<String, TingwuCookieEntry>()
        for (pair in trimmed.split(';')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val name = pair.substring(0, idx).trim()
            val value = pair.substring(idx + 1).trim()
            if (!isAllowedTingwuCookieName(name)) continue
            if (value.any { it.code < 0x20 || it.code == 0x7F }) continue
            dedup[name] =
                TingwuCookieEntry(
                    name = name,
                    value = value,
                    domain = TINGWU_COOKIE_HOST,
                    path = "/",
                )
        }
        return dedup.values.toList()
    }
    private const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val COOKIE_URLS =
        listOf(
            "https://tingwu.aliyun.com",
            "https://tingwu.aliyun.com/home",
            "https://aliyun.com",
            "https://account.aliyun.com",
        )

    private val ALLOWED_LOGIN_DOMAINS =
        listOf(
            "aliyun.com",
            "alicdn.com",
            "alipay.com",
            "taobao.com",
            "tmall.com",
            "dingtalk.com",
            "alibaba.com",
            "alibabagroup.com",
            "mmstat.com",
        )

    private fun isAllowedLoginHost(host: String): Boolean =
        ALLOWED_LOGIN_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }

    fun clearWebViewCookies() {
        runCatching {
            CookieManager.getInstance().apply {
                removeAllCookies(null)
                flush()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    fun show(
        context: Context,
        settings: SubtitleAiSettings,
        onLoginSuccess: () -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        val dm = context.resources.displayMetrics
        val dp = dm.density
        val webViewHeight =
            minOf((520 * dp).toInt(), (dm.heightPixels * 0.58f).toInt())
                .coerceAtLeast((200 * dp).toInt())

        val container =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
            }

        var desktopMode = true

        val topBar =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            }
        val modeToggleBtn =
            MaterialButton(
                    context,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle,
                )
                .apply {
                    text = context.getString(R.string.lbl_web_switch_mobile)
                    textSize = 12f
                    minHeight = (32 * dp).toInt()
                    minimumHeight = (32 * dp).toInt()
                    setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
                }
        topBar.addView(modeToggleBtn)
        container.addView(topBar)

        val progressBar =
            ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                layoutParams =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (3 * dp).toInt(),
                    )
            }
        container.addView(progressBar)

        val webView =
            WebView(context).apply {
                layoutParams =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        webViewHeight,
                    )
                isFocusable = true
                isFocusableInTouchMode = true
                setOnTouchListener { v, event ->
                    if (event.action == MotionEvent.ACTION_DOWN && !v.hasFocus()) {
                        v.requestFocus()
                    }
                    false
                }
            }
        container.addView(webView)

        val ws = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.databaseEnabled = true
        ws.useWideViewPort = true
        ws.loadWithOverviewMode = true
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        ws.userAgentString = DESKTOP_USER_AGENT

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        val handler = Handler(Looper.getMainLooper())
        var captured = false
        var dialogRef: AlertDialog? = null

        fun cleanup(dialog: AlertDialog?) {
            handler.removeCallbacksAndMessages(null)
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
            dialog?.dismiss()
        }

        fun tryCaptureCookies(): Boolean {
            if (captured) return true
            val merged = LinkedHashMap<String, TingwuCookieEntry>()
            for (url in COOKIE_URLS) {
                val raw = runCatching { cm.getCookie(url) }.getOrNull() ?: continue
                for (pair in raw.split(';')) {
                    val idx = pair.indexOf('=')
                    if (idx <= 0) continue
                    val name = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    if (!isAllowedTingwuCookieName(name)) continue
                    if (value.any { it.code < 0x20 || it.code == 0x7F }) continue
                    merged[name] =
                        TingwuCookieEntry(
                            name = name,
                            value = value,
                            domain = TINGWU_COOKIE_HOST,
                            path = "/",
                        )
                }
            }
            val hasAuth =
                merged.containsKey("login_aliyunid_ticket") || merged.containsKey("aliyungm_t")
            if (!hasAuth) return false

            captured = true
            cm.flush()
            val entries = merged.values.toList()
            val ua = ws.userAgentString.orEmpty().ifBlank { DESKTOP_USER_AGENT }
            if (!settings.saveTingwuCookies(entries, ua)) {
                captured = false
                Toast.makeText(
                    context,
                    context.getString(R.string.err_secure_storage_login_failed),
                    Toast.LENGTH_LONG,
                )
                    .show()
                cleanup(dialogRef)
                onCancelled()
                return true
            }
            clearWebViewCookies()
            Toast.makeText(
                context,
                context.getString(R.string.msg_tingwu_login_success),
                Toast.LENGTH_SHORT,
            )
                .show()
            cleanup(dialogRef)
            onLoginSuccess()
            return true
        }

        val pollRunnable =
            object : Runnable {
                override fun run() {
                    if (captured || dialogRef?.isShowing != true) return
                    if (!tryCaptureCookies()) {
                        handler.postDelayed(this, 1500L)
                    }
                }
            }

        webView.webChromeClient =
            object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                }
            }

        webView.webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val uri = request?.url ?: return true
                    val scheme = uri.scheme?.lowercase() ?: return true
                    if (scheme != "https") return true
                    val host = uri.host?.lowercase() ?: return true
                    return !isAllowedLoginHost(host)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    tryCaptureCookies()
                }
            }

        modeToggleBtn.setOnClickListener {
            desktopMode = !desktopMode
            ws.userAgentString = if (desktopMode) DESKTOP_USER_AGENT else MOBILE_USER_AGENT
            modeToggleBtn.text =
                if (desktopMode) {
                    context.getString(R.string.lbl_web_switch_mobile)
                } else {
                    context.getString(R.string.lbl_web_switch_desktop)
                }
            webView.loadUrl(LOGIN_URL)
        }

        val dialog =
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.lbl_tingwu_login_title))
                .setMessage(context.getString(R.string.msg_tingwu_login_notice))
                .setView(container)
                .setNeutralButton(context.getString(R.string.lbl_paste_cookie_manual)) { d, _ ->
                    cleanup(d as? AlertDialog)
                    showManualCookieDialog(context, settings, onLoginSuccess, onCancelled)
                }
                .setNegativeButton(android.R.string.cancel) { d, _ ->
                    cleanup(d as? AlertDialog)
                    onCancelled()
                }
                .setOnCancelListener {
                    cleanup(dialogRef)
                    onCancelled()
                }
                .create()
        dialogRef = dialog
        dialog.show()
        dialog.window?.clearFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        webView.loadUrl(LOGIN_URL)
        handler.postDelayed(pollRunnable, 1500L)
    }

    private fun showManualCookieDialog(
        context: Context,
        settings: SubtitleAiSettings,
        onLoginSuccess: () -> Unit,
        onCancelled: () -> Unit,
    ) {
        val input =
            EditText(context).apply {
                hint = context.getString(R.string.hint_tingwu_cookie)
                minLines = 3
                maxLines = 6
            }
        val pad = (20 * context.resources.displayMetrics.density).toInt()
        val box = LinearLayout(context).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(
                input,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.lbl_tingwu_paste_cookie_title))
            .setMessage(context.getString(R.string.msg_tingwu_cookie_privacy))
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (raw.length > MAX_MANUAL_COOKIE_LENGTH) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.err_tingwu_cookie_too_long),
                        Toast.LENGTH_LONG,
                    )
                        .show()
                    onCancelled()
                    return@setPositiveButton
                }
                val entries = parseManualCookies(raw)
                val hasAuth =
                    entries.any {
                        it.name == "login_aliyunid_ticket" || it.name == "aliyungm_t"
                    }
                if (!hasAuth) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.err_tingwu_cookie_missing_ticket),
                        Toast.LENGTH_LONG,
                    )
                        .show()
                    onCancelled()
                } else if (!settings.saveTingwuCookies(entries, DESKTOP_USER_AGENT)) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.err_tingwu_cookie_save_failed),
                        Toast.LENGTH_LONG,
                    )
                        .show()
                    onCancelled()
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.msg_tingwu_cookie_saved),
                        Toast.LENGTH_SHORT,
                    )
                        .show()
                    onLoginSuccess()
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> onCancelled() }
            .setOnCancelListener { onCancelled() }
            .show()
    }
}
