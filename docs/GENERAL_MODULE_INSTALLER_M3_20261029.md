# OmniFlow Core 通用模块安装器 M3（2026-10-29）

基线：M2 ad04ec5ccbed08a86a20927e85a4e4033ad18f83
工作分支：refactor/core-general-module-installer-20261029

## 已落地代码

- ModuleSplitInstallPolicy：从唯一 ModuleCatalog 识别八个模块。只允许 Core-only Base；拒绝已安装 Split、包名/版本/模块身份不匹配以及超过 200 MiB 的 APK。
- ModuleSplitApkInspector：从本地 APK ZIP 读取唯一、有限尺寸的 Android 编译 Manifest (AXML) 根节点，解析 package、split、versionCode。此解析器不是签名验证器。
- ModuleInstallActivity：模块中心打开独立 Core Activity → Android SAF 选择本地 APK → 私有缓存复制并计算 SHA-256 → Manifest 预检 → 用户明确确认 → PackageInstaller MODE_INHERIT_EXISTING → Android 系统确认与 STATUS_SUCCESS/FAILURE 回执。SHA 在会话写入时再次核对。
- ModuleInstallJournal：仅允许单个在途 sessionId + moduleId + 随机 token；防重复安装，校验最终回执，并允许用户核对系统会话后手动清理失效等待记录。不自动重新提交。
- ModuleBuildProfile：仅 Core-only 构建允许追加 Split。只从 PackageManager.splitNames 认可 ModuleCatalog 中存在的模块，不信任偏好状态。
- ModuleCenter：未安装模块显示本地安装按钮；系统确认后恢复前台会重新查询状态，并区分 built_in / not_installed / dynamic_split。
- 完整 Host 的 Bash/PowerShell，以及独立 Core-only staged Manifest，均注册非导出安装器 Activity 和 REQUEST_INSTALL_PACKAGES。

## 安全原则

安装只支持用户选择的本地文件，没有自动下载、动态 Dex/SO 加载或任意包名安装。
静态 Manifest 解析和哈希不能替代 APK 加密签名验证；签名、相同包名与 versionCode 的最终验证交由 Android PackageInstaller 系统完成。
API 31+ 会话要求 USER_ACTION_REQUIRED；安装来源权限不通过则提示跳转系统设置，不绕过系统 UI。
安装成功以 Android STATUS_SUCCESS 与刷新 PackageManager.splitNames 为准；启动安装器绝不计作成功。
其他模块的原生 Split 需要独立构建和设备测试；Android 追加 Split 不代表 Flutter 业务页面可独立交付。

## 已验证和未验证

- 本地 kotlinc 编译纯 ModuleSplitInstallPolicy/ModuleSplitApkInspector，人工构造二进制 AXML ZIP 以及身份拒绝共 8 项断言通过。
- 使用最小 Android API stub 编译 ModuleInstallActivity 通过；此结果仅覆盖语法级 Kotlin 类型检查，不等于 Android SDK 或真机。
- 新增 ModuleSplitInstallPolicyTest、ModuleInstallJournalTest、Flutter widget tests 和 Python 静态接线测试源码，尚未在完整 Android/Flutter 工具链执行。
- 未生成或测试本轮最新的 Core-only APK、媒体 Split APK、签名分发产物、真机安装、Flutter 页面可达性。
- 未触发 GitHub Actions，未修改 main 或创建自动触发 CI 的 PR。

## 下一轮真机验收

1. Core-only 与 Core+Media Gradle 构建、Flutter analyze/test、Android/JUnit、Manifest/DEX 隔离与签名。
2. 使用 M2 bundletool 生成匹配签名的 base-master.apk + media-master.apk；绝不把 Core+Media 验证 APK 当作 Split。
3. 真机先安装 Core-only，再从模块中心选择 media-master.apk，处理来源权限与系统确认，冷启动核实 PackageManager.splitNames。
4. 覆盖正确/错误签名、版本、模块 ID、进程死亡、用户取消、重复会话、缓存与后台下载。
5. 对其他模块分别验证 native Split 与 Flutter UI 交付，不复制安装器。

官方 API 说明：https://developer.android.com/reference/android/content/pm/PackageInstaller
