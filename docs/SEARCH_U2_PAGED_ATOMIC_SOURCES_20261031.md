# OmniFlow Search U2：来源列表分批加载与原子规则更新

日期：2026-10-31  
仓库：`sunsimilarsun/OmniFlow`  
基线：`feature/search-u1-compact-source-manager-20261031` @ `12882d2721c404bf0846c6bbac19bf447bd687ad`  
本轮分支：`feature/search-u2-paged-atomic-rules-20261031`  
候选：`0.22.5-dev` / versionCode **10** / applicationId `dev.omniflow.search`

## 目标与范围

在 U1 紧凑来源管理的基础上改善**长列表性能**和**来源数据一致性**，不改变主 Search 布局、现有搜索协议或用户的快捷方式身份。

坚持 **视觉一致性 ＞ 操作效率 ＞ 新搜索功能**，不重新引入之前触发闪退的 Settings/Catalog 全屏系统模糊。安全窗口保留：

- `SearchMainActivity`：`Theme.OmniFlowSearch.Frosted` 透明磨砂。
- `SearchSettingsActivity`、`SearchCatalogActivity`：`Theme.OmniFlowSearch.SafePage` 稳定窗口、内部玻璃卡片。
- 当前 Android 权限仍仅为 `READ_CONTACTS`、`READ_CALENDAR`；不请求默认桌面权限。

## 已提交源码

### U2A · 原子来源保存

- 新增 `SearchRuleEditPolicy.kt`：比较设置页当时显示的来源快照、用户修改草案和存储中的**最新来源**，纯 Kotlin、无外部依赖。
- `SearchSettingsActivity.saveRules` 改为后台 `NativeRouteStore.update(context) { latest -> SearchRuleEditPolicy.reconcile(...) }`，不再无条件把旧页面完整列表写回。事务仍经原有 `NativeRouteStore` 同步 `loadAll / save / validateAll` 进行，保存失败会重新读取。
- 只改变一条来源的启停、别名、名称、显示于 Dock 等属性时，若目标规则未被其他页面修改，则通过**稳定 ID** 更新，并保留目录中追加的其他来源。
- 单条新增或删除可和无冲突的外部改动合并，不会误删额外来源。
- **同一规则已被修改/删除、规则重排基于过期快照、整份 JSON 导入/恢复存在并发更新时，一律拒绝覆盖、提示重新核对**。不对冲突做静默 last-write-wins。
- JSON 原有 schemaVersion 2、用户保存的默认来源/快捷方式独立存储仍不变；没有旧 Core 数据迁移。

### U2B · 长列表分批显示

- 新增 `SearchSourcePagePolicy.kt`：24 条/批，最多可显示 264 条（200 条规则 + 64 条用户选择的快捷动作），用于管理页和入口目录。
- `SearchSettingsActivity` 每次仅创建当前批次的卡片，底部“继续显示”逐批扩展。名称、别名、包名筛选仍是纯显示操作，排序/删除继续使用原规则 ID 与原索引。
- `SearchCatalogActivity` 不再在每次过滤后一次性创建 80 条：初始 24 条，后续可逐批展开，完整结果不受旧 80 条展示上限影响；保留已有 140ms 输入合并刷新。
- 切换分类或关键词重置显示数量；Activity 旋转后恢复筛选/页数。**没有把筛选状态写入来源规则文件。**

### U2C · 局部刷新

- 设置页保存/刷新来源时尽量只重绘来源集合，保留筛选输入焦点和页面滚动位置；不用重建所有权限开关、外观按钮和 JSON 管理控件。
- 标题数量同步更新；若偏好发生变化（特别是主题），才完整重建页面。
- 原来源管理渲染异常的安全视图、原快捷入口校验/确认、与主界面的直接搜索行为均保留。

## 验证

新增 Kotlin JUnit 测试：
- `SearchRuleEditPolicyTest.kt`：单规则并发更新、新增、删除、同规则冲突、过期排序/整份覆盖拒绝、无修改操作。
- `SearchSourcePagePolicyTest.kt`：首屏 24 条、递增、0 条、末页及 264 上限。

新增 Python 源码门禁 `tools/test_search_u2_atomic_paging.py`，并将历史 U1/视觉/闪退/独立包门禁更新到 versionCode 10 与 `NativeRouteStore.update`。

**本轮的 Android Gradle/JUnit/Lint、APK、签名与真机：NOT RUN。** 历史 v0.22.3 已编译的记录不等于本轮验收。不得称已有可下载安装的 v0.22.5 包。GitHub Actions 未调用、没有合并 main。

## Windows 构建和测试

从仓库根目录执行：

```powershell
git fetch origin
git switch feature/search-u2-paged-atomic-rules-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_frosted_window tools.test_search_glass_consistency_20261031 tools.test_search_settings_crash_recovery_20261031 tools.test_search_u1_compact_manager tools.test_search_u2_atomic_paging
powershell -File scripts/build_search.ps1
```

此命令在装有 JDK 17、Android SDK 36 的 **Windows** 上运行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。无需 Mac，不触发 GitHub Actions。

## 真机重点验收

1. 菜单“搜索来源与快捷入口”连续打开/退出至少 20 次，不闪退、不进入安全降级视图。
2. 规则数量达到 100–200 条时，首屏只生成 24 条来源卡；连续“继续显示”最终能显示全部来源，不卡住输入法或菜单。
3. 在输入过滤文字时切换分类/展开列表，返回设置页后筛选框不失焦；旋转保留文字、分类与页数。
4. 从入口目录批量添加来源，再回到仍打开的设置页修改**另一条**来源：新添加的条目必须保留。
5. 两个页面修改同一条来源，陈旧写入必须拒绝；确认无丢失、无重复。
6. 设置页执行排序、整份 JSON 导入/恢复时如果存储发生外部更改，应显示明确冲突，不覆盖较新数据。
7. 已保存快捷动作、默认搜索来源、Dock 即点即搜（没有选中状态）、联系人与 Android 权限均未回退。
8. 从 v0.22.3-dev+8 / v0.22.4-dev+9 **同签名**覆盖到 v0.22.5-dev+10，数据、来源 ID 和顺序必须保留；不通过清除数据修复异常。

## 后续

待此分支编译与真机结果反馈后，再判断是否将 24 条增量卡片替换为 RecyclerView 真正的视图复用；在缺少真机性能数据前，不扩大 AndroidX 依赖和 UI 重构风险。跨 APK、QR、OCR 与搜索历史仍推迟。
