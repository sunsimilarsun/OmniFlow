# R00 邮箱退出：代码候选与兼容边界

日期：2026-10-26。审计源：`66184c2f1b784e837ea35faacae021dffb455ece`。
本候选以该主线为源制作，不回退已有整合，不合并历史分支。

## 变更

- 删除邮箱两页、两项业务服务及四份邮箱 Flutter 正向测试；删除只针对邮箱 OAuth 的 Python 守卫，以新的退出契约测试替代。
- Settings、Home 不再出现邮箱；Flutter `/mail`、旧 native workspace destination 和 `openMailFromNative` 仅保留停用兼容，不进行授权或外部委托。
- 旧 `updateHomeMail` 返回 `FEATURE_REMOVED`。新 `retireLegacyMailSnapshot` 只在工作区发起，worker 只删 Home 的 Gmail/Outlook 两键，保留 rss/lastUpdate 及未知键，检查 commit 结果。
- 移除 google_sign_in / flutter_appauth 直接依赖和 bootstrap 的 OAuth 注入；保留 flutter_secure_storage 仅用于明确的退场清理。
- 两种 bootstrap 调用同一安全清理脚本，定向删除旧 AppAuth 占位配置；遇到未知回调/额外组件保留并报错，不删除整个 Host。
- 已有 RSS、旧 Router 测试夹具、媒体实现及其缓存身份不修改。共享测试只改去邮箱所需预期，未删除 RSS/权限/生命周期安全断言。

## 本地数据处理

只处理旧服务中已确认的 `mail_ms_send_consent_v1`、`mail_ms_refresh_v1` 两个 secure-store 键。
按键删除并检查是否仍存在；关闭 resetOnError 与算法自动迁移。不存在时安全返回；单键失败继续尝试另一个键，最终状态明确为待重试。清理不记录凭据、异常内容或 SDK 响应。

不使用永久完成标志跳过未来检查：旧备份可能再次引入旧键，每次显式打开 Flutter 工作区后可以重复检查。并发调用共享一次尝试。清理在首帧后运行，不进入原生 Router/Home 首帧；只使用 Router/Home 而从未打开工作区的安装，旧不可达数据可能继续留存，不能宣称已清完。

Home 旧 lastUpdate 由 RSS/邮箱共用，无法可靠区分来源，因此原值保留，不将它改写成伪造的 RSS 同步时间。

## 不自动清理的对象

Google 账户系统状态、Google Play Services 自管缓存、未知 SDK 私有文件、远端 OAuth 授权不是本次定向本地清理对象。没有查询密码、重新登录、发送或调用远端撤权。删除本地键不代表服务端授权已撤销。

损坏或不可解密的旧安全存储：不重置整个 store/Keystore；设置显示可重试状态。真实设备的损坏/恢复场景仍需验证，不能只凭 fake-store 测试认定已通过。

## 本轮证据口径

本代码包是在 ChatGPT 隔离环境中制作，GitHub 接口只读，不能检查用户 Windows 未提交工作，也没有推送远端分支。当前环境无 Flutter/Dart、Android SDK 或 PowerShell；没有新 APK、签名、覆盖升级或 Actions 工件。

实际可执行部分：新增 Host 清理 Python 行为测试及补丁应用器测试（详见交付包 evidence 日志）。新 Flutter 退出测试及全部原仓库集成测试需在本地工作树执行；这些文件存在不等于运行通过。

## 应用后验证

1. 确认实际本地基线与补丁一致，保护未提交修改；用隔离 worktree 应用，不 reset/stash。
2. 使用原已验证工具链运行 pub get；审查本地锁文件与插件解析，不进行无关升级。
3. Windows bootstrap / Bash bootstrap、新旧 Host 行为；保留原 Manifest/权限/媒体服务守卫。
4. Flutter analyze、全部适用 Flutter 测试（含新增 retirement）、完整 Python unittest 和所有适用结构守卫、Gradle JVM。
5. 本轮 Debug 构建及 package/version/signature/merged manifest/dependencies 核验；未构建不提供 APK。
6. 设备升级仅在本轮获准时执行；不卸载/清数据/降级；不以历史媒体记录替代新验证，也不额外扩大为全量媒体重测。
7. 未实际推送及验证上传的云端工件不得提供下载链接。R00 完成前不自动进入 R01。
