# B10 B2 首轮集成与测试修复 · 2026-10-28

**基线**：B10 `839af0361eb40c28dca731efe4daf73f26a6de34`。**本轮分支**：`integration/b10-b2-verified-candidate-20261028`，待 B10 总控验收，绝不直接修改 `main` 或原本地未提交 `docs/ROADMAP.md`。本报告内容均以对应 GitHub 已提交代码为准。

## 已提交实际修改

| 来源／问题 | 代码接线／修复 | 重要边界 |
| --- | --- | --- |
| PR #110 | Flutter 已有 `showSourceLabels` 选项落入设置；原生 Router + Browser 实际按同一持久偏好渲染来源文字或纯图标，并保留无障碍描述和目标 ID | 不另建浏览器偏好，不更改指定 App 失败行为 |
| PR #111 | 原生 Router AI 按钮从占位提示改为已存在 Flutter Host `ai_handoff`；复用 S07 `RouterAiHandoff` 分类、B09 动作审阅页及 B07 聊天预填 | 不自动发送聊天、不自动解析执行动作；Intent 不存储持久草稿 |
| B10 手工合流 | 处理两条来源 PR 唯一共享冲突 `native/android/RouterEntryActivity.kt`，保留两者功能 | 不把两份 Source PR 直接合进 `main` |
| P0 静态守卫 | 修正 5 个过时 Python 断言（B3.2b、M01、SavedReuse、NativeHost、static_check）。逐条定位到当前 `PlaybackSessionOwner`、PROCESS_TEXT Host 和已退出邮箱的实际工作区 | 依然严格检查严格离线无网络回退、下载不重复入队、只暴露 PROCESS_TEXT、单原生 Router |
| P0 AI widget 测试 | 用最多 30 次有限 Flutter fake-async pump 替换流式启动 `await api.started.future` 的无限等待，缺失事件会产生直接断言失败 | 不是伪造流式成功，也没有删除断言 |

## 当前可信证据

- Kotlin 1.9 / JDK21：与 GitHub blob SHA 完全一致的独立 `SearchUiContract.kt` + `SearchUiContractChecks.kt` **32/32 实际编译执行通过**；`WorkspaceContract.kt` + `WorkspaceContractChecks.kt` **18/18 实际编译执行通过**。这个证据仅涵盖无 Android SDK 依赖的纯 Kotlin 契约。
- 对新旧媒体、Flutter Host、输入路由和 5 个守卫的 **16/16 定向源码语义/标记检查匹配**。这些是静态核对，并非执行原有 Python 脚本。
- 先前 PR #110/#111 自动 Actions run 分别为 `40623916769` / `40623926902`，android job 返回 **steps=[]**，无 Android 编译或测试开始的证据。合流分支不能沿用这些运行记录当作成功验收。

**仍未运行**：Flutter `analyze` 和全量 `flutter test`（历史 B10 为 627 pass / 25 fail）；五个改过的 Python 守卫实际脚本；Android Gradle / Robolectric（历史缺 `android-all-instrumented-15-robolectric-12650502-i7.jar`）；完整 Debug APK、SAF Provider/外部修改、真机输入法/旋转/后台通知/升级测试。

## 总控下一次执行关卡

1. 对此 **同一候选 commit** 先运行 `python3 tools/static_check.py` 和修复的四个 `tools/verify_*.py`，出现真实失败按首个断言修复，不屏蔽检查。
2. `flutter analyze --no-pub --no-fatal-infos`；定向 `flutter test test/search_ui_preferences_test.dart test/workspace_launch_test.dart test/router_ai_entry_test.dart test/ai_chat_page_test.dart`；随后完整 `flutter test`。严格记录新通过/失败数量，不把 B10 历史失败当作新候选的结果。
3. `./gradlew :app:testDebugUnitTest`；核验真实 Robolectric 依赖已下载且业务断言进入。缺依赖时只报阻断。
4. 原生 Host/bootstrap 双平台、APK、Router→AI（空输入/问题/完整和不完整指令/双击/IME）、Browser/Router 共享来源显示和无障碍。
5. 旧 B05 Room / Todo SQLite 仍为权威；单实体文件迁移必须通过完整恢复链再切换写入主源。备份、Storage Manager、Home 真实数据仍未验收，不应因本轮 UI 接线宣称完成。

## 关联

- 原 B10 审计：`docs/B10_SYSTEM_AUDIT_20261028.md`
- 来源交接：`docs/dev_handoffs/27_b10_source_dock_labels.md`、`docs/dev_handoffs/28_b10_router_ai_entry.md`
- 来源 Draft：PR #110、PR #111，保留待 B10 合并后的回归判断。

**当前状态：INTEGRATED_SOURCE_CANDIDATE / G5 NOT RUN / legacy authority retained。**


## P0 后续测试隔离修复（同一集成候选分支）

以下为源测试夹具修复，并**未运行 Flutter**，不能计为解决了多少项全仓失败：

| 测试源文件 | 原因与修复 | 影响边界 |
| --- | --- | --- |
| `test/ai_trace_privacy_test.dart` | 测试只有旧版 `SharedPreferences.setMockInitialValues`，而 B07 存储使用 `SharedPreferencesAsync`。改为每例独立的 `InMemorySharedPreferencesAsync.empty()`、恢复之前平台实现，并新增隔离回归。 | 保留删除源、拒绝旧引用复活和坏记录预检断言 |
| `test/action_context_entry_test.dart` | `ContentDetailPage.initState` 创建 `AiTracePrivacyService()`，间接使用异步平台；增加同一异步内存存储夹具。 | 保留准确内容身份和版本变更阻断动作测试 |
| `test/ai_content_process_page_test.dart` | 跳至 `AiTraceSnapshotPage` 时默认 `OperationCheckpointStore()` 使用异步平台；增加隔离夹具。另将 `await api.emitted.future` 在 Widget fake-async 中改为有限 30 帧 pump，未启动会直接断言失败。 | 保留 AI 外发授权、源变化阻断和中断处理测试 |
| `test/ai_r3_draft_review_test.dart` | 同一 AI 历史/快照 UI 路径可能初始化异步 B11 检查点；增加隔离夹具。 | 保留外发审批与单独 B05 保存审阅 |

工程已经声明 `shared_preferences_platform_interface: ^2.4.2` 为 dev dependency，`pubspec.lock` 锁定 2.4.2；无需引入新依赖或手改 lock。本轮沿用现有 `test/ai_trace_privacy_ui_test.dart` 的异步 mock 模式，不修改生产持久化层，不更改安全策略。

相应源提交：`ecf077d`、`d49f4c5`、`f2e92ba`、`eeb23e0`。远端四个测试文件回读，19/19 针对新增夹具和旧断言的标记检查匹配，**仅为静态核对**。Kotlin 50/50 SDK-independent 契约已在本轮 Linux/JDK21 环境重新实际编译运行；与 Android 设备运行无关。

**验收优先顺序**：在 Flutter 3.35.7、Dart 3.9.2 与现有 lock 下先跑
`flutter test test/ai_trace_privacy_test.dart test/action_context_entry_test.dart test/ai_content_process_page_test.dart test/ai_r3_draft_review_test.dart test/ai_chat_page_test.dart`；失败逐条保留堆栈，不能将其全部归入偏好 mock；随后跑 `flutter test` 全量对照原 25 项清单。
