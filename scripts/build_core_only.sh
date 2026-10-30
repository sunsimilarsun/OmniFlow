#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output="${1:-$root/build/core-only}"
mode="${BUILD_MODE:-release}"
purpose="${SIGNING_PURPOSE:-local-test}"
python="${PYTHON:-python3}"
flutter="${FLUTTER:-flutter}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
build_tools="${BUILD_TOOLS_VERSION:-35.0.0}"
command -v "$flutter" >/dev/null || { echo 'Flutter SDK unavailable; build NOT_RUN' >&2; exit 2; }
command -v "$python" >/dev/null || { echo 'Python 3 is required' >&2; exit 2; }
[[ "$mode" == release || "$mode" == debug ]] || { echo 'BUILD_MODE must be release or debug' >&2; exit 2; }
if [[ "$purpose" == production ]]; then
  for variable in OMNIFLOW_RELEASE_KEYSTORE OMNIFLOW_RELEASE_KEY_ALIAS OMNIFLOW_RELEASE_STORE_PASSWORD OMNIFLOW_RELEASE_KEY_PASSWORD; do
    [[ -n "${!variable:-}" ]] || { echo "Missing production signing variable: $variable" >&2; exit 2; }
  done
  [[ -f "$OMNIFLOW_RELEASE_KEYSTORE" && "$(basename "$OMNIFLOW_RELEASE_KEYSTORE")" != debug.keystore ]] || { echo 'Production keystore unavailable; use local-test for debug signing' >&2; exit 2; }
elif [[ "$purpose" == local-test ]]; then
  export OMNIFLOW_TEST_KEYSTORE="${OMNIFLOW_TEST_KEYSTORE:-${ANDROID_USER_HOME:-$HOME/.android}/debug.keystore}"
  [[ -f "$OMNIFLOW_TEST_KEYSTORE" ]] || { echo 'Existing Android test keystore required' >&2; exit 2; }
else
  echo 'SIGNING_PURPOSE must be local-test or production' >&2; exit 2
fi
aapt="$sdk/build-tools/$build_tools/aapt"
apksigner="$sdk/build-tools/$build_tools/apksigner"
if [[ "$mode" == release ]]; then
  [[ -x "$aapt" && -x "$apksigner" ]] || { echo 'Android Build Tools required for APK verification' >&2; exit 2; }
fi
"$python" -m unittest discover -s "$root/tools" -p 'test_module_capability_contract.py'
"$python" "$root/tools/stage_core_profile.py" --root "$root" --output "$output" --flutter "$flutter" --release-signing "$purpose"
output="$(cd "$output" && pwd)"
(
  cd "$output"
  "$flutter" pub get
  "$flutter" analyze --no-fatal-infos lib
  if [[ "$mode" == release ]]; then
    "$flutter" build apk --release --target lib/main_core.dart --target-platform android-arm64 --split-debug-info "$output/symbols"
  else
    "$flutter" build apk --debug --target lib/main_core.dart --target-platform android-arm64
  fi
)
if [[ "$mode" == release ]]; then
  apk="$output/build/app/outputs/flutter-apk/app-release.apk"
  "$python" "$root/tools/verify_core_release.py" --root "$root" --project "$output" --apk "$apk" --aapt "$aapt" --apksigner "$apksigner" --output "$output/core-release-info.json"
  if [[ -n "${BROWSER_ZIP:-}" ]]; then
    "$python" "$root/tools/verify_zip_release_pair.py" --apk "$apk" --module-zip "$BROWSER_ZIP" --aapt "$aapt" --apksigner "$apksigner" --output "$output/browser-pair-info.json" --signing-purpose "$purpose"
    "$python" "$root/tools/verify_zip_binary_compatibility.py" --core "$apk" --module "$BROWSER_ZIP" --output "$output/browser-binary-info.json"
  fi
fi
echo "ARM64 Core $mode built; signing purpose: $purpose."
echo 'local-test is not a production signed release. Device acceptance NOT RUN.'
