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


## Slice 9: external-edit observation and immutable evidence snapshots (2026-10-28)

### Verified start state / ownership
- Rechecked `main ad958d2057d249be4ba738ac8f72ac4609b65bfb`, S00 #92 HEAD `e53c274dadeb91cef89347126f3f57c29259f684`, and S01 #93 HEAD `0d8d7fc63d6d889cbc9ac3648bc22668f6d0f6ae`. S01 independently added legacy transactional NOTE audit and still depends on S00's stable Markdown policy. Batch B contracts remain PRE-FREEZE.
- All modifications belong to S00: native SAF core / MethodChannel, a pure policy, already-registered JUnit test file and this handoff. No shared build script, S01 files, main, Room, Router, Home or existing primary-note chain was modified.

### Implemented scope, not authority activation
1. New pure `OpenStableFileRecoveryPolicy.kt`: compares **provider document identity + stable filename + full SHA-256** with the previously exported B05 projection. Distinguishes `not_exported`, `untracked` (e.g. prefs loss), `pending_recovery`, `ambiguous`, `file_missing`, `file_replaced`, `file_renamed`, `external_edit_conflict`, `unverified`, `matching_export`. Matching SHA does not verify the current Room revision or grant file authority.
2. `inspectStableExportRecovery(itemId)`: explicit read-only SAF scan and hash observation (maximum 8 relevant note candidates, existing 2000-entry directory guard). Does not adopt an orphan by filename, infer identity from SAF documentId, decode/normalize YAML, or write to either the user file or Room. An unresolved saved export reports `authority=legacy_authority`.
3. `captureExternalNoteSnapshot(itemId, expectedObservedSha256, confirmed)`: opt-in, fails without explicit confirmation, a full prior observed SHA and a verified actual external conflict. Records `external_snapshot_pending` via committed prefs before creating a **different** filename (`note-UUID-external-<FULL_SHA>.md|txt`). Copies the original raw bytes unchanged (unknown frontmatter, CRLF and spacing survive); reads snapshot hash back and rechecks the source document. Does not overwrite the stable file or advance any candidate/primary commit. Same-blob retry is idempotent; wrong/partial file, moved source or mid-copy change leaves both evidence and pending state for review. Pending intent also blocks switching the selected grant.
4. `inspectExternalNoteSnapshots(itemId)`: on-demand read-only evidence inventory reconstructs snapshot integrity from the full-hash filenames even after private preference loss, checks a bounded 16 snapshot payloads, reports `partial`, `conflict`, `pending_missing`, `pending_recovery`, `snapshots_only`, or `no_snapshots`. It never clears, repairs, imports or deletes files.
5. The existing dedicated SAF bridge adds three explicit methods for future S09/B10 integration; no UI button or background traversal was enabled. Added pure Kotlin JUnit test **source** in the registered `OpenFileRevisionPolicyTest.kt` (untracked, duplicate, moved, replaced, changed, pending, corrupt mapping, hashed snapshot name).

### Security and recovery limits
- The snapshot is an **immutable-by-application-intent conflict copy**, not a filesystem guarantee: SAF has no portable O_EXCL/atomic rename/CAS/fsync; other apps may race, mutate, remove or rename either file. A real immutable marker/head protocol and provider device acceptance are still blocked. The new snapshot code only writes to newly created documents, never the tracked original; a reused nonempty creation is explicitly refused, but a malicious/racing Provider cannot be made POSIX-atomic.
- Private pending intents are recovery hints; the snapshot is recovered by its full-hash file name, without trusting local preferences. This does NOT prove the snapshot's source revision, relation closure, or legal cutover. External sources may be sensitive; snapshots remain in the **explicitly user-authorized** Docs workspace, and capture requires a deliberate caller action.
- A regular matching export is still **Room-authoritative**, and the original source may change after an inspection. Never conclude automatic 3-way merge, externally editable stable Markdown authority or index rebuild from this API.
- Limits: 2 MiB per legacy stable document, maximum 16 external snapshots examined per note in one call; >16 reports `partial` and preserves all. Directory listing remains capped at 2000 names; no archiving/deletion. Snapshot name is 118 bytes/characters for `.md`, below existing 120-character createFile guard.
- S01 PR #93 also owns divergent `DocumentsWorkspace.kt` and bridge modifications. B2 must **manually merge S00 changes into S01** without dropping primary-note CRUD, and register any new shared build requests with B10; do not rebase another owner's active branch.

