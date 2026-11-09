# OmniFlow Media 继续优化 — 2026-11-09

## 基线与范围

本轮响应“先继续优化代码”，接续已有独立 Media 工程，优先修复持久保存、缓存复用、任务控制和接收端的实际问题。

- 分支：`feature/media-standalone-v1-20261109`。
- 原始及本轮重新核验的 `origin/main` / `BASE_SHA`：`a6ebc5a012287c7c788e068266f333b42af01d81`。
- 本轮起点：`28951cba6460e4336f92ef575e6caaf732618069`，工作树开始时干净。
- 安装身份继续为 `dev.omniflow.media`，应用名 OmniFlow Media。
- 继续使用独立 worktree；未修改 Browser 业务、Search、根构建配置或 workflow。
- 原始 M0–M3 范围与未执行项见 [独立应用交接](MEDIA_STANDALONE_V1_20261109.md)。本轮仍是源码与真实 JVM/HTTP 证据交付，没有 Windows APK 或设备结果。

## 本轮修复

### 下载控制与存储

网络准备、大文件 SAF 导出与短索引操作此前共用串行队列。慢速来源会阻塞后续索引确认和存储检查，甚至让已经提交的请求误走持久化等待超时。现在分别调度准备、导出和短控制操作，仍由唯一的 DownloadManager、DownloadIndex 和 SimpleCache 持有真实状态。验证同一资源的互斥改为固定数量的条带锁，避免一个慢来源串行阻塞所有其他资源。

准备失败且确认尚未创建下载记录时，释放持久保护标记并删除保存的请求上下文；已提交但结果未知时保守保留，不删除可能仍由服务执行的任务。提交和自适应准备的完成路径取消定时回调，合并重复索引查询，避免已经结束的操作继续占用回调队列。

存储守卫的磁盘统计与 Wi-Fi 设置写入移到工作线程。守卫完成时重新查看当前任务；用户刚刚暂停但 Media3 异步状态尚未更新时，迟到的存储／网络停止请求不能覆盖用户暂停。用户暂停仍持久保存在 DownloadIndex；新增的进程内意图保护不是第二套下载状态机。

新增、继续、重试的资源级命令改为同一 main Looper 直接操作现有 DownloadManager，先通过 `DownloadService.startForeground` 的 `ACTION_INIT` 请求服务生命周期，再执行资源变更；不把资源 ADD 或清除暂停的命令放进一个可能晚到的 Service Intent。这样较早的继续／重试不能在较新的用户暂停之后才执行。只有生命周期启动阶段出错才使用 `BACKGROUND_START_RESTRICTED`；Manager 提交阶段的不确定结果保留保护并等待原请求对账。

引用锁只维护播放计数、准备标记和删除标记；SQLite 查询、偏好提交、分片删除与 Service 调用移到锁外。临时清理按资源认领删除权，保存请求在写持久保护之前先登记准备引用；已经开始删除的资源拒绝新的读取／保存。下载移除后的分片收尾使用独立维护队列，最后一个引用关闭后才继续，磁盘失败时保留删除标记。热路径取得现有 manager/cache 不再等待请求上下文的 fsync。

实际并发回归刻意在 SimpleCache 删除回调中阻塞，确认其他资源仍可取得会话引用、短控制／索引操作继续执行，持有引用和准备中的资源保留，同资源新增保存被拒绝，释放引用／失败准备后可清理。这个断言针对应用自己的引用锁和控制队列，不声称 Media3 内部每次缓存 I/O 都不会等待其自身锁。

### MP4 首段与实际流量

已确认 Range 支持的资源，在偏移 0 将首个可写 hole 从 256 KiB 缩为 4 KiB，后续仍最大 256 KiB。未知或明确不支持 Range 的路径保持原有顺序降级。没有另建缓存，没有后台预读或在关闭时强行读完响应。

原因是尾部 `moov` 的 MP4 提取器读取文件头后会立即 seek。服务器可能已发出整段响应，缓存却只能提交提取器实际读取的部分。小首段限制这次探测的多余网络字节；顺序读取的资源则多一次小范围请求。

