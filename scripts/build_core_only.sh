#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output="${1:-$root/build/core-only}"
command -v flutter >/dev/null || {
  echo "Flutter SDK unavailable; Core-only Android build NOT_RUN" >&2
  exit 2
}
command -v python3 >/dev/null || {
  echo "Python 3 required for Core source/profile verification" >&2
  exit 2
}
# A declared capability must have exactly one stable owner in both catalogs.
(cd "$root" && python3 -m unittest discover -s tools -p 'test_module_capability_contract.py')
# Will refuse any selected Core source with a detected cross-feature dependency.
python3 "$root/tools/stage_core_profile.py" --root "$root" --output "$output"
(
  cd "$output"
  flutter pub get
  flutter analyze --no-fatal-infos lib
  flutter build apk --debug --target lib/main_core.dart
)
echo "Core-only candidate built. Do not publish without Android device validation."
