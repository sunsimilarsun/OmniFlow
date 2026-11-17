# OmniFlow Search — 独立 Android APK

Search 是 [九独立 APK 架构](../../docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md) 中的一个完整应用，可以独立安装和使用，没有必装 Core 或其他 OmniFlow 应用。本轮仅构建 Search；其余八个独立应用尚未在本轮开发或构建。

- 安装身份：`dev.omniflow.search`。Kotlin 源码暂保留 `dev.omniflow.omniflow` 包名，安装身份和应用沙箱与旧 Core 分离。
- 原生 Kotlin Android 工程，不依赖 FlutterEngine、WebView、Media3、ZIP 宿主或其他业务 APK。
- 搜索规则与外观设置归 Search 自己所有，不读取 Core 私有 DataStore，不自动读取、迁移或清理旧用户数据。
- 跨应用协作只在合同和客户端实现后通过明确、版本化的 Android IPC 提供；接口设计不等于业务端已经可用。

在仓库根目录执行 `powershell -File scripts/build_search.ps1` 或 `bash scripts/build_search.sh`。需要 Android SDK API 36、JDK 17 及 Gradle 构建配置指定的工具版本；可用 `GRADLE_BIN` 指定本地 Gradle。脚本执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`，输出目标为 `apps/search/app/build/outputs/apk/debug/app-debug.apk`。

**v0.22.6 的实际构建、修正、测试、签名和设备验收边界见 [本地编译报告](../../docs/SEARCH_V0226_LOCAL_BUILD_20261031.md)。** 输出路径或源码存在本身不表示编译或安装已经通过。

## 当前候选 0.26.20-dev（versionCode 39）

- 设置 → **高级 Intent、Shell 与配置导入**：编辑 Action、Data、MIME、目标包/组件、Category、flags 和基本类型参数，也可粘贴 Intent URI。导入只生成预览；选择条目后才保存，保存不执行。
- Shell 入口支持 `am start` 的启动参数，选择普通应用身份或 Root；不是通用脚本终端。Root 仍须由设备授权。执行有超时、输出上限和页面取消，命令返回成功不表示第三方业务已完成。
- 设置 → **自定义快捷动作区**：添加、改名、隐藏、排序工具/应用/已保存入口，逐项更换图片或文字图标。空搜索显示动作条，长按进入管理；输入查询时隐藏，配置和图片不进入检索任务。新增备份分区保留引用和顺序，恢复不会执行动作。
- 搜索菜单或动作区 → **扫一扫**：内置 Camera2 相机与本地 ZXing 解码，也可选择图片。点击开始扫码时请求相机权限；识别后显示内容，用户再选择搜索、复制或打开网页。无后置相机也能选图。
- 搜索菜单或动作区 → **分词选词**：主动读取剪贴板或输入文本，本地 ICU 中文分词、按字切分、词块选择/合并，按原文顺序组合后搜索或复制。不会在打开页面时自动读取剪贴板。
- 高级规则使用 schemaVersion 3，普通规则仍可导出版本 2；新备份格式 3 继续读取旧备份。原始图片文件名、外部应用权限或数据不能通过第三方配置凭空恢复。
- 本地验证与 APK 证据位于此次交付的构建目录；源码具备功能不等于所有厂商相机、Root 管理器或第三方 Activity 都已真机验收。GitHub Actions 未获本轮授权。

## 历史候选 0.26.12-dev（versionCode 31）

- 所有应用统一使用“快捷入口”列表：优先展示系统快捷方式和应用公开的静态声明，按应用隔离。
- 特殊入口通过独立 JSON 候选导入，按包名出现在对应应用菜单；单击打开，长按才保存并参与直接搜索。
- 菜单不再自动注入支付宝、微信专用候选，已有保存项保留。标准来源独立加载，慢查询不遮住其他已返回入口。
- 参见 [快捷入口导入接口](../../docs/SEARCH_APP_SHORTCUT_IMPORT.md) 与 [统一列表验证](../../docs/SEARCH_STANDARD_SHORTCUT_LIST_20261109.md)。

## 历史候选 0.26.11-dev（versionCode 30）

- 应用结果的“快捷入口”列表补入该应用已有但尚未保存的内置功能方案，例如支付宝扫一扫、付款码。
- 单击按指定应用打开，长按保存后可直接搜索；相同目标复用已有名称和别名，已停用项不会被自动恢复。
- 内置社区方案保留未验证来源标记，仍需在具体应用版本上确认。参见 [功能入口列表修正与验证](../../docs/SEARCH_APP_FUNCTION_LIST_20261109.md)。

## 历史候选 0.26.10-dev（versionCode 29）

- 应用搜索结果增加“快捷入口”按钮，按当前应用读取系统快捷方式、可公开执行的静态声明和已有保存入口。
- 点击入口直接执行；长按添加到快捷入口，保存后可直接搜索。已有入口去重，应用卡片的单击与长按行为保留。
- 列表按需后台加载，离开页面或改变查询后旧操作失效。参见 [应用快捷入口交互与验证](../../docs/SEARCH_APP_SHORTCUT_MENU_20261109.md)。

## 历史候选 0.26.9-dev（versionCode 28）

- 标准应用搜索从实验发现接入主搜索：输入关键词后，通过“在应用中搜索”选择实际公开搜索接口的应用。
- 标准搜索独立加载并缓存，不阻塞首批本地结果；点击时重新核验目标、隐藏偏好和当前查询。
- 特殊 App URI 沿用 JSON 候选导入和试运行确认，不新增逐应用配置页。参见 [导入格式](../../docs/SEARCH_APP_SEARCH_IMPORT.md) 与 [本轮验证](../../docs/SEARCH_STANDARD_APP_SEARCH_20261109.md)。

## 历史候选 0.26.8-dev（versionCode 27）

- 支付宝扫一扫等已保存入口支持功能词、常用缩写和原有别名；未保存时提供带查询条件的目录试用提示。
- 常用功能展示应用可见性、可用状态与方案来源，试运行和保存后的打开使用同一指定应用；返回确认后才保存。
- 试运行支持恢复已停用规则并保留用户配置；应用内搜索继续核对实际关键词结果。详见 [常用入口优化与验证](../../docs/SEARCH_COMMON_ACTIONS_20261109.md)。

## 历史候选 0.26.7-dev（versionCode 26）

- 权限管理统一到单一不透明页面，旧入口转发后结束，避免重复授权界面及下层页面透出。
- 默认助手与 Root 显示实际检查状态；延续按需授权与固定身份验证，不因进入页面自动申请权限。
- 原因、状态同步、快捷方式实现参考与验收边界见 [权限页修复报告](../../docs/SEARCH_PERMISSION_SYNC_20261109.md)。

## 历史候选 0.26.6-dev（versionCode 25）

- 应用和已保存入口先显示，系统快捷方式、联系人、日程随后补齐；慢来源独立超时，旧结果不可误操作。
- 搜索页不展示授权按钮；设置中的授权操作直达对应系统流程，返回后重新读取真实状态。
- 添加入口默认展示常用候选与已保存项，“实验发现”手动触发广泛本机扫描；社区方案继续先试运行再确认保存。
- 已完整继承此前交付的 0.26.5 UI、独立设置任务与图标设置。改动、验证及真机边界见 [核心体验优化报告](../../docs/SEARCH_CORE_EXPERIENCE_20261109.md)。

## 历史版本 0.25.4-dev（versionCode 18）

- 首页分类文字共用一块毛玻璃背景。空查询直接展示入口卡片，省去“快捷入口 / 已保存”标题行。
- 发现页的“设备功能”包含系统快捷方式、应用创建器和相机等公开动作。“静态声明”来自应用安装包。助手或桌面具备系统访问资格时，可把系统快捷方式添加到清单；打开时仍由 Android 核验资格和目标 ID。

- 紧凑分类、滑动切换、默认来源选择与 R8 构建延续自 0.25.2。输入 `@来源名 关键词` 可定向提交。重名时需使用唯一别名。
- 应用内搜索支持标准 Android 搜索和包名限定的适配规则。发现页可用自选关键词试运行，返回后确认、复测或停用。高级管理可导入、导出自定义候选。详见[适配规则格式](../../docs/SEARCH_S1_S2_APP_SEARCH_ADAPTERS_20261031.md)。
- 多词拼音先匹配完整应用名，再与分词结果合并排序。自定义 Deep Link 支持固定地址或点击后输入参数，保留目标绑定及旧结果复验。
- 本地运行 `scripts/build_search.ps1` 验证 Debug，运行 `scripts/build_search_performance.ps1` 验证优化包。实际第三方应用是否接收关键词，需在相应应用版本上确认。

## 历史候选 v0.23.1-dev / versionCode 13

本候选整合 `672789ff` 的 v0.22.7 UI/U1–U3 成果与 `cdda74e3` 的 v0.23 透明组件、助手资格和完整快捷目录，避免从旧 main 开发的权限分支覆盖较新的 UI 与数据安全修复。

- Search 任务从最近任务列表排除；桌面、助手或分享重新进入统一回主搜索页，普通重新打开从空查询开始。
- 权限、文件选择器、快捷方式创建等正常返回保留原页面；配置重建保留当前查询和筛选。
- 搜索窗口保持透明，局部模糊只覆盖具体组件；权限页和完整快捷目录统一玻璃控件，底部菜单支持短屏滚动。
- 最新可见发布 APK 仍是 v0.22.6。本候选未生成 APK，未完成 Android Gradle/JUnit/Lint 或真机验收；GitHub Actions 未运行。

详见 [入口行为、发布版/Demo 对照与验收报告](../../docs/SEARCH_V0231_ENTRY_UI_REVIEW_20261103.md)。具备本地构建与设备后，可执行 `python3 tools/verify_search_launch_on_device.py --serial DEVICE_SERIAL` 检查实际入口行为；它不替代权限回调、输入法和视觉验收。

## 范围与路线

- [v0.22 集成源码与未验收项目](../../docs/SEARCH_V022_INTEGRATION_HANDOFF_20261031.md)：以该文档作为集成分支的阶段状态；不可混用此前 v0.21 已编译证据。

首批源码包括原生玻璃搜索、应用名称/包名/可用拼音、具备资格时的系统快捷方式、用户配置的 Activity 入口、按需授权的联系人/日程、搜索来源 CRUD、网页路由、系统设置与受限计算。

在 `feature/search-deeplink-shortcuts-20261030` 分支上新增 SearchEVO 式自定义 Deep Link 快捷入口：可按名称/别名搜索、固定 URI 一键打开、`{query}` 模板弹窗输入、从已安装应用选择目标包名；采用 package-limited `ACTION_VIEW`，不会改为任意应用接管。参见 [补充设计](../../docs/SEARCH_SHORTCUT_DEEPLINK_DESIGN_20261030.md)。该增强分支尚未做本轮编译或真机验收。

完整范围与验收依据：

- [Search 产品规格](../../docs/SEARCH_PRODUCT_SPEC_V1_20261030.md)。
- [统一功能台账](../../docs/FUNCTIONAL_BACKLOG_V1_20261030.md)。
- [Search S0—S6 执行计划](../../docs/SEARCH_S0_S6_EXECUTION_PLAN_V1_20261030.md)。
- [P0 首批源码交接](../../docs/SEARCH_INDEPENDENT_APK_P0_HANDOFF_20261030.md)：保留首次源码交接时的证据等级，后续执行结果见本轮报告。

Search v0.22.0-dev 已集成公开 App 搜索协议发现、一键入口目录、应用快捷方式选择器和中文联系人改进；其 Windows 本地 Debug APK/JUnit/Lint 结果已记录于 v0.22 构建报告，真实设备功能仍未验收。Notes/Todo/RSS 跨应用搜索、AI 交接、二维码和 OCR 等仍属后续阶段。单元测试和 APK 检查不替代设备上独立安装/启动、权限撤销、Shortcut Host 资格、真实系统查询、输入法、大字体和系统窗口模糊验收。

旧 Core + ZIP 代码是历史及过渡工程；根目录 Flutter bootstrap 和 Core 构建脚本不是本 Search 工程的构建入口。本地脚本不调用 GitHub Actions，远端操作遵守 [仓库授权约束](../../AGENTS.md)。

**搜索主窗口磨砂透明修复（源码候选）**：`0.22.1-dev+6` 为 `fix/search-frosted-transparent-window-20261031` 独立分支上的透明 Activity/系统模糊回退修复，参考 [窗口修改与设备验收清单](../../docs/SEARCH_FROSTED_WINDOW_20261031.md)。该分支尚未编译 APK 或完成真机验收，不能用旧的 v0.22 构建报告作为证明。

**历史视觉与效率候选（源码，未编译）**：`0.22.2-dev+7` 在 `feature/search-glass-consistency-efficiency-20261031` 统一主页、设置页、入口目录的透明磨砂背景与系统栏图标，增大触控区域，普通提示改为非模态，目录输入合并刷新；不引入新搜索能力。详见 [v0.22.2 UI 交接](../../docs/SEARCH_V0222_UI_CONSISTENCY_20261031.md)。本候选的 APK、Lint、JUnit、真机验收均 **NOT RUN**，不能引用历史 APK 作为本版产物。

## v0.22.3-dev 来源管理闪退修复候选

用户反馈 v0.22.2-dev 点击“搜索来源与快捷入口”后可能闪退。为避免将未做过真机验收的全屏跨窗口模糊叠加到管理页，v0.22.3-dev+8 将设置页及入口目录改为稳定的独立窗口（保留玻璃按钮、输入框、卡片），主搜索窗仍透明磨砂；补上 OEM 控件异常隔离和不丢配置的安全恢复页面。**真机崩溃堆栈尚未取得，本轮 APK 未编译，不能宣称已修复完成。**

详见 [启动闪退修复与 Windows 验收](../../docs/SEARCH_SETTINGS_CRASH_HOTFIX_20261031.md)。不要通过清除应用存储或卸载来解决闪退，以免丢失独立 Search 的来源和快捷方式配置。

## v0.22.4-dev U1 紧凑来源管理（源码候选）

从已验证能进入菜单的 `0.22.3-dev` Hotfix 分支继续开发；不重新引入不稳定的 Settings/Catalog 全屏透明模糊。来源管理使用统一紧凑行、启停开关与右侧“更多”菜单；规则仍可设默认、显隐 Dock、编辑、上移下移和删除；已选择快捷方式保留单独安全存储。名称/别名/包名筛选仅作用于显示，不修改规则 JSON 与原始顺序。

候选版本 `0.22.4-dev+9`，分支 `feature/search-u1-compact-source-manager-20261031`。参见 [U1 交接与 Windows 验收](../../docs/SEARCH_U1_COMPACT_SOURCE_MANAGER_20261031.md)。**本轮源码已提交但 Android 编译、JUnit、Lint、APK 打包及真机验收尚未执行，不能把旧版构建结果视为本版结果。** GitHub Actions 保持逐次人工授权。

## v0.22.5-dev U2 · 分页来源管理与原子保存（源码候选）

在 U1 紧凑来源列表上新增 24 条/批的来源与入口目录分页，首屏不再直接创建全部匹配条目。设置页变更通过同步 `NativeRouteStore.update` 和稳定规则 ID 进行无冲突合并：保留其他页面新增/修改的不同来源，针对同规则冲突、陈旧排序和整份覆盖拒绝静默写入。保存后的刷新优先保留筛选框焦点及滚动位置。主窗口的透明毛玻璃以及 Settings/Catalog 的 SafePage 稳定窗口继续保持不变。

本轮候选版本 `0.22.5-dev+10`，分支 `feature/search-u2-paged-atomic-rules-20261031`，完整验收见 [U2 交接](../../docs/SEARCH_U2_PAGED_ATOMIC_SOURCES_20261031.md)。**这份源码尚未在 Windows/Android 构建、运行 JUnit、Lint、真机或签名验收；并非已经发布 APK。** 未触发 GitHub Actions，未合入 main。

## v0.22.6-dev U3 · 数据安全与回归验收（源码候选）

以 U2 的来源分批展示与同步规则存储为基线，新增明确的 `REPLACE_ALL`/`REORDER` 严格快照比较，修复整份 JSON 导入只修改一条规则时可能误做局部合并的问题；重复选择相同应用快捷动作不再新增相同记录，删除前要求已保存快捷入口身份完全一致；规则文件执行类型校验，损坏恢复前先保存原始 JSON 到私有隔离槽且必须由用户确认。所有规则和已选择快捷动作仍归独立 Search 所有，SafePage 稳定窗口和 Dock 即搜交互保持。

候选分支：`feature/search-u3-data-safety-regression-20261031`，版本 `0.22.6-dev+11`。请参阅 [U3 数据安全回归与 Windows 真机验收](../../docs/SEARCH_U3_DATA_SAFETY_REGRESSION_20261031.md)。**本候选尚未执行 Android Gradle/JUnit/Lint、生成/签名 APK 或完成真实设备覆盖升级；不能沿用旧版本的通过结论。** 未运行 GitHub Actions、未合并 main。

## v0.22.7-dev · Demo / 实际 UI 双向对齐（源码候选）

以真正发布并通过 **Windows 本地编译** 的 `codex/search-v0226-build-20261031` 为基线，而不是落后于其快捷方式保存回执修复的原 U3 分支。新版本 `0.22.7-dev+12` 将用户提供的 `OmniFlow_Search_UI_v0.21_Direct_Search_Glass.html` 作为视觉参考：主搜索页补充本机优先辅助信息和结果类别标签、匹配数量标题；来源统一管理页增加三类真实统计与横向筛选、入口目录采用相同玻璃 Chips；Search 菜单采用原生玻璃底部面板，厂商不支持时回退平台菜单。保留主 Search 透明 Frosted / Settings-Catalog 安全 SafePage 窗口、持久默认来源、Dock 点击即搜和原有存储安全。

**演示也同步调整**：不把浏览器原型的历史记录/常用应用/虚构 Shortcut 当作 Android 已实现功能；快捷入口不作为 Dock 搜索来源；默认来源无效时不静默切换。更新的 HTML 单文件在对话中提供，仓库内的 [v0.22.7 视觉/功能对齐记录](../../docs/SEARCH_V0227_UI_DEMO_PARITY_20261031.md) 描述变更及 Windows 验收步骤。**本版本源码尚未进行 Android Gradle、完整 JUnit、Lint、APK 构建、签名或真机验收。** GitHub Actions 没有运行，main 未变更。

## v0.22.8-dev · S1/S2 应用内搜索适配器（源码候选）

继续保留 Search 现有的标准 `ACTION_SEARCH` / `SearchableInfo` 发现。新增数据驱动的 **包名限定 HTTPS 搜索模板适配库**（`app_search_adapters_v1.json`），四个初始条目仅是 **需真机试运行的候选**，即使 App 已对 VIEW URL 提供处理器，也不算已验证搜索；已安装应用是否出现在查询结果受 Android 包可见性影响。自定义模板可通过 Search 设置页手动导入/导出完整 JSON，独立保存，不改变已启用来源和快捷方式。

新版来源目录新增“公开入口证据、未检测到或不可见”的差异诊断；用户可主动尝试包名限定链接，必须确实在目标 App 看到测试词的搜索结果后才确认添加。失败时不会静默切换 App 或浏览器。入口目录容量上限扩至 400 个候选，正式持久来源上限保持 200。主页面 Frosted、设置/目录 SafePage、v0.22.7 视觉和 U1-U3 数据安全机制继续保留。

**S1/S2 源码候选版本 `0.22.8-dev+13`，分支 `feature/search-s1-s2-app-adapters-20261031`。** 详见 [完整设计与 Windows 验收](../../docs/SEARCH_S1_S2_APP_SEARCH_ADAPTERS_20261031.md)。本版本尚未进行 Android Gradle/JUnit/Lint、本地 APK 打包或真机验收；不可沿用已发布 v0.22.6 的通过结论。未调用 GitHub Actions，也未修改 main。
## v0.22.9-dev · 搜索界面磨砂精修（Windows 本地测试包）

搜索主页、结果、Dock、主菜单和两个管理页面统一了日夜配色、点击反馈与大字体布局。主窗口保留系统模糊及回退，SafePage 保持不透明。参见[界面变更与验证记录](../../docs/SEARCH_V0229_GLASS_20261031.md)。
