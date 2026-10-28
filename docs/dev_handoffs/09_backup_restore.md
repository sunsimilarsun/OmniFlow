# 09 · B05 数据导出、预检与无损恢复 — 接续记录

更新时间：2026-10-27（UTC+08:00）  
状态：**首次代码/数据边界核对与交接已实施；应用备份导出/恢复尚未开发，绝不声称可用或验收通过。**

## 1. 本轮基线与 GitHub 现场

- 本轮取用 `main`：`76fd7bce232cd368e1d223a244f20cdaa72783ac`（前一提交为 PR #71 合并记录 `0503cb19...`）。
- 独立工作分支：`feature/r2-b05-backup-20261027`；独立 Draft PR 地址和最新文档提交 HEAD 以 PR / 最终报告为准（本文不自引用 HEAD）。
- 根 `AGENTS.md` 已读取；它要求用户提出 APK 交付时通过 Actions 验证上传工件，保留期 3 天。当前不是 APK 交付请求。
- 同范围未找到原有 backup 分支、Backup Draft PR 或 `docs/dev_handoffs/09_backup_restore.md`。本文件为首次建立。
- 依赖 **B05 PR #75（Draft）**，Head `0394007fb17934bdb699568eb034b755077618d5`；它从 main Room v2 升至 v3，增加 `inbox_pending` 与 `MIGRATION_2_3`，**尚未合并、未完成 Room v3 编译/迁移/实机验收**；当前该 PR 的 `3.json` 尚不存在。本任务不越权修改其 Room schema。
- 其他待审 Draft：#76（B09 内容详情）、#78（B07 删除后的 AI 隐私清理）与 #75 同时涉及 `lib/src/content/content_library_page.dart`；本工作包未来 UI 必须分离，禁止整文件覆盖。#74（B06）、#72（B08）、#77（MEDIA）亦未合并；#73 是 R2 集成验收 Draft。
- 优先级依据任务附件：**先确保 B05 schema 与来源关系稳定，再实现导出；首轮完成有证据的路径盘点并提交交接文件是允许的首个阶段成果**。本轮没有安全可接线的备份/恢复代码，故**未新增可执行用户入口，不产生伪功能提交**。

## 2. 存储路径事实清单（基于上述 main 与 #75）

| 组件/实际源文件 | 实际持久化位置 / 身份 | 本工作包的边界 |
|---|---|---|
| B05 `native/android/content/ContentDatabase.kt`、`ContentEntities.kt` | Room `omniflow_content_v1.db`，main schema v2；#75 候选 v3。业务身份 `content_item.item_id`（UUID），`local_id` 仅内部游标 | **首期导出对象**为有效内容（含归档）、元数据、标签、来源、关系；不复制原始 DB/WAL |
| B05 `content_item` | `kind,title,body,body_format,body_state,body_coverage,origin_url,source_label,revision,body_hash,created_at,updated_at,read_at,favorite,archived_at,deleted_at`；#75 增 `inbox_pending` | 首期须保留完整可恢复字段；软删除墓碑不自动复活；包含签名 URL 的记录必须安全拒绝/预告而非静默漏项 |
| B05 `source_link`、`tag`、`content_tag`、`content_relation` | 来源唯一键 `(owner,source_key)`，含 `source_revision,captured_at,original_url`；标签含规范化名及有序关联；有向关系按业务 UUID | 保留原始来源身份与来源修订、标签显示名/顺序、关系类型/目标；查重与外键预检 |
| B05 `index_state`、`content_fts` | 派生全文索引及版本标记 | **排除**；将来恢复后由既有索引器重建 |
| B05 `content_command_receipt` | 幂等键、请求摘要、持久响应与提交时间 | **排除**；恢复不能重放旧写请求或回执 |
| B05 Flutter `lib/src/content/content_client.dart` | `dev.omniflow/content.v1` MethodChannel，`get/list/search` 等 | **不是全量导出接口**：`list` 摘要无 body 且 `snapshotStable=false`，Dao 列表排除 `archived_at`/墓碑；`create` 生成新 UUID，不能直接承担保留身份的恢复 |
| 旧 RSS/信息卡 `lib/src/services/info_cards_repository.dart`、`feed_reader_repository.dart` | SharedPreferences `omniflow_info_cards_v1`、`omniflow_info_cards_cache_v1`、`omniflow_rss_read_v1`；OPML 由 `parseOpmlFeeds` 显式解析 | 首版不包含；后续显式 opt-in 配置/阅读状态，不把 RSS 缓存冒充正文 |
| B06 `lib/src/info_sources/info_hub_repository.dart` | SharedPreferences `omniflow_info_sources_v2`、`omniflow_info_sources_cache_v2` | 首版不包含；将来仅审计后的配置，默认不恢复凭据引用/缓存/自动刷新任务 |
| B06/B07 凭据 `lib/src/security/credential_store.dart`、`ai_credential_adapter.dart` | `flutter_secure_storage` 安全存储与 SharedPreferences `omniflow_ai_credential_ref_v1_*` 间接引用 | **禁止导出** API key、bearer/header 密钥、凭据引用；不得枚举或在恢复端重绑 |
| B07 `lib/src/ai/ai_history_store.dart`、`ai_trace_run.dart` | SharedPreferencesAsync `omniflow.ai.chat.history.v1`、`omniflow.ai.trace.run.v1.*` | 首版不包含；AI 明文上下文/源引用另设隐私策略，不自动恢复删除源后的快照 |
| B08 `native/android/BrowserSitePreferences.kt` | SharedPreferences `omniflow_browser_user_scripts_b08/state_v1`、`omniflow_browser_site_settings_b2/disabled_hosts` | 首版不包含；未来用户显式选入，脚本恢复**默认关闭**，绝不自动注入/执行 |
| B09 `lib/src/actions/action_engine.dart` | SharedPreferencesAsync `omniflow.actions.audit.v1`（仅有限审计历史，计划正文在内存）；动作上下文另有 Android 来源 | 首版不包含；**不恢复用户批准、待执行动作或执行队列** |
| Home `native/android/HomeLayoutStore.kt`、`HomeSnapshotStore.kt` | `noBackupFilesDir/omniflow_home_v2/layout.json`、`widget_journal.json`；旧 `omniflow_home_v1` prefs；Home 摘要 `omniflow_home_summary_v1` | 首版不包含；Widget 绑定依赖本机、迁移不应生搬硬套旧 ID/事务 |
| Media3 `native/android/MediaOfflineDownloads.kt`、`MediaPlaylistStore.kt` | `filesDir/media_downloads_v1` SimpleCache/DownloadIndex；`omniflow_offline_request_context`、`omniflow_media_storage_quota` prefs；播放队列在 `cacheDir/omniflow_player_lists_v1` | **禁止导出** 缓存、下载索引、原始签名媒体 URL、请求上下文及临时播放队列 |
| Router/浏览器其它本地状态 | `native/android/NativeRouteStore.kt` 读 `filesDir/datastore/FlutterSharedPreferences.preferences_pb`；B08 浏览器历史/书签、站点设置等独立 prefs | 首版不包含；不为备份功能触碰原生 Router 启动或权限 |

