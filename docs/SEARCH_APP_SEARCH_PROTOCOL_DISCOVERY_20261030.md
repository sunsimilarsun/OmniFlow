# Search · 应用内搜索协议自动发现器（2026-10-30）

## 基线与开发边界

- 基线：`codex/search-catalog-build-20261030`，继承已完成本地编译的一键目录/应用快捷方式。
- 本轮工作分支：`feature/search-app-protocol-discovery-20261030`。
- 独立包名：`dev.omniflow.search`。不依赖 Core、Flutter、Browser 或其他 OmniFlow APK。
- 不调用 GitHub Actions、不修改 main、不创建 PR；本轮仅提交源码和测试，未经真机验证不得称为可用 APK。

## 用户流程

Search → 设置 → **自动发现应用内部搜索协议** → 应用内部搜索目录。

打开目录时在后台执行系统查询；用户还可主动点击“重新扫描应用搜索协议”。发现结果按应用名称排序、按包名和 Activity 去重；每项显示系统协议证据及添加条件。点击添加后写入现有 Search 规则库，主搜索页面即可选择该来源，输入关键词通过标准 Intent 传递给目标 App。

只有 `SearchableInfo` 证据的公开搜索入口允许直接添加；仅检测到 `ACTION_SEARCH` 过滤器的入口先发送测试词“测试”，用户返回 Search 明确确认后才能添加。不存在自动启动、自动发送搜索词或自动读取目标 App 内容。

## 发现与协议

| 来源 | 发现及执行方式 | 可信度 |
| --- | --- | --- |
| `SearchManager.getSearchablesInGlobalSearch()` | 读取允许纳入系统全局搜索的公开子集 | 有标准配置的候选 |
| `PackageManager.queryIntentActivities(ACTION_SEARCH)` | 发现系统可见的公开搜索 Activity，逐项检查 exported、enabled 和组件权限 | 标准配置或需试运行的 ACTION_SEARCH |
| `SearchManager.getSearchableInfo(component)` | 对搜到的实际组件核实标准搜索配置 | 标准配置的候选 |
| `Intent(ACTION_SEARCH)` + `SearchManager.QUERY` | 显式指定目标包/组件，按 Android 标准传入用户关键词 | Android 接受 Intent 不代表展示正确结果 |

新规则 `actionType=appSearch` 严格要求 `mode=specifiedApp`、目标包名和公开 Activity 全限定类名，`urlTemplate` 必须为空。查询不放入 URL，也不拼接自定义 Intent extras。编码版本保持 Search 规则 `schemaVersion=1`，原字段和已有 JSON 数据不变。

`NativeRouteStore.resolve()` 单独保存已去前后空格的 `query`；`NativeRouteDispatch` 调用前再次核查目标仍公开、已启用、可访问且仍注册相同搜索协议。失败明确报错，不改用其他目标、不降级为网页搜索。

## 权限与无法发现的类别

- 新增精确 `<queries><intent><action android:name="android.intent.action.SEARCH" /></intent></queries>`；仍不使用 `QUERY_ALL_PACKAGES`。
- 只枚举当前用户和系统允许可见的公开组件；系统搜索清单并非所有已安装应用的搜索清单。包可见性失败时显示“可能不完整”。
- 不猜测未公开的自定义 Deep Link，也不尝试访问任意 ContentProvider、AppSearch 数据库、私有 Activity、厂商隐藏 API 或应用数据。
- 应用内搜索协议与“从应用选择快捷功能”互补；后者继续使用目标 App 的 `ACTION_CREATE_SHORTCUT`。
- 仅在用户选择搜索来源、提交关键词后将该关键词交给第三方 App，用户需自行评估第三方 App 的数据处理方式。

## 静态和设备验收

- 单元测试覆盖协议发现去重、标准配置优先级、actionType 校验、空 URL 查询分离、重复来源判定、需试运行策略。
- 完整本地构建：`powershell -File scripts/build_search.ps1`，运行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。
- 真机：Android 11/14/16；无公开搜索入口/仅过滤器/标准配置；未安装、停用、卸载、升级改版、权限拒绝；跨 App 关键词确认；重复添加与导出/导入/重启恢复；中文、空关键词、长文本；重新扫描结果及性能。
- 现阶段只有 GitHub 源码提交，没有新的 APK、JUnit/Gradle 或真机结果；之前目录分支的测试记录不覆盖此提交。

依据 Android 官方 SearchManager 与 package-visibility 文档：
- https://developer.android.com/reference/android/app/SearchManager
- https://developer.android.com/develop/ui/views/search/search-dialog
- https://developer.android.com/training/package-visibility/declaring
