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


## Slice 11: non-destructive multi-epoch archives, operational recovery and V1 adapter freeze (2026-10-28)

**Execution baseline:** `main ad958d2057d249be4ba738ac8f72ac4609b65bfb`, prior S00 #92 HEAD `256a61feb27a12c46034a3d8dad30d9c5b767574`, S01 #93 `c5dafc719799d3a18d1adf5a091cf5a84fac5658` (older S00 base `11847d45...`). Reviewed `AGENTS.md`, Batch B `STORAGE_CONTRACT.md`, `MODULE_OWNERSHIP.md`, `MIGRATION_ACCEPTANCE.md` and current S00/S01 Kotlin. No direct main/S01 change, no Room migration/data deletion, no Host sync/script ownership change.

### New S00 implementation committed to PR #92

1. **`WorkspaceFileEpochs.kt` — non-destructive archive extension.** Existing epoch-1 `head-g1...` / `data-rN...` filenames and canonical V1 markers remain unchanged. After 256 head commits, an explicit confirmed `workspacePrepareNextEpoch` appends a new `epochs/e000002/anchor-<SHA20>.json` containing **full** prior head SHA, exact source revision/identity, and count=256. Later epochs use local g1–g256 and parent anchors. No old file moves/deletions/truncations, no attempt to erase or compact history. On-demand read verifies each previous epoch's strict head chain and unique anchor, rejecting gaps/forks/tampering. Global generation is `(epoch - 1)×256 + local`, bounded to 512 epochs/131,072 commits. `workspaceListArchive` pages epoch summaries at <=20 per response using snapshot-digest-bound cursors; a concurrently changed epoch invalidates the cursor. **Paging bounds the response, not the cost of traversing SAF history**. `workspaceReadHistoricalVersion(epoch, localGeneration)` now lets S09/B10 preview a selected archived version's full SHA-checked raw bytes without rewriting stable Markdown.
2. **Existing single SAF writer extended**: `workspaceStageImmutable` and `workspaceCommitObservedHead` now select the active epoch, preserve same-source-idempotent retries, compare prior cross-epoch head SHA, and continue with generation 257+ without rewriting a stable user-edited `.md`. `workspaceReadVerified` / `workspaceListSnapshot` reconstruct the epoch chain and cross-check latest stable byte SHA and linked immutable staged bytes. Provider-level CAS remains impossible on generic SAF, so receipts continue to say `authorityActivated=false`.
3. **Interrupted archive recovery**: `workspace_archive_pending:` is persisted before a new epoch folder/anchor. Retry is allowed only when the previous complete chain, caller's expected full head SHA and persisted anchor text agree. A trailing truly empty epoch folder may be resumed; partial/malformed/foreign anchor remains `ARCHIVE_ANCHOR_PENDING/CONFLICT` and blocks further promotion. Repeating a complete empty-epoch preparation is idempotent and does not write another anchor.
4. **`WorkspaceFileRecoveryPolicy.kt` and real recovery SAF operations**:
   - `workspaceInspectRecovery` returns read-only, bounded anomaly/orphan preview with exact observed SHA, pending intent types/proofs, suggested actions and archive-resume previous head; routine committed files do not crowd out the 32-anomaly preview. Corrupt markers and unknown staged files are never implicitly adopted; preview truncation is explicit.
   - `workspacePreserveEvidence` copies selected **stable or entity-artifact raw bytes**, with exact expected SHA and `confirmed=true`, into new `recovery/preserved-<FULLSHA>.blob`. Source bytes are reread afterward. Repeated identical copy verifies and reuses the existing evidence; a different/partial file is never truncated to repair it. Both original and copy remain.
   - `workspaceRestoreStable` requires complete linked latest head/stage, exact expected head SHA and confirmation. It creates a *missing* user stable path once from immutable bytes; an existing/partial same-name file is never overwritten, even after crash. Explicit warning about an externally moved/deleted file remains the UI owner's responsibility.
   - `workspaceDismissPending` can remove only exact SHA-confirmed obsolete **SharedPreferences stage/evidence hints**, with `confirmed=true`. This lets a later revision proceed while leaving the orphan/source/copy physically intact; it **does not declare conflict resolved, remove any SAF file or dismiss commit/archive/restore intents**.
   - Tree switch guard extends to archive/evidence/restore pending and `workspace_seen:`; root identity/rename checks retained. Shared storage operation errors remain fail-closed.
