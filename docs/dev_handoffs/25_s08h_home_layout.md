# OmniFlow · Batch B / S08H Home 可移植布局与真实摘要交接

更新：2026-10-27。模块：S08-H，B1 独立 codec / DTO / 预检。**并非已完成 SAF 迁移或 Home UI 联动。**

## 1. 本轮已核对的真实基线

- 仓库 sunsimilarsun/OmniFlow，开始时 main 完整 SHA：ad958d2057d249be4ba738ac8f72ac4609b65bfb。
- AGENTS.md：APK 构建交付必须验证 GitHub Actions 上传工件，保留 3 天。本轮没有要求也没有执行 APK 交付。
- PR #92 (S00) HEAD 11847d45a1a4201cd6adee4d9385c1fbf640ba25，base=main；PR #93 (S01) HEAD 424de40f8c669c5c9e4f885c0d1b7c85f6b6e346，base=S00；PR #94 为 Demo；PR #95 前置契约 HEAD a46894a83b364cd4255e5d08376c0ce1833efa88，base=main。核对时均为 Draft，均未合并。
- 已读取 PR #95 docs/batch_b 下 README、STORAGE_CONTRACT、MODULE_OWNERSHIP、UI_PARITY_v0171、MIGRATION_ACCEPTANCE、START_TASKS、task_manifest.v1.json。
- 已读取 main 的 HomeLayoutModel.kt、HomeLayoutStore.kt、HomeSnapshotStore.kt、HomeWidgetState / UI 与 R3 交接以及 Home Focus Dart、Info 快照。
- 核对时没有找到同范围 S08H 活跃分支或 PR；从 main 单独建立 feature/batch-b-s08h-home-layout-20261027。未改 main、PR #92/#93/#94/#95 及任何共享入口。

**旧权威状态（仍保留）：**

- Home v1：SharedPreferences omniflow_home_v1。
- Home v2/v3：noBackupFilesDir/omniflow_home_v2/layout.json；Widget 事务为 widget_journal.json，旧 v1 原始快照亦由 HomeLayoutStore 保存。
- Home 轻量数据：SharedPreferences omniflow_home_summary_v1；聚焦卡旧 wire v1，来自用户主动打开 Workspace 后的显式发布。
- 当前 Home 卡片类别 TODAY_TODO / NEXT_REMINDER / PINNED_MEMO；INFO 卡片已有本地 snapshot，但不是当前 HomeCardKind 类型。
- 旧逻辑原生 revision/CAS 与 Widget 回收队列没有变更或废弃，R3 原 Flutter Producer 尚没有证明 Todo/Memo/Info 全量真实失效事件已接线。

## 2. 已提交的 B1 源码及范围

代码实现 HEAD：fec1bee8b6daaebff0f7233aa6e97b9f9f5d4841（提交本交接前，GitHub PR 以之后最新 HEAD 为准）。

| 文件 | 本轮行为 |
| --- | --- |
| native/android/HomePortableLayout.kt | 严格可移植布局/卡片/受控 deep-link DTO、页面顺序和页面缩减保护、v1 与 v2/v3 纯预检、屏蔽设备 ID、跨时区日期 key |
| native/android/HomePortableLayoutJson.kt | Config/home-layout.json UTF-8 严格 JSON encode/decode，64 KiB 上限、未知字段及异常类型拒绝 |
| lib/src/workspace/portable_home_projection.dart | Memo/Todo/Info 原业务 ID、sourceGeneration、状态/摘要/错误/权限、complete snapshot reducer；即时删除与撤权清空预览 |
| native/android/test/HomePortableLayoutChecks.kt | 23 个命名 Kotlin 规则场景，仅测试源码 |
| native/android/test/HomePortableLayoutTest.kt | JUnit 入口测试源码 |
| test/portable_home_projection_test.dart | 12 个 Flutter 测试场景，仅测试源码 |

### Config/home-layout.json 候选格式（schemaVersion=1）

