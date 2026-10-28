# 19 · S02 Articles / Excerpts 开放文件 — 开发交接

日期：2026-10-27（UTC+08:00）
本轮任务：Batch B / S02 B1 独立编解码器、B05/B10 来源锚点与快照预检，不进行 SAF 迁移切换。

## 1. 基线与 ownership

- 执行时 GitHub main SHA：ad958d2057d249be4ba738ac8f72ac4609b65bfb，已读取 AGENTS.md。
- S00 Draft PR #92 HEAD：11847d45a1a4201cd6adee4d9385c1fbf640ba25；S01 Draft PR #93 HEAD：424de40f8c669c5c9e4f885c0d1b7c85f6b6e346，base=S00。两者尚未合入 main。
- Batch B 契约 Draft PR #95 HEAD：a46894a83b364cd4255e5d08376c0ce1833efa88。已读取 docs/batch_b/ 指定全部契约；Demo PR #94 是 UI 规格，不是 Android 验收。
- B05 源文件：ContentContract.kt、ContentEntities.kt、ContentDao.kt、ContentRepository.kt。原 ContentKind 只有 WEB、RSS、NOTE、AI_SUMMARY、FILE_REF、MEDIA_REF，没有 ARTICLE。
- B10 源文件：lib/src/excerpts/excerpt_anchor.dart；owner=b10_excerpt，sourceKey 使用 b10:excerpt:v1: 的 base64url(JSON)，sourceRevision=原文 bodyHash，关系 excerpt_of，UTF-16 原文选区和 quote/before/after。B10 v1 没有持久化原文业务 revision，不得推断。
- 已读取历史交接 01_b05_inbox_search.md 和 08_b10_packs.md。当前 main 已包含 B05、B10 实现；没有发现重叠的 S02 分支/PR。
- 本分支：feature/batch-b-s02-articles-excerpts-20261027，base=上述 main；没有更改共享源码或其他线程的分支。

## 2. 本轮有效提交与接口

1. abf444b1f7f01794c67b550dc627d42b00e72fd5
   - native/android/content/S02OpenContentCodec.kt
   - S02 开放 JSON 格式 omniflow.s02.content v1，保留原 UUID/revision/kind、正文及 coverage/bodyState/全文 SHA-256、来源 owner+sourceKey+revision、标签、阅读收藏待整理归档墓碑、创建更新时间、关联出边与附件 manifest。
   - Article 文件类型只映射 WEB/RSS/AI_SUMMARY；Excerpt 映射原 NOTE + b10_excerpt，不新增 Room ARTICLE kind。建议逻辑候选路径 Articles/{itemId}.json 与 Excerpts/{itemId}.json；这些不是实际 SAF 文档。
   - B10 v1 base64url 来源引用严格解码；保留 UTF-16 start/end、quote、前后上下文与 quoteSha256。原文版本号 nullable；状态 VALID / STALE / ORPHAN / PERMISSION_LOST；不进行模糊重新定位。
   - 拒绝未知 schema 或字段、正文/quote hash 不一致、重复来源、非法附件路径、未知 kind、部分已知 query token/签名 URI；敏感来源元组拒绝而不是悄悄修改原始身份。
   - 提供只可重建的全文索引 projection 和需要用户确认的精确文本选区提取。没有连接真实 B05 file FTS 或 AI 对话。
2. 8f7bf7687a8b8fd8e71968b804471cf38c0dba6a
   - native/android/content/S02SnapshotAudit.kt
   - 对输入的分页和冻结水位证据执行源数量、重复 ID、source owner/key 冲突、关系端点、关系环、coverage、摘录失效与 candidate JSON SHA-256 审计；部分失败明确返回 partial。
   - 调用方提供 transactionallyFrozen=true 并不是已证明数据库一致快照。真实单事务源快照、水位和完整性必须由 B05 owner 在 B2 提供。
   - 内存候选文件的 hash/path 不是 SAF staging/回读/已激活的文件凭据。
3. 45f7516649bdeb9a7f4e0932c0904ef765ab7efd
   - native/android/test/S02OpenContentCodecTest.kt
   - 8 组 JUnit 测试源码：WEB FULL / RSS EXCERPT / WEB LINK_ONLY / AI_SUMMARY，B10 中文和 Emoji UTF-16 round-trip，失效/删除/撤权/同文异位，源版本绑定，显式 AI 选区，URL token/来源去重，非法 schema/hash/附件，分页重复与关系环。
   - 测试源码尚未执行。当前 scripts/sync_content_sources.py 的 TEST_FILES 白名单并不包含新增测试文件；由 B10 共享构建脚本 owner 在集成阶段注册之后，Android Host 的 JUnit 才会包含它。未经注册或运行不能标记 PASS。

## 3. 真正执行的核对与未运行项

