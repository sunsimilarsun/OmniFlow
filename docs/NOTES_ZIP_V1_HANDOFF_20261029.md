# Notes ZIP v1 — Core 13 isolated development handoff (2026-10-29)

## Frozen inputs and ownership

- Repository: sunsimilarsun/OmniFlow
- Base commit: 8a1781ce74066f1f2d061462d41196d21b39eaa6
- Dedicated branch: feature/notes-zip-v1-20261029
- Frozen Core interfaces: ModuleHostContractV1, HostedModuleScreen, ZipHostedModuleEntrypointV1, ZipModuleProviderEntrypointV1, RouterNoteCapturePort.
- New native production classes belong to Notes; modules/source_owners.json registers their ownership.
- Single writer: existing DocumentsWorkspace : WorkspaceFilePort. No Room/SQLite migration, second database or second SAF writer.
- No GitHub Actions, main merge, user data migration or local ZIP installation.

The execution environment could access the private GitHub repository using repository tools, but could not clone it into a Git worktree or access the Windows SDK/Flutter, Android device or developer signing key. A remote branch was created at the requested base SHA. A local worktree was NOT created. All changes listed here are committed source, not verified Android deliverables.

## Changes

1. native/android/content/NotesZipEntry.kt: fixed dev.omniflow.modules.HostedModuleEntry, typed Notes capture/Workspace provider, selfTest reply OMNIFLOW_HOSTED_V1:notes, four screens, and a bounded, cursor-resumable index job that scans at most 10 verified notes per invocation. Index preferences are derived metadata, never authoritative note data.
2. native/android/content/NotesHostedScreen.kt: native Android library, editor, reader, content pages, directory grant and Markdown selection, literal Chinese search, verified create/update/read, collision-preserving edit conflict handling, working-file external editor handoff and import confirmation, reversible soft delete, real ZIP backup and isolated restore.
3. native/android/content/DocumentsWorkspace.kt: process-wide primary write lock shared by Notes adapters, without changing the immutable commit format. No cross-provider CAS guarantee is implied.
4. tools/package_notes_zip.py: package the independent Notes feature AAR with D8 and Core as compile-only classpath, enforce single DEX, exclude Core/foreign business classes, and reuse zip_probe_bundle.build with module notes and minCoreVersionCode 13.
5. tools/verify_notes_zip_pair.py: check actual Core APK version 13, fixed Notes module manifest, full JAR signature, and exact APK/JAR X.509 signer certificate fingerprint. The build also invokes verify_zip_binary_compatibility.py. Static verification cannot prove Android ART operation.
6. scripts/build_notes_zip.ps1: local staging, release AAR compilation, optional source tests, D8 packing, explicit-key jarsigner, SHA output, certificate pair and R8 ABI checks. Requires an already-built matching Core 13 APK.
7. tools/test_package_notes_zip.py and native/android/test/NotesZipEntryTest.kt: targeted test source added, NOT executed in the current environment.

## Safety boundaries

- Markdown files in the user-granted Notes/Fresh folder and their immutable version/commit chain remain the business authority. A create retry retains item ID, createdAt and original content. A version update uses expectedRevision plus full parent commit SHA, with read-back verification.
- When the original note changes during an attempted save, the user-confirmed unsaved draft is first persisted under a distinct note identity and receipt verified, then the UI presents original and conflict-copy excerpts and navigation. If copy saving fails, the UI reports non-success and does not overwrite the original.
- The external editor receives a mutable, separate -external.md working copy. The immutable primary revisions are never exported writable. Import compares external full SHA and original revision and leaves the working copy intact.
- Delete is presently reversible soft deletion mapped to existing archivedAt metadata. The default catalog hides archived/deleted entries and offers an explicit switch to show/recover them. Permanent physical deletion and a first-class separate tombstone state are NOT implemented.
- Search is literal Unicode (supports Chinese), paginated with snapshot cursors, not pinyin. A no-match page is not claimed to be complete until the cursor ends.
- FreshNotesBackupArchive is canonical bounded ZIP with member SHA verification and excluded credential-like data. Backup rejects outstanding external modifications. Restore only proceeds into a new/empty Notes/Fresh target, does not overwrite other Notes or restore secrets, Room records or other module state.
- Existing OpenNotePrimaryChain.MAX_REVISIONS is 256. This is NOT the S00 epoch protocol that supports 256+ history for other workspace operations.
- Core 13 RouterNoteCapturePort.saveUserConfirmed returns Unit. The Notes FreshNoteCapture adapter checks the file_primary receipt internally; the Core ABI cannot return structured note identity and commit SHA to Router/Browser/RSS/AI without a versioned extension approved by M00. Do not fabricate success receipts.
- Permission revocation, quota or provider failure, malformed/modified file, interrupted write and cursor invalidation must be treated as non-success. Device-specific provider behavior is not yet verified.

