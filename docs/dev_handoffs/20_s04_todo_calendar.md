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
