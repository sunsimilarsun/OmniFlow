# OmniFlow Router v0.1 preview
Status: Android alpha, user testing only.

## Features
- Search bar with configurable shortcut targets and prefix commands.
- Query URL templates with percent-encoding.
- Select a specific installed Android app to open a URL.
- Explicit error dialog when Android cannot launch the selected app.
- No automatic fallback to other apps.
- Built-in minimal browser and JSON rules copy/import.

## Verification
GitHub Actions runs Flutter analyze, unit tests and builds an Android debug APK.
App installation and behavior on real Android phones require manual validation.
A successful Android launch request does not prove that the target app opened the intended internal search page.

## Limitations
Launcher mode, broad system permissions, AI chat, media sniffing, website plugins, deep-link-specific routing and APK store signing are not part of this preview.
