# M1 · Core → Media 能力协议 v1（2026-10-29）

**状态：已提交源代码；协议 v1 的字段、错误语义和公共 ABI 已定义。Media 适配器尚未接线；真实模块独立编译、安装及媒体执行验收未完成。**

- 开发分支：refactor/m1-media-capability-contract-20261029
- 基线：refactor/r6-core-integrator-20261029
- 不修改 main，不合并 PR，不触发 GitHub Actions。
- 主要文件：native/android/MediaCapabilityProtocolV1.kt、native/android/MediaCapabilityRouter.kt、native/android/OptionalFeaturePorts.kt。

## 1. 请求信封与调用入口

统一请求（Android/Dart 传输为 MethodChannel Map；如下 JSON 仅作示例）：

~~~json
{
  "schemaVersion": 1,
  "requestId": "req-unique-per-attempt",
  "capabilityId": "media.play",
  "idempotencyKey": "user-action-7d8f",
  "arguments": {
    "url": "https://media.example/video.mp4?signature=exact",
    "kind": "VIDEO",
    "title": "Demo",
    "userAgent": "OmniFlow/1",
    "refererOrigin": "https://site.example/"
  }
}
~~~

- schemaVersion：严格整数 1。其他版本为 UNSUPPORTED_VERSION；缺失/非整数为 INVALID_ARGUMENTS。
- requestId：每次调用唯一；1–96 位，ASCII 字母数字开头，其余仅字母数字、下划线或连字符。只做请求关联，不代表幂等。
- idempotencyKey：所有有副作用的操作必填（1–128 位，允许 ASCII 字母数字及 ._:-），重试必须复用；只读查询禁止携带。
- capabilityId：只能是下面四种；未知返回 UNKNOWN_CAPABILITY。arguments 严格 allowlist，最多 12 项，未知字段拒绝。
- 原生入口：MediaCapabilityRouter.invoke(context, request, callback)。Flutter 入口：dev.omniflow/router → invokeMediaCapability，输入上述 Map，输出 Receipt Map。
- Core 只在显式调用时从硬编码受信任类名 dev.omniflow.omniflow.MediaCapabilityPortAdapter 解析 MediaCapabilityPort；不在 Router 首帧加载 Media3，不从网络/Dex 加载类名，不自动换第三方 App。
- 未安装：MODULE_NOT_INSTALLED。已编入、但缺少适配器或 ABI 不一致：MODULE_INCOMPATIBLE。
- **当前 Media 尚未提供 MediaCapabilityPortAdapter**：新入口可明确报告不兼容，但还不能执行四种新操作。旧的 getMediaSessionSnapshot、mediaSessionCommand、openMediaSession 保持独立运行。

## 2. 能力参数与语义

| 能力 | 参数 | 语义 |
| --- | --- | --- |
| media.play | url 与 offlineTaskId **恰有一个**；可选 kind/title/playlistToken；网络 URL 可选 userAgent/refererOrigin，纯离线 ID 禁止这两个 Header；必须幂等键 | accepted 表示已接收播放意图，不代表开始播放、解码成功或完成离线缓存。 |
| media.download | start：必须 url、confirmed=true、幂等键；可选 kind/title/userAgent/refererOrigin；不得指定新 taskId | 下载动作必须用户确认。Media 先对账已有 DownloadIndex、任务及缓存证据，不能重复创建同一任务。 |
| media.download | pause/resume/retry/cancel：必须 taskId、幂等键，不允许携带 url/标题/headers | 只影响指定任务；cancel 不得偷偷删除已经保存的用户媒体。明确移除文件需要独立且用户确认的操作。 |
| media.download | status：必须 taskId；无幂等键 | 只读真实任务状态；读取失败为 STATUS_UNKNOWN，不能推断已下载完。 |
| media.library | action=open；可选 taskId 或 mediaRef（二者不能同时有）；必须幂等键 | 打开 Media 私有媒体库/定位媒体；Activity 启动成功不代表用户完成选择。 |
| media.savedCandidates | url 必填；可选 kind、limit (1–50)、cursor；无幂等键 | 只读保存候选；区分 exact 原始 URL 与签名 Query 不同的可能版本。不得自动跨签名复用缓存。 |

URL 最长 8192 字符；只允许 http(s)，必须有 host，不得含 userinfo、fragment 或控制字符。原始 URL 和签名 query 必须保留，不擅自规范化 cache key。kind 仅支持 HLS/DASH/VIDEO/AUDIO/UNKNOWN；title 最多 512 字符，userAgent 最多 384 字符。refererOrigin 必须为 HTTPS Origin，路径只能是 /，不能带查询、fragment 或凭据，且只能配合 HTTPS 媒体 URL。不得把 Cookie、Authorization、任意页面 Header 或敏感 URL 记录进日志。

## 3. 标准回执

~~~json
{
  "schemaVersion": 1,
  "requestId": "req-unique-per-attempt",
  "capabilityId": "media.download",
  "idempotencyKey": "user-action-7d8f",
  "ok": true,
  "code": "ACCEPTED",
  "outcome": "accepted",
  "retryable": false,
  "data": {
    "taskId": "media-task-1",
    "taskState": "queued"
  },
  "message": null
}
~~~

