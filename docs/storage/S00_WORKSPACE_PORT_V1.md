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
