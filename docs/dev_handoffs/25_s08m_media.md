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


---

## 8. 2026-10-28 · B1 接续：v2 编解码、损坏输入防护与 S00 接口前检

**事实基线：**最新 `main` 仍为 `ad958d2057d249be4ba738ac8f72ac4609b65bfb`；原 S08M Draft PR #96 的本轮起始 HEAD 为 `9686b33a44eac4fe8eeb9f68f42ea0c7975ccc87`。已重新读取 `AGENTS.md`、`docs/batch_b/README.md`、`STORAGE_CONTRACT.md`、`MODULE_OWNERSHIP.md`、`task_manifest.v1.json`、`MIGRATION_ACCEPTANCE.md` 和本交接。S00 Draft PR #92 已推进到 `1a673d93d9ead43de9cbfed732804cebe72c2a65`，但开放文件 Authority/Provider 并发接口仍非冻结契约。S03 PR #103 已负责备份清单，S09 PR #99 已负责状态/回执展示；本模块不再实现一套备份或存储状态机。

### B1 本轮有效源码变化

| S08M 自有文件 | 完成的源码能力（均待运行验证） |
| --- | --- |
| `native/android/MediaPortableManifest.kt` | 当前**写出** `omniflow.media.playlists.v2`，可读取旧 B1 `omniflow.media.playlists.v1`；v1→v2 保留 playlist/item 原 ID、顺序、media source、duration、chapters/subtitles/anchors/note ref；历史缺失 revision/hash 为 null，绝不杜撰。v2 新增 playlist revision/sourceHash，跨模块来源 `{module,nativeId,kind?,revision?,contentHash?}`。未知 schema/字段拒绝 |
| `native/android/MediaPortableJsonGuard.kt` | Android org.json 解析**前**严格检查重复对象 key（含 unicode 转义后的别名）、截断语法、嵌套深度与恶意数字，防止后键覆盖身份和 hash |
| `native/android/MediaPortablePreflight.kt` | 纯函数 `plan(payload, SourceAudit, ProviderAudit, explicitUserConsent)`，拒绝来源修订变化/快照不完整、授权撤销、只读/不支持 Provider、目标未知/同名不同哈希；只生成候选和失败回执，不写 SAF |
| `native/android/test/MediaPortableManifestV2Test.kt` | v1 兼容/v2 无损 roundtrip、大整数、非法 UTF-8、孤立代理项、未知版本、来源修订缺配对 |
| `native/android/test/MediaPortableJsonGuardTest.kt` | 顶层/深层重复键、转义别名、截断、多余 JSON、异常数字/深度 |
| `native/android/test/MediaPortablePreflightTest.kt` | 用户授权、来源过时、数据数量不闭合、同 hash 待回读、不同 hash 冲突、恶意签名 URL 无内容回显 |
| `native/android/test/MediaPortableManifestTest.kt` | 复用真实 URL→Media3 ID、全局 entry ID 不冲突、同路径大小写/哈希/字节长度冲突、非法字幕扩展名、零长文件 |
| `test/media_portable_task_test.dart` | 错误状态/版本字段、多余 Cookie/签名地址、非法进度与伪造操作的反例 |

原有 `MediaTaskProjection.kt` 与 `lib/src/media/portable_media_task.dart` 继续复用，不新建下载 Task 库。播放会话 stop 与下载 pause/resume/retry 彼此独立，不能由任务列表声明“已完成操作”。现有 `MediaOfflineDownloads.kt`、`DownloadTaskProjection.kt`、`MediaPlaylistStore.kt`、Media3 服务均未修改。

**新格式：** `Media/playlists.json` 对应 `schema=omniflow.media.playlists.v2`；每条播放列表为 `{id,title,revision?,sourceHash?,items[]}`；条目字段仍为 `{id,sourceRef,mediaKind,title,durationMs?,source,chapters[],subtitles[],anchors[]}`。`source` 仅为 `unavailable`、经人工批准/保守 HTTPS 筛查的 `public_url`，或 `workspace_file` + `{path,sha256,lengthBytes}`。字幕文件只允许 `Media/Subtitles/`，用户自行授权媒体只允许 `Media/Files/`。**这些文件引用并非读取过的 SAF 文件，也非媒体已经被包含在备份中的证明。**敏感 URL/query/Cookie/Header、Media3 chunks、DownloadIndex 依然不得导出。

**无损与冲突边界：**legacy v1 没有源 revision/hash 的元数据，升级仍为 null，不能据此取得 `file_primary`。同一真实媒体 source ID 可用**不同条目 ID**重复放入列表并保留顺序；同一条目 ID 跨列表重复或多个文件引用指向大小写同名但哈希/长度不一致的路径，则**拒绝为冲突**。既有恶意/不兼容文件保持原样，不删除、不静默去重或改名。整数解析不经 Double 四舍五入；坏 UTF-8/BOM/重复字段不能降级“猜测可恢复”。

### B2 依赖 S00 的 Storage API（目标接口，**非目前已接线接口**）

