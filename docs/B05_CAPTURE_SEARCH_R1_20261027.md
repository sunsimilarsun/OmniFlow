# B05 Capture/Search R1 接续记录（2026-10-27）

## 基线
- stacked base: `feature/b05-content-ui-capture-20261027` / PR #61
- base SHA: `ee0bf16ffbafa87818704a0b9824744c945144d1`
- 本分支不修改 PR #61 原分支，不直接写 main 或公共集成分支。

## 本轮真实增量
1. 外部 `ACTION_SEND text/plain` 在既有唯一 Router 入口显示保存预览；取消不写入，确认后直接复用 ContentRepository/Room。纯文本保存为用户笔记；单一 HTTP/HTTPS 文本保存为 link_only 网页，并以原始 URL 作为 share 来源键。
2. Content DB schema 从 1 升到 2，稳定数据库文件名不变；Migration 1→2 只新增既有契约规定的 FTS4 `title_terms/body_terms/source_terms`，不 destructive migration。
3. 写入/修改/来源关联提交后同步派生索引；索引更新在正文+receipt 事务提交之后执行，FTS 失败不得回滚正文。旧 v1 内容在首次显式搜索时按 index_state 懒重建。
4. `search` 通过 ContentBridge/ContentClient 暴露真实原生 FTS 候选，复用 CjkTokenCodec，随后按连续片段语义复核；候选预算耗尽返回 `partial=true`。
5. 搜索结果返回正文命中 snippet 与 Anchor：bodyHash、quote、UTF-16 start/end、before/after。内容详情仅在 bodyHash 仍一致时显示命中位置，避免正文变更后跳到错误片段。
6. 内容库输入框由“仅标题”切换为全文搜索；空查询仍走原 list，不在未搜索时触发 FTS 重建。

## 测试源码
- ContentRepositoryRoomTest 新增：标题不含关键词、仅正文命中；关闭重开后仍可检索；命中 Anchor；正文修改后旧词不再命中。
- content_client_test 新增 search wire/partial/anchor 解析。

## 尚未验证
当前连接环境没有可用 Flutter/Android SDK，也无法从容器访问 GitHub 网络，因此本记录不声称 Gradle、Flutter test、Debug APK 或真机已通过。Draft PR 的 CI 结果必须单独判定；如果 job 在执行步骤前失败，属于 CI 环境阻塞。

## 集成注意
- RouterEntryActivity 是共享入口，本轮只增加 ACTION_SEND 保存分支；ACTION_PROCESS_TEXT 仍归 B09，不扩展动作执行。
- BrowserActivity、RSS 页面和 router_settings_page 本轮不再修改，避免覆盖 PR #61 的共享接线。
- Room schema 已升到 2；合入前必须实际运行 Room migration/生成 schema，并用同签名覆盖安装验证 v1 数据保留。
