# Browser / Media 播放闪退与链接复制修复（2026-11-10）

用户反馈 `0.4.0-dev` 点击“直接试播 · Media”进入播放页闪退、“边下边播”没有明显响应、无法复制嗅探到的链接。本轮修复版本为 Browser `0.4.1-dev / 8` 和 Media `0.4.1-dev / 6`，需配套更新。

## 真机故障证据与修复

USB 已连接到型号 `22122RK93C`、Android 12 / API 31 的手机。升级前从包管理器核对 Browser 为 `0.4.0-dev / 7`，Media 为 `0.4.0-dev / 5`；这次并非两款应用版本不匹配。

应用专属崩溃日志记录了四次 `android.os.NetworkOnMainThreadException`。使用原优化包 R8 mapping 还原后，调用链为 `MediaTrialPlayerOwner.failure` → `AndroidEngine.close` → `MediaTrialHttp.close` → OkHttp `ConnectionPool.evictAll` → Conscrypt TLS socket close。播放器错误回调运行在主线程，关闭 TLS 时可能发送 `close_notify`，触发 Android 的主线程网络限制。

Media 将取消请求、清理连接池和关闭网络执行器放到有界 IO 清理线程。关闭标记立即生效，阻止继续创建请求；每个 transport 的清理只执行一次，在创建前预留清理容量，避免排队满时回落到 UI 线程。没有放宽 StrictMode，也没有用吞掉异常代替连接清理。播放器自身仍按 Media3 要求在主线程释放。

故障原始日志及还原记录保存在本机 `D:/Android/Builds/OmniFlow-player-hotfix-device-20261110/`；仓库不提交手机日志、设备标识或网页凭据。

## Browser 行为变化

- 资源菜单统一为“复制播放链接”。HTTP(S) 地址无需先核验或满足下载条件即可复制，逐字保留签名、查询参数及重复参数，不附加 Cookie 或请求头；Android 12 及以前明确显示复制提示。复制仍核对前台当前标签和文档代次，过期选择不会复制；blob 是网页内部地址，不能冒充独立播放链接。
- “边下边播”或保存被核验中、下载能力、等待回执等条件阻断时，显示具体弹窗，不再只写入容易被网页状态覆盖的顶部文字。根据实际条件提供“仅试播”“核验下载能力”或“查看 Media 任务”。
- 下载与播放检查继续分开。需要登录上下文、标准加密等可试播资源不因此自动获得下载或合并能力；不会把“只播放”伪装成边下载边播放。
- Media 已创建或复用保存任务但无法打开播放页时，仍返回真实的 accepted/reused 和 taskId，额外报告 `playback_unavailable`。Browser 显示“任务已接收，页面未打开”和任务入口，不自动重复提交。原有暂停、失败任务的原因保持优先。

## 验证状态

Browser 最终构建已完成，`build-result.json=LOCAL_WINDOWS_BUILD_PASS`，独立复核 `delivery-verification.json=VERIFIED`：

- Debug 与 Benchmark 各 322 项测试通过，均 0 失败、0 错误、0 跳过；Lint 两变体均 0 错误、0 警告。
- 比上一版新增 17 项回归，覆盖实际菜单和剪贴板、签名/重复查询参数、核验中复制、过期标签与文档、V1 保存反馈、V2 仅试播，以及保存任务已接受但播放页失败时不重复提交。
- 构建前、构建后、交付复核的输入指纹均为 `936050c1645cc43ffde4779eb12d56fbf23e79529c7b35246ae99c388793ccf3`。R8 mapping、JUnit、Lint 和签名日志随本机交付证据保留。
- 开发过程中两次失败均来自新回归测试的断言：一次文案顺序不符，一次没有先消费 Robolectric 的另一套启动队列。修正后完整重跑通过，没有删除防重复提交断言。失败尝试目录不是交付版本。

Browser 交付目录为 `D:/Android/Builds/OmniFlow-browser-player-fix-20261110/verified-final/`：

