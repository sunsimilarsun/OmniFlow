# OmniFlow P0.7：只有一套 Router 搜索 UI

本分支 `refactor/one-router-ui-p07` 基于 P0.6（`perf/router-first-frame-p06`），不触碰稳定的 `main`。仍是**单 APK**，但**只有一套搜索入口**。

## 为什么要重构

旧结构：桌面图标 → Kotlin `RouterEntryActivity` 搜索；点击「设置」→ Flutter `MainActivity` → 又出现 Flutter `HomePage` 搜索。用户实际上会看到两套独立 Router UI，且搜索栏、搜索来源和规则状态容易产生不一致。

目标：**搜索、快捷规则与本机搜索唯一归口 Kotlin Router**；Flutter 在过渡阶段只保留设置页、规则编辑和内置浏览器工作空间。后续仍可逐步把设置和浏览器改为原生，但这不是本轮验收条件。

## 本轮实际代码改动

- 删除 `lib/src/pages/home_page.dart`，不再保留第二套 Flutter Router 搜索界面。
- 新增 `lib/src/pages/router_settings_page.dart`：打开 Flutter 宿主默认直接显示“OmniFlow 设置”，不再先跳转旧搜索页。保留搜索来源编辑/排序、OmniFlow 规则 JSON 导入/导出、手动确认恢复样例、联系人/日历权限、无障碍设置。SearchEvo ZIP 备份导入已从当前 UI 移除，列入后续可选兼容功能。
- `MainActivity.onNewIntent` 新增 `openSettingsFromNative` 事件：即使 Flutter 工作空间已经打开内置浏览器，再从 Kotlin Router 点击设置也能直接进入设置，而不停留在旧浏览器页面。
- 新增完全原生且**用户输入后才运行**的 `NativeLocalSearch.kt`：应用、已授权联系人、已授权日历事件。Android 后台单工作线程搜索、输入 220ms 防抖、旧请求代际校验，结果显示在 Kotlin 搜索框和来源快捷栏之间。应用启动第一帧不主动加载本机数据。
- 原生结果可点击打开目标 App / 联系人 / 日历事件。失败明确报错、不自动回退。联系人/日历未授权时不读取，用户可以打开 Flutter 设置手动授权。
- `bootstrap.sh` 与 `bootstrap.ps1` 均同步复制新原生 Kotlin 源文件。新增 Settings Hub widget 测试及 `verify_native_host.py` 唯一 Router/功能迁移守卫。

## P0.7 后续 UI 简化裁决

- **原生 Router 搜索框右侧删除「搜索」按钮**，仅保留「设置」。提交关键词使用输入法搜索键，或点击底部搜索来源快捷按钮；二者仍调用原有指定目标规则，失败不自动切换其他 App。
- **当前版本删除“导入 SearchEvo ZIP”入口及专用导入页面**。保留 OmniFlow 自己的 JSON 备份/导入。SearchEvo 的历史解析器可以作为暂未启用的迁移代码留在仓库，但不得通过当前 UI 触达，不在启动时加载；如需重新提供，应依照 `docs/ROADMAP.md` 重新评审范围、权限和测试。
- 真机回归时重点确认：搜索框右侧仅保留设置；IME 搜索键仍能执行当前来源或别名搜索；底部来源按钮仍可执行；来源管理页不显示 SearchEvo 导入图标。

## 功能归属和验收

| 操作 | 唯一入口 | 应看到 |
| --- | --- | --- |
| 点击桌面图标 | `RouterEntryActivity` | 原生搜索框与规则快捷栏，不需要 Flutter Engine |
| 点击「设置」 | `MainActivity` → `RouterSettingsPage` | 直接显示设置列表，**不会出现第二个搜索框** |
| 点击「搜索来源」 | `RuleManagerPage` | 编辑、排序、启用、删除；当前不显示 SearchEvo 备份导入 |
| 规则 JSON 备份/导入 | `RouterSettingsPage` | 导出从现有仓库读取；导入校验、确认后才写入 |
| 联系人/日历权限 | `RouterSettingsPage` | 用户主动触发系统权限，不静默申请 |
| 在原生搜索框输入 App、联系人、日历名称 | `NativeLocalSearch` | 展示匹配本机结果；未授权的数据不访问 |
| 路由到内置浏览器 | `BrowserPage` | 只在需要时加载 Flutter/WebView |
| Flutter 浏览器运行时再次进入设置 | `openSettingsFromNative` | 设置界面，不跳转旧 Router |

## 重要限制

1. Kotlin Router 的搜索结果 UI 在本轮为原生简单列表，未保留旧 Flutter `GlassSurface` 的全部动画、图标视觉。首帧透明窗口保持不变。
2. 本轮不改动 `RouteRepository` 数据格式，不做不可逆数据迁移。Flutter 仍作为当前规则的唯一写入者，Kotlin `NativeRouteStore` 继续只读。原规则损坏时不会隐式重置。
3. 本机结果按用户输入后触发的查询获得，不常驻扫描或缓存联系人/日历数据库。不能在未授权状态下显示私人数据。
4. 旧 Flutter Router 删除后，相关组件源码（例如仍被测试覆盖的 KeyboardDock、SearchSourceTile）可能作为未使用组件暂时保留，但**运行时不再有第二个 Router 页面**。
5. 继续保留 Draft PR，先做全量 Flutter 测试、Kotlin/APK 构建、同设备真机验收，再决定合并至上游。不要因签名冲突清空现有配置。
6. 如果设备体验仍显示明显冷启动等待，继续 P0.6 的首帧测速；删除重复 Flutter UI 并不能证明进程启动已经提速。

## 建议手机验收步骤

在稳定数据已备份且可并存安装的测试版本上：

1. 从桌面点击 OmniFlow，确认只看到 Kotlin 搜索 UI。
2. 点击「设置」：直接看到“OmniFlow 设置”，没有旧 Flutter 搜索栏。
3. 增改一条 URL 规则，返回桌面再打开 Router，应读到新规则；不能自动选择其他 App。
4. 输入手机中某个已安装 App 的名称，检查本机结果是否出现、点击是否打开该 App。
5. 自愿授权联系人或日历后输入名称，检查可访问结果；撤销权限后结果消失。
6. 打开内置浏览器，再回桌面打开 Router 点击「设置」，检查 Flutter 复用工作空间时仍显示设置。
7. 继续长按原生搜索框旁「设置」，复制启动诊断，确认新增搜索模块没有拖慢首次绘制。
