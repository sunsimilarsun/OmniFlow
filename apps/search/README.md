# OmniFlow Search — 独立 Android APK

Search 是 [九独立 APK 架构](../../docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md) 中的一个完整应用，可以独立安装和使用，没有必装 Core 或其他 OmniFlow 应用。本轮仅构建 Search；其余八个独立应用尚未在本轮开发或构建。

- 安装身份：`dev.omniflow.search`。Kotlin 源码暂保留 `dev.omniflow.omniflow` 包名，安装身份和应用沙箱与旧 Core 分离。
- 原生 Kotlin Android 工程，不依赖 FlutterEngine、WebView、Media3、ZIP 宿主或其他业务 APK。
- 搜索规则与外观设置归 Search 自己所有，不读取 Core 私有 DataStore，不自动读取、迁移或清理旧用户数据。
- 跨应用协作只在合同和客户端实现后通过明确、版本化的 Android IPC 提供；接口设计不等于业务端已经可用。

在仓库根目录执行 `powershell -File scripts/build_search.ps1` 或 `bash scripts/build_search.sh`。需要 Android SDK API 36、JDK 17 及 Gradle 构建配置指定的工具版本；可用 `GRADLE_BIN` 指定本地 Gradle。脚本执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`，输出目标为 `apps/search/app/build/outputs/apk/debug/app-debug.apk`。

**v0.22 的实际构建、测试、签名和设备验收边界见 [本地编译报告](../../docs/SEARCH_V022_LOCAL_BUILD_20261031.md)。** 输出路径或源码存在本身不表示编译或安装已经通过。

## 范围与路线

- [v0.22 集成源码与未验收项目](../../docs/SEARCH_V022_INTEGRATION_HANDOFF_20261031.md)：以该文档作为集成分支的阶段状态；不可混用此前 v0.21 已编译证据。

首批源码包括原生玻璃搜索、应用名称/包名/可用拼音、具备资格时的系统快捷方式、用户配置的 Activity 入口、按需授权的联系人/日程、搜索来源 CRUD、网页路由、系统设置与受限计算。

完整范围与验收依据：

- [Search 产品规格](../../docs/SEARCH_PRODUCT_SPEC_V1_20261030.md)。
- [统一功能台账](../../docs/FUNCTIONAL_BACKLOG_V1_20261030.md)。
- [Search S0—S6 执行计划](../../docs/SEARCH_S0_S6_EXECUTION_PLAN_V1_20261030.md)。
- [P0 首批源码交接](../../docs/SEARCH_INDEPENDENT_APK_P0_HANDOFF_20261030.md)：保留首次源码交接时的证据等级，后续执行结果见本轮报告。

Search v0.22.0-dev 已集成公开 App 搜索协议发现、一键入口目录、应用快捷方式选择器和中文联系人改进；其 Windows 本地 Debug APK/JUnit/Lint 结果已记录于 v0.22 构建报告，真实设备功能仍未验收。Notes/Todo/RSS 跨应用搜索、AI 交接、二维码和 OCR 等仍属后续阶段。单元测试和 APK 检查不替代设备上独立安装/启动、权限撤销、Shortcut Host 资格、真实系统查询、输入法、大字体和系统窗口模糊验收。

旧 Core + ZIP 代码是历史及过渡工程；根目录 Flutter bootstrap 和 Core 构建脚本不是本 Search 工程的构建入口。本地脚本不调用 GitHub Actions，远端操作遵守 [仓库授权约束](../../AGENTS.md)。

**搜索主窗口磨砂透明修复（源码候选）**：`0.22.1-dev+6` 为 `fix/search-frosted-transparent-window-20261031` 独立分支上的透明 Activity/系统模糊回退修复，参考 [窗口修改与设备验收清单](../../docs/SEARCH_FROSTED_WINDOW_20261031.md)。该分支尚未编译 APK 或完成真机验收，不能用旧的 v0.22 构建报告作为证明。

**最新视觉与效率候选（源码，未编译）**：`0.22.2-dev+7` 在 `feature/search-glass-consistency-efficiency-20261031` 统一主页、设置页、入口目录的透明磨砂背景与系统栏图标，增大触控区域，普通提示改为非模态，目录输入合并刷新；不引入新搜索能力。详见 [v0.22.2 UI 交接](../../docs/SEARCH_V0222_UI_CONSISTENCY_20261031.md)。本候选的 APK、Lint、JUnit、真机验收均 **NOT RUN**，不能引用历史 APK 作为本版产物。
