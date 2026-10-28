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


## Batch B · B1：B05 NOTE 事务快照及审计 codec（2026-10-27）

**来源与权威：**核对 main `ad958d2057d249be4ba738ac8f72ac4609b65bfb`、AGENTS、S00 Draft #92 HEAD `11847d45a1a4201cd6adee4d9385c1fbf640ba25`、S01 Draft #93 原 HEAD `424de40f8c669c5c9e4f885c0d1b7c85f6b6e346` 及 Batch B 前置 PR #95（`docs/batch_b/`）。分支继续为 `feature/s01-markdown-file-catalog-20261027`，PR #93 base 保持 S00 分支，未修改 main。Commit SHA 以本次 GitHub 新提交为准。

### 本次代码（真正的 B1 只读产物，不是历史文件权威接线）

- `native/android/content/S01LegacyNoteRoomSnapshot.kt`：只在调用方明确请求时，以 `ContentDatabase.runInTransaction` 和原生 SQLite 查询在**同一 Room 事务**读取全部 kind='note' 行（包括归档和软删除），并关联 tag/content_tag 的原 tagId/position、source_link 的原 owner/sourceKey/sourceRevision、content_relation 的入向/出向边及两端类型/删除时间。未使用 UI list/get 伪装事务全量一致性；没有数据库写入、SAF/Flutter/Router/Home 调用。
- `native/android/content/S01LegacyNoteAudit.kt`：审计每条原 UUID、revision、原/重新计算的 body SHA-256、全量标签/来源/入出关系业务状态的顺序稳定 SHA-256。**incoming relation 可能在 NOTE revision 不变时由别的业务记录添加**，故后续 staging 必须重新采集并比较完整 sourceHash，而非只比 note revision/bodyHash。检查关系闭包、重复标签排序、缺失端点、损坏哈希、非法时间/Unicode、note.v2 上限；仅可返回 `legacy_authority / conflict / tombstoned`。
- `native/android/content/S01LegacyNoteAuditManifest.kt`：可重复读取的严格规范化 JSON `omniflow.s01-legacy-note-audit.v1`，记录 source/eligible/staged/verified/activated/skipped/conflict/tombstone/relations 数量和逐记录 revision/bodyHash/sourceHash/错误码；**不包含笔记正文、标题、原 sourceKey/URL、凭据或 local_id**。未知或篡改字段/计数拒绝；manifest 不是文件权威提交或完整备份。
- `native/android/test/S01LegacyNoteAuditTest.kt`、`S01LegacyNoteAuditManifestTest.kt` 和 `S01LegacyNoteRoomSnapshotTest.kt`：编写测试源码，覆盖归档/墓碑、原始来源身份、标签顺序、中文/CRLF/emoji、入向/出向关系、相同 revision 但关系变化、坏 hash/重复 tag、清除关联后的删除、只读不修改 Room、审计编码校验。未宣称这些测试已运行。

### 安全边界与存在的物理限制

- 当前只读 snapshot 在单一事务内一致，但事务**结束后并不能阻止旧 Room writer 再次修改**；此切片没有 writer freeze、旧库文件持久快照、恢复日志、SAF staging 或 Authority activation。任何新阶段都必须重新比对完整源指纹。
- 查询防止无界占用：最多 2000 NOTE、64 MiB 正文、20000 source rows、64000 tag rows、40000 incident relations。超过阈值是整次失败 `SOURCE_*_LIMIT`，不静默丢弃、不声称全量成功；大库需要 B2 受控分块/磁盘临时快照方案。
- `ContentRepository.delete` 当前对已 tombstone 项清理 `source_link`、`content_tag`、入向/出向 `content_relation`。此变更发生在本次审计之前；**现存数据库无法恢复已删除记录的历史来源/关系**，需要更早备份或其他事件日志，不能虚构归档属性或声称历史完全无损。
- B05 原 schema 3 无 `category`/`pinned` 和跨 Todo 外键；保留当前能证明的数据，前端分类、置顶、Todo 绑定必须由 S01/B10 单独确认实际来源，不生成伪历史值。FILE_REF 仅为内容关系，附件字节未包含在审计 manifest。
- B1 没有更改 `ContentRepository/ContentDao/ContentDatabase`、`DocumentsWorkspace`、`MainActivity`、正式 `NotesPage` 或构建脚本；新增 Android JVM 测试文件还未注册到受 B10 写锁保护的 `scripts/sync_content_sources.py`，需总控集中接线。
- 严格 note.v2 的任意 YAML/重命名/外部编辑兼容与稳定 .md 人类可编辑物理主文件协议依赖 S00 P0，未在此切片实现。权限撤销、外部冲突、未知字段不自动覆盖旧来源。

