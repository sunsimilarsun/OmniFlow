# Browser ZIP v2 / Core 13 独立开发交接（2026-10-29）

## 冻结基线与边界

- 仓库：`sunsimilarsun/OmniFlow`
- Core 基线：`8a1781ce74066f1f2d061462d41196d21b39eaa6`（`0.3.4+13`），未修改 Core 公共 ABI。
- Browser 专属分支：`feature/browser-zip-v1-20261029`。原有 `main`、其他模块代码均未合并或覆盖。
- 独立 Git **远程分支已建立**；当前执行容器没有该仓库的本地 checkout，也无法拉取私有工作树，因此**本地 `git worktree add` 为 NOT_RUN**。所有改动只通过 GitHub 文件提交写入专属分支，未触碰本地现有工作成果。
- **ZIP v1 格式仍不变；本轮 Browser 内容版本改为 `versionCode=2`，且新包最低 Core 版本为 `13`。**
- 历史已签 Browser v1 包（最低 Core 10）不追溯更改，原本支持回退；从 v1 升级到不同内容的 v2 必须升版本（Core 安装器拒绝同版本不同内容更新）。
- 仅 Browser ZIP 包含 BrowserScreen / BrowserSubscriptionsScreen、WebView 策略、Reader、书签/历史、脚本、ABP 过滤和 OkHttp/Okio 私有实现。Core 继续只提供 BrowserHostActivity、HostedBrowserScreen、ZipBrowserEntrypoint、OptionalFeaturePorts 和 MediaCapabilityRouter。
- Core 13 的 R8 宿主开放方法不可再次使用 `allowoptimization`；实际配对二进制检查不能只数成员引用。

## 本轮已提交实现

1. `native/android/BrowserActivity.kt`：
   - 保留全部真实 Browser UI、标签页、历史、书签、Reader、用户脚本、ABP 和媒体嗅探，不使用简化替身。
   - 移除对旧 `MediaPlayerActivity` 的显式类名启动，改由 Core 13 `MediaCapabilityRouter` 调用 `media.play`、`media.download`、`media.library`、`media.saved_candidates`。
   - 媒体下载只在用户明确确认后发送 `confirmed=true`，会话内同一请求使用稳定幂等键。匹配已有资源时只把完整、确认为相同 URL 的缓存当作完整文件；对状态不确定的任务不自动重试。
   - Media 缺失、停用或 ABI 不兼容时由用户明确选择第三方播放器或分享链接；不携带 Cookie/Authorization。
   - Notes 使用 Core `RouterNoteCapturePort`；缺失时提供复制与分享，不伪造 Notes 写入回执。
   - 统一 WebView 的 stop/监听器解绑/子 View 清理/destroy；关闭标签时取消嗅探队列，过期页面回调不得注入脚本；文件下载的 MIME/UA 经过校验，错误提示不包含私有 URL。
   - Android 13+ 注册返回手势回调，关闭 Browser 时解除注册；Android 旧版本仍走宿主原有返回流程。
2. `native/android/BrowserSubscriptionManager.kt` / `BrowserSubscriptionsActivity.kt`：关联活动屏幕计数；屏幕全关闭后不再由自动检查唤起订阅下载，独立规则 worker 空闲 15 秒后允许线程退出，已提交的更新任务仍可完成。
3. `native/android/test/BrowserZipIntegrationTest.kt`：新增 Media 四能力请求、重复点击幂等、敏感 Header、已有缓存状态判断测试；保留真实 Browser 恢复与 ZIP 页面选择测试。
4. `tools/package_browser_zip.py`：新 Browser ZIP 声明 `minCoreVersionCode=13`，不把 Core 代码装回 ZIP。
5. `tools/test_package_browser_core13.py`：独立 Python 离线打包契约测试（合成 DEX，仅检验 ZIP 元数据/依赖守卫，不算 Android 构建）。
6. `scripts/build_browser_zip.ps1`、`scripts/build_browser_zip_release.ps1`：默认模块版本 2；测试模式包含 Browser Robolectric；前者新增可选 `-Core13Apk`，对真实 Core 13 Release APK 执行签名、ZIP 成员与跨 ClassLoader/R8 二进制检查。

## Windows 本地构建及 Core 13 配对

必须在**实际含 Flutter 3.35.7、JDK、Android SDK 36、Gradle 缓存、D8 和与 Core 13 相同证书的开发机**执行。下例路径仅示意，须替换为本机现有文件；`-Output` 要求为新目录。

```powershell
.\scripts\build_browser_zip.ps1 `
  -Output 'D:\Android\Builds\OmniFlow-Browser-Core13-v2-new' `
  -FlutterSdk 'D:\Android\Flutter\flutter-3.35.7' `
  -AndroidSdk 'D:\Android\Sdk' `
  -D8Jar 'D:\Android\Sdk\build-tools\35.0.0\lib\d8.jar' `
  -DebugKeystore 'D:\Android\User\debug.keystore' `
  -Core13Apk 'D:\Android\Builds\OmniFlow-core-browser-compat-20261029\artifacts\OmniFlow-Core-0.3.4+13-arm64-test.apk' `
  -ModuleVersion 2 `
  -RunTests
```

