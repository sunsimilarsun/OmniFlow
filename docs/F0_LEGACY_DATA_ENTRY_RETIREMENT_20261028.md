# F0 · 退出旧业务数据入口与旧数据库迁移（2026-10-28）

## 实际分支和基线

- 基于 [PR #122](https://github.com/sunsimilarsun/OmniFlow/pull/122) 的确切 head `8ec388f61d140633bbaa3de275a1190bd889a882`，独立分支 `codex/f0-retire-legacy-data-entry-migration-20261028`。依赖 PR #121 新数据决议；**不合并**基于旧 Room/迁移的 PR #114–#120，不修改 main/B10/兄弟开发分支。
- 本轮用户指令“删除旧数据入口，与旧数据迁移”，执行口径为：**退出访问旧记录的产品入口、拒绝旧导入/导出/激活 RPC、阻止新内容落回旧 B05 Room**。不是物理删除旧数据库、用户文件、Android 运行调度、密钥或缓存。旧数据物理清理必须以后经过独立且明确的范围确认。

## 本批实际代码

1. **入口级退休**：设置删除旧 Room“我的内容库”；「备忘录」保持新文件主链 `PrimaryMarkdownNotesPage → Notes/Fresh`。旧 `DocumentsWorkspacePage` 823行的 Room→文件暂存/迁移/核对/激活 UI 收成兼容构造器，只转到新文件备忘录。Router搜索配置移除 B05 content/memos 开关；实际原生 Router 搜索不再调用 `NativeContentSuggestions.search` 或旧 Room FTS；旧 memo/content 结果的打开分支显式拒绝。当前新文件检索仍在 Notes 页有界进行，Router 的文件索引/拼音搜索尚未接入。
2. **深链安全**：Native `WorkspaceDestination.fromWire("content_detail")=UNSUPPORTED`，Flutter `WorkspaceLaunch.fromWire` 和原生旧 callback 同样阻断；旧 UUID 不会隐式解析到 Room 或映射为新 ID。已经存在的 Home PINNED_MEMO 类型继续允许长按移除，但不再展示旧快照标题/摘要、不再按旧 UUID 点击打开；Home 重建也不打开旧 B05 来恢复 Memo 索引。Todo/提醒卡继续工作。
3. **原生 RPC 前置阻断**：新增纯 `LegacyDataBoundary.kt`。所有旧 B05 MethodChannel `get/list/search/create/update/delete/relate/receipt...` 在 `ContentBridge` worker 和 Room 打开之前返回 `LEGACY_DATA_RETIRED`，且旧 `capabilities` 只公告零可用 Room 业务方法。旧 Documents bridge `groupPrepareFromNote`/旧NOTE stage/inspect/attest/commit/Room快照/历史旧导入等在 SAF worker 前返回 `LEGACY_MIGRATION_RETIRED`；S00 generic WorkspacePort、文件目录选择以及文件主权威 CRUD 搜索继续可用。不删除旧低层实现源码以避免破坏老 APK 升级所需的 schema 类和历史检验。
4. **新采集只创建新 Markdown**：`FreshNoteCapture.save` 只调用共享 S00 `DocumentsWorkspace.createPrimaryNote`，无 `ContentRepository`。系统 Sharesheet、原生 Router ACTION_SEND、Browser Reader 经用户确认后新建 SAF Markdown NOTE；网页只有 URL/经 Reader 提取的摘录时在**正文可见**地标明，不造完整网页正文或旧 B05 source/relation；未知写入状态保留原始数据，拒绝 Room fallback。RSS 的“保存链接”打开预填的新文件笔记编辑器，再次由用户明确点击保存才写文件。
5. **Todo 笔记引用**：原旧 `ContentClient.list/get` 改为 `DocumentsWorkspaceClient.listPrimaryNotes/searchPrimaryNotes/readPrimaryNote`，只选择/打开真实 SHA 核验的新 Notes/Fresh 笔记。旧 Todo 行的旧 B05 linkedContentItemId 不会迁移或恢复；用户可重新关联新文件笔记。Todo SQLite 业务权威及通知调度尚未在本轮 F2 改为文件 JSON。

## 确实运行的测试和未执行项

- **PASS isolated**：GitHub 确切 `LegacyDataBoundary.kt` 文件 blob `f852563fd1a741cb64243fe5bb4759ed54e7e04f` 与本地 `git hash-object` 一致，JDK21 / kotlinc-jvm 1.9.0 **编译真实单文件**并执行独立 94/94 断言：B05旧RPC拒绝、旧迁移RPC拒绝、新文件操作允许、S00通用接口不误拒。
- **新增/更新测试源码，NOT_RUN**：`OpenNotePrimaryChainTest.kt` 增加旧RPC边界 JUnit；`ContentSharePayloadTest.kt` 添加 URL/Reader真实可见源内容断言；`WorkspaceContractChecks.kt`/Flutter `workspace_launch_test.dart` 更新旧content_detail拒绝；`HomeFocusPublisherTest.kt`/ `HomeFocusRecoveryTest.kt` 更新旧备忘录卡不再重新激活回归；`router_settings_page_test.dart`、`router_search_config_test.dart`、`primary_markdown_notes_page_test.dart` 覆盖页面入口/手动外部草稿确认。代码接线静态核查单独标记，不当作编译。
- **NOT_RUN**：Flutter analyze/test、Android Gradle/Robolectric/Room/Provider测试、Python全量守卫、APK构建签名、真机/外部文档Provider/同签名升级。Actions若显示步骤=0，不应当视为源码编译成功或失败。

## 未完成和必须诚实说明的边界

- F0 仅退出**旧 B05 内容/笔记和旧 Room→Markdown 迁移**的实际入口和桥接。旧 Todo SQLite业务记录、RSS本地订阅/已读状态、Browser历史/书签、AI历史、Home布局、部分内部偏好目前仍有现行业务读写路径；只有新 Todo/RSS/Router/AI/Home 在 F2/F3 用新文件 Repo 替换之后，才能在产品层宣称“全部旧业务记录不再出现”。直接把这些模块隐藏或清库会误删功能，不属于本轮。
- 旧低层持久层/测试源码、Legacy`ContentRepository`与 `ContentDatabase` 类仍保留，但公开 ContentBridge 已禁用；不要将“未清理历史源码”误认为“新数据落旧库”。**没有静默物理删库**。旧升级路径仍必须避免 crash。
- 新的 Sharesheet / Browser / RSS 采集物现在都是“文件 Markdown NOTE”，暂不拥有独立的 WEB/RSS source graph 或 URL 去重；重复手动采集可能建多条记录。不会假装这是完整内容库可追溯闭环，后续新内容域应单独定义开放 schema。
- 旧 Tree URI/workspace 私有映射仍有 `DocumentsWorkspace.adoptTree` 的 `MIGRATION_REQUIRED` 换目录阻断；不能为省事擅自清空 prefs 绕过。需在后续 F0 安全设计**明确用户确认的新空工作区选择**，并保证新创建文件与在途写入不被静默遗弃。
- 原生 Home PINNED_MEMO 旧卡只有占位/可移除。新文件笔记的 pin、Home/AI链接及可重建轻量索引未完成。
- 历史 S09 StorageManager 页面、旧导入导出 codec 若仍在源码中属于不可经旧RPC激活的只读/历史实现，不代表生产开放存储入口已全部接线；今后聚合只显示新数据可用动作。
- 下一步第一关：在完整 Flutter/Android SDK 环境按本 PR 确切 HEAD 执行 Flutter/Room/SAF/搜索/分享/Home/升级测试，修源码真实失败，审阅与 PR #122 的依赖；之后做空工作区安全切换、文件笔记软删除/重建索引和新数据备份，F2再处理 Todo，F3逐域处理 RSS/Router/Browser/AI/Home。
