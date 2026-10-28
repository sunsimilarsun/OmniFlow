# OmniFlow R4 · 全模块源码归属与首批运行依赖解耦（2026-10-29）

> 分支：refactor/r4-feature-boundaries-20261029；以 Browser 安装 P0 分支为基线。
> **本轮完成源文件的唯一归属审计与部分真实跨模块入口改造，不是全部模块已编译成 Split APK。**
> main / B10 未修改；未创建 PR、未启动 GitHub Actions，遵守 AGENTS.md。
> 另一条旧 R3 原生清理分支仍需单独审阅合并，本轮未覆盖其修改。

## 一、模块范围与源码归属

新建 modules/catalog.json 与 modules/source_owners.json。模块数量不硬编码上限，新增模块需登记 ID、能力与依赖；每份 Kotlin/Dart 生产源码恰好拥有一个所有者。

| 所有者 | 当前归属的生产源数量 | 预期职责 |
| --- | ---: | --- |
| Core | 83 | 原生 Router、搜索、文件访问基础、安全能力接口、模块管理及共享底层 |
| Browser | 22 | WebView、Reader、脚本、过滤、网页媒体发现 |
| Media | 30 | Media3 播放/后台下载/离线数据与播放会话 |
| RSS | 20 | RSS、信息卡、信息源 |
| Notes | 32 | Markdown 文件笔记与业务文件操作 |
| Todo | 16 | 待办、提醒、系统调度 |
| AI | 22 | AI 对话、回执与草稿 |
| Home | 15 | 桌面、Widget、主页投影 |
| Actions | 10 | 动作审阅与确定性执行 |

总计 250 个 Kotlin/Dart 生产源文件。**源码归属不等于独立 Gradle/Flutter 编译，也不会自动把代码从 Core APK 中移除。**

tools/module_boundary_guard.py：
- 拒绝未登记、重复/错误模块 ID、重复能力、非法必需依赖、必需依赖环、路径穿越、符号链接、缺失或新增未分类生产源码。
- --report 输出 Kotlin 类名及 Dart import 的跨模块引用**候选**（可能包含注释或非运行调用，需人工确认）。
- --profile core,browser --require-isolated 若静态扫描发现选中模块直接引用未选中模块则退出 3；**不是 APK 编译器，也不能证明反过来就可以编译**。
- Linux/Windows Bootstrap 已接入所有权核对。不会按虚假的模块安装状态删掉用户数据或变更现有生成 APK 的打包范围。

## 二、实际代码解耦

### Core → Browser、Media、Home

新增 native/android/FeatureEntryPoints.kt，统一稳定 Activity 名称与传参；MainActivity、RouterEntryActivity、OmniHomeActivity 不再直接依赖 BrowserActivity::class.java、MediaPlayerActivity::class.java 等实现类型来启动。缺少相应 Activity 时返回显式未安装/无法打开状态，不偷偷切换第三方目标。新增 FeatureEntryPointsTest.kt 的 Robolectric 测试源码。

这只是三条组件启动路径的**编译时依赖清理**，不是整个 Core 已摆脱全部功能引用。

### Browser → 系统播放器选择（不要求走 OmniFlow Media 的播放器）

新增 Core-owned ExternalMediaRoutePolicy.kt、ExternalMediaLauncher.kt：
- Browser 媒体候选菜单新增“使用第三方播放器（MX Player / VLC 等）”，由用户明确确认 Android ACTION_VIEW chooser。
- 仅接受严格 HTTP/HTTPS URI，拒绝 userinfo、fragment、file/content/intent/javascript scheme、控制字符及过长输入。
- 含 query/signed URL 时明确警告外部播放器可能看到令牌；不共享 Cookie、Authorization、Referer、User-Agent 或私有文件 URI。
- Android 无处理器或被拒绝时有明确错误，不自动启动其他 App；该能力不要求引用 MediaPlayerActivity。

**当前 BrowserActivity 中的内部下载/离线复用仍直接使用 Media3、MediaOfflineDownloads、MediaPlaylistStore，Reader 保存仍直接使用 FreshNoteCapture。** 在拆分 Browser/Media/Notes APK 前，必须将这些调用切换到稳定的可选能力接口。

