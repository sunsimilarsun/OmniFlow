# S00 ↔ S01–S09 / B10 接线契约 v1

**契约标识：s00.workspace-file-port.v1**

**冻结范围：已实现候选文件、观察型 head、跨 256 代历史分段、非破坏性冲突/孤儿证据保全 API 的名称、参数、业务身份和错误语义。** 此冻结不是文件主存储切换认证，更不是任意 SAF Provider 原子 CAS 保证。

负责人：S00 唯一持有 SAF 文件 I/O；S01–S08 自行维护 codec 与业务关系闭包；S03 负责备份恢复；S09 只消费读取和用户确认动作；B10 独占 Router/Home/Notes/Host 等共享接线和构建。禁止第二套 SAF writer 或复制 Room 等主业务库。

## 1. 实际接口与参数

Android 原生定义：native/android/content/WorkspaceFileLedger.kt 的 WorkspaceFilePort，由 DocumentsWorkspace 实现，MethodChannel dev.omniflow/documents.v1 按需在 Documents worker 中执行。Flutter 客户端定义：lib/src/content/documents_workspace_client.dart 的 WorkspaceFileTarget。

Target 必填字段：
- module：b05/notes/articles/excerpts/todo/calendar/rss/browser/router/info/ai/home/media/backup/config 之一（实际以源码白名单为准）。
- nativeId：模块固有的稳定业务键（不允许 Room 自增行 ID 或 SAF documentId 代替跨设备业务身份）。
- logicalPath：白名单内授权根目录相对路径，不能上溯/跨模块/绝对路径；Notes 必须为 .md。
- sourceRevision：严格正整数；sourceHash：完整小写 64 位来源一致性 SHA-256；formatVersion：模块 codec 的版本。
- contentSha256：单次 stage 的完整原始文件字节 SHA-256，**与 sourceHash 不同**。原 B05 UUID、owner+sourceKey、关系和删除状态由模块自行保真。

| 方法 | 特定参数 | 语义与最低保证 |
| --- | --- | --- |
| workspaceGrantStatus | 无 | 只读授权与目录可用性；不得当文件权威 |
| workspaceListSnapshot / workspaceReconcile | Target | 单实体只读 head/stage/稳定文件对照和归类；不自行修复 |
| workspaceReadVerified | Target | 验证当前稳定文件、head、stage、pending，回传真实文件字节；仅 observed/staged |
| workspaceStageImmutable | Target, content: ByteArray | durable pending 后新建按内容 hash 定名不可变 blob，读回校验 |
| workspaceCommitObservedHead | Target, contentSha256, expectedParentSha256?, confirmed=true | 校验来源标识/期望 parent/stage/用户可编辑稳定文件字节；追加观察型 head；不得修改已有 stable 文件 |
| workspaceInspectRecovery | Target | 发现 orphan stage、检查 pending、分段封存和错误；只读 |
| workspacePreserveEvidence | Target, sourceKind, sourceName, expectedObservedSha256, expectedHeadSha256?, confirmed=true | sourceKind 只能 stable 或 orphan_stage；比对完整 SHA，写不可变原字节 + JSON sidecar，校验后重读原件，原件不删不改 |
| workspaceAcknowledgePending | Target, expectedHeadSha256, confirmed=true | 只在 head/stable/stage 与待清理意图完全相符时移除匹配私有意图，绝不自动采纳内容 |
| workspaceSealHistory | Target, expectedHeadSha256, confirmed=true | 核对该段完整 256 个 marker + stage 内容，创建仅追加封存收据；允许跨代继续写入 |

所有会修改用户授权目录的方法必须明确用户确认且重读当前授权；文件名重试只能验证原有同名同字节副本，不可覆写有差异的文件。

## 2. 版本与历史布局（非破坏性 >256）

