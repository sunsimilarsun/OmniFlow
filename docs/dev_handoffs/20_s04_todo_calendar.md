# S04 · Todo / Calendar · Batch B B1 handoff

2026-10-28（二轮审查）。**状态：B1 CODEC + AUDIT + HANDSHAKE SOURCE_ONLY / G3 NOT ACTIVATED / G5 NOT RUN**。本文件只记录真实源码和证据，不代表开放文件主存储已迁移。

## 1. GitHub 基线与文件所有权

- 仓库：`sunsimilarsun/OmniFlow`，最新 main（本轮开始）`ad958d2057d249be4ba738ac8f72ac4609b65bfb`。
- 独立开发分支：`feature/batch-b-s04-todo-calendar-20261027`，base main；首个代码提交 `78125ad9e06e12a87fd773604672916570d2d040`。本文件后续伴随单独增量提交，实际 HEAD 请查本分支 Draft PR。
- S00 #92：`11847d45a1a4201cd6adee4d9385c1fbf640ba25`，Draft/open，SAF authority 协议未冻结。
- S01 #93：`424de40f8c669c5c9e4f885c0d1b7c85f6b6e346`，Draft/open。
- Batch B #95：`a46894a83b364cd4255e5d08376c0ce1833efa88`，Draft/open；UI Demo #94 仅原型。
- `AGENTS.md` 已读；APK 必须按 Actions 工件流程交付，本轮不构建 APK。
- 搜索 S04/Todo open PR / 分支未发现重叠任务。未修改 main、别的 PR、`TodoStore.kt` / `TodoBridge.kt` / `TodoReminders.kt`、SAF writer、`MainActivity.kt`、Host bootstrap 等受保护文件。

## 2. 新源码

| 新文件 | 真实责任 |
| --- | --- |
| `native/android/PortableTodoModel.kt` | 快照、来源、清单和 task DTO；UUID、列表闭包、子任务/发生项链、日期/IANA 时区与 DST 校验；从真实 TodoStore.mapRow 的单行映射；有界 title/ID/due/status 投影 |
| `native/android/PortableTodoJson.kt` | `Tasks/tasks.json` v1 双向编解码，全部属性显式，未知字段/格式升级 fail closed，16MiB 限额 |
| `native/android/PortableTodoJsonGuard.kt` | 拒绝重复 JSON 属性名和被转义的格式键，避免 org.json 静默 last-wins |
| `native/android/PortableTodoCalendar.kt` | RFC 5545 VTODO 导出、UTF-8 75-octet 折行、逐项 loss report；只读 ICS 导入预检不得覆盖 JSON 任务 |
| `native/android/PortableTodoRestorePlan.kt` | 纯计算的旧 Alarm 撤销和重建计划，scheduleGeneration 独立于 task revision/文件 head；无系统副作用 |
| `native/android/test/PortableTodoCodecTest.kt` | 10 个 JUnit/Robolectric 测试方法**源码**，未执行 |
| `docs/dev_handoffs/s04_tasks_v1.schema.json` | JSON Schema 2020-12 结构定义；业务关联与 DST 由 domain validator 另验 |

没有把 codec 接入现有 SQLite/Flutter，也没有启用 SAF 文件 authority。`Calendar/events.ics` 当前只是导出格式目标，不是已写入的文件或 Android Calendar Provider 记录。

## 3. TodoStore v1 字段对应审计

实际旧库：`omniflow_tasks.db`，schema 1，三表 `todo_lists` / `todo_items` / `todo_schedule`。

- `todo_items` 的 id、title、detail、list_id、tags_json、priority、completed_at、due_date、due_time、due_zone、repeat_rule、parent_id、linked_content_item_id、remind_enabled、created_at、updated_at、revision 与 `TodoStore.mapRow` JSON wire 对应，并映射到可移植对象。
- `todo_lists.sort_order / created_at` 必须从真实 SQL 表提供；现有 `lists()` 仅返回 id/title，B2 需在一致快照事务中读完整表，不得用 UI 分页充当全量抽取。
- 旧 `todo_items` 没有 sort_order → task `sortOrder=null`，不得伪造。
- `completeOne` 完成循环任务时生成新随机 UUID 并存新 task，但**没有保存新旧 occurrence 链**；旧记录的 `generatedFromId/nextOccurrenceId/seriesId` 不得按标题或日期推断。新文件权威写入时必须在单一持久 commit 中更新父发生项与下一发生项双向关系，重试读回该关系避免重复生成。
- 旧删除是物理删除，不存在可恢复墓碑。新字段 `deletedAt` 面向未来；不能把旧快照里没出现的 ID 擅自标记删除。
- `todo_schedule` 的 state、trigger_at、item_revision 是私有调度状态，不能放进开放文件；`snoozeUntil` 只保存提醒意图，不等于通知已安排成功。
- `source.origin/revision/sha256/complete` 需要 B2 在同一一致读取中取证，而非 codec 自行证实；不能用限额 `listItems()` 对账或仅以时间戳判定覆盖。
- 真实旧业务允许跨清单 parent；二轮 codec **允许其原样往返**，`PortableTodoLegacyAudit` 发出 `LEGACY_CROSS_LIST_PARENT:<id>` 警告；不把有效历史父子关系当作损坏，也不自动调整清单。

## 4. ICS 投影损失表

