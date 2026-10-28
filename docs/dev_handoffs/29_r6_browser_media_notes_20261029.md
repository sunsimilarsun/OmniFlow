# OmniFlow R6 · Browser → Media / Notes 解耦交接（2026-10-29）

> 代码分支：refactor/r6-browser-capability-handoff-20261029  
> 基线：refactor/r5-core-ports-dependency-closure-20261029 @ b4b4d7827d6d82210974e9c15f45cd74ee2fd4c4  
> 本文是 Browser 所有者的源码交接，不授权改 Core/Media/Notes 源文件。  
> **状态：Browser 侧直接编译依赖已清理；能力协议、真实 Split 构建/安装、全量回归尚未完成。**
> 未创建 PR、未运行 GitHub Actions、未修改 main/R5。所有 GitHub Actions 须获得用户对具体 SHA 的单次明确授权。

## 1. 事实基线与文件所有权

- main 核对时 SHA：ad958d2057d249be4ba738ac8f72ac4609b65bfb；R5 SHA：b4b4d7827d6d82210974e9c15f45cd74ee2fd4c4。
- 以 AGENTS.md、modules/catalog.json、modules/source_owners.json、docs/MODULE_BOUNDARIES_R4_20261029.md、
  docs/MODULE_REFACTOR_R5_CORE_20261029.md、docs/MODULE_REFACTOR_R5_PORTS_20261029.md、
  docs/BROWSER_SPLIT_INSTALL_P0_20261029.md 为依据。
- BrowserActivity.kt 为 Browser 独占生产文件；本轮不修改所有权文件、Core FeatureEntryPoints、Core OptionalFeaturePorts、
  Media 下载库、Notes 文件写入器和 Gradle/Flutter 公共 Host。
- Browser Split P0 已包含 BrowserSplitInstallPolicy + browser_split_release.py 等离线预检；**没有 Browser feature APK**，
  modules/catalog.json 中的 built_in / not_built 不应提前改为 installable。

## 2. 已改动的 Browser 源码

### Browser → Media

- BrowserActivity 不再 import Media3 Download，不直接调用 MediaOfflineDownloads、MediaPlaylistStore、
  MediaDownloadPresentation、MediaPlayerActivity::class.java 或 MediaDownloadsActivity::class.java。
- WebView 拦截/DOM 发现、MediaSniffer、MediaRequestContext、MediaProbeVerifier 仍在 Browser，
  deep probe 维持用户主动确认、无 Cookie、有限并发/线程生命周期。
- 明确的内部播放动作：通过 Core FeatureEntryPoints.MEDIA_PLAYER_ACTIVITY、
  ModuleBuildProfile、ModulePreferences 做可用性核验，显式组件 Intent 携带已限定的候选 URL、
  kind、title 和仅供可信同包 Media 组件使用的 Referer/User-Agent；
  播放器内部在 select() 时仍先检查 MediaOfflineDownloads 下载索引，精确 URL 已保存则复用，
  已完成则 strict offline；Browser 不再初始化下载库。
- 内部“下载/复用”动作目前**仅启动 Media 播放界面**，清晰告知用户仍需在 Media 内点击「下载」。
  这避免在没有 media.download 保存回执 Port 时谎称 Browser 已入队、已下载或已复用。
  原 Browser 一步发起 Media3 下载属于尚未恢复的 UX，Core/Media 接口补齐后需重新接通。
- 外部 MX Player/VLC 使用 R4 的 ExternalMediaRoutePolicy / ExternalMediaLauncher，始终要求显式确认。
  外部下载仅用 ACTION_SEND 分享原始 URL，提示 query 可能包含签名，**不发送** Cookie/Authorization、
  私有缓存、Referer 或 User-Agent，绝不把 chooser 成功当作下载完成。
- 不再引用 MediaDownloadsActivity 的实现类或其字符串类名。当前 Core 仅有 mediaResume，
  因此“查看下载管理”先明确提示限制，用户可打开**已有 Media 播放会话**，再自行进入 Media 的下载界面；
  无会话时不能列出下载库。待 Core 实现 media.library 后替换，不能将此过渡入口称为完整下载库。
- 对“同路径不同签名”的旧资源列表，原 Browser 使用 MediaOfflineDownloads.suggestCompletedByLocation。
  此实现已移出 Browser；暂由 Media 下载管理手动查找，**自动展示可能的旧版本尚未恢复**。
  旧版本绝不能仅凭路径相同自动复用。需要 Media-owned 的 media.savedCandidates 能力。

### Browser → Notes

- BrowserActivity 不再 import 或调用 FreshNoteCapture / DocumentsFailure。确认保存后，调用 R5 Core-owned
  OptionalFeaturePorts.notes(context).saveUserConfirmed(context, itemId, createdAt, title, rawText, webLink)。
- 仅 URL 保存：rawText 为 URL、webLink=true，Notes 自行生成规范 Markdown 链接体并写入 SAF。
  Reader 正文/选中文字：Browser 生成明确标识“摘录/用户所选文字，非完整网页归档”的 Markdown，
  webLink=false，由 Notes 的唯一文件写入器生成持久回执。没有影子 Room/下载/文件写入。
