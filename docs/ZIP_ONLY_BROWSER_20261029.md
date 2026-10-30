# ZIP 唯一模块交付：浏览器首批

用户已明确决定删除 APK 模块安装方式。Core 是 Android 应用，仍以 APK 安装；可选业务模块只以同签名 ZIP 交付。旧 Split APK 安装器、策略、解析器、会话账本、RPC、安装权限及 Split 构建/发行工具已从当前源码移除。历史文档和既往发布只是记录，不是备用安装方案。

当前支持 `z1_probe` 和 `browser`。浏览器 ZIP 要求 Core `0.3.1+10` 或更高及接口 v1；旧 Core 9 不支持浏览器宿主。模块中心“浏览器 → 安装 ZIP”，安装后“打开”；“管理 ZIP”可更新、重新验签、自检和回退。

## 浏览器实现与宿主

沿用现有浏览器代码，没有另写简化 WebView：`BrowserScreen` 保留多标签、阅读、保存、历史/书签、嗅探、脚本、过滤等逻辑；`BrowserSubscriptionsScreen` 保留过滤订阅页面。两者仍归 browser。它们通过 Core 的 `HostedBrowserScreen` v1 接口使用 `BrowserHostActivity`，系统 Activity 的创建、生命周期、结果回调和手势分发由固定宿主转交。完整开发验证包仍有薄 `BrowserActivity` 包装器，Core 交付包不包含这些业务实现。

`BrowserZipEntry` 是唯一允许的浏览器入口。安装完成前重新验签最终私有只读文件，并检查宿主接口与自检。每次打开浏览器也重新核对文件哈希、签名、模块身份、Core 版本与自检；不通过则显示错误，不执行其他入口。没有动态添加系统 Activity，也没有反射 Android Activity 内部字段。

ZIP 包含 Browser AAR 的 DEX、私有 OkHttp/Okio 依赖及已签名的 public suffix 资源。仅 `okhttp3.*`、`okio.*` 及固定 suffix 资源从浏览器自身加载，避免 Core 的传递依赖覆盖它们；Core/Android/Kotlin 接口仍由父加载器提供。Core ABI 不进入 ZIP；浏览器实现不进入 Core APK。登记版本是元数据，界面显示最近操作结果，避免“自检通过”与“待核验”矛盾。

## 更新与失败

不同模块使用独立 active/previous 登记和私有目录，Z1 不会覆盖浏览器。全应用一次只处理一个 ZIP 操作。升级先完成验签和自检再切换登记；错误包、低版本、签名错误不会覆盖旧版本。登记持久化失败报告不确定并保留已校验文件。进程死亡不会自动重试安装；用户可以重新验证或回退。已打开页面使用原版本，更新/回退后应关闭旧页面再重新打开。

停用浏览器后，已有浏览器和订阅页面再次进入前台会退出。其他业务模块尚未转成 ZIP，界面显示待交付，不提供 APK 安装按钮。

## 可复现构建

参数 `$d8Jar` 指向当前 AGP 8.9.1 缓存中的 `builder-8.9.1.jar`（内含 D8 8.9.32），避免 SDK Build Tools 35 的旧 D8 无法处理 Kotlin 2.1 元数据。

使用已有 Flutter 3.35.7、JDK21、Android SDK36、Gradle8.12；输出目录必须是新目录：

```powershell
.\scripts\build_browser_zip.ps1 -Output D:\Android\Builds\OmniFlow-browser-zip-new -Python C:\Users\sun\AppData\Local\Python\pythoncore-3.14-64\python.exe -D8Jar $d8Jar -RunTests
```

脚本生成 Core 和独立 Browser 库、运行可选定向测试、D8 编译并签署浏览器 ZIP，最终只交付 Core APK 与 Browser ZIP。只使用本地 debug 签名；没有 GitHub Actions、自动发布或 main 合并。

## 验证边界

本轮本地证据：Android/Robolectric 定向 15/15；Flutter 模块中心 13/13；Python 405 项中 393 通过、12 条件跳过；Dart 定向分析无问题。Core APK 与 Browser AAR 编译成功，浏览器 DEX 打包和 JAR 签名验证通过。155 次生产源码与构建目录逐文件比较一致。实际 APK 为 `0.3.1+10`，不含浏览器界面实现和旧安装器；APK 与 ZIP 使用同一证书。PowerShell/Bash 构建脚本语法检查通过；新聚合脚本的各构建步骤已分别执行，未另跑一次全新目录的聚合命令。

本地产物位于 `D:/Android/Builds/OmniFlow-browser-zip-20261029/artifacts/`：`OmniFlow-Core.apk` 和 `OmniFlow-Browser.zip`，各附 SHA-256 文件。本轮未发布 GitHub、未运行 Actions、未合并 main。手机上原 Core 9 需先更新到 Core 10，再从浏览器行选择 ZIP，不能把它装入 Z1 诊断入口。

测试与产物清单见本轮 `D:/Android/Builds/OmniFlow-browser-zip-20261029/build-info.json` 和 `validation/`。Android 模拟单元测试验证导航和页面重建，不代表真机联网、浏览器 ZIP 的 ART 加载或完整站点兼容验收。真实设备需安装新 Core，再安装 browser ZIP，验证打开网页、重启再打开、订阅页面、更新/回退与错误包。