单实体存储目录：.omniflow/Records/<module>/<业务身份 SHA 前两位>/<业务身份 SHA 全64位>。
- 第一段仍位于此目录，原始 generation 1–256 的 data-r<revision>-<FULLSHA>.blob、head-g<generation>-<SHA前20>.json 原位保留，不更名、不搬走。
- 满 256 代且每个 staged blob 校验正确后，显式 workspaceSealHistory 追加 seal-s1-g256-<SHA前20>.json，保存目标身份 hash、generation 区间、该段首尾完整 head SHA、前序 seal SHA、整个 marker 链 SHA。
- 新历史在 History/g-<8位组号>/s-<10位段号>/ 分段，每组128段，每段最多256个 marker；generation 257 的 parentCommitSha256 仍精确指向 generation 256 的完整 head SHA。后续段 seal 还通过 previousSealSha256 链接前段 seal。
- 单段至多 1024 个 stage（包括未提交孤儿），扫描至多1024段；这是明确资源限额不是自动删除旧数据。超过限额保留旧文件并报错，规划更大存储需升级该限制和性能测试。
- 显式冲突保全在实体目录 Recovery/ 下新增 bytes-*.blob 和 evidence-*.json。内容是来源原始 bytes、完整 SHA、观察 head、原文件名、sourceKind；绝不是可自动执行的恢复指令。隐私数据位于用户授权目录，需选择导出范围。

## 3. 返回字段与状态（冻结）

Target receipt 固定字段：
portVersion=s00.workspace-file-port.v1、module、nativeId、sourceRevision、sourceHash、destinationLogicalPath、destinationHash、fileFormatVersion、authorityState、checkedAt、lastErrorCode、headSha256、generation、sourceRevisionChecked=false、authorityActivated=false、providerCasGuaranteed=false。

附加只读字段：
state、stableFilePresent、stableObservedSha256、pendingRecovery、orphanStageCount、orphanDetails(最多32)、orphanDetailsTruncated、headCount、stageCount、archivedSegmentCount、historySegmentCount、archiveRequired、nextGeneration、fileObservationMatchesHead、evidenceName、bytesName、manualReviewRequired。

authorityState=staged/legacy_authority/conflict/partial/permission_lost/missing；接口绝不返回 file_primary。state=observed_head/archive_sealed/evidence_preserved/pending_reconciled 也不是激活权威。读取前要重新检查所有必要哈希与 Provider 授权。原 Room、SQLite 与私有 prefs 中未切换的数据保持原权威；旧文件不得因成功封存而删除。

必须前传且对用户显示错误原因：
- PERMISSION_REVOKED、READ_ONLY、UNCONFIGURED、WORKSPACE_MISSING/RENAMED：需要重新授权，不清数据。
- INVALID_TARGET、UNSAFE_NAME、FILE_CONFLICT、UNTRACKED_STABLE_FILE、STABLE_CHANGED_CONFLICT：不同内容、路径异常不得覆盖或猜测。
- HEAD_CHAIN_CONFLICT、STALE_HEAD、HEAD_REVISION_CONFLICT、ARCHIVE_CHAIN_CONFLICT、ARCHIVE_UNSEALED_GAP、ARCHIVE_SEAL_CONFLICT、ARCHIVE_SCAN_LIMIT：链条断裂/冲突，无按 mtime 选最新。
- STAGE_MISSING、STAGE_CHANGED、STAGE_REVISION_CONFLICT、ARCHIVE_SEGMENT_OVERFLOW、ARCHIVE_REQUIRED、ARCHIVE_NOT_READY：阻止不完整提交，保留全部候选。
- PENDING_RECOVERY、HEAD_PENDING_CONFLICT、ARCHIVE_PENDING_CONFLICT、PENDING_NOT_VERIFIED、PENDING_INTENT_CONFLICT、RECOVERY_PENDING_CONFLICT：先复核再人工确认。
- STALE_OBSERVATION、SOURCE_CHANGED_DURING_COPY、IMMUTABLE_READBACK_CONFLICT：复制期间原件或新写入异常，保留双方及 pending。

