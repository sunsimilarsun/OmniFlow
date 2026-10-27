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



## Slice 7: portable append-only candidate commit chain (2026-10-27)

### Implemented / pushed (not runtime-validated)

- New `native/android/content/OpenNoteCommitChain.kt` represents a portable, **candidate-only** version chain. Canonical JSON contains UUID, generation, prior full commit SHA-256, source revision, candidate filename and full file/body SHA-256. Immutable filenames derive from generation and commit digest. Strict decode/resolve rejects malformed filenames, noncanonical JSON, missing generations, broken parent digests, duplicate/forked generations and non-monotonic source revisions. History is bounded to 256 generations per note, with explicit failure rather than silent truncation.
- `DocumentsWorkspace.commitNoteCandidate` is user-triggered, checks **current** B05 revision/body hash against the tracked `note.v2` candidate, re-reads and parses canonical Markdown, and requires a matching existing portable attestation. It writes `candidate_commit_pending:<UUID>` to private prefs **before** creating an immutable SAF commit marker. It never overwrites a preexisting differently hashed marker; read-back and chain rescan must identify this same unique tip. A repeat with matching current source and marker is idempotent and can clear an interrupted pending flag.
- `DocumentsWorkspace.inspectCandidateCommit` reconstructs the chain directly from the user-authorized SAF tree without Room/private mapping and verifies the candidate body and metadata. `previewPortableNote` follows the linked candidate head **when one exists** rather than choosing any later uncommitted candidate. Both return `authority=none`.
- New writes are serialized by an application-process-wide `candidateCommitLock`; there is **no** claim of cross-process, cloud-provider, or external-editor CAS. Tree switching is blocked when any `candidate_commit_pending:` journal exists. Current Workspace status exposes a separate pending commit count.
- Existing Documents MethodChannel, Flutter client and UI offer explicit “登记候选版本链” and read-only “核对候选版本链”. The write path needs user confirmation and never switches the original B05 create/update/delete/search paths.
- Added `native/android/test/OpenNoteCommitChainTest.kt` and Flutter channel test source; registered test in `scripts/sync_content_sources.py`.

### Verification and critical remaining work

- GitHub main/AGENTS/PR #92 HEAD were rechecked before changes. Branch source and test files committed to PR #92; **no Kotlin/JUnit, Flutter/Dart, Gradle, Room, APK or SAF device/provider tests were run**, honoring the requested final consolidated verification. Source re-read/structural consistency checks are NOT execution tests.
- Immutable marker creation is recoverable when the provider completed the write but the local pending key was not cleared. A crash **during the file write** can leave a partial marker: the reader fails closed and manual provider-file repair is required; it does not delete user files or invent a head.
- The candidate chain is **not the authoritative writable head**. It neither implements an atomic file-authoritative cutover nor handles external editors with optimistic cross-process concurrency; it is only verified staging history. A separate verified authority activation plan must close the permission, crash, fork and data-loss conditions before S01 switches CRUD.
- Changing the same note under an old Room revision or changing migration metadata does not silently replace any committed history. Old Room remains authoritative and untouched. S02–S09 remain pending.
- Next step: capability-sensitive authority activation strategy, cross-process serialization design, and a dedicated S01 branch for file-backed create/update/archive/delete and independently rebuildable file index (without relying on B05 Room).


## Slice 8: fail-closed SAF Provider capability and safe legacy export (2026-10-27)

### Baseline and dependency
- Executed against main `ad958d2057d249be4ba738ac8f72ac4609b65bfb`; original S00 #92 HEAD `11847d45a1a4201cd6adee4d9385c1fbf640ba25`; S01 #93 HEAD `424de40f8c669c5c9e4f885c0d1b7c85f6b6e346` and base S00; Batch B contract PR #95 HEAD `a46894a83b364cd4255e5d08376c0ce1833efa88`.
- Ownership: only S00 `DocumentsWorkspace.kt`, `DocumentsWorkspaceBridge.kt`, pure SAF policy, already registered JVM test source and this handoff. No main, S01, Room, UI, Router, or shared sync script edit.

### Real code in this slice
1. `OpenSafProviderPolicy.kt` is a pure Kotlin capability classifier. Persisted read/write, directory create and optional document write/rename/delete flags produce a read-only receipt. All Providers, even with write and rename flags, are explicitly `stableReplaceSupported=false`; `create_candidate` is NOT a claim of atomic file creation, durable fsync, or file-primary authority.
2. `DocumentsWorkspace.inspectProviderCapabilities(itemId?)` reports real on-demand grant and Document.COLUMN_FLAGS without writing or creating directories. Optional legacy exported note uses its existing provider document ID and name; missing/moved mappings fail closed.
3. `DocumentsWorkspaceBridge` exposes `inspectProviderCapabilities` on the existing dedicated SAF worker for subsequent S09 consumers; no Router/Home first-frame initialization.
4. **Safety change:** `publishNote` legacy export no longer truncates an already mapped user document after an optimistic SHA check. It still allows a new unique stable-name export and identical re-read retry; external rename, stale revision and changed bytes fail closed. A genuine new revision returns `UNSAFE_REPLACE_UNSUPPORTED` (or `READ_ONLY`) **before any write to the existing file**. The pre-existing explicit `publishCopy` remains a non-destructive way to save changed content under a distinct name. Pending intents for refused new operations are no longer spuriously created.
5. Extended registered `OpenFileRevisionPolicyTest.kt` with pure Provider flag/grant matrix test **source**; the existing Host sync configuration already includes this filename, while production Kotlin files are collected recursively.

