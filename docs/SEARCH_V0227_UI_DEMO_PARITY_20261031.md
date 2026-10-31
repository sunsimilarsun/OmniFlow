# OmniFlow Search v0.22.7 · Android / v0.21 HTML Demo 双向 UI 对齐

日期：2026-10-31  
仓库：`sunsimilarsun/OmniFlow`  
**真实 APK 基线**：`codex/search-v0226-build-20261031` @ `33b271352c0aa689ddcf7a438e422b4b87196e94`，其发布包 `omniflow-search-v0226-dev-20261031-33b27135` 已有 Windows 本地构建记录（83/83 JUnit、51/51 Python 门禁、Lint 0 error）。  
新独立分支：`feature/search-v0227-demo-parity-20261031`；候选版本：`0.22.7-dev+12` / `dev.omniflow.search`。

## 对齐原则

用户上传的 `OmniFlow_Search_UI_v0.21_Direct_Search_Glass.html` 是离线浏览器交互原型，不是可直接执行 Android Intent、读取联系人或发起跨 App 操作的真实客户端。**以真实 Android 能力、既有稳定数据契约为行为基准；以 HTML Demo 的玻璃材质、层级、间距及视觉组织为布局参考。** 双向调整，不将原型虚构的设备数据当作真实搜索能力。

优先级：**视觉一致性 > 操作效率 > 新搜索功能**。只修改 Search 独立 APK，不接入 Core、Flutter 或其他模块的业务依赖。

## 本轮 Android 源码改动

| 屏幕 | 原生 v0.22.6 | v0.22.7 原生源码候选 | 对应 Demo |
| --- | --- | --- | --- |
| 搜索主页 | 只有搜索栏、结果和 Dock | 增加“本机优先 · 多来源搜索”次级文字、范围入口、全部/应用/快捷入口/联系人/日程/设置横向标签 | Demo `search-helper`、`filter-strip` |
| 搜索框 | 左侧持久化默认来源、清除、菜单 | 删除顶部默认来源名称的视觉占位；保留默认图标，菜单用纵向省略号 | Demo `search-icon`、`search-more` |
| 结果 | 直接显示全部混合结果 | 按当前视觉标签筛选已检索的本机结果，并显示匹配数量标题；**不改变实际查询、授权、路由或排名**。结果缓存用于点击分类时立即重绘，不重复访问联系人提供者 | Demo `results-hint`、`result-list` |
| 空白主页 | 可显示已配置的一键直达来源 | 明确区分快捷直达、未配置时提示文字；不增加尚未实现的历史或常用应用推荐 | Demo 空白主页经调整 |
| 底部 Dock | 仅 `dockVisible` 的可传词来源，点击即搜 | 保持原协议，修改仅为间距和玻璃头部；不出现“选中来源”模式 | Demo v0.21 最终 `direct-search` |
| 主菜单 | 系统选择列表 Dialog | 增加原生玻璃底部菜单 `SearchGlassMenu`，使用文字和图标列出已有实际操作；OEM 绘制异常时自动使用原平台 Dialog 回退 | Demo `unitSheet('Search 菜单')` |
| 来源管理 | U1 紧凑行、筛选 Spinner、24 条分页 | 增加真实计数的三项统计块（网页/应用搜索/快捷入口），以水平分类 Chip 代替可见 Spinner；规则稳定 ID、筛选分页、删除确认保持 | Demo `unified-summary`、`unified-filters`、`unified-card` |
| 入口目录 | 搜索、分类 Spinner、可发现公开协议、试运行确认 | 分类改为横向玻璃 Chip；旧 Spinner 保持内部状态与类别契约，扫描/入库逻辑未更改 | Demo 入口目录示意 |
| SafePage | Settings/Catalog 独立**非透明**安全窗口 | **不改**，继续在不透明稳定背景上绘制玻璃控件，避免再次引发子页面崩溃 | Demo 的背景应表现为稳定底色而非声称透视桌面 |

新增 `SearchResultScope.kt`（纯结果展示映射）、`SearchGlassMenu.kt`、`SearchResultScopeTest.kt` 和 `tools/test_search_v0227_demo_parity.py`。仅新增原生用户界面展示，不修改联系人/日历权限、不增加新搜索后端、不改 U1/U2/U3 的存储和快捷方式安全策略。

## Demo 双向调整

更新后的 HTML 原型在本次对话中交付 `OmniFlow_Search_UI_v0.22.7_Parity.html`（**对话文件，并非仓库中的 APK 或 Android 资源**）。它由用户原始 v0.21 HTML 衍生，保留离线示例和既有搜索交互：

