# OmniFlow Media 独立 Android 应用

安装身份：`dev.omniflow.media`。应用名：**OmniFlow Media**。本工程独立构建，启动、播放、保存、媒体库和数据库均由 Media 自己持有。

当前源码 **0.5.3-dev / code 13** 接收 Browser 的本页可播放资源快照，在完整播放器中手动切换视频或音频；每组保留独立请求上下文，首播失败自动换源仅限当前组。兼容 V2 单组交接，V3 目录支持最多 40 组 / 192 KiB，网页后来发现的资源需返回网页重新打开。保存只作用于当前选中资源，切换不取消先前已开始的完整缓存或保存任务。

无内容校验标识的完整缓存采用从头建立新缓存代次的兼容路径，保留旧片段的复用校验，避免将不确定旧响应拼入新文件。正在播放的数据源固定使用其原代次；旧代次仅在资源引用释放后清理，继续受存储预算约束。具体构建和设备验证以本轮交付报告为准。

保留 **0.5.2** 修复域名解析为 `198.18.0.0/15` 虚拟地址时被错误阻止连接的问题。显式播放与配套缓存/保存共用兼容规则；只允许域名 DNS 答案使用该段，直接输入该段 IP、其他非公网目的地及不安全重定向仍受原限制。播放错误区分 DNS 超时、失败、地址受限等原因，不再一概显示断网；诊断不记录完整地址、查询或请求凭据。Browser 的后台有限探测规则不变。

保留 **0.5.1** 将 Browser 与 Media 接入同一个完整 `MediaPlayerActivity`、系统媒体会话和 ExoPlayer 的行为。浏览器入口保留「返回网页」，共用进度、倍速、轨道、全屏与画中画。V2 完整请求上下文通过进程内会话与随机 token 交接，只有首次播放前失败才自动尝试后续候选。页面重建不重复准备资源；进程丢失网页会话后提示返回网页，缓存和保存任务保留。

播放立即准备首画面，按响应校验的共享缓存数据源在 loader 线程工作；浏览器资源实际开始播放后独立准备完整后台缓存，不要求用户先点核验。暂停播放或返回网页不取消已登记的缓存任务。播放器直接点击「保存」登记自动导出，原下载管理保留在「更多」中。缓存政策、空间或格式不兼容时保留直接在线播放，并显示完整缓存不可用的原因。

保存操作立即登记持久导出意图；缓存完成后自动核验并导出。API 29+ 默认写入 `Downloads/OmniFlow`，API 24–28 首次选择可持久授权目录。状态明确区分等待缓存、正在保存、已保存和失败；后台执行受系统前台服务条件限制，恢复不会把未完成文件当成功。自动缓存默认保留 7 天，可选 1/3/7/30 天或不自动清理；只清理本功能实际创建且已完成的过期缓存，避开播放/导出引用与待保存保护，保留旧手动任务及已导出的文件。新 `PLAY_CACHE_EXPORT=1` 接收能力保护 Browser 保存操作与旧版 Media 的兼容。

此前 **0.4.4-dev / code 9** 支持完整 identity AES-128 单级点播的 2 MiB / 20,000 片 / 256 个实际 key 上限，实际 300 片夹具的完整下载、缓存补齐、离线合并与独立解码证据保存在 [长 HLS 报告](../../docs/MEDIA_LONG_HLS_SAVE_20261110.md)；这些历史结果不代替 0.5.0 本轮构建与设备验收。

此前 **0.4.2-dev / code 7** 修复 Browser HLS MIME 别名被 Media3 当作渐进式资源的问题；HLS/DASH MIME 先规范化，泛用 MIME 不再覆盖 `.m3u8` / `.mpd` 路径提示。没有增加播放前网络核验或预读请求。格式错误显示在视频上方，并提供复制完整链接和选择其他播放器的入口；外部播放器只收到链接，不传会话凭据。没有后缀也没有有效格式提示的资源仍依赖播放器自身识别，不声称已实现任意响应的内容自动判别。

