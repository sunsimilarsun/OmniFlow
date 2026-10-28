#!/usr/bin/env python3
"""No-SDK structural checks, not a replacement for flutter analyze/test/build."""
from pathlib import Path
import re
root=Path(__file__).resolve().parent.parent
required=[
 'pubspec.yaml','lib/main.dart','native/android/RouterEntryActivity.kt',
 'test/support/legacy_router/searchevo_importer.dart',
 'lib/src/pages/router_settings_page.dart','lib/src/services/route_engine.dart',
 'lib/src/services/android_router.dart','lib/src/services/route_repository.dart',
 'native/android/MainActivity.kt','scripts/bootstrap.ps1','scripts/bootstrap.sh',
 'test/route_engine_test.dart','docs/PRD.md','docs/API_SPEC.md',
 'docs/ACCEPTANCE.md','docs/ARCHITECTURE.md','docs/ROADMAP.md'
]
for x in required:
 assert (root/x).is_file(), f'missing: {x}'
assert not (root/'lib/src/pages/searchevo_import_page.dart').exists(), (
 'Retired SearchEvo import UI must not return to the application')
workspace=(root/'lib/main.dart').read_text(encoding="utf-8")
assert 'HomePage(' not in workspace and 'home_page.dart' not in workspace
# Single lazy workspace root delegates feature constructors to the full shell.
assert "home: FullWorkspacePages.destination(" in workspace and "initialRoute: '/'" in workspace
composition=(root/'lib/src/workspace/full_workspace_pages.dart').read_text(encoding="utf-8")
assert "WorkspaceDestination.settings => const RouterSettingsPage()" in composition
assert "const RouterSettingsPage(searchOnly: true)" in composition
assert "WorkspaceDestination.unsupported => const UnsupportedWorkspacePage()" in composition
assert "LegacyMailRetirement" not in workspace + composition
assert "RetiredMailPage" not in workspace + composition
assert "MailLoginPage" not in workspace and "MailInboxPage" not in workspace
flutter=(root/'lib/src/services/android_router.dart').read_text(encoding="utf-8")
kotlin=(root/'native/android/MainActivity.kt').read_text(encoding="utf-8")
assert 'dev.omniflow/router' in flutter and 'dev.omniflow/router' in kotlin
assert all(x in kotlin for x in ('getLaunchableApps','openUrl','ACTION_VIEW','setPackage','NO_HANDLER'))
assert '自动回退' in kotlin and 'startActivity(intent)' in kotlin
assert 'QUERY_ALL_PACKAGES' not in kotlin
for p in [*root.joinpath('lib').rglob('*.dart'), *root.joinpath('test').rglob('*.dart')]:
 s=p.read_text(encoding="utf-8")
 assert not re.search(r'\\\\s\+',s),f'suspect doubled regex escape: {p}'
print('结构与接口静态校验通过；未检查 Dart/Kotlin 编译。')
