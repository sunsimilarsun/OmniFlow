# 2026-11-09 Media 继续优化：实际验证

本轮接续 `28951cba6460e4336f92ef575e6caaf732618069`。原始及重新核验的 main 基线为 `a6ebc5a012287c7c788e068266f333b42af01d81`。本目录与修改后的源码在同一提交交付；逐文件 hash 见下表。

环境沿用 JDK 17、Kotlin 2.3.0、真实 Android 36 API、Media3 1.9.4，以及 Robolectric 4.14.1 / Android 15 native SQLite。没有手写 Android API stub 或替代下载状态机。**没有执行 Windows Android 构建、DEX/R8、APK 安装或设备测试。**

## 最终冻结结果

| 验证 | 实际结果 | 证据 |
|---|---|---|
| 完整生产源码与测试 API 编译 | 40 个生产文件；含测试共 73 个文件；退出 0；源码 hash 已与运行后的工作树逐项核对 | [jvm-source-check.json](jvm-source-check.json)、[jvm-compiler.log](jvm-compiler.log) |
| 完整 JVM / Robolectric 测试 | **114 项通过**，退出 0，9.794 秒为测试耗时 | [jvm-junit.log](jvm-junit.log) |
| 真实 Browser / Media codec | **13 项通过**；逐项校验 37 个固定错误码；双方生产快照 hash 已核对 | [browser-codecs.json](browser-codecs.json)、[browser-junit.log](browser-junit.log)、[browser-compiler.log](browser-compiler.log) |
| HTTP fixture Python 自测 | **8 项通过**；Range、416、忽略 Range、长度未知、中断、过期/缺失/重定向、版本变化与统计脱敏 | [validation-summary.json](validation-summary.json) |
| 源码／Manifest 边界 | PASS；35 个 canonical Media 文件，40 个生产文件；没有新增播放器、缓存实例、Core 或 Browser 依赖 | [validation-summary.json](validation-summary.json) |
| 本轮实际修改文件 | 源码、测试、构建配置和文档的完整清单及 SHA-256 | [source-changes.json](source-changes.json) |
| Actions 保护 | 工作流 blob 与远端一致，仅手动触发；当前分支无关联 PR；无 dispatch/rerun | [workflow-safety.json](workflow-safety.json) |

已保留编译 warning。JUnit 日志尾还包含 Robolectric 缺少 `media_metrics` 系统服务的诊断，来自 ExoPlayer analytics 的 HandlerThread；没有隐藏该输出，测试进程最终退出 0。播放器准备阶段的测试不据此宣称设备渲染或音频焦点验收完成。

## 网络计量

| 受控场景 | 优化前 | 本次最终运行 |
|---|---:|---:|
| 3,056,397 B head.mp4 服务端正文 | 3,056,397 B | 3,056,397 B |
| head.mp4 请求数，含 HEAD | 13 | 14 |
| 3,056,397 B tail.mp4 服务端正文 | 3,318,493 B | 3,060,445 B |
| tail.mp4 重叠正文 | 262,096 B | **4,048 B** |
| tail.mp4 请求数，含 HEAD | 15 | 15 |
| 2 MiB 并发下载／未下载位置读取的服务端正文 | 2,097,152 B | 2,097,152 B |
| 2 MiB 场景 Range 数 | 9 | 10 |
| 重复完整填充／cache-only 完整读取新增正文 | 0 B / 0 B | **0 B / 0 B** |

优化前数字来自保留的 [原始证据](../20261109/README.md)。本次首个 Range 为 `bytes=0-4095`，后续可写 hole 最大 256 KiB。小首段减少尾部 MP4 元数据探测的多余响应；代价是顺序读取多一次小请求。它不是设备首帧、下载速度或电量基准。

- [mp4-extractor.json](mp4-extractor.json)：两份真实 MP4 各解析 2 条轨道、1,702 个 sample；完成缓存后从中点 cache-only 各继续读取 852 个 sample，新增客户端／服务端网络均为 0。分别记录客户端消费、服务端正文、重叠与每条 Range。
- [cache-byte-plane.json](cache-byte-plane.json)：未下载偏移 1,572,864 的读取在顺序填充结束前完成；本次测试为 19 ms 对 567 ms，属于该夹具中的顺序证据，不是设备性能。另有锁关闭故障、200/206/416 和版本变化校验。
- [adaptive-byte-plane.json](adaptive-byte-plane.json)：真实 HlsDownloader 保存 30 个资源 / 1,217,073 B，DashDownloader 保存 27 个资源 / 3,057,735 B；使用显式冻结的 StreamKeys，所选清单、初始化分片及音视频全部由无 upstream 的 CacheDataSource 读出。没有验证设备 DownloadHelper 默认选择、DRM 或加密 HLS。
- [fixture-http-stats.json](fixture-http-stats.json)：MP4/HLS/DASH 夹具服务器本次共 86 次资源请求，正文 10,391,650 B；独立 2 MiB 并发服务器的计量另在 cache-byte-plane 中，不能重复相加为同一场景。

