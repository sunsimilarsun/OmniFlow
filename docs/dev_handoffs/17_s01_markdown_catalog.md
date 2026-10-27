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

## Slice 2: new standalone Markdown-authoritative notes (2026-10-27)

### Actual source changes

- `native/android/content/OpenNotePrimaryChain.kt`: a separate versioned JSON **primary** commit format (`omniflow.note-primary-commit.v1`) for **new** standalone notes only. Each immutable commit records UUID, sequential revision, Markdown file name, full file/body SHA-256 and full parent commit SHA-256. File names encode revision/digest and are validated on reading. Any missing generation, duplicate/forked marker, noncanonical JSON or unexpected parent fails closed. 256 revisions/note is the current strict history ceiling; no destructive cleanup.
- `DocumentsWorkspace.createPrimaryNote`: writes directly to the user's granted SAF `OmniFlow/Notes` folder. Validates the new title/body/tags with the existing B05 domain validator, but does **not** call B05 Room to write. Caller retains a stable UUID and `createdAt` across retries. A durable `primary_note_pending:<id>` request receipt precedes any SAF file creation; the canonical note.v2 `.md` is written to a *new* path and verified by byte read-back, followed by a new versioned primary JSON commit marker and a full file/chain re-read. Existing bytes are never truncated. A private `primary_note:<id>` pointer is used **only as an auxiliary status/permission-retention guard**; actual authoritative content and head derive entirely from user files. Successful identical creation retries are idempotent.
- `DocumentsWorkspace.readPrimaryNote` and `listPrimaryNotes`: reconstruct current body/title/tags and source metadata from the latest complete primary commit and canonical Markdown **without a Room lookup**, including under private-index loss. Listings use the existing digest-bound pagination policy (`primary=true`, 10/page, 2000-directory-entry SAF enumeration ceiling); malformed primary-looking markers or damaged content fail the affected read/list operation.
- `DocumentsWorkspace.updatePrimaryNote`: receives an exact expected revision **and full 64-character commit hash**; rejects stale writes, advances the immutable version chain, preserves all original metadata and updates title/body/tags/archive as a new Markdown revision. A stable caller-provided `updatedAt` enables idempotent retries of the same update after uncertain replies. No old file or Room row is overwritten.
- `DocumentsWorkspaceBridge.kt` and `DocumentsWorkspaceClient`: provide the separate `createPrimaryNote/readPrimaryNote/listPrimaryNotes/updatePrimaryNote` interface on the existing on-demand SAF worker. Current Router/Home first frames do not initialize this code.
- New `PrimaryMarkdownNotesPage`: isolated file-first editor and paginated browser for new Markdown notes, with create/edit/archive, visible failures, preserved in-dialog draft after error, and a separate explicit link from the Documents workspace. **It is intentionally NOT the legacy Notes/B05 UI**, which remains backed by Room until a non-destructive audited migration and cutover.
- JUnit source `OpenNotePrimaryChainTest.kt`, extended `OpenNoteCatalogPolicyTest.kt`, Dart MethodChannel contract tests and new `test/primary_markdown_notes_page_test.dart` widget test source. Android Host test sync registers the new JUnit test.

### File shape and authority boundary

Each standalone file-first note uses:

```text
Documents/OmniFlow/Notes/
  note-<uuid>-v1-<sha12>.md
  note-<uuid>-primary-g1-<sha16>.json
  note-<uuid>-v2-<sha12>.md
  note-<uuid>-primary-g2-<sha16>.json
```

For these **new, separately created** notes, Markdown + portable primary version JSON are the authoritative data; App-private preferences are recoverable operation/status hints only. Legacy B05 notes are **not** automatically promoted and never share the new primary authoring flow. No mail/OAuth implementation.

### Known restrictions / blocking work

- **Not a complete S01 migration**. Legacy Room Notes remain authoritative, and the main Notes screen, unified Router/B05 search, Home focus cards and AI citations do not yet read the new file-first notes. S01 needs a real integration adapter, a safe per-record migration audit and read/write switching protocol, indexing/rebuild and external-editor merge before claiming full cutover.
- Android DocumentsProvider offers no general atomic cross-editor CAS. The immutable file and marker protocol detects forks and corruptions and fails closed, but an interrupted write can leave an orphan/partial file requiring explicit recovery. The process lock is not a cross-process/provider lock, and unsupported Providers require a capability/acceptance policy.
- `OpenNotePortableReader` currently supports only exact canonical emitted `note.v2`; arbitrary YAML, edits or renames from external editors are not yet imported/merged.
- The file-first editor uses a UUID and timestamps stable for retries *while the editor remains alive*. Recovery after process death, listing orphan versions, selective rollback and per-provider durability testing remain unfinished. No code deletes a user's primary version files or old SQLite.
- Updating is versioned and includes archive/unarchive. Actual hard delete, trash, cross-file relation graph, user-friendly title filenames, multi-device sync and imported attachment management remain outside this slice.
- Full Kotlin/JUnit, Gradle, Flutter, APK, physical SAF provider and migration regression tests remain **NOT EXECUTED**, per the explicit user instruction to consolidate tests after S00–S09 migration code completion. Added test source and GitHub structural checks are not proof of runtime success.

### Next slice

Implement safe adoption/migration of **existing** B05 note records into the new primary store with a migration audit (UUID, source revision, full-body hash, tags, archive, all source links), explicit conflict handling, recoverable state and file-backed derived search/index. Keep the dependency on S00 PR #92 and S01 Draft PR #93; do not modify main or clean old SQLite.