- root 仅允许 schemaVersion、sourceRevision、columns、showClock、activePageId、themeRef、fontRef、pages。
- pages 1–5，columns 3–6；page 由稳定 id 与有序 items 数组组成；同页最多 app 30 / widget 3 / card 6；页面/条目 ID 全局唯一，卡片业务来源不可重。
- app 元素只写 id、component、label、wasShortcut、binding；**不写用户 profile serial、shortcutId**。即使可还原 App 组件，也要求目标设备确认或重绑。
- widget 元素只写临时逻辑 slot ID、provider、heightDp、binding=needs_rebind/unsupported；绝不写 appWidgetId/widgetId/AppWidgetHostId、bindIntent、config/bind request、设备 userSerial、待回收队列。
- 原 v2/v3 的 widget.id 可能是 widget-41 这种本机 ID；候选转换一律使用 page.id + slot + provider 生成确定性占位 UUID，不使用系统 widgetId。纯 JSON 导入反而拒绝 widget-数字 形式，防止后续重导出泄漏。
- card 元素含 id、cardKind、source={module,nativeId,kind}、widthUnits、heightDp。支持 today_todo(todo/today/summary)、next_reminder(todo/next/summary)、pinned_memo(b05/原 UUID/note)、为 B10 保留 info_source(info/源 ID/source)；不使用 SQLite local row 或 SAF documentId 作为实体身份。
- themeRef/fontRef 从当前旧 Home 无法导出自定义值，因此 B1 使用 system；如果之后出现稳定主题源，B10 按合法引用格式接线，不能猜测或拿设备私有资源句柄导出。
- sourceRevision 仅作旧布局快照来源证据；**不是 SAF 文件权威版本**。
- 直接删除含 Widget 或任意条目的末尾页面会拒绝；不自动回收系统 Widget，也不调用系统绑定 Intent。

### 摘要与失效规则

- SourceRef 只接受 b05/note、todo/summary 或 todo/item、info/source 的受控业务身份。业务生产者维护单调 sourceGeneration。
- HomePortableProjectionIndex.replaceSource 只接受 complete=true 的来源快照，sourceGeneration 必须增加；被省略旧实体同步变为 missing 且清空文字/数量。部分来源扫描直接拒绝覆盖。
- invalidateItem / invalidateSource 即时按 deleted、permission_lost、missing、unsupported、error 清除 title/excerpt/count。已有 generation 的旧生产者回放不能重新变成 ready；更高 generation 的真实恢复才能重新显示。
- 此 reducer 是**内存 DTO/适配规则**，**不是**已接线的持久 native Home 快照 writer。24h TTL 仍存在于旧 HomeFocusSummary；B10 必须让真实来源事件同步覆盖或撤销旧 SharedPreferences 投影，并在重启时执行 generation/permission 栅栏，不能只等 TTL。
- 日期 helper 从时间戳按指定 IANA 时区计算日期，不存静态“今天”标签；使用 Java Calendar/TimeZone 避免引入 Android API 26 的 java.time 依赖。

## 3. 数据完整性与不变项

- v1 使用现有 HomeLegacyMigration.migrate 的合法化结果，只做候选转换，不改原 SharedPreferences、v1 snapshot 或任何 Widget 事务。
- v2/v3 使用 HomeLayoutPolicy.validate 检查旧来源，保留页 ID、app id、聚焦卡 id、原 memo item_id、卡片顺序/大小、columns/clock。旧 Home 的 app/userSerial 与 Widget ID 仅留本机。
- 原 native Home 只有各类型相对顺序，导出跨类型 item order 是 pins → widgets → cards 的确定性次序；不能声称保留旧 UI 未表达的跨类型交错顺序。
- Widget slot 候选 ID 随旧原生 Widget 在不同页/位置移动可能变化。B2 真正启用前必须持久建立可移植逻辑 ID 与本机 binding 的映射，并提供显式 needs_rebind/unsupported UI；不能假称该占位 ID 可跨设备直接绑定。
- 原真实 Memo/Todo/Info 生产者与每个卡片的精确详情页不由本 B1 修改。next_reminder 当前只是聚合卡引用；待来源提供真实原生提醒/任务 ID 后由 B10 接其精确 deep-link。
- 开放文件目标是用户经 SAF 授权选择的 Documents/OmniFlow/Config/home-layout.json。**本轮没有创建、写入、导入、授权、扫描或激活该物理文件**，也没有擦除旧 Room、SQLite、私有 Home 缓存。
- 新源码没有 android Context、数据库/文件读写、网络或 Home 首帧入口调用；不改变启动成本。

