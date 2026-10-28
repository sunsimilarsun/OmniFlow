# OmniFlow · S00 WorkspaceFilePort v1 接线冻结候选

日期：2026-10-28。状态：**API/WIRE FREEZE CANDIDATE · SOURCE_ONLY**。这是源码中已建立的方法名、参数形状和失败语义的冻结提案，**不是** Provider 原子事务认证、不是运行测试通过、更不代表业务文件已经成为唯一权威。依赖分支 S00 PR #92 HEAD 256a61feb27a12c46034a3d8dad30d9c5b767574；本交付独立分支 feature/s00-recovery-archive-freeze-20261028-v2，不修改原 PR #92/#93、PR #95、main 或其他模块所有者文件。

## 1. 唯一写入器和数据身份

唯一 native 存储入口：`native/android/content/WorkspaceFileLedger.kt` 的 `WorkspaceFilePort`，由 **现有** `DocumentsWorkspace` 实现。Flutter MethodChannel 名 `dev.omniflow/documents.v1`，由既有 `DocumentsWorkspaceBridge` 单线程按需 SAF worker 服务。Flutter 唯一轻客户端 `lib/src/content/workspace_file_port_v1.dart`。调用方不得自行重建 SAF writer、数据库、版本头或 Home/Router 首帧扫描。

每个方法的 Target 参数完全一致：

| 字段 | 类型/约束 |
| --- | --- |
| module | 已存在的 WorkspaceFileLedger.moduleIds 白名单：b05/notes/articles/excerpts/todo/calendar/rss/browser/router/info/ai/home/media/backup/config |
| nativeId | 原业务稳定 ID；1–160 字符、有效 Unicode、无控制字符。不能用 Room local_id、SAF documentId、AppWidgetId 替代 |
| logicalPath | 2–4 段 SAF 授权根相对路径；模块可访问根目录由 WorkspaceFileLedger 限制，子段安全 ASCII 1–100 字符；Notes 必须 .md |
| sourceRevision | 正 Long，必须来自领域一致性源快照，不是时间戳/UI 编辑次数 |
| sourceHash | 完整64位小写 hex 的业务快照内容指纹 |
| formatVersion | 1–48 字符领域格式标识，必须与对应领域已提交 codec 完全一致 |

`sourceHash` 与 payload 的 `contentSha256` 是两个不同字段；本 Port 单候选原始字节 <=6MiB。跨领域关系/来源身份由领域 owner 保留、校验，S00 只保证上述封装的安全性。API Key/Cookie/用户系统动作批准、Widget 本机 ID、Media3 DownloadIndex、签名媒体 URL 严禁进入开放文件。

## 2. 已建立的 v1 Native/MethodChannel/Dart 操作

| Native MethodChannel | Dart 入口 | 参数（除 Target 外） | 结果及严格语义 |
| --- | --- | --- | --- |
| workspaceGrantStatus | grantStatus | 无 | persistable grant、Provider create flags、workspaceId、read_only/unsupported；providerCasGuaranteed=false |
| workspaceListSnapshot | listSnapshot | Target | bounded stable/head/stage、头哈希、segment/globalGeneration、pending 和冲突观测；非 authority |
| workspaceReconcile | reconcile | Target | 权限撤销、缺失、损坏、部分/冲突结构化状态；不清用户记录 |
| workspaceReadVerified | readVerified | Target | 当前 stable 与 staged 同字节、完整 hash 一致方可返回 content；authorityState=staged |
| workspaceStageImmutable | stageImmutable | Target+`content:ByteArray` | 写新的不可变意向 blob，完整读回比对、pending，幂等但不抢占 stable |
| workspaceCommitObservedHead | commitObservedHead | Target+contentSha256+expectedParentSha256?+confirmed | 明确用户确认。首次可创建缺失的 stable 文件；后续只在外部编辑器**已将 stable 改成 exact staged bytes**时观察并追加 head，**不**覆盖已有 stable |
| workspaceOrphanInventory | orphanInventory | Target+offset:Int（0 开始） | 当前活动段 24 名称/页，linked / requires_inspection、nextOffset、totalStageCount。未扫描全部用户目录 |
| workspaceInspectOrphan | inspectOrphan | Target+stageName | 实际读取一份 stage 全 hash；回传 expected/observed/head/stable 和可用的受控动作 |
| workspaceReviewOrphan | reviewOrphan | Target+stageName+expectedSha256+expectedHeadSha256?+expectedStableSha256?+decision+confirmed | decision 仅 retry_stage 或 preserve_evidence。重读当前文件/头防陈旧操作；前者恢复 stage pending，后者创建 raw `orphan-copy-<FULLSHA>.blob` 与 `review-<SHA20>.json`；均不删除旧文件 |
| workspaceResumePendingHead | resumePendingHead | Target+expectedContentSha256+expectedParentSha256?+confirmed | 严格匹配已持久 pending，复查 stable/stage/head 后续接；不得自动执行 |
| workspaceArchiveInventory | archiveInventory | Target | sealedSegments、lastArchivedGeneration、nextSegment、archivePendingRecovery |
| workspaceSealHistorySegment | sealHistorySegment | Target+expectedHeadSha256+confirmed | 当前段恰好256条 head；逐条校验每个 marker/blob/来源，并审阅额外 orphan 和 stable tip；追加 seal；不迁移删除 |
| workspaceVerifyArchivedSegment | verifyArchivedSegment | Target+segment:Long | 显式重新读取该 archived 段256条 head 与其 stage 原始字节，重算 seal；不做修复写入 |

