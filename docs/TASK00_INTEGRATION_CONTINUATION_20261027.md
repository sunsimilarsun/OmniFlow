# 任务 00｜首个真实用户流程接续与验收边界（2026-10-27）

> 状态：源码候选已提交，尚未通过全仓 Flutter/Gradle 构建、Room schema 导出或 Android 设备验收。本文不是 APK 发布声明，也不把各功能 Draft PR 的源代码存在视为完成。

## 1. 事实基线与代码归属

- 执行时 `main`：`58b453b263e39fb4abd04455c51e6a59cf858136`。它已经包含历史 #53 Host 同步，但**不**含最新 B05—B09 候选。
- Stacked 依赖：PR #60 `integration/b05-b08-audio-20261027` (`11f13e800d8286613be783f6bd0fa57af77a115f`)；PR #61 `feature/b05-content-ui-capture-20261027` (`ee0bf16ffbafa87818704a0b9824744c945144d1`)。
- 本接续分支：`integration/replan-r1-20261027`；以 PR #61 的上述提交为父提交，**不覆盖原功能分支**。本轮 Draft PR 以 PR #61 分支为目标；后续集成负责人串行决定公共分支与 main 合入。
- **开发环境边界**：GitHub Connector 能读取与提交远端 GitHub，但本执行容器不能访问远端 Git 网络、未建立本地 Git worktree，不能看到或操作其他机器的未推送工作树。那些本地修改一律为未知，未做清理、reset 或 stash。
- `OmniFlow_Roadmap_Replan_20261027.md` 与 v0.14 HTML 设计稿不在本轮实际可读取的仓库路径内，未据其模拟画面宣称 Android 功能已完成；用户上传的《任务 00》为本轮范围依据。

| 模块与权责 | 可证实的已有成果 | 当前验收缺口 |
| --- | --- | --- |
| B05 内容与 Room schema（#59/#61） | Room/DAO、幂等回执、Flutter Bridge、内容列表/详情、显式浏览器和 RSS 保存源码 | 构建、Room schema 真实导出、旧数据/重启验证；FTS4 索引未接入 |
| B08 脚本（#56） | WebView 脚本注入/管理源码 | Android 构建及站点启停、导航代际真机回归 |
| B09 动作（`feature/b09-action-hub-20261027`） | 动作计划/执行器与测试源码在独立分支 | 仍待统一入口、权限及真正交接完成态审查；未合入本切片 |
| B07 AI（#58） | Chat Completions/SSE、会话与安全凭据 adapter 在 #60 | 真实 API 测试、内容输入快照和生成摘要回存 |
| B06 数据源（#57） | HTTPS Source/Metric/Card、凭据源码 | 网络、持久化、兼容升级与真实卡片验证 |
| Media（#55） | Native Media3 音频 UI 和有界队列 | 后台 MediaSession、设备通知和跨工作区迷你播放器未验收 |
| B11 检查点 | 本轮没有发现已验证的该功能候选 | 正文已提取/AI 中断后恢复须另立独立切片 |

已查文件路径交叉：`native/android/BrowserActivity.kt`（B08 与 B05 UI）；`lib/src/pages/info_cards_page.dart`（B06 与 B05 UI）；`lib/src/pages/router_settings_page.dart`（集成入口与 B05 UI）；`native/android/MainActivity.kt`（B05 Host 与其他桥接）；`scripts/bootstrap.{sh,ps1}` 和 Host/Manifest（公共构建）。本轮不修改 BrowserActivity、MainActivity、WorkspaceContract 或 RSS 页面，**只对 Host 的两份 bootstrap 做单独接线提交**。任何后续共有文件由集成负责人串行审查，禁止整份覆盖。

## 2. 本切片：分享文字/链接 → 持久化回执 → 正文命中 → 打开详情

**可追溯实现入口（须安装验证）**

1. Android 的系统分享菜单选 **「保存到 OmniFlow 内容库」**，不是原有 Router 搜索入口。新 `ContentShareActivity` 只接收 `ACTION_SEND text/plain`，明确拒绝文件/URI 附件；收到文本前不加载 Flutter/WebView/AI。用户点击确认后才通过现有 `ContentRepository`/Room 提交。
2. 合法的**整段 HTTP(S) URL** 保存为 `web/link_only/none`，仅链接、没有伪称全文；普通文字或混有链接的正文保存为 `note/user_authored/full`。输入上限 256KiB，禁止无提示截断。来源已存在只定位同源条目，不覆盖编辑后的正文。
3. 提交使用固定幂等键，成功时以 Room 实际 `itemId`/`revision` 回执展示。异常或旋转后可查询原回执并以同键、同参数重试；没有回执时不可显示「保存成功」。进程杀死仍可能丢失未提交操作；没有持久工作队列，不夸大进程死亡恢复。
4. Flutter 内容库通过已有 `ContentClient` `textQuery` 调用 Room `ContentDao.page()` 中真实 SQL `LIKE` 对标题/正文进行子串匹配，查询结果只含摘要字段；点中结果再经 `get(itemId)` 显示真实正文。保留原 `titleQuery` 兼容；限定每页最多 100、UI 每页 30 条。显式标注 `title_body_substring` 而非 `FTS`。
5. 既有 Router 搜索/分享行为不删除；新入口走单独 Activity、按需数据库，不触及 Router/Home 首帧或自动路由兜底。原 B05 Room v1 版本和表结构未变，不擅自分配迁移版本。