已执行：
- GitHub 读取 main、AGENTS、全部打开的 PR、Batch B 契约和 B05/B10 真实源码。
- 远端回读三个文件，各 488 / 158 / 245 行；9 项代码结构静态检查均符合预期（原 kind 不重定义、无 Room writer、format、B10 来源、hash、UTF-16、AI scope、snapshot partial、测试数量）；只是源文本检查。
- GitHub compare main...feature/batch-b-s02-articles-excerpts-20261027：ahead=3、behind=0，仅三个 S02 新文件。

NOT RUN：Kotlin/JUnit 编译执行、Flutter analyze/test、Android Host 源文件同步、Gradle/Room、B05 全库真实一致快照、SAF 文件 staging 和回读、设备授权/撤权、APK、真机。用户已决定 S00–S09 与 B10 代码完成后集中验收。

## 4. G0–G5 与真实数据量

| 门禁 | 状态 | 证据/阻塞 |
| --- | --- | --- |
| G0 源事实和 ownership | SOURCE_AUDITED | B05 实体/源 tuple、B10 sourceKey、存储权威已核对 |
| G1 独立 codec | SOURCE_ONLY | codec、审计和测试源码已提交；尚未执行 JUnit |
| G2 SAF staging | BLOCKED | S00 Provider 写入接口未冻结，未写用户文件 |
| G3 file authority | BLOCKED | 缺真实稳定快照、持久回读、旧 writer 禁写和索引 cutover |
| G4 统一内容 UI | NOT_RUN | B10 未接线，无新文件视图 |
| G5 集中运行验收 | NOT_RUN | 等所有模块开发完成后执行 |

当前 sourceCount/eligibleCount 为未知（没有执行真实源枚举）；verifiedCount=0、activatedCount=0（未操作），真正迁移业务记录数为 0。旧 Room/SQLite 数据、用户文件和 SAF 授权均未修改；没有 file_primary。

## 5. 风险与下轮第一步

- S00 的物理文件权威、稳定外部可编辑 Markdown/历史分工、Provider CAS、冲突双方保留和崩溃恢复仍未冻结；本模块没有新建独立 SAF writer。
- 附件 manifest 只是带路径、长度和 SHA-256 的候选，不代表原 HTML/PDF/音频已经复制；网页 DOM、PDF 高亮、媒体时间点包不在本轮。
- URL 筛查覆盖已知 token/signed-query 模式，不保证所有秘密都能识别；B2 仍需完整用户审阅与导出范围授权，拒绝携带密钥/凭据的快照。
- 原文删除后 B05 可能保留 NOTE/source_link 但移除 excerpt_of 关系，迁移必须标记失效，不自动重建已删除关系；关联 S01/AI 的闭包在 B10 串行解决。
- B05 唯一 owner 下一步应交付一个可证明同一事务的全量快照/水位和分页接口，完整提供 UUID、revision、source_link、tag、入出关系、墓碑、附件，并报告不完整来源。普通 list/get 不足以证明一致性。
- S00 P0 结案后再做 S02 staging→hash 回读→来源/关系闭包→file authority→旧 writer freeze→FTS 重建；冲突保留双方，不删除旧库。
- B10 唯一集成 owner 注册本轮 JUnit 文件到 Host，并串行接 Browser/RSS/ShareSheet、来源跳转、标签与阅读筛选、用户精确选择后送 AI、引用失效。
- 集中验收运行 Kotlin/JUnit、Flutter、Gradle/Room、旧库升级、SAF Provider 撤权/崩溃恢复、同签名 APK 和设备用例，记录真实结果。

Draft PR 链接与最终交接 SHA 以本轮最终 GitHub PR 和回复为准；本文不自引用本身所在 commit。


---

## 7. B1 第二轮补全与版本兼容（2026-10-28，PR #97 续接）

### 本轮源事实重新核对

- main 仍是 ad958d2057d249be4ba738ac8f72ac4609b65bfb；AGENTS.md 不允许把没有 Actions/设备证据的 APK 当作交付。
- 原 S02 PR #97，base=main，继续同一 feature/batch-b-s02-articles-excerpts-20261027 分支，不 rebase S00/S01、不修改共享文件。
- 最新打开的 S00 #92、S01 #93 仍是依赖 Draft，S01 新增单事务的 B05 NOTE 快照与入向/出向关系审计。S02 只增加领域数据 codec/审计，不复制它的 Room 快照查询。
- 已复核 docs/batch_b/ 全部七个文件的 STORAGE_CONTRACT、MODULE_OWNERSHIP、task_manifest、迁移/界面验收契约；S00 仍未冻结通用 SAF writer / Provider 外部编辑 CAS 权威协议。

### B1 新增与修复代码（全部 S02 owner 文件）

