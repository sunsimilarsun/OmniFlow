# HikerView 媒体嗅探源码对照与 OmniFlow B3.2b 建议

2026-10-21。基于 [qiusunshine/hikerView](https://github.com/qiusunshine/hikerView) 中**确实公开**的源码对照 OmniFlow B3.0—B3.2a。海阔 README 称只开放核心模块，但仓库中 `VideoDetector`、`VideoTask`、`DetectorManager`、`DetectUrlUtil` 等关键类并未能以公开路径读取；以下不把这些缺失实现猜测为既定事实，也不复制/移植有许可证疑问的代码。

## 可以验证的代码事实

| 开源源码位置 | 可确认的行为 | OmniFlow 应吸收的设计 |
| --- | --- | --- |
| [ArticleWebViewHolder.java](https://github.com/qiusunshine/hikerView/blob/master/app/src/main/java/com/example/hikerview/ui/home/webview/ArticleWebViewHolder.java) `shouldInterceptRequest` | 记录每个请求 URL 与 `request.getRequestHeaders()`；过滤后，在 `videoDetector != null` 时创建包含 headers/method/URL 的 `VideoTask`，`addTask` 去重并交给 `HeavyTaskUtil.executeNewTask` | **异步候选判别队列**：请求回调不再只依赖后缀/Accept；严格控制队列、并发和网络预算 |
| [UrlDetector.java](https://github.com/qiusunshine/hikerView/blob/master/app/src/main/java/com/example/hikerview/ui/browser/model/UrlDetector.java) | 有 URL 类型黑白名单、自定义视频正则；对无法靠扩展名判断的 URL 调用 `DetectUrlUtil.detectVideoComplex(..., requestHeaders)` | 分类规则 + 可选响应证据，识别无后缀媒体，不将任意 HTML/API 视为完整视频 |
| [ArticleWebViewHolder.java](https://github.com/qiusunshine/hikerView/blob/master/app/src/main/java/com/example/hikerview/ui/home/webview/ArticleWebViewHolder.java) `addTask` | 发现请求 URL 中嵌套 `url=http...` 时，做 URL 解码后建立额外候选；保存时间戳 | 安全限深 URL 解包（1—2 层）、同一资源多候选去重、曝光发现时机 |
| [FloatVideoController.kt](https://github.com/qiusunshine/hikerView/blob/master/app/src/main/java/com/example/hikerview/ui/video/FloatVideoController.kt) | `PlayerChooser.decorateHeader(getHeaders(requestMap, videoUrl), webUrl, videoUrl)` 将请求上下文传至播放器；播放器调用 `setPlayUri(realUrl, HttpParser.getHeaders(url))` | `MediaResource` 明确保存 URL、来源、请求上下文；要在播放器及下载器一致应用 |
| [FloatVideoController.kt](https://github.com/qiusunshine/hikerView/blob/master/app/src/main/java/com/example/hikerview/ui/video/FloatVideoController.kt) | 检测到播放错误/短于等于 20 秒的非直播内容时，存在限次重新选择其它嗅探候选的逻辑；候选列表会标记已尝试 | 建立播放反馈、失败分类和显式“换源”操作；**不能仅因短视频就判断是广告** |
| [VideoRuleListActivity.java](https://github.com/qiusunshine/hikerView/blob/master/app/src/main/java/com/example/hikerview/ui/js/VideoRuleListActivity.java) | UI 可管理自定义视频嗅探正则；声明常见音视频默认识别、特殊资源才增加正则 | 全局保守规则 + 用户可选站点级扩展，而非把所有规则堆到一个全局正则 |

**无法据此确认**：海阔是否对所有媒体网站都采用 Fetch/XHR 原型 Hook、是否读取 WebView 无法直接暴露的原始响应头、是否将任意 Cookie 无条件传给播放器。不能引用第三方推测称「海阔必然这么实现」。

## 截图「媒体资源（2）」的实际意义

- 这表示当前 OmniFlow 候选列表中有两条 URL。**不等于两条都是正片，也不证明一条不可播**；仅凭数目/统一提示，无法定位误检。
- 当前 B3.2a 的主要不足：`shouldInterceptRequest` 仍然只把符合 URL 后缀或请求 `Accept` 的资源加入队列，忽略绝大部分无扩展名且 `Accept: */*` 的请求；仅在按「媒体」时读 HTML5 DOM。
- 列表仅显示主观种类和主机/文件名，缺乏完整脱敏 URL、实际 HTTP 返回码、媒体类型证据、主索引与媒体清单层级、播放错误码。
- 当前的「候选并非已验证可播放」提示是准确的，不能通过改文案掩盖缺失验证。

## 优先落地次序（不要照搬 HikerView 全部功能）

**B3.2b 第一增量：可控异步探测与诊断。**
1. 在 `shouldInterceptRequest` 的非主文档、未被 Adblock 阻断且 HTTP(S) 请求中，建立轻量潜在媒体队列。明确后缀优先，常见媒体相关路径/Accept 次之，未知 URL 仅在用户进入嗅探模式时选择性入队。
2. 独立后台线程池（建议并发 2、每页面最多 20 次主动复验、单次超时 3—5 秒、响应体严格限量）；`HEAD` 不够时只对经允许的安全 URL 发最小 GET/Range。防止私网/回环/重定向到私网/非 HTTP(S) 的 SSRF；限制跨站敏感头、自动重定向与大文件下载，尊重站点授权。
3. 异步探测 `Content-Type`、最终有效 URL、HTTP 状态、前缀字节 `#EXTM3U`/`ftyp` 等；区分 HLS master/media playlist、DASH MPD、progressive MP4/MP3、fragment、HTML/JSON/API，以及「未知」。探测证据**仅表示类型确认，不等于全片可播放**。
4. `MediaCandidate` 带来源 REQUEST/DOM/NETWORK_PROBE、发现时间、证据类型、请求上下文与可用状态。URL 去敏展示，禁止记录完整 token/cookie/Authorization 到日志。
5. 悬浮/底部候选面板默认只展示排序后的正片候选，可展开「其它资源/原始请求」；显示格式、时长（播放器报告）、是否探测、播放失败原因、复制脱敏诊断内容。
6. 增加播放反馈：`STATE_READY`、首次画面/音轨就绪、3xx/4xx、解码错误、HLS 子分片失败分别记录。用户点「尝试其它资源」再按候选顺序换源；默认**不自动跳转其他 App，也不把短于 20 秒一概判为广告**。

**B3.2c 第二增量：动态播放器补充覆盖。**
- 在支持时使用 AndroidX WebKit document-start（`WebViewCompat.addDocumentStartJavaScript` 与受限 `WebMessageListener`），并**仅在受控 Origin/主框架**观察 Fetch/XHR 的请求 URL；避免无范围 `addJavascriptInterface` 或注入未知脚本。
- 在不支持 document-start 的 WebView 上保留原生 Request Observer + 用户主动 DOM 兜底。
- 不处理 DRM 绕过，不承诺能取到 blob 内部的可直接播放 URL。

**B3.2d：规则及下载整合。**
- 开放站点级 `sourceRegex`/`excludeRegex`、请求头来源、DOM selector、URL 转换模式的**声明式规则**。规则应验证长度、超时、允许访问域名、作用域；不执行任意用户提供的脚本。
- 统一媒体嗅探、Media3 播放、B4.0b 下载服务使用的请求上下文。当前 B3.2a 仅保存 User-Agent 与 HTTPS Origin Referer；部分站点要求更完整但敏感的 Referer/授权请求，须独立用户授权和域名隔离，不默认复制 Cookie。
- 媒体缓存键/签名过期、URL 包装解析和网站恢复策略放在共享 MediaResolver 统一处理。

## 验收基线（优先于继续堆功能）

- 公开无 DRM MP4/HLS 页：候选主媒体被发现并能进入播放器；主索引/分片不混淆。
- 无后缀的合法 HLS URL：网络响应证据把它识别为播放清单。
- 假视频：返回 HTML、403、几秒贴片均给出准确状态；不能把 `#EXTM3U` 直接标「完整可播」。
- HLS master 与 media playlist：去重、父子关联、仅展示合理主入口。
- 同一页面两个不同资源、iframe、重定向、AJAX 延迟请求和 URL 包装：保存来源与时间，避免跨标签串候选。
- 深链接 / Cookie / 登录 / DRM：保持安全边界，不默默借用登录凭据或跳到其它 App。
- 主页面/Router：不能在冷启动时创建网络探测线程、Media3 或 WebView；Adblock 拦截优先于媒体入队；旧下载数据和规则不更改。

此文档是研究与开发规划，**不代表上述 B3.2b/c/d 功能已经实现，也不代表完成真机兼容测试**。
