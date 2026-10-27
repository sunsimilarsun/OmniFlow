# 04 · B07 Trace Privacy 接续记录

更新时间：2026-10-27 13:19（UTC+08:00）  
状态：**已有源码：是 / 已接入现有内容详情删除入口：是 / 远端静态核对：是 / Flutter 自动测试与 Android 构建：未执行 / 实机：未执行**

## 本轮基线与协作

- 基线 `main`：`76fd7bce232cd368e1d223a244f20cdaa72783ac`，合入过 PR #71（旧 B07 #69 为历史来源）。
- 本轮独立分支：`feature/r2-b07-trace-privacy-20261027`。
- Draft PR：[ #78 ](https://github.com/sunsimilarsun/OmniFlow/pull/78)，目标为 `main`，本轮没有合并。
- 最近**功能和测试源码**提交：`cb6896b517bed71ab7abd76a015d1972a1b146f4`。
- 开工时 `AGENTS.md` 已查，`docs/dev_handoffs/` 不存在；因此在本分支创建本文件。无需覆盖旧 PR、工作树或集成分支。

## 第一可交付切片：用户确认后的 B07 源清理

1. `lib/src/content/content_library_page.dart`（与 B05 共享的唯一入口）：用户点击删除时显式查询关联 AI 快照数、关联聊天数及已另存文稿数，展示“源删除 + 清理关联快照/整段关联对话 + 保留独立文稿”策略；取消不提交 B05 删除。仅在 `ContentMutation.deleted == true` 时调用清理；若清理失败则显示**来源已删除、AI 清理未完成**，保留原 B05 idempotency key 和参数供 `ContentWriteService.recover` 查回执后重试，不生成新删除命令。
2. `lib/src/ai/ai_trace_privacy.dart`：基于现有 SharedPreferences 原始记录做源作用域核查和清理，包含 `AiTraceRun` 快照、输出，以及所有具有 `content:<itemId>:...` / `content_snapshot` 引用的整段 AI Chat 会话（包括可能复述正文的后续消息）。清理后读取**未经过展示过滤的真实持久数据**确认不再有该源记录；返回本次删除数及已另存文稿保留数。无归属的损坏记录导致失败而不是假称清理。
3. `lib/src/ai/ai_source_purge_guard.dart`：以 B05 `itemId` 为键记录持久化删除标记；不存正文、API 凭据或另起数据库 schema。
4. `lib/src/ai/ai_trace_run.dart` 和 `lib/src/ai/ai_history_store.dart`：读取/写入时尊重删除标记；记录保存前和异步保存后核对，避免晚到 SSE 结果或旧控制器继续把被清除的来源持久化；历史读取不展示已标记的会话。
5. **保留**：B05 已另存的 AI 文稿、其后续人工编辑及非目标来源内容。没有触发 B05 产物级联删除，没有另建 Room schema，未更改 Credentials/Router/Host/Media3/B09。

## 文件清单与协作

- B07：`lib/src/ai/ai_source_purge_guard.dart`（新增）、`lib/src/ai/ai_trace_privacy.dart`（新增）、`lib/src/ai/ai_trace_run.dart`、`lib/src/ai/ai_history_store.dart`。
- B05 共享接线：`lib/src/content/content_library_page.dart`；B05 所有者需审查删除回执/软删除语义。
- 测试源码：`test/ai_trace_privacy_test.dart`、`test/ai_trace_privacy_ui_test.dart`（新增）；`test/content_library_ui_test.dart` 加入 SharedPreferences 测试隔离。
- 接口/schema：复用 B05 v1 `delete` 和 `receipt`，没有新增 native bridge 方法、DAO 或数据库迁移；B07 新增的是内部 Flutter 本地清理服务与标记。
- 与其他对话潜在冲突文件：`lib/src/content/content_library_page.dart`；建议集成负责人单独核对这一个文件与 B05 后续 PR。

## 实际执行、证据与验证边界

- 通过 GitHub 读取最新 main/AGENTS/原 #69/合入 #71、文件源代码和远端 diff，并以独立分支推送所有代码/测试。PR #78 已创建为 Draft。
- 远端内容静态契约检查 **7/7 断言通过**，核对源删除回执门控、清理源/聊天、写保护、保留文稿说明、测试源码覆盖名称。PR diff 检查 **8 个目标文件**，新增行无尾部空格；无原生 Room/schema 变更、无明显密钥文本。**这些不是 Dart 编译或逻辑测试执行。**
- 本执行容器：`flutter analyze --no-fatal-infos` 调用返回 `flutter: command not found`；`dart --version` 返回 `dart: command not found`；无可用 Flutter/Dart/Android SDK 与已检出的私库本地工作树。故 `flutter test`、Gradle JUnit、Room 迁移、APK 未运行；提交的 Flutter 测试源码未获得执行通过证据。
- [Actions run #40454506406](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40454506406) 对本分支代码提交显示 `android` failure，但 **steps=[]**，`profile` skipped；在 Runner 分配/checkout/编译之前终止，**不属于 Flutter/Gradle 源码测试失败，也不算测试通过**。
- 真实授权模型 API、停止 SSE 并发、Android 重启后持久化、覆盖安装、历史回执恢复及物理设备验证：**未执行**。

## 明确风险与未完成项

1. B05 `ContentRepository.delete` 采用 Room tombstone，当前不物理清空正文 blob；本切片只保证操作后的 B07 关联记录清理，不能宣称数据库文件、系统备份、导出副本已彻底擦除。
2. B05 native delete 真实提交与 B07 首次写入清理标记之间仍有**进程退出时间窗**；如果此时崩溃且源已从列表消失，现有页面上的“原回执重试”无法重新出现。下一轮需要 B05 协调的**删除前持久意图 + 回执查证 + 冷启动后显式入口恢复**，而不是依赖内存回调。
3. B05 其他删除入口目前不会自动发出统一跨模块事件；本轮只对 `ContentDetailPage` 接线。需要 B05 统一删除事件/契约，再接所有来源路径，不另建 Room schema。
4. 聊天若有人手动复制了正文、却没有 `content_snapshot` 的引用身份，无法可靠自动归属；保留的独立 AI 文稿可能含原文引用。需在 UX 和备份策略中明确。
5. 当前远端代码尚缺真实 Dart 分析、Widget/单元测试和 Android 设备通过证据；PR 不得由静态检查直接转为 Ready。

## 下一轮第一步

1. 在具有 Flutter/Android SDK 的工作树上从 PR #78 的当前 HEAD 开始，实际执行：
   `flutter analyze --no-fatal-infos`；
   `flutter test test/ai_trace_privacy_test.dart test/ai_trace_privacy_ui_test.dart test/content_library_ui_test.dart test/ai_trace_run_test.dart test/ai_content_process_page_test.dart test/ai_chat_controller_test.dart`；
   `(cd android && ./gradlew :app:testDebugUnitTest --no-daemon)`。
2. 对失败用例修复根因并推送到**同一 Draft PR**；随后与 B05 协作，在删除请求**之前**持久记录 source ID + B05 idempotency key（不含正文），在回执确认为 deleted 时恢复 B07 清理，以关闭进程死亡窗口。补断电/崩溃重试测试；检验删除源只清理对应对话而不会误删人工编辑产物。
3. 同步设计 Room tombstone 正文擦除与 Android Auto Backup/还原策略；不得用当前 B07 清理回执代替全应用的物理擦除证明。

本次交接文档提交 SHA 请以本 PR 的后续 HEAD 和本轮最终回复为准；不在本文件自引用。
