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
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

private const val TAG = "BeastAcademyApp"
private const val POPUP_TIMEOUT_MS = 10000L
private const val AUDIO_STATE_CLEANUP_TIMEOUT_MS = 250L


enum class RecoveryReason {
    RENDERER_CRASHED,
    RENDERER_KILLED,
    RENDERER_HUNG,
    MANUAL_RELOAD,
    FALLBACK
}

class BeastAcademyWebViewController(
    private val activity: ComponentActivity,
    private val speechBridge: AndroidSpeechSynthesis,
    private val onProgressChanged: (Int) -> Unit,
    private val onRecoveryStateChanged: (RecoveryState) -> Unit
) {
    sealed class RecoveryState {
        object Healthy : RecoveryState()
        object HungWaiting : RecoveryState()
        object Recovering : RecoveryState()
        data class Failed(val message: String) : RecoveryState()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var host: FrameLayout
    private var currentWebView: WebView? = null
    private var generation = 0L

    private val popupWebViews = mutableSetOf<WebView>()

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private val navigation = BrowserNavigation()
    private val active get() = !isDisposed && !isPaused
    private val recoveryLimiter = RecoveryLimiter()

    private var pendingWebViewPause: Runnable? = null
    private var isDisposed = false
    private var isPaused = false
    private var recreateOnResume = false
    private val pauseCompletion = PauseCompletion()
    private var pickerInFlight = false
    private var rendererUnresponsive = false

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    var filePickerLauncher: ActivityResultLauncher<Array<String>>? = null

    fun diagnosticState(): String =
        "controller paused=$isPaused pendingPause=${pendingWebViewPause != null} " +
            "recreateOnResume=$recreateOnResume webView=${currentWebView != null} " +
            "customView=${customView != null} generation=$generation"

    fun attachHost(newHost: FrameLayout) {
        check(!isDisposed) { "Cannot attach a closed browser session" }
        check(!::host.isInitialized)
        host = newHost
        requestRecovery(RecoveryReason.FALLBACK)
    }

    private fun createMainWebView(): WebView {
        val wv = BeastAcademyWebView(activity)
        wv.installInputDiagnostics()
        wv.configureBrowser()
        val gen = ++generation
        rendererUnresponsive = false

        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        wv.keepEdgeTouchesInApp()
        DiagnosticTrace.record("webview created generation=$gen ${diagnosticState()}")
        speechBridge.install(wv)

        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (active && owns(wv, gen)) showCustomView(view, callback) else callback?.onCustomViewHidden()
            }

            override fun onHideCustomView() {
                if (owns(wv, gen)) hideCustomView()
            }

            // Lessons require no camera, microphone, MIDI or other protected resources.
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (owns(view, gen)) onProgressChanged(newProgress)
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                if (!active || !owns(view, gen) || !isUserGesture) return false
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val popup = createPopupWebView(gen)
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                val launcher = filePickerLauncher
                if (!active || !owns(webView, gen) || launcher == null || pickerInFlight ||
                    !BrowserNavigation.trusted(webView?.url)) return false
                completeFilePicker(null)
                this@BeastAcademyWebViewController.filePathCallback = filePathCallback
                val acceptTypes = fileChooserParams?.acceptTypes
                    ?.filter { it.isNotEmpty() }
                    ?.toTypedArray()
                    ?.takeIf { it.isNotEmpty() }
                    ?: arrayOf("*/*")
                return runCatching {
                    pickerInFlight = true
                    launcher.launch(acceptTypes)
                    true
                }.getOrElse {
                    pickerInFlight = false
                    this@BeastAcademyWebViewController.filePathCallback = null
                    filePathCallback?.onReceiveValue(null)
                    true // Cancellation was delivered; the request has been handled.
                }
            }

            override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                if (BuildConfig.DEBUG) Log.d(TAG, "JS: ${message?.message()}")
                return true
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                if (!owns(view, gen)) return
                navigation.started()
                speechBridge.onNavigation(wv)
                completeFilePicker(null)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                if (!owns(view, gen)) return
                navigation.committed(url)
                DiagnosticTrace.record("navigation generation=$gen url=${sanitizeUrl(url)}")
                onRecoveryStateChanged(RecoveryState.Healthy)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (owns(view, gen)) navigation.history(url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (owns(view, gen) && request.isForMainFrame) navigation.failed()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                if (owns(view, gen) && request.isForMainFrame) navigation.failed()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame || BrowserNavigation.openInApp(request.url.toString())) return false
                if (active && owns(view, gen) && request.hasGesture()) activity.openExternal(request.url)
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                request.blockUntrustedNavigation()

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                if (!owns(view, gen)) return true
                val didCrash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && detail?.didCrash() == true
                val reason = if (didCrash) RecoveryReason.RENDERER_CRASHED else RecoveryReason.RENDERER_KILLED
                logRendererIncident("onRenderProcessGone", gen, reason, detail)
                wv.rendererGone()
                requestRecovery(reason, view)
                return true
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val executor = ContextCompat.getMainExecutor(activity)
            wv.setWebViewRenderProcessClient(executor, object : WebViewRenderProcessClient() {
                override fun onRenderProcessUnresponsive(view: WebView, renderer: WebViewRenderProcess?) {
                    onRendererUnresponsive(view, gen)
                }

                override fun onRenderProcessResponsive(view: WebView, renderer: WebViewRenderProcess?) {
                    onRendererResponsive(view, gen)
                }
            })
        }

        return wv
    }

    private fun createPopupWebView(ownerGeneration: Long): WebView {
        val popup = WebView(activity)
        popupWebViews.add(popup)

        fun handleInMainWebView(uri: Uri): Boolean {
            if (active && ownerGeneration == generation && popup in popupWebViews) {
                if (BrowserNavigation.openInApp(uri.toString())) currentWebView?.loadUrl(uri.toString())
                else activity.openExternal(uri)
            }
            destroyPopupWebView(popup)
            return true
        }

        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return request?.isForMainFrame == true && handleInMainWebView(request.url)
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                Log.w(TAG, "Popup renderer gone")
                destroyPopupWebView(view ?: popup)
                return true
            }
        }

        popup.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                destroyPopupWebView(window ?: popup)
            }
        }

        mainHandler.postDelayed({ destroyPopupWebView(popup) }, POPUP_TIMEOUT_MS)

        return popup
    }

    private fun destroyPopupWebView(wv: WebView?) {
        if (wv == null || !popupWebViews.remove(wv)) return
        runCatching {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
    }

    fun requestRecovery(reason: RecoveryReason, failedView: WebView? = null) {
        DiagnosticTrace.record("recovery requested reason=$reason ${diagnosticState()}")
        if (isDisposed) return
        if (failedView != null && failedView !== currentWebView) {
            // Its teardown already ran when the generation was replaced. A late callback
            // must not touch the new session's picker, full-screen view, or speech binding.
            return
        }

        // Never spin up a fresh renderer while the app is backgrounded. Besides wasting
        // resources, a newly loaded page could start audio before it receives a pause event.
        if (isPaused) {
            destroyMainWebView(failedView ?: currentWebView)
            recreateOnResume = true
            return
        }

        if (reason != RecoveryReason.MANUAL_RELOAD && !recoveryLimiter.recordAndCheck()) {
            onRecoveryStateChanged(RecoveryState.Failed("Beast Academy keeps stopping."))
            destroyMainWebView(currentWebView)
            return
        }

        cancelPendingWebViewPause()
        pauseCompletion.invalidate()
        onRecoveryStateChanged(RecoveryState.Recovering)

        destroyMainWebView(currentWebView)

        val newView = createMainWebView()
        currentWebView = newView
        host.addView(newView)
        navigation.started()
        newView.loadUrl(navigation.restartUrl)
    }

    private fun destroyMainWebView(wv: WebView?) {
        if (wv == null) return

        if (wv === currentWebView) currentWebView = null
        popupWebViews.toList().forEach(::destroyPopupWebView)

        (wv as? BeastAcademyWebView)?.cancelActiveTouches("session destroyed")
        hideCustomView()
        completeFilePicker(null)
        speechBridge.detachWebView(wv)

        runCatching {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }.onFailure {
            Log.e(TAG, "Failed to destroy main WebView", it)
        }
    }

    private fun owns(view: WebView?, gen: Long): Boolean =
        !isDisposed && view != null && view === currentWebView && gen == generation

    fun onFilePickerResult(uris: Array<Uri>?) {
        pickerInFlight = false
        completeFilePicker(uris)
    }

    private fun completeFilePicker(uris: Array<Uri>?) {
        val callback = filePathCallback
        filePathCallback = null
        callback?.onReceiveValue(uris)
    }

    private fun onRendererUnresponsive(view: WebView, gen: Long) {
        if (!owns(view, gen)) return
        logRendererIncident("onRendererUnresponsive", gen, RecoveryReason.RENDERER_HUNG, null)
        // A delayed renderer can recover. Preserve the lesson and evidence until the user
        // explicitly chooses Reload; only an actual renderer exit warrants auto recovery.
        if (!rendererUnresponsive) DiagnosticTrace.preserveFailure("renderer unresponsive generation=$gen")
        rendererUnresponsive = true
        onRecoveryStateChanged(RecoveryState.HungWaiting)
    }

    private fun onRendererResponsive(view: WebView, gen: Long) {
        if (!owns(view, gen)) return
        rendererUnresponsive = false
        Log.i(TAG, "Renderer became responsive again (generation $gen)")
        onRecoveryStateChanged(RecoveryState.Healthy)
    }

    private fun logRendererIncident(
        event: String,
        gen: Long,
        reason: RecoveryReason,
        detail: RenderProcessGoneDetail?
    ) {
        // The trace header already contains build, device and provider versions.
        val priority = if (Build.VERSION.SDK_INT >= 26) detail?.rendererPriorityAtExit() else null
        val message = "$event generation=$gen reason=$reason priority=$priority " +
            "restart=${sanitizeUrl(navigation.restartUrl)} activity=${activity.lifecycle.currentState} " +
            "popups=${popupWebViews.size} customView=${customView != null}"
        DiagnosticTrace.record(message)
        Log.e(TAG, message)
    }

    private fun sanitizeUrl(url: String?): String {
        if (url == null) return "null"
        return runCatching {
            val uri = Uri.parse(url)
            "${uri.scheme}://${uri.host}${uri.path}"
        }.getOrDefault("invalid-url")
    }

    private fun showCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        DiagnosticTrace.record("custom view show requested ${diagnosticState()}")
        hideCustomView()
        if (view == null || activity.isFinishing || activity.isDestroyed) {
            callback?.onCustomViewHidden()
            return
        }

        customView = view
        customViewCallback = callback

        val decor = activity.window.decorView as ViewGroup
        (view.parent as? ViewGroup)?.removeView(view)
        decor.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        view.keepEdgeTouchesInApp()
        activity.window.enterImmersiveMode()
        DiagnosticTrace.record("custom view shown ${diagnosticState()}")
    }

    private fun hideCustomView() {
        val view = customView ?: return
        DiagnosticTrace.record("custom view hide ${diagnosticState()}")
        val decor = activity.window.decorView as ViewGroup
        decor.removeView(view)
        customView = null

        val callback = customViewCallback
        customViewCallback = null
        runCatching { callback?.onCustomViewHidden() }

        activity.window.enterImmersiveMode()
    }

    fun handleBack(): Boolean {
        if (!active) return true
        if (customView != null) {
            hideCustomView()
            return true
        }
        if (currentWebView?.canGoBack() == true) {
            currentWebView?.goBack()
            return true
        }
        return false
    }

    fun onPause() {
        DiagnosticTrace.record("controller onPause ${diagnosticState()}")
        pauseAudio(forScreenOff = false)
    }

    fun onScreenOff() {
        DiagnosticTrace.record("controller onScreenOff ${diagnosticState()}")
        pauseAudio(forScreenOff = true)
    }

    fun onCoverClosed() {
        DiagnosticTrace.record("controller onCoverClosed ${diagnosticState()}")
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        activity.window.decorView.keepScreenOn = false
        currentWebView?.keepScreenOn = false
        popupWebViews.forEach { it.keepScreenOn = false }
        customView?.keepScreenOn = false
        pauseAudio(forScreenOff = true)
    }

    private fun pauseAudio(forScreenOff: Boolean) {
        if (isDisposed) return

        val alreadyPaused = isPaused
        isPaused = true
        speechBridge.setActive(false)
        (currentWebView as? BeastAcademyWebView)?.cancelActiveTouches("pause screenOff=$forScreenOff")

        hideCustomView()
        popupWebViews.toList().forEach(::destroyPopupWebView)

        val wv = currentWebView
        val audioMuted = wv == null || setWebViewAudioMuted(wv, true)
        DiagnosticTrace.record("pauseAudio screenOff=$forScreenOff audioMuted=$audioMuted ${diagnosticState()}")

        // MUTE_AUDIO is the only WebView API that synchronously silences every audio source.
        // If an old provider lacks it, destroying the renderer is the only reliable fallback
        // for the explicit screen-off requirement.
        if (forScreenOff && !audioMuted) {
            Log.w(TAG, "WebView audio muting is unsupported; destroying WebViews on screen-off")
            cancelPendingWebViewPause()
            recreateOnResume = true
            destroyMainWebView(wv)
            pauseCompletion.invalidate()
            return
        }

        if (alreadyPaused) return
        val generation = pauseCompletion.begin()
        if (wv == null) return

        val timeout = Runnable {
            pendingWebViewPause = null
            finishWebViewPause(wv, generation)
        }
        pendingWebViewPause = timeout
        mainHandler.postDelayed(timeout, AUDIO_STATE_CLEANUP_TIMEOUT_MS)

        runCatching {
            wv.evaluateJavascript(WebViewScripts.pauseAudio) {
                finishWebViewPause(wv, generation)
            }
        }.onFailure {
            Log.w(TAG, "Unable to clean up WebView playback state", it)
            finishWebViewPause(wv, generation)
        }
    }

    private fun finishWebViewPause(wv: WebView, generation: Long) {
        if (!isPaused || currentWebView !== wv || !pauseCompletion.complete(generation)) return
        cancelPendingWebViewPause()
        DiagnosticTrace.record("webview pausing generation=$generation ${diagnosticState()}")
        runCatching { wv.onPause() }
        DiagnosticTrace.record("webview paused generation=$generation")
    }

    private fun cancelPendingWebViewPause() {
        pendingWebViewPause?.let(mainHandler::removeCallbacks)
        pendingWebViewPause = null
    }

    private fun setWebViewAudioMuted(wv: WebView, muted: Boolean): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) return false
        return runCatching {
            WebViewCompat.setAudioMuted(wv, muted)
            true
        }.onFailure {
            Log.w(TAG, "Unable to ${if (muted) "mute" else "unmute"} WebView audio", it)
        }.getOrDefault(false)
    }

    fun onResume() {
        DiagnosticTrace.record("controller onResume before ${diagnosticState()}")
        if (isDisposed) return
        isPaused = false
        speechBridge.setActive(true)
        pauseCompletion.invalidate()
        cancelPendingWebViewPause()

        activity.window.enterImmersiveMode()

        if (recreateOnResume) {
            recreateOnResume = false
            requestRecovery(RecoveryReason.MANUAL_RELOAD)
            return
        }

        val wv = currentWebView ?: return
        wv.onResume()
        DiagnosticTrace.record("webview resumed ${diagnosticState()}")
        setWebViewAudioMuted(wv, false)
    }

    fun shutdown() {
        if (isDisposed) return
        isDisposed = true
        pauseCompletion.invalidate()
        cancelPendingWebViewPause()
        destroyMainWebView(currentWebView)
        speechBridge.shutdown()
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
