# S01 · Markdown file-only catalog — independent continuation

Date: 2026-10-27.
Repository: `sunsimilarsun/OmniFlow`
Base dependency: S00 Draft PR #92 / `feature/s00-open-file-core-20261027` at `11847d45a1a4201cd6adee4d9385c1fbf640ba25`.
Development branch: `feature/s01-markdown-file-catalog-20261027`. PR targets the S00 branch rather than `main`; nothing is force-pushed or merged.

## Implementation committed in this slice

This is the **first user-visible, Room-independent file catalog**, not the file-authoritative Notes CRUD cutover.

1. `native/android/content/OpenNoteCommitChain.kt`: exposes the existing canonical file marker identity parser to other read-only consumers. Does not introduce a second commit format.
2. `native/android/content/OpenNoteCatalogPolicy.kt`: pure bounded directory inventory. Only valid `note-UUID-commit-gN-SHA.json` markers make an item discoverable; uncommitted standalone Markdown candidates are not silently promoted. Deduplicates UUID, sorts lexicographically and uses keyset pagination (1–10 items/page). Cursor carries SHA-256 over the *entire visible filename inventory*. Changed directory, forged cursor, or malformed commit-like filename fails closed instead of skipping entries. The Android DocumentsWorkspace already caps directory enumeration at 2000.
3. `DocumentsWorkspace.listPortableNoteCatalog`: explicit on-demand SAF listing, without accessing B05 Room or Flutter's search index. Each returned item first resolves the append-only candidate commit chain, checks exact Markdown filename/whole-file SHA, parses canonical `note.v2` including metadata and checks the matching portable attestation. Incomplete/broken chains or mismatched bytes prevent the entire page from being returned. Returns only bounded title, UUID, revision, tags, archive status, update time and generation; **never returns body text during listing**.
4. Existing `DocumentsWorkspaceBridge.kt` / `DocumentsWorkspaceClient` add a single `listPortableNoteCatalog` method; no Router/Home startup I/O or additional storage permission.
5. Added `PortableNotesCatalogPage` with a true file-only paginated list and read-only per-note preview through existing `previewPortableNote`. A clear label says candidates are **not** the authoritative Notes store. File-catalog errors invalidate already shown rows. The Documents workspace exposes the page via explicit user action. No second SQLite content store, no background scanning, and no editing side effects.
6. Test sources: `native/android/test/OpenNoteCatalogPolicyTest.kt`, `test/portable_notes_catalog_page_test.dart` and extended `test/documents_workspace_client_test.dart`. Registered the JVM test in `scripts/sync_content_sources.py` for generated host synchronization.

## Data/security invariants

- All catalog results originate from a user-granted SAF tree; external/private third-party application directories are not scanned.
- Existing `note.v2` strict reader preserves body/metadata through canonical roundtrip. No arbitrary YAML or renamed/unrecognized Markdown is silently adopted.
- Only committed and attested **candidate** versions appear; this is not proof that old B05 source has not changed. `authority=none` is explicitly returned.
- Directory changes between pages invalidate the cursor; in-place edits are detected when each corresponding candidate is read, not by the filename-only cursor.
- Directory enumeration remains capped at 2000 items; larger catalogs require a separately designed indexed paging strategy. Avoid claiming unbounded scale/performance or universal provider semantics.
- If any row is corrupt, the affected page errors rather than dropping it. No user files or old SQLite records are deleted/overwritten.

## Execution and verification status

- GitHub branch/PR ancestry and AGENTS.md checked before this slice. Production, Flutter and test source committed and remote-read static checks can verify presence/wiring.
- **Not run:** Android JUnit, Kotlin/Gradle/Room compile, Flutter analyze/test, SAF provider device tests, same-signed update, Debug APK. The user explicitly requested consolidated testing only after all S00–S09 migration code is completed.
- Added test **source** is not an executed passing test; module is Draft and not device validated.

## Next slice / blockers

S01 still needs a verified file-authoritative create/update/archive/delete implementation, metadata-preserving revision edits, external editor conflict resolution, full search/FTS derived-index rebuild, large vault paging, migration-wide audit and user-controlled per-note or all-note cutover. It must first rely on S00's yet-unfinished provider capability policy, cross-process concurrency strategy and durable authority activation protocol. Old B05 Room remains authoritative until those conditions are met. Neither this catalog nor an immutable candidate commit is a complete backup.

S02–S09 have not been implemented by this branch. Subsequent S01 changes should stay in this isolated branch/PR, with the S00 dependency tracked explicitly and no direct writes to main.

## Delivery checkpoint

- Independent Draft PR: [#93](https://github.com/sunsimilarsun/OmniFlow/pull/93), base `feature/s00-open-file-core-20261027` (Draft PR #92).
- Source re-fetched from S01 remote branch, and 23/23 source/bridge/static boundary assertions matched the intended implementation. **These are NOT runtime/compile tests**.
- All Android, Flutter, unit, integration, device, migration and APK tests remain deliberately unexecuted pending consolidated acceptance.
- GitHub branch/PR state, commit SHA, changed-file list and final next-step are reported in the PR and the development conversation. This handoff deliberately does not self-reference its own SHA.
- Next functional slice: a versioned file-authoritative note write interface guarded by provider capability, concurrency/fork policy, explicit activation and non-destructive migration audit. Do not alter existing B05 Room writes merely because candidate listing works.
