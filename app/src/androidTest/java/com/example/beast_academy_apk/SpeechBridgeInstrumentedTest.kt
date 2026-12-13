package com.example.beast_academy_apk

import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SpeechBridgeInstrumentedTest {
    @Test fun inactiveRequestsReplyToCurrentTrustedMainDocument() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".inputlab"))
        ActivityScenario.launch(InputLabActivity::class.java).use { scenario ->
            var speech: AndroidSpeechSynthesis? = null
            try {
                scenario.onActivity { activity ->
                    val bridge = AndroidSpeechSynthesis(activity) {}
                    speech = bridge
                    val view = activity.webView
                    bridge.install(view)
                    view.webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, icon: android.graphics.Bitmap?) {
                            if (view != null) bridge.onNavigation(view)
                        }

                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                            val html = if (request?.url?.lastPathSegment == "frame") """
                                <!doctype html><script>
                                BeastSpeech.onmessage = () => top.frameReplies++;
                                BeastSpeech.postMessage('{"type":"connect"}');
                                BeastSpeech.postMessage('{"type":"speak","id":1,"text":"inactive frame"}');
                                </script>
                            """ else """
                                <!doctype html><script>
                                window.frameReplies = 0;
                                window.loaded = location.pathname;
                                window.requestSpeech = () => {
                                  const utterance = new SpeechSynthesisUtterance('inactive main frame');
                                  utterance.onerror = event => window.result = event.error;
                                  speechSynthesis.speak(utterance);
                                };
                                </script><iframe src="/frame" onload="window.frameLoaded = true"></iframe>
                            """
                            return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
                        }
                    }
                }
                for (path in listOf("first", "second")) {
                    scenario.onActivity { it.webView.loadUrl("https://beastacademy.com/$path") }
                    await(scenario, "window.loaded === '/$path' && window.frameLoaded === true", "true")
                    await(scenario, "requestSpeech(); true", "true")
                    await(scenario, "window.result", "\"synthesis-failed\"")
                    assertEquals("0", evaluate(scenario, "window.frameReplies"))
                }
                scenario.onActivity { it.webView.loadUrl("https://other.invalid/untrusted") }
                await(scenario, "window.loaded === '/untrusted'", "true")
                assertEquals("\"undefined\"", evaluate(scenario, "typeof BeastSpeech"))
            } finally {
                scenario.onActivity { speech?.shutdown() }
            }
        }
    }

    private fun await(scenario: ActivityScenario<InputLabActivity>, script: String, expected: String) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            if (evaluate(scenario, script) == expected) return
            SystemClock.sleep(25)
        }
        error("Expected $script to return $expected")
    }

    private fun evaluate(scenario: ActivityScenario<InputLabActivity>, script: String): String {
        val completed = CountDownLatch(1)
        var result = "null"
        scenario.onActivity { it.webView.evaluateJavascript(script) { value -> result = value; completed.countDown() } }
        check(completed.await(5, TimeUnit.SECONDS))
        return result
    }
}
