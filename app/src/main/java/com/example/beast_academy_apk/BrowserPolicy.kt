package com.example.beast_academy_apk

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

@SuppressLint("SetJavaScriptEnabled")
internal fun WebView.configureBrowser() {
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
    settings.apply {
        val chrome = Regex("Chrome/[0-9.]+").find(userAgentString)?.value ?: "Chrome/122.0.0.0"
        userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
        javaScriptEnabled = true
        domStorageEnabled = true
        loadWithOverviewMode = true
        useWideViewPort = true
        mediaPlaybackRequiresUserGesture = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        allowFileAccess = false
        allowContentAccess = false
        setSupportMultipleWindows(true)
    }
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        DiagnosticTrace.record("document-start scripts unsupported")
        return
    }
    fun install(name: String, script: () -> String) {
        runCatching {
            WebViewCompat.addDocumentStartJavaScript(this, script(), setOf("https://beastacademy.com"))
        }.onFailure { DiagnosticTrace.record("$name unavailable: ${it.javaClass.simpleName}") }
    }
    fun asset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }
    install("lesson input") { "(${asset("lesson-input-compat.js")})();" }
    install("chapter tiles") { asset("chapter-tile-redraw.js") }
    install("audio") { WebViewScripts.audioLifecycle }
}

// Main-frame POST requests can bypass shouldOverrideUrlLoading. Runs off the UI thread.
internal fun WebResourceRequest.blockUntrustedNavigation(): WebResourceResponse? {
    if (!isForMainFrame || BrowserNavigation.openInApp(url.toString())) return null
    // loadDataWithBaseURL supplies lab fixtures through the data scheme.
    if (BuildConfig.APPLICATION_ID.endsWith(".inputlab") && url.scheme == "data") return null
    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), "".byteInputStream())
}

internal fun Context.openExternal(uri: Uri) {
    if (BrowserNavigation.httpsHost(uri.toString()) == null) return
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
        .onFailure { Log.w("BeastAcademyApp", "Unable to open external link") }
}
