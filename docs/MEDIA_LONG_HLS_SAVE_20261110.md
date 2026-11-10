# Media 0.4.4：完整长 HLS 清单与缓存转保存

用户实际清单不属于此前拒绝的复杂加密布局。只读请求留下的脱敏元数据表明：32 KiB 范围请求返回 HTTP 206、`bytes 0-32767/51119`，只包含 187 个片段且没有 ENDLIST；完整请求返回 HTTP 200、51,119 字节、291 个片段、1 个 identity AES-128 key，并有 ENDLIST，无主清单、MAP、BYTERANGE 或 discontinuity。证据为 `D:/Android/Builds/OmniFlow-browser-long-hls-20261110/user-manifest-metadata.json`；报告没有保存用户签名 URL 或密钥内容。

本轮解决的是将采样不足误当作资源不可保存，以及 Media 旧 32 KiB/256 片限制阻挡该完整点播的问题。Browser 保留小样本后台嗅探，在用户明确保存时再请求完整的有界清单；Media 接收后独立核验实际清单与 key。

Media 版本为 `0.4.4-dev / versionCode 9`，分支 `codex/media-long-hls-20261110`，交付源码冻结于 `f2e7fd72764c5d19f9997bce3fc69d0f01d52cde`。构建输入为 135 个文件，指纹 `2bb9ab35a161fc381b9b928bc678494967e586c22b696396f1eab593fae5239d`。0.4.3 分支、APK 和测试证据保留；没有运行 GitHub Actions、推送或创建 PR。

## 改动范围

- 普通 identity AES-128 单级 MEDIA VOD 的完整原始清单上限为 2 MiB、20,000 个片段和 256 个实际使用的不同 key。计数在扫描中及时限制；重复声明同一 key 不会变成重复取钥，未使用的声明也不触发取钥。
- 清单必须真正读到 EOF，超限不当作完整。保持 ENDLIST、URI/HTTPS 降级、IV、媒体序列、完整结构和正时长检查；仍拒绝 DRM、SAMPLE-AES、非 identity、AES master、SESSION-KEY、MAP、BYTERANGE、LL-HLS、直播与复杂时间线。
- 按行流式检查，仅保存受总清单字节数约束的原始片段引用。核对完整缓存时逐项解析绝对 URI，避免长基址乘以 20,000 个片段放大驻留内存。
- 清单和 key 准备总预算为 60 秒，在每次 IO 前后及逐项缓存核对时检查取消/时限。阻塞的 HTTP 请求仍由既有 8 秒读超时结束；关闭发生在 IO 线程。key 必须为恰好 16 字节，每个最多读取 17 字节。
- 新增固定反馈 `AES128_LIMIT_EXCEEDED`，并明确显示准备超时；已有缓存和任务记录不自动删除。旧失败任务继续使用 `REFRESH_REQUIRED` 和原 taskId，引导下载列表处理。
- 原能力元数据 `dev.omniflow.media.capability.IDENTITY_AES128_HLS_VOD=1` 保留，新增 `dev.omniflow.media.capability.EXTENDED_AES128_HLS_VOD=1`。新 Browser 的 AES 保存要求两项均为整数 1 且同签名；V1 JSON 不变，旧 Browser 的小清单仍可交给新 Media。

## 缓存复用的实际含义

Media V1 的临时网络播放和正式下载共用同一私有缓存、资源身份和校验规则。保存时可以保留已缓存的同版本分片，再补齐缺失部分；完整保存后可离线播放和合并。源版本、授权或缓存一致性无法确认时仍会停止，而不是拼接不同版本。

这不意味着任意网页缓存都能直接转为下载：Browser WebView 的缓存属于不同缓存系统；V2“直接试播”刻意隔离请求上下文，没有写入该持久 SimpleCache。不能把这两类缓存说成已经实现零重下转存。

## 已执行的定向回归

