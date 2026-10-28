# Browser Split 安装 P0 · 本地 / 网络共用校验（2026-10-29）

**状态：独立分支可验证的发行契约与安全预检，不是可安装的 Browser APK。**
分支 feature/browser-split-distribution-p0-20261029，基线 R3a 94398639c495ffc0f0ea20bfffee464f866fa3b1。
R3 原生清理分支 refactor/r3-remove-retired-room-sources-20261029 尚未整合。
未创建 PR、未运行 GitHub Actions、未修改 B10/main，遵守 AGENTS.md。

## 1. 现有代码的客观限制

- Windows/Linux Bootstrap 通过 Flutter 创建单一 android/app，再把 BrowserActivity、WebView、书签、脚本、过滤器及部分 Media3 源码复制入同一个 base APK。**尚无独立 browser Split APK。**
- R0 Browser 开关是运行时禁用，installed=true / delivery=built_in 为当前实际状态。不能重复安装 Browser split 到仍内置 Browser 的 base，也不能把关闭开关称作卸载。
- BrowserActivity 目前直接引用 NativeRouteStore、FreshNoteCapture、MediaSniffer、Media3 Player、外观与搜索组件。正式拆包前必须梳理真实依赖，确保 Core 不直接引用未安装的 Browser 类。
- APK split 必须与设备已装 Core base 同包名、同 versionCode、同签名证书；Flutter AOT 代码不能任意在发布后插入旧 APK。

## 2. 已提交源码

| 文件 | 具体用途 |
| --- | --- |
| native/android/BrowserSplitInstallPolicy.kt | 纯 Kotlin fail-closed 共用安全预检，检查模块 ID、Split 名、包名、versionCode、APK SHA-256、体积、签名指纹、可信来源、当前 base 是否仍内置 Browser、重复安装 |
| native/android/test/BrowserSplitInstallChecks.kt | 40 项纯 JVM 正反例，涵盖本地/官方 HTTPS、错误源、版本、证书、身份、伪造、重复安装 |
| native/android/test/BrowserSplitInstallPolicyTest.kt | Android JUnit 的同一组检查包装 |
| tools/browser_split_release.py | 对真实 base 和 browser split 使用 aapt/apksigner 验证 Android 包名、签名、版本和 splitName；流式计算散列，外部工具执行后复核，两端一致才生成 JSON offer |
| tools/test_browser_split_release.py | 8 项 Python 用例，用模拟 Android SDK 输出覆盖拒绝错误版本/签名/包名/损坏归档/恶意 URL 等 |
| scripts/bootstrap.sh / scripts/bootstrap.ps1 | 将新 Kotlin 生产源与检查源加入生成的 Host，原有 Browser/Media 功能入口不变 |

### Offer JSON 字段

schemaVersion=1；moduleId=browser；format=android_split_apk；
packageName=dev.omniflow.omniflow；splitName=browser；
versionCode=已验证的 APK 版本；sha256=APK 文件 SHA-256；
sizeBytes=APK 字节数；signerSha256=已验证签名证书指纹集合；
source=local 或 network；downloadUrl=网络版官方发布地址或 null；
trustedNetworkIndex=false（此发行工具绝不声称外部索引已经可信）。

示例命令（只读签名 APK、生成描述，**不会下载或安装**）：

    python3 tools/browser_split_release.py --base core.apk --split browser.apk --output browser.offer.json

    python3 tools/browser_split_release.py --base core.apk --split browser.apk --url https://github.com/sunsimilarsun/OmniFlow/releases/download/v1/browser.apk

缺少真实签名 APK、Android SDK 工具、证书/版本/模块名称不一致均拒绝。
**网络模式必须在客户端额外验证仓库索引真实性**，不能相信网络返回的 trustedNetworkIndex 布尔值。当前工具生成的 offer 不是签名发布索引。

## 3. 后续统一安装路径（本轮未实现）

- 本地：系统 ACTION_OPEN_DOCUMENT 由用户选择 APK → 限额流式复制到私有临时区 → APK 签名与 manifest 提取 → 同一 preflight → 系统安装确认。
- 网络：由可信签名索引确定 ID/版本/哈希 → HTTPS 有界下载到同一临时区 → 同一 preflight → 系统安装确认；应审查重定向域名和下载大小。
- Android 安装采用 PackageInstaller 的 MODE_INHERIT_EXISTING（非重新安装其他包），经用户确认后读取 PackageManager splitNames、签名及版本，才能标记真正安装成功。
- 安装失败、取消和中断不能删除旧用户数据；停用不等于卸载，卸载 Split、回滚升级与持久回执需单独验收。
- 不支持任意 DEX/SO 下载、反射注入，也不下载执行未经验证的模块代码。

## 4. P1 下一步：真实 Split 构建实验

1. 在隔离测试应用构建一个签名/版本匹配的 base + browser Split APK，实测 MODE_INHERIT_EXISTING 安装。
2. 将 Browser 的 Activity / UI / 网页脚本和过滤组件迁出 base，媒体播放与下载留给 Media；Core 保留最小 API/Router/安装器。
3. 通过 Kotlin/Flutter 共用安装状态驱动模块中心，不提前显示虚假“安装成功”。
4. Linux 和 Windows Bootstrap 构建应可重现；确认没有未授权的 GitHub Actions 自动触发。
5. 验收安装、取消、签名错误、版本错误、网络中断、权限撤销、重启、覆盖升级、Reader、Router、Media3 的真实设备行为。
6. 完成全量回归后才更改 Browser delivery，并开放真正的“网络安装 / 本地安装”。

## 5. 已执行测试与未执行测试

- **PASS**：Kotlin 生产源码 SHA 与 GitHub blob 完全一致，本地 kotlinc 编译，40/40 纯 JVM 策略用例通过。
- **PASS**：Python 发行工具 SHA 与 GitHub blob 完全一致，8/8 单元测试通过（Android SDK 命令结果为模拟）。
- **NOT_RUN**：完整 Flutter/Android/Gradle/JUnit/Robolectric、真实签名 APK/系统安装、设备/Provider/覆盖升级、网络签名索引验证。

**本轮交付是可运行的预检策略与真实签名发行工具，不是可直接下载安装的模块。**
