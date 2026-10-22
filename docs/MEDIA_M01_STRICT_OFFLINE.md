# M0.1 · 严格离线播放和缓存单写者（候选实现）

2026-10-22。分支 `feat/media-offline-integrity-m01` 基于 **B4.1 PR #23**，依赖 **B4.0b PR #22**；仅为代码候选，**不意味着已通过用户手机的 MP4/HLS 断网测试**。产品总基线参见 [OmniFlow 总体设计](https://github.com/sunsimilarsun/OmniFlow/blob/docs/omniflow-master-plan-20261022/docs/OMNIFLOW_MASTER_DESIGN_20261022.md) 和 [媒体交付矩阵](https://github.com/sunsimilarsun/OmniFlow/blob/docs/omniflow-master-plan-20261022/docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)。

## 为什么需要这一步

B4.0b/B4.1 下载器与播放器共用 `SimpleCache`，但播放数据源存在网络 upstream。用户在「媒体下载管理」点一个已完成的资源时，原行为可能因缓存缺失或签名 URL 仍有效而走网络补齐。这不等于**真正的离线**。同时播放写入缓存和下载器写入可能产生锁竞争及重复拉取。

## 本次改动

1. **状态约束**：新增 `MediaOfflinePolicy.canPlayCacheOnly(state)`，只有 Media3 `Download.STATE_COMPLETED` 才能设置 `MediaPlayerActivity.EXTRA_CACHE_ONLY`；暂停/下载中/失败任务继续按“边存边播”处理，不虚称离线完成。
2. **缓存只读播放**：`MediaOfflineDownloads.mediaSourceFactory(context, cacheOnly)` 总是让播放 CacheDataSource `setCacheWriteDataSinkFactory(null)`。下载器拥有持久缓存写入权；播放器读到缓存直接消费，缺失时在在线模式走网络上游但不抢写。
3. **严格离线网络禁用**：`cacheOnly=true` 使用 `CacheDataSource.Factory.setUpstreamDataSourceFactory(null)`；缓存缺失时失败，不会重试外站或产生未经用户预期的网络流量。
4. **失败明确提示**：严格离线模式初始化缓存失败时只显示错误，不回退普通 ExoPlayer 网络播放；状态 UI 区分“严格离线”“保存缓存”“临时缓存”。
5. **原有行为不变**：Browser→「保存并播放」默认 `cacheOnly=false`，可在下载中播放；普通「独立播放」仍使用 128 MiB LRU；播放器暂停/退出不取消后台下载。
6. **保护 Router**：下载判定仅在下载管理/播放器按需运行，不加载进原生 Router 的启动流程。

## 重要限制

- `STATE_COMPLETED` 说明 Media3 管理的下载任务完成，并非“在所有设备上所有 HLS 轨道已通过实机离线验收”。缓存被清理或索引损坏会显示严格离线播放失败，不联网隐形修复。
- 初版 HLS/DASH 下载可能选择全部轨道，轨道选择和 `DownloadRequest.streamKeys` 的播放映射待 B4.2；目前不保证复杂主清单在离线环境可用。
- 播放器读未缓存片段（在线模式）可能与下载器对同一资源并发请求；只读缓存减少争写，**尚未完成流量去重调度**。
- Android 15+ dataSync FGS 时长限制、系统杀进程后的重启、真实存储硬配额和下载完成后损坏校验仍是独立事项。

## 开发验收

- `tools/verify_media_m01_offline.py` 结构检查：完成态才能设 cacheOnly、播放器缺缓存不得回退上游、只读缓存源和 Router 隔离。
- `MediaOfflinePolicyTest`：QUEUED/STOPPED/DOWNLOADING/FAILED/REMOVING/RESTARTING 不可标严格离线，COMPLETED 可用。
- 旧 Kotlin/Flutter/B3/B4 测试和 Android Debug/Profile 双构建不得失败。
- **真机 OF-M-008**：已完成 MP4，在系统飞行模式 + Wi-Fi 关闭后通过「下载管理→播放」播放全长；检查断网下缓存缺失时给错误而不是静默联网。
- **真机 OF-M-009**：已完成普通公开 HLS VOD，断网播放主清单/子清单/分片；若失败记录具体格式与 ErrorCode。
- **真机 OF-M-003/006**：暂停播放、退出播放器后下载仍可在系统允许情况下继续；不能把 Activity 退出等同 StopDownload。
- 所有实机验收记录必须包括设备/Android、测试包 SHA、资源类型、状态和去敏错误，不记录签名 URL 与 Cookie。

## 合并策略

分层依赖 `main` B3.2b → PR #22 B4.0b → PR #23 B4.1 → 当前 M0.1。M0.1 优先在独立测试包上验证；不会绕过 PR #22 的 MP4/HLS 离线门禁直接修改主线。PR #24 总体设计为独立文档变更。