此前 **0.4.1-dev / code 6** 修复 V2 试播失败清理 TLS 连接时在主线程关闭 socket 引发的闪退。取消请求、关闭连接池和回收该会话的网络线程移到有界 IO 清理器；关闭立即禁止新请求，重复关闭不会重复执行。真实默认 ExoPlayer 与 PlayerView 的启动回归也纳入检查。持久保存成功但后续播放器启动失败时保留任务接收状态，并显示明确反馈，不提示重复下载。API 31 用户复测确认不再闪退，但该版仍有播放格式失败，见 [闪退修复记录](../../docs/MEDIA_PLAYER_CRASH_FIX_20261110.md)。

此前 **0.4.0-dev / code 5** 增加 Browser [V2 临时试播](../../docs/contracts/media-trial-playback-v2.md)：直接播放、每候选独立请求上下文、12 秒准备期限和失败切换所选候选。该历史版本的凭据会话只在内存中保留，进程退出需回网页重开；播放后的错误不会自动换另一视频。0.4.0 / 0.4.1 证据分别保留在 `D:/Android/Builds/OmniFlow-media-direct-play-20261110` 与 `D:/Android/Builds/OmniFlow-media-player-fix-20261110`；0.4.2 新证据目录为 `D:/Android/Builds/OmniFlow-media-playback-compat-20261110`，以对应版本实际 APK 报告为准。

此前 **0.3.0-dev / code 4** 已在 Windows 构建两个 variant，各 164 项测试通过、0 跳过，Lint 各 0 错误、91 警告。HLS/DASH 核验与 MP4 合并导出、媒体标题检索/命名继续保留，见 [合并导出记录](../../docs/MEDIA_MERGE_EXPORT_20261110.md)。真机安装、解码、SAF 提供方、后台生命周期与 Browser 双 APK 联调仍待验证。

## 使用入口与三种模式

主入口提供播放器、下载、媒体库和设置。粘贴 HTTP(S) URL 后选择：

| 模式 | 实际行为 |
|---|---|
| 仅播放 | 使用共享缓存读取与按需填充；不建立持久下载任务，不承诺留存整份资源 |
| 仅下载 | 准备并冻结下载请求，写入 DownloadIndex，启动持久下载；不自动播放 |
| 边下边播 | 先准备持久任务并确认写入，再打开播放器；播放和保存共用同一缓存，完成后可从已保存媒体打开 |

URL 格式提示可选自动、HLS、DASH、音频、渐进式视频，用于没有扩展名的地址。提示只帮助选择传输解析器，不证明视频编码受设备支持。

URL、格式和可选 UA 草稿在入口切换、Activity 重建时保留。等待通知授权的保存请求只消费一次；进程退出后遇到结果未知的提交，会提示先检查下载任务，不自动重复执行。外部交接页也通过通知权限流程，配置变更期间的异步回执由恢复后的页面处理。

系统文件选择器使用 SAF。已获得可持久授权的 `content:` URI 会保存授权；重开时重新验证可读性。只有临时授权的文件，重启或授权失效后需重新选择。播放器不直接读取其他 App 私有路径。

外部 `ACTION_VIEW`、单项 `ACTION_SEND` 和 [V1 Browser 结构化协议](../../docs/contracts/media-handoff-v1.md) 经过可见确认界面。同签名 Browser 的 V2 `play` 使用用户明确选择的队列直接打开，`save` 仅接受单个候选并安排缓存与导出、不自动出声播放；不会把外部 JSON 当作任意 Intent、组件类名或代码执行入口。

## 真实引擎与缓存关系

