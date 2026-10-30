# OmniFlow Search — independent Android APK

- applicationId: `dev.omniflow.search`.
- Source code remains temporarily in Kotlin package `dev.omniflow.omniflow` to reuse the Core 14 native search implementation; package identity and app sandbox are separate from Core.
- Native Kotlin Android app only; no Flutter engine, WebView, Media3, ZIP host or other OmniFlow APK required.
- The app owns its search rules and appearance preferences. It never reads Core 14 private DataStore or migrates old user data.
- Other OmniFlow applications will only be reached through explicit, versioned Android IPC after protocol implementation.
- Android SDK API 36, JDK 17, Gradle 8.13 and AGP 8.13.2. The Gradle wrapper properties record the distribution version, but no wrapper binary is vendored; use an installed `gradle`.
- Build from repository root with `bash scripts/build_search.sh` or `powershell -File scripts/build_search.ps1`.
- Debug APK target: `apps/search/app/build/outputs/apk/debug/app-debug.apk`. This path is a **build output path**, not a claim that an artifact has been produced.

## Delivery boundaries

P0: native glass search, app name/package/pinyin, launcher shortcuts when permitted, user-configured activity entries, contacts/calendar on explicit permission, search source CRUD, web URL routing, system settings and bounded calculator.

P1/P2: optional Notes/Todo/RSS IPC, in-app search adapters, QR capture and screen OCR. They are not installed by the P0 Search package.

This branch is source work. Actual Android SDK compile and device tests must be recorded separately.
