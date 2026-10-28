# S09 · Storage Manager / Migration Status UI — Batch B1 handoff

日期：2026-10-27（UTC+08:00）  
状态：**B1 SOURCE_ONLY；已提交只读状态模型、局部 UI 与测试源码，未接真实 SAF Status Port；不代表 G4/G5 或主存储迁移完成。**

## 1. 执行时基线与所有权

- 仓库：sunsimilarsun/OmniFlow。
- 执行时 main：ad958d2057d249be4ba738ac8f72ac4609b65bfb。
- S00 Draft PR #92：feature/s00-open-file-core-20261027，HEAD 11847d45a1a4201cd6adee4d9385c1fbf640ba25；未冻结稳定 Markdown/SAF Provider Authority 与完整状态 Port。
- S01 Draft PR #93：feature/s01-markdown-file-catalog-20261027，HEAD 424de40f8c669c5c9e4f885c0d1b7c85f6b6e346；新增独立 file-primary notes，不等于旧 B05 Notes 已切换。
- Batch B 契约 Draft PR #95：docs/batch-b-preflight-v0171-20261027，HEAD a46894a83b364cd4255e5d08376c0ce1833efa88；已阅读 README、STORAGE_CONTRACT、MODULE_OWNERSHIP、UI_PARITY、MIGRATION_ACCEPTANCE、START_TASKS、task_manifest。
- v0.17.1 Demo PR #94 是 HTML/产品资料，不是 Android 真正实现。
- 本轮唯一独立分支：feature/batch-b-s09-storage-manager-20261027；精确从 main 上述 SHA 创建，Draft PR base 为 main。没有修改别人的分支或 main。
- 主线已包含 DocumentsWorkspacePage 和 DocumentsWorkspaceClient 的用户文件授权、导出及冲突界面。S09 不重建 SAF 服务，也不触碰 DocumentsWorkspace.kt、MainActivity、公共 Settings、S03 writer、Router 或 Room schema。

## 2. 已提交的 B1 切片

最后源码提交：4d7dbc58c813443e3af378bd9ed087d9f445a1f7。交接文档最终提交 SHA 与 Draft PR HEAD 以 GitHub 为准（避免文档自引用）。

| 文件 | 实际内容 |
| --- | --- |
| lib/src/storage/storage_manager_models.dart | StorageStatus、ModuleStorageStatus、MigrationAudit、MigrationReceipt、ConflictDescriptor、RecoveryPlan；权限、可用容量、两侧 Authority、索引、文件可打开性、G0–G5、错误/恢复阶段及 S03 complete/partial/invalid。未知计数为 null，而不是假 0。 |
| lib/src/storage/storage_manager_policy.dart | 目录授权、迁移预检、查看冲突、重建索引、恢复备份、导出 ZIP、回退的只读权限与用户确认要求；所有执行许可在 B1 恒为 false。 |
| lib/src/storage/storage_manager_page.dart | 可注入真实 reader 的只读页面、刷新与权限撤销/只读/未知/部分失败/冲突/恢复阶段展示；无 reader 不扫描 Documents、不显示示例计数。读取失败清除先前计数；撤权时标为历史回执；页面销毁后忽略迟到回调。 |
| test/storage_manager_models_test.dart | 6 项待执行 test：未知与 0、负数拒绝、不完整 file-primary 证明、外部文件 hash 变化、partial/invalid 备份、危险操作条件。 |
| test/storage_manager_page_test.dart | 8 项待执行 widget test：无 reader、未授权、刷新失败计数失效、只读、冲突/partial、撤权、损坏备份禁用恢复、销毁后迟到状态。 |

**范围限制：** StorageStatusReader 只是未来 B10/S00 可注入的 Dart 函数类型；不是已经存在的真实 StorageStatusPort。没有用户目录的隐式读取、第二套文件 writer、模拟成功回执、文件删除或数据恢复。正式 Settings 入口由 B10 负责。

**关键 fail-closed：** legacy_authority、staged、verified、activation_pending、file_primary、conflict、partial、tombstoned 分开。file-primary 宣称缺少稳定来源快照水位、关系闭包、旧写入冻结、独立文件读取、索引可重建、计数对账、零冲突中任何条件，UI 降成 partial。文件预期 hash 与实际 hash 不符升级为 conflict。G5 不因有文件回执就自动通过。S03 backup 的 complete/partial/invalid 单独呈现，未知不等于 0/成功。