## 任务控制、维护与恢复

| 实际验证的边界 | 证据 |
|---|---|
| 慢速来源仍被阻塞时，初始化和存储检查回调可以完成；失败准备释放本轮新增保护/context；迟到条件检查保留用户暂停 | [download-control.json](download-control.json) |
| 继续／重试之后的新 USER_PAUSE 已写入真实 SQLite，再由真实 MediaDownloadService 处理迟到 INIT，仍为 STOPPED/USER_PAUSE；全局暂停可以显式解除 | [download-command-ordering.json](download-command-ordering.json) |
| 一次真实 HTTP 206 准备后，受控系统启动调用记录 INIT 再抛错：无任务、本轮保护/context 释放；真实 Service 后续处理 INIT 也不新增任务 | [download-start-rejection.json](download-start-rejection.json) |
| 播放引用和持久保护尚未写入的准备请求不被临时清理；真正缓存删除被阻塞时，无关引用仍可取得、同资源新保存被拒绝 | [cache-maintenance-claims.json](cache-maintenance-claims.json) |
| 真实 DownloadIndex 删除后，最后引用关闭才清理剩余分片；维护阻塞不拖住短控制和其他索引写入；完成前一直保留删除标记 | [cache-maintenance-removed.json](cache-maintenance-removed.json) |
| 真实 cache-only open 失败及读取后的受控 close 异常不遗留引用 | [cache-maintenance-leases.json](cache-maintenance-leases.json) |
| SharedPreferences commit 被屏障阻塞时，热 manager 和播放引用可返回 | [cache-maintenance-context.json](cache-maintenance-context.json) |
| 真实目录初始化失败且 manager 不可用时，旧保护/context 保留；恢复后临时清理仍跳过该资源 | [cache-maintenance-initialization.json](cache-maintenance-initialization.json) |
| 真实 manager/provider/index 重建后，用户暂停、URL query、请求数据和 StreamKeys 保留 | [download-index-recovery.json](download-index-recovery.json) |

Service 测试运行真实 `onCreate/onStartCommand` 与 Manager，但系统启动边界由 ContextWrapper 控制；不等于设备 FGS 准入、通知展示、系统回收、强停或重启。缓存屏障测试只证明应用引用锁和队列的关系，不声称 Media3 内部锁不会等待。

完整 114 项还包括实际 Activity 生命周期、可取消播放准备、SAF 可选元数据与读取失败、历史/播放列表 `.bak` 恢复、接收页重建、账本持久写入异常、时钟跳变与 schema 校验。详情见 [优化交接](../../../../docs/dev_handoffs/MEDIA_STANDALONE_OPTIMIZATION_20261109.md)。

## 自动唤醒仍有缺口

[media3-api-check.json](media3-api-check.json) 记录固定 jar 的 SHA-256 与实际字节码核对：Media3 1.9.4 的 DownloadService 只在 API 31 以下接入此处提供的 Scheduler。**API 31 及以上的额外持久 Job 唤醒尚未实现。** 已有持久记录和显式恢复不等于这些系统版本下的自动重启；此项不能只标成“未测”。

## 原失败证据与重跑说明

- [jvm-before-java-io-open.log](prior-attempts/jvm-before-java-io-open.log)：修复测试运行参数前，100 项中 1 项失败。真实 SAF 文件描述符桥接需要 JDK 17 的 `--add-opens=java.base/java.io=ALL-UNNAMED`；已加入 runner 与 Media Gradle 单测。
- [browser-before-reason-update.log](prior-attempts/browser-before-reason-update.log)：旧 9 项中 1 项失败，因为当前 Browser 已将 `CONTEXT_UNSUPPORTED` 映射为具体原因，旧测试仍期待 `unavailable`。新 13 项精确验证全部固定映射及未知／恶意文本的降级，没有放宽断言掩盖不兼容。

命令见 validation-summary.json。归档日志只移除尾部多余空白，Browser 快照路径规范为仓库相对路径；测试结果、诊断和源码 hash 保持原值。大媒体夹具仍由原生成脚本产生，没有复制进 Git。
