# OmniFlow 产品、交互与技术总体设计（2026-10-22）

> **当前状态提示（2026-10-22 夜间审计）**：本文为当日早期设计基线，所列 PR #22/#23 的 Draft 状态已过期；现已合并 #22、#23、#25 至 main。B4.2a #26、B4.2b #27 和重复下载修复 #28 仍在开发；请以 [最新 README](../README.md) 与 [ROADMAP](ROADMAP.md) 为准。下文历史状态仅代表文档撰写时点。


状态：**设计基线 v1.0（候选，需评审）**。本文件统一长期方向、近期待收口与验收口径，不代表未合并代码已正式发布。优先于仓库 README 中较早版本的历史性开发记录；实施现状以 PR/Actions 和真机验收记录为准。

## 0. 总体决策（不可在迭代中悄然改变）

1. **一个 Android APK，不拆分搜索和浏览器 App。** 使用原生 Kotlin Router 搜索壳 + 按需 Kotlin Browser/Media/Download/Action Host + 按需 Flutter Settings。
2. **唯一桌面搜索 UI 为 RouterEntryActivity。** 不新增第二套 Flutter Router；Router 首帧不触发 Flutter 引擎、WebView、Media3、下载索引、JS 规则、大规模本机扫描或 AI 模型。
3. **显式路由严格执行用户选定目标应用。** URL 指定 App 未安装、无能力或启动失败应显示明确错误；**不自动切到浏览器/其他 App**。后续操作由用户自主选择。
4. SearchEvo 备份 ZIP 导入入口已移除，不自动恢复；OmniFlow 自身 JSON 规则导入导出及既有配置不能丢失。
5. 下载/播放/浏览器是独立生命周期：视频暂停≠下载暂停，退出播放器≠取消持久下载，暂时缓存≠已下载完成。
6. 默认不读取、转发、记录 Cookie/Authorization；只使用受限 User-Agent、HTTPS 来源 Origin Referer。涉及站点登录/授权必须另立权限与会话设计，不得默默越权。DRM 不绕过。
7. 性能专项基准按用户决策暂时后置，但始终保留 **不新增 Router 启动依赖**、回归门禁及低内存保护。
8. 借鉴 HikerView、FongMi、Via、Legado 的**交互和模块理念**，不假定未公开的核心实现，也不直接复制许可不明的代码。

## 1. 产品定义

### 1.1 一句话定位

Android 本地优先的**交互助手**：以搜索与内容感知为入口，让用户快速选择目标 App/动作；在内置浏览器中可靠提取、净化、播放和保存文本、音频、视频；未来通过受控 Action API 接入 AI 辅助跨 App 操作。

### 1.2 核心用户任务与优先级

| 任务 | 触发场景 | 核心可感知收益 | 当前成熟度 |
|---|---|---|---|
| 快速搜索及 URL 指定路由 | 桌面、系统分享、文本选中、快捷入口 | 减少选择和等待，出错能定位 | 主线具备，启动实测后置 |
| 无广告阅读网页 | 网页浏览、提取正文/对话 | 剔除干扰，方便阅读和复制 | B1/B2.1 已合并，站点覆盖仍待验证 |
| 网页媒体发现与播放 | 在网页内播放前后点「媒体」 | 直接进入 Media3 可播放候选 | B3.2b 主线，用户已有成功案例 |
| 保存媒体并继续观看 | 明确选「保存并播放」 | 离开播放器后任务仍可管理，离线观看 | PR #22/#23 仍待合并及实机验证 |
| 网站结构化操作 | 某站内容适配/选集/切源 | 少操作、不重复识别 | 尚未实现，B5 |
| 跨 App 动作 / AI 辅助 | 用户命令、分享/文本选中 | 受控完成多步互动 | 规划中，C |

**不做**：全面替换 Android Launcher、任意读取其它 App 私有数据库、后台无感抓取用户流量、DRM/付费内容绕过、无限自动下载、默认全量 AI 设备控制。

### 1.3 产品成功定义

