# Browser → OmniFlow Media：独立 APK 交接 V1

日期：2026-11-09。源码基线：`a6ebc5a012287c7c788e068266f333b42af01d81`。

此协议由 Media 分支维护接收端、校验器、回执账本及样例。Browser 分支维护发送端。本文不是双 APK 联调通过证明，Android 编译、真实发送端、设备 URI 授权与后台行为仍需运行验收。

## 1. 已有规范与命名

沿用 `OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md` 的独立应用身份 `dev.omniflow.media`。该草案没有冻结可调用的独立 Media Intent action，故本轮采用用户指定 V1。旧 `MediaCapabilityProtocolV1` 属于 Core/Media 内部宿主协议，不作为新 APK 的外部入口，不恢复 Core 转发。

| 项目 | 值 |
|---|---|
| 目标包 | `dev.omniflow.media` |
| 可见接收 Activity | `dev.omniflow.media.MediaHandoffActivity` |
| Action | `dev.omniflow.media.action.HANDOFF` |
| 请求 Extra | `dev.omniflow.media.extra.REQUEST`，JSON 字符串 |
| 回执 Extra | 主回执 `dev.omniflow.media.extra.REQUEST`（与现有 Browser 一致）；同时镜像到 `dev.omniflow.media.extra.RECEIPT`，JSON 字符串 |
| 返回机制 | Android Activity Result；`accepted/reused` 为 `RESULT_OK`，`rejected` 为 `RESULT_CANCELED` |

普通 `ACTION_VIEW` 与单个 `ACTION_SEND` 也进入此可见界面。所有外部请求需要用户确认，包括标称来自 Browser 的请求。`callingPackage` 仅作为 Android 提供的请求账本命名空间，不作为免确认授权；JSON 不含调用方身份字段，不能自报受信包名。

## 2. 请求字段与上限

整个 JSON 的 UTF-8 编码不超过 **24 KiB**。先复用 `MediaPortableJsonGuard` 严格检查 JSON 语法、重复/转义重复键与嵌套深度，再解析字段。多余字段、错误类型、尾随 JSON、控制字符均拒绝。V1 不静默忽略未知字段；未来不兼容扩展须升级 `version`，发送方应处理 `UNSUPPORTED_VERSION`。

| 字段 | 类型 | 规则 |
|---|---|---|
| `version` | JSON 整数 | 必填且为 `1`；字符串 `"1"`、小数 `1.0` 不接受 |
| `requestId` | 字符串 | 必填，1–128 个 ASCII 字符；首字符字母或数字，其后可用字母、数字、`.`、`_`、`:`、`-`；建议 UUID |
| `operation` | 字符串 | `play`、`download`、`play_and_save`、`open_library` |
| `uri` | 字符串 | 前三种操作必填，最多 8192 字符；`open_library` 不得携带 |
| `title` | 字符串 | 可选，1–256 字符；不能包含控制字符；不作为资源身份 |
| `mimeType` | 字符串 | 可选，最多 128 字符；只作媒体/传输提示，不能证明编码可解码 |
| `pageUrl` | 字符串 | 可选有效 HTTP(S) URL，最多 8192 字符；不会回读网页、Browser 文件或数据库 |
| `requestContext` | 对象 | 可选；本轮仅支持 `resourceOrigin` 与 `headers`；`open_library` 不接受 |
| `requestContext.resourceOrigin` | 字符串 | 资源请求范围；存在时必须严格等于 `uri` 的规范化 origin，包含尾部 `/`，不能宣称其他域；发送方应显式携带 |
| `requestContext.headers` | 对象 | 最多两项，值必须为字符串；仅 `User-Agent` 和 `Referer`，大小写归一化后不得重复 |

`resourceOrigin` 规范化规则：scheme/host 小写、默认端口省略、IPv6 正确包裹方括号、尾部 `/`。它是请求头的适用范围，不是调用者身份。为兼容无显式 scope 的最小请求，接收端可从已校验 URI 推导同样的范围；序列化输出始终显式携带。

