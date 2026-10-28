# S00 WorkspaceFilePort v1 — adapter contract (source-frozen, runtime unverified)

**Owner:** S00, PR #92. **Consumers:** S01–S09/B10. **Status:** `V1 SOURCE-FROZEN` (interface, names, layouts, return/error semantics). No assertion of Android Provider compatibility, G3 authority activation or G5 execution until consolidated tests and controlled B10 integration. This document does not modify the Batch B pre-freeze safety gates.

## 1. Single writer and identity

- Single native implementation: `DocumentsWorkspace : WorkspaceFilePort`; Flutter transport: existing `dev.omniflow/documents.v1` worker. No copy of `DocumentsWorkspace`, SAF writer, Room, script engine or Media3 storage may be created by consumers.
- Every entity request uses **six required keys**: `module` (allowlisted namespace), `nativeId` (original stable identifier; never SAF document ID), `logicalPath` (allowlisted relative path), `sourceRevision` (positive integer), `sourceHash` (full 64-character lowercase SHA-256 of domain-authoritative source snapshot), `formatVersion` (bounded ASCII schema tag). These are **not** a permission to assert that the source is still current. The domain owner checks the transactional source, relation graph and writer freeze.
- `WorkspaceFileLedger.Target` checks the logical root and prohibits `..`, hidden/nonnormal path components and unsafe filenames. `idHash=SHA-256(module + ":" + nativeId)` is used only for file bucketing; no business identity changes.
- Allowed logical roots: `Notes`, `Articles`, `Excerpts`, `Tasks`, `Calendar`, `RSS`, `Browser`, `Config`, `AI`, `Media`, `Backups`. Every module uses only its assigned roots. Directory creation is lazy upon explicit stage/create; Router/Home first frames never enumerate SAF.
- SAF tree requires user-chosen persistable grant; renaming/moving the OmniFlow root, swapping the tree, revoking grant or unsupported create capability is a real error. `.omniflow` is NOT secret storage. No API keys, credentials, cookies, approvals, signed media URLs, Widget IDs, DownloadIndex or script auto-activation in open files.

## 2. Fixed native/bridge methods

| Method | Core inputs beyond six target keys | Behavior, output |
| --- | --- | --- |
| `workspaceGrantStatus` | none | Root, persisted grant/directory flags and lazy logical-root presence; does not create folders |
| `workspaceStageImmutable` | `content` (UTF-8/opaque `Uint8List` bytes, <=6 MiB) | Persistent staging intent, append-only blob, whole SHA readback; `authorityState=staged` |
| `workspaceListSnapshot` | target | Multi-epoch observed head, stable-file SHA, counts, orphan/pending/conflict state, never deletes |
| `workspaceCommitObservedHead` | `contentSha256`, `expectedParentSha256` (nullable for first), `confirmed=true` | Re-reads staged/stable SHA then appends immutable canonical head; returns observed commit, never `file_primary` |
| `workspaceReadVerified` | target | Current stable `content` bytes only when linked stage/stable/head SHA, source revision and pending checks all match |
| `workspaceReconcile` | target | Fail-closed nonmutating status/lastErrorCode, even for revoked tree/partial archive |
| `workspacePrepareNextEpoch` | `expectedHeadSha256`, `confirmed=true` | Seals full 256-commit segment by creating a new immutable anchor; no old files removed |
| `workspaceListArchive` | `cursor?`, `limit` 1–20 | Page of epoch summaries; snapshot digest invalidates cursors if history changes |
| `workspaceReadHistoricalVersion` | `epoch` 1–512, `localGeneration` 1–256 | Read chosen historical generation's exact verified raw bytes and source revision/hash; no modification of the stable file or automatic rollback |
| `workspaceInspectRecovery` | target | Bounded 32-item SHA/name evidence preview, orphan/partial count, pending types, proposed actions; no writes |
| `workspacePreserveEvidence` | `kind=stable|entity_artifact`, `epoch?`, `sourceName?`, `expectedObservedSha256`, `confirmed=true` | Copies exact observed source bytes to independent `recovery/preserved-FULLSHA.blob`, verifies both original and copy, retains both |
| `workspaceRestoreStable` | `expectedHeadSha256`, `confirmed=true` | Creates a *missing* stable target from linked immutable bytes; existing files always rejected, including incomplete files |
| `workspaceDismissPending` | `kind=stage|evidence`, `expectedPendingSha256`, `confirmed=true` | Clears only the exact outdated **private** pending hint after user review; preserves every original SAF file, does not resolve the remaining orphan/conflict or allow authority activation |

