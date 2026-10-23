# OmniFlow P0 代码审查与优化复盘（2026-10-23）

基线：`sunsimilarsun/OmniFlow` 的 [Draft PR #34](https://github.com/sunsimilarsun/OmniFlow/pull/34)，不属于已发布主线。审查范围：媒体缓存及下载索引、播放器、HLS 安全头、Router 启动边界、Windows bootstrap、Android CI 和静态检查。此文档不宣称完整 APK 构建或真机已通过。

## 优先级结论

| 级别 | 发现与证据 | 本轮处理 | 验收状态 |
| --- | --- | --- | --- |
| **P0，数据可见性** | `MediaOfflineDownloads.all()` 原来最多读入 **cursor 前 100 条**，然后按 `updateTimeMs` 排序。超过 100 条时未读到的较新任务不会显示。 | 改为扫描完整游标，保留当前 active 任务并在内存中选择更新时间最新的 100 条；原有 UI 100 条容量不扩大。 | 已改代码，待真实数据库/Android 单测。 |
| **P0，旧资源误遗漏** | `suggestCompletedByLocation` 原来调用被截断的 `all()`，因此已完成且相同原始路径的旧签名版本可能被漏掉，导致用户以为未保存。 | 完成状态专用 `getDownloads(Download.STATE_COMPLETED)` 游标，逐条核对来源、原始路径、Query 是否不同及媒体类型，最终最多给出 6 个 **人工确认**候选。 | 已改代码，待真机真实媒体验收。 |
| **P0，Windows 编码** | 用户本地记录：JDK/Flutter/Python/Node 已可运行，但 `bootstrap.ps1` 在语法解析时出现中文乱码和未闭合字符串。源文件原先为无 BOM UTF-8。 | 已加 UTF-8 BOM、运行前 PowerShell parser 校验、单独进程退出码传播与回归测试。 | 仓库 blob 已核对有 BOM；待用户本地重跑。 |
| **P0，构建阻塞** | GitHub [Actions #249](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39879194402) 的最小 runner_probe 与 Android Job 均零步骤失败。 | 已通过 [Issue #31](https://github.com/sunsimilarsun/OmniFlow/issues/31) 跟踪 Runner/账号/预算权限问题；Windows 本地脚本可替代构建。 | **未恢复**。 |
| **P0，开发环境** | 用户 `flutter doctor -v` 的 Android toolchain 为 `Unable to locate Android SDK`；Visual Studio 缺失只是 Windows desktop 提示。 | 文档说明安装 Android SDK 平台、platform-tools、command-line tools 并设置 `flutter config --android-sdk`。 | SDK 尚待用户确认安装。 |
| **P1，下载管理流畅度** | `MediaDownloadsActivity.redraw()` 约每 1.8 秒同步调用 `libraryBytes()`、`all()` 并重建视图；Media3 文档提醒 `getDownloads` 数据库游标可能较慢。 | 暂不在未编译状态下贸然移动 DownloadManager 跨线程（Media3 对所属 Looper 有要求）。下一轮将把数据库/磁盘读取放入可取消的独立线程、保留主线程 UI 与 DownloadManager 访问约束。 | **未优化，重点待办**。 |
| **P1，播放器生命周期** | `MediaPlayerActivity` 在普通 `Thread` 中准备 cache source，回调前检查 `isFinishing/isDestroyed`；缺少显式取消标记或共享后台 executor。 | 后续统一线程生命周期和释放路径，须在设备切换前后台及横竖屏时测试；不在本轮改动。 | 待办。 |
| **P1，启动指标** | Router 原生入口设计并未引用 MediaOfflineDownloads，但首帧/进程启动真实 P50/P90 缺样本。 | 保留媒体仅用户操作后初始化；不宣称毫秒级优化效果。 | 真机基准待办。 |

## 本轮具体代码变更

- 新增 `native/android/MediaRecentItems.kt`：优先队列保留最新 K 项，空间复杂度 **O(K)**、扫描复杂度 **O(N log K)**，输入游标原始顺序不会影响选择结果。
- `native/android/MediaOfflineDownloads.kt`：保留 `DownloadManager.currentDownloads`（防止未写入 Index 的任务消失），扫描所有其他持久任务后选择 UI 最近 100 条；候选查找不再复用 UI 的 100 条截断结果，而是独立遍历已完成记录并挑选最近 6 个。
- 新增 `native/android/test/MediaRecentItemsTest.kt`：包含 150 条旧序、乱序与相同时间戳、容量 0/1 和无效容量 4 类回归测试。Windows/Linux bootstrap 均会复制进 Gradle 测试目录。
- `tools/verify_saved_media_reuse.py`：调整已完成状态的结构断言，防止因旧字符串条件误报失败；保留不同签名 URL 必须人工确认的安全限制。
- `scripts/verify_p0_local.ps1`：启用子进程 `PYTHONUTF8=1`，避免 Windows 本地编码影响 UTF-8 Kotlin/脚本读取。
- 完全没有改动用户下载目录名称 `media_downloads_v1`、Media3 Index 表、任务 Stable ID、设备已安装的应用或 Router 冷启动加载逻辑。

## 已验证 / 尚未验证

- **已核对**：分支文件实存、跨平台 bootstrap 接入、代码结构断言不再检查被替换的旧语句；纯 Kotlin `MediaRecentItems` 与独立 JVM 冒烟驱动通过了 4 项边界断言。这里的 JVM 冒烟验证不是 Android Gradle JUnit。
- **未验证**：Flutter analyze/test、全部 Kotlin JUnit、Android Debug/Profile APK、真实旧下载库升级、Android 历史签名签名 URL 回归、超过 100 条真实索引性能、不同 OEM/Android 版本。
- **明确约束**：`DownloadIndex.getDownloads()` 仍由当前 UI 路径同步读取，本轮修的是**选择正确性**，不是数据库查询线程/刷新性能；扫描全集在库很大时可能增加延迟。须单独性能整改后再验收。

## 建议下一步（保持当前单 App 架构）

1. Windows `D:\Documents\git\OmniFlow`：`git pull --ff-only`；配置 Android SDK；运行 `scripts/verify_p0_local.ps1`，按**首条真实错误**继续修复。
2. Android 环境可用后：先跑 Kotlin/JVM 和 Flutter/analyze，再构建 Debug；用相同包名和签名的 APK 对已有下载数据做覆盖升级（**不卸载、不清除应用数据**）。
3. 优化 `MediaDownloadsActivity` 的后台数据库读取和小范围差量更新；测量下载库分别为 10、100、1000 条时页面响应，避免无意义地 1.8 秒重建全部视图。
4. CI Runner 恢复并全量通过后，复核 #26/#27/#28 堆叠提交与 PR #34，才可解除 Draft 和合并。
