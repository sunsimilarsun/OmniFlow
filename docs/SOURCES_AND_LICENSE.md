# 来源与复用说明

## 本包代码来源

本次 Router v0.1 是围绕 OmniFlow 需求**独立编写的演示实现**，没有把 Quick Search 的 Kotlin/Compose 源码直接复制进来，也没有包含第三方字体、图标文件、APK 或私有文件。

### 公开参考

- Quick Search (MIT) — https://github.com/teja2495/quick-search 。借鉴 Alias、搜索引擎与 App 交互的产品功能设计。
- Flutter Platform Channels 官方文档 — https://docs.flutter.dev/platform-integration/platform-channels 。MethodChannel 原生桥通信。
- Android Intent — https://developer.android.com/guide/components/intents-filters 。使用 ACTION_VIEW 与 Intent 分发。
- Android 包可见性 — https://developer.android.com/training/package-visibility/declaring 。按 intent 查询 Launcher 应用，不申请全量查询权限。
- flutter_inappwebview 6.1.5 — https://pub.dev/packages/flutter_inappwebview/versions ，Apache-2.0。
- shared_preferences 2.5.5 — https://pub.dev/packages/shared_preferences/versions/2.5.5 ，BSD-3-Clause。

依赖的具体传递许可证以安装后 Flutter/Pub 解析的依赖包许可证为准；发布前必须汇总并保留必要的第三方声明。项目自己的发行许可证尚未确定，本包不擅自为 OmniFlow 指定最终开源/闭源方式。

## 验证状态

依赖和技术文档已做公开信息核对；本环境未运行 Flutter、Kotlin/Gradle 编译或设备测试。
