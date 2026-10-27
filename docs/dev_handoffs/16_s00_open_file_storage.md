# S00 · Open File Storage Core — slice 1 handoff

Date: 2026-10-27. Base main: `ad958d2057d249be4ba738ac8f72ac4609b65bfb`.
Branch: `feature/s00-open-file-core-20261027`.

## Scope actually implemented

- Added pure Kotlin `OpenFileRevisionPolicy` to define stable note filenames, accepted SHA-256/revision invariants, idempotent retry, external-edit conflict and stale revision rejection.
- Wired the policy into **existing explicit** `DocumentsWorkspace.publishNote` SAF export path. Unchanged export returns the old receipt; mismatched file hashes and revisions are rejected before overwrite.
- Added JUnit test source and updated `scripts/sync_content_sources.py` TEST_FILES so the generated Android host receives it. Existing source synchronization already recursively copies Kotlin production files in `native/android/content`.
- No migration, no change in B05 Room source of truth, no new storage permission, no change to media/Router/Home startup paths. This is a focused risk-reduction slice **not** an implementation of Markdown as the authoritative primary store.

## Execution evidence

- Queried GitHub main and AGENTS.md, verified no open PR at start, inspected existing `DocumentsWorkspace.kt`, `ContentDatabase.kt`, Todo and Home storage.
- Re-fetched three actual committed files; **11/11 read-only structural checks passed**, verifying shared policy, use in SAF write path, fail-closed dispositions, filenames, permission logic and presence of tests. Structural checks are NOT execution tests.
- **Not run:** Python sync test, Kotlin JUnit, Android Gradle, Room, Flutter, Debug APK, device SAF provider tests, migration. GitHub-connected environment has no verified local repo/Android SDK checkout. These remain UNKNOWN, not PASS.

## Risk / next action

- SAF `openOutputStream("wt")` still cannot guarantee atomic CAS against other editors. Existing export is a Room projection, not the authoritative store.
- Proposed revisions are checked against a known old file hash but an external writer can race between read and write. A genuine file-authoritative store must use versioned staging, read-back verification, a durable commit pointer and recovery journal.
- Current UI does not switch to Markdown file source-of-truth. Existing Room note data must remain untouched.
- Next S00 slice: add versioned SAF commit/recovery mechanics to the one existing DocumentsWorkspace, with actual provider/JUnit tests and safe rollback; only then begin S01 non-destructive Room-to-Markdown migration. Do not open S01–S09 implementation PRs claiming completed dependencies.