| 文件 | 实际修改 | 数据保证 |
| --- | --- | --- |
| native/android/content/S02StrictJson.kt（新增） | 严格嵌套 JSON 文法、重复 key（含 Unicode 转义别名）、非标准数值/逗号、深度约束、UTF-8 严格解码 | 拒绝先被 org.json 覆盖的原始来源 ID/关系和损坏字节 |
| native/android/content/S02CompleteRecordCodec.kt（新增） | v2 envelope，复用原 S02 v1 codec；增加 B05 tagId/display/normalized/position、入向关系、全业务来源 SHA-256、纯领域读回模型 | v1 可读但缺失 tagId/入向关系，必须标成 LEGACY_INCOMPLETE，不可通过 v2 staging 门禁 |
| native/android/content/S02CompleteSnapshotAudit.kt（新增） | 复用已有 S02SnapshotAudit，核对 v2 哈希、两向关系闭包、跨记录 tagId/normalized 身份冲突、附件同逻辑路径不同内容冲突 | 发现 partial 时不得伪报全量完成或向 S00 产生合格候选 |
| native/android/content/S02StorageHandoff.kt（新增） | 领域 staging request/verified readback 校验，无 SAF/Room writer；必须有 non-partial v2 审计，候选文件 hash+bytes+sourceFingerprint 完全一致 | 不能仅由调用方声称 transactionallyFrozen 就绕过审计；任何文件回读冲突/撤权/错 ID/错版本拒绝 |
| native/android/content/S02OpenContentCodec.kt（修改） | v1 schema 保持可读；严格 JSON、B10 sourceKey JSON 重复字段检测、百分号编码 token query 扫描、编码大小上限和 UTF-16 类型范围修复 | 保留所有 v1 已经存在的原始业务字段；拒绝可疑 URL 而不是改写 owner/sourceKey |
| native/android/content/S02SnapshotAudit.kt（修改） | candidate 增加 nullable fullSourceFingerprint；环检测改为显式栈，避免长关系链递归栈溢出 | v1 候选没有完整 sourceFingerprint，v2 才有；所有真实文件仍未 staging |
| native/android/test/S02CompleteRecordCodecTest.kt（新增） | 11 个测试源码：v1/v2 往返、tagId/顺序、同 revision 入向关系哈希变化、重复 JSON 键、恶意 query、SAF 撤权与 readback、两向闭包和跨记录冲突 | Kotlin/JUnit 尚未运行；Host TEST_FILES 需 B10 owner 串行注册 |
| native/android/test/S02OpenContentCodecTest.kt（既有） | 沿用原 8 个测试源码 | 仍未运行，不将旧静态源码检查当 PASS |

新 v2 格式：根 format=omniflow.s02.content、schemaVersion=2、record=原 v1 JSON 对象、tagBindings=[tagId/displayName/normalizedName/position]、incomingRelations=[fromItemId/relationType]、sourceFingerprint=64 hex。v2 不是第二套内容模型：record 仍使用 S02OpenContentCodec 的原 B05 kind、UUID、来源、正文状态/覆盖、标签显示、阅读收藏、出向关系和附件 manifest。v1 schemaVersion=1 通过 decodeAny 读取为 LegacyV1，decodeComplete 一律拒绝 S02_V1_INCOMPLETE_SOURCE；未来未知版本不降级静默读取。

sourceFingerprint 由原业务记录所有字段、来源 owner/key/revision、所有出边、附件 manifest、带原 tagId/position 的标签以及入边共同组成。没有移动端 local_id/SAF documentId 或人工生成的替代 UUID。无序来源/边进行稳定排序再计算 hash；标签保持真实 position。**它是冲突检测指纹，不是防篡改数字签名，不能替代 Room 冻结水位。**

### S00 / B05 / B10 B2 接口契约需求（请求/回执字段）

S02StorageHandoff.stageRequest(value, snapshot, audit) 输出 S02StorageStageRequest：

- module=b05（2026-10-28 按 S00 最新 module allowlist 修正；早期 s02 为兼容性错误）、nativeId=原 UUID、kind=原 ContentKind、sourceRevision=原 B05 revision、sourceHash=完整 v2 sourceFingerprint、sourceBodyHash=全文 SHA-256。
- sourceSnapshotId、sourceSnapshotWatermark：B05 **同一事务**全量记录的身份/水位证据，不能用 UI list/get、时间戳或只传一个 Boolean 冒充。必须由 B05 owner 报告完整 sourceCount、包括 tombstone 的 eligibility 和入出关系/附件。S01 的现有 NOTE snapshot 设计可复用，但不复制其数据库读写实现。
- destinationLogicalPath=Articles/{原UUID}.json 或 Excerpts/{原UUID}.json，fileFormat=omniflow.s02.content，fileFormatVersion=2；payloadUtf8、expectedByteLength、expectedFileSha256；requirePersistedGrant=true。
- audit 必须 non-partial、候选文件数与 sourceCount 对齐、相应路径/file SHA/fullSourceFingerprint/字节数完全相符。仅生成请求，不等于已经完成 SAF staging。

