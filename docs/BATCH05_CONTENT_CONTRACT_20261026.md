# Batch05-01a：内容库领域契约与检索编码

日期：2026-10-26。**基础切片，不是可用内容库或完整 B05-01。**
父提交为 Batch03/04 整合候选 `053565fe37e24dfed8bedd607a25f8fb826f6da0`，对应 Draft PR #50。
实施依据：用户确认的 v3.0 技术规格第9章，以及 v0.12 Demo 的内容库列表、详情和笔记保存流程。

## 1. 本次具体交付

| 文件 | 职责 |
|---|---|
| `native/android/content/ContentContract.kt` | 稳定业务 UUID、来源键、标题/正文/URL/标签验证、初始记录、编辑与已读/收藏的版本语义 |
| `native/android/content/CjkTokenCodec.kt` | 中文单字/相邻双字、完整非汉字词的 ASCII 索引编码；生成 MATCH 参数；强制连续片段复核 |
| `native/android/content/schema/content_v1_reference.sql` | 在宿主 SQLite 执行的建模契约夹具；不是运行时数据库或 Room 迁移 |
| `native/android/content/schema/codec_v1_vectors.json` | 由本批 Kotlin 实际输出的11组索引/查询测试向量 |
| `native/android/test/ContentContractChecks.kt` | 90个命名纯逻辑场景与向量输出；独立 Kotlin 入口 |
| `native/android/test/ContentContractTest.kt` | 同组检查的 JUnit wrapper，未运行 Android Gradle |
| `tools/run_content_contract_smoke.py` | 使用已有 kotlinc/java 编译运行；默认核对已审阅向量，不静默重写 |
| `tools/test_content_schema_contract.py` | 实际 SQLite 表、约束、事务、版本比较与FTS4查询的40项测试 |

不修改现有 Android bootstrap、Flutter 页面、Router、书签库、RSS 或媒体服务。本切片只引入正式源码及可运行契约测试，不新增第三方依赖，也不在 App 首帧打开数据库。由于生成式 Host 尚未递归同步新包，**这些类尚未接入 App 的运行路径**。

## 2. 数据身份与来源

- 业务 `itemId` 使用规范 UUID；未来数据库的整数 `local_id` 仅用于本地定位和FTS rowid，不替代业务身份。
- 同一个来源由 `owner + sourceKey` 唯一确定。辅助指纹用 SHA-256，但数据库仍以原始二元键作唯一约束，不能仅凭标题/正文哈希合并不同来源。
- URL仅规范化协议、主机大小写与默认端口。保留query顺序、签名、原路径编码、点路径和fragment；非默认端口保留其拼写，不删除参数推定资源相同。
- `canonicalUrl` 是身份/语法处理，不是网络许可、SSRF防护或可达性检查。私网URL可以作为用户保存的来源；未来任何网络获取仍必须经过对应安全传输策略。
- 原始正文保持不变，bodyHash基于原始UTF-8；检索规范化副本不能反写正文。

## 3. 正文状态、界限与补充裁决

沿用 `link_only/extracted/user_authored/generated/unavailable` 状态与 `web/rss/note/ai_summary/file_ref/media_ref` 类型。只有链接时正文为空，不填入“已保存链接”一类假正文。

**本批补充设计字段 `bodyCoverage`：`none/excerpt/full`。** 原计划已要求区分RSS摘要与完整正文，但单靠 `extracted` 无法表达范围，因此增加这一显式字段；这不是对既有用户库的迁移。

`full` 对笔记表示完整保存本次用户提交，对AI摘要表示完整保存本次生成结果；均不表示内容等同于来源全文。是否为网页全文由未来采集器判定，领域验证器不会凭长度猜测。AI摘要的来源关系仍待后续 ContentRelation 实现。

标题最多300个Unicode码点；正文最多2MiB UTF-8；URL最多8192字节；每条最多32个标签。正文允许换行/制表符，不允许其他控制字符或不完整代理项。标签显示字形保留，去重键采用NFKC与Locale.ROOT小写及空白规范。

错误仅返回固定错误码，不把原文、密钥、签名URL或异常详情拼进日志/提示。

## 4. 修改与并发语义

新条目 revision=1。编辑要求 expectedRevision 匹配；实际变化才递增，无变化不制造新版本。已删除记录不能按普通编辑路径恢复。系统时钟回退时不倒退 updatedAt；revision溢出明确拒绝。

