# Browser 媒体自动核验与配套合并导出（2026-11-10）

Browser `0.3.0-dev / 5` 在 `0.2.0-dev / 4` 上补齐用户确认的媒体自动核验、归组与名称/清晰度展示。配套 Media 位于独立工作树 `D:/Documents/git/OmniFlow-media-merge-20261110`，由其负责离线缓存的合并导出。两个应用分别本地构建，不触发 GitHub Actions，不推送或覆盖 main。

## 使用流程

1. 开始播放网页媒体；前台对已发现的候选自动做有限核验。工具栏媒体数量按清单归组计数。
2. 打开媒体资源面板，名称、清晰度、音轨与核验状态实时更新。清单有确定的点播时长、分片数量时一并显示；未知信息不推测。
3. 选择“保存完整媒体 · Media”。HLS 始终传递主清单，保留独立音轨的关联；在 Media 选择要保存的清晰度与音轨。
4. 等待 Media 保存完成，再选择导出和系统文件位置，由 Media 自动完成受支持的分片及音视频轨道封装。浏览器不缓存或拼接这些分片。

## 实现及边界

- 自动核验默认开启，统一设置与媒体检测页均可关闭。每页最多 12 项、并发 2、每条最多 8 秒/32 KiB 样本/3 次重定向，继承公开地址检查与凭据隔离。不携带 Cookie/Authorization，不抓保护密钥；自动核验不是完整播放/下载成功保证。
- 同一上下文的候选每页自动尝试一次；失败或开始后被取消可手动重试。取消时调用底层网络取消；切页、切标签、退后台、关闭检测和销毁都停止对应任务，失效回调不能污染新页面或重新弹出面板。
- HLS 最多 24 个视频版本和 24 个音轨，解析 AUDIO/GROUP-ID、名称、语言、默认标记、CODECS。只依据明确清单引用归组；相似名称、地址或不同上下文不会被盲目合并。
- 子清单不能直接绕过主清单交接；发现保护声明后整个关联组同步标记保护。DASH 在 Browser 中仍仅识别，不能从 Browser 交接；Media 自身已有的 DASH 来源按其支持边界处理。
- 标题优先来自 DOM 媒体标题或网页标题，后备文件名不包含 URL 查询；没有标题的页面网址不会显示为带 token 的名称。清晰度来自清单或 videoWidth/videoHeight，不从 URL 猜测。
- Media 合并导出能力与验证由配套 Media 的交付记录说明；安装旧版 Media 仍只能执行旧版支持的功能。

## 验证

Browser 冻结源码 `b2278e2c048e1504a13f3f4c63faf31cae5a892c`，分支 `codex/browser-media-discovery-20261110`。已在 Windows 实际完成 Debug 与 R8/资源收缩 Benchmark 构建，二者各 228 项 JUnit 全部通过（0 失败/错误/跳过），Lint 各 0 错误/0 警告。另有 11 项 Python HTTP fixture 自测通过。Gradle 用时 6 分 52 秒。

交付目录：`D:/Android/Builds/OmniFlow-browser-discovery-20261110/verified/`；`build-result.json=LOCAL_WINDOWS_BUILD_PASS`，`delivery-verification.json=VERIFIED`。源输入构建前后及交付复核指纹均为 `0721abc77cc23d3c2ae9ac9fd573a37db1bcad3e2c76c80fed4e87797cefa52c`。

| APK | 大小 | SHA-256 |
|---|---:|---|
| OmniFlow-Browser-0.3.0-dev-5-benchmark.apk | 425,138 B | `bfa4ef436d074b1ba14ef8c94edc827e335f2ce6b908535ab3d26ddc1ea07879` |
| OmniFlow-Browser-0.3.0-dev-5-debug.apk | 2,416,197 B | `78b0f526e18150c52e008189ef99245b63dc43194e9935bfc627b8a144ea9896` |

两个 APK 的 v2 签名验证通过，证书与上一版相同：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。版本 code 从 4 增至 5；Benchmark 不可调试、无打包原生库。签名为本机 Android debug 测试证书，非生产签名。交付目录保存 JUnit/Lint 原始报告、签名/身份检查日志、R8 mapping 及构建结果。

首轮 Browser Debug 执行 219 项测试全部通过；审查后补齐 Activity 接线、URL 标题保护、分组子项状态及过期元信息回归，最终两变体完整重跑各 228 项。第一轮日志与 JUnit 归档在交付父目录。实际 ADB 无设备，未执行覆盖安装、真实 WebView、双 APK 交接、真机性能或 SAF 提供方验收，不能用模拟测试替代。

## 配套 Media 0.3.0

Media 已在独立工作树完成本地构建：源码 `5ac4f8b1a5edde133171f06c43834a0385674298`，文档提交 `5dfb84d53dc906a03b8ca4de093a66a75e2b603c`。完整报告位于 `D:/Documents/git/OmniFlow-media-merge-20261110/docs/MEDIA_MERGE_EXPORT_20261110.md`；交付与校验文件位于 `D:/Android/Builds/OmniFlow-media-merge-20261110/`。

- 优化包：`OmniFlow-Media-0.3.0-dev-benchmark.apk`，2,198,424 B，SHA-256 `d98233dfdd67efb5e1fbb9d64090068f941e30fb0cb7e804be7e2ad5b0dc3dae`。
- Debug 与 Benchmark 各 164 项 JVM/Robolectric 测试通过，0 失败/错误/跳过；Lint 各 0 错误、91 警告（旧 57 项加新依赖触发的 34 项建议），没有全局抑制。HTTP fixture 8 项及构建脚本 5 项通过。
- HLS 与 DASH 已保存缓存经生产合并管线得到真实 MP4，分别为 24.0213 秒/576 视频样本/1126 音频样本与 24 秒/576 视频样本/1125 音频样本，合并新增网络字节均为 0；缺片反例明确失败。
- 输出限兼容的无加密、单 period 点播，使用最高已存清晰度和默认/首条已存音轨；不含字幕、不转码，不支持直播、HLS discontinuity/gap、多 period DASH。请保持 Media 打开；当前导出不能在进程被杀后恢复。
- Media 版本 code 从 3 增至 4，签名与上一版及 Browser 相同。源码 105 个输入的前后/独立复核指纹均为 `82879eb75e635b1f80973bd21056a898c41d967294484e6e110764ccb3b6af6e`，40 个共享 native 文件与生成源逐字节一致。根代理另核验交付 APK 哈希，记录为 `root-delivery-verification.json=VERIFIED`。

本次仅本地开发、提交、测试与编译；两条功能分支未推送、未创建或合并 PR、未触发 GitHub Actions。Browser 的 DASH 交接限制仍保留，Media 的 DASH 合并通过其自身支持的来源使用。