- 从现有 Router 搜索/路由和浏览器能力 **零回退**。
- 无 DRM 的公开 MP4/HLS 网页：用户能找到正确主资源、直接播放；用户主动保存后可看到**真实**下载进度及明确完成状态；完成后能在无网络环境下播放。
- 不能播放/下载时有结构化错误与补救路径，而非只有“候选不保证可播放”。
- 用户理解临时缓存、下载任务、播放控制、已保存文件的不同状态。
- 规则数据、下载状态和站点偏好跨进程/版本升级保持稳定且可管理。

## 2. 功能范围与页面信息架构

### 2.1 Router（主入口，原生 Kotlin）

- 单行搜索框：当前搜索源、IME 搜索提交、别名前缀与底部快捷来源；**无搜索框右侧的多余搜索按钮**。
- 搜索 URL 路由、应用/联系人/日历等有限本地搜索、分享/文本选中入口。新增来源编辑、权限和动作管理全部在按需设置页。
- 浅玻璃/透明悬浮窗口及紧邻 IME 的快捷入口；不同 ROM 可降级普通透明背景，不依赖系统 Blur Behind 才能使用。
- 无障碍服务仅在明确许可与启用后使用，不能作为基础 Router 的默认要求。

### 2.2 Browser（Kotlin WebView）

- 多标签、历史、网页前后导航、HTML5 全屏、Adblock 域名/ABP 部分语法/HTTPS & TXT 订阅、逐站开关。
- 一处明确「净化」菜单：去广告开关、提取正文/对话、媒体入口、下载管理、站点操作（未来）。
- 媒体按钮打开当前标签候选，候选与标签和导航代际绑定；单一资源的卡片展示：格式、索引层级、来源、实际验证证据、可操作状态、去敏域名/路径；标签切换或重新导航不得串数据。
- 正文/对话清洗先做可读性与复制；音频/视频独立媒体处理。多模态解析不要做成任何网页都执行的重型 JS。

### 2.3 Media（独立播放器和选择器）

**选择器**：优先合理排序 HLS/DASH 主索引、完整 MP4、音频，分片和明显静态资源折叠到“其它/诊断”；点击一条后出现：
- 「独立播放」：普通在线播放 + 128 MiB LRU 临时缓存；
- 「保存并播放」：先确认（包括占用空间、网络及权限）再提交持久下载，同时从持久缓存播放；
- 「复制链接」：按用户明确操作复制原始资源（展示时默认隐藏签名 Query），提醒资源地址可能含时效令牌；
- 后续：「选择清晰度」「字幕/音轨」「试播其它资源」。

**播放器**：
- 顶层：返回、标题、全屏/横竖屏；视频主体：Media3 PlayerView；底部：时间轴/倍速及失败提示；
- 仅在 **保存并播放** 模式展示下载面板：真实下载状态、百分比（未知总量显示“已保存 N MiB”）、采样速度、下载暂停/继续/重试、下载管理、**退出播放继续下载**。
- **播放暂停**只改变 `Player.playWhenReady`；**暂停下载**只改变 `DownloadService` 的停止原因；Activity `finish/onStop/onDestroy` 不取消下载。
- 后续提升：画中画、字幕/音轨、亮度/音量手势、历史断点、倍速记忆、后台音频，按需要逐项落地。

### 2.4 Downloads / Offline Library（独立管理页）

MVP 状态：排队/下载中/已暂停/网络等待/完成/失败/正在删除；展示进度、真实下载字节、错误类型；操作：播放、暂停、恢复、重试、确认删除。

下一增量：按「进行中/已完成/失败」分组、搜索筛选、批量删除、Wi-Fi 限制、低存储告警、用户可控优先级、剩余空间/任务配额、媒体合法导出（SAF）。

**保存完成**由 Media3 DownloadIndex 的 `STATE_COMPLETED` 确认，不以缓冲百分比、是否可试播或响应文件头替代。HLS/DASH 分段须逐个实际完成才可宣称离线。

### 2.5 网站规则（B5）

- 站点作用域声明式适配：识别 URL、排除广告视频、DOM 内容选择、标题/封面/选集提取、合法 URL 包装解析（限制层数）、资源分组、清晰度/线路规则、文本/音频/对话净化。
- 默认先提供**用户明确启用的站点级规则**，并能一键禁用单条规则，查看规则版本/来源/作用域。
- 支持 AndroidX WebKit feature-gated document-start Fetch/XHR 观察；不支持特性时降级原生网络请求 + DOM；不在任意页面无差别注入不受控 JSInterface。
- 不执行未经信任的远程脚本、不允许站点规则获得 Android 设备操作权限；数据收集遵从当前页面和用户行为。