- 继续使用 `MediaPlaybackService`、`PlaybackSessionOwner`、`MediaOfflineDownloads`、`MediaDownloadService`、Media3 ExoPlayer / MediaSession / DownloadManager / DownloadIndex。下载数据库与正常播放继续复用原引擎；合并导出的 Transformer 仅用于抽取与封装样本。
- `native-sources.txt` 是独立编译闭包。构建时只把列出的 Media 源文件放入 generated source；不打包 Browser/WebView、Core 宿主、ZIP 入口或 Flutter。现有 Kotlin 包名可保持 `dev.omniflow.omniflow`，安装身份由本工程决定。
- 同一进程只有一个 `SimpleCache`。缓存目录在 Media 的 `noBackupFilesDir/media_shared_cache_v2`，SimpleCache 本身不做 LRU 淘汰；自动缓存的过期清理由持久任务层与引用保护共同处理。V1 与 V2 的等效上下文共用同一资源 ID，扩展认证上下文使用隔离的 ID。
- 资源 ID 包含完整 URL（包括 query）与允许的请求上下文；子资源缓存键包含根资源 ID 与完整子 URL 的 hash。不同 token/上下文不被简单合并；不会去掉 query 猜测资源相同。
- 已证实支持 Range 的渐进式资源采用最大 256 KiB 的可写缓存 hole，约束真正的锁范围。播放器可读取已提交区间，也可请求其他未锁区间；同一区间仍需等待当前写者释放。分片关闭或网络超时会释放锁。
- 保存记录、准备中的保存、整个播放会话和活动读取都受保护。显式清理临时缓存会检查引用；删除正在播放的资源被拒绝，需先停止该播放会话。
- 已完成渐进式资源要求 DownloadIndex、缓存长度及连续范围一致。已完成请求走 cache-only，缺片时报错。HLS/DASH 使用下载请求冻结的 `streamKeys`，不会离线自动升级到未保存清晰度；离线网络工厂为空。

这些实现仍有可量化的代价。`moov` 在文件尾时，提取器可能在服务器已经发出一个范围响应后提前 seek；本轮 3,056,397 B 的尾部元数据 MP4，服务器多发送了 262,096 B。数据读取量和服务器实际发送量分别记录，不能把共享 Cache 等同于所有请求都零浪费。

## 下载、恢复与存储

下载列表使用真实 Media3 状态、字节数、可用的总长度、采样速度与估算剩余时间。提供暂停、继续、重试、取消/删除、打开、渐进式导出和兼容点播的合并导出。暂停播放不暂停下载；暂停下载后，继续在线播放仍可能按需联网，界面明确提示。

默认下载条件为**实际 Wi-Fi 且非计费**。仅有 `NOT_METERED` 的蜂窝网络不算 Wi-Fi。这个设置约束持久下载，不能当作播放器全局断网开关。播放选择严格离线时才完全禁止网络补全。

| 情况 | 当前处理与边界 |
|---|---|
| 关闭 Browser | 交接成功后任务只依赖 Media 数据；没有 Browser 代理或私有文件依赖。真实双 APK 生命周期仍待测试 |
| 关闭播放页 | 播放由 MediaSessionService 管理，下载由独立 dataSync DownloadService 管理；关闭 UI 不自动取消任务 |
| 最近任务划走 | 没有按划走删除任务的逻辑；能否继续由系统前台服务策略决定，需按设备验证 |
| 系统回收进程 | DownloadIndex 与缓存保留；满足网络条件的调度使用 Media3 PlatformScheduler。重开可显式恢复，不能保证所有厂商即时重启服务 |
| 设备重启 | 依赖系统 JobScheduler 的持久调度与重新打开后的恢复；未用自定义开机接收器强启 dataSync 服务，重启实测未执行 |
| 用户强行停止 | 不承诺运行或被唤起；下次用户打开后恢复记录，并由用户继续 |
| 用户暂停 | 独立持久 stop reason；网络恢复或批量恢复不会清除用户暂停 |
| 无网／计费网络 | 由 Media3 Requirements 保持可调度的等待状态；恢复不能擅自使用计费网络 |
| 非计费但非 Wi-Fi／隐藏底层网络的 VPN | 额外的保守等待；此特殊状态在进程已不存在时不承诺自动唤起，允许时从可见页面恢复 |
| 系统 dataSync 时限 | `onTimeout` 持久停止正在进行的任务并退出服务；需回到前台继续，不冒充 mediaPlayback 下载 |

新请求的元信息与轨道尚未准备时，如果不满足下载网络条件，会返回 `WAITING_WIFI`，**尚未创建 accepted 的持久任务**。已有持久任务的网络等待是另一状态。首次显示通知时请求通知权限；权限拒绝不被写成已经获得通知权限，系统可能限制通知展示。