## 4. 本轮已执行的检查与 NOT RUN

**实际执行**：
- GitHub latest-main SHA、AGENTS、4 个相关 Draft PR、所有 Batch B 前置契约、旧 Home layout/snapshot/Widget schema 和 R3 handoff 核对。
- 回读 GitHub 分支上新增 6 个代码/测试文件，进行静态字段/隐私规则源文本核对：识别到 23 个 Kotlin 场景和 12 个 Dart 场景；检查限字段 root schema、源身份白名单、原 widgetId/userSerial 不进入导出路径、64 KiB JSON 限额、无 Context/SAF 首帧读取、页面 Widget 缩减守卫、generation 栅栏、立即失效状态。**这是源文本检查，不是代码执行或编译通过证明。**

**NOT RUN**：Kotlin 编译、JUnit、Flutter test、Dart analyze、Gradle/Room、APK 构建/上传、设备安装、真实 AppWidget、SAF Provider、跨设备恢复、冷启动基准、B10 实际 UI 联动。按用户决策等待 S00–S09 与 B10 全部迁移代码完成后集中运行。

**特别集成依赖**：当前 bootstrap 的原生 Home 源/测试映射是显式清单；B1 未取得共享构建文件写锁。B10 必须将两个新 Kotlin production 文件及两个新 Kotlin test 文件加入 Host 同步清单，否则它们尚不参与 Android 编译/JUnit。

## 5. 门禁与 authority 状态

| 门禁 | 状态 | 证据/剩余 |
| --- | --- | --- |
| G0 源事实 | SOURCE_ONLY（源码已核对） | v1/v2/v3 旧持久字段、Widget journal 和 Source IDs 已查 |
| G1 codec | SOURCE_ONLY | 编解码 / 预检 / 失效模型与测试源码已经提交，真实 Kotlin/Dart 单测 NOT RUN |
| G2 SAF staging | BLOCKED | S00 PR #92 物理 writer、外部编辑版本/Provider 协议未冻结 |
| G3 file authority | BLOCKED | 未有 SAF hash 回读、独立重启、单一权威切换或旧写入冻结 |
| G4 Home UI | BLOCKED | B10 共享入口与 Todo/Memo/Info 真实 producer 未接 |
| G5 集中验收 | NOT_RUN | Flutter/Gradle/JUnit/APK/真机/Widget/SAF 待总控 |

**当前 authorityState=legacy_authority**。不得写 file_primary、已全量迁移、Home 实时同步成功。

## 6. 风险与下轮第一步

1. **S00**：冻结开放 Config 文件写入、读回/冲突与版本激活接口后，S08H 才能做 B2 的实际 workspace 文件持久化、重启对账与 rollback；旧布局保留。
2. **S04/S01/S05I**：协商 Todo/Memo/Info 增量/全量 complete snapshot、可靠 generation 与 deleted/permission_lost 事件；源撤权时必须同步使 native 旧投影不可显示（包括重启），未取得真实 producer 证据不可标 G4。
3. **S08H 下一轮第一步**：在 S00 接口稳定后建立独立 HomePortableFileAdapter 的 staged/verified 方案和设备 Widget 逻辑 slot 映射；不改 HomeLayoutStore 旧权威，不自行接共享首页。
4. **B10 唯一接线方**：将纯 Kotlin production/test 纳入 bootstrap；单一 Home 入口对接应用/Widget 重新绑定及 unsupported，处理精确 module+nativeId+kind 导航、完整 native summary 投影和冷启动回归。不能通过 24h TTL 代替删除清理。
5. 失败/冲突处理：保留旧 JSON、SharedPrefs、绑定日志、旧 B05/Todo/Info 记录及用户开放文件，绝不 destructive reset 或“最近覆盖”。源丢失/撤权、页面含 Widget、导入未知字段应明确显示状态/错误，不以“迁移成功”消除风险。

本文件是唯一 S08H 交接：docs/dev_handoffs/25_s08h_home_layout.md。