`User-Agent` 最多 384 字符。`Referer` 必须是 HTTPS origin，无用户名、密码、路径（`/` 允许）、query 或 fragment，且与 `pageUrl` 的 HTTPS origin 一致；媒体 URI 也必须为 HTTPS。接收端保留完整媒体 URL 与 query；不会删掉 token、签名参数或以文件名合并资源。

Cookie、Authorization、Proxy-Authorization、API Key、任意 Header、外部指定轨道/授权 scope 均明确返回 **`CONTEXT_UNSUPPORTED`**，不会悄悄丢弃后假称成功。本轮尚未提供授权会话凭据转移，也不会存储这些凭据。以后支持时必须增加限域请求和重定向规则、受保护持久存储及清理策略，并配套真实测试。普通 AES-128 HLS 是否可通过正常密钥流程播放/下载，由 Media3 与资源授权决定；此协议不提供 DRM 密钥获取或绕过能力。

### URI 范围

- HTTP(S)：拒绝 userinfo、非法端口、fragment、控制字符和 `file:` / `data:` / `blob:` / `javascript:` / `intent:`。
- `content:`：仅支持 `play`。外部 Intent 必须通过 Android URI 读取授权；JSON 字符串自身不是授权。接收端在用户确认后检查本 UID 的读取权限并打开文件验证。只在提供方授予可持久权限时尝试持久化。
- 临时 content 授权：只向本应用的播放器显式转授同一个 URI，附带 data、单个 ClipData 项及读取 flag；不转发调用者的其他 extras 或多余 URI。没有持久授权时，重启后需要重新选择文件。
- 本轮没有将任意 provider 文件复制进下载缓存的导入器；对 content 的 `download` / `play_and_save` 返回 `UNSUPPORTED_OPERATION`。

## 3. 接受、复用与持久化

```json
{"requestId":"b51d80b7-301a-49be-a317-9ef49eaf0db9","status":"accepted","taskId":"64位SHA-256资源ID","reason":null}
```

`accepted` 只表示请求已接受。对于下载操作，必须先准备下载轨道、写入 Media3 `DownloadIndex` 并由引擎确认，再将请求回执原子写入 `noBackupFilesDir/media_handoff_receipts_v1.json`，同步并回读确认之后才返回。它不表示下载完成、资源已完整离线或编码已经解码成功。

`reused` 有两种来源：同一 requestId/同一指纹的历史已接受请求，或另一个 requestId 对应相同资源的已有下载。两者分开实现：

- **请求幂等**：账本按 Android 调用包（不可识别时为 `unattributed`）与 requestId 的哈希索引。指纹包括操作、完整 URI、标题、MIME、pageUrl 与规范化安全请求头。相同 requestId 不同内容返回 `IDEMPOTENCY_CONFLICT`。同进程中尚在处理的请求返回 `REQUEST_IN_PROGRESS`。
- **资源去重**：权威记录仍是 `MediaOfflineDownloads` / Media3 DownloadIndex。资源 ID 包含完整 URI 与请求头上下文，不由 requestId、标题或无 query 的 URL 代替。

账本仅保存哈希、任务 ID、固定状态/错误码和时间，不保存媒体 URL 或请求头，也不是第二个下载状态机。最多 4096 条，最近 30 天的记录不会为了腾出位置被自动丢弃；满额时拒绝新请求，已有请求仍可读取原回执。到期且当前没有执行中的记录可在后续新请求中清理；设备时钟跳变不能清掉仍在等待引擎回调的 reservation。进程重建遇到未回执的 pending 记录时重新与 DownloadIndex 按资源 ID 对账，不能把 pending 当作 accepted。

账本的创建、读取、写入和 reservation 释放都在接收端的串行 IO 队列执行；释放操作即使不直接读磁盘，也不得在主线程等待另一次 fsync 持有的锁。若原子写入可能已经落盘、随后同步或回读校验失败，下一次操作先重读持久文件，不能用旧的 pending 内存快照覆盖已经保存的 accepted 回执。损坏文件、错误字段类型、未知账本版本/字段或超限文件均拒绝执行新请求，不自动清空后重新派发。

