# OmniFlow 模块化重构 · R0 第一切片（2026-10-28）

> **工程状态：独立 Draft 候选；仅首个模块垂直切片。**
> 基线：PR #123 head `488b057786c5ee862aa887916a607ecbf1e89695`（依赖 PR #122 → #121 → B10）。不直接修改 `main` 或集成分支，不接入旧 Room/SQLite 迁移。以实际源码和对应提交的运行证据为准。

## 0. 决策

- **核心 App 不可停用：** Kotlin `RouterEntryActivity`、明确指定 App 的路由、用户设置、原生/Flutter 工作区接入与基础文件访问。
- **内置模块**按实际入口/生命周期逐个开放启停；停止初始化不是卸载代码，也不立即减少 APK 大小。
- **独立安装扩展**仅作为后续交付策略；GitHub APK 没有 Play Feature Delivery 的按需安装能力。**没有实现动态下载/注入 DEX、SO、APK，也没有宣称独立卸载。**
- **没有任何旧数据要迁移**；可删除旧 API、格式和迁移包。禁止因模块停用隐式删除用户 Documents、下载/缓存或凭据。
- 第一轮必须做**真实入口阻断**，不允许只有按钮、没有执行保障的“假开关”。

## 1. 已接线的真实功能

唯一原生 `ModuleCatalog.kt` 提供 8 个静态、内置模块描述、能力集合、是否可停用及状态序列化；`ModulePreferences.kt` 仅保存可停用模块的停用 ID（`omniflow_modules_v1`）。`ModuleCatalog` 不包含 Core，未知 ID 默认不可用；空首启所有内置能力保持开启，**没有读取旧业务数据**。

| 模块 | 当前启停状态 | 原因 |
| --- | --- | --- |
| Browser | **可关闭/重开** | 入口和页面均完成显式守卫 |
| Media | 固定启用 | 下载、播放服务和持久任务尚未逐条审计 |
| RSS/Info | 固定启用 | 首页快照、订阅刷新和 Reader 依赖尚未全部解耦 |
| Notes | 固定启用 | 新文件主链处于独立 PR，需等完整 CRUD/备份/引用 |
| Todo | 固定启用 | 本地 Alarm / Widget / Home 联动需先梳理 |
| AI | 固定启用 | AI 进行中请求、Router 草稿、回执需先有完整停用定义 |
| Home | 固定启用 | 系统默认 HOME 角色不能仅靠开关禁用 |
| Actions | 固定启用 | 动作中心与 AI/用户审核依赖尚未整理 |

真实 Browser 禁用路径：

1. 在 Flutter 设置中进入“模块中心”，使用唯一 Browser 开关；`getModuleStates`/`setModuleEnabled` 调用原生 MethodChannel，Flutter 不保留第二份状态。
2. 原生持久化仅接受 **已登记且 `canDisable`** 的模块；拒绝未知、不可停用及缺少布尔状态；持久化失败返回非成功状态，Flutter 主动重新读取核对。
3. Router 使用“内置浏览器”规则时明确报错、保留当前操作，不自动切换目标 App。用户指定第三方 App 的路由完全不变。
4. Home 的 Browser 入口明确提示禁用。工作区直接打开 Browser、RSS 文章进入内置 Reader 均返回 `MODULE_DISABLED`；RSS 基础摘要不受影响。
5. `BrowserActivity` 在 `onCreate`、`onNewIntent`、`onResume` 重查开关；禁用后不创建新的 WebView，恢复已有 Browser task 时主动退出。**不因为停用 Browser 就取消 Media3 已提交的下载任务**。

切换开关没有模块安装/卸载、文件清理或旧数据迁移副作用。

## 2. 代码路径

| 职责 | 源码 |
| --- | --- |
| 模块声明 / 可用性策略 | `native/android/ModuleCatalog.kt` |
| 原生唯一状态存储 | `native/android/ModulePreferences.kt` |
| Flutter 模块管理页面 / 统一通道 | `lib/src/modules/module_center_page.dart` |
| 设置入口 | `lib/src/pages/router_settings_page.dart` |
| 原生桥接 / 浏览器入口 | `native/android/MainActivity.kt` |
| Router 实际禁用拦截 | `native/android/RouterEntryActivity.kt` |
| Home 实际禁用拦截 | `native/android/OmniHomeActivity.kt` |
| Browser Activity 生命周期守卫 | `native/android/BrowserActivity.kt` |
| 生成 Host 同步 | `scripts/bootstrap.sh`、`scripts/bootstrap.ps1` |
| 测试源码 | `native/android/test/ModuleCatalogChecks.kt`、`ModuleCatalogTest.kt`、`ModulePreferencesTest.kt`、`test/module_center_page_test.dart` |

**不得直接修改构建生成的 `android/` 目录**；这两份 Bootstrap 都必须复制新原生模块和测试文件。

## 3. 测试 / 尚未验证

- **已运行**：精确对应 GitHub `ModuleCatalog.kt` blob 的 Kotlin 编译+独立策略检查，**31/31 PASS**（唯一 ID、能力、禁用、重复、未知/锁定模块、恢复、序列化）。本地 `git hash-object` 与 GitHub blob 一致。
- **已运行（独立桩，不是 Android 实机）**：精确对应 GitHub `ModulePreferences.kt` blob 与 Android `Context`/`SharedPreferences` 最小接口桩，持久化/重复写/错误模块/模拟 commit 失败等 **12/12 PASS**。这只是逻辑编译及桩检查。
- **已提交、未运行**：Robolectric `ModulePreferencesTest`、JUnit `ModuleCatalogTest`、Flutter 模块中心 widget 测试。
- **未运行**：`flutter analyze`、`flutter test`、完整 Android Gradle、真实 Activity/Reader/Router/UI 测试、Python 全套守卫、APK、签名、覆盖安装和真机生命周期。没有 Flutter SDK / Android SDK 的当前执行环境不能推断这些已通过。
- **待真机核对**：Browser 开关在 Home/Router/Reader/历史浏览器任务中的实际表现；WebView 销毁；使用第三方规则时是否完全无干扰；关闭状态是否跨进程重启保持；Provider/系统 HOME 角色与媒体下载独立运行。

## 4. 下一阶段必须按顺序完成

1. **R0 验证/修复**：在具备 Flutter 3.35.7、JDK17、Android SDK 的环境中执行主测试集并修正实际编译/生命周期错误；通过后才合入集成分支。
2. **R1 技术债清理**：按实际引用图删除旧 Room B05 业务模型/桥接、旧邮件停用通道、Room→SAF 迁移与 S01–S09 历史兼容设施；只保留新数据所需 SAF 安全写入、冲突处理、备份恢复。每次删除确认构建与业务切片不回归。
3. **R2 接入下一模块**：先将 AI 与 RSS 独立初始化和停用语义清楚（尤其进行中任务与持久数据），再开放可停用开关；Todo/Home/Media 因系统服务和长期任务按专项门禁。缺少完整门禁时必须继续锁定。
4. **R3 交付选项**：完整 APK 与可配置产品变体（构建期排除代码）先行。仅在明确 Google Play AAB 或多 APK 安装策略、安全签名与 IPC 后，再评估真正按需安装。不要建设未经验证的运行时代码注入器。

旧 PR #114–#120 的迁移功能不作为下一轮必合依赖；旧业务数据兼容不作为验收门槛。仍需保障**新建**用户文件的写入安全、冲突回滚/核对、真实备份和恢复。 