以上均是已核对的**源码声明路径**，不是设备上读取或迁移过的真实数据库路径；Android 的系统备份策略/各机型目录布局未实机验证。禁止用 Android Auto Backup 或“把 SharedPreferences 和 SQLite 全打包”为跨模块无损恢复的证据。

## 3. 下一阶段可实施的 V1 格式与安全契约（**设计，未实现**）

1. **唯一导出范围**：B05 有效内容，含归档内容、版本/时间、阅读/收藏/待整理标志、body/body hash、格式与覆盖范围、标签（显示名及顺序）、来源元组/版本/采集时间、现有有向关系。含 `media_ref` 的 URL/来源键与其它文本字段先过敏感 URI 预检；疑似签名/凭据时显示明确不可导出记录数并阻断**整批无损导出**，不得静默过滤部分记录后宣称完整。不得导出 B05 删除墓碑、命令回执、FTS 或本机 `local_id`。
2. **结构化明文格式**（需用户明确理解文件含私人正文）：`formatId`、`formatVersion=1`、`sourceRoomSchemaVersion`、`createdAt`、精确 `itemCount/sourceCount/tagCount/relationCount`、每条正文 UTF-8 长度与 SHA-256、总 payload 字节长度与 SHA-256；显式字段白名单和严格版本拒绝。已知 2 MiB 单条 body 上限来自 `ContentContract`；总容量/记录数限制要在代码与测试中定值，不猜测。
3. **原生读取**：B05 唯一 Room 数据源，在同一读事务中分页/游标式按业务 UUID 拉取完整行及外键关系；不得调用现有 UI `list + get` 假装一致性快照。对数据/索引不做迁移副作用；在用户显式选择 SAF 目标文档后写入，不请求通用文件读写权限。失败/取消不能发出成功回执；落盘后需以流字节数和哈希校验结果为准。
4. **恢复预检**：先全部验证格式版本、长度/哈希/UTF-8、枚举和值域、身份唯一性、`owner+sourceKey` 唯一性、tag 规范化、全部关系端点以及与当前库的冲突；只提供 dry-run 用户可见预览，不写旧库。真正恢复必须新增由 B05 配合的事务性私有导入 API，以保留 UUID/修订/时间与关系；不能用现有 `create` 静默重生身份。容量超限/中途取消/IO 失败均拒绝或回滚；二次导入幂等；恢复后重建 FTS，不执行历史动作。
5. **向后/向前兼容**：按 manifest 的导出格式和 Room 来源 schema 双重版本门禁；v2→v3 的 `inbox_pending` 默认策略须 B05 schema owner 确认，绝不因缺少字段而静默改变待整理状态。遇未知 schema 保留原库；禁止 destructive migration。
6. **未来模块 opt-in**：只有 B05 往返和故障回滚真实通过后单独设计 B06/RSS、B08 脚本（默认关闭）、Home 等备份。凭据/批准/下载元数据/邮箱和 OAuth 不列入自动恢复。

## 4. 本轮执行记录与验收分级

| 验收层级 | 本轮结果 |
|---|---|
| 已有源码 / 数据路径核对 | **已执行**：通过 GitHub 连接读取 main、#75、根 AGENTS.md、内容 Repo/Dao/Entities/Bridge、独立模块持久化源码，形成上表 |
| 已接真实备份/恢复入口 | **否**：尚无 V1 Export SAF 流程、文件格式实现或 Restore 接口；不修改 B05 Room、Flutter UI 和主入口 |
| 只读源码一致性检查 | **14/14 PASS（静态）**：核对 main v2、#75 v3 迁移、数据库同名、列表跳过归档和墓碑、detail/DTO 来源标签关系、快照不稳定、FTS/回执、桥接线程、B08、MEDIA URL、凭据、Home、RSS、B09 数据边界。**不是编译/单测或用户流程验收** |
| 构建 / 自动化测试 | **未执行** Flutter/Dart analyze/test、Gradle/Android Room、B05 导出/恢复往返、容量和非法文件、FTS 重建；备份功能尚无源码可运行 |
| Android 实机 | **未执行**：SAF Provider 写入、断电/IO 回滚、同签名旧库升级、跨设备导入 |

执行容器有 Python 3.13、JDK 21、`kotlinc`；缺 Flutter/Dart 与 Android SDK，当前私有仓库 HTTPS `git ls-remote` 因 `github.com` 无 DNS 解析失败。GitHub Connector 可读写仓库，但它的文件读取与静态断言**不能代替完整工作树的工程测试**。

## 5. 风险、共享边界与下一轮第一步

- **阻塞依赖**：#75 Room v3 的生成 schema `3.json`、真实 Gradle/Room migration 与旧库升级验收仍未完成；导出格式不能以未经验证的 v3 自动推断。
- **数据正确性**：现有 `get` 只能取非墓碑单条，`list` 排除归档、摘要不含正文且明确不保证快照。不能据此宣传“全量、无损、一致”。
- **隐私与迁移**：用户保存的 B05 正文可能包含私人信息；不默认云同步。原始链接/来源键也可能包含签名 token，不因有 URL 字段就假设可安全导出。#78 的隐私删除语义与此功能必须联测。
- **冲突管理**：Room/DAO/Repository/Bridge 迁移以 #75 的 B05 owner 为准。#76、#78、#75 共享 `content_library_page.dart`。本任务先单独持有 `docs/dev_handoffs/09_backup_restore.md`，后续优先在新文件隔离格式、SAF 和预检，任何共管改动需先对照最新 PR 合并状态。
- **下一轮第一步（可执行）**：重新抓取 main 与 #75 HEAD；先在 Android/Flutter SDK 工作树把 PR #75 的 Room v1→v2→v3 迁移、自动生成 `3.json`、ContentClient 真实 get/list/search 验证通过，并与 B05 owner 确认包含归档、软删除和 `inbox_pending` 的 V1 快照契约。**然后**从独立的只读事务快照 DTO / 结构化编码器 + 正负例测试开始，实现 SAF 导出首个真实用户切片；恢复操作待下一轮独立实现和验证。