S00 未来接口需要提供：持久 tree grant 状态及 workspaceId/generation、Provider capability、无覆盖候选 stageImmutable、实际独立重新打开的 readVerified、冲突双方保留的 commitHead/reconcile、失效/撤权事件、已提交内容可重建的 manifest/source receipts。**目前是字段需求，不宣称仓库已有这些泛型方法或 S00 已答应 API 形状。**

S02StorageReadback 期望 S00 提供：module、nativeId、sourceRevision、sourceHash、sourceSnapshotId/watermark、destinationLogicalPath、fileFormatVersion、reportedFileSha256/byteLength、authorityState、checkedAt、persistedGrantValid、readBackBytes、lastErrorCode。S02StorageHandoff.verifiedReadback 使用严格 UTF-8/v2 decode、文件字节 SHA-256、全文 sourceFingerprint 与所有身份字段校验；它只接受 state=verified，**不会**把 verified 推进 file_primary、不会冻结 Room writer。

S02 领域拒绝码（待 B10/S00 映射真实 Provider/桥接错误）：

| 类别 | 领域错误码 | 后续动作 |
| --- | --- | --- |
| 文件与编码 | S02_INVALID_JSON_SYNTAX、S02_DUPLICATE_JSON_KEY、S02_INVALID_UTF8、S02_FILE_TOO_LARGE、S02_UNSUPPORTED_SCHEMA | 拒绝文件/保留原始字节，不覆盖 |
| 业务语义 | S02_BODY_HASH_MISMATCH、S02_SOURCE_FINGERPRINT_MISMATCH、S02_TAG_BINDING_ORDER、S02_ANCHOR_SOURCE_MISMATCH、S02_V1_INCOMPLETE_SOURCE | 隔离候选，人工查错或补齐旧源 |
| 快照审计 | S02_SNAPSHOT_NOT_PROVEN、S02_AUDIT_NOT_VERIFIED、S02_SOURCE_CHANGED | 重新获取同一事务快照，不能直接重试旧候选 |
| Provider/回读 | S02_PERMISSION_LOST、S02_STORAGE_CONFLICT、S02_READBACK_MISSING、S02_READBACK_HASH_MISMATCH、S02_READBACK_IDENTITY_MISMATCH、S02_READBACK_NOT_VERIFIED、S02_STORAGE_ERROR | 保留旧库及用户草稿，恢复授权/处理冲突后重审 |
| 敏感字段 | S02_SENSITIVE_URL、S02_SENSITIVE_SOURCE_KEY | 用户选择安全范围后重新构造可移植副本，不偷改原 source tuple |

这些代码不包含用于权威激活的新状态机；S00 的 receipt/status 为唯一存储权威。任何 verified 读回仍不能视为 file_primary。B10 唯一 owner 连接 Browser/RSS/ShareSheet、统一 FTS rebuild、用户选定文本发 AI、来源撤权及摘录 orphan/stale 的实际 UI。

### 执行证据与明确未执行

- 实际执行：GitHub 最新 main/AGENTS/open PR/S01 新事务快照/Batch B 契约回读；远端逐个取回全部 8 个 S02 Kotlin 文件（6 production + 2 JUnit test），检查存在性及字符串/括号词法结构，8/8 检查结果 balanced；19 个 @Test 源码方法在仓库中可见。这是**静态检查**，不是 Kotlin parser/编译，更不是 JUnit 通过。
- NOT RUN：Kotlin/JUnit、Android Host Test 注册与运行、Flutter/Dart、Gradle/Room、真实 Room 一致性快照、任何 SAF read/write/provider 回读、外部编辑冲突、APK、Android 真机。用户决定所有模块开发后统一执行。
- 不碰 scripts/sync_content_sources.py、Room/Dao/Repository、DocumentsWorkspace、MainActivity、RouterEntryActivity 等共享写锁文件。需 B10 主工作树注册两个 S02 JUnit 文件到 TEST_FILES；否则 Gradle 不会实际发现这些测试。
- G0 SOURCE_AUDITED；G1 SOURCE_ONLY（v1+v2 codec/审计/端口 DTO + 测试源码）; G2 BLOCKED；G3 BLOCKED；G4 NOT_RUN；G5 NOT_RUN。sourceCount 及合格实际源数**未知**；实物 staging=0、verified file=0、activated=0，原 Room 仍为 legacy_authority。
- 剩余风险：任何历史已经删除的 B10 摘录在 B05 清除 source_link 后，可能无法从当前数据库识别原 NOTE subtype；不能猜测补造。原 HTML/PDF DOM 高亮、媒体时间点资料包、签名 URL 备份不在范围；附件 manifest 不代表附件字节已复制。sourceKey/网页正文可能包含其它未识别秘密，URL token 检测不是完备隐私脱敏，B2 必须有明确用户审阅/拒绝策略。
- **下一轮第一步**：由 B05/S01/B10 owner 统一设计含所有 WEB/RSS/AI_SUMMARY 和 b10_excerpt NOTE 的 transactionally frozen、完整双向关系的单次数据库快照及稳定 full-source 水位/端点审计接口；S02 后续只接收该接口的已核实结果，再等待 S00 generic immutable stage/readVerified/commit protocol，串行集成。继续保持 PR #97 Draft；绝不以域 DTO/测试源码代替迁移权威证据。

