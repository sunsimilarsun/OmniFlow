# Batch B · Storage / Identity / Migration Contract

> **2026-10-28 适用范围覆盖说明（产品决议）**：用户决定舍弃**全部旧版笔记和其他旧业务记录**，新版从空数据工作区开始。关于旧 Room/SQLite 身份、关系、快照、旧写入冻结、单实体/全量 cutover、旧资料备份恢复的要求不再是当前交付条件；以[全新数据决议](FRESH_DATA_DECISION_20261028.md)和[新版验收矩阵](MIGRATION_ACCEPTANCE.md)为准。
>
> 本文保留的 S00 唯一 SAF writer、持久授权、hash 回读、业务格式、隐私白名单、外部编辑保护、文件容量、故障恢复、索引重建和按需初始化仍适用于**新创建的数据**。旧架构说明保留供源码考证，不能据此重新启动旧数据迁移工程。旧数据不进入新版业务入口，但不执行未经确认的物理删库/删除用户文档。


> **2026-10-28适用说明**：当前代码基线是B10 `7018c90`；下方A节的main/PR状态为旧快照，当前实现以[架构](../ARCHITECTURE.md)和[功能盘点](../ROADMAP.md)为准。业务身份、保留原数据、唯一writer、无模拟成功等约束继续有效。S00 v1已有实际接口，但多artifact日常写入和旧库切换尚未冻结；新协议不得悄改v1。
>
> D1新增必答项：普通NOTE与b10_excerpt NOTE唯一owner；业务row revision、完整源指纹/图水位、文件generation分离；Markdown+补充metadata成组发布；普通外部编辑的原字节保留与归一化；Provider无通用CAS时拒绝静默覆盖；每个声明迁移范围的实际备份恢复必须前置。这里是设计/实现门禁，不能因为已写文档就认定通过。单条NOTE试点只能证明该条范围，不能称全模块完成。

**契约等级：V0 PRE-FREEZE**。以下**业务语义和安全红线可执行**，标为 `P0 decision` 的物理 SAF 实现细节由 S00 #92 唯一 owner 结案后方能冻结。此文不声明 `WorkspaceFilePort` 等新接口已在仓库实现。

## A. 已确认的源码事实

- `main` B05 `ContentDatabase` schema 3，数据库名 `omniflow_content_v1.db`；业务 `ContentKind` 仅含 `WEB`、`RSS`、`NOTE`、`AI_SUMMARY`、`FILE_REF`、`MEDIA_REF`，没有 `ARTICLE`。Room `content_item.item_id` 是业务 UUID；`local_id` 是旧库内部身份，不携带到开放文件。
- 现有 `TodoStore.kt` 使用私有 `omniflow_tasks.db`，子任务父引用、repeatRule、日期/时区与提醒调度有真实语义；ICS 不能完整表示全部 Todo 属性。
- 主线 `DocumentsWorkspace.kt` 使用用户授权 SAF，当前创建 `Notes/Tasks/Exports/Attachments/Backups`，**尚未建立全部 S02–S09 数据目录**。
- S00 PR #92：迁移候选、重启核对与候选版本链；S01 PR #93：另建文件优先笔记/编辑/归档的版本链，但尚无旧 B05 note 完整 cutover，canonical Markdown 外部编辑也未真正兼容。已有 S00/S01 版本化文件格式不可当作预先认可的“稳定 Obsidian 单文件语义”。
- 原生 Router/Home 首帧不得初始化 SAF 遍历/Room/Flutter/WebView/Media，必须依赖经过检查且受大小限制的轻量投影。

## B. 统一业务身份与可恢复状态（B1 必遵守）

**ID 不随迁移重建**。跨域引用采用 `{module, nativeId, kind?, revision?, contentHash?}`；`module` 区分 `b05/todo/rss/browser/ai/home/media/router`，各域的 `nativeId` 必须保留现有稳定键，不要求所有模块强制转换成 UUID。B05 已存在的 UUID 和 source owner+sourceKey 保持原始身份与来源关系。

