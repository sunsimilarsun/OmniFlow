# OmniFlow S00 Workspace File Port v1 — B2 接线冻结契约

状态：2026-10-28 **接口与字段冻结候选（源码已提交，编译及 Provider 实测尚未执行）**。
来源：S00 PR #92 HEAD 256a61feb27a12c46034a3d8dad30d9c5b767574；本契约位于独立的 S00 接续分支，不能直接合并进 main。S00 是唯一 SAF I/O owner，B10 是唯一共享 UI/构建集成 owner。协议冻结不等于 G3 file_primary 或 G5 真机验收。

## 1. 不变安全语义

- 只能经用户明确授权的 Documents/OmniFlow SAF tree 访问工作区；不能改用裸 Documents 文件路径。
- 所有业务身份使用原 module/nativeId，不用 Room local_id、SAF documentId 代替。
- 任何未知 Provider 能力、孤儿、外部修改、分叉、撤权、冲突，均 fail closed、保留双方。
- 不复制密钥、Cookie、认证 Header、历史动作批准、AppWidget 绑定 ID、Media3 缓存或带签名 URL。
- S00 不自动删除、截断、重命名已存在文件、不根据时间戳挑选“最新”；保留旧 Room/SQLite/Preferences 和迁移历史。
- S00 当前返回 authorityActivated=false、providerCasGuaranteed=false、sourceRevisionChecked=false、writerFrozen=false。归档封存只是可检查的历史观察，不是源数据库切换。

## 2. Target v1 输入（所有操作共享）

| 字段 | 类型 | 约束 |
| --- | --- | --- |
| module | String | b05/notes/articles/excerpts/todo/calendar/rss/browser/router/info/ai/home/media/backup/config |
| nativeId | String | 1–160 Unicode 字符、无 ISO 控制字符，原业务身份保持不变 |
| logicalPath | String | 对应模块允许的 Notes/Articles/Excerpts/Tasks/Calendar/RSS/Browser/Config/AI/Media/Backups 子树；2–4 段安全路径；Notes 需要 .md |
| sourceRevision | positive Long | 每一条已确认历史的单调递增来源修订号 |
| sourceHash | lowercase SHA-256 | 64 位完整哈希，用于校验业务源快照 |
| formatVersion | String | 1–48 字符，仅 ASCII 字母、数字、点、下划线、横线 |

特殊注意：S06 B1 采用字符串型源 revision，而 S00 v1 严格采用正 int64 且要求每次真实提交向前递增。B10/S06 必须设计独立、可恢复、可审计的版本映射；不得用截断 hash 或时间戳伪造单调 sourceRevision。在没有真实原子源快照时只可预检，不能激活迁移。

内部历史：.omniflow/Records/<module>/<idHash前2字符>/<完整idHash>，idHash = SHA256(module + ":" + nativeId)。内部工作区不是系统私密空间。

## 3. 固定调用及回执

| MethodChannel 方法（dev.omniflow/documents.v1） | 附加参数 | 语义 |
| --- | --- | --- |
| workspaceGrantStatus | 无 | contractVersion=1、目录 grant、可用 roots、headsPerEpoch=256、maxEpochs=512、recoveryActions；不自动授权 |
| workspaceListSnapshot | Target | activeEpoch、sealedEpochs、headSha256、stage/head 数量、orphanStageCount、pendingRecovery、stableObservedSha256、lastErrorCode；只读 |
| workspaceStageImmutable | Target + content: Uint8List | 最多 6 MiB，仅新建不可变 data-r<revision>-<fullSHA>.blob，回读后返回 staged；历史满 256 时要求先封存 |
| workspaceCommitObservedHead | Target + contentSha256 + expectedParentSha256? + confirmed=true | 先核对现有 Stage、用户可编辑稳定文件与父 head，追加 head-g<generation>-<sha20>.json；首个稳定文件可创建一次，后续绝不强制覆盖；不激活 Authority |
| workspaceReadVerified | Target | 稳定文件和对应历史 Stage 全哈希一致且无 pending 时提供 bytes，仍是 staged |
| workspaceReconcile | Target | 只读归一化状态与真实错误，拒绝静默清理 |
| workspaceInspectRecovery | Target + epoch(1–512) + offset(0–2000) | 一页最多 24 条孤儿、损坏 head 或外部稳定文件冲突；返回 kind/name/reason/observedSha256/canPreserve、inventorySha256、nextOffset |
| workspacePreserveRecoveryEvidence | Target + epoch + sourceKind + sourceName? + expectedInventorySha256 + expectedSourceSha256 + confirmed=true | 核对目录与原文哈希后新建 immutable Recovery/evidence 文件，回读并复核原文；原文件永不覆盖/删除 |
| workspaceAcknowledgeResolvedPending | Target + expectedHeadSha256 + confirmed=true | 仅对源身份、稳定文件、Stage、Head 都吻合且无孤儿/错误的 pending，移除匹配的私有意图标记；不删除用户文件 |
| workspaceArchiveHistory | Target + expectedHeadSha256 + confirmed=true | 仅满 256 代且无冲突的历史段：全量重检 256 Stage，再追加不可变 seal 和下一段 anchor；原 256 个 head/stage 原位保留 |
| workspaceAuditSealedEpoch | Target + epoch | 显式重新核对已封存段的所有 256 个 head/stage 及 seal；只读，不自动重建或裁剪 |

