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

---

## 6. 第二轮 B1 完整性补齐（2026-10-28；本节覆盖上文历史“下一步”）

**分支未变，仍更新 Draft PR #102；main 基线未变。** 本轮起始 HEAD `215ee1da3ddce63d3caf073660985edc9227cd07`；`main ad958d2057d249be4ba738ac8f72ac4609b65bfb`；S00 最新观察 HEAD `1a673d93d9ead43de9cbfed732804cebe72c2a65`（仍未冻结跨模块 SAF Writer）；Batch B 统一契约 PR #95 仍 PRE-FREEZE。实际后续 SHA 以本 Draft PR 的远端 HEAD 为准。

### 6.1 本轮有效源码与已确定行为

| 本轮文件 | 修改内容 |
| --- | --- |
| `lib/src/info_sources/portable_legacy_info_codec.dart`（新增） | `Config/info-cards-legacy.json`：直接保存**旧 V1 全部 15 个业务字段**（包括手动额度数值/总量、文字正文、folder、各种 dotted path、endpoint、刷新间隔、单位、kind、原始 ID）及原始顺序/index→稳定投影 Card ID；严格 roundtrip，兼容历史 sparse 字段默认值与空 ID/空 title；强制版本/容量/非法类型/重复 ID/敏感 URL 与文本拒绝。另有 audit-only V1 FNV-1a 指纹计算，对齐既有私有 `InfoHubRepository._legacyHash`；这**不是** SHA-256 或 Source CAS。 |
| `lib/src/info_sources/portable_info_preflight.dart`（新增） | 对原始 V1/V2/旧 RSS 已读 **原始 JSON** 进行只读、无截断审计，拒绝非规范/重复键、未知 schema、V1 指纹过期、V1→V2 卡片 ID 与 sourceId/group/source URL/刷新策略关系不闭合、未知 RSS 已读来源、目标目录已有不同候选或权限撤销。生成五份有界候选文本与摘要、部分/冲突错误码，**所有 staged/verified/activated 计数恒为零**。 |
| `lib/src/info_sources/portable_info_storage_handoff.dart`（新增） | B2 S00 目标输入 `S05iStageIntent`、create-only 参数、错误码 `S05iStageFailureCode`、预期回执 `S05iStageReceipt` 的纯 DTO；未实现任何 Writer/Provider/任务调度。回执的 Audit Summary 强制 `legacy_authority` / `cutoverVerified=false`，不接受回执自称 `file_primary`。 |
| `lib/src/services/rss_portable_codec.dart`（更新） | `RssPortableReadState.fromRawLegacy` 拒绝旧 `FeedReadRepository.load()` 会隐藏的超限与重复问题；OPML 增加 `PortableRssIdentityOrigin.stored/derivedFromUrl` 显式区分真正旧 ID 和普通外来 OPML 按 URL 推导的候选 ID；保留多订阅同 URL 的不同阅读状态；旧空标题 OPML 使用 host 展示，但真实空标题由完整 V1 JSON 保留。 |
| `lib/src/info_sources/portable_info_codec.dart`（更新） | 维持 V2 信息中心原卡序、来源/指标代际；增强指标名、卡片/来源 ID 敏感检测，固定保留安全 HTTPS path 字节表示的 query 删除实现；仍不输出 Headers、AuthRef、POST Body、网络缓存。恢复后来源一直 `unbound`。 |
| `test/portable_info_legacy_preflight_test.dart`（新增） | V1 手动值/多行文本/空 ID/稀疏字段、重复/坏 JSON/错误类型、真实 FNV 变化、来源 group 闭包、同 URL 不同订阅/已读、旧 raw 已读 12 源/60 标记、恶意 OPML、损坏/权限撤销/文件占用/孤儿读状态、5 文件候选、S00 create-only 请求及回执负面测试。 |
| `test/portable_info_rss_codec_test.dart`（更新） | 添加公开标识与指标名敏感字段泄露/URI path 保护测试；保留第一轮的混排、配额、JSONPath、GUID、任务与 Home 失效测试。 |
| 本 handoff（更新） | 数据完整性、实际证据、S00/B10 对接契约、风险和下一轮第一步。 |

