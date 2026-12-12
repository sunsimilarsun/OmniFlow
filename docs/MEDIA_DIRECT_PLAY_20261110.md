# Media 直接试播、上下文与候选切换（2026-11-10）

已完成独立 Media **0.4.0-dev / versionCode 5** 本地 Debug 与 R8 优化 Benchmark APK。配套安装本轮 Browser 与 Media APK，Browser 的新 V2 试播不能交给旧版 Media。

源码提交：`334d9498a124d3c30d672be2bfde8d6a552bb36d`。分支：`codex/media-direct-play-20261110`。基线：`5dfb84d53dc906a03b8ca4de093a66a75e2b603c`。工作树：`D:/Documents/git/OmniFlow-media-direct-play-20261110`。本报告在构建后单独提交；其文档提交不改变 APK 构建源码。没有 push、PR、合 main 或 GitHub Actions。

## 播放行为

- 采用独立前台试播 Activity、内存会话与 Media3 ExoPlayer，直接 prepare；不经过持久下载准备、Range 能力核验、播放历史或磁盘缓存。
- Browser 默认只传选中项；用户明确多选才提供有序队列，最多 5 项。每项独立上下文和连接池。首次准备/缓冲 12 秒内未成功或错误时尝试下一项，失败队列不循环。
- 显示名称及当前第几项。开始播放后的网络或解码错误不会换成其他视频。暂停、切后台、离开和销毁会取消初始计时、停止网络与释放播放器；“继续播放”仍使用同一候选与位置。
- 全部失败后可“返回网页”。错误区分准备/网络超时、HTTP 拒绝或过期、来源/网络/地址范围、格式/解码、无内容和 DRM 许可缺失。DRM 不配置许可时反馈不支持；不提取或导出密钥。
- 既有 V1 下载、边下边播、媒体库、离线缓存、已保存资源核验与 MP4 合并导出保留。本轮不改变这些操作的保护检测要求。

## 请求上下文与持久化边界

[V2 wire 协议](contracts/media-trial-playback-v2.md) 沿用 Handoff action/extra，只允许真实同签名 Browser 调用和 `operation=play`。严格 JSON 拒绝未知/重复字段、类型强转、控制字符、userinfo、fragment、非 HTTP(S) URI；最大 24 KiB。

只允许 UA、Origin、完整 Referer 和 Cookie。Cookie 限 HTTPS 资源，Referer/Origin 还要求 HTTPS 页面；scope 精确到 scheme/host/port。同域子资源可继承。跨域子资源清除上下文；重定向离开 origin 后即使跳回也不恢复。HTTPS 根清单不能降级 HTTP 子资源；跳转/子资源禁止 userinfo。生产连接检查公网 DNS 与字面 IP，下一跳 Location 在连接前校验。

Handoff 消费原始 extra 后只向不导出的 Activity 传内存随机 token。未打开会话两分钟失效；进程回收需返回网页重新打开。请求上下文不写入 Bundle、历史、下载 ledger、数据库、播放列表、缓存元数据或日志；平台媒体诊断关闭。关闭一个候选不会取消别的候选/会话的连接池。

## 实际验证

| 检查 | Debug | Benchmark |
|---|---|---|
| JUnit | 192 通过，0 失败/错误/跳过 | 192 通过，0 失败/错误/跳过 |
| Lint | 0 错误，91 警告 | 0 错误，91 警告 |
| 本轮 MediaTrial 文件 Lint | 0 项 | 0 项 |
| 组装与验签 | 通过 | R8/资源优化、组装与验签通过 |

新增 28 项测试覆盖严格 V2/凭据限制、真实 Handoff 的同签名校验与 token 交接、Activity 暂停/恢复/销毁、进程丢失提示、12 秒 watchdog、每候选上下文隔离、迟到回调、成功后不自动换视频，以及真实 Media3 错误/暂停回调。实际 OkHttp/Media3 DataSource HTTP 夹具检查同源、跨源、返回原域和子资源 header；还覆盖字面私网 IP、降级及 userinfo 拒绝。Cookie/完整 Referer 的 HTTPS header 逐跳行为调用真实 network interceptor 验证。

Browser 编码 fixture 与 Media 实际解码/重编码逐字节一致，accepted/unsupported receipt 经 Media serializer 与 Browser decoder 检验，两个工程三份 synthetic fixture SHA 一致。此证据不等同真机双 APK IPC。

原有五项真实 HTTP/Media3 夹具全部通过：HLS/DASH 已选资源离线可读、MP4 首尾元数据提取、HLS 保存轨道选择、DASH 保存轨道选择、已保存 HLS/DASH 完整 MP4 合并。Python fixture 自测 8 项与构建脚本 5 项通过。

剩余 Lint 警告来自既有 Media 代码/工程和依赖版本提示；没有全局屏蔽。此前 91 项与本次计数的变化包含依赖版本检查在离线/在线缓存中的差异，不能当作本轮修复数量。分类保存在 `lint-classification.json`，原始 HTML/XML/TXT 与 JUnit XML、验签和 badging 均归档。

## APK 与证据

交付目录：`D:/Android/Builds/OmniFlow-media-direct-play-20261110`。推荐安装 `OmniFlow-Media-0.4.0-dev-benchmark.apk`，Debug 作为诊断包保留。包名 `dev.omniflow.media`，minSdk 24、targetSdk 36；两包均使用本地测试证书，非生产发布签名。

| 变体 | 字节数 | SHA-256 |
|---|---|---|
| benchmark | 2,211,668 B | `bbb487a5a2d4af1e7ae29a3ea8c4d5a3d4e0b75512184b5b949ca6c451cfd80d` |
| debug | 8,905,300 B | `119e7c7252fb8e3b37c83a67e13a627ff682bcd78bd0d41765b3809b970c18aa` |

签名证书 SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。输入冻结包含 119 个文件，指纹 `54be72773533d4f355386250db3226dffc4e10c7b7230708913b5bb9d4468f1c`；构建前后输入完全相同，40 个 canonical native 源文件与 staged 生成文件逐字节一致。源码、APK、R8 mapping、测试与网络夹具证据以 `build-info.json` 和两个 variant 的 `apk-report.json` 为入口。

仍未验证真实手机安装/解码/FPS、实际 Browser+Media 双 APK IPC、51cg1.com 或任意特定网站播放、生产签名、厂商后台行为与 SAF。新 V2 为前台试播，切后台暂停，不承诺画中画或后台播放。blob/MSE 只有网页上下文、短期鉴权过期、DRM 无许可或设备格式不支持时仍可能需要回网页；本轮不承诺所有网站都可外部播放或下载。
