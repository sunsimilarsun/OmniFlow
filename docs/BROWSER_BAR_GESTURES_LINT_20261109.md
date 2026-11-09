# Browser 0.1.2-dev · 搜索框手势与 Lint 整理

2026-11-09 已完成 Windows 本地编译、两变体完整测试、Lint、R8 优化和 APK 签名检查。最终证据目录为 `D:/Android/Builds/OmniFlow-browser-bar-lint-20261109/verified/`，`build-result.json` 为 `LOCAL_WINDOWS_BUILD_PASS`。安装与真机交互未验收。

- 源码提交：`4fb16b74286e4ae88b4e1ad8cfa165e5d68cd81a`；分支：`codex/browser-bar-lint-20261109`。
- 工作树：`D:/Documents/git/OmniFlow-browser-20261109`；应用 ID：`dev.omniflow.browser`。
- 版本：`0.1.2-dev` / versionCode `3`；minSdk `24`，compileSdk / targetSdk `36`。
- 本轮使用 Windows 本地构建；未触发 GitHub Actions，未安装或进行真机验收。

## 已实现交互

1. 主页右侧菜单按钮放入底部搜索框，保留 48 dp 点击区域；点按地址文字进入搜索，点按菜单按钮展开全部操作。
2. 从底部搜索框内起手：右滑后退、左滑前进、上滑展开全部操作。滑动超过系统触摸阈值即取消原控件点击；达到识别距离只触发一次。超过触摸阈值但未达到识别距离的短拖、多指和取消不会变成点击或快捷命令。
3. 搜索编辑状态保留输入框选字等系统交互；搜索框手势不等待网页 DOM 回调，渲染器缺失时仍可打开菜单。网页顶部下滑、左右内缘手势继续独立配置；设置页移除失效的“上滑 · 底栏”选项，普通保存保留旧 `up` 偏好字段。

## Lint 实质修复与局部例外

