# B07-P1 可追溯 AI 内容处理（接续候选）

日期：2026-10-27  
基线：`feature/b05-content-ui-capture-20261027` / PR #61 HEAD `ee0bf16ffbafa87818704a0b9824744c945144d1`  
分支：`feature/b07-traceable-content-20261027`

> 本文记录本分支源码与验证边界，不等于 Android 设备验收。

## 首个用户闭环

内容库详情 →「AI 处理」→ 选择摘要/翻译与正文字符范围 → 查看真实外发预览（服务 origin、模型、模板版本、来源、正文 hash、精确文本快照）→ 明确确认 → 复用现有 `AiChatController` / Chat Completions SSE / 停止 / 历史 / B06 凭据 → 生成结果 → 通过 B05 `ContentWriteService` 幂等另存 → 从产物的 run 标签或本次页面打开「当次输入引用」。

长正文单次最多 12,000 字符；超过预算时不自动截断，必须明确选择范围。确认后发送前再次读取 B05 正文；正文 hash、片段内容、服务 origin 或模型任一变化都会取消本次发送并要求重新预览。

## 追溯记录

`AiTraceRun` 本地保存：

- `runId`；
- 来源 `itemId` / kind / revision；
- 实际外发的正文快照、字符范围、来源 `bodyHash`；
- Provider origin、模型、模板 ID/版本、时间；
- `prepared/running/complete/interrupted/failed` 状态；
- 模型产物、另存后的 B05 artifact itemId，以及是否为不完整产物。

凭据、Authorization header 和请求异常原文不写入追溯记录。

引用复核只比较来源 `bodyHash`。收藏、标签、已读等导致 revision 变化但正文 hash 不变时，不标记摘要过期；正文 hash 改变时明确提示“需要复核”。引用一致也只表示输入可对照，不把模型结论标记为已外部核实。

## 另存语义

首版沿用 B05 v1 已有 `kind=ai_summary` 表示 AI 生成文本；摘要与翻译通过标题、标签和 run 记录区分，不修改 Room schema。产物：

- `bodyState=generated`；
- `bodyCoverage=full`（表示保存了当前模型产物全文）；
- `derived_from` 关系指向来源内容；
- tag 包含 `ai`、模板标识和 `ai-run-<runId>`；
- 停止/失败后若存在部分文本，允许用户明确另存，但标题与 tag 标为不完整。

B05 回执不确定时只复用原 idempotency key 查询/重试，不生成第二条假成功记录。

## 与其他任务的边界

- 不改 Room schema、ContentBridge、DAO、MainActivity、Router、Manifest、bootstrap 或 Gradle。
- 不建立第二个模型 HTTP 客户端；处理请求继续走现有 B07 `AiChatController` 与 `AiChatApi`。
- 不执行引用材料中的动作；B09 仍是唯一系统动作边界。
- `content_library_page.dart` 仅增加内容详情的显式 AI 入口与 run 引用入口，作为独立共享接线提交。

## 已知未收口项

1. B05 删除来源目前没有跨模块事件/统一删除回调，因此无法在来源删除事务中自动清除 B07 快照。本切片提供用户显式删除单次追溯记录；自动级联必须等待内容负责人给出统一删除策略，不能由 B07 私自改 Room schema。
2. 本切片不做 B10 资料包、多篇比较、行动项模板或 B12 记忆。
3. 真实第三方授权 API、Android 真机、覆盖安装与 Room 升级仍须实际环境验证；本地 Mock/环回测试不能替代这些证据。

## 适用测试

```bash
flutter test test/ai_trace_run_test.dart test/ai_content_process_page_test.dart
flutter test test/ai_chat_controller_test.dart test/content_client_test.dart test/content_write_test.dart
flutter analyze --no-fatal-infos
python3 -m unittest discover -s tools -p 'test_content_*.py' -v
(cd android && ./gradlew :app:testDebugUnitTest --no-daemon)
flutter build apk --debug
```

设备验证重点：真实保存文章→外发预览→真实流式摘要/翻译→停止/部分结果→另存→从内容库产物回看输入快照；随后仅切收藏/已读验证不触发过期，再编辑正文验证 `bodyHash` 变化触发复核提示。


## 第二轮可靠性优化（2026-10-27）

- 预览期互斥锁：重复点击不会开启两套正文读取/确认/生成流程，模型设置与模板选择在待确认阶段锁定。
- 预览展示**完整实际用户消息**（模板指令、引用包装、正文），不再只展示摘录；模板、目标语言、模型参数均先冻结，再传给 B07 原客户端。
- 外发前复核 B05 正文 hash、选中片段、来源标题和模型配置；只读/收藏/标签变化不触发正文过期。
- 预处理、持久化或生成阶段发生异常时，run 不继续假显示运行中；读回先前进程的 `running` run 会转换成 `interrupted`，保留已有文本。
- `AiTraceRunStore.listForSource` 仅在用户主动打开「本篇处理记录」时检索本模块存储，不在 Router/Home 启动时扫描；能够找回未另存的历史结果并手动删除对应快照。损坏/无法核对的引用不再显示成“已验证”。
- 统一 `AiTraceArtifactWriter`：先将 B05 幂等键写入 run，再调用 `ContentWriteService`；页面退出后从历史页重新打开时，如果已有幂等键就**先查询 receipt**，避免重复生成新键。B05 成功但 B07 最终状态写入失败时，也可继续使用原幂等键恢复。
- 失败或停止产生的部分结果，仍仅在用户明确点击后允许另存，生成的 artifact 会标记为不完整。
- 兼容上一版没有 `artifactWriteKey` 的 run JSON；不升级 Room schema 或 Flutter 依赖。

### 本轮新增/扩展测试源码

- `test/ai_content_process_page_test.dart`：完整用户消息与实际请求一致、预览锁、正文/标题变化时不外发、中断部分结果显式另存、原文 run 历史重新打开、历史页恢复产物。
- `test/ai_trace_run_test.dart`：进程重启后的旧 `running` 状态恢复。
- `test/ai_trace_artifact_writer_test.dart`：提交前持久化幂等身份、回执丢失后再打开优先查 receipt、部分产物标记。

### 尚未覆盖/必须如实保留的门槛

- 原始 B05 删除来源尚未提供统一跨模块级联事件；目前仅能在 B07 历史中显式删除单个输入快照。这不是“彻底删除”实现，不得自动将 B07 数据留存解释为用户同意。此处需要 B05 内容负责人定义统一删除语义和迁移/备份处理。
- `SharedPreferencesAsync` 用于 run 追溯记录，依照当前 B07 聊天历史的应用私有存储方案；尚未完成专门的备份排除/保留策略，含私密正文时必须先解决彻底删除与备份恢复路径，不能宣称隐私验收通过。
- 真实 HTTPS 授权请求、原生 Room 数据恢复、设备重启及同签名覆盖安装仍需在 Android 设备验收。
- CI 工作流 `android-apk.yml` 在首次 PR #69 的 run `40440232269` 及其一次失败 job 重跑时均出现 `android` job 0 steps、执行前失败；无法以此判断 Flutter/Android 源码测试结果。后续提交触发的独立检查需以实际 step 记录为准。

适用定向测试补充：

```bash
flutter test test/ai_trace_artifact_writer_test.dart
flutter test test/ai_trace_run_test.dart test/ai_content_process_page_test.dart
```