`AtomicFile.finishWrite` 返回后，回读校验失败不能再调用 `failWrite`。本应用最低支持 API 24；已核对的 [AOSP Android 8.0.0_r1 实现](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-8.0.0_r1/core/java/android/util/AtomicFile.java) 会在完成写入时删除备份，随后错误调用 `failWrite` 将删除已提交的主文件。接收端把回读放在写入回滚区域之外。这里使用 Android 8.0 源码核查与 SDK 35 Robolectric 的真实 AtomicFile 写盘/受控读错回归，没有宣称 Android 8.0 设备测试通过。

每次实际执行还持有进程内 attempt token。只有该执行能够完成或释放自己的 pending reservation；第二个收到 Busy/Conflict 的界面即使被关闭，也不能释放第一个请求。过期回调不能释放后来的重试。token 不写入下载队列或跨进程状态。

接收 Activity 重建时保留原 requestId、已选择的 operation、指纹与“此前已确认”标志；URI 和请求头继续取自原 Intent，不额外写入保存状态。已确认请求的重建页面只能检查原请求，关闭或返回会报告 `RESULT_UNKNOWN`，不会把旧实例仍可能执行的下载误报为 `USER_CANCELLED`。尚未确认的页面仍可正常取消。销毁页面不撤销已经交给引擎的任务；旧实例收到结果后仍须完成持久回执，但不能重新拉起已销毁页面的播放界面。

页面暂时退出前台也不能后台拉起播放器。仅播放/打开媒体库的请求若在准备回调到达时尚未 resumed，将保留原 reservation 与一个待执行动作，恢复可见后才启动界面并提交 accepted；恢复前销毁会释放这项未执行的 reservation。对于已经持久化的下载，接收页仍可返回 accepted/reused，但只在接收页 resumed 时导航；后台回执不表示已启动播放界面。

用户已暂停的相同下载返回 `reused/TASK_PAUSED`，不会暗中继续流量下载；已有失败任务返回 `reused/TASK_FAILED`，由下载管理器里的明确重试操作处理。已有完成任务返回 `reused`，播放走已保存数据。历史幂等回执不是对当前任务仍然存在的保证：如果用户后来删除该任务，同一 requestId 仍不创建新的副本；一次新的用户保存动作应生成新的 requestId。

极小窗口内可能出现“引擎任务已持久化，但回执写入失败/接收页离开”的不确定结果。此时返回 `rejected/RESULT_UNKNOWN` 或调用方收不到结果；不能据此认定任务没有开始。发送方应使用**原 requestId 和原请求**重试以对账，不能自动生成新的完整下载。下载页和 DownloadIndex 是当前任务状态的权威来源。

## 4. 错误码

