# OmniFlow 邮箱：新建邮件与发送 MVP（2026-10-26）

> 候选分支 `feat/mail-compose-send-20261026`，叠加在未合入 `main` 的整合分支。**仅实现代码，不代表已能真机发送。**

## 功能边界

- 保留原有 Gmail / Outlook 收件箱元数据及未读数读取，保留原生 Home 首屏仅读缓存的隔离。
- OmniFlow 内部编辑纯文本邮件：收件人（最多 20 个逗号/分号分隔的裸邮箱地址）、主题（1–200 字）、正文（最大 128 KiB UTF-8）；不支持附件、HTML、回复与转发。
- 用户先登录只读邮箱，再单独点击「开启发送权限」，再点击「新建邮件」编辑，最后在对话框核对邮箱提供商、收件人和主题并点击「确认发送」。仅这一明确动作会调用发信 API。
- Gmail：`gmail.metadata` 继续用于读取；发送权限 `https://www.googleapis.com/auth/gmail.send` 通过 `GoogleSignInAccount.authorizationClient.authorizeScopes` 单独申请。发送前查询 `authorizationForScopes([gmailSendScope])`，不可因发送按钮偷偷触发新授权；使用 RFC 2047 Subject 和 UTF-8 base64 MIME，经 base64url 包装为 `raw`，`POST https://gmail.googleapis.com/gmail/v1/users/me/messages/send`，只接受 HTTP 200 视为请求已被 API 接受。
- Outlook：默认 `Mail.ReadBasic` 只读授权。启用发送时再次进行 AppAuth 外部浏览器 OAuth2/PKCE，申请 `Mail.Send` 与已有读取范围；原来的只读刷新令牌仍可供读取旧账号使用。新授权完成后，将刷新令牌和是否包含发送同意的标记放入加密存储；发信时指定 `Mail.Send` 范围请求 access token。`POST https://graph.microsoft.com/v1.0/me/sendMail`，JSON `message.body.contentType=Text` 且 `saveToSentItems=true`，HTTP 202 仅表示服务已接受请求，**不保证投递完成**。
- OAuth client ID 仍在构建时注入，绝不能嵌入 client secret。受限 Gmail metadata scope 的 OAuth 发布审核仍然存在；还需在 Google Cloud / Microsoft Entra 分别完成应用配置、测试用户与真实授权。
- 发送 API 严格 HTTPS、固定 Google / Graph 主机、禁用代理与重定向、正文长度上限、不把邮件内容/令牌写进 Home 快照、普通存储或日志；禁止后台发送和自动重试。
- 网络异常可能发生于远端已接收后、客户端获知结果前；页面保留未提交的本地草稿，提示用户检查「已发送」，**不自动重复发送**。

## 主要源文件

- `lib/src/services/mail_composition.dart`：纯 Dart 校验与 Gmail MIME、Graph JSON 构造。
- `lib/src/services/read_only_mail_service.dart`：兼容原有服务入口，新增发送权限与安全的 HTTP POST；类名暂按历史保留，避免破坏已有调用。
- `lib/src/pages/mail_compose_page.dart`：编辑、人工确认、发送执行状态；发送过程中阻止重复提交或退出。
- `lib/src/pages/mail_accounts_page.dart`：Gmail / Outlook 新建按钮及单独授予发送权限。
- `test/mail_composition_test.dart`、`test/mail_compose_page_test.dart` 和 `tools/test_mail_oauth_contract.py`：测试与源码契约守卫。

## 重点验收

1. `python3 -m unittest discover -s tools -p test_mail_oauth_contract.py -v`、`python3 -m unittest discover -s tools -p test_info_center_integration.py -v`。
2. `flutter analyze --no-fatal-infos`、`flutter test test/mail_composition_test.dart`、`flutter test test/mail_compose_page_test.dart` 以及完整 `flutter test`。
3. 使用 Android SDK + Flutter 按现有流程生成 Host，并完成 Debug APK 编译；真机测试账号首次/增量授权、取消授权、读取仍可用、重启恢复。
4. Gmail / Outlook 各自完成一封中文主题、Unicode 正文及多收件人的真实投递测试；查看真正的收件箱和「已发送」记录。
5. 验证编辑框回退、取消二次确认、网络超时、401/403/429、频繁点击、旋转与切换 App；确保恰好一次发送请求或明确提示未知结果，不自动重试。
6. 验证附件、回复、转发未意外暴露为已实现；Android Router 首帧、RSS 及媒体下载缓存无回归。

## 外部 API 参考

- Gmail：https://developers.google.com/workspace/gmail/api/reference/rest/v1/users.messages/send
- Microsoft Graph：https://learn.microsoft.com/graph/api/user-sendmail?view=graph-rest-1.0

发送能力仅为独立候选，**未通过编译及真实账号发送时，不合并 `main`、不标记完成**。