## 3. 真实检查与 NOT RUN

本轮执行的事实：
1. 通过 GitHub 连接读取 main 全 SHA、AGENTS.md、4 个当时开放的 Draft PR、现有 Documents 相关实现、Batch B 7 份前置文件与 ownership，确认 main 尚无 S09 专属代码与同范围功能分支。
2. 建立自己的 feature 分支；GitHub Git tree/commit/ref API 提交并推送源码、测试源码与本 handoff；远端重新回读这 5 个源码文件。
3. 执行 **36/36 源码结构静态核对**：状态/DTO、完整来源证明、权限/冲突、禁用操作、无第二套 Provider、异步失效、测试场景、粗粒度括号平衡等。只是字符串/结构检查，**不是 Dart parser、analyzer、Flutter 测试或运行时正确性的证明**。
4. 与 main 比对，所有新变更仅落在 S09 拥有的 lib/src/storage/storage_manager_*、test/storage_manager_* 以及本 handoff。

**NOT RUN：** Dart/Flutter analyze、flutter test、JUnit/Kotlin、Gradle、Room 旧库升级、APK、真机/SAF Provider、真实备份 ZIP 验证、恢复读回、B10 集成和 G5。环境缺 Flutter/Dart 工具链；用户已要求 S00–S09+B10 代码齐备后集中验收。测试源码不能记为 PASS。

| Gate | S09 B1 状态 |
| --- | --- |
| G0 · 源码清单 | SOURCE_ONLY：主线、相关 PR、Documents 与历史存储现状已核对 |
| G1 · 独立 codec/schema | SOURCE_ONLY：S09 DTO/守卫已建立；S01–S08 的格式与回执尚未合流 |
| G2 · SAF staging | BLOCKED：真实模块化状态 Port 与 Provider 语义未冻结；S09 不写 SAF |
| G3 · file Authority | BLOCKED：旧业务写冻结、稳定文件、完整关联与恢复尚未验证 |
| G4 · 真实 UI 接线 | SOURCE_ONLY：页面源码可供注入，但未由 B10 接入 Settings 或真实后端 |
| G5 · 集中执行验收 | NOT_RUN：Flutter/Android/设备全套未运行 |

## 4. 数据安全、风险、待办与下一轮第一步

- 未碰旧 Room omniflow_content_v1.db、Todo SQLite、私有偏好或任何用户文件；不创建业务新 ID，不代替 owner+sourceKey、原业务 revision/hash、关联或墓碑。所有冲突保留双方的版本/hash 和逻辑路径，不按时间戳选择覆盖。撤权与只读 Provider 不自动修复、删除或生成“已完成”回执。
- 本轮没有能力查询实时文件数、磁盘容量及模块计数；这些必须来自 S00/各领域 owner 的一致性扫描。旧版本候选/私有索引、单个文件存在均不能推断全量迁移。
- 没有敏感 API Key、Cookie、已批准系统动作、签名媒体 URL、DownloadIndex 的读取或导出逻辑。
- 风险：未执行 Dart analyzer/Flutter widget 测试，可能存在编译、布局与异步测试问题；Provider 可写性、外部编辑/非原子提交、ZIP 实体完整性尚无真机证据。
- **B2 阻塞契约**：S00 owner 提供真实授权/Capabilities/Authority/Conflict 状态 Port；S01–S08 owner 提供完整 MigrationReceipt/MigrationAudit（来源快照水位与计数闭包）；S03 owner 提供实际 complete/partial dry-run 与 restore plan；B10 串行接 Settings 二级入口并管理安全执行器。
- **下一轮第一步**：重新读取远端 main/#92/#93/S03/领域分支，核对有无可用且已冻结的真实状态接口；只在 S09 自有新文件里增加严格 reader→DTO 适配与未知/撤权/冲突测试。不猜测 S00 协议字段；未完成双侧预检和用户确认前，恢复/回退/覆盖永远保持禁用。


---

## 6. B1 第二轮：真实 S00 回执适配 / 版本化状态投影补全（2026-10-28）