### 检查及迁移门禁

- **实际执行**：依据取回的现有 Kotlin / Room API 编写新文件；本地 `kotlinc 1.9` 对 3 个生产 Kotlin 源在接口桩环境做语法诊断，exit 0（只证明桩环境 Kotlin 语法，不等于 Android/Room 正式编译）。GitHub 新提交文件需要回读确认。
- **NOT RUN**：新 JUnit/Robolectric 源码、Flutter analyze/test、Gradle、真实 Room v1→v3 或数据迁移、APK、Android SAF Provider/真机、撤权/外部冲突验收。按用户要求待 S00–S09+B10 迁移代码齐备后集中执行。
- G0 源事实：SOURCE_ONLY；G1 审计 codec/只读 adapter：SOURCE_ONLY（未运行）；G2 文件 staging：BLOCKED；G3 权威切换：BLOCKED；G4 统一 Notes/Router/Home UI：BLOCKED；G5 运行验收：NOT_RUN。
- **下一轮第一步**：等 S00 公布可编辑稳定 Markdown head/Provider 冲突契约后，S01/B10 先注册新增测试源码并做真实 Room 快照回归，再基于刷新过的 snapshot + 完整 sourceHash 做非破坏性文件 staging/read-back 与关系/附件闭包核对。旧 Room 保留且一直是 legacy authority，绝不清空或 destructive migrate。


## Batch B · B1 continuation — lossless note.v2 + Room metadata supplement / S00 preflight (2026-10-28)

### Verified repository baseline / ownership

- Checked latest main `ad958d2057d249be4ba738ac8f72ac4609b65bfb`, root `AGENTS.md`, current S01 Draft PR #93 (`feature/s01-markdown-file-catalog-20261027`) previously at `0d8d7fc63d6d889cbc9ac3648bc22668f6d0f6ae`, and updated S00 Draft PR #92 including its new `OpenSafProviderPolicy` and refusal of unsafe stable-file overwrite. The S00 head may advance independently; do not force-rebase S01.
- Read preflight PR #95: `docs/batch_b/README.md`, `STORAGE_CONTRACT.md`, `MODULE_OWNERSHIP.md`, `MIGRATION_ACCEPTANCE.md`, `task_manifest.v1.json`. S01 owns only new `S01*` codec/adapter/tests and this handoff; B10 owns shared build/entrypoints and S00 owns `DocumentsWorkspace`/SAF authority. Nothing in main or these protected files was changed.
- Existing S01 `OpenNoteMarkdown.renderV2`, `OpenNotePortableReader.parse`, `S01LegacyNoteRoomSnapshot`, `S01LegacyNoteAudit` and `S01LegacyNoteAuditManifest` were reused unchanged. There is **no second Markdown parser**, content database, note writer, or provider service.

### B1 code added (SOURCE_ONLY until consolidated test execution)