### 2.6 Action Hub 与 AI（C 阶段）

- Action 采用明确的 `id / name / input_schema / capability / target / confirmation_policy / expected_result` 契约。
- 先实现**确定性、本地、可回滚**的操作：分享所选文本→指定目标、复制/保存正文、打开指定 URL、选中文本后的自定义搜索、用户授权的 Android Intent。
- 第二阶段才提供可选 Accessibility 动作，逐条显示目标 App、实际动作和系统权限，关键操作仍需逐次确认；支持撤销、取消、限时和审计记录。
- AI 只能提出或组合白名单 Action，并将计划展示给用户确认；不凭模型生成未经验证的 package/activity、任意手势或跨 App 绕过保护。

## 3. 整体技术架构与职责

```text
[Android 系统触发：桌面/分享/文本选中/磁贴/Deep Link]
                       |
        [RouterEntryActivity · Kotlin · 首帧]
         | 明确路由        | 设置           | 浏览
         v                 v                v
     [Intent Router] [Flutter Settings] [BrowserActivity]
                                                |
                             +------------------+------------------+
                             |                  |                  |
                       [Adblock/Reader] [Sniff + Resolver] [SiteAdapter]
                                                |
                                  [MediaResource + SafeContext]
                                                |
                                [MediaPlayerActivity / Media3]
                                        |            |
                                 [临时 LRU]  [持久 Offline Cache]
                                                     ^
                                                     |
                                   [DownloadManager + DownloadService]
                                                     |
                                          [DownloadIndex / Library]
 未来 [Action Hub] <----显式用户操作---- [Router / Browser / Share]
          |
    [可选 AI 规划层] --> 显示动作计划与逐步授权
```

| 层/服务 | 建议责任 | 不应承担的责任 |
|---|---|---|
| `RouterEntryActivity / NativeRouteStore` | 快速展示、规则快照、指定 App 执行与错误 | WebView、媒体缓存、下载、AI 初始化 |
| `BrowserActivity` | 标签导航、用户入口、权限提示 | 播放器长期状态、下载器执行循环 |
| `MediaSniffer / MediaProbe*` | 被动候选、有限用户主动验证、证据与排序 | 绕过 DRM、所有网络资源无限探测 |
| 新 `MediaResolver`（设计） | 规范 URL、源/子清单关系、播放上下文、诊断、站点适配 | 保持依赖平台 UI |
| `MediaPlayerActivity` | 媒体控制及当前会话 UI | 拥有下载后台任务的生命周期 |
| `MediaOfflineDownloads`（逐步拆分） | 单实例 Cache、DownloadManager、持久索引、任务控制 | 在 Router 冷启动初始化或无上限写磁盘 |
| `MediaDownloadService` | 用户主动启动的后台下载/通知 | 无限期前台存活 |
| `OfflineRepository`（设计） | 下载记录、展示元数据、文件配额、历史/迁移 | 将临时缓存误标为永久离线文件 |
| `Settings` | 规则、权限、配额、导入导出、回归诊断 | 第二套 Router UI |
| `ActionRegistry`（设计） | 可审计、可授权的动作定义与执行 | 用户不知情的设备操作 |

### 3.1 共享媒体数据契约（设计，非已实现 API）

```text
MediaResource {
  resourceId: local opaque id
  pageId, navigationGeneration
  canonicalUrl: internal URL, never raw-log
  displayHostAndPath: redacted URL
  type: HLS_MASTER | HLS_MEDIA | DASH | MP4 | AUDIO | UNKNOWN
  source: NETWORK | DOM | EXPLICIT_PROBE | SITE_RULE
  evidence: URL_HINT | REQUEST_ACCEPT | RESPONSE_TYPE | MAGIC_BYTES | PLAYER_READY
  safeHeadersRef: scoped identifier (UA/HTTPS Origin Referer only)
  validation: UNCHECKED | FORMAT_CONFIRMED | PLAYBACK_STARTED | FAILED
  streamGroupId, variantId?: optional
}
DownloadTask {
  taskId, resourceId, persistedRequestId
  state, bytesDownloaded, percentOrUnknown, stopReason
  createdAt, updatedAt, failureCategory, retryable
  storagePolicy, userInitiated=true
}
PlaybackSession {
  resourceId, mode=STREAM | SAVE_AND_PLAY | OFFLINE
  playbackPositionMs, playerError
  downloadTaskId?: optional
}
```

