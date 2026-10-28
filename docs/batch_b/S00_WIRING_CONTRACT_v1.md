# OmniFlow · S00 ↔ Domain Wire Contract v1

**Status: S00 STAGING / OBSERVATION / RECOVERY WIRE V1 FROZEN (source contract only). Authority activation is NOT frozen or enabled.**

Baseline for this document: `main ad958d2057d249be4ba738ac8f72ac4609b65bfb`; S00 PR #92 branch `feature/s00-open-file-core-20261027`, continuation branch `feature/s00-recovery-archive-contract-v2-20261028`. This file documents **actual code in the continuation branch**, not already merged `main`. `WorkspacePortV1.kt`, `WorkspaceFileLedger.kt`, `WorkspaceHistorySegments.kt`, `WorkspaceOrphanRecovery.kt`, `DocumentsWorkspace.kt` and `DocumentsWorkspaceBridge.kt` are normative for S00 v1. `docs/batch_b/STORAGE_CONTRACT.md` remains the global PRE-FREEZE authority-cutover contract.

## 1. What is frozen / explicitly NOT frozen

Frozen for B1/B2 adapter integration:

- One shared Android `WorkspaceFilePort` implementation in `DocumentsWorkspace`, reached on the dedicated `dev.omniflow/documents.v1` worker. No second SAF writer, secondary database, hidden Router/Home scan or per-domain persistence engine.
- MethodChannel handshake `contractVersion = "omniflow.workspace-port.v1"`; the bridge rejects any explicit unknown version with `INVALID_CONTRACT_VERSION`. Omitted version is tolerated **only** for existing legacy callers and is not the integration recommendation.
- `WorkspaceFileLedger.Target(module, nativeId, logicalPath, sourceRevision, sourceHash, formatVersion)` is stable. Module and allowed top-level directory bind together, and ID is never generated from SAF `documentId`. `sourceRevision` is a **positive, source-coherent monotonic Long**, `sourceHash` a full 64 lowercase hex SHA-256 of the domain's consistent business source snapshot or record. A UI timestamp or a 32-bit fingerprint cannot replace it.
- `workspaceGrantStatus`, `workspaceListSnapshot`, `workspaceStageImmutable`, `workspaceCommitObservedHead`, `workspaceReadVerified`, `workspaceReconcile` and the four explicit recovery methods below. Confirmed observed head is **staged evidence**, not a writable authority head.
- Failure semantics are fail closed and preserve both original and candidate artifacts. No routine here deletes a file, clears a Room database, adopts a source by filename alone, merges content, executes scripts, or replays system actions.

NOT frozen/not implementable as success in v1:

- `file_primary`, synchronized old-writer freeze, canonical externally editable Markdown merge/CAS, full new search-index rebuild, cross-process cloud-Provider atomicity, actual device read/write guarantees, automatic backup integrity, or provider-wide durability after power loss. **G3/G5 remain blocked/not run**.
- The S05I domain's `sourceWatermark` is a String; its existing `module="info_rss"` is a domain receipt label. The v1 native module is **`info`** for `Config/info-sources.json` and `rss` for `RSS/*`. B10/S05I must supply a verified monotonic Long revision and full consistent SHA before invoking S00. Do not coerce `"info_rss"` to the native module ID or replace SHA with FNV.

## 2. Target, path, provider and boundedness

All operations except grant status require these fields:

| Key | Contract |
| --- | --- |
| `contractVersion` | literal `omniflow.workspace-port.v1` |
| `module` | one of `b05,notes,articles,excerpts,todo,calendar,rss,info,router,browser,ai,home,media,backup,config` |
| `nativeId` | existing stable domain identity, 1–160 Unicode characters, no control characters |
| `logicalPath` | 2–4 slash components, nonempty ASCII `[A-Za-z0-9._-]` segments (no dot-prefixed, trailing dot, or `..`), under that module's allowed folder; Notes paths end in `.md` |
| `sourceRevision` | positive monotonic int64 from a consistent legacy/file source capture; the domain must prove revision freshness |
| `sourceHash` | complete lowercase 64-digit SHA-256 (not a path hash or HTTP cache digest) |
| `formatVersion` | bounded `[A-Za-z0-9._-]{1,48}`; unknown domain schema rejected by its own codec before staging |

`module → allowed root`: `b05=Notes/Articles/Excerpts`; `notes=Notes`; `articles=Articles`; `excerpts=Excerpts`; `todo=Tasks/Calendar`; `calendar=Calendar`; `rss=RSS`; `info=RSS/Config`; `router=Config`; `browser=Browser`; `ai=AI`; `home=Config`; `media=Media`; `backup=Backups`; `config=Config`.