5. **`WorkspaceStorageContractV1.kt`** freezes **13 native `workspace*` method names**, six `Target` keys, receipt keys, `protocolVersion=1` /`protocolFormat=omniflow.workspace-port.v1`, and categorized `INPUT/PERMISSION/PROVIDER/CONFLICT/INTERRUPTED/INTEGRITY/LIMIT/UNAVAILABLE` errors. The bridge returns a normalized envelope and explicit error details; it categorizes all codes currently thrown by the shared port. Every result forbids `file_primary`/true `authorityActivated`, and no automatic error retries are declared.
6. Full adapter specification: `docs/storage/S00_WORKSPACE_PORT_V1.md`. This is the new **source-level frozen contract**; do not edit the jointly-owned `docs/batch_b/` preflight files or pretend provider runtime certification. S09 owns the actual end-user conflict review UI; B10 owns common navigation/Host sync.

### Example physical structure (after version 257)

```text
Documents/OmniFlow/Notes/note-<stable-id>.md
Documents/OmniFlow/.omniflow/Records/b05/<idHash2>/<idHash64>/
    data-r1-<fullhash>.blob / head-g1-<sha20>.json
    ...
    data-r256-<fullhash>.blob / head-g256-<sha20>.json
    epochs/e000002/anchor-<sha20>.json
    epochs/e000002/data-r257-<fullhash>.blob
    epochs/e000002/head-g1-<sha20>.json
    epochs/e000003/anchor-<sha20>.json
    recovery/preserved-<fullhash>.blob
```

An old epoch is **logically archived in place**, not physically moved. A surviving hash-linked marker only proves evidence at read time; it is neither a signed commit nor atomic external edit CAS. Damaged historical bytes are preserved; the current read verifies the latest linked stage and every marker/anchor, **not full byte rehash of every historical blob on every request**. Complete backup must still independently verify all covered artifacts.

### Evidence and tests / gates

- Added five substantive JUnit **test-source** cases to already Host-registered `native/android/test/OpenFileRevisionPolicyTest.kt`: epochs 257/513 and global max, forged/duplicate/missing anchor, stale snapshot cursor, evidence path/hash refusal, and V1 envelope/authority false. Tests were **not executed**.
- Actual static checks: re-read remote GitHub code and branch, check all new Kotlin packages and lexical delimiter balance, verify all 13 interface methods have corresponding native overrides and MethodChannel dispatch, verify no destructive SAF delete/move/rename calls in the new port and no success path advertises `file_primary`, compare all port failure codes with the V1 classification. These are not Kotlin compile or device tests.
- `G0`: CHECKED; `G1`: SOURCE_ONLY; `G2`: SOURCE_ONLY / 256+ path written but not device-validated; `G3`: BLOCKED (legacy Room freeze, cross-process/provider CAS, domain closure/backup, source fallback/index invalidation not wired); `G4`: SOURCE_ONLY native bridge, S09/B10 end-user review UI NOT WIRED; `G5`: NOT_RUN. `Flutter analyze/test`, Kotlin/JUnit/Robolectric, Gradle/Room upgrade, APK, Android SAF Provider (AOSP, available third-party/cloud), process kill, Obsidian concurrent edits and live migration: **NOT RUN** pending consolidated final acceptance.

### P0 decision status

| P0 | Result this slice | Open risk |
| --- | --- | --- |
| P0-01 stable editable file vs immutable history | SOURCE_IMPLEMENTED via observed heads + supervised manual stable edit | Generic SAF cannot safely automatically replace an existing file during external editing |
| P0-02 Provider capability/failure | SOURCE_IMPLEMENTED conservative fail-closed checks | Real Provider capability/rename/cache/durability acceptance NOT RUN |
| P0-03 conflicting concurrent revisions | SOURCE_IMPLEMENTED preserved evidence, SHA compare, fork rejection | No cross-process CAS, external writer may race after final read |
| P0-04 interrupted write/orphan/recovery | SOURCE_IMPLEMENTED inspect/copy/restore/retry/limited hint-dismiss, pending journals | UI not wired; partial/malicious anchor requires user manual review |
| P0-05 directory switch/root protection | SOURCE_IMPLEMENTED named root, lazy modules and seen/pending guard | Private preference loss requires explicit regrant and full reinspection |
| P0-06 unified storage port/error/status | **V1 SOURCE-FROZEN** for B2 adapter integration, 13 methods | Not runtime certified, cannot claim G3 without whole-project integration |
| P0-07 256+ historical retention | SOURCE_IMPLEMENTED 512 linked epochs, in-place archive and digest-bound pages | O(history) on-demand reconstruction; no >131,072 version solution, no full historical blob audit |
| P0-08 domain cutover/rollback | BLOCKED | Old B05 Room/Todo/private stores still authoritative; S01 old+new note chain must be three-way merged |

