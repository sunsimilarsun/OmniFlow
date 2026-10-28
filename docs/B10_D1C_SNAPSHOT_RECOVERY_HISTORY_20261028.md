# B10 D1c · 损坏快照隔离恢复与 16+ 非破坏性历史（2026-10-28）

## 1. 代码事实基线

- 基于 PR #118 `codex/b10-d1c-hunk-merge-evidence-20261028` 的 head `83f9383528de59a229bfc16d4195362ea1d379e3`，本轮在独立分支 `codex/b10-d1c-snapshot-recovery-history-20261028` 开发。
- 仍依赖 PR #114→#115→#116→#117→#118；`main`、B10 集成分支与旧 Room B05 业务权威未修改。唯一 SAF 写入器仍是 `DocumentsWorkspace`，没有第二套文件引擎。
- 范围是已知笔记 UUID + 原 `Notes/note-<UUID>-external-<full SHA>.md` 外部原始快照。只对 user-owned Markdown 外部快照进行可操作**隔离副本恢复**；从未将损坏源就地“修好”、自动覆盖、替换或提升为主存储。

## 2. 16 份以上历史管理

`ExternalSnapshotHistoryPolicy.kt` + `inspectExternalNoteSnapshots(itemId,cursor,limit)`：

1. 移除原 `captureExternalNoteSnapshot` 每笔记 16 份后的硬拒绝。新快照仍 SHA 全名、create-only；相同内容重复导出只回读不覆盖，任何历史版本不自动清理。
2. 每次枚举实际 SAF Notes 名单，最多对**当前16份**实际内容回读 SHA。只允许 `1..16` 页大小，显示实际总数、当前页、损坏/完整/非法名称、旧 `pendingRecovery`，不把未读取的其他页面宣称全部校验通过。
3. 不依赖 mtime/私有偏好决定历史身份。分页游标由全部相关文件名的 SHA-256 和偏移生成；目录添加、删除、改名导致 `SNAPSHOT_HISTORY_CHANGED`，用户从第一页重新扫描。单页文件在阅读时内容被外部修改会在实际 SHA 校验中标为冲突；不能将文件名哈希当作当前正文证明。
4. 不搬移或删除原快照。**现有 SAF 单目录最多 2000 条成员的边界仍存在**，因此这里并不宣称无限扩展，目录接近容量上限时拒绝新增，下一阶段才考虑数据分卷/冷历史；不使用破坏性自动归档。
5. 某页存在损坏/非法命名时相应状态标为 `conflict`/`invalid_name`；无法校验的记录不可导入或恢复为有效候选。

## 3. 损坏快照安全恢复两阶段

原生 `inspectExternalSnapshotRecovery`、`preserveDamagedExternalSnapshot`、`reconstructExternalSnapshotCopy`，仅由现有 Documents worker 提供；两次写操作都需要用户明确确认。

**第一阶段——保全坏字节。** 必须是明确 UUID、文件名完整 SHA 且回读实际字节 SHA **不等于**文件名预期 SHA 的快照。用户在页面选择「隔离处理」后再次核对实际 observed SHA，再明确确认。原始字节（包括零字节损坏文件）仅新建到：

`Notes/ExternalRecovery/<UUID>/<expected SHA>/a-<new UUID>/damaged-<observed SHA>.bin`

同一 attempt 内实际文件先写并回读；最后才 create-only 写入规范 `damaged-<observed SHA>.json` 证明。任何 proof 写入中断/损坏，原尝试保留，下一次明确点击新建独立 attempt，**从不截断坏成员**。已完整回读的同版本保全再次执行视为只读幂等。

**第二阶段——有限恢复副本。** 只有第一阶段完整验证后，且映射到真实原 stable Markdown 的当前可读字节 SHA 仍**等于**坏快照文件名要求的完整 expected SHA，才能创建独立 `reconstructed-<expected SHA>.md` 与 `reconstructed-<expected SHA>.json`。这个 SHA 仅证明特定原稳定文件的一次实际读取与新副本回读匹配，**不能从损坏字节或仅有哈希推算已丢失的正文**。若原稳定文件已经变化、缺失或授权撤销：可保存损坏证据，但绝不“恢复”虚构内容。重试仍在新 attempt 下进行；原 stable、原损坏 snapshot、所有旧证据都保留。

- 从原快照/稳定文件创建隔离成员时，传入 `forbiddenIds` 阻止异常 Provider 将新建 document ID 复用为源文件或前一个已写成员的 ID。即使创建失败，原证据不由 App 删除。
- 原 `ContentRepository` 不修改、不建立新 NOTE、搜索索引不切换；所有 receipt 明确 `authorityActivated=false`、`providerCasGuaranteed=false`、`originalsModified=false`、`isolatedOnly=true`。多文件 proof-last **不是**跨进程 CAS、完整工作区恢复、可信签名或 D2 切源证明。
- 每个 expected SHA 的独立尝试目录最多64份；过限 fail closed，无定时自动清理。恢复页面只盘点这些尝试的 SHA/完整状态，不将其中任意证据自动纳入原 Notes 主文件。

## 4. 实际代码和测试

