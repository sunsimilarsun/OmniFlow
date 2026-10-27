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


## Slice 2: explicitly staged Markdown migration candidates (2026-10-27)

- Added `OpenNoteMarkdown.kt`: portable Markdown with bounded UUID/revision identity and YAML-frontmatter fields; original body appended without rewriting its content.
- `DocumentsWorkspace.stageNoteMigration` creates an **immutable named candidate** (`note-<uuid>-migration-r<revision>-<hash12>.md`) only after the user has granted a writable SAF tree. It reads the file back and validates SHA-256; retries with identical content read/verify rather than overwrite; different payloads get a distinct filename. Store `migration:<id>` projection only after validation; protect existing mapped candidates against silent tree changes.
- Exposed `stageNoteMigration` through the existing Documents MethodChannel and `DocumentsWorkspaceClient`, with an explicit per-note action in `DocumentsWorkspacePage`. This does not silently migrate or activate any records, and leaves all Room writers unchanged.
- Added `OpenNoteMarkdownTest.kt` JUnit source and registered it in `scripts/sync_content_sources.py` for generated Host syncing. **Not executed**, per user decision to batch acceptance after S00–S09 code migration.
- **Critical outstanding safety limitations:** no authority cutover, no crash-safe version pointer, no bulk migration, no application-file index rebuild, no protection against stale Room changes after a candidate is made, and no provider-level true atomic CAS. On any error the old Room record is untouched. The exported candidates must not be treated as complete user backups or current primary data.
- Next S00 step: verified commit registry and recovery for staged files, provider capability policy; then S01 bulk candidate enumeration/format preservation, hash audit and opt-in per-user cutover after code is completed. Do not clear old databases.

## Slice 3: reopen and inspect staged candidate (2026-10-27)

- Added `DocumentsWorkspace.inspectNoteMigration(itemId)` to read the persisted `migration:<UUID>` projection on demand, recheck the same SAF tree, validate recorded candidate filename, revision and SHA-256, locate document ID and recompute the actual bytes hash. Returns separate `not_staged`, `verified`, `missing`, `conflict` states; invalid projection, unavailable tree and revoked grant fail closed.
- Exposed `inspectNoteMigration` via existing channel, client and an explicit workspace UI action. It does not write, promote, delete or change the Room note.
- Validation this continuation: remote source inspection / static wiring checks only, no Kotlin/JUnit/Gradle/Flutter or Android-device execution, in accordance with deferred central acceptance. New paths remain unvalidated at runtime.
- Not complete: durable multi-version **commit pointer**, interruption journal, staged-but-unmapped orphan discovery, portable reversible migration audit, and S01 cutover. `verified` only proves candidate bytes equal the mapping hash; it does **not** prove the old Room source has not changed since staging. Old databases untouched.
- Next step: detect orphan candidates by bounded directory scan and correlate with the latest Room source revision/hash before committing; design a no-overwrite version pointer with crash recovery. Do not claim the Markdown authority transition complete.

## Slice 4–5: pending journal, source freshness, portable note.v2 staging (2026-10-27)

**Scope: implemented source and tests are pushed, but no runtime or device tests were executed. Old Room remains the sole source of truth.**

### Implemented

1. `OpenNoteMigrationPolicy.kt`: pure revision ordering, migration candidate filename parsing and old/current Room body-fingerprint policy. Rejects stale revisions, mismatched same-revision candidates, malformed hashes and invalid filename patterns.
2. `DocumentsWorkspace.stageNoteMigration`: writes a `migration_pending:<UUID>` preparation record via committed SharedPreferences **before** creating a new SAF document. A repeated matching request verifies existing bytes and can finish mapping, while an incompatible pending request is rejected. A previous committed candidate is verified before the mapping advances; malformed state fails closed.
3. `inspectNoteMigration` now distinguishes `pending_verified`, `pending_missing`, `pending_conflict`, `verified`, `missing`, `conflict` and reports `current/changed/unverified` relative to a caller-supplied B05 revision and body SHA-256. It does not promote content.
4. `scanNoteMigrationCandidates` enumerates recognized names in the already-capped SAF Notes directory, reporting up to 32 untracked filenames without loading their full contents, auto-adopting or deleting them.
5. `recoverStagedNoteMigration` requires a fresh **matching** Room revision and full body hash, revalidates the existing candidate and prior mapping, then atomically commits mapping metadata/removes the pending key. It never rewrites file content, edits Room or grants file authority.
6. `OpenNoteMarkdown.renderV2` stages richer Markdown YAML-frontmatter snapshots: UUID, title, current revision, body format and SHA, creation/edit/read/archive timestamps, favorite/inbox, tags, source label/origin, source links and outgoing relations; exact body follows frontmatter. Null source fields remain explicit. The old incomplete v1 staging remains readable; an explicit verified v1→v2 schema upgrade may write a new immutable file at the same Room revision, preserving the old candidate.
7. Flutter bridge/client and Documents workspace UI expose explicit candidate creation, bounded **20-note per action** paging including archived notes, inspection, orphan indication and user-confirmed interrupted mapping recovery. An unsuccessful item increments a visible failure count, never silently turns into a success. The per-item actions were compacted into a menu.
8. Added `OpenNoteMigrationPolicyTest.kt`, extended `OpenNoteMarkdownTest.kt` and `test/documents_workspace_client_test.dart`, and registered the journal test in Android Host sync. These tests are **source only** for the later consolidated test round.

