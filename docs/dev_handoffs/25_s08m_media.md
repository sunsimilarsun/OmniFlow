# 25 · S08M Media 开放播放列表 / 下载任务只读投影交接

**日期：**2026-10-27。**阶段：B1 source-only（G1 候选，非 SAF 迁移）**。本文件记录真实 S08M 源码更改与阻塞，不将网页 Demo、静态检查或 Media3 request-started 作为功能验收。

## 1. 源码与 GitHub 基线

- 仓库：`sunsimilarsun/OmniFlow`
- `main`：`ad958d2057d249be4ba738ac8f72ac4609b65bfb`（本轮创建分支时）。
- 已读取 `AGENTS.md`、S00 Draft [#92](https://github.com/sunsimilarsun/OmniFlow/pull/92) HEAD `11847d45a1a4201cd6adee4d9385c1fbf640ba25`、S01 Draft #93 HEAD `424de40f8c669c5c9e4f885c0d1b7c85f6b6e346`、Demo Draft #94、Batch B 前置契约 Draft [#95](https://github.com/sunsimilarsun/OmniFlow/pull/95) HEAD `a46894a83b364cd4255e5d08376c0ce1833efa88`。
- 独立分支：`feature/batch-b-s08m-media-open-data-20261027`；本轮 Draft [PR #96](https://github.com/sunsimilarsun/OmniFlow/pull/96) → `main`。
- 源码切片最后提交（交接前）：`d1f3745b174b14514a6f689876a39922bcf66fe1`。交接文件提交后的分支 HEAD 以 GitHub PR 实时 SHA 为准；不锁死该 SHA。
- 从 GitHub 确认没有打开的 S08M 同范围 PR/分支；未修改 main、S00/S01/95 分支，也未取用它们作为代码基线。

## 2. 本轮修改文件（独立 owner）

| 文件 | 有效内容 |
| --- | --- |
| `native/android/MediaPortableManifest.kt` | `omniflow.media.playlists.v1`、`Media/playlists.json` 逻辑路径；播放列表 ID/条目 ID、源 module+nativeId、用户条目顺序、标题/时长、章节、字幕文件引用、音频锚点/可选 Note 引用的限额 JSON 编解码与字段白名单；`reference_only` 覆盖计数 |
| `native/android/MediaTaskProjection.kt` | 仅接收 Media3 `Download` 或真实源提取出的状态；`media3:<SHA256-request-id>`、queued/active/paused/complete/failed/transitioning、真实进度/可用动作到无 URI wire DTO |
| `lib/src/media/portable_media_task.dart` | B10 可消费的有限 Task Center DTO；精确白名单、动作、源 ID、进度/失败字段校验 |
| `native/android/test/MediaPortableManifestTest.kt` | roundtrip、重复媒体来源但不同逻辑项、URL/header 去除、路径/哈希/章节、S03 部分覆盖测试源码 |
| `native/android/test/MediaTaskProjectionTest.kt` | Media3 队列/活动/暂停/失败/完成/重建、未知 HLS 长度、仅下载动作、无原始 URL wire 测试源码 |
| `test/media_portable_task_test.dart` | Flutter wire 正反解析、signed URL/Cookie/非法任务操作/进度测试源码 |
| `docs/dev_handoffs/25_s08m_media.md` | 本事实交接 |

## 3. 现有系统仍是权威

- `MediaOfflineDownloads.kt` 保持 Media3 `DownloadManager/DownloadIndex/SimpleCache` 单一下载事实。`DownloadTaskProjection.kt` 已经从 live manager 读取并有限轮询本地索引；`MediaOfflineDownloads.listSource/scanList` 已支持多任务索引读取。新 `MediaTaskProjection` 只是将这些 `Download` 对象映射成 *只读数据*，不重新监听/启动/保存、无备用下载数据库。
- `MediaPlaylistStore.kt` 的私有快照有效期约一小时，按 URL SHA-256 唯一化，不是正式用户永久播放列表。`fromTransientItem` 接受调用者提供的逻辑 entry ID，保留来源 `media + nativeId`；不自行伪造永久 playlist ID。真正持久的用户播放列表仍待 B2 文件接线。
- Media3 内部任务身份是原始完整 URL 的 SHA-256；签名 URL 变化后不能根据 host/path 自动合并任务、复用 cache 或判断媒体一致性。完整 signed URL 和持久 request headers 继续留在现有私有运行层。
- 暂不读取 SAF，也不修改任何旧下载索引、缓存块、播放会话、原始数据库/用户文件。

## 4. 开放数据策略与失败语义

- 导出仅限用户显式选择的播放列表业务元数据；原始来源 URL 不符合政策时只输出 `source.type=unavailable`，**不**剥除签名参数拼造另一条 URL。公开链接候选必须由用户批准且通过保守 HTTPS、无 query/userinfo/fragment、无可疑 token 路径与非内网 host 的筛查；URI 结构筛查**不能单独证明 URL 无任何隐藏凭据**，B2 仍需实际用户确认。
- 可移植用户媒体文件仅允许 S00 授权树中的相对路径 `Media/Files/…`；字幕文件引用只允许 `Media/Subtitles/…`，带字节长度与完整 SHA-256。B1 的 fileRef 只是引用，不是文件实际存在/SAF 用户授权/读回校验的证据。
- Media3 缓存 chunks、DownloadIndex、原 DownloadRequest、Cookie、Authorization、User-Agent、Referer、带 signed query 的 URL 和 Header 不写入 manifest。标题包含疑似 URL/认证信息时回退通用安全名称；不允许未知格式和额外 JSON 字段。
- `coverage.dataState=reference_only` 不宣称 S03 `complete`。即使没有 missingSource 也不能因文件引用存在就称已复制媒体文件；S03 需标记媒体运行缓存未纳入、实际授权文件未回读的部分为 `partial`，而不是误报原始用户数据丢失。
- 若 Provider 不支持安全提交、授权撤销、文件缺失/改写、源版本不一致、checksum 对不上或有竞态：B2 必须拒绝“已导出”回执、保留当前缓存/旧状态和用户草稿，不能覆盖另一版。当前没有物理 export writer，也不会报告这些动作已经发生。
- Subtitle/chapters/anchors 目前**仅可表示与恢复元数据引用**；不包含真实字幕抓取、音频笔记编辑/同步功能。linkedNote 只是跨模块引用，B2/S03 应检查关系端点。
- `stop playback` = 媒体会话结束而不删除/暂停下载；`pause download` = Media3 stopReason 保留已下载 cache chunks；`remove download` 具有删除数据后果，只允许现有 UI 二次确认，不作为新投影默认动作。
- 边存边播仍使用旧 SharedCache/Media3：只有 Index 明确完成才可 strict offline，未知 HLS 总量只展示真实字节、不猜下载完成百分比；失败 retry、断网与跨进程恢复按旧 Media3 状态，不靠新 JSON 重放任务。

## 5. 检查事实与明确未运行

**实际执行（不是编译）：**

- GitHub 读回本轮六个 Kotlin/Dart 源码及测试文件；源码分隔符扫描均为 balanced；15/15 条静态合同检查，包括查询参数拒绝、头信息不写 manifest、拒绝未知 schema/路径注入、Media3 源映射、任务动作白名单、测试用例存在。
- 检查仓库 `scripts/bootstrap.sh` 和 `scripts/bootstrap.ps1`：两者显式列举媒体 Kotlin 与 JUnit 文件复制条目，**没有**新增 S08M Kotlin 文件的 Host 同步行。按 Batch B 共享写锁，本 B1 不能直接编辑两套脚本，必须在 B10 由唯一构建 owner 加最小源映射并执行全平台检查。
- 无新的共享文件修改；GitHub PR #96 是独立 Draft。

**NOT RUN（不能视为 PASS）：** Flutter analyze/test、Kotlin/JUnit、Gradle/Room、Bash/PowerShell Host bootstrap、APK/CI 编译、设备/SAF 授权撤销与导出回读、实际 HLS/MP4、后台下载/断网/跨进程恢复、迁移、完整或部分备份恢复。

## 6. 迁移阶段（G0–G5）

| Gate | 本模块真实状态 | 备注 |
| --- | --- | --- |
| G0 源清单 | SOURCE_REVIEWED | Media3 manager/index、playlist TTL、私有 header、既有 UI 与接口已读 |
| G1 codec | SOURCE_ONLY | 新 codec/DTO 和正反测试源码已提交；Host 尚未同步、测试未执行 |
| G2 SAF staging | BLOCKED | 待 S00 授权、Provider 安全写和 checksum readback 契约 |
| G3 file authority | BLOCKED | 无旧/新 playlist cutover；Media3 永远不是可移植文件权威 |
| G4 真实 UI/任务中心 | NOT_WIRED | 现有 Player/Downloads UI 不变，统一 B10 TaskCenter 未接线 |
| G5 集中运行验收 | NOT_RUN | Kotlin/Flutter/SAF/APK/真机均后置 |

**Authority：** `legacy_authority`（现有私有 Media3 / transient playlist）；`file_primary` = 不成立。没有 `staged`/`verified`/`activation_pending`/`complete` 物理文件回执。

## 7. 按 owner 划分的下一步

1. **S00 owner** 在 PR #92 冻结安全的授权树 `Media/` 逻辑目录、`stageImmutable/commit/readback` 或实际等价接口、Provider unsupported/permission_lost/conflict 回执；严格禁止把文件名/DocumentId 当业务 ID。
2. **S08M owner 的 B2** 在 S00 可用后：接用户明确选择且授权的业务 playlist/staged file、真实读回 SHA、完整 source revision 对账与断权限失败、必要的重建来源引用；不要写 Media3 DownloadIndex、不要触碰旧 cache 并保留 partial 业务标志。
3. **B10 唯一 owner**：在 `bootstrap.sh` / `bootstrap.ps1` 加 `MediaPortableManifest.kt`、`MediaTaskProjection.kt` 与两份 Kotlin JUnit 测试源的**精确复制条目**；集成运行时只从现有 `MediaOfflineDownloads.listSource(context)`（主 Looper 快照）→ `scanList`（IO worker）→ `MediaTaskProjection.fromDownloads`（只读）提供系统任务中心数据，不能在 Router 首帧加载 index。播放暂停与下载控制分别走现有服务 API，执行前再校验权限/存储和任务状态，不把可显示动作当已执行。
4. **S03/B10/S09**：将 `reference_only` 正确映射备份 `partial`，任务中心显式区分 queued/active/paused/complete/failed；容量管理只读已存在的字节，不另建任务库。
5. **最终集中测试**：按 Batch B `MIGRATION_ACCEPTANCE.md` G5 用真实 Android Provider、Flutter/Gradle/APK、后台/HLS/签名 URL 和升级实验记录结果；未运行不得宣称验收。

**本轮第一剩余动作：**在 S00 文件契约明确之后，为 S08M 新建不覆盖旧资源的 SAF staging adapter，提供基于真实文件 checksum 的导出/失败回执；若 S00 尚未冻结，优先协调 B10 两套 Host 源文件复制映射，不能本模块抢改构建脚本。