本轮若仅提交此清单，**功能代码提交 SHA：无（前置条件不满足）**。本交接文件提交 SHA、Draft PR 号由本轮最终报告记录；不在本文自引用。


---

## 6. Batch B · S03 B1 安全预检交付（2026-10-27）

**状态：SOURCE_ONLY / B1 manifest、敏感条目筛查与 ZIP dry-run 已有真实源码；完整备份、SAF 导出及业务恢复仍不可用。** 本节是 R2 历史状态之后的新阶段记录；此前“尚无功能源码”的描述不再代表最新分支。

### 6.1 GitHub 现场与所有权

- 本轮读到的 main SHA：ad958d2057d249be4ba738ac8f72ac4609b65bfb。独立分支：feature/batch-b-s03-backup-preflight-20261027（从该 main 分出）。
- S00 Draft PR #92 HEAD 11847d45a1a4201cd6adee4d9385c1fbf640ba25；S01 Draft PR #93 HEAD 424de40f8c669c5c9e4f885c0d1b7c85f6b6e346；Batch B 前置文档 PR #95 HEAD a46894a83b364cd4255e5d08376c0ce1833efa88。PR #94 是 v0.17.1 离线 Demo 文档，不是 Android 代码。
- 已读取 AGENTS.md、旧 S03 handoff、PR #95 中 docs/batch_b/README.md、STORAGE_CONTRACT.md、MODULE_OWNERSHIP.md、UI_PARITY_v0171.md、MIGRATION_ACCEPTANCE.md、START_TASKS.md、task_manifest.v1.json。
- 按 owner 锁定，本轮仅修改 S03 的新独立文件、测试文件及本 handoff，未修改 S00 Workspace、B05 Room/ContentRepository、MainActivity/RouterEntryActivity、S09 UI、Gradle/pubspec 或他人的 Draft PR。
- 最终 commit SHA、Draft PR URL 和 HEAD 在本轮报告中回读记录，不写不确定的自引用 commit。

### 6.2 代码切片和行为

| 实际文件 | 交付内容 |
| --- | --- |
| lib/src/storage/backup_digest.dart | 依赖无关的 SHA-256 完整性校验，不是签名 |
| lib/src/storage/backup_manifest.dart | omniflow.backup v1 的 canonical JSON 严格解析、未知字段/版本拒绝、9 模块清单、完整/部分/遗漏计数、源修订/水位、回执 hash、来源 authority、跨模块稳定 ID/关系、文件 hash/字节数、依赖和隐私 flags |
| lib/src/storage/backup_export_policy.dart | 显式选择模块及明文同意、拒绝未核验来源；便携文件白名单、敏感私有路径、结构化 JSON 字段/Unicode escape、签名 URL 和凭据黑名单 |
| lib/src/storage/backup_zip_preflight.dart | 只读 ZIP EOCD/目录/本地头检查，路径穿越与大小写碰撞、ZIP 特殊文件、CRC/SHA、膨胀比/单文件/全包/可用容量预算、模块缺项/关系闭包、已知业务 ID 冲突预览；B1 不允许实际 restore |
| test/backup_zip_preflight_test.dart | 22 项待执行源码：空包、部分模块、完整声明仍 notReady、raw Deflate、Zip Slip、重复名、未知版本、密文/JSON 伪装、hash/CRC、压缩炸弹、关系端点、容量不足、重复 dry-run 不变异数据等 |

B1 的 formatVersion 与 domain schemaVersion 均只支持 1，其他版本拒绝；ZIP64、ZIP extra、非 ASCII 元数据路径、非 UTF-8 文本和二进制媒体暂不支持。限制：原始包最大 64 MiB，单条展开最大 8 MiB，总展开最大 96 MiB，膨胀比最大 100，manifest 最大 1 MiB，ZIP entry 最多 1024，每模块最多 10000 个 ID。这些是首轮 fail-closed 安全上限，不表示覆盖真实全量数据；B2 应按真实规模重新评估并设计流式方案。

### 6.3 完整性、隐私与数据风险

- B1 的模块 complete 只是**不受信任的声明**。即使所有模块均自称完整且 ZIP 校验无错，状态仍为 notReady；任意模块缺失/部分纳入必须附 partialReasons，返回 partial；损坏、隐私字段、依赖/关系未闭包返回 rejected。三种情况都不会显示“恢复成功”。
- snapshotReceiptSha256 是将来核对领域 owner 回执的字段，不能由 ZIP 内自证来源真实性。用户选择导出范围和传入的 verifiedSourceSnapshot 布尔值只是候选门槛；当前缺真实 writer，不产生完成回执。
- 预检只在调用者提供 existingEntityIds 时显示 createCandidates 与 conflicts，未知 live 数据则是 null；绝不凭 Room rowId、SAF documentId 或时间戳推断跨设备身份。冲突记录保留两边，本阶段不创建、覆盖、跳过写入或触发业务动作。
- SHA-256+CRC 验证的是当前包中可见字节的一致性，**不是签名/加密/攻击者篡改证明**；攻击者能同时改 manifest 和负载则可重算。正则和结构化 JSON 隐私检查是保守护栏，不能证明任意自由文本不含敏感信息，也可能误拒包含密钥示例的合法笔记；B2 必须使用每领域严格源字段白名单和域级审核。
- 旧 Room、SQLite、Preferences/用户文件仍是真实 authority（legacy_authority）；绝不清除旧库，绝不恢复 API Key/Cookie/凭据引用/批准、Media3 缓存/DownloadIndex、本机 Widget ID、带签名 URL。用户脚本只允许恢复后默认停用，不重放动作队列。
- 真实恢复设计顺序：S00 显式授权与可信 staging → S01/S02 实体与来源 → S04 Todo → S05 Router/Info/RSS → S06 Browser（脚本停用）→ S07 AI（旧批准失效）→ S08 Home/Media → 关系闭包和派生索引重建 → S09 消费真实回执；失败保留 ZIP、旧数据与双方冲突文件，以便 dry-run/retry。

### 6.4 验证证据与门禁

| 检查 | 本轮真实状态 |
| --- | --- |
| G0 来源清单和 ownership | SOURCE_ONLY：GitHub 基线、合同和旧 handoff 已检查；无真机旧源全量审计 |
| G1 B1 schema/ZIP | SOURCE_ONLY：5 个有效源码/测试文件已提交并回读，待 Dart 编译与执行 |
| G2 SAF staging | BLOCKED：等待 S00 API freeze、领域快照和实际 SAF 测试 |
| G3 authority 与旧写入冻结 | BLOCKED：未真正迁移，旧业务源继续权威 |
| G4 用户可用备份/恢复 UI | NOT IMPLEMENTED / NOT RUN：没有伪成功页面 |
| G5 全量 Flutter/Gradle/APK/设备验收 | NOT RUN：按用户要求等 B10 集成后一并执行 |
| GitHub 静态源码核对 | 14/14 PASS（仅字符串/路径/守卫源码断言；**不等于** Dart analyze、单测或运行） |

