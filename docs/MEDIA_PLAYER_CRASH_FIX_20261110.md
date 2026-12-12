# Media 播放闪退修复（2026-11-10）

独立 Media **0.4.1-dev / versionCode 6** 已完成本地 Debug 与 R8 优化 Benchmark 构建。源提交 `c5c77a781b78f1ef2aa2f08b7e571c2dab072ae3`，分支 `codex/media-player-crash-fix-20261110`，基线 `a32611ad214e4a043766cc6154c984ee69d99451`。本报告为构建后单独提交的文档；没有 push、PR、合 main 或 GitHub Actions。

## 已确认的闪退与修复

Android 12 / API 31 真机旧版 Media 0.4.0（code 5）的四次一致 fatal 日志，经旧 APK 的 R8 mapping 还原，指向 `ConnectionPool.evictAll → MediaTrialHttp.close:77 → AndroidEngine.close:148 → MediaTrialPlayerOwner.failure:87 → onPlayerError:126`。TLS 关闭可能写入 `close_notify`；旧实现直接在主线程的播放失败回调中关闭连接池，抛出 `NetworkOnMainThreadException`，并非整页资源受保护、PlayerView 初始化或候选索引导致。

证据保留在 `D:/Android/Builds/OmniFlow-player-hotfix-device-20261110/crash-before.txt` 与 `crash-before-retraced.txt`。这些日志证明旧版根因，不等同于新版真实网站播放成功。

- `MediaTrialHttp.close` 将取消请求、清空连接池和关闭专用 dispatcher 放入受控 IO 清理队列。立即标记会话关闭，后续请求在连接前拒绝；重复关闭只提交一次。
- 在创建传输前预留容量，最多 16 个会话、2 个清理工作线程；没有调用者线程执行的回退。清理结束释放容量，空闲线程自行超时退出。初始化失败也释放预留容量。
- 没有放宽 StrictMode，也没有更改公网地址、禁止 HTTPS 降级、同源上下文、跨域清除凭据或内存会话边界。
- V1 下载任务已经提交，但后续播放/任务页启动失败时，保留 accepted/reused 与原 taskId，明确提示“任务已保存……无需重复提交”。没有既有失败原因时返回 `PLAYBACK_UNAVAILABLE`；已有 TASK_PAUSED/TASK_FAILED 保留。配套 Browser 修复负责显示该回执。

## 验证范围

| 变体 | JUnit | Lint |
|---|---|---|
| Debug | 198 通过，0 失败 / 0 错误 / 0 跳过 | 0 错误，91 警告 |
| Benchmark | 198 通过，0 失败 / 0 错误 / 0 跳过 | 0 错误，91 警告 |

- 新增 API 24/35 的真实默认 ExoPlayer + PlayerView Activity 测试，没有替换为 fake engine；验证创建、附着、暂停、生命周期清理和暂停后不切候选。
- 真实 OkHttp 活跃连接在开启网络 StrictMode 的主线程发起关闭，检查取消监听发生在非主线程、关闭幂等、执行器关闭及关闭后不能继续请求；另验证清理容量上限和释放。
- 新增保存后启动异常的任务/回执/可见反馈回归。定向 MediaTrial 与 Handoff 生命周期测试先行通过 36 项；上表是随后两个变体分别执行的全量结果。
- Python HTTP 夹具测试 8 项、构建脚本契约测试 5 项通过；5 个实际 HTTP 集成用例在两个变体均通过，无跳过。它们覆盖渐进 MP4、HLS、DASH、音视频轨道选择与离线合并导出等原有路径，不证明任意网站一定可下载。
- Benchmark 的 `minifyEnabled` 与资源裁剪启用；本地组装、APK 元数据与签名校验通过。单元测试使用未压缩测试类，不能代替优化 APK 的手机运行验收。
- 构建前后 122 个输入逐文件一致，指纹 `ed00cb3814a3886e61d5ed4dba16c86ab2bc66d65fd19493d9c434a43c65d678`；40 个 native 源与生成目录逐字节一致。APK 证书 SHA-256 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713` 与旧版相同；包名 `dev.omniflow.media`，minSdk 24 / targetSdk 36。

首次全量尝试误用了另一个本地服务端口，198 项中 5 个 HTTP 夹具因 404 失败，未生成成功交付报告。该失败日志 `build-debug-final.log` 保留；随后使用独立 18779 夹具服务重新完整执行，成功证据为 `build-debug-corrected.log` 与 `build-benchmark-final.log`。没有把失败轮次计入通过数，也没有通过跳过夹具或抑制 Lint 凑结果。

## 本地 APK 与证据

目录：`D:/Android/Builds/OmniFlow-media-player-fix-20261110`。

- `OmniFlow-Media-0.4.1-dev-benchmark.apk`：2212552 字节；SHA-256 `95773e1a7c1678b2654403d98d9205e0f378859a7207a217d8cec995470ed735`。
- `OmniFlow-Media-0.4.1-dev-debug.apk`：8908320 字节；SHA-256 `16b4f3098a0dff06ff411173aa13f5d9f2ce26097026030e9de441382e3d432d`。

`build-info.json`、两变体 `apk-report.json`、JUnit XML、Lint XML/TXT/HTML、签名、badging、Benchmark R8 mapping、构建日志和输入清单均在该目录。旧 0.4.0 目录与证据保留。

本报告的自动验证是本地构建和 JVM/Robolectric/HTTP 夹具结果。API 31 手机已安装同源码的 Debug 候选，用户反馈 **不再闪退，但直接试播仍失败**；Browser 复制和提示正常。播放失败仍需按设备错误日志继续定位，不能把闪退消失写成播放成功。新版实际网页播放、自动候选切换、边下边播和两 APK 互操作的完整手动验收，以单独的设备日志和用户反馈为准。FPS、真实 SAF 导出、OEM 进程/重启行为和生产签名未在本轮验收。
