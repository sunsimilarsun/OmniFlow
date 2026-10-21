# P0 Android Host 重构验收说明

分支：`refactor/native-router-host-p0`。本阶段保留一个 APK，不拆分独立 App。

## 已调整

- 唯一桌面 Launcher Activity 为原生 Kotlin `RouterEntryActivity`，透明主题 `OmniFlowRouterTheme`，独立 `taskAffinity`，`singleTask`，`excludeFromRecents=true`。
- Native Entry 实现搜索输入、快捷规则、别名搜索、指定 App / Activity / 系统默认路由、明确错误弹窗；不会启动 Flutter Engine / WebView。
- 现有 `MainActivity: FlutterActivity` 保留为**按需**打开的功能宿主。点击“设置”可继续使用原有搜索来源管理、本机应用/联系人/日历搜索、无障碍入口；`internalBrowser` 才创建现有 Flutter `BrowserPage`。
- 原有 `RouteRepository` / `SharedPreferencesAsync` 完全不修改。Kotlin P0 使用只读适配器读取 `FlutterSharedPreferences.preferences_pb` 的同一个 JSON 规则键；文件存在但解码失败时明确报错且不清空数据。
- Linux 与 Windows 的 bootstrap 均同步新增 Kotlin 文件、创建新 Launcher、修改 Flutter Main 的导出与 affinity。GitHub CI 检查 Launcher 唯一性、权限和完整 Flutter 编译。

## 特别说明

- **还没有**实现多文档 BrowserActivity；P0 的内置浏览器暂时使用 Flutter workspace 任务。这属于 P2。
- **还没有**添加 HTTP(S) 作为系统默认浏览器的 Intent Filter、快捷方式和磁贴；分别属于 P1/P2。P0 先避免应用被误设为不完整的默认浏览器。
- 原生入口暂未复制 Flutter 原版联系人/日历本机搜索与毛玻璃 BackdropFilter 效果；原功能仍存在于按需打开的 Flutter Host 中。
- P0 的偏好文件 protobuf 只读解析是**过渡兼容层**，不是长期推荐的写入方案。P1 应实现一个唯一写入者的原生规则仓库、迁移测试和配置变更通知，避免长期依赖插件内部文件格式。
- 无障碍仍然保持现有的最小注册，不增加读取屏幕或自动点击。
- Flutter Host 与 Router Entry 使用**不同 affinity**，因此按需启动的 Flutter workspace 可以在最近任务中显示，而路由入口本身不显示为独立卡片。

## CI 与真机验收

在 GitHub Actions 执行 bootstrap、`verify_native_host.py`、`verify_glass_theme.py`、`verify_local_search.py`、`flutter analyze`、`flutter test`、APK 构建。

装机后逐项测试：

1. 升级安装保留原数据，点击图标出现透明原生搜索窗口，不闪现 Flutter / WebView。
2. 原有规则及自定义指定 App 可直接从原生快捷栏执行；执行失败只有明确错误，不切换其他应用。
3. 输入 `g 圆锥曲线` 解析别名，网址编码正确；输入 `g` 仅切换搜索来源。
4. 点击“设置”启动原 Flutter 宿主，可修改旧规则；返回再进原生入口应读取更新后的规则。
5. 指定内部浏览器打开 URL 时才加载 Flutter 页面；最近任务中的 Flutter workspace 独立于 Router Entry。
6. 返回键、前后台、桌面多次启动、输入法顶栏、深色模式、不同 ROM 的透明效果和任务显示正常。
7. 若规则损坏，显示错误而不静默恢复默认规则。
8. 冷启动和热启动在真机采集耗时、PSS/RSS；不能仅由静态检查宣称性能已达标。

建议真机验收通过后再合并到 `main`；PR 暂不自动发布面向普通用户的版本。