- `native/android/content/ExternalSnapshotHistoryPolicy.kt` 新纯 Kotlin 的分页/游标/隔离目录/规范证明契约。
- `native/android/content/DocumentsWorkspace.kt` 移除 16 份硬限制，新增实际 SAF 分页回读与隔离恢复/防 document ID 重用/证明最后发布。
- `native/android/content/DocumentsWorkspaceBridge.kt` 接线到既有 worker；`lib/src/content/documents_workspace_client.dart` 新增分页/核对/隔离保全/有限重建方法；`lib/src/content/external_note_review_page.dart` 加入历史“下一页”、损坏快照的明确隔离与重建动作，以及不可能恢复时的解释。
- `native/android/test/OpenFileRevisionPolicyTest.kt` 新增超过 16 份历史、游标失效、零字节损坏与规范证明测试源码。
- `native/android/test/WorkspaceGroupIoTest.kt` 新增 **22 个快照不断链**、零字节隔离+重建、证明写中断与全量保留原件的 Room/模拟 Provider 故障测试源码。
- `test/external_note_review_page_test.dart` 新增 21 历史分页/陈旧游标、明确隔离+确认、不可重建时禁用恢复的 Widget 测试源码。每个文件仍走既有 sync_content_sources.py 的原映射，不增加重复 Kotlin 测试目录。

## 5. 验证真实性

- **实际运行**：`ExternalSnapshotHistoryPolicy.kt` 从 GitHub 取回原文在本地 `git hash-object` = `6ddec696b466a0fe657378cc027b3283543b9603`，与远端 blob 完全一致。在 JDK21 + `kotlinc-jvm 1.9.0` 以仅模拟 `ContentContract` / `OpenStableFileRecoveryPolicy.snapshotPrefix` 的最小桩编译**原始策略源码**，执行分页、破坏游标、零字节证据、规范路径及固定种子1..600个历史版本的多页无损扫描，**4511/4511 检查通过**。此执行不包含 Android/SAF/Flutter。
- **仅已提交测试源码、NOT_RUN：** 完整 Android Gradle/KAPT/JUnit/Robolectric + 实际模拟 Provider、Flutter analyze/test、Python/guard全套、APK编译与同签名核验、Actions运行工件、真实设备 SAF（含云目录、撤权、文件移动/重名/进程终止）及覆盖升级。过去 PR #113、#118 的旧测试结果不能计入此 HEAD。
- GitHub源码/桥接完整性要按**最后提交 SHA**重新核查；Actions受账户额度限制的情况也必须查询当前新提交的 run，绝不宣称已交付 APK。

## 6. 风险、限制与下一步

- 这次实现的是安全的**隔离恢复/保全**，不是把损坏的旧快照原位修复。用户在文件管理器中可以找到 `Notes/ExternalRecovery` 下的独立文件；软件只用它作人工可观察证据。即使恢复副本的 SHA 与预期完全一致，也不能当作已导入 Room 或证明全工作区可恢复。
- 对“文件名本身损坏、文件已丢失且隔离证据不可定位、文件尺寸超过上限、目录超过2000项、同一证据超过64个失败 attempt”继续明确拒绝。下一阶段可以另设计跨目录发现、分页分卷和安全重新认领，但不允许本轮靠猜测恢复身份。
- 真实 Provider 可能为云端/虚拟文档，不保证原子写入、fsync、CAS 或多文件事务；所有新文件均原样保留/逐成员回读，遇到不可信引用直接失败。
- 下一步在 Flutter3.35.7 / Dart3.9.2 / JDK17 / Android SDK 测试环境检出本 Draft **准确 head SHA**，运行上述定向和全量回归，完成 APK 同签名、真机不同 DocumentsProvider/权限撤销/中断/覆盖升级。通过后按 PR #114→#115→#116→#117→#118→本PR 依赖顺序审阅合入 B10；旧数据权威切换 D2 仍 BLOCKED。

## 7. 开发审查补充：私有映射损坏与 Provider 文档 ID

- 在新隔离文件 create-only 前，原写入器现在可接收 forbiddenIds；写入前拒绝将新文件别名映射到原 stable、损坏源或同次 attempt 已写成员的 document ID。对于物理创建阶段本身可能产生的外部 Provider 副作用仍无法提供跨进程 CAS 保证。
- **保全坏字节**不依赖可解析的私有 `note:<UUID>` export mapping：只要原 SHA 命名快照文件由 SAF 实际回读并确认已损坏，即可明确确认隔离；原 stable sibling 的现有文件 ID 通过确定性名称识别并列入禁止重用集合。映射损坏、原 stable 失效时，`inspectExternalSnapshotRecovery` 会将“能否重建”标为 false，而不是阻挡用户先保全损坏字节。
- **重建完整副本**仍然严格要求可验证的原 export mapping 和实际 stable 文件，且现存字节 SHA 与预期一致；若私有映射损坏则 fail closed。本轮没有用快照名称或 SHA 猜测缺失的业务身份。
- 已补充 `WorkspaceGroupIoTest.quarantiningDamagedRawBytesWorksEvenWhenPrivateExportMappingIsCorrupt` 原生 Room/SAF 故障回归**源码**，并更新恢复尝试多余成员时拒绝将其验证为完整证明的规则。
- 上述 Android/Flutter 源码测试仍 NOT_RUN；纯 Kotlin exact-blob 隔离验证仍只涵盖 `ExternalSnapshotHistoryPolicy.kt` 的 4511/4511 断言，不应扩展解释为 Android/Provider 编译通过。
