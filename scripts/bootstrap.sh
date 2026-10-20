#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v flutter >/dev/null || { echo '请先安装 Flutter SDK，并加入 PATH' >&2; exit 1; }
if [[ -d "$root/android" ]]; then
  echo 'android/ 已存在，不覆盖。请运行 flutter pub get。'
  exit 0
fi
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
flutter create --no-pub --platforms=android --org dev.omniflow --project-name omniflow "$tmp/omniflow"
cp -R "$tmp/omniflow/android" "$root/android"
[[ ! -f "$tmp/omniflow/.metadata" ]] || cp "$tmp/omniflow/.metadata" "$root/.metadata"
dest="$root/android/app/src/main/kotlin/dev/omniflow/omniflow/MainActivity.kt"
mkdir -p "$(dirname "$dest")"
cp "$root/native/android/MainActivity.kt" "$dest"
ROOT="$root" python3 - <<'PYS'
import os
from pathlib import Path
manifest=Path(os.environ['ROOT'])/'android/app/src/main/AndroidManifest.xml'
raw=manifest.read_text(encoding='utf-8')
assert '<application' in raw, 'Flutter AndroidManifest template changed'
addition="""    <uses-permission android:name="android.permission.INTERNET" />
    <queries>
      <intent>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent>
    </queries>
"""
manifest.write_text(raw.replace('<application', addition+'    <application', 1), encoding='utf-8')
PYS
(cd "$root" && flutter pub get)
echo '工程初始化完成。运行 flutter devices，随后 flutter run。'