All `workspace*` bridge **success** results include `protocolVersion=1`, `protocolFormat=omniflow.workspace-port.v1`, `authorityActivated=false` and `providerCasGuaranteed=false` (see `WorkspaceStorageContractV1.envelope`). Error details include `errorGroup` and `retryAutomatically=false`. `WorkspaceFileLedger.receipt` also includes `module, nativeId, sourceRevision, sourceHash, destinationLogicalPath, destinationHash, fileFormatVersion, authorityState, checkedAt, lastErrorCode, headSha256, generation, sourceRevisionChecked=false`. Other fields depend on the operation and must be null-safe.

**Do not** interpret `state=observed_head`, `stable_restored_observation`, `archive_prepared`, `evidence_preserved` or `staged` as `verified` or `file_primary`. `workspaceReadVerified` proves a bounded file observation, not completeness of the domain's legacy snapshot or a permanently locked Provider.

## 3. Stable file and 256+ generation history

```text
Documents/OmniFlow/
  Notes/note-<original-ID>.md                 # stable externally editable target
  .omniflow/Records/<module>/<hash2>/<hash64>/
    data-r1-<FULL-SHA256>.blob                # unchanged epoch 1
    head-g1-<SHA20>.json
    ...
    data-r256-<FULL-SHA256>.blob
    head-g256-<SHA20>.json
    epochs/
      e000002/
        anchor-<SHA20>.json                   # includes FULL previous head SHA
        data-r257-<FULL-SHA256>.blob
        head-g1-<SHA20>.json
        ...
      e000003/
        anchor-<SHA20>.json                   # links previous e000002 g256
      ...
    recovery/
      preserved-<FULL-SHA256>.blob            # exact bytes, no source deletion
```

Epoch 1 preserves the pre-existing V1 encoding and path without migration. When the active epoch has precisely 256 linked heads, stage 257 returns `ARCHIVE_REQUIRED`; an explicit `workspacePrepareNextEpoch` validates the prior source SHA, full terminal head, unique no-fork chain and the required user confirmation, writes the new epoch anchor and rereads it. New staging then uses the active epoch. Each later epoch has its own local g1–g256, linked to the previous epoch through the full SHA recorded in the immutable `anchor-` file. Global generation = `(epoch - 1) * 256 + local generation`. Reader validates *all* ancestors; a gap, duplicate, mismatched anchor or changed head blocks success rather than choosing latest mtime. The read-only `workspaceReadHistoricalVersion` verifies the complete ancestor marker/anchor chain, then rereads the selected historical stage with full SHA-256; it returns `historical_bytes_only` plus raw bytes for a user preview, never a silent restore. Previous epochs are logically sealed **in place**; no rename, delete, truncation or file pruning. Bounded to 512 epochs / 131,072 committed generations, then `ARCHIVE_LIMIT` fail-closed. Large histories incur on-demand sequential SAF verification; paging is for responses, not a promise of O(1) data access.

SAF providers do **not** provide general compare-and-swap, atomic rename or process-wide fsync. S00 **never** updates an existing stable file itself. For a later source revision, the domain/UI stages immutable new bytes; the user or external Markdown editor applies the selected candidate to the stable file; the app then compares the complete SHA and appends an observed head. Concurrent edits after the last read may occur; this is **not** a G3-safe automatic writer. Do not auto-merge unknown frontmatter or choose a fork by timestamp.

## 4. Supervised recovery workflow

1. On error, call `workspaceReconcile` and `workspaceInspectRecovery`. Show `errorGroup`, full expected/observed SHA and exact filename/epoch; retain app draft, original SAF files and old Room data. Read-only inspection must precede any mutation.
2. **External edit or orphan / corrupt marker:** obtain the exact current SHA from an explicit on-demand observation and call `workspacePreserveEvidence` with a fresh user `confirmed=true`. An immutable-by-app-intent full-hash copy is written under `recovery/`, source reread, and pending intent only cleared on verified success. A file is never silently adopted or discarded; preserved evidence does **not** resolve conflicting provenance.
3. **Missing stable file, valid historical head/stage:** after explaining possible external move/delete and showing preview, call `workspaceRestoreStable` with exact head SHA and confirmation. Existing same-name or partial files always fail `STABLE_EXISTS_NO_OVERWRITE`; no truncation or destructive rollback.
4. **Stale stage or evidence pending hint:** inspect `pendingProofs` and read the candidate first. If the user explicitly abandons that pending *hint*, `workspaceDismissPending` removes only the matching SharedPreferences key; every SAF artifact remains unchanged and any orphan is still discoverable. Commit, archive, restore and authority intents are not dismissible.
5. **Interrupted archive anchor:** reread predecessor chain. If a new epoch directory is empty and an exact persisted archive intent matches, explicit retry of `workspacePrepareNextEpoch` may finish the anchor. A damaged/foreign anchor, unknown folder or incomplete predecessor requires manual review, never a speculative overwrite.
6. **Interrupted stage/commit:** repeat the identical operation and expected SHA only after re-reading the source transaction and SAF file. Changed data returns a conflict; no automatic retry loop.
7. **Revoked grant:** obtain a new user tree grant, recheck the exact OmniFlow root identity and entire entity chain. Never infer that a newly selected tree is the same workspace solely because its directory display name matches.

