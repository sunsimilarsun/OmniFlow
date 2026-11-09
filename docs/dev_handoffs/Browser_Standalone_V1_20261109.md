# OmniFlow Browser 独立 APK 源码交接 · 2026-11-09

后续 Windows 本地构建与优化见 [Browser 0.1.2-dev 手势与 Lint 报告](../BROWSER_BAR_GESTURES_LINT_20261109.md)及[上一版 0.1.1-dev 本地报告](../BROWSER_LOCAL_BUILD_20261109.md)。下文保留原源码交接时的验证范围；其中“尚未 Android 编译”描述的是原阶段，不覆盖后续报告。安装与真机联调仍未验收。

## 身份与工程事实

- 仓库：`sunsimilarsun/OmniFlow`
- 功能分支：`feature/browser-standalone-v1-20261109`
- 实际 `BASE_SHA` / 重新核对的远端 main：`a6ebc5a012287c7c788e068266f333b42af01d81`
- 应用名：`OmniFlow Browser`
- applicationId / namespace：`dev.omniflow.browser`
- 源码版本：`0.1.0-dev`，versionCode `1`，minSdk 24 / targetSdk 36。
- 独立 worktree：`/workspace/scratch/7ab6bd768999/browser-standalone`。
- 本地旧目录 `/workspace/scratch/5b83cd7fe0a9/omniflow` 是 Search 快照，有未提交修改；没有修改该工作树。

当前环境 Git CLI 没有私有仓库凭据，因此通过已授权 GitHub 连接读取原始 commit/tree/blob，重建并逐对象校验 SHA 后创建真实 BASE 的稀疏 worktree。不是把任意本地快照伪装成 main。修改全部在 `apps/browser/`，以及本 Browser 交接文件；没有修改根 Gradle、公共协议、`native/android`、Search 或 Media 引擎。

旧 Browser 分支 `feature/browser-zip-v1-20261029` 的头为 `759bc70c4892349c81f1519c40ffd950e1a80fc7`，与 main 分叉，比较结果 ahead 21 / behind 257，公共基线 Core 13。已核查其浏览器和订阅生命周期修复，提取适用的处理，不合并 ZIP 宿主方案。执行前未发现同名 Browser 独立任务分支。

两个现存工作流 `android-apk.yml`、`cleanup-artifacts.yml` 均仅 `workflow_dispatch`；本分支不修改工作流。提交/发布前另核对同名分支和关联 PR。没有运行 GitHub Actions、没有创建/合并 PR、没有覆盖 main。

## 核查与复用结果

| 核查项 | 实际实现 | 本轮结果 |
|---|---|---|
| WebView、标签、书签、历史、全屏、阅读 | main 已有原生实现 | 提取到独立 Activity，保留最多 8 个懒创建标签 |
| 广告规则、订阅、用户脚本 | main 已有实际解析/存储/执行 | 复用 Browser 自有副本；订阅前台 lease 与空闲线程释放 |
| BrowserHostActivity / HostedBrowserScreen / ZIP | 强依赖旧模块宿主 | 独立 APK 不编译这些类 |
| 搜索框的本机 Search / Core 路由 | 旧 Browser 直接调用 | 改成本应用地址/关键词搜索，无另一 APK 运行依赖 |
| MediaSniffer / Probe / Context | 有被动观察与有限探测，但状态/跳转/HLS 不完整 | Browser 自有副本增强，不改 Media 引擎 |
| 文件选择、网站媒体/定位权限 | main 未接 WebChromeClient 对应回调 | 新增当前页面绑定、运行时授权、撤销和文件选择回执 |
| 独立 Media HANDOFF | main 没有实际端点，架构文档仍是草案 | 实现用户默认 V1 发送器与独立测试接收器 |

## 实施状态

| 阶段 | 已完成源码 | 尚未验收 |
|---|---|---|
| B0 | 独立 Gradle 工程、Manifest/launcher/VIEW/SEND、应用 ID 和优化测试变体 | Windows Android 构建、单独安装、启动 |
| B1 | 浏览基础、MP4/HLS、媒体面板、明确目标的 V1 发送器 | WebView 真机行为、真实 Media 接收 |
| B2 | 有界验证、上下文/跳转隔离、错误状态、DASH 降级、保护判断、权限/数据入口 | 设备权限/文件选择/全屏，以及各网站实际兼容性 |
| B3 | 本地 HTTP 语料、生产 JVM 验证、测试接收器、Windows 性能采集脚本 | 真实双 APK 联调、冷启动/PSS/体积/帧率数据 |