原则：UI 只拿展示/操作所需的裁剪模型；完整含 token 媒体 URL 只在应用私有的下载索引或安全上下文中使用，原则上不进入诊断日志/通知/剪贴板。删除任务应清理索引、缓存、专属 header 偏好和可识别的元数据。

### 3.2 数据与存储边界

- 路由规则：原有 SharedPreferences/OmniFlow JSON 格式可迁移，**不能改 ID 使旧配置失效**。
- 浏览器：标签内候选短期内存，历史与站点规则独立数据区。广告订阅失败保留上次成功版本。
- 临时播放器：128 MiB LRU，过期可自动删除，不显示“离线已保存”。
- 持久下载：Media3 `DownloadManager`、`DownloadIndex`、独立 `SimpleCache(NoOpCacheEvictor)`，不可从目录直接当 MP4 使用；索引会保存原始媒体 URL（可能带有效期签名），属于应用私有敏感数据，列表和通知默认只展示去敏路径。
- 下载库索引：后续增加自有库表与 Media3 状态 reconciliation；数据 schema 带版本号与迁移方案，严禁代码升级时直接删除老缓存。
- 用户导出：通过 SAF/DocumentProvider 明确授权目标路径，标明导出是否可生成可独立播放文件；HLS 分片缓存并不天然是单个 MP4。

## 4. 媒体下载协同设计（重点）

### 4.1 原则：同一份持久 Cache，不等于同一个网络请求

**当前 PR #22 现状**：下载器与“保存并播放”的播放器通过同一持久 `SimpleCache` 复用已缓存内容。但播放器使用 `FLAG_IGNORE_CACHE_ON_ERROR`，且未实现对“下载线程正在持有该 span”的细粒度协调；播放领先下载时仍可能独立请求相同段。

**目标 B4.2**：避免重复读取已缓存字节，并尽量协调正在下载的数据段，同时不得因为等待下载线程而让视频持续卡住。

1. MP4：按 Content-Length / Range / cache span 分析已缓存区间和正在写入的区间；已缓存立即读，正在写入可短暂协调；缺失区间允许播放器按缓冲需求读取。
2. HLS/DASH：把主清单、变体子清单和分片视为不同资源；针对清晰度/音轨选择构造明确 `DownloadRequest`；播放轨道应与下载轨道一致，才能有效复用。
3. 避免同时让两个 writer 无边界写同一 span；遵从 Media3 SimpleCache 锁语义，必要时采用“播放只读缓存 + 网络兜底”或有界等待，**不对所有播放一律打开 BLOCK_ON_CACHE**。
4. 用户拖动远位置时，播放器立即响应或给出缓冲状态；下载器调整请求优先级是后续优化，不把下载完成设置为播放前置条件。
5. 埋点按匿名资源 hash 统计：cache hit bytes、上游网络 bytes、重复范围请求 bytes、播放器首次可播时间、缓冲次数。指标不得包含签名 URL、Cookie 或用户浏览历史明文。
6. 减少重复流量属于 B4.2 **待测目标**，不能提前声称“仅请求一次”。

### 4.2 后台下载可靠性

- 下载由**用户主动**启动的前台服务承接，并提供 Android 系统通知。单个 Activity 退出不能删除任务。
- Task 状态必须持久化，网络断开进入等待/可恢复状态；失败显示 HTTP 403/404、TLS/超时、磁盘不足、不可恢复/临时失败类别。
- Android 15+ 且应用 target API 35+ 时，`dataSync` 前台服务在后台有**24 小时累计 6 小时**限制；不能宣传“永不停止”，需正确处理 `onTimeout`、安全停机、系统重新许可的后续任务调度与 UI 提示。
- WorkManager / 用户主动数据传输作业可作为恢复能力的候选，但必须与 Media3 的 DownloadIndex、启动权限及用户主动性一致；不依赖 BOOT_COMPLETED 偷启受限制的 FGS。
- 不启动第二个同时指向同一缓存目录的 `SimpleCache`。限制同时下载任务数和并发请求。

