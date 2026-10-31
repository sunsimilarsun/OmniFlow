# OmniFlow Search U1：紧凑来源管理 UI 交接（2026-10-31）

## 基线与目标

- 仓库：`sunsimilarsun/OmniFlow`
- 用户已确认 `0.22.3-dev+8` 的“搜索来源与快捷入口”菜单不再闪退。
- 开发基线：`fix/search-sources-menu-crash-20261031` @ `7c832bbe29455b0e26f233a7324c7aa3c4c897fa`。
- 本轮分支：`feature/search-u1-compact-source-manager-20261031`
- 候选：`0.22.4-dev+9`，包名仍为 `dev.omniflow.search`。
- 开发优先级：**视觉一致性 > 操作效率 > 新搜索功能**。本轮执行 U1，不开发 OCR、QR、历史或跨 App 查询，也不更换 Search 后台引擎。

## 实际修改

1. `SearchSettingsActivity.kt` 将“搜索来源与快捷入口”作为设置首页的首要部分，之后再显示快速添加、本机搜索范围、外观与备份维护。
2. 使用单个紧凑的玻璃条目取代每条规则多排工具栏：左侧 40dp 类型图标；中间名称（突出有效默认来源）及状态/别名/搜索栏标记；右侧 48dp 启停控制与 48dp 更多操作。
3. 右侧 `PopupMenu` 包含：设为默认搜索方式、显示/隐藏搜索栏、编辑、上移、下移、删除。不会在点击菜单时自动执行危险操作，删除仍有确认。
4. 已选择的应用快捷方式显示在同一个列表内。点击可查看详情；菜单可以删除，但仍需确认，删除仅影响 Search 私有存储，不影响原 App 或桌面图标。
5. 加入简单筛选：按名称、别名、包名或 URL 模板匹配；类别为全部/网页搜索/应用内部搜索/快捷入口。过滤只改变 UI 显示，不修改原始规则列表、ID、权威 JSON、默认来源或 Dock 映射。调节顺序时使用原始索引而非筛选后序号。输入采用 120ms 合并刷新；过滤框及选中类别仅在 Activity 状态中保存以应对旋转，不写入规则 JSON。
6. `SearchSourceViewPolicy.kt` 是纯 Kotlin 的显示归类与 NFKC/大小写规范化匹配逻辑，无 Android 查询和持久化副作用；增加其 JUnit 测试。
7. `OmniNativeUi.kt` 补充原生纵向省略号图标。其他玻璃配色与安全窗口配置保持稳定版本。
8. `build.gradle.kts` 提升 versionCode 至 9，可在同一测试签名下从 +8 覆盖安装。

## 不允许破坏的行为

- 主 Search 窗口仍保持透明 `Theme.OmniFlowSearch.Frosted`；Settings 和 Catalog 继续使用**不透明的** `Theme.OmniFlowSearch.SafePage`，不恢复导致闪退风险的嵌套全屏跨窗口模糊。
- 维持左侧“默认来源”图标，Dock 仅显示可接收查询词的来源，点击立即搜索、无选中模式。
- `NativeRouteStore`、`NativePickedShortcutStore`、`SearchSourcePolicy`、搜索协议、权限和原有身份引用均未更改。
- 筛选不应影响原始规则的上移/下移、取消编辑、导入导出和跨应用快捷功能的精确打开。
- 新功能全部限定在 UI 层；仍不导入旧 Core 的 Room/Flutter 数据。

## 已完成验证与尚需验收

- 已提交完整源码（GitHub 独立分支），并新增 `SearchSourceViewPolicyTest.kt` 与 `tools/test_search_u1_compact_manager.py`。
- 远端源码**20/20 项静态断言通过**，包括菜单操作存在、48dp 触控目标、分组筛选、Stable SafePage、默认执行和升级版本。
- **本候选 Gradle、JUnit、Android Lint、APK 打包、签名及真机/模拟器：NOT RUN**。历史 v0.22.3 的 Windows 构建通过不等于本候选通过。未调用 GitHub Actions，未合入 main。

### Windows 本地验收（不使用 Mac）

仓库根目录执行：

```powershell
git fetch origin
git switch feature/search-u1-compact-source-manager-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_frosted_window tools.test_search_glass_consistency_20261031 tools.test_search_settings_crash_recovery_20261031 tools.test_search_u1_compact_manager
powershell -File scripts/build_search.ps1
```

### 真机验收标准

1. 连续打开/退出管理页至少 20 次，不闪退；管理页和目录页使用 SafePage 主题。
2. 每条规则紧凑显示，无多排按钮；启停开关、更多菜单点击目标不小于 48dp，在深浅主题和大字号下可访问。
3. 设置默认方式及 Dock 显隐正确、重启生效；点击来源 Dock 后直接搜索，不产生“选中模式”。
4. 按中文、别名、包名筛选无错误；类型切换只影响可见项目，清空筛选可恢复所有记录。
5. 筛选为局部结果时，使用上/下移仍调整原始规则顺序且不会改错对象。
6. 已选快捷方式可在统一列表找到，详情/删除正确，并保留删除确认。
7. 覆盖升级 `0.22.3-dev+8` → `0.22.4-dev+9` 后，原规则、默认来源、排序、快捷入口和权限设置保持。
8. 检查窄屏、屏幕旋转、输入法遮挡、长名称和无来源/损坏存储的安全视图。

下一轮 U2 再考虑 RecyclerView、增量刷新、稳定身份更新事务和搜索排序优化；先以真机体验为验收。GitHub Actions 每次执行仍需用户明确批准。
