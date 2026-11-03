# OmniFlow Search U3 · 数据安全与回归验收交接

> 本文保留源码交接时的验证状态。后续 Windows 本地编译、保存回执修正和实际测试结果见 [v0.22.6 本地构建报告](SEARCH_V0226_LOCAL_BUILD_20261031.md)；设备数据安全矩阵仍未执行。

日期：2026-10-31  
仓库：`sunsimilarsun/OmniFlow`  
基线：`feature/search-u2-paged-atomic-rules-20261031` @ `0f7c984aec83c9e2d6857bfe5e351ecc820c9019`  
U3 分支：`feature/search-u3-data-safety-regression-20261031`  
候选版本：`0.22.6-dev` / versionCode **11** / applicationId `dev.omniflow.search`

## U3 的实现边界

本轮只处理持久化规则和快捷方式的完整性、防覆盖、冲突、重复添加、损坏文件恢复以及回归证据收集；不增加新的搜索来源类型、OCR、扫码、AI、历史或跨 APK 数据接口。

维持已经恢复稳定的 Android 页面结构：主 Search `Theme.OmniFlowSearch.Frosted`、设置和入口目录 `Theme.OmniFlowSearch.SafePage`。Dock 仍直接执行关键词搜索、没有临时选中模式，左侧仍是持久化默认搜索方式。Contacts/Calendar 依旧只在用户授权和范围开启后查询。

## 已实施源码

### 1. 严格区分局部变更与破坏性全量替换

- `SearchRuleEditPolicy.Operation` 增加 `INCREMENTAL / REORDER / REPLACE_ALL`。
- 设置页的新增、单项编辑、单项启停、单项删除继续走 U2 的稳定 ID 合并：只在目标记录未被其他页面修改时合并，并保留其他页面新加入的来源。
- 完整 JSON 导入、恢复默认来源使用显式 `REPLACE_ALL`，重排使用 `REORDER`：任何观察快照与实际最新规则不同都拒绝写入。即使完整导入“恰好只改动一条规则”，也不会错误套用局部合并规则。
- 后台写入仍经 `NativeRouteStore.update` 的同步 read–validate–commit，不从 UI 直接覆写整个旧列表。发生冲突不会自动改默认来源、偷偷删除或改动其他规则；用户可刷新核对。

### 2. 严格 JSON 类型与提交收据

- `NativeRouteStore.decode` 现在验证 schemaVersion 为整数、必需文本字段为文本、可选字段（非 null）为文本、`enabled` 与 `showInDock` 为布尔类型。
- 旧合法 v1 JSON（缺失可选字段）仍按旧解码器默认值读取；不再把错误类型的开关字段默默强转成用户没有选择的状态。
- `NativeRouteStore.save` 每次写入增加私有 `write_nonce`，即使重试相同 JSON 也主动请求磁盘写入。没有改变原始规则 JSON 的 schemaVersion/字段。
- 原有 1–200 条、512KiB、别名唯一性及接入协议安全检查保持原样。

### 3. 损坏规则先隔离备份，再允许明确恢复

- 读取失败页不再尝试通过普通 `saveRules(defaults())` 恢复（该路径会先读取损坏的规则而失败）。
- 增加用户主动选择的“复制当前原始规则 JSON”、“复制此前隔离的损坏规则备份”和“备份损坏规则后恢复默认”。
- `NativeRouteStore.recoverCorruptedWithBackup` 必须检测到真实损坏且现有隔离备份槽为空，才能在同一次同步提交中保存原始内容并写入默认规则。绝不在未确认时自动清除坏文件，也绝不覆盖已有隔离备份。
- 若写入收据不明确、原始文件超过限定大小、已有隔离备份或当前规则实际有效，均拒绝恢复。没有将损坏规则当作空列表继续保存的后门。
- 复制到系统剪贴板需用户主动操作，且捕获可能的 ROM 剪贴板异常。剪贴板内容可能含私人链接，导出后需用户注意隐私。

> 规则 JSON 导出只包含 Search 的来源规则，不包括从应用选择的 Shortcut Intent、外观偏好或联系人/日历权限。现有用户快捷动作继续保存在 Search 独立私有存储内，未泄露到规则 JSON 或剪贴板自动备份。

### 4. 快捷方式去重与删除二次身份校验

- `NativePickedShortcutStore.add` 继续用原有 requestId 保证重复请求幂等；不同 requestId 若 `owner + intentUri` 完全相同，也返回之前的 Entry，不创建第二条或覆盖原有名称。
- 两个不同 Intent 即使来源于同一个 App，仍保留为不同的快捷入口。
- 管理页的删除请求在同步重新读取存储后再核对 `id / label / owner / intentUri`，不能凭陈旧卡片仅按 ID 删除已变化的入口。
- 保留现有危险 Intent、Uri 权限、敏感 Extras 和重复 UUID 校验；不会模拟触控、绕过 Shortcut Host 资格。

## 自动化源码与策略测试

