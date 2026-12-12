# Browser 直接试播与下载检查分离（2026-11-10）

本轮按用户要求完善通用播放路径：Browser `0.4.0-dev / 7` 配套 Media `0.4.0-dev / 5`。两者需要同时更新。代码参考公开产品说明中的直接试播、请求上下文和候选尝试方式设计，没有复制或执行第三方解析脚本，没有接入特定网站解析服务。

## 使用

1. 在网页中播放目标媒体，打开媒体资源列表；名称、清晰度和音轨仍按实际页面或清单证据展示。
2. 点资源的“直接试播 · Media”，立即交给配套播放器，不等待自动核验结束。
3. 若有备用地址，选择“选择备用候选 · 失败自动切换”，核对后勾选，总计最多 5 项。当前项优先，其余按列表顺序尝试；同页不同视频不会自动勾选。
4. 播放器显示候选序号，在首次播放成功前遇到错误、空资源或 12 秒准备超时才换下一项。已经播放后的中断、暂停或自然结束不会自动跳到另一个视频。
5. 保存、边下边播与合并仍走独立下载检查。可以播放不代表可以保存；普通 AES-128 HLS 可尝试播放，但本版本不下载或合并这类资源。

## 实现与边界

- 删除整页保护标记。DOM MediaKeys 只限制对应地址，清单保护只传播到明确关联组；一个受保护 blob 不再关闭同页其他视频。SAMPLE-AES、非 identity KEYFORMAT、EME 和 ContentProtection 显示具体依据，不把所有加密统一称为 DRM。
- 试播与保存分别使用 `canTryPlayback` 和 `canDownload`；选择时重新检查当前标签、文档代次、根清单、分片和实际状态。已确认非媒体、明确受保护或 blob 地址不会当作独立视频启动。
- 已观察的疑似媒体 GET 若因登录页面或 401/403 隐藏格式，保留为“待识别媒体”；不伪造 MIME，也不把任意网页错误当成媒体。明确 Accept 的 HLS/DASH 类型继续保留。
- V2 仅传用户选择的候选。上下文为必要的 UA、符合当前来源页约束的 Referer/Origin，以及点击试播时为精确 HTTPS 资源 URL 读取的 Cookie；被动观察的 Cookie/Authorization 不保存到上下文 Store，自动核验不带登录凭据。
- Browser 与 Media 双向检查包名和签名。上下文限定资源 origin（协议、主机、端口），跨来源子资源不继承，重定向一旦离开来源就不再恢复这些头，拒绝 HTTPS 降级和非公网播放目标。
- Media 在内存中交接试播会话，直接调用 Media3 准备播放；不走缓存预取、下载、任务记录或历史流水线。上下文不进入 Activity 保存状态、持久任务、外部播放器或剪贴板。退出或进程死亡后需重新从网页发起，当前试播不提供后台播放或画中画。
- V1 下载、边下边播、媒体库协议继续保留。外部播放器只接收用户选择的 URL/MIME。旧 Media 不支持 V2 时明确提示升级，不自动向其他播放器转发上下文。
- 不能直接导出的 blob 仍可继续检测并查看本页可试播资源；同页共存并不证明是同一个视频。真正的授权播放、跨来源受限资源和未发现的地址仍可能需要网页播放器。

## 本地验证与交付

Browser 功能提交：`9dcac5c3630e7b6358c51af3e138c24603d9462d`；补齐 HTTP 回归断言后的冻结源码：`90168530e9b9eb977ecf3b928a97d91cc44e98bc`，分支 `codex/browser-direct-play-20261110`。

Windows 最终构建用时 7 分 17 秒，`build-result.json=LOCAL_WINDOWS_BUILD_PASS`，独立复核 `delivery-verification.json=VERIFIED`：

