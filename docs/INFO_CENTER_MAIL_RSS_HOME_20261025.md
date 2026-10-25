# OmniFlow 信息中心 H0 / RSS R1 / Mail M1 开发候选（2026-10-25）

> 工作分支 `feat/info-center-rss-mail-readonly-20261025`，衍生自 PR #38；本轮未合并到 main。此文是代码状态与验收要求，**不是已取得 OAuth 审核或 APK 构建通过的声明**。

## RSS（已编码候选）
- 订阅卡片新增 `folder` 字段，旧配置默认“未分类”。文件夹选择、按文章标题或时间关键词过滤以及将当前筛选结果批量标记已读。
- 文章长按使用现有原生 Browser Reader：WebView 加载用户指定 HTTPS 网页，再在该页完成后调用已有 `BrowserContentScripts.extractReaderText`；仅渲染文本，错误时可回到网页。不是独立后台爬虫/全文离线同步，阅读模式提取结果不会持久化。
- OPML 导入/导出增加嵌套 `outline` 文件夹，保留原限额与来源网络边界（公开 HTTPS、XML DTD/ENTITY 拒绝、256 KiB、200 条、全局 12 张信息卡）。
- 已读存储与 Router/媒体/邮件账户相互隔离。单源最多保留 60 个已读标记。

## Gmail / Outlook（已编码候选，未配置生产 OAuth）
- Gmail：通过 `google_sign_in` 的 Android 原生 Google 登录，再由用户点击同意 `https://www.googleapis.com/auth/gmail.metadata`；使用 Gmail API 获取 inbox 未读数与最多 6 条 **metadata**（From、Subject、Date、UNREAD），不请求 `format=full`、不存邮件正文或附件。
- Outlook：`flutter_appauth` 外部浏览器 OAuth2 Authorization Code + PKCE，客户端 ID 由构建参数 `--dart-define=OMNIFLOW_MS_CLIENT_ID=...` 注入；AppAuth 回跳 URI：`dev.omniflow.auth://oauth`，必须在 Microsoft Entra 注册相同 URI；请求委托范围 `Mail.ReadBasic`、`offline_access`、`openid`。使用 Microsoft Graph 查询 Inbox 未读数和最多 10 封邮件的主题、发件人、时间、阅读状态。
- Outlook 刷新令牌用 `flutter_secure_storage` 加密存储；Gmail 不复制 token 到普通 SharedPreferences。断开操作清除本地会话标记。
- 无客户端 ID 时 Outlook 登录按钮禁用；没有 Google Cloud OAuth/应用签名配置时，Gmail 授权不可验收。Google `gmail.metadata` 属于**受限范围**：正式发布可能需要 Google OAuth 应用验证及相关安全评估，不能绕过。两者真实账户测试前须核验 SDK、Google Cloud/Entra 注册、redirect 和设备签名。
- 仅支持用户主动点击的读操作；**发送、回复、转发、附件、邮件正文读取均未实现**。不自动同步账户、不把邮件交给 AI。

## Home 桌面缓存（已编码候选）
- 原生 `HomeSnapshotStore` 使用独立 `omniflow_home_summary_v1`，仅包含最多两条限长 RSS 标题、Gmail/Outlook 未读整数和缓存更新时间，不含邮件正文、发件人、令牌。
- Flutter 信息面板在本地载入或刷新 RSS 后写入摘要；邮件页面只在用户明确刷新或断开时写入未读状态。Home 首帧仅读本地小型 SharedPreferences，不启动网络或 Flutter。
- Home 默认不显示个人邮件标题；可以从 Home → 邮件选择打开独立只读账户页面。
- 卡片中的未读与文章数量属于**上次同步的快照**，不是系统实时状态。

## 构建与安全门槛
1. 固定 Pub 包兼容性后执行 `flutter pub get && flutter analyze && flutter test`；Android Kotlin/Gradle 构建与同包名覆盖升级均通过。
2. Python 静态集成检查 `python3 -m unittest discover -s tools -p test_info_center_integration.py -v` 只能验证边界，不代表 Flutter/Kotlin 真正编译。
3. Android AppAuth redirect 接收器及插件 Gradle manifestPlaceholders 在 Windows/Linux 生成式 Host 上均生效，并通过设备 OAuth 往返测试。
4. Android 12+ 与不同 ROM 上检查 Home 首帧、浏览器正文模式、断开账号、离线与令牌失效。
5. 在正式交付前设计加密令牌的 Android 备份排除规则；防止备份到另一台设备后出现密钥解封装失败；不要直接清理旧下载库。
6. 不得把这些子分支与 PR #36 并行直接合并；应按依赖树确认 RSS 文件来源并做一次性集成。

## 后续迭代
R2 独立 RSS 数据库和超 12 源订阅、完整文件夹移动、文章全文离线；M2 经过 OAuth 验收后再加回复/发送/附件权限升级，显式授权与操作确认；Home 再扩展尺寸/数量和隐私显示设置。