实际环境未发现 Flutter/Dart SDK，git HTTPS 域名解析失败；本轮用授权 GitHub Connector 直接创建/更新文件并回读。测试源码存在但所有 flutter test、Dart analyze、Gradle/JUnit、APK、SAF/跨设备验收均为 NOT RUN，不能沿用旧 R3 APK 证明新 S03 通过。

### 6.5 未完成项和下一轮第一步

- **首项**：S00 冻结真实文件 writer 与外部编辑/权限冲突语义，各 S01/S02/S04/S05/S06/S07/S08 领域输出可验证的一致性 snapshot receipt，包括 sourceCount、sourceRevision、关系端点、schema、隐私排除数。
- 收到可信快照接口后，在受控集成分支实现真实 ZIP 打包、落盘后读回 hash、只追加恢复 staging、冲突策略和可重试 rollback；此前不接 S09 完成状态和共享入口。
- B10 后集中运行 Dart format/analyze、flutter test 的 S03 恶意包测试、实际 SAF/空仓恢复与二次导入，记录 exit code/日志。构建与设备不能执行时必须继续标记 NOT RUN。

本节不代表 S03 备份/恢复整体完成，不代表恢复成功或 G5 PASS。

**S03 B1 代码审查入口**：Draft PR #103：https://github.com/sunsimilarsun/OmniFlow/pull/103 （base=main，base SHA=ad958d2057d249be4ba738ac8f72ac4609b65bfb，head 分支=feature/batch-b-s03-backup-preflight-20261027）。最终 HEAD SHA 请以 PR 当前值和本轮交付报告为准；该 PR 尚未合并，不能称为可用备份恢复。


---

## 7. Batch B · S03 B1 接续补全与接口冻结请求（2026-10-28）

**本节覆盖第 6 节旧 B1 源码数量与风险清单，仍为 SOURCE_ONLY，未通过 Dart/Flutter 编译或真实恢复验收。**
本轮接续原分支 feature/batch-b-s03-backup-preflight-20261027 和原 Draft PR #103（https://github.com/sunsimilarsun/OmniFlow/pull/103），未新建备份引擎/数据库，也未直接修改 main、S00、B05、Router、S09 UI 或公共构建脚本。起始 PR HEAD ed0f7f9b82aa172bcebee2b2a06350653e183255；起始 main ad958d2057d249be4ba738ac8f72ac4609b65bfb，根 AGENTS.md 已重读。S00 Draft #92 当前检查时 HEAD 1a673d93d9ead43de9cbfed732804cebe72c2a65，S01 Draft #93 HEAD 0d8d7fc63d6d889cbc9ac3648bc22668f6d0f6ae，Batch B 前置合同 PR #95 仍是 PRE-FREEZE。也核对了 S02 #97、S04 #104、S06 #105、S07 #101、S09 #99 等独立开发范围，未把它们的候选数据视为可信全量备份。

### 7.1 B1 新增或强化的真实代码

| 文件 | 具体业务/安全能力 |
| --- | --- |
| lib/src/storage/backup_identity_ledger.dart（新增） | canonical identity-ledger v1；按原模块/nativeId/sourceRevision 绑定逐条 payload 的原字节长度和完整 SHA-256；保留来源 owner+sourceKey、sourceRevision、originalUrl、capturedAt、关系 type/终点、附件路径以及生命周期；拒绝重复 ID、重复 source identity、重复附件、孤立负载、关系集合不一致、路径错位、损坏与未知 schema。具体业务正文/标签/时区等保持在**原模块字节负载**，S03 不重写领域数据 |
| lib/src/storage/backup_zip_preflight.dart（修改） | 对 archive 中 identity-ledger 实际读取、SHA 校验和交叉核对；旧 B1 ZIP 如无逐条 ledger 可进行只读解析但必须降级 partial，永不据此报告可恢复；损坏档案返回安全错误码且不泄露 parser.source 或不可信 manifest |
| lib/src/storage/backup_restore_review.dart（新增） | 完全只读的新建候选 / skipIdentical / 冲突 / tombstoneHold / 未读取真实库分类；比较 ID、原业务 revision、精确 payload hash、来源/关系/附件 graph hash，不以仅有同名或时间戳决定覆盖；构造 S00 grant/provider/冻结旧写入和 domain owner 外部快照回执门禁；可选模块覆盖审计中未真实执行的 staged、verified、activated、skipped、conflicted 等计数一律 null/UNKNOWN |
| lib/src/storage/backup_storage_contract.dart（新增） | B2 待接的单事务快照请求、不可覆盖的 stageImmutable 请求和独立 canonical migration receipt v1 DTO；包含 workspace、operationId、sourceRevision/watermark/hash、实际回读字节数/hash、Authority stage、旧写入冻结与动作禁止等字段；unknown/false-authority 声明拒绝。无文件写入或 provider 接线 |
| lib/src/storage/backup_manifest.dart（修改） | outward encode 重新验证、严格 UTC 时间与日历有效性、非法 UTF-16 surrogate 拒绝；S03 package v1 不静默升级未知 schema |
| lib/src/storage/backup_export_policy.dart（修改） | 8 MiB 单候选上限；JSON 解析后结构化敏感字段扫描与规范化一致性检查，重复 JSON key、混合转义/不同解析器歧义均拒绝（即使 payload hash 一致）；用户明文确认仍必需 |
| test/backup_zip_preflight_test.dart（修改） | 增加 manifest 与 identity ledger roundtrip、缺 ledger 兼容降级、伪造身份 SHA、拒绝 JSON 重复 key / UTF-16 / 错日期、拒绝加密 ZIP / symlink / local-header 篡改、异常隐私字段绝不回显等 |
| test/backup_identity_ledger_test.dart（新增） | 来源元组、身份、Unicode、归档、关系、附件完整 roundtrip 与损坏/重复/未知版本反例 |
| test/backup_restore_review_test.dart（新增） | 本机相同项幂等跳过、原 revision 或来源关系变化冲突、权限撤销、read-only、容量不足、快照过期、墓碑不复活和 UNKNOWN 计数 |
| test/backup_storage_contract_test.dart（新增） | Stage 参数含幂等 ID、路径隔离、manifest source receipt、导出 tombstone 覆盖、canonical 回执、回读 hash 与 false file_primary 防护 |

