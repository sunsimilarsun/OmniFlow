# Batch03 / Batch04 GitHub 整合候选

日期：2026-10-26。固定父提交：`80abf2e1a4c3c1f2a57f7aa21b4ce89b28dc99e5`。
目标开发分支：`integration/batch03-04-v012-20261026`。不直接合并 main。

## 范围与来源

本次按用户要求，把已交付的 Batch03 Player 与 Batch04 Home 增量源代码发布到 GitHub 开发分支。正式源码、生成式 Host、测试以及功能对照一起提交，不只上传孤立源码对象。原 ZIP 的两份批次实施记录保留为历史记录，其中“未推送”等表述指对应 ZIP 交付时刻；当前发布状态以本提交、PR 和本整合记录为准。

基线为已上传且由用户报告本地构建/测试成功的 Batch02。未读取用户电脑未上传修改，不覆盖它们。main、Batch02 构建分支和历史分支不改写。现有 Kotlin 编译修正、邮箱退出、RSS、规则和媒体持久缓存实现保留。

按顺序应用 B03、B04 的上下文修改，涉及的原文件字节先核对 Git blob。两份 bootstrap 和功能对照的交叉修改同时保留；PowerShell 的 UTF-8 BOM 保留。历史媒体断言只迁移到新的 owner/projection，不删除缓存隔离、安全和退出不取消下载的约束。

## 本次重新执行

| 检查 | 实际结果 |
|---|---|
| Player Host 与源代码契约 | 36 项 Python 通过 |
| Home 源代码契约 | 34 项 Python 通过 |
| Home Host 行为 | 21 项 Python 通过 |
| 播放策略 | 50 个纯 Kotlin 场景编译运行通过 |
| Home 布局/手势/事务策略 | 83 个纯 Kotlin 场景编译运行通过 |
| Bash bootstrap 语法 | `bash -n` 通过 |
| Flutter / Android Gradle / PowerShell 调用链 / APK | 本环境未执行 |
| PiP / Widget / 覆盖升级 / 原生截图 | 本环境未执行 |

重跑发生在按固定源文件重建的局部工作目录，不冒称完整 Android 工程回归。91 项 Python 与133个纯 Kotlin 场景不是224项设备测试；原批次的语法解析与应用器检查不重复计入本次数量。

## 合入前门槛

使用既有本地 Flutter 3.35.7、JDK17 和 Android SDK，检查真实工作树差异后运行 pub get、bootstrap、Flutter 分析/测试、全部适用 Python 检查、Gradle JVM 和 Debug APK。应用器模式已被正常 Git 提交替代，不再对已包含本提交的工作树重复应用旧 ZIP。

设备验证按已商定的交互版节点集中，不要求重复测试无关站点；新增 Player/PiP、Widget 绑定及 Home v1→v2 保留属于必要定向回归。不能用旧 Batch02 的构建成功替代本提交的新构建。

本次不改 `MediaOfflineDownloads.kt`、`MediaDownloadService.kt`、`MediaPlaybackCache.kt` 或缓存身份；不新增后台音频服务。没有虚构 APK、Actions 工件、Codex 额度、内容库或 AI 可用状态。后续推进 B05 内容库时保持单独提交和明确未完成范围。
