# OmniFlow · S00 Workspace Recovery Port v1 / Batch B wiring contract

**接口版本：v1 (scope frozen in this Draft PR) · 数据权威：NOT ACTIVATED · 测试验收：NOT RUN**  
Owner：S00 Storage Core；S09 只读 / 人工确认消费者；S03 Backup/Restore 与 S01–S08 为领域所有者；B10 串行集成 Settings、Host 与跨模块导航。  
实现分支：feature/s00-segmented-history-recovery-20261028（stacked on S00 #92；主线 main 未变更）。

本文件是 **v1 观测 + 证据保全 + 分段归档的不可随意更名接口约定**。它不声称所有领域已经实施该协议，不冻结未完成的 G3 文件权威切换，不认可没有设备证据的 SAF 原子性。接口 breaking change 要使用 v2 握手，不能默默改变 v1 字段语义。

## 1. 运行时握手与唯一执行主体

使用现存按需初始化的 Flutter MethodChannel：dev.omniflow/documents.v1。由 DocumentsWorkspaceBridge 在专用 SAF worker 执行。非用户发起的 Router/Home 首帧不能调用。

workspacePortContract() 固定返回：
- contractId = omniflow.workspace-recovery-port
- contractVersion = 1
- authorityProtocol = observed_head_only
- mutatingRecovery = append_verified_copy_only
- providerCasGuaranteed = false
- statusCompleteness = single_record_observation
- requiresExplicitConfirmation = true；legacyAuthorityPreserved = true
- historyWindow = 256；maxArchiveWindows = 64；orphanPageLimit = 20；historyPageLimit = 32
- recoveryModes = [orphan_stage, stable_conflict, committed_history]

客户端在任何保全按钮启用之前 **必须**核对全部字段；不认识的版本、更多权限或意外 authority 标记全部拒绝。这个功能的成功回执 state=preserved_copy、authority=none、authorityActivated=false，绝不是“业务已经恢复”。

## 2. 业务 Target 和跨模块身份（不可替换）

每个 S00 文件命令携带相同、不可根据 SAF documentId 推导的 Target：

| 参数 | 类型 / 边界 | 含义 |
| --- | --- | --- |
| module | String，S00 WorkspaceFileLedger.moduleIds 已注册项 | 领域代码；不得硬塞 S03 模块编号 |
| nativeId | String 1–160，来源的稳定业务 ID | 保留原 B05 UUID、Todo ID、Router 规则 ID、rss GUID 或领域定义身份 |
| logicalPath | 受 S00 Target.validate() 约束的相对逻辑路径 | 限各模块拥有的 Notes/Articles/... 根目录，不接受遍历或裸绝对 Documents |
| sourceRevision | Kotlin Long >0 且单调，Flutter int | 领域一致性快照修订，不能用当前时间猜 |
| sourceHash | 64 位小写十六进制 SHA-256 | 对全量关联字段和稳定来源的领域审计指纹 |
| formatVersion | S00 校验的受限格式标识 | 领域 codec 版本，保留未知格式并阻断写入 |

S01/S02 的 B05 sourceOwner+sourceKey、所有标签、入/出向关系、删除墓碑、附件和全文来源仍由领域 codec 保存。S00 Target 仅用于文件版本与冲突判断，**不替代业务原始内容或关系闭包**。S03 的 s01/s02/s04/s05r/s05i/s06/s07/s08h/s08m 编号与 S00 logical module 之间的映射由各领域 owner 明确提供；S09 不擅自自动推断。

## 3. 现有 S00 v1 基础操作（继续兼容）

- workspaceGrantStatus()：state available/read_only/unsupported、authority none、workspaceId、directoryCanCreate、logicalRoots[{name,exists}]、lazyCreation=true、providerCasGuaranteed=false。只证明已观测的 workspace，不代表所有目标文件可写或容量真实值。撤权还可能以 PERMISSION_REVOKED PlatformException 返回。
- workspaceListSnapshot(Target) / workspaceReconcile(Target)：单个目标的源修订、源 hash、候选文件 hash、headSha256、generation、observed stable hash、部分失败/冲突、pendingRecovery、truncated/sourceRevisionChecked/authorityActivated=false 等。sourceRevisionChecked=false、authorityActivated=false **不得宣传 verified 全量或 file_primary**。
- workspaceStageImmutable(Target, Uint8List)：只追加 staging，持久 intent 后写入、read-back SHA-256 校验、冲突拒绝，保留源与旧版本。
- workspaceCommitObservedHead(Target, contentSha256, expectedParentSha256?, confirmed=true)：显式条件确认，需匹配当前先前 head 和用户编辑后的稳定文件；不自动覆盖旧稳定文件，只发布观测 marker。当前仍返回 staged authority。
- workspaceReadVerified(Target)：仅当前稳定字节、候选与 marker 重新校验都匹配时返回受限文件内容；使用者自行按领域 codec 解码；**它不能替代 G3 Authority 激活**。

## 4. 分段、无损留存与历史查询

