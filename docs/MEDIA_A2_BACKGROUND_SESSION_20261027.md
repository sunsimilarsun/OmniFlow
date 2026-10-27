# MEDIA-A2 后台音频与跨工作区会话接续记录（2026-10-27）

## 事实基线

- `main`：`58b453b263e39fb4abd04455c51e6a59cf858136`。
- 依赖集成：Draft PR #60，`integration/b05-b08-audio-20261027` @ `11f13e800d8286613be783f6bd0fa57af77a115f`。
- 本任务：`feature/audio-background-session-20261027`，Draft PR #68，stacked 到 PR #60。
- 复用 PR #55 的 v0.13 Media3 播放 UI、`PlaybackSessionOwner`、`MediaPlaylistStore`、PiP、缓存与下载身份，不建立第二套播放器、SimpleCache 或下载器。
- PR #61 同期修改 `router_settings_page.dart`、`info_cards_page.dart`、`BrowserActivity.kt`；本任务不修改这三处。共享接线限定为 `MainActivity.kt`、`lib/main.dart`、Host patch 和 CI，供集成负责人串行审查。
- 仓库当前没有任务书提到的 `OmniFlow_Roadmap_Replan_20261027.md` 或 v0.14 HTML；已核对现有 `docs/ROADMAP.md`、B03/媒体交付/strict-offline/缓存复用文档，不声称核过缺失文件。

## 已实现源码

