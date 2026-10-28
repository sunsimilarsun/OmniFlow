# OmniFlow Notes R5 — 文件笔记模块交接（2026-10-29）

**开发分支**：refactor/notes-file-primary-closure-20261029
**R5 基线 SHA**：b4b4d7827d6d82210974e9c15f45cd74ee2fd4c4
**状态**：已提交 Notes 源码和测试；**未执行 Android Gradle / Robolectric / Flutter / APK / 真机验收；没有生成独立 Notes Split APK**。
**范围限制**：仅 Notes 所有者生产源码、Notes 测试和本文件；不修改 Core、其他模块、main、Actions workflow；不创建 PR，不触发 Actions。

## 1. 事实基线和所有权

开始时 main 为 ad958d2057d249be4ba738ac8f72ac4609b65bfb。已核查 AGENTS.md、modules/source_owners.json、modules/catalog.json、R4/R5 拆分文档和 S00 协议。R5 现有 DocumentsWorkspace / DocumentsWorkspaceBridge / PrimaryMarkdownNotesPage / FreshNoteCapture 已按需完成 Notes/Fresh 内的全新 Markdown 创建、文件回读、版本更新、标签和归档、中文 Unicode 字面分页搜索；业务主路径不使用旧 Room。

本轮没有引入第二套 SAF 写入器。仍通过 Notes DocumentsWorkspace 中原有 create-only 和 SHA-256 完整回读路径执行。旧 S01/S00 源码暂未删除以免误伤现有共享文件语义，但新增能力绝不使用 Room 迁移入口。

## 2. 本轮实际实现

### A. 备份与恢复

- WorkspaceGroupArchive.kt 中新增 FreshNotesBackupArchive 格式 omniflow.fresh-notes-backup.v1：固定 manifest.txt 和 Notes/Fresh 成员；完整 SHA-256、确定性 ZIP/STORED、CRC 和重编码、路径/重复条目/文件大小检查；拦截显著的 Cookie、Authorization、Bearer、API Key、token URL 形式。**该筛查不能保证找出所有可能的凭据**。
- exportFreshNotesBackup：仅导出新 Notes/Fresh 的所有有效 Markdown 历史版本和 commit marker；每版执行哈希、格式和关系/引用完整性检查，检测孤儿和外部未合入工作副本。真正将 ZIP 写入 Backups，并读取完整文件验证。
- listFreshNotesBackups：扫描当前 Backups 中符合严格 SHA 名称的新版 ZIP 并核对内容，区分有效/无效。
- restoreFreshNotesBackup：显式确认、完整前置校验，只有新的空 Notes/Fresh 或相同恢复意图的安全断点才允许 create-only 恢复；逐个文件回读、重构完整 commit 链、核对 ZIP，并重新成为可读/可检索的 file-primary 笔记。绝不截断、覆盖或删除目标中其他 Documents 文件。
- 手工恢复流程：旧工作区导出 ZIP → 用户手动复制 ZIP 到新工作区 Backups → 通过 Android SAF 授权新工作区 → Flutter 选择 ZIP 并确认恢复 → 重新读取/搜索。尚无应用内 ZIP 导入 picker。
- 允许显式切换 fresh-only 工作区，但当其他模块已保存状态或任何未完成写入/恢复存在时拒绝。切换仅清除旧工作区的 Notes 轻量提示缓存，不删除其文件。
- ZIP 限额：最多 32 MiB、1800 成员、单 Markdown 不超过 6 MiB。附件和含非空 source_links / relations 的笔记不声称可以完整备份，遇到这类范围直接拒绝。

### B. 外部编辑

- 原本版本化 Markdown+marker 是真正权威历史，修改它会破坏 SHA。为防止外部编辑器覆写权威文件，本轮按用户主动操作创建 **稳定、用户可修改的 Markdown 工作副本** Notes/Fresh/note-UUID-external.md。
- Notes Bridge 通过 ACTION_EDIT chooser 及短期单文件 content:// 读写授权向外部编辑器开放工作副本；不会授权整个工作区、未安装编辑器失败时保留副本。
- inspectExternalPrimaryNote 比较当前 commit SHA、历史可信前置信息与外部 SHA/正文。Flutter 显示内外正文对比，用户取消时两份原文保留。
- 用户确认后 importExternalPrimaryNote 以期望 revision、commit SHA 和外部文件 SHA 调用既有 updatePrimaryNote 创建新版本，再次读取外部副本以发现并发改动；不对工作副本原位截断、无静默合并。
- 外部编辑仅支持修改正文，frontmatter 修改会被识别为不受支持的元数据冲突而拒绝。**不等于稳定权威 Markdown 的安全原位双向同步**，真实 Provider 不提供通用 CAS。