| APK | 大小 | SHA-256 |
|---|---:|---|
| OmniFlow-Browser-0.4.1-dev-8-benchmark.apk | 439,098 B | `e4ebfed219b3c8f5b2e5e0e189bb5e672626ed47dbc46d0afbd54504901976f6` |
| OmniFlow-Browser-0.4.1-dev-8-debug.apk | 2,451,565 B | `437dba7ca590b960c04dc715175abc01cc4c72eb6ff5144bc32ca29b32bc6c38` |

两包 v2 验签通过，沿用证书 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。Benchmark 启用 R8 和资源收缩、不可调试；本地 Android debug 测试证书并非生产签名。

Media 的 Debug 与 Benchmark 各 198 项测试通过，均 0 失败、0 错误、0 跳过；Lint 各 0 错误、91 条既有警告。5 项真实 HTTP 夹具均执行通过，122 个输入文件前后指纹为 `ed00cb3814a3886e61d5ed4dba16c86ab2bc66d65fd19493d9c434a43c65d678`，40 个生成 native 源与规范源逐字节一致。曾有一次使用错误夹具端口而导致 5 项 HTTP 测试失败；改为独立端口后完整重跑，失败记录保留，没有计为成功。

Media 交付目录为 `D:/Android/Builds/OmniFlow-media-player-fix-20261110/`：

| APK | 大小 | SHA-256 |
|---|---:|---|
| OmniFlow-Media-0.4.1-dev-benchmark.apk | 2,212,552 B | `95773e1a7c1678b2654403d98d9205e0f378859a7207a217d8cec995470ed735` |
| OmniFlow-Media-0.4.1-dev-debug.apk | 8,908,320 B | `16b4f3098a0dff06ff411173aa13f5d9f2ce26097026030e9de441382e3d432d` |

配套交付复核重新检查 4 个 APK 的大小、SHA-256、版本、相同证书和 v2 签名，确认两个 Benchmark 均不可调试，3 个协议 fixture 逐字节一致。`paired-delivery-verification.json=VERIFIED` 只表示交付工件通过，不能表示实际网页播放成功。

Browser 功能源码提交 `b52c746ced478cf04ff34476790dabddb376633a`，测试断言修正后冻结提交 `19c5bd8b803adaa25b6abf753cbbbb93b9ed7cd7`，分支 `codex/browser-playback-copy-fix-20261110`。Media 源码冻结提交 `c5c77a781b78f1ef2aa2f08b7e571c2dab072ae3`，分支 `codex/media-player-crash-fix-20261110`。

已通过 `adb install -r` 安装 Browser 最终优化包和 Media 修复候选 Debug 包，命令均返回 `Success`，包管理器已分别核对为版本 8 和 6，保留应用数据。自动审批阻止了 ADB 打开测试页面与读取 UI 的组合操作，工具仅返回 `blocked by policy`，没有详细原因；该操作未执行，未绕过。之后仅检查 USB 日志，由用户手动复现，未将“暂未出现新日志”当作播放成功。未实际访问的合成页面服务已停止，仅本轮 `tcp:18772` USB 转发规则已移除。

用户随后明确反馈：**不再闪退；能复制链接、能看到保存提示；但内置播放仍失败，复制出的链接反而能播放。** Media 候选 Debug 与完整构建产出的最终 Debug 字节哈希一致；没有把这个反馈扩大为 Benchmark 播放通过。

新 USB 日志中三次 ExoPlayer 错误为 `UnrecognizedInputFormatException`，经过 `ProgressiveMediaPeriod`，说明播放器进入普通文件解析但无法识别响应。源码进一步发现 Browser 的 HLS 规范类型为 `application/vnd.apple.mpegurl`，而当前 Media3 选型需要相应的类型规范化；非空不识别 MIME 也会压过 URL 扩展名。这是一处确定存在的互通缺陷，但尚未取得该用户资源的响应，不能把所有站点失败归为同一原因。用户同时指出核验流程过于复杂，后续 `0.4.2` 将修正类型选择并简化播放入口；本 `0.4.1` 报告不冒充后续结果。

没有推送、创建 PR、合并 main 或触发 GitHub Actions。原主工作树与旧 APK 保留。