旧 S03 文件 backup_digest.dart 保留且复用，没有引入另一套 SHA-256/ZIP 解析实现。此轮共 7 个 S03 Dart 功能文件及 4 个 Dart 测试文件，共 **66 项测试源码**（31+11+14+10）；不声称 66 项已运行。

### 7.2 格式、无损与旧格式兼容

- ZIP archive v1 保留原 manifest.json、payload/<module>/... 与 module-level ID、revision/watermark、source count/omitted/relation count 语义；严格拒绝未知 package/schema 版本。identity-ledger v1 是可选的向前补充：旧 B1 archive 缺 ledger 时仅能进行兼容只读的 partial 诊断；新 archive 有非空业务实体时必须带相应 ledger 才能获得逐条身份校验证据。
- 对原业务数据字节**不进行通用结构重写**：Domain owner 的 NOTE Markdown、Todo JSON/ICS、Browser userscripts 等经领域 codec 编码成 payload，S03 校验长度/SHA 和身份账本；不把可重建缓存、系统批准、原 Widget ID 当用户数据。来源 owner+sourceKey 不规范化、不使用 SAF documentId 替代。若领域正文自身 schema 不完整，完整性校验不能弥补丢失业务字段。
- identity-ledger 将 source graph 与 payload 单独比较；同 bodyHash 但来源/入出关系修订不同，不得判为幂等同一记录。跨模块关系端点未闭包、附件缺失、隐私字段或未知版本只能拒绝/partial。墓碑保持 tombstoneHold，不能从导入包自动复活已删除项。
- Canonical JSON 仅为 archive metadata/严格便携 JSON 入口的安全约束；包含非 canonical JSON、UTF-8 错误或非法 surrogate 的旧文件仍保留，显示不可安全导入，**不能格式化后默默覆写原文**。当前 ZIP64、额外 ZIP 字段、任意二进制、加密 ZIP 与超过容量上限的内容保持 fail-closed；B2 应根据实库规模和合法 JSON 格式评估扩展策略。

### 7.3 B2 对 S00 和业务 owner 的 API 需求（**参数契约，不代表现有 S00 已提供这些函数**）

| 提供方 / 所需操作 | S03 需要的输入参数 | 成功回执 / 必须区分的失败 |
| --- | --- | --- |
| S00 grantStatus / StorageStatusPort | workspaceId、当前持久 SAF grant、Provider capability、目标文件是否可读写、剩余空间 | available/read_only/permission_lost/unconfigured、snapshotStale、providerUnsupported、workspaceChanged；未经用户授权不得恢复 grant |
| Domain S01–S08 一致性 source snapshot | BackupModuleSnapshotRequest: operationId、moduleId、workspaceId、expectedSourceRevision、expectedSourceWatermark、includeTombstones=true | 在一个一致性读事务内返回完整稳定 ID、来源元组、全部关系/附件、schemaVersion、sourceCount、eligible/omitted/count、sourceRevision/watermark、实际字节与 receiptSha256、transactionStable；无法证明完整必须 partial/not_ready |
| S00 stageImmutable 与 readVerified | BackupImmutableStageRequest: operationId、workspaceId、Backups/ 下的逻辑路径、expectedSha256、expectedByteLength、expectedWorkspaceHeadSha256、sourceSnapshotReceiptSha256；字节流由未来 writer 协议决定 | 只追加、不可覆盖、真实 read-back 长度与 SHA、grant/provider 错误、低容量和断点重试；成功 Stage != file_primary |
| S00 commitHead / reconcileOrReportConflict | source revision/hash、workspace/head 预期版本、外部编辑冲突双方、当前授权、旧写入冻结确认、稳定 operationId | verified/activation_pending/file_primary/conflict/permission_lost/partial；旧写入、外部编辑或头版本漂移必须保留原始文件与旧库 |
| Domain restore/FTS/Home/S09 | 已核验 ZIP/identity ledger、目标域现有稳定 ID/修订/hash、来源闭包、业务类型与 schema、禁用脚本/旧批准标志 | create/skip-identical/conflict/hold-tombstone、真实恢复数、索引重建结果；S09 仅显示可信 receipt，不把 decode 成功显示为恢复成功 |

S03 独立回执 DTO 为 omniflow.s03-storage-receipt v1，字段包括：formatId、formatVersion、operationId、workspaceId、moduleId、stage、sourceRevision、sourceWatermark、sourceSnapshotHash、archiveHash、destinationLogicalPath、verifiedBytes、verifiedContentHash、sourceWritersFrozen、readbackVerified、actionsSuppressed、lastErrorCode。数据只是在 S03 内可编码/解码的结构，**必须由可信 S00 真实回执和相关 owner 签出后**才能进入 UI 或恢复权威判断；仅依赖 package 内 hash/布尔标志不能认证来源。

典型错误码：S03_PERMISSION_REVOKED、S03_PERMISSION_READ_ONLY、S03_WORKSPACE_CHANGED、S03_PROVIDER_UNSUPPORTED、S03_SPACE_UNKNOWN、S03_INSUFFICIENT_SPACE、S03_SOURCE_CHANGED、S03_SNAPSHOT_RECEIPT_MISMATCH、S03_OLD_WRITER_ACTIVE、S03_RECORD_CONFLICT、S03_RELATION_NOT_CLOSED、S03_IDENTITY_LEDGER_MISSING、S03_RESTORE_INTERRUPTED、S03_WRITER_NOT_READY。当前只读 review 始终 canRestore=false，完整来源包也不视为 B2 已 ready。

### 7.4 实际验证、权限和数据保留

- GitHub 源码逐文件回读、导入依赖与保护文件范围检查完成；针对 11 个 S03 Dart 文件（7 功能 + 4 测试）执行了轻量词法括号/字符串边界静态核对。首次发现 manifest 文本补丁重复尾部，已从修改前提交恢复并重新施加合法日期/Unicode 校验，第二次 11/11 结构核对通过。**该核对不是 Dart parser/analyzer，也不是源码已经可编译的保证。**
- G0=SOURCE_ONLY；G1=SOURCE_ONLY（codec/sidecar/review/receipt/test 源码齐备）；G2=BLOCKED（真实 SAF stage/readback）；G3=BLOCKED（authority 切换、停旧写入、重建索引）；G4=NOT IMPLEMENTED（无真实 UI 接线）；G5=NOT RUN。
- Flutter/Dart format、analyze、全部 66 项单元测试、Kotlin/JUnit/Gradle、APK、真机/SAF/断电/跨设备测试均 **NOT RUN**，遵从用户要求在 B10 全量集成后统一执行。没有用模拟 fixture 冒充真实用户数据恢复验收。
- 所有异常情况均保留原 ZIP、旧数据库、原业务文件、迁移历史及双方冲突内容；不自动申请 SAF 授权、不重新执行 B09 动作或用户脚本。纯 SHA-256 是完整性校验，不是来源签名或加密。

