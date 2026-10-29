# Todo ZIP v1 / Core 13 handoff · 2026-10-29

Baseline: 8a1781ce74066f1f2d061462d41196d21b39eaa6
Branch: feature/todo-zip-v1-20261029
Status: source implementation committed; Android compile, signing and device acceptance NOT RUN. No GitHub Actions and no merge to main.

## Owned implementation

- TodoStore.kt: Tasks/tasks.json in app-private filesDir is the sole task authority; AtomicFile, PortableTodo strict codec, unique task IDs, revision fencing, normalized SHA-256 digest, verified readback and tombstones. No SQLite migration or new SQLite authority.
- TodoHostedScreen.kt: native ZIP routes list, detail and reminders; list management, child tasks, search, priority, labels, recurring rules, due date, notification settings, explicit SAF JSON export/import and corrupt-file recovery.
- TodoZipEntry.kt: fixed dev.omniflow.modules.HostedModuleEntry, self-test OMNIFLOW_HOSTED_V1:todo, bounded reconcile (128 entries) and existing NativeTodoSearchPort/TodoHomeSourcePort typed exports.
- TodoReminders.kt: existing AlarmManager scheduler retained. Alarm generation/revision/trigger checks prevent old events and duplicate notifications. Complete/delete/edit operations cancel or re-arm pending alarms. Core predeclares actual TodoAlarmReceiver, loaded via AppComponentFactory on API28+ only. No ModuleHostService impersonation.
- TodoBridge.kt and Flutter todo_client.dart: old Flutter workspace and native host share the JSON authority. Direct MainActivity Kotlin linkage removed from Todo's separate AAR. Flutter Todo UI exposes the upcoming filter.
- TodoHomeProjectionPublisher.kt: Home obtains summary via Todo-owned port, not storage access.
- Packaging: tools/package_todo_zip.py, tools/verify_todo_release_pair.py, scripts/build_todo_zip_release.ps1, offline test tools/test_todo_zip_delivery.py.
- Regression sources: native/android/test/TodoFileStoreTest.kt, NativeTodoSearchTest.kt, TodoHomePortBoundaryTest.kt. New native classes claimed in modules/source_owners.json.

## Storage design and limits

File primary is currently an APP-PRIVATE open-JSON file, not a third-party SAF tree configured as the live authority. The Core S00 WorkspaceFilePort currently supports observed/staged heads and cannot honestly acknowledge a durable editable file-primary authority. ZIP UI exposes SAF export and import, with explicit user confirmation. The UI currently limits import to 6 MiB.

Disaster recovery must be requested separately, only if the primary file fails validation. Before recovery, original damaged bytes are preserved and verified in Tasks/recovery/corrupt-SHA256.json, then alarm derivations are fenced and a validated backup is restored as a NEW aggregate identity. Eight preserved evidence files maximum; no automatic cleanup.

PortableTodo ICS codec and preflight exist but no new lossy overwrite has been enabled in Todo ZIP.

## M00 / Core ABI and system-component handoff

1. Preserve predeclared TodoAlarmReceiver and verify its actual ZIP class loading, enabled-state transitions and reboot broadcasts. API24-27 cannot use the Core's API28+ factory; fail closed. API28+ must be validated on real hardware, not inferred from Kotlin class shape.
2. Add trusted notification permission result propagation from ModuleHostActivity to the ZIP screen or a controlled refresh hook. The current user interface can manually request a reminder reconcile after grant.
3. For AI/Actions creation proposals add a trusted, explicitly user-confirmed TodoCreatePort to the Core ABI (request ID, stable task identity, draft schema, approval gate, persisted commit receipt, idempotent response). Existing frozen provider ABI only exposes Todo search/home; there is NO direct cross-module task write access yet.
4. If external Markdown/JSON editors must edit the live Todo authority, implement actual file-primary transactional CAS and conflict receipts in Core S00. Todo must not implement a second authority or claim the current observed-head API suffices.
5. Inspect full boot-time resync for large task sets and broadcast goAsync time limit; the bounded manual reconcile does not prove reboot convergence.

## Local build and acceptance procedure (manual only)

Required: Flutter 3.35.7, JDK 17, Android SDK/Build Tools 36, D8, Core APK signing key.

Run:
- python -m unittest discover -s tools -p test_todo_zip_delivery.py -v
- python tools/stage_module_profile.py --root . --module todo --preflight
- cd android; gradlew.bat :app:testDebugUnitTest --no-daemon
- scripts/build_todo_zip_release.ps1 -Output D:\OmniFlow-Todo-Release -D8Jar D:\Android\Sdk\build-tools\36.0.0\lib\d8.jar -ModuleVersion 1 -RunTests

The local PowerShell script requires environment variables:
OMNIFLOW_RELEASE_KEYSTORE
OMNIFLOW_RELEASE_KEY_ALIAS
OMNIFLOW_RELEASE_STORE_PASSWORD
OMNIFLOW_RELEASE_KEY_PASSWORD

Build/signature output (ONLY after command succeeds): Core ARM64 release APK, signed Todo ZIP, both SHA-256 files, core-release-info.json, todo-release-info.json, todo-binary-info.json, todo-release-build.log. Do not invent hashes for unbuilt artifacts.

Device tests: API28/31/33/34/36, Core-only + Todo ZIP, disable/enable, uninstall, update/rollback, restart, timezone/DST, notification/exact-alarm permission changes, recurring/deleted alarm replay, file corruption, restore and retained user data.

## Not validated / risks

Android AAR, D8, Flutter, Robolectric, signature and physical-device tests are NOT RUN in this environment (SDK, Flutter, signing certificate and an Android device unavailable). The branch is not a released or proved-installable ZIP.

Old PortableTodoLegacySqliteCapture source remains in historical repository ownership but is not a runtime migration path. Prune it in a separate scoped pass after references and test usage are removed. No edits were made to shared Core ABI or GitHub workflows.
