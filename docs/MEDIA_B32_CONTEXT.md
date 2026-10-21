# B3.2a · 媒体索引优先级与安全请求上下文

状态：开发候选。目标是解决“只发现一条无关候选”和“候选能发现但独立播放器 403”的部分场景；**不能承诺海阔视界同等嗅探率或 90% 播放成功率**。

## 本次实现

1. **媒体索引优先**：`MediaSniffer.rankedSnapshot()` 把 HLS(`m3u8`)、DASH(`mpd`) 候选排在普通 VIDEO/AUDIO 前；不把 `.ts`、`.m4s`、`.m4f` 等分片加入正片候选。仍保留每个浏览器标签 40 条上限、页面导航清空和线程安全去重。
2. **无后缀媒体补充线索**：`WebViewClient.shouldInterceptRequest` 除 URL 扩展名外，对请求方 `Accept` 明确包含 `application/vnd.apple.mpegurl`、`application/x-mpegurl`、`application/dash+xml`、`video/mp4`、`video/webm`、`audio/mpeg`、`audio/mp4` 的资源建立候选。不是读取服务器响应 `Content-Type`；普通 `*/*` 请求不列入。
3. **安全 Header 继承**：每条请求候选携带经 `MediaRequestContext` 过滤的 `User-Agent` 和 `Referer`；不转发 Cookie、Authorization、任意自定义 header。Referer 仅采用有效 HTTPS 页面**来源域名 Origin**（舍弃路径/Query/Fragment），且不将 HTTPS Referer 透传到 HTTP 媒体或不同页面 Origin 的请求。DOM 候选由当前页面计算相同的最小上下文。
4. **Media3 贯通**：`MediaPlayerActivity` 从内部显式 Intent 获得候选的安全头，播放缓存 `MediaPlaybackCache` 的 upstream 配置使用 `DefaultHttpDataSource.Factory.setDefaultRequestProperties`；缓存不可用的无缓存回退播放器也应用相同安全 Header，不再仅把它们用于嗅探阶段。
5. **缓存隔离**：缓存键 SHA-256 输入增加来源 Origin，避免同一媒体 URL 由于来源站点不同复用不合适的已缓存数据。已有播放缓存键会与新版本不一致，可能产生额外缓存空间占用，原有 LRU 继续负责淘汰。
6. Linux/Windows bootstrap 和 JVM 测试同步；Router 不引入 Media3 或新的持久初始化。

## 仍然无法覆盖的场景

- Android WebView `shouldInterceptRequest` **没有响应头**，不能据此判定 `Content-Type`，也不能保证重定向后的真实地址；它不会收到 blob: URL。不能宣称已实现网络响应嗅探。
- `Accept` 属于请求侧提示，可能被省略、泛化或误报。严格的 `Content-Type`、`#EXTM3U`/MP4 `ftyp` 证据只能在后续用户主动验证网络响应或播放时取得，不能因为头部像视频就标记“已验证可播放”。
- 来源 Origin Referer 解决的是一部分按域名校验的公开媒体。要求完整路径 Referer、Cookie、授权 Token、特殊请求头、签名续期或 DRM 的网站可能仍不可播放。不会自动复制敏感登录状态。
- 网页使用 Fetch/XHR、MSE、Service Worker、HLS.js 时本版仍依赖网络请求侧 `shouldInterceptRequest` 和手动 DOM，无法保证在所有浏览器内核上捕获主索引。document-start 观察、真实响应探测与更严格的来源隔离留待 B3.2b。
- B4.0b 持久下载属于独立 PR #19，本 PR 基于当前 main，不修改其 `MediaOfflineDownloads` 代码。后续整合时应统一安全 Header 数据传递协议和下载缓存身份，防止下载/播放头部不一致。

## 验收

- JVM：HLS/DASH 排序、无后缀 `Accept`、分片拒绝、Referer 去敏及同源检查、禁止向 HTTP 媒体下发 HTTPS Referer、Cookie/Authorization 不透传、恶意 User-Agent CRLF 丢弃。
- GitHub Actions：Kotlin 单元测试、Router / Browser / B4 guard、Flutter analyze/test 和 Android Debug/Profile 编译。
- 真机：对照相同网页的一个可播放 MP4、一个 HLS 主索引和一个无后缀 `Accept` 候选。对需要来源站点但无需 Cookie 的合法媒体测试播放，确认媒体请求头确实被服务端接受；对仅有 Cookie/登录授权的媒体明确提示失败。
- 检查 B2.1 Adblock 订阅、浏览器标签和 Router 首帧不回归；启动基准专项继续后置。

## HikerView 公开源码复核后的优先级调整

已对照海阔视界公开的 `ArticleWebViewHolder`、`UrlDetector`、`FloatVideoController`，发现更应优先学习的是 **WebView 请求入队后的异步类型检测、完整的请求上下文存取、URL 嵌套解包、播放错误后的换源反馈**，而非假定海阔完全依赖 JS Hook。

详细代码位置、证据与 B3.2b/c/d 实施顺序见 [海阔视界源码对照](HIKERVIEW_SNIFF_REFERENCE.md)。

## 后续 B3.2b

先实现有预算的异步响应类型验证、主索引/分片关系判定与用户可见的播放诊断。支持的 WebView 上的 document-start Fetch/XHR 观察后置到 B3.2c，不能简单依赖 `onPageStarted.evaluateJavascript` 来保证先后。

**B3.2c** 的 document-start Fetch/XHR 观察，必须在网页 loadUrl 前注册并限定可信来源与主框架，不能对所有 iframe 暴露可调用本地动作的 JSInterface。B3.2b 先保障有预算的用户主动响应验证及完整错误反馈，不把确认了格式的媒体错误标识为“完整可播放”。
