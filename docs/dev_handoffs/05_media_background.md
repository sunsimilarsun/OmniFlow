# 05 MEDIA-A3 后台媒体可靠性与 B10 时间点接口 · 接续记录

更新时间：2026-10-27 13:17（Asia/Shanghai，UTC+08:00）

## 1. 开工基线、状态与独立分支

- 本轮读取的 `main` HEAD：`76fd7bce232cd368e1d223a244f20cdaa72783ac`（2026-10-27，含 PR #71 与后续本地构建修复提交）。
- 独立开发分支：`feature/r2-media-acceptance-20261027`，从上述 main 精确创建；未修改 main、旧功能分支或公共集成分支。
- 独立 Draft PR：[#77](https://github.com/sunsimilarsun/OmniFlow/pull/77)，目标 `main`，未经授权不合并。
- 本轮已推送功能代码和测试提交：`6d67c2282f5bb31d5e4f5e147460d5561f3f1c24`。
- 以前的 MEDIA-A2 PR #68 已关闭；PR #71 源码合并进入 main；旧 MEDIA-A2 分支未重新回放。
- 开工时远端尚无 `docs/dev_handoffs/05_media_background.md`，本记录为该模块第一份。
- 状态四分法：**已有 MEDIA-A2 真实服务/Controller/mini 源码：是；本轮 matched-seek 接入原生 Service、Host 和 Flutter Gateway：是；纯 Kotlin 策略 smoke：通过（62 项）；完整 Android 构建及实机：未验证。**

## 2. 本轮首个可交付切片：B10 安全时间点跳转

从现有 `MediaPlaybackService`、唯一 `PlaybackSessionOwner`/ExoPlayer、已有 Media3 Controller 继续开发，**没有新建播放器、SimpleCache、下载器或悬浮窗**。

1. `MediaPlaybackRuntime.currentWire()` 继续提供不含源 URL/headers/Cookie 的有限快照：`sessionId`、`generation`、`mediaRef`、`positionMs`、`durationMs`、`seekable` 及已有 UI 状态。
2. **generation 语义修正**：从“每次进度/状态发布递增”调整为“媒体选择 epoch”。Service 显式重选（包括同一资源重选）、自动/手动队列换源及显式停止会使旧 epoch 失效；1 秒位置发布不改变 epoch。新 Service 另有随机 `sessionId`，进程重启不会复用旧会话身份。已检查 Flutter mini 采用单飞轮询，允许同 epoch 的更新。
3. 私有 MediaSession 命令 `ACTION_SEEK_TO_MATCHED` 在 **Service 主线程**上核对预期 `sessionId`、`mediaRef`、`generation` 与实时选择、实际 `currentMediaItem.mediaId`、媒体已完成准备、可 seek、有效时长和非负目标位置；验证失败返回非成功 `SessionResult`，不修改 Player。目标超出有效时长则钳制至媒体时长。
4. `MainActivity` 经原有 `mediaSessionCommand` 的 `seek_to_checked` 动作调用 `PlaybackSessionClient.seekToMatched`，等待真实 SessionResult 后回执；仍受当前进程/私有 Controller 权限约束。
5. Flutter `MediaSessionGateway.seekToSnapshot(snapshot, positionMs)` 传送最小身份字段与位置；保留旧 `command` 接口以避免 mini 回归。**B10 时间点跳转必须走 checked 方法，不要直接调用 legacy `seek_to`**。
6. 未改动 Media3 依赖、Android Manifest、Host 同步脚本、B05/B10 schema、下载索引、缓存与用户偏好；未增加进程冷启动时的媒体初始化。

### 本轮变更文件

| 文件 | 变更内容 |
| --- | --- |
| `native/android/MediaPlaybackService.kt` | 选择 epoch、私有 checked-seek 命令、Service 原子校验、Controller 调用及公开快照 |
| `native/android/PlaybackUiState.kt` | 可独立编译的 `MediaSeekPolicy.targetPosition` |
| `native/android/MainActivity.kt` | Flutter Host checked-seek 参数与回执 |
| `lib/src/media/media_session_bridge.dart` | B10 可用的 `seekToSnapshot` API |
| `native/android/test/PlaybackUiContractChecks.kt` | 12 项精确身份、准备状态和边界策略测试 |
| `native/android/test/PlaybackUiContractTest.kt` | 纯策略预期检查计数 50 → 62 |
| `test/media_mini_player_test.dart` | Dart bounded channel arguments 用例及 Gateway fake 对齐 |
| `tools/test_media_background_session.py` | 接线与 epoch 结构守卫（增加但本轮未在完整 checkout 运行） |

## 3. 实际执行及证据边界

- **通过（确实执行）**：在独立临时目录中运行仓库既有 `tools/run_player_contract_smoke.py --root <verified-subtree>`。Kotlin 1.9.0 / OpenJDK 21.0.12.1，结果 `PASS: 62 pure Kotlin player checks; not Android UI/PiP tests`。其中新增 12 个 MEDIA-A3 seek 策略边界用例。
- **输入来源完整性**：本地执行的 `native/android/PlaybackUiState.kt` Git blob `c2d575f5162b011be56365f8979206938924bcff`，`native/android/test/PlaybackUiContractChecks.kt` Git blob `fa2834f6ade9851b551c47265417a485ac3684c9`，`tools/run_player_contract_smoke.py` Git blob `4f55985f47caf1efe630ec3c1356ee527434dbb9`，均与远端功能提交的文件哈希一致。测试仅覆盖可独立运行的纯 Kotlin 文件，不能替代 Android/Media3 编译。
- **通过（仅静态）**：直接从 GitHub 已推送提交抓取文件，执行 16 项源码集成断言，覆盖 private command、Service 内部身份核对、generation 不随 tick 增长、Flutter Host 回执、Dart 字段约束以及测试存在性。这不是项目的 Python unittest 运行，也不证明 API 编译。
- **通过（远端提交核验）**：基线与功能提交的 GitHub compare 为 `ahead_by=1, behind_by=0`，仅上述 8 个文件改变。
- **未执行**：全量 `python3 -m unittest discover -s tools -p test_media_background_session.py -v`、`flutter analyze --no-fatal-infos`、`flutter test test/media_mini_player_test.dart`、`cd android && ./gradlew :app:testDebugUnitTest --no-daemon`、`flutter build apk --debug`。本次环境缺少已认证的完整本地私有仓库工作树、Flutter SDK 及 Android SDK；不能将远端 CI 的任何 Runner 启动前失败当作这些测试的实际结果。
- **未执行**：实体设备/系统版本上的蓝牙、有线耳机拔出、audio focus、通知/锁屏、长时间后台及服务回收、普通视频/PiP、8 秒队列超时、连续切歌、严格离线飞行模式、旧下载复用与用户数据覆盖升级。因此 **MEDIA-A3 整体尚未实机验收**。

## 4. 风险、协作冲突与回退方式

- `MediaPlaybackService.kt`、`MainActivity.kt`、`lib/src/media/media_session_bridge.dart` 属于媒体/Flutter Host 共享接线；总控合并 #77 前，应核对这三个文件是否被后续 B10/其他任务改动。仅移植 checked seek 的局部差异，不以旧版本整文件覆盖。
- 公开 `generation` 含义发生兼容性变化：将其视为选择身份，不再用它衡量播放位置是否刷新。进度请读新 `positionMs`。B10 接口调用侧须使用快照 identity 全量校验，并处理过期请求被拒。
- 旧 `seek_to` 保留兼容，未升级为强校验；用户明确持有时间点快照的场景必须使用 `seekToSnapshot`，否则无法获得跨曲目保护。
- 新 Controller 命令仅完成源码接线，Media3 1.9.4 原生编译/真机自定义命令结果仍需要验证；任何应用层异常不得当作已经完成 seek。
- 没有数据迁移、没有下载/缓存格式变化。若设备回归失败，保留功能分支和 Git 历史，在本 PR 修复/回退该局部提交；不要 reset/clean 或删除用户数据。

## 5. 下一轮第一步（可直接执行）

1. 在有真实私有仓库检出、Flutter 3.35.7、JDK 17、Android SDK 的独立工作树中，先核查 PR #77 HEAD 与最新 main、`AGENTS.md` 及 B10 冲突；执行 `bash scripts/bootstrap.sh` 和 `python3 -m unittest discover -s tools -p test_media_background_session.py -v`。
2. 执行 `python3 tools/run_player_contract_smoke.py`、`flutter test test/media_mini_player_test.dart`、`cd android && ./gradlew :app:testDebugUnitTest --no-daemon`；若出现编译错误，优先修复 checked-seek 具体 API 不匹配，不绕过测试。
3. 上述通过后编译 Debug APK，在 Android 设备按 MEDIA-A3 第一切片验收：A 曲目保存时间点 → 连续切到 B 曲目 → 用 A 的旧 identity 请求 seek 必须拒绝且 B 的位置不动；相同 A identity 有效 seek 必须可达，随后检查通知、耳机拔出、后台限制与严格离线。记录实际设备型号、Android 版本与操作证据。

**本交接文件最终提交 SHA 在 PR #77 和本轮回复报告，不在文件中自引用。**