| 项目 | 本轮处理 |
|---|---|
| `SetTextI18n` | 动态标签、数量、脚本与订阅说明使用字符串资源及位置占位符；保留原文、换行和 `@run-at` 字面量。 |
| `StaticFieldLeak` | 订阅管理单例明确持有 `Application`，由 `applicationContext` 获取，不保存 Activity。 |
| `UseRequiresApi` | 渲染进程退出回调使用 `@RequiresApi(O)`，限定 API 26+ 系统回调；不提高 minSdk。 |
| 备份声明 | 保留 `allowBackup=false`，添加 `fullBackupContent=false`；Android 12+ 云备份、设备迁移分别排除全部 9 个存储域。依据：[Android 备份规则](https://developer.android.com/identity/data/autobackup)。 |
| 依赖更新提示 | 升级适用依赖；受 compileSdk 限制的版本单独固定，见下表。 |

保留的例外均有局部理由，没有全局 Lint disable、baseline 或只检查部分规则的配置：

- `SetJavaScriptEnabled`：仅标注启用网页 JavaScript 的配置函数；继续禁用文件/内容访问、混合内容和自动窗口，无高权限原生 JS 桥。
- `ViewConstructor`：仅两个必须接收回调、只由代码创建的 View（`BrowserChromePanel`、`FloatingResultScroll`）。
- `ChromeOsAbiSupport`：仅标注现有 ARM64 ABI 约定；最终是否包含原生库由 APK 检查确认。
- `NewerVersionAvailable`：仅 OkHttp / MockWebServer 两条 5.4.0 依赖声明，保留 compileSdk 36 兼容边界。
- `tools:targetApi="33"`：位于 Manifest 的 application 节点，作用范围包括其子树，用于较新声明属性；构建会移除，不改变运行时最低版本。依据：[工具属性说明](https://developer.android.com/studio/write/tool-attributes)。

**两变体最终 Lint 均为 0 错误、0 警告。** 这不等于整份 Gradle 日志无 warning：现有 Android 兼容 API 弃用提示及 `android.r8.optimizedResourceShrinking` 的 experimental 提示仍保留，未用全局抑制隐藏。本轮按用户要求处理剩余 Lint，没有扩大为整体 Android API 迁移。构建脚本现在拒绝任何 Lint 错误或警告，也拒绝失败或跳过的 JUnit 测试。

## 依赖与兼容边界

| 依赖 | 原版本 → 本轮版本 | 官方来源 / 限制 |
|---|---|---|
| AndroidX WebKit | 1.14.0 → 1.18.0 | [官方发布说明](https://developer.android.com/jetpack/androidx/releases/webkit#1.18.0)；系统 WebView 实现仍由设备提供。 |
| OkHttp / MockWebServer | 4.12.0 → 5.4.0 | [Maven 发布元数据](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp/5.4.0/okhttp-5.4.0.pom)；5.5.x Android AAR 要求 compileSdk 37，当前固定 5.4.0；依据 [5.5.1 官方 AAR](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp-android/5.5.1/okhttp-android-5.5.1.aar) 内的 `aar-metadata.properties`。 |
| 测试 JSON | 20240303 → 20260814 | [JSON-java 官方发布](https://github.com/stleary/JSON-java/releases/tag/20260814)；属于测试依赖。 |
| Robolectric | 4.14.1 → 4.17 | [官方发布说明](https://github.com/robolectric/robolectric/releases/tag/robolectric-4.17)；属于测试依赖。 |

网络验证器适配 OkHttp 5 的非空响应体，纯 JVM 工具同步更新所需运行库。保留现有导航、权限、广告过滤、用户脚本及 Media 交接边界；本轮未增加 Core、Media 或 Flutter 运行时依赖。

新增 UI 测试使用 Robolectric API 33；JDK 17 下日志提示 API 36/37 模拟需要 Java 21，这不代表执行了 API 36/37 测试。benchmark 启用 R8 代码/资源裁剪且实际 APK 非 debuggable；两包均已通过 APK v2 签名验证，使用本地 Android debug 证书，不是生产签名。

## 测试诊断与失败记录

以下文件均位于 `D:/Android/Builds/OmniFlow-browser-bar-lint-20261109/`。早期失败保留，不由后续单项结果覆盖。

| 阶段 | 实际记录 | 证据 |
|---|---|---|
| 首轮 Debug 单测 | 执行 135 项，5 项夹具断言失败 | `first-validation.log`、`junit-first-debug/` |
| 升级 Robolectric 后 | 执行 135 项，仍有 1 项失败 | `second-tests.log`、`junit-second-debug/` |
| 早期最终构建尝试 | `FAILED`，未产生可交付产物记录 | `final/build-result.json`、`final/gradle-browser.log` |
| focused-1 | 单项仍失败，WebView 测量尺寸正常但实际边界为零 | `gesture-focused-1.log`、`gesture-focused-1.xml` |
| focused-2 / 3 | 测试夹具编译失败：`setFrame` 不可覆写，`layout` 为 final；方案已移除 | `gesture-focused-2.log`、`gesture-focused-3.log` |
| focused-4 | 仅该单项完成，1 项、0 failure、0 error；不等同完整回归 | `gesture-focused-4.log`、`gesture-focused-4.xml` |

夹具修正包含为导航测试补入已完成的历史记录，以及在 PAUSED 主循环中执行延迟点击。最后一项失败定位于 ShadowWebView 的代理 ViewDelegate 未实现 `setFrame`；测试仅通过 View 公开位置 setter 补齐 viewport，仍使用真实 View 边界和父层级进行命中检测，没有覆写可见性结果或放松产品断言。

## 最终验证与交付

最终证据目录为 `D:/Android/Builds/OmniFlow-browser-bar-lint-20261109/verified/`；同级 `final/` 是失败记录，不是交付目录。构建开始时 Browser 源码干净，构建前后输入指纹均为 `eaf94265afd0c3428b4eaf7b0b9ac6599ac8cf9b2e00ae69ffcc41c4c2b9c044`。

| 验证 | 结果 |
|---|---|
| Benchmark / Debug JUnit | 各 135 项通过，均 0 失败、0 错误、0 跳过；两变体完整任务均实际执行 |
| Benchmark / Debug Lint | 均 0 错误、0 警告；原始 XML 已归档 |
| Python HTTP 夹具 | 11 项通过，见上级目录 `fixture-tests.log` |
| Android 构建 | Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0；Gradle 进程 JDK 21，编译/测试 toolchain JDK 17；最终 Gradle 耗时 3 分 16 秒 |
| APK 身份与签名 | `dev.omniflow.browser`，`0.1.2-dev` / `3`，min24 / target36；两包 v2 签名通过，证书与上一版相同 |
| 原生库 / R8 | 两包均未携带原生库，系统提供 WebView；优化包 R8 与资源裁剪完成，保存 `mapping-benchmark.txt` |

| APK（均位于最终证据目录） | 字节 | SHA-256 |
|---|---:|---|
| `OmniFlow-Browser-0.1.2-dev-3-benchmark.apk` | 385,146 | `f0f467c70295b11e3507d3c517e4b7d6a67fc43148792cba505033023444b846` |
| `OmniFlow-Browser-0.1.2-dev-3-debug.apk` | 2,292,573 | `1af530860d52c35c00ce3600b3b4d72a0ef2b95f39a5493b96ebea69e9f9385a` |

交付使用 benchmark 优化包；Debug 用于诊断。证书 SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。交付文件哈希已再次计算核对，见 `delivery-verification.json`。优化包相对上一版增加 47,093 字节，包含本轮依赖与功能变动；未声称手机性能或体积较上一版提升。

最终命令（先在线准备依赖，再进行此次离线构建）：

```powershell
& ./apps/browser/tools/build_browser.ps1 -Gradle D:/Android/Gradle/gradle-8.13/bin/gradle.bat -AndroidSdk D:/Android/Sdk -Output D:/Android/Builds/OmniFlow-browser-bar-lint-20261109/verified -IncludeDebug -Offline -RobolectricSdkDir D:/Android/Builds/OmniFlow-b10-validation-20261028/robolectric-runtime -MaxWorkers 1
```

未验收：安装升级、真实 WebView 触摸与系统边缘手势冲突、横屏/分屏/键盘交互、手机性能、真实 Browser–Media 双 APK 联调。模拟测试不能替代设备证据。本轮没有推送、创建 PR、合并 main、发布或触发 GitHub Actions。