### 7.5 仍需处理 / 下一轮首项

1. 原 B1 manifest 不能证明用户全库真实可导出，identity-ledger 也无法修复某个 Domain 源 codec 自身缺字段的问题。先让 S01/S02/S04/S05/S06/S07/S08 各自给出冻结的全量 schema/snapshot 回执与敏感字段白名单（S01 必含旧 B05 incoming relations、归档、source owner/key、原版本）。
2. 等 S00 冻结实际 grant/readVerified/stageImmutable/commitHead/reconcile 接口与外部编辑/冲突/崩溃恢复语义后，在 B10 受控集成基线**首先完成真实 ZIP 生成 → SAF 读回 SHA/长度 → 可信 domain receipt 对账**；再开发恢复 staging、冲突解决、引用闭包、幂等二次导入、失败回滚和派生索引重建。
3. 最终集中测试务必包含 B1 新旧 ZIP、带身份 ledger roundtrip、64 MiB 原包/96 MiB 展开边界、错误码/隐私脱敏、B05 全量 UUID/sourceKey 关系以及 SAF Provider 撤权。超过安全上限的大 vault 需要单独做流式策略，不静默跳过并宣称 complete。

本轮**未合并 main，未完成真实 S03 备份恢复，也未执行 66 项测试**。最终提交 SHA 以本轮 GitHub PR #103 回读结果为准，不在文档内写自引用 SHA。


---

## 8. Batch B · S03 B1 补强与 S00 实际端口适配（2026-10-28）

本节接续 Draft PR #103 原分支 feature/batch-b-s03-backup-preflight-20261027，不重新建立模块、不修改 main 或其他开发对话分支。开始时重新核对 main ad958d2057d249be4ba738ac8f72ac4609b65bfb、AGENTS.md、PR #103 起始 HEAD 30e183e2279b1d8aade194d6c3ebc1511ae6c3b8、S00 #92、S01 #93、Batch B #95，以及本模块原 handoff/ownership/storage/acceptance 规则。S00 PR #92 检查时 HEAD 为 256a61feb27a12c46034a3d8dad30d9c5b767574。旧版第 7 节记录的“66 项待运行测试”现由本节新数量覆盖。

### 8.1 本轮实际新增与修复

| 文件 | 变化和安全语义 |
| --- | --- |
| lib/src/storage/backup_json_ambiguity.dart（新增） | 业务 JSON 安全扫描器：在 jsonDecode 前限定对象嵌套及总 key 数，对同对象重复键和 Unicode escape 等价键明确拒绝。保留原始合法 JSON 字节、缩进、字段次序、Unicode 转义，不通过先解码再重新编码来“修复”旧内容 |
| lib/src/storage/backup_export_policy.dart（修改） | 业务 JSON 不再强制 canonical（只对 S03 自身 manifest/ledger/receipt 要求 canonical）；扫描解码后的敏感键/带签名 URL；修复带空格敏感键名的归一化；异常返回仅允许 S03_ 错误码，其余统一 S03_EXPORT_REJECTED，避免暴露原文 |
| lib/src/storage/backup_s00_adapter.dart（新增） | 对照实际 S00 WorkspaceFileLedger.Target 与 WorkspaceFilePort 定义的纯数据适配方案：module=backup、nativeId、logicalPath、sourceRevision 正整数、sourceHash、formatVersion。源 hash 必须与调用方汇总快照 receipt hash 一致；额外要求源证据已核验。单个 Stage blob 只能 <=6 MiB，超过明确 S03_S00_BLOB_TOO_LARGE，禁止自动截断/伪分包 |
| lib/src/storage/backup_s00_adapter.dart（继续） | stage candidate 上可核对实际待写入字节长度/完整 SHA-256；提供 S00 典型错误的隐私安全映射。即使候选参数一致，B1 的 canWrite/canActivateAuthority 均恒为 false；不自行申请 SAF、不提交 head、不切换旧写入来源 |
| lib/src/storage/backup_manifest.dart（修改） | user.js 大小写别名也强制恢复默认禁用；继续采用严格 canonical 元数据与模块版本拒绝 |
| lib/src/storage/backup_zip_preflight.dart（修改） | ZIP Unix external attributes 如非普通文件/无类型，全部视为 special file 拒绝，不只拦截 symlink 和目录 |
| lib/src/storage/backup_restore_review.dart（修改） | 将后续应调用的 S00 方法名更正为实际源码方法：workspaceGrantStatus / workspaceListSnapshot / workspaceStageImmutable / workspaceCommitObservedHead / workspaceReadVerified / workspaceReconcile；新增 S03 适配器容量与字节校验错误码 |
| test/backup_json_ambiguity_test.dart（新增） | 非 canonical 但合法 JSON 字节保留、跨对象重复键许可、同对象重复键和 Unicode alias 拒绝、深层嵌套、防秘密字段逃逸、文件超限等 |
| test/backup_s00_adapter_test.dart（新增） | S00 真实参数字段、6 MiB 临界值与超限、sourceRevision/hash、非法原生 ID、路径深度/文件名、权限和不确定写入错误映射、实际 byte hash/长度与 B1 不触发操作 |
| test/backup_zip_preflight_test.dart / test/backup_restore_review_test.dart（修改） | 原重复 JSON/规范化测试改为无损兼容预期；加入特殊 ZIP 类型、脚本后缀大小写及 S00 实际函数名约束 |

旧 backup_digest.dart、identity-ledger、原业务 snapshot 及 ZIP 预检逻辑均复用；没有另写 ZIP/SAF 引擎或数据库。到本节为止，S03 共 9 个独立 Dart 功能源码文件、6 个 Dart 测试文件。测试定义 **85 项**（33 + 11 + 14 + 10 + 8 + 9），均为待运行 SOURCE ONLY，不是 85/85 测试通过。

### 8.2 S00 实际能力核对及与 S03 的差距

从 S00 PR #92 当前 native/android/content/WorkspaceFileLedger.kt 与 DocumentsWorkspace.kt 确认如下源码事实（尚未做真实设备验收）：