每条可迁移业务记录需要可检查以下维度（不是单一“已迁移”布尔开关）：

| 字段/状态 | 语义 |
| --- | --- |
| `legacy_authority` | 旧 Room/SharedPreferences/SQLite 当前仍是业务写入权威 |
| `staged` | 新文件写入候选，**不可**视为切换完成 |
| `verified` | 校验文件长度/完整 SHA-256/解码/业务身份/关系，且与旧源版本吻合 |
| `activation_pending` | 持久切换意图已建立，但**不能**对外称文件权威 |
| `file_primary` | **同时满足**持久文件提交、重启独立读取、原写入冻结、新业务调用重定向、关联与索引失效可重建及明确回滚路径 |
| `conflict` | 同修订不同正文、外部编辑、双写竞态、分叉/重复 commit、恢复冲突：保留双方，不自动“选最新” |
| `missing / permission_lost / unsupported` | 文件丢失、授权撤销、Provider 不支持：不悄悄删除索引/旧源 |
| `tombstoned` | 业务删除声明，不是立即删除原始历史文件或旧 DB |
| `partial / unverified` | 导出、回迁或快照覆盖不完整，不得宣称已完成 |

任何模块的转换报告至少有：`module, nativeId, sourceRevision, sourceHash, destinationLogicalPath, destinationHash, fileFormatVersion, authorityState, checkedAt, lastErrorCode`。`checkedAt` 不是解决冲突的优先级；不得依时间戳覆盖另一版本。

**迁移正确性门槛**：旧库一次一致性全量快照 → 业务 ID/版本/正文/属性/来源/关系闭包 → 持久文件写入与回读 → 独立文件重新打开 → 新索引重建 → 单一权威切换 → 禁止旧写入 → 逐项计数对账 → 留存旧库用于回退。不得以 UI 逐条 `list + get` 冒充一致性全量快照。

## C. 物理 SAF 发布与外部编辑（S00 P0 decision）

设计目标：用户在授权的 `Documents/OmniFlow` 中看到**稳定且可被外部 Markdown 工具编辑的普通 .md**；内部不可变历史/提交收据可以存于 `.omniflow/` 等专用目录（是否可行需要 Provider 实证）。用户感知文件不是“每次编辑生成一个新的不可识别 md，旧版本堆在 Notes 根目录”。

S00 需要在发布 API 之前证明：

1. SAF tree 的实际权限、持久授权状态、`Documents/OmniFlow` **子目录**选择/切换、已有文件、支持 Flags、文件名冲突、Provider 大小/rename/truncate 行为。Android 不授权直接通过裸 `File` 访问别的 App 的 Documents 内容。
2. **两类文件职责**：稳定人类可编辑业务文件与内部历史/索引/提交 manifest。若 Provider 缺原子 rename/CAS，不得把“读哈希→覆盖原文件”当安全事务；应设计 copy-on-write、两阶段提交、双文件发布或 fail-closed provider guard，并明确不支持场景。
3. 多实例/跨进程及**外部编辑**并发：内容哈希+文件版本凭据，写入前后核对，发现外部修改保留编辑文本和应用草稿；不覆盖、不错误标记成功。
4. 恢复：中途断电、标记半写、私有偏好丢失、文件被删除/移动、授予目录切换、多个同代文件、Provider 拒绝写入。读端从文件与永久标记独立恢复；不得依赖私有 prefs 作为唯一权威。
5. 成本：SAF 当前 Notes 目录上限 2000 条，S01 单篇版本链限 256；迁移规模、长期版本留存/归档与按需初始化策略必须避免每次全目录扫描。
6. **不得回滚有外部新增修改的文件**，即使旧 Room 仍保留；回退必须先比较当前文件身份并显示预览。