### 第二轮最终补充：源 schema 与物理路径约束

- S02SnapshotEvidence 增加 sourceSchemaVersion=3（当前 B05 Room 真实版本；默认仅用于旧调用方兼容）。未知 B05 schema 返回 UNSUPPORTED_B05_SCHEMA/partial；S02StorageHandoff 拒绝该请求为 S02_SNAPSHOT_NOT_PROVEN。该约束不是 schema 4 的自动迁移器，未来 B05 schema 变化需要重新审计。
- 附件候选路径在单文档及跨文档审计时均做 ASCII 路径大小写折叠冲突检查；不同文件仅大小写不同也不允许静默覆盖/合并，因为 Provider 可能不区分大小写。
- S02CompleteRecordCodecTest 增补 sourceSchemaVersion=4 和大小写附件路径冲突断言。11 个新测试方法不变，只增加边界断言。
- S02 完整来源范围并不包括所有旧数据库 NOTE。无 B10 source_link 的已删除 NOTE 不能安全分类；S01 旧 NOTE 快照与 B10 需要提供有证据的 source ownership 才能判断。


---

## 8. B1 第三轮：只读 B05 事务快照实现（2026-10-28）

### 基线与文件归属

- 执行时 main 仍为 ad958d2057d249be4ba738ac8f72ac4609b65bfb；S02 原 Draft PR #97 在 feature/batch-b-s02-articles-excerpts-20261027 接续，不覆盖 main 或其他对话分支。
- 当轮 S00 PR #92 HEAD 256a61feb27a12c46034a3d8dad30d9c5b767574；S01 PR #93 HEAD c5dafc719799d3a18d1adf5a091cf5a84fac5658。已核对 S01 的 S01LegacyNoteRoomSnapshot.kt：它只捕获 NOTE，与 S02 WEB/RSS/AI_SUMMARY 和带 b10_excerpt 来源的 NOTE 不重复；复用其 B05 单事务、上限和图谱审计原则，不复制 SQLite/Room 实体或 writer。
- Storage Contract v0 PRE-FREEZE，S00 泛型 Provider API、stable externally editable Markdown head/跨进程 CAS 尚未冻结。只改 native/android/content/S02*、native/android/test/S02* 与本 handoff。没有修改 S01/B05/S00 的任何受保护文件和 scripts/sync_content_sources.py。

### 新增的有效生产代码

**native/android/content/S02LegacyRoomSnapshot.kt**

- 公共入口：S02LegacyRoomSnapshot(ContentDatabase).capture(capturedAt, pageSize)；**显式调用才开始**，不在 Application/Router/Home 首帧初始化。
- 通过现有 ContentDatabase.runInTransaction(Callable) 和 B05 原 SQLite 查询，在同一 Room v3 事务内，按原 item_id 读取所有 WEB、RSS、AI_SUMMARY，及带 owner=b10_excerpt source_link 的 NOTE；包含已归档和已墓碑的原 WEB/RSS/AI_SUMMARY 行。没有新增 ARTICLE kind。
- 同事务读取 content_tag + tag 原 tagId/display/normalized/position，source_link 原 owner/key/revision/时间/originalUrl，双方关联方向 content_relation，原 item UUID/revision/bodyHash/正文覆盖/创建更新/已读收藏待整理等。
- 同事务回查被 B10 锚点引用的原文（即使原文不属于 S02 域），区分 VALID/STALE/ORPHAN；被删除的原文只保留原 B05 现存墓碑事实，不重建 B05 已清理的关系。
- 输出 S02CompleteRecordCodec 的 v2 记录、S02CompleteSnapshotPage 分页与 S02SnapshotEvidence，以及 S02CompleteSnapshotAudit 检查后的 S02AuditReport。sourceWatermark 是所有本次事务内记录 full-source fingerprint 和被引用源状态的**稳定摘要**；不是持久 SQLite 事务锁，也不是 S00 readback receipt。B2 staging 前必须重新捕获/比对完整来源并冻结旧 writer。
- 限额：最多 2000 条选中源、64MiB 聚合正文、64k tag 行、20k source 行、40k incident relations、2000 锚点回查；上限即失败，不静默截断。仅支持真实 Room schema 3、ContentContract 原六个 kind；未知 kind/损坏 bodyHash/非法 source fields 拒绝整次捕获，不因跳过问题行而宣称 complete。
- **不可恢复的历史**：B05 delete() 对 NOTE 会清理 b10_excerpt source_link 与关系，已删 NOTE 无法可靠分辨是否曾是摘录。当前对存在未可识别已删 NOTE 的快照追加 DELETED_NOTE_SUBTYPE_UNRECOVERABLE，报告 partial，并保持旧库不动。该策略保守，B10 有证据的历史备份/事件日志可能将来缩小不确定集合；绝不能凭标题/正文猜测。
- 外部 NOTE/FILE_REF/MEDIA_REF 端点不复制正文为 S02 记录，只保存原关联 UUID，保证需要 S01/B10/其他模块参与最终关系闭包；无法证明端点存在/未删除时报告 partial。
- S02LegacyRoomSnapshot.Capture.readyForS00Integration 仅指内存域审计无 partial，**不是** SAF 通过、数据迁移完成或 file_primary。