| reason | 含义与建议 |
|---|---|
| `INVALID_REQUEST` | 字段/类型/JSON 不合法；修正请求 |
| `UNSUPPORTED_VERSION` | 不支持主版本；升级或退回双方支持的协议 |
| `REQUEST_TOO_LARGE` | 超过 24 KiB；只发送最小媒体上下文 |
| `UNSUPPORTED_URI` | URI scheme、权限模型外的地址或 URL 格式不支持 |
| `UNSUPPORTED_OPERATION` | 操作未知，或 content URI 的保存操作尚未实现 |
| `CONTEXT_UNSUPPORTED` | 不支持的请求头/凭据/扩展字段；可由用户选择公开可访问的链接 |
| `URI_PERMISSION_REQUIRED` | 未获合法 content 读取权限或 URI 已失效；重新通过文件选择器授权 |
| `IDEMPOTENCY_CONFLICT` | 同 requestId 携带不同请求；原请求重试，新的用户操作另建 ID |
| `REQUEST_IN_PROGRESS` | 同一请求正在处理；等待或稍后用原 ID 对账 |
| `USER_CANCELLED` | 用户在执行前取消 |
| `STORAGE_ERROR` | 请求账本写入/读取失败，尚未派发新任务 |
| `PREPARE_FAILED` | 资源/轨道准备失败；不返回含签名 URL 的原始异常 |
| `EMPTY_RESOURCE` | 源站返回空媒体内容，未创建可播放的保存任务 |
| `NOT_VOD` | 没有点播结束边界；可以尝试仅播放，不能冒充完成的离线下载 |
| `AUTH_REFRESH_REQUIRED` | 正常授权或链接需刷新；不无限重试 |
| `LOW_SPACE` | 存储不足；清理后由用户继续 |
| `WAITING_WIFI` | 仅 Wi-Fi 设置尚不满足，未发送下载准备请求、尚未 accepted；需连接非计费 Wi-Fi 或明确修改设置后重试 |
| `CONTENT_CHANGED` | 资源版本变化；旧片段不能与新字节拼接 |
| `UNVERIFIABLE_RESUME` | 无法证明旧缓存与当前资源同版本；不能事后给旧片段补上新 ETag 继续拼接 |
| `RANGE_UNSUPPORTED` | 当前保存/定位路径无法满足资源范围请求 |
| `RANGE_NOT_SATISFIABLE` | 服务端返回 416，需要重新校验资源范围或链接 |
| `INVALID_CONTENT_RANGE` | 206 的范围、长度或实际正文不符合请求，不能当作已完整保存 |
| `HTTP_ENCODING_UNSUPPORTED` | 服务端改变传输编码，无法安全按原字节位置缓存 |
| `NETWORK_ERROR` / `NETWORK_TIMEOUT` | 网络传输失败或超时；不会回传包含 URL 的原始异常 |
| `OFFLINE_INCOMPLETE` | 已有完成记录的缓存缺片，不能冒称完整离线 |
| `DRM_UNSUPPORTED` | 当前下载没有实现此保护机制，不尝试绕过 |
| `TRACKS_UNAVAILABLE` | 无法得到可冻结的下载轨道 |
| `PREPARE_TIMEOUT` | 资源/轨道准备超时 |
| `BACKGROUND_START_RESTRICTED` | Android 当前不允许启动所需后台任务，重新在可见 Media 页面操作 |
| `HTTP_ERROR` | 服务端返回未分类错误；原始 URL 与响应异常不外泄 |
| `TASK_PAUSED` / `TASK_FAILED` | 已有任务被复用；需要在 Media 下载页明确继续/重试 |
| `BUSY` / `THROTTLED` | 正在删除/排他操作或并发限制；不要创建另一个完整任务 |
| `RESULT_UNKNOWN` | 可能已写入任务但未可靠回执；用原请求对账 |
| `PLAYBACK_UNAVAILABLE` | 无法打开本应用的播放器/媒体库入口 |

本轮新请求的网络元信息/轨道准备尚未完成时，`WAITING_WIFI` 不代表已创建可自动恢复的下载任务；调用方必须保留原请求以便稍后再次提交。已经 accepted 的任务仍由 Media3 根据网络条件等待和恢复。这两种状态不得混称“已加入后台队列”。

外部可见信息使用固定错误码、host 或“已授权的本地媒体”；不输出原始异常、query、Cookie 或 Authorization。通知和媒体标题还由播放器自己的显示策略处理。

引擎到此入口的映射已固定：`PERSISTENCE_PENDING` / `PERSISTENCE_FAILED` 映射为 `RESULT_UNKNOWN`；受控 `MediaTransferException` 仅能透出上表白名单；其他异常或未列出的内部码统一为 `PREPARE_FAILED`。缓存初始化失败由引擎归为 `STORAGE_ERROR`。`EXPORT_*`、`NOT_FOUND`、`NOT_COMPLETE`、`UNSUPPORTED_EXPORT`、`RESOURCE_IN_USE` 等属于 Media 内部导出/删除操作，不是此 V1 四种 handoff 操作的回执扩展。不得直接把异常 message 写入 JSON。