不能把 B0/B3 标为已构建、已安装或已联调。当前没有交付 APK；也没有为实现本轮目标运行 Mac 或 Linux Android APK 编译。

## 重要实现与修复

- 保留原生轻量玻璃工具栏/菜单，网页不加重型模糊依赖；未引入 Flutter、Media3 或整个 Core。
- `DocumentSnapshot` 是单个 volatile 不可变文档快照，和候选 epoch 联合隔离请求/验证；页面跳转或同文档路由变化重置媒体会话。
- 完整媒体 query 保留；可见 Cookie/Auth 等请求上下文只做内存哈希，不写原值。DOM 与请求观察保持不同上下文身份，避免冒称读取到完整登录态。
- WebView 请求观察返回原有网络路径，不充当代理；DOM 快照只读取有限媒体元素和同源 frame。动态辅助需要明确启用，前台每 2 秒运行，暂停或关闭时停止。
- HLS 主清单派生不同清晰度并按最终 URL 解析相对路径；分片/初始化段按上下文抑制，不把若干 ts/m4s 说成完整资源。
- HEAD 不可用、403 或 MIME 不可靠时，GET 仍从原始 URL 按预算验证。每项最多 6 次 HTTP 交换/3 次 GET 跳转，样本最多 32 KiB，并发最多 2。
- DNS 等待不超过剩余总预算与 2.5 秒中较小值；共享最多两个 daemon resolver，无排队。底层 OS 解析不能保证强制终止，但超时调用不会随后继续 HTTP。
- 保护资源、仅网页内可播、需要上下文、失效和不支持分别显示；无扩展名请求线索的失败也显示 diagnostics。
- 达到样本上限先取消 HTTP call 再关流，避免连接复用自动排空响应。32 KiB 指应用采样，不宣称网络栈零预读。
- 已识别媒体的 DownloadListener 事件走候选验证/Media 交接；一般非媒体文件仍可用户确认后交 Android DownloadManager。
- 权限回调绑定原站点请求；后台离开会取消。文件选择使用每次不同的请求码，过滤空/非 content URI，避免旧回执串线。
- 全屏回调绑定当前标签；旧页面完成回调不覆盖新 URL；损坏历史暂停写入并保留原值。
- 无回执/错误 ID/损坏回执保持未知，不自动重试。用户可先查看 Media，再明确清除 Browser 等待标记；不会取消 Media 任务。
- 重新验证期间阻止发送、外部播放和复制，验证结束后重新读取候选状态，避免用旧 VERIFIED 状态交接。
- SAF 脚本文件 I/O 移入共享单线程、零队列执行器；Activity 销毁后取消并作废回执。文档 Provider 若不响应中断可能占据唯一 worker，后续请求明确拒绝，不声称有硬超时。
- 标签标题在回调/恢复/保存时限制 300 字；超长 URL 拒绝恢复而不是截断查询参数。

## 首轮验证记录（源码 1c27f112）

统一执行命令：

```text
python apps/browser/tools/verify_jvm.py --toolchain /workspace/scratch/7ab6bd768999/jvm-toolchain --output /workspace/scratch/7ab6bd768999/browser-validation-final
```

同一源码快照结果：

| 实际检查 | 结果 | 证明范围 |
|---|---|---|
| Kotlin 2.3.0 / JDK 17 生产纯 Kotlin 编译 | PASS | 浏览策略、规则、媒体分类/验证、V1 codec；不编译 Android UI |
| JUnit | **84/84 PASS** | 媒体/DNS/真实 HTTP 37，契约 13，独立策略 7，复用广告/用户脚本 27 |
| HTTP fixture 服务测试 | **11/11 PASS** | 真正请求本地服务和合成媒体语料 |
| 生产 MediaProbeVerifier 对 fixture | **16/16 PASS** | MP4/无扩展/HLS/DASH/重定向/403/410/上下文/采样限制等 |
| Kotlin PSI 语法解析 | **40 文件，0 语法错误** | 包含 `.kt` / `.kts`；不解析 Android 符号，不是类型检查 |
| XML 解析 | **4 文件 PASS** | Manifest / 样式 / 图标语法 |

