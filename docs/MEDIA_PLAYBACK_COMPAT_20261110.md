# Media HLS 选型与失败出口修复（2026-11-10）

独立 Media **0.4.2-dev / code 7** 已完成本地 Debug 与 R8 优化 Benchmark 构建。构建源提交 `2f7469a5f274e8c0f2ac52763e22a7000a41be77`，分支 `codex/media-player-crash-fix-20261110`；在 0.4.1 源码和文档基线 `6a49300d52b1a00606763fdc1095e95bcd760d12` 后继续修复。本报告单独提交，不改变构建输入。没有 push、PR、合 main 或 GitHub Actions。

## 确认的问题与修复

0.4.1 已修复主线程关闭 TLS 连接导致的 `NetworkOnMainThreadException`；该版用户确认不再闪退，但仍播放失败。随后 API 31 真机日志显示 `UnrecognizedInputFormatException` 和 `ProgressiveMediaPeriod / BundledExtractorsAdapter`，说明返回内容未被渐进式提取器识别；日志本身不能证明服务器返回的具体格式。

进一步核对 Browser 源码与实际 Media3 1.9.4 字节码，确认一个互通缺陷：Browser HLS 使用 `application/vnd.apple.mpegurl`，而 Media3 的 `setMimeType` 原样保留，`DefaultMediaSourceFactory` 通过 MIME 选源，只识别其精确 HLS 常量 `application/x-mpegURL`；有非空但未识别的 MIME 时不会再按 URL 后缀推断，因而错误选择 Progressive。

- 新增实际接入的 MIME 规范化：常见 HLS aliases 和大小写统一到 Media3 常量；DASH 同样规范化。泛用或未知 MIME 不再遮蔽 `.m3u8` / `.mpd` 的路径提示。V2 请求自身的严格字段校验保持不变。
- 未增加播放前网络核验、额外 HEAD/GET 或首响应预读。URI 和签名查询串原样保留，沿用 0.4.1 的异步清理和同源上下文边界。
- 失败说明放在视频上方，格式识别失败与设备解码失败分开。可直接复制当前完整链接；剪贴板标记敏感内容，不复制请求头。
- “其他播放器”使用 Android 标准 MIME 和实际外部应用查询，排除本 Media 与 Browser，保留音频 MIME；HLS/DASH 没有对应处理器时可尝试视频处理器，没有真正候选则显示提示。外部 Intent 仅传 URL 与 MIME，不转发 Cookie/Referer/Origin 等上下文。API 30+ 所需 queries 已声明。

无后缀且缺少有效 MIME 的未知响应仍可能失败；本轮不宣称实现了任意响应内容判别。没有因为一次试播成功就放宽持久下载或合并导出的核验条件。

## 实际验证

| 变体 | JUnit | Lint |
|---|---|---|
| debug | 222 通过，0 失败 / 0 错误 / 0 跳过 | 0 错误 / 91 警告 |
| benchmark | 222 通过，0 失败 / 0 错误 / 0 跳过 | 0 错误 / 91 警告 |

