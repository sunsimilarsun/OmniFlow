# OmniFlow

**Android 轻量交互助手**：以原生搜索与路由入口连接其它 App，按需打开内置浏览器、媒体、RSS 和邮箱；可选原生 Home 展示应用、Widget 与本地信息快照。

> **状态日期：2026-10-26，整合验收基线。** `0.3.0+9` 是工程版本字段。静态分析、93 项 Flutter、74 项 Python、66 项 Android JVM 测试及 Debug 构建通过；相同签名覆盖安装和原数据校验通过，RSS/Home 由用户按清单手测。媒体此前由用户验收，本轮按用户指示停止追加实机测试。真实 OAuth、完整媒体端到端复测和云端 APK 交付仍须分别记录边界；见[验收记录](docs/FINAL_ACCEPTANCE_20261026.md)。PR 合并状态以 GitHub 实际记录为准。

## 本轮代码基线与范围

候选由 [PR #45](https://github.com/sunsimilarsun/OmniFlow/pull/45) 的整合分支与 [PR #46](https://github.com/sunsimilarsun/OmniFlow/pull/46) 的邮件发送、本地 RSS 修复累积而来；[PR #47](https://github.com/sunsimilarsun/OmniFlow/pull/47) 的设计文档已包含其中。验收工作使用 `integration/final-acceptance-20261026`，并纳入 main 的 APK 上传策略。本轮只做有效代码整合、缺陷修复与验收，不开发信息卡片 2.0 或 Codex Provider。

| 模块 | 当前候选已有代码与边界 |
| --- | --- |
| 原生 Router | Kotlin `RouterEntryActivity` 是唯一搜索界面；按需查询本地应用、联系人、日历；分享/选中文字入口、来源快捷栏与可配置自动唤起输入法；首帧不初始化 Flutter、WebView、媒体或信息网络请求 |
| 路由规则与设置 | URL 模板、别名、指定 App、OmniFlow JSON 规则导入导出；指定 App 打开失败明确报错，不自动切换；完整设置按需打开 |
| 浏览器 | 原生 WebView 多标签、历史、HTML5 全屏、用户确认下载、基础过滤、HTTPS/TXT Adblock 订阅和 Browser Reader 正文提取 |
| 媒体 | 嗅探、用户主动深度识别、Media3 播放、HLS、持久下载管理、离线缓存、暂停/恢复/重试；精确 URL 任务与缓存复用、有限签名变更候选确认、空间保护及 Range 统计代码已纳入 |
| RSS | RSS 2.0/Atom、缓存、文件夹、关键词过滤、单篇/批量已读、OPML 导入导出；长按文章调用现有 Browser Reader，不代表全文离线下载 |
| RSS 生命周期 | 冷启动仅创建用户指定的 RSS/邮件/设置页面；文件夹状态同步；弹窗等待 `DialogRoute.completed` 后释放控制器；重复定义归并为单一实现；本轮首次/重复进入和取消弹窗手测未报告异常，不能保证所有设备场景均已消除 |
| 可选 Home | 原生 HOME 角色、应用抽屉与固定应用、多页面/网格、第三方 Widget；仅用户主动选择才改变默认桌面；RSS 标题、邮箱未读数及时间来自本地快照，Home 启动不主动联网 |
| 邮箱 | OmniFlow 内置 Gmail/Outlook OAuth、收件箱元数据、未读缓存和纯文本新建邮件；读取与发送权限分别申请，发送前逐封确认；不依赖外部邮件客户端，不自动后台发送或重试 |
| 信息卡片 | 现有热榜、RSS、远程/手动余量与文字卡片；公开 HTTPS GET、有限字段映射、安全地址/TLS 校验与有界缓存；保留 v1 配置、已读及缓存格式 |
| 信息卡片 2.0 / Codex 额度 | **仅设计文档**；尚无通用 Source/Metric/Card v2、认证 API 配置或真实 Codex 五小时/每周额度读取能力；手动余量不是自动额度 |

历史 Flutter Router 工具和 SearchEvo ZIP 解析器仅保留在 `test/support/legacy_router/` 作为测试夹具，现有历史测试继续保留；它们不作为产品搜索入口。SearchEvo ZIP 导入页面已经移除，OmniFlow 自身规则 JSON 导入导出继续保留。

## 架构与数据边界

```text
系统触发 → Kotlin Router
             ├─ 指定 App / URL 路由
             ├─ 按需 Flutter 设置 / RSS / 邮箱
             └─ 按需 Kotlin Browser → 媒体识别 → Media3 Player
                                                └─ DownloadService / 持久缓存
可选原生 Home → 应用 / Widget / 本地 RSS 与邮箱快照
```

普通独立播放使用可淘汰的临时缓存；明确保存才创建持久下载。已完成下载的离线播放与缓存复用必须在本轮回归中确认，不能把代码存在等同于所有站点、签名 URL 或后台限制均已通过验收。不同签名但同路径不自动视为同一媒体。

仅处理用户有权使用的内容，不绕过 DRM。不得在普通日志、通知、Home 快照中暴露邮箱令牌、邮件正文、Cookie、Authorization 或媒体签名 URL。升级不应清空规则、订阅、已读、下载索引和缓存；签名不兼容时记录安装阻塞，**不要卸载旧版或清除数据来绕过问题**。

## 开发与构建

仓库 CI 固定 Flutter `3.35.7`、JDK `17`；Dart 约束为 `>=3.9.0 <4.0.0`。需可用的 Android SDK 与已接受的许可。Android Host 由 bootstrap 生成，并同步仓库正式维护的 `native/android/` 源码；修复不能只改生成的 `android/` 文件。

Windows PowerShell：

```powershell
flutter doctor -v
flutter pub get
powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1
flutter analyze --no-fatal-infos
flutter test
python tools/verify_native_host.py
python -m unittest discover -s tools -p 'test_*.py' -v
Push-Location android
.\gradlew.bat :app:testDebugUnitTest --no-daemon
Pop-Location
flutter build apk --debug
```

Linux/macOS 使用 `bash scripts/bootstrap.sh`，并将 Gradle 命令换为 `./gradlew`。首次 RSS 与弹窗回归可单独运行 `test/rss_initial_lifecycle_test.dart`、`test/dialog_lifecycle_test.dart`。Windows Python 中文输出需要 UTF-8 环境；不要因编码问题跳过验证。

Debug 产物为 `build/app/outputs/flutter-apk/app-debug.apk`。交付时记录实际提交 SHA、包名、版本、签名、大小和 SHA-256；仅复制本次成功构建并校验的文件。Profile 用于后续独立性能测量，不能替代主包覆盖安装和旧数据保留验证。

### Actions 交付政策与当前阻塞

main 的工作流政策已纳入整合候选：成功的 Debug 构建自动上传 APK 与 SHA-256，手动选择的 Profile 构建也自动上传，工件保留 **3 天**；上传失败会让作业失败。只有确认上传成功、工件真实存在后，才可提供对应运行/工件下载链接并声明云端交付。

截至本轮审计，[PR #45 运行](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40278896379) 与 [PR #46 运行](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40278976840) 均因 GitHub 账户付款或支出限制在 Runner 分配前失败，执行步骤为 0。需要账户所有者检查 **Billing & plans**，恢复后对最终提交重新运行；当前没有可确认的新 Actions APK 下载交付。详细政策见 [APK 存储与交付说明](docs/ACTIONS_STORAGE_POLICY_20261022.md)。

## 验收重点与尚未覆盖项

本轮优先验证 RSS 第一次打开、退出重进、文件夹切换、添加/编辑与 OPML 弹窗取消，以及 `_dependents.isEmpty` 的第一条 Flutter 异常和相关调用栈；同时检查 Router 输入法、Home 页面跳转与缓存。浏览器和媒体只做必要回归，重点是已保存资源复用、离线播放及旧下载记录保留。

邮件代码与模拟测试通过不等于真实 OAuth 或投递通过。Gmail 和 Outlook 都需要完成应用注册、测试用户/客户端配置、真实登录与撤销授权；发送另需验证中文主题、正文、多收件人、取消确认、过期权限及未知网络结果。没有真实凭据或设备时，必须标记端到端验证未完成。附件、HTML、回复和转发未实现。

主线收口要求静态分析、自动测试、Android Debug 构建及关键功能必要回归达到门槛，且不存在未解决的阻断性 P0；验证未完成时保留整合候选，不提前标记发布。信息卡片 2.0 后续按 PR-A 数据模型兼容、PR-B 安全 HTTP 与映射、PR-C 来源/卡片 UI 推进；Codex 先做官方认证与额度读取可行性 Spike，成功后再开发 Provider，不显示虚构额度。

## 文档入口

- [当前开发与验收顺序](docs/ROADMAP.md)
- [变更记录](CHANGELOG.md)
- [统一产品/技术设计](docs/OMNIFLOW_MASTER_DESIGN_20261022.md)
- [信息卡片 2.0 / Codex 设计](docs/INFO_SOURCES_CODEX_DESIGN_20261026.md)
- [邮件 OAuth 配置](docs/MAIL_OAUTH_SETUP_20261026.md)与[邮件发送范围](docs/MAIL_SEND_MVP_20261026.md)
- [Home H0 说明](docs/HOME_H0_20261025.md)与[媒体验收矩阵](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)
- [2026-10-22 状态快照](docs/CURRENT_STATUS_20261022.md)与[旧 README 归档](docs/history/README_PRE_CONSOLIDATION_20261022.md)：仅供历史溯源，不代表当前整合状态。