记录 `apps/browser/validation/20261109-jvm-http.json` 含实际命令、输出、耗时及输入 SHA-256；`20261109-toolchain.json` 记录实际工具 JAR 校验；`20261109-scope.json` 标注设备和 APK 未验证项目。编译有两条非阻断警告：既有脚本匹配的冗余 Elvis 运算符、仅语法工具使用编译器 K1 API；均未隐藏。

本次阻塞 DNS 测试约 **5,171 ms** 返回，之后放行模拟 OS resolver，晚发 HTTP 请求数为 **0**。慢速 4 MiB 响应测试中应用采样 **32,768 B**，服务端在取消前发送 **36,864 B**；这证明本次受控样本的取消行为，不是所有设备上的网络预读保证。

HTTP `/headers.mp4` 与 `/cookie.mp4` 默认缺少所需上下文，因此结果是 **NEEDS_CONTEXT**，没有把拒绝凭据导出写成兼容成功。动态 DOM/iframe/MSE 测试页已建立，实际 WebView 执行、权限、文件选择、全屏及 UI 并发路径尚未设备验收。

这些检查都不等于 Android APK 构建或设备通过。没有运行 Android Gradle/lint/R8，没有生成、安装 Browser 或 TEST RECEIVER APK，没有真实 Media 联调。

## 继续优化代码：第二轮

本轮接续已发布提交 `1c27f112aa8cc75596c290f2228bf8c566a9f11d`，没有另建重复实现。重新核对 `origin/main` 仍为上述 BASE；只读核对了 Media 分支提交 `28951cba6460e4336f92ef575e6caaf732618069`，没有写入它的源码、公共契约或工作树。

| 实际改动 | 解决的问题 |
|---|---|
| 工具栏、菜单按钮、图标和布局复用 | 避免每次进度/候选回调都重新创建整套菜单；候选数字直接读取计数，不排序整个列表 |
| DOM 检查按文档合并 | 同一文档只保留一次待回执检查；连续点击合并展示意图；跳转、后台和关闭标签后拒绝旧回执 |
| 触摸命中检查提前过滤 | 与已启用浏览手势无关的位置不调用 JavaScript；只在触摸开始时计算 footer 边界 |
| WebView renderer 退出恢复 | 销毁失效实例、清理其页面状态、恢复可见工具栏；由用户刷新重新创建，避免自动重载循环；旧实例回调不能改写新实例状态 |
| 历史/书签共享有界缓存 | 相同 JSON 不反复解码，损坏内容保留；读取和写入采用相同大小预算；书签超限明确失败，历史可裁剪最旧项 |
| 广告规则快照与站点缓存 | 每个请求只解析一次 URL；合并跨订阅 cosmetic exception；最多缓存 16 个 host 的选择器结果 |
| 订阅内容相同则复用 | 未变化的下载不重新解析/重写规则文件，也不推进有效规则 generation，减少返回浏览页时无意义重载 |
| 媒体发现与验证调度 | 重复证据复用候选；有限队列先检查未尝试项，失败项在后续用户操作中轮换，避免前几个候选长期占满预算 |
| 媒体类型与上下文身份 | MP4/ID3 二进制签名优先于正文字符串；敏感头在内存中完整摘要，避免前 16 KiB 相同而尾部不同的账号上下文被合并 |
| Media 回执语义对齐 | 未知结果、进行中和幂等冲突保留原请求编号；暂停/失败复用明确反馈；空白可选字段省略，不发送给严格 codec |

统一验证的实际命令：

```text
python apps/browser/tools/verify_jvm.py --toolchain /workspace/scratch/7ab6bd768999/jvm-toolchain --output /workspace/scratch/7ab6bd768999/browser-optimization-validation
python apps/browser/contract-fixtures/check_media_codec_interop.py --media-ref 28951cba6460e4336f92ef575e6caaf732618069 --jvm-jars /workspace/scratch/7ab6bd768999/jvm-toolchain --output-dir /workspace/scratch/7ab6bd768999/browser-optimization-interop
```