### 4.3 存储容量与退让

- 现在 PR #22 仅在开始前检查约 512 MiB 空余，并非**真正的硬限制**。下一阶段必须提供用户可见的「下载占用 / 可用空间 / 下载容量上限」。
- 第一版建议配置为「保留系统剩余空间 ≥512 MiB」以及**用户可配置**的离线库容量软/硬上限；默认大小要根据不同设备可用空间确定，不能对所有用户写死多 GB。
- 低空间先暂停任务并给出明确原因；自动清理仅作用于 128 MiB 临时缓存，**永久下载须用户确认删除**。
- HLS/DASH 总量难准确预估，下载中持续检查已缓存字节；无法确认大小时提示“预计大小未知”。

## 5. 网络、安全与隐私

1. **内容范围**：公开或用户有权访问/保存的 HTTP(S) 媒体；不提供 DRM 绕过、付费破解、非授权拷贝。
2. **站点上下文**：最小原则；只继承被验证的 UA/HTTPS Origin Referer。若日后支持登录态，需要单独站点授权、严格作用域和过期机制，禁止全局自动复制 Cookie。
3. **探测安全**：用户确认后有限请求；限制公网 HTTPS、并发、响应字节、超时；在实际 DNS socket 解析端拒绝私网/回环/保留地址，禁止跨站不安全重定向与代理。
4. **隐私展示**：签名 Query 仅内部使用；不显示在通知、崩溃报告、普通日志。复制资源链接需要明确手动操作。
5. **网站规则隔离**：站点级声明式数据，不接受无权限边界的远程脚本；每条规则可停用、可回滚、可追踪版本。
6. **权限渐进**：联系人/日历/通知/无障碍按需提示；拒绝权限时核心 Router 能用。Android 高版本受限设置由用户按系统流程处理。
7. **数据备份**：OmniFlow JSON 规则单独备份；媒体临时缓存不用备份，下载记录迁移和文件库备份单独讨论。

## 6. 阶段里程碑与优先级

| 顺序 | 版本/阶段 | 完成内容 | 先决条件 | 交付门禁 |
|---|---|---|---|---|
| M0 | **B4.0b 收口** | PR #22 下载服务、私有缓存、保存/暂停恢复/删除 | Debug+Profile 已通过，需用户实机 MP4/HLS | 下载完成后断网播放与暂停恢复证据；否则保持 Draft |
| M1 | **B4.1 下载可视化** | PR #23 播放器进度/速度、通知、退出继续下载 | M0 成立，并有 B4.1 双包 CI | 播放暂停不暂停下载，退出后管理页/通知可见 |
| M2 | **B4.2 下载引擎可靠性** | 请求复用与缓冲协调、磁盘硬配额、失败类型、HLS Headers/轨道、网络恢复 | M0/M1 实机基线 | MP4/HLS、弱网、断网、多任务、低空间无数据损坏 |
| M3 | **B4.3 播放器体验** | 横屏手势、字幕/音轨、历史续播、倍速记忆、画中画/后台音频按需 | B4.2 基础稳定 | 日常操作不依赖网页重新嗅探 |
| M4 | **B5.0 浏览器内容操作** | 站点声明式规则、网页内容净化、选集/切线、合法媒体导出、阅读/对话提取 | 稳定 Browser/MediaResolver | 两个以上真实规则场景可独立启停/回退 |
| M5 | **C1.0 Action Hub** | 分享/文本选中→目标动作，注册、授权、执行、反馈、错误恢复 | 权限/数据模型评审 | 用户操作全部可见、可取消、严格指定目标 |
| M6 | **C2.0 可选 AI 辅助** | AI 规划确定性 Action，逐步确认、多 App 受控执行 | Action 白名单与安全审计 | 可解释/可打断，不依赖隐形特权 |

未达到上一阶段的关键验收条件，不应以并行开发规模和提交数量替代稳定性。M2 与 M3 可以拆成独立小 PR，但不得回退已通过的嗅探播放主线。

## 7. 质量目标（设计验收目标，不是现测数据）

