# OmniFlow R2 · 新文件工作区脱离旧 Room（2026-10-28）

> **状态：已提交到独立 R2 分支，未合入 PR / B10 / main，未执行 GitHub Actions。**
>
> 基线为 R1 `7d3a54dfda387966f723d2cd231eab3ed69893df`。分支 `refactor/r2-file-bridge-no-room-20261028` 目前**故意没有 PR**，因为基线工作流会在 PR 创建时自动启动 Actions，用户要求任何 Actions 均需逐次明确批准。

## 1. 架构变更

原链：`MainActivity → ContentBridge (旧 Room RPC + 兼管 DocumentsWorkspaceBridge) → DocumentsWorkspace → SAF`。

新链：`MainActivity → DocumentsWorkspaceBridge (只提供新的 Notes + S00) → DocumentsWorkspace → SAF`。

- 原生 `MainActivity` 不再导入或初始化 `ContentBridge`，工作区引擎销毁时直接关闭 `DocumentsWorkspaceBridge`。Router/Home 首帧不创建该服务。
- `DocumentsWorkspaceBridge` 的 `dev.omniflow/documents.v1` 通道、`chooseTree`、S00 核心文件端口、`createPrimaryNote/readPrimaryNote/listPrimaryNotes/searchPrimaryNotes/updatePrimaryNote` 保持可用；只在实际文件操作时创建单线程工作队列。所有旧 Room 导出、迁移、候选 commit、旧快照审阅 RPC 直接拒绝；不再以旧身份或数据格式兜底。
- 删除 `DocumentsWorkspace.groupPrepareFromNote` 对 Room 事务快照的依赖。保留新的 `Notes/Fresh` 文件生成/读取/校验链、SAF 授权及通用 S00 文件能力。
- `HomeFocusNativePublisher` 彻底取消旧 Room memo 的捕获/写回/数据库依赖，继续发布 Todo、提醒摘要。旧 `PINNED_MEMO` 卡暂不打开历史内容；未来由新的文件笔记生产者接通。

## 2. 已物理移除的旧数据库生产代码

- `native/android/content/ContentBridge.kt`
- `ContentDao.kt`、`ContentDatabase.kt`、`ContentEntities.kt`、`ContentRepository.kt`
- `S01LegacyNoteRoomSnapshot.kt`、`S02LegacyRoomSnapshot.kt`、`LegacyDataBoundary.kt`
- 四份 Room 直接相关的编译测试（旧 Group/Room Repository/S01/S02 快照）
- 旧 `patch_content_room_host.py` 和 B05 Room SQL/schema/迁移相关 Python 验证工具。

**非业务数据库不受此轮删除影响：** Todo 仍使用自己的 SQLite，Media3 的下载与缓存索引保留。部分过时的纯 Kotlin S01/S02 文件迁移编解码/审计工具仍在源码树中、尚未按新产品边界裁剪；它们不再通过新 Documents MethodChannel 暴露，也不再引入 Room 编译依赖。

## 3. Android Host 与升级后残留生成代码

- Windows/Linux Bootstrap 不再复制 `NativeContentSuggestions.kt`、旧 Room Home Memo 测试，也不再注入 `androidx.room` 与 KAPT。Robolectric + AndroidX Test Core 仍作为独立测试依赖；Junit、Media3 保持原有设置。
- `sync_content_sources.py` 对**仅此轮审计清单**的过时生成源允许退出，前提是原始 owned ledger 存在并且待删文件字节哈希与 ledger 完全一致。修改过的文件、不在清单里的文件、符号链接均拒绝删除。中断后再次运行可以完成剩余同步。
- `retire_content_room_host.py` 只精确匹配并移除由原 `patch_content_room_host.py` 注入的既定 Room/KAPT 插件与 Gradle 块。任何未知/篡改配置均拒绝继续构建；不清理私有数据库和 Documents 用户文件。
- 为了对已有生成 Host 进行哈希比对，旧 `native/android/NativeContentSuggestions.kt` 及原 `HomeFocusPublisherTest.kt` / `HomeFocusRecoveryTest.kt` 源文件暂留在源码仓库，**不再被 Bootstrap 编译或打包**。完成全量 Flutter/Gradle 验收后可以迁至历史目录或永久删除。

## 4. CI 使用规则

`AGENTS.md` 已更新为**没有用户明确同意不能使用 Actions**。本分支将 `.github/workflows/android-apk.yml` 改为仅 `workflow_dispatch`，不再包含 push/pull_request/schedule 自动触发器。**不能因为此分支已改工作流就直接创建 PR**：基准分支的旧工作流仍可能在 PR 事件时触发，故本轮不创建 PR、不合并、不运行或重试 Actions。

## 5. 已有与尚缺的验证

- **PASS：真实 GitHub blob `a528eb93cb5db956ebd13442e40248b150cc5675`**（`scripts/retire_content_room_host.py`）与本地 `git hash-object` 精确一致；对应测试 blob `44c570c06ca3eae8bc9877aa9d8bf32d2e1d14c6` 与本地完全一致。Python `unittest` **5/5 PASS**。
- **PASS：代码远端读取静态核查 39/39**（在本轮交接文档前对仓库当前 SHA 执行）：确认 8 份 Room 专属源码已删除、Documents 直接接线及懒创建、可用方法清单、Gradle 新旧路径、Robolectric、仅手动工作流、源文件同步引用清单。
- **已提交但未在完整工程执行**：`tools/test_r2_room_free_host.py`、`tools/test_content_host_sync.py` 新的安全退出用例、`native/android/test/HomeFocusFileFirstTest.kt` 和现有 Flutter/Android 回归。
- **NOT_RUN**：Flutter 3.35.7 analyze/test、Android Gradle/KAPT/JUnit/Robolectric、完整 Python 测试、APK、签名、真机 SAF/Provider/后台与覆盖升级。不能把 Kotlin/静态源码检查当作已构建可用的 Android APK。

## 6. 下一轮第一步 / 风险

1. 具备 Flutter / Android SDK 的本地环境：对本分支固定 SHA 执行 `flutter pub get`、`bootstrap`、`flutter analyze`、`flutter test`、`python -m unittest discover -s tools`、`:app:testDebugUnitTest` 与 debug APK 构建；逐项修复实际编译和联动问题。不要未经用户同意调用 GitHub Actions。
2. 真机测试三个核心闭环：**新文件笔记 → Android SAF 授权 → 创建/编辑/重启检索**；**Browser Reader/系统分享 → 新 Notes**；**Todo/提醒/Home 摘要**；确认禁用 Browser 不影响其他模块。
3. 基于实际可达引用进一步删除未用的旧 `ContentClient` UI、纯 S01/S02 迁移编解码/文档/测试。精简历史代码不得删掉新的外部文件校验、冲突保护、备份恢复所必需的通用实现。
4. 在明确批准前不创建 R2 PR、不合并 B10/main、不进行云构建。

**完成口径：** R2 代码候选已解除新文件工作区与 Room 的运行时/Gradle编译依赖；尚不能称为完成全工程构建和真机验收。
