# B3.2b · 深度媒体识别与手动换源（开发候选）

基于 HikerView 公开的 ArticleWebViewHolder（请求入队）、UrlDetector（媒体类型判断）、FloatVideoController（失败后换源）思路自行实现；上游 B3.2a 为 PR #20，B4.0b 下载为平行 PR #19。

## 已实现

- B2.1 Adblock 过滤后记录本标签已发生的媒体请求，最多 80 个符合视频/播放/流媒体语义的公网 HTTPS GET 请求；不抓 POST、不保存敏感 headers、不探测广告拦截的请求。
- 用户点「媒体」后可点「深度识别」，再确认才调用网络：每页最多 12 条、并发 2 条；HTTP HEAD 后必要时 Range GET，**每响应最多读取 2048 字节**。连接/读取超时 2.5 秒，单次 HEAD 或 GET 最多 5 秒，顺序两次累计可能约 10 秒。
- OkHttp 的实际 socket DNS 解析拒绝私网、链路本地、回环及其它保留网段；仅公网 HTTPS 标准端口，禁止代理和 HTTP 3xx 自动重定向。不携带 Cookie、Authorization、Body；只传上游 B3.2a 筛选的 User-Agent / HTTPS Origin Referer。
- 从新发出的响应 Content-Type 与内容签名判断 HLS master/media playlist、DASH MPD、MP4 ftyp 和 MP3 ID3。明确显示“格式识别证据”，**不把签名识别标成整个媒体可播放**。HTTP 403 和失败探测留下不包含 URL token 的诊断结果。
- Media3 失败时显示错误码 / HTTP 状态，并提供「尝试其他资源」手动返回候选面板；不会自动跳其它外部应用或自动切换源。
- 探测器、线程池、缓存均不进入 Router 冷启动流程。页面切换或 Activity 结束后旧结果不能污染其它标签。

## 尚未实现的范围

- 不保证覆盖 Service Worker、blob、MSE 或前端私有解码器，早期 document-start Fetch/XHR 观察留 B3.2c。
- 本版不会自动发现所有无后缀 API 请求，仅对带媒体语义的已观察 GET 开启用户确认的探测。
- HEAD 与 Range GET 由新网络连接发出，不是直接读取 WebView 响应；部分动态签名、Cookie、DRM、跨域防盗链视频仍可能不成功。
- B4.0b 下载器的请求上下文传递、磁盘配额及离线导出独立开发，不冒充当前嗅探验收成果。

## 验收

Android CI Kotlin 单元测试覆盖 HLS master/media、MP4/DASH/MP3 签名、HTML/JSON 拒绝、私网/公网地址判断、并发预算与候选清空；Android Debug/Profile 编译后仍需真机验证正常 HTTPS MP4、无后缀 HLS、403、失败换源、跳转/标签隔离。未实测前 PR 保持 Draft。

详细 HikerView 源码依据见 [HikerView 源码对照](HIKERVIEW_SNIFF_REFERENCE.md)。
