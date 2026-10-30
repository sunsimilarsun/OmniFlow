# OmniFlow Search — 独立 Android APK

Search 是 [九独立 APK 架构](../../docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md) 中的一个完整应用，可以独立安装和使用，没有必装 Core 或其他 OmniFlow 应用。本轮仅构建 Search；其余八个独立应用尚未在本轮开发或构建。

- 安装身份：`dev.omniflow.search`。Kotlin 源码暂保留 `dev.omniflow.omniflow` 包名，安装身份和应用沙箱与旧 Core 分离。
- 原生 Kotlin Android 工程，不依赖 FlutterEngine、WebView、Media3、ZIP 宿主或其他业务 APK。
- 搜索规则与外观设置归 Search 自己所有，不读取 Core 私有 DataStore，不自动读取、迁移或清理旧用户数据。
- 跨应用协作只在合同和客户端实现后通过明确、版本化的 Android IPC 提供；接口设计不等于业务端已经可用。

在仓库根目录执行 `powershell -File scripts/build_search.ps1` 或 `bash scripts/build_search.sh`。需要 Android SDK API 36、JDK 17 及 Gradle 构建配置指定的工具版本；可用 `GRADLE_BIN` 指定本地 Gradle。脚本执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`，输出目标为 `apps/search/app/build/outputs/apk/debug/app-debug.apk`。

**当前候选版本为 `0.1.2-p0+3`，本轮构建、修复、测试、签名与设备验收状态见 [一键目录本地构建报告](../../docs/SEARCH_CATALOG_LOCAL_BUILD_20261030.md)。** [选择器报告](../../docs/SEARCH_SHORTCUT_PICKER_LOCAL_BUILD_20261030.md) 和 [首版报告](../../docs/SEARCH_LOCAL_BUILD_20261030.md) 保留此前证据；输出路径或源码存在本身不表示安装已验收。

## 范围与路线

首批源码包括原生玻璃搜索、应用名称/包名/可用拼音、具备资格时的系统快捷方式、用户配置的 Activity 入口、按需授权的联系人/日程、搜索来源 CRUD、网页路由、系统设置与受限计算。

### 一键添加目录（2026-10-30，待本地编译与真机验收）

Search 设置的**首选添加流程**现改为“从入口目录点击添加”。不要求用户先填写包名、Activity 或 URL：

- **搜索引擎目录**：Google、Bing、百度、DuckDuckGo、B站、知乎、YouTube、GitHub、维基百科、Google 地图。搜索或切换分类后点击“添加”，已有来源标记“已添加”，不重复生成规则。
- **已安装应用**：读取 Android `MAIN/LAUNCHER` 公开入口；一键保存实际包名与 exported Activity 组件。此功能添加 App 启动入口，而不是对其隐藏页面进行逆向访问。
- **App 功能候选**：支付宝扫一扫/付款码和微信扫一扫以社区 URI **候选**显示，必须先确认设备上有公开处理器，再让用户试运行并自行确认真实功能正常；**不是官方稳定性保证**。目标不存在/不可公开解析时不可添加。
- **App 自行创建入口**：现有 `ACTION_CREATE_SHORTCUT` 选择器保留。用户选择已安装应用返回的可执行快捷方式，再确认保存。
- 原三个手动编辑入口移入“高级自定义”；新目录仍保存为原 `NativeRouteStore` 规则，与原有搜索、备份、排序共用同一套接口。未改默认 Launcher，也不申请 `QUERY_ALL_PACKAGES`。

**源代码已写入独立功能分支，不等同已编译或经过设备验证。** [实现与验收说明](../../docs/SEARCH_ONE_CLICK_CATALOG_P0_20261030.md)。

### 应用快捷方式选择器（第二种方案，代码候选）

- Search → 设置 → **从应用选择快捷方式（无需默认桌面）**。系统只列出声明了 `ACTION_CREATE_SHORTCUT` 且公开可用的应用，用户在目标 App 内选择功能，返回 Search 确认名称后保存。
- 所选入口使用 Search 私有记录，按名称参与统一搜索；点击前重查身份与 Intent。可从设置中删除，不创建桌面图标，也不需要系统 Shortcut Host 权限。
- 旧式可执行 `EXTRA_SHORTCUT_INTENT` 会经过包名、URI、参数、序列化回读验证。仅返回现代 Launcher 专用结果或未公开创建入口的 App 无法通过此模式导入；原公开 Activity、Deep Link 可作为备选。
- 已选快捷方式**不包含在规则 JSON 导出中**，且应用当前 `allowBackup=false`，卸载 Search 将丢失这类记录；后续如加入明确备份需单独设计安全导出协议。
- 初始源码交接与设备场景见 [实施与设备验收](../../docs/SEARCH_APP_SHORTCUT_PICKER_P0_20261030.md)，后续本地编译证据见 [本轮构建报告](../../docs/SEARCH_SHORTCUT_PICKER_LOCAL_BUILD_20261030.md)；真实目标 App 的选择、保存、搜索和启动仍需设备验收。

### 2026-10-30 P0 定向修复（独立分支，尚未设备验收）

- **中文联系人**：在 Search 设置手动开启“联系人搜索”并授权 `READ_CONTACTS`，支持单个汉字（例如“张”）和完整/部分中文姓名检索。优先通过本机 Contacts Provider 按姓名查询，按联系人 ID 去重，并使用有界的姓名子串条件兼容部分 ROM；未授权时不扫描个人数据，不缓存通讯录到磁盘。
- **App 快捷入口**：具有系统 Shortcut Host 资格时继续显示应用发布的动态、预设、固定快捷方式。普通独立 Search 无法自动获得该资格，因此新增**可配置的 App 直达链接**（自定义 scheme 或 HTTPS App Link，指定目标 App 包名）作为无宿主权限的路径，保留已有公开 Activity 入口。入口可用性取决于目标 App 是否公开该功能，不能保证所有应用均可直达。
- 设置路径：Search → 设置 → **新增 App 直达链接（无需桌面权限）**，填写显示名称、目标 App 包名和真实的直达 URI。示例 `demoapp://open/scan` 仅用于格式说明，**不是微信或支付宝实际可用的 URI**。用户配置的直达入口可按中文名称搜索，不自动注入未验证的第三方 URL。
- 本次源码改动不等同 APK 已再次成功编译或真实手机已测试；详见 [修复交接](../../docs/SEARCH_CONTACT_SHORTCUT_P0_20261030.md)。

