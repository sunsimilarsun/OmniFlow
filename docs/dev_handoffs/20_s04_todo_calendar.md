# S04 · Todo / Calendar · Batch B B1 handoff

2026-10-27。**状态：B1 CODEC CANDIDATE / G3 NOT ACTIVATED / G5 NOT RUN**。本文件只记录真实源码和证据，不代表开放文件主存储已迁移。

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
- `todo_lists.sort_order / created_at` 只有真实 SQL 表能提供；现有 `lists()` 仅返回 id/title，B2 需在一致快照事务中读完整表，不得用 UI 分页充当全量抽取。
- 旧 `todo_items` 没有 sort_order → task `sortOrder=null`，不得伪造。
- `completeOne` 完成循环任务时生成新随机 UUID 并存新 task，但**没有保存新旧 occurrence 链**；旧记录的 `generatedFromId/nextOccurrenceId/seriesId` 不得按标题或日期推断。新文件权威写入时必须在单一持久 commit 中更新父发生项与下一发生项双向关系，重试读回该关系避免重复生成。
- 旧删除是物理删除，不存在可恢复墓碑。新字段 `deletedAt` 面向未来；不能把旧快照里没出现的 ID 擅自标记删除。
- `todo_schedule` 的 state、trigger_at、item_revision 是私有调度状态，不能放进开放文件；`snoozeUntil` 只保存提醒意图，不等于通知已安排成功。
- `source.origin/revision/sha256/complete` 需要 B2 在同一一致读取中取证，而非 codec 自行证实；不能用限额 `listItems()` 对账或仅以时间戳判定覆盖。
- 真实旧业务允许跨清单 parent；现 codec 将其识别为 `CROSS_LIST_PARENT` 并阻止自动 cutover，保留旧库，不静默改变归属。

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