该入口先编译独立 Browser Feature AAR 和 HTTP 私有依赖，打包真实 DEX 至 `OmniFlow-Browser.zip`，使用本地测试证书签名；随后读取输入的 Core 13 APK，检查包名/版本 `13`、完整 JAR 签名、证书 SHA-256 相同、ARM64 Release 形态，以及实际 DEX 的方法重写、可访问性、调用指令、跨 ClassLoader 兼容。

输出目标（仅在脚本成功结束后存在）：

- `artifacts/OmniFlow-Browser.zip` 与 `.sha256`
- `artifacts/OmniFlow-Core.apk`（输入 Core 13 APK 的副本）与 `.sha256`
- `core13-browser-pair.json`（Core/ZIP 身份签名）
- `core13-browser-binary-info.json`（实际 DEX/R8 继承和调用检查）
- Gradle `testDebugUnitTest` 报告（`-RunTests` 时）

正式生产签名另用 `scripts/build_browser_zip_release.ps1` 并提供明确的生产证书环境变量，**不能以测试密钥冒充生产签名**。本轮未执行任何 GitHub Actions、未创建 PR、未触发 CI、未合并 main。

## 验收记录（不能把源码检查当成设备成功）

| 项目 | 本轮状态 | 证据/限制 |
| --- | --- | --- |
| Core 13 基线、源文件归属、公共能力契约 | SOURCE_CHECKED | 从 GitHub 实际分支读取 |
| Browser 架构/隔离/版本/脚本检查 | SOURCE_CHECKED：16/16 | 静态规则，不包含 Kotlin 编译 |
| Python `test_package_browser_core13.py` | NOT_RUN | 当前执行环境无法直接获取工作树 |
| Browser `:feature:testDebugUnitTest` / `:feature:testReleaseUnitTest` | NOT_RUN | 当前执行环境无 Android SDK/Gradle |
| 独立 AAR/D8 ZIP 实际打包 | NOT_RUN | 无 Flutter/Android SDK 与待测输出 |
| Browser ZIP JAR 签名、Core 13 APK/ZIP 签名配对 | NOT_RUN | 未产生本轮签名 ZIP |
| R8 后实际 DEX 二进制继承/跨 ClassLoader 检查 | NOT_RUN | 缺少新构建 ZIP 与配对 APK 文件 |
| Android 真机：打开页面、多标签、恢复、脚本、过滤、Reader、媒体嗅探 | NOT_RUN | 未连接 Android 设备 |
| Android 真机：Media/Notes 未安装、停用、升级、回退及 ActivityResult | NOT_RUN | 未连接 Android 设备 |

**本轮没有 Browser ZIP 候选二进制或实际构建成功日志。禁止把以上脚本或旧 Browser ZIP 冒称新候选。**

## 遗留事项、风险及 M00 最小契约需求

1. **P0 / 必须本地编译验收**：分别执行 Browser Debug/Release 测试，生产签名视发行身份选择；以真实 Core 13 APK 配对签名和 R8 继承校验，保留输出 SHA-256 与 Gradle/JAR 验证日志。有错误必须按失败源码修复。
2. **P0 / Media 实际安装不可代替静态检查**：当前 Core 13 基线 `MediaZipEntry.hostReady()` 仍为 `false`，独立 Media ZIP 的设备端能力回执尚无法作为本 Browser 的成功证据。Browser 保留用户明确选择第三方播放器的完整降级路径。
3. **P1 / M00 最小内部宿主改动建议（不需要变更 Core 公共 ABI）**：Core `BrowserHostActivity` 在异步 ZIP delegate attach **之前**收到 `onNewIntent` 或 `onActivityResult` 时，当前不会暂存重放；可能丢失脚本文件选择、导出或二次导航结果。请 M00 在宿主内部实现有界、一次性重放的事件缓冲，delegate `onCreate` 成功后、`onResume` 前派发；处理进程重建以及 URI grant 的边界，新增 Core 宿主测试。Browser 所有者不得自行修改 Core 公共宿主类。
4. **P1 / Core 13 更新失效**：已确认 Core 宿主监听 Browser registration 变动并关闭旧页面，仍需真机覆盖安装、停用/卸载、回退、回到最近任务及脚本回执验收。
5. **P1 / 资源与 WebView 兼容**：页面依赖真正动态 ZIP classpath，需在 Android API 24、33、35+ 验证渲染、下载、用户脚本和 WebView 清理。Python 合成 DEX 契约测试不能代替该项。

**不建议合入 main 或标记 Browser 完成**，直至本地构建、签名、二进制配对和真机验证形成可追踪结果。
