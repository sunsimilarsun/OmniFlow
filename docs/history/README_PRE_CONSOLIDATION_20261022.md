<!-- Historical snapshot before 2026-10-22 repository consolidation. Do not use as current feature status. -->

# 当前统一设计入口（2026-10-22）

> **阅读最新产品规划请优先使用 [OmniFlow 产品与技术总体设计](docs/OMNIFLOW_MASTER_DESIGN_20261022.md) 和 [B4 媒体交付/验收规格](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)。**
> 下方保留历史版本 README 和阶段记录，部分“开发中/未实现”结论对应旧时间点，不作为 2026-10-22 的最新状态。
> 当前 main 已具备 B3.2b 嗅探与播放，用户已有真机成功案例；B4.0b [PR #22](https://github.com/sunsimilarsun/OmniFlow/pull/22)、B4.1 [PR #23](https://github.com/sunsimilarsun/OmniFlow/pull/23) **均未合并 main**，后台下载与断网播放尚须真机验收。

---

## 最新进度 · B3.2b 已合并，B4.0b 持久下载候选

- **已合并 main：** 原生 Router、内置 WebView、Adblock、HTML5/网络媒体嗅探、深度识别、Media3 独立播放、手动换源与 128 MiB LRU 临时播放缓存。实际媒体嗅探和播放已有用户真机成功反馈。
- **开发 PR #22：** 媒体「保存并播放」与下载管理、独立持久化 Media3 下载缓存、下载中播放、进度/暂停/恢复/重试/删除。仅用户确认后创建保存任务；下载和保存媒体播放按 URL 复用经筛选的 UA / HTTPS Origin Referer。
- **仍需验证：** PR #22 Debug/Profile CI、MP4/HLS 真机下载与离线回看；HLS 分片若需要特殊防盗链头仍可能失败，未做完整下载硬配额、媒体转码、系统重启自动调度或 AI 自动操作。
- [B4.0b 整合规格](docs/MEDIA_B40B_INTEGRATION.md) · [路线图](docs/ROADMAP.md)。

---

# OmniFlow — Android 交互路由与原生浏览器

> **当前主线：P0–B3.2b + B4.0a 已合并，B4.0b 是独立 PR #22，待 CI 及实机下载验收；不是正式发布版本。**
> 应用版本字段仍为 `0.3.0+9`，不能将它误认为 B2.1 的独立正式版本号。

## 当前架构

- **单 APK、唯一原生 Router 搜索入口**：Kotlin `RouterEntryActivity` 直接显示搜索 UI，Flutter 不参与 Router 首帧。
- **按需设置工作空间**：Flutter `MainActivity` 只显示规则、权限、无障碍等设置，不保留第二套 Flutter Router UI。
- **按需原生浏览器**：Kotlin `BrowserActivity` 独立文档任务和 WebView；B1 支持标签、历史、HTML5 全屏与确认下载；B2.0 支持保守过滤和正文阅读；B2.1 支持 HTTPS/TXT 订阅及 ABP 规则子集。
- **搜索与数据**：URL/别名/指定 App 路由和 JSON 规则管理仍在，目标 App 启动失败直接报错，不自动回退。旧 SearchEvo ZIP 备份导入入口和专用页面已移除，后续需另立迁移方案。
- **媒体 B3（已合并）**：Kotlin WebView 请求与 HTML5 媒体候选检测、独立 Media3 播放器；尚待真机播放验收。
- **B4.0a（已合并）**：独立播放器接入按需 128 MiB LRU 临时缓存，支持播放时缓存和重复播放复用；**不是永久下载或离线媒体库**。
- **尚未验证/实现**：真实设备启动 median/P90、主要网站兼容及订阅误拦截尚待验收；持久下载、完整边下边播和 AI 操作尚未实现。

参见 [主线集成与验收记录](docs/MAINLINE_INTEGRATION_20261021.md)、[路线图](docs/ROADMAP.md)、[B3 媒体](docs/MEDIA_B3_MINIMAL.md)、[B4.0a 临时缓存](docs/MEDIA_B4_CACHE.md)。

---

# 历史开发记录（下述“开发分支”“Draft”“尚未实现”等描述仅指当时阶段）

## B1 原生内置浏览器（开发分支，待真机验收）

浏览器现采用独立的 Kotlin `BrowserActivity` 和 Android System WebView；只有 Router 规则选择“内置浏览器”时才按需创建浏览器。支持 HTTP(S) 地址栏、前进后退、刷新、最多 8 个标签、最近 100 条历史、HTML5 全屏视频和确认后提交系统下载。浏览器工作空间在 Android 最近任务中独立显示，桌面图标始终只打开轻量原生 Router。

原先的 Flutter `BrowserPage` 和 `flutter_inappwebview` 插件已移除；Flutter 仅承载暂时保留的规则设置。B1 **尚未实现**广告拦截、清洗阅读、媒体嗅探、边下边播，这些按 B2—B4 阶段推进。B1 细节与验收见 [原生浏览器 B1 文档](docs/NATIVE_BROWSER_B1.md)，本分支未合并主分支，也未完成真机验证。

---

## P0.7 交互简化（2026-10-21，待真机验收）

唯一 Router 搜索界面使用 Kotlin 原生窗口。**搜索框右侧移除独立「搜索」按钮**；从输入法按搜索键或点击底部来源快捷按钮执行搜索，右侧仅保留设置入口。

**当前不提供 SearchEvo 备份 ZIP 导入**。来源管理页已移除该入口和导入页面；已有规则和 OmniFlow JSON 导入/导出维持不变。SearchEvo 备份迁移改列后续低优先级可选能力，见 [后续路线图](docs/ROADMAP.md)。此前版本的 SearchEvo 说明属于历史记录，不代表当前界面仍可使用该功能。

本轮仍在 Draft PR 中，CI 和真机验收状态以对应 PR 为准。

---

## B2.0 浏览器净化与阅读（开发分支，待真机验收）

独立的 Kotlin Browser 已新增「净化」菜单：内置**离线广告域名拦截**、保守的广告位隐藏、逐站点关闭/开启及拦截数展示；点击“提取正文/对话”可打开纯文字阅读层，支持字号调整、选取和复制。清洗不启动额外引擎，也不进入 Router 冷启动链路。

这属于可测试的基础过滤能力，**尚不等同于完整 EasyList 规则、全部网页广告屏蔽、图片/音视频清洗或媒体嗅探**。详情、范围和验收见 [B2.0 规格](docs/NATIVE_BROWSER_B2.md)。B2.1/B2.2 扩展过滤与内容清洗，B3/B4 才做媒体嗅探与缓存播放。

---

## B2.1 Adblock 规则订阅（开发分支）

原生浏览器「净化 → 管理 Adblock 订阅」支持 HTTPS 订阅和本地 TXT，最多 5 条，提供启停、更新、删除及规则统计。常用 ABP 域名、例外和基础元素规则会在后台编译；不支持的复杂规则会明确跳过。规则匹配不进入桌面 Router 冷启动路径。

单文件最大 **32 MiB**，每订阅支持最高 **20 万网络规则 + 5 万元素规则**；全部启用订阅合计预算 **40 万网络 + 10 万元素规则**。站点级元素规则已建立索引，减少随规则规模增加的无关扫描。更新失败保留上次成功的缓存。本功能不是完整 Adblock 扩展，尚待真机站点兼容性测试。详情见 [B2.1 规则订阅文档](docs/NATIVE_BROWSER_B21.md)。

---

# OmniFlow v0.3.0 — 统一搜索首页

## 搜索交互

- 删除首页独立标题栏和多余的确认/搜索按钮；输入后按 Android 键盘的搜索键执行当前来源。
- 搜索框左侧显示当前来源，输入 `g 关键词`（或其他来源别名）时即时预览对应图标；执行别名搜索后记住目标来源。
- 底部快捷来源只执行搜索，不再更改当前选中状态，也无选中颜色。
- 搜索框右侧统一提供“设置”：来源编辑/排序、联系人日历授权、SearchEvo 兼容规则 JSON、无障碍入口等。
- 搜索框下方展示本机搜索结果，点击应用直接启动，点击联系人或日历事件交给系统对应应用打开。

## 数据最小化与权限

- 已安装应用通过 Android 系统 Launcher 查询搜索，**没有 QUERY_ALL_PACKAGES 权限**。
- 联系人需要 `READ_CONTACTS`，日历需要 `READ_CALENDAR`，只有明确点击授权时才弹出 Android 运行时权限对话框。
- 仅在输入关键词时进行本机查询。**不上传、不持久化索引、不读取短信/通话记录，不做后台扫描**。
- 搜索内容只是 Android 公开 API 允许的部分：完整手机全域搜索还需逐类适配（文件走 SAF，第三方 App 数据需开放接口），不能宣称可以任意读取其他 App 的私有数据。
- 每类单次展示应用 12 条、联系人 8 条、日历 8 条，限制页面负载。搜索结果不替换既有搜索规则。

## 实机验收

- 输入 `g github`：左侧展示 Google 图标；按键盘搜索键走 Google 路由。
- 点击底部 Bing：只执行 Bing 搜索，不把 Bing 设成持续选中的来源。
- 输入“日历”：显示本机 App；明确授权日历后才能列出匹配事件；联系人同理。
- 点击结果：App 启动，联系人/事件由系统应用打开；未授权和未安装时有错误提示。
- Android 透明窗口与输入法上方快捷栏继续保留，不增加悬浮窗或无障碍自动操作。

---

# OmniFlow Router v0.2.6 — 黑底与输入框遮挡修复

依据 2026-10-20 真机对比截图，本次修复两个实质问题：

1. **启动时真实透明**：原版只修改 Flutter NormalTheme，Android 在创建 Activity 时仍可能以不透明主题启动。Android Manifest 现将 **OmniFlowGlassLaunchTheme** 设为 Activity 的启动主题，同时保留 NormalTheme、透明 Flutter 渲染和透明 Decor 背景。为了防止部分 ROM 将背景模糊成纯黑色，移除强制的系统 `FLAG_BLUR_BEHIND`。跨应用背景可以透出；能否直接模糊桌面取决于 ROM。卡片本身保留磨砂半透明质感。
2. **快捷栏不再遮住输入框**：移除 Stack/AnimatedPositioned 绝对定位，将输入框与快捷栏放进同一个 Column，之间使用 Expanded 留白；快捷栏用 AnimatedPadding 响应 IME，避免被移动到输入框上方。继续在窗口被系统缩小时扣除已处理的高度。键盘关闭时贴近 App 底边。

**测试**：增加键盘出现前后、已缩小或未缩小的窗口、极端窗口高度下输入框不被快捷栏遮挡的测试，并在 Android 打包前核验 Manifest 的**启动主题**。

**仍需真机复验**：窗口下层是否实际显示桌面/上一应用、不同厂商输入法顶部位置以及手势导航栏。Debug APK 成功编译只能证明安装包有效，无法替代真实设备 UI 验收。

旧规则数据、SearchEvo 导入、指定 App 跳转和无障碍基础服务均未更改。

---

# OmniFlow Router v0.2.5：快捷菜单紧贴底部

对 v0.2.4 进一步调整：**不再为快捷菜单额外预留系统导航栏安全区**。键盘关闭时快捷菜单在 Flutter 页面底部使用 `bottom: 0`；键盘开启时使用 `keyboardGap: 0`，保持紧贴键盘顶部，同时延续 Android 窗口缩放高度去重与防越界处理。

这是“普通 App 页面中的底部悬浮条”，不是能够越过 Android 系统导航栏的全局系统悬浮窗。某些系统会在窗口之外显示固定导航条，其高度不由 Flutter 的 `bottom: 0` 控制。

在真机测试键盘关闭/打开/收起、不同输入法以及手势导航模式，判断是否还存在额外距离。本次不改动搜索规则数据和搜索跳转行为。

---

# OmniFlow Router v0.2.4 — 修复键盘悬浮快捷栏定位

**修复原因**：v0.2.3 把完整 `MediaQuery.viewInsets.bottom` 作为绝对上移量，却没有检测部分 Android 透明 Activity / 输入法组合已经将窗口缩小，导致快捷栏过高甚至被推出屏幕。

**修复实现**：
- 按 `LayoutBuilder` 读取实际可用布局高度，并记录键盘关闭时的基线高度。
- 从 IME 高度中扣除 Android 已经缩短的窗口高度，只上移剩余部分。
- 根据可用高度钳制悬浮栏位置，避免上移到屏幕外。
- 键盘关闭时，只计入一次导航栏安全区，底部余量从 12 缩减到 4。
- 输入框不再自动打开键盘，以便先采集正确的未遮挡窗口尺寸；用户点击输入框正常弹出键盘。
- 去掉输入框下方叠加的当前来源玻璃卡片；当前来源由左侧图标与快捷栏高亮指示。
- 保留玻璃效果、点击立即搜索、长按管理和所有已存储规则。无障碍服务不变。

**验收重点**：键盘关闭时快捷栏贴近底部；弹出 Gboard/搜狗等输入法后快捷栏完整出现在输入法正上方；关闭键盘快捷栏回到底部，横竖屏不越界。自动化覆盖“窗口未缩小 / 窗口已缩小 / 部分缩小”三种情况，但实际设备 UI 仍需手动测试。

---

# OmniFlow Router v0.2.3：透明毛玻璃与输入法悬浮搜索栏

**交互变更**：首页为可见下层内容的半透明 Flutter Activity，搜索框与快捷搜索条使用限定范围的 `BackdropFilter` 毛玻璃；底部快捷条独立于页面布局，键盘打开时根据 `MediaQuery.viewInsets.bottom` 动画上移，键盘关闭时回到系统导航栏上方。

**透明效果**：Flutter 的 BackdropFilter 只能模糊 Flutter 内部绘制的背景，Android 12+ 另外请求可选的系统 Blur Behind；设备禁用背景模糊时仍显示透明磨砂面板。这个版本依然是正常全屏 Activity，不是触摸穿透的系统悬浮窗。

**不改变业务逻辑**：点击快捷来源立即搜索当前关键词，长按管理；规则导入、目标 App 设置、无障碍状态查询均保留。失败仍直接报错，不切换目标。不主动读取剪贴板。

**验收**：键盘隐藏/打开、手势导航栏、横竖屏、不同输入法、深色模式、低端设备帧率、旧数据迁移，以及 Android 12+ 是否显示系统背景模糊。真实设备测试尚未完成。

详见 [UI v0.2.3 说明](docs/UI_V0_2_3.md)。

---

# OmniFlow Router v0.2.2 · SearchEvo 风格交互优化

本版本参考 SearchEvo 的**紧凑搜索启动器信息架构**，不是复制其资产或直接移植 UI。

- 首页保持单行高优先级搜索框：左侧搜索来源选择，右侧明确的粘贴/清空/搜索操作。
- 输入框下方固定常用搜索来源按钮；点击直接搜索当前输入，长按打开规则管理。
- 可展开全部已启用来源；来源选择器显示具体目标 App / 浏览器。
- 管理页允许启用/停用、长按调整顺序、点击编辑、菜单删除。
- 不自动读取剪贴板：仅用户明确点击“粘贴”后读取。
- 保持 URL / Scheme / Activity 的手动路由，不切换其他 App 作自动回退。
- 不引入扫码、屏幕识别、注入输入或悬浮 UI；无障碍仍仅登记与状态检测。

## 验收场景

1. 输入“圆锥曲线”后直接点击 B站快捷来源，继续按用户设置的目标方式打开。
2. 点击搜索框左侧图标切换到 Google，按回车使用当前来源搜索。
3. 点击“全部”展开已启用来源；长按来源按钮进入管理页。
4. 在来源管理页启停、编辑、长按拖动重排；返回首页后显示同步。
5. 点“粘贴”读取系统剪贴板，不点击时不读取。
6. 无障碍授权入口和搜索路由错误提示保留。

---

# OmniFlow Router v0.2.1 — 可选无障碍服务注册

本版注册最小无障碍服务、支持跳转系统设置和检测授权状态。服务**不读取屏幕、不接收页面内容、不执行点击/手势、也不允许 AI 自动控制其他应用**。无障碍权限由用户在 Android 设置中手动启用；搜索和 URL 路由不要求此权限。

## Android 真机测试

1. 安装 v0.2.1 的 Debug APK，保留原有搜索规则。
2. OmniFlow 右上角菜单 → **无障碍授权设置**。
3. 检查状态显示“服务已注册，尚未授权”。
4. 点击“前往 Android 无障碍设置”，在已安装服务中启用 **OmniFlow 无障碍服务**。
5. 返回 OmniFlow，刷新状态应显示“服务已由用户启用”；关闭后重新刷新应回到“尚未授权”。

Android 13+ 侧载 APK 有时触发“受限制的设置”保护，需要用户自行按系统提示决定是否允许。无障碍不是搜索功能必需项。

Android 初始化脚本已更新：Windows 用 `scripts/bootstrap.ps1`，Linux/macOS 用 `bash scripts/bootstrap.sh`。会同步原生服务 XML、Kotlin 类和 Manifest 声明。

---

# OmniFlow · Router v0.1 (Android)

> 状态：**开发原型源码，未完成 Flutter/Android 真机编译验收**（交付环境没有 Flutter SDK）。
> 本包包含可供 Flutter SDK 生成 Android Host 后运行的应用源码、Kotlin 通道实现、初始化脚本、单元测试与 PRD。**不包含 APK，也不声称已构建成功。**

## 已编写

- 统一搜索框：HTTP(S) URL 直达、普通关键词、`g 数学` 这样的指令前缀。
- 搜索框下方水平快捷键：点击直接执行当前关键词；按钮排序、编辑、删除、启停。
- 单条规则：名称、图标、前缀、HTTP(S) URL 模板 `{query}`、打开方式。
- Android 端三种打开方式：系统默认、**指定用户选择的 App 包名**、应用内简易 WebView。
- 指定 App 通过 `ACTION_VIEW + Uri + setPackage()` 启动。无法启动**仅显示错误**，不会改用其他 App / 浏览器。
- 从 Android 可见的 Launcher 应用列表手动选择目标 App（注意：不是全量包清单）。
- 规则 JSON 剪贴板导入/导出、校验、覆盖确认；存储于 SharedPreferencesAsync。
- 跨 Flutter / Android 的 `MethodChannel` 通道与最小单元测试。

## Windows 使用步骤（需要自己安装 Flutter / Android SDK）

1. 解压并进入 `omniflow_router_v0_1` 目录。
2. 确认 Android Studio、Android SDK、Flutter SDK 已安装，Android 手机允许 USB 调试。
3. 在该目录执行 `flutter doctor -v`，解决 Android 环境问题。
4. **第一次初始化**：PowerShell 执行：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1
```

5. 检查、运行：

```powershell
flutter analyze
flutter test
flutter devices
flutter run
```

6. 构建 Debug APK（自行完成）：`flutter build apk --debug`。

> 第一次初始化脚本：用本机 Flutter SDK 生成 `android/` 工程，再覆盖本包的 Kotlin `MainActivity.kt`，修改 Android Manifest 中的 Internet 权限与应用查询声明，最后 `flutter pub get`。
> 脚本检测到现有 `android/` 后不会覆盖它。若第一次初始化因网络中断在一半失败，请检查 `android/` 的实际状态后再决定是否清理重试。

macOS/Linux 可运行 `bash scripts/bootstrap.sh`。项目当前只包含 Android 平台接入代码，其他平台后续添加。

## 默认规则

| 名称 | 前缀 | URL 模板 | 启动模式 |
|---|---|---|---|
| Google | `g` | `https://www.google.com/search?q={query}` | 系统默认 |
| Bing | `bing` | `https://www.bing.com/search?q={query}` | 系统默认 |
| B站 | `b` | `https://search.bilibili.com/all?keyword={query}` | 系统默认 |
| 知乎 | `zh` | `https://www.zhihu.com/search?type=content&q={query}` | 系统默认 |

**默认不绑定第三方包名**；用户自行修改规则，选择设备上可发现的 App。B站/知乎网页版 URL 在某些版本可能调整，以设备实际可访问情况为准。

## 用户交互例子

- 输入 `圆锥曲线` 点击“B站”：得到 B站搜索 URL，交给 B站快捷键设置的打开方式。
- 输入 `zh 极限` 按键盘搜索/输入框箭头：走“知乎”前缀规则（即使当前选中 Google）。
- 输入 `https://example.org/`：**跳过搜索模板**，但仍按当前所选规则的打开方式执行。
- 规则设置为“指定 App”，选择 Chrome；如果 Chrome 不存在或不支持该 URL，按 Android 系统返回报错，不自动回退。
- 点击“复制规则 JSON”，可以复制配置；“导入规则 JSON”会先校验，再要求确认覆盖。

## 首版不做

- 完整 Launcher、联系人、文件、日历、通知、Tasker、系统助理、无障碍自动化（只为后续保留扩展方向）。
- Deep Link 的任意自定义 Intent Extras、指定 Activity、URL 预检和跨 App 自动回退。
- 音视频嗅探、多标签页、完整浏览器配置、API 聊天及 Agent 动作授权。
- 线上规则库、插件 JS、账号、同步服务、AI 自主操作。

## 开发文档

- [PRD 与范围](docs/PRD.md)
- [架构与数据模型](docs/ARCHITECTURE.md)
- [MethodChannel 接口](docs/API_SPEC.md)
- [测试验收清单](docs/ACCEPTANCE.md)
- [后续路线图](docs/ROADMAP.md)
- [技术与版权说明](docs/SOURCES_AND_LICENSE.md)

## 已完成验证与未完成验证

**已进行：**生成源码、清点文件、通道协议一致性/危险权限/自动回退逻辑的静态结构检查。

**未进行：**`flutter pub get`、`flutter analyze`、`flutter test`、Gradle 构建、Android 真机启动和 App Deep Link 实测。本运行环境没有 Flutter 或 Dart SDK。

可自行执行 `python tools/static_check.py` 做基本文件与接口静态校验；它无法代替编译、自动化测试和真机验收。


## GitHub Actions APK preview

See [Android APK preview](.github/workflows/android-apk.yml). Every main-branch commit runs Flutter analysis, unit tests and builds an installable Android **debug** APK. If the job succeeds, its release step creates a GitHub prerelease with `OmniFlow-Router-v0.1-debug.apk`. This is not production-signed and has not been verified on a physical device.


## Router v0.2：SearchEvo 搜索备份导入

在 Android 应用「管理搜索快捷方式 → 导入 SearchEvo ZIP」选择本地备份，预览后选择性合并 18 条搜索配置。兼容自定义 Scheme、可选别名、指定 App 和显式 Activity；`%s`、`%q` 统一转为 `{query}`。重复条目默认不导入，Activity（不传递搜索词）和外部 Intent 条目需要人工核对。原始备份数据不会上传到 GitHub 或远端服务。

**限制**：仅导入 `info.json` 的 `search`，不会执行 `externUrl`、`intent:`、`shell`，不迁移原图标、快捷动作、App 列表及联系人。不提供自动回退。需要从 GitHub Releases 下载最新 v0.2 测试 APK，真机仍需验收。