兼容旧 S00 格式 omniflow.workspace-observed-head.v1 与原首段位置：

    .omniflow/Records/<module>/<hash-prefix>/<full-id-hash>/
      head-g1-<sha20>.json ... head-g256-<sha20>.json
      data-r<source-rev>-<sha256>.blob
      Archive/
        seg-0002/       # generation 257 ... 512
        seg-0003/       # generation 513 ... 768
        ...
        seg-0064/       # generation 16129 ... 16384
      Preserved/
        preserved-<sha256>.blob

约束：单段最多256提交代，最多64段=**16384代的有界扩容**；超过16384返回 ARCHIVE_CAPACITY_LIMIT，**绝不静默清理/截断历史**。所有 marker 用原有完整 parentCommitSha256 和完整内容 SHA-256 形成一条跨段链，从第一代逐段校验；缺段、重复代、分叉、链损坏、未填满的历史段后出现新段均 fail closed。旧文件未移动、未覆盖、未删除；新提交自动进入新段。每次读取仅在用户显式进入文件工作区时发生，64 段检查的最终性能和设备 Provider 差异仍需 G5 真实测试。

workspaceHistoryPage(Target, afterGeneration=0, limit=1..32, expectedHeadSha256?) → state=history_only、authority=none、headSha256、totalGenerations、archiveWindows、items[{generation,segment,sourceRevision,sourceHash,stageName,contentSha256,parentCommitSha256,commitSha256,formatVersion}]、hasMore、nextGeneration。翻页必须携带上次 headSha256；不匹配返回 ARCHIVE_STALE_PAGE。元数据用于精确选择旧版本的保全副本，不包含正文。

**“归档”不等于删除或 ZIP 备份。** 元数据链本身不能证明旧字节未被外部应用改写；按需选取历史代次时将再次实际打开并 SHA-256 核验原始 stage bytes。

## 5. 孤儿处理与确认式恢复

workspaceInspectOrphans(Target, offset>=0, limit=1..20, expectedInventoryId?)：
- 首先从完整历史提交链重建 marker 引用集合；枚举未被任何 marker 引用的 data-r<revision>-<sha256>.blob，不以修改时间“择新”。
- 返回 state=inventory_only、authority=none、headSha256、inventoryId、totalOrphans、offset、hasMore、nextOffset、archiveWindows、items[{segment,filename,sourceRevision,declaredSha256,observedSha256,state,canPreserveCopy}]。
- state 区分 orphan_verified（仅候选字节 hash 匹配）、unknown_stage_name、corrupt_or_unreadable。后两者**不可自动处理**。跨页库存指纹不一致返回 RECOVERY_INVENTORY_CHANGED；指纹本身不证明字节，因此执行时必须重新读源和校验。
- 不删除孤儿、自动提升为已提交 head、重新赋业务 ID 或修改源数据库。

workspacePreserveEvidence(Target, kind, segment?, filename?, expectedSha256, expectedHeadSha256?, expectedInventoryId?, confirmed=true)：
- kind=orphan_stage：必须匹配新鲜清单 fingerprint + segment + 文件名 + 实际全文件 SHA；
- kind=stable_conflict：必须确认当前确实存在 S00 判定的外部文件内容冲突或未跟踪稳定文件；
- kind=committed_history：必须指向已在 SHA 链中验证的具体旧代 stageName+segment，执行时重新校验原始 bytes。
- **无任意文件路径传参**。只在该记录专属 Preserved/ 下创建由源 SHA 命名的新文件；若已存在，只允许内容 SHA 完全一致的幂等重复。写后核对副本 hash、documentId 与原始文件 hash；任一步失败保存双侧，明确报错、不宣布完成。新副本同字节保留，原文件/marker/历史全不触碰。
- 返回 state=preserved_copy、authority=none、authorityActivated=false、requiresManualReview=true、module/nativeId、sourceKind/sourceReference/sourceSha256、preservedRelativePath、copySha256、idempotent。S09 必须核对这些字段后才能显示“副本已保全”；之后仍要由领域 owner 人工审阅是否导入新修订。
- 当前没有 destructive cleanup/choose-winner/自动覆盖；恢复可操作的意义是 **可靠保全并回到人工冲突流程**，不是自动消除无法验证的二写冲突。

## 6. S01–S08 与 S03/S09/B10 接线冻结边界

以下属于**统一接线输入契约**，业务代码和最终 Authority 状态尚待各 owner 实现和联测；契约字段约定已固定，本 PR **不谎称已存在对应的各领域 API**。

