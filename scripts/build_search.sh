#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLE_BIN="${GRADLE_BIN:-gradle}"
command -v "$GRADLE_BIN" >/dev/null || { echo "Missing Gradle 8.13; install Gradle or set GRADLE_BIN" >&2; exit 2; }
if [[ ! -d "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}" ]]; then
  echo "Set ANDROID_SDK_ROOT or ANDROID_HOME to Android SDK (API 36 installed)." >&2
  exit 2
fi
"$GRADLE_BIN" -p "$ROOT/apps/search" :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --no-daemon
echo "APK: $ROOT/apps/search/app/build/outputs/apk/debug/app-debug.apk"
