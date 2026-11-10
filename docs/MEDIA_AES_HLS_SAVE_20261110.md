# Media 0.4.3：标准 AES-128 HLS 保存与合并

本轮继续解决用户已确认的保存限制。用户已手动确认上一轮 Media 试播页面的“暂停、返回网页、复制链接、其他播放器”按钮并播放成功；这项确认属于 0.4.2 debug 候选，不能替代本轮最终 APK 的真机保存、后台运行和导出验收。

源码分支 `codex/media-aes-save-20261110`；交付源码冻结提交 `f3bf6b38f107fa5991bf02c781cf930ce899b69e`（功能实现提交 `419c600bbf08866f0166940e2dead7e303825d77`，之后修正测试隔离，并将新错误记录等价改用 KTX `SharedPreferences.edit`）；Media `0.4.3-dev / versionCode 8`。此前 0.4.2 分支与交付目录完整保留，本轮没有运行 GitHub Actions、push 或 PR。

## 支持范围和实际行为

- 支持有限、完整、单级 HLS MEDIA 点播清单的普通 `METHOD=AES-128`，默认或明确 `KEYFORMAT="identity"`；支持非零媒体序号生成 IV、明确的至多 128 位 IV、不同地址的密钥轮换和 AES/NONE 切换。
- 原始 AES 清单最多 32 KiB、256 个片段，必须有 ENDLIST、完整 EXTINF 结构和正总时长。片段不依赖 `.ts` 后缀，实际清晰音视频轨道由 Media3 解密后的提取器确认。
- 密钥通过普通 HTTP(S) 请求取得，必须恰好 16 字节并已读到结束；预检最多消费 17 字节。复用原有私有缓存与同源请求上下文规则，密钥不进入日志、剪贴板或可读导出。
- AES 主清单、SESSION-KEY、MAP、BYTERANGE、LL-HLS、直播、gap、discontinuity、I-frame、SAMPLE-AES 和非 identity 加密仍有具体拒绝反馈。本轮没有实现 DRM 许可或上述布局。
- Browser 只对原始完整清单给出可申请保存的结构证明；Media 再核验实际原始响应和密钥。V1 JSON 不变，通过接收 Activity 的整数元数据 `dev.omniflow.media.capability.IDENTITY_AES128_HLS_VOD=1` 协商能力，旧版 Media 不会被当作支持端。
- 正式 DownloadManager 的 HLS 下载器在恢复/重新建立任务时也执行预检；保存播放使用相同的私有 key 和媒体缓存。Media3 的 HlsDownloader 与 Aes128DataSource 负责实际缓存和 AES/CBC 解密，没有自制 AES 算法。
- 合并先从 cache-only 数据源核对原始清单和每个使用中的 key，再执行现有不转码的 Transformer/MP4 完整性检查。未完成结果不会作为成功文件交付；缓存重定向的实际 URI 用于相对 key/片段解析，query-only 引用与 Media3 UriUtil 一致。
- 旧任务处于失败或内容/授权/范围校验停止状态时，交接保留 `reused + 原 taskId + REFRESH_REQUIRED`，转到下载列表说明。已完成 AES 任务还要核对私有 key、各片段已知长度和完整缓存覆盖；缺失时不直接启动播放，不自动删除旧缓存。重新保存仍使用现有明确确认流程。

## 自动化证据

0.4.3 历史证据目录：`D:/Android/Builds/OmniFlow-media-aes-save-20261110/verified-final2`。f3bf 的 Benchmark 完整构建通过：267 项测试、0 失败/错误/跳过，8 个 HTTP 必跑项目通过，Lint 0 错误/91 个既有警告。APK 为 2,221,032 字节，SHA-256 `5329ee252884c8dea0ce0feef5548257336f178f9e500a4cd57d417bdf36e210`。135 个输入文件的构建前后指纹相同：`454b09796666c8e5e8a879bdf8ab347c22076475f0f0f5cf6156ebc4a6dcb020`。报告、签名、JUnit XML、Lint 与同轮 R8 mapping 已封存。

此前 b97 功能候选两变体均为 267 项通过、Lint 0 错误/92 警告，完整证据封存在 `verified-final`。用户随后真机复测及只读清单请求确认实际媒体清单为 51,119 字节、291 个片段、1 个 key，超出本轮 32 KiB/256 片上限；因此 f3bf 只完成 Benchmark，**没有继续运行其 Debug**，本版本不作为该用户长清单问题的最终解决。下一轮 0.4.4 将以独立目录和完整测试扩大有界清单范围，旧证据不覆盖。

- 原始清单策略的 26 项 Robolectric 测试覆盖边界、非法属性、IV、序列溢出、支持范围及 URI 解析。
- 9 项预检测试覆盖 16 字节/EOF、0/15/17/24/32/超长 key、取消和关闭、重定向/query-only，以及直接调用真实 Media3 Aes128DataSource 的独立固定向量。向量来自 [NIST SP 800-38A F.2.1](https://nvlpubs.nist.gov/nistpubs/Legacy/SP/nistspecialpublication800-38a.pdf)，额外 PKCS#7 填充块由独立 cryptography 实现预先生成并验证。
- 实际生产 DownloadManager、MediaValidatedDataSource 和唯一私有缓存下载 implicit/mixed AES 夹具，真实 cache-only 播放数据源准备 H.264/AAC 轨道，再由 Transformer 导出并由 MP4 extractor 读取；没有人工写入完成状态或替换下载器。测试只对设备编解码能力报告和 OS 网络调度条件使用测试环境配置，不证明硬件解码或系统服务生命周期。
- HTTP 下载后禁用上游的合并测试覆盖 clear、隐式 IV、轮换/NONE 和真实 302 到另一目录。四种结果均为 24 秒、575 个视频样本、1125 个音频样本，导出阶段额外网络字节为零。缺失/错误 key、缺失加密片段不能产生成功结果。
- 旧 DownloadIndex 失败/停止/缺 key/缺片任务复用和实际 Activity 下载列表出口有回归，原记录及缓存保持不变。
- 构建脚本将原有 5 个 HTTP 项目和本轮 3 个 AES 项目设为必跑证据；显式配置夹具后任何缺失、失败或跳过都会使交付失败。

中间失败日志保留在本轮父目录：NIST 常量抄写错误已按官方原文更正并独立验证；完整测试还发现新测试释放后遗留的全局缓存及旧测试的 Android receiver 注册重置问题。新增测试现在使用明确独立的 Robolectric sandbox，并在每例结束注销监听、排空专用队列、释放和清空缓存单例；联合受影响的 19 项回归已通过。没有修改正式实现、跳过测试或降低断言来处理这些测试环境问题。

## 尚需真机确认

最终两款 APK 的交接、用户实际网站的标准 AES 保存/边下边播、硬件音视频解码、后台/断网/重启行为，以及真实 SAF 导出需要设备复测。本地 Robolectric、真实 HTTP 和文件提取器结果不能替代这些项目。所有 APK 使用本地测试签名，不是正式发布签名。