媒体缓存默认上限 4 GiB，可在下载管理中选择 1/2/4/8/16 GiB；保留至少 512 MiB 可用空间的保护阈值。统计包含临时和持久缓存。检查在开源、传输间隔及服务周期执行；它是保护阈值，非精确字节硬配额，尚未提交的写入片段可能造成小幅超限。没有对已保存媒体启用普通 LRU。清理临时缓存和删除已保存资源是两个明确操作。

## 格式与能力边界

| 资源 | 当前路径 | 尚未证明或未实现 |
|---|---|---|
| HTTP(S) 渐进式 MP4 | 真实缓存 Range 读写、持久下载；头／尾 `moov` 的实际 Media3 提取已测 | 设备解码、首帧、所有 MP4 内部编码兼容性 |
| HLS 点播 | 保存前显示 DownloadHelper 实际轨道，冻结选定清晰度、音轨和可用字幕；真实 HlsDownloader 保存对应资源 | 设备选择与播放 UI 的端到端结果、所有服务器变体 |
| DASH 点播 | 同样冻结下载请求；真实 DashDownloader 保存音视频和初始化片段 | 设备完整播放、所有 MPD 特性、多 Period/字幕覆盖 |
| 常见音频／本地媒体 | 使用 Media3 与系统合法 content URI 读取 | 逐编码/容器/设备兼容矩阵 |
| 无 Range 的渐进式资源 | 初次顺序播放、完整顺序下载；并发保存和任意 seek 明确降级 | 不承诺非 Range 断点续传；部分内容可能需重新完整保存 |
| 直播 | 引擎允许时仅播放 | 无结束边界的下载拒绝为 `NOT_VOD`；未实现录制 |
| HLS identity AES-128 | 普通 16 字节 key、IV/序号、轮换及 AES/NONE；完整单级 MEDIA VOD 下载与离线合并 | AES master、SESSION-KEY、MAP、BYTERANGE、复杂时间线与 DRM 仍拒绝；本轮结果以实际测试报告为准 |
| DRM | 下载遇到受保护轨道明确拒绝 | 未实现许可证离线流程，不提取或绕过密钥 |

ETag、Last-Modified、长度和最终重定向目标用于恢复校验。同一个强 ETag 不再因 Last-Modified 漂移被判为版本变化；单独依靠 Last-Modified 时还需保存的 Date 满足强验证条件。200 忽略非零 Range、非法/截断 206、异常 416、内容版本变化均不能静默拼接。错误界面区分版本变化、校验信息缺失、弱时间标记和重定向变化。链接失效仍需要更新链接；没有自动重授权或把新 token 绑定到旧缓存的流程。

下载轨道在请求创建时冻结。HLS/DASH 保存前可选择实际支持的轨道；取消选择不新建任务，已有同 URL/上下文请求仍复用原组合。播放器切轨不会修改保存组合。下载页“说明／重新保存”先解释原因，再单独确认删除旧保存；只有移除完成且没有活动读取时才能创建新请求并重新选轨道。播放器另有“不使用旧缓存重新在线播放”，需明确确认联网，保留原下载且不向旧缓存写入新内容。

## 离线播放与导出

媒体库有最近播放、下载任务、已保存、本地文件入口，支持名称/来源/格式搜索、类型与任务状态筛选、排序、分页、跨页多选，以及批量暂停、继续、删除或移除历史。任务列表读取完整 DownloadIndex；每页数量不再是记录总量上限。位置更新采用小型原子增量文件，损坏数据拒绝覆盖；冷恢复不自动联网。

多选媒体可按当前排序组成播放队列、追加到当前队列或保存为永久歌单，支持重命名、排序、移除和删除。单队列最多 40 项、永久歌单最多 32 个；删除歌单不删除下载。编辑活跃队列保留当前项目、位置与暂停意图；播放中的权威队列不受临时交接 token 的一小时寿命影响。

**App 内离线播放**读取 Media3 缓存。**普通文件导出**另经用户 SAF 创建文档：已完成渐进式资源通过 cache-only 重建原始完整字节，不能直接分享 `.v3.exo` 缓存文件。HLS/DASH 完成保存后可“合并导出”：严格离线核验并用样本封装生成 MP4，选择最高已存视频与默认/首条已存音轨，不转码、不含字幕。直播、DRM/不支持的加密、多 period、不连续时间线和不支持编码明确拒绝。原手动 SAF 导出仍属于进程内任务；新的“保存”使用持久队列及独立前台服务，从完整私有缓存重建文件后发布，并恢复中断状态。不能把杀进程后的部分目标当完成文件。真实 SAF/系统目录导出与外部播放器打开仍需设备验收。

