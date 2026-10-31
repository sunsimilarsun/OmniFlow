# OmniFlow Search S1 + S2：公开应用搜索诊断与可维护适配规则库

日期：2026-10-31  
仓库：`sunsimilarsun/OmniFlow`  
基线：`feature/search-v0227-demo-parity-20261031` @ `672789ffc1cb427ab95d0110cd1966a91b408643`  
新分支：`feature/search-s1-s2-app-adapters-20261031`  
候选版本：`0.22.8-dev+13`，独立包名仍为 `dev.omniflow.search`

## 功能边界

- Android 并不要求所有 App 实现标准 `ACTION_SEARCH`。拥有启动 Activity 不能推断内部关键词搜索。
- Android 11+ 的包可见性筛选可能让 `resolveActivity()` 或 `queryIntentActivities()` 返回空，即使目标 App 仍可用**包名限定的 Intent** 启动。
- 本轮继续保留 `SearchManager.SearchableInfo`、`ACTION_SEARCH` 自动发现；增加数据文件定义的**包名 + HTTPS 搜索 URL** 候选和更清晰的可见性诊断。
- **候选不等于可用**。即使系统能解析 VIEW handler，也不证明能真正接收搜索词。用户必须通过试运行进入正确的 App 搜索结果并亲自确认；失败不得保存为有效来源，也不得自动换到浏览器、其他 App 或猜测私有 Activity。
- 不用 Accessibility 自动点击、不请求默认桌面/Shortcut Host、不使用 `QUERY_ALL_PACKAGES`，不读取其他应用的 ContentProvider、AppSearch 私有索引。

## S1 · 公开协议发现 / 诊断

### 现有标准扫描继续保留

`NativeAppSearchDiscovery.discover` 在后台读取 `SearchableInfo` 和已公开的 `ACTION_SEARCH` 接口，仍检查 Activity exported/enabled/调用者可见权限，最多记录 120 个标准搜索入口；未发现不等于不支持。

### 新增包名约束的 URL 处理入口探测

`SearchAppAdapterRegistry.probe(context, spec)` 仅针对数据表指定的包名构建 `ACTION_VIEW + HTTPS 搜索 URL + setPackage(target)`，使用 `PackageManager.MATCH_DEFAULT_ONLY` 查找公开目标、验证其 package/exported/enabled/权限。状态明确分为：

| 状态 | 含义 | 是否保证内部搜索 |
| --- | --- | --- |
| `HANDLER_FOUND` | 找到目标 App 的匹配公开 VIEW 处理器 | 否，必须试运行 |
| `NO_PUBLIC_HANDLER` | App 在本次查询中可见，但未发现该模板的处理器 | 否，允许手动尝试 |
| `NOT_VISIBLE_OR_MISSING` | App 可能未安装，也可能被包可见性过滤 | 未知，不误报不支持 |
| `QUERY_FAILED` | PackageManager 查询失败 | 未知，不误报不支持 |

**当用户主动试运行时**，即使包可见性使预查询结果为空，Android 可以尝试 `startActivity()`，但必须始终 `setPackage(target)`，也只在 `public_deeplink` 情况下允许这条受限路径；目标未处理即失败，绝不静默转浏览器。此行为符合 Android 官方对包可见性与启动 Intent 的区别：<https://developer.android.com/training/package-visibility/automatic>。

扫描摘要报告：可见的公开 Launcher App 数量、这些 App 中有多少具备**公开搜索接口证据**、适配规则候选数、已发现匹配 VIEW handler 的候选数。数字只描述*本次系统可见范围*，不把未知 App 算作“不支持”或“已支持”。

## S2 · 数据驱动的搜索适配规则

新增数据文件 `apps/search/app/src/main/assets/app_search_adapters_v1.json`，和 Kotlin 执行逻辑独立。初始仅包含四个已知 URL 搜索格式的**候选**：

| 名称 | 包名 | 搜索模板证据 | 目标 App 搜索能力 |
| --- | --- | --- | --- |
| Google 地图 | `com.google.android.apps.maps` | 官方 Maps URLs 文档：<https://developers.google.com/maps/documentation/urls/get-started> | 仍需此设备试运行 |
| YouTube | `com.google.android.youtube` | 已知网页搜索 URL 格式 | 未验证 |
| 哔哩哔哩 | `tv.danmaku.bili` | Search 原有网页搜索格式 | 未验证 |
| 知乎 | `com.zhihu.android` | Search 原有网页搜索格式 | 未验证 |

**Google Maps 官方网页文档并非验证所有第三方搜索目标版本的证书。** YouTube/B站/知乎的网页模板更不等于这些 Android App 必然接管并搜索。本项目不会为了“覆盖率”制造未经测试的 Deep Link 成功记录。

配置结构为：

```json
{
  "schemaVersion": 1,
  "adapters": [
    {
      "id": "my-search",
      "name": "示例应用搜索",
      "packageName": "com.example.search",
      "urlTemplate": "https://search.example.com/?q={query}",
      "evidence": "user_supplied",
      "referenceUrl": ""
    }
  ]
}
```