当前目标文件（仅候选，所有权尚未激活）：
`Config/info-sources.json`、`Config/info-cards-legacy.json`、`RSS/subscriptions.opml`、`RSS/read-state.json`、`RSS/rules.json`。

**设计原则**：OPML 是开放互操作投影；原始 V1 卡片 JSON 才保留空标题、手动配额、旧 endpoint/字段映射与文字原文。含敏感 URL/query/密钥的旧记录标记为 `partial/blocked`，保留旧数据，不生成假定有效的截断值。普通外来 OPML 缺 OmniFlow ID 时会使用派生候选 ID，但不能自动与旧 read-state 合并。

### 6.2 B1 → B2：所需 S00 Storage API 参数（提案，不是仓库现有实现）

**依赖条件**：S00 P0-01～P0-08 尚未关闭；特别缺少跨 Provider 的安全 Create-only/Commit/Head、稳定文件外部编辑和撤权恢复契约。本节定义 S05I 接口需求，不要求 S00 按此文件名直接落地。

1. **一致性来源快照输入**（读取实际 SharedPreferences 原始字符串，而不是经 `.take(12)` 的列表）：
   - `omniflow_info_cards_v1`、`omniflow_info_sources_v2`、`omniflow_rss_read_v1` 的 raw UTF-8、每个键的存在/缺失状态、快照边界与 `sourceWatermark/sourceRevision`、对完整快照的 `sourceSha256`（64 小写十六进制）；B2 需确保读前后未被 UI/后台改写，否则 `SOURCE_CHANGED`。另需核对独立 RSS OPML 来源/规则是否已有旧持久状态及其版本，不得凭当前旧仓库的截断输出宣称全量。
   - B1 的 `sourceSnapshotCoherent` 只是**外部证据输入**，不能单凭布尔值认定一致性。新 `preflightS05i(...)` 强制只有授予、snapshot watermark/hash 和五个候选文件、ID/关系/规则审计均满足才返回 `candidateEligible`，但返回值仍不代表实际 SAF 成功。
2. **写入候选请求（S05I → S00）**：`contractVersion=omniflow.s05i-s00-handoff.v1`、`module=info_rss`、`operation=stage_create_only`、`logicalPath`（五个固定路径之一）、`format`、`payloadUtf8`、`byteLength`、`expectedSourceRevision`、`expectedSourceSha256`、`expectedDestinationSha256=null`、`allowReplace=false`；敏感 payload 不可写入审计日志或 Home/TaskCenter。
3. **S00 必须提供的行为接口（最终名字由 S00 owner 确定）**：`grantStatus`/Provider capability → 冻结一致性 raw snapshot → `stageCreateOnly`（已有文件需冲突检查；**不**采用读 hash 后覆写）→ 完整 SHA256/长度 readback → 重启后独立 `readVerified` → `commitHead/reconcileOrReportConflict` → 旧 Prefs 写端冻结+Home/TaskCenter 失效广播 → 明确 authority 回执。五文件应有同一组快照 ID/批次声明，并需处理掉电后的孤儿/部分写入；单文件 `verified` 不等于整个模块迁移成功。
4. **预期错误码（领域 DTO 中是 provisional 映射）**：`permissionLost`、`snapshotChanged`、`sourceHashMismatch`、`destinationOccupied`、`externalEditConflict`、`providerUnsupported`、`partialWrite`、`readbackMismatch`、`invalidFormat`、`credentialRebindRequired`。域内预检使用 `sourceSnapshotUnverified/legacyDataCorrupt/infoV2Missing/infoV2Corrupt/projectionMismatch/rssDataCorrupt/rssOrphanReadState/opmlIdentityConflict/destinationConflict/permissionLost`，B10/S09 显示面向用户的消息时不得泄露原始 Secret/URL 文本。
5. **回执字段（S00 → S05I → S03/S09/B10）**：`module,contractVersion,logicalPath,state,sourceRevision,sourceSha256,destinationSha256,errorCode`；`staged/verified/conflict/permissionLost/partial` 必须分开，且每文件 SHA、字节长度与 formatVersion 可复核；最终模块总计额外汇总 `sourceRecordCount,eligibleCount,stagedCount,verifiedCount,activatedCount,skippedCount,conflictedCount,tombstoneCount,relationCount,sourceSnapshotRevision`、所有 issue 与部分失败原因。凭据必须重新绑定。禁止将 B1 `S05iStageReceipt.parse()` 的格式验证当作真实 Provider 签发、SHA 实测或 authority cutover。

