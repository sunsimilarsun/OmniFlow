# OmniFlow Search — 独立 Android APK

Search 是 [九独立 APK 架构](../../docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md) 中的一个完整应用，可以独立安装和使用，没有必装 Core 或其他 OmniFlow 应用。本轮仅构建 Search；其余八个独立应用尚未在本轮开发或构建。

- 安装身份：`dev.omniflow.search`。Kotlin 源码暂保留 `dev.omniflow.omniflow` 包名，安装身份和应用沙箱与旧 Core 分离。
- 原生 Kotlin Android 工程，不依赖 FlutterEngine、WebView、Media3、ZIP 宿主或其他业务 APK。
- 搜索规则与外观设置归 Search 自己所有，不读取 Core 私有 DataStore，不自动读取、迁移或清理旧用户数据。
- 跨应用协作只在合同和客户端实现后通过明确、版本化的 Android IPC 提供；接口设计不等于业务端已经可用。

在仓库根目录执行 `powershell -File scripts/build_search.ps1` 或 `bash scripts/build_search.sh`。需要 Android SDK API 36、JDK 17 及 Gradle 构建配置指定的工具版本；可用 `GRADLE_BIN` 指定本地 Gradle。脚本执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`，输出目标为 `apps/search/app/build/outputs/apk/debug/app-debug.apk`。

**实际构建、修复、测试、签名、产物与设备验收状态以 [本轮本地编译报告](../../docs/SEARCH_LOCAL_BUILD_20261030.md) 为准。** 输出路径或源码存在本身不表示编译或安装已经通过。

## 范围与路线

首批源码包括原生玻璃搜索、应用名称/包名/可用拼音、具备资格时的系统快捷方式、用户配置的 Activity 入口、按需授权的联系人/日程、搜索来源 CRUD、网页路由、系统设置与受限计算。

在 `feature/search-deeplink-shortcuts-20261030` 分支上新增 SearchEVO 式自定义 Deep Link 快捷入口：可按名称/别名搜索、固定 URI 一键打开、`{query}` 模板弹窗输入、从已安装应用选择目标包名；采用 package-limited `ACTION_VIEW`，不会改为任意应用接管。参见 [补充设计](../../docs/SEARCH_SHORTCUT_DEEPLINK_DESIGN_20261030.md)。该增强分支尚未做本轮编译或真机验收。

完整范围与验收依据：

- [Search 产品规格](../../docs/SEARCH_PRODUCT_SPEC_V1_20261030.md)。
- [统一功能台账](../../docs/FUNCTIONAL_BACKLOG_V1_20261030.md)。
- [Search S0—S6 执行计划](../../docs/SEARCH_S0_S6_EXECUTION_PLAN_V1_20261030.md)。
- [P0 首批源码交接](../../docs/SEARCH_INDEPENDENT_APK_P0_HANDOFF_20261030.md)：保留首次源码交接时的证据等级，后续执行结果见本轮报告。

Notes/Todo/RSS 跨应用搜索、AI 交接、应用内部搜索适配、二维码和 OCR 等按后续阶段实施。单元测试和 APK 检查不替代设备上独立安装/启动、权限撤销、Shortcut Host 资格、真实系统查询、输入法、大字体和系统窗口模糊验收。

旧 Core + ZIP 代码是历史及过渡工程；根目录 Flutter bootstrap 和 Core 构建脚本不是本 Search 工程的构建入口。本地脚本不调用 GitHub Actions，远端操作遵守 [仓库授权约束](../../AGENTS.md)。
