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
