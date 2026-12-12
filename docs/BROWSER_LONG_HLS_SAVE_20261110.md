# Browser / Media 长 HLS 清单保存修复（2026-11-10）

## 已复现的问题

用户安装 Browser 0.4.3 与 Media 0.4.3 功能候选后，保存仍提示“清单未完整读取，当前仅支持播放”。对用户提供的地址只读取清单，取得以下证据；没有请求密钥或媒体，没有将签名地址、查询参数或清单原文保存到工程或共享记忆。

| 请求 | 响应 | 字节 | 分片 | 结束标记 |
| --- | --- | ---: | ---: | --- |
| 32 KiB Range | HTTP 206，范围 0–32767 / 51119 | 32768 | 样本内 187 | 未读到 |
| 完整 GET | HTTP 200 | 51119 | 291 | 有 ENDLIST |

完整清单为单级 MEDIA、589 行、标准 AES-128、一个密钥地址，没有 MAP/BYTERANGE/SESSION-KEY/不连续等特殊布局。原因是本应用将嗅探小样本的 32 KiB 上限和 256 分片上限用于保存，且小样本的 UNSUPPORTED 状态阻止随后完整读取；不是源站没有提供完整清单。

无敏感元数据证据：`D:/Android/Builds/OmniFlow-browser-aes-save-20261110/user-manifest-metadata.json`。旧阶段的构建与设备结果保留于 [0.4.3 报告](BROWSER_AES_HLS_SAVE_20261110.md)，不能用它作为本轮验收结果。

## 本轮设计

目标版本 Browser `0.4.4-dev / 11`、Media `0.4.4-dev / 9`。后台嗅探保持 32 KiB 小样本；用户点保存或边下边播时，针对当前资源执行一次可取消的完整有界 GET。只有明确因小样本截断的资源可以重新读取，不把所有 UNSUPPORTED 状态统一放行。URL、请求上下文和文档代次变化会作废该资格。

HLS 正文上限 2 MiB、最多 20,000 个分片、256 个实际使用的不同密钥地址。Browser 的清单行数及单行长度另有限制，关联分片 URL 仍最多采样 256 个，避免扩大被动嗅探状态。读取须确认 EOF 或完整响应长度，超限、未知编码或不完整响应不能取得保存证明。Browser 不下载密钥或媒体。

Media 逐行读取原始声明，保留有限的分片原始引用，核对缓存时再逐项解析地址，避免大量长绝对地址扩大内存。标准 AES 密钥仍严格要求 16 字节，沿用同一私有缓存及 Media3 下载、播放、合并流程；保留明确的准备超时、取消和超限反馈。加密 MASTER、MAP、BYTERANGE、直播、SAMPLE-AES 等边界不在本轮扩展。

V1 JSON 不变。新版 AES 保存要求同签名精确 Activity 同时声明整数 `IDENTITY_AES128_HLS_VOD=1` 和 `EXTENDED_AES128_HLS_VOD=1`（完整前缀为 `dev.omniflow.media.capability.`）。旧 Media 缺扩展能力时明确提示升级，避免把长清单交给仍只有旧限额的实现。

## 缓存与下载的产品含义

用户提出“模糊缓存与下载的边界”，本轮评价为：数据层适合共用缓存；保存是固定保留已有字节、补齐缺片，并在需要普通文件时合并导出。临时缓存可以不完整或被回收，完成保存必须满足离线完整性，不能只修改状态文字。

现有 Media V1 的播放/边下边播/保存可以复用私有缓存。Browser“播放”使用 V2 临时试播，它尚未接入可转存的 SimpleCache；WebView 内部缓存同样不能直接当作完整 Media 资源。本轮修复长清单和已有保存流程，不声称已经完成“所有试播缓冲一键转下载”的架构改造。

## 验证与交付

Browser 源码 `b0f24a6c6bd3fd4c3258b384f1e696fa46241f81`，输入指纹 `e727ecc1b0575d2d6b4d7249a15e44f3a1d7c51485797011f64419b4e98bf531`；构建前后及独立复核一致。
Media 源码 `f2e7fd72764c5d19f9997bce3fc69d0f01d52cde`，输入指纹 `2bb9ab35a161fc381b9b928bc678494967e586c22b696396f1eab593fae5239d`；源码、生成的 native 文件及归档测试/Lint XML 已独立核对。

