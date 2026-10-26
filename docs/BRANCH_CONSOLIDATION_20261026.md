# OmniFlow 分支整合记录（2026-10-26）

> 本文保留首次未验证整合时的历史状态。后续源码修复、实际构建和合并门槛以[最终验收记录](FINAL_ACCEPTANCE_20261026.md)及[完整分支审计](FINAL_BRANCH_AUDIT_20261026.md)为准。

> 事实基线：GitHub `sunsimilarsun/OmniFlow`；生产 `main` 仍未修改。本文件描述候选集成分支，不宣称 Android 构建、真机或 OAuth 授权通过。

## 主干与功能链

- `main` 原基线：`024f9be592b02a5307d39f4e8fad547da921857b`，含独立 APK artifact 上传变更。
- 媒体/Router/信息卡片链：PR #26→#27→#28→#34、PR #35 汇入 PR #36，采用 `fix/quality-pass-20261025`，合并前 SHA `638c03147dbe3cf3b6e4edbb171f78b34e964bf0`。
- Home/RSS/Mail UI 链：PR #37→#38→#39→#40→#41→#42，且 PR #44（Gmail OAuth 客户端与会话修复）已先汇入 #42，候选分支 SHA `6caf54da9e61485162967dfe189226e2786cfdbc`。
- 二者于 `integration/consolidate-and-mail-login-20261026` 生成**双父提交** `6c5c15ce860c1bc2174846983da830e8a5600a19`：保留双方 Git 提交关系；以 Home/RSS/Mail 修改后的树为底，纳入媒体/质量链 48 个独立改动文件，人工合并 12 个双方修改的共用文件，2 个重叠文件沿用已包含所需功能的 Mail 版（`pubspec.yaml`、`router_settings_page.dart`）。
- 整合 PR #45 指向 `main`，保持 Draft；#43 为临时集成流程，已被此双父提交吸收。任何检查失败时不应直接合入生产分支。

## 不应机械合并的分支

1. 完全落后且提交已在 `main` 祖先链的分支：不存在增量，禁止重复重放。
2. 早期 `feature/router-v0.2-*`、`feat/unified-search-home-v0.3.0`、旧 SearchEvo/UI 分支：与当前原生单 Router 设计冲突，应保留记录但不把旧 UI 重引入。
3. `downloads/omniflow-0.3.0-20261026` 与 `main` **没有共同祖先**，为非可直接合并对象；保留原分支供来源确认，不能强制覆盖。
4. `chore/mainline-audit-cleanup-20261022`（PR #30）、`chore/repo-triage-20261022`、`chore/actions-artifact-quota-20261022` 的文档/清理/CI 变更需要对照当前工作流逐项审查；不得为了“全部合并”覆盖现在的发布策略。
5. 不删除任何历史分支、不强推、不重置用户 APK 包名、Media3 已下载资源或 SharedPreferences。

## 邮箱 OAuth 修复

- Gmail 初始化需要 `OMNIFLOW_GOOGLE_WEB_CLIENT_ID` 作为 `serverClientId`，并核对 Google Cloud Android 应用包名/SHA-1；在用户主动刷新时尝试恢复既有 Google 登录会话。
- Outlook 需要 `OMNIFLOW_MS_CLIENT_ID`、Entra 授权、`dev.omniflow.auth://oauth` 回跳和 `Mail.ReadBasic`。使用 AppAuth + PKCE、加密刷新令牌。
- 移除旧邮件外部委托已删除的 `composeEmail()` 调用；针对 API 401/403/429 显示明确错误；不触及邮件正文/发送权限。
- 具体登记步骤：`docs/MAIL_OAUTH_SETUP_20261026.md`；SDK 无关回归守卫：`tools/test_mail_oauth_contract.py`。

## 验收状态及风险

- 已执行：GitHub 分支/提交关系核对、三方树文件级冲突分析、合成树内容关键标记复查、邮箱源码静态契约检查。以上均**不等于真实测试通过**。
- GitHub Actions PR #45 Run `40274408869` 的 android job 失败且 **0 steps**（Profile skipped），无法据此判断源码能否编译；先解决 Actions runner/账户配额或本地构建环境。
- 必须补做：完整 Python 守卫、Flutter analyze/test、Gradle JVM 测试、Debug APK 构建、Android HOME/RSS/浏览器/媒体及旧版本覆盖升级真机回归。
- Google/Microsoft 实际 OAuth 客户端 ID、Gmail restricted-scope 审核、真机重定向及权限测试均未完成；不能宣称邮箱登录已可用。
- 只有 CI/真机成功和无数据损失证据后，才将 PR #45 合入 `main`；对其它历史清理分支后续单独决议。

本文件为集成审计记录，具体 SDK 和厂商平台注册流程以各自官方文档为准。
