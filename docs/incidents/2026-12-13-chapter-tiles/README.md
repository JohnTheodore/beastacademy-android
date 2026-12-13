# Missing chapter tile artwork on December 13, 2026

The user reported that graphics above the labels for Perimeter, Perimeter Basics, and other tiles in Chapter 3, “Perimeter & Area,” were missing. The tablet was running debug 0.7.9 (16) on Android 17 with Vanadium WebView 159.0.8154.58.0 and Beast Academy v12.154.0. The agent restored the artwork in the original document, then verified automatic repainting after the in-place debug 0.7.10 (17) update. Post-update verification is agent-only.

## Investigation

The initial screenshot, WebView state, diagnostic export, and installed APK were preserved before inspection. WebView inspection was already available. All 98 HTML image elements had a nonzero natural width. Seventeen of 25 regular 320 × 320 Rive canvases had fully transparent backing stores. The additional 1440 × 1440 canvas had pixels. The affected tiles shared a loaded Rive file, animation frame counters advanced, and there was no current context loss. Retained DNS errors involved other requests. The investigation found no failed tile download and did not capture the event that originally cleared the canvases.

The observed `drawOnChanged` path skips painting when the artwork and size are unchanged and no redraw is pending. A single `_needsRedraw` request recovered Perimeter. The same request recovered the other 16 blank tiles in the same WebView process and document. In a controlled test on 0.7.9, clearing Perimeter left it blank after a window resize event. Clearing the 24 regular canvases after the first recreated the original pattern of 17 blank tiles because the other canvases repainted. These tests reproduced the persistent blank state after deliberate pixel loss.

## Deployment and verification

Debug 0.7.10 (17) was installed in place on the Pixel Tablet, and the installed APK was verified against the build. After the update the agent reopened Chapter 3 in a new document. Its [document-start script](../../../app/src/main/assets/chapter-tile-redraw.js) requests one paint through Rive's existing loop on visibility and navigation changes, scroll end, context restoration, and every five seconds while the chapter map is visible.

On the updated document, clearing the same 24 canvases briefly left the same 17 blank. All 25 regular tiles regained pixels without interaction. Horizontal scrolling and background/return were also checked. Offscreen tiles repainted after scrolling back. Three modeled JavaScript tests passed with `node --test scripts/test-chapter-tile-redraw.mjs`. `./gradlew --offline assembleDebug testDebugUnitTest` passed.

The original trigger, recurrence rate, and battery impact remain unknown. The script depends on the site's class names, React internals, and Rive's private redraw flag. Recovery also depends on an advancing render loop and loaded artwork.

## Evidence

The original capture and checksums are retained privately. The following names refer to files in that archive.

- Baseline and renderer state are in `base/`, `before2.json`, `canvas.json`, `states.json`, and `draw.json`.
- Same-document recovery and pre-update controls are in `rest.json`, `after.json`, `control2.json`, `resize.json`, `during24.json`, and `recovered24.json`.
- Build, installation, and updated-document checks are in `node-tests`, `build`, `install`, `new/`, `apkcontrol.json`, `apkafter.json`, `back.json`, `resume2.json`, and `endstate.json`.
- See the [0.7.10 release notes](../../releases/v0.7.10.txt) for the wrapper change.