## Local Windows builder (NOT executed in this environment)

Supply real paths, a Core13 APK signed by the same key and the signing environment variables. Use the Core13 APK hash below only if it is exactly the test artifact from the compatibility handoff.

    $env:OMNIFLOW_NOTES_KEYSTORE = 'D:\Android\User\debug.keystore'
    $env:OMNIFLOW_NOTES_KEY_ALIAS = 'androiddebugkey'
    $env:OMNIFLOW_NOTES_STORE_PASSWORD = 'android'
    $env:OMNIFLOW_NOTES_KEY_PASSWORD = 'android'
    .\scripts\build_notes_zip.ps1 -Output 'D:\Android\Builds\OmniFlow-notes-zip-20261029' -CoreApk 'D:\Android\Builds\OmniFlow-core-browser-compat-20261029\artifacts\OmniFlow-Core-0.3.4+13-arm64-test.apk' -D8Jar 'D:\Android\Sdk\build-tools\35.0.0\lib\d8.jar' -AndroidSdk 'D:\Android\Sdk' -RunTests -ExpectedCoreSha256 '5737c8b3bf24636e4aafdbd82be63733e06bc032c04cb9fc1fa6b96dd7b81f8e'

The example paths are NOT verified as present. Production requires an actual production signing key and matching signed Core APK; never commit private keys or passwords. Success of the script would create artifacts/OmniFlow-Notes-v1.zip and its .sha256, validation/notes-signature-pair.json and validation/notes-binary-compatibility.json. No binary artifact was produced in the current environment, so no ZIP hash or signed release is claimed.

## Test and acceptance matrix

| Scenario | Source evidence | Actual execution |
| --- | --- | --- |
| Create, retry, restart read, persistent ID and SHA | DocumentsWorkspace, OpenNotePrimaryChain and native editor | Not run on Android |
| Update with expected revision, parallel conflict and preserved copy | DocumentsWorkspace updatePrimaryNote and new conflict UI | Not run |
| Chinese search, pagination and invalid query | PrimaryNoteSearchPolicy, OpenNoteCatalogPolicyTest, new NotesZipEntryTest | New test source added; not run |
| External edit and import/permission/hash conflict | DocumentsWorkspace open/inspect/importExternalPrimaryNote and native UI | Not run on Android provider |
| Reversible soft delete/restore | Existing archivedAt metadata and native UI | Not run; permanent delete incomplete |
| Provider quota, malformed UTF-8, interrupted write and revoked grant | DocumentsWorkspaceRecoveryTest and provider error policy | Existing tests not rerun; device tests missing |
| Backup corrupt ZIP, secrets exclusion, isolated empty restore | FreshNotesBackupArchiveTest and DocumentsWorkspace restore | Existing tests not rerun; device restore missing |
| Signed ZIP install, update/rollback and Core 13 R8 linkage | Package, certificate pair, binary ABI scripts and Core host | Not run with APK/ZIP/device |
| Router/Browser/RSS/AI structured capture receipt | FreshNoteCapture, RouterNoteCaptureAdapter | Internal validation only; M00 ABI extension required |

## Known gaps and integration requirements

- M00: decide on a backward-compatible structured note.save receipt protocol. Do not mutate the frozen Core13 Unit interface on this branch.
- Notes: compile/test the fixed host pairing; run ART, four-screen UI, SAF providers, external editor, first install, upgrade and rollback on a real device before calling ZIP ready.
- Notes: robust process-death recovery for oversized unsaved editor drafts needs an intentionally bounded provisional draft mechanism; storing a large draft in the screen Bundle can exceed binder transaction size. Current large draft handling is NOT accepted.
- Notes: permanent delete/tombstone, primary revision rollover beyond 256, metadata editing by external apps, and provider-level cross-process CAS remain unimplemented.
- M00: integrate ownership manifest and Core 13 paired binary gates, while retaining signed ZIP update/rollback checks, logs and SHA. Do not merge main without explicit user approval.

Status: committed source candidate only. No verified signed ZIP or full end-to-end acceptance.
