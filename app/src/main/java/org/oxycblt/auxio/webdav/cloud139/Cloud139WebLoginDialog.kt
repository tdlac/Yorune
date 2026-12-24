/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139WebLoginDialog.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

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
 * 仅在「中国移动云盘直连模式」下、用户首次尝试把 `dlsite.json` 回写到同步盘时按需弹出的内置 WebView 登录窗。
 *
 * 用户在内置 WebView 中完成 `https://yun.139.com/` 登录后，自动通过 [CookieManager] 提取 `authorization`
 * Cookie，免去电脑 F12 手抄；同时提供「手动粘贴 Cookie」入口作为兜底。
 */
object Cloud139WebLoginDialog {
    private const val MOBILE_LOGIN_URL = "https://yun.139.com/"
    private const val DESKTOP_LOGIN_URL = "https://yun.139.com/w/#/"
    private const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private val COOKIE_URLS =
        listOf(
            "https://yun.139.com",
            "https://yun.139.com/w/",
            "https://yun.139.com/h5/",
            "https://mcloud.139.com",
            "https://personal-kd-njs.yun.139.com",
            "https://139.com",
        )

    /** 退出移动云盘时清理 WebView 中的登录 Cookie，方便切换账号。 */
    fun clearCookies() {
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
        onTokenCaptured: (normalizedToken: String) -> Unit,
        onCancelled: () -> Unit = {},
        title: String = context.getString(R.string.lbl_cloud139_login),
    ) {
        val dm = context.resources.displayMetrics
        val dp = dm.density
        val webViewHeight = minOf((520 * dp).toInt(), (dm.heightPixels * 0.58f).toInt()).coerceAtLeast((180 * dp).toInt())

        val container =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
            }

        var desktopMode = false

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
                    android.R.attr.borderlessButtonStyle,
                )
                .apply {
                    text = context.getString(R.string.lbl_web_switch_desktop)
                    minHeight = (40 * dp).toInt()
                }
        topBar.addView(modeToggleBtn)

        val progressBar =
            ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = false
                max = 100
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (4 * dp).toInt(),
                    )
            }

        val webView =
            WebView(context).apply {
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        webViewHeight,
                    )
                isFocusable = true
                isFocusableInTouchMode = true
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    builtInZoomControls = true
                    displayZoomControls = false
                    userAgentString = MOBILE_USER_AGENT
                }
                setOnTouchListener { view, event ->
                    if (
                        (event.action == MotionEvent.ACTION_DOWN ||
                            event.action == MotionEvent.ACTION_UP) && !view.hasFocus()
                    ) {
                        view.requestFocus()
                    }
                    false
                }
            }

        modeToggleBtn.setOnClickListener {
            desktopMode = !desktopMode
            if (desktopMode) {
                modeToggleBtn.text = context.getString(R.string.lbl_web_switch_mobile)
                webView.settings.userAgentString = DESKTOP_USER_AGENT
                webView.loadUrl(DESKTOP_LOGIN_URL)
            } else {
                modeToggleBtn.text = context.getString(R.string.lbl_web_switch_desktop)
                webView.settings.userAgentString = MOBILE_USER_AGENT
                webView.loadUrl(MOBILE_LOGIN_URL)
            }
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        container.addView(topBar)
        container.addView(progressBar)
        container.addView(webView)

        var captured = false
        var dialogRef: AlertDialog? = null
        val mainHandler = Handler(Looper.getMainLooper())

        fun tryCaptureToken(showNotFoundToast: Boolean): Boolean {
            if (captured) return true
            CookieManager.getInstance().flush()
            for (cookieUrl in COOKIE_URLS) {
                val cookies = CookieManager.getInstance().getCookie(cookieUrl) ?: continue
                val token = Cloud139PersonalNewWriter.extractAuthorizationFromCookieHeader(cookies)
                if (token != null) {
                    captured = true
                    dialogRef?.dismiss()
                    onTokenCaptured(token)
                    return true
                }
            }
            if (showNotFoundToast) {
                Toast.makeText(
                        context,
                        context.getString(R.string.msg_cloud139_login_required),
                        Toast.LENGTH_SHORT,
                    )
                    .show()
            }
            return false
        }

        // yun.139.com/w/#/ 为单页应用，短信/密码登录成功后不会整页刷新，定时轮询 Cookie 以便自动捕获
        val cookiePollRunnable =
            object : Runnable {
                override fun run() {
                    val active = dialogRef?.isShowing == true
                    if (!active || captured) return
                    if (!tryCaptureToken(showNotFoundToast = false)) {
                        mainHandler.postDelayed(this, 1000L)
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
                    val scheme = request?.url?.scheme?.lowercase()
                    return scheme != "http" && scheme != "https"
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    tryCaptureToken(showNotFoundToast = false)
                }
            }

        val dialog =
            MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setView(container)
                .setPositiveButton(context.getString(R.string.lbl_cloud139_read_credentials), null)
                .setNeutralButton(context.getString(R.string.lbl_paste_cookie_manual), null)
                .setNegativeButton(context.getString(R.string.lbl_cancel)) { _, _ -> onCancelled() }
                .setOnCancelListener { if (!captured) onCancelled() }
                .create()

        dialog.setOnDismissListener {
            mainHandler.removeCallbacks(cookiePollRunnable)
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }

        dialog.setOnShowListener {
            mainHandler.postDelayed(cookiePollRunnable, 1500L)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                tryCaptureToken(showNotFoundToast = true)
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                showManualPasteDialog(
                    context = context,
                    onTokenCaptured = { token ->
                        captured = true
                        dialog.dismiss()
                        onTokenCaptured(token)
                    },
                )
            }
        }

        dialogRef = dialog
        dialog.show()
        // AlertDialog 内部不含原生 EditText 时会自动加上 FLAG_ALT_FOCUSABLE_IM，导致 WebView 输入框无法弹起软键盘
        dialog.window?.apply {
            clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            )
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val targetWidth =
                minOf((dm.widthPixels * 0.92f).toInt(), (640 * dp).toInt())
            setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        webView.requestFocus()
        webView.loadUrl(MOBILE_LOGIN_URL)
    }

    fun showManualPasteDialog(
        context: Context,
        onTokenCaptured: (normalizedToken: String) -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val input =
            EditText(context).apply {
                hint = context.getString(R.string.hint_cloud139_cookie)
                setSingleLine(false)
                maxLines = 4
            }
        val wrapper =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }

        val dialog =
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.lbl_cloud139_paste_cookie_title))
                .setMessage(context.getString(R.string.msg_cloud139_paste_cookie_guide))
                .setView(wrapper)
                .setPositiveButton(context.getString(R.string.lbl_cloud139_confirm_writeback), null)
                .setNegativeButton(context.getString(R.string.lbl_cancel)) { _, _ -> onCancelled() }
                .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val token =
                    Cloud139PersonalNewWriter.normalizeAuthorizationCookie(
                        input.text?.toString()
                    )
                if (token == null) {
                    input.error = context.getString(R.string.err_cloud139_invalid_cookie)
                    return@setOnClickListener
                }
                dialog.dismiss()
                onTokenCaptured(token)
            }
        }
        dialog.show()
    }
}