| 数据 / 语义 | RFC5545 投影 | 损失或边界 |
| --- | --- | --- |
| 标题、详情、完成 | VTODO UID/SUMMARY/DESCRIPTION/STATUS/COMPLETED | 第三方日历未必显示 VTODO |
| 仅有日期 | `DUE;VALUE=DATE` | 不是 Android 系统日历事件 |
| 定时 + IANA 时区 | 唯一时刻换算 UTC `DUE` | `ORIGINAL_IANA_ZONE_NOT_ROUNDTRIPPABLE` |
| DST 秋季重叠、本地时间无选定 offset | 省略歧义 DUE | `AMBIGUOUS_DST_DUE_OMITTED` |
| DST 春季 gap | JSON 校验拒绝 | `DST_GAP` |
| 完成后才生成下一发生项 | 不输出 RRULE | `COMPLETION_DRIVEN_REPEAT_NOT_RRULE` |
| 系列/发生项链 | 不投影 | `OCCURRENCE_CHAIN_NOT_PROJECTED` |
| parent / tags | RELATED-TO / CATEGORIES | `SUBTASK_LINK_IMPORT_NOT_GUARANTEED` / `CATEGORIES_IMPORT_NOT_GUARANTEED` |
| 清单、优先级、关联内容、排序 | 不投影 | `LIST_NOT_PROJECTED` / `PRIORITY_NOT_PROJECTED` / `CONTENT_LINK_NOT_PROJECTED` / `SORT_ORDER_NOT_PROJECTED` |
| reminder / snooze | 不投影 VALARM/AlarmManager receipt | `ALARM_NOT_PROJECTED` / `SNOOZE_NOT_PROJECTED` |
| 无日期 / 软删 | 无 DUE / 省略 tombstone | `UNDATED_TASK_HAS_NO_DUE` / `TOMBSTONE_OMITTED` |

ICS 导入只有 `preflightImport`；`canReplaceExisting=false`，不允许 ICS 缺少的字段自动覆盖本机完整 Todo。Android Calendar Provider 写入仍须另行用户明确授权，本轮没有该功能。

## 5. B2 恢复的必要顺序（**尚未实现**）

1. 使用单个一致 SQLite 快照读全量 lists/items/schedule，逐 ID、revision、正文属性、parent 和关系闭包、source checksum 审计。
2. 等 S00 授权 SAF writer/稳定文件 head 和冲突协议冻结，通过可恢复 staging、完整 SHA-256/JSON 回读、重启独立核对，再由单一 authority 收据切换 `file_primary` 并冻结旧业务写入；绝不删除旧数据库。
3. 重建有界私有 title/查询/调度索引；Router/Home 首帧禁止遍历 SAF/全文。
4. 先取消过期、已删、已完成、时区改变的旧 Alarm，再持久保存 itemId/businessRevision/triggerAt/headSha256/scheduleGeneration，之后 rearm。设备重启 rearm，但不凭提醒重建生成新的 recurring task。
5. 通知/SAF 授权撤销取消旧调度并报告 blocked，保留源数据与草稿；来源冲突保留双方，不按时间戳默认覆盖。
6. 需要 B10 串行协调 `TodoStore.kt` / `TodoBridge.kt` / `TodoReminders.kt`、`MainActivity.kt`、`scripts/bootstrap.sh` / `bootstrap.ps1` 的最小接线与 Host 源码同步。本 B1 未修改这些共管文件。

`PortableTodoReminderPlan` 只产出 intent，不调用 AlarmManager/Calendar Provider/SAF，也不声称通知投递或真正 index rebuild。

## 6. Gate/真实测试

| Gate | 实际状态 |
| --- | --- |
| G0 旧源事实 | 已阅读旧 Kotlin/Flutter 源码；一致 SQLite 全量事务及记录/数量 hash **NOT RUN** |
| G1 codec | Kotlin DTO/JSON/ICS/计划与 JUnit 测试源码已提交（候选）；Kotlin/JUnit **NOT RUN** |
| G2 SAF staging | **NOT IMPLEMENTED**；依赖 S00 |
| G3 Authority cutover | **NOT IMPLEMENTED**；当前仍为 `legacy_authority` |
| G4 Flutter/Router/Home | **NOT IMPLEMENTED** |
| G5 Gradle/Flutter/JUnit/APK/设备/SAF | 用户要求最终 Batch B 统一验收，全部 **NOT RUN** |

**自动 CI 现场（PR #104）**：GitHub Actions 在 S04 分支提交 `1339640896bf5901b74b26cce5dcb57bdfbcaf0d` 上自动触发 [`40534039950`](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40534039950)，结果为 **FAILURE**（android job failure，profile skipped）。该 job **没有步骤记录、没有 runner 名称，计费 runner 时间 0ms**；API 日志返回 `BlobNotFound`，因此失败根因目前**未知**。不能将其视为编译/测试已通过，也不能据此断定本轮 Kotlin 代码造成失败。后续每次新提交都应以最新 Actions run 为准，勿把本条历史 run 当作新 SHA 验证。

本轮已执行：GitHub 源码读取、blob 回读及基础静态结构/ownership 检查 27/27 `STATIC_OK`（第一批 5 文件的纯源码检查，非测试通过）；JSON Schema 内容通过 JS JSON.parse 解析。防重复键增量与 handoff 同样要进行 GitHub 提交后回读。没有编译器、单测、SAF 设备日志的可用通过证据。

## 7. 风险、遗留及下轮第一步

