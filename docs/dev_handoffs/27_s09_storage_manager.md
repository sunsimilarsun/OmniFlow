# S09 · Storage Manager / Migration Status UI — Batch B1 handoff

日期：2026-10-27（UTC+08:00）  
状态：**B1 SOURCE_ONLY；已提交只读状态模型、局部 UI 与测试源码，未接真实 SAF Status Port；不代表 G4/G5 或主存储迁移完成。**

## 1. 执行时基线与所有权

- 仓库：sunsimilarsun/OmniFlow。
- 执行时 main：ad958d2057d249be4ba738ac8f72ac4609b65bfb。
- S00 Draft PR #92：feature/s00-open-file-core-20261027，HEAD 11847d45a1a4201cd6adee4d9385c1fbf640ba25；未冻结稳定 Markdown/SAF Provider Authority 与完整状态 Port。
- S01 Draft PR #93：feature/s01-markdown-file-catalog-20261027，HEAD 424de40f8c669c5c9e4f885c0d1b7c85f6b6e346；新增独立 file-primary notes，不等于旧 B05 Notes 已切换。
- Batch B 契约 Draft PR #95：docs/batch-b-preflight-v0171-20261027，HEAD a46894a83b364cd4255e5d08376c0ce1833efa88；已阅读 README、STORAGE_CONTRACT、MODULE_OWNERSHIP、UI_PARITY、MIGRATION_ACCEPTANCE、START_TASKS、task_manifest。
- v0.17.1 Demo PR #94 是 HTML/产品资料，不是 Android 真正实现。
- 本轮唯一独立分支：feature/batch-b-s09-storage-manager-20261027；精确从 main 上述 SHA 创建，Draft PR base 为 main。没有修改别人的分支或 main。
- 主线已包含 DocumentsWorkspacePage 和 DocumentsWorkspaceClient 的用户文件授权、导出及冲突界面。S09 不重建 SAF 服务，也不触碰 DocumentsWorkspace.kt、MainActivity、公共 Settings、S03 writer、Router 或 Room schema。

## 2. 已提交的 B1 切片

最后源码提交：4d7dbc58c813443e3af378bd9ed087d9f445a1f7。交接文档最终提交 SHA 与 Draft PR HEAD 以 GitHub 为准（避免文档自引用）。

| 文件 | 实际内容 |
| --- | --- |
| lib/src/storage/storage_manager_models.dart | StorageStatus、ModuleStorageStatus、MigrationAudit、MigrationReceipt、ConflictDescriptor、RecoveryPlan；权限、可用容量、两侧 Authority、索引、文件可打开性、G0–G5、错误/恢复阶段及 S03 complete/partial/invalid。未知计数为 null，而不是假 0。 |
| lib/src/storage/storage_manager_policy.dart | 目录授权、迁移预检、查看冲突、重建索引、恢复备份、导出 ZIP、回退的只读权限与用户确认要求；所有执行许可在 B1 恒为 false。 |
| lib/src/storage/storage_manager_page.dart | 可注入真实 reader 的只读页面、刷新与权限撤销/只读/未知/部分失败/冲突/恢复阶段展示；无 reader 不扫描 Documents、不显示示例计数。读取失败清除先前计数；撤权时标为历史回执；页面销毁后忽略迟到回调。 |
| test/storage_manager_models_test.dart | 6 项待执行 test：未知与 0、负数拒绝、不完整 file-primary 证明、外部文件 hash 变化、partial/invalid 备份、危险操作条件。 |
| test/storage_manager_page_test.dart | 8 项待执行 widget test：无 reader、未授权、刷新失败计数失效、只读、冲突/partial、撤权、损坏备份禁用恢复、销毁后迟到状态。 |

**范围限制：** StorageStatusReader 只是未来 B10/S00 可注入的 Dart 函数类型；不是已经存在的真实 StorageStatusPort。没有用户目录的隐式读取、第二套文件 writer、模拟成功回执、文件删除或数据恢复。正式 Settings 入口由 B10 负责。

