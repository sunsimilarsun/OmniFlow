# B10 P1: 原生 Router → AI 聊天／动作审阅入口（2026-10-28）

## 基线与所有权
- 源基线 B10 `839af0361eb40c28dca731efe4daf73f26a6de34`，隔离分支 `fix/b10-router-ai-handoff-20261028`，目标 B10，非 main。
- B10 拥有共享原生 Router、Flutter 导航、聊天与动作入口；S07 只提供原有 `RouterAiHandoff.classify`，未创建第二个解析器或动作执行器。
- 本地未提交 `docs/ROADMAP.md` 未读取、未覆盖或推送。

## 本轮实际功能
1. Router 明确点击 AI，获得用户正在编辑的原文（至多 16000 UTF-16 单元且不可含 U+0000），打开原有 `MainActivity`，不会提前启动 Flutter/网络，也不发送或执行指令。
2. `WorkspaceDestination.AI_HANDOFF` / `ai_handoff` 与可选 `aiInput` 采用原 `WorkspaceLaunchMailbox` 版本 1、last-request-wins、ACK/失联重试，禁止非 AI 目标携带 AI 文本。
3. Flutter 使用 S07 确定性分类器：
   - ordinaryQuestion / 注入诱导 → `AiChatPage`，只预填编辑框，必须由用户点击“发送”；
   - knownCommand → `ActionHubPage(initialCommand)`，仍需显式解析、审阅、审批；
   - needsClarification → 同一动作审阅页供用户补充或修正，绝不直接运行。
   - 空文本 AI 点击 → 空白 AI Chat。
4. Native 新意图通过原 `WorkspaceBridge` 通道唤醒，精确请求内容随 `WorkspaceLaunch` 传入；不读剪贴板、不使用搜索结果代替用户输入、不重用历史审批。
5. 回归源码包含 Native mailbox 18 个场景、Dart typed envelope、latest-only ACK、纯分类路由、聊天不自动发送。

## 实际检查与边界
- 测试夹具修正：`test/workspace_launch_test.dart` 的超长字符串用 `List.filled(16001, 'x').join()` 构造，移除了 Dart 不支持的字符串乘法表达式。源码补交 `caae06cf12796c10e19d7cf05b0ec5ffe242b32d`；**未运行 Dart 测试**。
- 从 GitHub 回读的生产 `WorkspaceContract.kt` SHA `4d20877f1bc17ad308ad5e57b83f28436826b101` 与 `WorkspaceContractChecks.kt` SHA `042a541e6d9e97ef2bdc286fec98061e8225b58a` 完全匹配本地逐字节副本（`git hash-object`）。
- 用本机 Kotlin 1.9/JDK 21 **实际编译、运行这两个 SDK-independent 源文件**，18/18 检查通过。这不是 Android Gradle、Kotlin Android tests 或真机验收。
- GitHub 13 个源码文件回读、13/13 定向接线存在性检查通过（**静态核查**）。
- Flutter/Dart analyzer/test、Gradle/JUnit、APK、IME、低内存恢复、通知及真机：**NOT RUN**。不能将 B10 基线的 25 个 Flutter 失败标为修复。

- 自动触发的 Actions run `40623926902`：android job `122604229395` failure，但 steps=[]，profile skipped。没有真正执行构建或测试，不能作为 Kotlin/Dart 编译失败/成功的证据。

## 尚未实现，不能误报
- 跨进程、崩溃时的输入草稿 **持久提交/恢复**；此切片只使用内存导航邮箱与 Intent。不可宣称 exactly-once 或历史草稿可恢复。
- `RouterChatSendGate` 持久预留/回执以及安全凭据持久存储没有与 B07 完整接通。当前聊天需用户自行设置现有 API 配置，且 `AiChatPage` 默认无注入独立密钥保管器。
- `needsClarification` 当前打开可编辑的动作界面，并未自动弹出具体缺失字段清单。ActionHub 仍要求用户主动解析/审批。
- 不更改旧 Room/Preferences 业务权威、不自动重试发送、不读取后台屏幕内容、不执行任何未经审批 Android Intent。

## B10 后续验收
1. Flutter `test/workspace_launch_test.dart`、`test/router_ai_entry_test.dart`、`test/ai_chat_page_test.dart` 与现有 AI/Action 回归；全量 Flutter 25 失败须另行修复。
2. Android `WorkspaceContractTest`、Router/MainActivity 的 Host 构建和真机点击：冷/热启动、重复点击、中文 IME、旋转、返回、进程重建。
3. 再设计跨进程持久草稿、B07 消息已落盘回执及 B06 受控凭据接线，未经确认不得自动发送/执行。
4. 注意 PR #110 也触及 `RouterEntryActivity.kt`；由 B10 串行集成两项，再集中完整验收。
