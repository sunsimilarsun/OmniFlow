# OmniFlow R5 · Core 独立化依赖收口（2026-10-29）

**分支**：refactor/r5-core-ports-dependency-closure-20261029  
**基线**：refactor/r5-core-optional-feature-host-20261029（09aac73689b4e76f2d71b6d8bd2421f4f703990a）  
**当前状态**：后续本地复核已完成 Core-only APK 编译及签名/DEX 隔离检查，完整版原生编译和自动测试通过；**尚未进行真机启动或功能验收**。验证分支为 `codex/r5-build-review-20261029`，基于 `b4b4d7827d6d82210974e9c15f45cd74ee2fd4c4`；未触发 GitHub Actions、未创建 PR、未修改 B10/main。下方原阶段的“未运行”记录保留为历史，不覆盖本节的新证据。

## 0. 后续实际本地验证（2026-10-29）

使用既有 Flutter 3.35.7 / Dart 3.9.2、JDK 17 与 Android SDK，独立工作树 `C:/Users/sun/.codex/worktrees/omniflow-r5-review-20261029/OmniFlow`。原主目录的 `analysis_options.yaml` 未提交改动与生成目录均保留。没有修改业务 Dart/Kotlin、包名、版本或根 `pubspec.lock`。

| 验证 | 实测结果 |
| --- | --- |
| Flutter 全套 | 669/669 通过 |
| Android/JUnit | 75 个测试类、427/427 通过，0 跳过；Android 资源测试启用 |
| Python | 352 项登记，340 通过，12 项因平台/权限跳过，0 失败/错误 |
| 静态守卫 | 15/15 通过 |
| 完整版分析 | 0 error、0 warning；60 种 info，工具重复输出为 120 行 |
| Core 分析 | 所有 staged lib：0 error、0 warning、3 info |
| Core 编译 | `flutter build apk --debug --target lib/main_core.dart` 成功 |
| Core 实际 APK | 76 份 Core 源码逐字节一致；DEX 可选业务实现与 Media3/Room/OkHttp 类均为 0；安装清单仅含 Core 入口/服务 |
| 签名 | Core v2 验证通过，Debug 证书 SHA-256 为 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713` |

修复内容：Core staging 在 Windows 解析 `flutter.bat`，按实际 Core imports 从已锁依赖固定 `shared_preferences` / `flutter_secure_storage`；清理生成模板的无效测试/lint 引用，补 Main 玻璃主题、独立工作区任务栈和 Launcher 查询。Core 编译限定内存/并发，避免与完整版验证争用资源。完整分析排除生成目录；原有测试改验实际 Port/组件契约，并恢复滚动夹具、已删 Room 测试内的纯文件夹具与 Android 测试运行器，保留拒绝旧 RPC 前零 IO 的断言。

本地证据位于 `build/review-20261029/`：`flutter-summary.json`、`android-summary.json`、`python-final.log`、`guards-final.json`、`core-apk-inspection.json` 及构建/签名日志。最终交付目录为 `D:/Android/Builds/OmniFlow-r5-review-20261029/`，其中 `build-info.json` 绑定最终提交与两份 APK 的 SHA-256。两包均为同包名的 Debug 测试候选，在设备上相互覆盖；完整版用于功能测试，Core 用于验证缺失模块边界。

未做设备安装、SAF Provider、外部 App、后台媒体、权限变化与真实 API 验收。Split 安装器及本地/网络安装 UI 仍未实现。本轮未调用 Actions，未创建云端工件或 Release，不能把本地路径当作已验证的云端下载交付。

## 1. 变更与真实调用链

### Router → AI（可选模块）

- Core 新增 OptionalFeaturePorts.kt / RouterAiDraftPort：仅签名内置、固定 allowlist 的实现能被调用；不接受网络/外部 className，不使用 DexClassLoader，也不在 Router 首帧初始化 AI。
- AI 模块新增 RouterAiDraftPortAdapter.kt，实际存储仍走 RouterAiDraftStore。Router 的显式 AI 点击调用 createApprovedDraft，保留 grantAutomatic=true 和仅进程内、30 秒、单次消费的自动发送许可。MainActivity 使用同一 Port consumeFreshPermit；仅返回 true 才向 Flutter 发送 aiAutoSendAllowed。
- AI 缺失、停用、类不可用、存储失败时均不自行发送消息。Router 仍保留原文/明确错误，未生成假 draft ID；MainActivity 的 Intent 本身绝不能授权自动发送。

### Router → Notes（可选模块）

- Core 新增 RouterNoteCapturePort，Notes 新增 RouterNoteCaptureAdapter.kt。
- 用户确认分享后，Router 复用当前 share-UUID、createdAt、title、text、webLink；业务模块沿用 FreshNoteCapture.webBody / FreshNoteCapture.save 和 DocumentsWorkspace 的 file-primary commit 回执，未创建备用数据库/影子写入路径。
- 原 WRITE_UNCERTAIN、STATE_NOT_SAVED、PRIMARY_PENDING_CONFLICT 的人工复核保留同一个身份和同一份输入。不安装 Notes 时明确提示，不偷偷改用旧内容库或第三方笔记应用。

### Core → Home / Todo（可选模块）

- HomeSnapshotStore 的三种 UI 投影（RSS、InfoCards、FocusCards）迁移到 HomeProjectionPortAdapter。MainActivity 仅请求 HomeProjectionPort；Home 不在当前构建/已停用时跳过**纯显示镜像**，RSS 与 Todo 的各自主数据仍由业务模块管理。模块类损坏等情况返回明确错误，不声称写入成功。
- TodoReminders.EXTRA_ITEM 的字符串保持 "dev.omniflow.todos.ITEM_ID"，字面值移到 Core 的 WorkspaceIntentContracts，Todo 复用它。
- NativeLocalSearch 额外解除 Core → NativeTodoSuggestions / TodoStore / TodoReminders 的直接引用。搜索用户主动输入后才通过 NativeTodoSearchPort 获取 Todo 候选；未安装 Todo 返回 module_not_installed，其他应用、联系人、日历搜索不受影响。打开 Todo 时必须重新验证模块存在和 UUID。

### Core 公共内容规则与文件存储归属

- 新增 CoreTextPolicy.kt（仅纯 Unicode/UUID/SHA-256）；Notes ContentContract 委托相同实现，且保持原 ContentRejected 业务错误类型；S00 文件账本直接调用 CoreTextPolicy，避免 Core 依赖 Notes 的完整 ContentContract。
- 将 Notes 专属 DocumentsWorkspace / DocumentsPickerActivity / WorkspaceGroupArchive / WorkspaceGroupCandidate / WorkspaceGroupPolicy / WorkspaceGroupProtocol 的所有权归还 Notes。Core 保留纯 S00 SAF 文件账本契约，不在 Core-only 阶段编入 Notes 文件业务实现。
- 全功能 RouterSettings、系统权限/规则编辑页面及 AndroidRouter（依赖 RSS DTO）归为 full_shell，不进入仅含 Core 的 Dart 构建。
- Linux/Windows 完整版 Bootstrap 加入四个 Port Adapter 和 Core Port 源码；native/android/content 目录仍由已有 sync_content_sources.py 负责增量同步，保证完整版保留既有功能。

## 2. Core-only 构建前核对

核对 GitHub 实际分支树、modules/source_owners.json、catalog、build_profiles、core 源码文件内容，不采用旧会话中的文件假设。

| 检查 | 本轮证据 |
| --- | --- |
| GitHub 生产源归属 | 263 / 263 有唯一所有者；无漏登、陈旧路径或未知模块 |
| Core 内容 | 76 个生产源，未引入 187 个非 Core 文件（full_shell 9 + 各业务模块 178） |
| Kotlin 直接依赖候选 | 检查 33 个 Core Kotlin 源，与可选模块的文件名和 120 个可选 Kotlin 文件的顶层声明比较；去掉注释/字符串后 **0 项候选** |
| Dart 跨模块 import 候选 | 已按 Core Flutter import 与所有者检查；业务页面改归 full_shell 后 **0 项候选** |
| Core 构建配置 | core.json 的 installedModules=[]；full.json 为 8 个当前内置模块 |
| Android 必需资源 | 无障碍服务 XML、描述文本和 Router 玻璃主题三项在 GitHub 树中存在 |
| GitHub Actions | 工作流仍只有 workflow_dispatch；无 push / PR / schedule 自动触发 |

**方法边界**：以上是 GitHub 源码只读扫描与源文件归属校验，和 tools/module_boundary_guard.py 中声明的依赖扫描原则相同；并**非**在完整本地工作树运行了 Python --require-isolated，也不意味着 Kotlin 类型检查 / Flutter analyze / Android Gradle 已通过。Kotlin 的反射 allowlist 字符串不构成编译依赖，静态扫描会忽略字符串和注释。显式 Kotlin 二进制 ABI、生成 Manifest、Gradle 依赖闭包、R8 构造器仍须实际构建核验。

## 3. 已执行的 JVM 定向验证

- 使用与 GitHub blob SHA **30d80d1ca23f7b4b3a28c405ab101a981c9ef5d6** 完全一致的 CoreTextPolicy.kt，在本地 kotlinc 编译并运行 16/16 项断言，覆盖 Unicode、SHA-256、UUID、无效代理项。
- 使用与 GitHub blob SHA **5de55f2810773b7d952b022e12c8d17a8e3b2991** 完全一致的 OptionalFeaturePorts.kt，在最小 Android Context / CancellationSignal 和已知 provider 桩环境编译并执行 12/12 项断言，覆盖模块缺失、停用、允许的调用及 Home/Todo 可选返回。
- Kotlin 的 Android 桩运行不是 Android Gradle、实际 Android Framework、Flutter 或真机验收。旧 R5 阶段此前的测试记录不能代替此分支重新执行的全量回归。

**新增尚未执行的测试源码**：

- CoreTextPolicyChecks.kt + CoreTextPolicyTest.kt：对照真实 ContentContract 的哈希、Unicode 和 UUID 行为。
- OptionalFeaturePortsTest.kt：Android/Robolectric 端验证反射 ABI 和 AI 单次发送许可。
- tools/test_module_boundary_guard.py：新增 Kotlin 顶层非文件名类型扫描用例。
- tools/test_r5_optional_ports_wiring.py：在真实仓库执行 Core 依赖归属、Bootstrap、Home/Todo 缺失保护和 AI/Notes 流程检查。

## 4. 遗留风险与下一步

1. **Core-only 已完成本地 Debug 编译，设备验收待做**：本节第 0 部分记录实际分析、Manifest、DEX 和 APK 签名证据。尚未验证设备启动、Release/R8 或动态模块安装。
2. **完整版自动测试已通过，真机流程待回归**：校验 Router AI 草稿一次性许可、同身份 Notes 不确定回执复核、Home 投影、Todo 搜索及跳转、权限撤销与 Activity/Flutter 重启。
3. **Split APK 安装仍未实现**：当前 build_profiles 是签名 APK 的内置归属，不会自动检测之后独立安装的 Split APK。未来必须以 PackageManager 的 splitNames/签名/版本码及 PackageInstaller 回执为准，并处理当前进程类加载器刷新。
4. **Browser→Media/Notes**：浏览器内部媒体离线复用和 Reader 文件保存仍有直接依赖，需下一批 R6 解耦。
5. **旧存储代码**：Notes 拥有的历史编解码/候选副本仍可进一步审查删减；本轮不破坏现有文件写入与回执。

**结论边界**：现在可以报告本地 Core APK 编译成功及本节列出的自动验证结果，仍不能称“Browser 模块已可选安装”“Android 设备已通过”或“完整功能已回归”。GitHub Actions 必须获得针对具体提交与工作流的新授权。