### Provider and operation matrix (code-based policy, not device validation)

| Observation | Immutable create | Existing stable file replace |
| --- | --- | --- |
| Persisted read missing/revoked | `permission_lost` | `PERMISSION_REVOKED` |
| Read grant only, no persisted write | `read_only` | `READ_ONLY` |
| Write grant but no directory create flag | `unsupported` | not authorized; do not infer write safety |
| Write grant + create flag, target file lacks write | `create_candidate` (actual create may fail) | `READ_ONLY` |
| Write/create and all file write/rename/delete flags | `create_candidate` (actual create may fail) | `UNSAFE_REPLACE_UNSUPPORTED` |
| External edit/rename/revision mismatch | no automatic adoption | `EXTERNAL_EDIT_CONFLICT` / `EXTERNAL_RENAME_CONFLICT` / `STALE_REVISION` |
| Provider create/write/readback interrupted | leaves source and pending/orphan for explicit recovery | existing file never truncated by this method |

### Batch B P0 decision record / state of closure
- **P0-01 PARTIAL:** stable `Notes/note-UUID.md` is a user-facing legacy export, while S00/S01 immutable versions/markers are separate. No implemented protocol yet reconciles stable externally edited Markdown with canonical primary head. Do not promote it from an export to the authoritative file.
- **P0-02 PARTIAL:** grant and capability readout plus hard refusal of unsafe stable replacement implemented. Standard SAF flags do **not** provide atomic rename/CAS. Provider-specific failures and tree-selection truth require device tests; unsupported providers remain blocked.
- **P0-03 OPEN:** external edits must retain both user file and app draft, never auto-merge unknown frontmatter or overwrite on same-revision fork. No cross-process/provider lock or conditional atomic update exists.
- **P0-04 OPEN:** immutable chains can be rescanned, but a general pending/partial/orphan/duplicate-head/permission-change recovery inventory and automatic orphan-safe paging are still missing. Do not auto-delete user files.
- **P0-05 OPEN:** current grant eagerly creates five historic folders; full Notes/Articles/Excerpts/Tasks/Calendar/RSS/Browser/Config/AI/Media/Backups contract with lazy creates and grant switch recovery is not yet implemented.
- **P0-06 PARTIAL:** one read-only capability receipt on existing MethodChannel, but no frozen domain-agnostic stage/commit/reconcile `WorkspaceFilePort` nor S09 status stream.
- **P0-07 OPEN:** Notes directory 2000-entry and primary history 256-generation ceilings remain. Plan hash-bucketed immutable history under internal folders, manifest paging and archiving *without deleting versions*; implementation unstarted.
- **P0-08 OPEN:** old B05 source remains authoritative; a legacy-authority writer freeze, full relation/source closure, G3 activation/rollback and search index invalidation remain unimplemented.

### G0–G5 and safety assessment
- G0: inspected relevant main/PR/AGENTS, current data and S01 dependency; **documented only**.
- G1: pure Provider policy + receipt and tests **SOURCE ADDED**; Kotlin/JUnit execution **NOT RUN**.
- G2: prior candidate staging/readback/commit code remains unmodified; no new provider-tested G2 claim.
- G3: **BLOCKED** for legacy B05. New S01 standalone primary is a separate opt-in data family, not legacy migration.
- G4: existing explicit Documents UI remains; S09/provider capability UI wiring pending.
- G5: Flutter/JUnit/Gradle/APK/SAF device, process-kill and live migration: **NOT RUN**, deferred to consolidated acceptance.

**Behavioral compatibility caveat:** Updating a previously exported legacy stable file is now rejected (previously best-effort truncate). This is an intentional data-loss prevention change; use `publishCopy` for a new version until an actually atomic protocol and user-facing conflict flow exist. No old B05 data, user files, version history, source IDs, source keys or relations are deleted. The prior unverified overwrite path was not sufficient evidence for file-primary activation.

**Next S00 slice:** define and code a recoverable dual-file/safe-head protocol and stable frontmatter/external-edit conflict inventory with a provider-specific fail-closed gate. Then add lazily created logical folders and paginated history. S01 must reconcile its divergent `DocumentsWorkspace.kt` / bridge changes when it consumes updated S00; do not blindly overwrite S01 files.