1. `native/android/content/S01LegacyNoteContinuityCodec.kt`: pair format `note.v2` + `omniflow.s01-note-continuity.v1` supplement. The existing canonical Markdown codec preserves raw title/body/newline/Unicode, body format, timestamps, archive/read/favorite/inbox, display tags, exact source owner+sourceKey+sourceRevision+capturedAt+originalUrl and outgoing relation identity. The bounded sidecar supplies attributes **absent** from canonical note.v2: original tag ID/normalized name/position/order, full incoming and outgoing edge endpoint types/deletion state, original deletedAt tombstone and the B05 bodyState/bodyCoverage. It records full Markdown SHA-256 and all-domain `sourceHash`, not only revision or body hash. Parsing rejects duplicate/unknown/reordered or unsupported sidecar fields, noncanonical Markdown, mismatched hashes, edited frontmatter, invalid Unicode and malformed relations. Encoder validates that **all** canonical fields survive Markdown rendering without trimming or normalization; decoder re-encodes and checks exact bytes. Both files are required: neither can reconstruct a complete B05 note alone.
2. `native/android/content/S01LegacyNoteStagingPreflight.kt`: in-memory S00-facing `Transfer(module=b05.note, nativeId, sourceRevision, sourceHash, fileFormat=note.v2, two byte-exact artifacts with hash and length)`, byte arrays defensively copied. Uses previous `S01LegacyNoteAudit` to compare a **fresh** Room snapshot, including new incoming edges that did not increment the note revision; rejects revoked grants, read-only/unsupported providers, missing/deleted/changed source, malformed candidate pair, moved logical documents, partial readback, and changed target bytes. Successful match reports `READBACK_BYTES_MATCH` **only**; never `file_primary`, `activated`, or an S00 commit. `watermark(report)` reuses the canonical, redacted `S01LegacyNoteAuditManifest` digest as snapshot identity, not a live transaction lock.
3. `native/android/test/S01LegacyNoteContinuityCodecTest.kt` and `S01LegacyNoteStagingPreflightTest.kt`: 13 Kotlin regression test **sources** for lossless v2↔sidecar roundtrip (Chinese, emoji, combining Unicode, LF/CRLF, archived flags, all sources, tag IDs/order, both relation directions), plain Markdown body format, tombstones, v1/v2 mismatch, external frontmatter/body mutation, duplicate keys/unknown fields, malformed JSON/hash/numeric fields, Unicode errors, duplicate relations/sources/tags, same-revision altered incoming edge, provider grant states, moved logical file, half-written companion and conflicting readback. Test methods are not an executed pass.

### Explicit source coverage and non-loss guarantees

- Included: `ContentItemEntity` B05 public UUID, revision, title, body, body_format/state/coverage, body_hash, origin_url, source_label, created_at, updated_at, read_at, favorite, inbox_pending, archived_at, deleted_at; exact `content_tag` tag UUID/name/normalized/position; all `source_link` owner/sourceKey/revision/capturedAt/originalUrl; both directed `content_relation` endpoints and endpoint-type status.
- Deliberately not exported: Room `local_id` (local-only ID), private `index_state` and FTS derived cache, command receipts, app keys/cookies, Provider documentId. No fake `pinned`, `category` or Todo association is invented: B05 schema 3 has no such columns. The sidecar is *not a user-facing sanitized audit manifest*; it and the Markdown `source_links` can contain private source URLs/keys. S00/B10 must require explicit user-approved metadata scope and S03 privacy review before writing them into accessible files/archives.
- Deleted B05 NOTE rows are faithfully represented as currently observable tombstones; since B05 delete has already removed tags/source/relations, those **pre-deletion historical links are irretrievable from current Room**. A tombstone is preserved for audit/recovery but `transfer()` refuses to stage it as an ordinary active note. Restoring historical edges requires a separately verified older backup/event record.
- Existing incomplete `note.v1` candidates do not contain enough metadata for lossless adoption. This v1 codec intentionally **rejects** them; do not silently fill missing fields. Unknown external Obsidian frontmatter and sidecar schema v2+ are rejected pending explicit compatibility design, with original bytes left untouched. Atomic rename/CAS has not been established.