### Concurrent S01 paired-artifact dependency (final recheck)

S01 PR #93 advanced independently to `0a3d838c833012a74f0495df6d127c84d2989287` during this turn, adding `S01WorkspaceReceiptVerifier` and full-source reconciliation without modifying its older shared S00 Workspace/Bridge copies. Its legacy NOTE format has TWO artifacts: Markdown plus lossless metadata supplement. The S00 V1 `WorkspaceFilePort` commits ONE artifact per target; the S01 verifier correctly reports `MARKDOWN_OBSERVED_COMPANION_REQUIRED`. **This is a documented B2/G3 blocker**: no atomic grouped receipt, so S01 may only perform read-only/audited adapter staging, not complete or activate a legacy NOTE. Extend via an explicit future contract version, not by silently changing V1's identity/head semantics.

### Conditional B2 integration handoff

**S01–S09 may start adapter-only B2** in their OWN branches/worktrees using the S00 V1 six-key target, append-only stage/observation, error groups and explicit user confirmation. The owner must compare its source snapshot/revisions/relations, choose only allowlisted nonsecret fields, preserve original domain IDs and stop at `staged`. No duplicate SAF writer; no common Router/Home first-frame reads. Module-specific dependencies:

| Owner | Permitted next adapter work | Forbidden before G3 |
| --- | --- | --- |
| S01 | Feed exact B05 snapshot/continuity codec into S00 stage with UUID, full source hash and metadata; audit both S01 primary-note legacy fork and stable user file | No shared Notes cutover or writer freeze without merge/recovery |
| S02 | Stage article/excerpt content plus source anchors and relation closure | No missing-body or provenance-complete claim |
| S03 | Read full module receipts, archive summaries and unresolved conflict counts for manifest | No complete ZIP/restore claim until every covered module agrees |
| S04 | Stage Todo JSON, keep ICS as projection and original reminder semantics | No SQLite/Alarm authority change |
| S05-R / S05-I | Router rules + sanitized RSS/Info config, each with its own codec/owner | No Router/Browser label duplication or credential export |
| S06 | Stage bookmark/script/filter data; script restore remains disabled | No auto-execution or BrowserActivity takeover |
| S07 | Redacted, consent-selected AI conversation/draft/workflow bytes | No credentials, stale approvals or action replay |
| S08-H / S08-M | Layout and playlist descriptors, excluding Widget IDs/DownloadIndex/signed URLs | No private Media3/cache migration, Home first-frame SAF scan |
| S09 | Read-only error and orphan/epoch status, explicit preview/confirm/copy/restore/dismiss controls using v1 | No fake `file_primary`, automatic repair or user-file deletion |
| B10 | Sole serial shared-entrypoint/Host script integration; three-way merge S00 Workspace and S01 note CRUD | No main merge as functional completion before consolidated tests |

**G3 activation remains blocked** across all modules: old writer must be frozen at a transaction boundary, full graph/attachments/source closure counted, real provider-safe file/revision workflow agreed, derived indexes rebuilt, S03 restore complete, user opt-in and independent restart recovery demonstrated, cross-provider conflicts tested. No Android/Flutter compile logs or physical SAF tests exist for this new slice; **do not mark tested or merged**. If the S00 contract changes again after source freeze, require a new explicit version and consumer review.

**Next first action:** once B10 has coordinated independent S00/S01 code integration, add S09 owner UI for real recovery preview/confirmation and run the planned provider fault-injection + physical SAF acceptance *in the final consolidated test round*. Do not discard incomplete evidence to make the UI display success.

---

## S00 接续：旧 Notes 孤儿文件可操作保全与冻结接口消费（2026-10-28）

