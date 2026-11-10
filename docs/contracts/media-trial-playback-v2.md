# Browser → Media 临时试播协议 V2

V1 下载、边下边播、媒体库与合并导出继续使用原协议。V2 只接受 Browser 用户明确选中的 1–5 个 HTTP(S) 候选，按用户选择顺序直接交给播放器；不做下载准备、Range 能力探测或整页保护状态预判。

入口沿用 `dev.omniflow.media.action.HANDOFF` 和 `dev.omniflow.media.extra.REQUEST`。Media 只接受 Android `callingPackage` 为 `dev.omniflow.browser` 且签名一致的调用。Browser 必须以 Activity result 方式调用；referrer、额外 package 字段和 JSON 不证明调用身份。

```json
{"version":2,"requestId":"opaque-request-id","operation":"play","pageUrl":"https://page.example/","candidates":[{"uri":"https://cdn.example/master.m3u8","title":"视频 1080p","mimeType":"application/vnd.apple.mpegurl","requestContext":{"resourceOrigin":"https://cdn.example/","headers":{"User-Agent":"synthetic-agent","Referer":"https://page.example/watch?id=synthetic","Origin":"https://page.example","Cookie":"sid=synthetic"}}}]}
```

仅支持 `operation=play`；总 JSON UTF-8 最大 24 KiB，候选 URI 不重复。严格解析拒绝重复键、未知字段、数字/字符串强制转换、控制字符、userinfo、fragment 和非 HTTP(S) URI。URI 最大 8192 字符、标题 256、MIME 128、UA 384、Referer 2048、Cookie 4096。`pageUrl` 与 `resourceOrigin` 是带末尾 `/` 的规范 origin；Origin header 不带末尾 `/`。Referer 必须属于 pageUrl 对应来源。Cookie 只允许 HTTPS 资源；Origin/Referer 还要求页面与资源均为 HTTPS。省略无内容的 requestContext。

Media 使用独立的内存播放器和 HTTP 数据源，无磁盘缓存、播放历史、下载 ledger 或系统媒体诊断。Handoff 消费原始 Intent extra 后，只把一次性随机内存 token 交给不导出的播放 Activity。尚未打开的 token 在两分钟后失效；进程回收后需返回网页重开。凭据不写入 Bundle、播放列表、下载数据库或日志。

请求上下文只用于候选自身的精确 scheme/host/port origin。同源 HLS/DASH 子资源可继承，跨源子资源清空；HTTP redirect 一旦跨源，后续即便跳回原域也不会恢复任何这四项 header。禁止 HTTPS 根清单降级到 HTTP 子资源或跳转，禁止子资源/跳转中的 userinfo。生产 DNS 只允许全部解析结果为公网地址；字面 IP 在连接前校验，redirect Location 在打开下一跳前校验。每个候选有独立连接池与 dispatcher，关闭时取消该候选所有请求。

首次准备或缓冲最多 12 秒。失败仅在该候选尚未开始播放时自动尝试下一项；ExoPlayer 的失败重试次数设为零，队列不循环。成功开始播放后的网络错误会停留并解释，不会换成另一视频。手动暂停、后台、离开与销毁取消准备计时和当前网络；明确“继续播放”恢复同一个候选与播放位置。DRM 没有许可配置时提示授权许可未配置，不提取或导出密钥。

回执复用 V1：`{requestId,status,taskId:null,reason:null|string}`，status 为 accepted/rejected。accepted 仅表示播放器已接收会话，不代表已经成功出画；后续状态与错误在播放页展示。旧版 Media 拒绝 V2 时 Browser 提示安装配套新版，不能降级到丢失上下文的 V1 播放。

共享 synthetic wire fixtures 在两个 APK 工程 `app/src/test/resources/media-trial-v2/`；Browser 实际编码结果与 request fixture 逐字节相同，Media 实际解码并重新编码相同；Media 回执 serializer 与 Browser decoder 使用相同 accepted/unsupported fixtures。此 JVM 互通验证不等同于真机跨 APK/站点解码验证。
