# OmniFlow

> **2026-10-28 B10 B2候选验证**：Router AI审阅/聊天预填与Router/Browser共享来源标签已接入候选；Flutter666项、Android/JUnit387项、Python354项（另8项跳过）及15静态守卫通过，本地Debug APK和签名核验通过。候选尚未合入main；Actions受账户限制，真机验收按用户安排稍后进行。当前状态见[B2验证记录](docs/B10_B2_INTEGRATION_AND_TESTING_20261028.md)与[路线图](docs/ROADMAP.md)。以下旧日期记录按其历史范围使用。

Android 轻量交互与信息整理助手。原生 Router 连接用户指定 App，按需打开内置浏览器、媒体、RSS 和信息卡片；可选原生 Home 提供应用、Widgets 和本地摘要。

> **2026-10-27 全功能开发集成**：已经汇合 B05 Room/分享/全文检索、B06 信息源与 Home 快照、B07 AI 聊天与来源追溯、B08 Via 风格用户脚本、B09 Action Hub、Media3 后台音频与迷你播放器等候选实现。**本地 Debug APK 已成功构建；全套自动测试、Room 迁移及真机验收尚未通过，仍为测试候选。** 详见 [本地构建记录](docs/LOCAL_BUILD_20261027.md)与[全功能集成记录](docs/ALL_ACTIVE_FEATURES_MERGE_20261027.md)。

## 历史 Batch02 开发快照（以下不是现阶段最终实现状态）

> **Batch02 累积源码候选，2026-10-26（v0.12 搜索／浏览器切片）。** 当前产品范围取消独立邮箱。不提供 Gmail/Outlook 授权、读取、撰写或发送，也不转用外部邮箱 App 代替该业务。新代码的 Flutter/Android 构建、真实安全存储和覆盖升级仍需在既有本地环境执行；历史验收不能作为本候选的新证据。详见 [R00 说明](docs/R00_MAIL_RETIREMENT_20261026.md)与[本批入口契约](docs/BATCH01_ROUTER_WORKSPACE_20261026.md)。

## 保留的功能

| 模块 | 实现范围与边界 |
| --- | --- |
| Router | 唯一 Kotlin 搜索入口；规则、指定目标路由、本机查询、分享/选中文字、来源栏和按需 IME；失败不自动换 App |
| Browser | WebView 多标签、历史、HTML5 全屏、网页下载、Adblock 订阅和正文提取；底栏／搜索覆盖层／菜单与手势已写候选；未完成原生构建与视觉验收 |
| Media | 嗅探、Media3、HLS、持久下载、离线缓存、暂停/恢复/重试、精确 URL 复用、签名变化人工确认、空间保护及统计；R00 不改缓存身份 |
| RSS / 信息卡片 | RSS/Atom、文件夹、已读、过滤、OPML、Browser Reader、公开 HTTPS 卡片、安全请求和有界缓存；v1 配置不变 |
| Home | 可选 HOME、多页面、网格、应用抽屉与第三方 Widget；首页只读取本地 RSS 摘要，不主动进行网络同步 |
| 后续 | 收集箱、检索、备份、信息源 2.0、AI；真实 Codex 自动额度仍为研究，不显示虚构数据 |

## v0.12 对齐进度

本批以 `OmniFlow_UI_Demo_v0.12_Floating_Search.html` 为最新交互基准，取代旧 v0.8 与 Batch01 相冲突的描述。左侧来源图标用于临时切换来源；设置在横向悬浮栏末端；搜索结果采用独立卡片并支持点空白关闭。

候选新增原生搜索面板、来源偏好／范围开关、共享外观、浏览器底部操作层、覆盖式搜索和12项菜单、手势设置、真实媒体候选提示及浏览器收藏。复用现有规则、WebView、媒体和RSS，不把HTML原型打包成App。

**不是全部 Demo 功能完成。** Player 五按钮新版、Home 新布局、内容库、信息中心2.0、AI、任务聚合和插件安装仍有未实现项；不得把样例数据接入称为真实功能。完整差异见 [本批说明](docs/BATCH02_V012_ALIGNMENT_20261026.md) 与 [功能对照](docs/DEMO_V012_FEATURE_PARITY.md)。

历史工作区暂存请求／回执及去邮箱兼容继续保留。实际 Flutter/Android 编译、旧数据覆盖升级、IME与视觉比较仍待本地集中执行。

## 邮箱退出的兼容边界

- 正常入口、业务页面、服务、专属依赖和 OAuth 回调配置退出。
- 已持久化的 `/mail` 和旧 workspace intent 只显示功能移除提示。
- 工作区首帧后定向删除已确认的两个 Outlook 本地凭据键及 Home 的 Gmail/Outlook 未读字段。清理失败可在设置重试；不重置整个安全存储，不清 RSS、规则、下载索引或缓存。
- 不登录邮箱，不自动撤销远端授权，不删除系统 Google 账户或猜测 SDK 私有文件。清理与旧备份恢复仍需真机核验。

## 验证与构建

继续使用既有 Flutter 3.35.7 / Dart 3.9.2、JDK 17 和 Android SDK；不要覆盖另一套 Flutter。Android Host 仍按既有 bootstrap 管理，不能只改生成的 android/ 文件。

```powershell
flutter pub get
powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1
flutter analyze --no-fatal-infos
flutter test
python -m unittest discover -s tools -p 'test_*.py' -v
# 按既有流程运行所有适用 tools/verify_*.py 和 static_check.py
Push-Location android
.\gradlew.bat :app:testDebugUnitTest --no-daemon
Pop-Location
flutter build apk --debug
```

Linux/macOS 对应 `bash scripts/bootstrap.sh` 和 `./gradlew`。R00 新增的两个 Python 守卫为 `test_retire_mail_host.py`（真实脚本行为测试）和 `test_mail_retirement_contract.py`（源码契约）。Flutter 清理状态测试为 `test/legacy_mail_retirement_test.dart`。

`pubspec.lock` 在所审计基线中未被跟踪。不要手工假造解析结果；在实际本地环境运行 `flutter pub get`，审查锁文件和最终依赖，确认无邮箱 SDK。不执行无关依赖升级。

## 交付和数据安全

保留包名、签名及全部非邮箱数据。未获准本轮设备验证时，只交付自动检查/构建候选，不借用旧升级记录。禁止卸载、清数据、回退整合提交或强推。

成功构建后 Actions 自动上传 APK/SHA-256、保留 3 天的政策不变。历史 Runner 零步骤失败属于账户付款/支出限制记录；未实际恢复并确认工件存在，就不能宣称云端交付。

历史自动检查与设备记录完整保留：[最终验收](docs/FINAL_ACCEPTANCE_20261026.md)、[分支审计](docs/FINAL_BRANCH_AUDIT_20261026.md)。这些记录的 93/74/66/15 计数不是新候选的实测结果。

## 文档

- [当前路线](docs/ROADMAP.md)
- [Batch01 工作区与 Router](docs/BATCH01_ROUTER_WORKSPACE_20261026.md)
- [R00 退出清单和验证边界](docs/R00_MAIL_RETIREMENT_20261026.md)
- [信息卡片 2.0 设计](docs/INFO_SOURCES_CODEX_DESIGN_20261026.md)
- [媒体规格](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)
- [APK 交付政策](docs/ACTIONS_STORAGE_POLICY_20261022.md)

旧邮箱 OAuth/发送文档与历史验收保持原样，仅供溯源，不属于当前功能或待办。