**交付分支**：`feature/s00-notes-orphan-ui-epoch-continuation-20261028`，建立在实际 S00 PR #92 的 `60140a645240b7793f7ac70a54f8602ff649fa69`，以独立 Draft PR 指向原 S00 分支。原 S00 PR、S01 和 main 不被强推、重置或覆盖。原 S00 在这一时段还并行更新，集成前需要重新检查 HEAD 与差异。

### 继续前的差异检查与去重

已有 S00 #92 **已经**提交 `WorkspaceFileEpochs.kt`（最多 512 段 × 每段 256 个观察头 = 131072 个候选提交的代码容量）、`WorkspaceFileRecoveryPolicy.kt`、`WorkspaceStorageContractV1.kt`、`docs/storage/S00_WORKSPACE_PORT_V1.md` 和对应真实 SAF stage/observe/evidence/restore/dismiss 13 方法。它们在 S00 分支中处于 SOURCE_IMPLEMENTED / 未执行设备验证状态。旧的首段原文件没有重写/删除。

因此本接续**不引入第二份**泛用 epoch/SAF writer、Storage DB、状态机或 `workspace-port.v2`；本轮的早期试验分支 `feature/s00-recovery-archive-contract-v2-20261028` 与新的最新 S00 epoch 功能重叠，不作为合并候选，其代码仅供历史审阅，不向其提交进一步集成改动。现在的增量严格从最新 S00 的已冻结接口与现存业务模型接入。

### 本轮实际有效代码

1. `DocumentsWorkspace.kt` 新增 `inspectNoteOrphan(itemId,candidateName)`，验证 `OpenNoteMigrationPolicy.parseName`、B05 UUID、单一 SAF 文档、旧 `migration:`/`migration_pending:` 映射与已登记的 `candidateHead`，读取实际完整 SHA256 与字节长度。只读观察，既不采用 orphan，也不按 mtime 自动认定胜出。
2. `preserveNoteOrphan(itemId,candidateName,expectedObservedSha256,confirmed)` 先确认用户授权、原始文件、当前实际字节哈希；使用**已有的** `workspaceLedgerFolder` 和 `WorkspaceFileRecoveryPolicy.preservationName` 在原 S00 `.omniflow/Records/notes/<idHash2>/<idHash>/recovery/` 新建或重读完全相同的 `preserved-FULLSHA.blob`。完整 read-back 验证副本与原件，持久化 `note_orphan_preserve_pending:` 恢复意图，只有成功校验后清理；中断/不同内容/撤权明示错误并保留双方。写入路径是已有 `DocumentsWorkspace`，没有备用 SAF writer。
3. `DocumentsWorkspaceBridge.kt`、`documents_workspace_client.dart` 新增旧笔记这两项独立方法；`documents_workspace_page.dart` 的真实“用户文件 → 每篇笔记 → 查看并保全孤儿候选”入口显示前 32 条未登记候选，用户选定具体名称，检查完整哈希，再二次确认副本操作。不修改 Room、不上传、不删除原文件、不声称冲突已解决。
4. 新增 `lib/src/content/s00_workspace_port_client.dart`，完整消费**现有原生** 13 个 `WorkspaceStorageContractV1` 方法：六键 `WorkspaceFileLedger.Target`、`protocolVersion=1`、`protocolFormat=omniflow.workspace-port.v1`、`authorityActivated=false` / `providerCasGuaranteed=false`。任何不符合 v1 的回执必须 fail closed。不是自建协议，不改变已冻结 contract。
5. 新增 `lib/src/content/s00_recovery_actions_panel.dart`：按需打开的恢复 UI 组件，读取真实 `workspaceInspectRecovery` 回执，展示真实 observed SHA、异常候选和 pending；显式确认“保全副本”、经领域来源回调复核后才启用“重建缺失稳定文件 / 准备下一 epoch”，并允许用户确认仅清理旧 `stage/evidence` 私有 hint。**未接入 S09 公共入口**（S09/B10 owner 负责；不得在主屏首帧扫 SAF）。
6. 新增 `test/s00_workspace_port_client_test.dart`、`test/s00_recovery_actions_panel_test.dart`，并补 `test/documents_workspace_client_test.dart` 的 note orphan 调用测试（都只是测试源码，未运行）。