**本轮结果：S09 B1 状态侧的独立 schema、严谨编解码与纯只读适配源码已提交。** 既有管理 UI 仍是未接 B10 Settings 的 SOURCE_ONLY 页面，S00 状态后端仍由唯一 Storage Core owner 负责，所有 B2 写入/恢复动作保持禁用。

### 6.1 本轮 GitHub 核对（不可锁死的历史参考）

- main：ad958d2057d249be4ba738ac8f72ac4609b65bfb。根 AGENTS.md 已重读：APK 交付必须核实 Actions 工件，不能以未运行构建代替。
- S09：继续原 feature/batch-b-s09-storage-manager-20261027 / Draft PR #99，base=main，没有重建同功能 PR 或触碰他人分支。
- S00 Draft #92 在本轮期间推进到 f644cea7028b9eb43bc9ae66caa9a4ba3a564ae9；S01 Draft #93 推进到 0d8d7fc63d6d889cbc9ac3648bc22668f6d0f6ae；S03 Draft #103 推进到 8e9b33a1c0badbf1018da1f367d5c18c91d21310。各 PR 均未合 main。
- 已核对 Batch B #95 中 STORAGE_CONTRACT、MODULE_OWNERSHIP、MIGRATION_ACCEPTANCE、task_manifest 与 START_TASKS；实际审查了 S00 WorkspaceFileLedger、WorkspaceFilePort、OpenSafProviderPolicy、现存 DocumentsWorkspace.status() 与桥接白名单，以及 S03 backup_manifest/backup_zip_preflight。
- **最新事实变化：S00 已有 Kotlin 侧 WorkspaceFilePort 的部分只读观测接口**，但还不是 S09 可调用的、统一跨模块/领域审计的 Flutter 状态 Port；原 Documents MethodChannel 尚未暴露 workspaceGrantStatus/workspaceListSnapshot/workspaceReconcile。S09 的纯映射器不假装这些调用已经上线。
- S03 已有 omniflow.backup v1 的 complete/partial/omitted **声明与 dry-run**；其 manifest/ZIP 不能独立证明源快照完成或执行恢复。

### 6.2 有效源码与行为修复

| 新增/修改 | 行为 |
| --- | --- |
| lib/src/storage/storage_manager_models.dart | 新增 WorkspaceFolderObservation、StorageRecordReference；MigrationReceipt 保留原 module/nativeId/sourceRevision/sourceHash、sourceOwner/sourceKey、水位、关系/附件引用及 closure、S00 marker headSha256/generation/观测源版本、待恢复/截断/Provider 非 CAS 事实；增加 workspaceId、snapshotId、partialReasons、snapshotStale 和 folder observations。新增 permission_lost/missing/unsupported/unverified 状态；核验数不允许超过暂存数，激活数不允许超过核验数。 |
| lib/src/storage/storage_manager_codec.dart | 独立 **临时只读状态投影** omniflow.storage-status-projection / formatVersion=1 的全字段双向 JSON 编解码；未知版本/字段、字段缺失、负数/非整数、不规范 UTC/哈希、重复模块/回执/关系/冲突/业务目录、路径穿越、过量嵌套、损坏/不规范 JSON 均 fail closed。限 1 MiB、最多 16 模块、每模块 128 receipt/128 conflict、每 receipt 64 引用。编码后再走同一解码校验；拒绝直接从 JSON 声称 G5 pass_executed。 |
| lib/src/storage/storage_manager_legacy_adapter.dart | 复用主线已存在 DocumentsWorkspace.status() 的状态字段；旧 exportedCount/pendingCount/migrationCandidates 绝不转换为全量迁移计数、模块 Authority 或目录可覆盖权限。 |
| lib/src/storage/storage_manager_s00_adapter.dart | 直接按真实 S00 WorkspaceFilePort 的 workspaceGrantStatus 与 workspaceListSnapshot/workspaceReconcile 回执形状做**纯函数**转换；识别 lazy folder exists、workspaceId、providerCasGuaranteed=false、sourceRevisionChecked=false、authorityActivated=false、head metadata、pending/truncated、哈希/路径/错误码；未知扩权、假 file_primary 或未核对源修订时降级/拒绝，不执行任何 SAF 操作。 |
| lib/src/storage/storage_manager_page.dart | 把授权失效、缺文件、不支持、未经核验、部分恢复、文件夹是否存在与过期回执明确呈现；切换 reader 时使旧异步请求失效，避免旧 Provider 回执覆盖新结果。保留所有 B2 动作禁用。 |
| test/storage_manager_codec_test.dart、test/storage_manager_legacy_adapter_test.dart、test/storage_manager_s00_adapter_test.dart、test/storage_manager_models_test.dart、test/storage_manager_page_test.dart | 截止本轮共有 **53 项待执行 Dart/Flutter 测试源码**：精确身份/来源键/修订/关系/附件/冲突双侧往返、v1 全状态、未知/null 与真 0、未知版本、不合法时间/哈希/路径、重复 JSON 键/列表与 ID、大小上限、失效授权、只读 Provider、篡改/截断、S00 stale head、错误覆盖、danger action 禁用、widget 生命周期竞态。 |

