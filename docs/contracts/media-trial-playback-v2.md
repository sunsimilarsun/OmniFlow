# Browser → Media 播放与保存协议 V2

V1 下载、边下边播、媒体库与合并导出继续使用原协议。0.5.0 的 V2 播放接受 Browser 用户选中的 1–5 个 HTTP(S) 候选，按选择顺序直接交给播放器；完整下载准备不作为首播门槛，不用整页保护状态代替单资源证据。实际开始播放后独立登记完整缓存任务。保存操作只接受一个明确候选，登记缓存与完成后导出的意图，不自动播放声音。

入口沿用 `dev.omniflow.media.action.HANDOFF` 和 `dev.omniflow.media.extra.REQUEST`。Media 只接受 Android `callingPackage` 为 `dev.omniflow.browser` 且签名一致的调用。Browser 必须以 Activity result 方式调用；referrer、额外 package 字段和 JSON 不证明调用身份。

```json
{"version":2,"requestId":"opaque-request-id","operation":"play","pageUrl":"https://page.example/","candidates":[{"uri":"https://cdn.example/master.m3u8","title":"视频 1080p","mimeType":"application/vnd.apple.mpegurl","requestContext":{"resourceOrigin":"https://cdn.example/","headers":{"User-Agent":"synthetic-agent","Referer":"https://page.example/watch?id=synthetic","Origin":"https://page.example","Cookie":"sid=synthetic"}}}]}
```

支持 `operation=play`（1–5 个候选）与 `operation=save`（恰好 1 个候选）；默认 play 的原有编码不变。总 JSON UTF-8 最大 24 KiB，候选 URI 不重复。严格解析拒绝重复键、未知字段、数字/字符串强制转换、控制字符、userinfo、fragment 和非 HTTP(S) URI。URI 最大 8192 字符、标题 256、MIME 128、UA 384、Referer 2048、Cookie 4096。`pageUrl` 与 `resourceOrigin` 是带末尾 `/` 的规范 origin；Origin header 不带末尾 `/`。Referer 必须属于 pageUrl 对应来源。Cookie 只允许 HTTPS 资源；Origin/Referer 还要求页面与资源均为 HTTPS。省略无内容的 requestContext。

Browser 发送 save 前要求同签名、唯一且启用的导出接收入口声明 `dev.omniflow.media.capability.PLAY_CACHE_EXPORT`，值必须为整数 1。旧版 Media 可以继续接收兼容的 play；缺少此能力时 Browser 提示更新配套 Media，不把 save 改成无提示播放或旧版核验流程。

Handoff 消费原始 Intent extra 后，只把一次性随机内存 token 交给不导出的播放 Activity。尚未打开的 token 在两分钟后失效；进程回收后需返回网页重开前台播放，但已登记的缓存和保存任务保留。播放与后台下载使用唯一共享缓存；扩展请求上下文使用 AndroidKeyStore AES-GCM 加密的 noBackup 私有文件，按完整资源身份隔离。凭据不写入 Bundle、播放列表、DownloadRequest.data 或日志；本路径不隐式写播放历史或旧交接账本。

请求上下文只用于候选自身的精确 scheme/host/port origin。同源 HLS/DASH 子资源可继承，跨源子资源清空；HTTP redirect 一旦跨源，后续即便跳回原域也不会恢复任何这四项 header。禁止 HTTPS 根清单降级到 HTTP 子资源或跳转，禁止子资源/跳转中的 userinfo。生产 DNS 只允许全部解析结果为公网地址；字面 IP 在连接前校验，redirect Location 在打开下一跳前校验。前台播放的请求生命周期与后台完整缓存分开，关闭播放器不会取消完整缓存。

首次准备期限为 12 秒。失败仅在该候选尚未开始播放时自动尝试下一项；ExoPlayer 的失败重试次数设为零，队列不循环。成功开始播放后的网络错误会停留并解释，不会换成另一视频。手动暂停、后台、离开与销毁取消播放器准备计时和播放读取；“继续播放”恢复同一个候选与位置，后台缓存仍独立进行。完整缓存遵守网络、空间和用户单独暂停条件。DRM 没有许可配置时提示授权许可未配置，不绕过许可限制。

回执复用 V1：`{requestId,status,taskId:null,reason:null|string}`，status 为 accepted/rejected。accepted 仅表示请求已接收，不代表已经出画、缓存完成或文件保存成功；后续状态与错误在 Media 页面展示。旧版 Media 拒绝 V2 时 Browser 提示安装配套新版，不能降级到丢失上下文的 V1 播放。

共享 synthetic wire fixtures 在两个 APK 工程 `app/src/test/resources/media-trial-v2/`；Browser 实际编码结果与 request、save-request fixture 逐字节相同，Media 实际解码并重新编码相同；Media 回执 serializer 与 Browser decoder 使用相同 accepted/unsupported fixtures。此 JVM 互通验证不等同于真机跨 APK/站点解码验证。
