# Browser → Media V1 发送端样例与测试接收器

本目录属于 **Browser 分支的发送端样例和可执行测试夹具**，不修改公共契约规范。本轮已只读核对 Media 提交 `28951cba6460e4336f92ef575e6caaf732618069` 的 `docs/contracts/media-handoff-v1.md`、`apps/media/app/src/main/java/dev/omniflow/media/MediaHandoffContract.kt` 与 `MediaHandoffActivity.kt`。两端源码中的 V1 字段已经对齐；此结论不代表 Android 构建或真实双 APK 联调通过。

## 已采用的用户指定字段

| 项目 | 值 |
|---|---|
| Action | `dev.omniflow.media.action.HANDOFF` |
| 目标包 | `dev.omniflow.media` |
| Extra | `dev.omniflow.media.extra.REQUEST` |
| 载荷 | JSON 字符串，最多 24 KiB UTF-8 |
| 必填 | `version: 1`、`requestId`、`operation` |
| 操作 | `play`、`download`、`play_and_save`、`open_library` |
| URI | 前三种操作必填 HTTP(S) URI，保留完整查询参数和顺序，不规范化签名 URL |
| 可选 | `title`、`mimeType`、`pageUrl`、`requestContext` |
| 回执字段 | `requestId`、`status: accepted/reused/rejected`、可空 `taskId`、可空 `reason` |

**回执传输已与 Media 冻结 V1 对齐**：Media 接收 Activity 在**同一个 REQUEST extra** 中放回执 JSON 后 `finish()`，`accepted/reused` 使用 `RESULT_OK`，`rejected` 使用 `RESULT_CANCELED`。Media 同时镜像到 `dev.omniflow.media.extra.RECEIPT`，Browser 继续读取主 REQUEST extra。真实播放界面由 Media 自己启动和管理；Browser 没有新增第二套 action/extra。

Browser 先查询唯一、已启用、导出的目标包接收入口，再设置明确的 `ComponentName`。打开 Activity 只记为 `STARTED`；必须收到 requestId 相符的回执才显示接受/复用。回执缺失、损坏、ID 不符或非成功 resultCode 下的接受回执均显示“状态未知”，不会自动重发。接收器应只声明一个 HANDOFF / DEFAULT Activity。

## 已对齐的 `requestContext`

```json
{
  "resourceOrigin": "https://media.example.org/",
  "headers": {
    "User-Agent": "OmniFlow-Browser-Fixture/1.0",
    "Referer": "https://watch.example.org/"
  }
}
```

- 当前只允许 `User-Agent`（最多 384 字）和 HTTPS 来源 origin `Referer`；不导出 Cookie、Authorization、任意网页 Header、CookieStore 或私有文件。
- `pageUrl` 在发送前缩减为 origin，去除页面 path/query/fragment；媒体 `uri` 则完整保留，二者处理不可混用。
- 头的作用范围是 `resourceOrigin`。Media 必须对**每次重定向及 HLS/DASH 子资源请求**重新检查 origin，跨域、换协议、换端口均不自动携带上下文。本分支的 `headersForTarget` 有可复用测试，发送端自身不能替接收端执行重定向隔离。
- 本轮没有实现登录凭据导出；需要网页登录的资源返回 `needs_login_context` 并留在网页播放。不要将“未携带 Cookie 探测成功”理解为永久可用。
- 受保护、仅网页内、未验证及不支持的候选不交接；Media 仍须自行校验输入与独立访问能力。
- 普通剪贴板复制只允许用户明确确认的已验证、无必需上下文、无查询参数链接；含 query 的 URL 可能有不透明凭据，因此当前保守禁用复制。外部播放器另经用户确认，仅接收 URI/MIME，不携带请求头；播放器是否支持 HLS、格式或认证需在实际目标应用验证。

Browser 识别已冻结 Media V1 的固定 `reason` 白名单，并仅为固定代码显示本地文案。大写 Media 代码统一转为小写后处理；未知文本不直接呈现，以免回执夹带 URL、凭据或内部错误。`accepted` 仅表示接收，不表示下载完成。

