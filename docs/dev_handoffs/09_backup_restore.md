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
