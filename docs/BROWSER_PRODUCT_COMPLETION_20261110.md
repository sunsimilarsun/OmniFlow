# Browser 0.2.0 · 首页、设置、会话与收藏完善

2026-11-10，按用户要求落实[完整功能设计](BROWSER_FUNCTIONAL_DESIGN.md)中的入口命名、异常反馈、首页、统一设置、会话恢复和收藏管理。当前候选为 `dev.omniflow.browser`，`0.2.0-dev` / versionCode `4`，minSdk 24、compileSdk / targetSdk 36。

## 实现范围

- 菜单“净化”更名“阅读模式”；“下载”分为普通文件系统管理器与 Media 媒体任务；“设置”集中现有手势、站点权限、订阅、脚本和下载入口。站点清理明确 Cookie 与其他数据的保留范围，脚本说明列明有限 `GM_addStyle` / `GM_info`。
- 原生首页展示最多 12 项固定收藏、6 条可关闭的最近访问及空态，点击搜索提示进入底部搜索编辑，避免重复输入框。首页不发远程请求，也不交由隐藏网页处理内缘手势。
- 六项常规偏好持久保存：首页、默认搜索引擎、会话恢复、近期记录显示、历史记录、系统/浅色/深色主题。主题刷新控件和首页，不重建 WebView；Reader 与网页内容不保证随主题变化。
- 冷启动恢复最多 8 个标签网址、标题及当前索引；非当前标签惰性创建。异常退出先询问，保留损坏记录时暂停写入，关闭最后标签清除会话。渲染器崩溃后经过旋转仍保留暂停状态，显式刷新才能重建。
- 收藏沿用旧存储，新增标题/网址搜索、文件夹、编辑、排序、删除确认和固定首页。删除文件夹将收藏移回未分类；严格校验新写入，旧记录不静默清理。
- 分享文本先预填，含嵌入网址的普通语句可作为关键词搜索；非法地址可编辑纠正，超长输入不截成另一地址。标签满时提供替换当前页；页面网络错误、HTTP 错误和下载归属均有明确反馈。

## 本地验证与交付

**最终 Windows 本地构建通过。** 交付只使用 `D:/Android/Builds/OmniFlow-browser-completion-20261110/verified/`，其 `build-result.json` 状态为 `LOCAL_WINDOWS_BUILD_PASS`。

- 运行源码：`f72e1410886cc242bbead97923b59cef5a46b823`；主体实现：`de0c77de694b8d0158443fcdfd5a9afbeab8d62b`。
- 分支：`codex/browser-product-completion-20261110`；工作树：`D:/Documents/git/OmniFlow-browser-20261109`。
- 构建前后 Browser 输入指纹一致：`52369ced8eb527584b0327a32c3d44d6e647e1ca32edc10b7fbba3becd120c35`，开始构建时 Browser 工作树干净。

| 检查 | 最终结果 |
|---|---|
| Benchmark / Debug JUnit | 各 189 项通过，0 失败、0 错误、0 跳过；本次两变体完整任务均执行 |
| Benchmark / Debug Lint | 各 0 错误、0 警告，原始 XML 已归档 |
| Python HTTP 夹具 | 11 项通过，见上级目录 `fixture-tests.log` |
| 优化 APK | R8 代码与资源裁剪完成，APK 非 debuggable；未携带原生库，由 Android 提供 WebView |
| 应用身份 | `dev.omniflow.browser`，`0.2.0-dev` / `4`，minSdk 24 / targetSdk 36 |
| 签名 | 两包 APK v2 验证通过，与 0.1.2 使用同一本地 Android debug 证书，非正式生产签名 |

相对上一版新增 54 项测试，覆盖偏好校验、原生首页、深浅主题、旧收藏兼容及非法编辑保护、收藏与首页联动、外部输入、持久会话、恢复弹窗旋转、标签上限和渲染器异常。Android 界面回归使用 Robolectric API 33，不是实际 Chromium 或手机交互验收。Lint 零警告不代表 Gradle 日志没有兼容 API 弃用及实验性 R8 提示；没有新增全局 Lint 禁用或 baseline。

| APK（位于 `verified/`） | 字节 | SHA-256 |
|---|---:|---|
| `OmniFlow-Browser-0.2.0-dev-4-benchmark.apk` | 414,954 | `7eb234dc0ff93bfcbadf66d3863f2d67ae5fca0b3aa0f6337ccb01323916e9d1` |
| `OmniFlow-Browser-0.2.0-dev-4-debug.apk` | 2,725,394 | `7e9ff1775672504345c319be1dfa80f32523a06db205013b49fd1836296d105e` |

交付使用 benchmark 优化包，Debug 留作诊断。证书 SHA-256 为 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。构建使用 Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0，Gradle 运行于 JDK 21，编译与测试 toolchain 为 JDK 17；最终 Gradle 耗时 3 分 56 秒。

最终执行命令：

```powershell
& ./apps/browser/tools/build_browser.ps1 -Gradle D:/Android/Gradle/gradle-8.13/bin/gradle.bat -AndroidSdk D:/Android/Sdk -Output D:/Android/Builds/OmniFlow-browser-completion-20261110/verified -IncludeDebug -Offline -RobolectricSdkDir D:/Android/Builds/OmniFlow-b10-validation-20261028/robolectric-runtime -MaxWorkers 1
```

诊断目录：`D:/Android/Builds/OmniFlow-browser-completion-20261110/`。首轮 Kotlin 编译成功；首轮 Debug 183 项测试中 7 项失败，原始记录保留于 `validation-first.log` 和 `first-debug-junit/`。其中分享语句含网址被过度拒绝已修正；弹窗测试补齐主线程事件派发，保留原错误反馈和数据保护断言。恢复提示期间新链接、旋转和渲染器恢复边界另加回归。第一份冻结候选 `de0c77de` 在 `attempt-1/` 中两变体各 188 项通过、Lint 0/0、构建验签通过；随后修正深色设置输入框和复选框的主题上下文并增加回归，最终交付以 `f72e1410` 的 `verified/` 为准。早期记录保留，不用后继结果覆盖。

`verified/` 另附 JUnit XML、Lint XML、构建与签名日志、R8 映射和独立交付核验文件 `delivery-verification.json`。优化包比上一版增加 29,808 字节，包含本轮功能；未据此声称真机性能或包体积较上一版提升。

## 验证边界

本轮使用 Windows 本地构建，不调用 GitHub Actions。本机 ADB 没有连接设备；安装升级、实际 WebView、输入法/读屏/三键导航视觉、真实站点和 Browser–Media 双 APK 联调仍未验收。

会话只保存网址、标题和当前索引，不恢复网页表单、滚动位置或完整前进后退栈。收藏空文件夹不单独存储；当前首页仅展示前 12 个固定项目，其余在收藏管理查看。自定义搜索引擎、最近关闭、历史单条删除、无痕、Notes 保存与媒体协议扩展未纳入本轮。
