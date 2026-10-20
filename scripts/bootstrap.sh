#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
command -v flutter >/dev/null || { echo "Flutter SDK not found"; exit 1; }
if [ ! -d "$root/android" ]; then
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  flutter create --no-pub --platforms=android --org dev.omniflow --project-name omniflow "$tmp/omniflow"
  cp -R "$tmp/omniflow/android" "$root/android"
  cp "$tmp/omniflow/.metadata" "$root/.metadata"
fi
dest="$root/android/app/src/main/kotlin/dev/omniflow/omniflow/MainActivity.kt"
mkdir -p "$(dirname "$dest")"
cp "$root/native/android/MainActivity.kt" "$dest"
ROOT="$root" python3 - <<'PY'
import os
from pathlib import Path
manifest=Path(os.environ['ROOT'])/'android/app/src/main/AndroidManifest.xml'
text=manifest.read_text(encoding='utf-8')
block='''    <uses-permission android:name="android.permission.INTERNET" />
    <queries>
      <intent>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent>
    </queries>
'''
if 'android.permission.INTERNET' not in text:
    text=text.replace('<application',block+'    <application',1)
    manifest.write_text(text,encoding='utf-8')
PY
(cd "$root" && flutter pub get)