## 请求凭据与错误信息

V1 仍只接收经过校验的 UA 与 HTTPS origin Referer，拒绝 Cookie/Authorization/API key。V2 允许有界 UA、完整 HTTPS Referer、Origin 与 Cookie：完整 URL 和精确上下文参与资源身份，凭据由 AndroidKeyStore AES-GCM 加密后保存在 noBackup 私有文件；密文损坏或访问上下文丢失时明确要求刷新，不能用空 Cookie 继续同一任务。每个请求、子资源及重定向 hop 检查源范围；跨源后即使再回原源也不恢复敏感头，没有 CookieJar。上下文加密不表示 DownloadIndex/cache metadata 中的资源 URL 全局加密；这些仍仅在应用私有、禁用备份的存储中。删除下载时清理对应上下文。

主入口提供默认关闭的自定义 User-Agent。只有资源方要求特定 UA 时才填写；UA 不是版本校验信息，不能修复 ETag 缺失或资源变化。更改 UA 会创建新的请求上下文，原下载保留。实际网络读取仍有超时，用户暂停或慢速消费缓冲不再耗尽旧的“连接打开后 15 秒”总期限。导出使用独立执行队列，慢速文档提供方不再占住初始化/元信息队列，读取期间资源仍受删除保护。

通知、回执和 UI 只使用固定错误码、脱敏标题或 host，不显示含 token 的原始异常。原资源交给外部播放器是用户明确选择的操作，会传递该资源 URI，但不附加认证头。

## Windows 本地构建

保留仓库独立应用工具链：**JDK 17、Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0、Media3 1.9.4、compile/target SDK 36、min SDK 24**。本工程没有 wrapper 自动下载/升级逻辑；先准备该版本 Gradle 和 SDK。无需在仓库根目录运行旧全量构建。

在 Windows PowerShell、仓库根目录执行：

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:ANDROID_SDK_ROOT = 'C:\path\to\Android\Sdk'
$env:GRADLE_BIN = 'C:\path\to\gradle-8.13\bin\gradle.bat'
python --version
& $env:GRADLE_BIN --version
.\scripts\build_media_standalone.ps1 -Variant benchmark
```

默认 `benchmark` 为 R8/资源收缩优化、非 debuggable 的 ARM64 ABI 测试配置，使用**本机 debug/test 证书**，不是正式发布签名。依赖中没有 `.so` 时 ABI filter 不等于新增了 ARM64 原生解码器。诊断包单独构建：

```powershell
.\scripts\build_media_standalone.ps1 -Variant debug
```

脚本先做源码边界、Python fixture 自测、对应 variant 的 Gradle 单测与 lint，成功后才组装 APK，再用 `apksigner`、`aapt` 和 SHA-256 核验真实产物。实际构建输出位置：

- `apps/media/app/build/outputs/apk/benchmark/app-benchmark.apk`
- `apps/media/app/build/outputs/apk/debug/app-debug.apk`
- `apps/media/evidence/local/windows/apk-report.json`、`signature.txt`、`apk-badging.txt`

报告取实际 APK 版本、大小、hash、证书、源码提交与是否有未提交改动；失败不写成功报告，并归档之前的成功报告。报告记录 JUnit 实际数量与 HTTP 集成测试结果；提供 fixture 时要求 HLS/DASH 离线读取、MP4 提取以及两项保存轨道选择测试全部通过。可用 `-Python 'C:\path\to\python.exe'` 显式选择解释器。本轮交付目录为 `D:/Android/Builds/OmniFlow-media-auto-cache-20261110`，版本与结果以实际产物报告为准。

## 可重复的网络与设备验收

先在本机准备 ffmpeg（含 libx264/AAC 编码器），然后运行：

```powershell
python apps/media/tools/generate_fixtures.py --output apps/media/fixtures/generated
python -m unittest discover -s apps/media/tools -p 'test_*.py' -v
python apps/media/tools/fixture_server.py --root apps/media/fixtures/generated --port 8765 --log apps/media/evidence/local/http.jsonl
```

保持服务窗口，在另一个 PowerShell 中构建包含 HTTP 集成测试的包：

```powershell
.\scripts\build_media_standalone.ps1 -Variant benchmark -FixtureBaseUrl 'http://127.0.0.1:8765'
adb install -r apps/media/app/build/outputs/apk/benchmark/app-benchmark.apk
adb reverse tcp:8765 tcp:8765
```

可在 Media 粘贴：

- `http://127.0.0.1:8765/media/head.mp4`
- `http://127.0.0.1:8765/media/tail.mp4`
- `http://127.0.0.1:8765/hls/master.m3u8`
- `http://127.0.0.1:8765/dash/manifest.mpd`

