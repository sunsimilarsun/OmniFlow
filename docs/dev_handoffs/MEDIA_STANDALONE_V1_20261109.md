# OmniFlow Media 独立 APK 开发交接 — 2026-11-09

后续继续优化已单独交付，见 [优化交接与当前边界](MEDIA_STANDALONE_OPTIMIZATION_20261109.md)。本文的 82 项测试和网络字节数据是优化前记录；后续已缩小 MP4 首段、修复控制／清理竞态，并核实 API 31 及以上尚无额外持久 Job 唤醒实现，不能沿用本文对 PlatformScheduler 的泛化描述。

## 交付性质与基线

本轮实际修改了独立 Media 工程、既有播放/下载/缓存接线、协议接收、测试夹具和 Windows 构建脚本。交付为**源码候选及可核对的实际 JVM/HTTP 证据**，尚未交付已构建 APK；Windows 构建、安装与设备验收仍为未执行。

- 仓库：`sunsimilarsun/OmniFlow`。
- 工作分支：`feature/media-standalone-v1-20261109`。
- 重新读取 GitHub `main`，并核对本地 `origin/main`，实际 `BASE_SHA`：`a6ebc5a012287c7c788e068266f333b42af01d81`；提交前再次读取仍为此值。
- 安装身份：沿用有效独立应用规范的 `dev.omniflow.media`；UI 名称 `OmniFlow Media`。
- 采用独立 worktree；现有 Search、并行 Browser worktree 的未提交改动保留，未覆写、暂存或合并。
- 同名 Media 独立分支开始时不存在；核查了旧 `feature/media-zip-v1-20261029`，其中新增内容属于旧 ZIP 交付路线，不合入新工程。
- 读取仓库 `AGENTS.md`、`OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md`、Media 背景会话/缓存/严格离线/下载控制/模块交接文档和相关源文件。旧 Core/ZIP 文档只用于识别历史实现，不作为新产品路线。
- 源码提交与实际变更清单由本分支 Git 历史及证据目录的交付索引给出；没有直接修改 `main`、合并 PR 或启动 Actions。

## 初始核查与立即修复

| 核查项 | 初始结果 | 本轮实际处理 |
|---|---|---|
| 播放权威所有者 | 已有 MediaPlaybackService / PlaybackSessionOwner 的单一 ExoPlayer / MediaSession | 复用；独立 Activity 使用 MediaController，保留音频焦点、耳机断开、后台通知和 PiP |
| 缓存一致性 | 临时播放 LRU 与持久下载缓存分开，namespace 不同 | MediaPlaybackCache 改为统一缓存 facade，一个 SimpleCache + 一个 DownloadManager/DownloadIndex |
| 下载持久接受 | 旧 enqueue 发 Service Intent 后立即返回 STARTED | 新接线等 DownloadIndex 真实记录，再完成请求回执持久化；旧同步入口仅保留兼容并标记 deprecated，独立入口不使用 |
| 并发与 seek | 共享 Cache 本身不能证明锁竞争或重复下载已解决 | 范围已知的资源用真实 256 KiB hole lock；实际并发服务端字节与未下载位置读取测试 |
| 完成复用 | 完成记录不等同于完整可用缓存；易重新走在线播放 | 渐进式完成证据核对范围与长度；完成资源自动严格离线，缺片失败；冻结自适应 streamKeys |
| UI 与独立启动 | 既有播放器/下载页依赖旧宿主入口与部分全局 UI 资源 | 独立 applicationId/Manifest/启动页，复用播放器与下载页，加入媒体库和轻量 Media UI 工具 |
| 外部协议 | 旧 MediaCapabilityPortAdapter / Codec 为宿主内部接口，不是独立 APK 接收服务 | 不打包旧 adapter；新增可见的 V1 接收 Activity、严格 parser、请求账本与实际 Browser codec 互操作测试 |

没有重建播放器、下载状态机、下载数据库或缓存引擎。新增的请求账本仅负责外部 requestId 幂等，不能替代 DownloadIndex；最近播放记录仅保存 UI 历史和位置。

## 主要源码归属

