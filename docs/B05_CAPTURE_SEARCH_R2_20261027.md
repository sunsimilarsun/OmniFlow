# B05 Capture/Search R2 优化审查（2026-10-27）

## 依赖与隔离

- 事实基线：PR #66 `integration/replan-r1-b05-review-20261027` @ `16d735f786af13d74c259a24428ccae05044677a`；其父依赖为 #63（ACTION_SEND + Room v2 FTS）和 #61（Content Library/Browser/RSS）。
- 独立新分支：`feature/b05-capture-search-r2-20261027`，只将增量对 #66 提交 Draft PR；不重做、覆盖或合并 #63/#66/main。
- 与 #66 同路径修改：`native/android/content/ContentRepository.kt` 和 `native/android/test/ContentRepositoryRoomTest.kt`。本轮以 #66 提交为直接祖先，保留其“按已消费候选推进 cursor”修复。
- 共享入口 `RouterEntryActivity.kt` 单独小提交，未动 BrowserActivity、RSS、Workspace、MainActivity、Manifest 或两平台 bootstrap。本会话无法读取任意本地未推送修改，不自动清理任何工作树。

## 已提交的优化源码

1. **分批 FTS 回填**：旧实现 `activeItems()` 每次明文查询读取所有活动内容和正文，并对失败状态反复重试。现 DAO 先只返回至多 32 个缺失/过期索引的 itemId；单次尝试有 250 ms 循环时间预算（单条索引可能超过预算），后续请求继续。当前版本的失败项 `failed` 不做无限自动重试。未完成回填时返回 `indexStatus=building,partial=true,hasMore=true,nextCursor=i:N` 且 `items=[]`，不冒充“没有结果”。
2. **保守完整性**：原生 FTS 查询同时核对 `index_state.state=indexed`、revision、tokenizerVersion；旧 token 或 failed 状态不可混入新命中。FTS 行与对应 index_state 在独立 Room 事务内提交，正文/receipt 先完成，不因派生索引出错回滚。与索引文本无关的 `setFlags` / `relate` 只在同一写事务内同步 `indexed_revision`，不重编整个正文。
3. **减少内存峰值**：每批 FTS candidate 的 Room DTO 不再包含 `body`；只读轻量候选，逐项加载对应当前版本正文进行连续片段校验与 Anchor 生成。
4. **准确定位**：NFKC 命中不直接挪用规范化偏移，使用 Java `BreakIterator` 的原始字符簇边界来映射；映射不可靠就不返回 Anchor。Flutter 详情二次检查 quote/start/end/hash；正文更新后只允许无歧义的原文 quote 重定位，重复或消失时明确显示“无法可靠定位”。
5. **分享回执恢复**：限制 `ACTION_SEND text/plain`，不读取传入 `EXTRA_STREAM` / ClipData URI，拒绝超大正文或无效 Unicode；同一系统分享会话持有稳定 idempotency key，并在 `onSaveInstanceState` 保存键与内容摘要。用户重试先查持久 receipt，再同参数原键提交；新 Intent 的 generation 使旧异步回复不可关闭新预览；取消不触发写入。

## 已新增的测试源码

- `native/android/test/ContentRepositoryRoomTest.kt`：40 条故意失去索引的记录逐次回填、building 不误报为空、flag-only revision 不重复索引、组合附加符号 NFKC Anchor 原文位置。
- `test/content_library_ui_test.dart`：building 与手动继续、唯一引用重定位、重复引用拒绝高亮。
- `tools/test_content_fts_runtime_sql.py`：使用 Kotlin `ContentDatabase.kt` 中真正的迁移 SQL 和 `ContentDao.kt` 中真正的 @Query SQL，通过主机 SQLite 检查 73 条跨页、过期/failed/删除过滤、32 条待回填上限、只改标志时 revision 延续。

## 本轮实际执行记录与边界

- 运行环境检查：`java`、`kotlinc`、Python SQLite 可用；`flutter`、`dart`、Android SDK/ADB 不可用，容器 DNS 无法解析 github.com，无法本地克隆私有仓库形成完整可执行 checkout。
- **已执行的独立局部 smoke**：
  - 用本轮相同的 `BreakIterator + NFKC` 核心算法，JVM Kotlin 编译/运行 4 组原始偏移映射：组合附加符、全角字母、中文、补充平面 Unicode，4/4 通过；
  - Python sqlite3 执行同结构 FTS4 迁移/查询与 73 条分页、过期版本、failed、删除/索引 revision 测试，均通过。
- 上述为针对算法/SQL 的**独立局部验证**，不等于完整 GitHub 工作树的 `tools/test_content_fts_runtime_sql.py` 已运行，也不等于 Android Room/KAPT 构建或测试通过。
- 未运行：`flutter analyze`、`flutter test`、Host bootstrap、`gradlew :app:testDebugUnitTest`、Room schema 实际生成验证、Debug APK、同签名升级与真机测试。
- 本 PR 的 CI 必须以实际执行 job.steps 为依据；若 steps=[] 失败则记环境阻塞，不宣称源代码失败/通过。

## 风险与后续

1. `Room v1 → v2` 需用真实生成 schema 和非破坏性升级确认；迁移保持原数据库名且不删除内容，不等于已验证升级。
2. 单条 2 MB 内容的词元编码仍可能超过 250 ms 时间预算；循环预算不是操作级强制取消。失败索引目前保留 failed 状态并提示降级，尚无显式“重试 failed”操作。
3. `BreakIterator` 在不同 Android ICU/JVM 版本上边界可能有差异，需要针对真实设备测试组合字符、全角、补充平面字与长正文；不可用定位必须降级而不猜测。
4. Cursor 快照不保证跨并发修改一致；#66 的候选消费分页修复已复用，后续如改排序/筛选须补跨页回归。
5. 来源/时间筛选、原生可取消查询、Router 内容搜索 Provider、独立“待整理”状态、书签迁移和设备证据仍是下一切片，不冒充 R2 已完成。

## 合入顺序

按祖先串行审查：**#60 → #61 → #63 → #66 → 本 R2 Draft PR**。编译、迁移和设备阻断解决前保持 Draft，不向 main 或公共集成分支直接写入。