各领域提交只读 ModuleMigrationAuditV1（同 S09 MigrationAudit / S03 module manifest）至少保留：moduleId、domainSchemaVersion、workspaceId、sourceSnapshotRevision/watermark、sourceCount、eligible/staged/verified/activated/skipped/conflicted/tombstoneCount、relationCount、snapshotStable、identity/relations/attachmentsClosed、legacyWriterFrozen、fileReadIndependent、indexRebuildable、partialReasons、可分页 MigrationReceipt。未知字段是 null/blocked，不是零或 true。逐实体 Receipt 保留 module/nativeId、source owner+key、完整原修订、sourceHash、目标路径/内容 hash、版本、最近检查时刻、失败码、冲突双侧和外部编辑证据。完整来源必须来自领域数据库的一致性快照，不得用 UI list/get 分页猜测。只要任一模块 partial/permissionLost/conflict，整体不能自称 complete。

- S01 Notes：保留 Room note、归档、墓碑和入/出来源；旧 writer freeze/FTS 重建另做 G3；
- S02 Articles/Excerpts：B05 WEB/RSS/AI_SUMMARY 映射、锚点/来源 owner+sourceKey 原样，不能虚构 ARTICLE 枚举；
- S04 Todo/Calendar：UUID、父子、重复、dueZone/DST、Alarm 系统调度与 tasks.json 内容分离；
- S05R Router：规则目标 App/搜索 URL 分离、打开失败不自动兜底；共享唯一 showSourceLabels；
- S05I Info/RSS：OPML/阅读状态、源更新冲突、权限/网络缓存不能代替主数据；
- S06 Browser：书签、脚本/过滤规则可移植；恢复脚本默认停用；
- S07 AI/Workflows：会话/草稿/可核验引用，禁止导出 Key、批准与动作重放；
- S08H Home：仅布局与可重建快照，不导出本机 AppWidget ID；
- S08M Media：仅 playlist/用户文件引用，不复制 Media3 下载索引/缓存或签名链接；
- S03：ZIP manifest/dry-run 的 complete 是不受信任的声明，须核对 source receipt 后才能展示真实覆盖；损坏与遗漏明确 partial/invalid；
- S09：唯一只读聚合/人工确认显示者，恢复结果必须标示 preserved_only；B10 唯一接入共享 Settings/任务入口，并控制首次打开时按需初始化。

**G0/G1 为源码契约；G2/G3/G4/G5 运行验收尚未满足。冻结 v1 API 不意味着冻结 G3 Authority Protocol。**

## 7. 错误码和兼容规则

- 授权：UNCONFIGURED、PERMISSION_REVOKED、READ_ONLY、WORKSPACE_MISSING、PROVIDER_UNAVAILABLE；
- 提交：INVALID_TARGET、PENDING_RECOVERY、STAGE_REVISION_CONFLICT、STAGE_CHANGED、HEAD_CHAIN_CONFLICT、STALE_HEAD、UNSAFE_REPLACE_UNSUPPORTED、STABLE_CHANGED_CONFLICT；
- 归档：ARCHIVE_CAPACITY_LIMIT、ARCHIVE_WINDOW_OVERFLOW、ARCHIVE_LAYOUT_CONFLICT、ARCHIVE_HEAD_CHAIN_CONFLICT、ARCHIVE_SEGMENT_NOT_COMPLETE、ARCHIVE_STALE_PAGE；
- 清点：RECOVERY_INVALID_PAGE、RECOVERY_INVENTORY_CHANGED、RECOVERY_CANDIDATE_CHANGED、RECOVERY_INVENTORY_LIMIT；
- 保全：CONFIRMATION_REQUIRED、RECOVERY_STALE_HEAD、RECOVERY_SOURCE_CHANGED、RECOVERY_COPY_UNVERIFIED、RECOVERY_NAME_COLLISION、RECOVERY_CONFLICT_NOT_CONFIRMED、RECOVERY_HISTORY_CHANGED；
- 失败不代表源或副本已经删除。复制写后失败可能留下 Preserved/ 内容，必须再次检查，不能自动删作为“回滚”。
- 同一 v1 method 不得改变 status/receipt 字段含义；新增字段要可选或通过 version 2 握手发布。未知版本或未知权限 fail closed；旧 S00 DocumentsWorkspace.status 的 exportedCount/pendingCount 不证明迁移完成。
- 物理归档切换、跨进程 SAF 竞态、云 Provider 异常、后台进程死亡、同签名覆盖安装和 B10 Flutter 集成均 **NOT RUN**；最终发布前必须执行对应测试日志和 Provider 验收。

## 8. 验收及合流顺序

1. 独立 Draft PR 与其所基于的 S00 #92 先做所有者 review；与 S01 #93 的历史 diverged DocumentsWorkspace.kt **手工三方合并**，不得无条件 ours/theirs 覆盖。
2. B10 串行合入 S00、S01–S09 对口适配及唯一 Flutter Settings 入口，保持旧库不删/旧 writer 不误冻；注册新增 Android test 到 Host sync。
3. 在完整迁移代码全部具备后，统一跑 Kotlin/JUnit、Flutter test/analyze、Gradle、APK、SAF 本地/云 Provider 和设备重启/撤权/旧文件外部编辑/257、512、513、16384 历史代测试。
4. 真正完成 G3/G4/G5 与全量实体审计之前，所有本合同观察结果都不能改写成 file_primary/complete。
