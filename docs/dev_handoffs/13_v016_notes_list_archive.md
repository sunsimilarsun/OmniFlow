# R3 v0.16 备忘录列表／Markdown 工具栏／归档 — 接续交接

更新：2026-10-27（UTC+08:00）  
仓库：`sunsimilarsun/OmniFlow`  
独立续接分支：`feature/r3-v016-notes-list-archive-20261027`  
本轮代码与测试最后一个提交：`8f598a71e1a16cd091667f42fec96f0a9c528cb4`  
上一切片：Draft PR [#84](https://github.com/sunsimilarsun/OmniFlow/pull/84)、`feature/r3-v016-memo-markdown-20261027`（继承其 `e007a981efe008876acf2cbbc56c72189933d5ce`）。  
关键依赖：R2 集成 Draft [#83](https://github.com/sunsimilarsun/OmniFlow/pull/83)。本轮读取时 main `3d148fadb9180a22b9fbe38c5f5661cfd6a789e9`，R2 仍未合入。

## 本轮新增真实源码（尚未构建／运行验收）

- 新增 `lib/src/content/notes_page.dart`，在设置工作区提供独立「备忘录」入口；页面只访问已有 `ContentClient`、已有 Room `note` 类型，不创建第二个存储仓库。支持新建、详情编辑／删除、更新时刻、已收藏状态、分页、标题／正文全文搜索、已归档列表和归档标题搜索。自动检测分页游标停滞，沿用有界旧记录 FTS 建索引提示。
- `native/android/content/ContentDao.kt` 复用现有 `content_item.archived_at`，增加 notes-only CAS 更新，并使现有 list 查询可明确选择 archived-only；不改数据库 schema，不新增 migration，不变更其他非归档默认查询。
- `ContentRepository` 新增收据保护的 `setNoteArchived`：仅接受 `note`、显式布尔参数、校验 `expectedRevision`；归档与取消归档改变 `revision`，同状态不重复写入。归档后移除其 FTS 派生行；恢复后重建索引。原 read/favorite/inbox/tags/body 均不受影响。
- `ContentBridge`、Flutter `ContentClient` 加法式暴露 `setNoteArchived` 和 `list.archivedOnly`；仍使用 `content.v1`、同一事务收据、同一工作区惰性初始化，未碰 Router/Home 首帧。
- `ContentDetailPage` 增加归档切换，保留原详情编辑、删除前的 B07 AI 引用检查与清理、B10 摘录及 B09 动作入口；归档**不等于删除**。
- `ContentEditorPage` 原纯文本/Markdown 切换现在需明确确认。提供 Markdown 源码操作工具栏：标题、加粗、列表、引用、代码块。操作只写源文本、保留选区，不保存 HTML；原有图片与链接禁止自动获取的预览限制保持。
- 新增 `test/notes_page_test.dart` 和扩充 `test/content_client_test.dart`、`native/android/test/ContentRepositoryRoomTest.kt`。定义（未运行）列表/搜索、格式确认、源码工具栏、原生归档 CAS、收据重放、旧数据重开及非笔记拒绝的回归用例；同步调整旧 Room 测试中 DAO `page` 调用的参数。

## 交互边界

1. 当前备忘录搜索使用 B05 FTS 对标题和正文索引；已归档笔记不在旧 B05 FTS 索引内，因此归档视图的搜索**仅查标题**，UI 已明示。不会谎称归档全文可检索。
2. 当前备忘录点击列表项进入既有内容详情，可编辑、删除、归档和用 AI 处理；列表有直接编辑图标，但没有二次独立编辑数据库。
3. 从备忘录新建时传 `captureKind='note'`，避免误将笔记写成网页；更改正文格式需确认，转换不清除任何 Markdown 标记。
4. 归档仍保存在同一 Room 数据库中，无法代替文件备份；删除仍遵循已有 B07 隐私清理，不调用 ReminderTask 删除。
5. 开发通过 GitHub 受控分支提交，**本执行环境未创建可验证的本地 worktree**；未修改 main、#83、#84 的分支，也未强推或删除历史。

## 当前仍未完成（不要宣称全部 R3 Notes 已完成）

- **分类与独立置顶**：工作／学习／生活／灵感／其他，以及不与收藏混用的 pin 状态需要正式持久化设计、列表排序与版本写入；本轮未伪装成标签或收藏。
- **版本历史**：最多 10 条的不可变快照、逐版本差异、恢复为新 revision、冲突留草稿尚未落地。当前编辑仍使用已有 CAS/幂等写入与失败草稿。
- **外部文件**：真实 `Documents/OmniFlow/Notes/` .md/.txt、SAF 授权、文件 URI、稳定 itemId 映射、外部改动/删除/移位冲突确认、分享/其他应用打开均未落地。先核查/规划 DocumentsWorkspace，不能把原生 workspace 导航协议误称为文档文件后端。
- **跨模块联动**：从笔记创建/关联待办与提醒、按选区发送正文给 AI、Home 便签卡片与 Router 笔记搜索尚需对应模块接线；现有 B07/B09 内容详情动作已复用，但不等于这些新增入口完成。
- R2 Room v3 迁移与真实 `3.json`、PR #84 的 `flutter_markdown_plus` 实际 pub 解析与 `pubspec.lock` 尚待统一验收。

## 统一验收队列（本轮明确未执行）

用户当前要求先完成功能源码、统一收尾测试。本轮未运行 Flutter analyze/test、pub get、Kotlin/JVM、Room/Gradle、Android Debug 构建、Python test、真机、SAF 或升级迁移测试。新增测试文件只是**待运行代码**，无「通过」状态。

建议最终由 00 总控在有 Flutter/Android SDK 的隔离工作树进行：
1. 先生成/验证 Room v3 `3.json` 与 v1→v2→v3 非破坏迁移，再运行 Kotlin/JUnit/Robolectric、Flutter 全套；检查本切片 DAO 新方法 Room SQL 类型与入口导航。
2. 逐项验证中文标题／正文搜索、FTS 初次重建、游标、Note 与 web 区分、归档重启保留及恢复后重建索引。
3. 验证旧版 plain note、Markdown 显式预览和不自动联网、格式切换（取消／确认）、工具栏操作、草稿冲突和丢失响应收据。
4. 设备测试 B05 + B07/B09/B10 共用详情、同签名升级无清库、Router/Home 首帧无 Room/Flutter 额外初始化。
5. 后续文件同步需测试 SAF 授权丢失、外部编辑、文件误删、重命名/移动、数据库与文件双向更改；所有冲突由用户明确选择。

## 下一轮第一步

先评估 R2 Room v3 门槛和 DocumentsWorkspace 实际接口，再用**独立新分支**落地 Notes 专用 category/pin 元数据及有界 revision history（不要混用收藏或普通标签）。文件同步与任务/提醒须分别复用正式接口，确保没有第二套数据源。待依赖功能全部完成再由 00 总控运行统一验收。
