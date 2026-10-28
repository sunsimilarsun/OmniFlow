# OmniFlow R1 · 删除退出业务入口与统一导航协议（2026-10-28）

> **独立 Draft 候选、未合入 B10/main。** 依赖 R0 PR #124 head `76f6e7b523db1cda199f9b5cbad85047f35c951d`。所有改动以 `refactor/r1-remove-legacy-interfaces-20261028` 实际代码为准；没有旧业务数据迁移或旧端 ABI 兼容要求。

## 目标与实际交付

**目标不是把所有旧代码一次性删除，而是把不可用的兼容入口从活跃调用图中彻底切断。** 保留用户仍需的 Router、Browser、Home、Todo、RSS、AI、新文件 Notes、S00 安全文件 IO、Media3。

### 1. 已实际删除的源文件

- `lib/src/pages/retired_mail_page.dart`、`lib/src/services/legacy_mail_retirement.dart`、`lib/src/widgets/mail_retirement_status.dart`
- 旧启动/清理测试 `test/legacy_mail_retirement_test.dart`、`tools/test_retire_mail_host.py`、`tools/test_mail_retirement_contract.py`
- `scripts/retire_mail_host.py`（旧 OAuth Host 回调清理工具）

新版本不再为已经放弃的邮箱业务执行启动后安全存储删除、不再展示邮箱退出页或 Home 邮件清理提示。没有枚举/清空共享凭据存储，也未修改用户文档、下载及 RSS 本地数据。

### 2. 唯一工作区导航信箱

- `native/android/MainActivity.kt`：`onNewIntent` 仅调用 `captureWorkspaceLaunch` 后发送无载荷 `workspaceLaunchUpdated`；不再按目标发送 `openInfoHubFromNative` / `openMailFromNative` 等多套回调。删除旧 `getWorkspaceDestination`、`updateHomeMail`、`retireLegacyMailSnapshot` RPC 和旧内容 ID Intent。
- `lib/src/workspace/workspace_bridge.dart`：仅通过 `getWorkspaceLaunch` 读取与 `ackWorkspaceLaunch` ACK；缺失原生信箱时明确 `unsupported`，**不会回退旧 Host 协议**。通知只负责唤醒待处理请求，导航由信箱载荷决定；新请求早于首帧时仍从信箱核对。
- `WorkspaceContract.kt` 与 `workspace_launch.dart`：删去 `RETIRED_MAIL`、`CONTENT_DETAIL` 目标和旧 `contentItemId` 身份字段。未知 `mail` / `content_detail` 返回 `unsupported`；Dart 明确拒绝任何旧 `contentItemId` 字段（包括 `null`）。原 Router AI 文本、鲜活单次发送许可与 Todo item ID 规则保留。
- `OmniHomeActivity`：只有 `todos` 目标能携带 Todo item ID 跳转；旧 B05 内容卡不被重解释为 Todo 或新 Note。

### 3. 去除 Todo 的第二条启动通道

- 删去 `TodoBridge.takeLaunchTarget`、`TodoClient.takeLaunchTarget`、`MainActivity.takeTodoLaunchTarget` 和对应临时状态。
- `TodosPage` 仅在 `initialItemId` 非空时主动读取该精确项；打开普通待办列表无需访问已废弃的方法，不会误弹出历史事项。
- `TodoReminders` 的系统 Intent 仍由 `MainActivity.todoItemIdFor()` 验证后放入 `WorkspaceLaunchMailbox`；通知重建/数据库本身未在此轮改写。

### 4. 构建和验收边界

- Windows/Linux bootstrap 均不再执行旧邮件 Host 清理脚本。新代码仍由原有生成脚本创建原生 Host；生成目录中残留的 `MailActions.kt` 可继续被清理，但不作为新版运行 API。
- 更新 `WorkspaceContractChecks`、Flutter `workspace_launch_test`、`workspace_navigation_test`、`rss_initial_lifecycle_test`，保留 RSS 冷启动、AI 原文、Todo 精确目标的测试覆盖；旧邮箱专属断言退出。
- 新增 `tools/test_r1_no_legacy_interfaces.py`：禁止上述接口/文件回流、校验模块化 R0 与新 Notes 设置入口仍存在。

## 实际执行的验证

1. **PASS，生产 Kotlin 精确 blob**：独立读取 GitHub 上 `native/android/WorkspaceContract.kt`，本地重建文本 `git hash-object` = **`898e910acbdb9e691bca4556fc8d57bc539361db`** 与 GitHub blob 一致。JDK21 / `kotlinc-jvm 1.9.0` 编译此生产文件和独立断言 Runner，**41/41 PASS**，涵盖新/未知路由、旧 mail/content 拒绝、Todo ID、AI 单次许可与字段隔离。**不是 Android/Flutter 编译。**
2. **PASS，仅静态源码检查**：从本分支远端重新读取核心 Native/Flutter/脚本，删除旧 RPC、无第二 Todo 通道和新信箱接线 **44/44 检查通过**（在随后两个测试小修前完成；最终静态门禁应再次运行）。
3. **已提交但 NOT_RUN**：Flutter widget tests、Robolectric/JUnit 原工程测试、Python `test_r1_no_legacy_interfaces.py` 与全套守卫；这些源码存在不等于执行。
4. **NOT_RUN**：Flutter analyze/test、Android Gradle/KAPT、签名 APK、真机/覆盖升级、SAF Provider、Home/Router/Browser 与系统通知场景。此前 R0 的 Actions 运行没有执行测试步骤，不能作为代码质量结论。

## 未解决与下一轮第一步

**重要：旧 Room B05 代码目前尚未物理删除。** `ContentBridge` 内部还创建新 `DocumentsWorkspaceBridge`；直接删掉 `ContentBridge` 会让全新的 Notes/S00 MethodChannel 失联。下一轮应先将新 `DocumentsWorkspaceBridge` 的独立生命周期接线至 `MainActivity`，检查所有现存 `ContentClient` 调用是否从可见入口可达，迁出为新文件 Notes/引用，然后删去旧 Room RPC、过时 DAO/导出迁移类和相应测试。

**合入门禁**：先在正确 Flutter/Android SDK 环境执行本分支全量测试，修复任何编译问题；再真机验证冷启动、warm `onNewIntent`、Lost ACK、Todo 通知精确跳转、AI 原文和 RSS 阅读，特别检验没有第二启动回执后不会漏事件。不要将本分支直接当已验收 APK。