| 范围 | 入口与文件 |
|---|---|
| 独立构建 | `apps/media/settings.gradle.kts`、`apps/media/app/build.gradle.kts`、`native-sources.txt`、Manifest/resources、`scripts/build_media_standalone.ps1` |
| 播放与 UI | `MediaMainActivity`、`MediaPlayerActivity`、`MediaPlayerPanel`、`MediaPlaybackService`、`PlaybackSessionOwner`、`MediaDownloadsActivity`、`DownloadTaskProjection` |
| 持久下载与统一缓存 | `MediaOfflineDownloads`、`MediaPlaybackCache`、`MediaDownloadService`、`MediaBoundedCache`、`MediaResourceIdentity`、`MediaValidatedDataSource`、`MediaHttpDataSources`、`MediaNetworkPolicy` |
| 本地文件与历史 | `MediaLocalSourcePolicy`、`MediaPlaybackHistoryStore`、`MediaPlaylistStore` |
| 公共协议与接收 | `apps/media/app/src/main/java/dev/omniflow/media/`、`docs/contracts/media-handoff-v1.md`、`interop/contracts/media-handoff-v1/` |
| 验证 | `apps/media/tools/`、Media native tests、Robolectric wrappers、Android cache instrumentation wrapper、`apps/media/evidence/20261109/` |

根构建配置无需修改；本轮没有根 Gradle 变更，所以没有把其他 APK 的构建风险混入 Media 提交。原 Media Kotlin 包名保持不变，独立安装身份在 Manifest/Gradle 明确注册。

## 已实现的核心行为

1. **三种模式接真实任务。** 仅播放不自动创建持久下载；仅下载不自动打开播放器；边下边播先写入任务，再播放共享缓存。
2. **资源身份与请求幂等分离。** 完整 URL query 与安全请求上下文参与资源 ID；requestId 仅在独立账本中幂等。重复保存复用既有请求，用户暂停不会被暗中解除。
3. **共享缓存与保护。** NoOpCacheEvictor 保留保存内容；保存/准备/播放引用和删除墓碑防止临时清理误删。容量统计、阈值检查、显式临时清理和下载删除均接线。
4. **并发 hole lock 有界。** Range 已知时同一未缓存区间的写锁限制为 256 KiB，其他未锁区间可按需获取。没有每次 seek 新建整份任务；并发上限为 2 个持久下载，此为配置值而非设备吞吐测量。
5. **恢复前检查版本。** 校验可用 ETag/Last-Modified/长度/重定向目标；不能给无校验的旧字节事后补上新 ETag。200/206/416、短响应和内容变化有固定错误路径，不无限重试过期链接。
6. **离线轨道冻结。** 真实 DownloadHelper 准备 HLS/DASH 下载，拒绝无结束直播与 DRM 轨道；离线 MediaItem 使用原 DownloadRequest streamKeys。测试证明指定的 HLS/DASH 资源可完整 cache-only 读出，设备 DownloadHelper 选择与解码仍待验证。
7. **后台所有权分离。** 播放服务为 mediaPlayback；下载服务为 dataSync。Media3 Requirements 与 PlatformScheduler 处理普通网络等待；超时持久停止。强行停止不承诺继续，前台恢复不清除用户暂停。
8. **文件与导出。** SAF 本地文件/持久 URI 检查、播放位置、四类媒体库入口；已完成渐进式文件 cache-only 重建导出。HLS/DASH 合并导出明确未实现。
9. **外部接收与隐私。** 可见确认、大小/type/scheme/header/URI grant 校验；先持久任务及回执后返回 accepted。固定公开错误，不回传原始异常。Cookie/Authorization 当前拒绝，未实现的授权转移不伪装为支持。

轨道选择的具体限制、非 Range 降级、空间阈值与后台行为矩阵见 [应用 README](../../apps/media/README.md)。

## 实际测试证据

完整命令、源码 SHA-256、原始 JUnit 日志和服务器统计存于 [证据目录](../../apps/media/evidence/20261109/README.md)。测试不使用手写 Android API stub 替代真实 API。

