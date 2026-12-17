package com.example.beast_academy_apk

import android.content.Intent
import android.app.KeyguardManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class InputLifecycleInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var downTime = 0L
    private var x = 0f
    private var y = 0f

    private fun launch(
        nativeHost: Boolean = false,
        repairCancellation: Boolean = InstrumentationRegistry.getArguments().getString("baseline") != "true"
    ): ActivityScenario<InputLabActivity> {
        check(instrumentation.targetContext.packageName.endsWith(".inputlab")) {
            "Run with -PinputLab=true; never instrument the child's app process."
        }
        check(!instrumentation.targetContext.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            "Unlock the tablet before running native gesture tests; tests never change the lock state."
        }
        val intent = Intent(instrumentation.targetContext, InputLabActivity::class.java)
            .putExtra("nativeHost", nativeHost)
            .putExtra("repairCancel", repairCancellation)
        val scenario = ActivityScenario.launch<InputLabActivity>(intent)
        awaitProbe(scenario)
        awaitInputHost(scenario)
        scenario.awaitPresented { it.webView }
        scenario.onActivity {
            val location = IntArray(2)
            it.webView.getLocationOnScreen(location)
            x = location[0] + it.webView.width * .4f
            y = location[1] + it.webView.height * .4f
            DiagnosticTrace.record("test bounds=${it.webView.width}x${it.webView.height} location=${location.toList()} injection=$x,$y")
        }
        return scenario
    }

    private fun evaluate(scenario: ActivityScenario<InputLabActivity>, expression: String): String {
        val latch = CountDownLatch(1)
        var result = "null"
        scenario.onActivity { it.webView.evaluateJavascript(expression) { value -> result = value; latch.countDown() } }
        check(latch.await(5, TimeUnit.SECONDS)) { "Renderer failed to answer; preserve inputlab process" }
        return result
    }

    private fun awaitProbe(scenario: ActivityScenario<InputLabActivity>) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            if (evaluate(scenario, "!!window.probe") == "true") return
            SystemClock.sleep(50)
        }
        error("Fixture did not load")
    }

    private fun snapshot(scenario: ActivityScenario<InputLabActivity>): JSONObject =
        JSONObject(evaluate(scenario, "window.probe"))

    private fun send(action: Int, count: Int, delta: Float = 0f, ids: IntArray = IntArray(count) { it }, requireDelivery: Boolean = true) {
        if (action == MotionEvent.ACTION_DOWN) downTime = SystemClock.uptimeMillis()
        val properties = Array(count) { MotionEvent.PointerProperties().apply { id = ids[it]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(count) { MotionEvent.PointerCoords().apply {
            x = this@InputLifecycleInstrumentedTest.x + it * 80 + delta
            y = this@InputLifecycleInstrumentedTest.y
            pressure = 1f
            size = .05f
        } }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, properties, coords,
            0, 0, 1f, 1f, -1, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            val delivered = instrumentation.uiAutomation.injectInputEvent(event, true)
            if (requireDelivery) assertTrue("Input injection rejected", delivered)
        }
        finally { event.recycle() }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(40)
    }

    private fun pressThree() {
        send(MotionEvent.ACTION_DOWN, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2)
        send(MotionEvent.ACTION_POINTER_DOWN or (2 shl 8), 3)
    }

    private fun releaseThree(requireDelivery: Boolean = true) {
        send(MotionEvent.ACTION_POINTER_UP or (2 shl 8), 3, requireDelivery = requireDelivery)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 2, requireDelivery = requireDelivery)
        send(MotionEvent.ACTION_UP, 1, requireDelivery = requireDelivery)
    }

    private fun awaitInputHost(scenario: ActivityScenario<InputLabActivity>) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity {
                val view = it.webView
                ready = view.isAttachedToWindow && view.isShown && view.hasWindowFocus() &&
                    view.width > 200 && view.height > 200 && !view.isLayoutRequested
            }
            if (ready) return
            SystemClock.sleep(16)
        }
        error("Input host was not attached, visible, focused, and laid out")
    }

    // Native cancellation returns before Chromium dispatches touchcancel.
    private fun awaitCancel(scenario: ActivityScenario<InputLabActivity>): JSONObject {
        val deadline = SystemClock.uptimeMillis() + 3000
        while (SystemClock.uptimeMillis() < deadline) {
            val state = snapshot(scenario)
            if (state.getInt("cancels") > 0) return state
            SystemClock.sleep(16)
        }
        error("The browser did not receive touchcancel")
    }

    private fun assertDrags(scenario: ActivityScenario<InputLabActivity>) {
        awaitInputHost(scenario)
        val previous = snapshot(scenario).getInt("dragMoves")
        send(MotionEvent.ACTION_DOWN, 1)
        send(MotionEvent.ACTION_MOVE, 1, 60f)
        send(MotionEvent.ACTION_UP, 1, 60f)
        val deadline = SystemClock.uptimeMillis() + 3000
        var state = snapshot(scenario)
        while (state.getInt("dragMoves") <= previous && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
            state = snapshot(scenario)
        }
        assertEquals("Stale DOM contacts: $state", 0, state.getJSONArray("active").length())
        assertTrue("Single-finger drag was not delivered: $state", state.getInt("dragMoves") > previous)
    }

    @Test fun composeRepeatedMultiTouchClearsAllContacts() {
        launch().use { scenario ->
            repeat(20) {
                pressThree()
                assertEquals(3, snapshot(scenario).getJSONArray("active").length())
                releaseThree()
                assertDrags(scenario)
            }
        }
    }

    @Test fun nativeRepeatedMultiTouchClearsAllContacts() {
        launch(nativeHost = true).use { scenario ->
            repeat(20) { pressThree(); releaseThree(); assertDrags(scenario) }
        }
    }

    @Test fun composeHostRemovalDuringMultiTouchClearsAllContacts() {
        launch().use { scenario ->
            pressThree()
            assertEquals(3, snapshot(scenario).getJSONArray("active").length())
            scenario.onActivity { it.showHost = false }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(150)
            val removed = snapshot(scenario)
            DiagnosticTrace.record("test host-removed probe=$removed")
            // Clear Android's injected fingers, but keep the WebView's state available for inspection.
            releaseThree()
            scenario.onActivity { it.showHost = true }
            instrumentation.waitForIdleSync()
            awaitInputHost(scenario)
            assertEquals("Compose removal left stale contacts: $removed", 0, removed.getJSONArray("active").length())
            assertDrags(scenario)
        }
    }

    @Test fun backgroundDuringMultiTouchClearsAllContacts() {
        launch().use { scenario ->
            pressThree()
            scenario.moveToState(Lifecycle.State.CREATED)
            releaseThree(requireDelivery = false)
            scenario.moveToState(Lifecycle.State.RESUMED)
            instrumentation.waitForIdleSync()
            assertDrags(scenario)
        }
    }

    @Test fun composeRemovalWithOnlyNonzeroPointerClearsContact() {
        launch().use { scenario ->
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2, ids = intArrayOf(0, 2))
            send(MotionEvent.ACTION_POINTER_UP, 2, ids = intArrayOf(0, 2))
            assertEquals("[2]", snapshot(scenario).getJSONArray("active").toString())
            scenario.onActivity { it.showHost = false }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(100)
            val removed = snapshot(scenario)
            send(MotionEvent.ACTION_UP, 1, ids = intArrayOf(2), requireDelivery = false)
            scenario.onActivity { it.showHost = true }
            instrumentation.waitForIdleSync()
            awaitInputHost(scenario)
            assertEquals("Dummy cancel missed nonzero pointer: $removed", 0, removed.getJSONArray("active").length())
            assertDrags(scenario)
        }
    }

    @Test fun unrepairedCancellationReproducesFrozenSingleFingerDrag() {
        launch(repairCancellation = false).use { scenario ->
            val originalDocument = evaluate(scenario, "performance.timeOrigin")
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2, ids = intArrayOf(0, 2))
            send(MotionEvent.ACTION_POINTER_UP, 2, ids = intArrayOf(0, 2))
            scenario.onActivity { it.showHost = false }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(100)
            val interrupted = snapshot(scenario)
            send(MotionEvent.ACTION_UP, 1, ids = intArrayOf(2), requireDelivery = false)
            scenario.onActivity { it.showHost = true }
            instrumentation.waitForIdleSync()
            awaitInputHost(scenario)
            assertEquals("Baseline must reproduce the phantom finger", "[2]", interrupted.getJSONArray("active").toString())

            val before = snapshot(scenario).getInt("dragMoves")
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_MOVE, 1, 60f)
            send(MotionEvent.ACTION_UP, 1, 60f)
            SystemClock.sleep(150)
            val frozen = snapshot(scenario)
            assertEquals("Phantom finger must still be present", "[2]", frozen.getJSONArray("active").toString())
            assertEquals("Two-contact input must block the single-finger drag", before, frozen.getInt("dragMoves"))
            assertEquals("Reproduction must not reload the document", originalDocument, evaluate(scenario, "performance.timeOrigin"))
        }
    }

    @Test fun validFullCancellationClearsAllContacts() {
        launch().use { scenario ->
            pressThree()
            send(MotionEvent.ACTION_CANCEL, 3)
            assertDrags(scenario)
        }
    }

    @Test fun coverCancellationClearsAllContactsWithoutReload() {
        launch().use { scenario ->
            pressThree()
            scenario.onActivity { it.webView.cancelActiveTouches("cover closed test") }
            val cancelled = awaitCancel(scenario)
            assertEquals("Cover cancellation left contacts: $cancelled", 0, cancelled.getJSONArray("active").length())
            releaseThree()
            assertDrags(scenario)
        }
    }

    @Test fun repeatedInterruptionsKeepSamePageUsable() {
        launch().use { scenario ->
            val originalDocument = evaluate(scenario, "performance.timeOrigin")
            repeat(50) { attempt ->
                send(MotionEvent.ACTION_DOWN, 1)
                send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2, ids = intArrayOf(0, 2))
                send(MotionEvent.ACTION_POINTER_UP, 2, ids = intArrayOf(0, 2))
                scenario.onActivity { it.showHost = false }
                instrumentation.waitForIdleSync()
                SystemClock.sleep(50)
                val interrupted = snapshot(scenario)
                send(MotionEvent.ACTION_UP, 1, ids = intArrayOf(2), requireDelivery = false)
                scenario.onActivity { it.showHost = true }
                instrumentation.waitForIdleSync()
                awaitInputHost(scenario)
                assertEquals("Attempt $attempt stranded contact: $interrupted", 0, interrupted.getJSONArray("active").length())
                assertDrags(scenario)
                assertEquals("Test unexpectedly reloaded the document", originalDocument, evaluate(scenario, "performance.timeOrigin"))
            }
            DiagnosticTrace.record("test 50 interruptions passed with unchanged document timeOrigin=$originalDocument")
        }
    }

    @Test fun nativeChromeChangesDuringGestureKeepDocumentAndAllPointers() {
        launch(nativeHost = true).use { scenario ->
            val origin = evaluate(scenario, "performance.timeOrigin")
            var initialView: BeastAcademyWebView? = null
            scenario.onActivity { initialView = it.webView }
            pressThree()
            scenario.onActivity { activity ->
                val chrome = checkNotNull(activity.nativeChrome)
                repeat(10) { chrome.setProgress(it * 10) }
                chrome.showTtsWarning()
                chrome.setRecoveryState(BeastAcademyWebViewController.RecoveryState.HungWaiting)
                chrome.setRecoveryState(BeastAcademyWebViewController.RecoveryState.Healthy)
                assertSame(initialView, activity.webView)
                assertSame(chrome.browserHost, activity.webView.parent)
                assertTrue(activity.webView.isAttachedToWindow)
            }
            send(MotionEvent.ACTION_MOVE, 3, 30f)
            assertEquals(3, snapshot(scenario).getJSONArray("active").length())
            releaseThree()
            assertDrags(scenario)
            assertEquals(origin, evaluate(scenario, "performance.timeOrigin"))
        }
    }

    @Test fun cancellationDropsPhysicalMoveTailUntilNextDown() {
        launch(nativeHost = true).use { scenario ->
            val origin = evaluate(scenario, "performance.timeOrigin")
            pressThree()
            scenario.onActivity { it.webView.cancelActiveTouches("test interruption") }
            val cancelled = awaitCancel(scenario)
            assertEquals(0, cancelled.getJSONArray("active").length())
            send(MotionEvent.ACTION_MOVE, 3, 30f)
            releaseThree()
            assertEquals("A physical tail must not reenter Blink", cancelled.getJSONArray("events").length(),
                snapshot(scenario).getJSONArray("events").length())
            assertDrags(scenario)
            assertEquals(origin, evaluate(scenario, "performance.timeOrigin"))
        }
    }

    @Test fun confirmedPhantomContactsPreserveTransitionWithoutReset() {
        launch(repairCancellation = false).use { scenario ->
            val origin = evaluate(scenario, "performance.timeOrigin")
            var viewId = ""
            scenario.onActivity { viewId = Integer.toHexString(System.identityHashCode(it.webView)) }
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2, ids = intArrayOf(0, 2))
            send(MotionEvent.ACTION_POINTER_UP, 2, ids = intArrayOf(0, 2))
            scenario.onActivity { it.showHost = false }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(150)
            assertEquals("Baseline must strand a real contact first", "[2]", snapshot(scenario).getJSONArray("active").toString())
            send(MotionEvent.ACTION_UP, 1, ids = intArrayOf(2), requireDelivery = false)
            scenario.onActivity { it.showHost = true }
            awaitInputHost(scenario)
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_MOVE, 1, 60f)
            send(MotionEvent.ACTION_UP, 1, 60f)
            val file = java.io.File(instrumentation.targetContext.filesDir, "input-trace/suspected-stale-touch.log")
            val deadline = SystemClock.uptimeMillis() + 5000
            var trace = ""
            while (SystemClock.uptimeMillis() < deadline) {
                trace = if (file.exists()) file.readText() else ""
                if (trace.contains("POSSIBLE STALE TOUCH webview=$viewId document=")) break
                SystemClock.sleep(25)
            }
            assertTrue("No automatic snapshot for the confirmed failed document", trace.contains("POSSIBLE STALE TOUCH webview=$viewId document="))
            assertTrue("Snapshot must retain provider identity even after the ring rotates", trace.startsWith("session package=") && trace.contains("providerVersion="))
            assertTrue("Snapshot must include the native transition", trace.contains("stage=webview-$viewId-dispatch action=ACTION_DOWN"))
            assertTrue("Snapshot must include DOM evidence", trace.contains("dom webview=$viewId"))
            assertEquals("Recorder must leave the failure available", "[2]", snapshot(scenario).getJSONArray("active").toString())
            assertEquals("Recording must not reload", origin, evaluate(scenario, "performance.timeOrigin"))
        }
    }

    @Test fun liveRecoveryFiltersOnlyKnownPhantomContactsWithoutReload() {
        launch(repairCancellation = false).use { scenario ->
            val origin = evaluate(scenario, "performance.timeOrigin")
            evaluate(scenario, """
              window.fixtureEngine={moves:0,onMouseEvent(event){
                if(event.touches.length>1)return;
                if(event.type!=='touchstart')event.preventDefault();
                if(event.type==='touchmove'&&event.touches.length===1){
                  if(!(event instanceof TouchEvent)||!event.isTrusted||!event.currentTarget)throw Error('Invalid event facade');
                  this.moves++;
                }
              }};
              for(const type of ['touchstart','touchmove','touchend'])document.querySelector('canvas').addEventListener(type,event=>fixtureEngine.onMouseEvent(event),{passive:false});
            """.trimIndent())
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2, ids = intArrayOf(0, 2))
            send(MotionEvent.ACTION_POINTER_UP, 2, ids = intArrayOf(0, 2))
            scenario.onActivity { it.showHost = false }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(150)
            assertEquals("Interruption must first strand the baseline contact", "[2]", snapshot(scenario).getJSONArray("active").toString())
            send(MotionEvent.ACTION_UP, 1, ids = intArrayOf(2), requireDelivery = false)
            scenario.onActivity { it.showHost = true }
            instrumentation.waitForIdleSync()
            awaitInputHost(scenario)
            assertEquals("[2]", snapshot(scenario).getJSONArray("active").toString())
            fun drag() {
                send(MotionEvent.ACTION_DOWN, 1)
                send(MotionEvent.ACTION_MOVE, 1, 60f)
                send(MotionEvent.ACTION_UP, 1, 60f)
            }
            drag()
            assertEquals("0", evaluate(scenario, "fixtureEngine.moves"))
            val source = instrumentation.targetContext.assets.open("live-touch-recovery.js").bufferedReader().use { it.readText() }
            evaluate(scenario, "($source)(fixtureEngine,[2]); true")
            drag()
            assertTrue(evaluate(scenario, "fixtureEngine.moves").toInt() > 0)
            assertEquals("Raw browser state must remain available", "[2]", snapshot(scenario).getJSONArray("active").toString())
            assertEquals(origin, evaluate(scenario, "performance.timeOrigin"))
            val beforeMulti = evaluate(scenario, "fixtureEngine.moves")
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2)
            send(MotionEvent.ACTION_MOVE, 2, 60f)
            send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 2, 60f)
            send(MotionEvent.ACTION_UP, 1, 60f)
            assertEquals("A real second finger must not be filtered", beforeMulti, evaluate(scenario, "fixtureEngine.moves"))
            evaluate(scenario, "__beastTouchRecovery20261019.undo()")
            val beforeUndo = evaluate(scenario, "fixtureEngine.moves")
            drag()
            assertEquals("Undo restores the original behavior", beforeUndo, evaluate(scenario, "fixtureEngine.moves"))
        }
    }
}