### Gates / actual evidence
- G0 source and active dependency state: RECHECKED.
- G1 reconciliation format/policy + unit test source: SUBMITTED; runtime validation **NOT RUN**.
- G2 immutable external-evidence SAF code: SUBMITTED as an opt-in snapshot; live provider/interrupt tests **NOT RUN**.
- G3 legacy B05 authority, active stable-file head and old writer freeze: BLOCKED.
- G4 only native bridge: SOURCE ADDED; S09 UI integration BLOCKED by contract.
- G5 Kotlin/JUnit, Flutter, Gradle, APK, device/provider and real migration: **NOT RUN**, deferred until S00–S09+B10 code is ready.
- No destructive migration, user-file deletion, overwrite, database schema change or flag pretending to be `file_primary`.

**Next S00 step**: design and code a provider-aware stable-file publish/dual-file active-head protocol, portable recovery markers and directory/history buckets, with an explicit unsupported-Provider failure. Do not enable legacy cutover before B10 coordinates source freeze, S01 graph audit, index rebuild and device acceptance.

## Slice 10: generic observed-head SAF port and module B2 handoff (2026-10-28)

### Source baseline and ownership (actual recheck)
- Latest `main` at the start of this slice: `ad958d2057d249be4ba738ac8f72ac4609b65bfb`. S00 #92 began at `1a673d93d9ead43de9cbfed732804cebe72c2a65`; S01 #93 is `0d8d7fc63d6d889cbc9ac3648bc22668f6d0f6ae`, based on **older** S00 `11847d45a1a4201cd6adee4d9385c1fbf640ba25`.
- Reviewed `AGENTS.md` and Batch B pre-freeze `STORAGE_CONTRACT.md`, `MODULE_OWNERSHIP.md`, `MIGRATION_ACCEPTANCE.md`. S00 alone modified `native/android/content/WorkspaceFileLedger.kt`, `DocumentsWorkspace.kt`, `DocumentsWorkspaceBridge.kt`, already-registered `OpenFileRevisionPolicyTest.kt` and this handoff. Do not overwrite the divergent S01 file-first note functions or B10-owned build scripts.

### Actually committed Kotlin code
1. **`WorkspaceFileLedger.kt`**: pure, domain-agnostic `WorkspaceFileLedger.Target(module,nativeId,logicalPath,sourceRevision,sourceHash,formatVersion)`; validates domain-specific logical folder/relative-path allowlists, leaves native stable IDs untouched and hashes IDs only for private-path sharding. `Entry` canonical portable JSON with source/hash, exact staged blob/hash, stable path, full parent hash, generation. Immutable marker filenames are deterministic. `decode/resolve/next` reject malformed JSON, modified SHA prefix, same-generation forks, missing predecessors, stale source revision and max 256 committed versions. This is **not** a replacement for the existing Notes/S01 candidate/primary format; it is the **one reusable SAF port for B2**.
2. **`WorkspaceFilePort` implemented by the existing `DocumentsWorkspace`**:
   - `workspaceGrantStatus()`: on-demand persisted read/write and actual root flag plus lazy logical-root presence. No startup traversal.
   - `workspaceStageImmutable(target, byte[])`: maximum 6 MiB; pending intent written before SAF creation, new per-entity blob path only, original content never truncated; existing blob retries require exact SHA.
   - `workspaceCommitObservedHead(target, blobHash, expectedParentHash, confirmed)`: explicit confirm required. Initial creation can publish one new stable visible file from a verified blob if absent, with persisted intent and readback. Later revisions **never open the stable file for writing**; instead the user/editor applies the desired bytes and S00 only observes matching SHA, appends a canonical marker, reopens unique head, checks staged bytes and stable file again. Same-version retry is idempotent; forks/partial/provider failures leave evidence and an actionable status.
   - `workspaceListSnapshot(target)`: bounded, read-only recovery inventory including stage/marker counts, pending status, observed stable SHA, malformed marker/partial/changed/missing states; reconstructs head contents from SAF alone once the user has reselected/re-authorized the original workspace tree; lost local tree URI preferences require explicit reauthorization, never blind root discovery.
   - `workspaceReadVerified(target)`: returns bytes only if the stable file and staged blob have identical whole SHA to the linked head, source revision/format/hash match the caller and there is no pending marker or conflict. Still marks authority as `staged`.
   - `workspaceReconcile(target)`: read-only normalized receipt and explicit error states for revoked grant, missing root, partial directory or conflict. It **never** changes/deletes user files.