回执 v1 至少包含 contractVersion、module、nativeId、sourceRevision、sourceHash、destinationLogicalPath、destinationHash、fileFormatVersion、authorityState、checkedAt、lastErrorCode、headSha256、generation，以及禁用权威切换的布尔字段。即使文件回读成功，也不能单靠这些字段把 verified/staged 标为 file_primary。

## 4. 超过 256 代的非破坏性分段封存

- 第一段存放历史 g1–g256，旧文件原位置不动。
- 用户确认封存时创建 epoch-seal-v1.json：记录业务标识哈希、段号、末代 generation/head 完整 SHA、该段 head 与 stage 文件名列表 SHA、上一段 seal 全 SHA。需在写入前检查 256 个完整 head 与全部 256 个原文 Stage。
- 在 Epochs/epoch-000002 目录创建 epoch-anchor-v1.json；其内容必须指向上段完整 seal SHA 和末代 head SHA。后续 g257–g512 在新段写入，满后依次封存，支持 g513–g768 等。
- 可支持上限 512 段 × 256 = 131072 代。达到上限明确返回 EPOCH_LIMIT，**不自动清理**。这不是无限制历史策略，且归档不节省用户磁盘空间。
- 日常读取验证封存段之间的 seal/anchor 链和当前段 head 链，旧段实际全部字节是否被外部修改必须通过 workspaceAuditSealedEpoch 显式重校。常规 snapshot 的 archiveBytesReverified=false 不应被误称完整归档验收。
- 断电后若只写了 seal 或建立了空白下一段、尚无 anchor，可在原 head 未变化且用户再次明确确认时重新尝试补齐；已存在损坏、非空、冲突的 anchor/epoch 绝不截断覆盖，需先保留证据并人工审查。
- generic WorkspaceFileLedger 的分段封存与 S01 旧版 OpenNoteCommitChain 的 256 次限制是两套不同实现。此协议并未暗中升级 S01 的旧候选历史，B10/S01 合流前要明确统一策略。

## 5. 冲突与孤儿的可操作流程

1. 用户从 Documents 界面打开高级恢复，提供目标 ID/路径/源修订/哈希；检查真实工作区清单（本方法不读取其他模块数据库）。
2. 遇到未引用的 data Blob、损坏的 head 标记或已经外部修改的稳定文件，用户可以显式选择“保留证据副本”。Native 必须核对 inventorySha256 和 observedSha256，然后在 Recovery 下新建只追加副本、回读核验，原文件始终保留。
3. 若后台曾留下 pending 标记，仅当最新稳定文件与 Head/Stage/source 全部一致、无孤儿、无错误时，才允许用户确认清除已解决的私有 pending 标记。
4. 分叉、损坏的已存在 anchor、不支持 Provider、缺少源修订等状态不提供自动采纳、覆盖或删除按钮。可以检查与保存证据；真正跨版本合并/恢复业务语义须由领域 owner 设计并由用户审阅。
5. 复制或 seal 过程如被中断，可能留下新的部分文件。恢复必须先观察重检，不应把“接口返回/标记存在”作为完成回执。

