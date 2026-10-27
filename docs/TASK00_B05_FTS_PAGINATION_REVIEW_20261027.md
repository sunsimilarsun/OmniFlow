# Task 00｜B05 内容检索接续审查：FTS4 分页修复（2026-10-27）

## 事实基线与并发去重

- 核对时 `main`：`58b453b263e39fb4abd04455c51e6a59cf858136`。
- 已有 #60 集成候选为父依赖，#61 为内容库 UI 基线；新出现的 **PR #63**（`feature/b05-capture-search-r1-20261027`，`d546f899bde0f51676b88c5348edd5d6bd956740`）已有 Router `ACTION_SEND` 明确保存、Room **schema v2 / FTS4**、中文编解码候选校验、UTF-16 正文 Anchor、ContentClient.search() 和内容库详情导航。
- 原先创建的 #64（`integration/replan-r1-20261027`）也是从 #61 开发，曾增加独立 Sharesheet Activity + SQLite `LIKE` 搜索。**它与 #63 的真实实现重复，不应合并。** 为避免双接收器、相冲突的 DAO/ContentBridge 与不同搜索事实源，原 #64 保留历史但关闭为 superseded；不删除它的分支或提交。
- 本次接续仅从 #63 最新已确认 head 建立独立 `integration/replan-r1-b05-review-20261027`，以 #63 为目标提审，禁止覆盖 #63 原分支、#60、main。
- 不能读取本地未推送修改，也没有可用的本地 Git worktree；远端独立分支是当前实际隔离方式，不声称本地工作树已检查。v0.14 Demo 及指定重规划文件目前没有可证实读取结果。

## 共享文件与归属

#63 和原 #64 同范围重叠的 7 个路径：
`lib/src/content/content_client.dart`、`lib/src/content/content_library_page.dart`、`native/android/content/ContentBridge.kt`、`ContentDao.kt`、`ContentRepository.kt`、`native/android/test/ContentRepositoryRoomTest.kt`、`test/content_client_test.dart`。

其他共享入口：#63 `native/android/RouterEntryActivity.kt`（与后续 B09 路由动作有关）；#56/#62 `native/android/BrowserActivity.kt`（脚本）；#57/#61 `lib/src/pages/info_cards_page.dart`（信息卡片与 RSS），`router_settings_page.dart`（公共导航）。仅在 #63 的**后继独立分支**审查搜索分页算法；不同时改动 Router、Browser、RSS、MainActivity、Manifest、bootstrap 或 schema。

## 实际修复

`ContentRepository.search()` 原实现用 `dao.searchCandidates(... take=50)` 批量取得候选，将原始游标立即增加整批长度，再返回至多 `limit`（例如 20）个经过中文校验的结果。当一批中超过 20 个为命中时，剩下的本批结果未交给用户，却被游标跳过；二次搜索也找不回来。

修正：候选游标只随**实际处理**的候选逐个增加；达到页面结果上限后继续检查下一条有效命中，作为未消费的 lookahead 保留在下一页开头。每次最多处理 200 个候选，仍沿用原 `partial`、`snapshotStable=false`、`hasMore` 语义；不变更 Room schema 2、FTS 索引、ContentRef/Anchor、查询接口、数据写入和其他模块。

新增 Robolectric/Room 回归：向真实文件型 Room 测试库创建 73 条相同全文关键词的内容，按每页 20 条循环查询，校验 73 个原始 itemId 都恰好返回一次、跨 50 条候选边界不遗漏、游标严格推进、列表上限及 partial 标记。测试源码存在不等于测试通过。

## 执行与限制

- 曾在**已关闭的重叠 #64 分支**上以 Git blob 校验过的独立脚本运行 3 项 Manifest Patch Python 测试，结果通过；**不将它冒充本 PR 的 FTS/Room 测试**。
- 本 PR 的 Kotlin Room 单元测试、Flutter 搜索 Widget、Host bootstrap、Gradle、Flutter analyze、Debug APK、Room v1→v2 迁移与设备都 **未运行**：当前容器缺 Flutter/Dart/Android SDK/ADB，也无法以 Git 网络克隆私有仓库。此限制必须与独立 GitHub CI 区分。
- 原 #64 的 Actions run #40439372583：android job failure，但 `steps=[]`（**零实际执行步骤**），profile skipped。它不是 Kotlin、Flutter 或本修复的源码测试结果；后续本 PR 亦需逐个检查 job 的 steps 后再定性。
- 代码合并门槛：先构建 #63 的真实 schema v2 并核对迁移输出，执行全部内容域 Python guard、Flutter test、Room JVM 测试、Debug APK；设备上同签名 `adb install -r`、分享/幂等收据、正文检索多页、旧 v1 内容迁移、脚本/RSS/媒体定向回归。未真实运行不填「通过」。
- 尚需 B05 负责人复核：`ensureSearchIndex()` 显式搜索时整库读取/索引的负载与资源上限、URL 采集后重试和收据丢失恢复、迁移后 FTS 表/schema 一致性。B07 AI 摘要、B09 动作和 B11 检查点不属于本增量。
- 无 APK 工件交付，未修改全局 README/CHANGELOG；不合并 main，不删除任何既有分支。