### Exact S00/B10 handoff needs (design requirements, NOT implemented S00 API)

**Stage request (S01→S00):** verified user-approved SAF workspace/tree scope; caller-stable `workspaceId`; `module="b05.note"`, `nativeId` (existing UUID), `sourceRevision`, `sourceHash`, `snapshotWatermark` (hash of canonical transactional audit), original `bodySha256`; `fileFormat="note.v2"`; ordered artifacts `(role=markdown|legacy_metadata, bytes, sha256, byteLength)`; a stable idempotency identifier; optional expected head/locator identity for conflict detection. S00 chooses actual writable logical paths, stable human-readable Markdown name, internal supplement/history area, provider locking and journal protocol. `documentId` cannot become a portable identity. Never give S01 direct raw Documents path or an independent SAF writer.

**Readback/receipt (S00→S01/S09/B10):** workspace identity, per-artifact logical path and provider locator observed, readback byte lengths/full SHA-256, source revision/full `sourceHash` used, stage/verification intent identity, actual receipt status (`staged/verified/conflict/partial/permission_lost`), last error and check time. The B1 preflight's `locatorsMatch` must be supplied by the real S00 provider, not guessed from filename. A candidate file's correct digest proves **neither** its persistence under crash nor writer exclusivity. Only S00 can issue durable staging receipts; `file_primary` additionally requires legacy writer freeze, independent restart reading, complete relation/attachment closure, derived-index rebuild and safe rollback.

**Domain error mapping (S01 B1 → S00 expected):** `NOT_STAGED` (eligible only; no file yet), `READBACK_BYTES_MATCH` (not authority), `SOURCE_CHANGED` (even same revision with changed inbound edge), `SOURCE_INVALID`, `SOURCE_MISSING`, `TOMBSTONED`, `PERMISSION_REVOKED`, `READ_ONLY`, `PROVIDER_UNSUPPORTED`, `INVALID_BUNDLE`, `PARTIAL_READBACK`, `TARGET_MOVED`, `TARGET_CONFLICT`. The actual S00 API/error registry is **not frozen**; B10 must reconcile naming and translate without mapping errors to success. Never auto-overwrite another file, auto-authorize revoked SAF access or silently reuse old Room writer.

### Verification / risks / gates

- **Actually executed:** local `kotlinc` syntax/type check of 2 production + 2 test sources against project-shaped stub interfaces and JUnit/API stubs, exit 0; 24/24 local source-structure assertions; source-to-source shape review against GitHub-read `OpenNoteMarkdown`, `OpenNotePortableReader`, `ContentContract`, `S01LegacyNoteAudit` and Batch B rules. **Not** a real Android/Room/JSONObject runtime compilation or passing JUnit suite. New GitHub commit, test-source SHA and PR HEAD must be read back after writing.
- **NOT RUN per consolidated test decision:** actual Kotlin/JUnit/Robolectric, Room v1→v3 upgrade, Flutter analyze/test, Gradle, APK, Android SAF/Provider device, process interruption, read/restart, permission revocation device simulation, real migration. The 2 new test filenames need registration in `scripts/sync_content_sources.py` by build owner B10; production `native/android/content` files are recursively synchronized. Do not change the build script in S01.
- **G0:** SOURCE_ONLY; **G1 (codec + audit + preflight):** SOURCE_ONLY, no actual JUnit runtime; **G2 SAF staging:** BLOCKED S00; **G3 legacy authority:** BLOCKED S00/B10; **G4 unified Notes/Router/Home/index:** BLOCKED B10; **G5:** NOT_RUN.
- Outstanding: stable externally editable .md + internal sidecar reconciliation, multi-provider CAS and fork detection, user-facing conflict/move/rename resolution, old note writer freeze, full relation/attachment closure with S02 and S04, reversible tombstone migration, unified search including Chinese/pinyin/tags, B05 search projection rebuild and single NotesPage. Do not duplicate CjkTokenCodec or R3 phonetics.
- **Next first step:** have S00 owner freeze durable `stageImmutable/readVerified/commitHead` and provider errors; then B10 register S01 tests and reconcile PR #92's latest S00 `DocumentsWorkspace` changes with S01 #93 (no force rebase). S01 then consumes S00's real API for non-destructive staged legacy NOTE writing, recaptures full Room source hash before/after readback, checks all relational references and only then prepares controlled authority activation. Old Room/Markdown files and their history remain intact.