1. 来源列表改为紧凑行 + 已启用状态 + 右侧“更多”菜单，来源类型统计与 Android 对齐；包含名称筛选、分类筛选、渐进加载示意。
2. 新增独立“入口目录（演示）”页面，模拟筛选和试运行说明，**不伪造真实应用扫描结果**。
3. 菜单与原生五个既有操作对应：统一管理、刷新本机搜索、主题、来源名称显隐、启动诊断。真实 Android 系统版本决定是否支持跨窗口模糊。
4. 删除对搜索历史和常用应用推荐已实现的暗示；原生尚未提供搜索历史（网页原型的 localStorage 记录不是原生数据）。
5. 删除快捷方式在底部 Dock 中充当关键词搜索目标的视觉描述；Dock 只包含网页搜索和可接收关键词的公开应用内部搜索。
6. 已配置但已被删除/停用的默认来源在 Demo 中保持为不可用，不静默改成别的搜索方式。
7. 原型备份 JSON 与 Android `search_rules_v1` schema 不互通；明确标注各自范围，尤其不能把演示快捷 Intent 视为 Android 可以直接导入的真实 Intent。
8. HTML 通过 Node.js JavaScript 语法检查；仍需浏览器视觉验收。示例联系人、快捷入口、应用列表仅作为演示状态使用。

## 已验证与未验证

- 用户此前反馈 `v0.22.3` 的来源管理菜单可进入；v0.22.6 的 Windows 本地编译/JUnit/Lint 有 Release 记录，**但不是 v0.22.7 代码已通过构建的证据**。
- v0.22.7 已在独立 GitHub 分支提交源码并增加静态回归测试；更新的 HTML 已执行 `node --check` 语法检查。
- **v0.22.7 的 Android Gradle/JUnit/Lint、APK 打包、签名、覆盖升级、真机与屏幕截图对比：NOT RUN**。当前环境没有 Android SDK/Gradle。未运行 GitHub Actions，未修改 main。
- 原生子页面不透明 SafePage 仍被作为稳定性前置条件；新底部菜单虽有平台回退，仍需各厂商真机点击验证，不能将源代码断言等同于 OEM 兼容确认。

## Windows 本地编译（不用 Mac）

在仓库根目录：

```powershell
git fetch origin
git switch feature/search-v0227-demo-parity-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_frosted_window tools.test_search_glass_consistency_20261031 tools.test_search_settings_crash_recovery_20261031 tools.test_search_u1_compact_manager tools.test_search_u2_atomic_paging tools.test_search_u3_data_safety tools.test_search_v0227_demo_parity
powershell -File scripts/build_search.ps1
```

脚本使用本地 Windows/JDK17/Android SDK36 的 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。编译后核对 versionCode12 及与 0.22.6 相同签名，再执行 `adb install -r`；禁止因测试不便清除正式数据或卸载原 APK。

## 真机 UI 验收优先序

1. Search 主界面透明磨砂；设置/入口目录 SafePage 不闪退；主菜单连续打开和关闭 20 次（底部菜单/系统回退均可点击）。
2. 与本对话更新 HTML 对照浅色、深色、禁用系统模糊、输入法弹出/关闭及各种壁纸对比度。
3. 搜索框默认来源图标不受底部 Dock 点击影响；底部只显示可接收关键词的搜索来源，任何点击立即使用当前输入词执行。
4. 横向结果标签切换时不会产生新的权限请求或更改搜索类型；切回“全部”恢复原有结果；结果卡片操作和状态提示保持。
5. 来源管理 3 个真实数量统计与已保存数据一致，类别筛选/100 条分页/启停/菜单设默认/编辑/排序/删除保持数据一致。
6. 目录页分类标签与原来 Spinner 的类别索引/保存结果一致，不触发额外真实发现扫描。
7. 从 0.22.6+11 同签名覆盖升级到 0.22.7+12 后，规则、默认来源、已选快捷方式、权限和外观偏好保持。
8. 在系统限制不支持新菜单绘制时，必须能够回退到标准 Android 菜单；捕获崩溃堆栈而不是清除数据。

## 非目标与下一步

不增加搜索历史、扫码/OCR、跨 APK Notes/Todo、自动替换默认来源或 Android Launcher Host 角色。先验收 UI 一致性、启动稳定性和已实现搜索能力，再计划新的搜索功能。本轮不调用 GitHub Actions，继续遵守每次明确批准要求。