| 检查 | 本轮结果 | 范围 |
|---|---|---|
| Kotlin 2.3.0 / JDK 17 生产纯 Kotlin 编译 | PASS | 不编译 Android UI 或生成 APK |
| JUnit | **115/115 PASS** | 媒体 43、发送契约 17、独立策略 12、既有规则/脚本 27、规则快照 7、记录缓存 9 |
| 本地 HTTP 服务测试 | **11/11 PASS** | 实际 HTTP 请求与测试语料 |
| 生产验证器对 HTTP fixture | **16/16 PASS** | 资源类型、上下文、重定向、失效和有限读取 |
| Browser / Media 生产 codec 互操作 | **11/11 PASS** | 从固定 Media 提交只读提取实际 codec；验证请求解析、回执和幂等状态，不是 Android IPC |
| Kotlin / Gradle Kotlin 语法检查 | **44 文件、0 语法错误** | PSI 语法解析，不是 Android 符号或类型检查 |
| XML 解析 | **4 文件 PASS** | Manifest / 样式 / 图标 |

新增 31 项 Browser JUnit 回归，加上独立的 11 项两端 codec 测试。两份可复核记录为 `apps/browser/validation/20261109-optimization-jvm-http.json` 和 `apps/browser/validation/20261109-optimization-interop.json`，含命令、真实输出和源码 SHA-256。统一验证期间输入快照没有变化，保存记录时再次核对哈希。

本轮阻塞 DNS 检查在 **5,266 ms** 返回，放行模拟 resolver 后晚发 HTTP 为 **0**；慢速流应用采样 **32,768 B**，服务端发送 **36,864 B**。这些是受控 JVM/HTTP 测试结果。没有把缓存和 UI 复用的代码优化换算为未经设备测量的启动、内存或帧率提升。

Android UI 类型检查、renderer 退出后的设备恢复、实际文件选择/权限/全屏、Windows APK 构建、独立安装、关闭 Browser 后 Media 持续运行及设备性能，仍为**未验证**。继续沿用下列 Windows 构建与设备验收入口。

## Windows 构建、安装与性能

```powershell
powershell -NoProfile -File .\apps\browser\tools\build_browser.ps1 -Gradle gradle.bat -IncludeDebug
```

默认优先 benchmark：R8/资源裁剪、非 debuggable、本机 debug 测试证书；Debug 为额外诊断包。脚本检查实际应用身份、版本、APK 大小、SHA-256、v2 签名、证书 SHA-256、ARM64 原生库目录。当前这些 APK 字段全部为“未生成/未验证”，不填入推测数字。

性能脚本 `apps/browser/tools/measure_browser.ps1` 默认重复 5 次，保存 `am start -W`、PSS、gfxinfo 与 UI 层级。benchmark 必须从 UI 切换检测状态；Debug 可用受限诊断 extra。脚本只 force-stop Browser，不清除应用数据。启动 Activity 耗时不是网页首绘，PSS 不保证包括独立 renderer，静态 gfxinfo 不等于已完成滚动帧率验收。

冷启动、内存、APK 体积、嗅探开关性能差异：**均未验证**，原因是当前没有 Windows 构建执行器和已连接 Android 设备。

## 给 Media Agent 的一致约定

首次提取时 main 没有可用独立端点，因此采用用户默认 V1。本轮继续优化时，已只读核对 Media 提交 `28951cba6460e4336f92ef575e6caaf732618069` 的 `docs/contracts/media-handoff-v1.md`、生产 codec 和接收 Activity，下列命名及 `requestContext` 结构一致：

| 字段 | 值 |
|---|---|
| Action | `dev.omniflow.media.action.HANDOFF` |
| 目标包 | `dev.omniflow.media` |
| Extra | `dev.omniflow.media.extra.REQUEST` |
| JSON 必填 | `version: 1`, `requestId`, `operation` |
| operation | `play`, `download`, `play_and_save`, `open_library` |
| uri | 前三种必填，完整 query 原样保留 |
| 可选 | `title`, `mimeType`, `pageUrl`, `requestContext` |
| 回执 | `requestId`, `status: accepted/reused/rejected`, `taskId`, `reason` |

具体生产 codec、JSON 样例、坏回执与不兼容版本行为见 `apps/browser/contract-fixtures/`。不修改公共契约规范文件，避免与 Media Agent 冲突。

