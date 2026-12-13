# Beast Academy Android Wrapper

![Version](https://img.shields.io/badge/version-0.7.11-blue.svg)

A streamlined Android application that provides a native container for the Beast Academy online learning platform. This project is unofficial, and it's not affiliated with beastacademy.com at all. I built this for my kids.

## Visual Assets

### Launcher Icon & Splash Logo
| Launcher Icon | Splash Logo |
| :---: | :---: |
| ![Launcher Icon](app/src/main/res/drawable/logo.png) | ![Splash Logo](app/src/main/res/drawable/splash.png) |

## Version 0.7.11

The [release APK](https://github.com/JohnTheodore/beastacademy-android/releases/latest)
keeps the existing application ID and signing certificate. It runs with WebView
debugging disabled. The separate debug app uses the package suffix
`.inputlab` and contains the test fixtures.

This version handles case closure in steady light, cancels pending narration
when the session pauses, and limits native speech to the main Beast Academy
document. The browser remembers committed classroom URLs for renderer recovery.
Unsaved activity within a page can still be lost.

Chapter graphics repaint on the visible map. The input adapter recognizes pinned
v12.119.0 engines and the main v12.154.0 engine. Recurring frozen drag remains
[open](https://github.com/JohnTheodore/beastacademy-android/issues/1).
See [release validation](docs/releases/v0.7.11.txt) and the
[incident history and review](docs/reviews/2026-12-13.md).

## Build and test

Use JDK 21, Android SDK 37 and the included Gradle wrapper.

- `./gradlew assembleDebug assembleDebugAndroidTest` builds the isolated app and its tests.
  Run instrumentation only on a disposable emulator with the lab package.
- `./gradlew assembleRelease` builds the unsigned main APK.
  Pass `-PinputLab=true` to build a non-debuggable lab APK instead.
  Updating an existing installation requires the original signing certificate.
- For the host checks, use Node 24 or newer, Python 3 and unzip. Run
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
