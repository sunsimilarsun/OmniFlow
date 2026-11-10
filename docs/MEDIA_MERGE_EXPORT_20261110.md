# Media 分片与音视频合并导出（2026-11-10）

已完成独立 Media **0.3.0-dev / versionCode 4** 的本地 Debug 与 R8 Benchmark APK 构建。源码提交 `5ac4f8b1a5edde133171f06c43834a0385674298`，分支 `codex/media-merge-export-20261110`，基于 Media 0.2.0 的 `8db68b6b25ee1dd5d5ce65f2bda86149b85a8af8`。独立工作树 `D:\Documents\git\OmniFlow-media-merge-20261110`；旧 Media、Browser 和 main 工作树未在本任务中合并。

## 使用方式与实际行为

1. Browser 将主播放清单及名称交给 Media；Media 保存前仍显示实际清晰度、音轨和字幕选择，冻结对应下载轨道。
2. 下载完成后，下载列表的 HLS/DASH 项显示“合并导出”。选择一个保存位置后，自动核验缓存清单、读取音视频样本并封装一个 MP4。
3. 输出使用最高已存清晰度与默认（或首条）已存音轨，一条视频加一条音频；不含字幕。界面事先说明，并在合并时显示实际分辨率和音轨语言。没有默默重新编码。
4. 显示核验、合并、写出、完成或错误状态；可以取消。取消不会修改离线缓存，正在读写的资源有引用保护。普通文件建议名使用保存的媒体标题，过滤路径字符并限制长度；标题也用于下载列表检索与名称排序。

浏览器嗅探不会自动发起整部视频下载。这里的自动合并发生在用户选择“合并导出”及目标位置后；原应用内离线播放与对外导出仍是两个明确状态。

## 实现与保护

- 新 `MediaAdaptiveExport.kt` 使用与既有引擎一致的 **Media3 1.9.4 Transformer / InAppMp4Muxer**，未更换播放器版本。
- 导出只接受完成的持久任务，传入 `DownloadRequest.toMediaItem()` 的原 `StreamKeys`。从同一个资源身份下的缓存读取，数据源没有 HTTP 上游，缺片时失败，不回源。
- 先核验无保护点播清单，再在私有临时文件中封装。只有封装完成、预期音视频轨道存在且时长合理后，才写入 SAF 目标。编码、解码工厂明确拒绝转换请求，不走隐式转码。
- `CopyControl` 的取消会请求关闭当前目标流，禁用重复取消；阻塞提供方仍可能需要等当前读写返回，界面显示正在取消，绝不提前报告成功。
- 取消与终态发布互斥；晚到进度、完成后的取消不能覆盖结果。初始化回调使用 applicationContext，旋转不丢失已选择文档后的导出；新 Activity 恢复当前进度。
- 失败时尝试删除新目标。若提供方只能清空或拒绝清理，分别提示保留空文件或未完成文件，要求手动删除。临时文件与资源引用在收尾释放；旧缓存不会被删改。
- `native-sources.txt`、source owners、双平台 bootstrap 和独立构建脚本已同步新源与依赖；本次只验证独立 Media，不宣称旧完整宿主构建通过。

## 实际本地验证

| 检查 | 结果 |
|---|---|
| Debug / Benchmark JVM 与 Robolectric | 各 164 项，0 失败、0 错误、0 跳过 |
| Debug / Benchmark Lint | 各 0 错误、91 警告 |
| Python HTTP 夹具自测 | 8 项通过 |
| Windows 构建脚本回归 | 5 项通过 |
| 源码与 generated native 映射 | 40 个 canonical 文件逐字节一致 |
| 构建输入 | 105 文件；前后 SHA-256 `82879eb75e635b1f80973bd21056a898c41d967294484e6e110764ccb3b6af6e` 一致 |

Lint 基线为 57 警告；新增 34 项为引入 Transformer 后暴露的 32 项 KTX 建议、原生 Switch 的兼容控件建议和 Transformer 版本更新建议。原 `SetTextI18n` 35 项保持不变；没有全局关闭 Lint 或新增 baseline。

真实 HTTP 夹具先由 Media3 下载到缓存，再使用生产合并管线、纯 Java MP4 muxer 与 MP4 extractor 检查产物：

| 夹具 | 输出字节 | 时长 | 视频样本 | 音频样本 | 合并新增网络字节 |
|---|---:|---:|---:|---:|---:|
| HLS，180p + 中文音轨 | 1,602,695 | 24.0213 秒 | 576 | 1126 | 0 |
| DASH，360p + 音轨 | 3,429,235 | 24 秒 | 576 | 1125 | 0 |

删除已缓存分片后，两种格式均拒绝成功导出；直播、AES-128/受保护清单、gap、不连续时间线、取消、禁止转码、写出失败、阻塞流关闭以及终态竞争均有测试。样本 MP4 保存在交付目录 `merge-fixture-output/`，实际样本计数及网络字节记录在 `MediaAdaptiveExportTest` JUnit XML。

首轮测试编译因 DataReader import 错误失败，修正后生产/测试编译通过。首轮实际合并测试因 Robolectric PAUSED 时钟未推进触发样本看门狗；测试中显式推进 shadow 时钟后，同一生产管线输出了真实 MP4。两轮失败日志/XML均保留，没有把失败或跳过标为通过。

## APK

交付目录：`D:\Android\Builds\OmniFlow-media-merge-20261110`。

| 变体 | 文件 | 字节 | SHA-256 |
|---|---|---:|---|
| debug | OmniFlow-Media-0.3.0-dev-debug.apk | 8,871,696 | `611255230cc8dc72805652ed3f1721b4b4e111fc18271c996a9e84e9a8dff557` |
| benchmark | OmniFlow-Media-0.3.0-dev-benchmark.apk | 2,198,424 | `d98233dfdd67efb5e1fbb9d64090068f941e30fb0cb7e804be7e2ad5b0dc3dae` |

包名 `dev.omniflow.media`，minSdk 24，targetSdk 36。Benchmark 不可调试并启用 R8/资源收缩。两个 APK 的 v2 签名验证通过，使用与上一版相同的本机 Android Debug 测试证书：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。这不是正式生产签名。目录另有签名、aapt、原始 JUnit/Lint、R8 mapping、构建日志、输入指纹与 `build-info.json`。

## 仍有边界

本版导出限无加密、单 period 的兼容点播；不支持 HLS discontinuity/gap、多 period DASH、直播录制、DRM/AES 导出、字幕或多音轨输出、转码。未知编码明确失败，原离线缓存保留。

没有连接 ADB 设备，因此没有实际安装升级、硬件解码/FPS、真实 SAF 提供方、OEM 后台或 Browser–Media 双 APK 联调证据。合并任务当前为进程内任务，请保持 Media 打开；系统杀进程后不能恢复本次导出，目标可能需要手动清理。没有触发 GitHub Actions、推送、PR、合并或发布。