## Batch B · S01 B1 continuation — S00 v1 target alignment and read-only receipt verification (2026-10-28)

### Live baselines and ownership

- Verified `main=ad958d2057d249be4ba738ac8f72ac4609b65bfb`, root `AGENTS.md`, S01 Draft PR #93 original HEAD `c5dafc719799d3a18d1adf5a091cf5a84fac5658` (base `feature/s00-open-file-core-20261027`), S00 Draft PR #92 HEAD `256a61feb27a12c46034a3d8dad30d9c5b767574`, Batch B contracts #95 (`STORAGE_CONTRACT`, `MODULE_OWNERSHIP`, `MIGRATION_ACCEPTANCE`, task manifest), and existing S01 handoff. Do not confuse S01's historical S00 base (`11847d45...`) with the independently advanced S00 branch; shared files need owner-coordinated three-way merge. No S00 or shared file changed in this S01 slice.
- The **real** S00 `WorkspaceFileLedger.Target` allows `module="b05"` and a `Notes/<safe>.md` logical path. `WorkspaceFilePort` currently stages **one** immutable content payload for an entity target and returns `module, nativeId, sourceRevision, sourceHash, destinationLogicalPath, destinationHash, fileFormatVersion, authorityState, checkedAt, lastErrorCode, headSha256, generation, sourceRevisionChecked, authorityActivated, providerCasGuaranteed`. `workspaceReadVerified` adds the `content` ByteArray and `state="observed_bytes"`. It does **not** provide a durable atomic paired `legacy_metadata` artifact for the S01 lossless continuity format. Its `staged` receipts do not prove G3, cross-provider CAS or the currency of the B05 Room source.

### Code submitted (S01-owned independent files only)

1. Modified `native/android/content/S01LegacyNoteStagingPreflight.kt`: correct transfer target from **invalid** `module=b05.note` (audit label only) to real S00 `module=b05`. Added `logicalPath=Notes/note-<original UUID>.md` and `s00TargetForInspection()` with the exact six S00 target args (`module, nativeId, logicalPath, sourceRevision, sourceHash, formatVersion`) for **read-only** inventory/reconcile. Declares `companionStagingSupported=false`: S00's current single-payload port cannot certify two-file legacy completeness. Existing `b05.note` audit watermark format is deliberately unchanged for backwards compatibility.
2. New `native/android/content/S01WorkspaceReceiptVerifier.kt`: strict, pure, non-mutating interpreter for actual S00 v1 receipt Maps. Rejects malformed/missing identity/time/hash/head-generation/safety-boundary fields, stale UUID/revision/source graph fingerprint, forged `file_primary`/`authorityActivated`, permission-loss/partial/provider conflicts, pending recovery and altered stable Markdown readback. Treats stage-only receipts separately from actual observed content; requires `state="observed_bytes"`, full Markdown bytes SHA-256, matching stable/head receipt and original source fingerprint. **Even a matching Markdown readback returns `MARKDOWN_OBSERVED_COMPANION_REQUIRED`, never full legacy migration**, because B1 metadata supplement cannot yet be atomically/durably verified by S00.
3. Modified `native/android/test/S01LegacyNoteStagingPreflightTest.kt` to assert the exact S00 target keys, module/path, and blocked companion capability. Added `native/android/test/S01WorkspaceReceiptVerifierTest.kt` (9 test methods) covering exact observed candidate with incomplete legacy metadata, absence/stage-only receipt, incorrect module/path/revision/hash/format, same-revision incoming-edge mutation, source missing/invalid, forged authority, malformed types/headers/generation, readback byte mismatch, denied grants, raw provider error code, pending recovery, tombstone, bad bundle. Test source is not executed JUnit success.