最终冻结源码运行：**82 项 JVM/JUnit 通过**（包括下面四类真实 Media3 集成场景），HTTP 夹具自测 **8 项通过**，生产 Browser/Media codec 互操作 **9 项通过**。独立源码边界检查通过，包含 35 个 Media canonical 源文件、总计 40 个生产 Kotlin 源文件；一个 ExoPlayer 构造点、一个 SimpleCache 构造点。源码类型检查和这些测试没有执行 Android Gradle APK 构建。

### 并发持久字节路径

真实 Media3 `SimpleCache` / `CacheDataSource` / `CacheWriter` 配合生产 bounded cache、HTTP 校验器和 OkHttp adapter，在 Robolectric Android 15 SQLite 环境下执行：

- 资源实体 **2,097,152 B**，服务器实际正文 **2,097,152 B**，**9 个 Range**，最大范围 **262,144 B**。
- 在下载完成前请求偏移 **1,572,864**；该区间在顺序下载结束前成功取得。
- 再次完整缓存填充新增正文 **0 B**；随后 cache-only 完整读出新增网络 **0 B**。
- 忽略非零 Range 的 200 在客户端消费正文前拒绝；这仅表示客户端读取 0 B，不能声称服务器绝对没有发送缓冲中的字节。
- 版本变化、校验器缺失、短 206、异常 416 等路径有真实 HTTP 场景/纯策略测试。

这个场景使用实际下载缓存写入器，**不是完整 ExoPlayer + DownloadService 设备运行证明**。

### 真 MP4 数据与元数据布局

ffmpeg 合成 24 秒 H.264/AAC 视频。头/尾 `moov` 文件均为 **3,056,397 B**。真实 Mp4Extractor 各解析 **2 条轨道、1,702 个 sample**；尾部元数据触发两次重开，偏移 **3,042,927** 与 **48**。cache-only 中点 seek 后各继续读取 **852 个 sample**，新增网络为 0。

服务端计量：head **3,056,397 B**（无重叠），tail **3,318,493 B**（重叠 **262,096 B**）。原因是首个 256 KiB 响应在提取器读到 48 B 后 seek 时已由服务器发出，后续缓存仍需补足未消费数据。明确保留这个有界重复证据，不用客户端已消费字节掩盖网络浪费。该测试不解码、不渲染，不把提取耗时当作设备首帧。

### HLS / DASH

- HLS：实际 HlsDownloader 保存低码率视频与中文分离音轨，**30 个离线资源 / 1,217,073 B**；包括相对路径子清单、初始化分片及全部所选分片，没有请求高码率/英文轨道。
- DASH：实际 DashDownloader 保存视频与音频，**27 个离线资源 / 3,057,735 B**。
- 两类全部所选资源通过无 upstream 的 CacheDataSource 读取。夹具的 57 次自适应媒体请求共 **4,274,808 B**；离线读取不补网络。
- 测试使用显式冻结 StreamKeys，不代表设备 DownloadHelper 默认轨道选择、加密 HLS、DRM 或真实视频播放已测。

### 协议

Media parser/账本/上下文套件有 **31 项**，并纳入最终完整 JVM 运行。实际 Browser 生产 codec 与 Media codec 同时编译的 **9 项**互操作测试通过；另有旧上下文调用回归 **4 项**通过。它们不能标记为“双 APK 联调完成”。

### 持久下载索引重建

真实 DownloadManager `addDownload(request, USER_PAUSE)` 的回调时，DefaultDownloadIndex 已有记录；未手工写入索引。释放并重建 manager、SimpleCache 和 database provider 后，URI/query、MIME、request data、两条 StreamKey `0.0.1` / `0.1.0`、STOPPED 状态和用户暂停原因仍存在。全局 `resumeDownloads()` 不清除该暂停，HTTP 初始化计数为 0。该项已纳入 82 项测试；它验证持久记录重建，未模拟或证明 OS 杀进程、前台服务、强停、重启或调度唤醒。

## M0–M3 验收状态

