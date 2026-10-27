# OmniFlow 2026-10-27 所有有效功能代码整合记录

状态：**源码已集成；完整编译、真机和升级验收尚未执行，绝不代表正式发布**。

## 基线与来源

- 基线 main：`58b453b263e39fb4abd04455c51e6a59cf858136`。
- 汇总分支：`integration/all-active-features-20261027`。
- 本轮功能聚合源码提交：`5b1f419efcda0eb094796ad4d90538e40db5db5e`。
- 来源 #60：含 #55 音频 UI、#56 B08 脚本、#57 B06 信息源、#58 B07 聊天、#59 B05 Room 核心。
- B05 唯一有效后继：#61 → #63 → #66 → #70（#70 最终源码已包含上游；没有重复 replay）。
- 其余新增：#62 Via 风格脚本、#65 Home 信息卡片、#67 Action Hub、#68 后台 MediaSession、#69 AI 来源追溯。
- #64 已标注 Superseded，未吸收；旧历史分支和原 PR 均保留。

## 跨模块冲突处理

逐文件三方合并，并保留双方方法/字段：

1. `native/android/BrowserActivity.kt`：保留 B05 Reader 采集和 B08 用户脚本安装/回退。
2. `native/android/MainActivity.kt`：并存 B06 Home 卡片快照、B09 ActionBridge、MEDIA-A2 会话 MethodChannel。
3. `lib/main.dart`：动作工作区导航与全局 mini 播放器视图并存。
4. `lib/src/content/content_library_page.dart`：B05 FTS/Anchor 与 B07 AI 处理入口并存。
5. `.github/workflows/android-apk.yml`：B08、B09、MEDIA-A2 的测试守卫共同保留。

聚合分支包含 6 个来源头作为 Git 祖先；合并过程中使用 fast-forward-only 更新工作分支引用，无强推或删除历史。

## 本轮已核对（仅源码结构，不等于通过编译）

- GitHub 对比：来源 #70/#62/#65/#67/#68/#69 的 head 均为聚合分支祖先（behind=0）。
- 关键共享文件已进行文本级三方合并及成对检查。
- `BrowserActivity.kt`、`MainActivity.kt`、`lib/main.dart` 的花括号/括号结构检查无明显不平衡；该检查不是 Kotlin/Dart 解析器。
- 检查 B05/脚本、B06 Home 快照、B09 ActionBridge、MediaSession 命令与 B07 AI 路由引用均存在。

## 严格保留的验收限制

本会话没有可执行的 Flutter、Android SDK 或已认证私有仓库的本地 Git 工作树，**未**运行：
- `flutter analyze`、`flutter test`；
- Gradle Kotlin/JUnit/Robolectric/Room v1→v2 实际迁移；
- `flutter build apk --debug` 和 APK 签名/校验；
- 同签名 `adb install -r`、真机、通知/音频焦点/脚本/WebView 行为；
- 用户凭据授权的真实 B06 API、B07 AI 全链路。

近期相关 Actions 的 Android Job 在 Runner 开始前失败（`steps=[]`），不能标记 CI 通过，也不能将其解释为已执行的源码编译失败。当前没有已核验可下载的本轮 APK 工件。

## 必须补验的门槛

1. 有 Flutter 3.35.7/Dart 3.9.2、JDK17、Android SDK 的环境先执行 PowerShell/Bash bootstrap 和所有 Host 守卫。
2. Flutter analyze/test、Python guards、Gradle testDebugUnitTest、Room schema 1→2 migration、Debug APK 完整通过。
3. 定向验证：外部分享 B05 保存→重启→FTS 中文搜回；B07 显式外发和摘要回连；B08 单站脚本/回退；B09 目标/确认/交接；B06 数据源→Home 快照；音频后台/系统媒体控制。
4. 同签名覆盖旧版，保留规则、RSS/已读/订阅、Widget、媒体下载索引、旧用户数据；禁止为通过测试卸载旧包或清数据。
5. CI Runner/账务恢复后核查实际步骤与 APK artifact，遵守 AGENTS.md 的 3 天保留政策。

用户于本轮明确要求“全部合并”；这项授权仅用于代码集成/主分支并入，不应被解释成以上未执行测试的通过证据、产品正式发布或完成 Android APK 交付。