### 实际冻结的 S00 → S01–S09 接线契约

以原 `docs/storage/S00_WORKSPACE_PORT_V1.md`、`WorkspaceStorageContractV1.kt` **为唯一规范**，而不是任何并行实验提示词或新建重复 contract。原生 13 个 MethodChannel 方法与六键 target 已定，允许领域独立 B2 staging/observed-head/epoch 适配；必须保持原业务 ID、源修订正整数、64 小写十六进制真实 SHA-256、合法逻辑路径、原始字段/关系闭包和敏感字段排除。domain 负责来源快照读前/写前一致性检查，S00 负责 SAF 写入/重新读哈希与无法 CAS 时拒绝自动覆盖。S05I 等域上的 `info_rss` 只是一种域汇总标签，原生路径应分别使用 `info` + `Config/*` 与 `rss` + `RSS/*`，不能把 v1 FNV 指纹或文字 watermark 直接当完整源 Hash/Long revision。

13 个冻结操作：`workspaceGrantStatus`、`workspaceListSnapshot`、`workspaceStageImmutable`、`workspaceCommitObservedHead`、`workspaceReadVerified`、`workspaceReconcile`、`workspacePrepareNextEpoch`、`workspaceListArchive`、`workspaceReadHistoricalVersion`、`workspaceInspectRecovery`、`workspacePreserveEvidence`、`workspaceRestoreStable`、`workspaceDismissPending`。新 `inspectNoteOrphan/preserveNoteOrphan` 是针对已有旧 Notes 候选的**过渡扩展**，不是新增通用 S00 v1 方法或新文件 authority。回执 `observed_head`、`evidence_preserved`、`archive_prepared`、`stable_restored_observation` 只能表达 observed/staged，永不能表示 file_primary。

### 历史归档与限制

- **通用 S00**：原 PR #92 采用 `epochs/e000002` 开始的 256 条/epoch 锚定链，最大源码限制 512 epoch、131072 个版本；每个 epoch 的前驱 SHA-256 校验、异常归档提示、显式用户准备操作，以及按页查看历史已实现源码。原首 256 条和旧用户稳定文件保持不动；每代历史字节哈希回读需独立验收。此方案是 S00 的现成实现，这轮不新增重复机制。
- **旧 `OpenNoteCommitChain`**：独立的历史候选提交链仍由 `MAX_COMMITS=256` 限制，不可悄悄把它转换成上述通用 `WorkspaceFileEpochs`，否则可能丢旧 UUID、正文/证明链与未冻结的 S01 关联；若需要使该旧格式超过 256 仍保留完整链，必须由 S01/S00/B10 在合并时制定明确的跨格式链接/映射和源哈希闭包，不能把通用 epoch 已实现说成旧链也已升限。

### 测试、风险、后续

- `G0` 实际 GitHub 源码/仓库依赖核对；`G1` 新源码与测试用例 **SOURCE_ONLY**；`G2` 旧 S00 create-only/epoch/proof IO 源码存在但真 SAF Provider 未运行；`G3` 文件业务权威切换 **BLOCKED**；`G4` 旧 Notes 候选保全入口已接入源码，通用 S09/B10 GUI **未集成**；`G5` **NOT RUN**。
- 源码改动不能证明 Android SAF Provider 具备排他创建、原子 CAS、fsync/持久性保证或安全跨进程重命名，原件也可能被外部应用随时改动；所有操作前后要回读校验，使用共享最新 writer 的保守错误，保留应用草稿、原件、历史与旧库。
- 本轮不执行 Flutter tests/analyze、Kotlin/JUnit/Gradle、APK、同签名升级、真机/SAF/外部编辑并发/进程死亡迁移；用户决定全部 Batch B+ B10 开发完成后统一验收。测试源码提交 ≠ PASS。实际执行的只读 GitHub 回读/结构一致性检查结果另见 PR 回执，不能替代编译。
- **下一轮第一步**：B10 协调把 S00 v1 真正引入 S09 状态与文件恢复页，使用领域可信一致性来源快照启动 `S00RecoveryActionsPanel`；S01 与 S00 审核旧独立 Notes 256 候选链和新通用 epoch 的连续性契约；最后统一运行真实 Flutter/Kotlin/SAF 设备测试。

