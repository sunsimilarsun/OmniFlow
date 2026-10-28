# OmniFlow F0/F1 · 新 Markdown 备忘录文件入口（2026-10-28）

## 基线与范围

- 独立分支 `codex/f0-f1-fresh-primary-notes-20261028`，基于产品新数据决议 PR #121，base SHA `cb0775e65fa4bf5a6ddd94c1421afec1f905f7f5`。B10仍为 `62f0dd1265c19d3543b972706eea4e1480468060`。
- 用户已放弃旧笔记及其他历史业务记录。本轮是**新 Notes 第一批代码**，不搬运 Room/SQLite旧数据，不用旧业务ID、版本或来源映射，不创建第二个SAF writer。
- 这不是全局旧记录隔离完成证明：ContentLibrary/Router旧Memo搜索/Todo/RSS/AI等入口尚待逐个从旧业务数据源切换。

## 已提交的实际功能

1. **全新文件空间**：已存在的 `DocumentsWorkspace` 保持唯一SAF读写器；`readPrimaryNote / listPrimaryNotes / searchPrimaryNotes / createPrimaryNote / updatePrimaryNote` 统一按需访问 `Notes/Fresh/`。第一次新建时才创建该子目录；只读空目录不会创建文件。旧 `Notes/` 根目录中的旧 Room导出、迁移候选或实验file-primary文件不进入新Notes目录与搜索，原件完全保留。
2. **普通备忘录入口**：Router设置/工作区的「备忘录」链接从旧 `NotesPage` Room列表改为现有 `PrimaryMarkdownNotesPage`，直接使用真正的file-primary Markdown/manifest编辑和归档功能。
3. **文件授权**：未授权、失效、只读时展示用户操作的「选择文件夹」按钮；使用既有系统 `DocumentsPickerActivity`，返回前台时按需刷新。Router/Home首帧不扫描目录。
4. **搜索**：新增原生 `PrimaryNoteSearchPolicy` 与 `searchPrimaryNotes` Worker命令；只对实际通过完整 SHA/版本/Markdown 校验的新 `Notes/Fresh` 笔记进行逐页（每次≤10项）按文字搜索标题、正文、标签。结果注明 `literal_unicode`（字面Unicode/拉丁大小写不敏感），**没有拼音检索**；空匹配页面仍允许继续扫描下一页。搜索须显式点击/提交，不做键入逐字 SAF 全盘遍历。无旧Room兜底，遇外部文件损坏直接报错。
5. 已有编辑器对异常保存结果保持原草稿；本批没有删除旧库或覆盖用户外部文件。

## 验证（必须区分）

- **实际执行 PASS**：GitHub完整生产源码 `native/android/content/PrimaryNoteSearchPolicy.kt` 的 git blob SHA = `68b3d3bd8cb1c6e2f45f555280ccbaf9b78f95cf`，本地以 `git hash-object` 精确一致。JDK21 / kotlinc-jvm1.9.0 + 最小Unicode验证同形桩编译该生产源码；**5,013/5,013** 条纯策略独立检查通过，含固定随机样例、汉字/ASCII大小写、标签匹配、最大长度、恶意字符/空查询、snippet安全长度。此验证**不包含** Android/Room/Provider/Flutter。
- **已提交测试源码但 NOT_RUN**：
  - `native/android/test/OpenNotePrimaryChainTest.kt`：纯JUnit文字匹配/非法输入/snippet；
  - `native/android/test/DocumentsWorkspaceRecoveryTest.kt`：模拟DocumentsProvider的真实新文件检索、空首批分页继续、外部篡改失败、旧Notes根不被读取/认领；
  - `test/primary_markdown_notes_page_test.dart`：搜索分页、显式目录授权、无旧Room兜底，并调整编辑器字段定位。
- 完整Flutter analyze/test、Android Gradle/JUnit/Robolectric/KAPT、Python全量、APK/签名、真机 SAF/覆盖安装：**NOT_RUN**（本环境缺 Flutter/Dart/Android SDK）。不使用其他提交的旧验收计数冒充本PR结果。
- `scripts/sync_content_sources.py` 自动同步新增原生产Kotlin文件；新测试写入现有同步白名单内的测试文件，不建第二份Host源码。

## 未完成及下一步

- **本轮只接普通 Notes**：旧 ContentLibrary/Router Memo/旧Todo/RSS等仍可能显示旧记录；需要在后续F0/F2/F3逐入口隔离，不能宣称全旧数据已隐藏。旧数据不进行物理清空。
- 文件 Notes 当前仍未提供完整的软删除墓碑、可重建私有全文/拼音索引和Router直连搜索；当前界面逐页文字搜索属于有界的明确用户操作。单目录2000项、版本256次及真实Provider外部编辑边界保留。
- 下一轮第一步：以该分支确切HEAD在具备Flutter3.35.7/Dart3.9.2/JDK17/Android SDK的环境运行新增Flutter/Android定向测试并修复；再完成新 Notes 软删除、Router检索投影和新记录备份/空工作区恢复。保留旧PR #114–#120不按迁移链整体合入。