**范围说明：** S09 status codec 只供同一进程/受控通信链路中的 UI 状态投影使用，不是 Notes/Tasks 等业务源的 portable codec，不存进 Documents/OmniFlow，不进入 S03 ZIP。sourceOwner/sourceKey 可能含私人 URL/query，纯回执往返保留原值以核对身份，但 S09 UI 不显示、不打印也不导出；最终用户数据的业务无损转换仍由各领域 owner 的 codec/manifest 负责。所有 S00 本身未提供的 source tuples/relations/attachments 均保持 null/empty，绝不从名字、时间或旧行号虚构。

### 6.3 S00 / S03 / B10 的明确 B2 接口要求

**现有 S00 Kotlin 真实 Port（方法已经存在，尚非 S09 Flutter API）：**

1. workspaceGrantStatus() → state: available/read_only/unsupported、authority=none、workspaceId、directoryCanCreate、logicalRoots[{name,exists}]、internalLedgerExists、lazyCreation=true、providerCasGuaranteed=false。S09 可显示目录存在性；当前还**不能**证明整个 workspace 可原子写入或恢复、更不能获取真实 Provider 容量。
2. workspaceListSnapshot(target) / workspaceReconcile(target) → module、nativeId、sourceRevision(Long)、sourceHash(64 hex)、destinationLogicalPath、destinationHash、fileFormatVersion、authorityState、checkedAt(epoch ms)、lastErrorCode、headSha256、generation、sourceRevisionChecked=false、authorityActivated=false、providerCasGuaranteed=false，以及可选 pendingRecovery、stableFilePresent/stableObservedSha256、stageCount/headCount、truncated、headCurrentSourceRevision、fileObservationMatchesHead。只证明**单记录观测**，没有来源一致性全量账本；S09 的 S00 adapter 精确保留关键身份/版本/阶段/观测字段但不会把此回执视为全局 Authority 许可。
3. S00 仍需提供经冻结的 Flutter 可读只读状态入口（例如由 S00 owner 选择最终 method 名称/版本），以及跨模块 StorageStatusPort：支持请求 ID、workspace/snapshot 身份、权限撤销与刷新、provider capability、snapshotStale、G0–G5 来源证据；单次刷新不能从不稳定 UI 分页推断整个模块已迁移。不得在 S09 自建 DocumentsProvider。
4. 各 S01–S08 owner 需提供 sourceRecordCount、eligible/staged/verified/activated/skipped/conflicted/tombstone/relation 数、真正一致性 source watermark、原稳定 ID/owner+sourceKey/hash、链接附件闭包与失败列表。S01 的 B05 Room 事务审计不等于旧 writer 已冻结。S09 不重复业务数据编码器。
5. S03 owner 需提供含实际来源覆盖验证的 complete/partial/invalid、完整/遗漏模块和权限/隐私/ZIP 失败码、read-only dry-run 与 RecoveryPlan。S03 manifest 内的 complete 只是 untrusted claim；omitted 必须明确映射到未检查/部分覆盖，不能被 S09 翻译为成功。
6. **B10 独占** Settings 二级导航、共享 MethodChannel 接线及按需加载；Router/Home 原生首帧仍不能触发 SAF/Room 大扫描。