3. **Provider/lazy directory policy**: stable file is under a declared `Notes/Articles/Excerpts/Tasks/Calendar/RSS/Browser/Config/AI/Media/Backups` logical root, created only on explicit publish when missing. Internal append-only objects are lazily sharded at `Documents/OmniFlow/.omniflow/Records/<module>/<first2hash>/<full64hash>/`. The earlier legacy grant still creates its historical five folders; **no newly added Batch B directories are eagerly created on launch**. Providers refusing exact names or safe creation fail closed. `.omniflow` is user-visible and NOT a secret vault.
4. **MethodChannel**: existing `DocumentsWorkspaceBridge.kt` exposes six `workspace*` operations on the already present on-demand single SAF worker. Domain owner passes `ByteArray` content and validated target metadata; no Flutter/Router/Home first-frame hookup or new storage permissions.
5. **JUnit test source**: four new tests in the already host-synced `OpenFileRevisionPolicyTest.kt` cover path escape, module scope, byte-hash head identity, canonical JSON, chain forks/gaps, stale revisions and 11 logical directories. No test results have been claimed. The build-owner protected sync script was **not** changed.

### Physical file arrangement and operation state

```text
Documents/OmniFlow/
  Notes/note-<existing-B05-UUID>.md     # stable external Markdown; created once, editable by Obsidian
  .omniflow/Records/b05/<idHash[0..2]>/<full-idHash>/
    data-r1-<full-content-sha256>.blob  # immutable-by-application-intent
    head-g1-<commit-sha20>.json          # fully parent-linked observed head
    data-r2-<full-content-sha256>.blob
    head-g2-<commit-sha20>.json
```

`data-*` and `head-*` are *observed history*, not silently activated `file_primary`; S01's earlier `note-UUID-vN-...` primary chain remains a separate existing implementation until B10 coordinates merge. No history file or old database is removed. A Provider that does not support hidden-looking names may reject `.omniflow`, and the port must report an explicit failure rather than falling back to writing raw Documents without a grant.

### Standard B2 receipt fields and failure boundary
The port receipt contains `module, nativeId, sourceRevision, sourceHash, destinationLogicalPath, destinationHash, fileFormatVersion, authorityState, checkedAt, lastErrorCode, headSha256, generation, sourceRevisionChecked=false, authorityActivated=false, providerCasGuaranteed=false`. Status may be `legacy_authority / staged / partial / conflict / missing / permission_lost`; **`staged` is not G3 `verified` nor `file_primary`** because source snapshot transaction, old-writer freeze and source closure are domain responsibilities.

Concrete refusal errors include `INVALID_TARGET, INVALID_PARENT, READ_ONLY, PERMISSION_REVOKED, UNSAFE_CREATE_COLLISION, UNTRACKED_STABLE_FILE, PENDING_RECOVERY, STAGE_REVISION_CONFLICT, STAGE_CHANGED, STAGE_MISSING, HEAD_CHAIN_CONFLICT, HEAD_PENDING_CONFLICT, STALE_HEAD, HEAD_MARKER_CONFLICT, STABLE_MISSING, STABLE_CHANGED_CONFLICT, STABLE_CHANGED_DURING_COMMIT, SOURCE_IDENTITY_CONFLICT, HISTORY_LIMIT, DIRECTORY_TOO_LARGE`. Incomplete SAF files are **never truncated/replaced** to repair a failure. The caller retains its unsent draft. Same-provider, cross-process CAS remains unprovable and must not be claimed.

### P0 status after this slice

| P0 | State | Evidence / blocker |
| --- | --- | --- |
| 01 Stable user-editable Markdown vs history | PARTIAL | New stable first publication plus separately staged observed head; subsequent app edits require explicit external/manual application, not invisible replacement |
| 02 Provider flags and fail-closed | PARTIAL | Persisted grants and directory flags inspected; unsafe update never uses `wt` on an existing stable file; no verified Provider transaction guarantee |
| 03 External CAS/conflict | PARTIAL | Previous S00 external edit inspection and snapshot + new staged/source/head SHA rechecks; cross-process race remains possible even after return |
| 04 Interrupted writes and recovery | PARTIAL | Persistent staging/publish intents + SAF-only chain and per-entity snapshots; partial marker/orphan file is preserved and blocks activation; no unattended destructive healing |
| 05 Module roots/grant switch | PARTIAL | Logical folder allowlist and lazy new dirs; historic five-folder grant behavior retained. Grant switch is refused for known pending or `workspace_seen:` used-workspace hints; the same tree's changed root ID (`WORKSPACE_REPLACED`) and externally renamed `OmniFlow` root (`WORKSPACE_RENAMED`) fail closed. Private prefs loss still requires regrant and explicit reconciliation |
| 06 Unified read/write/API/receipts | SOURCE_ONLY | Six real native port methods and MethodChannel, source-backed receipts. Domain adapters and live execution remain pending |
| 07 Scale and retention | PARTIAL | 2-char/64-char hash sharding and per-entity <=256 linked heads, max 6 MiB blob, <=2000-entry provider scan; **no compact/archival pagination or >256 solution** |
| 08 Legacy cutover | BLOCKED | No B05 full transaction cutover, old-writer freeze, cross-domain reference/index rebuild or tested rollback; legacy database retained |

