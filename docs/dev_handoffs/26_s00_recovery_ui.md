# S00 · 256+ 历史分段 / 冲突恢复 Flutter 实际操作入口交接

**状态：UI/接口源码候选，未通过 Android 运行验收。**
本交接负责操作入口与 typed Flutter adapter；S00 的唯一 SAF writer、历史 epoch、恢复策略及源冻结契约仍在 PR #92，且不复制它们。

## 1. 实际基线、分支与并行冲突消解

- main 验证时：ad958d2057d249be4ba738ac8f72ac4609b65bfb。
- 源规范：AGENTS.md（Android APK 工件上传规则）；Batch B PR #95 的 STORAGE_CONTRACT、MODULE_OWNERSHIP、MIGRATION_ACCEPTANCE、UI_PARITY；S00 PR #92 的 docs/storage/S00_WORKSPACE_PORT_V1.md。
- 本接续最初从 S00 PR #92 HEAD 874eb8368c7138981cb4651b88d6c584e6d4511f 建立 feature/s00-recovery-workspace-ui-20261028。创建独立 Draft PR #108，目标 feature/s00-open-file-core-20261027（不是 main）。
- PR #92 在并行期间仍有新增提交，最新 base 需在 B10 合并前重新读取。PR #93 的旧基线存在 S00 DocumentsWorkspace.kt 版本分叉，必须人工串行三方合并。
- PR #106 为从旧 S00 HEAD 256a61f 研发的竞争性 History/g.../s... 设计，**已主动关闭、不合并**；它与 S00 PR #92 源冻结的 epochs/e000002 有格式/API 冲突。只使用 PR #92 的 canonical epoch 格式，不再建立另一套 256+ 历史。
- 既有 S00 的 frozen contract 为 protocolVersion=1、protocolFormat=omniflow.workspace-port.v1；共享 WorkspaceStorageContractV1 的12方法，且 G3 未通过。

## 2. 主线 S00 已有、由本轮真实复用的能力

- workspacePrepareNextEpoch：256 代满时显式准备 epoch 2、保留历史不截断，anchor 保留前一 head 全 SHA；最大512 epoch =131072 提交版本（大于此限制 fail-closed，不清理旧版本）。
- workspaceListArchive：单实体各 epoch 完整性摘要分页，limit 1–20、快照 hash 绑定 cursor。
- workspaceInspectRecovery：读出外部编辑冲突、可能孤儿/损坏 stage/marker/anchor、32 条限量异常、当前 SHA、pending 种类与建议动作。不能根据 mtime 选版本。
- workspacePreserveEvidence：explicit confirmed + 完整 observed SHA，创建不可变原始字节副本，源文件和旧库保留；它是证据保全，**不是内容采纳/冲突解决**。
- workspaceRestoreStable：仅在 stable 原路径不存在且 head/stage 经过验证时新建，绝不覆盖已有同名文件/部分写入。
- workspaceDismissPending：只允许 stage/evidence 旧私有 hint，要求用户确认和 pending 全 SHA；commit/archive/restore 意图不可直接丢弃。
- 所有成功消息经统一 S00 envelope 封装，authorityActivated=false、providerCasGuaranteed=false；错误按协议分组，不可自动重试。

## 3. 本轮真实代码与测试源码

| 路径 | 新增或修改 | 说明 |
| --- | --- | --- |
| lib/src/content/workspace_recovery_client.dart | 新增 | source-bound WorkspaceRecoveryTarget 和 typed Flutter adapter，严格检查协议版本和非权威回执，参数按现有 S00 bridge 发出；不存业务数据 |
| lib/src/content/workspace_recovery_page.dart | 新增 | 手动输入真实业务身份、按需只读检查、32项异常保全、源完整 SHA+用户确认、缺失稳定文件新建、512 epoch 分页、256代显式继续、stage/evidence 提示撤回；损坏归档枚举不阻止保全可读异常 |
| lib/src/content/documents_workspace_page.dart | 小改 | 用户文件页面提供显式高级维护入口，不影响 Router/Home 首帧 |
| test/workspace_recovery_client_test.dart | 新增测试源码 | 对照原生 frozen 12 方法签名：版本检查/权限错误/完整 SHA / 禁止旧审批和伪成功 / 提示撤回白名单 / archive cursor / 显式 confirmed 参数 |
| test/workspace_recovery_page_test.dart | 新增测试源码 | 页面首次渲染不读 SAF、检查只读、取消不写文件、用户确认后才调用 evidence 保全，再次读取真实 S00 回执 |

本轮无 Kotlin/Room/SAF writer 数据模型复制；没有修改 Android Manifest、构建脚本、native RouterEntryActivity、main、S01 PR #93 或 S00 原 PR #92。

## 4. 操作与失败语义

1. 从“用户文件 → 高级：冲突证据、孤儿文件与256+历史”进入；填写模块原生 ID、逻辑路径、源修订、来源完整 SHA、格式版本，所有字段必须来自已核对的业务来源，UI 不根据旧 Room 行号或 SAF documentId 生成身份。
2. 检查：通过 workspaceInspectRecovery + workspaceListArchive **仅按需运行**，展示权威 state、错误、异常/孤儿/损坏项目和分页历史。即使 archive 页因为链损坏而失败，仍显示 inspect 可核验候选，以便人工保全。
3. 操作：仅当原生结果暴露可行操作时展示按钮，分别作证据副本、stable 缺失新建、epoch rollover 或严格 stage/evidence pending 提示撤回。任何写入在 AlertDialog 显式确认后发给 S00。
4. 路径、来源 SHA、目标 head 或来源文件中途变化，全部按原生 STALE/CONFLICT/WRITE_UNCERTAIN 等错误显示，保留原文件、草稿和缓存。操作结束重新读取 S00 inspect；不把 response.state=archive_prepared/evidence_preserved 当作 G3 file_primary。
5. **尚不具备** source-owner 自动选择/预填、原文/两份版本可视 diff、自动三方合并、物理证据删除/压缩、跨进程 CAS、已删除源联动撤回及旧 Room 权威切换。高级页面只是一条可操作的安全恢复通道，不代表所有业务操作主界面已完成。

## 5. 验证与未完成

真正执行：读取 GitHub #92 的 WorkspaceFileEpochs、WorkspaceFileRecoveryPolicy、WorkspaceStorageContractV1、DocumentsWorkspaceBridge 与测试源码，对照 Dart 方法/参数；新增/修改源码写入独立 branch/PR，GitHub 回读与静态结构检查记录见本轮回复。

未运行：flutter analyze/test、Dart 运行、Gradle、JUnit、Room 升级、真实 SAF Provider/断电、APK、真机/并发外部编辑测试。用户决定批次 B + B10 全部代码完成后集中验收。只提交测试源码不等于 PASS。

验收门槛：G0 源事实已核对；G1 v1 codec/native 由 S00 #92 候选交付；G2 观察型 SAF 源码候选；G3 file-primary、旧 writer freeze、索引重建/跨模块事务未完成；G4 本页面接线是源码候选；G5 运行测试 NOT RUN。

下一轮第一步：B10 在包含 #92 最新 S00 epoch/stable 恢复的工作树中先合并此 Flutter-only PR #108，再执行实际 Flutter analyzer/test 与 Kotlin/JUnit/Provider crash/外部编辑测试；把 S01 #93 对旧 DocumentsWorkspace 的差异逐项人工三方合并。任何失败维持 Draft/旧库权威，不允许自动删除历史。