所有 mutation 需要用户当次确认，旧确认不可重放；写失败绝不返回虚构成功。受保护原生入口、共享导航和构建脚本由 B10 串行连接。

标准观测回执保留字段：
`module, nativeId, sourceRevision, sourceHash, destinationLogicalPath, destinationHash, fileFormatVersion, authorityState, checkedAt, lastErrorCode, headSha256, generation, sourceRevisionChecked=false, authorityActivated=false, providerCasGuaranteed=false`。
新分段字段：`archiveSegment, headSegment, sealedSegments, globalGeneration, lastSealSha256`；注意 `generation` 是**段内 1–256**，全局代数为 `(headSegment-1)×256+generation`。归档操作返回 archived_segment / archived_bytes_verified，但**不是** file_primary。

## 3. 可操作的冲突恢复

- staged 无 head：orphanInventory → inspectOrphan → 用户确认 retry_stage；成功只是 staged，不代表自动提交用户可见 stable。
- 无名/损坏文件：检查时只读；如实际 digest 有效可 preserve_evidence，额外保存原始字节的 hash 名副本与 canonical 审阅收据；原 stage 不改、不删除。
- 外部编辑/同代 fork：workspaceReconcile 回冲突；不取“最后修改时间”，不无条件合并、不删除任意分叉。可保留冲突副本、用户草稿，等人工选择后创建**新**合法 sourceRevision。
- pending head：用户核对 expected parent/content 两个 SHA → resumePendingHead → 对 S00 保留 intent 进行幂等重放与读取校验；错版本/错字节拒绝。
- 权限失效/tree 切换：用户重新授予**同一**选择目录后才检查；不能将另一个 Documents 根自动认领为旧库。
- pending archive：用户重入 sealHistorySegment；与已写入的 immutable seal 相同则可报 already_archived/archive_pending_recovered，但必须重新检查 stable 当前内容。
- 发生半写副本/标记：旧双方都保留，显示对应 pending/conflict，**不允许重新截断半写标记**。此情况仍需显式人工修复策略，不得报告恢复已完成。

冲突/孤儿字节保存的风险：SAF 不保证 O_EXCL/fsync/rename CAS，追加副本仍有创建竞争或被外部修改的可能；每次操作都会进行读回 SHA 校验，`providerCasGuaranteed=false` 不变。

## 4. 256+ 版本：无损、非破坏的分段式历史

当前 WorkspaceFileLedger v1 是每个实体一段最多256条 head/data。旧实体的第 1–256 代留在原 `.omniflow/Records/<module>/<idHash[0..2]>/<idHash>/`，不删旧版本、也不重排旧 marker。段1完整验证后，新建 `History/b00000000/seal-s00000001-<SHA20>.json`。之后第257代进入 `History/b00000000/p00000002/`，从段内 g1 计数，段2到512代满后再 seal-s00000002。每128段换一个 batch 目录 (`b00000001` 等)，避免目录内无限累积。旧 user-facing stable 路径始终不变。

seal canonical 数据包含 owner/module/nativeId/logicalPath、segment、previousSealSha、previousHeadSha、全部256个 head SHA 的摘要和尾 head 原 canonical 字节。seal 链在私有 Prefs 丢失后仍可从授权 SAF 文件独立恢复，段间第一 sourceRevision 必须大于上段尾 sourceRevision。需要时 verifyArchivedSegment 逐字节核实完整一段。封存是**逻辑归档/追加检查点，不是删除/移动/压缩**。现有另一条 `OpenNoteCommitChain.kt`（S01 旧候选链）仍有独立256代限制，此 PR 不自动改写旧格式；S01/B10 必须做格式对应和显式迁移评估。

