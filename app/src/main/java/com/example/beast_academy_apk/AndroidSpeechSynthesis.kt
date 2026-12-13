package com.example.beast_academy_apk

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.Locale

/** One main-thread speech session. A reply proxy belongs to one JavaScript document. */
class AndroidSpeechSynthesis(
    context: Context,
    private val onTtsUnavailable: () -> Unit,
) : TextToSpeech.OnInitListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tts = TextToSpeech(context.applicationContext, this)
    private var webView: WebView? = null
    private var document: JavaScriptReplyProxy? = null
    private var ready: Boolean? = null
    private var active = false
    private var closed = false
    private var nextUtteranceId = 0L
    private var utterance: Utterance? = null

    private data class Utterance(val nativeId: String, val pageId: Int, val text: String)

    fun install(view: WebView) {
        check(webView == null)
        webView = view
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            onTtsUnavailable()
            return
        }

        val origins = setOf("https://beastacademy.com")
        WebViewCompat.addWebMessageListener(view, "BeastSpeech", origins) { source, message, _, mainFrame, reply ->
            if (mainFrame && source === webView) {
                val request = runCatching { JSONObject(message.data ?: "") }.getOrNull()
                if (request != null) receive(request, reply)
            }
        }
        WebViewCompat.addDocumentStartJavaScript(view, WebViewScripts.speechPolyfill, origins)
    }

    fun detachWebView(view: WebView) {
        if (view !== webView) return
        onNavigation(view)
        webView = null
    }

    fun onNavigation(view: WebView) {
        if (view !== webView) return
        cancel()
        document = null
    }

    fun setActive(value: Boolean) {
        if (closed || active == value) return
        active = value
        if (!active) cancel()
    }

    private fun receive(request: JSONObject, reply: JavaScriptReplyProxy) {
        val type = request.optString("type")
        if (type == "connect") {
            if (reply !== document) {
                cancel()
                document = reply
            }
            return
        }
        if (reply !== document) return
        when (type) {
            "disconnect" -> {
                cancel()
                document = null
            }
            "cancel" -> cancel()
            "speak" -> speak(request.optInt("id"), request.optString("text"))
        }
    }

    private fun speak(pageId: Int, text: String) {
        if (pageId <= 0) return
        if (!active || ready == false || text.isEmpty() || text.length > TextToSpeech.getMaxSpeechInputLength()) {
            reply("error", pageId)
            return
        }
        utterance?.let { reply("end", it.pageId) } // The new utterance replaces the previous one.
        val next = Utterance((++nextUtteranceId).toString(), pageId, text)
        utterance = next
        if (ready == true) start(next)
    }

    private fun start(next: Utterance) {
        if (tts.speak(next.text, TextToSpeech.QUEUE_FLUSH, null, next.nativeId) != TextToSpeech.SUCCESS) {
            utterance = null
            reply("error", next.pageId)
        }
    }

    fun cancel() {
        val current = utterance ?: return
        utterance = null
        if (ready == true) tts.stop()
        reply("cancel", current.pageId)
    }

    override fun onInit(status: Int) {
        // Some TTS engines report failure during construction.
        mainHandler.post {
            if (closed) return@post
            ready = status == TextToSpeech.SUCCESS &&
                tts.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE
            if (ready != true) {
                utterance?.let { reply("error", it.pageId) }
                utterance = null
                onTtsUnavailable()
                return@post
            }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = progress(id, "start")
                override fun onDone(id: String?) = progress(id, "end")
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = progress(id, "error")
                override fun onError(id: String?, errorCode: Int) = progress(id, "error")
                override fun onStop(id: String?, interrupted: Boolean) = progress(id, "end")
            })
            utterance?.let(::start)
        }
    }

    private fun progress(id: String?, type: String) {
        mainHandler.post {
            val current = utterance ?: return@post
            if (current.nativeId != id) return@post
            if (type != "start") utterance = null
            reply(type, current.pageId)
        }
    }

    private fun reply(type: String, id: Int) {
        val message = JSONObject().put("type", type).put("id", id)
        document?.let { runCatching { it.postMessage(message.toString()) } }
    }

    fun shutdown() {
        closed = true
        cancel()
        webView = null
        document = null
        tts.shutdown()
    }
}