| 同一受控夹具 | 优化前 | 优化后 |
|---|---:|---:|
| head.mp4 实体 | 3,056,397 B | 3,056,397 B |
| head.mp4 服务端正文 | 3,056,397 B | 3,056,397 B |
| head.mp4 请求数，含 HEAD | 13 | 14 |
| tail.mp4 服务端正文 | 3,318,493 B | 3,060,445 B |
| tail.mp4 服务端重叠正文 | 262,096 B | 4,048 B |
| tail.mp4 请求数，含 HEAD | 15 | 15 |

两个 MP4 均经真实 Media3 Mp4Extractor 解析出 2 条轨道、1,702 个 sample；完整缓存后，从中点 cache-only 继续解析 852 个 sample，客户端和服务端新增网络字节均为 0。报告明确分别保存客户端消费量、服务端发送量、重叠量和完整 Range 列表。这个测量不证明设备解码、首帧、电量或整体下载速度提升。

2 MiB 并发夹具仍由真实 CacheWriter 和播放器数据读取共享缓存：服务端发送量等于 2,097,152 B 实体大小，未下载位置读取在顺序下载结束前完成，重复填充和完整 cache-only 读取均新增 0 B。首段缩小后由 9 个 Range 变为 10 个；此处计量没有隐藏额外请求。

### 页面、播放准备与本地文件

下载进度投影和下载列表按可见代次处理异步初始化，快速隐藏／显示不会重复启动轮询。切到本地文件停止旧网络任务投影；隐藏页面不继续重绘，速度样本随生命周期和任务删除回收。

播放准备使用可取消任务、代次和明确的缓存引用所有权。新选源、停止或关闭会取消旧任务；本地读取传入 CancellationSignal。播放引用不在主线程查询 DownloadIndex。取消、结果过期、失败和关闭都会释放已取得的引用。某些外部 provider 不立即响应取消，测试会等待它返回并确认旧结果不能继续接线，不宣称所有来源都能瞬时中止。

准备阶段保留真实的播放意图，使系统／MediaController 的暂停能被观察；不会在准备完成后重新播放用户已暂停的内容。准备失败仍停止播放。此项构造真实 ExoPlayer 验证准备阶段，不包含视频渲染。

再次从 SAF 打开同一个文件只更新标题和权限信息，不先把历史位置写成零。显示名称和 MIME 查询是可选信息，provider 不支持这些查询时不再否决已经可读的文件。实际 URI 读取仍要求有效权限，取消和不可读路径仍失败。

历史和播放列表直接使用 AtomicFile.openRead 恢复备份，再按原上限读取；修复主文件缺失但 `.bak` 有效时丢失记录的问题。后台完成的文件／保存请求延后到页面恢复可见时导航，待导航目标互斥；旧回调不能覆盖当前媒体库页面。

### 外部请求与回执

接收界面重建保留原 requestId、操作和是否已经确认，不把尚在执行的请求误报为普通用户取消。确认后的结果未知使用 `RESULT_UNKNOWN`，只用相同 requestId 对账，不生成新的资源任务。未确认的请求仍可正常取消。

接收页退到后台后，非持久的播放／打开媒体库操作等待该页重新可见，真正启动前不回 accepted；销毁会释放尚未执行的请求所有权。持久下载已经记录成功时可以正常返回回执，但不从后台拉起播放器。这与“accepted 只表示持久接受，不表示下载完成或已经出画面”的协议语义一致。

账本在持久写入出现不确定结果时使内存快照失效，下一次操作必须重读权威文件，避免较旧 pending 快照覆盖已经写入的 accepted 回执。设备时钟跳变不能淘汰仍有执行所有者的请求；损坏字段或未知存储 schema 保守失败。同步账本操作均离开主线程，包括释放请求所有权。

