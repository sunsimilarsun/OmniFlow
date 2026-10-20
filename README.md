# OmniFlow

Android-first modular interaction hub. Initial deliverable: Router v0.1 — custom search shortcuts, search URL templates, explicit target Android apps, and launch errors without automatic fallback.

## Source and CI

Flutter + Kotlin. See `lib/`, `native/android/`, `scripts/`, and `.github/workflows/android-apk.yml`.

This is an **alpha test build**, not a tested production release. GitHub Actions compiles and tests the APK; on successful completion, a prerelease APK is attached to GitHub Releases.

## Local testing

```bash
bash scripts/bootstrap.sh
flutter analyze
flutter test
flutter run
```

## Privacy

Search rules are stored locally. No AI or broad system permission is required for v0.1.