已读与收藏互不替代。重复标记已读保留第一次readAt，收藏不会把条目设为已读，取消已读也不会取消收藏。稍后读仍按原型的 `readAt == null` 理解。

纯函数的检查不代替数据库并发控制。后续DAO必须在事务中使用 `WHERE item_id=? AND revision=? AND deleted_at IS NULL` 并检查影响行数；测试夹具已验证这种SQL写入和失败回滚。完整采集幂等、删除/恢复、归档和备份仍待Repository实现。

## 5. 中文检索编码及其边界

索引副本NFKC、小写；汉字生成单字与相邻双字，查询两个以上连续汉字使用双字AND。编码仅包含ASCII字母和数字；完整英文词按UTF-8十六进制编码。用户原始查询不作为MATCH语法输入；生成后的表达式仍须绑定为SQL参数。

FTS只返回候选。例如“中国人”与“国人和中国”可能有相同的两组双字，必须再用 `verifies` 验证连续片段。标题/正文/来源分别验证，不能跨字段拼成一个不存在的词组。空白分隔的多个片段采用AND，可分布于不同字段。

不承诺拼音、繁简转换、语义检索、英文部分词/前缀匹配。纯emoji或纯标点查询返回 `QUERY_NO_TERMS`；不是伪造“没有结果”。最终UI应说明这一限制或提供另行验收的有界检索方式。

查询最多128码点，并限制规范化膨胀；索引最多2Mi码点、100000个唯一token、编码总量8MiB、单非汉字词4096个UTF-8字节。超限返回明确失败，不截断后标记索引完整；未来Repository仍保留已保存正文，索引状态记失败/可重建。

tokenizerVersion=1只描述本批规则。Java/Android规范化实现的跨版本差异尚未验收；生产接线时还要记录规范化环境，系统升级/恢复备份后重新索引，不能仅因版本号相同就复用其他环境生成的索引。

## 6. SQL夹具不等于生产数据库

本次执行了 content_item、source_link、tag、content_tag、index_state与FTS4夹具。验证稳定ID与rowid分离、来源唯一、外键、失败事务不留下孤立条目、CAS写入、索引事务失败保留正文，以及删除/归档/版本过期条目不被默认检索返回。

夹具尚不包含全部 ContentRelation、AttachmentRef、CaptureJob、附件journal和备份逻辑。Room实体、DAO、schema导出、版本迁移和Android平台FTS4必须随后实际编译/测试。夹具中的CHECK约束不能假定Room自动生成；生产实现要逐条映射到事务、校验或明确DDL并保持行为测试。

搜索的分批游标、查询预算、`partial=true`、重建调度、Router联想尚未实现。不以40项宿主测试声称完整资料库或中文搜索UI可用。

## 7. 本次验证与复跑

```sh
python3 tools/run_content_contract_smoke.py
python3 -m unittest discover -s tools -p test_content_schema_contract.py -v
```

| 检查 | 实际结果 |
|---|---|
| 新领域规则与编码器 | 90个纯Kotlin场景实际编译运行通过 |
| Kotlin输出与已审阅夹具 | 11组逐项一致 |
| SQL模型与FTS4 | 40项宿主SQLite实际执行通过 |
| Android/Room/Gradle、UI、设备迁移 | 未执行，尚未接入 |

向量最初由 `--write-vectors` 显式生成，随后再次以只读默认模式核对通过。该开关只用于规则维护，不用于掩盖回归。

## 8. 接下来的独立实现任务

1. B05-01b：读取实际Host/Kotlin/Gradle版本，确定兼容Room/KSP组合；两平台递归同步新包；生成Room实体/DAO，按需初始化数据库，执行Android迁移与事务测试。
2. B05-02：采集预览、来源版本/页面代际绑定、明确保存、真实正文或仅链接状态；不后台采集表单/Cookie。
3. B05-03/04：按Demo内容库列表/详情/标签UI、分页检索、未完成索引状态和Router联想；接入前继续保持现有内容库入口不可用。
4. B05-05/06：旧书签幂等迁移、唯一内容写入者、内容导出与隔离环境恢复；不能为了迁移清旧数据。

代码提交保持独立Draft PR，不把依赖中的Batch03/04 Android待验项标记通过，不自动合并主线。
