# R3 v0.16 · 统一搜索、待办、备忘录与模块集成交接

> 后续 Windows 执行补充：[R3 全分支汇合与本地构建记录](../R3_LOCAL_BUILD_20261027.md) 已记录实际 APK 编译、依赖锁定、Room schema 导出和定向回归。以下“未运行”指原交接轮次，不覆盖后续记录；未完成真机验收。

日期：2026-10-27；分支：`integration/r3-functional-candidate-20261027`；[Draft PR #91](https://github.com/sunsimilarsun/OmniFlow/pull/91)。

**严格状态：代码与待测用例源码已提交/推送；本次没有运行 Flutter/Dart、Kotlin、Gradle、Room、Python、APK、Android 设备测试。没有可用 APK 交付，也没有集成验收通过的结论。**

## 1. 已核实的 GitHub 事实与保护

- 当前 main `3d148fadb9180a22b9fbe38c5f5661cfd6a789e9`；R2 依赖 PR #83 `220ce70d75e784f5b79a9e32aeacfa6168f3686c`，仍开放 Draft，尚未合入 main。
- R3 来源保持各自原分支不变；本候选保留 #84、#85、#86、#87、#88、#89、#90 原始提交的 Git 祖先关系（使用显式第二父提交的合并，不靠复制文件假装合并）。
- 通过 GitHub compare：#83—#90 每个对应 HEAD 对本候选 `behind_by=0`。这是版本图检查，不是单元测试/编译检查。
- 开发遵守 AGENTS.md。没有强推、hard reset、删除旧数据、覆盖来源功能分支、直接提交 main 或公共 R2 集成分支。
- 旧 `docs/dev_handoffs/INDEX.md` 的原文由 R2 总控维护，本轮仅新增独立 R3 交接，不覆盖其所有权。

## 2. 归入 R3 候选的独立源模块

| 代码来源 | 范围 | 祖先 SHA |
|---|---|---|
| [#84](https://github.com/sunsimilarsun/OmniFlow/pull/84) | B05 note 的 plain/Markdown 模式、手动预览 | `e007a981efe008876acf2cbbc56c72189933d5ce` |
| [#85](https://github.com/sunsimilarsun/OmniFlow/pull/85) | B07 来源相关 AI 动作/日程草稿 | `fdfc3790aa983045940d0bc1836f41f4debc4926` |
| [#86](https://github.com/sunsimilarsun/OmniFlow/pull/86) | Notes 列表、原有 B05 归档状态和 CAS | `400c1bbbaab6b089ea86cd2e042ca5a11845e83a` |
| [#87](https://github.com/sunsimilarsun/OmniFlow/pull/87) | Documents SAF 文件树选择、可控 Markdown/TXT 导出 | `33fa5bb1ee1b27f5c7d4b6d901e3366e28fb7a34` |
| [#88](https://github.com/sunsimilarsun/OmniFlow/pull/88) | Home 焦点快照/卡片及持久布局扩展 | `a22d038c9e8dfd6fb1e55dc23296d48dbb25202d` |
| [#89](https://github.com/sunsimilarsun/OmniFlow/pull/89) | 原生汉字/拼音及 B05/备忘录统一搜索 | `b6f63c807e117aaba357a30543ed160162850096` |
| [#90](https://github.com/sunsimilarsun/OmniFlow/pull/90) | 原生 SQLite TodoStore/Reminders/Flutter 待办工作区 | `8214ef7e19d81213a137250e0de0629610f106e3` |

以上均为**源代码来源**，不等于功能验收通过。

## 3. 本轮完成的真实接口接线

### A. 统一 Router 搜索

- `RouterEntryActivity` 为唯一原生搜索表面；不另起 Flutter 搜索 UI。用户输入后以原有 220ms 防抖和查询代际取消触发 Worker，首帧不打开 Room/TodoStore/Flutter/JavaScript/网络。
- Android PackageManager 的范围化 Launcher 查询复用 R2 `NativeAppNameMatcher` 的名称 exact/startsWith/contains、全拼、首字母、包名、NFKC；LauncherApps 同用户兜底，只展示真实枚举结果；无法枚举区分系统限制、拒绝、失败、范围关闭。不申请 `QUERY_ALL_PACKAGES`。
- B05 正文始终走唯一 `ContentRepository.search` → CJK Codec → Room FTS4，不“为了拼音”遍历所有文章正文。备忘录的全拼/首字母只在最多 120 条未归档 note 的 `itemId/title/tags` 投影上匹配；按 UUID 去重。
- 待办**真实接入** PR #90 的唯一 `TodoStore`：`searchTitleCandidates` 使用参数化 SQLite 标题 LIKE（最多取 30 条候选），`recentTitleCandidates` 在拼音查询时仅投影最近最多 160 项 `id/title/completed_at/due_date`；`NativeTodoSuggestions` 使用同一 matcher 排名，最终展示最多 12 条。该路径不读取任务详情正文/第三方 App 私有数据；旧任务拼音结果可能超出 160 条上限而遗漏。
- 按应用、备忘录、内容、待办、联系人、日历分组、展示匹配类别；App、内容、备忘录、待办、联系人、日历各自独立范围开关。用户明确关闭后不调用该来源查询。
- 点击只打开指定目标：App 原包/组件；B05 内容与笔记按 UUID 进入既有 `ContentDetailPage`；Todo 由 `TodoStore.validId` 验证原 UUID，携带 `TodoReminders.EXTRA_ITEM` 进入既有 `TodoBridge.takeLaunchTarget` → `TodosPage` 详情操作，不生成新任务、不切换其他 App。
- `MainActivity` 的旧 Flutter 本机搜索通道与 Router 使用同一原生 matcher，且按需工作线程执行；修复 FlutterEngine 重新附着时持有已关闭 SystemSearchBridge 的生命周期问题。

### B. 备忘录/内容存储一致性

- #84 的 `bodyFormat=plain|markdown` 已接入原 B05 `ContentContract/Repository/Dao`；未为 Markdown 另建 Room 数据库或 schema。#86 的 `setNoteArchived` 使用原 Room `archived_at`、CAS、幂等写入收据；默认全文查询排除已归档笔记。
- 在共享 `ContentDao` 同时保留 `body_format`、`archivedOnly` 列表/归档、`excludeKind=note` 的 FTS 检索和备忘录 title/tag 小投影；`ContentRepository` 同时保留新旧逻辑。
- 在共享 `ContentBridge` 同时保留 `setNoteArchived` 及 `DocumentsWorkspaceBridge`；在 `ContentLibraryPage` 保留 Markdown 预览、摘录、AI 操作、归档及 SAF 文件入口。
- #87 使用 SAF 授权的用户选定 Documents 文件树，不能无授权跨应用读取、不能宣称已默认静默创建 `Documents/OmniFlow` 目录。真实输出目录选择、撤权与文件冲突需设备验收。

### C. 共享入口保护

- `MainActivity` 同时保留 R2 Action/Media/B05、R3 TodoBridge、内容详情精准 workspace、Home 焦点卡片回传；`WorkspaceContract` 与 Dart route 均保留 `content_detail`、`todos`。
- `scripts/bootstrap.sh`、`scripts/bootstrap.ps1` 保留 B05 同步、R3 NativeTodoSuggestions、TodoBridge/Store/Reminders、Todo Manifest、Documents Manifest 以及原生搜索和待测文件的复制；没有添加第二套 Host。
- 保留 #85 AI 源码变更与 #88 Home 焦点来源。没有恢复取消的邮箱 OAuth 客户端。

## 4. 本轮可追溯提交

1. `ffd9f08c5932b85fcb6a49e0977231e6987c8e4e`：合并 #89 与 #90（保留第二父源分支）。
2. `9acc90ef461f089557cc354154d7cd09f6bfdc7b`：真实 TodoStore 标题 SQL/拼音建议、Router 查询与精确 UUID 点击。
3. `67e5634e8814c6ffe13de2595aaad178104cd78c`：并入 #84 Markdown 格式。
4. `8f43f7c8430741cd83c278e468733faf0793e2f0`：并入 #86 Notes 列表及 CAS 归档。
5. `2323ff12af4cbb14de081eb45c4f9995f339b8ce`：并入 #87 SAF Documents。
6. `771dce9426f76430104ca46dda33d6a6cab080dc`：并入 #85 AI 草稿。
7. `297c6dc6851e75793e8c0641e02426deb1da3522`：并入 #88 Home 焦点卡片。
8. `06ea5e6e8261fe0d272f2d9d830c848d1a416359`：补待测用例、FlutterEngine 生命周期桥接修复。
9. `4f51586e4c073961e71e253a1d7f8ea064dc0f5d`：修订待办来源提示与拼音检索用例源码。

本文件所在的最终 handoff 提交 SHA：从 PR #91 最终 HEAD 查询，避免文档写入自引用 SHA。

## 5. 本轮未执行的测试与剩余风险

**本轮未执行任何 Flutter/Kotlin/Gradle/Room/Python 测试、bootstrap、APK 构建、安装或 Android 真机验收。** Kotlin `NativeTodoSearchTest.kt`、`ContentRepositoryRoomTest.kt` 新用例和 Dart `workspace_launch_test.dart`、`search_ui_preferences_test.dart` 为待测源码，不是通过记录。

- R2 PR #83 尚未通过完整构建和旧库迁移。Room v3 真正生成的 `3.json` 缺失，必须由 Room/KAPT 编译器导出，不能手写。
- #84 引入 `flutter_markdown_plus`，本阶段未 `flutter pub get`，锁文件和可解析性未验；不能声称现有 APK 可直接编译。
- TodoStore 首次升级/异常、标题 SQL 查询范围与 160 条拼音截断、点击后冷/热工作区准确性、重复短时间 Intent 消费、通知用户授权/撤权、清单与任务状态均待真机。
- 搜索 Android 24—28、缺少 ICU 转写 ID 的 ROM 降级为汉字名称及包名；多音字、繁简、同音歧义与不同中文组合输入法没有完整兼容承诺。
- 检查 Router 搜索浮层与软键盘遮挡、快速连续输入取消、不越权读取联系人/日历；B05 Markdown/已归档内容和 SAF 用户文件读写非破坏迁移。
- 合并时逐行协调过共享 MainActivity/Workspace、ContentDAO/Repo/Bridge、Flutter 内容页面、双平台 bootstrap；但**此处仅人工静态复核，不是编译器运行结果**。

## 6. 下一轮第一步（交给 00 总控）

严格按用户已确定的“功能开发完成后统一测试”的顺序：
1. 把 PR #91 作为 R3 源码候选；先在支持 Flutter 3.35.7/JDK17/Android SDK 的**独立工作树**执行双平台 bootstrap，获取明确构建环境和真实错误日志。
2. 补齐 `pubspec.lock`（经真实 `flutter pub get` 后）、Room KAPT 自动生成 schema 3、执行 Room v1→v2→v3 非破坏迁移与 Kotlin/JUnit、Flutter analyze/test、Host patcher 幂等检查。
3. 执行 Debug APK/同签名旧数据升级，再实机进行真实 App/中文 IME/B05/Notes/Todo/Saf/Home/AI/Media/RSS 回归；记录每条执行命令、失败日志与修复提交。
4. 成功后再另行由总控决定 R2/R3 合并顺序；未经上述验收保持 Draft，禁止直接 merge main 或删除任一源功能分支。