**上述 P0 未结案前**，其余模块只允许提供 codec/adapter 与存储能力需求，不得自行修改 `DocumentsWorkspace.kt` 或声称已实现文件权威切换。

## D. 逻辑路径和开放格式（目标清单，不是已有目录）

- `Notes/`：Markdown 笔记、稳定业务 ID；标签、归档/置顶/分类、时间和关联元数据要无损。
- `Articles/`、`Excerpts/`：B05 WEB/RSS/AI_SUMMARY 与 B10 来源类型映射，来源/摘录锚点不丢。
- `Tasks/` 和 `Calendar/`：tasks.json 是用户业务数据权威候选；`.ics` 是互操作视图（须报告丢失字段），不是直接绑定 Android Calendar Provider 的证据。
- `RSS/`：`subscriptions.opml` 与阅读状态/文件夹/规则 JSON；不要把刷新缓存当主存储。
- `Browser/`：`bookmarks.html`、受限 `userscripts/*.user.js`、过滤规则；脚本导入/恢复后默认禁止执行。
- `Config/`：Router 规则和 Info/Home 可移植配置，**不放任何 API Key/认证 Header/凭据引用**。
- `AI/`：用户选择范围内的会话 JSON、草稿 Markdown、工作流 JSON，引用源删除后必须按隐私语义失效。
- `Media/`：可移植播放列表与用户明确授权导出的文件；**不是** Media3 DownloadIndex/缓存、未完成下载内容或带签名 URL 的整盘复制。
- `Backups/`：明确文件白名单与模块覆盖状态的备份 manifest/ZIP，回读校验后才报告成功。
- `.omniflow/`：建议作为 manifest/历史/冲突日志区域，真实目录结构由 S00 冻结；不能默认为 Android 沙盒秘密存储。

所有外部来源字段都可能泄露私有 URL/query/token；导出前做范围/敏感 URI 筛查，明确用户同意。

## E. 接口职责（**目标契约，非已实现 API**）

- **S00 唯一 writer**：`WorkspaceFilePort`（`grantStatus/listSnapshot/readVerified/stageImmutable/commitHead/reconcileOrReportConflict`）、`StorageStatusPort`（模块/实体状态，且区分 snapshotStale 和 permission_lost）。任何具体 API 名称以 S00 公布的新代码与完成的 interface freeze 为准。
- **领域唯一 owner**：每个 S01–S08 实现自己的 domain codec `encode/decode/validate/sourceRevisionHash`，返回不可变业务 DTO，不创建替代数据库或复制 S00 SAF 写入器。
- **S03**：只使用已核验的模块 snapshot manifest 与 source completeness；不从缓存猜测“全量”。
- **S09**：只消费可证实的 storage receipt / status，不重建 provider 或随意操作孤儿文件。
- **B10**：统一导航/搜索/任务中心；只读经过验证的派生 projection，不在 Router/Home 首帧遍历用户目录。

## F. 立即可解耦的 B1 工作

在协议冻结前可完成各模块新文件：编解码器、隐私白名单、导入预检/合规报告、实体引用/删除事件 DTO、源版本比对、局部 UI 状态和**待执行测试源码**。不允许复制默认永久缓存、生成第二套业务状态机，或把 provider 写失败变成成功回执。

## G. 需要 S00 负责人回答的 P0 清单

`P0-01` stable Markdown 可编辑文件和 commit 历史的权威边界；`P0-02` SAF Provider capability/unsupported 处理；`P0-03` 外部编辑 CAS/冲突双方保留；`P0-04` crash recovery / provider file orphan 策略；`P0-05` 多模块目录与权限切换；`P0-06` 唯一读写通道与回执/错误码；`P0-07` 历史文件增长/索引可重建；`P0-08` 新工作区首次创建文件权威、业务仓库单写者及索引/缓存分离验收（**旧数据cutover取消**）。

不能因为这个文档已提交就将 P0 标成通过；必须有实际接口及后续集中验收证据。