- Debug 与 Benchmark 各 305 项 JUnit/Robolectric 通过，均 0 失败、0 错误、0 跳过；Lint 均 0 错误、0 警告。
- 新增 45 项回归，包括实际 Activity 试播/勾选操作、Cookie 读取时机、旧页面隔离、同签名接收、清单保护范围、无后缀上下文候选和协议互通。原有网页功能测试继续执行。
- 实际生产扫描 JavaScript 的 Node 测试 15 项、Python HTTP 夹具测试 11 项均通过。没有将模拟器测试或合成 HTTP 成功当作真实网站成功。
- 三个 synthetic wire fixture 在两工作树逐字节一致，Browser 实际编码器输出请求，Media 实际解码器消费请求；反向回执由 Media serializer 与 Browser decoder 检查。未使用真实凭据。
- 最终构建前、构建后与交付复核的源码指纹相同：`793c6c8b1ef26def3a89c85a35ee1583c294bc14d4e350eafdf498535a0576f7`。

Browser 交付目录：`D:/Android/Builds/OmniFlow-browser-direct-play-20261110/verified-final/`。

| APK | 大小 | SHA-256 |
|---|---:|---|
| OmniFlow-Browser-0.4.0-dev-7-benchmark.apk | 438,074 B | `8a71e65b90a09365cf7b37c24839c3c43c2e4f2a93c50362e691552608147029` |
| OmniFlow-Browser-0.4.0-dev-7-debug.apk | 2,448,805 B | `8405a43e3b133feadf996168dfd43c2acbc198c1db3691001901c9401d7a3e2f` |

两包 v2 验签通过，证书与上一版一致：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。Benchmark 开启 R8 和资源收缩、不可调试，无打包原生库；证书为本机 Android debug 测试证书，并非生产签名。原始 JUnit、Lint、身份与签名日志、源码指纹及 R8 mapping 随交付保留。

首轮全量检查发现旧 HTTP 测试仍假定需要上下文的候选会被丢弃；改为断言 12 个可试播/不可下载候选及 1 个成功核验候选后，重新完整构建通过。失败尝试保存在同目录上级的 `verified/`，该目录不是可交付版本。旧 Android API 的编译弃用提示仍存在，Lint 零警告不等于编译器没有任何提示。

## 配套 Media 交付

Media 独立工作树 `D:/Documents/git/OmniFlow-media-direct-play-20261110`，分支 `codex/media-direct-play-20261110`。源码冻结在 `334d9498a124d3c30d672be2bfde8d6a552bb36d`，报告提交 `a32611ad214e4a043766cc6154c984ee69d99451`。

- Debug 与 Benchmark 各 192 项测试通过，均 0 失败、0 错误、0 跳过；包括既有 HLS/DASH 下载、完整缓存合并及 5 项真实 HTTP 夹具测试。
- 两变体 Lint 各 0 错误、91 条既有警告；新增试播源文件没有新增警告。不把 Browser 的零警告结果用于 Media。
- Python 夹具服务 8 项、构建脚本 5 项通过。119 个输入文件构建前后指纹同为 `54be72773533d4f355386250db3226dffc4e10c7b7230708913b5bb9d4468f1c`，40 个 native 生成源逐字节相同。
- 本轮夹具服务已核对进程身份后停止；本地构建与单测均不等于真机媒体解码验收。

交付目录：`D:/Android/Builds/OmniFlow-media-direct-play-20261110/`。详细报告在该 Media 工作树的 `docs/MEDIA_DIRECT_PLAY_20261110.md`，构建证据为交付目录的 `build-info.json`。

| APK | 大小 | SHA-256 |
|---|---:|---|
| OmniFlow-Media-0.4.0-dev-benchmark.apk | 2,211,668 B | `bbb487a5a2d4af1e7ae29a3ea8c4d5a3d4e0b75512184b5b949ca6c451cfd80d` |
| OmniFlow-Media-0.4.0-dev-debug.apk | 8,905,300 B | `119e7c7252fb8e3b37c83a67e13a627ff682bcd78bd0d41765b3809b970c18aa` |

额外的配套交付复核 `paired-delivery-verification.json=VERIFIED`：重新核对全部 4 个 APK 的字节哈希、包名、版本号、v2 签名及相同证书，确认两款优化 APK 不可调试，并核对 3 个互通 fixture 一致。该记录位于 Browser 的 `verified-final/` 目录。

没有触发 GitHub Actions、推送分支或创建 PR。原主工作树及上一版 Media 工作树保持原状。ADB 未发现连接设备，具体网站、真实 WebView、双 APK 安装交接及设备解码性能未验收。