### Error and handoff semantics

- Source refusal: `INVALID_BUNDLE`, `SOURCE_MISSING`, `SOURCE_INVALID`, `SOURCE_CHANGED`, `TOMBSTONED`. These are S01 domain results, not S00 error overrides. In particular, inbound/outbound relation changes can change the complete `sourceHash` without incrementing the note's own revision.
- S00 receipt refusal: `WRONG_TARGET`, `INVALID_RECEIPT`, `UNEXPECTED_AUTHORITY`, `PERMISSION_LOST`, `MISSING`, `PARTIAL`, `PROVIDER_CONFLICT`, `MARKDOWN_CHANGED`; raw `lastErrorCode` is retained in `providerError` (e.g. `PERMISSION_REVOKED`, `UNTRACKED_STABLE_FILE`) and never mapped to success.
- Positive-but-incomplete outcomes: `NO_RECEIPT` means no observation, `NOT_STAGED` means current source remains legacy, `STAGED_NOT_READBACK` means no independent byte observation, and `MARKDOWN_OBSERVED_COMPANION_REQUIRED` means the S00 stable Markdown head/bytes were observed but its required legacy metadata supplement **was not durably paired**. `canClaimFilePrimary`, `canClaimFullMigration`, `legacyMetadataDurablyVerified` always remain false in this B1-only verifier.
- Real `WorkspaceFilePort` does not accept `module=b05.note`. Only S01 redacted audit manifest/watermark may retain `b05.note` as a format namespace. `workspaceGrantStatus` and `workspaceReconcile` are S00-owned and their errors must remain visible. Consent to expose potentially private `sourceKey`/source URL/relations is separate from provider grant; `s00TargetForInspection` is **not** consent to stage the Markdown or companion.

### Actual checks, deferred work, gates

- Executed local `kotlinc` type/syntax check of the 3 S01 production codec/preflight/receipt files plus 3 related Kotlin/JUnit **test sources** using project-shaped interface/org.json/JUnit stubs; exit `0`. The stubs do not execute JSON, Room, Flutter, or any real S00 port. Executed 16/16 targeted source-structure assertions (exact module/path, source hash freshness, fail-closed statuses, no file authority, dual artifact gate); source-to-contract manual comparison. GitHub new blobs/commit/PR re-read is required after commit.
- **NOT RUN:** real Kotlin/JUnit/Robolectric tests; S00 Android implementation compilation, Flutter analyze/test, Gradle/Room migrations, APK, SAF Provider/Obsidian/device/provider failure/kill/restart and full legacy migration. New JVM test filename needs B10 build-owner registration in `scripts/sync_content_sources.py`; S01 must not modify it.
- **G0** checked/SOURCE_ONLY, **G1** codec + source snapshot + preflight + receipt interpreter SOURCE_ONLY; **G2** legacy *Markdown candidate* possible only after controlled S00 integration, paired metadata staging **BLOCKED**; **G3** file authority BLOCKED; **G4** unified UI/index BLOCKED B10; **G5** NOT RUN.
- **Outstanding P0 for S00/B10:** add an S00-owned recoverable **grouped artifact** staging/readback receipt keyed by original UUID + original `sourceHash`, with two durable roles `markdown` and `legacy_metadata`; if non-atomic, preserve a `partial` group until both hash-verified in a restarted process. Do not put JSON-as-fake-`.md` in Notes just to bypass the current single-payload port. Preserve plaintext metadata only under explicit user-approved SAF export scope; provider directory/secret leakage review by S03. S00 must specify a permitted internal metadata location, immutable marker/group head, idempotency token and collision/fork policy. B10 must then coordinate S00/S01 old-base merge and register all S01 JUnit tests. Old Room and new standalone-primary notes remain untouched and separate.
- **Next first step:** obtain S00's grouped legacy note artifact/recovery contract; then S01 uses the already existing `S01LegacyNoteContinuityCodec` to produce exact two-role bytes, fresh transactional Room fingerprint, and non-destructive S00 candidate publication/readback; verify cross-domain B05 relations and attachment references before any authority activation. Never silently fall back to Room writer after permission loss and never delete old sources.



