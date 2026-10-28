# B10 合流与系统检查 · 2026-10-28

目标：`integration/batch-b-b10-20261028`。本轮在独立工作树检查、整合；`main` 和原工作目录的未提交内容未改动。受测源码修复提交为 `18afcff432dbdcc1c825ca82eba2e939240f729d`，其后仅增加本报告。结论是**集成候选，尚未达到全功能或迁移验收通过**。

## 分支核对

检查开始时 B10 为 `da4e8c04ea0b2211aca09d5a8a2cb63dab52b361`，并未包含所有有效新增提交。本轮补入：

| 来源 | 核对的 HEAD | 处理 |
| --- | --- | --- |
| S09 storage manager | `236ebb5593e91a428fcff8258de866356d3e2b7b` | 正常双亲合并，保留归档非权威约束及测试修正 |
| v0.17.1 Demo / 产品说明 | `463db9f9e3f6d1fbbe4bbb258a9d50ddd780feeb` | 正常双亲合并；原型仅作规格参考 |
| S00 notes orphan UI continuation | `8d690822a62958489e2b75a7d3fbed4e4d4a705b` | 手动解决共享 Kotlin/测试冲突；同时保留 S01 file-primary 新笔记、文件目录及原有导航，纳入孤儿检查/保全 |

S00 主分支、S01、S02–S08、Batch B 前置文档及前一版 S00 recovery UI 已经是起始 B10 的祖先。

以下六条分支**没有整支合并，也没有删除**，不能声称“所有远端分支都是 B10 祖先”：

| 分支 | 核对的 HEAD | 原因 |
| --- | --- | --- |
| `feature/s00-v1-contract-client-20261028` | `683ea2de4023e7f4e63749e15dbd76e432d581ca` | 同一冻结 v1 的另一份 13 方法客户端；必要的前置校验和测试已吸收到现有 `s00_workspace_port_client.dart`，不再增加重复客户端 |
| `feature/s00-history-recovery-20261028` | `8ba1d7a77ed7833f70ee982b51bcf217dc8e8d25` | 竞争的旧历史/恢复设计 |
| `feature/s00-recovery-archive-contract-20261028` | `63514ecd741e9c27c5c8c4aef092c6ebeba82ec6` | 竞争的旧归档协议 |
| `feature/s00-recovery-archive-contract-v2-20261028` | `ac00b8a2c748e2d3ab7713405c8e8d7810ef39b4` | 交接已明确不作为合并候选的早期重复实验 |
| `feature/s00-recovery-archive-freeze-20261028-v2` | `9f3628bb539762d5be84ad64636df3327049738e` | 与当前 epoch/anchor 格式不同；吸收了其首条修订单调性检查思路 |
| `feature/s00-segmented-history-recovery-20261028` | `1cb28e9d6e7609ecf93aecd74b7c05d39a4bb6f2` | 另一套 segmented history 实现 |

当前统一使用 `WorkspaceFileEpochs`、`WorkspaceFileLedger`、`WorkspaceStorageContractV1`。重放上述竞争 writer 会造成目录、协议及共享入口冲突。

## 实际发现并修复

| 问题 | 影响与修复 | 验证 |
| --- | --- | --- |
| 不确定删除的重试丢失 `onDeleted` | B05 已删但回执丢失时，恢复回执会漏清 AI 副本；现在保留回调，回归核对原删除只发一次、purge marker、trace及关联聊天清理 | `ai_trace_privacy_ui_test.dart` |
| restore 成功后 pending 尚未清除就中断 | 原实现永久拒绝已有 stable 文件；仅对匹配 pending、相同 head 和完整字节的重试做只读完成，不覆盖现有文件 | 新增 `DocumentsWorkspaceRecoveryTest.kt` |
| 新 epoch 首条修订回退漏检 | 仅检查段末修订会掩盖段首回退；现在给 ledger 解析传入上一段修订下界，逐条保持单调递增 | 同上，包含合法 257/258 与回退用例 |
| 当前已引用 blob 损坏时不显示恢复候选 | `STAGE_CHANGED` 时跳过 referenced stage，无法保全损坏原件；现在将当前损坏 stage 纳入检查候选 | 同上，检查/保全生产 API 回归 |
| Todo 第 257 代回执误判 | 新 epoch 的 local generation=1 是合法后继；现在校验 epoch/global 组合并按 global 判断父版本，拒绝缺失、不一致及非整数元数据 | `PortableTodoContinuityTest.kt` |
| 200 条 RSS 的自导出无法回读 | 文件夹 outline 被误计入 200 feed 限额；改为 feed 最多200、总 outline 最多400，覆盖同组/独立200组边界 | `portable_info_rss_codec_test.dart` |
| Markdown 编辑弹窗过早释放 controller | 关闭动画仍引用已释放 controller；现在等待 `DialogRoute.completed` 后释放 | 保存及取消页面回归 |
| 文件预览保持忙态 | 数据读完仍在弹窗后运行无限进度动画；读完即结束忙态 | 预览页面回归 |
| S00 thin client 语法及参数验证 | 修正两处命名参数语法；在发出通道调用前验证身份、SHA、确认、分页、历史范围及 evidence/pending 参数 | 13方法契约及拒绝非法调用测试 |

同时修正过时的 Python SQL/Host/UTF-8 测试夹具、恢复页面滚动夹具，以及直接调用 Android JSON 却未配置 Robolectric 的7个 JUnit 类。没有通过删除断言或新增跳过掩盖失败。