Immutable body limit `6 MiB`; SAF directory listing limit `2000 entries`; per history segment `256 head records`. Exceeding a bound returns an explicit limit/error rather than dropping data. Any `.omniflow` directory is still user-accessible under granted SAF, **not a secret enclave**; privacy is the responsibility of every domain codec.

## 3. API methods and non-success semantics

| Method | Additional parameters | Result/meaning |
| --- | --- | --- |
| `workspaceGrantStatus` | none | On-demand grant/provider check; cannot prove atomic CAS |
| `workspaceListSnapshot` / `workspaceReconcile` | target | bounded observed state; `legacy_authority/staged/partial/conflict/permission_lost`; current head SHA, observed stable SHA, orphan preview; no mutation |
| `workspaceStageImmutable` | `content: Uint8List` | create/re-read content-addressed stage, user-approved tree only; `staged` + `pendingRecovery`; no live business source verification |
| `workspaceCommitObservedHead` | `contentSha256, expectedParentSha256?, confirmed=true` | requires exact verified stage and stable bytes; first stable file may be created when absent; existing stable file is **never overwritten**; append observed-head marker and read back; no authority cutover |
| `workspaceReadVerified` | target | re-read stable and staged bytes for the exact head/generation; returned bytes remain `authorityState=staged` |
| `workspaceInspectRecovery` | target, `offset` (0–100000) | 16 observed candidates/page, actual bytes SHA-256, possible fork/pending/corrupt states, `allowedActions`; malformed markers are surfaced for copy-only preservation |
| `workspacePreserveOrphan` | target, `segment` (or `-1` for stable leaf), `artifactName, expectedSha256, confirmed=true` | exact observed bytes are copied to `Recovery/preserved-<full SHA>.blob`; original re-read and copy readback verified; `conflictResolved=false` |
| `workspaceRetryOrphanStage` | target, `segment,artifactName,expectedSha256,confirmed=true` | requires matching source revision, segment and bytes; calls **existing** stage writer; returns `orphan_restaged`, `sourceRevisionChecked=false`; domain must recheck source before any commit |
| `workspaceRepairArchiveAnchor` | target, `segment,expectedParentSha256,confirmed=true` | only when preceding 256-record segment is verified and target segment has no head markers/foreign files; write missing anchor create-only, read back; does not delete or activate |

Additional legacy Note v2 candidate actions (existing Documents channel, outside `WorkspacePortV1.methods`): `scanNoteMigrationCandidates`, `inspectNoteOrphan(itemId,candidateName)`, `preserveNoteOrphan(itemId,candidateName,expectedSha256,confirmed)`. The latter is linked from the opt-in `DocumentsWorkspacePage` per-note menu and creates a byte-verified copy in the per-note recovery folder. No auto-adoption or bulk deletion. The generic opt-in `WorkspaceRecoveryPanelV1(target)` lets B10 integrate the same domain-target actions, but is not yet in global navigation.

All versioned responses include `contractVersion`, `authorityActivated=false`, `providerCasGuaranteed=false`; if the client sees anything else, **fail closed**. Error `PlatformException.code` must be preserved unchanged in domain UI. Important codes include `PERMISSION_REVOKED`, `READ_ONLY`, `INVALID_TARGET`, `SOURCE_IDENTITY_CONFLICT`, `PENDING_RECOVERY`, `HEAD_CHAIN_CONFLICT`, `ARCHIVE_SEGMENT_GAP`, `ARCHIVE_ANCHOR_CONFLICT`, `HISTORY_LIMIT`, `STAGE_CHANGED`, `STABLE_CHANGED_CONFLICT`, `RECOVERY_SOURCE_CHANGED`, `RECOVERY_READBACK_MISMATCH`, `ORPHAN_SOURCE_NOT_CURRENT`, and `CONFIRMATION_REQUIRED`. Full code registry is `WorkspacePortV1.failureCodes`; modules must tolerate additional provider errors by showing a general non-success state, never by continuing as success.

## 4. Non-destructive version history >256

Existing `.omniflow/Records/<module>/<idHash-prefix>/<idHash>/head-g1..head-g256-*.json` and `data-r*-*.blob` files remain in place as **segment 0**. They are not renamed, moved, compressed away, or deleted.

