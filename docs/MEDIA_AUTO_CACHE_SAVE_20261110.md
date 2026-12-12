# Media 0.5.0：播放、完整缓存与自动保存

本轮按用户确认的交互实现：点击播放先准备画面，后台独立准备完整缓存；暂停播放、返回网页不会取消已经登记的缓存任务。点击保存立即登记持久保存意图，缓存完整后自动导出。不是先要求用户手动核验，再开放播放。

本地最终构建完成于 2026-11-11。生产源码冻结提交：`e9490fcfd197caceda3ce59baf7658051e8f696a`，分支 `codex/media-auto-cache-20261110`。版本 `0.5.0-dev` / code `10`，包名 `dev.omniflow.media`。没有执行 GitHub Actions、推送、PR 或设备安装。

## 行为与边界

- V2 `play` 立即启动播放器；实际候选开始播放后登记独立缓存，避免把失败候选都下载一份。V2 `save` 只允许一个候选，先登记缓存与保存，不自动出声。播放页显示缓存进度，分别提供暂停缓存和保存操作。
- 播放与下载使用同一个持久缓存和资源身份；上下文与原 V1 等价时继续复用 V1 身份。不同 Cookie、完整 Referer 或 Origin 使用隔离身份。扩展请求上下文通过 AndroidKeyStore/AES-GCM 保存在私有 `noBackupFilesDir`，跨源请求剥离凭据，跨源后返回原源也不恢复。上下文缺失或不可解密明确要求刷新来源，不使用空凭据续写旧任务。
- 新增凭据不会明文进入任务日志或导出文件。既有 DownloadIndex 与私有缓存元数据仍可能保存资源 URL；不能据此声称所有 URL 全局加密。
- 暂时无法缓存时保留兼容在线播放，并给出缓存失败/等待原因。普通 Range 资源复用已有缓存字节；不支持 Range 的自适应片段允许在强校验器、最终 URL、长度一致且前缀有界时顺序重读必要前缀。该兼容路径存在必要重读，不能宣称所有站点零重复流量。
- 保存意图持久化、重复请求复用；下载终态失败会结束保存等待并显示可重试状态。Android 29+ 发布到 `Downloads/OmniFlow`；API 24–28 首次使用系统目录选择器，之后复用。完整后才发布文件，支持的 HLS/DASH 合并为 MP4；普通资源按本地容器识别导出。再次点击已保存任务会检查目标是否仍在。
- 沿用仅 Wi-Fi 和容量设置；新增自动缓存保留期限，默认 7 天，可选 1/3/7/30 天或不自动清理。仅清理本功能创建且过期完成的缓存，避开播放租约、准备过程及待保存/失败待重试保护。不清理未登记的旧手动任务或已导出文件。
- 标准 AES-128 支持范围沿用上一版：有界完整单级 MEDIA VOD；不扩大到 DRM、SAMPLE-AES、未知 KEYFORMAT、直播或当前未支持的清单布局。首画面不等待完整下载校验，保存仍执行真实完整性检查。
- Android 后台启动限制、系统前台服务时限、用户强制停止与厂商省电仍适用；不能承诺被系统停止后无条件永久运行。前台返回时可恢复未完成意图。

主要实现：`MediaAutoCache.kt`、`MediaPrivateRequestContext.kt`、`MediaTrialCacheDataSource.kt`、`MediaOfflineDownloads.kt`、`MediaAutoSave*.kt`；协议见 `docs/contracts/media-trial-playback-v2.md`。

## 最终本地验证

最终证据目录：`D:/Android/Builds/OmniFlow-media-auto-cache-20261110/verified-final3`。

| 项目 | Benchmark | Debug |
| --- | --- | --- |
| 单元/Robolectric 测试 | 312；0 失败、错误、跳过 | 312；0 失败、错误、跳过 |
| 必跑真实 HTTP 场景 | 11/11 | 11/11 |
| Lint | 0 错误、91 条既有警告 | 0 错误、91 条既有警告 |
| APK 大小 | 2,252,956 字节 | 9,004,584 字节 |
| APK SHA-256 | `d9ef94f239beddb746d948f6495c4b65d3f7e288ee56476fee0c8a7936789100` | `d585459929c5eb7e105de0d1e5265bdedc5a3cd97cf1fd689725be568d25114f` |

交付文件：`OmniFlow-Media-0.5.0-dev-benchmark.apk` 和 `OmniFlow-Media-0.5.0-dev-debug.apk`。两者使用相同本地开发/测试证书，不是生产签名。优化包关闭 debuggable 并启用 R8/资源压缩；Debug 用于诊断。

152 个构建输入的前后指纹相同：`2d9d121dff417973b44f997d5f1bb17bed1319931f84761fa008b534478d6e9b`。51 个暂存 canonical 源文件与原文件逐字节一致。`build-info.json`、`source-inputs-before.json`、`source-inputs-after.json`、各变体 JUnit XML、Lint、签名、badging 和 Benchmark `r8-mapping/mapping.txt` 均已保存。夹具服务器 Python 9 项、构建脚本 Python 5 项通过。

新增定向验证包括真实 HTTP 缓存共享/暂停后完整下载/重复请求复用、空间不足仍兼容在线播放、网络等待与缓存暂停分离、不支持 Range 的部分片段恢复及版本变化拒绝、保留期限与保存/播放保护、精确凭据身份与跨源剥离，以及持久保存队列和目标文件状态。原有长清单 AES 下载、断网上游后缓存读取及合并导出继续必跑。JVM AES-GCM 测试不代表已验证设备 AndroidKeyStore。

## 如实保留的中间结果

- `targeted9-xml` 保存 49 项定向通过结果。此前 Windows/Robolectric 的 Android `AtomicFile` 更新暴露 `File.renameTo` 无法覆盖目标的主机平台差异：内存状态已经改变，但 `.new` 留存且 ShadowLog 报 rename 失败。仅在测试中以 `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)` 实现 Android/POSIX 等价原子替换；生产 AtomicFile、失败检查和测试断言没有绕过。证据为 `atomic-file-windows-failure.xml` 与 `atomic-file-api35-javap.txt`。
- `verified-final`、`verified-final2` 为新增 Lint 尚未完全收尾的中间轮次，保留其 APK、mapping 和报告。最终本轮新增的 7 条提示已处理，没有用忽略 commit 返回值或全局屏蔽凑零。
- 首次最终 Debug 构建报告墙钟耗时 `9h 22m 14s`，其中既有 `long-clear` 完整下载等待超时，另外 311 项通过。原日志和 `debug-interrupted-xml` 保留；没有证实具体系统中断原因。保持同一源码、超时与断言的完整重跑通过，耗时 `4m 15s`，日志为 `build-debug-retry.log`。
- 初始隐藏后台服务与构建的合并启动命令被自动审核拒绝，未执行；之后改为受 exec 会话管理、仅绑定回环的前台夹具，获准执行。最终通过自有会话 Ctrl-C 结束，已核对 PID 29580 不存在、18784 无监听，记录在 `fixture-stop-verification.json`；没有操作 ADB 转发或其他进程。

## 尚未验证

本报告证明本地两个变体构建与上述自动回归，不证明 0.5.0 最终 APK 的真机解码/FPS、AndroidKeyStore、后台服务/厂商省电/重启恢复、真实 MediaStore/SAF 提供器，以及浏览器与 Media 的完整真机往返。历史版本的用户播放成功反馈和安装结果不能替代本轮验收。配套 APK 静态协议/能力/DEX 复核由主任务另行汇总。
