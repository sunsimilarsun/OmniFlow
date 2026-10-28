> **后续进展（2026-10-29）**：本文件是 R5 第一阶段记录；其中 Router→AI/Notes、Main→Home/Todo 的“尚未消除”指第一阶段时点。新分支已继续改造并将 Core 静态引用候选清零。请以 [R5 第二阶段代码与验收](MODULE_REFACTOR_R5_PORTS_20261029.md) 为准；仍未编译出 Core-only APK。


# OmniFlow R5 · Core 运行时解耦与隔离构建候选（2026-10-29）

> **状态：独立分支已有真实源码与定向测试，完整 Android/Flutter 编译未验收。Core-only APK 尚未生成。**
> 分支：refactor/r5-core-optional-feature-host-20261029；基线 R4 84ca59fc95571fab4db601b6c9324269d7ef9a7a。
> 不修改 main/B10，不创建可自动触发 Actions 的 PR，未运行 GitHub Actions；严格遵守 AGENTS.md。

## 1. 目标与实际实现

目标是只让 Core 依赖稳定接口，业务功能自管存储、后台任务、UI 和生命周期，而不是用一个 MainActivity 管理所有模块。保留现有完整版所有功能；模块停止/缺失不执行替代副作用。

### A. Notes / Todo / AI / Actions 原生桥接按需初始化

- 新增 Core 契约 native/android/WorkspaceFeatureBridge.kt（dispatch/close/onPermissionResult）与允许的具体模块 ID、类名及 MethodChannel 名称。允许列表来自构建期源码，不接受外部文件、URL 或用户输入的动态类名。
- WorkspaceFeatureHost.kt 初始化时仅安装四个轻量 MethodChannel handler；**首次真正收到该模块请求**才以允许列表的已有类装配业务桥。没有用户调用时不创建 Todo SQLite worker、Notes SAF worker、AI 草稿 worker、Actions worker。Media 同样按首次请求加载，但仍通过原 Core Router MethodChannel 入口。
- TodoBridge / ActionBridge / RouterAiDraftBridge / DocumentsWorkspaceBridge 都实现公共接口，提供二进制兼容原旧入口的 autoRegister=true 和由 Core 管理 handler 的 autoRegister=false 两种构造方式。@Keep 防止 R8 将反射构造器裁剪，核心无这些业务类的静态实例依赖。
- MainActivity 不再直接持有或实例化上述模块桥接；引擎退出时统一 close，权限回执仅发送给已装配 Todo（不为回执而启动业务模块）。
- 未安装、停用、ABI 不兼容、未确认的模块错误分开返回；绝不自动换另一个模块，也不静默删除用户文件。

**当前仍使用固定 allowlisted provider 类名，属于受控分包接口试点，不是可远程注入任意 APK/Dex 的通用插件机制。**

### B. Media 会话所有权从 Core 移出

- 原 MainActivity 中的 MediaPlaybackRuntime 快照、PlaybackSessionClient 连接/代际控制、Seek/Queue/ACK 与错误处理移入 native/android/MediaWorkspaceBridge.kt（Media owner）。
- Core 只保留 mediaSessionCommand / getMediaSessionSnapshot / openMediaSession 的协议转发；由 Media 自身负责控制器与连接释放。当前仍复用已有 MediaPlaybackService 和 Media3 执行链，不另造下载库。
- Browser 可使用 R4 已实现的明确第三方播放器选择：未安装内部 Media 时，不应该把 MX Player/VLC 视为内置 Media 的必需依赖；Browser 自身的旧 Media3 下载调用仍需 R6 专项拆分。

### C. Flutter Core-only 入口与完整版 UI 组合

- 新增 lib/src/workspace/full_workspace_pages.dart，将完整版的 AI、Todo、Actions、InfoHub、Media 组件 import/构造从 lib/main.dart 移到独立组合层，维持已有 WorkspaceLaunch / AI 草稿审批行为。
- lib/main.dart 仍是完整版本入口，延用原 WorkspaceBridge 与旧 UI 流程。
- 新增 lib/main_core.dart 和 lib/src/core/core_settings_page.dart：仅使用 Flutter SDK + ModuleCenterPage，提供原生快速搜索及模块中心入口，不 import 业务模块 Flutter 页面。
- 为 Core-only 页面新增 native MethodChannel openNativeRouter 与 test/core_only_entry_test.dart。

### D. 构建期模块清单与 Core-only 配置

- modules/build_profiles/full.json 明确 8 个内置模块；core.json 不包含可选模块。
- native/android/ModuleBuildProfile.kt 从 APK 受信任 assets 读取有界 build profile；旧版 APK 无 asset 时兼容内置全部模块，存在但损坏的配置拒绝声明安装成功。
- ModulePreferences / ModuleCatalog / module_center_page.dart 将“未安装”和“已安装但停用”区分，并拒绝为未安装模块启停。
- tools/module_build_profile.py 只接受合法 ID、匹配 catalog 且无重复的安装清单；通过原子、限额写入生成 omniflow/module_profile.json。
- Linux/Windows 完整版 Bootstrap 继续按旧路径生成完整版 APK，安装上述懒加载宿主、Media 桥和全模块 asset。
- tools/stage_core_profile.py 和 scripts/build_core_only.sh / build_core_only.ps1 提供**Core-only 隔离构建候选**，先验证源码归属和选中模块的编译依赖，再新建临时 Flutter Host、只复制 Core-owned 源码及资源、生成空模块 asset，最后进入 flutter build apk --target lib/main_core.dart。
- 若 Core 仍直接引用任何尚未包含的业务类型，preflight 返回非零并拒绝出包；**当前正是这种状态**，未生成 Core-only APK，不能称“Core 独立编译已完成”。

