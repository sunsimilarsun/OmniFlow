# 2026-11-09 Media 实测证据

源码提交：`0382c0c73c10dfe3cf53226720079652022691b9`。父基线：`a6ebc5a012287c7c788e068266f333b42af01d81`。

本目录归档实际执行结果。运行环境为 Linux/JDK 17、Kotlin 2.3.0、真实 Android 36 API、真实 Media3 1.9.4，以及 Robolectric 4.14.1 / Android 15 native SQLite shadows。**没有执行 Android Gradle/DEX/APK 构建，也没有 Android 设备或 Windows 主机结果。**

## 结果与文件

| 证据 | 实际结果 | 文件 |
|---|---|---|
| 冻结源码 API 类型检查 | 40 个生产 Kotlin 文件；包括测试共 63 个源码均记录 SHA-256；退出 0，有弃用等 warning | [jvm-source-check.json](jvm-source-check.json)、[jvm-compiler.log](jvm-compiler.log) |
| 全套 JVM 测试 | 82 tests，退出 0；包含下面四类真实 Media3 场景；6.334 秒是测试耗时 | [jvm-junit.log](jvm-junit.log) |
| 并发缓存／远端位置／再次缓存填充 | 实际 SimpleCache、CacheDataSource、CacheWriter、生产 HTTP 和有界锁实现；本地 HTTP 服务计数 | [cache-byte-plane.json](cache-byte-plane.json) |
| HLS/DASH 所选资源完整读取 | 实际 HlsDownloader/DashDownloader，禁网数据源读取所选清单及全部音视频/初始化分片 | [adaptive-byte-plane.json](adaptive-byte-plane.json) |
| MP4 头／尾 moov 与中点 seek | 实际 Mp4Extractor 和生产缓存/HTTP 数据源；不是视频解码器 | [mp4-extractor.json](mp4-extractor.json) |
| 真实下载索引重建 | 实际 manager.addDownload → SQLite 持久记录 → 释放重建 manager/provider；用户暂停与 StreamKeys 保留 | [download-index-recovery.json](download-index-recovery.json) |
| HLS/DASH/MP4 服务端完整计量 | 85 次请求，实际发送 10,649,698 B；每条 Range/状态/区间与重叠可核对 | [fixture-http-stats.json](fixture-http-stats.json) |
| 合成媒体来源与 hash | ffmpeg 合成 24 秒 H.264/AAC；90 个文件，15,520,668 B；大媒体本体不入仓库 | [fixtures.json](fixtures.json) |
| Browser/Media 生产 codec 互操作 | 9 tests，退出 0；Browser 源文件只读复制到临时目录，与 Media 共同编译 | [browser-codecs.json](browser-codecs.json)、[browser-junit.log](browser-junit.log)、[browser-compiler.log](browser-compiler.log) |
| 既有 MediaRequestContext 回归 | 同轮较早执行的 4 tests 通过，不另加进 82 项 | [legacy-context-regression.log](legacy-context-regression.log) |
| 命令、计数及未执行项 | HTTP fixture Python 自测 8 项通过；边界检查通过；具体命令均记录 | [validation-summary.json](validation-summary.json) |
| 源码变更清单 | 第一份源码提交的 68 个改动文件及内容 SHA-256 | [source-changes.json](source-changes.json) |
| Actions 保护核查 | main 与两个 manual-only workflow 的实际 blob SHA；无 Actions 调用 | [workflow-safety.json](workflow-safety.json) |

`jvm-source-check.json` 是实际运行时生成的源文件快照 hash，已逐项与冻结源码再核对。`source-changes.json` 还覆盖构建脚本、Manifest、协议和测试工具。Browser 证据将临时 checkout 绝对路径规范化为仓库相对路径；归档日志仅裁去文件末尾的多余空白行，未改变源码 hash、测试结果或诊断内容。

## 缓存复用不能只看客户端消费量

| 场景 | 实体字节 | 服务端实际正文 | 重叠正文 | 解释 |
|---|---:|---:|---:|---|
| 2 MiB 并发下载写入／未下载位置读取 | 2,097,152 | 2,097,152 | 0 | 9 个 Range，最大 262,144 B；seek 在下载完成前发生 |
| 上述资源再次完整填充 | 已在缓存 | 0 新增 | 0 | 没有再次请求整份资源 |
| 上述资源 cache-only 完整读取 | 已在缓存 | 0 新增 | 0 | upstream 工厂为空，不能偷偷联网 |
| head.mp4 首次提取 | 3,056,397 | 3,056,397 | 0 | 12 个 206，另有 1 个 HEAD 200 |
| tail.mp4 首次提取 | 3,056,397 | 3,318,493 | **262,096** | 首个 256 KiB Range 仅消费 48 B 就 seek，服务端已发出响应；这个开销没有被隐藏 |

`mp4-extractor.json` 的 `networkBytesRead` 是客户端真正消费的字节，**不是**服务器发送量；tail 的差异须使用 `fixture-http-stats.json` 一起阅读。第二阶段 cache-only seek 没有 HTTP 工厂，两个 MP4 均提取到剩余 852 个 sample，没有新增网络。

对于“忽略 Range 的 200”，记录的 `ignoredRangeBodyBytesRead=0` 指客户端校验后未读取正文。连接关闭前服务器可能已经写出数据，不能据此宣称网络流量为零。

## 自适应轨道证据

HLS 保存 low 视频和中文分离音轨共 30 个资源、1,217,073 B，包含相对路径清单和 init；没有请求 high 或英文轨道。DASH 保存视频/音频共 27 个资源、3,057,735 B。服务端可按 `/hls/` 与 `/dash/` 路径分别聚合，合计 57 次、4,274,808 B，无重复正文。

`adaptive-byte-plane.json` 中历史字段名 `cacheBytesAfterScenario` 的值由场景结束减去开始缓存量计算，表示**该种资源新增的缓存字节**，不是 HLS 与 DASH 的累计总和。原始报告保持未改。

场景使用显式 StreamKeys，不能证明设备上 DownloadHelper 的默认轨道选择或播放器切轨已正确。普通 AES-128、DRM、缺失分片时 UI/服务恢复均未在该场景执行。

## 持久恢复证据的范围

恢复测试通过真实 `DownloadManager.addDownload(request, USER_PAUSE)` 创建记录，并在真实回调时读取索引。先后关闭并重建数据库 provider、缓存、manager，核对完整 URL query、MIME、request data、两条 StreamKey、STOPPED 与 USER_PAUSE；全局 resume 后仍不发 HTTP。它没有手工 index.put，也没有模拟下载器替身。

这个过程发生在同一个 Robolectric JVM 测试内，**不是系统进程回收、DownloadService 重启、强行停止、设备重启或网络 JobScheduler 唤醒验证**。这些都留在 `notVerified` / `notRun` 中。

## 重跑

完整参数见 `validation-summary.json` 的 `actualCommands`。其中依赖目录是本轮已存在的本地真实 jar 目录；其他机器需按 [应用 README](../../README.md) 准备依赖或在 Windows 使用正式本地构建脚本。

本轮 HTTP 集成运行明确提供生成的 fixture 路径，没有跳过 HLS/DASH 与 MP4 场景。未提供 `mediaFixtureBaseUrl` 的 Gradle 单测会跳过这两类 HTTP 集成，不能宣称同等覆盖。

未测数值保持未知：Android 冷启动、首帧、PSS、真实下载并发吞吐、ARM64 APK 字节数与签名。日志中的提取耗时或 JVM 测试时间不替代这些指标。