- S00 #92 仍 Draft，稳定文件、外部编辑、provider 原子/并发和撤权恢复协议未冻结，B2 无法安全切换。
- 旧重复任务链不可从 SQLite 推断；旧删除历史不存在；跨清单 parent 需明确处理冲突而非猜测。
- JSON 16MiB、task 50k、清单 1000、投影 160、提醒 5000 上限；超限显式失败，不静默丢行。真实目录规模/时区/OEM Provider 性能未测。
- **下轮第一步**：待 S00 接口/收据冻结后，由 S04 与 B10 协调实现 `todo_lists+todo_items+todo_schedule` 同一读事务的完整迁移审计 adapter，先计数/hash/关系对账，再接文件 head 和旧 writer 冻结，不提前做 G3/G5 成功声明。


## 8. 2026-10-28 · B1 二轮代码审查交付

**已有分支续接，无新库/新分支：** `feature/batch-b-s04-todo-calendar-20261027`；本轮代码提交 `731c373c962e43c86e6acd20ec5d2e71c763e030`；Draft PR [#104](https://github.com/sunsimilarsun/OmniFlow/pull/104)，base `main ad958d2057d249be4ba738ac8f72ac4609b65bfb`。S00 #92 当前 HEAD `1a673d93d9ead43de9cbfed732804cebe72c2a65`，仍是未冻结的旧库切换依赖。文件格式契约 #95 仍是 Draft。仅更改本模块 9 个 Kotlin/测试文件：原 6 个编解码/规则/测试文件 + 新增 `PortableTodoLegacyAudit.kt`、`PortableTodoStorageHandshake.kt`、`PortableTodoCompatibilityTest.kt`。其中先前 8 个模块文件仍保留；本分支现在共拥有 11 个文件（含 schema 与交接）。

### 8.1 已实现的独立 B1 功能（源码，非运行验收）

1. **严格 JSON v1**：`PortableTodoJsonGuard` 改为严格 RFC 8259 语法扫描，拒绝重复对象属性、属性名转义、非法数字、非法转义、控制字符、非标准 JSON 宽松语法和超过 64 层嵌套。`PortableTodoJson.decodeUtf8` 用报告错误的 UTF-8 解码器拒绝无效字节（`INVALID_UTF8`），不允许解码替换字符冒充原正文。
2. **确定性的 bytes**：`PortableTodoJson.encode` 不再依赖 `JSONObject` 无序属性遍历，以固定字段序列输出 JSON。原有 `schemaVersion=1` / 23 个 task 字段均未改变；读取旧 v1 文件支持任意合法字段顺序，重写会标准化字节表示。v2/未知字段无自动降级，返回 `UNSUPPORTED_SCHEMA` / `UNEXPECTED_FIELDS`，防止无损承诺被破坏。
3. **旧数据合法性**：`PortableTodoLegacyRow.fromWire` 严格拒绝数值溢出、缺失字段与错误的 nullable 类型；`PortableTodoRules` 保留旧 SQLite 合法的跨清单 parent。`generatedFromId` 双向关系验证同时要求前一发生项已完成、有重复规则，且 series 身份一致。
4. **三表输入的候选审计**：新增 `PortableTodoLegacyAudit.inspect`，以 3 表原始读取、源表声明记录数、schema=1、schedule ID/revision 检查建立候选审计，识别 partial、重复 schedule、过期 schedule、跨清单 parent、不可恢复的历史重复链等。其 `snapshotCandidate.source.complete=false`，`consistentReadProven=false`、`safeToActivate=false`；`previewHash` 是便于人工审查的标准化候选 hash，**不等于经 SQLite 原子事务证实的 sourceHash**。阶段 B1 绝不把这个 placeholder hash 用作 SAF 激活凭据。
5. **ICS 部分反向预检**：`preflightImport` 现在给出 VTODO UID、可识别业务 UUID、title、detail、DATE/UTC DUE、status 和忽略属性列表；拒绝重复 UID/属性、非法到期日期/时间、非法文本转义/不支持的嵌套组件。`canReplaceExisting=false` 固定；没有 ICS→完整 TodoTask 的静默默认值映射。`events.ics` 仍为派生互操作投影，Calendar Provider 不写。
6. **恢复更严格**：`PortableTodoReminderPlan` 校验私有 Alarm receipt 的 ID/Hash/revision/generation/state，限制个数、将已触发 `fired` 与待调度 `scheduled` 区分，避免重启时重复通知。权限消失、来源文件消失、快照 incomplete、过量候选要求取消旧调度并阻断，不会新建旧库未知的 recurring occurrence。
7. **S00 握手领域 DTO**：`PortableTodoStorageHandshake` 只定义提出写入请求、外部编辑预检、回读核对及错误码；无 SAF writer、无 Calendar/Alarm 副作用、无新 SQLite。`PortableTodoStageRequest` 绑定 `module=todo`、`nativeId=tasks`、`logicalPath=Tasks/tasks.json`、`fileFormatVersion=1`、`snapshotId`、`sourceRevision`、`sourceHash`、`contentSha256`、`byteLength`、任务/清单计数、`expectedHeadSha256`，还可绑定 `expectedHeadGeneration` 和 `expectedGrantContextId`。这两个可选字段在 B2 必须由真实 S00 head / 已授权工作区提供，不能任意编造。
8. **回读验证 DTO**：`PortableTodoStorageReceipt` 包含 `module/nativeId/sourceRevision/sourceHash/destinationLogicalPath/destinationHash/fileFormatVersion/authorityState/checkedAt/lastErrorCode/fileLength/headGeneration/grantContextId`。`reviewReadback` 核对已收到的文件大小、完整 SHA256、UTF-8、JSON decode、业务 UUID/数量与来源完备性；仅返回 **READBACK_MATCHES_CANDIDATE** 或 **RECEIPT_CLAIMS_FILE_PRIMARY_UNCONFIRMED** 等纯审查状态，`activated` 永远 `false`。真正 authority 仍须 S00 的独立持久 receipt 与旧 writer 冻结。

### 8.2 S00 单一存储 API 接线请求（提给 S00 owner + B10）

| 所需能力（目标签名，未声明仓库存在） | 入参/出参 | 必须返回的失败语义 |
| --- | --- | --- |
| `grantStatus(workspace)` | 用户授权树身份/不含凭据的 grantContextId，持久授权状态与 provider capabilities | `PERMISSION_LOST`、`PROVIDER_UNSUPPORTED`、`GRANT_NOT_VERIFIED` |
| `readVerified("Tasks/tasks.json", maxBytes=16777216)` | 原始 UTF-8 字节、文件大小、SHA-256、当前 head generation、授权上下文 | `FILE_MISSING_OR_TREE_SWITCHED`、`EXISTING_FILE_TOO_LARGE`、`CORRUPT_EXISTING_FILE` |
| `stageImmutable(bytes, expectedHeadSha256, expectedHeadGeneration, grantContextId, sourceRevision, sourceHash)` | 文件 staging id / durable pending intent / exact hash readback | `EXTERNAL_EDIT_CONFLICT`、`SOURCE_REVISION_CONFLICT`、`GRANT_CONTEXT_CHANGED`、`PARTIAL` |
| `commitHead(stagingId, expectedHead, durable receipt)` | 完整业务/文件字段、实际 authorityState、错误码、head generation；失权或冲突时必须保留两份内容 | `MISSING_EXPECTED_HEAD`、`HEAD_GENERATION_REGRESSION`、`S00_REPORTED_ERROR`、`CONFLICT` |
| `reconcileOrReportConflict` / `storageStatus` | 查询当前 head、文件分叉/撤权、恢复意图、数据是否仍旧库权威 | `permission_lost` / `conflict` / `partial` / `activation_pending` / `legacy_authority` |

以上只是**S04 的消费者参数/错误码需求**，接口名称需由 S00 P0 冻结。S04 只检查领域数据，**不能靠自行构造的 `PortableTodoStorageReceipt` 声称 G3 已完成**。B2 同时需要 `TodoStore` 的一笔一致 SQL read transaction，获取 `todo_lists/todo_items/todo_schedule` 全部行和计数、可证明的 source revision/hash，并交 S00 校验。当前 `PortableTodoLegacyAudit` 接受行列表但不证明它们来自同一事务；仅生成不可激活的 preview。

### 8.3 明确的错误码与不覆盖行为

| 错误 | 行为 |
| --- | --- |
| `INVALID_UTF8` / `INVALID_JSON_SYNTAX` / `DUPLICATE_JSON_KEY` / `ESCAPED_JSON_KEY` / `INVALID_JSON_NUMBER` / `JSON_TOO_DEEP` | 拒绝解码/导入，不进行默认值合并 |
| `UNSUPPORTED_SCHEMA` / `UNEXPECTED_FIELDS` | 停止读取未来格式，保留原文件，不自动降版本 |
| `PARTIAL_SQLITE_CAPTURE` / `UNSUPPORTED_LEGACY_DB_VERSION` / `INVALID_LEGACY_TASK_ROW` | 不生成可激活的旧库完整快照 |
| `INCOMPLETE_SOURCE_SNAPSHOT` / `SOURCE_REVISION_CONFLICT` / `UNCHANGED_SOURCE_DIFFERENT_PAYLOAD` | 拒绝覆盖未验证或来源修订冲突 |
| `EXTERNAL_EDIT_CONFLICT` / `EXISTING_FILE_CONFLICT` / `GRANT_CONTEXT_CHANGED` / `HEAD_GENERATION_REGRESSION` | 保留外部变更与应用草稿，交 S00 处理冲突，不以本地时间猜获胜者 |
| `READBACK_HASH_MISMATCH` / `READBACK_INVALID_UTF8` / `RECEIPT_MISMATCH` | 不出具文件成功回执；文件/源数据留存 |
| `AUTHORITY_UNAVAILABLE` / `PERMISSION_LOST` / `ALREADY_FIRED` | 取消过期私有调度或拒绝重复重排，但不删除 task 内容 |

### 8.4 源码验证与门禁

- **新增 `PortableTodoCompatibilityTest.kt` 13 个 JUnit/Robolectric 测试方法**，配合原 `PortableTodoCodecTest.kt` 10 个，总计 **23 个测试方法，仅源码提交，NOT RUN**。覆盖正/逆 JSON、字节稳定、legacy 类型损坏/部分计数、合法跨清单 parent、错误 schema/JSON、ICS 正反预检、DST、S00 文件冲突/权限撤销、文件损坏与读取回执、Alarm 已 fired/重复调度等。
- 预提交阶段读取本轮 GitHub blobs 做包名、字段/schema 一致、存储隔离、异常边界等静态核对 **39/39 STATIC_OK**（具体执行在源码提交前；不是 Kotlin/Gradle/JUnit PASS）。提交后仍应核对完整 SHA、11 项所有权与最新 CI。
- 自动 [Actions #40608322529](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40608322529) 已触发（代码提交 `731c373c962e43c86e6acd20ec5d2e71c763e030`），结果 `failure`：android job 0 recorded steps、runner 为空、0ms 计费，profile skipped。**没有运行 Kotlin/JUnit/APK 的可用成功证据**；日志/任务接入根因未核定。不能当作源码编译失败或通过。旧 #104 自动 CI 同样无步骤失败。
- G0 **源码部分审计**，真实旧库一致快照 `NOT RUN`；G1 **SOURCE_ONLY (候选)**；G2、G3、G4 **NOT IMPLEMENTED / BLOCKED**；G5 Flutter、Kotlin、Gradle、JUnit、APK、Android SAF/设备 **NOT RUN**。

### 8.5 已知风险与下一轮第一步

- 旧数据库物理删除不留 tombstone；已完成重复任务不保存历史链。业务 JSON 可保留未来链，但不能从旧数据猜造。
- JSON v1 的 source hash 需实际 SQLite **单事务**与源码审计；当前 preview hash 无权作 authority proof。合法跨清单父任务现可保留并显式 warning。
- 旧任务的 DST 秋季重叠时刻缺 UTC offset 身份；ICS 不会编造时刻，私有 Alarm 计划会跳过歧义时刻并报告。B2 需独立显式决策与系统时区数据库验证，不以 silent fallback 实现。
- 旧调度 `snoozeUntil` 来自 SQLite schedule 行；私有 Alarm `fired`、generation/receipt 不加入 `tasks.json`。B2 必须串行修订真实 `TodoReminders.kt`（owner 协调），禁止独立替换调度器。
- 各新 `PortableTodo*.kt` 和两份测试须由 B10 在允许修改 `scripts/bootstrap.*` 时同步到 Android Host。没有这项，文件虽在 GitHub 但不代表纳入 APK。
- **下一轮第一步**：S00 发布可用 Storage API/receipt 后，由 S04 提交只读且同事务的旧三表一致快照提取函数及审计 hash/计数，随后 B10 串行接 S00 staging/head 与 TodoStore/提醒/Flutter/Router/Home。最终依既定顺序集中做 G5，不在 S04 对话提前切换主存储或运行完整验收。


## 9. 2026-10-28 · 第三轮：三表调度指纹、快照差异保护和已存在 S00 端口适配

**本节为最新结论；第 5/8 节中“等待 S00 通用端口全部创建”的历史陈述已由本节更新。**
- 基线：main `ad958d2057d249be4ba738ac8f72ac4609b65bfb`；本轮开始 S04 PR [#104](https://github.com/sunsimilarsun/OmniFlow/pull/104) HEAD `dfb9fbb2818c6b62d0035cb501a339b7ed616350`。
- S00 PR #92 已推进至 `256a61feb27a12c46034a3d8dad30d9c5b767574`；最新 `docs/dev_handoffs/16_s00_open_file_storage.md` Slice 10 和 `WorkspaceFileLedger.kt` 显示**真实已提交（未运行验证）的通用 S00 observed-head API**。它确实有 `WorkspaceFilePort` / 六个 `workspace*` 方法和桥接，但只产生 `staged`，`authorityActivated=false`；仍不能宣称 G3。S01 #93 另有分支历史，B10 必须协调公共源码。
- 本轮代码提交：`e9a664a8b39d6e05055220381de6f8911ad954e8`，独立 owner 分支 `feature/batch-b-s04-todo-calendar-20261027`；只变更 S04 自有 `PortableTodoLegacyAudit.kt` / `PortableTodoCompatibilityTest.kt`，新增 `PortableTodoReconcile.kt` / `PortableTodoS00Interop.kt` / `PortableTodoContinuityTest.kt`。另提交本交接文档。未修改 TodoStore、TodoReminders、S00、B10/Router、shared host/bootstrap、main 或其他 PR。

### 9.1 关键源事实变化和可审查代码

**1) 私有提醒调度表不能从迁移指纹中消失。** 上轮 `PortableTodoLegacyAudit.previewHash` 只含 JSON tasks/lists；`todo_schedule` 内 `state`、`trigger_at`、`snooze_until`、`item_revision`、`updated_at` 变化时指纹可能不变。现新增：
- 严格解析 6 个源字段及 11 个既有 schedule state；重复 ID、孤儿记录、异常值、record count mismatch、joined row 中 `scheduleState/scheduledFor/snoozeUntil` 与全量 `todo_schedule` 不一致均为 blocker；正常 stale revision 作为警告。
- `privateScheduleHash`：按 `item_id` 顺序和每字段长度分界序列化的 SHA-256，仅用于本地审计，不写进 `Tasks/tasks.json`。
- `captureFingerprint`：带领域版本前缀的业务 JSON 预览 hash + 私有调度 hash + 三表计数/DB 版本。只要纯调度状态发生变化，`captureFingerprint` 也变化，即使 `previewHash` 不变。
- **这两个哈希都不是 SQL 原子快照证明**：`consistentReadProven=false`、`safeToActivate=false`、`source.complete=false` 仍固定，不允许由纯 DTO 自行转成“迁移成功”。

**2) 缺失任务不是删除操作。** 新增 `PortableTodoReconcile.inspect`：按业务 UUID 比较两份完整 JSON 快照，明确阻断省略旧任务、同 revision 不同正文、revision 倒退、已 tombstoned 的任务复活、源版本/hash 矛盾、清单消失/无修订变更、授权撤销、文件 head 在审阅期间被外部编辑。对 `linkedContentItemId` 强制要求 B05 来源 ID 的独立核验，否则输出 `CONTENT_RELATION_NOT_AUDITED` / `DANGLING_CONTENT_RELATION`；不删除、合并、改写任何内容。输出 `CANDIDATE_FOR_S00_RECHECK` 最多代表可以向 S00 **再次**申请 staging，`authorityActivated=false` 永不改变，错误诊断限制至 100 条，完整任务仍保留在输入快照中。

**3) 与 S00 已有事实接口对齐，而非再造 Storage Core。** 新增 `PortableTodoS00Interop`，只输出可以交给 S00 bridge 的参数 Map，及解析 `workspaceReadVerified` staged receipt 的纯校验结果。它没有 MethodChannel、SAF 调用、数据库或其他模块 writer：
- **S00 实际单文件限制是 6 MiB**（`WorkspaceFileLedger.MAX_BYTES`）；S04 JSON 格式历史限制 16 MiB，两者并不矛盾，但当前 port 上不能 staging 6–16 MiB 的 tasks.json。`prepare` 显式报 `S00_STAGE_LIMIT_EXCEEDED`，不能隐式截断、拆片、跳过任务或声称迁移完成。超过上限要 S00 决定扩容或按稳定 ID 分片并支持 manifest/原子 head，B1 不擅自改 writer。
- **S00 Target.sourceRevision 是正整数 Long，不是 S04 JSON source.revision 的 opaque String**；`prepare(snapshot,auditedSourceSequence,expectedParentCommitSha256)` 必须由未来 B2 在真实 source snapshot / 协调 writer 上提供额外可靠、单调递增的数值序列。绝不能用时间、`max(todo.revision)`、`PRAGMA data_version` 或 Alarm generation 猜测；没有单事务审计证明仍不得 staging 为“已完成”。
- 映射真实 S00 字段：`module=todo`、`nativeId=tasks`、`logicalPath=Tasks/tasks.json`、`sourceRevision:Long`、`sourceHash:sha256`、`formatVersion=tasks-json-v1`，`workspaceStageImmutable` 入参另加原始 ByteArray `content`。
- S00 提交链 **`headSha256` 是 head marker JSON hash，不是任务文件 SHA**；现用 `expectedParentCommitSha256` 与 `contentSha256` 严格分离。`workspaceCommitObservedHead` 入参 `contentSha256`、`expectedParentSha256`、`confirmed` 必须来自用户的显式操作。
- S00 `workspaceReadVerified` receipt 使用 `generation`（不是早期理论 DTO 的 `headGeneration`）、`fileFormatVersion:String`（不是早期 Int），`sourceRevision:Long`，且没有早期 S04 假设的 `fileLength/grantContextId`。`reviewObserved` 逐项核对实际 Map、原始 ByteArray 与 SHA-256、严格 JSON、来源字段、链 generation，要求 `authorityState=staged`、`sourceRevisionChecked=false`、`providerCasGuaranteed=false`、`authorityActivated=false`。返回 `S00_STAGED_BYTES_MATCH` 仍**不是**独立文件权威证明。
- 原 `PortableTodoStorageHandshake` 保留为旧版格式/回读**假设模型**，不可直接拿它的 `expectedHeadSha256` / `headGeneration` / `fileLength` DTO 调真实 S00 `WorkspaceFilePort`；B2 新调用应使用本轮基于真实 Slice 10 的 `PortableTodoS00Interop`，避免 head/file hash 混用。后续可在 B10 接线时废止旧假设 DTO，但不得影响本 PR 的既有测试源码。

