# S05I · InfoHub / RSS 开放配置与阅读状态迁移

更新时间：2026-10-27。模块唯一 owner：S05-I（Info/RSS）；阶段：Batch B / B1 独立 codec + 只读 DTO。
**本轮不是文件权威切换，也不是 SAF/设备验收。**

## 1. GitHub 源事实与工作基线

- 执行时 `main`：`ad958d2057d249be4ba738ac8f72ac4609b65bfb`；`AGENTS.md` 已读（APK 交付需要 GitHub Actions 工件及三天保留提示）。
- B1 从最新 main 单独创建 `feature/batch-b-s05i-info-rss-20261027`，不叠加 S00/S01 未冻结 diff；只写本模块独立新增文件。
- S00 PR #92：`11847d45a1a4201cd6adee4d9385c1fbf640ba25`，Draft，候选提交链；S01 PR #93：`424de40f8c669c5c9e4f885c0d1b7c85f6b6e346`，Draft；批次 B 文档 PR #95 `a46894a83b364cd4255e5d08376c0ce1833efa88`；Demo PR #94 仅文档。三者都不能作为本模块文件 authority 已激活证据。
- 已阅读 `docs/batch_b/README.md`、`STORAGE_CONTRACT.md`、`MODULE_OWNERSHIP.md`、`UI_PARITY_v0171.md`、`MIGRATION_ACCEPTANCE.md`、`START_TASKS.md`、`task_manifest.v1.json`。
- 已读现有实现：`info_hub_repository.dart`、`info_models.dart`、`source_refresh_controller.dart`、`home_info_snapshot.dart`、`metric_extractor.dart`、`feed_reader_repository.dart`、`info_cards_repository.dart`、测试 `info_sources_v2_test.dart`、`feed_reader_test.dart`、`rss_initial_lifecycle_test.dart`、前次 B06 交接 `06_b06_infohub.md`。
- 旧 authority：Info v2 `omniflow_info_sources_v2`，v2 derived cache `omniflow_info_sources_cache_v2`；旧 v1 `omniflow_info_cards_v1`、`omniflow_info_cards_cache_v1`、RSS 阅读状态 `omniflow_rss_read_v1`。未修改、删除或重置任何旧持久数据。
- 当前 B06 支持 v1/v2 mixed card order，v1 与 v2 各最多 12 卡、总 24 卡；单 source version 对应 HTTP 快照代际；失败可能保留本代最后一次成功快照。此处只复用，不建第二个运行中刷新器。

## 2. 已提交的 B1 源码切片

本轮新增，不修改受写锁保护的 `InfoHubRepository`、旧 RSS/InfoCard 仓库、HomeSnapshotStore、Router、Android/SAF writer、共享构建脚本、main：

1. `lib/src/info_sources/portable_info_codec.dart`
   - 候选逻辑路径：`Config/info-sources.json`，格式 `omniflow.info-sources.v1`。
   - InfoHubData v2 的 source ID、version、refreshMinutes、method、metric schema/单位、card ID 与跨 v1/v2 卡片数组顺序、legacyFingerprint 按原身份保存；硬拒绝重复来源/卡片、断链、未知字段、恶意 JSONPath、错误类型以及 12+12、150 KiB 限制。
   - 不序列化 HTTP headers、JSON body、`authRef`、认证实体、原始 HTTP response、派生快照；URL 仅保留校验后 HTTPS host/path，query 整段去除，可疑 secret path 整个省略。v2 来源解码后仍为 `unbound`，v1 为 `legacy_projection`，**不能直接调用网络或作为主业务 authority**。`asUnboundSource()` 的空连接不允许误当已配置来源。
   - v1 投影没有旧 InfoCardConfig 的全部属性，不能把这份 v2 候选误报为完整 v1 迁移；后续 B2 仍需读取 v1 真实权威并生成独立对账回执。
2. `lib/src/services/rss_portable_codec.dart`
   - 候选逻辑路径：`RSS/subscriptions.opml`、`RSS/read-state.json`、`RSS/rules.json`。
   - OPML 复用已有 `parseOpmlFeeds` 安全前检，额外保留 `omniflowId` / `omniflowEnabled` / `omniflowRefreshMinutes`，文件夹分组；允许同一 feed URL 下多个不同 ID，已读必须按 source ID 分隔。导入缺扩展 ID 的普通 OPML 可由 URL 派生**候选** ID，不能据此声称与旧 v1 身份自动匹配。
   - 旧 `InfoCardConfig.id`、feedReadKey 16 位 hex 与每来源最多 60 条阅读状态保留；没有旧 RSS GUID 时不伪造，有明确 GUID/URL 的新增文章身份可携带；检测同源重复 GUID/readKey、重复 feed ID。
   - 关键词白/黑规则只做普通子串匹配；屏蔽条目以 readKey 保存，不存整段私密 URL 或可执行正则。OPML 拒绝 DTD/ENTITY，含 query、可疑签名路径、不合规 HTTPS 的 feed URL 阻断迁移而非静默截断或声称恢复成功；原配置保持不变。
   - RSS read/rules JSON 严格白名单、版本与容量限制；不复制 Cookie、API Key、认证 Header 或刷新缓存。