### 6.3 验证等级及数据安全

- **实际执行**：通过 GitHub API 逐文件回读远端新/改源码、手动审查 v1/v2/原生 RSS 事实，以及只读静态结构与分隔符检查。期间识别出此前 URI 正则文本替换造成的两个源码尾部损坏，已重新生成函数体并重新检查括号平衡；这证明源代码审查是必要的，不等于 Dart 编译成功。
- **NOT RUN**：`dart analyze`、`flutter analyze`、`flutter test test/portable_info_rss_codec_test.dart test/portable_info_legacy_preflight_test.dart`、Gradle/JUnit/Room、APK、同签名安装、设备/SAF Provider、真实用户来源快照/迁移。代码目前是 **G1 SOURCE_ONLY（待集中运行）**。
- **G0**：实际旧持久 key、原模型/作者保护文件重新核对。
- **G2/G3**：**BLOCKED**，无真实文件写入与权威切换。旧 Prefs/v1/v2、RSS read state 和缓存均原样保留；无破坏性数据库变更。
- **G4**：**BLOCKED**，B10 唯一公共 Info/RSS/Home/TaskCenter 接线 Owner；S05I 仅提供有限只读摘要和来源 ID/状态。
- **G5**：**NOT RUN**，按照用户要求在 S00–S09+B10 代码合流后集中执行。

### 6.4 剩余风险与第三轮第一步

1. 旧 V1 允许很长的 ID/正文、私密 query、空 ID/空标题及历史非规范数据。候选遇到不可安全公开或无法与 V2/RSS 闭包对齐时 **blocked/partial**，而不是删旧内容、补造 Guid 或用候选覆盖。由于 V1 旧 writer 自身仅做简单 jsonEncode/read `.take(12)`，B2 必须先读取原始键并审计长度与旧入口可能的隐性丢失。
2. V1 指纹只有 32 位 FNV；它用于检查 V2 投影是否过期，**不是强哈希一致性证据**。真实全量来源稳定性、并发写入、SAF Provider 文件版本与完整 SHA-256/重启独立回读仍由 S00 提供。
3. 公开 V2 API 配置故意丢弃认证 header/ref/body/query；恢复后用户必须重新连接或确认。任意用户手写文本无法仅靠 regex 证明绝不含秘密，B2 需导出前 UI 逐项审阅/选择和敏感源阻断；B10 统一配置页面。
4. RSS 原有解析器没有持久保存所有源 GUID，旧的 readKey 仅由文章 URL 或标题+发表时间计算，不能伪造不存在的 GUID；后续若做 GUID 增强，需要原有刷新入口的同 owner 兼容性改造和测试，不能在此支线复制刷新引擎。
5. 新 `S05iStageIntent/S05iStageReceipt` 是**候选接口定义**，不可当实际 `WorkspaceFilePort` 或完成回执。真正接口、error semantics 与 Provider 限制须与 S00 #92 同步冻结，再由 B10 引入公共调用而不是此分支抢占。
6. **第三轮第一步**：基于真正旧 V1 多卡共 endpoint 的原始投影进一步核查每个 legacy metricId/path 与共享 sourceId 的闭包，补更大规模历史稀疏配置和空标题 OPML 负例；然后将五文件 S00 请求及 S03 `ModuleCoverage` 对齐。不要在本轮启动真机或在 S00 未冻结时切换 Authority。

本轮功能代码最后一次观察 HEAD：`378ee974b430b0a0fe81f9da0b52dcff0ad002c0`；此交接提交将生成后续 SHA，最终以 Draft PR #102 GitHub 远端 HEAD 为准。
