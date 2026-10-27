# 01 · B05 外部收件箱与内容找回 — 开发交接

更新时间：2026-10-27 13:28（UTC+08:00）  
本轮采用的 `main` HEAD：`76fd7bce232cd368e1d223a244f20cdaa72783ac`  
开发分支：`feature/r2-b05-inbox-search-20261027`  
独立 Draft PR：https://github.com/sunsimilarsun/OmniFlow/pull/75  
最近功能/测试代码 HEAD：`55f71eb3bd5c8ee6c4756a5d9e24c2cbc4f5e9d9`  
交接提交 SHA：以最终 PR 和本轮报告所列 HEAD 为准；本文件不自引用其 SHA。

## 四类验收状态（不要互相替代）

- **已有源码：是。** 已在远端独立分支提交并推送 Room/DAO/Repository/Bridge/UI 和新增测试代码。
- **已接入真实入口：代码已接线，运行待验。** 复用现有 Flutter `ContentLibraryPage` 的工作区入口、`ContentClient` MethodChannel 与同一 `ContentRepository`；`ContentLibraryPage` 具备待整理筛选与详情里的整理完成切换。没有建立第二份数据库，也没有修改 Router 首帧。
- **自动测试/构建：有限主机测试通过，完整工程未知。** 执行了隔离 SQLite smoke 5/5 和只读 GitHub 源码一致性断言 15/15；未运行完整项目的 Flutter、Kotlin、Room、Android Host 构建。
- **Android 真机：未执行。** 未验证升级原有数据库、Activity/后台恢复或旧内容打开。

## 已提交的代码及范围

1. `d017421b593e5ad17f8ff76aafaced2a269adab0`：原生待整理状态、Room v3 schema 及迁移、`ContentDao`、`ContentRepository`、文件后端 Room 测试源码。
2. `3f2a199f433660e711a4e4a8aeb5cb34fc6482c6`：`ContentClient` 列表和全文搜索 `inboxOnly` 参数、`setFlags.inboxPending`，内容库「待整理」筛选、明确「待整理」操作、正文提取失败展示，以及 Flutter MethodChannel/Widget 测试源码。
3. `0bc914e3e1e89f20a351152d1005eaa04121b4e9`：修复旧 host FTS SQLite 测试夹具与参数，新增基于导出 Room v2 schema / 实际迁移 SQL 的 `tools/test_content_inbox_migration.py`，给 `ContentContractChecks.kt` 增加整理状态独立性用例。
4. `55f71eb3bd5c8ee6c4756a5d9e24c2cbc4f5e9d9`：修复新迁移测试对 `fallbackToDestructiveMigration` 注释的误判；断言只检测实际调用模式。

### 持久化和接口事实

- 数据库沿用 `omniflow_content_v1.db`，Room `version=3`；`MIGRATION_1_2` 保留，新增 `MIGRATION_2_3`：`ALTER TABLE content_item ADD COLUMN inbox_pending INTEGER NOT NULL DEFAULT 0`。旧记录迁移后不被自动放进待整理；不使用 destructive migration。
- 所有新的 `ContentRepository.create` 持久化记录设置 `inboxPending=true`，包括已有来源路径向同一仓库提交的内容；来源键重复时返回既有 itemId，不覆盖已编辑正文，也不重置已整理标志。
- `get`、`list` 摘要、FTS `search` 命中返回 `inboxPending`。Flutter `list/search` 可传 `inboxOnly`；`setFlags` 接受可选 `inboxPending`，沿用 CAS `expectedRevision` 与持久幂等回执；原有 `read`、`favorite` 不变，协议号仍为 v1（加法式 DTO/参数）。
- `ContentLibraryPage` 新增「待整理」筛选，详情页的「待整理」开关可明确设为已整理，收藏和已读互不影响；`unavailable` 不再被列表误显示为「已保存正文」。
- 未改 `RouterEntryActivity.kt`、`BrowserActivity.kt`、RSS 解析器、Home、媒体、AI 算法或 Android Host 模板；现有 ACTION_SEND、Browser/RSS 等入口仍各自使用原先采集预览，本轮**尚未统一全部预览和采集提取状态**。

## 已实际执行和结果