**实际见到或需要显式处理的错误语义（以 S00 owner 最终冻结为准）：**

- 授权/文件系统：UNCONFIGURED、PERMISSION_REVOKED、READ_ONLY、WORKSPACE_MISSING、PROVIDER_UNAVAILABLE、UNSAFE_REPLACE_UNSUPPORTED。
- 文件内容/历史：INVALID_TARGET、STAGE_MISSING、STAGE_CHANGED、STABLE_MISSING、STABLE_CHANGED_CONFLICT、STABLE_CHANGED_DURING_READ、HEAD_CHAIN_CONFLICT、STALE_HEAD、HISTORY_LIMIT、UNVERIFIED_OR_CONFLICTED、UNTRACKED_STABLE_FILE。
- 状态 UI：S09_UNSUPPORTED_STATUS_VERSION、S09_NONCANONICAL_STATUS、S09_DUPLICATE_IDENTITY、S09_INVALID_SHA256、S09_INVALID_LOGICAL_PATH、S09_S00_AUTHORITY_CONTRACT_CHANGED、S09_EXECUTION_PROOF_NOT_BOUND。错误必须原样可定位，不因异常而留旧统计为“已完成”。

**必要 B2 安全审批：** 系统目录选择及重授、外部文件冲突双侧预览、恢复 ZIP preflight + 用户明确确认、只追加 staging、恢复后索引重建与完成回执、回退时比较现存外部文件；未获得真实执行许可一律禁用。

### 6.4 验证、数据完整性和风险

- GitHub 真正执行：本轮从原 PR #99 HEAD 接续，写入 S09-only 功能源码及测试源码；远端回读 11 个独立 Dart/测试文件并检查括号/字符串平衡、状态字段、严格边界、异步守卫、ownership 和无 Writer。当前测试条目为 53；**数量是测试源码个数，不是运行通过数**。
- 已执行静态断言：先前 33/33 匹配，后续随 S00 新接口再次扩展并审查；没有 Dart parser/analyzer 的实际 exit code，不能标记 analyze PASS。PR 本轮最终 HEAD SHA 以 PR 更新后的 GitHub 值为准。
- **NOT RUN：** dart format、dart analyze、flutter analyze/test、Kotlin/JUnit、Gradle/Room、Android SDK/APK、不同 SAF Provider/断网撤权、ZIP 真数据、S01–S08 migration、G5 及同签名升级。环境无 Flutter/Dart SDK，按用户决定集中测试时再运行。
- **数据安全：** 无旧数据库/用户文件更改、无迁移历史清除、无外部文件覆盖、无凭据导出、无新业务 ID 或目录写入，文件权威仍由各领域原有源决定。S00 ledger/SAF staged 回执和 S03 manifest 均不可自证已完全迁移。
- **尚存问题：** B1 的领域 snapshot Port 未统一，各领域真实关联闭包尚未可接；状态快照不能独立证明 G3/G4；S00 Kotlin Port 并未通过 Flutter Bridge 暴露完整只读 API；S03 ZIP 没有真实恢复完成回执；设备/provider 语义未运行。状态 JSON v1 有严格上限，规模扩大应使用有边界分页/聚合，而非删校验或随意扩大默认上限。
- **下轮第一步：** 再核对 S00 #92 最新 Kotlin Port、S01/S03 分支及 B10 集成计划；由 S00/B10 串行提供只读 MethodChannel 真实回执后，在 S09 自有 adapter 上写相容的调用层与模块聚合测试（如 S00 继续变更则先确定 wireVersion），之后再接 Settings 状态刷新。危险操作保持禁用，集中测试前不升为 G4/G5。

| Gate | 最新 S09 定级 |
| --- | --- |
| G0 | SOURCE_ONLY：已复核代码、历史源 ID/关系契约与最新分支 |
| G1 | SOURCE_ONLY：状态 codec、S00/legacy 只读转换、测试源码已提交；未运行 |
| G2 | BLOCKED：S09 不负责 SAF staging，依赖 S00/domain 源码和实机验证 |
| G3 | BLOCKED：没有全量业务 Authority 切换与旧 writer freeze |
| G4 | SOURCE_ONLY：UI 页面和 DTO 存在，但尚无 B10 设置入口与真实总状态 Port |
| G5 | NOT RUN：保留 Draft，统一运行验收之后再定级 |


