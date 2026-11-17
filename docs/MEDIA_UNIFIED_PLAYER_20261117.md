# Media 0.5.1 完整播放器统一

用户授权：浏览器与 Media 统一完整播放器，保留返回网页；播放后完整缓存、暂停后继续缓存、保存后自动导出；仅本地构建 APK。

## 实现

- 浏览器 V2 入口改为 `MediaPlayerActivity → MediaPlaybackService → PlaybackSessionOwner`，生产代码仅一个 ExoPlayer 构造位置。删除旧 Trial Activity、Owner 和会话状态机。
- Browser 签名认证和严格 V2 解码不变。会话通过随机 token 传递；每个候选完整请求上下文仅存在私有会话和原加密存储中，不进入 saved state、普通播放列表或播放历史。
- `MediaBrowserHandoffAdapter` 保留 MIME 兼容、受控 HTTP 和共享缓存数据源；仅首次实际播放前失败或 12 秒准备超时尝试下一候选，用户暂停优先，开始后不自动换视频。
- 复用完整控制界面和系统 MediaSession；浏览器来源增加返回网页。直接复制链接与返回不依赖控制器连接成功。全屏返回先退出全屏，显式返回网页结束页面。
- 首次实际播放登记完整缓存；播放器暂停和页面退出不会取消缓存。点击保存登记持久导出，缓存完成后自动导出；仅保存交接不准备或播放声音。旧页面退出只暂停它所属的会话。
- 外部播放器入口统一 HLS/DASH MIME 回退、自身入口排除与本地 content URI 只读授权。
- 修正完整请求上下文缓存从媒体库/下载页重开时丢失资源 ID 的问题。内部离线入口保留下载 ID，服务按真实下载索引、精确 URI 与状态重新验证；播放、进度和保存继续使用原缓存身份。
- Browser 协议未改变，兼容已交付 Browser 0.5.0；无需为了播放器页面重新修改 Browser。

## 验证与交付范围

回归包含真实 Service/Controller、API 24/35 Activity 生命周期、完整请求身份、首播候选切换、真实 HTTP/ExoPlayer 触发完整缓存并在暂停后完成，以及原 HLS/DASH/AES-128 缓存与导出链路。内嵌 HTTP 测试使用合成 WAV 和非敏感 UA；不代表设备视频解码或任意网站均已通过。

最终构建、JUnit、Lint、签名与 APK 哈希证据位于 `D:/Android/Builds/OmniFlow-media-unified-player-20261117`。本轮不触发 GitHub Actions、不推送、不创建 PR、不合并 main；本地签名为既有测试证书。