### Exact conditions to begin B2 integration (not permission to activate G3)
**B2-ADAPTER (allowed in each owner's isolated branch after merging current S00 code without erasing S01 changes):** use `WorkspaceFilePort` for *explicit user-initiated* staging/inventory and normalized error DTO. Record original native ID, source transaction revision+SHA, domain codec schema, relationship/invalidation closures, permitted stable logical path and sensitivity allowlist. Add test source for lost grant, stale source, duplicate revision, process interruption, provider unsupported and private-prefs loss. Do NOT replace current runtime writer, search index or user-facing entrypoint yet.

| Module | Can begin now (B2 adapter only) | Must hold until gating |
| --- | --- | --- |
| S01 Notes | Transform transactionally audited B05 NOTE + relation graph to exact immutable byte payload, stage with original UUID, inspect conflicts; retain separate S01 primary chain | Freeze old Room writer and reconcile new/old/stable note branches before unified Notes cutover |
| S02 Articles/Excerpts | Stage WEB/RSS/AI_SUMMARY plus excerpt anchors/source identities in separated roots | Verified provenance/relationship closure and B05 transaction scan |
| S03 Backups | Read verified per-entity receipts and enumerate partial/unsupported modules | No `complete` backups until every covered module snapshot is proven and references close |
| S04 Todo/Calendar | Stage full Todo JSON with stable IDs, ICS only as lossy projection | Freeze SQLite writer only with DST/repeat/Alarm rebuild and rollback gate |
| S05-R Router | Stage portable rules to Config, keep chosen target App failure explicit | B10 single Router navigation/preferences connector, no automatic fallback |
| S05-I Info/RSS | Stage sanitized OPML/JSON and read-only card snapshots | No credential-bearing export; actual RSS authority switch needs source audit |
| S06 Browser | Stage bookmarks/scripts/rules, restored scripts disabled | No enabling script or bypassing Browser's unique source-label setting owner |
| S07 AI/Workflows | Stage explicitly selected redacted drafts/conversations | No keys, prior action approvals or replayable permissions; B10 AI handoff |
| S08-H Home | Stage portable layout excluding Widget IDs | Real source deletion/revocation invalidation and cached projection rebuild |
| S08-M Media | Stage playlist metadata; no DownloadIndex, signed URL, cache transfer | Media3 internal state stays local; no resumed downloads from exported descriptor |
| S09 Storage | Read-only display of status/error/snapshot and grant capabilities | Do not enable one-click cutover, automatic conflict resolve or delete |
| B10 | Reserve serial merge; perform exact shared-call-site integration when owners deliver codecs | Sole owner of MainActivity, RouterEntryActivity, NotesPage and build sync |

**G3/authority gate (all blocked):** accepted Provider-specific safe publish semantics or user-confirmed manual-only revision workflow; complete immutable recovery of stable head under process death and private-index loss; old source writer frozen under cross-process/transactional guard; stable identity/source/relations/attachments fully reconciled; index and references invalidated/rebuilt; no credentials exposed; S03 complete recoverable backup; explicit user opt-in and rollback plan; then consolidated G5 Flutter/Gradle/JUnit/APK/SAF device/upgrade tests. Until all are met, no module advertises `file_primary` from the generic port.

### Concurrent S01 update discovered on final recheck
- During this S00 slice, S01 PR #93 independently advanced to `c5dafc719799d3a18d1adf5a091cf5a84fac5658` after our initial baseline inspection. Its additional `S01LegacyNoteContinuityCodec.kt` / `S01LegacyNoteStagingPreflight.kt` and test source cover metadata and staging preflight; latest S01 commit did **not** modify `DocumentsWorkspace.kt` or `DocumentsWorkspaceBridge.kt`. The PR still targets an older S00 base and requires a coordinated three-way merge; do not mistake the new S01 codec tests for S00/G3 execution evidence. The generic S00 target for S01 is `module=b05`, `logicalPath=Notes/note-<original UUID>.md`, preserving source revision/hash and codec version.

### Checks, data safety, next step
- Real work: native Kotlin and test **source** submitted, GitHub remote read-back/structural inspection; no B05 Room mutation, no user SAF file accessed, no main or S01 branch rewritten. `AGENTS.md` requires uploaded Action artifacts only when delivering APK; this slice delivers none.
- Kotlin/JUnit, full Flutter, Gradle, Room upgrade, signed APK, actual SAF Provider with Obsidian concurrency, process kill, cross-device/moved grant and real migration: **NOT RUN** according to consolidated acceptance decision.
- G0 CHECKED; G1/G2 SOURCE_ONLY; G3 BLOCKED; G4 bridge SOURCE_ONLY; G5 NOT_RUN.
- Crash/retry refinement: exact immutable blobs, heads and the stable file remain authoritative *evidence*; an app-private `workspace_seen:` hint is persisted after staging/commit strictly to prevent accidental switching of the selected tree once pending flags are cleared, never as a substitute for file headers. Users who lose local tree URI preferences must explicitly reselect the workspace and re-scan; no automatic authority reconstruction from an unrelated folder.
- **Next first step**: provider-specific capability/operation matrix device execution after all modules are wired, plus a deterministic recovery UI for incomplete marker/orphan/prefs-loss; discuss the unavoidable UX tradeoff: a generic SAF Provider cannot offer *both* arbitrary external editing and guaranteed automatic atomic replacement. B2 must choose manual-apply/fail-closed semantics unless a specific trusted Provider implementation supplies proven CAS.


## Slice 11: actionable orphan/conflict recovery, 256+ append-only archive, v1 Port freeze candidate (2026-10-28)

### Baseline and concurrency isolation
- Rechecked main = ad958d2057d249be4ba738ac8f72ac4609b65bfb, AGENTS.md, S00 #92 latest baseline 256a61feb27a12c46034a3d8dad30d9c5b767574, S01 #93 latest c5dafc719799d3a18d1adf5a091cf5a84fac5658, Batch B #95 PRE-FREEZE and all active domain PR owners.
- Created dedicated continuation branch feature/s00-recovery-archive-freeze-20261028-v2 at S00 #92 HEAD; an earlier suggested branch feature/s00-recovery-archive-contract-20261028 already existed at the same SHA and was **not** modified. This work remains an independent dependent Draft PR, targeting the S00 branch; S00 #92, S01 #93, main, other domain PRs and B10 build/nav files were not overwritten or rebased.
- Existing single DocumentsWorkspace writer and dev.omniflow/documents.v1 on-demand SAF worker are reused. No second store, manual file GC, broad storage grant or Router/Home eager initialization.

### Source changes actually submitted
1. New native/android/content/WorkspaceRecoveryPolicy.kt: classify per-entity stage/orphan, exact owner/source/hash checks, bounded 24-name pagination, allowed inspect/retry/preserve actions, canonical hash-addressed immutable review evidence; reject corrupt and forged review.
2. DocumentsWorkspace.kt/Bridge.kt + WorkspaceFilePort interface: callable workspaceOrphanInventory, workspaceInspectOrphan, workspaceReviewOrphan, workspaceResumePendingHead, user confirmed only. The preserve action copies **raw bytes** to another orphan-copy-fullSHA.blob and creates a review-SHA20.json canonical receipt after readback; the original stage is untouched. Crash pending state remains inspectable; retry_stage only re-validates an exact stage and reinstates pending, no stable overwrite. Pending-head resume requires matching parent/content SHA and uses the existing commitObservedHead verification.
3. New native/android/content/WorkspaceHistoryArchive.kt: serial 256-entry segments linked by sealed previousSealSHA/previousHeadSHA and sourceRevision; page1 is the existing root without moving/removing files; page2 starts global generation257 using local g1, continues through 512 and subsequent paginated batches of 128 segments.
4. DocumentsWorkspace.kt/Bridge.kt/Port: workspaceArchiveInventory, workspaceSealHistorySegment, workspaceVerifyArchivedSegment. Explicit sealing requires 256 linked canonical heads, each stage blob's complete SHA, reviewed+copied otherwise orphan stages, stable tip readback, no pending writer; appends a new verified seal without removing or rewriting source. A matching already-written seal with pending flag can be recognized and pending cleanup retried after stable readback. New writes and observed heads route into the next segment after seal; listSnapshot/readVerified report archive-aware current and global generation.
5. New lib/src/content/workspace_file_port_v1.dart: thin typed source-scoped consumer for all 13 MethodChannel operations; no alternate SAF writer or silent user confirmation.
6. Added JUnit test **source** to the already Host-synced native/android/test/OpenFileRevisionPolicyTest.kt: orphan classification, canonical review tampering, pagination, 256/257/512 segment boundaries, missing/gap/duplicate/fork/cross-owner cases. Added test/workspace_file_port_v1_test.dart with source-only Flutter MethodChannel request/failure tests.
7. New docs/storage/WORKSPACE_FILE_PORT_V1.md: v1 API/wire freeze candidate and explicit S01–S09/B10 Target, receipt, security, failure and authority gating matrix. Because docs/batch_b/STORAGE_CONTRACT.md belongs to the separate PR #95, this continuation does not edit PR #95.

### Executed vs NOT RUN
- Actually executed: GitHub baseline/PR/owner check, remote code readback and schema/ownership inspections; no known colliding S00 continuation branch edited. Static source-text checks to be recorded in the final report are **not** Kotlin/Flutter runtime tests.
- **NOT RUN** by user agreement: Kotlin/JUnit compilation or unit tests, Flutter analyze/test, Gradle/Room upgrade, APK/Actions artifact, SAF provider FS flags/race/failure/permission tests, process-kill recovery, external editor, multi-process and real Android UI. Any "SOURCE_ONLY" marker is not PASS.
- Existing source sync script copies native/android/content production Kotlin recursively and has OpenFileRevisionPolicyTest.kt in test allowlist. Build scripts and shared bootstrap were not changed.

### Behavior, known safety limits and acceptance
- Current legacy DB remains authoritative, no file-primary. Stage/observed head/review/archived seal is only evidence, never authority activation. Candidate statuses remain legacy_authority/staged/partial/conflict; G3 is explicitly blocked.
- SAF Provider cannot generally do atomic O_EXCL/CAS/fsync; race/replacement/rename may occur between observation and user/editor action. Rechecks before/after each action help detect conflict but cannot prove provider-level atomicity. All endpoints refuse unexpected head/sha/file changes and preserve both candidates.
- The root WorkspaceFileLedger history can advance beyond 256 only **after user-confirmed successful seal**; each segment itself retains original 256 limit and 2000-per-directory provider guard. Global generation is (segment-1)*256+page-local generation. No prior history file or user document is deleted, moved, or compacted.
- An interrupted or external-mutated archive seal can leave a partial permanent marker; fail closed with archive conflict rather than overwrite/delete. Explicit append-only recovery evidence and device-driven repair procedure for corrupted seal is still required before release.
- The older S01-specific OpenNoteCommitChain candidate history is a *different* legacy format and retains its own 256-generation ceiling; its migration into the generic segmented ledger is **not** automatic. B10/S01 must analyze identities and verify both chains in a coordinated merge.
- Archive seal verification requires reading up to 256 blobs (max 6MiB each). This is an explicitly user-invoked background SAF task, not app startup. Large history index itself remains bounded and can return an explicit limit/partial; no truncation or silent omission.

### Gates / remaining / next
| Gate | State |
| --- | --- |
| G0 source / ownership | CHECKED, code-grounded |
| G1 port/recovery/archive logic and test source | SOURCE_ONLY, test execution NOT RUN |
| G2 staged/recovery/archive SAF implementation | SOURCE_ONLY, Provider readback/race/durability NOT RUN |
| G3 legacy business authority | BLOCKED (source transactional consistency, old writer freeze, CAS/provider, rollback, index/relationship closure) |
| G4 cross-module UI | BLOCKED (S09 recovery controls; B10 protected shared routes/Host) |
| G5 consolidated Android tests | NOT RUN |

**Next first step:** Before merging, B10 and S01 compare the new v1 API with all domain adapters and reconcile S01's divergent DocumentsWorkspace bridge/workflow as a controlled three-way merge; then wire S09's user-confirmed orphan/resolve/archive UX. Improve crash recovery for an incomplete immutable archive marker via append-only compensating evidence (never truncate it) and run the planned full provider/Android acceptance after all module work is integrated.
