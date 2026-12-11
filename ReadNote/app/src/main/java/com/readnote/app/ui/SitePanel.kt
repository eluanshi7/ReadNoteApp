package com.readnote.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.readnote.app.R
import com.readnote.app.blog.BlogConfigDialog
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.Settings.siteUrl

class SitePanel(
    private val activity: AppCompatActivity,
    root: View,
) {
    private val toolbar: MaterialToolbar = root.findViewById(R.id.siteToolbar)
    private val progress: LinearProgressIndicator = root.findViewById(R.id.siteProgress)
    private val banner: TextView = root.findViewById(R.id.siteBanner)
    private val container: FrameLayout = root.findViewById(R.id.siteWebContainer)
    private var webView: WebView? = null
    private var english = false
    private var loadedTarget: String? = null
    private var usingFallback = false

    init {
        toolbar.inflateMenu(R.menu.menu_site)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.site_jump_blog -> jump("writing")
                R.id.site_jump_contact -> jump("contact")
                R.id.site_jump_experience -> jump("experience")
                R.id.site_jump_publications -> jump("publications")
                R.id.site_jump_reading -> {
                    openPath("/reading/")
                    true
                }
                R.id.site_jump_research -> jump("research")
                R.id.site_lang -> {
                    toggleLang()
                    true
                }
                R.id.site_open_browser -> {
                    openInBrowser()
                    true
                }
                R.id.site_refresh -> {
                    reload()
                    true
                }
                R.id.site_settings -> {
                    BlogConfigDialog.show(activity) { onShown() }
                    true
                }
                R.id.site_share -> {
                    share()
                    true
                }
                else -> false
            }
        }
    }

    fun onShown() {
        val wv = ensureWebView()
        wv.onResume()
        val target = remoteUrl() ?: localUrl()
        if (target != loadedTarget) load(target)
        toolbar.subtitle = activity.siteUrl.removePrefix("https://").removePrefix("http://").ifBlank { null }
    }

    fun onHidden() {
        webView?.onPause()
    }

    fun handleBack(): Boolean {
        val wv = webView ?: return false
        if (!wv.canGoBack()) return false
        wv.goBack()
        return true
    }

    fun onDestroy() {
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
        webView = null
    }

    private fun query(): String =
        "?app=1" + (if (activity.einkMode) "&eink=1" else "") + "&lang=" + (if (english) "en" else "zh")

    private fun localUrl(): String = "file:///android_asset/site/index.html" + query()

    private fun remoteUrl(): String? {
        val url = activity.siteUrl.takeIf { it.isNotBlank() } ?: return null
        return "$url/${query()}"
    }

    private fun load(target: String) {
        loadedTarget = target
        usingFallback = false
        showBanner(if (target.startsWith("file:")) activity.getString(R.string.site_offline_banner) else null)
        webView?.loadUrl(target)
    }

    private fun reload() {
        val target = remoteUrl() ?: localUrl()
        if (usingFallback || target != loadedTarget) load(target) else webView?.reload()
    }

    fun fallbackToLocal() {
        if (usingFallback) return
        usingFallback = true
        val host = activity.siteUrl.removePrefix("https://").removePrefix("http://")
        showBanner(activity.getString(R.string.site_fallback_banner, host))
        webView?.loadUrl(localUrl())
    }

    private fun showBanner(text: String?) {
        banner.text = text.orEmpty()
        banner.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun ensureWebView(): WebView {
        webView?.let { return it }
        val wv = WebView(activity).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportZoom(false)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    this@SitePanel.progress.visibility = if (newProgress in 1 until 100) View.VISIBLE else View.GONE
                    this@SitePanel.progress.setProgressCompat(newProgress, true)
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    this@SitePanel.progress.visibility = View.VISIBLE
                }

                override fun onPageFinished(view: WebView, url: String) {
                    this@SitePanel.progress.visibility = View.GONE
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (!request.isForMainFrame) return
                    if (request.url.scheme?.startsWith("http") != true) return
                    val site = activity.siteUrl
                    if (site.isBlank()) return
                    if (request.url.toString().startsWith(site)) fallbackToLocal()
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    route(request.url)
            }
        }
        container.addView(wv, FrameLayout.LayoutParams(-1, -1))
        webView = wv
        return wv
    }

    fun route(uri: Uri): Boolean {
        val site = activity.siteUrl
        if (uri.scheme == "mailto") {
            runCatching { activity.startActivity(Intent(Intent.ACTION_SENDTO, uri)) }
            return true
        }
        if (uri.toString().startsWith("file:///android_asset/")) return false
        if (uri.scheme == "file") {
            if (site.isNotBlank()) {
                webView?.loadUrl(site + (uri.path ?: "/"))
            } else {
                Toast.makeText(activity, R.string.site_offline_link, Toast.LENGTH_LONG).show()
            }
            return true
        }
        if (site.isNotBlank() && sameSite(uri, Uri.parse(site))) return false
        if (uri.scheme == "http" || uri.scheme == "https") {
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
        return true
    }

    private fun sameSite(a: Uri, b: Uri): Boolean {
        val ha = a.host?.removePrefix("www.") ?: return false
        val hb = b.host?.removePrefix("www.") ?: return false
        return ha.equals(hb, ignoreCase = true)
    }

    private fun toggleLang() {
        english = !english
        toolbar.menu.findItem(R.id.site_lang)?.setTitle(
            if (english) R.string.site_lang_zh else R.string.site_lang_en
        )
        val lang = if (english) "en" else "zh"
        webView?.evaluateJavascript(
            "if(window.setSiteLang){window.setSiteLang('$lang');}else{var r=document.documentElement;r.setAttribute('data-lang','$lang');r.lang='$lang'==='en'?'en':'zh-CN';try{localStorage.setItem('lang','$lang');}catch(e){}}",
            null,
        )
    }

    private fun jump(section: String): Boolean {
        val wv = webView ?: return true
        val path = Uri.parse(wv.url.orEmpty()).path.orEmpty()
        if (path == "/" || path.isEmpty() || path.endsWith("/index.html")) {
            wv.evaluateJavascript("var e=document.getElementById('$section'); if(e){e.scrollIntoView();}", null)
        } else {
            openPath("/#$section")
        }
        return true
    }

    private fun openPath(path: String) {
        val base = publicUrl()
        if (base == null) {
            Toast.makeText(activity, R.string.site_offline_link, Toast.LENGTH_LONG).show()
            return
        }
        val q = if ("#" in path) "" else query()
        val before = path.substringBefore("#")
        val after = path.substringAfter("#", "")
        val hash = if (after.isNotEmpty()) "#$after" else ""
        webView?.loadUrl(base + before + q + hash)
    }

    private fun publicUrl(): String? = activity.siteUrl.takeIf { it.isNotBlank() }

    private fun openInBrowser() {
        val url = publicUrl()
        if (url == null) {
            Toast.makeText(activity, R.string.site_not_deployed, Toast.LENGTH_SHORT).show()
            BlogConfigDialog.show(activity) { onShown() }
            return
        }
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$url/"))) }
    }

    private fun share() {
        val url = publicUrl()
        if (url == null) {
            Toast.makeText(activity, R.string.site_not_deployed, Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, activity.getString(R.string.site_share_text, "$url/"))
        activity.startActivity(Intent.createChooser(send, activity.getString(R.string.site_share)))
    }
}