## 2. 已运行测试（与 GitHub 实际源码对应）

| 检查 | 执行结果 | 证据边界 |
| --- | --- | --- |
| Kotlin WorkspaceFeatureHost/WorkspaceFeatureBridge | **30/30 PASS** | 真正原 Kotlin 源码在本地 kotlinc 编译，使用最小 Android/MethodChannel 桩；两份 GitHub blob SHA 精确匹配。验证懒初始化、复用、停用/未安装、权限回执、Media 路由、关闭释放；不是 Android SDK 编译 |
| tools/test_module_boundary_guard.py | **12/12 PASS** | 精确 GitHub 脚本及测试源码 SHA 匹配的 Python unittest；修复一项测试夹具误将其他 Dart import 当作 Kotlin reflection blocker 的错误 |
| tools/test_module_build_profile.py | **9/9 PASS** | 精确 GitHub 发行脚本和测试源码 SHA 匹配，验证 full/core 独立清单、重复/未知模块、symlink、原子写入、可扩展数量 |
| tools/test_stage_core_profile.py | **4/4 PASS** | 精确 GitHub 源码和测试源码 SHA 匹配，伪 Flutter 生成 host，校验 Core 过滤、依赖失败拒绝和未声称 APK 生成 |
| GitHub 跨模块静态接线核查 | **12/12 PASS** | GitHub 当前源码逐文件回读；并非 Flutter/Android 运行检查 |

另有已提交但**未运行**的 Android JUnit/Robolectric tests（WorkspaceFeatureContractsTest、ModuleBuildProfileTest）与 Flutter widgets（core_only_entry_test、module_center_page_test），以及完整 Python 测试套件。

## 3. 当前仍然阻止真正 Core-only APK 的直接依赖

- **Core/MainActivity → AI**：captureWorkspaceLaunch 仍直接使用 RouterAiDraftStore.takeFreshAutomaticPermit。
- **Core/MainActivity → Todo**：todoItemIdFor 仍读取 TodoReminders.EXTRA_ITEM。
- **Core/MainActivity → Home**：updateHomeRss / updateHomeInfoCards / updateHomeFocusCards 仍引用 HomeSnapshotStore。
- **Core/RouterEntryActivity → AI**：Router AI 持久草稿创建仍引用 RouterAiDraftStore 与 RouterAiDraftFailure。
- **Core/RouterEntryActivity → Notes**：Share 文字/链接保存仍直接调用 FreshNoteCapture 和 DocumentsFailure。
- **Core/Flutter**：core.dart 目标独立，但其他被标记 Core 所有者的部分 Dart 页面/Service 可能仍 import 可选业务。必须以实际 flutter analyze + compile 继续确认编译闭包。
- **Browser → Media/Notes** 的直接下载/离线和文件保存调用仍在原浏览器中，属于后续 R6 独立分包的障碍。

**因此本轮没有声称 Core-only 成功构建，也没有修改模块状态为真正 installable 或交付 Split APK。**

## 4. 下轮工作与验收（按顺序）

1. 将 Router 的 AI 发送许可与分享保存改为可选模块提供的稳定 Port（缺失时明确提示，不能把写入未知状态变成功）；MainActivity 的 Home 快照、Todo Intent 常量改为 Core-owned 契约。
2. 核对完整 Core-only Python 依赖报告，删除其余直接引用，确保 Dart imports 与原生 Kotlin 名称闭包均不包含任何业务 owner。
3. 在有 Flutter 3.35.7 + Android SDK + JDK 17 的环境运行 scripts/build_core_only.sh 或 PowerShell 等价命令；记录真实版本、SHA、Flutter analyze/test、Gradle test、APK size、aapt/signer/manifest 及启动/重启结果。
4. 验证完整版仍可编译；实测跨模块 MethodChannel 首次调用、进程死亡、权限回执、Media 命令/ACK、Router AI 草稿、Notes SAF、Todo alarm、Action 审阅；特别注意使用 class name 反射的 Release R8 构造器保留。
5. Core-only 真实签名版本通过后再做 Browser/Media Gradle Split APK、Android PackageInstaller inherit 与系统确认；安装入口只留在 OmniFlow 内（网络、本地），暂不做文件管理器点击安装。
6. GitHub Actions 仍需用户对具体 SHA/workflow 单独明确授权，不能因“继续开发”自动触发。

**未验收：** Flutter analyze/test、Android Gradle/JUnit/Robolectric、正式或 Debug APK 编译/签名、系统模块安装、真实设备与升级。以上均明确 NOT_RUN。