Generation 257 goes to `.omniflow/Records/<module>/<2hex>/<64hex>/History/page-00000/segment-00000001/`; each subsequent 256-record segment uses `segment-00000002` etc, nested into `page-00001` after segment 256. Each segment begins with an immutable `anchor-<SHA20>.json` carrying the preceding full head SHA-256/generation/source revision. Reader must validate every segment in ascending order; missing generations, duplicate/fork, invalid anchor, externally changed bytes and segment gaps block subsequent progress. Original segment 0 remains byte-for-byte unchanged. The codec's **logical** upper bound is 16,777,216 versions (per-directory physical cap 256); this is a safety limit, not a tested SAF performance commitment. The complete chain is still reconstructed on demand and not on Router/Home first frame.

The legacy `OpenNoteCommitChain` marker history now shares the same segment-generation and anchor grammar after generation 256, under `.omniflow/NoteCandidates/<uuid-prefix>/<uuid>/History/page-*/segment-*/`. Older `Notes/note-<UUID>-commit-*.json` markers are retained. Note *content* migration candidates and attestations still occupy the original Notes directory; very large per-note history can hit its 2000-entry SAF scan bound. That must be addressed by S01/B10 before claiming unlimited or production-scale note history. No pruning, lossy compression, or destructive archive cleanup exists.

An interrupted empty segment/partial anchor requires deliberate review. `workspaceRepairArchiveAnchor` only repairs a verifiable missing generic anchor; corrupted/forked markers cannot be repaired by choosing the newest timestamp or by deleting the losing fork. Preserved copies remain user files, and provider limits/races are still visible.

## 5. Adapter ownership checklist (B10 owns public integration)

| Domain | Native module | Domain adapter must supply before staging |
| --- | --- | --- |
| S01 Notes / B05 | `notes` or `b05` | existing note UUID, real revision/body SHA + relation closure, exact Markdown version; unchanged Room until G3 |
| S02 Articles / Excerpts | `articles` / `excerpts` / `b05` | existing item/source owner+sourceKey and excerpts anchors; complete source hash and source deletion state |
| S03 Backups / Restore | `backup` | manifest identity, module coverage, per-file hash+relation closure, no secrets or invented complete counts |
| S04 Todos / Calendar | `todo` / `calendar` | stable Todo ID, parent/recurrence/time-zone fields, consistent monotonic data revision (not Alarm ID) |
| S05-R Router | `router` | rule ID and explicit selected app, URL and source-label preference; no fallback behavior change |
| S05-I RSS / InfoHub | `rss` / `info` | original feed/source/card IDs, read-state GUID/readKey closure, mixed ordering; real monotonic Long revision and SHA of all raw configs. Existing `info_rss` label is not native module ID |
| S06 Browser | `browser` | bookmarks and script identities, script restore disabled, no Cookie/token |
| S07 AI / Workflows | `ai` | session/draft identity, allowed references, no credentials/old action approval or automatic execution |
| S08-H Home | `home` | portable logical layout; no AppWidget binding ID; snapshot producer invalidation from actual domain source |
| S08-M Media | `media` | playlist/item identity, no Media3 DownloadIndex/cache or signed URLs |
| S09 Storage Manager | read-only S00 receipt consumer | display full `permission_lost/partial/conflict` and original vs destination, never fabricate activated status |

S00 alone owns `DocumentsWorkspace/WorkspaceFilePort` and SAF I/O. B10 alone owns public app navigation, unified source snapshots and cross-module integration. A module cannot declare `sourceRevisionChecked=true` simply because a source hash string was passed to S00: caller must compare actual source before and after staging, and S00 must recheck before observed-head publication if authority were ever proposed.

## 6. Acceptance/merge gates

- **G0**: actual code/branches/owner inventory established.
- **G1**: source-only pure Kotlin/Dart codecs, contract and test cases; freeze is a schema decision, **not a JVM test PASS**.
- **G2**: actual SAF provider create/readback/restart/permission/race tests and complete source SHA audit required.
- **G3**: BLOCKED. No file-authoritative cutover or stable external-editor CAS is implemented. Old Room/SQLite/Prefs remain unchanged and primary.
- **G4**: B10 must wire real screens, task status, precise deep-link navigation and storage receipts; opt-in recovery component is not yet a global screen.
- **G5**: NOT RUN until S00–S09 and B10 integration are complete, per user's explicit consolidated Flutter/Kotlin/Gradle/APK/device test schedule. Runtime claims require full logs and SHA.

The contract `v1` may evolve only through a new explicit version and compatibility adapter. Any uncertainty/error/partial state is a hard stop for activation, not a silent repair or overwrite.