### Explicit remaining gaps

- No file-authoritative note read/update/delete or FTS index rebuild; `migration:` is **only a staged candidate reference**, not a cutover/committed primary-file pointer.
- No all-notes verified migration manifest; the UI batch cursor is in memory, can be restarted after process death, and cannot prove all records were migrated. Failures and externally edited candidates block full cutover.
- YAML v2 contains the B05 detail response's **outgoing** relations; incoming links, collection-wide referential integrity, file imports and arbitrary external YAML edits are NOT yet fully supported. Consequently v2 is a richer snapshot, **not a tested full backup**.
- SAF cannot guarantee an atomic multi-document compare-and-swap. A real authoritative file-store requires a versioned commit pointer, durable cross-process locking and recovery semantics that account for provider capabilities and external writers.
- Source URLs/sourceKey can carry sensitive user metadata. The UI explicitly warns that these are exported to the user-authorized folder. Never include API keys from the secure credential store.
- Provider revocation, stale Room source after staging, concurrent external editor writes and corrupt projection errors are deliberately fail-closed. None of the old B05 records, media downloads, Router rules or user files were deleted.

### Validation and next action

Remote GitHub source/bridge contract inspection was performed after submissions; full Kotlin/JUnit, Gradle, Flutter, Room migration, APK build and SAF device/provider tests **were not executed**, following the user's request to test only after all module migrations are coded.

Next S00: implement a provider-safe, crash-recoverable **authoritative version commit pointer** (not the current candidate mapping), followed by S01's dedicated branch for file-backed CRUD + index rebuild and non-destructive old-Room cutover. Keep S00 Draft PR and never merge to main as feature-complete based on static inspection.

## Slice 6: portable note parser + immutable attestation (2026-10-27)

This slice **does not promote files to authoritative storage**; it makes migration data independently readable and provides a portable proof of a specifically verified candidate.

### Submitted code

- `OpenNotePortableReader.kt`: strict canonical `note.v2` frontmatter reader. Recovers UUID, revision, title, body, body format, tag list, created/updated/read/archive state, favorite/inbox state, source links and outgoing relations *directly from UTF-8 Markdown*. Rejects duplicate, missing, reordered or unknown fields; validates the body SHA-256 and round-trips through `OpenNoteMarkdown.renderV2`. This is explicitly **not a general YAML editor/importer**; arbitrary external edits must use a separate conflict flow.
- `DocumentsWorkspace.previewPortableNote`: bounded read-only file scan independent of B05 Room and private migration mapping. Selects the highest candidate revision, verifies the SHA prefix in its filename, decodes strict note.v2 and rejects conflicting same-revision v2 files. Old incomplete v1 snapshots cannot be mistaken for complete v2. Returns `authority=none` and exposes no automated actions.
- Expanded stage/read limits to a bounded 6 MiB **only for portable metadata-bearing candidates**, preserving ordinary content export's existing 2 MiB default. This accounts for legacy body size plus source/tags metadata.
- `OpenNoteAttestation.kt`: immutable JSON snapshot attestation with canonical schema, UUID, revision, candidate filename, full file SHA-256 and body SHA-256. Its deterministic filename is stored alongside the candidate; no API key, credential or executable action is included.
- `DocumentsWorkspace.attestNoteCandidate`: explicit operation requiring fresh matching Room revision/body hash, a valid candidate mapping and byte-verified canonical note.v2. Rejects conflicting same-revision attestations, writes to a new file rather than overwriting, and reads the result back. `previewPortableNote` can recognize and verify this portable marker without private mapping.
- Flutter Documents bridge, client and UI now expose explicit **file-only preview** and **user-confirmed attestation**. UI never claims that this enables Markdown primary storage or triggers Room deletion.
- Added JUnit source `OpenNotePortableReaderTest.kt`, `OpenNoteAttestationTest.kt` and Dart channel test cases, all registered for the Android Host test sync.

### Verification boundary and safety limitations

- Source code is committed/pushed and may be statically re-read for integration checks. **No full Kotlin, Flutter, Gradle, Room, APK or real Android SAF tests have been executed in this turn**, in accordance with the user's deferred-test instruction. No generated APK or migration completion claim.
- The immutable attestation is an **integrity receipt, not a signature** and NOT a writable file-authority head; a user/editor who can edit files can also generate a new hash/receipt. It is also not a complete vault backup.
- No cross-Provider atomic CAS, dual-write transaction or external-edit merge has been implemented. Duplicate/conflicting revisions are refused rather than chosen by timestamp.
- File-only preview currently scans bounded candidate filenames; arbitrary renames, oversized folders, incomplete v1 only, noncanonical metadata and corrupted files require explicit recovery paths. `note.v2` captures outgoing, not full bidirectional B05 relation graph.
- Room retains every source note and remains the active authority for create, edit, delete, search and references. Media/Router/Home remain untouched.
- Next S00 prerequisite: provider capability gating, cross-instance serialization and a durable *active-head commit protocol* with recovery. Then S01 independently implements Markdown-authoritative CRUD, external-editor merge and index rebuild before any opt-in cutover. Keep existing old DB and full migration audit.

