# OmniFlow Mail OAuth 登录配置与排查（2026-10-26）

## 当前边界

支持用户主动授权后的 Gmail / Outlook 收件箱元数据读取、未读计数以及纯文本新建与发送；不收取用户邮箱密码、不持久化邮件正文或发送内容、不后台自动发送，也不在 Router 或 Home 首帧触发网络。两家服务的 OAuth **客户端注册属于 App 发布者**，不能在 Dart 中凭空生成。客户端 ID 可写入 APK，但绝不将 OAuth client secret 写进 App。

## Gmail（google_sign_in 7.2）

1. Google Cloud 创建项目并启用 Gmail API，配置 OAuth 同意屏幕；测试模式须添加测试账号。读取使用 `gmail.metadata`，发送由用户在邮箱页面单独申请 `gmail.send`；其中 `gmail.metadata` 属于 Google **受限范围**，公开发布需按官方要求完成审核。
2. 在 Google Cloud 登记 Android OAuth 客户端：**与 Android app 实际 applicationId 一致的包名**，以及用于打包 APK 的签名证书 SHA-1。Debug 和 Release 签名需要分别登记；先用 `keytool -list -v -keystore "$HOME/.android/debug.keystore" -alias androiddebugkey -storepass android -keypass android` 核查 Debug SHA-1（Windows 可用 `$env:USERPROFILE\.android\debug.keystore`）。
3. 同一项目创建 Web OAuth 客户端。由于仓库生成式 Android Host 不配置 `google-services.json`，`google_sign_in_android` 要求 Dart 的 `GoogleSignIn.initialize(serverClientId: ...)` 传入 **Web OAuth Client ID**，而不是 Android OAuth Client ID。
4. 在构建命令传 `--dart-define=OMNIFLOW_GOOGLE_WEB_CLIENT_ID=<Web OAuth Client ID>`。未提供时 Gmail 登录按钮禁用并提示具体原因。授权及手动刷新仅在邮箱页面操作，应用重启后可按用户点击“刷新”恢复轻量登录会话；此行为可能弹出系统选账号界面，并非保证无交互。
5. 优先排查签名 SHA-1、package name、Web OAuth Client ID、Gmail API 是否启用、测试用户是否列入授权名单。受限范围的审核限制不能用改代码绕过。

## Outlook（flutter_appauth 11）

1. Microsoft Entra → App registrations 新建公共客户端应用，账户类型需要与 intended Gmail/Outlook 用户匹配。API permissions 配置 Microsoft Graph delegated `Mail.ReadBasic`（以及 `openid`、`offline_access`）；单独点击“开启发送权限”时申请 delegated `Mail.Send` 并重新 OAuth 授权。
2. 使用 **Mobile and desktop applications（非 MSAL broker）** 平台添加 Custom redirect URI：`dev.omniflow.auth://oauth`，与 Dart / `appAuthRedirectScheme` 完全一致。验证管理员许可和应用对个人微软账号的支持选项。将 Application (client) ID 传入 `--dart-define=OMNIFLOW_MS_CLIENT_ID=<Client ID>`。不配置任何客户端密钥。
3. `bootstrap.ps1` / `bootstrap.sh` 会为生成式 Android Host 增加 AppAuth 插件的 RedirectUriReceiver scheme 声明。构建后检查 merged AndroidManifest 里接收 Activity 与 scheme；若浏览器授权后未返回 App，查看 intent filter、taskAffinity 和 `adb logcat` 中第一次原发异常。
4. 授权码经系统浏览器 + PKCE 回跳，刷新令牌由 flutter_secure_storage 保存。账号退出后删除令牌；旧设备备份跨设备恢复须进行密钥处理验证。

## 示例：Windows PowerShell 构建 Debug APK

```powershell
flutter pub get
.\scripts\bootstrap.ps1
flutter analyze --no-fatal-infos
flutter test
flutter build apk --debug --dart-define=OMNIFLOW_GOOGLE_WEB_CLIENT_ID="<Web OAuth Client ID>" --dart-define=OMNIFLOW_MS_CLIENT_ID="<Entra Client ID>"
```

> 需要先安装 Java / Android SDK 并确认 `flutter doctor -v`。已有签名、构建脚本或 CI 如有额外参数，以生成的 Android Host 实际 `applicationId` 与所选签名为准。不要提交真实令牌、密钥、签名 keystore。

## 真机验收用例

- Gmail：首次登录并读取 Inbox；单独授予 `gmail.send`，编辑、预览、二次确认后发送（含中文主题正文），拒绝授权后不能发送；重启后重新授权/手动刷新。
- Outlook：首次读取同意与 AppAuth 回跳；再授权 `Mail.Send` 并发送，检查 Outlook 已发送文件夹；杀进程后 token 轮换、拒绝授权/撤销/过期、旧只读账号升级和断开。
- 两家读取和发送的网络 401/403/429 场景均有可理解的提示，不应把 token 或完整 API 响应输出到 UI/日志。
- HOME/Router 不启动邮箱网络，也不降低媒体缓存/下载隔离；断开邮箱不会清理媒体数据。

此文只说明代码级修复与验收流程；未取得真实两家 OAuth 注册凭据与 Android SDK/真机结果时，**不能判定邮箱登录已经通过**。

## 新增发送功能

内部实现见 `docs/MAIL_SEND_MVP_20261026.md`。两家发送权限相对于只读授权独立申请，完成发送后只表示 API 已接受请求，不代表已投递；未知状态不自动重试。