No deletion, hidden automatic replacement, unsafe rename, credential export, script execution or old writer switch exists in these recovery APIs. Actionable native methods are **not yet wired into S09's end-user UI**; S09/B10 must add previews and confirmation UX in their owned branches.

## 5. Error groups (v1)

`INPUT`: `INVALID_TARGET`, `INVALID_INPUT`, `INVALID_EPOCH`, `CONFIRMATION_REQUIRED`, `ARCHIVE_CURSOR_INVALID`.

`PERMISSION`: `PERMISSION_REVOKED`, `UNCONFIGURED`, `READ_ONLY`, missing user authorization.

`CONFLICT`: `UNTRACKED_STABLE_FILE`, `STABLE_CHANGED_CONFLICT`, `HEAD_CHAIN_CONFLICT`, `HEAD_REVISION_CONFLICT`, `ARCHIVE_ANCHOR_CONFLICT`, `ARCHIVE_GAP_OR_FORK`, `EVIDENCE_CHANGED`, `STABLE_EXISTS_NO_OVERWRITE`.

`INTERRUPTED`: `PENDING_RECOVERY`, `RECOVERY_PENDING`, `ARCHIVE_ANCHOR_PENDING`, `PENDING_KIND_BLOCKED`, `PENDING_CHANGED`, `HEAD_PENDING_CONFLICT`, `RESTORE_PENDING_CONFLICT`, `WRITE_UNCERTAIN`.

`LIMIT`: `ARCHIVE_REQUIRED`, `ARCHIVE_LIMIT`, `HISTORY_LIMIT`, `DIRECTORY_TOO_LARGE`, `CONTENT_TOO_LARGE_OR_INVALID`.

`INTEGRITY/PROVIDER/UNAVAILABLE`: `STAGE_CHANGED`, `ARCHIVE_PARENT_CONFLICT`, `PROVIDER_UNAVAILABLE`, `STAGE_MISSING`, `STABLE_MISSING`, `HEAD_MISSING`. Unknown codes default to the conservative provider category; callers should not auto-retry unknown failures.

### S01 paired-artifact limitation (latest PR #93)

S01 now supplies canonical Markdown **and** a separate exact legacy-metadata supplement. `S01WorkspaceReceiptVerifier` deliberately returns `MARKDOWN_OBSERVED_COMPANION_REQUIRED` when the S00 V1 single-artifact head matches; `S01LegacyNoteStagingPreflight.Transfer.companionStagingSupported` remains false. V1 does **not** atomically group two logical paths or prove the metadata supplement's independent durable authority. S01 may stage/inspect its Markdown candidate and continue codec/graph work, but must not treat a Markdown receipt alone as a complete legacy NOTE migration. Implement a separately reviewed grouped-artifact contract (new version after consumer coordination) before G3. S01 PR #93 at `0a3d838c833012a74f0495df6d127c84d2989287` retains an older S00 base; do not silently force-merge either `DocumentsWorkspace.kt` copy.

## 6. Conditional B2 entry, not G3 activation

Each module S01–S09 may begin **adapter-only** B2 after its owner consumes the same S00 commit and frozen target/receipt/error contract in an isolated integration worktree: implement its own codec, persistent native identity, original source hash/revision, relation/source closure and source privacy preflight. S00 alone creates/open/commits SAF documents. S09 reads receipts and owns user-facing recovery previews; B10 owns shared navigation, Host build scripts and the single final branch integration. S01 #93 owns existing separate primary-note chain and older `DocumentsWorkspace.kt`; its merge requires a reviewed three-way diff to retain both, not a force reset/rebase.