已授权 Android 设备上的基础缓存 instrumentation test：

```powershell
.\scripts\build_media_standalone.ps1 -Variant debug -DeviceTests
```

fixture 控制示例：

```powershell
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8765/__control' -ContentType 'application/json' -Body '{"path":"/media/head.mp4","mode":"slow","bytesPerSecond":65536}'
Invoke-RestMethod 'http://127.0.0.1:8765/__stats' | ConvertTo-Json -Depth 20
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8765/__reset' -ContentType 'application/json' -Body '{}'
```

可选 `mode`：`normal`、`slow`、`ignore-range`、`force-416`、`unknown-length`、`disconnect`、`expired`、`missing`、`redirect`、`changed`。`version=2` 改变字节与 ETag；对子清单或单个分片设置 `missing` 可测 HLS 缺片。无结束清单在 `hls/low/live.m3u8`。fixture 自测通过不代表 Android 对这些错误路径已全部通过。

`/__stats` 记录每个资源请求、Range、状态码、实际发送正文及区间重叠。复用验收同时查看“文件实体字节、服务器发送字节、重叠字节、任务数”，不能只读 App 的 cache hit 日志。刷新测量不会清理 App 缓存；清理 App 数据会删除测试任务，应由设备测试者明确选择。

设备性能采集：

```powershell
.\apps\media\tools\collect_device_evidence.ps1 -Output apps/media/evidence/local/device
```

`entry_layout_ms` 仅为 Activity 进入到首次布局，`first_frame_ms` 为选源到实际首帧回调；不能当作完整冷启动基准。PSS、首帧、并发速率与 APK 大小必须从实际设备/产物记录，本轮没有优化百分比声明。

## JVM 源码验证

此前源码阶段在 Linux JVM 上使用真实 Android 36 / Media3 1.9.4 API 做类型检查，使用 Robolectric 4.14.1 和 Android 15 native SQLite shadows 跑数据链路；没有在 Linux 或 Mac 组装 APK。后续 Windows 实际 APK 构建及新增回归测试见 [本地编译与优化记录](../../docs/MEDIA_LOCAL_BUILD_20261109.md)。

```text
python apps/media/tools/run_jvm_checks.py --compiler-jars JVM_TOOLCHAIN --api-jars ANDROID_AND_MEDIA3_API_JARS --robolectric-jars ROBOLECTRIC_RUNTIME --fixtures apps/media/fixtures/generated --output apps/media/evidence/local/jvm
python apps/media/tools/check_browser_codec_interop.py --browser-checkout BROWSER_CHECKOUT --jvm-jars JVM_TOOLCHAIN --output-dir apps/media/evidence/local/browser-codecs
python apps/media/tools/verify_boundary.py
```

四个 HTTP 集成测试没有 fixture URL 时会显式跳过；归档运行提供 fixture 时，不能把未提供 fixture 的 Gradle 单测结果当作同等覆盖。`run_jvm_checks.py` 记录每个生产/测试源码的 SHA-256。它不检查 Android 资源打包、DEX、R8、APK 签名、设备授权、前台服务或真实 IPC。

本分支不修改根构建配置、Search 产品或 Browser 业务。GitHub Actions 必须遵循仓库 `AGENTS.md` 的逐次授权要求；上述命令均为本地命令。