| 维度 | 首期门禁 |
|---|---|
| Router | 唯一 Launcher Router；启动代码无媒体下载/Flutter 设置/WebView 初始化路径；主观点击后响应的问题保留后续专项基准 |
| 搜索路由 | 指定 App 失败明确错误，0 次未经同意跨 App 兜底；规则升级不得丢失 |
| 媒体选择 | 资源候选可点击；同一标签离线探测结果不串页；播放失败可人工换源 |
| 下载准确性 | 只有 Media3 `STATE_COMPLETED` 可显示“已下载完成”；未知总量不伪造百分比 |
| 退出语义 | 播放暂停、播放器退出不发暂停/删除下载指令；后台是否继续需真实设备证明 |
| 离线 | 无网络播放已完成的公开 MP4/HLS 资源，在设备上实测后才宣称支持该站点 |
| 空间 | 低空间明确告警，无无上限隐形占盘；持久内容不得被 LRU 自动清理 |
| 隐私 | 通知/日志/诊断不泄露 Cookie、Authorization、媒体签名 Query；保存要求用户主动确认 |
| 测试 | Kotlin JVM / Flutter analyse+test / Python guard / Android Debug/Profile 全绿，加上对应实机正反案例 |
| 兼容 | 浏览器/广告过滤/媒体/路由，旧数据与旧版 APK 升级回归通过 |

**测速专项仍后置**，不虚构冷启动 ms、下载吞吐或缓存命中率阈值。等获取可重复的真机数据再设严格量化目标。

## 8. 发布、CI 与分支策略

- 原则：每个 PR 有明确基线、验收文档、测试记录及 rollback 方式。主线可用性优先，不能为了完成路线图把 Draft 功能提前合并。
- **当前事实（2026-10-22 核查）**：`main` 已到 B3.2b，B4.0b 的 [PR #22](https://github.com/sunsimilarsun/OmniFlow/pull/22) 仍为 Draft（其 CI #173 Debug/Profile 通过），B4.1 的 [PR #23](https://github.com/sunsimilarsun/OmniFlow/pull/23) 是基于 PR #22 分支的 stacked PR（#175 Android Debug/Profile 均成功，真实设备下载与离线播放仍待验收），均未合并 main。
- 合并顺序：PR #22 实机验收通过 → 仅当下载的基础行为可靠才合并 main → PR #23 对齐新 main 并验收 → B4.2/后续小增量。
- 独立 `b4probe` Profile 测试包不覆盖普通应用，也不能代替同包名升级/用户数据迁移测试；不要建议用户卸载正式包“解决签名冲突”。
- 不在 GitHub Actions 中自动提交/推送源码回 main；CI 只读取源码、构建、测试、上传 Artifact、必要时发布明确标记的 Preview。
- 保留可回退的前一个稳定 APK；版本号与 release 标记须与 commit SHA 和实际验收一致，Preview 不能伪称正式发布。

## 9. 本期决策与后续评审

**立即优先完成**：M0/M1 真机下载闭环和已实现代码的可靠性；用这个闭环驱动 B4.2。**暂缓**：增加更多播放器内核、无限 JS Hook、第二 APK、SearchEvo ZIP 入口复活、AI 自主操作和启动专项基准。

**待评审的设计选择**：
- 媒体库的默认空间预算及“低空间暂停”阈值，须基于测试手机实际空余容量；
- HLS/DASH 多轨下载如何选择清晰度和字幕，用户是否偏向默认“仅当前播放轨道”；
- 下载服务恢复策略（Android 15+ 前台服务限时、Wi-Fi 限制、通知权限）需跟随目标 SDK；
- 未来站点规则使用声明式 JSON DSL 还是安全限定的本地脚本；首期偏向 JSON DSL；
- AI 动作是“用户逐步确认”默认，哪些安全低风险动作允许快捷信任，必须后续逐项决定。

> 相关规格：[B3.2 源码对照](HIKERVIEW_SNIFF_REFERENCE.md) · [B4.0b 下载整合](https://github.com/sunsimilarsun/OmniFlow/blob/feat/media-download-integration-b40b/docs/MEDIA_B40B_INTEGRATION.md) · [B4.1 播放器下载操作](https://github.com/sunsimilarsun/OmniFlow/blob/feat/media-download-controls-b41/docs/MEDIA_B41_DOWNLOAD_CONTROLS.md)。