No module may begin **G3 file-primary activation** until S00 Provider limitations and concurrency acceptance, explicit stable-edit workflow, source snapshot closure, old writer freeze, index invalidation/rebuild, S03 actual restore, rollback and G5 device tests are proven together. No old database deletion/destructive migration.

### Verification boundary

S00 native code and pending JUnit test **source** are delivered through PR #92; real Kotlin/Android/JUnit/Flutter/Gradle/APK/SAF process-kill, third-party provider, concurrent Obsidian editing, data upgrade and user migration tests are **NOT RUN** until all Batch B + B10 migration code is ready. V1 contract is source-frozen for adapters but **operational guarantees are not yet certified**.

## 7. D1a vNext candidate: grouped NOTE descriptors and consistency preflight

**Status: candidate design and pure protocol checks, not a frozen Provider protocol or a V2 writer.** The historical verification paragraph above belongs to the original PR #92 snapshot; the current B10 automatic baseline is recorded in [the B2 report](../B10_B2_INTEGRATION_AND_TESTING_20261028.md). That baseline does not execute the new D1a cases or certify real Provider behavior. Implementation order remains in [ROADMAP](../ROADMAP.md).

The new isolated `WorkspaceGroupProtocol` and `WorkspaceGroupPolicy` have no SAF, Room, preferences, bridge or navigation calls. They do not modify S00 V1, the independent primary-note chain, S01/S02 adapters or any business writer. Candidate format `omniflow.workspace-group.candidate.v1` is intentionally distinct from `omniflow.workspace-port.v1`. It must not be presented as `WorkspaceStorageContractV2` or as a production migration receipt.

### 7.1 Scope, identity and owner

- Initial group scope is one ordinary B05 NOTE with the original lowercase UUID and `ownerPolicy=b05-note-owner.v1`. An excerpt group is not supported by this first descriptor codec; it is rejected rather than treated as an ordinary NOTE.
- The pure classifier initially selects `excerpt` when the domain reports a `b10_excerpt` source, otherwise `note`. A registered owner is sticky across source unlink, deletion and restore. An unknown historical tombstone cannot be classified and is blocked. A future domain adapter must persist the registration and bind it to source capture; this classifier does not read or repair Room.
- The ownership check rejects the same `(module,nativeId)` under different owners and rejects a global `(sourceOwner,sourceKey)` claimed by two entities. Repeating an identical claim is idempotent. This is a check of the supplied bounded scope (up to 2,000 claims and 64 source identities per claim), not proof that an unscanned database has no other owners. D2 must load the relevant complete registry/source scope before relying on it.
- Two members are mandatory: `markdown` in `note.v2`, and `legacy_metadata` in `omniflow.s01-note-continuity.v1`. Unknown/missing/duplicate roles or versions are rejected. The domain codec still owns full metadata preservation, relation closure and member semantic decoding.

### 7.2 Three versions and canonical manifest

The manifest binds `format, ownerPolicy, module, nativeId, owner, source, generation, parentCommitSha256, members`. Its `source` contains the original positive `rowRevision`, full `fingerprintSha256`, `graphWatermarkSha256` and `scopeSha256`. These SHA values describe exact equality of domain-supplied snapshot evidence; they are not clocks or an ordering relation. Their computation and consistency capture remain domain-owned and unimplemented by D1a.

Each member descriptor binds role, logical path, format version, exact UTF-8/binary byte length and full SHA-256. The current candidate uses logical names `Notes/note-<UUID>.md` and `.omniflow/Metadata/b05/<UUID>.json`; these are identifiers inside the candidate, **not a frozen physical SAF layout or permission to overwrite those files**. Markdown is bounded to 6 MiB, metadata to 512 KiB and the manifest to 16 KiB. D1b must choose immutable physical member locations and a stable-file strategy before adding IO.

Canonical JSON has fixed keys/order, integer syntax and role order. Decode requires exact re-encoding equality, rejecting unknown or duplicate keys, coerced numbers and trailing bytes. A candidate commit SHA is SHA-256 of the canonical manifest; a member-set SHA binds the entire canonical member descriptor list, and a source-snapshot SHA binds all four source fields. No timestamp participates in commit identity or source freshness.

`checkParent` checks the same entity/owner policy, exact full parent commit SHA and next generation. Generation 1 has no parent; subsequent generations require an independently verified parent. It rejects row-revision regression, but permits equal row revisions with changed complete graph fingerprints: an incoming relation can change without touching the target row revision. That permission only forms a candidate; it does not establish freshness. D1a checks one supplied parent edge, not an entire persisted history or epoch chain. History limits/archival remain D1b work.

