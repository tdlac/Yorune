/*
 * Copyright (c) 2026 Auxio Project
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
import android.view.View
import android.view.ViewGroup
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 仅在「中国移动云盘直连模式」下、用户首次尝试把 `dlsite.json` 回写到同步盘时按需弹出的内置 WebView 登录窗。
 *
 * 用户在内置 WebView 中完成 `https://yun.139.com/` 登录后，自动通过 [CookieManager] 提取 `authorization`
 * Cookie，免去电脑 F12 手抄；同时提供「手动粘贴 Cookie」入口作为兜底。
 */
object Cloud139WebLoginDialog {
    private const val LOGIN_URL = "https://yun.139.com/w/#/"
    private val COOKIE_URLS =
        listOf("https://yun.139.com", "https://yun.139.com/w/", "https://personal-kd-njs.yun.139.com")

    @SuppressLint("SetJavaScriptEnabled")
    fun show(
        context: Context,
        onTokenCaptured: (normalizedToken: String) -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        val dp = context.resources.displayMetrics.density
        val container =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
            }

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
                        (440 * dp).toInt(),
                    )
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    useWideViewPort = true
                    loadWithOverviewMode = true
                }
            }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        container.addView(progressBar)
        container.addView(webView)

        var captured = false
        var dialogRef: AlertDialog? = null

        fun tryCaptureToken(showNotFoundToast: Boolean): Boolean {
            if (captured) return true
            CookieManager.getInstance().flush()
            for (cookieUrl in COOKIE_URLS) {
                val cookies = CookieManager.getInstance().getCookie(cookieUrl) ?: continue
                val token = Cloud139PersonalNewWriter.normalizeAuthorizationCookie(cookies)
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
                        "尚未检测到登录凭据，请先完成移动云盘登录",
                        Toast.LENGTH_SHORT,
                    )
                    .show()
            }
            return false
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
                .setTitle("登录移动云盘获取同步盘写入凭据")
                .setView(container)
                .setPositiveButton("我已登录，读取凭据", null)
                .setNeutralButton("手动粘贴 Cookie", null)
                .setNegativeButton("取消") { _, _ -> onCancelled() }
                .setOnCancelListener { if (!captured) onCancelled() }
                .create()

        dialog.setOnDismissListener {
            webView.stopLoading()
            webView.destroy()
        }

        dialog.setOnShowListener {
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
        webView.loadUrl(LOGIN_URL)
    }

    fun showManualPasteDialog(
        context: Context,
        onTokenCaptured: (normalizedToken: String) -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val input =
            EditText(context).apply {
                hint = "粘贴 yun.139.com 的 authorization Cookie（可带 Basic 前缀）"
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
                .setTitle("手动粘贴移动云盘写入凭据")
                .setMessage("在浏览器登录 yun.139.com 后，从 Cookie 中复制 authorization 字段值粘贴到下方：")
                .setView(wrapper)
                .setPositiveButton("确认并继续写回", null)
                .setNegativeButton("取消") { _, _ -> onCancelled() }
                .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val token =
                    Cloud139PersonalNewWriter.normalizeAuthorizationCookie(
                        input.text?.toString()
                    )
                if (token == null) {
                    input.error = "未能识别有效的 authorization 凭据"
                    return@setOnClickListener
                }
                dialog.dismiss()
                onTokenCaptured(token)
            }
        }
        dialog.show()
    }
}