## Batch B · S01 B1 continuation — protocol v1 receipt validation & full-note coverage (2026-10-28)

### Re-checked baseline and separation of owners

- `main` was `ad958d2057d249be4ba738ac8f72ac4609b65bfb`; S01 Draft PR #93 HEAD before this slice `e04fd8d489fc107c668d233000a9a0888aad55cb` and base branch `feature/s00-open-file-core-20261027`. S00 Draft PR #92 had advanced to `d253347e5babf50cf77f0e97ab3b45345d456b4c` and includes `WorkspaceStorageContractV1`, observed-head ledger, epochs, preservation/recovery calls and a single-blob `WorkspaceFilePort`. The S01 branch retains its historical S00 base; do NOT replace S01's shared workspace files with upstream ones or force-rebase. PR #95 `docs/batch_b/` preflight ownership and `AGENTS.md` were checked.
- This S01 slice modifies only `native/android/content/S01WorkspaceReceiptVerifier.kt` and `native/android/test/S01WorkspaceReceiptVerifierTest.kt`, adds `S01LegacyNoteBatchReconciliation.kt` and its new JUnit test source, and updates this handoff. No other module, existing Room DAO/writer, S00 SAF Provider, B10 shared entrypoints, test sync script or `main` is changed.

### Actual independently useful B1 implementation

1. **S00 v1 receipt strictness:** S01's old `Map`-based verifier now requires `protocolVersion=1` and `protocolFormat=omniflow.workspace-port.v1`. Unknown/missing/downgraded protocol yields `UNSUPPORTED_PROTOCOL` rather than accepting a guessed observed head. It rejects fabricated positive `sourceRevisionChecked`, `providerCasGuaranteed` and `authorityActivated`, wrong head generation, malformed SHA, non-boolean pending/observation flags, freeform error messages and unsupported states. A staged receipt with a wrong destination digest is `MARKDOWN_CHANGED` even without readback bytes. The verified Markdown receipt is still `MARKDOWN_OBSERVED_COMPANION_REQUIRED` and must never be mapped to full B05 lossless migration. Test source covers protocol downgrades, capability forgeries, malformed partial metadata, target conflicts and mandatory sidecar gating.
2. **Read-only source-complete batch reconciliation:** `S01LegacyNoteBatchReconciliation.inspect(baseline, latest, candidates, observedReceipts)` consumes the existing transactional NOTE snapshots, unchanged original `S01LegacyNoteAudit`, the v1 lossless continuity bundles and the strict S00 receipt verifier. It compares the entire two-snapshot source fingerprint, not only revision/body hash; new incoming edges, removed/altered/deleted old NOTE rows and new notes since capture appear explicitly. Duplicate/orphan candidates/receipts fail closed. An already deleted/tombstoned source with any surviving candidate or receipt becomes `TOMBSTONE_CANDIDATE_CONFLICT`, not silently ignored. Outputs deterministic UUID-ordered per-record reason codes and aggregate counts; neither body, sourceKey, URL, tag values, locator nor raw SAF content are part of its report/`summary()` projection. `unresolvedLegacyNotes=eligibleCount`, `authorityState=legacy_authority`, and both `canClaimFilePrimary` and `canClaimFullMigration` remain hard false, including for an empty source or all observed Markdown.
3. **Test source:** expanded `S01WorkspaceReceiptVerifierTest.kt` with version/safety guard tests; added `S01LegacyNoteBatchReconciliationTest.kt` covering all-observed-but-incomplete, same-revision incoming-edge drift, added/removed source rows, corrupted body, tombstone plus orphan file receipt, duplicate/foreign bundles, revoked Provider, malformed bundle, private source-string exclusion and empty snapshots. These are regression **sources**, not executed JUnit passes.