- 49 项策略、准备、旧任务复用及 Activity 回归通过，包含精确 2 MiB/EOF、20,000 片、256/257 个实际 key、UTF-8 字节数、相对引用驻留、取消优先、60 秒总预算和逐项缓存核对。
- 真实长夹具为 74,241 字节、300 个 TS 片段、单 key、序号 41、约 24 秒；明文与 AES 输入均通过独立 FFmpeg 解码，600 帧，未丢帧或补帧。
- 正式生产 DownloadManager/MediaValidatedDataSource 测试先在线准备长 AES 流并缓存 1 个完整片段，再保存补齐到 300 个完整片段；PLAYER 与 DOWNLOAD 观测到的重复网络字节为 0。
- 使用正式 cache-only 数据源准备轨道、Transformer 不转码合并，再由 MP4 extractor 读取。长明文参考与长 AES 的输出均为 24 秒、599 个视频样本和 1125 个音频样本，结果一致；导出阶段额外 HTTP 为 0。输入解码帧数与导出样本数分别记录，没有声称原始输入逐帧数量不变。
- 对最终导出的两个长 MP4 另用 FFmpeg 实际解码，均退出 0、599 帧、24.00 秒，没有解码警告；日志为交付目录的 `export-decode-long-clear.log` 和 `export-decode-long.log`。
- 原隐式 IV、不同地址 key 轮换、AES/NONE 切换、302 后相对资源、缺 key/错误 key/缺片、NIST 固定向量和既有 HTTP 场景继续保留。

## 最终本地交付

完整两变体编译、测试、Lint、签名与 APK 证据位于 `D:/Android/Builds/OmniFlow-media-long-hls-20261110/verified-final`，总表为 `build-info.json`。Debug 和 Benchmark 各执行 273 项测试，失败、错误和跳过均为 0，各包含 8 项必须执行的真实 HTTP 夹具案例；Lint 均为 0 errors / 91 warnings，既有警告未屏蔽。135 个构建输入前后指纹一致，42 个 canonical native 文件与实际 staged 文件逐字节一致。

| 产物 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `OmniFlow-Media-0.4.4-dev-benchmark.apk` | 2,221,448 | `48524802862ac7583ca73e5b45de74c3389caa9125a0425ad661a1f2c137aa83` |
| `OmniFlow-Media-0.4.4-dev-debug.apk` | 8,930,220 | `e322e596dd94728901f29152322ef8a46237ad013c7b76402268524ceca998dd` |

Benchmark 为启用压缩优化的包，Debug 为诊断包。包名均为 `dev.omniflow.media`，minSdk 24 / targetSdk 36，使用同一本地测试证书，SHA-256 为 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。对应优化映射保存在 `benchmark/r8-mapping/mapping.txt`。夹具服务仅监听本机；构建结束后已核实 PID、命令行及 18783 端口归属并关闭，保留日志及 `fixture-cleanup.json`。

独立复核直接重算输入与 APK 哈希、读取每变体 50 份测试 XML 和 Lint XML，结果为 VERIFIED，保存在 `root-delivery-verification.json`。实际优化 APK 中两项接收能力均为 Android `TYPE_INT_DEC` 的 1，见 `capability-audit/aes-capability-verification.json`。最终 DEX 中 HLS 与 DASH 的 `MediaSource.Factory` 名称及 public `DataSource.Factory` 构造器均保留，并与同轮 mapping 匹配，见 `dex-audit/reflective-factory-verification.json`。这些是静态产物核对，不等同于设备播放或 Browser/Media 联合运行验收。

配套 Browser `0.4.4-dev / versionCode 11` 已完成本地构建，源码为 `b0f24a6c6bd3fd4c3258b384f1e696fa46241f81`。`D:/Android/Builds/OmniFlow-browser-long-hls-20261110/verified-final/paired-delivery-verification.json` 为 VERIFIED：两款应用的四个 Debug/Benchmark APK 哈希与同一证书已核对，三项 V1 wire fixture 逐字节匹配。

最终两个 Benchmark APK 已通过 `adb install -r` 保留数据覆盖安装至 Android 12 / API 31 的 Redmi K60E，安装日志均为 Success，并已通过 `dumpsys` 核对 Media code 9、Browser code 11，版本名均为 `0.4.4-dev`。安装的 Media SHA-256 为上表 `48524802…37aa83`，Browser 为 `f65daf7fd9ae2126ca7ceffc3b323f90f6ee4813f510005fae32701c9fc4cf26`；日志分别位于 `D:/Android/Builds/OmniFlow-browser-long-hls-20261110/media-final-install.txt` 和同目录的 `browser-final-install.txt`。同目录 `device-verification.json` 记录安装与版本核对结果，时间为 `2026-11-10T13:22:30Z`，功能验收状态仍为 USER_ACCEPTANCE_PENDING。安装成功只确认最终包已在设备上，不表示长清单保存流程已经通过。

最终 APK 在用户网站上的保存/边下边播、硬件解码、Android 前台服务、后台/断网/重启行为与真实 SAF 导出仍需设备复测。本地 HTTP、Robolectric、文件解码和提取器验证不能替代这些验收；此前已确认的 Media 试播成功不等于本轮长清单保存已在真机通过。