回执文件的提交后读回校验移到写入回滚范围之外。`finishWrite` 已经返回后，读回异常不会再调用 `failWrite`；否则旧 Android 实现可能删除已经提交且备份已清除的主文件。核对的是 [AOSP Android 8.0.0_r1 的 AtomicFile](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-8.0.0_r1/core/java/android/util/AtomicFile.java)，实读 blob `2f1abe9a4c8d8cb1c0cffe6690da2ab2acf56661`。本轮文件回归使用 SDK 35 Robolectric 的真实 AtomicFile 写入，并注入一次提交后读回失败，确认没有再调用回滚、主文件保留、重建账本可重放回执；不代表已经在 Android 8 设备运行。

协议 action、包名、字段、大小上限和回执格式不变。Browser 当前源码已经补充固定错误码映射，本轮互操作测试同步检查真实发送端的具体映射，并保留对未知／恶意原因字符串的安全降级检查。未修改 Browser 源码，也未将 codec 测试称为双 APK 联调。

## 验证与构建

最终冻结源码的实际命令、源码 SHA-256、JUnit 日志、服务端 Range／字节证据和修复前的失败记录归档于 [本轮证据](../../apps/media/evidence/20261109-optimization/README.md)。优化前的 [20261109 证据](../../apps/media/evidence/20261109/README.md) 保持原样。

最终真实 API 编译退出 0，40 个生产文件、含测试共 73 个源码文件的 hash 与冻结工作树逐项一致；**114 项 JVM/Robolectric 测试通过**，测试退出 0，JUnit 耗时 9.794 秒。另有实际 Browser/Media codec **13 项通过**、HTTP fixture Python **8 项通过**、独立源码／Manifest 边界检查通过。测试耗时不是设备性能指标。

其中最后三项时序回归实际运行 MediaDownloadService 的 `onCreate/onStartCommand`：继续／重试后的新用户暂停先落到 SQLite，再处理迟到 INIT，暂停仍保留；系统启动调用在记录 INIT 后报错，也不会在之后补出新增下载。ContextWrapper 只控制系统启动边界，Manager/Index/Service 使用生产实现；设备 FGS 准入和通知行为仍未验证。

真实 Android 36 / Media3 1.9.4 API 类型检查使用现有 JDK 17 和 Kotlin 2.3.0；Robolectric 使用 Android 15 native SQLite。真实 SAF 文件描述符桥接需要 JDK 参数 `--add-opens=java.base/java.io=ALL-UNNAMED`，已加入本地 JVM 验证脚本与 Media Gradle 单测配置，没有升级工具链。

Windows 本地构建命令仍为：

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:ANDROID_SDK_ROOT = 'C:\path\to\Android\Sdk'
$env:GRADLE_BIN = 'C:\path\to\gradle-8.13\bin\gradle.bat'
.\scripts\build_media_standalone.ps1 -Variant benchmark
```

诊断包单独使用 `-Variant debug`。本环境未执行这些命令，没有新增 APK 路径、大小、hash、签名或设备性能数据。现有格式、后台行为和导出边界保持 [应用 README](../../apps/media/README.md) 所述：HLS/DASH 首先保证 App 内离线读取，合并导出、DRM 离线许可证与直播录制未实现；强行停止后不承诺运行。

后续优先在 Windows 构建优化 ARM64 测试包，再做真实设备未下载位置 seek、系统后台恢复、完整断网播放、SAF 导出和 Browser 双 APK 交接。GitHub Actions 仍需用户本轮另行明确授权；本轮不调用或间接触发。

### 本轮核实的自动恢复边界

直接核对固定 Media3 1.9.4 的真实 `DownloadService` 字节码发现：`onCreate` 仅在 API 31 以下采用 `getScheduler()`；API 31 及以上该库不接入这里提供的 PlatformScheduler。已修正应用 README，不能把“覆盖了 getScheduler”当成所有 Android 版本都有持久 Job 唤醒。

当前 DownloadIndex／缓存重建和用户显式恢复已有真实 JVM 证据；服务已运行时的系统重建、进程仍在时网络条件恢复，与进程退出／重启后的自动唤起是不同能力。**API 31 及以上的额外持久 Job 唤醒尚未实现**，不能标成仅缺一项测试。本轮没有临时另造未验证的调度器或滥用 mediaPlayback；这个缺口保留到 Windows／设备后台执行阶段继续处理。