- WorkspaceFilePort 目前是 Kotlin internal 接口；具有 workspaceGrantStatus、workspaceListSnapshot、workspaceStageImmutable(target, ByteArray)、workspaceCommitObservedHead(target, contentSha256, expectedParentSha256, userConfirmed)、workspaceReadVerified、workspaceReconcile。S03 不把方法直接视为已经公开稳定的 Flutter API，调用方需要 B10/S00 接线。
- WorkspaceFileLedger.Target 的精确字段是 module、nativeId、logicalPath、sourceRevision (Long>0)、sourceHash (64 hex)、formatVersion；backup 作为合法 module 对应 Backups 根目录，逻辑路径 2–4 层且叶子满足特定 safePart 正则。
- 单个不可变 blob 最大 6 MiB，而 S03 ZIP 的独立 B1 preflight 最大 64 MiB。这是**真实阻塞的容量差**：小于等于 6 MiB 只是参数/大小候选；大于 6 MiB 的 ZIP 当前不能直接使用 S00 stageImmutable。不得将 archive 64 MiB preflight 上限误当作 SAF writer 已支持的大小，不做自动截断或未经验证的分包。
- S00 的 observed-head 提交需要 userConfirmed=true，非首版需要外部编辑器对稳定文件手动应用新内容并重新核对字节；Stage/Observed Head/Verified Read 均不是 generic file_primary cutover。当前 S00 没有提供自动解决所有 Provider CAS、外部编辑、旧 writer freeze 与 G5 的保证。
- 适配策略明确区分 sourceRevision(Long) 与 S03 JSON 中的 sourceRevision/watermark(String)：B2 必须由领域 owner 给出稳定、单调、可重试的聚合版本，不允许猜测时间戳或截断 hash 代替。S00 sourceHash 必须来自经过验真的多模块快照聚合 receipt；S03 manifest 中自带哈希不能认证来源。原 S03 stage DTO 字段 expectedWorkspaceHeadSha256 只是旧候选字段，B2 不得当作 S00 workspace 根 hash，提交时实际需可信的 expectedParentSha256。

### 8.3 B1 状态、B2 依赖与后续工作

- B1 schema/ledger/ZIP/privacy/恢复 diff/S00 shape adapter：SOURCE_ONLY。新 JSON 扫描器只用于避免 JSON key 歧义与秘密泄露，不能代替 S01–S08 的实际领域 schema 解释和真实全量 snapshot；S03 也没有通用恢复 writer。
- G0：SOURCE_ONLY，GitHub 真实源码已核对。G1：SOURCE_ONLY，独立代码与测试源码已新增。G2：BLOCKED，S00 文件 API 仍在 Draft 且 archive 大小可能超过 6 MiB；暂无来自 S01–S08 的全量快照可信回执。G3：BLOCKED，缺少旧 writer freeze、跨模块关系审计、索引重建与多 Provider 数据回退门禁。G4：NOT IMPLEMENTED（没有假恢复成功 UI）。G5：NOT RUN。
- 针对 S03 独立 15 个源码/测试文件执行了 GitHub 回读和轻量字符串/括号结构核对，15/15 无可见词法失衡（不是 Dart 编译/Analyzer）。前序接入器补丁发生一次内容重复，已从原始提交重新生成并核对修复；不得将早期坏的中间 commit 作为验收基线。
- Flutter/Dart format/analyze、85 项 Flutter 测试、Kotlin/JUnit、Gradle、APK、真实 ZIP->SAF->读回、同签名升级、设备 SAF/provider/权限中断和跨设备往返均 NOT RUN；遵从全部模块/总控代码完成后统一运行的决策。
- 未触碰 AGENTS.md 指定的构建交付流程，没有请求 APK，也没有生成/交付 APK；没有修改 main、S00 Workspace、Room/ContentRepository、MainActivity、RouterEntryActivity、共享脚本或其他 owner 分支；旧 Room/SQLite/Prefs、用户文件、原 ZIP、迁移历史和冲突双方保持不动。
- 未来 B2 首项：与 S00 对齐是否为完整备份提供 **可重试多分片/流式 archive 或单一非 WorkspaceFilePort 的授权 Backups writer**，确定 atomicity/readback/hash/manifest 组包策略；仍需 S01–S08 的可信全量 snapshot+稳定 ID/来源/关系+隐私白名单。完成接口契约后实现实际 ZIP 生成→SAF 写入→逐文件/整包读回 hash→部分包/冲突回退，再接恢复计划与 S09 真实回执。
- 待合并前务必使用真实 Dart analyzer 和 Flutter tests 检查新 scanner、Unicode 键别名、ZIP reader、S00 adapter 接线；本节结构核对不能代替编译验收。

本节最新 GitHub commit SHA 以本轮最后 PR #103 回读值为准；PR 保持 Draft，绝不据此宣布完整备份或恢复已可用。


---

## 9. Batch B · S03 B1 大包备份分卷安全候选（2026-10-28）

状态：**SOURCE_ONLY；实际 ZIP / SAF 备份恢复未实现，所有运行测试 NOT RUN。** 本节接续现有 S03 Draft PR #103，覆盖上一节超过 6 MiB 还没有独立实现的旧状态，不宣布 S00 写入协议已冻结，也不替用户决定采用多文件备份。原 ZIP、旧数据库、用户文件与迁移历史一律保留。

### 9.1 GitHub 基线与权限边界

- 本轮开始核对 main SHA ad958d2057d249be4ba738ac8f72ac4609b65bfb；S03 原 PR #103 起始 HEAD 72777f84db78a67e4e3a5ef6fcb7ea608276fb06；分支仍为 feature/batch-b-s03-backup-preflight-20261027，base=main。
- 重新读取 AGENTS.md、S03 handoff、PR #95 下 Storage Contract / Module Ownership / Migration Acceptance，以及 S00 PR #92 的 WorkspaceFileLedger.kt 和 DocumentsWorkspace.kt。检查时 S00 HEAD e5c47199c6b1bbf4ec905874123243d5ba5cc7a1，原生 WorkspaceFileLedger.MAX_BYTES 仍为 6 MiB，backup 模块的逻辑根目录是 Backups。
- S00 WorkspaceFilePort 的 stage/commit/readVerified 仍以单个对象为单位。多个分卷提交不具有跨文件原子性，observed_head/staged 与 file_primary 不同义；S03 没有新建第二套 SAF writer 或 Room、修改 MainActivity/RouterEntryActivity、共享依赖和其他分支。

### 9.2 B1 本轮源码变化