明确需支持的拒绝码：INVALID_TARGET、INVALID_PARENT、PERMISSION_REVOKED、READ_ONLY、WORKSPACE_MISSING、DIRECTORY_TOO_LARGE、SOURCE_IDENTITY_CONFLICT、PENDING_RECOVERY、STABLE_CHANGED_CONFLICT、ORPHAN_STAGE_PRESENT、STAGE_STILL_REFERENCED、RECOVERY_INVENTORY_STALE、RECOVERY_SOURCE_CHANGED、EVIDENCE_COPY_CONFLICT、PENDING_NOT_VERIFIED、ARCHIVE_REQUIRED、EPOCH_INCOMPLETE、EPOCH_NOT_FULL、EPOCH_SEAL_CONFLICT、EPOCH_ANCHOR_CONFLICT、EPOCH_ORPHAN_OR_CONFLICT、ARCHIVE_STAGE_CHANGED、EPOCH_LIMIT。未知状态不能退化为成功。

## 6. 各模块对接表（仅目标合同，不宣称分支已集成）

| Owner | 对接 module/文件 | 必须提供的适配器与后续门禁 |
| --- | --- | --- |
| S01 Notes（PR #93） | b05 / Notes | 旧 UUID、事务一致源修订、Markdown 元数据/关系闭包；S01 旧独立 CommitChain 与 S00 Epoch 必须由 B10 合流审查 |
| S02 文章/摘录（PR #97） | b05/articles/excerpts | WEB/RSS/AI_SUMMARY 原身份、引用/摘录锚点闭包与一致快照 |
| S03 Backup | backup / Backups | 记录各模块迁移是否 complete/partial、验证旧文件与全部归档段，避免以 seal 替代内容备份 |
| S04 Todo（PR #104） | todo/calendar / Tasks/Calendar | Task ID/子任务/重复/DST、提醒调度状态分离及旧 SQLite writer 冻结 |
| S05-R Router | router / Config | 唯一来源栏 showSourceLabels、指定 App 失败报错、不自动浏览器兜底、不在首帧扫描 SAF |
| S05-I RSS/Info（PR #102） | rss/info / RSS/Config | OPML/已读/过滤/卡片身份，剔除 API Key 与刷新缓存 |
| S06 Browser（PR #105） | browser / Browser | v2 订阅和本地 TXT、.user.js index/原文 sidecar、恢复默认禁用；解决字符串修订到正 int64 的可审计映射 |
| S07 AI/Workflows（PR #101） | ai / AI | 仅导出脱敏对话/草稿，不恢复旧权限/审批 |
| S08-H Home（PR #100） | home / Config | 原业务布局/来源失效刷新，不导出 Widget ID |
| S08-M Media（PR #96） | media / Media | 用户选择的可移植播放列表，不导出 Media3 缓存/签名 URL/下载索引 |
| S09 Storage（PR #99） | receipt consumer | 仅显示 S00 真实 G0–G5 状态、错误、archiveBytesReverified；不得自行宣称 file_primary |
| B10 集成 | 共享入口 | 串行接入各 domain codec、源快照、唯一真正写入、旧 writer freeze、索引重建、权限恢复及共享构建文件 |

## 7. 验收与修改纪律

- 本文件声明“接口源契约 v1 冻结”，**不等于可承诺任意 DocumentsProvider 上的并发安全或稳定外部 Markdown Authority**。如需破坏性字段/含义变更，必须提升 contractVersion、提供旧版读端和数据迁移。
- G0：源码/文件所有权核查；G1：纯 codec + 测试源码；G2：实际 SAF staging/readback；G3：冻结旧业务 writer、完整闭包、使用唯一文件权威和可回退；G4：实际 UI；G5：集中测试。
- 本 Draft PR：原生 SAF 代码/Flutter UI/测试源码已写，仍待 Kotlin、JUnit、Dart、Flutter、Gradle、APK、真机 SAF、多实例编辑/撤权/杀进程测试，全部 NOT RUN。
- 不在此 PR 中改 main、其他模块开发分支或 S00 原 PR #92；本 PR 以 S00 当前分支为 stacked base，合流由总控串行完成。