---

## 7. B2 冲突恢复、孤儿证据与超过 256 代归档 UI 接线（2026-10-28）

**状态：SOURCE-WIRED-CANDIDATE，不是 G4/G5 验收通过，也不是 G3 文件权威。**

### 7.1 去重后唯一 S00 事实来源

本轮重新核对 main（ad958d2057d249be4ba738ac8f72ac4609b65bfb）、AGENTS.md、Batch B #95、S00 #92、S01 #93、S03 #103 及 S09 #99。S00 #92 的 docs/storage/S00_WORKSPACE_PORT_V1.md 和 WorkspaceStorageContractV1.kt 已源代码级冻结 v1（protocolVersion=1，protocolFormat=omniflow.workspace-port.v1）。S00 原位保留 epoch 1 的前 256 代，后续在 epochs/e000002 等目录通过不可变 anchor 连接前一 epoch 的完整 SHA。最多 512 epoch，每段 256 代，**共 131072 代**；不足一整段或缺锚点不能偷偷跳过，超过容量拒绝而不删旧历史。系统无通用跨 Provider CAS，源代码冻结不等于设备验收。

本轮先建立过独立 S00 #107 临时 64-window 候选，随后发现 #92 已有更完整、不同格式的同范围实现。**#107 已关闭且未合入**，其代码不能进入正式集成；所有 S09 适配均已从临时 #107 方法迁回 #92 真正的 frozen v1。未强制修改 main、S00 #92、S01 #93、S03 #103。

### 7.2 S09 实际提交文件

| S09 owned 文件 | 新增行为 |
| --- | --- |
| lib/src/storage/storage_manager_recovery_port.dart | 使用原 DocumentsWorkspaceClient，严格解析 S00 workspaceGrantStatus、workspaceInspectRecovery、workspaceListArchive、workspacePreserveEvidence、workspaceRestoreStable、workspacePrepareNextEpoch、workspaceDismissPending 真实回执。v1 envelope、Authority=false、ProviderCas=false、哈希、旧/新状态、epoch 和游标都需验证；无第二套 SAF writer/MethodChannel。 |
| lib/src/storage/storage_manager_recovery_page.dart | 明示二级页面：来源/冲突 SHA 预览、孤儿证据清单（32 条封顶并提示截断）、历史 epoch 汇总（20 条/页）、用户确认的独立证据副本、只对不存在的稳定文件从已校验链 create-only 恢复、无删除的下一归档 epoch 准备、stage/evidence 过期 pending hint 清理。任何操作先读回最新状态并弹窗确认；取消无写入，失败清除旧可操作结果。 |
| lib/src/storage/storage_manager_page.dart | 只有 B10 注入 RecoveryTarget/RecoveryPort 才开放显式二级页，普通 ZIP、批量回退与其他危险按钮仍禁用。原生 Router/Home 首帧没有 SAF 扫描。 |
| lib/src/storage/storage_manager_models.dart、storage_manager_codec.dart、storage_manager_s00_adapter.dart | 补齐 headEpoch、globalGeneration、epochCount、archivedEpochCount、orphanFileCount、historyArchivedInPlace，严格区分单 epoch 的本地 generation 1..256 与全局 generation 1..131072，untracked stable 视为冲突而非已迁移。 |
| test/storage_manager_recovery_port_test.dart、test/storage_manager_recovery_page_test.dart | 新增 15 个端口与 6 个 Widget 待执行测试源码。涵盖 v1 兼容、257/512 epoch、131072 代、异常/重名、路径和 SHA、过期游标、用户取消、授权失效、假成功、无覆盖恢复、仅 stage/evidence 可清理、页面销毁后迟到回执。累计 S09 约 74 个待运行测试案例（前轮 53 + 本轮 21）。 |

### 7.3 冻结的 B2 方法、输入及安全回执

唯一传输通道 dev.omniflow/documents.v1。每项业务由 owner 提供 **module, nativeId, logicalPath, sourceRevision, sourceHash, formatVersion** 六个 Target 字段；不使用 Room rowId/SAF documentId、当前时间或 UI 分页生成跨设备身份。