异常：HISTORY_LIMIT 表示当前段已满但未封存；ARCHIVE_SEGMENT_INCOMPLETE、ARCHIVE_UNREVIEWED_ORPHAN、ARCHIVE_MISSING_STAGE、ARCHIVE_SEAL_CONFLICT、ARCHIVE_CHAIN_CONFLICT、UNSEALED_ARCHIVE_PAGE 都是阻断状态，不通过删除历史来处理。文件页与 seal 链依然有 SAF 每目录2000项等安全上限，超限 fail-closed；不会自动丢失旧版本。

## 5. S01–S09 和 B10 的模块接线责任

| Owner | module → 根 | 必须交给 Port 的源信息/失败传播 |
| --- | --- | --- |
| S01 Notes | b05/notes → Notes | B05 UUID、原内容/标签/归档、owner+sourceKey、relation graph、合法 note.v2 或域版本；旧 Room writer 仍权威 |
| S02 Articles/Excerpts | b05/articles/excerpts → Articles/Excerpts | 真实 WEB/RSS/AI_SUMMARY 类型、原 excerpt anchor、所有来源与关系（**没有 ARTICLE ContentKind**） |
| S03 Backup | backup → Backups | 每模块完整/partial、关系闭包、完整 manifest、仅 verified receipts；不可把 staged/sealed 当完整备份 |
| S04 Todo/Calendar | todo/calendar → Tasks/Calendar | 原 UUID、子任务、repeat/dueZone/reminder 状态完整 JSON；ICS 是可能丢信息的互操作投影 |
| S05-R Router | router/config → Config | Router 指定 App、独立 URL、唯一 shared source-label 偏好；失败只报错不偷偷浏览器兜底 |
| S05-I RSS/Info | rss/info → RSS/Config | OPML、folder/read/keywords、sourceId/cardId、token 清洗/即时失效；不可导出认证凭据 |
| S06 Browser | browser → Browser | bookmarks.html、userscripts、规则 codec；恢复脚本默认禁用，不做第二套引擎 |
| S07 AI | ai → AI | 会话/草稿/workflow ID、source ref 清理、绝不导出 API keys/动作批准 |
| S08H Home | home/config → Config | Config/home-layout.json、页面 ID、Card source ID、Widget logical placeholder；不导出 AppWidgetId 或首帧启动 SAF |
| S08M Media | media → Media | playlist 和保存媒体稳定 ID；不备份 Media3 DownloadIndex/cache/signed URL |
| S09 Storage Manager | 只读消费者 | 显示 orphan/conflict/partial/grant/verify/seal 回执及明确用户确认，不复制 SAF writer |
| B10 | 唯一共享接线 owner | 按依赖串行合并分支，修改 MainActivity/RouterEntryActivity/HomeUi/Notes UI 与 Host 同步构建文件；编译验收前注册新增 S00 Kotlin 源 |

**冻结范围仅通用 API/Target/Wire/Receipt/目录 owner/失败约束。** 各域 `formatVersion` 的具体值由已有领域 codec 声明，本契约不凭猜测捏造/替换别人的格式。新字段属于向后兼容扩展；破坏性修改须 `v2` 并附源码/迁移测试。

## 6. 当前 G0–G5 门禁和例外

| Gate | 状态 |
| --- | --- |
| G0 源码/权限/领域归属核对 | SOURCE_ONLY |
| G1 Recovery/Archive/Port codec 与正反测试源码 | SOURCE_ONLY，未执行运行测试 |
| G2 SAF staging/审阅/封存写入候选 | SOURCE_ONLY，真实 Provider/断电未验 |
| G3 文件权威 cutover | **BLOCKED**，跨进程 CAS、全部业务源一致性快照、旧 writer freeze、索引/关系闭包、设备回滚测试缺失 |
| G4 S09/B10 UI 真实接线 | BLOCKED（仅 Port+Flutter caller） |
| G5 Flutter、Kotlin/JUnit、Gradle/Room、APK、真机 SAF、Widget/进程死亡/跨设备 | **NOT RUN**，按用户既定集中验收安排 |

旧 Room、SQLite、Home 私有布局、用户 stable files、旧 commit/history、未完成草稿完全保留。`docs/batch_b/STORAGE_CONTRACT.md` 位于独立 PR #95，仍写 PRE-FREEZE；B10 需要合流后把此代码级 v1 契约同步到总控文档，S00 本分支不能强制修改别人的 PR。用户应把本文件理解为“已提交代码对应的可审阅冻结候选”，而非 Provider 能力已冻结或真实模块已经接线完成。
