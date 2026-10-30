# Search P0 · 一键添加搜索源与功能直达入口（2026-10-30）

> 后续本地整合、修复与编译检查见 [本轮构建报告](SEARCH_CATALOG_LOCAL_BUILD_20261030.md)。本文 SOURCE_ONLY 说明保留首次源码交接时的状态；设备和第三方 App 功能仍需实际验收。

## 背景与基线

用户反馈：SearchEVO 能在入口目录直接点击添加，而 OmniFlow Search 的直达链接要求填写包名、Activity、URI，操作成本太高。

- 仓库：`sunsimilarsun/OmniFlow`
- 基线：`feature/search-app-shortcut-picker-20261030`（包含独立 Search APK、联系人中文改进、系统快捷方式选择器及公开 Activity/Deep Link 规则）
- 本分支：`feature/search-one-click-catalog-20261030`
- 不改 `main`、不触发 GitHub Actions、不申请 `QUERY_ALL_PACKAGES` 或默认 Launcher/Shortcut Host 角色。
- 只复用 Search 自有 `NativeRouteStore`，不引入第二份规则来源，不复制 SearchEVO 配置。

## 新交互

Search → 设置 → **快速添加** → **从入口目录点击添加（推荐）**。

目录为独立 `SearchCatalogActivity`：
1. 搜索标题、中文关键词、包名；分类筛选“网页搜索”“App 功能直达”“已安装应用”。
2. **网页搜索**：Google、Bing、百度、DuckDuckGo、B站、知乎、YouTube、GitHub、维基百科、Google 地图。采用原 `urlTemplate` 规则格式，点击“添加”写入，不要求用户填写 URL。默认已有 Google/Bing/B站/知乎自动识别“已添加”。
3. **已安装 App**：通过系统公开的 `ACTION_MAIN/CATEGORY_LAUNCHER` 返回的 exported + enabled Activity 得到应用名、包名和组件。点击“添加”生成 Search 的 `actionType=activity` 规则，无需粘贴包名/类名。此功能添加的是**公开的 App 启动入口**，不是访问隐藏 Activity。
4. **App 内功能直达候选**：包含“支付宝扫一扫”“支付宝付款码”“微信扫一扫”三个社区方案示例。只有当前设备检测到指定包的公开 VIEW 处理入口才允许试运行；用户点“试运行”跳转 App，返回 Search 后**必须明确确认功能正确**才可保存。检测通过 ≠ 设备/目标版本的功能经验证。不向用户承诺每个 App 都能使用。没有公开处理器时明确显示“不可添加”。
5. **原有系统选择器**：Search 设置中的“由应用选择快捷功能”仍调用 `ACTION_CREATE_SHORTCUT`，适用由 App 自己公开创建快捷方式的情况。无支持者不能伪造入口。
6. **高级自定义**：原来的手动新增网页、Activity 和 Deep Link 完整保留，但移动到“高级自定义”区。
7. 新增项通过原 `NativeRouteStore.Rule` 保存并参与既有的统一搜索、启停、编辑、删除和规则 JSON 备份。Search 从其他页面恢复时读取同一个规则存储。

## 安全与一致性

- 静态目录只在 APK 源码中声明；不自动拉取/执行第三方 JSON、脚本或远端 URI 列表。
- 对 Alipay/WeChat 的包可见性使用精确 `<queries><package>`，避免 `QUERY_ALL_PACKAGES`。
- App 功能候选在后台对 `ACTION_VIEW + setPackage` 查询公开、enabled、exported 处理器。**结果只是候选资格，不是功能成功证明**；真正的添加需要显式试用确认。
- 保存时在后台重新加载最新规则并用现有 `NativeRouteStore.validateAll` 严格验证，检查语义重复、200 条规则上限、真实 App 启动组件仍存在/Deep Link 公共处理器仍可用，然后沿既有事务写入。
- 已存在但禁用的同一入口也视为已添加，防止导入或多次添加产生重复项。
- 不直接打开第三方 Activity，不在扫描列表时自行跳转；只有用户点击“试运行”才启动候选 Intent。
- App Scheme 均以指定包名分发，没有 `intent://`、任意跨包跳转、无障碍模拟点击、Root/Shizuku 容错。
- 不声称已经实现全部第三方动态或固定快捷方式的枚举：仍受 Android Shortcut Host 资格与目标 App 公共 API 限制。