**两端源码已核对的回执承载：** 接收 Activity 用同一 REQUEST extra 返回回执 JSON；接受/复用为 `RESULT_OK`，拒绝为 `RESULT_CANCELED`，然后结束。Media 额外镜像 RECEIPT extra，Browser 不依赖该镜像。播放/下载由 Media 自己的 Activity/Service 持有。这是生产源码与 codec 兼容性核查，不是实际 Android IPC 或双 APK 联调成功。

`rejected` 配合 `RESULT_UNKNOWN`、`REQUEST_IN_PROGRESS` 或 `IDEMPOTENCY_CONFLICT` 时，Browser 按未知状态保留原播放/下载请求编号，不自动重发；不能将它们解释为绝对没有持久任务。`TASK_PAUSED`/`TASK_FAILED` 的复用回执明确说明未自动恢复任务。媒体库入口使用独立文案，不显示下载任务的等待说明。

请求样例：

```json
{
  "version": 1,
  "requestId": "browser-v1-fixture-001",
  "operation": "play_and_save",
  "uri": "https://media.example.org/video.mp4?quality=720&signature=fixture",
  "title": "Fixture video",
  "mimeType": "video/mp4",
  "pageUrl": "https://watch.example.org/",
  "requestContext": {
    "resourceOrigin": "https://media.example.org/",
    "headers": {
      "User-Agent": "Browser/1.0",
      "Referer": "https://watch.example.org/"
    }
  }
}
```

UA/Referer 只在 `resourceOrigin` 范围内使用；跨 scheme/host/port 清空。HLS 子项使用验证后实际保留的头。Media 接收端必须落实重定向/子资源隔离和最终解码/保护检查，不能让发送器代替接收端安全逻辑。

回执样例：

```json
{"requestId":"browser-v1-fixture-001","status":"accepted","taskId":"fixture-task-1","reason":null}
```

`accepted` 不是下载完成。需要登录凭据、短期链接失效、保护内容、空间不足等必须拒绝并返回固定 reason；不记录完整 URL、头值或任意异常消息。

联调步骤：

1. Windows 构建 Browser 与真实 Media，记录各自 SHA、版本、证书，安装到同一设备。
2. 只有 Browser 时验证独立浏览与“Media 未安装”的反馈。
3. 打开 MP4/HLS 测试页，先播放并发现资源，有限验证后选择“交给 Media 边下边播”。
4. 核对同一 requestId 的 accepted/reused/rejected 回执；Media 生成自己的 taskId。
5. 关闭/force-stop **Browser**，核对 Media 仍播放、继续保存、显示进度，下载完成与复用由 Media 自己证明。
6. 补测拒绝、版本不兼容、重复 ID、签名链接过期、跨域头隔离和重新打开媒体库。

`contract-fixtures/receiver` 是明确标注的 TEST RECEIVER，无播放/下载逻辑，占用 `dev.omniflow.media`，只能在隔离设备测试协议，不能自动覆盖真实 Media。其成功也不等于真实双 APK 联调成功；本轮连测试接收器的 Android 安装也尚未执行。

## 仍存在的支持边界

- `shouldInterceptRequest` 不是完整抓包，看不到所有响应、重定向及 blob；缺少完整导航标识。已拒绝明确与当前文档不符的 Referer，但 origin-only/缺失 Referer 的晚到请求归属仍属尽力关联，真机隔离尚未验收。
- 跨源 iframe DOM 不可读；有限同源扫描和 WebView 请求观察都不是全页面媒体恢复。
- DASH 仅识别并降级；本轮没有重建 DASH、LL-HLS、复杂多音轨或保护资源。
- HLS 含加密密钥声明采取保守保护处理，不拉取密钥。有限 MP4 样本只能检查读到的保护元数据；Media 仍需最终判断。
- 没有 Cookie/Authorization 导出或用户凭据授权界面；这些资源保留网页播放。完整路径 Referer、定制 Origin、客户端证书等依赖可能无法交接。
- 公网普通 HTTP(S) 浏览可用的源码路径已接好；验证器默认拒绝私网。Debug 的本机验证例外必须确认精确 origin，跨端口服务须另行单独验证。
- 有限验证不保证整段可解码、所有分片存在、短期签名长期有效或播放器支持。外部播放器会探测可处理入口并明确提示差异，不传 Browser 私有上下文。
- 没有用户提供的 Via 报错网址，因此没有声称修复该特定网站。