## 已执行检查

环境：Flutter **3.35.7** / Dart **3.9.2**、JDK **17.0.20.1**、既有 Android SDK。系统 PATH 默认另有较新 Flutter，本轮正式结果以明确路径的3.35.7为准，`pubspec.lock` 未改动。

| 检查 | 结果 |
| --- | --- |
| Windows bootstrap、内容源同步 | 通过，新 Kotlin 回归已注册双平台共用同步清单 |
| `flutter analyze --no-pub --no-fatal-infos` | 通过，0 error、0 warning；62项 info |
| Python 全套 | **362项：354通过、8平台/权限跳过，0失败/错误** |
| 核心 Flutter 回归（6文件） | **91通过**，含真实不确定删除回执恢复、S00 client、RSS及ZIP边界 |
| 页面/恢复 Flutter 回归（5文件） | **24通过**，含保存/取消关闭动画、预览及滚动恢复操作 |
| 全仓 Flutter 最终复查 | **627通过、25失败**，exit 1；其中AI流式页面用例等待10分钟超时 |
| Android 主源码/测试源码 | 已实际编译；完整JUnit未完成，被运行库下载阻塞，不能报告运行通过 |
| Android 22项存储/Todo补充回归 | 离线补测也因缺少 `android-all-instrumented-15-robolectric-12650502-i7.jar` 在框架初始化失败；7项存储+15项Todo的业务断言未执行 |
| `flutter build apk --debug --no-pub` | **通过**，assembleDebug 134.8秒；仅验证本地编译，不是云端交付或功能验收 |
| `tools/verify_*.py` + `static_check.py` | 10通过、5失败，见下文 |
| 真机、覆盖升级、真实 SAF Provider/外部编辑/断电、全模块恢复 | **NOT RUN** |

首轮 Android 运行曾在 Robolectric Maven 获取处停滞；线程证据保留，显式结束该 worker 后使用 `repo.maven.apache.org` 重试仍未完成。第二次worker也已结束。一次关闭资源打包的隔离离线诊断仍在同一个缺失运行库处失败，诊断脚本保留在证据目录，没有改动仓库的资源打包配置。编译成功、测试源码存在或 mock Provider 测试计划，都不能替代真实设备验收。

最终Flutter失败分布（完整描述见证据目录 `flutter-failures-final.txt`）：

| 测试文件 | 失败数 |
| --- | ---: |
| `action_context_entry_test.dart` / `action_hub_page_test.dart` | 2 / 2 |
| `ai_content_process_page_test.dart` | 6 |
| `ai_manual_resume_test.dart` / `ai_r3_draft_review_test.dart` | 1 / 1 |
| `ai_trace_privacy_test.dart` | 3 |
| `ai_chat_page_test.dart` | 1 |
| `b10_excerpts_test.dart` | 1 |
| `info_sources_v2_test.dart` | 2 |
| `portable_home_projection_test.dart` / `portable_info_legacy_preflight_test.dart` | 1 / 1 |
| `search_portable_s00_test.dart` | 1 |
| `storage_manager_page_test.dart` / `storage_manager_recovery_page_test.dart` | 1 / 2 |

五项静态守卫失败分别是 `verify_media_b32b.py`、`verify_media_m01_offline.py`、`verify_native_host.py`、`verify_saved_media_reuse.py`、`static_check.py`：它们仍对旧 Player 内的代码文本、旧 `MainActivity exported=false` 以及已退出邮箱入口 `home: initialMail` 作断言。需要按当前服务拆分/Action Host/工作区行为更新守卫并验证实际运行，不将其失败直接等同于媒体故障，也不将其忽略为通过。

## 功能逻辑与后续阻塞

1. **G3 仍未完成**：旧 B05 Room 全量数据的 Markdown+metadata 成组闭包、冻结旧 writer、业务权威切换、独立文件恢复和索引重建未集中验收。旧库必须保留；S01 独立新文件笔记不等于旧库已迁移。
2. **B10 真实接线尚有缺口**：S02–S08 多数新增代码仍是 B1 codec/DTO/预检；Router→AI handoff、Router/Browser 共用来源标签显示、统一媒体任务、全模块真实备份/恢复及 S09 总入口没有完整接入实际主流程。不能因文件已合并而对照 Demo 宣称功能完成。
3. **历史与恢复边界**：generic epoch 支持512段；旧 `OpenNoteCommitChain` 候选链仍最多256版。保全副本独立重验/损坏清单、全量归档 blob 字节审计、孤儿候选超过32条的分页尚未实现。保全回执不表示冲突已解决。
4. **隐私的跨进程缺口**：本轮修复了页面存活期间的不确定删除重试；删除已提交到 purge marker 落盘之间若进程终止，仍需持久化清理意图和设备回归，不能宣称全路径清理完成。
5. 全仓 Flutter 剩余失败中已确认存在 AsyncPreferences mock 未初始化、AI 流式测试等待超时、滚动/不可变夹具及时间精度断言；内容摘录锚点、AI出站流程等剩余失败仍需逐项诊断。不能将25项失败全部归为夹具问题，也不能凭定向通过升级成全功能 PASS。

证据目录：`D:/Android/Builds/OmniFlow-b10-system-audit-20261028/`，含开始/结束 refs、完整测试与编译日志、静态守卫结果、线程诊断和最终验证 JSON。本轮未安装手机、未删旧数据、未合入 main、未删除来源分支；没有要求或声明 APK 下载交付。