- workspaceInspectRecovery(Target)：每记录状态、lastErrorCode、stableObservedSha256、最多32个 anomalies/candidates（epoch、name、observedSha256、expectedSha256、state、preservationAllowed）、candidateCount、truncated、pendingProofs、actions。预览截断≠其余已处理。
- workspaceListArchive(Target,cursor?,limit<=20)：items 中的 epoch/committedVersions/headSha256/archived/stagedFiles/orphanFiles，含 snapshotDigest、nextCursor、totalSegments、totalCommittedVersions、noDelete=true。
- workspacePreserveEvidence(Target,kind=stable|entity_artifact,epoch?,sourceName?,expectedObservedSha256,confirmed=true)：S00 在读回源 SHA 后保全至 recovery/preserved-<sha>.blob；成功只显示 evidence_preserved、copySha256、deletedSources=0、resolvedConflict=false，不能写业务恢复成功。
- workspaceRestoreStable(Target,expectedHeadSha256,confirmed=true)：仅在稳定文件原先不存在且所有旧 head/stage 回读符合 SHA 时 create-only；已存在（包含部分文件）拒绝覆盖。回执 stable_restored_observation、originalHistoryRetained=true、deletedSources=0。
- workspacePrepareNextEpoch(Target,expectedHeadSha256,confirmed=true)：要求上一 epoch 满256，确认后只追加链接父 SHA 的新 anchor；回执 archive_prepared、archivedFilesRemoved=0。
- workspaceDismissPending(Target,kind=stage|evidence,expectedPendingSha256,confirmed=true)：仅清除私有待办提示，droppedUserFiles=0、originalArtifactsRetained=true、stillRequiresManualReview=true；不可 dismiss commit/archive/restore 意图。
- workspaceReadHistoricalVersion 已由 S00 提供逐版本字节回读，S09 本轮只显示 epoch 元信息；具体历史正文比对/领域导入仍待 S01/S02 codecs。
- 所有 S00 工作区成功回执附 protocolVersion=1、protocolFormat=omniflow.workspace-port.v1、authorityActivated=false、providerCasGuaranteed=false；错误 detail 包括 errorGroup、retryAutomatically=false、preserveOriginalFiles=true。权限、冲突、损坏、部分写入和未知错误均 fail closed，禁止自动补写或重试。

### 7.4 各模块实际依赖与 G0–G5

S01–S08 各领域必须产出稳定原业务身份/来源 owner+sourceKey/revision/hash、关系附件闭包、完整一致性 source watermark 及 migrated/staged/verified/activated/partial 计数；S09 单记录观测不能推断全库完成。S03 #103 的 ZIP manifest complete 只是未受信任的声明，需要实际 verified 领域快照和恢复证据。B10 独占共享 Settings 接线、选定真实 Target、状态刷新以及 S00 #92 与 S01 #93 重叠 Android 源码的三方合并。

- G0：SOURCE_ONLY（最新代码、分支与契约已核对）。
- G1：SOURCE_ONLY（S09 adapter、严格回执和测试源码已提交）。
- G2：S00 的文件暂存/归档源码候选，设备和 Provider 真实性 NOT RUN。
- G3：BLOCKED，旧业务持久层尚未统一冻结或切换 Authority。
- G4：SOURCE-WIRED-CANDIDATE；独立二级 UI 与 S00 v1 数据/操作适配写好，但未由 B10 进入正式 Settings，也无运行验证。
- G5：NOT RUN：Dart format/analyze、Flutter widget/unit test、Kotlin/JUnit、Gradle、APK、旧 Room 数据升级、Android 真机/多 SAF Provider/断电/撤权/外部编辑并发均尚未执行。

旧数据库、旧历史、现有用户文件、签名媒体链接/凭据均未被修改或导出。SAF 无跨进程原子 CAS，设备竞态仍需 G5；证据副本写中断可能留下半文件，禁止自动删；超过32异常必须保留人工排查路径。下一步首先由 B10 串行集成 S00 v1 + S09 #99 + S01 #93，确保一个真实 domain 提供准确 Target 和状态回执，再按既定安排集中运行实际构建/设备验收。若 S00 v1 的语义改变，必须另起显式协议版本，不能悄悄破坏消费者。