现行网络工厂使用 Media3 OkHttpDataSource：无 CookieJar 会话状态，逐网络请求剥除 Cookie、Authorization、Proxy-Authorization；UA/Referer 只在规范化同 origin 请求中使用，跨 origin 的每一跳继续剥除 Referer/UA/Origin，跨 scheme 不自动跟随。V1 仍不接收或持久化授权凭据，此实现不扩展 Cookie 能力。

### 当前 Browser 错误显示映射

当前真实 Browser codec 已识别本接收端的 **37 个固定 reason**，逐项映射为对应小写值；例如 `CONTEXT_UNSUPPORTED` 映射为 `context_unsupported`。互操作测试从 Media 生产常量和引擎错误白名单提取完整集合，再用真实 Browser 解码逐项严格检查，不从 Browser 自己的允许列表推导预期。

| Media 回执 | 当前 Browser 处理 |
|---|---|
| `reused/TASK_PAUSED`、`reused/TASK_FAILED` | 保留 `task_paused`、`task_failed`，状态保持 REUSED；不当成新 accepted |
| `rejected/RESULT_UNKNOWN`、`rejected/REQUEST_IN_PROGRESS`、`rejected/IDEMPOTENCY_CONFLICT` | 保留小写 reason；即使 Activity 返回 RESULT_CANCELED，也解释为 UNKNOWN_RESULT，需要保留原请求编号对账 |
| 上表其余固定 reason | 保留对应小写固定码，按状态显示安全文案 |
| 未知但格式合法的 reason 文本 | rejected 降级为 `unavailable`；accepted/reused 的 reason 设为 null，不把任意文本显示给用户 |
| 含控制字符或超过 256 字符的 reason | 拒绝该回执，不按正常业务错误处理 |

本分支只更新 Media 的接收端规范与双 codec 测试，没有修改 Browser 业务。

## 5. Browser Agent 发送示例

```kotlin
val json = JSONObject()
    .put("version", 1)
    .put("requestId", UUID.randomUUID().toString())
    .put("operation", "play_and_save")
    .put("uri", selectedMediaUrl) // 保留完整签名 query
    .put("title", displayTitle)
    .put("mimeType", "application/vnd.apple.mpegurl")
val intent = Intent("dev.omniflow.media.action.HANDOFF")
    .setPackage("dev.omniflow.media")
    .putExtra("dev.omniflow.media.extra.REQUEST", json.toString())
// 在可见 Activity 中通过 Activity Result API 启动；捕获 ActivityNotFoundException。
mediaHandoffLauncher.launch(intent)
```

如果确需合法 UA/Referer：

```json
{
  "version": 1,
  "requestId": "browser-play-save-001",
  "operation": "play_and_save",
  "uri": "https://cdn.example.org/video/master.m3u8?signature=user-supplied",
  "title": "用户选择的视频",
  "mimeType": "application/vnd.apple.mpegurl",
  "pageUrl": "https://watch.example.org/detail/1",
  "requestContext": {
    "resourceOrigin": "https://cdn.example.org/",
    "headers": {"User-Agent":"Browser-UA/1.0","Referer":"https://watch.example.org/"}
  }
}
```

当前真实 Browser codec 使用上述 `resourceOrigin`，从同一 `extra.REQUEST` 读取回执，并拒绝回执额外的 `version` 字段；本接收端已按这三个现行约定兼容，回执只包含 requestId/status/taskId/reason。

`requestContext` 默认省略。不得调用 CookieManager 收集会话或注入原网页的完整 Referer；不要发送 activity class、任意 Intent、flags、代码或任意头。查询 Media 是否安装只需针对已知 action/目标包声明最小 `<queries>`。

## 6. 双 APK 联调步骤与证据边界

