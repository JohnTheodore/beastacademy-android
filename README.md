# Beast Academy Android Wrapper

![Version](https://img.shields.io/badge/version-0.7.15-blue.svg)

A streamlined Android application that provides a native container for the Beast Academy online learning platform. This project is unofficial, and it's not affiliated with beastacademy.com at all. I built this for my kids.

## Visual Assets

### Launcher Icon & Splash Logo
| Launcher Icon | Splash Logo |
| :---: | :---: |
| ![Launcher Icon](app/src/main/res/drawable/logo.png) | ![Splash Logo](app/src/main/res/drawable/splash.png) |

## Version 0.7.15

This release updates the Android libraries, build toolchain and browser tests.
The app suspends Web Audio when paused.
Touch or mouse input can resume playback when you return.

The [release APK](https://github.com/JohnTheodore/beastacademy-android/releases/latest)
accepts sign-in redirects through `sso.beastacademy.com` and `sso.aopsacademy.org`.
Only the main Beast Academy origin gets the lesson scripts and speech bridge.
The release keeps the application ID and signing certificate used for previous
updates. WebView debugging defaults to off.

The app starts the browser when the activity is visible and the case is open.
It supports fullscreen video and one pending new-window link. It no longer
opens Android's file picker for uploads. Renderer recovery restores a committed
classroom URL. Unsaved page state can still be lost.

The release uses Beast Academy's own lesson input handlers. The adapter for
two older website versions lives in the browser tests only. Native cancellation,
touch diagnostics and chapter tile repainting remain in the app.
Recurring frozen drag remains [open](https://github.com/JohnTheodore/beastacademy-android/issues/1).
See [release validation](docs/releases/v0.7.15.txt).

## Build and test

Use JDK 25, Android SDK 37.2, Build Tools 37.0.0 and the included Gradle wrapper.

- `./gradlew assembleDebug assembleDebugAndroidTest` builds the isolated app and its tests.
  Run instrumentation only on a disposable emulator with the lab package.
- `./gradlew assembleRelease` builds the unsigned main APK.
  Pass `-PinputLab=true` to build a non-debuggable lab APK instead.
  Updating an existing installation requires the original signing certificate.
- For the host checks, use Node 26 or newer, Python 3 and unzip. Run
  `npm ci`, `npx playwright install chromium`, then `scripts/check.sh`.
  This runs lint, builds, unit and browser tests, checks the instrumentation
  target and verifies private cached copies of the public site bundles by hash.
  No connected device is required.

## Where to start

- `MainActivity`, `SessionVisibility`, `CoverGuard` and `BrowserChrome` handle the
  activity, screen, case and native controls.
- `BeastAcademyWebViewController` owns the session. `BrowserNavigation` and
  `BrowserPolicy` govern recovery URLs, external links and browser settings.
- `AndroidSpeechSynthesis` and `WebViewScripts` coordinate speech and media.
- `BeastAcademyWebView` and `DiagnosticTrace` preserve input evidence.
  See the [capture-first runbook](docs/adb-input-runbook.txt) before testing.
- The [input ledger](docs/incidents/input-reliability-status.txt) and
  [tile incident](docs/incidents/2026-12-13-chapter-tiles/README.md)
  distinguish observed failures, repairs and remaining uncertainty.

## License

MIT License
