<!-- Historical snapshot before 2026-10-22 repository consolidation. Do not use as current feature status. -->

> **2026-10-22 规划更新：** [全产品/架构统一设计](OMNIFLOW_MASTER_DESIGN_20261022.md) · [B4 媒体执行规格和 25 项验收矩阵](OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)。下文保留历史路线阶段记录，版本状态以统一设计文档的“当前事实”与 GitHub PR/CI 为准。

# 接续路线图（按可验收增量）

> 2026-10-22：P0—B3.2b（含 B4.0a 临时播放缓存）已合入 `main`，B4.0b 是待验收 PR #22。当前主线仍属 MVP 集成候选，真机验收和正式发布未完成。见 [主线集成记录](MAINLINE_INTEGRATION_20261021.md)。

## B2.1 Adblock 订阅（已合并 main，待真机验收）

- 浏览器「净化 → 管理 Adblock 订阅」支持最多 5 个 HTTPS / 本地 TXT 列表，启停、更新及确认删除；仅浏览器使用时机会检查 24 小时到期的 HTTPS 订阅，不添加常驻服务。
- 严格解析常用 `||` 域名规则、`@@` 白名单、`$domain=`、`$third-party` 和基础 `##`/`#@#` 元素规则。暂不执行 Scriptlet、`$script` 等 WebView 无法可靠判定的高级语法；展示跳过统计。
- 下载、解码、编译均在浏览器后台工作线程；网络 HTTPS 限制、规则内存预算、更新失败保留旧规则；**Router 首帧与订阅完全解耦**。
- 大型订阅扩容：32 MiB/文件、60 万行、20 万网络/5 万元素规则/份；启用合计 40 万网络/10 万元素规则，并以域名索引元素规则，保持浏览器后台编译。
- 详见 `docs/NATIVE_BROWSER_B21.md`。分支 Android CI 已通过；main 合并后独立 CI、真机订阅站点兼容及内存性能验收仍待核实。

## B2.0 去广告和阅读模式（已合并 main，待真机验收）

- 在独立 Kotlin Browser 中新增**离线广告域名拦截**与保守的广告元素隐藏，默认启用，支持按站点关闭/开启和拦截计数；只处理 WebView 已暴露的第三方请求，不启动外部代理或 VPN。
- 用户主动点击「净化 → 提取正文/对话」后，将正文转为 Android 原生纯文本阅读层，可调字号与复制，内容不自动上传或持久化。
- **不是完整广告过滤引擎**：B2.1 已加入部分 ABP 语法和订阅缓存，但并非完整 EasyList/AdGuard 兼容；B2.2 再加图文/音频/视频/对话清洗布局。
- B2.0 详细范围、限制、自动测试和真机验收见 `docs/NATIVE_BROWSER_B2.md`。代码已合并 `main`；Router 首帧仍优先，真机兼容性未验收。

## B1 原生浏览器 MVP（已合并 main，待真机验收）

- 将 `internalBrowser` URL 规则接入原生 Kotlin `BrowserActivity`，同一 APK 内独立文档任务。WebView 仅在用户明确进入浏览器后创建，**不得拖慢 Router 首帧**。
- 首批交付地址栏、网页导航、基础多标签、历史、HTML5 全屏与确认后下载；去除旧 Flutter `BrowserPage` 和 `flutter_inappwebview` 插件。
- 浏览器只接受 HTTP/HTTPS，不自动将不支持的链接交给其他 App；无未经确认的下载或脚本注入。
- 详细实机验收与功能边界见 `docs/NATIVE_BROWSER_B1.md`，B1 已合并 `main`，但真机使用与恢复行为仍待验收。

## B3.0/B3.1 媒体嗅探与独立播放（已合并 main，待真机验收）

- Browser 新增每标签媒体请求候选、用户点「媒体」主动读取 HTML5 节点、结果面板和显式播放/复制操作。
- 使用 AndroidX Media3 1.9.4 的独立原生 PlayerActivity，HLS/DASH/MP4/MP3 等公开 HTTP(S) 资源优先；暂不转发 Cookie/授权请求头，不支持 blob/MSE、DRM 规避。
- B3 代码与依赖不进入 Router 冷启动路径，Android CI 已通过，真机验收待完成；缓存/离线下载归 B4。
- 详见 [B3 最小闭环方案](MEDIA_B3_MINIMAL.md)。

## B4.0a 临时播放缓存（已合并 main）

- Media3 默认按需启用 128 MiB LRU 播放缓存，复用已缓存的 MP4/HLS/DASH 媒体片段；磁盘初始化在独立播放器启动后异步进行。
- 这是临时缓存，不是下载完成声明。真正的持久下载、后台可恢复任务与边下边播归 B4.0b。
- 详见 [B4 临时缓存](MEDIA_B4_CACHE.md)，不得在 Router 冷启动阶段初始化。

## B3.2a 媒体请求上下文与主索引候选（已合并 main）

