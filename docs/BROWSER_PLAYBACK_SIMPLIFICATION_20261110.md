# Browser 播放入口简化与格式兼容（2026-11-10）

本轮承接 [0.4.1 闪退、复制与反馈修复](BROWSER_MEDIA_HOTFIX_20261110.md)。用户在 Android 12 手机上确认不再闪退、复制和保存反馈正常，但内置播放仍失败，复制的链接能在其他播放路径使用，并明确指出检测流程过于复杂。当前目标版本为 Browser `0.4.2-dev / 9`、Media `0.4.2-dev / 7`。

## 用户流程

普通操作收敛为“打开媒体列表 → 点播放”。每个资源行提供播放、复制、更多；点击名称同样播放，复制不触发播放。“更多”集中外部播放器、保存、边下边播、备用地址和详情。列表保留名称、清晰度等内容信息，核验进度及诊断证据进入详情。已明确需要网页播放器的 blob 或受保护条目显示“查看”，不制造无效播放按钮。

自动核验仍按既有预算补充信息，普通播放与复制不等待核验。下载条件继续单独判断，不用“试播成功”替代“已下载”或“可合并”。同页存在多个视频时，不自动将所有地址当成同一内容的备用项；用户仍可在更多中选择备用候选。

用户在类型兼容候选更新后继续反馈：“试播使用的是浏览器内的播放，成功了，点击边下边播，提示未核验”。据此继续收敛保存操作：未核验资源由保存点击触发本次必要检查，提供可取消的准备状态，通过后在同一页面自动继续；不要求用户先单独打开技术核验入口。已明确不支持保存的资源仍说明实际原因，不用重复核验掩盖限制。

## 与海阔视界公开做法的比较