## 三、已知未消除的依赖（阻止 Core-only / Browser-only）

| 需要修复的耦合 | 当前实例 | 拟修复策略 |
| --- | --- | --- |
| Core → Notes | MainActivity 创建 DocumentsWorkspaceBridge | 将域桥注册/移交 Notes，Core 只负责共享 S00 能力 |
| Core → Todo | MainActivity 持有 TodoBridge，通知权限回执 | Todo 自有生命周期/桥接；Core 以能力协议转交结果 |
| Core → AI | MainActivity 持有 RouterAiDraftBridge，Router 持草稿 | 拆分 AI 草稿业务与 Core 有界启动信箱 |
| Core → Actions | MainActivity 创建 ActionBridge | Action 模块自主注册，未安装不加载 |
| Core → Media | MainActivity 持 MediaPlaybackRuntime / PlaybackSessionClient | 提取可选播放会话 Port，无 Media 时独立外部播放器 |
| Browser → Media | BrowserActivity 持 MediaOfflineDownloads/PlayerActivity | 用 media.play/media.download 独立能力调用，无 Media 用第三方 chooser |
| Browser → Notes | BrowserActivity 调 FreshNoteCapture | 用 notes.create 能力调用，缺失时提示安装 |
| Flutter Core → AI/Todo | lib/main.dart 直接 import AI 和 Todo 页面 | 将 Flutter UI 入口交给生成的模块注册表，按构建选择连接 |

另需逐域审计 RSS、Home、Actions 等跨模块实体引用与后台工作，避免禁用模块后留下无法处理的任务或意外删除文件。

## 四、验证（证据限定到对应源码）

- Kotlin/JVM：GitHub ExternalMediaRoutePolicy.kt blob SHA 8aae56c0fa6d0aed880e8e30c2d9ea380613f806 与本地 git hash-object 一致，真实策略文件使用 kotlinc 编译，19/19 定向断言通过。
- Kotlin/Android 最小桩：GitHub FeatureEntryPoints.kt 和 ExternalMediaLauncher.kt 的精确 blob SHA 与本地编译文件一致，使用最小 Android Intent/PackageManager 桩编译并完成 14 项路由、选项、外部播放委托验证。**这不是 Android Gradle / 真机测试**。
- Python：GitHub module_boundary_guard.py blob SHA 57e0b4549f1c631b3925b216d976521e4d3f55fa，与本地测试文件对应源码完全一致；10/10 人工合成临时仓库单元测试通过。
- 远端 Git 树：用精确 GitHub tree 枚举、与源文件归属 JSON 对比，250/250 个源文件均被唯一登记，没有缺失、陈旧或未知所有者。
- **新增但未运行**：FeatureEntryPointsTest.kt（Android/Robolectric）、ExternalMediaRoutePolicyTest.kt、tools/test_r4_feature_launch_wiring.py；整个仓库 Python 测试、Flutter analyze/test、Android Gradle、APK/签名及真机均未执行。
- 测试“源文件归属”不等于测试“独立安装成功”；目前 browser.apk 与独立 Core APK 仍未生成。不会因此把模块状态改为 installable。

## 五、下一轮明确目标 R5

1. **解耦 Core 的四个 Flutter 域桥及 Media 控制器**；将各模块启动、停用、后台状态与错误回执放到所属模块，而不是在 MainActivity 内直接初始化。
2. **解耦 Browser 对 Media/Notes**：保留第三方播放器 chooser；内置 Media 安装后通过可选能力处理播放/下载，Notes 安装后才处理保存。避免重复数据存储。
3. **分离 Flutter 编译入口**：Core 构建不直接 import AI/Todo/RSS/Notes/Actions 页面；内置 full 构建保持功能和测试兼容。
4. **真实构建门禁**：以实际 Android SDK + Flutter 工程生成 core-only 和 core+browser，两种 APK 需可编译、启动，包名/证书/版本校验后再做 PackageInstaller MODE_INHERIT_EXISTING。
5. **安装 UI 范围**：只在 OmniFlow 模块中心提供网络安装和本地选择，不开发文件管理器双击安装、外部模块文件关联或任意代码注入。

完成这一批前不得宣称“全部模块已独立安装”或“Core APK 不包含其他模块代码”。