| 阶段 | 本轮已落地 | 仍需执行 |
|---|---|---|
| M0 独立 APK 与接线 | 独立工程、编译闭包、组件注册、UI 接现有 Media3；真实 API 类型检查 | Windows Gradle/资源/R8/签名构建，单独安装启动 |
| M1 持久下载／边下边播 | 持久接受、共用缓存、Range 锁、版本检查、真实 HTTP 复用与 MP4/HLS/DASH 数据链路 | 真机下载未完成时出画面/seek、DownloadHelper 默认选择、整部断网播放 |
| M2 列表／恢复／媒体库／协议 | 状态控制、持久记录、条件保护、SAF、历史、严格离线、回执账本 | 真实权限拒绝、页面退出/划走/系统杀进程/重启/强停逐项行为、导出可读性 |
| M3 双 APK／异常／性能 | 真实双 codec、异常策略、可控服务器、脱敏性能采集钩子 | Browser 真发送端交接、系统后台限制、首帧/PSS/并发吞吐/APK 大小 |

## 下一次 Windows / 设备验收顺序

1. 在独立干净 checkout 使用 README 的 Windows 命令构建优化 benchmark ARM64 测试包，保存实际 SHA/签名/大小；debug 包只用于诊断。不得用 GitHub Actions 补做，除非用户另行明确授权。
2. 只安装 Media：测试 URL 的三种模式、MP4/HLS、SAF，以及系统 VIEW/SEND，确认无 Core/Browser/Search 依赖。
3. 用限速夹具启动边下边播，分别记播放位置、缓冲范围与持久下载字节；未完成时 seek，记录全部 Range、服务端发送量、重叠及任务数。
4. 重复相同 requestId、不同 ID 同资源、切换仅播放到保存、暂停播放/下载、取消/删除正在使用资源，核对复用与引用保护。
5. 对 MP4/HLS/DASH 完整下载后切断网络并完整播放，包括音频/字幕/清晰度约束；不能只播放开头，也不能依赖 Browser 常驻。
6. 逐项运行无 Range、416、断网、空间不足、未知长度、连接中断、过期链接、同 URL 内容变化、HLS 清单/分片缺失；检查固定错误与可操作降级。
7. 分开记录关闭 Browser、关闭播放页、最近任务划走、系统回收、重启、强行停止。记录 Android 版本、通知权限、网络条件、用户暂停状态及恢复动作。
8. 使用真实 Browser 已构建 APK 发送四种操作并收 ActivityResult；目前源码 codec 通过不能替代此项。
9. 运行渐进式 SAF 导出并由其他软件读取；测启动、首帧、PSS、并发和 APK 体积。没有测量前不写“优化了多少”。

## 给 Browser Agent

冻结字段、24 KiB 上限、128 字符 requestId、URI/header 规则、回执和错误码以 [media-handoff-v1.md](../contracts/media-handoff-v1.md) 为准，JSON 示例在 `interop/contracts/media-handoff-v1/`。

兼容已读到的真实发送端：action `dev.omniflow.media.action.HANDOFF`；package `dev.omniflow.media`；JSON 放 `dev.omniflow.media.extra.REQUEST`；回执在同一 REQUEST extra，同时镜像 RECEIPT；回执不额外带 `version`。可选上下文使用 `resourceOrigin`。`accepted` 仅表示持久接受，`RESULT_UNKNOWN` 使用同一个 requestId 对账，不自动新建整份下载。

Media 不读取 Browser 的 CookieStore、数据库、私有文件或进程，不修改 Browser 业务代码。当前 Browser 对未知 reason 的通用显示映射见协议文档，后续由发送端分支补齐显示。

## 交付前保护核对

当前 `main` 两个 workflow 文件均仅 `workflow_dispatch`，Media 分支没有关联既有 PR；未修改 workflow。源码只写入独立 Media 分支，不触发 Actions，不创建或合并 PR。现有 root Gradle、Search 与 Browser 业务文件保持基线状态。

本环境只有 Linux JVM 验证能力，没有可用的 Windows 构建主机或 Android 设备。因此未运行 Windows PowerShell/Gradle APK 构建，未生成 APK；不能提供不存在的 APK 路径、hash、签名或真机性能数据。Windows 构建脚本只在实际成功后输出这些证据。