**native/android/content/S02CompleteRecordCodec.kt**

- 修复 pre-freeze v2 的完整来源 SHA-256 定义：从依赖 org.json 对象字段顺序，改为仿照 S01 的显式 null 标记、8 字节大端长度和 UTF-8 字段序列；包含原 UUID、revision、kind、标题、正文及状态、URL、来源、原 tagId/order、双向关系、附件元数据与 UTF-16 摘录锚点。无序集合先按稳定业务身份排序，标签按原 position 保留。
- 这是 **B1 预冻结** v2 fingerprint 算法调整，旧 S02 v1 依然可读；此前 S02 v2 尚无实际 SAF 主存储记录，但预冻结 v2 样本可能因 hash 算法更新无法被本轮 decodeComplete 验证，需要用原 B05 事务源重新 seal，不能静默篡改指纹。若将来需要正式支持以前生成的 v2 预览文件，必须显式指定兼容迁移或单独版本，不得将错误哈希当成功。

### 新增/增强的测试源码

- **native/android/test/S02LegacyRoomSnapshotTest.kt：9 个未执行的 Robolectric/JUnit 方法。**真实 B05 Room v3 文件数据库测试方案：WEB/RSS/AI 摘要/B10 摘录与双向关系、tagId 保真、分页及不改旧数据、同 revision 入向关系变化水位、来源原文变更 stale、原文删除后 orphan、已删摘录失去身份必须 partial、敏感 URL 拒绝、空库/错误分页、坏 bodyHash/未知 kind、source_link revision 改变时水位变化。
- **native/android/test/S02CompleteRecordCodecTest.kt：补 1 个 @Test**，验证 JSON envelope 字段顺序变化不改变 v2 业务来源指纹，来源修订、已读状态变化确实改变指纹。
- 本轮后 S02 测试源码合计 8（原 v1）+12（完整 v2）+9（Room 快照）=**29 个 @Test 方法；均 NOT RUN**。
- 本轮实际执行的**隔离 Python SQLite 只读 SQL 夹具 smoke**：在临时 :memory: schema 中检查 S02 筛选语句、item/tag/source/two-way-edge 五组查询，5/5 查询及结果断言完成，输出 S02_ISOLATED_SQLITE_QUERY_SMOKE_PASS。仅核对 SQL 构造与样例行，不等于 Android Room、Robolectric 或旧用户数据库验证。
- Kotlin/Android 源码回读和静态括号/作用域/所有权检查需与最终 PR HEAD 一起复核。**NOT RUN**：新 Kotlin/JUnit/Robolectric、Flutter analyze/test、Gradle/Room 生成 Host、真实 legacy 内容源数量审计、SAF Provider、APK、真机、权限撤销/重授/崩溃恢复；按用户要求待 S00–S09 + B10 完成后统一执行。
- B10 共享构建 owner 必须在 scripts/sync_content_sources.py 的 TEST_FILES 同时注册 S02OpenContentCodecTest.kt、S02CompleteRecordCodecTest.kt、S02LegacyRoomSnapshotTest.kt；本轮未抢改共享脚本。

### S00 B2 所需调用形态与剩余风险

1. B05 当前源快照入口已在 S02 独立文件准备，集成方显式创建 ContentDatabase 并执行 capture，得到 sourceSnapshotId/sourceWatermark/完整 v2 页面/audit。此接口不会自动执行；真实记录数未知。B10 应避免让 Router/Home 首帧触发。
2. S02StorageHandoff.stageRequest 仅在 snapshot.schema=3、审计无 partial、候选 file SHA/sourceFingerprint/字节数吻合时出请求；S00 仍需授权 tree/workspaceID、不可变候选 staging、实际再次打开与 readVerified、跨 Provider/外部编辑冲突保护、commitHead/回执、拒绝不安全覆盖。
3. 迁移安全门槛：重抓旧 Room 完整来源指纹；恢复/撤权/外部编辑双向图；确保所有关联源端点/S01 Notes/AI/RSS/Browser 迁移闭包；实体级 file-primary 后停止旧写入、重建 FTS 与 UI 投影；不删除旧 Room。S00 P0 未冻结时不做 G2/G3。
4. 当前没有执行真实 Room 快照，没有生成实际业务数字，没有写 SAF 文件或启动 authority。G0 源事实 SOURCE_AUDITED，G1 新 codec 与按需读取 adapter SOURCE_ONLY，G2 BLOCKED，G3 BLOCKED，G4 NOT_RUN，G5 NOT_RUN。
5. 目前还不能无损重建旧版本的删除前 source_link/tag/关系历史；文件保存 HTML DOM、PDF 原件高亮、媒体时间点包与具体附件字节仍不属于 S02 B1。隐私 URL 检测仅为保守策略，需用户主动确认真实导出范围。
6. **下一轮第一步**：B10 接线 owner 串行登记三个 S02 JUnit 源文件；等 S00 稳定可编辑规范/Provider CAS 正式冻结后，将本轮只读 snapshot+complete audit 接到唯一 writer 的 immutable stage/readback，并验证源快照重抓与旧 writer 冻结条件；保留 Draft PR #97 直至集中验收。 