| 应用/构建 | 测试 | 失败/错误/跳过 | Lint 错误/警告 |
| --- | ---: | --- | --- |
| Browser benchmark | 369 | 0/0/0 | 0/0 |
| Browser debug | 369 | 0/0/0 | 0/0 |
| Media debug | 273 | 0/0/0 | 0/91 |
| Media benchmark | 273 | 0/0/0 | 0/91 |

Media 的既有警告数量单独列出，不能将 Browser 零警告称为所有应用零警告。

真实长清单回归使用无用户内容的 74,241 字节、300 个 TS 分片、单个 AES 密钥的合成样本。先缓存一个片段再保存，已有分片复用，其余补齐；长清单明文与 AES 输出均为约 24 秒、599 个视频样本和 1125 个音频样本，离线导出无 HTTP。输入夹具独立解码为 600 帧，和导出样本计数分别记录。更多证据见 Media 工作树 `docs/MEDIA_LONG_HLS_SAVE_20261110.md`。

Browser 回归覆盖自动小样本→显式完整读取→单次交接、旧 Media 升级提示、边界及取消/代次失效。网络读取与解析限制仍存在，超限会明确说明，不能宣称所有 HLS 布局或任意网站均支持。

工件目录：`D:/Android/Builds/OmniFlow-browser-long-hls-20261110/verified-final`、`D:/Android/Builds/OmniFlow-media-long-hls-20261110/verified-final`。

| APK | 字节数 | SHA-256 |
| --- | ---: | --- |
| `OmniFlow-Browser-0.4.4-dev-11-benchmark.apk` | 445390 | `f65daf7fd9ae2126ca7ceffc3b323f90f6ee4813f510005fae32701c9fc4cf26` |
| `OmniFlow-Browser-0.4.4-dev-11-debug.apk` | 2466537 | `1156132575017857aaa125bfe0a682f2b7ab32ca284f6c8d8288fd22649f174c` |
| `OmniFlow-Media-0.4.4-dev-debug.apk` | 8930220 | `e322e596dd94728901f29152322ef8a46237ad013c7b76402268524ceca998dd` |
| `OmniFlow-Media-0.4.4-dev-benchmark.apk` | 2221448 | `48524802862ac7583ca73e5b45de74c3389caa9125a0425ad661a1f2c137aa83` |

4 个 APK 的身份、版本、哈希、v2 签名和同证书配套检查通过；两个 Benchmark 均不可调试。实际 Media APK 的两项 AES 能力元数据均为整数 1，优化 DEX 保留 HLS/DASH 工厂及公开构造器。3 份既有试播 wire fixtures 逐字节一致。沿用本机测试证书，非生产签名；未测帧率或性能基准。

## 手机复测与限制

2026-11-10 用户明确要求安装 0.4.4；已通过 USB 对 Redmi K60E 保留数据升级两款最终 Benchmark APK，ADB 均返回 Success，dumpsys 核实 Browser 0.4.4-dev/code11、Media 0.4.4-dev/code9。用户随后报告“测试成功了”，对应此前边下边播和保存复测；未单独确认离线完整播放、后台恢复或所有站点。用户另反馈同页两条嗅探资源处理不同；只读手机当前UI和源码核对为网络HLS候选与blob网页播放器入口，后者显示720x1280，不构成两者已配对的证据。

详细设备证据：`D:/Android/Builds/OmniFlow-browser-long-hls-20261110/device-verification.json`。先前 0.4.3 的用户失败及安装记录仍保留；本地 HTTP/Robolectric 回归不替代真实网站、硬件解码、全部 SAF 提供方或后台重启验收。

自动审批曾在执行前拒绝 ADB 开页面/读取 UI 的组合操作，仅返回 blocked by policy，无进一步原因，未绕过。手机界面由用户手动操作；数据保留安装与应用日志读取另行记录。

仅本地开发、测试和 APK 编译；未运行 GitHub Actions、推送、PR 或合并，原主工作树及既有未跟踪文件保留。