**关键 fail-closed：** legacy_authority、staged、verified、activation_pending、file_primary、conflict、partial、tombstoned 分开。file-primary 宣称缺少稳定来源快照水位、关系闭包、旧写入冻结、独立文件读取、索引可重建、计数对账、零冲突中任何条件，UI 降成 partial。文件预期 hash 与实际 hash 不符升级为 conflict。G5 不因有文件回执就自动通过。S03 backup 的 complete/partial/invalid 单独呈现，未知不等于 0/成功。

## 3. 真实检查与 NOT RUN

本轮执行的事实：
1. 通过 GitHub 连接读取 main 全 SHA、AGENTS.md、4 个当时开放的 Draft PR、现有 Documents 相关实现、Batch B 7 份前置文件与 ownership，确认 main 尚无 S09 专属代码与同范围功能分支。
2. 建立自己的 feature 分支；GitHub Git tree/commit/ref API 提交并推送源码、测试源码与本 handoff；远端重新回读这 5 个源码文件。
3. 执行 **36/36 源码结构静态核对**：状态/DTO、完整来源证明、权限/冲突、禁用操作、无第二套 Provider、异步失效、测试场景、粗粒度括号平衡等。只是字符串/结构检查，**不是 Dart parser、analyzer、Flutter 测试或运行时正确性的证明**。
4. 与 main 比对，所有新变更仅落在 S09 拥有的 lib/src/storage/storage_manager_*、test/storage_manager_* 以及本 handoff。

**NOT RUN：** Dart/Flutter analyze、flutter test、JUnit/Kotlin、Gradle、Room 旧库升级、APK、真机/SAF Provider、真实备份 ZIP 验证、恢复读回、B10 集成和 G5。环境缺 Flutter/Dart 工具链；用户已要求 S00–S09+B10 代码齐备后集中验收。测试源码不能记为 PASS。

| Gate | S09 B1 状态 |
| --- | --- |
| G0 · 源码清单 | SOURCE_ONLY：主线、相关 PR、Documents 与历史存储现状已核对 |
| G1 · 独立 codec/schema | SOURCE_ONLY：S09 DTO/守卫已建立；S01–S08 的格式与回执尚未合流 |
| G2 · SAF staging | BLOCKED：真实模块化状态 Port 与 Provider 语义未冻结；S09 不写 SAF |
| G3 · file Authority | BLOCKED：旧业务写冻结、稳定文件、完整关联与恢复尚未验证 |
| G4 · 真实 UI 接线 | SOURCE_ONLY：页面源码可供注入，但未由 B10 接入 Settings 或真实后端 |
| G5 · 集中执行验收 | NOT_RUN：Flutter/Android/设备全套未运行 |

## 4. 数据安全、风险、待办与下一轮第一步

- 未碰旧 Room omniflow_content_v1.db、Todo SQLite、私有偏好或任何用户文件；不创建业务新 ID，不代替 owner+sourceKey、原业务 revision/hash、关联或墓碑。所有冲突保留双方的版本/hash 和逻辑路径，不按时间戳选择覆盖。撤权与只读 Provider 不自动修复、删除或生成“已完成”回执。
- 本轮没有能力查询实时文件数、磁盘容量及模块计数；这些必须来自 S00/各领域 owner 的一致性扫描。旧版本候选/私有索引、单个文件存在均不能推断全量迁移。
- 没有敏感 API Key、Cookie、已批准系统动作、签名媒体 URL、DownloadIndex 的读取或导出逻辑。
- 风险：未执行 Dart analyzer/Flutter widget 测试，可能存在编译、布局与异步测试问题；Provider 可写性、外部编辑/非原子提交、ZIP 实体完整性尚无真机证据。
- **B2 阻塞契约**：S00 owner 提供真实授权/Capabilities/Authority/Conflict 状态 Port；S01–S08 owner 提供完整 MigrationReceipt/MigrationAudit（来源快照水位与计数闭包）；S03 owner 提供实际 complete/partial dry-run 与 restore plan；B10 串行接 Settings 二级入口并管理安全执行器。
- **下一轮第一步**：重新读取远端 main/#92/#93/S03/领域分支，核对有无可用且已冻结的真实状态接口；只在 S09 自有新文件里增加严格 reader→DTO 适配与未知/撤权/冲突测试。不猜测 S00 协议字段；未完成双侧预检和用户确认前，恢复/回退/覆盖永远保持禁用。