跨进程并发/云端 Provider 原子 CAS 不能由 flags、Java synchronized、SharedPreferences 证明：因此 receipt.providerCasGuaranteed=false；不可借此启动 file-primary。

## 4. 各模块 B2 消费契约

| 模块 | 模块必须核对的数据、关系与恢复前置 | 禁止 |
| --- | --- | --- |
| S01 Notes | 原 B05 UUID/revision/body hash、标签顺序、归档/删除、来源 owner+sourceKey、入/出引用闭包 | 不把独立新笔记或旧 Room 候选当全部旧数据已迁移 |
| S02 Articles/Excerpts | 真实 WEB/RSS/AI_SUMMARY、摘录锚点与来源 identity，删除撤回同步 | 不发明 ARTICLE 类型，不丢原文 |
| S03 Backup/Restore | 原业务一致快照、全模块 complete/partial、digest、撤回墓碑、干跑预检 | 不导出 API Key、Cookie、动作审批、签名 URL、缓存 |
| S04 Todo/Calendar | 原 TodoStore 稳定 ID、父子、重复、时区、提醒重建 receipt | 不能凭 JSON/ICS 假定闹钟已恢复 |
| S05-R Router | 指定来源/目标应用/URL 分离、入口低成本投影 | 指定 App 失败不能自动切换应用/浏览器；冷启动不扫 SAF |
| S05-I RSS/Info | OPML、文件夹、已读、关键词、轻量摘要；凭据只本地 | 不导出 token，网络缓存不当权威 |
| S06 Browser | 书签、过滤、脚本 sourceId；恢复脚本默认禁用 | 不自动执行油猴脚本 |
| S07 AI/Workflows | 原 requestId、sourceRef 撤回、会话/草稿、仅指针 checkpoint | 不能恢复旧授权/自动重新发送 |
| S08-H Home | 布局 + 限量只读摘要，Widget 绑定只本地 | 不导出 WidgetID/启动时扫描 Documents |
| S08-M Media | 保存元数据/播放列表和独立下载只读任务投影 | 不导出 Media3 DownloadIndex/cache/签名链接 |
| S09 Storage Manager | 只读真实收据+用户确认恢复面板，显示冲突双方 | 禁止模拟迁移成功或自建 SAF writer |
| B10 | 唯一集成 MainActivity、Router、Notes、Home、Host/CI 脚本和数据投影 | 禁止以 B1 DTO 完成视为 G3/G5 已通过 |

严格流程：模块事务一致快照与身份 → S00 stage → 用户明确选择如何编辑可见 stable 文件 → 期望 parent+内容 hash 观察头发布 → S00 readVerified → 模块重新验证来源关系/可重建索引 → 冻结旧 writer → 重启再验证 → 另行定义真正权威激活协议。**本 v1 接口故意不提供 activate/delete**，避免其他模块提前切换。

## 5. 冻结与未冻结边界

冻结：方法名、入参与 target 字段、回执字段和 authority 语义、错误分类、单模块 ownership、不可变分段格式（新增可选字段须保持兼容）。未来需要不兼容格式时必须增加 portVersion，而不是静默改变 v1。

没有冻结为“产品可用”：SAF Provider 跨进程 CAS/锁、稳定 Markdown 外部编辑的双向合并及原子提交、Room 全量切换、跨模块事务、备份物理清理、文件主权激活/回退、Android 真机验证和压力性能。它们须后续独立完成 G3/G5，不能因本文件写入就标 PASS。

来源：feature/s00-history-recovery-20261028 从 S00 #92 HEAD 256a61feb27a12c46034a3d8dad30d9c5b767574 独立继续；不得改写 PR #92/#93。所有 Kotlin/Dart 测试源代码尚需按批次 B 的集中测试约定执行，未执行记 NOT RUN。