### 9.2 新增测试源码和验证

- 新增 `PortableTodoContinuityTest.kt` **14 个 JUnit/Robolectric @Test 测试源码**，覆盖：同内容/改动/冲突差异预检、缺失 task 不可当删除、软删/复活、同 revision 分叉、旧版 sourceHash 漂移、失权/head 变化、B05 跨域来源 ID 验证、完整调度表变化只改变私有/capture hash、joined table 漂移/孤儿/重复/坏行、S00 Target 参数和区分 commitHash 与 contentHash、假的 file_primary receipt 拒绝、错误 source sequence、超 6MiB 报错。原 `PortableTodoCodecTest.kt` 10 个、`PortableTodoCompatibilityTest.kt` 13 个，总计 **37 个测试方法源码**。
- 预提交对 5 个新增/修改文件执行 **19/19 GitHub blob 静态结构/归属与协议一致性检查**，不是 Kotlin 单测执行；后续按远端文件 SHA/PR diff 复核。
- 本轮代码 SHA 自动 GitHub Actions [#40610771185](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40610771185) 为 **failure**，android job 没有 runner 名称、0 步骤，profile skipped。没有真实 Gradle/Kotlin/JUnit 构建反馈；不能将失败归因于某一 Kotlin 类，也不能称测试 PASS。
- **NOT RUN**：Kotlin/JUnit、Gradle、Flutter analyze/test、Android Host sync、APK、SAF Provider、真机调度与旧 SQLite 实际一致读事务。坚持 S00–S09 + B10 代码就绪后集中 G5。

### 9.3 Gate 与后续

| Gate | 状态 |
| --- | --- |
| G0 源码与 S00 端口事实核对 | CHECKED；真实 SQLite 三表事务读取 **NOT RUN** |
| G1 业务格式/关系/源调度一致性 + S00 DTO 适配 | SOURCE_ONLY；已提交，未编译/未运行 |
| G2 真实 SAF staging / readback / Provider 失败恢复 | NOT IMPLEMENTED；S00 有端口源码但没有 S04 实际接线与设备证据 |
| G3 单一文件 authority、旧写入冻结、Alarm/index 重建 | BLOCKED；仍为 `legacy_authority` |
| G4 Flutter、Router/Home、精确 Todo 深链 | NOT IMPLEMENTED |
| G5 集中 Flutter/Gradle/JUnit/APK/Android SAF | NOT RUN（历史 PR 自动 CI 失败无 runner 日志） |

**下一轮第一步（可独立准备）**：把 `PortableTodoLegacyCapture` 的全量三表字段、source hash/sequence 生成规则写成 B10 可执行的最小 `TodoStore.kt` 只读事务接口 patch 规范；共享文件只由指定 owner 串行实现。S04 负责保证抽取所有 UUID/父子关系/重复记录、清单顺序与私有调度状态，S00 负责 verified staging 和显式用户确认，B10 负责 Host sync/Router/Home/旧 writer freeze。绝不以一个 S00 `staged` receipt 直接标记 `file_primary`。

**当前风险**：S00 6MiB 单 blob vs Todo 16MiB schema、没有可靠持久源全局 revision Long、S00 多进程 SAF 无通用 CAS、旧完成重复链不可恢复、DST 重叠时刻不唯一、S00 与 S01 共管文件存在分支分叉、私有 Alarm generation 未真实接线。均需保留旧数据和冲突双方，不自动丢失记录。


## 10. 2026-10-28 · 第四轮：旧 SQLite 三表真实 SELECT 事务抽取器（仅源码）

**实际最新核对**：main `ad958d2057d249be4ba738ac8f72ac4609b65bfb`；S04 本轮旧 HEAD `b20349cf39957151bc3c32278df1a237a049c5e8`，代码提交 `39eb092e2570deac3ca347cc607d41d9ff50d6f0`；继续原分支 `feature/batch-b-s04-todo-calendar-20261027` / [Draft PR #104](https://github.com/sunsimilarsun/OmniFlow/pull/104)。S00 #92 最新核对 HEAD `e5c47199c6b1bbf4ec905874123243d5ba5cc7a1`，已新增 `WorkspaceStorageContractV1.kt`、epoch/recovery 代码，**只有 staged / observed evidence，G3 未激活**。未改变 S00、B10、TodoStore、TodoReminders、main 或其他开发分支。

### 10.1 本轮有效源码
- **新增 `native/android/PortableTodoLegacySqliteCapture.kt`**。入口 `PortableTodoLegacySqliteCapture.capture(db: SQLiteDatabase): PortableTodoLegacyCapture`；由未来 TodoStore owner 传入**已有**数据库连接，未创建 DB/Helper/写表/SQL DDL。拒绝关闭、readonly、嵌套事务和 v1 以外 schema。使用 Android `beginTransactionNonExclusive`，在同一事务内执行三表 `COUNT(*)` 与 ID 排序的完整 `SELECT`：
  - `todo_lists`：id/title/sort_order/created_at；
  - `todo_items`：17 个原始列及 `LEFT JOIN todo_schedule` 的 schedule_state、trigger_at、snooze_until；严格检查 tags_json、remind_enabled、字段类型并转换为现有 `TodoStore.mapRow` 对齐的 wire shape；
  - `todo_schedule`：item_id/item_revision/trigger_at/snooze_until/state/updated_at，全部保留在私有审计数据中，不属于开放文件；
  - 在**事务尚在**时运行既有 `PortableTodoLegacyAudit.inspect`，对账计数/父子/调度等闭包。不完整、类型污染、损坏标签或旧关系错误直接抛稳定错误码，`finally` 关闭事务，**不返回部分数据**。注意 SQLite 的 non-exclusive 事务实际会保留 IMMEDIATE 写锁，必须由 TodoStore 现有串行 worker 在用户显式迁移操作时调用，不能放在 Router/Home 首帧。
  - 资源保护：清单 ≤1000，任务/调度 ≤50000，读取字符串字节估算 ≤24MiB。超限 `LEGACY_RECORD_LIMIT` / `LEGACY_CAPTURE_TOO_LARGE`，不得悄悄跳过条目。这不是 S00 6MiB 文件 staging 承诺；超限须报告真实 blocked。
  - **故意不产生**数值型全局 source sequence、`source.complete=true`、S00 commit、Alarm 调度，也不修改原库。事务结束以后可能仍发生写入，因此这只是运行后可取得的**单次一致数据快照**，还需要 B2 显式冻结/重核来源并提供合法 monotonic epoch。
- **新增 `native/android/test/PortableTodoLegacySqliteCaptureTest.kt`**：8 个 Robolectric/JUnit **测试源码（NOT RUN）**，以仅供测试的 `SQLiteDatabase.create(null)` 内存 fixture 对照源 v1 列结构，覆盖真实 join/完整清单字段、JSON 回读、只改变调度行引发独立指纹变化、空库、合法跨清单父子、错误数据库版本/嵌套事务、无效 tags/数值/提醒 flag、孤儿 parent、安全事务结束和 1001 清单上限。只在测试内建立临时内存库，不涉及生产第二数据库。
- **更新 `native/android/PortableTodoS00Interop.kt`**：同步 S00 最新 `WorkspaceStorageContractV1.VERSION=1`、`FORMAT=omniflow.workspace-port.v1`；收到不匹配的协议 envelope 返回 `S00_PROTOCOL_MISMATCH`，不当作成功回执。`prepare` 追加可选但在有父提交时必需的 `previousCommittedSourceSequence`，检查真实来源序列严格递增 `SOURCE_SEQUENCE_NOT_MONOTONIC`，并拒绝缺失 previous sequence `PREVIOUS_SOURCE_SEQUENCE_REQUIRED`。`expectedParentCommitSha256` 仍与内容 SHA-256 分开；这两个数据必须由 S00 可信历史和实际来源提供，不得随意生成。
- **更新 `native/android/test/PortableTodoContinuityTest.kt`**：所有假数据 receipt 增加 `protocolVersion/protocolFormat`，增加协议不匹配/来源序列倒退/父 head 边界用例。以前 37 个测试源码 + 新增 8 个 = **45 个 `@Test` 测试方法源码，全部 NOT RUN**。

### 10.2 B10 所需最小只读接线（尚未改受保护文件）

在 `native/android/TodoStore.kt` 由 TodoStore 所有者/B10 串行添加唯一方法（示意，不属于当前仓库真实实现）：

`@Synchronized fun captureLegacyForMigration(): PortableTodoLegacyCapture =
    PortableTodoLegacySqliteCapture.capture(writableDatabase)`

该方法**仅可在用户发起迁移的已有 Todo 后台 worker**调用，不能通过 Router 首帧/循环 UI `listItems` 取得“伪全量快照”。SQLiteDatabase 的 read transaction 读取结束后应独立核对来源完整 SHA、计数与关系；迁移期间需要真正的业务冻结/二次核对，否则数据可能在 snapshot 与 S00 stage 间再次变化。`TodoBridge` 后续通过受控接口触发，必要时只展示 `staged` / partial/permission_lost；不要先换 CRUD、停止旧 Alarm 或打开新文件 Authority。

**数值型 `sourceRevision: Long` 缺口仍未解决：** 原 `omniflow_tasks.db` schema v1 没有全局单调 generation。禁止用 `MAX(todo_items.revision)`、时间戳、SQLite data_version 或本轮的私有指纹充当该序列。B2 必须由唯一 owner 增加实际持久 epoch/冻结协议或经 S00 历史验证的来源序列后，才允许使用 `PortableTodoS00Interop.prepare`。对于 S00 的新 archive/epoch 实现，不得把 `headSha256` 误认成文件正文 hash。

### 10.3 静态/运行证据和状态

- 本轮 GitHub blob 新增/修订源码进行了 **55/55 源码结构/字段/SQL 只读/协议/测试方法静态检查**。这是字符串、代码结构核对，不是 Kotlin 编译/JUnit 运行成功。
- 代码提交 [`39eb092e2570deac3ca347cc607d41d9ff50d6f0`](https://github.com/sunsimilarsun/OmniFlow/commit/39eb092e2570deac3ca347cc607d41d9ff50d6f0) 对应自动 [Actions #40612535220](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40612535220) 为 `failure`；`android` job 0 steps、无 runner，`profile` skipped；未拿到 Kotlin/Flutter/JUnit/APK 实际执行证据，根因尚未确认。不能宣称 Kotlin 编译通过或失败于本轮具体源码。最新交接 HEAD 可能继续触发相同 CI，需以新 SHA 重新核对。
- **NOT RUN**：真实 Kotlin 编译/Gradle、45 个 JUnit/Robolectric、Flutter analyze/test、APK、Android SAF、SQLite v1→未来升级/并发写入、真机 Alarm/通知/时区。保留用户此前决定的集中 G5 验收安排。
- G0：现有代码与字段事实审计已完成，实际用户私有数据库迁移 **NOT RUN**；G1：交易性读取器、JSON/ICS、失效/冲突检查、S00 适配与单元测试源码 **SOURCE_ONLY**；G2：S04 SAF 调用/设备 **NOT IMPLEMENTED**；G3：旧写入冻结、真实唯一文件 authority **BLOCKED**；G4：统一 Todo UI/Router/Home **NOT IMPLEMENTED**；G5：**NOT RUN**。
- 当前仍 `legacy_authority`。用户开放文件 `Tasks/tasks.json` 是候选、`Calendar/events.ics` 仍仅为有损导出；本轮没有 SAF 文件写入、生产 SQLite 修改、删除旧数据库、清除历史、创建第二运行时引擎、修改共享入口或更改主分支。

### 10.4 下一步

1. **B1 独立**：复查旧 schema 中 `todo_schedule` 修改流程、列表删改和连锁 task revision，补充完整旧数据库快照读后冲突预检、内容 ID 闭包以及单次迁移数据差异摘要（不申请权限、不改旧库）。
2. **B2 owner/B10**：合入最新 S00 契约后，为旧 SQLite 持久来源序列与业务冻结定义合法办法；在现有 `TodoStore/TodoBridge` 接上 `captureLegacyForMigration`，同一事务抽取→hash/数量对账→S00 immutable staging/回读→显式确认→停止旧写入→重建私有索引与 Alarm；旧库保留用于回退。
3. **S00 blocker**：当前上限 6MiB；超过上限的 `tasks.json` 必须由 S00 统一分片/扩容/manifest 设计或报告阻塞，不得截断。Provider 外部编辑 CAS/意外断电/授权丢失只有 G5 真机/provider 证据后才能认定支持。

本段取代先前交接“必须等待 S00 API 完全不存在”的历史表述，但不取消 G3/设备验收门槛。
