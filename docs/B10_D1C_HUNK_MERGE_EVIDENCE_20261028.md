# B10 D1c · 增删行整段人工选版与外部证据核验（2026-10-28）

## 1. 实际开发基线

- 上游：PR #114（generation 2+）→ #115（外部原始字节保全/独立复制）→ #116（编辑前可信基准/两路差异）→ #117（安全 YAML 与等行数逐行选版）。本轮基于 #117 的准确 HEAD `7ad2d640253285919d509d74fa88a14cdf2c3d4f`，单独在 `codex/b10-d1c-hunk-merge-evidence-20261028` 开发。
- 没有更改 `main`、B10 集成分支、上游任何 Draft PR 的 head，也没有迁移、清理或切换旧 B05 Room 数据权威。
- 全部文件操作仍复用唯一 DocumentsWorkspace/S00 SAF 授权/校验层；合并内容仅生成给用户复核的**独立新 NOTE 草稿**，不覆盖原 stable Markdown、原 Room NOTE、历史基准或外部快照。

## 2. 用户功能

### A. 完整增删行块审阅

新 `native/android/content/ExternalNoteManualHunkMerge.kt`，固定只读格式 `omniflow.external-manual-hunk-merge.v1`。与此前等行数、逐行一一对应的 v1 策略并行，只有老方案不支持的结构变化时才提供整段选版。

以**三份文本中均出现且在各自只出现一次、顺序单调一致**的文本行为稳定锚点；锚点之间为一段完整的基准/Room/外部内容。每一段若有任何区别，用户必须明确选取 BASE、ROOM、EXTERNAL 的**整段完整内容**。重复/moved/歧义行不能伪装成稳定锚点，复杂区间要么收成较大且明确展示的整体候选，要么因超限拒绝；不做无冲突自动合并、非交叉证明或拆行猜测。

协议边界：每份≤18,000字符且≤160行；最多20个变化块、每个分支块≤36行，空白或超过 B05 内容容量拒绝输出。预览和确认都以已验证基准、SAF 外部快照、真实 Room 事务内容重新构建。原生回执 `canAutoMerge=false`、`canOverwriteOriginal=false`，确认后依然不会修改原 NOTE 或外部文件。客户端重新校验 SHA、review token、预览/确认正文一致才会使用既有 ContentClient.create 的稳定幂等键创建一条新 B05 NOTE；未知回执继续查询原请求。

### B. 外部文件证据核对入口

用户可以在 D1c 外部 Markdown 审阅页明确点击「检查已保全的外部快照与中断记录」，调用已有 S00 `inspectExternalNoteSnapshots` 作**只读**盘点。显示文件名、校验状态、完整/损坏、中断 pending、超出16份单次核验上限；不会自动创建/覆盖/删除/导入任何证据。

只有文件名/UUID/完整SHA/回读哈希均符合约束的已保全 .md 快照，才显示可点击的「核对并审阅」，且进一步调用既有 `inspectExternalNoteImport`；若用户的当前稳定 .md 已经再次变化，原生会拒绝旧快照的“当前来源一致”声明，界面给出漂移错误。损坏、pending、歧义、权限失效都保持原样，需后续独立恢复流程；此入口绝不宣称已完成实际恢复。

## 3. 文件和测试

| 模块 | 变更 |
| --- | --- |
| `ExternalNoteManualHunkMerge.kt` | 新增严格有界的共同锚点算法和纯手动整段选择 |
| `DocumentsWorkspace.kt`、`DocumentsWorkspaceBridge.kt` | 在已有核验结果中增加 `manualHunkPlan`，实现 `composeReviewedExternalHunkMerge`，复用原 worker/Room/SAF 阅读器 |
| `documents_workspace_client.dart`、`external_note_review_page.dart` | 添加 hunk preview/commit 客户端方法与显示，增加外部证据 read-only 盘点、清楚的失败文案 |
| `OpenFileRevisionPolicyTest.kt` | 新增插入/删除、重复锚点、CRLF、漏选、过限、固定随机种子150组 JUnit 测试源码 |
| `WorkspaceGroupIoTest.kt` | 新增真正对接模拟DocumentsProvider + Room的插入/删除/快照 inventory 测试及中断文件只读保全测试源码 |
| `external_note_review_page_test.dart` | 新增 hunk 全选/预览/确认/回执漂移拒绝、只读历史 inventory、损坏 pending 禁止提升的 Widget 测试源码 |

测试真实性：

- **PASS（实际执行，限纯策略）：** GitHub 生产文件 `native/android/content/ExternalNoteManualHunkMerge.kt` blob SHA `fbb3d839fe441d7b95df4a3879acc607593e2de6`，与本地 `git hash-object` 完全一致；运行 `kotlinc-jvm 1.9.0` / JDK21，使用仅模拟 ContentContract.MAX_BODY_BYTES 的同形桩编译真实策略源码，并运行 **3,384/3,384** 条断言（其中1120个eligible随机三方变更样例，每例独立核对 BASE/ROOM/EXTERNAL 完整重建）。此执行没有 Android/Room/SAF/Flutter，不可当作整套工程验收。
- **已提交源码，NOT_RUN：** 所有新 JUnit/模拟Provider、Flutter Widget 测试；真实 Android Gradle/KAPT/JUnit、Flutter analyze/test、Python完整守卫、APK 构建签名、真机外部编辑器、撤权/进程中断/覆盖升级。过去 PR #113–#117 的计数不得记入本轮完整回归。
- 云端 Actions 是否成功必须按本 PR 当前 HEAD 实际确认；未看到 artifact 时不得写“可下载”。

## 4. 风险与下一步

- 锚点之间如果两侧都发生变化，整块只采用用户选择的**单个**分支。另一侧在本块里的修改可能不会被纳入新草稿，界面明确展示三份完整块内容，且全部原文件仍保留。不能把它宣传为自动合并或无损双向吸收。
- 尚未支持可信跨进程 SAF CAS、整文件物理事务、恶意外部文件签名或任意旧 YAML 身份字段导入；旧 B05 Room 继续唯一权威。
- 已保全但损坏/中断的旧快照只能盘点，不能凭原始 SHA 或私有 pending 自动修复/覆盖。不删除任何失败证据；需要 S09/S00 后续可操作的安全隔离新尝试与历史索引设计。
- 同笔记每次最多16个外部快照，2000目录项全局上限；到达上限拒绝继续，不对存量自动清理。独立 Primary note 和 Group 候选的外部编辑仍不在此功能接线范围。
- 下一轮第一步：在 Flutter3.35.7、Dart3.9.2、JDK17、Android SDK 环境，检出**本 PR 精确 SHA**，运行新增 Flutter/Android/Room/Provider 测试、全量 analyze/test、Python守卫及 APK 签名。修复实际失败后按 #114→#115→#116→#117→本PR 的依赖顺序审阅集成，真实 SAF/覆盖升级另设门禁；旧存储切源 D2 仍 BLOCKED。
