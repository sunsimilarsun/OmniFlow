# Batch B · 各对话即时启动提示词（B1）

使用方式：复制下面**公共前缀 + 对应任务补充**到一个新的开发对话；若已持有用户提供的完整 `OmniFlow_v0.17.1_批次B修订提示词.zip`，以其中的完整任务说明为范围基础，但优先遵守 GitHub 中较新的文件归属和 authority gate。**这些提示词只允许 B1 独立切片**，不授权提前激活 S00 未冻结的文件权威接口。

## 公共前缀（每个任务都附上）

> 仓库 `sunsimilarsun/OmniFlow`。先读取最新 main、AGENTS.md、打开的 PR、`docs/batch_b/README.md`、`STORAGE_CONTRACT.md`、`MODULE_OWNERSHIP.md`、`UI_PARITY_v0171.md`、`MIGRATION_ACCEPTANCE.md`、`task_manifest.v1.json` 和本模块 `docs/dev_handoffs/`。以 GitHub 实际代码为准，排查并复用已有实现，禁止建立第二套 Room、TodoStore、Media3、SAF writer 或浏览器脚本引擎。你只负责这项独立 B1 任务的业务 codec/adapter/状态/局部 UI 以及待执行测试源码；不要修改写锁保护的共享入口、Storage Core 或别人的分支。创建/续接独立分支 + Draft PR，提交有效代码与交接文件，推送，报告完整 SHA、变更、实际检查及 NOT_RUN、风险、下一轮第一步。不删旧数据库/文件，不把 HTML 模拟说成 Android 已实现。全部模块开发完成后由总控集中运行 Flutter/Gradle/JUnit/APK/真机测试。

## 各任务专属补充

### S01 · Notes（续接 PR #93）

> 从 `feature/s01-markdown-file-catalog-20261027` 的执行时最新 HEAD 接续，不建立新 Notes 主库；本轮完成旧 B05 note 身份/完整正文/标签/归档/来源/关系/墓碑的可重复迁移**审计与独立 adapter**。保留 S00/S01 现有 candidate/primary 历史；不能将只读文件预览或独立新笔记当旧库切换。未冻结 stable Markdown/Provider 外部编辑契约时不修改 `DocumentsWorkspace.kt` 或主 `NotesPage`。更新本模块 handoff 和 PR #93。

### S02 · 文章/摘录

> 根据 `ContentKind(WEB, RSS, NOTE, AI_SUMMARY, FILE_REF, MEDIA_REF)` 正确映射 Articles/Excerpts；**不存在 ARTICLE 枚举**。补原始来源身份、选择区间锚点、内容更新后 excerpt_stale、源删除/关系端点完整性及文件格式/反例用例。不得自行修改 B05 Room schema 或重复 ContentRepository。

### S03 · Backup/Restore

> 先完成不依赖其他模块已迁移的备份 manifest/schema、模块 complete/partial 列表、敏感字段黑名单和 ZIP 安全 dry-run/拒绝未知格式。B1 不做“全模块备份恢复成功”入口；B2 待 S00–S08 snapshot contracts 后再补实际无损 restore、引用闭包和幂等回滚。

### S04 · Todo/Calendar

> 保留现有 `TodoStore.kt` 的 UUID/清单/父子/优先级/重复/dueZone/提醒语义，建立任务 JSON 编解码和 ICS 可解释投影视图；定义文件数据与私有 SQLite/Alarm 调度重建的冲突和幂等规则。禁止建立第二套任务引擎或擅自覆盖提醒调度。

### S05-R · Router / 搜索偏好

> 独占 source dock `showSourceLabels` 偏好设计与开放 Router 规则格式（URL/指定 App 分离）；实现 v0.17.1 单行 48px 视觉搜索框和 44dp 交互目标的 DTO/设计测试、图标-only 配置及 Router AI handoff 数据契约。B1 不要抢改 `RouterEntryActivity.kt` 或改为目标 App 失败自动兜底。

### S05-I · Info / RSS

> 保留 InfoHub v2、旧 RSS/卡片配置的身份和状态；做 OPML subscriptions/文件夹/已读/关键词规则以及可移植 Info 配置 codec。API Keys/Cookie/凭据引用与可重建网络缓存不得导出；给 Home/B10 提供只读轻量快照 DTO。不改 Router 来源偏好。

### S06 · Browser

> 基于既有 BrowserBookmarkStore、UserScriptStore、ABP 引擎做 `bookmarks.html`、`*.user.js` 与规则 codec；导入脚本默认禁用，不主动注入执行；Browser 只消费 S05-R 唯一的 dock icon-label 偏好。不要新增第二份 Browser 专属同名偏好，也不抢改 BrowserActivity 共管入口。

### S07 · AI / Workflows

> 复用 B07 API chat、B09 Action Hub、B11 checkpoint；实现会话/草稿/工作流开放格式，凭据与动作批准绝不可导出。补 Router 输入已知命令 review 与普通问题落到 Chat 的单次发送 DTO、流式异常保留草稿和源删除隐私清理。B1 不自行改 RouterEntryActivity 或触发真实系统操作。

### S08-H · Home

> 仅负责可移植 Home 布局和 Todo/Memo/Info 快照 DTO；AppWidget ID/绑定事务只留在本机，不能纳入可移植文件。删除、文件撤权、索引重建必须使卡片立刻变成 missing/deleted/permission_lost，不把 24h TTL 代替删除传播。不在 Home 首帧读 SAF。

### S08-M · Media

> 只做 playlist/用户已保存媒体的可移植描述和现有 Media3 download/read-only task 状态适配；缓存块/DownloadIndex/签名请求 URL 不导出，不复制下载器。播放暂停与下载暂停分开，B10 系统任务列表消费稳定任务 ID 和只读 projection。

### S09 · Storage Manager

> 先建立真正的只读 `StorageStatus` / MigrationAudit/ConflictAction UI 状态模型，明确区分 verified/candidate/file_primary/partial/permission_lost。不要用 Mock 成功或计数冒充全量已迁移；B2 等 S00 和所有模块真实回执稳定后再接写入、恢复和冲突解决按钮。

### B10 · 唯一共享集成总控（**不要在 B1 抢改入口**）

> 先准备 Router/AI/Notes/TaskCenter/Home 的接口合流清单与 route/error DTO；待各模块可用且互不冲突后，只由一个工作树串行修改 MainActivity、RouterEntryActivity、NotesPage/共享导航和相关构建文件。核心验收是已知指令审阅/未知问句一次发送、搜索双栏共享偏好、真实系统任务中心、Home 引用失效以及全部新旧笔记的单一业务入口。必须在最终集中测试前完成。

## B1 单轮完成输出

按下列顺序：
1. 基线/文件归属/依赖核对，报告所用 SHA。
2. 本轮最小真实 codec/adapter/DTO 或局部 UI 功能，附测试**源码**。
3. 交接文档记录 `authorityState=legacy / staged / file_primary / blocked` 的真实状态、旧源保留策略、用户可见错误与下一依赖。
4. commit+push、Draft PR、实际已运行核查和 `NOT_RUN`，不承诺下一轮背景任务。

如任务真实依赖尚未可用，先交可独立实现的编解码器/预检或错误状态，不写 Mock 成功链路，不改 shared owner 文件；这属于有效 B1 前置开发，但**不能标记 B2 通过**。