| 步骤 | S00 owner 需提供 | S08M 传入或消费 | 必须明确的错误/回执 |
| --- | --- | --- | --- |
| 1. 授权检查 | `grantStatus / capabilities` | 用户当次 SAF tree、`Media/` 子目录可读写/创建/rename 能力 | `PERMISSION_LOST / READ_ONLY / UNSUPPORTED / UNCHECKED`；旧授权不得复用为新 tree |
| 2. Head 检查 | `inspectHead / readVerified` | `Media/playlists.json`、预期旧 head hash/revision、最多 512 KiB | `ABSENT / PRESENT(sha256)/ UNCHECKED`，必须区分外部编辑与 Provider 不支持并发 |
| 3. 安全候选 staging | `stageImmutable` | **完整 v2 UTF-8 bytes**、sha256、业务 `nativeId`、可信 source snapshot revision/hash、幂等 key、用户显式确认 | 真正 byte length + hash readback；错误不覆盖既有文件或旧缓存 |
| 4. 提交并恢复 | `commitHead / reconcileOrReportConflict` | 旧 head/generation + 候选 hash + 最新 source revision/hash | crash recovery、幂等/重启可独立读、外部编辑冲突保留两边 |
| 5. 用户文件 | `readAuthorizedFile / verifyReadBack` | 被选择的 `Media/Files/`、`Media/Subtitles/` 相对路径、长度/完整 hash/显式授权 | 缺文件、撤权、readback 失败均为 `partial/conflict`，绝不把 Media3 缓存当用户资源 |
| 6. 状态下游 | `StorageStatus / MigrationReceipt` | `module=media`、`nativeId`、`sourceRevision`、`sourceHash`、`destinationLogicalPath`、`destinationHash`、`fileFormatVersion=v2` | 真实 `authorityState`、`checkedAt`、`lastErrorCode`；B10 映射为 S03 `moduleId=s08m` 与 S09 已有 DTO |

`MediaPortablePreflight.Plan` 中 `canRequestS00Stage=true` **仅**代表可把候选交给 S00；从不意味着已落盘或可主读。B1 `receipt.authorityState` 恒为 `legacy_authority`、`checkedAt=null`，即便目标已存在且 hash 相等，也仅返回 `S08M_SAME_HEAD_NEEDS_READBACK`，不自行声明 `verified`。

**B1 返回码：** `S08M_READY_FOR_S00`（仅候选）、`S08M_INVALID_MANIFEST`、`S08M_SOURCE_UNVERIFIED`、`S08M_SOURCE_STALE`、`S08M_SOURCE_INCOMPLETE`、`S08M_CONSENT_REQUIRED`、`S08M_GRANT_UNCHECKED`、`S08M_PERMISSION_LOST`、`S08M_READ_ONLY`、`S08M_UNSUPPORTED_PROVIDER`、`S08M_HEAD_UNCHECKED`、`S08M_DESTINATION_CONFLICT`、`S08M_SAME_HEAD_NEEDS_READBACK`。S00 实际回执代码和 Domain map 由 B10 集成时明确对接，不另写通用 Storage Engine。

### 已执行 / NOT RUN / 风险

- **已执行：**GitHub source、PR、Batch B 合同及 S03/S09 数据模型核对；本轮源码从 GitHub 远端回读；Kotlin/Dart 分隔符静态配对、字段/边界与限制路径静态核对。一次静态审查发现的 HTTPS host 条件括号错误已提交修复。这些**不是**编译/测试执行证据。
- **NOT RUN：**Kotlin/JUnit、Flutter/Dart analyze/test、Android Gradle、Room/主分支 Android Host bootstrap、APK、实际 SAF provider 权限/读回、用户二进制媒体导出、MP4/HLS 后台/离线/断网/进程恢复、备份与恢复实测。按用户约定 S00–S09 与 B10 代码完成后统一验收。
- **当前 G0：SOURCE_REVIEWED；G1：SOURCE_ONLY；G2/G3：BLOCKED；G4：NOT_WIRED；G5：NOT_RUN。**权威仍为旧 Media3/临时播放快照，并无 `staged/verified/file_primary` 物理文件证据。
- **风险 A：**主线 `MediaPlaylistStore` 是一小时短期临时播放选择，不支持可靠的永久用户库全量 source revision/一致性快照。`SourceAudit` 的 source revision/hash/count/relationClosed 必须来自以后 B2 真实一致性来源，不能从 UI 页数或 token 伪造。
- **风险 B：**只允许保守公开 URL 启发式，不能形式化证明不存在自定义签名路径、受限 DRM 或非法共享；需要用户明确授权/版权审查。导出缓存块和 signed URI 永久排除。
- **风险 C：**旧 v1 若存在全库重复逻辑 entry ID / 冲突大小写 path / 零长度伪文件，本版会 fail-closed；只保留旧字节与冲突，不静默修改。来源节点 `b05` note 与 Backup `s08m` 的关系映射需 S03/B10 处理。
- **风险 D：**现有 `scripts/bootstrap.sh`、`scripts/bootstrap.ps1` 采用显式 Kotlin 生产/单测源码复制；B10 需为本轮新增 `MediaPortableJsonGuard.kt`、`MediaPortablePreflight.kt` 及三份新 JUnit 文件补入复制表，并保留上一轮 `MediaPortableManifest.kt`、`MediaTaskProjection.kt` 和两份测试复制需求。Host JVM `org.json` 是否有可运行实现须经构建 owner 验证，缺失时由其协调测试依赖；本模块不修改受保护构建文件。

**下一轮第一步：**B10 在自己的集成分支补齐 Bash/PowerShell Host 精确映射；同时 S00 owner 明确 Media SAF staged-file/readback/commit 接口。若 S00 仍未冻结，S08M 可继续做不访问 SAF 的媒体文件白名单与跨模块引用闭包测试；不可擅自接线 MainActivity/Media3 或宣称迁移完成。
