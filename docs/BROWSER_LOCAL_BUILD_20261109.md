# Browser 0.1.1-dev · Windows 本地编译与优化

2026-11-09 在 Windows 完成独立 Browser 的 Android 编译、完整单测、Lint、R8 优化及 APK 签名检查。原远端候选只有 JVM/HTTP 检查；本报告补充实际 Android 构建证据，不代表已经安装或真机验收。

## 源码和产物

- 基线：`feature/browser-standalone-v1-20261109`，`412a2b8ea209ba018addeccedb680d1926fe71bb`。
- 实现提交：`c01768f4545f5e06e7eb44b4659770a5ac9dca8c`。
- 本地分支：`codex/browser-build-optimize-20261109`。
- 工作树：`D:/Documents/git/OmniFlow-browser-20261109`。
- applicationId：`dev.omniflow.browser`；版本 `0.1.1-dev` / `2`；minSdk 24 / targetSdk 36。
- 交付与最终原始证据：`D:/Android/Builds/OmniFlow-browser-20261109/final/`。
- `build-result.json` 状态为 `LOCAL_WINDOWS_BUILD_PASS`，构建前后输入指纹同为 `058ff634638e7f707e3da8cbb9cfd36589de7519ec0b2b68a70ccc0572f4cf7c`。构建开始时源码干净；报告生成没有再改 Browser 输入。

| 安装包 | 字节 | SHA-256 |
|---|---:|---|
| `OmniFlow-Browser-0.1.1-dev-2-benchmark.apk` | 338,053 | `f778f24602f7eb9022585221ddb6c9b0f272bbfe8a3572e67e23d8eb011cce08` |
| `OmniFlow-Browser-0.1.1-dev-2-debug.apk` | 2,167,567 | `e8ca54246b1ecc7cfb481270c8925379df88ae6625066e31f7c28228f3eb82b8` |