`inspectCandidate` returns `IDENTICAL_RETRY` for the exact same observed child hash, and rejects a different child as a fork. It does not find children, create documents or prove that a Provider prevents two competing appends. `inspectMembers` verifies both supplied readback byte arrays against the complete descriptors; it does not read a Provider or decode the domain contents.

### 7.3 Evidence inputs and the activation boundary

`inspectActivationInputs` checks the following **declarations from future trusted adapters**:

| Input | Required binding/check | What the pure check cannot prove |
| --- | --- | --- |
| Member readback | Exact candidate hash, complete member-set hash and both members | That these bytes were durably stored/read from SAF or are valid NOTE/metadata |
| Source evidence | Entity, candidate hash, durable freeze-intent hash, exact frozen and final rechecked source snapshots; domain decode matched | That a Room transaction ran, every writer checked the freeze, or the freeze is still held |
| Restore evidence | Entity, candidate hash, member-set hash, source-snapshot hash, archive/restore-receipt hashes and exact restored source; complete declared scope, empty workspace, restart read | That an archive exists or an actual restore/restart occurred |
| Routing evidence | Exact candidate hash; unified Notes facade, identity read/old-write rejection, recoverable authority routing and index rebuild declared checked | That any production entry is routed or any index was rebuilt |

Every successful pure result still has **`canPublish=false`, `authorityActivated=false`, `providerCasGuaranteed=false`**. The outstanding operational requirements are `D1B_DURABLE_GROUP_WRITER`, `D1C_PROVIDER_AND_EXTERNAL_EDIT_ACCEPTANCE`, and `D2_AUTHORITY_COORDINATOR`. `inputsConsistent=true` means only that the supplied declarations agree. These objects are not authenticated receipts and must not be deserialized from untrusted external files and accepted as execution evidence. Tests with in-memory evidence fixtures do not replace the operations in the last column.

The future coordinator must prepare and verify the unified Notes facade and recovery decision before activation. Every old mutation, including relation operations on both endpoints, must check the durable freeze in the same short business transaction as its mutation. After the freeze, the final consistent source capture must exactly match the candidate source. A changed graph/scope/body rejects that candidate; increasing generation or claiming the same row revision is insufficient. SAF IO must stay outside long Room transactions. Restore proof for version A cannot activate version B: new bytes/source require a new matching proof.

### 7.4 Future publication, Provider and external editing

The proposed D1b sequence is immutable member writes → full member readback/domain decode → last append of a manifest binding every member → readback and unique-chain validation. Only a complete unambiguous group may become logically visible. Partial members/manifests, changed bytes and forks remain preserved and block publication. This is a design requirement, **not implemented atomic publication**. Provider selection, directory identity, interrupted-operation journal, duplicate document names, immutable member naming and history traversal still require implementation and real acceptance.

`ProviderBoundary` treats write/rename capability flags as insufficient: it always reports no append implementation, no stable overwrite permission, no guaranteed CAS, and acceptance required. Observed hashes before/after a write do not close the external-editor race. D1b/c must declare a tested Provider/write mode and supported concurrency scope before enabling daily writes. For unsupported modes, retain originals and candidates instead of silently overwriting a stable Markdown file.

`inspectExternalEdit` hashes a supplied bounded byte array and returns unchanged, preserve/import candidate, preserve/unparsed, or identity conflict based on a domain-supplied parsed identity. Every changed result requires raw-byte preservation and review; all results disallow stable overwrite and trusted-reader normalization. This function neither parses Markdown nor copies/persists evidence. D1c must preserve original bytes, retain unknown fields, compare against a known base, protect identity/migration metadata, and produce an explicit new candidate only after review. Unknown fields or ordinary editor formatting are not silently normalized away; file mtime does not choose a winner.

### 7.5 D1a regression scope and remaining gates

The new tests cover equal-row-revision incoming graph changes, rejecting stale rechecks despite larger generations, duplicate NOTE/excerpt owners and global source keys, exact parent/fork/idempotent retry behavior, missing/changed members, wrong formats/lengths/hashes, ambiguous JSON, wrong-version restore evidence, missing freeze/routing declarations, external identity changes and Provider flags. Positive cases explicitly assert that publication and authority remain disabled.

These are pure protocol/preflight cases. Real grouped IO, actual source freeze/capture, an independently restorable backup, external edit ingestion, unified Notes/search routing and per-entity authority remain D1b/c/D2 gates; no data migration, writer freeze or G3 activation is performed by D1a.
