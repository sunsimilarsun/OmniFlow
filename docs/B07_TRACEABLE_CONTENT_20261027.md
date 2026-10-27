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