推荐安装 benchmark：非 debuggable，启用 R8 和代码/资源联合裁剪。Debug 留作诊断。两包均通过 APK v2 签名验证，证书 SHA-256 为 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`，使用本地 Android debug 证书，非生产发布签名。最终 APK 没有打包原生库，WebView 由 Android 提供；不能称为包含 ARM64 原生二进制。保存了 `mapping-benchmark.txt` 供后续反混淆诊断。

## 修复与优化

1. 全部操作菜单原本直接排列四行按钮，横屏/分屏高度不足时底部功能被裁掉。现固定标题，操作区随可用高度滚动，保留导航状态、图标复用及点击行为。
2. 推荐过滤订阅原本同时设置 AlertDialog 的 message 和 items，Android 会以说明替换列表。现先显示两条列表，说明放入选中后的确认框；取消不会新增订阅或下载。
3. renderer 退出后标签没有 WebView，历史列表原先的可空 `loadUrl` 无效果。历史导航现复用显式地址导航路径，按用户选择重建页面，完整保留查询参数。
4. 系统手势 Insets 的字段读取放在 API 29 条件内，消除两项 NewApi Lint 错误，保留 minSdk 24。
5. 开启 AGP 8.13.2 的 R8 代码/资源联合裁剪，生成小体积安装候选。这是打包配置及实际体积证据，不是手机启动或帧率提升的测量。
6. 修正 Android 单测无法编译 `com.sun.net.httpserver` 的问题，改用测试依赖 MockWebServer；慢流测试以真实 socket 成功写入量独立验证取消，没有删除预算、重定向或超时断言。
7. Windows 构建脚本记录输入指纹、真实执行命令、两变体 JUnit/Lint、版本、文件大小、哈希及签名；支持有界 worker、离线缓存和显式 Robolectric 运行库目录。纯 JVM 脚本明确列出需要 Gradle 执行的 Android UI 测试。

## 实际验证

| 检查 | 结果 | 证明范围 |
|---|---|---|
| Benchmark 单测 | 123/123，通过；0 失败/错误/跳过 | 包括真实 HTTP/DNS 与 Robolectric Android UI；不是压缩 APK 真机执行 |
| Debug 单测 | 123/123，通过；0 失败/错误/跳过 | 与同一源码绑定的完整检查 |
| Lint Benchmark | 0 错误，30 警告 | 未添加 baseline 或关闭错误检查 |
| Lint Debug | 0 错误，27 警告 | 未隐藏现有警告 |
| 两版 APK 编译 | 成功 | Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0；JDK 17 编译 toolchain，Gradle 进程 JDK 21 |
| 版本/身份/签名/原生库目录 | 通过 | `aapt2 dump badging`、`apksigner verify`、ZIP 目录检查 |
| 本地 Python HTTP 夹具服务 | 11/11，通过 | `fixture-service.log` |
| 独立 JVM HTTP/DNS 定向复核 | 19/19，通过 | `jvm-http/focused-result.json` 绑定其实际输入；这 19 项也包含在最终 Gradle 总数内 |

新增 8 项 Android UI 回归：3 项短屏/搜索菜单/导航按钮，2 项推荐订阅确认，3 项启动/销毁/renderer 恢复及历史导航。Robolectric 使用 API 33，并非真机 Chromium。受控 HTTP 复核观察到应用采样 32,768 B、慢流成功写出 36,864 B（源 4 MiB）；DNS 释放后晚到 HTTP 数为 0，不泛化为所有网络环境的预读量或速度。

剩余 Lint 警告主要涉及硬编码组合文字、API 注解、版本提示、备份规则、浏览器启用 JavaScript、应用级单例及 View 构造器。两变体报告逐条归档；本轮没有宣称零警告。

实际最终命令：

```powershell
& .\apps\browser\tools\build_browser.ps1 `
  -Gradle 'D:\Android\Gradle\gradle-8.13\bin\gradle.bat' `
  -AndroidSdk 'D:\Android\Sdk' `
  -Output 'D:\Android\Builds\OmniFlow-browser-20261109\final' `
  -IncludeDebug -Offline `
  -RobolectricSdkDir 'D:\Android\Builds\OmniFlow-b10-validation-20261028\robolectric-runtime'
```

最终 Gradle 构建 5 分 19 秒；有 73 个可复用任务，但两变体完整 `test*UnitTest` 均实际执行。所需新测试依赖提前在线解析，最终构建使用离线模式；没有把依赖准备也称为全程离线。

## 初次失败及边界

保留 `baseline/gradle-browser.log` 的 HTTP 单测编译失败、`lint-initial.log` 的新测试依赖未缓存失败、`tests-first.log` 与 `junit-first-debug/` 的首轮 121/123，以及 `lint-first-debug.xml` 的两处 API 检查错误。首轮 Debug 执行期间仍有源码更新，仅作为诊断记录；固定导航修复后 3 项生命周期定向全部通过。短屏测试曾强制滚至尾部空白导致按钮顶部少 1 px，改为滚到按钮实际边界，仍要求完整可见、原 220 px 高度和点击回调，不放松可达断言。最终冻结源码后两变体完整重跑通过。

本机 `adb devices` 无设备：没有安装、覆盖升级、真实网站/输入法/文件选择/权限/视频全屏、Media 双 APK 联调或帧率验收。Android 构建不替代这些检查。

原有支持边界继续有效：Activity 重建仍按 URL 恢复标签而非完整 WebView 前进后退栈；脚本保存仍包含同步持久化，未完成主线程 I/O 专项优化；DASH/保护媒体的支持范围未扩展。详细能力边界见原始源码交接。

未触发 GitHub Actions，未 push、PR、合并或发布。原 `D:/Documents/git/OmniFlow` 的 main 仍为 `e8124b2abdf18abe6072d6a66773807f7c9e5b9c`，原未跟踪 `.metadata` 和 `android/` 保留。
