# OmniFlow B4.0a · 临时播放缓存（开发候选）

本阶段是 B4 的**第一增量**，不是完整的离线下载/永久保存/边下边播。B3 媒体嗅探与独立 Media3 播放已合并主线，B4.0a 在独立的 Media3 播放器中接入有界的本地缓存。Router 启动路径不引用缓存。

## 已实现

- 复用 B3 的 `PlayerActivity`、MP4/MP3/HLS/DASH 媒体源；切换为 Media3 `DefaultMediaSourceFactory + CacheDataSource.Factory`，正在播放的资源按需逐段存入应用私有磁盘缓存；再次打开同一 URL、回看已缓存片段时可复用。
- `MediaPlaybackCache` 在同一进程中保持唯一 `SimpleCache` 实例，目录 `cacheDir/media_stream_cache_v1`，`LeastRecentlyUsedCacheEvictor(128 MiB)` 自动回收旧内容；整个缓存不是永久离线媒体库。
- 首次磁盘初始化在播放器的工作线程进行，完成后由主线程构建 ExoPlayer。若缓存初始化失败，播放器明确显示本次改为“无缓存在线播放”，不影响原 B3 播放链。
- 默认的媒体缓存键是 SHA-256(URL) 而不是 URL 明文，避免媒体签名 Query 直接出现在缓存键名中；但 Media3 的跳转元数据、缓存本身及服务器数据可能仍包含敏感信息，因此应用私有缓存**不应被当作脱敏存储**。
- 播放器在 `onStop` 停止可见播放，不新增常驻下载线程、全局前台服务或后台自动任务，进入播放器前不扫描缓存文件。
- Windows / Linux bootstrap 同步源码及测试，Gradle 显式依赖 Media3 datasource/database 1.9.4；CI 增加基础结构边界检查及 Kotlin 缓存键测试。

## 明确没有完成

1. **没有永久下载**：LRU 回收会删除旧片段，Android 也可能清理应用缓存；即使某段已缓存也不保证离线播放成功。
2. **没有下载任务/断点恢复**：还没有 `Media3 DownloadManager`、`DownloadService`、`DownloadIndex` 与离线清单。
3. **不保证 HLS 离线完整**：只缓存播放实际触达的清单、分片和轨道；动态播放清单、过期签名和变体切换影响命中率。
4. **不跨站认证**：不自动携带 WebView Cookie、Referer 或网站授权信息；不处理 DRM 绕过。
5. **没有保证缓存 128 MiB 对所有文件是硬配额**：它是 Media3 LRU 的空间目标，不是操作系统文件配额或文件内容加密。
6. **没有完成实机验收**：CI JVM/Android 构建通过也不能替代真机断网、回看、弱网及低存储空间测试。

## 验收顺序

1. CI 的 `tools/verify_media_b4.py`、Kotlin JVM 单元测试、Flutter analyze/test、Debug/Profile 编译全部通过。
2. 真机公开 MP4 和 HLS 播放页面：首次播放、退回、第二次进入及拖动重复区间，确认缓存命中；缓存功能不可用时能提示并仍可在线播放。
3. 反复播放多个资源造成容量超过 128 MiB 时，确认 LRU 回收且播放器不崩溃；检查冷启动 Router 完全不创建播放器和缓存对象。
4. 弱网、重定向、无媒体扩展名、缓存目录不可写、内存紧张等失败情况，确认无死锁与 UI 阻塞。

## B4.0b 紧接的下一阶段

实现**明确授权的持久媒体下载**：独立于本次 LRU 的 NoOpEvictor 下载缓存、Media3 DownloadIndex/DownloadManager/DownloadService、前台服务与通知权限、用户主动保存/暂停/恢复/删除。播放时优先查持久下载内容、其次读取临时播放缓存，不将可能淘汰的播放数据冒充离线完成。针对 MP4 和 HLS VOD 验证下载和播放共享已下载分片。先做明确可访问的媒体，不加入转码和受保护媒体解析。