## 源码边界

| 文件 | 改动 |
| --- | --- |
| `apps/search/app/src/main/java/dev/omniflow/omniflow/SearchEntryCatalog.kt` | 目录数据、中文检索、类型/去重、公开应用发现、功能处理器检测 |
| `apps/search/app/src/main/java/dev/omniflow/omniflow/SearchCatalogActivity.kt` | 目录 UI、分类筛选、一键保存、试运行回执、重复/不可添加状态 |
| `apps/search/app/src/main/java/dev/omniflow/omniflow/SearchSettingsActivity.kt` | 入口目录为首选，原有选择器保留，手动编辑移至高级 |
| `apps/search/app/src/main/AndroidManifest.xml` | 注册非 exported 的内部 Activity，限定包可见性 |
| `apps/search/app/src/test/java/dev/omniflow/omniflow/SearchEntryCatalogTest.kt` | 预设有效性、默认来源去重、中文检索、包名约束、共享规则安全测试 |

## 真机验收

| 场景 | 预期 |
| --- | --- |
| 新装 Search，打开入口目录 | Google/Bing/B站/知乎显示已添加；百度/DDG 等可点击添加 |
| 一键添加百度、返回 Search | 新来源可显示、切换、检索、编辑、导出、删除，中文搜索词正确编码 |
| 连续点击百度或导入重复模板 | 不生成同义重复配置，也不覆盖原规则 |
| 已安装可公开启动的 App | 显示名称/组件来源，点击添加可创建启动入口 |
| 已安装但无公开特定功能的 App | 只能添加公开入口或通过系统创建流程，不能伪造 App 内功能 |
| Android 11+ 包可见性 | 公开 Launcher 活动和预声明 App 候选按系统可见结果显示 |
| 微信/支付宝未安装 | 功能候选不可添加，不跳转到其他应用 |
| 微信/支付宝已安装但 scheme 处理器不可见 | 提示不可添加，无暗中跳转 |
| 处理器可见但目标功能未正常打开 | 用户点“未正常打开”，不保存 |
| 试运行正确且用户确认 | 可保存为 Deep Link 规则，返回主搜索后可点击启动 |
| 版本更新、应用卸载、后台进程回收 | 失效入口明确失败，不自动改为其他包名 |
| 搜索结果与规则存储 | 旧来源可用，原规则编辑/导入/导出行为不回归 |
| 返回、旋转、深浅主题、IME、大字体 | 设备 UI 完整验收 |

## 本轮证据与后续门禁

本轮只完成 GitHub 源码、测试源与文档，**不是 APK 已编译或真机结果**。

Windows Codex 本地步骤（需要已安装 JDK17、Android SDK/Gradle）：

```powershell
git switch feature/search-one-click-catalog-20261030
powershell -File scripts/build_search.ps1
```

此脚本已有 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 门禁。编译修复后优先用真实 Android 设备核对未安装/已安装状态、权限与功能实测，并保留失败样例。用户未批准 GitHub Actions，**不运行**。

## 参考来源（只作为目录候选依据）

- Android package visibility: https://developer.android.com/training/package-visibility/declaring
- Android app shortcut creation: https://developer.android.com/develop/ui/compose/system/shortcuts/creating-shortcuts
- SearchEVO 功能介绍：https://sspai.com/post/69506
- 支付宝 URI 的通用格式：https://github.com/AlipayDocs/open-docs
- 社区候选 URI：https://github.com/ddgksf2013/AppScheme 和 https://github.com/shelken/Url-Scheme

**特别说明**：微信/支付宝内的专用路径属于社区候选，不是经过目标 App 官方逐版本保证的稳定接口。Android 公开处理器检测与“用户试运行确认”均不可替代实际设备/目标 App 版本的回归测试。
