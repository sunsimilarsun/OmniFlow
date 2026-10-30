# OmniFlow

Android 本地优先的信息助手。当前架构采用**九个独立 APK**：Search、Browser、Media、Notes、Todo、RSS、AI、Home、Actions。每个应用拥有自己的安装身份、数据与生命周期，可以独立安装和使用；没有必装 Core 或 Search 宿主。应用间协作通过明确、版本化的 Android IPC 按需提供。

**本轮只构建 OmniFlow Search。** `apps/search/` 是原生 Kotlin Android 工程，安装包名为 `dev.omniflow.search`，拥有自己的搜索规则、设置和权限。其他八个独立应用尚未在本轮开发或构建；仓库中的旧业务源码和历史 APK/ZIP 记录不代表它们已经完成独立交付。

- [九独立 APK 架构规范](docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md)：应用边界、安装身份、数据所有权和 IPC 约束。
- [Search 产品规格](docs/SEARCH_PRODUCT_SPEC_V1_20261030.md)：功能范围与行为要求。
- [统一功能台账](docs/FUNCTIONAL_BACKLOG_V1_20261030.md)：九个应用的功能归属、优先级与交付边界。
- [Search S0—S6 执行计划](docs/SEARCH_S0_S6_EXECUTION_PLAN_V1_20261030.md)：当前 Search 优先实施路线及各阶段退出条件。
- [Search 一键目录本地构建报告](docs/SEARCH_CATALOG_LOCAL_BUILD_20261030.md)：一键添加目录、已有修复整合及本轮产物与检查结果。
- [Search 快捷方式选择器构建报告](docs/SEARCH_SHORTCUT_PICKER_LOCAL_BUILD_20261030.md)：保留应用选择器和确认恢复的上一轮证据。
- [Search 首版编译与修复报告](docs/SEARCH_LOCAL_BUILD_20261030.md)：保留首次独立 APK 构建证据。
- [架构入口](docs/ARCHITECTURE.md)、[路线入口](docs/ROADMAP.md)、[Search 工程说明](apps/search/README.md)。

在仓库根目录执行 `powershell -File scripts/build_search.ps1` 或 `bash scripts/build_search.sh`。构建需要 JDK 17、Android SDK API 36 及工程配置要求的 Gradle；脚本执行 Search 的本地单元测试和 Debug APK 构建。输出路径为 `apps/search/app/build/outputs/apk/debug/app-debug.apk`，实际执行结果和签名信息见本轮报告。

Search 当前源码提供原生搜索界面、应用和可用快捷方式查询、按需授权的联系人/日程、搜索来源配置、网页跳转、系统设置与计算。跨应用业务搜索、AI、二维码与 OCR 等按规格后续推进；编译或自动测试不能替代设备安装、权限、输入法、模糊效果和真实系统查询验收。

GitHub Actions 受 [AGENTS.md](AGENTS.md) 的逐次明确授权约束。本地构建不调用 Actions；上传、PR 和合并前仍需核对工作流触发条件。

<details>
<summary>历史 Core + ZIP 路线与过渡源码</summary>

旧 Core 14 搜索、同签名 ZIP 模块宿主、独立模块验证 APK 和 Split 实验保留在仓库中供追溯。它们不再是九独立应用的交付路线，也不是 Search 的必装依赖。

- [Core 14 原生综合搜索](docs/SEARCH_SURFACE_20261030.md)。
- [Core 13 浏览器兼容修复](docs/CORE_BROWSER_COMPATIBILITY_20261029.md)。
- [历史 Core 基线](docs/CORE_BASELINE_20261029.md)。
- [历史 ZIP 浏览器交付](docs/ZIP_ONLY_BROWSER_20261029.md)。

旧 `scripts/build_core_only.ps1`、`scripts/build_browser_zip.ps1` 及根目录 Flutter bootstrap 服务于这些过渡工程，不作为当前独立 Search 的构建入口。旧版数据不自动读取、迁移或清理。

</details>
