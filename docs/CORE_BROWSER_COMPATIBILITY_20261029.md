# Core 13：修复浏览器接口不兼容

用户安装 Core 12 后打开 Browser ZIP，显示“浏览器接口不兼容”。Core 13（`0.3.4+13`）修复外部 ABI 的压缩规则。覆盖安装新 Core 后重新打开浏览器，保留现有 Browser ZIP 和应用数据。

## 原因与修复

Core 12 使用 `-keep,allowoptimization` 保留公共接口。R8 看不到外置 ZIP 的子类，把 `HostedBrowserScreen` 和 `HostedModuleScreen` 的各 9 个开放生命周期/手势方法变成了 `public final`；`BrowserHostActivity.builtInScreen()` 也被 final 化。Browser ZIP 仍重写这些方法，因此类型加载失败。

此前“351 个方法/字段引用存在”的检查遗漏了继承与访问约束。签名验证和入口自检也没有创建真实浏览器页面，不能覆盖这个错误。

- 静态及生成的共享 ABI 规则均移除 `allowoptimization`，保留公共/受保护接口、嵌套类型和继承行为。其余代码继续使用 R8，资源继续裁剪。
- Core 产物校验直接检查两个屏幕宿主的 18 个开放方法；配对二进制校验检查外置子类、方法覆盖、调用种类及跨 ClassLoader 访问约束。
- 两个 Core 构建脚本和 Browser Release 构建脚本接入二进制检查；发现冲突会拒绝交付。
- 浏览器加载失败时显示受限的具体错误类型，便于定位；不显示异常中的网址、用户文字或私有路径。

## 回归证据

证据目录：`D:/Android/Builds/OmniFlow-core-browser-compat-20261029/`。

旧 Core 12 APK 的实际 DEX 检查发现 18 项宿主契约 final 化和 14 项 Browser ZIP 重写冲突。JVM 独立父/子 ClassLoader 的四个开放/关闭对照均符合预期：开放接口可创建子类，仅更改相同方法的 final 标志即实际抛出 `IncompatibleClassChangeError`。

最终 APK 的大小、SHA-256、源码提交、原生测试及二进制回归结果记录在该目录的 `build-info.json`。保留原 Browser ZIP v1，签名和模块版本无需变更。

交付 APK：`artifacts/OmniFlow-Core-0.3.4+13-arm64-test.apk`，17,323,818 字节（16.52 MiB），ARM64 Release，最低 API 24，沿用测试证书。SHA-256：`5737c8b3bf24636e4aafdbd82be63733e06bc032c04cb9fc1fa6b96dd7b81f8e`。

- 实际 Core 13 APK 与同一 Browser ZIP 的二进制检查：0 项冲突；两个宿主的 18 个方法保持可重写。
- 签名、版本、Core 源码一致性和业务隔离检查通过。
- Android Core 61 项通过，无跳过；Python 460 项中 446 项通过、14 项按环境跳过。
- 本轮没有修改 Dart 行为，未重复运行此前的 Flutter 完整测试。

没有连接 Android 设备。本机 JVM、Robolectric 和 DEX 检查不能替代手机的 ART、WebView、联网和页面行为验收。Core 12 的旧 APK 不应继续用于此次浏览器测试。