3. `lib/src/info_sources/portable_info_projections.dart`
   - 现有 SourceRefreshController/InfoSourceSnapshot 的**只读映射**：`sourceId`, `running/stale/failed/complete`, `lastSuccess`, `errorCode`, `progress=null`（没有真实进度不制造百分比）。
   - 用现有 `buildHomeInfoCardSnapshots` 上限四张卡，包含 `cardId`、`sourceId`、标题、指标、更新时间、过期/删除状态；来源版本失配、失效缓存、撤权、未绑定、删除均不提升为 `ready`，必要时清空原指标，绝不触发 Home 首帧 SAF/HTTP。
4. `test/portable_info_rss_codec_test.dart`
   - **待执行测试源码**：v1/v2 混排、version、连接脱敏、未知字段、错误类型与 JSONPath 拒绝、12+12 配额、Task/Home 缓存/删除/撤权、OPML 文件夹启停/同地址多身份/ID 冲突、DTD、含参数 feed、read-state/GUID 冲突/跨订阅同文章、关键词与敏感字段黑名单。

## 3. 验证证据，严格区分静态与实际运行

- 已通过 GitHub API **回读远端新文件**，核对新 blob SHA；确认相对 main 的差异仅本模块新增文件（待加本 handoff）。静态文件内容/协议断言：**39 / 39**。这些断言仅检查源码关键结构存在与安全约束写法，不会执行 Dart，不应推断功能正确性或真实迁移成功。
- 本环境 `dart`、`flutter` 不可用；本地 `git ls-remote` 无法解析 github.com，因而通过已连接 GitHub API 写独立分支，不声称存在可执行的本地 worktree。
- `flutter analyze`：**NOT RUN**；`flutter test test/portable_info_rss_codec_test.dart`：**NOT RUN**；Gradle/JUnit/Room：**NOT RUN**；APK、同签名升级、设备、SAF Provider、网络刷新及用户实际数据迁移：**NOT RUN**。未收集执行日志。

| 阶段 | 真实状态 |
| --- | --- |
| G0 · 原有持久数据与文件归属 | SOURCE_REVIEWED（以 main 及文档为准） |
| G1 · 领域 codec、测试源码 | SOURCE_ONLY；未运行单元/静态 Dart 分析 |
| G2 · SAF immutable stage + hash readback | BLOCKED（S00 writer/Provider 冻结） |
| G3 · file_primary authority + 停旧写入 | BLOCKED；仍 `legacy_authority` |
| G4 · Info/RSS/Home/TaskCenter 真正 UI 接线 | BLOCKED（B10 owner） |
| G5 · 最终集中 Android/Flutter/SAF 验收 | NOT_RUN |

**文件状态**：本轮只声明 `candidate codec`，没有 staged/verified/activation_pending/file_primary 回执；没有写入 Documents/OmniFlow 用户文件，也没有写入、清空或替换旧数据库、密钥存储及缓存。

## 4. 数据风险和后续工作归属

1. **迁移完整性**：旧 v1 手动文字/额度、老 OPML/源缓存、RSS GUID（旧模型未存）、老空字符串 source ID 与极端私有查询 URL 不能被 v2 候选自动补全；有损记录必须 `partial`/阻断并保留原件，不得补造。旧 Config/FeedReadRepository 状态仍为唯一真实值。
2. **凭据与配置恢复**：POST JSON body、所有 header、authRef、含 query 的 API URL 参数均不会随导出恢复；B10 必须提供来源“需要重新配置”状态和用户确认回绑，恢复后不自动请求。含签名/不可公开的 RSS URL 阻断而不是泄露或假装成功。
3. **安全范围**：URL/展示值的规则式脱敏只是候选防线，不等于对所有任意文字、任意服务地址的凭据证明。B2 应做真实源逐条预检、失败列表、用户导出审阅；身份与哈希映射须进入 S03 清单。
4. **Home/任务状态真实接线**：B10 负责将删除、撤权、source version 变化与来源刷新完成事件通知统一缓存/任务中心，精确 `cardId/sourceId` 导航；本 DTO 只读，不自建第二个轮询/调度器。Home 的过期时间计算为候选策略，须实测并与旧 Home TTL 协调。
5. **存储契约依赖**：S00 owner 冻结稳定可编辑文件、SAF Provider 并发和发布后，S05I B2 才能在唯一 writer 上 stage/write/readback，逐一核对 v1/v2 + read markers + files/ids，然后才可讨论 Authority cutover；B10 后续负责共享 UI。
6. **Codex 限额**：本轮未查询、不模拟官方配额。未经合法接口授权验证，不能把缓存指标称为可用的实时 Codex 额度。

## 5. 下一轮第一步

继续从本 PR 的最新 HEAD 阅读本文件：先做旧 InfoCardConfig v1 真正完整格式的独立候选 codec/失败逐项清单（不改变 v1 写端），同时补 RSS GUID 的既有解析缺口调查与 OPML 空 ID、长 URL 的迁移冲突用例。S00/Provider 冻结前不做真实 SAF writer 或权威切换；最终集中环境具备后执行 Dart tests/analyze、再修实际失败。

本交接写入前最新**功能源码** HEAD：`23d463f1a87b920a749261c874f52cc99559953a`；最终 HEAD 应以远端本 PR 为准，不自引用 handoff 后产生的新 SHA。