### C. UI 与测试源码

- Flutter Notes 页新增：备份/恢复/显式工作区切换；外部编辑器打开、正文冲突预览和用户确认合入。修复恢复后被 busy 状态挡住的刷新问题。
- 扩展 native/android/test/DocumentsWorkspaceRecoveryTest.kt：新建/修改/ZIP/恢复/搜索模拟闭环、跨两个模拟 SAF tree、非空目录防覆盖、未知写入结果、外部编辑成功和错误元数据/并发哈希；均只是**已提交测试源码**。
- 新增 native/android/test/FreshNotesBackupArchiveTest.kt：固定 ZIP、凭据/路径/损坏检查。扩展 test/primary_markdown_notes_page_test.dart：导出确认和外部编辑确认交互；均**未执行**。
- **本轮唯一实际运行的自动检查**：本地 kotlinc/JVM 对从生产 ZIP 实现提取的独立对象执行冒烟，结果 PASS，覆盖字节往返、重复编码、UTF-8、损坏、危险路径、凭据和 token URL 检查。这不是完整 GitHub Kotlin 工程编译，也不代表上述 JUnit / Flutter 测试运行通过。

## 3. 遗留问题与真实验收状态

1. Notes 尚未构建为独立安装的 Android Split APK / Flutter 可拆分业务包。R5 可选反射 Port 和源码归属不证明运行时安装成功；Core、Browser、RSS、AI 在 Notes 缺失时的真实启动、生命周期与返回码需独立设备测试。
2. 尚未实现笔记删除及按修改时间跨分页全局排序、附件备份、应用内 ZIP 导入、完整可重建私有索引和冲突中心。现有归档和逐页 Unicode 搜索不能冒充这些能力。
3. 外部编辑依赖安全工作副本和人工确认；真实跨进程/进程死亡/权限撤销与外部编辑器兼容性需要实机验收。因缺跨进程 CAS，任何读后并发写仍可能发生。
4. 32 MiB ZIP 和2000 SAF目录条目限制意味着较大工作区目前无法全量备份；拒绝不完整成功优先于生成误导性成功收据。
5. 本轮新增 Kotlin/Flutter 测试全部 NOT_RUN；当前执行环境缺 Flutter、Dart 和 Android SDK，不能承诺通过编译、APK 或真机。
6. 备份只能验证目前支持的正文/标签、归档/时间和完整历史；未支持附件和引用的内容会被拒绝；对所有潜在密钥不能作完备自动识别保证。

## 4. Core owner 统一接口请求

**不修改 Core 契约；仅申请统一登记**：
- 现有 notes.edit、notes.search 需要明确能力版本与错误回执；
- 新增建议动作 notes.create、notes.read、notes.open、notes.external.inspect、notes.external.import、notes.backup.export、notes.backup.list、notes.backup.restore；待实现真正删除后再登记 notes.delete；
- Browser/RSS 经用户确认提供标题、来源链接和正文，调用可选 Notes Port；AI 经逐笔记授权读取指定 ID，Todo 只携带可选引用。不允许其他模块直接引用 Notes 类、SAF URI 或创建第二套存储器；
- Core 统一登记协议版本、幂等身份、SHA/commit/授权回执及错误分类。现有 Core S00 workspace.v1 端口禁止将旧迁移候选声明为 file_primary，Notes 的新业务回执不可未经协调强行复用它；
- 在 SDK/设备齐全环境验收 Core-only、Core+Notes 的真实 APK、Flutter 入口闭包、按需启动、组件缺失回执、PackageInstaller 安装/卸载、SAF 权限回收，不以静态所有权检查替代。

## 5. 下一步逐项执行

先运行定向 Android/JUnit/Robolectric 和 Flutter widget/analyze，修复所有编译与断言问题；再在真实 DocumentsProvider 下完成：新建→杀进程→重启读取→编辑→中文搜索→外部编辑→冲突确认→导出 ZIP→新 SAF 工作区恢复→回读和重新搜索。补测撤权、空间不足、重复提交、写入结果不确定、独立 Notes 缺失。最后补删除、排序、附件及 Core 能力接线。

**不得因上述代码已提交就声称完整闭环已通过。** 后续任何 GitHub Actions 必须再次获得用户的具体明确授权。