自定义规则支持直接在 Search 设置页的**备份与维护 → 导入应用搜索适配器 JSON（候选规则）**中粘贴导入。先进行完整解析及安全校验，再由用户二次确认；仅**替换自定义候选清单**，不覆盖内置模板、已保存搜索来源、快捷入口、默认搜索方式和偏好。可通过**复制自定义适配器 JSON**导出以便编辑或备份。

数据校验：
- 固定 schemaVersion 1、严格字段类型和数量（最多 64 条用户候选、128KiB）、ID 与包名格式、同包同链接去重。
- 只接受 HTTPS，URL 必须恰好包含一个 `{query}` 且占位符在查询参数中；禁止 userInfo、fragment、端口、疑似凭据参数。
- 所有用户导入规则的证据等级均在运行时标为 `user_supplied`；不能通过自称 `official_web_url` 直接升级可信度。
- 缺损用户适配器 JSON 保留原始值，不自动清除或覆盖；目录显示非破坏性的读取问题。
- URL 经过同一个 `NativeRouteStore.validateAll` / `NativeRouteStore.resolve` 和 `NativeRouteDispatch.execute`，不创建第二套存储或执行引擎。

### 数据容量与候选目录

原已保存搜索来源仍最多 200 条，加上已保存用户快捷方式最多 64 条；本轮只将**候选入口目录**的增量显示容量从旧的 264 提升到 400（24 条/批），避免扫描发现的 App 搜索候选被列表上限隐藏。**不提高持久化规则容量，也不修改历史 JSON Schema。**

## 用户操作流程

1. 打开 Search → 菜单 → 搜索来源与快捷入口 → 从入口目录添加。
2. 选择**应用内部搜索**类别，查看标准 ACTION_SEARCH 与模板候选。结果会显示是否检测到系统处理器，状态为“候选/待验证”。
3. 点击需要的模板的**试运行**，发送测试关键词“测试”到明确包名。未发现处理器的候选也可尝试，但系统无法启动时明确报错、不保存。
4. 返回 Search，明确确认**目标 App 是否实际展示了“测试”的搜索结果**。仅经人工确认才添加规则；打开 App 首页、跳浏览器或展示无关内容都应选“未正常打开”。
5. 已添加规则继承 Search 的原有启停、Dock、设默认、排序、删除和导出功能；下一次执行仍绑定同一包名与模板。

## 真实限制 / 下一阶段

- 无法通过公有 Android API 自动推断每个 App 的私有搜索 Activity、私有 URL 参数或内部数据库。
- 该版本的 JSON 规则库目前支持**HTTPS 查询 URL 型**的包名约束适配；公开 ACTION_SEARCH/Activity 继续由原扫描器支持。其他专用 Intent/Deep Link 的可视化配置可在后续 S3 适配向导中扩展，不把未实现类型冒充已支持。
- 真机人工试运行是“用户确认”，尚无跨版本持续验证回执；目标 App 升级/卸载后，仍可能失效。后续可按包版本记录并复验，不应长期显示“永远可用”。
- 无障碍控件填写/文本剪贴板回退放在后续独立评估，不加入本轮默认行为。

## 测试与交付

新增 `SearchAppAdapterRegistryTest.kt`、`tools/test_search_s1_s2_adapters.py`。覆盖严格 JSON 校验/恶意 URL 拒绝、用户模板身份、未验证状态、目标包绑定、系统可见性分类、Catalog 试运行确认、独立 Search 边界和分页容量。

**本候选尚未执行 Windows Android Gradle、正式 JUnit、Lint、APK 编译/签名、真机验证。** 不能把 v0.22.6 已验证的 Windows APK 编译结论作为本次 S1/S2 通过证据。没有触发 GitHub Actions、没有合并 main，也不使用 Mac。

### Windows 本地编译

```powershell
git fetch origin
git switch feature/search-s1-s2-app-adapters-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_u1_compact_manager tools.test_search_u2_atomic_paging tools.test_search_u3_data_safety tools.test_search_v0227_demo_parity tools.test_search_s1_s2_adapters
powershell -File scripts/build_search.ps1
```

### 真机验收重点

1. 搜索主页和来源管理连续打开/关闭 20 次不闪退；主题、键盘和 SafePage 不回退。
2. 标准 ACTION_SEARCH 候选与新增 HTTPS 链接候选分类准确，数量统计不将不可见 App 计算为不支持。
3. 若 HTTPS 处理器可见，则试运行后用户确认进入真实 App 的关键词结果；未检测到处理器仍可安全尝试，失败不保存，且不能转浏览器。
4. 入口目录展示到 400 条的边界仍可分批展开，200 条存储上限不变。
5. 导入有效/损坏/重复/恶意适配器 JSON 的结果明确，旧来源与快捷入口均保持；重启可继续使用导入的候选。
6. 同签名从 v0.22.6+11 或 v0.22.7+12 覆盖到 v0.22.8+13，保证原有规则 ID、默认来源、快捷方式、导出结构与权限一致。
7. 目标 App 从已安装到卸载/更新后行为正确：不可用时明确告知，不擅自切换 App 或搜索引擎。
