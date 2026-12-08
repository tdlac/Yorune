/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * QuarkWebLoginDialog.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.quark

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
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
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogQuarkWebLoginBinding
import org.oxycblt.auxio.ui.applyCenteredModalWindow

/**
 * 夸克网盘内置 WebView 登录抓 Cookie 弹窗。
 *
 * 默认加载桌面版 `https://pan.quark.cn/`（可一键切换手机版），在用户完成扫码或手机号登录后，
 * 自动从 [CookieManager] 聚合捕获 `__puus` / `__pus` 等关键 Cookie；同时提供「粘贴 Cookie」兜底。
 */
object QuarkWebLoginDialog {
    private const val LOGIN_URL = "https://pan.quark.cn/"
    private const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private val COOKIE_URLS =
        listOf(
            "https://pan.quark.cn",
            "https://drive-pc.quark.cn",
            "https://drive.quark.cn",
            "https://quark.cn",
        )

    /** 仅清理夸克域名下的 Cookie，避免误删同进程中国移动云盘登录态。 */
    fun clearQuarkCookies() {
        runCatching {
            val cm = CookieManager.getInstance()
            for (url in COOKIE_URLS) {
                val raw = cm.getCookie(url).orEmpty()
                for (part in raw.split(';')) {
                    val name = part.substringBefore('=').trim()
                    if (name.isEmpty()) continue
                    cm.setCookie(url, "$name=; Max-Age=0; Domain=.quark.cn; Path=/")
                    cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                }
            }
            cm.flush()
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    fun show(
        context: Context,
        onCookieCaptured: (normalizedCookie: String) -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        val inflater = LayoutInflater.from(context)
        val binding = DialogQuarkWebLoginBinding.inflate(inflater)

        val dm = context.resources.displayMetrics
        binding.quarkWebview.layoutParams?.let { lp ->
            lp.height = minOf((480f * dm.density).toInt(), (dm.heightPixels * 0.54f).toInt())
            binding.quarkWebview.layoutParams = lp
        }

        var desktopMode = true
        binding.quarkWebview.apply {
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
                userAgentString = DESKTOP_USER_AGENT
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

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(binding.quarkWebview, true)
        }

        val dialog =
            MaterialAlertDialogBuilder(context)
                .setView(binding.root)
                .create()

        var captured = false
        val mainHandler = Handler(Looper.getMainLooper())

        fun tryCaptureCookie(requirePuus: Boolean, showNotFoundToast: Boolean): Boolean {
            if (captured) return true
            val cm = CookieManager.getInstance()
            cm.flush()

            val mergedPairs = LinkedHashMap<String, String>()
            for (cookieUrl in COOKIE_URLS) {
                val raw = cm.getCookie(cookieUrl) ?: continue
                for (part in raw.split(';')) {
                    val seg = part.trim()
                    val eq = seg.indexOf('=')
                    if (eq <= 0) continue
                    val k = seg.substring(0, eq).trim()
                    val v = seg.substring(eq + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        mergedPairs[k] = v
                    }
                }
            }
            val combined = mergedPairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
            val normalized = QuarkClient.normalizeCookie(combined)
            val ready =
                if (requirePuus) {
                    normalized != null && !mergedPairs["__puus"].isNullOrBlank()
                } else {
                    normalized != null
                }

            if (ready && normalized != null) {
                captured = true
                dialog.dismiss()
                onCookieCaptured(normalized)
                return true
            }
            if (showNotFoundToast) {
                Toast.makeText(
                        context,
                        context.getString(R.string.msg_quark_cookie_not_found),
                        Toast.LENGTH_SHORT,
                    )
                    .show()
            }
            return false
        }

        val pollRunnable =
            object : Runnable {
                override fun run() {
                    if (!dialog.isShowing || captured) return
                    if (!tryCaptureCookie(requirePuus = true, showNotFoundToast = false)) {
                        mainHandler.postDelayed(this, 1200L)
                    }
                }
            }

        binding.quarkWebview.webChromeClient =
            object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    binding.quarkWebProgress.progress = newProgress
                    binding.quarkWebProgress.visibility =
                        if (newProgress >= 100) View.GONE else View.VISIBLE
                }
            }

        binding.quarkWebview.webViewClient =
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
                    tryCaptureCookie(requirePuus = true, showNotFoundToast = false)
                }
            }

        binding.quarkWebModeBtn.setOnClickListener {
            desktopMode = !desktopMode
            if (desktopMode) {
                binding.quarkWebModeBtn.setText(R.string.lbl_quark_switch_mobile)
                binding.quarkWebview.settings.userAgentString = DESKTOP_USER_AGENT
            } else {
                binding.quarkWebModeBtn.setText(R.string.lbl_quark_switch_desktop)
                binding.quarkWebview.settings.userAgentString = MOBILE_USER_AGENT
            }
            binding.quarkWebview.loadUrl(LOGIN_URL)
        }

        binding.quarkWebCloseBtn.setOnClickListener { dialog.cancel() }
        binding.quarkWebCancelBtn.setOnClickListener { dialog.cancel() }
        binding.quarkWebCaptureBtn.setOnClickListener {
            tryCaptureCookie(requirePuus = false, showNotFoundToast = true)
        }
        binding.quarkWebPasteBtn.setOnClickListener {
            showManualPasteDialog(
                context = context,
                onCookieCaptured = { cookie ->
                    captured = true
                    dialog.dismiss()
                    onCookieCaptured(cookie)
                },
            )
        }

        dialog.setOnCancelListener { if (!captured) onCancelled() }
        dialog.setOnDismissListener {
            mainHandler.removeCallbacks(pollRunnable)
            binding.quarkWebview.stopLoading()
            (binding.quarkWebview.parent as? ViewGroup)?.removeView(binding.quarkWebview)
            binding.quarkWebview.destroy()
        }

        dialog.show()
        applyCenteredModalWindow(
            dialog = dialog,
            root = binding.root,
            maxWidthDp = 460,
            widthFraction = 0.94f,
            maxHeightFraction = 0.88f,
            isAlive = { dialog.isShowing },
        )
        dialog.window?.apply {
            clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            )
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        mainHandler.postDelayed(pollRunnable, 1500L)
        binding.quarkWebview.requestFocus()
        binding.quarkWebview.loadUrl(LOGIN_URL)
    }

    fun showManualPasteDialog(
        context: Context,
        onCookieCaptured: (normalizedCookie: String) -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        val dm = context.resources.displayMetrics
        val pad = (20 * dm.density).toInt()
        val radiusPx = 14f * dm.density

        val inputLayout =
            TextInputLayout(
                    context,
                    null,
                    com.google.android.material.R.style.Widget_Material3_TextInputLayout_OutlinedBox,
                )
                .apply {
                    hint = context.getString(R.string.hint_quark_manual_paste)
                    setBoxCornerRadii(radiusPx, radiusPx, radiusPx, radiusPx)
                }

        val input =
            TextInputEditText(inputLayout.context).apply {
                setSingleLine(false)
                maxLines = 4
            }
        inputLayout.addView(input)

        val wrapper =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, (12 * dm.density).toInt(), pad, 0)
                addView(inputLayout)
            }

        val dialog =
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.lbl_quark_manual_paste_title)
                .setMessage(R.string.desc_quark_manual_paste)
                .setView(wrapper)
                .setPositiveButton(R.string.lbl_ok, null)
                .setNegativeButton(R.string.lbl_cancel) { _, _ -> onCancelled() }
                .create()

        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val normalized = QuarkClient.normalizeCookie(input.text?.toString())
                if (normalized == null) {
                    inputLayout.error = context.getString(R.string.msg_quark_cookie_invalid)
                    return@setOnClickListener
                }
                inputLayout.error = null
                dialog.dismiss()
                onCookieCaptured(normalized)
            }
        }
        dialog.show()
    }
}
