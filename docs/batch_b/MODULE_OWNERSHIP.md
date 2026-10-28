# Batch B · 文件所有权、分支分层与并行冲突矩阵

> **2026-10-28执行修订**：当前核查基线为B10 `7018c90`，实施时fetch最新B10。当前排期/依赖由[ROADMAP](../ROADMAP.md)维护；下面B1任务/旧PR/main起点属于2026-10-27历史分工，不能据此重开旧实现。领域责任和II节共享文件写锁继续有效；本轮三个工作流＋B10集成可复用这些owner。I1使用当前聊天权威先完成持久契约；S03/S09随D1/D2前移，自动回归随切片执行。所有权用于减少并行冲突，不代替当前用户授权范围。

来源基线：2026-10-27 `main ad958d2`、S00 #92、S01 #93、Demo docs #94、`docs/dev_handoffs/`。此清单是**开发归属决议**，不是已有系统 API 实现证据。

## I. 独立工作包（B1）

| ID | 现有事实/读取起点 | B1 独立文件归属（可按实际命名） | 必须提供的可检查产物 | B2 阻塞 |
| --- | --- | --- | --- | --- |
| S01 | `ContentRepository.kt` / `NotesPage` / PR #93 | 新建 `native/android/content/S01*`、`lib/src/content/s01_*`；**接续 PR #93**，不复制已有 file-primary 引擎 | 全量旧 B05 note audit/codec、标签/归档/双向关系及删除状态对账、导入预检 | S00 真实文件 head 与旧写入冻结 |
| S02 | B05 `WEB/RSS/AI_SUMMARY`、B10 摘录（没有 ARTICLE enum） | 新建 `native/android/content/S02*`、`lib/src/content/s02_*` | WEB/RSS/摘录格式、来源锚点、失效/重建格式和关系闭包 | S00 + S01 ID/ref 契约 |
| S03 | `docs/dev_handoffs/09_backup_restore.md` 旧设计清单 | 新建 `lib/src/storage/backup_*`、`native/android/content/S03*` | archive manifest、模块 complete/partial 清单、dry-run、拒绝敏感字段 | 所有模块稳定 snapshot contract |
| S04 | `TodoStore.kt` SQLite v1、`TodoReminders.kt` | 新建 `native/android/PortableTodo*`、`lib/src/todos/portable_*` | JSON 权威数据模型/ICS 投影、时区/重复/父子/调度对账 | S00 + TodoStore 唯一 owner 接线 |
| S05-R | `NativeRouteStore.kt`、`search_ui_preferences.dart` | 新建 `RouterOpenConfig*`、`search_portable_*`；**本任务单独拥有 shared dock preference 的格式** | 规则 codec、48px 视觉约束、单一 `showSourceLabels` 逻辑偏好、Router AI handoff DTO | Router 入口由 B10 串行接 |
| S05-I | `info_hub_repository.dart`、`info_cards_repository.dart`、RSS | 新建 `lib/src/info_sources/portable_*`、`lib/src/services/rss_portable_*` | OPML、目录/已读/关键词和无凭据 Info config，刷新状态只读投影 | S00 + Home snapshot 执行 owner |
| S06 | `BrowserBookmarkStore.kt`、`BrowserSitePreferences.kt` | 新建 `BrowserOpenData*` / 浏览器适配 DTO | 书签 HTML、`.user.js`/拦截规则开放文件、默认停用脚本恢复、**消费 S05-R 偏好** | BrowserActivity / MainActivity 共管接线由 B10 |
| S07 | `ai_history_store.dart`、`operation_checkpoint.dart`、B09 | 新建 `lib/src/ai/portable_*`、`lib/src/workflows/portable_*` | 会话/草稿/检查点格式、来源隐私清理、已知指令 review / 未知问题单发送兜底 DTO | Router/B07 实际 UI 由 B10 |
| S08-H | `HomeLayoutStore.kt`、`HomeSnapshotStore.kt` | 新建 `HomePortableLayout*`、`lib/src/workspace/portable_*` | 布局 export schema、Widget ID 黑名单、焦点快照事件失效 | S00 + 真实 Memo/Todo/Info producer |
| S08-M | `MediaOfflineDownloads.kt`、`MediaPlaylistStore.kt` | 新建 `MediaPortableManifest*`、`lib/src/media/portable_*` | 可移植 playlist/媒体项、后台下载 read-only 投影、签名 URL 过滤 | S00 + Media3 原路径不替换 |
| S09 | 现有 `DocumentsWorkspacePage` | 新建 `lib/src/storage/storage_manager_*` | 授权/用量/迁移/冲突/恢复进度的状态驱动 UI，不模拟完成 | B2 才接真实 backend |
| B10 | `RouterEntryActivity`、`MainActivity`、`NotesPage`、Home、AI Action Hub | **只由总控在 B2 工作树修改共享入口** | 统一搜索与 AI fallback、任务中心、模块开关、精确深链、统一 Notes/内容回写 | 所有上游契约/PR 稳定 |