- 2026-10-27 13:22 CST，在当前容器执行：`python3 /tmp/omniflow_b05_inbox_sqlite_smoke.py`，**5 tests / 5 passed**（0.118 s）。脚本只在当前临时环境创建；使用与当前原生实现对应的 migration / CAS / FTS SQL 的独立 SQLite 夹具，覆盖旧数据默认已整理、筛选、CAS 旧 revision 拒绝、读/收藏状态不被改变、文件数据库关闭重开后待整理状态仍在。这是**局部主机 SQLite smoke，不是 Android Room 或仓库全部测试，也不证明生成 schema 与代码可编译**。
- `python3 -m py_compile /tmp/omniflow_b05_inbox_sqlite_smoke.py`，退出码 0。
- 2026-10-27，连接 GitHub 实际远端文件后执行的 15 项只读源码一致性断言：**15/15 通过**，检查迁移、幂等去重顺序、DAO、Flutter DTO、待整理操作以及测试源码是否接线；仅是静态检查。
- PR 自动启动的 GitHub Actions：
  - [run 40454117248](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40454117248)（`3f2a199f`）`android` failed / `steps=[]`；
  - [run 40454740882](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40454740882)（`0bc914e3`）`android` failed / `steps=[]`；
  - [run 40455131397](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40455131397)（`55f71eb3`）`android` failed / `steps=[]`。
  作业在任何命令执行前失败，属于 CI Runner/调度阶段阻塞，**既不代表源码测试通过，也不代表编译失败**。

## 未执行的验收与阻塞

当前环境有 Python、`kotlinc` 和 Java，**没有 Flutter、Dart、Android SDK/ADB**；`github.com` DNS 解析失败，无法用 `git` 在此容器克隆私有仓库执行真实主工程命令。因此下列命令**均未在本轮执行，结果未知**：

```bash
python3 -m unittest discover -s tools -p 'test_content_*.py' -v
python3 tools/run_content_contract_smoke.py
bash scripts/bootstrap.sh
python3 scripts/sync_content_sources.py --project . --check
python3 scripts/patch_content_room_host.py android --check
flutter analyze --no-fatal-infos
flutter test test/content_client_test.dart test/content_library_ui_test.dart
(cd android && ./gradlew :app:testDebugUnitTest --no-daemon)
flutter build apk --debug
```

完整 Room v1→v2→v3 迁移与生成的 v3 schema identity hash **未验证**。`native/android/content/schema/room/dev.omniflow.omniflow.content.ContentDatabase/2.json` 是现有生成基线；**3.json 尚不存在**，必须在 Android 构建时由 Room 导出并审阅后提交，禁止凭空编造身份 hash。Android 真机同签名升级和交互操作未执行。

## 风险、交叉触点及下一轮

- 共享的 Flutter `ContentLibraryPage` 曾集成 B07 AI 操作，需要对详情 AI 入口、编辑、删除、内容回执、旧列表/全文搜索以及 RSS/Browser/系统分享做回归；原生 DAO/Repository/Database 是本任务负责的唯一 schema 修改点，其它对话不要再开第二套待整理数据。
- Room 增加 `inbox_pending` 后，必须确认 Android Room/KAPT 的查询 DTO 类型、迁移 schema 及旧数据库读写一致；不存在编译产物即不得声称 schema 已通过升级。
- 默认旧记录为已整理、默认新记录为待整理属于当前明确产品决定；已读、收藏和待整理始终独立；重复分享不得重新标记用户已整理内容。
- 未交付：ACTION_SEND / 粘贴 / 手动 / Browser / RSS 的统一采集预览与来源提取结果、更多来源与保存时间过滤、失败索引显式重试、Router 内容 Provider、Anchor 真机全面回归。
- **下一轮第一步**：在具备 Flutter 3.35.7、JDK 17 和 Android SDK 的工作树 checkout PR #75 HEAD，优先执行 `python3 -m unittest discover -s tools -p 'test_content_*.py' -v` 与 `python3 tools/run_content_contract_smoke.py`，随后 `bash scripts/bootstrap.sh`、`(cd android && ./gradlew :app:testDebugUnitTest --no-daemon)`；修复真实失败，获取并审阅 Room 自动生成 `3.json`，将验证及该 schema（若生成）另行提交到**本** PR，再进行真机非清数据升级。不得因 Actions `steps=[]` 直接判定测试失败或通过。