- 增加网页文字选择（window.getSelection，10,000 字符上限）和 Reader 面板「保存」，
  回调强制检查 tab/WebView、URL、navigationGeneration、captureRequestId 或 readerPanel。
- 写入中只允许一项请求，WRITE_UNCERTAIN/STATE_NOT_SAVED/PRIMARY_PENDING_CONFLICT 及通用失败
  不展示“保存成功”；相同标题、URL、正文与类型重新确认时复用相同 itemId/createdAt，
  成功后才清除待核对身份。
- Notes 未安装/停用时，经明确提示可选择 ACTION_SEND 分享标题、URL、正文/摘录给其他笔记 App；
  不传 Cookie、Authorization 或私有缓存；打开 chooser 不是接收端持久保存回执。

### Browser 业务范围

WebView、最多八标签、历史、收藏、Reader 正文提取、过滤规则和订阅、B08 用户 JS、
站点脚本启停、手势、底部操作栏、文件 DownloadManager 入口、HTML5 全屏、
前后台 onResume/onPause/onDestroy 未被本轮整体重写。静态源码存在不等于运行验收。

### Media 对 Browser 的反向依赖（交由 Media 所有者修复）

只读扫描 Media 所有者的 Kotlin 文件，发现以下**真实跨所有权依赖**：

- MediaOfflineDownloads.kt 引用 Browser-owned MediaSniffer 和 MediaRequestContext。
- MediaPlaylistStore.kt 引用 Browser-owned MediaSniffer 和 MediaRequestContext。
- MediaDownloadsActivity.kt 引用 Browser-owned MediaSniffer。

这不影响 Browser **不安装 Media** 的依赖方向，但会阻止预期的
Core+Media（不安装 Browser）完整隔离编译。Media 所有者应在自己的分支移除
这些反向静态依赖，或协调 Core 拥有最小无业务的媒体 URL/请求模型契约；
**本分支不迁移归属，也不修改 Media 实现**。独立安装前，Core 必须同时检验双向闭包。

## 3. Core 必需接口请求（不在 Browser 对话越权实现）

**P0 — Core-owned BrowserMediaPort（稳定版本契约，建议 Kotlin interface + allowlisted adapter）**

建议签名语义；具体名称需 Core/Media 双方冻结：

- media.play(Activity, MediaOpenRequest(url,kind,title,headers,playlistCandidates?), requestCode)
  -> LaunchReceipt(code=LAUNCHED/MODULE_NOT_INSTALLED/MODULE_DISABLED/MODULE_INCOMPATIBLE/INVALID_URL/START_FAILED)。
  Core 校验已签名/已启用/当前 installed split 并显式启动 Media；LaunchReceipt 不代表播放成功。
  Media 负责 URL 逐项验证及播放会话、列表 token、播放错误回执。
- media.download(Context, MediaSaveRequest(url,kind,sanitizedHeaders,clientRequestId))
  -> durable DownloadReceipt(code=STARTED/ALREADY_COMPLETE/ALREADY_DOWNLOADING/PAUSED/FAILED/BUSY/THROTTLED/
  NO_PERMISSION/REJECTED/UNCERTAIN, durableTaskId?)。只有 Media 成功验证下载索引或创建任务后才可报 STARTED；
  不可由 Browser Android 通知权限回调直接声称下载成功。请定义挂起、重试、恢复及进程死亡的查询 API。
- media.library(Activity) -> LaunchReceipt；把 Browser 中的 MediaDownloadsActivity 字符串移至 Core 受控实现。
- media.savedCandidates(Context, url, kind) -> List<SavedCandidate(id, title?, bytes, updatedAt, completed)>。
  同域名同路径只作为**候选**，不能当成同一视频；用户确认后通过 Media.cacheOnlyPlay(savedId)
  打开旧版本，必须禁止对新签名 URL 的隐式请求。
- Core 与 Media 协议对象不得引用 androidx.media3 或 Media 私有实现类型；header allowlist 必须限制
  为同源/可信内部用途，任何外部 chooser 或分享不得获得内部 HTTP 头。
- Provider 由 Core 受控 allowlist 延迟加载，仅用户执行具体媒体命令时创建；R8 @Keep、
  进程死亡、Activity 重建和错误码需回归。**不得**用任意下载 Dex/ClassLoader 注入取代签名模块。

**P0 — 安装状态**

当前 ModuleBuildProfile.installedIds 只读构建期 asset，无法反映已安装后注入的 Split；
需由 Core 在 PackageInstaller MODE_INHERIT_EXISTING 回执后，通过 PackageManager splitNames、
同签名/同 versionCode 验证、进程/类加载器刷新后才报告真实 installed。
Browser 在此之前不能宣称可从核心应用下载安装。请保留 BrowserSplitInstallPolicy 原有拒绝策略。

**P1 — Notes 结构化保存契约**