[官方更新说明](https://t.me/s/haikuoshijie6/382)确认其支持资源嗅探规则、悬浮嗅探和备用播放器；[另一则官方更新](https://t.me/s/haikuoshijie6?before=445)还提到按可播放结果显示悬浮播放器。公开信息说明它也进行识别和播放判断，不能推导为完全不检测。其全部内部算法没有在这些说明中公开，本项目没有声称复刻实现。

本项目的问题在于将后台识别和下载条件过多暴露给普通播放操作，同时播放器类型兼容还有实际缺陷。本次相应简化交互，并将格式兼容放在播放器内部处理；没有引入第三方解析脚本或特定网站破解。

## 已核实的失败路径

USB 获取的 Media 专属日志中，三次错误为 `UnrecognizedInputFormatException`，经 `ProgressiveMediaPeriod` 进入普通文件解析。源码核对确认 Browser 把 HLS 规范化为 `application/vnd.apple.mpegurl`；原 Media 将它直接传给 Media3，而当前 Media3 的媒体源选型对非空 MIME 的识别需要规范化，通用或不识别 MIME 还会覆盖 URL 扩展名。

这证明存在一处 HLS 互通缺陷；日志本身没有提供用户资源的实际响应体，因此不能声称所有播放失败都是同一原因，也不能将公开产品的成功播放当作本项目已验收。

Media 的最小修复将常见 HLS MIME 别名规范为 Media3 所需类型，并在 MIME 通用或未知时保留 `.m3u8` / `.mpd` 路径识别。没有新增预检 HTTP 请求、下载门槛或首响应预读缓存。播放失败的原因移到视频上方，并提供原链接复制和外部播放器入口。

用户的“试播成功”按原话记录，具体播放页面未由自动 UI 验证。后续 USB 日志不再出现先前的普通文件提取器错误，但既有 V1 缓存播放任务仍记录 `CONTENT_CHANGED`；它经过 `MediaValidatedDataSource`，不是 V2 `MediaTrialHttp`。该错误表示缓存一致性检查拒绝继续拼接，不能据此归咎新试播路径、推断 DRM 或宣布下载成功；本轮没有放宽缓存一致性校验。

## 构建与设备结果

最终 Browser 源码冻结在 `27597d8d693bd9293a434c5cd0f77875ab7247ca`，分支 `codex/browser-playback-copy-fix-20261110`；Media 冻结在 `2f7469a5f274e8c0f2ac52763e22a7000a41be77`，分支 `codex/media-player-crash-fix-20261110`。后续文档提交不改变 APK 输入。

- Browser Debug / Benchmark 各 **337** 项测试通过，均 0 失败、0 错误、0 跳过，Lint 各 **0 错误、0 警告**。保存接续的 8 项真实 HTTP / Activity 异步测试覆盖自动接管、成功交接、失败不循环、重复点击、取消、仅播放、页面变化和保护状态；之前已确认的复制和已接受任务不重复提交回归仍执行。
- Media Debug / Benchmark 各 **222** 项测试通过，均 0 失败、0 错误、0 跳过；Lint 各 **0 错误、91 条既有警告**。本轮新增的 UseKtx 提示已修正后重新构建，没有把中间 92 警告结果当成最终结果。
- Media3 实际媒体源类型回归覆盖 Browser 使用的 HLS MIME 别名、大小写/参数和通用 MIME 的扩展名处理；外部播放使用真实 PackageManager 查询测试，排除 Browser 和 Media 自身，不传 Cookie 或上下文，无可用应用明确反馈。
- 最终优化 APK 的 DEX 静态审计确认 HLS 与 DASH 的反射 Factory 名称和公开 DataSource.Factory 构造器仍存在；这项检查独立于未压缩类上的 JUnit，不作为真机解码验收。
- Browser 构建前后及交付复核指纹：`d3b8570bdd39b70e5e2722d875e9b4bf5b9862da77d8aff689c442afd20c13ed`。Media 输入指纹：`19cff53f7bfb7887075c1ea2d140b170d722b10687f112f3027f67f67b52e6db`；生成源一致性和完整输入记录见其 `build-info.json`。
- 两款应用共 4 个 APK 已复核大小、SHA-256、包名、版本、v2 签名及相同证书；2 个 Benchmark 均不可调试，3 个互通 fixture 逐字节一致。证书沿用本机 Android debug 测试证书，非正式生产签名。

| 应用 / 变体 | 文件名 | 大小 | SHA-256 |
|---|---|---:|---|
| Browser benchmark | OmniFlow-Browser-0.4.2-dev-9-benchmark.apk | 440,942 B | `6bb479873933687be7356e935667cc8096fc61dcb8aa30663288918be0eb8be1` |
| Browser debug | OmniFlow-Browser-0.4.2-dev-9-debug.apk | 2,865,208 B | `bd979b2ac88360c5996d88434fe5c97940beffc153840d3048602b864cce7713` |
| Media debug | OmniFlow-Media-0.4.2-dev-debug.apk | 9,382,933 B | `76a51f1d3142f49bc3afbe84b1e7558f07443bf3da25703eea8ed7891c9f8432` |
| Media benchmark | OmniFlow-Media-0.4.2-dev-benchmark.apk | 2,214,340 B | `4a118d87c51f3a9ecdcb9360b8edd8e82163d42bddc0f90ec0de2fec1bc95688` |

最终 Browser 目录：`D:/Android/Builds/OmniFlow-browser-playback-simple-20261110/verified-final2/`。Media 目录：`D:/Android/Builds/OmniFlow-media-playback-compat-20261110/verified-final/`。JUnit、Lint、签名、R8 mapping 和复核 JSON 在对应本地目录保留。Browser 的 `verified-final/` 是先完成列表简化、尚未包含保存自动接续的中间构建（329 项测试），最终交付只使用 **verified-final2/**。

设备安装与用户手动复测单独记录在 `D:/Android/Builds/OmniFlow-player-hotfix-device-20261110/device-verification.json`，不能将构建通过、没有新崩溃日志或候选版反馈扩大为所有网页、所有设备或下载/解码性能验收。

进一步追问后，用户确认播放页存在“暂停、返回网页、复制链接、其他播放器”四个 Media 按钮。结合此前播放成功的反馈，可确认其手动使用了 Media 试播页；“浏览器内播放”的说法是界面表述歧义。Browser 最终 `0.4.2 / 9` 已保留数据安装，手机 Media 仍为带 MIME 修复的 `0.4.2 / 7` Debug 候选，最终 Media 优化包尚未替换安装。**该用户资源是标准 AES-128 HLS，0.4.2 仍明确不支持保存/边下边播；这不是“未核验”提示的残留，不能报告该资源保存成功。** 后续继续实现标准 identity AES-128 VOD 保存能力，独立记录为 0.4.3，不回写本版本的能力或测试结论。

未推送、创建 PR、合并 main 或运行 GitHub Actions。原主工作树的既有未跟踪文件保留，旧版本及失败/中间构建证据不覆盖。