---

## 9. 第四轮 B1：接入 S00 真实 Observed-head v1 接口的独立适配（2026-10-28）

### 当前仓库事实和与上轮的区别

- 当前 main：ad958d2057d249be4ba738ac8f72ac4609b65bfb；S02 仍在原 feature/batch-b-s02-articles-excerpts-20261027 和 Draft PR #97，不覆盖 main 或其他分支。
- S00 #92 最新复核 HEAD：deb48525750c05888b05133fc5cf3c67597b665a。它已经在独立 Draft 分支提供 WorkspaceFilePort、WorkspaceStorageContractV1、WorkspaceFileLedger、DocumentsWorkspaceBridge 的实际源码，允许 b05 模块访问 Articles/ 和 Excerpts/ 目录，但尚未合入 main，也未完成 Provider 真机与旧 Room Authority 验收。不能继续笼统声称 S00 API 完全不存在。
- 重要接线错误已修正：S02StorageHandoff.stageRequest 原 module=s02，但 S00 moduleIds 不接受 s02；现在 module=b05，原 B05 业务 item UUID 和 WEB/RSS/NOTE/AI_SUMMARY kind 不变。S02 表示开放文件领域，不代替 B05 的全局内容身份。
- 本轮只修改 native/android/content/S02*、native/android/test/S02* 和固定交接文件。本轮没有触碰 WorkspaceFileLedger、DocumentsWorkspace、ContentRepository/Dao、MainActivity、Router 或脚本。S00/S01 的公共代码差异仍由 B10 串行合流。

### 本轮新代码

1. S02WorkspacePortWire.kt：纯领域 wire DTO，无 SAF、Room 或 MethodChannel 实际调用。使用 S00 的 dev.omniflow/documents.v1 + omniflow.workspace-port.v1 版本 1。Target 仅含 module/nativeId/logicalPath/sourceRevision/sourceHash/formatVersion 六字段；格式 token omniflow.s02.content.v2。stageCall 的第七参数 content 是 UTF-8 ByteArray，另有 workspaceListSnapshot、workspaceReadVerified、workspaceReconcile 的准确参数形状；拒绝不受支持的模块、路径、kind、版本、文件 SHA、正文数据和原业务身份。
2. observedCommitCall 要求用户明确确认 confirmed=true、expectedParentSha256 合法、S02SourceRecheckGate 已核对的 sourceId/revision/sourceHash/snapshotWatermark 与原始候选一致；调用 workspaceCommitObservedHead 只创建 S00 observed-head 标记，不能认为已冻结 B05 writer。
3. S02WorkspacePortWire.inspectStageReceipt、inspectCommitReceipt、inspectObservedRead 严格校验 S00 原 protocol、module/UUID/源版本/来源 hash、目标路径、完整回读 UTF-8/文件 SHA、generation/head SHA 与关联的稳定文件观测字段。S00 返回 staged 或 observed_bytes 时一律只生成非权威观测对象；sourceRevisionChecked/authorityActivated/providerCasGuaranteed 必须都是 false，不允许生成 G3/file_primary 回执。
4. bridgeFailure 使用 S00 PlatformException.details 的 errorGroup 分类与 protocolVersion，并验证 retryAutomatically=false、preserveOriginalFiles=true；当 details 缺失时分类 unknown 且不自动重试。不复制 S00 内部错误映射表，也不删除用户文件。
5. S02SourceRecheckGate.kt：面向 B10 在任何 stage/readback 后、observed-head 发布前重抓现有 B05 单事务全量快照的纯领域守卫。验证 nonpartial、原 schema=3、页与水位完整、所有记录身份不重复、候选完整文件字节 SHA/sourceFingerprint 以及全局 sourceSnapshotId/sourceSnapshotWatermark 完全一致。即使某个对象 revision 未变，来自其他对象的入向边/sourceKey 一变化也阻止沿用旧快照。返回 sourceMatchedAtCapture=true、oldWriterFrozen=false、authorityActivated=false，不能阻止事务结束后的并发修改。
6. S02StorageHandoff.kt 修正 module=b05。其旧 S02StorageReadback 领域 DTO 假定未来存在 verified 状态及独立 grant/snapshot 收据，**不能直接套用 S00 现有 staged 观测头响应**；对接当前 S00 使用 S02WorkspacePortWire 的 observed-head/readback 检查。

