# OmniFlow B4 媒体播放、下载、离线完整交付规格（2026-10-22）

> **当前状态提示（2026-10-22 夜间审计）**：本文件属于交付规格，不表示所有条目已实现；B4.0b/B4.1/M0.1 已合入 main，B4.2 #26/#27 和重复下载修复 #28 仍待完整验收。版本事实请查 [README](../README.md) 和 [ROADMAP](ROADMAP.md)。


状态：**技术与交互设计稿 v1.0，非已实现功能说明**。配套 [产品总设计](OMNIFLOW_MASTER_DESIGN_20261022.md)。前置开发候选：[PR #22 B4.0b](https://github.com/sunsimilarsun/OmniFlow/pull/22)、[PR #23 B4.1](https://github.com/sunsimilarsun/OmniFlow/pull/23)。任何“通过”的陈述须标明自动化还是实机。

## 1. 用户闭环与 5 种工作模式

| 模式 | 用户动作 | 播放行为 | 下载行为 | 存储 |
|---|---|---|---|---|
| STREAM | 「独立播放」 | Media3 网络/临时缓存 | **不创建**持久下载 | 128 MiB LRU；随时可能淘汰 |
| SAVE_AND_PLAY | 「保存并播放」→确认 | Media3 读共享持久缓存，不足时联网 | DownloadService 独立后台保存 | 不自动淘汰的用户保存区 |
| DOWNLOAD_ONLY | 播放器退出后继续保存，或下载管理添加任务（未来） | 无播放器 | 下载持续，受系统权限/限时影响 | 同上 |
| OFFLINE | 点击已完成任务「播放」并处于无网络环境 | 只读持久缓存；不得静默联网 | 无需再下载 | 同上 |
| RETRY / RECOVER | 任务失败/系统中断后用户选择「重试/恢复」 | 可选继续播放 | 按可恢复条件继续下载；保留已完成片段 | 同上 |

**强制验收语义**：`PausePlayback` 不调用下载暂停；`PauseDownload` 不调用 ExoPlayer 暂停；`FinishPlayer` 不调用下载删除/暂停。允许用户关闭页面后因 OS 策略暂停下载，但界面须能解释原因。

## 2. 信息结构与页面线框（MVP）

### 2.1 嗅探资源面板

```text
┌──────────────────────────────────────┐
│ 媒体资源（3）          [深度识别]     │
│ 目前 2 条有格式证据，1 条待确认        │
├──────────────────────────────────────┤
│ HLS 主清单 · 网络验证                 │
│ cdn.example.org / path/master.m3u8  │
│ [独立播放] [保存并播放] [更多…]        │
├──────────────────────────────────────┤
│ MP4 · HTML5 元素 · 未验证             │
│ media.example.org / watch/video.mp4 │
│ [独立播放] [保存并播放] [更多…]        │
└──────────────────────────────────────┘
```

- **实际实现演进**：现阶段已有 AlertDialog `setItems`；先稳定功能闭环，再拆为原生 BottomSheet/独立候选页。不可重新出现 `setMessage + setItems` 隐藏列表的问题。
- 展示永远使用 **域名 + 路径去敏**，不是完整签名 URL；复制完整链接需要显式操作。
- 识别依据分层：URL/Accept 猜测、网络 HEAD/Range 内容证据、Media3 `STATE_READY`，三者不可合并称“整片可播”。
- HLS `master` 和 `media` 分清；`ts/m4s` 分片不进入默认列表；多清晰度资源按“线路→清晰度”分组。
- 同网页广告片段、短片可标候选但不可未经证据自动丢弃；换源由用户点选。

### 2.2 媒体播放器（保存并播放模式）

```text
┌──────────────────────────────────────┐
│ ← 返回                      标题      │
│                                      │
│                视频                   │
│            Media3 PlayerView          │
│                                      │
│       ▶    00:12 / 01:25:30          │
├──────────────────────────────────────┤
│ 正在下载 · 42.6%     [暂停下载]        │
│ 已存 362 MiB · 2.1 MiB/s（估算）      │
│ █████████░░░░░░░░░░                   │
│ [下载管理]       [退出播放，继续下载]   │
├──────────────────────────────────────┤
│ 倍速 · 字幕/音轨（后续）   换源        │
└──────────────────────────────────────┘
```

- 下载状态与播放缓冲独立。播放器可能在下载 20% 时播放 30%，不应错误地显示“离线已保存 30%”。
- 任务总量不确定时显示「已保存 362 MiB · 总量未知」，进度条使用不确定态；不提供估算剩余时间假精度。
- 播放失败时展示 HTTP/Media3 错误类别及「重试播放」「尝试其他资源」，不自动跳到其它 App。
- 通知栏、下载管理、播放器三个界面使用同一 `DownloadStatus` 映射。
- 普通播放**不展示**永久下载面板，不因进入播放器而开启后台下载服务。

### 2.3 下载管理

```text
媒体下载         占用 1.6 GiB / 可用空间 8.2 GiB
[进行中 2]  [已完成 5]  [失败 1]

● HLS · 正在下载 · 已存 362 MiB · 总量未知
  [播放] [暂停] [详情] [删除]

● MP4 · 已完成 · 796 MiB
  [离线播放] [导出（后续）] [删除]

● MP4 · HTTP 403 · 授权可能已过期
  [查看原因] [重试（需要新有效链接）] [删除]
```

- 列表可从当前活动任务及持久 `DownloadIndex` 合并，不可只有每 1.8 秒重新读取旧索引导致长时间显示 0%。
- 完成文件、暂停文件、失败文件不能用同一个绿色“下载完成”状态；删除先二次确认，删除成功后清理缓存、索引和专用安全 header。
- 允许「返回播放器」和「仅管理下载」两个入口，避免因关闭播放器就丢失管理能力。
- 任务带可见来源网站和创建时间，不保存用户可见的明文签名 Query。

### 2.4 通知

- 单任务：`OmniFlow 正在保存媒体 · 42.6% · 362 MiB`，进度条点击进入管理；
- 多任务：`正在下载 2 项`，列表页展示分任务进度；
- 未知总量：不显示假百分比，显示已保存字节；
- 失败/系统暂停：明确原因及打开管理入口；不要把 403 当作网络断开。
- Android 13+ 通知权限须按需处理；权限被拒绝时的下载政策应在目标 SDK / OS 下明确，不应承诺能隐形无限后台下载。
- Android 15+ `dataSync` 6h/24h 限时和安全停止/恢复方案需要实机验证，见官方 [前台服务超时](https://developer.android.com/develop/background-work/services/fgs/timeout)。

## 3. 状态机与事件定义

```text
USER_CONFIRM_SAVE
   |
   v
CREATING_TASK -> QUEUED -> DOWNLOADING ------> COMPLETED
                     |           |
                     |           +-- network --> WAITING_NETWORK -> QUEUED
                     |           |
                     |           +-- userPause -> STOPPED -> userResume -> QUEUED
                     |           |
                     |           +-- permanent error --> FAILED -> retry -> QUEUED
                     |           |
                     +---------> REMOVING -> REMOVED

同时独立存在：
PLAYING <-> PAUSED_PLAYBACK -> ENDED
             (与下载 STOPPED 不联动)
```

Media3 实际 enum 及 stop reason 是执行层的最终事实；`WAITING_NETWORK` 是**UI 聚合诊断态**，不得误写为 Media3 原生 `Download.STATE_WAITING_NETWORK`。进程重启需从 `DownloadIndex` 恢复可观察状态，之后是否自动执行由平台可用的调度策略决定。

| 用户事件 | 控制器动作 | UI 反馈 | 不允许的副作用 |
|---|---|---|---|
| `PLAY` | Player.play() | 播放图标/时间轴 | 不偷偷创建下载 |
| `PAUSE_PLAYBACK` | Player.pause() | 播放已暂停 | 不触发 download stop reason |
| `SAVE_AND_PLAY` | 用户确认→DownloadService.add→启动播放器 | 创建任务、显示真实状态 | 不绕过下载确认/通知约束 |
| `PAUSE_DOWNLOAD` | DownloadService.setStopReason(id,USER_PAUSED) | 下载暂停 | 不暂停 Player、不删除已存数据 |
| `RESUME_DOWNLOAD` | 清除 stop reason | 继续/等待网络 | 不清除既有片段 |
| `EXIT_PLAYER_KEEP_DOWNLOAD` | Activity.finish() | 返回网页，可从通知管理 | 不调用 sendRemove/stop |
| `DELETE_DOWNLOAD` | 用户二次确认→RemoveDownload | 删除中→消失 | 不默默删除其它任务 |
| `RETRY_FAILED` | 根据原请求重试或要求新链接 | 显示恢复/不可重试理由 | 不丢失安全 headers |

### 3.1 下载状态模型建议

```kotlin
data class DownloadStatus(
  val taskId: String,
  val state: DownloadState,
  val bytesDownloaded: Long,
  val percentDownloaded: Float?,    // null = 总量未知
  val estimatedSpeedBytesPerSec: Long?,
  val failureCategory: FailureCategory?,
  val updatedAtMs: Long,
)
```

不可将播放 buffer、HLS 分片索引数或 HTTP HEAD Content-Length 无条件转换成媒体下载完成百分比。UI 最多每 1～2 秒更新；不可在 Router 创建计时器或观测订阅。

## 4. 可复用 Cache 与不重复流量（B4.2）

**当前实现基线**：`MediaOfflineDownloads.kt` 下载与播放使用同一 `SimpleCache(filesDir/media_downloads_v1)`，但 `CacheDataSource` 在缓存锁冲突或错误时可能向上游另行请求，因此仍可能出现双线拉取。

**迭代验证路径**：
1. 建立无敏感 URL 的调试计数：按匿名任务记录 `playerUpstreamBytes`、`downloadUpstreamBytes`、`cacheReadBytes`、`overlapRangeBytes`、`firstFrameWaitMs`、`rebufferCount`。
2. **MP4**：构造可控 20～50 MiB 支持 Range 的测试服务器，验证“已缓存段→播放器完全从本地读取”“正在下载段→允许有限等待与快速回退网络”“拖动远处→播放器不因下载锁无限阻塞”。
3. **HLS**：以主清单、媒体清单和分片 URL+轨道 ID 进行资源关联。先选单一清晰度 VOD、下载同一轨道；避免播放 720p 而后台保存 1080p 被误称“重复拉取”。
4. **唯一 Cache 所有者**：当前进程只有一份 SimpleCache 实例；不直接读取/写入分片目录。根据 Media3 对缓存锁的推荐使用数据源，不能任意共享裸文件流。
5. **失败隔离**：下载中断不能使播放器立即崩溃；播放网络失败不应污染已成功存储的任务数据。完成后的离线播放应能把 upstream 禁用或按用户离线模式阻止上网（设计改进，非当前默认保证）。
6. 基于实测控制：只有在缓存命中率和重复网络请求有可观测数据之后，才考虑分片抢占/优先级调度；**不无条件启用 `FLAG_BLOCK_ON_CACHE`**。

## 5. HLS / DASH 下载（B4.2）

- 首期：HLS VOD 单一清晰度、带简单公开资源的 MP4；DASH 作为兼容候选，不同时承诺所有 DRM/加密/多音轨内容。
- 使用 Media3 下载请求/下载帮助工具为用户选定的轨道生成请求，明确音频、字幕、视频轨选择；避免下载所有码率造成占盘。
- 必须能区分 master playlist 和 media playlist，检查分片 URL 是否有不同 Host；授权规则只绑定明确允许的站点/媒体资源组，禁止把 Origin Referer 无限制转发所有第三方域名。
- 签名/Token 过期、Cookie 认证缺失、HTTP 403、跨源子清单失败时保留部分下载并显示真实原因，不自动伪造可下载的替换 URL。
- `Download.STATE_COMPLETED` + 实机飞行模式播放，才算离线资源验收；Media3 缓存形式不等于 MP4 文件。
- 后续 SAF 导出必须验证版权、片段类型及目标格式：MP4 可以在具备完整流/正确封装时导出；HLS/DASH 多分片不能仅复制缓存目录并声称导出成 MP4。

## 6. 断点续传与存储（B4.2）

- 创建前低空间警告与任务大小预估；未知大小标识“总量未知”，下载过程周期检查磁盘剩余。
- 建议三层预算：`temporaryPlaybackCache`=128 MiB LRU、`userDownloadsSoftLimit`（可配置，发告警）、`hardFreeSpaceFloor`（安全停下载，默认建议至少 512 MiB 可用空间作为初步策略）。
- 不自动清理用户明确保存的内容；超过软预算允许用户清理；触发硬余量保护要安全暂停、保留索引与已缓存数据，不应直接抛崩溃。
- 如果恢复后签名 URL 已过期，应能让用户从原网页重新嗅探后选择“替换任务 URL”（设计后续），不能默默创建第二份同名任务并丢进度。
- 下载服务对 `CONNECTIVITY_CHANGE`、WorkManager/用户主动传输 API 的依赖必须按目标 Android SDK 约束设计；`getScheduler() = null` 时不能宣称重启自动恢复。
- 下载库元数据迁移：旧下载 ID、URL 哈希、Media3 `DownloadIndex`、缓存键、UA/Referer 设置需在版本升级后保持一致；迁移失败时保留旧文件并显示错误，不能清空。

## 7. 具体迭代工单（按依赖拆分）

| 工单 | 交付项 | 代码落点建议 | 依赖 | 完成标准 |
|---|---|---|---|---|
| M0-01 | B4.0b 实机验收 | PR #22 / 测试包 | 既有 CI #173 | MP4 保存→暂停恢复→完成→断网播放 |
| M0-02 | HLS VOD 最小校验 | DownloadService / Context | M0-01 | 公开 HLS 真实完成离线播放；不支持时明确错误 |
| M1-01 | 播放器任务区 | MediaPlayerActivity / Presentation | PR #23 | 真进度、未知总量、单独暂停下载 |
| M1-02 | 退出仍继续、通知管理 | DownloadService / Activity | M1-01 | 返回网页/锁屏/通知管理一致，Android 限制可见 |
| M1-03 | 正式合并与版本标记 | main / CI / Release | M0/M1 验收 | 无主线回归、签名/升级检查 |
| M2-01 | 下载源与播放源归一 | MediaResolver / SafeContext | M1-03 | 主清单/分片、Headers 与 cache keys 正确关联 |
| M2-02 | 缓存流量观测与协调 | CacheDataSource / DownloadScheduler | M2-01 | 可重现统计，降低重复请求且不导致卡死 |
| M2-03 | 存储空间门槛/配额 | OfflineRepository / DownloadService | M2-01 | 磁盘低空间安全暂停，用户确认删除 |
| M2-04 | 恢复错误语义 | DownloadService / TaskRepository | M2-01 | 网络断、403、进程杀死、OS 超时分开 |
| M2-05 | HLS 轨道选择及缓存播放 | DownloadHelper / Media3 | M2-01 | 选定清晰度、完整分片、飞行模式可播 |
| M3-01 | 播放器 UX | PlayerView / PlaybackHistory | M2 稳定 | 字幕、音轨、手势、继续观看可用 |
| M4-01 | 小程序与规则 DSL | SiteAdapter / ContentExtractor | M3 或独立稳定基线 | 按站开关、站点回退、不污染全局 |

## 8. 验收测试矩阵（需要记录设备、版本、结果）

| 用例 ID | 场景 | 预期结果 |
|---|---|---|
| OF-M-001 | 公开 MP4 普通「独立播放」 | 正常播放，下载库无新任务 |
| OF-M-002 | 同 MP4「保存并播放」 | 生成下载任务，显示实际字节，允许一边播放 |
| OF-M-003 | 播放器点击暂停 | 下载仍增长，状态不变为 STOPPED |
| OF-M-004 | 点击「暂停下载」 | 播放器状态不被联动；已存数据保留 |
| OF-M-005 | 恢复下载 | 已保存容量不被重置，任务最终完成 |
| OF-M-006 | 退出播放器 | 独立服务继续或明确显示 OS 限制；任务不被删除 |
| OF-M-007 | 锁屏/切换其它 App | 通知能显示、可打开管理，按系统限制执行 |
| OF-M-008 | MP4 下载完成 + 飞行模式 | 无网络可从离线库完整播放 |
| OF-M-009 | HLS VOD 下载完成 + 飞行模式 | 分片/清单/选中轨道可离线播放 |
| OF-M-010 | HLS 无 Content-Length | 显示已保存字节，百分比不虚构 |
| OF-M-011 | 下载地址 HTTP 403 | 分类为授权/资源过期，不误报普通断网 |
| OF-M-012 | 断网→恢复网络 | 保留部分数据，恢复路径清晰无损坏 |
| OF-M-013 | 低磁盘剩余 | 明确暂停且可恢复，不全盘写满 |
| OF-M-014 | 并发下载两个资源 | 下载进度及任务 ID 不串 |
| OF-M-015 | 删除一个任务 | 只删除对应数据/索引/Header，其他任务可播放 |
| OF-M-016 | 升级安装而不清理数据 | Router 规则、下载任务、站点偏好不丢 |
| OF-M-017 | 只启动 Router | 不初始化 WebView、Media3 或下载索引 |
| OF-M-018 | 嗅探列表 2 个资源 + 诊断文本 | 两条资源确实可点选（防 AlertDialog 回归） |
| OF-M-019 | 保存网页中包含 token 的 URL | 通知、下载列表、日志不打印签名 Query |
| OF-M-020 | 被动普通浏览网页 | 未确认「深度识别/保存」不会自动大量请求视频 |
| OF-M-021 | Android 13+ 通知未授权 | 不静默开始无法管理的任务，提示明确 |
| OF-M-022 | Android 15+ 后台服务限时 | 不因超时未处理直接崩溃，任务状态可恢复/解释 |
| OF-M-023 | 正在下载 MP4，同位置播放 | 统计本地缓存字节与上游请求，排查重复流量 |
| OF-M-024 | 视频 seek 至尚未下载位置 | 允许缓冲/联网兜底，不无限锁等待 |
| OF-M-025 | 目标 App 路由失败 | 仍然明确报错，不隐式兜底到浏览器 |

**验收证据模板**：`test_id / Android SDK / 设备型号 / APK commit SHA / 操作步骤 / 预期 / 实际 / pass-fail-blocked / 下载索引状态 / 去敏诊断 / 复测日期`。没有真实记录不得把自动化通过写作“真机通过”。

## 9. 权威技术参考

- [Android Media3 · Downloading media](https://developer.android.com/media/media3/exoplayer/downloading-media)：DownloadService/DownloadManager/Index、下载进度定期查询、播放共享 Cache。
- [Android Media3 · Playback customization](https://developer.android.com/media/media3/exoplayer/customization)：播放器与数据源分层、网络请求头、缓存与播放策略。
- [Android 15 · 前台服务超时](https://developer.android.com/develop/background-work/services/fgs/timeout)：dataSync 后台限制和处理。
- [Android · Foreground service changes](https://developer.android.com/develop/background-work/services/fgs/changes)：用户主动数据传输替代路径和后台启动约束。

> 已经实现且完成 CI、仅已编码尚未实机验证、以及未来设计三类状态必须在 PR 和 Release Notes 中始终分开标注。