名称 `S05-R`、`S05-I` 和 `S08-H`、`S08-M` 是独立子模块，防止一条并行线程同时持有 Router+Info 或 Home+Media 两组高冲突文件。原 S05/S08 任务提示词可拆成这四个分支。

## II. 共享文件“写锁”

未经指定 owner 交接，B1 其他对话**不能修改**：

- **S00 独占**：`native/android/content/DocumentsWorkspace.kt`、`DocumentsWorkspaceBridge.kt`、存储目录/Provider capability/persisted grant、真正 authority head 写入协议。
- **B05 数据所有者 + B10 集成阶段**：`native/android/content/ContentContract.kt`、`ContentDao.kt`、`ContentDatabase.kt`、`ContentRepository.kt`、Room schema / FTS。
- **B10 集成独占**：`MainActivity.kt`、`RouterEntryActivity.kt`、共享 Flutter 工作区路由、统一 `NotesPage`、`BrowserActivity.kt` 的公共 UI 接线、`HomeUi.kt`、`OmniHomeActivity.kt`。
- **S05-R 逻辑字段唯一 owner、B10 接线**：`search_ui_preferences.dart`、`NativeRouteStore.kt` 目标格式/`showSourceLabels`。S06 不得添加第二个 Browser 专用开关数据源。
- **对应 Native 模块 owner + B10 后期接线**：`TodoStore.kt`、`TodoBridge.kt`、`HomeLayoutStore.kt`、`MediaOfflineDownloads.kt`、`BrowserSitePreferences.kt`、`InfoHubRepository` 等不做并行整文件覆盖。
- **构建独占（总控）**：`scripts/bootstrap.sh`、`scripts/bootstrap.ps1`、`scripts/sync_content_sources.py`、Android Manifest、`pubspec.yaml` 与 gradle 共享依赖；新增文件需要同步时提交最小构建需求给总控，避免多个对话同时抢改。

**注意**：S00 #92、S01 #93 中既有共管源码修改为历史事实，不能为了“恢复所有权”强行回滚；今后修改按此锁表协调最小 patch。

## III. 历史B1基线/PR纪律（分支起点已由当前启动规则替代）

- B1 大部分模块如无需 S00 代码即可独立开发 codec，应从**执行时最新 main** 创建独立分支，Draft PR base = main；这样避免一开始就把未经验证的 #92/#93 diff 带入每个模块。记录“B2 依赖 S00”并保持未激活。
- S01 **继续 PR #93**；其 base 当前是 S00 分支，不要新建第二套 note 主存储或移动 PR 到 main 造成大 diff。
- B2 需要真实 SAF writer 时，集成负责人先选择包含最新可用 S00 的受控基线，再以最少变更合并各 B1 PR；各领域 owner 将接口 adapter 接入那条基线，不要直接在旧 B1 功能 branch 上强制变基。
- B10 与 PR #94 交互原型仅共享规格，不共同修改 HTML；PR #94 不是 Kotlin/Flutter 实现基线。
- 任何分支每轮至少提交**有效源码/测试源码/真实 handoff**，独立 Draft PR、完整 commit SHA 和 NOT RUN 项；不得仅建空 branch 就宣布交付；不直接提交或 force-push main/他人 PR。

## IV. 冲突升级流程

1. 发现共管文件需要改动时，在本模块 `docs/dev_handoffs/` 写出：目标方法、旧/新参数、失败语义、调用栈、需要谁接线。
2. 在本模块**独立新文件**先实现 codec、DTO 或数据验证逻辑；不复制共管持久层。
3. 总控分配变更 owner 和相容的基线，合流时串行应用最小 patch；冲突必须显示两个候选版本，不用无条件 ours/theirs。
4. 合入候选前记录已重建索引/来源和迁移证据待测试状态；不提前修改 main。
5. 任何隐私/权限/文件损坏问题优先阻断自动操作，保留旧数据、旧备份和用户外部编辑。

## V. 旧功能与新范围

既有真实源码包括 Todo 列表/子任务/重复/通知、R3 中文拼音搜索、B05 内容和 FTS、Browser .user.js/拦截、Info v1/v2 卡片、Home Widgets/轻量快照、AI/B09 和 Media3 下载；**只补缺口，不新增第二套独立引擎**。邮箱 OAuth 已明确退出产品计划；真正外部插件安装、OCR、语音与翻译属于后续 P2，不算批次 B 必须完成。
