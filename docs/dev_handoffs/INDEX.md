# OmniFlow R2 模块交接与集成索引

更新：2026-10-27 13:16（UTC+08:00）
维护者边界：只有 R2 集成总控修改本 INDEX；各功能模块只修改自己的交接文件。

## 当前事实基线

- main: 76fd7bce232cd368e1d223a244f20cdaa72783ac（在 PR #71 的 0503cb19 合并后新增本地构建修复）。
- main 中已包含此前 R1 功能链的有效源代码；旧功能 PR 是历史来源，不应重新批量合并。
- docs/LOCAL_BUILD_20261027.md 记录 Windows 本地 Debug APK 构建成功与定向测试，但全量 Python、Flutter、Room migration、真机与同签名升级仍未通过验收。
- 已核查截至本轮开始没有开放 PR；其他任务启动新 R2 PR 时须重新核查，以下仅表示已知状态。

| 模块 | 已集成的历史来源 | 已有源码/入口 | 自动测试/构建状态 | R2 待验收及潜在接线冲突 |
| --- | --- | --- | --- | --- |
| 00 总控/Android Host | #71；main 76fd7bc | 共有启动与 Host patcher 已在 main；独立 Draft PR #73 | Windows Debug APK 构建有历史记录，完整验收未过；PR #73 run 40454137031 Android job 0 步失败，未进行编译 | Room 1→2、双平台 bootstrap、总入口、CI 工件 |
| B05 内容库/采集/FTS | #60、#61、#63、#66、#70，经 #71 进入 main | 有 Room/分享/检索及 Reader 采集候选源码 | Python 部分守卫已运行；Room 迁移与 Android 真机未验证 | BrowserActivity、Room schema、ContentBridge、中文 FTS/回到段落 |
| B06 信息中心/Home | #65，经 #71 进入 main | 有 Source/Metric/Home 快照候选源码 | 真机和真实 API 尚未验收 | MainActivity、HomeSnapshotStore、Flutter 导航 |
| B07 AI API/来源追溯 | #69，经 #71 进入 main | 有聊天与来源引用候选源码 | 曾有定向 Flutter 测试；完整套件仍失败 | 与 B05 ContentLibrary / Flutter 根入口配合、隐私外发 |
| B08 浏览器用户脚本 | #62，经 #71 进入 main | 有导入、站点匹配、注入候选源码 | 旧本地记录 6 个 Python 定向测试通过；未真机 | BrowserActivity 与 B05 采集共存、document-start |
| B09 系统动作 | #67，经 #71 进入 main | 有 ActionBridge/Action Hub 候选源码 | 旧本地记录 4 个 Host 与部分 Flutter 定向测试通过；未真机 | MainActivity、PROCESS_TEXT、目标确认、安全边界 |
| MEDIA-A2 后台音频 | #68，经 #71 进入 main | 有 MediaSessionService/mini 候选源码 | 旧本地记录 21 个 Python 定向测试通过；未真机 | Media3/通知/Flutter mini 与 Home/Action 入口 |

## 跨模块集成门槛

1. 在包含最新依赖的树上运行 Python 全套、Flutter analyze/test、Kotlin/JVM、Room Robolectric、Bash 与 PowerShell Host bootstrap、Debug APK；如失败记录首个错误与实际日志。
2. 检查 BrowserActivity B05+B08、MainActivity B06+B09+Media、Flutter 根导航/mini、Manifest patcher 的重复运行和双平台一致性。
3. 真机进行内容持久化/中文 FTS、脚本隔离、动作确认、API 快照、后台音频与同签名覆盖安装；不删库、不清用户数据。
4. 对新功能 PR 按依赖串行审查、合入前核对冲突。未经新的明确授权不得直接合并 main。

当前 R2 总控 Draft PR：[ #73 ](https://github.com/sunsimilarsun/OmniFlow/pull/73)。
交接详情：[00_integration.md](00_integration.md)。


## R2 总验收候选更新（2026-10-27，后于上面的历史基线）

- 最新已核对主分支：`3d148fadb9180a22b9fbe38c5f5661cfd6a789e9`，其中 PR #73 的只读 CI 证据工具和 #79 的备份边界交接已合并。文档前部的 `76fd7bc` 是原各任务启动时的基线，并非此刻最新 main。
- 统一源码验收分支：`integration/r2-functional-acceptance-20261027`，Draft [PR #83](https://github.com/sunsimilarsun/OmniFlow/pull/83)；汇合 #72、#74、#75、#76、#77、#78、#80、#81 以及新原生应用搜索 [PR #82](https://github.com/sunsimilarsun/OmniFlow/pull/82)，保留各源分支 Git 祖先。
- R2 共享内容详情页涉及 B05 Inbox、B07 AI 隐私删除、B09 动作、B10 摘录，已在 PR #83 做源码三方合并但没有 Flutter/Android 构建通过证据。
- R2 关键验收门槛：**Room v2→v3 真实迁移和 3.json**、全仓 Flutter/Android/Gradle 构建、同签名旧数据升级、用户真实应用搜索（汉字/拼音）、WebView、AI、Media3 设备回归。
- [R2 功能验收交接](../R2_ACCEPTANCE_CANDIDATE_20261027.md)；[R3 搜索与中文规划](../R3_NATIVE_SEARCH_CHINESE_PLAN_20261027.md)；[原生应用搜索交接](11_native_app_search.md)。
- 未满足门槛前保持 R2 集成 Draft，不将此处的静态源码核对标记成测试通过；继续开发的分对话只用各自模块交接路径，不重复建设同一套索引或 App 枚举。
