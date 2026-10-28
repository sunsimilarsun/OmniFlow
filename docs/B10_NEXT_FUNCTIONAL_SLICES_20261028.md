# B10 下一批功能切片交接 · 2026-10-28

核查起点：`5b74029`。实施分支：`codex/b10-first-functional-slices-20261028`。本轮提交见 [PR #113](https://github.com/sunsimilarsun/OmniFlow/pull/113) 的最新 head；本地 `verification.json` 绑定提交、受测文件哈希及结果。

本文记录当前源码中的 I1b、I2b 和 D1b 首个子切片，供集成、回归和下一步接续。排期及完整目标以 [ROADMAP](ROADMAP.md) 为准；架构边界见 [ARCHITECTURE](ARCHITECTURE.md)。**本轮自动回归已通过，设备生命周期和真实 Provider 验收仍待进行。** 本记录不授权真实旧数据 authority 切换。

## 1. 本轮范围

| 切片 | 当前源码交付 | 完成口径与边界 |
| --- | --- | --- |
| I1b Router 聊天交接 | 原生持久草稿、一次进程内许可、原生 CAS 发送预留、真实聊天回执核对、恢复列表及显式重试入口；聊天退休请求 ID 保护 | 已接生产存储和入口，本轮自动回归通过，设备生命周期验收待进行；不承诺远端恰好一次 |
| I2b Home 可靠失效 | Todo/Room 事务内投影日志、来源代数与 ACK、发布围栏、进程内展示核验、首帧后已有数据库对账、午夜/提醒/权限/时间变化处理 | 仍是派生摘要；不切换 Todo/Room 权威，不在首帧打开业务数据库，不初始化不存在的业务数据库 |
| D1b 首个子切片 | 从选定普通 NOTE 准备完整双成员；真实不可变候选 IO、实际 ZIP 导出回读、隔离目录恢复及重启核验；可达高级页面 | **仅 generation 1 候选副本**，不是完整日常更新 writer；**隔离恢复不等于空工作区业务恢复，也不是 D2 恢复证明** |

普通 Notes、内容库、Todo 继续使用当前业务仓库。独立文件笔记及 S00 V1 原有接口没有因新候选路径自动获得统一业务权威。

## 2. I1b：Router → 持久草稿 → 聊天回执

### 2.1 实际数据链

1. 用户明确点击 Router AI 时，原生先将输入和新 request ID 写入 `RouterAiDraftStore`；写入或回读未确认则保留原输入，不授予发送许可。
2. 原生 Router 为这一活跃点击生成一次、有效期有限的进程内许可。MainActivity 只消费原生保存的许可；Intent 自带字段不能授予许可。许可不写入磁盘或 Bundle，进程死亡后不会恢复。
3. Flutter 按实际输入区分普通问题、明确动作和需澄清的内容。动作仍进入现有审阅流程，导航不执行动作。
4. 普通问题先由原生草稿 CAS 持久化 `dispatchReserved`，再调用 B07。B07 使用自己的持久消息/attempt 记录，回执来自实际 history，不把导航 ACK 或 HTTP 200 当成消息已保存。
5. 拿到实际 B07 user-message ID 后，原生草稿转为 `acknowledged` 并清除 rawInput；取消也清 rawInput，但保留 opaque request ID。边界失败、缺回执和结果未知均不把旧预留重置为 pending。

恢复列表打开草稿默认没有自动发送许可。用户核对后可显式继续处理；结果未知的原请求不会自动重发。再次尝试会明确建立新请求，保留旧请求的未知证据。编辑尚未尝试的草稿时，取消旧输入和新建请求在同一个原生 journal commit 中完成。

### 2.2 状态、并发与隐私

- `pending → dispatchReserved → deliveryUnknown / acknowledged / cancelled`；blocked 需要明确处理，不是自动重试入口。CAS 使用 expectedRevision，多个 bridge/store 实例共享原生串行锁。
- journal 限制输入长度、保留输入的活跃记录数、总记录数和序列化大小；容量达到上限时拒绝新请求，不驱逐旧 ID 使其重新可发送。列表只展示有限近期终态，旧终态 ID 仍可精确查询。
- 坏类型、未知 schema、坏 UTC 时间或损坏 journal 拒绝读写，不用空数据覆盖。
- native journal 与 B07 history 是两个持久边界，未声称跨存储事务。跨边界中断后只核对 ID、回执和状态；状态缺失不等于“此前未发送”。
- B07 history 保留删除/purge 后的退休请求 ID，不保存被删正文；退休集合达到容量后封闭未知请求准入。来源隐私清理与普通 history 写入共用现有权威和退休保护，旧快照不能通过缺回执重新准入已退休 ID。
- Key 仍来自安全凭据适配器，最终外发前重新读取并核验当前配置/attempt；原生草稿和 history 不备份 Key、批准或网络客户端状态。

主要实现：

- [RouterAiDraftStore.kt](../native/android/RouterAiDraftStore.kt)、[RouterAiDraftBridge.kt](../native/android/RouterAiDraftBridge.kt)、[RouterEntryActivity.kt](../native/android/RouterEntryActivity.kt)、[MainActivity.kt](../native/android/MainActivity.kt)。
- [native_router_chat_draft_store.dart](../lib/src/ai/native_router_chat_draft_store.dart)、[router_chat_handoff_controller.dart](../lib/src/ai/router_chat_handoff_controller.dart)、[router_ai_drafts_page.dart](../lib/src/ai/router_ai_drafts_page.dart)、[ai_chat_page.dart](../lib/src/pages/ai_chat_page.dart)。
- [ai_models.dart](../lib/src/ai/ai_models.dart)、[ai_history_store.dart](../lib/src/ai/ai_history_store.dart)、[ai_source_purge_guard.dart](../lib/src/ai/ai_source_purge_guard.dart)。

### 2.3 剩余边界

原生串行与 Flutter 队列只覆盖当前应用进程/isolate 的已接入口，不是跨进程 CAS。无服务端幂等协议时，网络未知仍需用户决定，不能承诺服务端只处理一次。系统旧备份、跨设备/跨 epoch 恢复时如何携带退休保护，不由本轮普通开放备份自动解决。真实 Key、冷/热交接、进程死亡、缺凭据、网络断开与设备返回路径仍需目标提交验收。

## 3. I2b：事务日志与 Home 展示核验

### 3.1 来源仍是业务数据库

Room 从 schema 3 升为 4，只新增私有 `home_projection_journal`；Todo SQLite 从版本 1 升为 2，新增对应投影日志。日志记录源 store ID、generation、acknowledged generation；业务变更与 generation 增加位于同一源事务。日志不把业务数据迁移到 Home，也不把时间戳当源版本。

旧 schema 有显式迁移，没有 destructive fallback。旧 Room3/Todo1 APK不能直接降级打开新版数据库；回退应使用兼容schema的修复构建，不降低user_version或删除数据库。S01/S02 捕获/审计按已知 schema 接受实际源版本；S01 supplement 继续使用既有 `roomSchema:3` 业务格式，不把 Home 派生表加入笔记业务 fingerprint。Todo portable 捕获也明确识别已知新日志结构，不能把未知 schema 默认为兼容。

### 3.2 失效、发布和补偿

- 业务 writer 在受控锁内先失效当前展示 lease；敏感 Memo 摘要优先遮蔽。即使私有快照落盘失败，进程内旧展示许可也被撤销。
- 捕获在源事务中取得摘要与日志 stamp。Todo 使用其 store 锁，Memo 使用共享 memo 锁；发布与业务 writer 遵守相同锁顺序。
- 发布只合并自己的 Todo 或 Memo 片段，保留另一片段的值及时间；旧全量 Flutter 快照不能抹去原生精确 ID 或替另一领域续期。
- 发布前校验 store 实例/fence epoch 与当前源 stamp；回读快照后，源日志按相同 store ID/generation 条件 ACK。源已变化或旧回调返回时拒绝授予展示许可。
- 首帧读有界私有 cache，并通过 `forDisplay` 隐去尚未在当前进程/生命周期核验的私密摘要。磁盘 ACK 及相同 generation 本身不是展示许可，缓存 payload 也须与已核验值一致。
- 首帧完成后，Home 对已经存在的 Todo/Room 数据库进行受控 worker 对账，重新捕获而非仅相信旧 ACK。数据库不存在时不创建；不遍历 SAF、不读取正文、不发网络请求，也不重放用户动作。
- resume、时间/时区/日期、权限变化撤销旧展示许可并重新对账；前台边界 timer 针对下一午夜/提醒触发时间安排刷新，stop 时取消。卡片点击继续按原 ID 核验源实体/当前调度，失效卡不改开另一实体。

业务提交的成功回执不因派生 Home 发布失败而改成保存失败。跨源数据库与 SharedPreferences 没有物理事务；日志、条件 ACK、失效 lease 和重采共同处理这个边界。

主要实现：

- [HomeFocusNativePublisher.kt](../native/android/HomeFocusNativePublisher.kt)、[HomeSnapshotStore.kt](../native/android/HomeSnapshotStore.kt)、[OmniHomeActivity.kt](../native/android/OmniHomeActivity.kt)。
- [TodoStore.kt](../native/android/TodoStore.kt)、[ContentDatabase.kt](../native/android/content/ContentDatabase.kt)、[ContentDao.kt](../native/android/content/ContentDao.kt)、[ContentRepository.kt](../native/android/content/ContentRepository.kt)。

### 3.3 剩余边界

这不是后台持续同步服务。应用进程未运行时不保证即时对账；再次展示前必须重新核验。设备上的首帧时序、迁移、权限回调、真实时钟变化、锁竞争与杀进程恢复仍需验证。派生日志/摘要不进入业务开放备份作为权威；恢复业务源后重新生成。不能据此宣称 Widget、所有 Info/媒体卡或完整 Home 功能均已验收。

## 4. D1b 首个子切片：成组副本、实际 ZIP 和隔离恢复

### 4.1 可达用户路径及准备

现有文件工作区中，用户从具体笔记行进入“笔记成组副本与恢复”，依次读取当前笔记、确认创建候选副本、确认保存 ZIP、确认恢复到独立目录。用户不手填 UUID、hash 或虚构成功记录。页面由 [workspace_group_page.dart](../lib/src/content/workspace_group_page.dart) 实现，从 [documents_workspace_page.dart](../lib/src/content/documents_workspace_page.dart) 进入。

`groupPrepareFromNote` 调用既有 S01 一致性快照，按所选原 UUID 获取正文、标签原 ID/顺序、来源、归档/时间等元数据。快照有全量行数/字节/关联上限，超限或 schema 不支持明确失败。读取后源仍可能变化；副本明确只复制刚才读取的版本，不自动同步。

当前 executor 只接受普通 NOTE、generation 1 / parent=null 的首份候选描述；拒绝摘录、墓碑及入向/出向实体关系。不复制二进制附件，不把正文里的 URL/资源引用当成已离线保存。S01 canonical Markdown 与完整 legacy metadata supplement 同时保留并重新解码，源码/成员 hash 和长度必须全部一致。

### 4.2 真实物理路径与恢复行为

所有 SAF 操作复用 `DocumentsWorkspace` 的 grant/root、目录/文件查找、create-only 写入和有界回读，使用现有进程锁；未增加第二套权限或 Provider 引擎。

```text
.omniflow/Groups/b05/<idHash-prefix>/<idHash>/<candidateSHA>/a-<UUID>/
  note.md
  legacy-metadata.json
  manifest.json        # 成员完整回读及 domain decode 后最后创建
Backups/group-<archiveSHA>[-<retryNonce>].zip
.omniflow/Restores/r-<archiveSHA>/a-<UUID>/...
```

读端必须指定原 UUID 和完整 candidate SHA，不按 mtime/“最新文件”选版本。相同完整候选重试只读。中断 attempt/ZIP 保留，明确重试使用新目录/新文件，绝不截断原件；每个目标的尝试数有界。目录/成员同名冲突、缺件、变更 hash、未知格式或超限均拒绝，不自动删除历史解决问题。

ZIP 是实际写到 `Backups` 后重新回读的标准 STORED ZIP；只有 manifest、Markdown、metadata 三个固定 entries。导入在任何目标写入前检查名称、重复 entry、大小/CRC/hash、canonical 编码及 S01 domain decode；拒绝恶意路径、未知成员、隐藏/尾随数据和错误源绑定。此格式是单候选笔记包，**不是 S03 全工作区备份格式**；当前采用有界内存字节数组，未实现大文件流式分卷。

恢复目标是当前授权 root 下新建并观测为空的隔离目录，session ID 为完整备份 SHA 的稳定映射。重复导入同一包不会无限新建 session；中断后按同 session 重入。重启后 `groupReadRestoredNoteCandidate` 重新检查每个成员、manifest，并重构 canonical ZIP 验证 session 的 archive hash。

页面只持久化少量 locator 提示，重开后通过真实 read API 核验；提示不当作成功或权威证明。locator 丢失或淘汰时目前没有完整候选 catalog；同一未变笔记重新准备可得到相同 candidate hash。已变源的旧候选需要仍可用的 locator/明确身份，不能凭当前标题猜回。重新导出需用户确认；导出方法缺文件时可以写入，因此不是页面打开时自动执行的只读查询。

### 4.3 必须保留的 false 与欠缺

真实 executor 的 receipt 永远声明：

```text
authorityActivated=false
oldWriterFrozen=false
sourceFreshnessChecked=false
providerCasGuaranteed=false
wholeWorkspaceRestored=false
d2RestoreProof=false
attachmentBytesIncluded=false
stableFilesChanged=0
```

`isolated_empty_restore_scope=true` 只描述隔离副本模式；`emptyScopeVerifiedBeforeWrite` 只记录空目录观察，不能推导 Provider CAS。在私有初始观察证据丢失后，仍能核验相同完整副本，但不能补造初始空目录证明。

**本轮没有完成以下事项：**

- generation 2+ 的日常修改、父提交/完整更新链、统一版本与历史归档；D1a 的纯 parent 校验不能代替真实更新 writer。
- 跨 Provider/外部编辑器并发保障、稳定 Markdown 更新、一般外部编辑导入/三方冲突处理、真实设备中断耐久性。
- 真正另一空工作区中的业务恢复、源最终复核/冻结、逐实体 authority、统一 Notes/search/Home/AI 业务路由切换。
- 附件字节和关联实体闭包、批量旧库迁移、全模块备份/Storage Manager。

因此不得将这个 ZIP 隔离往返回执用于 D2 激活；普通 Notes 和旧 Room 数据保持原权威。D1a 的 `canPublish=false` 仍是纯策略输出，不因新增真实 executor 自动改变。

主要实现：[DocumentsWorkspace.kt](../native/android/content/DocumentsWorkspace.kt)、[DocumentsWorkspaceBridge.kt](../native/android/content/DocumentsWorkspaceBridge.kt)、[WorkspaceGroupCandidate.kt](../native/android/content/WorkspaceGroupCandidate.kt)、[WorkspaceGroupArchive.kt](../native/android/content/WorkspaceGroupArchive.kt)。完整 bridge 输入/receipt/限制见 [S00 vNext 第 8 节](storage/S00_WORKSPACE_PORT_V1.md#8-d1b-first-sub-slice-actual-single-note-candidate-copy-and-isolated-zip-round-trip)。

## 5. 本轮回归证据

固定工具链：Flutter 3.35.7 / Dart 3.9.2、Java17；资源测试保持启用，Robolectric使用已校验Android13/15运行库。以下均为本轮实际执行；定向结果包含在全量内，不重复相加。

| 检查 | 本轮结果 | 日志/范围 |
| --- | --- | --- |
| Host同步 | 218个Kotlin源/测试逐文件一致 | Windows bootstrap实际执行；Bash清单静态/Python核对，未在Linux执行 |
| Flutter定向 | AI关联124/124、最终handoff/history31/31、入口/group UI 13/13 | `i1b-ai-related.log`、`i1b-final-targeted.log`、`root-targeted.log` |
| Flutter全量 | 714/714通过 | `flutter-full-r1.log` |
| Kotlin/KAPT | 生产与测试编译通过；schema4由KAPT生成 | `android-r4.log`；保留schema2/3 |
| Android/JUnit全量 | 462/462通过，0跳过、0初始化错误 | `android-r4-results.json`；包括本轮新增43项 |
| 旧库迁移/恢复 | Room3→4、Todo1→2、旧ACK/崩溃补偿等通过 | 全量中的HomeFocusRecoveryTest，未另算次数 |
| Python / 守卫 | 354通过、8平台跳过；15/15通过 | `python-final.log`、`guards-final.json` |
| Analyze | 0 error、0 warning、62 info | `analyze-r2.log`；info为既有维护项 |
| APK | 本地Debug构建通过，177,401,331字节；v2签名核验通过，证书与旧B10一致 | `apk-build.log`、`apk-signature.log`；本地验证不代表Actions上传 |
| 真机/真实Provider/杀进程/覆盖升级 | NOT_RUN，按用户安排延后 | 不把Robolectric故障注入等同真机验收 |

本地APK SHA-256：`1c6696559e5c9b52535ea9c3c220e13b8f61753183bf2b627ce77bb2d5c3c94a`。证书SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。此包未作为新的下载工件发布；PR触发的Actions需独立核验，工件若成功上传保留3天。

失败过程保留：首次KAPT执行失败后详细诊断重跑通过，未确认首次根因；下一次原生编译暴露Home误用非公开权限监听API，已改用公开通知停用广播及resume实时核验。r3执行462项，14项因新测试请求未配置的Android9运行库初始化失败，另1项在Windows测试库WAL创建失败。草稿测试对齐现有Android13运行库，文件测试改短数据库名并补清理后，r4全量462项通过；产品WAL、资源测试及业务断言均保留。Python的导航接线断言随真实helper更新，消除了无关格式差异；未放宽“导航先于Flutter初始化”边界。

本轮新增测试源码入口包括：

- [RouterAiDraftStoreTest.kt](../native/android/test/RouterAiDraftStoreTest.kt)、[ai_router_handoff_test.dart](../test/ai_router_handoff_test.dart)、[workspace_router_permission_test.dart](../test/workspace_router_permission_test.dart)、既有 history/隐私回归。
- [HomeFocusRecoveryTest.kt](../native/android/test/HomeFocusRecoveryTest.kt)、[HomeFocusBoundaryTimerTest.kt](../native/android/test/HomeFocusBoundaryTimerTest.kt)、既有 Home producer/SQLite/Room 测试。
- [WorkspaceGroupIoTest.kt](../native/android/test/WorkspaceGroupIoTest.kt)、[WorkspaceGroupArchiveTest.kt](../native/android/test/WorkspaceGroupArchiveTest.kt)、[workspace_group_page_test.dart](../test/workspace_group_page_test.dart)、既有 Group protocol/policy 与 DocumentsWorkspaceRecovery 测试。

证据目录：`D:/Android/Builds/OmniFlow-b10-next-slices-20261028`。`verification.json`记录受测源码hash、提交、Host一致性及实际日志核验；`pubspec.lock`未改变。

## 6. 接续顺序与交接注意

1. **B10集成审阅。** 本轮自动回归已收口；以PR当前head及同提交证据审阅，不从旧PR重复合入实现。后续新增切片继续执行定向及全量回归。
2. **设备门禁按声明范围补齐。** 验证同签名升级及 Room3→4/Todo1→2、Router 冷热/退出/进程死亡、Home 首帧与补偿、真实 Provider 撤权/重授/外部变更/低空间。没有 Provider 证据不得推进真实 authority 切换。
3. **D1b 下一子切片先评审更新语义。** 明确 generation 2+、父提交/源图版本、成组日志与可恢复状态、受支持 Provider 写入模式；保持旧 V1/primary/epoch 可读。不要直接解除本轮 gen1 限制当作日常 writer。
4. **D1c 处理外部编辑。** 保存原始字节和未知字段，明确稳定文件、归一化候选及冲突双方；不能直接放宽现有 trusted reader。
5. **D2 单 NOTE 仍有独立前置。** 真正业务目标中的空工作区恢复证明，统一 Notes 门面/精确打开、同一短事务的旧 writer 拒绝、最终一致性重采、持久激活/恢复判定和派生索引重建均先具备。源变动时废弃候选及旧版本证明；不得用本轮隔离副本绕过这些门禁。
6. **随后扩关系/附件，再逐域接恢复。** 保留普通 NOTE/摘录唯一 owner、原 UUID、全局来源键唯一性、双向关系、真实附件字节和墓碑审计。领域恢复能力先于该领域切源，完整 S03/S09 聚合不反向阻塞已独立完成的 Router/Home 功能。

编辑事实源仍是 `native/android/`、`lib/`、`scripts/`；生成的 `android/` 不作为独立源。不要从旧 PR 基线重放本轮已接入的逻辑，不删除旧库或候选证据，不把日志/私有 locator/prefs 标记当成权威切换凭证。主线合并、APK 上传、真机安装及真实迁移均按当时明确授权另行执行。
