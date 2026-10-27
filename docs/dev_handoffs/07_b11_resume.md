# B11 · 最小待继续与可恢复任务检查点 · 接续记录

更新时间：2026-10-27 14:06（UTC+08:00）
状态：**源码已提交：是；真实 B07 入口已接线：是；Flutter/Android 测试或构建通过：否；Android 实机验证：否。**

## 基线与 PR

- 本轮基线 main HEAD：76fd7bce232cd368e1d223a244f20cdaa72783ac。
- 独立分支：feature/r2-b11-resume-20261027（从该 main SHA 创建，只提交本任务分支）。
- 独立 Draft PR：[PR #80](https://github.com/sunsimilarsun/OmniFlow/pull/80)，目标 main；未合并。
- 最近本轮功能/测试提交：50ec07bd7ce36e9b2adf05a014dec842cc3f8ab7（恢复页安全凭据接线修复）。
- 已检查 AGENTS.md；真实 APK 交付须核验 workflow 上传步骤及工件，本轮没有 APK。
- 并行 PR：#78 B07 来源删除与隐私；#75 B05 Inbox；#76 B09 上下文动作。需总控顺序集成。

## 本轮已实现

1. 新增 lib/src/workflows/operation_checkpoint.dart。
   - OperationCheckpoint schema v1：operationId、B05 来源 itemId/revision/bodyHash、B07 traceRunId、阶段、既有产物 refs、有限失败码、更新时间，以及固定的 explicit-user-confirmation 策略。
   - 不复制 B05 正文、B07 快照/输出，不保存模型凭据、原始网络异常、B09 已批准 ActionApproval；所有检查点均不可自行重新发送 HTTP/Intent。
   - OperationCheckpointStore：SharedPreferencesAsync 逐键记录，容量默认 64。只在不足时清理最早的 complete/cancelled **索引**；未完成或损坏数据不擅删。Flutter isolate 内写入串行化，坏记录与其他记录隔离，未知版本拒绝覆盖以便将来显式迁移（本模块此前没有需实际迁移的旧 schema）。
   - CheckpointingAiTraceRunStore 先写原有 B07 run 再写检查点索引；索引失败不回滚主数据或假报 AI API 失败。已持久化 running 状态在重新读取时识别为 interrupted。同一 run 不能被旧 running/prepared 写回到完成后的阶段。
   - AiResumePolicy.inspect：核对 B05 bodyHash、itemId 与 UTF-16 片段是否一致；仅 metadata revision 变化不要求重选正文。

2. 小范围修改 lib/src/pages/ai_content_process_page.dart。
   - B07 默认运行存储接入检查点 adapter。不会改变 B07 SSE、ContentClient、Room 或 B09 执行器。
   - AiTraceSnapshotPage 在 prepared/interrupted/failed 时显示「继续处理」；点击后重读 B07 run 与 B05 当前正文，并保存最小检查点。来源一致时预填上次范围与模板，正文变化则从当前正文重新选范围。
   - 从历史记录恢复时，新的 B07 处理页仍注入已有 SecureAiCredentialAdapter，复用 B06 加密凭据，不会退化为“只能重新输入 API Key”的内存会话。
   - 页面允许查看先前部分结果，不覆盖旧 run；继续时创建全新 run，仍必须经过原 B07 外发预览、来源再次复核、用户点击「确认并发送」。没有自动重发或自动创建 B05 产物。
   - 显式删除 trace 时，尝试一并删除相应 B11 指针。

3. 新增自动化测试**源码**（不等于执行通过）：
   - test/operation_checkpoint_test.dart：重启恢复、并发/幂等、容量与损坏、输入过期、外部未知结果不自动重放、原 run/部分输出保护。
   - test/ai_manual_resume_test.dart：旧输出保留、手动点击及确认前不发请求、确认后独立 run、原文变化重新选择、不重复 B05 另存。

## 本轮实际执行与证据

- GitHub compare main...feature/r2-b11-resume-20261027：首次代码比较仅 4 个文件（新工作流和两份新测试，加 B07 页面小修改）；没有触碰 B05 Room schema、B09 执行器、Media3、Home/Router、Manifest 或 bootstrap。
- PR GitHub Actions [run #40458566380](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40458566380)：android job 122037519601 报 failure，实际 steps=[]；profile 为 skipped。后续交接提交的 [run #40459210498](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40459210498) 也失败，android job 122039570237 的 steps=[]；同样没有进入源码步骤。这是**步骤执行前阻塞**，没有任何 Flutter test/analyze/Gradle/APK 源码执行结论。
- 本次执行容器检查 command -v dart/flutter 均不存在；git ls-remote 私库失败（不能解析 github.com）；没有本地可用 Flutter 工作树。通过已授权 GitHub 连接器把各源码/测试提交直接写入远端独立分支。
- **未执行** Flutter test、Flutter analyze、APK 构建、Gradle/Room、真实 API 请求或 Android 设备重启/覆盖安装。没有 APK 工件。静态文件检查和新增测试文件不能冒充测试通过。

在有 Flutter 3.35.7 / Dart 3.9.2 的环境应依次运行：

    flutter pub get
    flutter test test/operation_checkpoint_test.dart test/ai_manual_resume_test.dart
    flutter test test/ai_trace_run_test.dart test/ai_content_process_page_test.dart test/ai_trace_artifact_writer_test.dart
    flutter analyze --no-fatal-infos
    flutter test
    flutter build apk --debug

这些是后续命令，**不是本轮已执行结果**。

## 风险 / 冲突 / 遗留

- 多实例互斥只覆盖同 Flutter isolate，不是跨进程数据库事务。存储损坏、Android 重启/覆盖安装和系统备份恢复均未验证。
- B07 trace 本身含用户正文快照，本次 B11 只存指针。并行 #78 的来源删除级联**尚未接入 B11 指针清理**；总控集成应补来源删除后的 B11 同步清理并做隐私验收，不得假定已经完成。
- B07 SSE 不保证每个流式 token 都持久化；硬杀进程会丢最后尚在 RAM 的增量，B11 只能恢复已写入 B07 存储的部分产物。
- 尚未开发第二切片的全局待继续列表、第三切片的三个有界模板，未接 B09 待确认计划与 Media3。不得保存/重放 B09 失效授权，Intent 未知结果需人工核对。
- 本轮仅有一个待集成共享源文件：lib/src/pages/ai_content_process_page.dart。未在用户本地建立真正 worktree（当前只具备远端授权提交），旧功能分支均保留。

## 下一轮第一步

在有 Flutter 工具链的独立工作树首先执行：
    flutter test test/operation_checkpoint_test.dart test/ai_manual_resume_test.dart

针对实际失败审查 OperationCheckpointStore._locked 与 AiTraceSnapshotPage._manualResume，然后运行 B07 回归、analyze，并与 #78 所在分支统一来源删除语义。不得自行合并 main。

本次交接文档的最终提交 HEAD SHA 在 PR 与本轮回复另记，不在文件内自引用。
