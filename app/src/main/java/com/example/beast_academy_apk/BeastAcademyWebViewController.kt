package com.example.beast_academy_apk

import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

private const val TAG = "BeastAcademyApp"

/** One attached browser. Each client captures its owner so late callbacks cannot affect a replacement. */
internal class BeastAcademyWebViewController(
    private val activity: ComponentActivity,
    private val chrome: BrowserChrome,
) {
    enum class RecoveryState { Healthy, HungWaiting, Recovering, Failed }

    private val speech = AndroidSpeechSynthesis(activity, chrome::showTtsWarning)
    private val navigation = BrowserNavigation()
    private val limiter = RecoveryLimiter()
    private val handler = Handler(Looper.getMainLooper())
    private val pauseCompletion = PauseCompletion()
    private var pendingPause: Runnable? = null
    private var current: BeastAcademyWebView? = null
    private var popup: WebView? = null
    private var fullscreen: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var mode = SessionMode.PAUSED
    private val active get() = mode == SessionMode.RUNNING
    private var generation = 0L

    fun diagnosticState() = "controller mode=$mode pendingPause=${pendingPause != null} " +
        "webView=${current != null} customView=${fullscreen != null} generation=$generation"

    fun reload() {
        if (!active) return
        limiter.clear()
        replaceBrowser()
    }

    private fun replaceBrowser() {
        destroyBrowser()
        if (!active) return // The next resume creates the replacement.
        chrome.setRecoveryState(RecoveryState.Recovering)
        val browser = BeastAcademyWebView(activity)
        current = browser
        generation++
        DiagnosticTrace.record("webview created ${diagnosticState()}")
        browser.installInputDiagnostics()
        browser.configureBrowser()
        browser.keepEdgeTouchesInApp()
        speech.install(browser)
        browser.webChromeClient = ChromeClient(browser)
        browser.webViewClient = PageClient(browser)
        if (Build.VERSION.SDK_INT >= 29) browser.setWebViewRenderProcessClient(RendererClient(browser))
        chrome.browserHost.addView(browser, -1, -1)
        navigation.started()
        browser.loadUrl(navigation.restartUrl)
    }

    private fun destroyBrowser() {
        cancelPause()
        val browser = current ?: return
        current = null
        closeOverlays()
        browser.cancelActiveTouches("session destroyed")
        speech.detachWebView(browser)
        chrome.browserHost.removeView(browser)
        browser.destroy()
    }

    private inner class PageClient(val owner: BeastAcademyWebView) : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            if (owner !== current) return
            navigation.started()
            speech.onNavigation(owner)
        }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            if (owner !== current) return
            navigation.committed(url)
            DiagnosticTrace.record("navigation generation=$generation url=${safeUrl(url)}")
            chrome.setRecoveryState(RecoveryState.Healthy)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            if (owner === current) navigation.history(url)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (owner === current && request.isForMainFrame) navigation.failed()
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
            if (owner === current && request.isForMainFrame) navigation.failed()
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame || BrowserNavigation.openInApp(request.url.toString())) return false
            if (active && owner === current) {
                if (request.hasGesture()) activity.openExternal(request.url)
                else DiagnosticTrace.record("blocked redirect host=${request.url.host}")
            }
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
            request.blockUntrustedNavigation()

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
            if (owner !== current) return true
            val crash = Build.VERSION.SDK_INT >= 26 && detail?.didCrash() == true
            DiagnosticTrace.record("renderer gone crash=$crash restart=${safeUrl(navigation.restartUrl)} ${diagnosticState()}")
            owner.rendererGone()
            if (limiter.recordAndCheck()) replaceBrowser() else {
                destroyBrowser()
                chrome.setRecoveryState(RecoveryState.Failed)
            }
            return true
        }
    }

    private fun safeUrl(url: String?) = url?.let { Uri.parse(it).run { "$scheme://$host$path" } }

    @androidx.annotation.RequiresApi(29)
    private inner class RendererClient(val owner: WebView) : WebViewRenderProcessClient() {
        override fun onRenderProcessUnresponsive(view: WebView, renderer: WebViewRenderProcess?) {
            if (owner !== current || chrome.recoveryState == RecoveryState.HungWaiting) return
            DiagnosticTrace.preserveFailure("renderer unresponsive ${diagnosticState()}")
            chrome.setRecoveryState(RecoveryState.HungWaiting)
        }

        override fun onRenderProcessResponsive(view: WebView, renderer: WebViewRenderProcess?) {
            if (owner !== current) return
            DiagnosticTrace.record("renderer responsive ${diagnosticState()}")
            chrome.setRecoveryState(RecoveryState.Healthy)
        }
    }

    private inner class ChromeClient(val owner: WebView) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (owner === current) chrome.setProgress(newProgress)
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (!active || owner !== current || view == null || activity.isFinishing || activity.isDestroyed) {
                callback?.onCustomViewHidden()
                return
            }
            hideFullscreen()
            fullscreen = view
            fullscreenCallback = callback
            (view.parent as? ViewGroup)?.removeView(view)
            (activity.window.decorView as ViewGroup).addView(view, -1, -1)
            view.keepEdgeTouchesInApp()
            activity.window.enterImmersiveMode()
        }

        override fun onHideCustomView() {
            if (owner === current) hideFullscreen()
        }

        override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
            if (!active || owner !== current || !isUserGesture || popup != null) return false
            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            transport.webView = createPopup()
            resultMsg.sendToTarget()
            return true
        }
    }

    // A user-opened link needs a temporary target until Android supplies the URL.
    private fun createPopup(): WebView {
        val target = WebView(activity)
        popup = target
        target.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                if (active && popup === target) {
                    val url = request.url.toString()
                    if (BrowserNavigation.openInApp(url)) current?.loadUrl(url)
                    else activity.openExternal(request.url)
                }
                closePopup(target)
                return true
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                closePopup(target)
                return true
            }
        }
        target.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) = closePopup(target)
        }
        handler.postDelayed({ closePopup(target) }, 10_000)
        return target
    }

    private fun closePopup(target: WebView) {
        if (popup !== target) return
        popup = null
        target.destroy()
    }

    private fun hideFullscreen() {
        val view = fullscreen ?: return
        fullscreen = null
        (view.parent as? ViewGroup)?.removeView(view)
        val callback = fullscreenCallback
        fullscreenCallback = null
        runCatching { callback?.onCustomViewHidden() }
        activity.window.enterImmersiveMode()
    }

    private fun closeOverlays() {
        popup?.let(::closePopup)
        hideFullscreen()
    }

    fun handleBack(): Boolean {
        val browser = current
        when {
            !active -> return true
            fullscreen != null -> hideFullscreen()
            browser?.canGoBack() == true -> browser.goBack()
            else -> return false
        }
        return true
    }

    fun setMode(next: SessionMode) {
        if (mode == next || mode == SessionMode.CLOSED) return
        val wasRunning = active
        mode = next
        DiagnosticTrace.record(diagnosticState())
        speech.setActive(active)
        when (next) {
            SessionMode.CLOSED -> {
                destroyBrowser()
                handler.removeCallbacksAndMessages(null)
                speech.shutdown()
            }
            SessionMode.RUNNING -> {
                cancelPause()
                activity.window.enterImmersiveMode()
                val browser = current
                if (browser != null) {
                    browser.onResume()
                    browser.mute(false)
                } else if (chrome.recoveryState != RecoveryState.Failed) replaceBrowser()
            }
            SessionMode.PAUSED, SessionMode.SCREEN_OFF, SessionMode.COVERED -> {
                if (next == SessionMode.COVERED) {
                    activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    activity.window.decorView.keepScreenOn = false
                    current?.keepScreenOn = false
                }
                current?.cancelActiveTouches("session $mode")
                closeOverlays()
                val browser = current ?: return
                // Screen-off can follow an ordinary pause. Enforce synchronous silence even then.
                if (!browser.mute(true) && next != SessionMode.PAUSED) destroyBrowser()
                else if (wasRunning) pauseAfterAudioCleanup(browser)
            }
        }
    }

    private fun WebView.mute(muted: Boolean): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) return false
        return runCatching { WebViewCompat.setAudioMuted(this, muted) }
            .onFailure { Log.w(TAG, "Unable to set WebView mute=$muted", it) }.isSuccess
    }

    private fun pauseAfterAudioCleanup(browser: WebView) {
        val ticket = pauseCompletion.begin()
        val finish = Runnable {
            if (browser !== current || !pauseCompletion.complete(ticket)) return@Runnable
            cancelPause()
            browser.onPause()
            DiagnosticTrace.record("webview paused generation=$generation")
        }
        pendingPause = finish
        handler.postDelayed(finish, 250)
        runCatching { browser.evaluateJavascript(WebViewScripts.pauseAudio) { finish.run() } }
            .onFailure { finish.run() }
    }

    private fun cancelPause() {
        pauseCompletion.invalidate()
        pendingPause?.let(handler::removeCallbacks)
        pendingPause = null
    }
}
private fun Window.enterImmersiveMode() {
    WindowCompat.setDecorFitsSystemWindows(this, false)
    WindowCompat.getInsetsController(this, decorView).apply {
        hide(WindowInsetsCompat.Type.systemBars())
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

private fun View.keepEdgeTouchesInApp() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

    fun updateExclusionRects() {
        if (width > 0 && height > 0) {
            systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
        }
    }

    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        updateExclusionRects()
    }
    post { updateExclusionRects() }
}