- outcome=accepted：调度成功，code 为 ACCEPTED 或 ALREADY_IN_PROGRESS；**不能解释为下载完成**。
- outcome=completed：请求动作确定完成，code 为 OK 或 ALREADY_COMPLETE；媒体内容是否完整仍以 Media 的 Index/完整缓存证据为准。HLS/DASH 未验证完整分段不可冒充离线完成。
- outcome=rejected：明确拒绝且未执行，ok=false，data 强制为空。
- outcome=unknown：已交付给 Media 后出现状态不确定；不自动重复副作用操作，应重读状态。
- Core 校验回执 requestId/capabilityId/idempotencyKey 与 outcome-code 的一致性；不一致时返回 MODULE_INCOMPATIBLE/unknown，抑制未匹配的数据。
- retryable 是给用户再查询或决策的提示，不是 Core 的自动重试开关。
- 常见错误：INVALID_ARGUMENTS、INVALID_URL、UNSUPPORTED_VERSION、UNKNOWN_CAPABILITY、MODULE_NOT_INSTALLED、MODULE_DISABLED、MODULE_INCOMPATIBLE、USER_CONFIRMATION_REQUIRED、IDEMPOTENCY_CONFLICT、PERMISSION_DENIED、USER_CANCELLED、ACTIVITY_UNAVAILABLE、TASK_NOT_FOUND、BUSY、THROTTLED、LOW_SPACE、SESSION_ERROR、HOST_DETACHED、EXECUTION_FAILED、STATUS_UNKNOWN。

### 成功回执 data 字段（严格白名单）

| 能力 | 允许字段 | 约束 |
| --- | --- | --- |
| media.play | operationId、sessionId、mediaRef、state | ID 为安全不透明标识；state 仅 queued/opening/playing/unknown |
| media.download | taskId、taskState、cacheEvidence、bytesDownloaded、bytesTotal、retryAfterMs | taskState 为 queued/running/paused/completed/failed/unknown；cacheEvidence 为 complete/partial/unknown；三个数值字段是非负整数 |
| media.library | opened、targetId | opened 为布尔值，targetId 为安全不透明标识 |
| media.savedCandidates | matches、nextCursor、hasMore | matches 最多 50 项；每项只允许 taskId、matchType (exact/possible)、taskState、cacheEvidence、kind、title；nextCursor ≤256 字符，hasMore 为布尔 |

成功回执 data 不得包含完整 URL、签名 Query、Headers、Cookie、Authorization 或本地文件路径。未知字段被 Core 拒绝并映射为 MODULE_INCOMPATIBLE/unknown。拒绝或未知回执不泄露 data；message 最长 256 字符，不能包含 URL、Authorization、Cookie 或控制字符。

## 4. 幂等与下载去重

1. 每次操作有 requestId，重试同一逻辑动作必须保留 idempotencyKey。协议使用 schemaVersion + capabilityId + 按键排序的 arguments 生成稳定 SHA-256 指纹，排除 requestId 和 idempotencyKey。
2. **Media owner** 必须持久保存（幂等键、指纹、任务 ID/状态、回执）并在可执行副作用前建立原子去重记录。同键同指纹复用已有结果；同键不同指纹返回 IDEMPOTENCY_CONFLICT。
3. 不同幂等键指向同一完整签名 URL 时，仍需由 Media 的 DownloadIndex/缓存证据及 pending guard 做资源级去重。不能重新下载已完成的文件。
4. 即使 URL 路径相同，签名 query 变化也不能直接视为同一缓存。media.savedCandidates 只能给人工确认使用，不能自己改变来源身份。
5. Core 的 AtomicBoolean 门闩只保证单次回调最多交付一次，并以 30 秒回执超时返回 STATUS_UNKNOWN/unknown（后到回执丢弃），不承担持久幂等数据；Media 接收后异常不自动重复 start。

## 5. 跨 Gradle 模块 ABI 修复

- 已公开 Core ABI：WorkspaceFeatureBridge、ModuleCapabilityProtocolV1、FeatureEntryPoints、MediaCapabilityPort、MediaCapabilityProtocolV1、MediaCapabilityRouter。
- 原 MediaWorkspaceBridge 构造器由 MainActivity 改为 Android Activity。WorkspaceFeatureHost 对 Media 使用 genericActivityConstructor 匹配 Activity 构造器；其他模块构造器保持原签名，测试同步修改。
- Media UI 已使用 Core-owned OmniPalette、OmniNativeUi、OmniGlyph、OmniThemeMode；这些声明从 internal 改为公共类型，避免独立 Kotlin Gradle 编译模块不可见。
- 新源码在 modules/source_owners.json 中归属 Core，并同步加入 scripts/bootstrap.sh 和 scripts/bootstrap.ps1。
- 这仅解决**已识别的 Kotlin API 可见性问题**；尚未证明 Core/Media/Browser 的真实独立 Gradle 编译。Media→Browser 的 MediaSniffer/MediaRequestContext 和 Browser→Media3 的反向直接调用仍属于其他 owner 的后续拆分任务。

## 6. 交接与验收状态

- **Media owner**：新增带保留规则的 MediaCapabilityPortAdapter，接线四项能力，真实持久任务去重与错误回执，避免另建播放或下载引擎。
- **Browser owner**：改用 Core 的 MediaCapabilityRouter 公共原生 API，不直接包含 Media3；Media 缺失时由用户明确选择第三方播放器。第三方不作为内置下载服务。
- **构建 owner**：完成真实 Android Gradle module / Manifest / Split / 签名 / PackageInstaller / R8 边界；核查 Core-only、Browser-only 依赖树不带 Media3。
- 已编写纯 Kotlin MediaCapabilityProtocolChecks / JUnit 包装，修改 WorkspaceFeatureContractsTest，以及新增 tools/test_m1_media_contract.py 源码守卫。
- **尚未执行** Flutter analyze/test、Android Gradle/JUnit、APK/R8/真实设备/网络下载与重复下载验收，也没有触发 GitHub Actions。远端源码核查不等于执行测试。

M1 的协议与公共入口可以作为 Media/Browser 接线基线，但必须等适配器和实测结果通过后才能声明端到端完成。
