# Browser / Media 标准 AES-128 点播保存（2026-11-10）

用户在 `0.4.2` 复测确认进入具有“暂停、返回网页、复制链接、其他播放器”按钮的 Media 试播页并可播放，但保存提示“标准加密，未满足保存条件”。这是已明确的保存能力缺口，不能把播放成功当作保存完成。本轮目标为 Browser `0.4.3-dev / 10` 和 Media `0.4.3-dev / 8`；旧版构建及设备证据保留在[0.4.2 报告](BROWSER_PLAYBACK_SIMPLIFICATION_20261110.md)。

## 实现范围

Browser 只在完整、有限读取的单级 HLS MEDIA 点播清单中，为合法 identity AES-128 声明生成独立保存证明。支持合法默认媒体序号 IV、显式 IV、不同密钥地址轮换和 AES/NONE 切换；当前拒绝加密 MASTER、MAP、BYTERANGE、SESSION-KEY、直播、低延迟、不连续/缺失分片等布局。SAMPLE-AES、未知 KEYFORMAT 或版本以及已确认保护仍明确不支持，不把它们归为普通 AES。

证明属于当前 URL、请求上下文与文档代次，不能随“标准加密”状态传播到其他条目。当前资源保留精确的核验原因，关联资源只显示关联说明。分片后缀不能证明媒体格式，Browser 不用 `.ts` 后缀作为放行依据，也不请求密钥或分片；Media 负责正常请求密钥、核对长度和清单、缓存及处理真实媒体内容。

点击保存或边下边播继续复用单项检查后自动接续流程，明确观察为标准加密但尚无本次证明的资源可以按用户保存操作检查一次；后台自动核验不循环重试。取消、仅播放、导航、切标签、退后台和保护状态变化仍作废待交接。

V1 JSON 不改。Browser 只向同签名、唯一精确接收 Activity 且声明整数能力 `dev.omniflow.media.capability.IDENTITY_AES128_HLS_VOD=1` 的 Media 申请 AES 保存；旧版、值或类型错误、不同签名不收到请求，也不创建待回执标记。该能力表示接收方实现了限定流程，仍须由 Media 验证实际资源，不是 Browser 已保证下载完成。

Media 在后台使用原有 HTTP 和私有缓存获取清单与密钥，密钥至多读取 17 字节以确认恰好 16 字节，正常请求不要求密钥端点支持 Range。实际下载、播放和合并继续使用 Media3；不向公共导出文件写入密钥。离线合并只读缓存，缺密钥、错误密钥或缺分片不能发布成功文件。

导出保留缓存清单重定向后的最终地址，根/子清单都以实际地址解析相对引用；密钥地址与播放器统一使用 Media3 的 URI 解析，覆盖 `?key=1` 等只有查询参数的引用。旧失败任务、需要刷新或缓存缺失的已完成任务保留原 taskId，明确引导到下载页重新保存，不自动删除旧数据或播放坏缓存。

## 本地验证与设备状态

**本阶段未解决用户实际长清单保存问题。** 用户在已安装的 0.4.3 再次反馈“清单未完整读取，当前仅支持播放”。真实链接只做清单请求诊断，未下载密钥或媒体，也未将签名地址存入工程或共享记忆。源站完整返回 51,119 字节、589 行、291 分片、单个 AES-128 密钥地址和 ENDLIST；32 KiB Range 返回 206、187 分片且未到结尾。源站行为正常，当前 32 KiB 样本和 256 分片限制导致误拦。元数据证据 `D:/Android/Builds/OmniFlow-browser-aes-save-20261110/user-manifest-metadata.json`。

已进入 0.4.4 长清单修复：后台小样本保持轻量，用户保存操作才完整有界读取；被小样本截断的精确资源可重新检查，播放和复制继续独立。此处保留 0.4.3 历史证据，不将它标为用户问题已通过验收。

Browser 最终源码 `8026d7a22e50daa35bb67755772fd3cd95e9f5e6`，Debug/Benchmark 各 347 项测试通过，零失败、错误、跳过，Lint 均 0/0。输入指纹 `1c9bd637d52286b1bd553035ed675d4d0a3f6d78eaa7fe7300dff30ff1d18c6b` 前后及独立复核一致。工件目录 `D:/Android/Builds/OmniFlow-browser-aes-save-20261110/verified-final2/`。

| Browser APK | 字节数 | SHA-256 |
| --- | ---: | --- |
| `OmniFlow-Browser-0.4.3-dev-10-benchmark.apk` | 443942 | `7847f233b47f1fcbe2a173462ecf76f064c9e47a609473de88f76291b1ca511e` |
| `OmniFlow-Browser-0.4.3-dev-10-debug.apk` | 2877915 | `3516b640e81e2d5f838e6a419e072ff079539b471abd66560425c57aa20a911b` |

Media 功能候选源码 `b97a111c052f9056b262da8a10c64b67cb9f9a5d`，两变体各 267 项测试和 8 项必跑 HTTP 集成检查通过，Lint 0 错误/92 警告。其完整证据保存在 `D:/Android/Builds/OmniFlow-media-aes-save-20261110/verified-final/`。其中一条新增 UseKtx 随后以等价修改修复。

Media 清理后源码 `f3bf6b38f107fa5991bf02c781cf930ce899b69e` 的 Benchmark 单变体通过 267 项测试、Lint 0/91，输入指纹 `454b09796666c8e5e8a879bdf8ab347c22076475f0f0f5cf6156ebc4a6dcb020`，工件 SHA-256 `5329ee252884c8dea0ce0feef5548257336f178f9e500a4cd57d417bdf36e210`。证据 `D:/Android/Builds/OmniFlow-media-aes-save-20261110/verified-final2/`；因实际长清单问题已经确证，此提交没有再运行 Debug，也未安装到手机。不能称两变体通过。

首轮完整 Media 测试的 7 项失败来自新增测试释放全局缓存后的环境隔离，已保留 intermediate-419c600b 证据。后续隔离修复没有降低断言，联合 19 项回归及候选完整两变体均通过。真实本地测试覆盖正常 AES、默认/显式 IV、轮换与 NONE、缺密钥/错误密钥/缺片、清单重定向及查询参数地址；生产下载、离线轨道读取和 MP4 合并保留 24 秒的 H.264/AAC 样本且不额外联网。

## 手机与后续交接

用户恢复 USB 文件传输直连后，Android 12 / API31 原手机识别正常。已使用 adb install -r 保留数据安装 Browser 最终优化包（code10、上表 Benchmark）和 Media b97 功能优化候选（code8，SHA-256 `76dc505b44b1e9002daed269d325a78462267220c84b924216050a94d98b4a7d`）。候选 APK 已实际核对 v2 同证书、整数 AES 能力元数据及优化 DEX 的 HLS/DASH 反射工厂。两款沿用本地测试签名，非生产签名。

设备记录 `D:/Android/Builds/OmniFlow-browser-aes-save-20261110/device-verification.json`；候选的独立审计与副本在 `media-043-functional-candidate/`。0.4.3 用户手动复测只确认上述保存被拦，不能记为 AES 边下边播或真实网站保存成功。前版试播不再闪退、能播放和复制正常仍是先前用户确认的结果。

自动审批曾拒绝 ADB 开页面/读取 UI 的组合操作，仅返回 blocked by policy，无进一步原因；未绕过。手机交互由用户操作，USB 安装和应用日志读取另行记录。未执行 Actions、push、PR 或合并。原主工作树及既有未跟踪文件保留。
