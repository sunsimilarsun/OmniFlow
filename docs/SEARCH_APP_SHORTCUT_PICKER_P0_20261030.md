# Search：应用快捷方式用户选择模式（P0，2026-10-30）

> 后续本地构建与确认状态修复见 [本轮构建报告](SEARCH_SHORTCUT_PICKER_LOCAL_BUILD_20261030.md)。下方“没有执行 Gradle”等说明保留首次源码交接时的状态；设备验收仍以实际记录为准。

## 目标与系统边界

用户选择第二种方案：保持 OmniFlow Search 独立 APK，不设置为默认桌面，不通过无障碍/Root/Shizuku 伪装 Shortcut Host 资格。参考 SearchEVO 的“搜索应用功能入口”体验，但不导入其配置，也不猜测目标 App 的内部 Activity 或 URI。

实现使用 Android 公共 `Intent.ACTION_CREATE_SHORTCUT` 协议。它允许已安装 App 明确公开一个快捷方式创建 Activity，并在用户选择之后把结果返回给 Search。API 已有现代 `ShortcutInfo` 结果格式；一些 App 只返回系统 Launcher 能消费的结果。**Search 仅在得到 `Intent.EXTRA_SHORTCUT_INTENT` 且满足安全约束时保存，不能承诺支持每一款应用或所有动态/固定快捷方式**。

## 实际实现

- `AndroidManifest.xml` 的 `<queries>` 添加 `android.intent.action.CREATE_SHORTCUT`，只发现公开此 Action 的应用，不使用 `QUERY_ALL_PACKAGES`、`HOME` 或默认桌面角色。
- `NativeShortcutPicker.discover` 在工作线程列出已安装、可导出且启用的创建入口，去重并限制最多 80 个；用户在 Search 设置中逐个选择目标。
- `SearchSettingsActivity` 发起明确组件的 `startActivityForResult`，保存目标来源与配置变更恢复信息。取消、没有结果、运行异常和不受支持的现代结果均展示明确反馈。
- 返回结果在用户再次确认并可改名后才保存。Search 私有 `search_picked_shortcuts_v1` 记录仅保留入口名、所属包、随机 ID 和可还原的 `Intent` URI；不自动复制图标/导出到规则 JSON。
- `NativePickedShortcutStore` 限制 64 条、序列化最大长度 4096、禁止跨包名目标、隐式未限包 Intent、`file:`/`content:` 等敏感方案、ClipData/selector、临时 URI 授权和不支持的复杂 extras，执行前进行 URI 往返一致性验证；保存与删除在后台线程、通过 SharedPreferences 原子提交。
- `NativeLocalSearch` 将 `picked_shortcut` 纳入现有应用范围和统一排序，可用中文名称匹配。选择卡片时后台重查 ID+名称+包名，再在主线程调用系统启动；删除或修改后的卡片不可静默转向其他目标。
- Search 设置可查看、删除已选择的入口；删除不会修改目标 App 或系统桌面。

## 操作

1. Search → 设置 → **从应用选择快捷方式（无需默认桌面）**。
2. 选择系统返回的 App 创建入口，在该 App 内选择相应功能。
3. 返回 Search，确认名称后点击保存。
4. 搜索中文入口名，点击结果跳转。前提：Search 的“已安装应用和系统入口”搜索范围已开启。

如果候选列表为空，说明当前系统没有向 Search 公开符合条件的创建入口，不能因此推断所有 App 都没有任何快捷方式。仍可使用“新增 App Activity 入口”或“新增 App 直达链接”。

## 验收场景

| 情形 | 预期 |
| --- | --- |
| 当前默认桌面未改变、Search 没有 Shortcut Host 资格 | 仍能列出公开 ACTION_CREATE_SHORTCUT 的目标 App |
| 系统无创建入口 | 明确提示空列表，不影响已有搜索 |
| 用户取消目标 App 创建流程 | 不产生任何存储记录 |
| 返回旧式 SHORTCUT_INTENT + NAME | 安全验证通过后可确认、改名、保存 |
| 只返回 ShortcutInfo / 无 SHORTCUT_INTENT | 明确报不支持，不伪造入口或尝试 Launcher 私有 API |
| 返回跨包、不限包、自带 file/content URI、复杂 extras | 拒绝保存，不执行不可信 Intent |
| 多关键词、中文名称、同名入口 | 可检索，身份以内部 UUID 区分 |
| 删除后旧结果卡片 | 阻断启动并提醒刷新 |
| 目标 App 卸载、撤销导出、升级变更入口 | Android 启动失败并提示，不尝试未知兜底 App |
| 旋转/配置变更、应用进程重建、权限变化 | 测试回执关联，不能串联错误 App 的结果 |
| Android 7(API24)、8、12、14、16 多 ROM | 检查查询可见性、结果解析、Intent 往返、点击启动 |

## 验证状态

- 已写入 GitHub 分支 `feature/search-app-shortcut-picker-20261030`，基于尚未合并的联系人/快捷入口修复分支 `fix/search-contact-hanzi-shortcuts-20261030`。
- 新增 `NativePickedShortcutStoreTest` 纯逻辑 JUnit 源码；结果传递、权限、Intent 串行化需 Android 仪器化和真机验收。
- **没有执行 Gradle 编译、JUnit、Android Lint、APK 打包和设备验收，不得表示功能已在真实手机上可用。** 当前环境无 Android SDK。
- **未调用 GitHub Actions，未修改 main，未建立自动 PR。**

本地 Windows：
```powershell
git checkout feature/search-app-shortcut-picker-20261030
powershell -File scripts/build_search.ps1
```

测试通过后再在真实设备上用一款确实声明了 `ACTION_CREATE_SHORTCUT` 的应用完整走通选择、保存、搜索、点击与删除回归。
