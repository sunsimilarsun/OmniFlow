# OmniFlow

Android 本地优先的信息助手。当前架构采用**九个独立 APK**：Search、Browser、Media、Notes、Todo、RSS、AI、Home、Actions。每个应用拥有自己的安装身份、数据与生命周期，可以独立安装和使用；没有必装 Core 或 Search 宿主。应用间协作通过明确、版本化的 Android IPC 按需提供。

## 九应用候选

本分支以 `f7048e05` 为起点。Search、Browser 和 Media 沿用原有工程并加入增量，另外六个工程提供各自的首批离线功能。下表描述候选源码范围。版本号相同也不能据此判断是否可覆盖安装。

| Android 工程 | 版本 / 代码 | 本分支可验证的范围 |
| --- | --- | --- |
| [Search](apps/search/) | 0.26.26-dev / 45 | SR002 累计修复。来源失效时保留输入，手动选择只重试一次，不改默认来源 |
| [Browser](apps/browser/) | 0.5.5-dev / 17 | 保留原有浏览、标签、收藏、历史和媒体交接，新增阅读摘录预览与 JSON 导出 |
| [Media](apps/media/) | 0.5.3-dev / 13 | 保留原播放器、保存与队列，完善进度调节和无障碍操作。两段合成试听素材仅供 Debug 使用 |
| [Notes](apps/notes/) | 0.2.0-dev / 2 | 本地 Markdown 笔记、检索与回收站，摘录文件须预览确认并防止重复导入 |
| [Todo](apps/todo/) | 0.1.0-dev / 1 | 本地任务、日期安排、完成与撤销 |
| [RSS](apps/rss/) | 0.1.0-dev / 1 | 读取内置 RSS 和 Atom 样例，检索、阅读与收藏。未接入在线更新 |
| [AI](apps/ai/) | 0.1.0-dev / 1 | 管理提示词模板和草稿，填写变量并预览、导出。未接入在线模型 |
| [Home](apps/home/) | 0.1.0-dev / 1 | 分组、快捷卡和收藏，预览与恢复布局。目标不可用时保留卡片并提示 |
| [Actions](apps/actions/) | 0.1.0-dev / 1 | 编排本地文本处理步骤，预览差异，确认替换或分享 |

**先试界面**　[九款离线网页的源码和使用方法](Demo/standalone/README.md)独立存放。从仓库根目录运行 `python3 Demo/standalone/build.py`，再打开 `Demo/standalone/build/index.html`。网页中的模拟功能不计入原生实现。

**本地检查 Android**　保留完整仓库目录，按应用分别导入 Gradle 工程。构建使用 Gradle 8.13、JDK 17 和 Android SDK 36。Actions 的单元测试还需要 JDK 21。以下命令从仓库根目录运行，可将 `notes` 替换为表中任一工程的目录名。

```sh
gradle -p apps/notes -Pandroid.useAndroidX=true :app:testDebugUnitTest
```

Notes 读取 `native/android/content/` 中的六份笔记策略源码，测试样例只放在自己的测试资源目录。其余旧版 Core、模块和实验工程保持原状。这些 Kotlin 试用工程保留各自的启动入口，不改变架构文档中的后续技术路线。

Browser 的统一播放器和资源列表需要配套 Media。Media 构建还会读取仓库中的 `native/android/`，复制工程时需保留该目录。下方各版交付报告记录当时的构建和测试范围。

- [九独立 APK 架构规范](docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md)：应用边界、安装身份、数据所有权和 IPC 约束。
- [Search 产品规格](docs/SEARCH_PRODUCT_SPEC_V1_20261030.md)：功能范围与行为要求。
- [统一功能台账](docs/FUNCTIONAL_BACKLOG_V1_20261030.md)：九个应用的功能归属、优先级与交付边界。
- [Search S0—S6 执行计划](docs/SEARCH_S0_S6_EXECUTION_PLAN_V1_20261030.md)：当前 Search 优先实施路线及各阶段退出条件。
- [Search 本地编译与修复报告](docs/SEARCH_LOCAL_BUILD_20261030.md)：本轮源码、构建、测试、产物和未验收项以此报告为准。
- [Browser 完整功能设计](docs/BROWSER_FUNCTIONAL_DESIGN.md)：当前功能、操作流程、数据边界、21 项台账对照和后续设计建议。
- [Browser 0.3.1 动态媒体修正报告](docs/BROWSER_BLOB_DISCOVERY_20261110.md)：网页内部地址反馈、短时动态补扫、已核验资源优先与本地 APK。
- [Browser 0.3.0 媒体核验与合并交付报告](docs/BROWSER_MEDIA_DISCOVERY_20261110.md)：自动有限核验、名称/清晰度展示、主清单与音轨归组、配套 Media 合并导出及上一版 APK。
- [Browser 0.2.0 完善与构建报告](docs/BROWSER_PRODUCT_COMPLETION_20261110.md)：首页、统一设置、会话恢复、收藏管理及上一版本地优化 APK 的验证与交付记录。
- [Browser 0.1.2 手势与 Lint 报告](docs/BROWSER_BAR_GESTURES_LINT_20261109.md)、[上一版本地编译报告](docs/BROWSER_LOCAL_BUILD_20261109.md)、[Browser 工程与构建入口](apps/browser/README.md)：独立浏览器的本地验证与安装包交付记录，真机未验收。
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