### B2 S00 and B10 integration needs / precise receipt boundary

- Current S00 v1 stage request is `WorkspaceFileLedger.Target(module=b05, nativeId=<original UUID>, logicalPath=Notes/note-<UUID>.md, sourceRevision, sourceHash, formatVersion=note.v2)` plus a single blob. Port MethodChannel is `dev.omniflow/documents.v1`; its v1 receipt has `protocolVersion=1`, `protocolFormat=omniflow.workspace-port.v1`, `destinationHash`, `headSha256`, `generation`, `checkedAt`, `authorityActivated=false`, `providerCasGuaranteed=false`, and `sourceRevisionChecked=false`. `workspaceStageImmutable`/`workspaceCommitObservedHead` are **not** a grouped old NOTE cutover. S01 does not call them in this slice.
- S01's lossless payload remains two separately required artifacts: canonical user-facing `note.v2` Markdown and a metadata supplement with original tag identities/order, source owner+key, inbound/outbound edges, endpoint type/deletion state and tombstones. S00 owns any grouped immutable staging/commit/readback receipt or portable internal companion designation, provider conflict and history behavior, workspace ID and explicit approved metadata scope. S01 cannot serialize a private sidecar into an `.md` stable file and pretend it is ordinary Markdown. G3 stays BLOCKED until a verifiable joined artifact receipt, a fresh writer-frozen Room snapshot, relation/attachment closure, file-only reboot/rebuild and safe rollback exist.
- B10 is the only shared build owner: register the new `S01LegacyNoteBatchReconciliationTest.kt` plus previously added S01 test sources in `scripts/sync_content_sources.py` after coordinated integration. Existing S01 #93 still targets an **older S00 base** and must not blindly overwrite the current S00 `DocumentsWorkspace`/Bridge; B10 alone performs the appropriate three-way merge. S02 owns other B05 content endpoint/attachment closure; S04 owns Todo identity; S09 may consume only redacted, honest `summary()` totals.

### Checks, gates, risks and next step

- **Actually executed locally:** Kotlin 1.9 stub/interface compilation of the two production files together with existing S01 continuity/preflight and the two involved test-source files, exit 0. This verifies local Kotlin shape only, not the real Android/Room/JSONObject provider runtime. Static source-contract assertions **28/28** (as-written structural checks), including protocol field guards, batch identity/closure, redacted summary and test-source presence. Remote GitHub blob/PR checks must be recorded after final push.
- **NOT RUN:** actual JUnit/Robolectric, Flutter/Dart, Gradle/Room v1→v3 migration, APK, Android SAF Provider, device crash/restart, real workspace authorization, real writer freeze or B05 migration. Remain SOURCE_ONLY for G0/G1; G2 port staging not exercised here; G3 BLOCKED; G4 unified Notes/search not wired; G5 NOT_RUN.
- A two-snapshot comparison detects only the drift visible at the second transaction; it never locks B05 writers after return. `checkedAt` and head SHA are not cross-process CAS evidence. Already deleted notes lost active tag/source/relations in current B05 schema and cannot recover pre-delete history from current Room; do not fabricate those details. Unknown source links and private URLs require user-approved scope. This batch audit is a read-only derived report, not a second migration ledger or additional database.
- **Next first step:** S01 + S00 define a durable *paired-artifact* domain receipt that leaves the stable Markdown editable, preserving the companion metadata in a user-approved recoverable internal path. Then B10 integrates current S00 without force-rebase and registers S01 tests; only then S01 may run explicit B2 adapter staging with fresh source fingerprint/graph/attachment recheck, never G3 activation from a single observed Markdown head.
