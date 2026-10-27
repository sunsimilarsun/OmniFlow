# B05-01b 内容库：Room v1 与 Flutter ContentBridge v1

**独立候选，须以 PR CI 与 Android/设备结果决定验收，不能把静态源码当作持久化实测。**

## 版本和运行边界

- Android 生成式 Host：Flutter 3.35.7、CI JDK 17；原生依赖补丁只接受声明清晰的 AGP 8.x、Kotlin 1.9.x/2.x Host。Room **2.6.1** + 同版本 Kotlin Gradle 插件提供的 **KAPT**，不依赖猜测 KSP 版本。
- Android Room 数据库：\`omniflow_content_v1.db\`，schemaVersion=1，SQLite WAL；首次创建新库，不提供破坏性迁移。生成的 Room schema 应由 Android 编译输出至 \`native/android/content/schema/room\`，不能手造哈希文件。
- Flutter 通道：\`dev.omniflow/content.v1\`，独立于 \`dev.omniflow/router\`；仅在请求 Flutter 工作区时于 MainActivity 绑定。获取 capabilities 不建库；首次实际读写开启 Room。
- 同一通道的所有数据库请求由 Android 专用串行后台执行器处理。Room 禁止主线程读写；Activity 关闭不主动中断已在途写入。
- 数据身份保持 \`ContentContract\` 的 UUID \`itemId\` 和来源原始键 \`owner + sourceKey\`；\`local_id\` 仅作为 SQLite 索引和游标定位。Flutter 无直接 SQL 写入权限。

## 传输信封

调用 \`MethodChannel.invokeMethod(method, args)\`，所有调用（包括 capabilities）携带：

\`\`\`json
{"protocolVersion":1,"requestId":"req-unique-123","itemId":"..."}
\`\`\`

成功均返回：

\`\`\`json
{"protocolVersion":1,"requestId":"req-unique-123","data":{}}
\`\`\`

未知协议：\`UNSUPPORTED_PROTOCOL\`；响应 requestId 或 protocolVersion 不匹配：Dart 抛 \`ContentProtocolException\`，禁止应用迟到回执。requestId 仅用于传输相关性，**不是**重试/幂等身份。

所有写操作另要求 \`idempotencyKey\`，8–128 ASCII 字符，首字符字母或数字，剩余允许字母、数字、点、下划线、冒号、连字符。Android 根据 method 与完整业务参数的规范化 JSON 计算 SHA-256，写命令和回执记录同一个 SQLite 事务提交；同键同参数返回原回执，同键异参返回 \`IDEMPOTENCY_CONFLICT\`。客户端超时先调用 receipt 查询原结果，再决定是否用相同 key 重试，**不要**生成新 key。

## 可用方法

| 方法 | 参数（所有方法另含 protocolVersion/requestId） | data DTO |
|---|---|---|
| \`capabilities\` | 无 | \`protocolVersion\`、\`schemaVersion\`、\`database\`、\`persistence\`、\`searchScope\`、\`methods\` |
| \`create\` | \`content\`、可选 \`source\`、可选 \`relations\`、\`idempotencyKey\` | \`itemId\`, \`revision\`, \`created\`, \`sourceDuplicate\` |
| \`get\` | \`itemId\` | 单条详情（含 body、tags、sources、relations、状态、revision） |
| \`update\` | \`itemId\`, \`expectedRevision\`, \`content\`, \`idempotencyKey\` | \`itemId\`, \`revision\`, \`changed\` |
| \`setFlags\` | \`itemId\`, \`expectedRevision\`, \`read?\`, \`favorite?\`, \`idempotencyKey\` | \`itemId\`, \`revision\`, \`changed\` |
| \`delete\` | \`itemId\`, \`expectedRevision\`, \`idempotencyKey\` | \`itemId\`, \`revision\`, \`deleted=true\` |
| \`linkSource\` | \`itemId\`, \`expectedRevision\`, \`source\`, \`idempotencyKey\` | \`itemId\`, \`revision\`, \`changed\` |
| \`relate\` | \`itemId\`, \`expectedRevision\`, \`toItemId\`, \`relationType\`, \`idempotencyKey\` | \`itemId\`, \`revision\`, \`changed\` |
| \`list\` | \`limit?\` (1–100, default 30), \`cursor?\`, \`kind?\`, \`tag?\`, \`favoriteOnly?\`, \`unreadOnly?\`, \`titleQuery?\` | \`items\`, \`hasMore\`, \`nextCursor\`, \`snapshotStable=false\`, \`searchScope="title_only"\` |
| \`receipt\` | \`idempotencyKey\` | \`found=false\`，或 \`found=true\` + \`method\` + \`result\` |

Content DTO（必填）：\`kind\`=\`web/rss/note/ai_summary/file_ref/media_ref\`，
\`title\`，\`bodyState\`=\`link_only/extracted/user_authored/generated/unavailable\`，
\`bodyCoverage\`=\`none/excerpt/full\`。可选 \`body\`（默认空）、
\`originUrl\`、\`sourceLabel\`、\`tags: string[]\`。
其中 \`none/excerpt/full\` 标记的是**本次保存的正文范围**，不是对外部来源完整度的猜测。
Body 字节、URL、来源身份、标签的校验**全部复用原 ContentContract**。

Source DTO：\`{"owner":"rss","sourceKey":"feed-guid", "sourceRevision":"可选"}\`。
关系 DTO：\`{"toItemId":"uuid","relationType":"derived_from"}\`。
sourceKey 以原始二元键约束唯一，重复采集返回已有 itemId，不生成第二条内容。已有来源指向其他 itemId 时 linkSource 返回 \`SOURCE_ALREADY_LINKED\`。

get.detail：\`itemId\`、\`kind\`、\`title\`、\`body\`、\`bodyHash\`、
\`bodyState\`、\`bodyCoverage\`、\`originUrl\`、\`sourceLabel\`、
\`revision\`、\`createdAt\`、\`updatedAt\`、\`readAt\`、\`favorite\`、
\`archivedAt\`、\`tags\`、\`sources[]\`、\`relations[]\`。

list.items[]：\`itemId, kind, title, sourceLabel, bodyState, bodyCoverage, revision, updatedAt, readAt, favorite\`。**绝不含 body**。排序 \`updated_at DESC, local_id DESC\`，游标不包含业务数据。更新中翻页不提供全局一致性快照（\`snapshotStable=false\`），也不能把某页无结果视为完整搜索失败。

## 错误码

| 分类 | 代码 |
|---|---|
| 参数/身份 | \`INVALID_INPUT\`, \`INVALID_ITEM_ID\`, \`INVALID_SOURCE_OWNER\`, \`INVALID_SOURCE_KEY\`, \`INVALID_IDEMPOTENCY_KEY\`, \`INVALID_CURSOR\` |
| 内容领域验证 | \`EMPTY_TITLE\`, \`TITLE_TOO_LARGE\`, \`BODY_TOO_LARGE\`, \`BODY_STATE_MISMATCH\`, \`KIND_STATE_MISMATCH\`, \`INVALID_URL\`, \`LINK_REQUIRED\` 等 ContentContract 固定码 |
| 生命周期 | \`BRIDGE_DETACHED\`, \`UNSUPPORTED_PROTOCOL\`, \`UNKNOWN_METHOD\`（通道未知方法通常 notImplemented） |
| 并发/一致性 | \`REVISION_CONFLICT\`, \`REVISION_EXHAUSTED\`, \`IDEMPOTENCY_CONFLICT\`, \`SOURCE_ALREADY_LINKED\` |
| 查询 | \`ITEM_NOT_FOUND\`, \`ITEM_DELETED\` |
| 存储 | \`DATABASE_UNAVAILABLE\`, \`DATABASE_INTEGRITY\`（后者由领域完整性校验产生） |

原生异常详情/SQL/URL/正文不通过错误消息泄露。写入异常所在事务回滚；数据库不可用不清空旧数据库。

## 本切片未开放的能力

- B05-04 正文/中文 FTS 搜索、索引重建、语义检索与跨分页全局完备搜索：**尚未实现**。当前 \`titleQuery\` 只做标题 LIKE（有转义），已有 CjkTokenCodec 原样保留，不能把它宣称为已接线的 FTS。
- B05-05 旧书签迁移和 B05-06 附件/备份恢复；数据层仅有软删除而无后台清理任务。
- 无内容库 Flutter 页面、无采集器、无 AI/浏览器/媒体入口自动接入。
- schema v1 从零创建；**未经过已发布老版本升级迁移测试**，不宣称具有迁移能力。

## 验证门槛

\`\`\`sh
python3 -m unittest discover -s tools -p 'test_content_*.py' -v
python3 tools/run_content_contract_smoke.py
bash scripts/bootstrap.sh
python3 scripts/sync_content_sources.py --project . --check
python3 scripts/patch_content_room_host.py android --check
(cd android && ./gradlew :app:testDebugUnitTest --no-daemon)
flutter test test/content_client_test.dart
flutter analyze --no-fatal-infos
flutter build apk --debug
\`\`\`

\`ContentRepositoryRoomTest.kt\` 通过真实文件数据库关闭重开、修改、查询、删除，不能被宿主 Python SQLite 或纯 JVM 契约测试代替。