| Media 回执 | Browser 处理 |
|---|---|
| `rejected / RESULT_UNKNOWN` | 可能已经写入任务，显示状态未知并保留原请求 ID，不自动重发 |
| `rejected / REQUEST_IN_PROGRESS` | 同请求仍在处理，保留原 ID，不创建另一个下载 |
| `rejected / IDEMPOTENCY_CONFLICT` | 原 ID 已对应其他内容，保留 ID 并要求先核对 Media |
| `reused / TASK_PAUSED` | 明确提示复用暂停任务，不宣称已继续下载 |
| `reused / TASK_FAILED` | 明确提示复用失败任务，需在 Media 检查后重试 |
| `rejected / WAITING_WIFI` | 明确提示本次尚未接受或加入队列，需要满足网络设置后操作 |
| `AUTH_REFRESH_REQUIRED`、`CONTEXT_UNSUPPORTED`、`DRM_UNSUPPORTED` | 分别提示刷新原网页、保留网页访问、保护内容当前不支持 |

Android Sender 直接调用生产 codec 的纯 `receiptState`/`receiptMessage` 策略。不能把 wire 的 `rejected` 一律当作“任务未开始”：Media 的不确定结果仍需要对账。Browser 当前保留待处理 ID，提供进入 Media 检查与人工清理标记；它没有持久化带签名 URL 的原始请求，也没有自动原样重放功能。

## 纯协议测试

生产文件是 `app/src/main/java/dev/omniflow/omniflow/BrowserMediaHandoffContract.kt`；JVM 测试为 `BrowserMediaHandoffContractTest.kt`。覆盖四种操作、非法/重复 JSON 字段、精确版本、查询参数保留、头白名单、跨域隔离、损坏回执、ID 匹配、敏感信息和公开复制政策。

Windows 完整工程使用：

```powershell
gradle.bat -p apps/browser :app:testDebugUnitTest
```

实际是否已执行、结果如何，以 Browser 交接报告为准；本 README 中的命令不是成功证据。

跨端生产 codec 回归在 Browser 目录维护，按已提交的 Media SHA 只读提取源文件，不修改另一工作树：

```powershell
python apps/browser/contract-fixtures/check_media_codec_interop.py `
  --media-ref 28951cba6460e4336f92ef575e6caaf732618069 `
  --jvm-jars JVM_JAR_DIRECTORY --output-dir SCRATCH_EVIDENCE_DIRECTORY
```

运行时会保存真实 Media/Browser codec 快照、提交 SHA、文件 SHA-256、编译与 JUnit 日志。该命令只运行 JVM 生产协议与回执状态测试，不执行 Android Gradle、安装、播放或下载。

## 独立 TEST RECEIVER

`receiver/` 为一个独立 Android 工程，编译时拷贝生产 codec 的**单个源文件**；不依赖 Browser APK、Core 或 Media 引擎。它没有 Internet 权限、播放器、下载服务或真实任务，只让测试者选择回执。

安装身份为 `dev.omniflow.media`，显示名为 **OmniFlow Media TEST RECEIVER**。这会与真实 Media 占用同一安装身份。仅在隔离设备/测试用户中使用；不要覆盖真实 Media，不要为了安装夹具自动卸载已有应用或清除数据。

```powershell
# JDK 17、Android API 36、仓库指定 Gradle 已就绪后：
gradle.bat -p apps/browser/contract-fixtures/receiver :app:assembleDebug
# 产物：apps/browser/contract-fixtures/receiver/app/build/outputs/apk/debug/app-debug.apk
```

协议设备步骤：

1. 没有 Media 的隔离设备上，仅安装 Browser，打开测试 MP4/HLS 页面，验证浏览不依赖其他 APK；点击媒体操作应提示 Media 未安装。
2. 安装测试接收器，再从 Browser 的已验证候选选择播放、下载或边下边播。接收器必须显示 TEST RECEIVER 和请求操作。
3. 分别选择 accepted、reused、rejected、UNSUPPORTED_VERSION、RESULT_UNKNOWN、REQUEST_IN_PROGRESS、WAITING_WIFI、TASK_PAUSED、TASK_FAILED、错误 ID、损坏回执、无回执，检查 Browser 对应消息。RESULT_UNKNOWN/REQUEST_IN_PROGRESS 后应保留等待标记，阻止新请求；不能把 Activity 打开视为接收。
4. 使用本目录无 URI/版本 2 JSON 向接收器发送 malformed/unsupported 请求，检查生产 codec 拒绝。
5. 关闭 Browser 后夹具**不会**有播放或下载；它仅验证协议，此项不能冒充真实两 APK 生命周期联调。

真实 Media 可用后重新做：网页发现 → 有限验证 → 用户选择边下边播 → 真实 Media 回 accepted/reused → 关闭 Browser → 在真实 Media 中确认任务持续与字节/播放进度。完成此步骤前必须标记“真实双 APK 联调未验证”。