### B1 源码测试增量与最终执行状态

- 新增 S02WorkspacePortWireTest.kt：14 个 @Test 源码方法，覆盖真实 S00 six-key target、MethodChannel 参数/数据类型、原始 B05 UUID 在 Articles/Excerpts 的区别、用户确认/parent SHA、stage 与 observed-head、变更 source/revision/path、篡改 payload、撤权、S00 原生错误详情、拒绝伪造已完成权威。
- 新增 S02SourceRecheckGateTest.kt：7 个 @Test 源码方法，覆盖相同全源重新采集、源入边在 revision 不变时变化、全库水位漂移、partial/未知 schema、分页缺失/重复、来源被替换、候选 hash 被篡改。
- 原有 S02OpenContentCodecTest.kt 8、S02CompleteRecordCodecTest.kt 12、S02LegacyRoomSnapshotTest.kt 9；因此目前 S02 共 **50 个 JUnit @Test 方法，均未执行**。B10 共享构建 owner 需要在 scripts/sync_content_sources.py 的 TEST_FILES 登记上述五个 S02 测试文件，未登记前 Gradle Host 不会发现新增测试。
- 已实际执行 GitHub 依赖/源码/PR/AGENTS 核对、当前 S02 十多个文件远端回读、轻量文本括号/注释/字符串词法边界及 S00 target/receipt/method 字段静态断言、对 main 的 owner-only diff 核查；这些不构成 Kotlin 编译/JUnit 运行或 Android SAF 设备验收。
- NOT RUN：Kotlin/JUnit/Robolectric、Flutter/Dart、Gradle/Room Host、真实用户 B05 数据快照、SAF staging/readback/head 实际调用、撤权/重授、外部编辑并发、APK/真机。按原决定 S00–S09 + B10 合流后集中运行。

### S00 后续分支变更复核（本轮提交前）

S00 在本轮期间继续推进。以 deb48525750c05888b05133fc5cf3c67597b665a 重新读取新 docs/storage/S00_WORKSPACE_PORT_V1.md、WorkspaceStorageContractV1.kt 和 WorkspaceFileLedger.kt：S00 已将 v1 adapter 的接口名/参数/错误封装标记为 **V1 SOURCE-FROZEN（源码契约冻结、设备验证尚未执行）**。此前对齐的六字段 target、b05 可访问 Articles/Excerpts、workspaceStageImmutable/CommitObservedHead/ReadVerified/Reconcile、staged 状态及永久 false 的 authorityActivated/providerCasGuaranteed/sourceRevisionChecked 均未变动，因此本轮 S02 adapter 不必重新复制 S00 文件或改写接口；新增历史版本读取、单独恢复/待处理提示 API 属 S00/S09，不是 S02 的内容领域 writer。

### S00/B10 下一阶段必须保留的安全门禁

S00 最新 WorkspaceFilePort 的读回/commit receipt 中 authorityActivated=false、providerCasGuaranteed=false、sourceRevisionChecked=false 是事实，不是 S02 可覆盖的状态。这是 B1 adapter-ready，不是 B2 actual staging 完成。B10 需要在真正触发 SAF 前调用 S02LegacyRoomSnapshot.capture，获得完备无 partial 的真实事务快照；对等价的源候选在发布观测头前再次调用 capture 与 S02SourceRecheckGate，所有数据更改/缺失或权限失效必须保留候选与旧 Room，展示 conflict/partial，不自动再写。只有 S00 后续满足外部编辑 CAS、唯一文件权威、源 writer freeze、关系闭包/索引重建、可恢复回滚与真机测试后，才能评估 G3。

状态：G0 SOURCE_AUDITED；G1 SOURCE_ONLY（codec + Room snapshot + S00 v1 wire + source recapture guard + 50 个待运行测试）；G2 wire 适配已有源码，但实际 SAF 未执行；G3 BLOCKED；G4 B10 共享 UI 未接线；G5 NOT RUN。真实 legacy sourceCount 未知，SAF staged=0，activated=0，旧 B05 Room 仍是旧内容唯一业务权威。

本模块下一轮第一步：B10 总控在包含最新 S00/S01 的受控集成基线上串行注册五个 JUnit 文件和准确端口调用；在运行真实测试前不得声称 b05 Articles/Excerpts 已被 SAF 验证或成为 file-primary。保持原 Draft PR #97，后续仅修复发现的实际缺口，禁止重建第二套存储或绕过 S00。