- 新回归直接用生产 `mediaItem` 和真实 `DefaultMediaSourceFactory`，检查 Browser HLS aliases 实际创建 `HlsMediaSource`，泛用 MIME 的 `.mpd` 创建 `DashMediaSource`，普通 MP4 保持 Progressive；不是用 fake engine 断言自己的分支。
- 包含默认 ExoPlayer + PlayerView Activity、主线程关闭的非主线程网络清理、取消与候选切换、失败后完整链接复制、外部应用过滤/降级和请求上下文不外传等回归。SDK 31 的 Robolectric 运行库本机未缓存且先前下载阻塞，外部查询自动测试使用已有 API 24/35 shadows，覆盖旧查询方法和 API 33+ flags 方法；不把它写成 API 31 自动设备测试。
- 两变体 5 项真实 HTTP 集成用例均通过，无跳过，包含 HLS/DASH 轨道选择、渐进 MP4、离线读取和 MP4 合并导出。Python 夹具测试每轮执行 8 项；构建脚本契约 5 项此前已通过，该脚本未改，其原始日志随本目录归档。
- 两 APK 元数据、同证书覆盖升级条件、签名校验通过；Benchmark 启用 R8 与资源裁剪。单元测试在未压缩类上运行，不能单独证明 R8/ART 运行行为。
- 最终优化 APK 的实际 DEX 已静态核验：`HlsMediaSource$Factory` 与 `DashMediaSource$Factory` 保留原类名及 public 构造器 `<init>(Lh0/g;)V`，同轮 mapping 确认 `h0/g` 是 `DataSource.Factory`。`dex-audit/reflective-factory-verification.json` 状态 VERIFIED、APK hash 与本报告相同；这是反射入口保留证明，不是设备解码结果。
- 配套 Browser 源 `27597d8d693bd9293a434c5cd0f77875ab7247ca` 与本 Media 的四个 APK 已核对包名、版本、大小、hash 和相同 v2 签名证书，三份 wire fixture 逐字节一致；`paired-delivery-verification.json` 状态 VERIFIED。静态配对不等同于最终双 APK 全流程真机验收。
- 构建前后 127 个输入逐文件相同，指纹 `19cff53f7bfb7887075c1ea2d140b170d722b10687f112f3027f67f67b52e6db`；40 个 canonical native 源与生成目录逐字节一致。包名 `dev.omniflow.media`，minSdk 24、targetSdk 36，测试签名证书 SHA-256 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。

0.4.2 最小 Debug 候选安装到 API 31 手机后，用户反馈“试播使用的是浏览器内的播放，成功了”；这是用户报告的本次试播成功，具体页面未经自动 UI 确认，不扩展为全面设备解码验收。用户随后反馈“边下边播提示未核验”，由配套 Browser 的保存时单项核验流程继续处理。本报告不把试播成功写成持久下载已完成。

同一阶段 USB 日志另有既有 V1 `MediaValidatedDataSource → CacheDataSource → MediaOfflineDownloads.LeaseDataSource → Aes128DataSource` 的 `CONTENT_CHANGED`。它属于缓存/保存版本一致性检查，未走 V2 `MediaTrialHttp`；已有代码会停止拼接旧缓存、保留停止原因并映射明确提示。本轮未改缓存或 AES 下载规则，不能仅凭该堆栈确定具体版本校验项，也不把它与最初的 Progressive 选型问题混同。

## 本地交付

目录：`D:/Android/Builds/OmniFlow-media-playback-compat-20261110/verified-final`。

- `OmniFlow-Media-0.4.2-dev-debug.apk`：9382933 字节，SHA-256 `76a51f1d3142f49bc3afbe84b1e7558f07443bf3da25703eea8ed7891c9f8432`。
- `OmniFlow-Media-0.4.2-dev-benchmark.apk`：2214340 字节，SHA-256 `4a118d87c51f3a9ecdcb9360b8edd8e82163d42bddc0f90ec0de2fec1bc95688`。

同目录保存 `build-info.json`、两变体 `apk-report.json`、JUnit、Lint XML/TXT/HTML、验签/badging、R8 mapping/configuration、构建日志和输入清单。0.4.0 与 0.4.1 的既有 APK/失败日志/报告原样保留。真实 OEM 后台/重启、SAF 导出、全部编码与格式、FPS 和生产签名未在本轮验收。

父目录保留了此前 `cca622cb` 的完整中间轮次：两变体各 222 项通过、Lint 0 错误 / 92 警告。最终仅将新外部出口的 `Uri.parse` 换为已有依赖提供的 `toUri`，消除本轮新增的 UseKtx 警告；没有新增依赖或用抑制规则隐藏警告。最终交付以本 `verified-final` 目录为准。