| 文件（仅 S03 所有权） | 实际新增/强化行为 |
| --- | --- |
| lib/src/storage/backup_volumes.dart（新增） | 规范化索引 omniflow.backup-volumes v1，确定性 bundleId=整包完整 SHA-256，保存原 ZIP 全长/hash、sourceSnapshotReceiptSha256、严格卷号/路径/偏移/字节数/每卷 SHA-256；拒绝未知版本、冗余字段、异常/重复路径、索引伪造、超限与卷次不连续 |
| backup_volumes.dart（继续） | 每卷固定上限 4 MiB，最多 16 卷，对应原 S03 ZIP 最大 64 MiB；索引文件不超过 64 KiB。默认不分卷，需要 allowMultipartCandidate=true 的显式选择；小于等于 S00 6 MiB 的包优先原单 ZIP 模式，超过 64 MiB 不支持 |
| backup_volumes.dart（继续） | preflightAndPlan 先复用现有 BackupZipPreflight 的 ZIP/manifest/隐私/关系检查，再规划分卷；空间预算保守覆盖 S00 stage 与 stable 双份对象及恢复余量。Inspect 先逐卷核对路径、大小、hash；缺卷=incomplete，伪造/坏卷/额外文件=rejected；卷完整后按索引顺序重组成原 ZIP，重新校验整个 SHA-256 和 ZIP 安全预检，仍 canRestore=false |
| lib/src/storage/backup_volume_staging.dart（新增） | 只读 S00 分卷 stage 计划，分别映射 backup module 的 sourceRevision/sourceHash/nativeId/logicalPath/formatVersion；仅当全部分卷有相同工作区和稳定来源、有效 head、正确格式、长度与 hash 的真实回读证据，才能提出最后索引对象的 stage 候选。所有候选的 canWrite/canActivateAuthority 始终 false |
| lib/src/storage/backup_s00_adapter.dart（修改） | 沿用原 WorkspaceFilePort 参数，按格式版本精确限制常规 ZIP 后缀、分卷 .vNN.part 后缀与索引 .volumes.json 后缀，不放开任意文件；新增 S00 源/hash/格式校验的调用通道 |
| test/backup_volumes_test.dart（新增） | 独立构造合法超过 6 MiB 的 STORE ZIP；分卷规划、格式往返、完整回读、逆序输入、缺卷/错卷/篡改哈希、容量/来源回执不足、额外文件、非法版本、索引伪造与不完整恢复等测试源码 |
| test/backup_volume_staging_test.dart（新增） | S00 真实 target 结构、索引必须最后暂存、没有所有分卷回执不能提出索引候选、跨工作区或源修订改变和错误 head/format/hash/byteLength/Provider 错误全部被拒绝 |

以上分卷包不是独立可打开的标准 ZIP：每份 .part 都只是普通二进制片段，唯一的 .volumes.json 严格索引描述如何**在只读验证通过后**无损拼回原 ZIP。真正的用户备份体验应由 B10/S00 决定是单 ZIP 流式写入还是用户显式接受分卷；当前尚无选择 UI、真实分卷 writer 或成功回执。

### 9.3 B2 必须保留的接入门禁

1. 从 S01–S08 业务 owner 的稳定单事务全量源快照取得真实 stable native IDs、关系闭包、隐私白名单、sourceRevision(Long>0) 和聚合 sourceHash / trusted receipt。ZIP 或索引内自报的 hash 不是来源认证。
2. 用户主动同意分卷后，S00 针对每份最小的 4 MiB 文件执行 stageImmutable 与显式确认的 observed-head 流程，再 workspaceReadVerified；B10 接线必须绑定实际 workspaceId/grant、业务版本、blob/hash/格式/head 回执。断电、无权限、未完成卷：保留所有材料并报告 partial/not_ready。
3. 只有每卷完整 verified readback 才可最后暂存 .volumes.json 索引，索引读回后还要**重新读所有卷**、核对整个原 ZIP SHA-256、执行 ZIP manifest/身份账本/关系/隐私预检。任意一步中断不得展示 complete 或偷偷删卷。
4. S00 当前多头无原子全有/全无提交，必须设计持久 journal / 双向冲突保留 / 幂等重试和不同工作区撤权处理。不得把 staged 或 observed_head 当 file_primary，也不得恢复旧的用户脚本启用态、动作批准、Media3 缓存。
5. 大包仍存在明显内存风险：当前 B1 只读 VolumeInspector 可能拼接 64 MiB 内存 ZIP，并由旧 ZIP reader 再次复制数据；**不能直接作为 Android 低内存机型的生产恢复实现**。B2 需要流式哈希、限制解压内存、SAF Provider 测试与真实设备证据。

### 9.4 本轮执行结果与下轮第一项

- S03 当前 11 个 Dart 功能文件 + 8 个 Dart 测试文件，**113 个测试定义**（前次 85 + 新增 volume 19 + staging 9），均为 SOURCE_ONLY / NOT RUN。通过 GitHub 已提交源码的逐文件回读与轻量括号/字符串词法静态断言（19/19 无可见失衡）；这**不能**证明 Dart 编译或单测通过。
- G0/G1=SOURCE_ONLY；G2=BLOCKED（真实 SAF 分卷读写/回读）；G3=BLOCKED（多文件原子性、旧写入冻结、关系和索引重建）；G4=NOT IMPLEMENTED；G5=NOT RUN。Flutter/Dart format/analyze/test、Kotlin/JUnit/Gradle、APK、Android 真机/SAF、设备重启/Provider 丢权限、备份与恢复往返都未运行。
- 只修改 S03 独立代码和本 handoff；不触碰 main、S00 Storage Core、受保护入口/构建文件和其他 PR。
- **下一轮首项**：S00/B10 确定完整备份最终形态：优先评估受控流式单 ZIP；若明确采用分卷，则冻结多卷 staged/readVerified/回执/取消/恢复策略和用户主动选择流程，并使用本轮 B1 的卷格式与先卷后索引校验；之后接可信模块 snapshot 与真正的回退。继续保留所有旧数据，直至统一 G5 运行验收。

本轮最终 commit SHA/PR 状态以最后实际 GitHub 回读为准，不把独立 B1 预检宣称为恢复已经可用。


### 9.5 S00 并行更新的最后复核

在本轮 PR 更新后重新核对 S00 Draft #92 最新 HEAD a2e65c1ea0c767f9ec05be2d9fb7e0811f948705：WorkspaceFileLedger.MAX_BYTES 仍为 6 MiB，WorkspaceFileLedger.Target 六字段与原 stage/read/observed-head 入口保持兼容。S00 另增加 workspacePrepareNextEpoch、workspaceListArchive、workspaceReadHistoricalVersion、workspaceInspectRecovery、workspacePreserveEvidence、workspaceRestoreStable、workspaceDismissPending 等共享恢复/证据 API。S03 在 backup_restore_review.dart 中记录这些未来 B2 依赖及测试源码，没有复制 S00 的恢复 journal、头链或取消机制。此 API 仍为 Draft、尚未执行 G5；B10 合流必须重新核对最后版本。分卷 B1 也不能因为这些新方法存在就宣称跨分卷原子事务或 file_primary。
