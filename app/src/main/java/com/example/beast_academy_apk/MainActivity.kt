package com.example.beast_academy_apk

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.SensorManager
import android.os.Bundle
import android.os.PowerManager
import android.view.MotionEvent
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat

/** Activity owns one browser session. Updating chrome never reparents the WebView. */
class MainActivity : ComponentActivity() {
    private lateinit var controller: BeastAcademyWebViewController
    private lateinit var chrome: BrowserChrome
    private lateinit var cover: CoverGuard
    private lateinit var visibility: SessionVisibility
    private var originalBrightness = -1f

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> visibility.screenOff()
                Intent.ACTION_SCREEN_ON -> visibility.screenOn()
                else -> return
            }
            syncSession()
            DiagnosticTrace.record("screen action=${intent?.action} visibility=$visibility covered=${cover.covered} ${controller.diagnosticState()}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticTrace.initialize(this)
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        enableEdgeToEdge()
        originalBrightness = window.attributes.screenBrightness
        val screenInteractive = getSystemService(PowerManager::class.java).isInteractive
        visibility = SessionVisibility(screenInteractive)
        chrome = BrowserChrome(
            this,
            onReload = { controller.reload() },
            onCoverTap = { cover.onTap(it) },
        )
        controller = BeastAcademyWebViewController(this, chrome)
        cover = CoverGuard(getSystemService(SensorManager::class.java)) { covered, reason ->
            DiagnosticTrace.record("cover covered=$covered reason=$reason visibility=$visibility ${controller.diagnosticState()}")
            // End the complete browser gesture before the native overlay can take input.
            syncSession()
            chrome.setCovered(covered)
            window.attributes = window.attributes.apply {
                screenBrightness = if (covered) 0f else originalBrightness
            }
        }
        setContentView(chrome)
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!controller.handleBack()) finish()
            }
        })
        DiagnosticTrace.record("activity created lockTask=${lockTaskMode()}")
    }

    override fun onResume() {
        super.onResume()
        visibility.resume()
        syncSession()
    }

    private fun syncSession() {
        cover.setActive(visibility.canRun)
        controller.setMode(visibility.mode(cover.covered))
    }

    override fun onPause() {
        visibility.pause()
        syncSession()
        super.onPause()
    }

    override fun onDestroy() {
        visibility.destroy()
        syncSession()
        unregisterReceiver(screenReceiver)
        chrome.dispose()
        window.attributes = window.attributes.apply { screenBrightness = originalBrightness }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        DiagnosticTrace.record("window focus=$hasFocus lifecycle=${lifecycle.currentState} lockTask=${lockTaskMode()}")
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        DiagnosticTrace.touch("activity-dispatch", event)
        val handled = super.dispatchTouchEvent(event)
        DiagnosticTrace.touch("activity-return", event, handled)
        return handled
    }

    private fun lockTaskMode(): Int = getSystemService(ActivityManager::class.java)?.lockTaskModeState ?: -1
}
