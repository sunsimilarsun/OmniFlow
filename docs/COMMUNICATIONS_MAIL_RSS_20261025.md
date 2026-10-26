# OmniFlow Mail 与 RSS 信息入口 v0.1（2026-10-25）

> **2026-10-26 功能裁决（优先于下文 v0.1 历史描述）**：邮件不再委托系统已安装的其它邮件客户端。Home“邮件”和设置“OmniFlow 邮箱”只进入 OmniFlow 自身 Gmail / Outlook 只读 OAuth 账户页；外部收件箱 / 系统撰写 Intent 的入口及其辅助类已移除。当前仍不支持 OmniFlow 内的回复、发送、附件处理，后续单独开发。RSS 保持独立、不启动时联网。

> 分支 `feat/home-mail-rss-20261025` 从 Home H0 PR #37 的已提交代码衍生。基线不包含 PR #36 的媒体变更；仅复用 #36 中 RSS/Info Cards 的 Flutter 页面、数据层与测试。
> 当前是开发候选，未完成 Flutter/Android SDK 编译及真机验收。

## 功能定位
**Mail / RSS 是两个独立来源，不要把账户隐私数据和公开文章订阅混存。**
- **Mail**：用户操作为主的私人通信。首次优先复用设备已有邮件应用，可立即打开收件箱或撰写邮件。应用不读取账户、不保存邮件正文、不自动发送。
- **RSS**：对公开订阅源按需获取，阅读文章标题/时间与来源链接。原有信息卡片提供用户配置、HTTPS 校验、大小/时间限制、缓存。
- **Home**：只放按需打开入口；后续经用户明确同意后可以放本地缓存摘要。桌面首帧不得同步邮件或联网刷新 RSS。

## v0.1 本次实现
| 入口 | 动作 | 约束 |
| --- | --- | --- |
| Home → 邮件 → 打开邮件客户端 | Android `ACTION_MAIN + CATEGORY_APP_EMAIL` 选择已有邮件处理程序 | 未安装/不支持时直接报告错误；没有账户读取 |
| Home → 邮件 → 撰写邮件 | `ACTION_SENDTO mailto:` | 用户在邮件客户端确认发送；OmniFlow 不发送 |
| Home → RSS/信息 | `MainActivity` 带 `info_hub` 明确标记，Flutter 路由到 `InfoCardsPage` | 只有主动点击才启动 Flutter；原 Router 不受影响 |
| Flutter 设置 → 邮件/RSS | 与 Home 同一套邮件委托与 RSS 订阅数据 | 不新建第二份状态 |

RSS/Atom 当前仅支持用户输入的公开 HTTPS 源（443 端口）、最大响应 512 KiB、明确按钮刷新与用户打开面板时按缓存周期检查；无 API 密钥与私密源。部分 RSS 可能需 HTTP/重定向/鉴权，目前不支持，不会悄悄放宽网络访问。

## 未来功能分期
1. **M1 邮件只读账户接入**：OAuth2 授权 Gmail API 与 Microsoft Graph，申请最小读取范围；账户可断开、删除本地缓存、撤销授权。通用 IMAP/OAuth2 在兼容性明确后再加，不收集 Gmail/Outlook 网页密码。
2. **M2 邮件操作**：搜索、分类、回复、转发、发送、附件；每次发送须有用户明确动作，关键操作确认。离线草稿和冲突恢复独立设计。
3. **R1 RSS 阅读体验**：文件夹、OPML 导入导出、已读/未读、关键词过滤、文章摘要和去重。网页正文读取走按需 Browser/Reader，不能默认无限抓取全文。
4. **R2 桌面摘要**：邮件未读数/最近邮件、RSS 最新条目、同步时间/错误状态、锁屏隐私保护。默认只显示本地缓存，刷新由用户主动触发或明确选择周期同步。
5. **R3 后台任务**：只有明确开启后才使用系统调度，满足频率、网络、电量限制；不要靠 Launcher HOME 持续轮询。

## 安全与发布门槛
- 邮件 OAuth token 使用 Android Keystore 支持的加密存储或成熟可信库，不能写入普通 SharedPreferences、JSON 导出、日志或 RSS 存储。Home 默认隐藏邮件正文；账号可随时解绑。
- 网络请求同意后发送到受信邮件提供商；不得自动把邮件内容交给 AI。
- 需要通过 SDK-independent `tools/test_communications_integration.py`、现有 `test/info_cards_test.dart`、Flutter analyze/test、Kotlin/Gradle tests 和 Debug APK 编译。
- 真机至少覆盖一个有默认邮件应用和一个无邮件应用的环境，以及 RSS 2.0/Atom、离线、慢接口、订阅解析失败和缓存恢复。
- **PR #36 / PR #37 / 本候选 PR 具有依赖关系，不应并行无审查地分别合并 main**。先验收 Home，再审查 RSS 最小差异；媒体分支独立收口。

## 2026-10-25 第二轮 RSS 增量（已提交候选，尚未编译）

- 新增 `FeedReadRepository`：每个订阅独立的已读标记（仅保留 16 位十六进制文章标识，不复制文章 URL/正文）；每源最多 60 条，独立 `SharedPreferences` 存储。
- RSS 卡片显示当前缓存中的未读数量、已读/未读切换和“只看未读”；点击原文前标记已读。快速连续操作使用串行保存队列，避免旧写入覆盖新状态。
- 新增 OPML 2.0 导入与导出：从剪贴板粘贴 XML、解析后确认导入；检查 HTTPS（443 端口）、去除重复订阅、限制 200 个 outline 与 256 KiB，最终仍遵守全局最多 12 张卡片的限额。只导出 RSS 卡片。
- 解析器拒绝 DOCTYPE / ENTITY，不加载任何外部 XML 实体、不运行 JS、不自动请求导入的订阅源。标题/XML 字符使用 `XmlBuilder` 转义。
- 单独新增 `test/feed_reader_test.dart`，覆盖文章身份、状态保存、嵌套 OPML、重复项、非法 XML 与导出往返。
- 编译修复：Home `OmniHomeActivity` 合并重复 Kotlin companion object；Info Cards 单测移除 Dart 不支持的 `'a' * 2100` 表达式（Home H0 的伴生对象修复也回写到了 PR #37）。
- 待实机/SDK 验收：Flutter/Dart analyzer、单测、Android Gradle、Debug APK，以及 RSS 卡片点击/未读与 OPML 剪贴板体验。

**未做**：邮件 OAuth 登录、邮件同步/未读数、RSS 全文离线抓取、自动后台订阅轮询。这些仍是后续独立阶段。
