#!/usr/bin/env python3
"""No-SDK structural guard; not a substitute for Flutter/Kotlin builds or devices."""
from pathlib import Path
import re

root = Path(__file__).resolve().parent.parent
required = [
    "pubspec.yaml", "lib/main.dart",
    "lib/src/pages/router_settings_page.dart",
    "lib/src/services/route_engine.dart",
    "lib/src/services/android_router.dart",
    "lib/src/services/route_repository.dart",
    "native/android/MainActivity.kt",
    "native/android/RouterEntryActivity.kt",
    "native/android/BrowserActivity.kt",
    "scripts/bootstrap.ps1", "scripts/bootstrap.sh",
    "test/route_engine_test.dart",
    "docs/PRD.md", "docs/API_SPEC.md",
    "docs/ACCEPTANCE.md", "docs/ARCHITECTURE.md", "docs/ROADMAP.md",
]
for item in required:
    assert (root / item).is_file(), f"missing: {item}"

flutter = (root / "lib/src/services/android_router.dart").read_text(encoding="utf-8")
kotlin = (root / "native/android/MainActivity.kt").read_text(encoding="utf-8")
router = (root / "native/android/RouterEntryActivity.kt").read_text(encoding="utf-8")
assert "dev.omniflow/router" in flutter and "dev.omniflow/router" in kotlin
assert all(x in kotlin for x in ("getLaunchableApps", "openUrl", "ACTION_VIEW",
                                  "setPackage", "NO_HANDLER", "startActivity(intent)"))
assert "自动回退" in kotlin
assert "QUERY_ALL_PACKAGES" not in kotlin
assert "class RouterEntryActivity" in router
assert "SearchEvo 备份导入（低优先级）" in (
    root / "docs/ROADMAP.md").read_text(encoding="utf-8")

# Retired Flutter Router UI and ZIP migration importer are not production paths.
retired = [
    "lib/src/import/searchevo_importer.dart",
    "lib/src/pages/searchevo_import_page.dart",
    "lib/src/widgets/glass_surface.dart",
    "lib/src/widgets/keyboard_dock.dart",
    "lib/src/widgets/local_results_panel.dart",
    "lib/src/widgets/search_source_tile.dart",
]
for item in retired:
    assert not (root / item).exists(), f"retired source unexpectedly restored: {item}"

for path in root.rglob("*.dart"):
    content = path.read_text(encoding="utf-8")
    assert not re.search(r"\\\\s\\+", content), f"suspect doubled regex escape: {path}"
    assert "package:archive/archive.dart" not in content, f"unused ZIP dependency: {path}"
print("Native Router/Settings boundaries and retired-source checks passed (not a build).")