完整范围与验收依据：

- [Search 产品规格](../../docs/SEARCH_PRODUCT_SPEC_V1_20261030.md)。
- [统一功能台账](../../docs/FUNCTIONAL_BACKLOG_V1_20261030.md)。
- [Search S0—S6 执行计划](../../docs/SEARCH_S0_S6_EXECUTION_PLAN_V1_20261030.md)。
- [P0 首批源码交接](../../docs/SEARCH_INDEPENDENT_APK_P0_HANDOFF_20261030.md)：保留首次源码交接时的证据等级，后续执行结果见本轮报告。

应用内部搜索已新增 Android 标准 ACTION_SEARCH / SearchableInfo 的公开入口发现与关键词交接，仍需真机验证；不保证扫描到所有第三方私有搜索页面。Notes/Todo/RSS 跨应用搜索、AI 交接、二维码和 OCR 等按后续阶段实施。单元测试和 APK 检查不替代设备上独立安装/启动、权限撤销、Shortcut Host 资格、真实系统查询、输入法、大字体和系统窗口模糊验收。

旧 Core + ZIP 代码是历史及过渡工程；根目录 Flutter bootstrap 和 Core 构建脚本不是本 Search 工程的构建入口。本地脚本不调用 GitHub Actions，远端操作遵守 [仓库授权约束](../../AGENTS.md)。