1. `MediaPlaybackService : MediaSessionService` 持有唯一 `PlaybackSessionOwner/ExoPlayer`；Activity、Flutter 工作区和系统媒体控制均通过 `MediaController` 操作同一会话。
2. 固定兼容工程已有 Media3 1.9.4：使用该版本支持的同步 `MediaSession.Callback.onConnect`，不使用 1.11 才增加的 `onConnectAsync`，不升级整套 Media3。
3. OmniFlow 自身 Controller 才能使用 SELECT/队列/定时/停止等私有 SessionCommand；非本包且非 trusted Controller 被拒绝。trusted 系统媒体 Controller 仅开放当前媒体的 play/pause、seek 与必要只读状态，不能 SET/CHANGE MediaItem，也不能注入 URL。
4. 系统 MediaSession 的恢复 PendingIntent 只携带 `EXTRA_RESUME_SESSION`；媒体 URL、Referer、User-Agent 不写入 PendingIntent、通知或 Flutter snapshot。
5. 公共 snapshot schema v1 提供 `sessionId`、`generation`、稳定 `mediaRef`、安全标题、`positionMs`、`durationMs`、`seekable`、传输/队列状态。若标题本身是 HTTP(S) URL，会降级为域名/通用媒体名，避免间接泄露完整签名 URL。
6. 音频队列自动续播、循环和定时暂停移入服务。自动切下一首仍先查询现有 `MediaOfflineDownloads` 身份；已完成资源 strict-offline，已有任务复用原缓存，索引失败或 BUSY 时暂停并报错，不偷偷回源、不新建下载。
7. `MediaPlayerActivity` 改为 Controller UI。普通后台仅暂停视频；音频关闭/离开播放器页面后继续由服务播放。Activity 销毁只释放 Controller，不释放服务 Player。
8. 用户显式「停止播放会话」与「关闭播放器页面」分离：停止命令等待服务 `SessionResult.SUCCESS` 后才关闭 UI，并清空 Player MediaItems 以结束系统会话；不会暂停、删除或重建下载任务。
9. Activity/process 恢复会保存并传回 `wantsPlay`；原会话处于暂停时不会因为新 Controller 为空而自动播放。尚未实现跨进程持久的历史断点 UI。
10. 唯一 Player 开启音频焦点管理、`setHandleAudioBecomingNoisy(true)` 和 `C.WAKE_MODE_LOCAL`；Host patch 幂等保证 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`、`WAKE_LOCK`。
11. Flutter Host 只在 `MediaPlaybackRuntime.currentWire()` 已存在真实会话时才建立 Controller；无会话 snapshot 查询不会创建媒体服务、播放器或网络任务。
12. Flutter 根容器增加独立 mini slot：无会话时零尺寸，有会话时显示真实标题、进度、倍速、上一首/播放暂停/下一首；不用 Overlay/系统悬浮窗。上一首/下一首会等待自定义 SessionCommand 的真实 `SessionResult` 后才向 Flutter 回成功。
13. 点击 mini 或系统媒体通知恢复完整播放器时复用当前服务 Player，不重新 prepare 当前 URL。
14. Bash/PowerShell 继续共用 `scripts/patch_player_host.py`；它同步服务源、private mediaPlayback Service 声明与 `media3-session:1.9.4`，保持两个 Host 生成路径一致。

## 接口变化

- 无 B05 Room schema/内容语义变化。
- 新增进程内只读 `MediaPlaybackRuntime` 投影；它不是第二个持久事实源。
- Flutter MethodChannel 新增：
  - `getMediaSessionSnapshot`
  - `mediaSessionCommand`（仅 play/pause、有限 seek、previous/next）
  - `openMediaSession`
- B10 可直接复用 snapshot 中的 `sessionId/generation/mediaRef/positionMs/seekable/title`，显式 seek 通过有限命令执行；不暴露原始 URL/请求头。

## 检查与证据

- 当前 HEAD 直接读取远端分支源码执行 25 项结构断言：唯一 Player、wake/noisy、Media3 1.9.4 API、Controller 权限、public snapshot 隔离、严格离线队列复用、停止/恢复语义、真实队列回执、Host 权限/依赖、Bash/PowerShell 共用 patch、Flutter mini 非 Overlay、旧 B3/B4 守卫迁移：**PASS**。
- 已对 AndroidX Media3 1.9.4 源码核对 `MediaSession.Callback.onConnect`、`AcceptedResultBuilder(session)`、`MediaController.releaseFuture`、`sendCustomCommand`、Player command 常量与 `ExoPlayer.setWakeMode` 的实际 API。
- 新增 `tools/test_media_background_session.py` 与 `test/media_mini_player_test.dart`；同步更新 B3/B4 旧生命周期守卫，避免把「Activity 直接持有 Player」误当成新合同。
- Actions 已由 Draft PR 自动触发，但当前观察到的 android job 在任何 step 前直接 failure（`steps=null`、`logs_url=null`），profile skipped；因此没有实际执行 Python/Flutter/Kotlin/Gradle/Debug build。这是 CI 执行环境阻塞，不能据此说源码通过或失败。
- 当前连接环境没有 Flutter/Android SDK，也没有可访问的既有本地 worktree；本轮通过独立远端分支隔离提交，没有 reset/clean/stash/覆盖任何原工作树。因而没有本地 Gradle/Widget/Debug APK 通过声明。

## 仍需设备/构建验收

- Actions/本地 SDK 实际执行：Python guards、Flutter analyze/test、Android unit test、Debug build。
- 真机：锁屏/通知栏播放暂停与 seek、蓝牙/耳机媒体键、audio focus 丢失恢复、耳机断开 noisy、屏幕关闭后的长时间播放、系统后台限制与服务回收。
- 音频 → 当前 Info/Settings Flutter 工作区 → mini → 同一完整会话；PR #61/B07 接入同一根容器后再覆盖内容库/AI 页面，不修改它们各自的公共文件。
- Activity 重建、队列末尾、单曲/列表循环、定时暂停、显式停止、进程回收。
- strict-offline 飞行模式不回退网络、边播边下与退出页面后下载互不停止、已下载资源不重复请求。
- 视频/PiP 既有行为回归。
- 跨进程持久的历史断点展示尚未实现；即使后续增加，也必须默认不自动恢复播放。
- Home 仍按任务书作为独立接线；本 PR 不让 Router/Home 首帧启动 Flutter/Media3/网络。

## 2026-10-27 接续优化：安全、竞态与资源控制

本轮沿原 `feature/audio-background-session-20261027` 分支和 Draft PR #68 增量修改，不新建同功能 PR，也不修改 PR #61 的三个页面文件。

- **外部控制器数据边界：** 可信的第三方/系统控制器不再获得 `COMMAND_GET_CURRENT_MEDIA_ITEM` 或 `COMMAND_GET_TIMELINE`，避免读取携带签名 URL 的 `MediaItem.localConfiguration`；保留有限播放、当前 seek 和安全媒体元数据。
- **选源—队列原子性：** `ARG_PLAYLIST_TOKEN` 随 SELECT 进入 Service；Activity 恢复只读本地列表，不再异步发独立 ATTACH，使前一资源的列表不覆盖新资源。队列加载仍受代际检查保护。
- **不重复启动：** Activity 重新接入同一活跃 `mediaRef` 且满足离线约束时，直接复用 Service 会话，不重复 prepare/网络请求。只有 Bundle 而没有活跃 Session 的冷进程恢复默认 `wantsPlay=false`。
- **真实 UI 回执：** SELECT 现在返回 `ListenableFuture<SessionResult>`；Activity 只有收到 `RESULT_SUCCESS` 才提交标题/下载观察目标。失败保留原状态和明确错误。
- **真实下一首回执：** 之前异步索引查询一启动就回成功。现在下一首/上一首的结果在索引核对与新资源接受后才完成；并发新命令、显式停止、服务销毁都会使旧请求失败，8 秒内未完成的查询超时并暂停，避免永久悬挂。
- **准备期间暂停：** `PlaybackSessionOwner` 在异步 preparing 期间也接受来自 `MediaController`、音频焦点/noisy 的 `playWhenReady` 变化，防止准备完成时旧播放意图把用户暂停撤销。
- **生命周期：** Service 销毁前标记 `destroyed` 并使异步队列失效，禁止结束后重新发布幽灵快照；MediaSession 先于 ExoPlayer release。Flutter 端控制器缓存以 `sessionId` 识别，销毁/换代时使待处理 MethodChannel 命令得到失败回执而不永久挂起。
- **轻量 mini：** `getMediaSessionSnapshot` 只读进程内状态，不因轮询绑定 Controller。snapshot 带 `isAudio`，视频不会出现音频 mini。只有前台正在播放的音频按 1 秒轮询，无/暂停会话按 5 秒轮询；后台停止计时，连续 3 次读取失败撤销过期 mini，恢复后仍可重新出现。播放器准备期间不使用较慢 Controller 状态覆盖 Service 的准备/错误快照。

**验证事实：** 已核对 GitHub 远端 HEAD 的优化调用链与结构断言；新增/扩充了 `tools/test_media_background_session.py` 和 `test/media_mini_player_test.dart`。这不等同于 Python unittest、Flutter widget、Kotlin/Gradle 或真机运行通过。CI 若仍在分配 Runner 前失败（0 steps），继续保持 Draft，不提供 APK 交付结论。

- **状态展示补充：** mini 的图标依据用户 `wantsPlay` 意图而非瞬时 `playing`，缓冲/等待焦点时可立即按暂停；副标题显示 Service 的真实准备、缓冲、暂停与错误信息，避免「实际在等待却显示播放键」。
- **真实队列超时与结果：** `ACTION_STEP_QUEUE` 返回的 `ListenableFuture` 由 `SettableFuture` 在服务完成下载索引核对与切换后结算；后台查询 8 秒超时则暂停并返回错误，不再把「已发起 IO」冒充「已经切换」。停止/服务销毁会取消待决队列请求并清理 deadline。
- **本轮验证边界补充：** 从 PR #68 当前远端工作树读取 11 个 Kotlin/Dart 文件，完成括号和代码块定界的静态平衡检查；该检查不解析 Kotlin/Dart 类型，也不能替代 Flutter analyze/Gradle 编译。新增缓冲中暂停、连续三次读取错误恢复及视频会话不显示音频 mini 的 Widget 测试源码，仍待真实执行。

**仍需优先真机验收：** 系统锁屏界面的元数据是否在限制 `GET_CURRENT_MEDIA_ITEM` 后正常显示；音频准备过程中暂停与拔耳机；连续切歌/停止服务/8 秒超时；同 URL 返回播放器不重开流；后台回到 Flutter mini；严格离线与旧下载独立性。

## 集成顺序

1. 先审查本 PR 的媒体内核提交。
2. 再单独审查共享接线：`MainActivity.kt`、`lib/main.dart`、`scripts/patch_player_host.py`、workflow。
3. PR #61 合入同一集成树后，mini 根 slot 可直接覆盖其内容页面；B07 的 AI 页面需由其既定 Workspace 接线进入同一 Flutter 根。
4. 构建与设备门禁有真实结果前保持 Draft，不合并 main、不删除 PR #55/#60/#61 或其他功能分支。
