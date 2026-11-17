# Browser 0.5.1：默认换源、iframe 嗅探与重复资源

用户批准按已完成的海阔视界静态对比继续实现，并本地编译优化 APK。本轮独立实现于 `apps/browser`，没有引入外部应用代码或更改 Media 协议。

## 交付身份

- Browser：`dev.omniflow.browser`，`0.5.1-dev` / `13`。
- 工作树：`D:/Documents/git/OmniFlow-browser-20261109`。
- 分支：`codex/browser-sniff-routing-20261117`；构建源码提交 `18441db6`。
- 配套 Media：既有 `0.5.1-dev` / `11`，本轮未修改、未重新编译。统一播放器及缓存机制见 `MEDIA_UNIFIED_PLAYER_20261117.md`（Media 工作树）。
- 主工作树及 main 未改动；没有推送、创建 PR、合并或触发 GitHub Actions。

## 最终行为

| 场景 | 实现 |
| --- | --- |
| 点击播放 | 当前资源优先，默认最多 5 项；同一已确认文档、兼容类型，优先同播放器。Media 只在首次成功播放前失败切换，播放成功或用户暂停后不换项。 |
| 候选边界 | 不跨已知 iframe/播放器，不加入独立音轨、已知清单子项、分片、过期备用或不可播放项。保留主清单以免丢失外置音轨。没有 Referer 的请求保留单独播放，不猜测框架用于自动队列。 |
| 长地址或上下文 | 按顺序验证候选及合计 24 KiB wire 预算；备用超限跳过并提示。首项不合法明确失败，不擅自替换用户选择。 |
| iframe 请求 | 单次有界 JS 结果分别包含 frame 与 media。先登记当前页面父子关系，再重放早到请求；媒体行本身不能创建来源信任。 |
| 请求缓冲 | 最多 120 条、15 秒、导航代次隔离；不保留观察到的 Cookie/Authorization。已登记来源的非 GET 仅用于禁止错误 GET 补探，不创建资源或发请求。 |
| 播放上下文 | 来源文档必须仍在当前帧快照中。V2 使用其 origin，保留对应 Referer/Origin/UA；Cookie 仍在点击时从精确 HTTPS 资源读取，只发给同签名 Media。 |
| 重复列表 | 同一完整 URL 合并展示并显示来源数量；原 ID、状态、请求上下文和缓存身份独立。只补充同来源、无冲突的名称和清晰度，重新校验实际发送的候选。 |
| 缓存与保存 | 播放即在 Media 准备完整缓存，暂停或返回网页不取消缓存；点击保存登记单资源自动导出，完整缓存后生成视频文件，沿用流量、格式和存储策略。 |

`BrowserMediaFrameSources` 管理帧来源和有界待处理请求；`BrowserMediaDocumentSnapshot` 合并一次 WebView 回调；`BrowserMediaRouting` 只决定展示与候选顺序，不把展示信息当成播放/保存核验成功。

## 已知边界

- 同页、同类别网络候选并不能证明属于同一个视频；已知多个播放器时采取更保守的候选筛选，仍保留手动选择备用入口。
- 不凭相似标题、文件名或签名参数相近就合并不同 URL；blob 与 HTTP 资源不建立视频等价关系。
- 跨源 iframe 只读取顶层或可访问父文档可见的 src；无法读取其内部 DOM。跨源深层嵌套、父页面不知道的跨源跳转，以及仅 origin 的 Referer 对应多个文档时，仍可能无法可靠归属。
- frame 扫描最多 32 行 / 16 KiB / 深度 3；原媒体扫描仍保持自身的 40 行 / 64 KiB / 元素与性能记录预算，不增加无界轮询。
- 本轮没有执行手机安装或真实站点视频解码验收，Robolectric 与 Node 结果不代表任意网站必然可播可存。

## 验证与产物

真实生产 JavaScript 的 Node 测试 28/28 通过，覆盖组合脚本、跨源帧、srcdoc、来源/播放器、跨 frame 同 URL 和预算边界。

首轮定向 JVM/Robolectric 执行 120 项，1 项失败为新测试在导航重置后错误使用普通请求助手创建无扩展名资源；已改为真实的潜在线索→探测确认流程，生产实现未为此改变。随后新增超限备用/首项的交接回归，并使用最终完整构建重新验收。

最终双变体本地构建通过（Gradle 8.13 / Windows / Offline / 单 worker），结果保存在 `D:/Android/Builds/OmniFlow-browser-sniff-routing-20261117/build-result.json`，同目录归档命令日志、两套 JUnit XML、Lint XML、APK 身份与签名记录。

| 验证 | Benchmark 优化版 | Debug |
| --- | --- | --- |
| JVM / Robolectric | 424 项，0 失败 / 错误 / 跳过 | 424 项，0 失败 / 错误 / 跳过 |
| Android Lint | 0 错误，0 警告 | 0 错误，0 警告 |
| APK 字节 | 453,762 | 2,494,525 |
| APK SHA-256 | `3ec0ae38777f1170a523b34abe98f9656af330dcb37dcdfdc735febd83287d3d` | `582c1457cb4e4959f71c3efb935ea629807392d06a233c8c94b48da4228d0fcb` |

新增的 48 项 JVM / Activity 回归均通过，覆盖来源代次、早到请求、POST 负向证据、不同 frame / player 隔离、精确 URL 展示归组、默认队列、iframe 请求上下文、保存单源、迟到回调，以及超限备用与首项失败行为。全套原有回归同样通过。编译仍有现有 Android API 废弃提示及 R8 实验配置提示，不将 Lint 清零称作所有编译提示清零。

- 优化 APK：`D:/Android/Builds/OmniFlow-browser-sniff-routing-20261117/OmniFlow-Browser-0.5.1-dev-13-benchmark.apk`。
- Debug APK：同目录 `OmniFlow-Browser-0.5.1-dev-13-debug.apk`。
- 两者沿用既有本地测试证书，v2 验签通过，证书 SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`，与配套 Media 一致。
- 构建源码完整 SHA：`18441db6094c23217b20e153082e83dd08fb4236`。所有 Browser 构建输入前后指纹一致：`1bfb758cbe3e31d8cf66b90cb1780391dcafec297a7f270488f710ec5964f88c`。
- 源码之外的交付报告单独提交，不改变上述 APK 构建输入。

实际 Browser 编码器→现有 Media 解码器互操作已单独核验：iframe 来源双候选顺序与精确 Referer 保留、保存单源；错误 top/frame origin 被拒绝。现有 Media 优化 APK 的 SHA-256 再次核对一致：`a4befda9a7add30c7d5784073d922c822075f43e955a450eb4cd054760f3e1d9`。这不是本轮 Media 重编译或手机复测。
