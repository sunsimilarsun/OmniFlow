# Media 0.5.1 完整播放器统一

用户授权：浏览器与 Media 统一完整播放器，保留返回网页；播放后完整缓存、暂停后继续缓存、保存后自动导出；仅本地构建 APK。

## 实现

- 浏览器 V2 入口改为 `MediaPlayerActivity → MediaPlaybackService → PlaybackSessionOwner`，生产代码仅一个 ExoPlayer 构造位置。删除旧 Trial Activity、Owner 和会话状态机。
- Browser 签名认证和严格 V2 解码不变。会话通过随机 token 传递；每个候选完整请求上下文仅存在私有会话和原加密存储中，不进入 saved state、普通播放列表或播放历史。
- `MediaBrowserHandoffAdapter` 保留 MIME 兼容、受控 HTTP 和共享缓存数据源；仅首次实际播放前失败或 12 秒准备超时尝试下一候选，用户暂停优先，开始后不自动换视频。
- 复用完整控制界面和系统 MediaSession；浏览器来源增加返回网页。直接复制链接与返回不依赖控制器连接成功。全屏返回先退出全屏，显式返回网页结束页面。
- 浏览器交接资源首次实际播放登记完整缓存；播放器暂停和页面退出不会取消缓存。点击保存登记持久导出，缓存完成后自动导出；仅保存交接不准备或播放声音。旧页面退出只暂停它所属的会话。完整缓存仍遵循现有 Wi-Fi 与存储策略。
- 暂停必须释放前台加载器持有的未完成缓存片段，避免后台下载等待同一片段；保留同一播放器、媒体时间线、位置、倍速和轨道参数，恢复时从原位置继续。普通 Media 中有未完成保存的资源也采用此规则。
- 外部播放器入口统一 HLS/DASH MIME 回退、自身入口排除与本地 content URI 只读授权。
- 修正完整请求上下文缓存从媒体库/下载页重开时丢失资源 ID 的问题。内部离线入口保留下载 ID，服务按真实下载索引、精确 URI 与状态重新验证；播放、进度和保存继续使用原缓存身份。
- Browser 协议未改变，兼容已交付 Browser 0.5.0；无需为了播放器页面重新修改 Browser。

## 验证与交付范围

回归包含真实 Service/Controller、API 24/35 Activity 生命周期、完整请求身份、首播候选切换、真实 HTTP/ExoPlayer 触发完整缓存并在暂停后完成，以及原 HLS/DASH/AES-128 缓存与导出链路。内嵌 HTTP 测试使用合成 WAV 和非敏感 UA；不代表设备视频解码或任意网站均已通过。

暂停缓存回归特意延迟下载服务的 ADD 投递：先让前台真实播放器取得未完成缓存片段，暂停后再启动后台下载，要求仍能完成；之后核对缓存字节、暂停时长/倍速/拖动能力、从指定位置恢复播放且不新增网络传输。初次全量中该回归揭示了仅暂停渲染而不释放加载器的问题，失败记录保留在交付证据目录，未通过扩大超时或删除断言规避。

最终构建、JUnit、Lint、签名与 APK 哈希证据位于 `D:/Android/Builds/OmniFlow-media-unified-player-20261117`。本轮不触发 GitHub Actions、不推送、不创建 PR、不合并 main；本地签名为既有测试证书。

## 本地交付结果

- 构建源码提交：`d0c3148b7726cb06f19f755190d81285071d8058`，版本 `0.5.1-dev` / code `11`。构建前后 152 个输入文件指纹一致，53 份生成源与 canonical 源逐字节一致。
- Debug 与优化 Benchmark 均构建成功，各执行 328 项测试，失败、错误、跳过均为 0；各包含 12 项必需的真实 HTTP 缓存/导出用例。构建脚本的 5 项 Python 回归和 HTTP fixture 的 9 项回归也已通过。
- 两种构建 Lint 均为 0 错误、79 警告；与上一版 91 警告按 issue、message、文件名逐项比较，没有新增警告。最终比对发现的两条旧试播文案资源已删除，并重新完成构建检查。
- 优化 APK：`D:/Android/Builds/OmniFlow-media-unified-player-20261117/OmniFlow-Media-0.5.1-dev-11-optimized.apk`，2,255,060 字节；SHA-256 `a4befda9a7add30c7d5784073d922c822075f43e955a450eb4cd054760f3e1d9`。
- Debug APK：同目录 `OmniFlow-Media-0.5.1-dev-11-debug.apk`；SHA-256 `cc41544fd9693a19db47abcee51c218f354af87d7f6b9389426efec37a38522b`。
- 签名继续使用既有本地测试证书，v2 验签通过。实际优化 DEX 已确认 HLS/DASH 反射工厂与所需公开构造器仍在；实际 manifest 已确认统一完整播放器、PiP、Browser 交接和缓存能力声明，旧 Trial Activity 已移除。
- 综合证据：交付目录 `delivery-report.json`、`apk-audit/manifest-verification.json`、`apk-audit/reflective-factory-verification.json`。本轮未安装手机、未执行真机验收；Browser 0.5.0 源码与协议不变。