1. Windows 对同一可审计提交构建 Media 与 Browser；记录包名、版本、APK hash 与签名。先只安装 Media 验证自己的 URL 与 SAF 入口。
2. 在真实 Browser 媒体候选菜单发送 `play`、`download`、`play_and_save` 与 `open_library`。确认页面检查操作，再读取 ActivityResult 的同 requestId 回执。
3. 对同请求原样重发：应 `reused`，DownloadIndex 不多出完整任务；同 ID 修改 URI应 `IDEMPOTENCY_CONFLICT`。另一个 ID 的同资源请求由引擎资源去重复用。
4. 让夹具限速，在下载未完成时开始播放并跳到未缓存位置；服务器记录 Range 与实际发送字节，分别核对持久下载、播放和字节复用。
5. 关闭 Browser，Media 应独立继续任务；再关闭 Media 页面/划走、进程回收、强行停止和重启，逐项记录不同结果。强行停止不承诺继续。
6. 下载完成后断网播放完整选定轨道；不要只播放开头或依赖仍在后台的 Browser。
7. 使用未授权 content URI、过期授权、错误 JSON、超长输入、Cookie/Authorization、伪造 callerPackage 测拒绝；不应泄漏原始秘密或静默执行。

本分支的 JVM 测试验证解析、幂等与故障状态，不验证 Android URI grants、ActivityResult 回传或实际双 APK 交接。测试发送器通过也不能记作 Browser 联调完成。

### 本轮实际执行的协议验证

- Media 生产解析器、回执账本、脱离 Browser 的上下文校验（含 IPv6 origin、重复净化幂等、非拥有者/过期回调不能释放请求、落盘后错误恢复、时钟跳变、满额与损坏文件）：Kotlin 2.3.0 / JUnit 4.13.2，**37 项通过**。
- 实际 `MediaHandoffActivity` 的 Robolectric 生命周期测试 **4 项通过**：已确认请求保留原 ID/操作，关闭不误报取消；未确认请求仍可取消；旧实例销毁后的延迟 reservation 回调不拉起页面；pause 后不启动或接受播放，resume 后才启动并回执；pause 后销毁可释放未启动的原请求。测试控制真实接收端 IO 队列与 ActivityController，只验证接收页边界，不替代真实下载、系统进程回收或设备后台验收。
- 真实私有存储适配器/AtomicFile 的故障注入回归 **1 项通过**：实际写盘与 fd.sync/finishWrite 后注入一次 readback IOException，确认没有调用 failWrite、已保存回执仍可读取并复用。模拟异常不是 Android 8.0 设备测试。
- 读取同工作区当前真实 Browser 生产 `BrowserMediaHandoffContract.kt`，复制快照与 Media 生产 codec 共同编译，再跑双向请求/回执测试：**13 项通过**。包括现有 Browser fixture、三种媒体操作、媒体库、128 字符 ID、24 KiB 限制常量、完整 query、`resourceOrigin`、IPv6、回执三状态、全部 37 个固定 reason 的精确映射、不确定结果状态、恶意/未知 reason 隐藏、非法 reason 与不匹配 ID 拒收。
- Browser codec 快照 SHA-256：`d2eca22374b38e546765ca70f6ae1f84ac6f83bf4917d15d7e8f289f19b37c51`。旧互操作测试曾因 Browser 已支持新 reason 而出现 9 项中的 1 项失败；保留该失败证据，修正测试预期并扩大为当前 13 项，不把原失败记录改写为通过。
- 运行命令（参数需指向实际本地 checkout 和现有 JVM jar 目录）：

```text
python apps/media/tools/check_browser_codec_interop.py --browser-checkout BROWSER_CHECKOUT --jvm-jars JVM_JAR_DIRECTORY --output-dir EVIDENCE_DIRECTORY
```

脚本保存双方实际源文件快照/hash、编译日志和 JUnit 日志。此结果只证明当前两个生产 codec 的 wire 兼容；没有运行 APK 构建或 Android 双应用交接。

## 7. Android 依据

- [Intent URI grants / ClipData](https://developer.android.com/reference/android/content/Intent)
- [持久 URI 权限](https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions)
- [AtomicFile](https://developer.android.com/reference/android/util/AtomicFile)
