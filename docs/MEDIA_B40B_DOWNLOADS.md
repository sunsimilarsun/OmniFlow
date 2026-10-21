# OmniFlow B4.0b · 持久下载与保存期间播放（候选）

状态：开发分支，**必须通过 CI 后才考虑合并；尚未实机验收**。此前 B4.0a 的 128 MiB LRU 临时播放缓存已合并 main；B4.0b 新增独立持久下载区，**不把临时缓存混成“已下载”文件**。

## 用户可操作的最小闭环

1. 在 OmniFlow 内置浏览器打开可合法保存的无 DRM 媒体网页，点击「媒体」，等待 WebView/HTML5 嗅探结果。
2. 选择媒体 → **保存并播放** → 二次确认；Android 13+ 未授权通知时先请求 `POST_NOTIFICATIONS`，拒绝则不新建任务。
3. `Media3 DownloadService` 启动前台媒体保存任务；播放器切换为与下载器同一 `SimpleCache`，允许读取已下载片段，其余部分在网络可用时继续请求。因此在支持的服务器和媒体格式上可边存边播，但不承诺任意 HLS/DRM/过期签名资源都能成功。
4. 「净化 → 媒体下载管理」或嗅探资源列表 → 「管理下载」，可以查看任务状态和百分比、播放保存中的/已完成媒体、**暂停、继续和确认删除**。
5. `DownloadIndex` 保存状态。暂停采用 `DownloadService.sendSetStopReason`，保留已经下载的部分；继续清除停止原因；删除通过 `sendRemoveDownload` 删除媒体数据和索引。
6. 用户不主动保存时，仍使用 B4.0a 的 128 MiB LRU 临时播放缓存，不发生持久下载。

## Android 实现

- `MediaOfflineDownloads.kt`: 单例 Media3 `DownloadManager` + `StandaloneDatabaseProvider`，独立 `filesDir/media_downloads_v1` + `NoOpCacheEvictor` 持久数据区，限制同时下载两项，URL 哈希作为内容 ID。
- `MediaDownloadService.kt`: 显式 Media3 `DownloadService`，仅用户主动操作后开启，`foregroundServiceType=dataSync` 和下载通知渠道；无 Router / 开机自动启动。
- `MediaDownloadsActivity.kt`: 非导出的原生列表，读取 DownloadIndex，显示持久化状态，播放、暂停恢复和删除。
- `MediaPlayerActivity`: `EXTRA_USE_OFFLINE` 选择性使用持久下载缓存，否则延续临时 LRU；同一 Media3 缓存实例，避免同目录的重复读写。
- `BrowserActivity`: 确认后添加下载请求；Android 13+ 通知权限未获批时不启动；继续保留普通资源「复制链接」与「独立播放」。
- `scripts/bootstrap.sh`、`bootstrap.ps1`、`patch_android_manifest.py` 及 CI guard 同步服务、权限和 Kotlin 实现。Media3 pinned 为 1.9.4。

## 边界和当前风险

- 这是一种 **Media3 缓存形式的 App 私有离线资源库**，不是用户可直接在相册看到的 MP4 文件，也不提供 M3U8 转 MP4 / 合并分段。删除 App 会删除保存内容。
- `NoOpCacheEvictor` 不自动淘汰，下载会占用实际存储。暂未加入全局存储配额、每任务最大文件大小和下载前预估大小。需要在 B4.1 补充剩余空间监测和任务限制，不适合无提示地下载超大资源。
- HLS/DASH 默认采用 Media3 DownloadRequest，后续应增加轨道/清晰度选择 `DownloadHelper`，避免无必要的轨道保存。
- 只能处理公开或用户有权访问并保存的 HTTP(S) 资源，不转发 WebView Cookie/授权头，不绕过 DRM/付费访问/反盗链；签名地址可能在下载中途过期。
- 下载可在前台服务运行期间继续，但目前 `getScheduler()=null`，**不承诺进程死亡、系统强杀、重启手机后自动恢复**；用户打开下载管理并明确点“继续”或再次发起操作时可以恢复持久任务。Android 15+ 对 dataSync 前台服务时长有额外限制。
- 当前没有统一下载缓存和临时播放缓存的数据迁移：进入“保存并播放”会使用新的持久下载区，之前只在 LRU 里的片段不保证能够直接复用。
- `DownloadIndex` 状态完整性、同一 URL 下载/播放缓存共享、应用退出后恢复、通知权限、长视频 HLS、下载进度以及低存储空间场景，**都必须真机验证**。
- 启动性能专项数据继续后置，Media3 下载模块不得在 Router 首帧初始化。

## CI 与真机验收

1. Android Manifest 测试：仅一套 Router LAUNCHER；下载 Service 为 `exported=false`，`dataSync` 前台服务类型和必要权限齐全；管理页不能外部调用。
2. Kotlin JVM：稳定下载 ID 为 SHA-256，不包含 URL 明文；Flutter/Android 静态检查与 Debug/Profile 构建。
3. 实机：公开 MP4 首次“保存并播放”、通知显示、进入后台继续下载、下载进度更新、暂停保留进度、继续可完成。
4. 完成后的 MP4 在飞行模式能离线播放；未完成部分在无网络下给出失败/等待状态，**不能宣称离线完成**。
5. HLS VOD 页面重复验证播放中共享分片；不同清晰度和动态播放列表测试，发生失败时提示。
6. 用户确认删除后相应索引与缓存消失；原有搜索规则、B2 Adblock、浏览器标签、阅读模式、临时缓存功能均不回退。

## 下一阶段 B4.1

加入每任务/总容量限制、下载前大小预估与 Wi-Fi 约束、下载完成通知/断线重试、可靠的重启恢复调度（含系统限制）、HLS/DASH 清晰度/音轨选择、显式导出可保存媒体到 SAF，以及对已下载/正在播放资源的优先匹配。