现有 RouterNoteCapturePort 足以保存链接/文字；如新增 notes.create，请保持
itemId/createdAt/title/URL/excerptKind 的幂等和 file-primary 提交回执，
保留 STATE_NOT_SAVED、WRITE_UNCERTAIN 等可恢复状态。不允许 Browser 自行写 Notes 私有目录。

## 4. 验证情况与待测矩阵

本轮基于 GitHub 上 R6 当前 BrowserActivity、Core FeatureEntryPoints/OptionalFeaturePorts、
MediaPlayerActivity 精确源码运行 18 项 JS 只读断言，结果 18/18 PASS：
Media3/Notes 编译引用消除、可选模块状态判断、Media 现有 extra 名称一致、
播放侧离线复用仍在 Media、外部分享不误报下载/保存、Notes 不确定回执保持原 ID、
Reader/选择文字的导航守卫、旧 Browser 能力源码仍存在。

新增 tools/test_r6_browser_handoff.py（14 个 source-boundary unittest），
**当前未在完整本地 checkout 运行**。
同时调整既有静态回归脚本，替换旧的 Browser→Media3 直接调用假设，
改为检查 Browser 能力交接 + Media 内部复用：
tools/verify_saved_media_reuse.py、tools/verify_media_b40b.py、
tools/verify_media_b3.py、tools/verify_media_b32b.py、
tools/verify_native_browser.py、tools/test_quality_pass_regressions.py。
这些脚本更新已提交，**尚未在完整生成 Host 上执行**；
既有 Media 实现、Core 生产源码及集成构建脚本未改。
单独使用 Kotlin 1.x 编译了等价的 Browser
Markdown payload 表达式，3 个纯函数断言通过；不代表 BrowserActivity 已 Kotlin/Android 编译。

针对全部 22 个 Browser-owned Kotlin 生产文件做跨业务类名只读扫描：除已在 R6 移除的旧 MediaDownloadsActivity 字符串外，未发现 Media/Notes/AI/Todo/Home/RSS/Actions 的直接业务类型引用候选；最终 BrowserActivity 不再出现该字符串。此扫描不代替 Kotlin 编译、import 解析或 PackageInstaller 验收。

必须在 Core + Browser + Media + Notes 实际构建闭包中测试：

| 组合 | 应验证行为 | 当前是否完成 |
| --- | --- | --- |
| Core + Browser（无 Media/Notes） | 正常 WebView/JS/Reader、嗅探/外部选择可用，未安装功能提示准确 | NOT_RUN（真机） |
| Core + Browser + Media | 媒体播放，已下载精确 URL 离线复用，下载权限、暂停/重启、旧签名候选 | PARTIAL（源码桥），NOT_RUN（真机） |
| Core + Browser + Notes | 仅链接/Reader/选中文字的文件回执、拒绝/不确定/权限失效、重复点击 | PARTIAL（源码桥），NOT_RUN（真机） |
| Core + Browser + Media + Notes | 并发多个 Tab/Reader/播放器切换和系统重启 | NOT_RUN（真机） |
| Core-only | 不含 Browser/Media/Notes 源/Manifest/资源的可安装、可启动 base APK | NOT_RUN（APK） |
| Core base + browser split | 已签名、版本匹配、真实安装与动态可用性 | NOT_RUN（Split 构建/安装） |

待运行：python3 -m unittest discover -s tools -p test_r6_browser_handoff.py -v；
tools/module_boundary_guard.py --profile core,browser --require-isolated；
Android Gradle JVM/Robolectric、Flutter analyze/test、Host bootstrap（Linux/Windows）、
signed APK/aapt/apksigner/splitName/PackageInstaller 和真机 WebView 生命周期。
无 Android SDK + Flutter 完整项目时不能把代码扫描替代 APK 验收。

## 5. 交付边界与明确风险

- 已有真实改动：native/android/BrowserActivity.kt；静态守卫：tools/test_r6_browser_handoff.py；
  对齐六项历史回归脚本（均限于 tools/）；本文：docs/dev_handoffs/29_r6_browser_media_notes_20261029.md。
- 尚未实现：Core media.download/media.library/media.savedCandidates Port；Browser 直接下载回执、
  原旧签名候选 UI、Media playlist token 共享；独立 Browser Android feature module 和安装 UI/构建。
- **反向兼容风险**：完整版仍需确认 MediaPlayerActivity 旧 extras/Activity result 可用，Media 模块才应
  根据当前 MediaOfflineDownloads 状态决定是否下载；Reader 存储格式需与 Notes adapter 校验。
- **行为风险**：Browser 无法推断外部 App 是否播放/下载/保存成功；任何 UI 文案不能声称成功。
- **隐私风险**：URL 本身可含签名，请在分享前由用户阅读确认；不上传 Cookie/Authorization/缓存。
- **未宣称完成**：Browser 独立构建、动态交付、Gradle/R8、Core-only APK、真机、全功能验收。

后续 Core/Media 完成 P0 协议后，Browser 所有者只改 Browser 源码替换兼容桥，
并由 Core 集成负责人在单独授权下执行 Split 构建与安装验收。