新增 `SearchU3DataSafetyTest.kt`（JUnit），覆盖：单字段差异的过期整份导入、显式重排冲突、合法 v1/v2 往返、错误数据类型拒绝、相同 App Intent 去重、旧确认删除身份冲突、默认来源失效不被静默替换、联系人/日历授权撤销门禁。

新增 `tools/test_search_u3_data_safety.py`，检查：显式操作语义、同步写入、JSON 类型检查、损坏备份顺序、快捷方式身份、安全权限与主题、版本递增及 Windows 证据脚本。

原 U1/U2/玻璃主题/来源菜单闪退测试的版本和方法调用断言继续保持匹配；U2 `SearchRuleEditPolicy.reconcile` 现传入明确的 Operation。

独立纯 Kotlin 策略已编译并运行 14 项断言，通过；**这不等于 Android Gradle/JUnit 套件或真实文件存储已通过**。

## 尚未执行

- **本 U3 候选的完整 Android Gradle、JUnit、Lint、APK 签名/覆盖升级：NOT RUN。**
- **本 U3 候选在用户手机上的完整功能和崩溃日志验收：NOT RUN。**
- **GitHub Actions：未调用**，按仓库 AGENTS.md 用户逐次明确授权才可运行。
- **main：未修改/未合入**。历史 v0.22.3 APK 本地编译与用户“不再闪退”的反馈只适用于当时的稳定分支，不能转为 U3 的正式通过结论。

## Windows 本地构建与自动化验收

从仓库根目录运行，不使用 Mac：

```powershell
git fetch origin
git switch feature/search-u3-data-safety-regression-20261031

python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_frosted_window tools.test_search_glass_consistency_20261031 tools.test_search_settings_crash_recovery_20261031 tools.test_search_u1_compact_manager tools.test_search_u2_atomic_paging tools.test_search_u3_data_safety

powershell -File scripts/build_search.ps1
```

需要本地 JDK17、Android SDK36 和 Gradle 构建环境；构建脚本执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。最终 APK 身份为 `dev.omniflow.search`、versionCode11，使用与已安装版本相同的签名才能覆盖安装。不要为了验证而卸载或清除应用数据。

## 真机必验矩阵

| 编号 | 场景 | 通过条件 |
| --- | --- | --- |
| T01 | 主搜索与来源管理各打开/返回20次 | 不闪退、不降级、不丢配置 |
| T02 | v0.22.3 (+8) 或 U2 升级到 U3 (+11) | 同签名覆盖；来源 ID/排序/默认方式/快捷动作完整保留 |
| T03 | 设置页停留时目录新增另一条来源，再回到设置页编辑 | 新增条目仍在；旧数据未覆盖 |
| T04 | 两个操作同时修改同一规则 | 过期操作提示冲突，最新记录不丢失 |
| T05 | 确认整份 JSON 导入后，其他页面先改一条规则 | 即使导入仅改变一条字段，也拒绝覆盖 |
| T06 | 过期重排或恢复默认 | 拒绝覆盖新变化 |
| T07 | 合法 v1/v2 JSON 导入导出及系统重启 | 所有条目和可选字段保持 |
| T08 | malformed JSON/错误启停类型 | 拒绝导入，现有来源、默认方式、快捷动作不变化 |
| T09 | 相同 App 快捷动作选取两次 | 仅一个保存身份；另一个不同动作仍可另存 |
| T10 | 旧快捷卡片对应的实际身份变化 | 不能删除新的不同对象 |
| T11 | 联系人/日历权限关闭后再输入关键词 | 实时检查权限，无个人数据查询 |
| T12 | 24 条分页、筛选、旋转、连续展开 | 数据不重复、无跳项；来源原顺序稳定 |
| T13 | SafePage 深浅模式、输入法、屏幕旋转 | 可进入来源管理且无黑屏/闪退 |
| T14 | 损坏规则恢复 | **仅在专门测试沙箱**注入损坏文件，验证先备份原始内容再恢复；不要在用户日常数据上故意损坏文件 |

## Windows ADB 证据采集

专用脚本 `scripts/collect_search_u3_device_evidence.ps1` **不会卸载/安装、清除应用数据、变更权限或清空系统日志**。它检查单个授权设备、读取包信息、启动主 Search，等待人工完成管理页验收，然后保存本地 dumpsys/启动回执及 crash buffer 供检查。

```powershell
powershell -File scripts/collect_search_u3_device_evidence.ps1
```

Settings/Catalog 是 `exported=false` 的内部 Activity，不能声称 `adb am start` 已自动遍历管理页。人工操作结果必须单独记录；crash buffer 可能包含较早时间的异常，不得误判。分享日志前遮蔽联系人、搜索词和其他隐私数据。

## 下一阶段门槛

先完成 Windows 本地编译、JUnit 和实际 Android 设备验收；如果失败，保留 U3 分支定位修复。确认所有 P0 数据安全与启动回归无异常后，才考虑 U1+U2+U3 集成并合入 main。不得通过新功能开发掩盖任何存储损坏/覆盖问题。
