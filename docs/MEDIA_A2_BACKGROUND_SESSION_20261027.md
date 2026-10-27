# MEDIA-A2 后台音频与跨工作区会话接续记录（2026-10-27）

## 基线与协作边界

- 当前 `main`: `58b453b263e39fb4abd04455c51e6a59cf858136`。
- 依赖集成：Draft PR #60，`integration/b05-b08-audio-20261027` @ `11f13e800d8286613be783f6bd0fa57af77a115f`。
- 本任务分支：`feature/audio-background-session-20261027`，stacked 到 PR #60。
- 复用：PR #55 的 v0.13 Media3 播放 UI、`PlaybackSessionOwner`、`MediaPlaylistStore`、缓存/下载身份、PiP。
- PR #61 同期修改 `router_settings_page.dart`、`info_cards_page.dart`、`BrowserActivity.kt`；本任务不修改这三处。公共接线限制在 `MainActivity.kt`、`lib/main.dart`、Host patch 与 CI。
- 本文只记录本分支事实，不替 PR #60/#61 或设备验收背书。

## 本分支实现

1. 新增 `MediaPlaybackService : MediaSessionService`，服务持有唯一 `PlaybackSessionOwner/ExoPlayer`；Activity、Flutter 和系统媒体控制通过 `MediaController` 操作同一会话。
2. URL、Referer、User-Agent 等选源参数只通过本包控制器可用的自定义 SessionCommand 传入；公开 snapshot 不包含 URL。
3. 系统媒体通知/锁屏控制使用 MediaSession 默认路径；通知点击只携带 `EXTRA_RESUME_SESSION`，恢复既有会话，不重新传 URL。
4. 音频队列自动续播、循环和定时暂停移入服务。自动切下一首仍先核对现有下载索引；已完成资源使用 strict offline，索引失败/资源 BUSY 时暂停，不自动回源。
5. `MediaPlayerActivity` 改为 MediaController UI。普通后台仅暂停视频；音频离开 Activity 后继续由服务播放。Activity 销毁只释放控制器，不释放服务 Player。
6. Flutter Host 新增只读有界 snapshot、有限传输命令、恢复完整播放器三类桥接。无 session 时查询不会连接/启动 Media3 服务。
7. Flutter 根容器新增独立 mini slot；无会话时为零尺寸，有会话时显示真实标题/进度/倍速/队列按钮，不使用系统悬浮窗或 Overlay。
8. Host patch 同时为 Bash/PowerShell bootstrap 注入 `media3-session:1.9.4`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK` 与 private `MediaPlaybackService`；不升级现有 Media3 版本。
9. B10 可读取的 snapshot schema v1：`sessionId`、`generation`、稳定 `mediaRef`、`positionMs`、`durationMs`、`seekable`、标题与基础传输/队列状态；显式 seek 仍通过有限桥接执行。

## 自动检查

新增：

- `tools/test_media_background_session.py`：唯一 Player、会话私有命令边界、公开 snapshot 不泄露 URL、后台队列沿用下载身份、Activity 后台语义、Host patch 幂等与不安全声明拒绝。
- `test/media_mini_player_test.dart`：无会话零占位、真实 snapshot 展示、mini 控制与恢复动作。
- Actions 工作流新增 MEDIA-A2 Python guard；原有 Android unit test、`flutter analyze`、`flutter test` 与 Debug build 继续作为 CI 门禁。

当前会话环境没有 Flutter/Android SDK，因此本地不能宣称上述 Gradle/Widget/Debug build 已通过。Draft PR 创建后以 Actions 的真实步骤结果为准。

## 设备验收仍需覆盖

- 真机锁屏/通知栏播放暂停、耳机/蓝牙媒体键、音频焦点丢失与恢复、拔耳机 noisy。
- 音频播放后切入 Info/AI（以及 PR #61 集成后的内容库）工作区，mini 进度/倍速/队列一致；点击 mini 回到同一 session。
- Activity 重建、暂停后切工作区、队列末尾、单曲/列表循环、定时暂停。
- 严格离线不回退网络，边播边下与退出页面后下载互不停止、已下载资源不重复请求。
- Android 后台限制/前台服务失败与系统回收。
- 视频/PiP 既有行为回归。

## 集成注意

- 先审查本分支的 `MainActivity.kt`、`lib/main.dart`、`scripts/patch_player_host.py`；这些属于共享接线。
- PR #61 合入同一集成树后，根级 mini 会自然覆盖其内容库页面，不需要修改 PR #61 的三个共享页面文件。
- 不合并 main、不删除 PR #55/#60/#61 或其他工作分支；设备与 CI 门禁通过前保持 Draft。