- HTTP(S) 请求、HTML5 DOM 媒体候选与 Media3 播放增加严格筛选的 User-Agent / HTTPS Origin Referer，不转发 Cookie、Authorization 或任意网站自定义头。
- HLS/DASH 主索引优先，排除 ts/m4s 分片；Accept 明确指向媒体格式的无后缀请求成为候选。这不是 WebView 响应 Content-Type 检测。
- 参见 [B3.2a 规格及限制](MEDIA_B32_CONTEXT.md)。后续 B3.2b 才研究受控 document-start Fetch/XHR 观察和用户主动格式预检。
- 本工作在独立分支，不影响 B4.0b 持久下载 PR #19；后续需整合播放与下载的安全请求上下文。

## B3.2b 深度识别与手动换源（已合并 main）

- 用户确认后对有限数量的公网 HTTPS 已观察媒体请求进行 HEAD/Range 验证，并将 HLS/DASH/MP4/音频等格式证据补充到媒体资源列表。
- 解决曾经 `setMessage + setItems` 导致 2 条候选却无法点选的 UI 问题，用户反馈手机嗅探与播放已成功；仍需多站点回归。

## B4.0b 媒体持久下载（开发 PR #22）

- 用户确认保存并播放，Media3 前台下载服务、不可自动淘汰的私有下载缓存和任务索引；管理暂停/继续/失败重试/确认删除。
- 下载与持久缓存播放复用经过筛选的 UA / HTTPS Origin Referer，避免 B3 在线播放可用而 B4 直接丢请求头。仅按精确 URL 绑定 Header，HLS 子分片特殊请求头适配仍待后续验收。
- 核心模块不进入原生 Router 冷启动；Android 双包 CI 与真机 MP4/HLS 断网验收后再决定合并。见 [B4.0b 整合规格](MEDIA_B40B_INTEGRATION.md)。

### 后续优先顺序

1. **B1.1 可靠性**：标签冻结、会话/任务恢复、书签、下载管理、站点权限控制。
2. **B2.2 过滤与清洗扩展**：进一步降低主流订阅规则跳过率、增强元素过滤、正文及图片/音频/视频/对话结构化阅读。B2.1 已实现基础订阅管理与安全语法子集。
3. **B3.2 媒体嗅探改进**：站点适配、动态页面、资源识别质量与字幕音轨。
4. **B4.0b 持久下载管理**：在已有 Media3 播放和临时缓存之上新增独立下载缓存、下载服务及可恢复的边下边播。
5. **B5 站点小程序与 AI 交互**：受控站点适配器、权限确认、可审计的跨 App 操作。

## P0.7 唯一 Router UI 收口（已合并 main，待真机验收）

- 唯一 Kotlin Router 搜索框中**不再显示右侧独立「搜索」按钮**；使用输入法搜索键或底部来源快捷按钮触发，不改变指定 App 失败直接报错的规则。
- 当前设置页面**移除 SearchEvo 备份 ZIP 导入功能**及入口；已有 OmniFlow 规则 JSON 导入/导出保留，已有用户规则不迁移、不清空。
- SearchEvo ZIP 备份导入列入**后续可选兼容性功能**，不纳入现阶段 MVP，也不影响 Router 冷启动和 Browser B1 的开发优先级。

## 后续待评估：SearchEvo 备份导入（低优先级）

**触发条件：** Router 冷启动与唯一 UI 真机验收完成、Browser B1 具备基础浏览能力，且有明确用户迁移需求。

**再实施范围：** 在独立的“迁移/导入工具”中按需加载本地 ZIP，预览可识别的搜索规则、目标 App 与 URL/Scheme，进行去重、风险提示、用户逐项确认并以可回滚的方式合并。严禁自动执行备份内的 Intent/Shell/Activity，不默认覆盖已有规则，不在 Router 启动路径初始化解压、文件选择或导入依赖。

**本轮不做：** 不保留可点击的 SearchEvo ZIP 导入入口，不恢复旧 Flutter Router 页面，不为了兼容性阻塞启动优化和浏览器 MVP。

## R0.1（本包）
统一搜索、规则、指定 App、报错、最小浏览器视图、JSON 配置。未完成构建与真机验收前保持 prototype，不宣传为可发布版本。

## R0.2
完成设备级兼容性处理：应用图标、目标应用搜索、规则操作优化、快捷图标长按菜单、系统分享导入导出、搜索历史、Launcher 入口最小壳。

## R0.3
App/Shortcut/设置发现：将能力注册表 `CapabilityRegistry` 和动作协议纳入主工程，定义交互源与授权；逐步复用 Quick Search 的功能思路，而非整体移植 UI。

## R0.4
浏览器多标签、媒体发现、播放适配；增加跨系统来源 URL 的传递与受控网页内容提取。

## R0.5
API AI 聊天基础及 Prompt/角色卡（独立模块）；由用户决定是否把当前搜索关键词交给内部模型。

## R0.6+
Launcher/Widget/Tasker/通知/日历等能力按照权限与用户价值逐项加入；AI Tool-Calling 在已注册动作上叠加双层权限和操作确认。网页 AI/IM DOM 接管仍属低优先级实验功能。