**本次新文件**：`native/android/ContentShareActivity.kt`、`native/android/content/ContentSharePayload.kt`、`native/android/test/ContentSharePayloadTest.kt`、`scripts/patch_content_share_host.py`、`tools/test_content_share_host.py`。

**本次修改文件**：`native/android/content/ContentDao.kt`、`ContentRepository.kt`、`ContentBridge.kt`、`native/android/test/ContentRepositoryRoomTest.kt`、`lib/src/content/content_client.dart`、`content_library_page.dart`、`scripts/bootstrap.sh`、`scripts/bootstrap.ps1`、`scripts/sync_content_sources.py`、`test/content_client_test.dart`、`test/content_library_ui_test.dart`、`tools/test_content_host_sync.py`。

## 3. 测试证据与停止边界

已实际执行（将 GitHub 当前分支对应文件逐字节拷入隔离容器，校验其 Git blob SHA 一致；**不是**从其他旧源码复用测试记录）：

```text
python3 -m py_compile scripts/patch_content_share_host.py tools/test_content_share_host.py
PASS

python3 -m unittest discover -s tools -p test_content_share_host.py -v
Ran 3 tests, OK
```

该三项只验证 Manifest 中新增分享目标的幂等、已有 Router 仍保留、遇到不安全声明时拒绝和无应用节点时不改写。它**不**验证 Android/Room 编译或设备流程。

尚未运行、故无结论：

```sh
python3 -m unittest discover -s tools -p 'test_content_*.py' -v
python3 tools/run_content_contract_smoke.py
bash scripts/bootstrap.sh
python3 scripts/sync_content_sources.py --project . --check
python3 scripts/patch_content_room_host.py android --check
flutter analyze --no-fatal-infos
flutter test test/content_client_test.dart test/content_library_ui_test.dart
cd android && ./gradlew :app:testDebugUnitTest --no-daemon
flutter build apk --debug
```

阻断原因：本执行容器无法获取完整私有仓库工作树/Gradle 生成 Host，且未提供 Flutter、Dart、Android SDK/ADB；GitHub connector 可提交源码却不等同于本地编译能力。PR #60/#61 已知有 GitHub Actions job **零执行步骤** 的记录，不能算源码测试失败或通过。若后续 PR 的 Android job 有正常执行日志，需要以**新 HEAD** 的构建/产物上传为准，不能用历史主线记录背书。

设备验收未执行：同签名 `adb install -r` 保留用户数据；系统分享文本/链接、拒绝文件附件、保存后杀进程重启、正文查询、删除后的不可见性、相同 URL 幂等且不覆盖编辑、已有 Reader/RSS/脚本/Media 回归。没做真实外网 AI、RSS 源/设备交接与 APK 交付。

## 4. 未完成事项与风险

- **SQLite LIKE 不是 FTS4**：中文简单子串可查，但对大库可能全表扫描，没有查询时限、索引部分结果/phrase 算法。真实 FTS4、CjkTokenCodec 接线和重建必须由 B05 schema 负责人统一版本规划，不能把本切片替代为全文索引完成。
- 外部 `ACTION_SEND` 以外的 `ACTION_PROCESS_TEXT`、附件 URI/授权持久化、系统批量分享尚未实现；旧 Router 的分享行为仍存在，用户须选正确目标。
- Android 同一动作中的 UI 销毁/进程死亡与数据库回执一致性、Room 编译后的 Kotlin 类型、真实 schema JSON 尚待编译测试。新页面仅展示回执及已有内容库导航，未加分享时直接定位详情的深链；不把导航当另一个内容库。
- B09 系统动作、B07 摘要另存与 B11 任务恢复保持独立 PR，不抢改共享接线；不触及邮箱。
- 全局 README/CHANGELOG/发布表待集成后的真实验收结果再统一更新，不能按设计稿或本候选填写通过。

## 5. 集成策略

本 Draft PR 仅对 `feature/b05-content-ui-capture-20261027` 提出增量，不要求合并原 `#60`、`#61` 或 main；共享 Host 的 `scripts/bootstrap.sh` 与 `scripts/bootstrap.ps1` 各为独立接线提交，后续公共文件冲突由 Task 00 总控串行处理。原 Room schema、公共事实源、Router 单入口及失败不自动改目标规则不变。
