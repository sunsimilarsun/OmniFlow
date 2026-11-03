# Search v0.23.1：最近任务隐藏、统一搜索入口与 Demo 对照

日期：2026-11-03（Asia/Shanghai）  
状态：**源码候选，尚未生成本版本 APK，尚未完成设备验收。**  
版本：`0.23.1-dev` / `versionCode 13`。

## 1. 本次需求与事实基线

用户要求：从后台隐藏；每次进入 App 都进入搜索页；与 `OmniFlow_Search_UI_v0.22.7_Parity.html` 对照。

“后台隐藏”在本次实现中指从 Android 最近任务列表排除 Search 的任务。它不表示强制结束进程，也不承诺所有厂商的后台管理列表都不显示应用。

本次核查发现分支并未按版本号串行合并：

| 状态 | 精确基线 | 说明 |
| --- | --- | --- |
| 最新可见 GitHub 发布 APK | `33b271352c0aa689ddcf7a438e422b4b87196e94` | `0.22.6-dev`；[发布页](https://github.com/sunsimilarsun/OmniFlow/releases/tag/omniflow-search-v0226-dev-20261031-33b27135)；这不证明用户当前手机安装的就是它 |
| v0.22.7 UI 候选 | `672789ffc1cb427ab95d0110cd1966a91b408643` | 在已发布源码之上，增加范围 Chips、来源统计、底部菜单及小窗口适配 |
| v0.23 权限/透明组件候选 | `cdda74e3ab13cc472031d8c2c0a9c809a943f4ef` | 从较早 `main` 的 `338fe1b8` 出发，未包含上述 UI 和 U1–U3 后续成果 |
| 本次整合 | 同时承接 `672789ff` 和 `cdda74e3` | 保留 v0.22.7 来源管理、原子编辑、快捷方式保存回执修复；接入 v0.23 助手资格、快捷目录、透明组件方案，再修入口和视觉接线 |

v0.23 候选原先的 `versionCode 6` 低于 v0.22.7 的 `12`。本次使用 `13`，避免新版本号对应更低安装版本码。安装包仍需使用兼容签名进行覆盖升级验收。

本报告没有用户设备截图；发布版一列以相应发布提交的源文件为证据，候选一列以本分支源码为证据。不能将源码对齐写成实际设备像素级一致。

附件校验：`OmniFlow_Search_UI_v0.22.7_Parity.html` 的 SHA-256 为 `73cf0ccb6e0d3002e520de89ad5d45105b4f8ba2709c933a8ac457faef27dc86`。

## 2. 入口行为改动

主 Activity 配置为 `singleTask`、`excludeFromRecents=true`、`clearTaskOnLaunch=true`。新入口统一经过 `openSearchSession`：取消旧查询、关闭旧菜单/临时弹窗、重置结果筛选和滚动位置、处理本次传入文本，并在窗口获得焦点后请求输入法。

为覆盖升级后可能保留的旧任务，只对本应用且与当前 `taskId` 相同的 `AppTask` 设置最近任务排除标记。没有关闭调用方的任务。

| 场景 | 本次目标行为 |
| --- | --- |
| 冷启动或从桌面重新打开 | 进入空搜索页，筛选为全部，输入框获得焦点 |
| 留在设置、入口目录或权限页，Home 后再次点击图标 | 返回搜索页，清除主搜索页上方旧页面 |
| 通过系统助手重新唤起 | 统一打开主搜索页；调用端显式使用清栈到主入口的 flags |
| 分享文字、选中文字后选择 Search | 回搜索页并预填本次文本；不自动向外部搜索服务提交 |
| 外部文本过长、含 NUL 或格式不合法 | 保留空搜索页，显示错误提示 |
| 系统权限、默认助手选择、文件导入导出、快捷方式创建返回 | 继续原来的操作页面与回调流程 |
| 从内部页面按返回键 | 按正常页面栈返回，不当作一次新启动 |
| 旋转或配置重建 | 通过仅驻内存的非配置实例保留当前查询和筛选；不重放旧分享文本 |
| 最近任务页面 | Search 自有任务不展示卡片；仍需检查目标设备的实际表现 |

没有在普通 `onResume` 强行跳首页，没有对设置/目录设置 `noHistory`，也没有在 `onPause/onStop` 执行 `finishAndRemoveTask`。这些处理会打断等待系统回执的流程，因此不用于本需求。

官方机制依据：Android 的 [`<activity>` 配置](https://developer.android.com/guide/topics/manifest/activity-element)、[任务与返回栈](https://developer.android.com/guide/components/activities/tasks-and-back-stack)、[`AppTask.setExcludeFromRecents`](https://developer.android.com/reference/android/app/ActivityManager.AppTask#setExcludeFromRecents(boolean))。最终行为仍需针对设备、桌面和系统助手实际验证。

主要实现：[AndroidManifest.xml](../apps/search/app/src/main/AndroidManifest.xml)、[SearchMainActivity.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchMainActivity.kt)、[SearchVoiceSessionService.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchVoiceSessionService.kt)。

## 3. 发布版、候选与 Demo 对照

| 项目 | 最新已发布版本源码 v0.22.6 | 本轮候选 | Demo v0.22.7 与判断 |
| --- | --- | --- | --- |
| 搜索背景 | 初始透明，随后增加全屏半透明底色和全屏 blur-behind | 主窗口持续透明；移除整屏底色与整屏模糊 | Demo 自绘蓝灰背景，不能证明设备窗口透明；以新需求为准 |
| 毛玻璃范围 | 搜索框、结果、Dock 叠加全窗口模糊 | 只收集搜索框、Dock、每个筛选芯片和结果卡的局部玻璃表面 | 范围与 Demo 的组件思路相符；空白和辅助说明行不整体模糊 |
| 默认方式名称 | 宽屏条件下可能显示名称 | 固定隐藏名称，只显示默认来源图标 | 与 Demo 对齐 |
| 菜单图标 | 汉堡图标 | 三点图标 | 与 Demo 对齐 |
| 顶部辅助信息 | 没有本机优先辅助行 | 增加本机优先与范围/权限入口 | 与 Demo 结构相符 |
| 本机结果筛选 | 没有六类筛选行 | 全部/应用/快捷入口/联系人/日程/设置 | 与 Demo 交互相符；原生触控区更高 |
| 结果标题与数量 | 较简单的结果列表 | 增加结果分组和数量说明 | 基本对齐 |
| 结果卡片 | 原生字号/卡片更大 | 延续原生的可读性与触控面积 | 几何比例仍有差别，见下表 |
| Dock 行为 | 点击立即搜索、不修改默认方式 | 保留一致行为 | 已对齐；普通快捷动作不进入搜索 Dock |
| 主菜单 | 平台 AlertDialog | 玻璃底部菜单，7 项；新增滚动和按可见窗口限高 | Demo 为底部 Sheet，原有 5 项；应补充两个新页面入口 |
| 来源统计 | 没有三项统计卡 | 网页/应用内搜索/快捷入口统计 | 与 Demo 对齐 |
| 来源与目录分类 | Spinner 下拉控件 | 横向筛选 Chips | 与 Demo 对齐 |
| 来源管理 | 已有紧凑列表、编辑、启停、更多及 24 条分批展示 | 保留相关功能与 U1–U3 数据安全修复 | 基本对齐 |
| 设置层级 | 来源、权限、外观和备份同一长页面 | 仍为一个长页面 | Demo 将管理与设置分开，尚未统一 |
| 编辑与更多操作 | PopupMenu / AlertDialog | 保留原生弹窗 | Demo 统一底部 Sheet，尚未全部统一 |
| 入口目录卡片 | 纵向说明卡和试运行/添加按钮 | 保留真实扫描、验证与添加流程 | Demo 为横向图文卡，而且部分分类没有样例；不能直接照搬空分类 |
| 管理页返回控件 | 依赖系统返回 | 仍依赖系统返回 | Demo 页头有返回按钮，原生尚缺对应视觉控件 |
| 管理/目录背景 | 中性不透明 SafePage 窗口、半透明玻璃卡片 | 保留此前解决闪退的稳定窗口方案 | 与 Demo 的全页面玻璃观感不同；需要单独进行设备验收后再调整 |
| 权限与工作模式 | 发布版没有 v0.23 新页 | 新页已接入；本次统一玻璃按钮、间距和系统栏对比 | Demo 尚缺该页 |
| 全部快捷方式 | 发布版没有 v0.23 完整目录页 | 新页包含资格/数量诊断与 40 条分页；统一输入框及四个按钮样式 | Demo 尚缺该页 |
| 自动输入法 | 冷启动已有请求 | 补上每次新入口与窗口焦点时的输入法请求 | Demo 初始不自动 focus，只在聚焦后模拟键盘 |
| 最近任务与重进路由 | 没有本次任务策略 | 本轮新增 | HTML 不具备 Android 任务栈验证能力 |

### 几何与材质仍存在的差别

CSS px、Android dp/sp 不是同一验收单位，不能直接逐数值替换。

| 组件 | 原生候选 | Demo |
| --- | --- | --- |
| 搜索框 | 约 60dp 高、20dp 圆角、左右 12dp | 最小 61px、23px 圆角、左右 15px |
| 筛选芯片 | 44dp 触控高、浅强调底 | 约 36px、深强调底 |
| 结果卡片 | 最小 72dp、18dp 圆角、主/副字 14/12sp | 最小 67px、17px 圆角、13/11px |
| Dock | 显示名称 79dp、隐藏名称 65dp | 75px / 60px |
| 来源管理卡片 | 最小 68dp、40dp 图标、48dp 更多按钮 | 最小 70px、40px 图标、43px 更多按钮 |
| 玻璃浅色回退 | 较厚的半透明渐变，优先保证文字可读 | 更轻的半透明白底与高光边框 |

局部模糊来自 v0.23 的 Android 12+ 子窗口方案，最多 16 个可见表面；系统不支持或创建失败时回退半透明组件。合入不等于已证明所有厂商 ROM 的窗口合成、输入法层级和帧率都正确。

对应源码：[FloatingSearchPanel.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/FloatingSearchPanel.kt)、[OmniNativeUi.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/OmniNativeUi.kt)、[SearchSettingsActivity.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchSettingsActivity.kt)、[SearchCatalogActivity.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchCatalogActivity.kt)、[SearchGlassPageWindow.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchGlassPageWindow.kt)。

## 4. 本轮额外修正的具体 UI 接线

1. `FloatingSearchPanel.glassSurfaces()` 显式返回实际绘制玻璃的组件。此前按整个子 View 枚举，会连辅助行和整个筛选行的空白都做模糊。
2. 局部模糊窗口圆角读取对应组件的圆角，避免所有芯片、搜索框都套同一个 18dp 圆角。
3. 权限页按钮与完整快捷目录输入框/按钮使用现有 `styleGlassButton` / `styleGlassInput`，加入小间距与系统栏明暗对比；分页禁用状态可见。
4. 主菜单加入可滚动限高，保证小屏、横屏和输入法影响下，新增的权限与完整快捷目录入口仍可访问。
5. 权限页的通用后退按钮改为“返回”；从快捷目录进入该页时，它并不总是直接返回主搜索页。

## 5. Demo 自身需要修订的事项

对用户附件进行了最终脚本覆盖链检查与 Node VM 交互复现，未覆盖原 HTML：

- **默认搜索方式错配已复现**：把 Bing 设为默认后，默认图标和 Enter 使用 Bing，但结果底部文案仍从旧 `S.source` 取 Google。应统一从 `defaultSearchItem()` 生成文案与行为，删除临时选中来源的残留语义。
- **目录空分类**：“App 功能直达”和“已安装应用”有筛选项，却没有相应样例；当前 `samples` 只构造网页与应用内搜索。
- **空查询快捷入口遗漏**：最终 `parityLanding()` 未展示 `S.shortcuts` 中的已保存快捷方式。
- **缺少新增页面**：尚未表达权限工作模式和完整快捷方式目录。
- **说明文字过期**：放大镜唯一标识、自动输入法/历史可配置等旁注与最终页面行为不一致；HTML 中有直接显示的 Markdown 星号。
- **背景表达**：若继续展示透明效果，应把模拟桌面作为独立演示背景层，而不是把蓝灰色解释为产品自身背景。
- **启动演示**：可提供“模拟重新打开”按钮来表现回搜索页；不应让每次切换浏览器标签都清空正在编辑的设置。

这些是 Demo 的问题或缺项，不能用它们要求 Android 实现反向退化。

## 6. 验证与剩余验收

源码检查只证明声明和接线没有违反对应静态约束，不能替代编译、生命周期测试和视觉验收。

- Search 源文件经 Git blob SHA 校验后取得；整合以精确提交为基线。
- `python3 -m unittest discover -s tools -p 'test_search*.py' -q`：**76/76 源码检查通过**。更新了历史检查中已经过期的 Activity 数量、版本码和全屏模糊预期，保留来源管理和数据安全的原有检查。
- 所有 Search XML 可解析；新增设备 smoke 脚本通过 Python 语法解析及 `--help`；`git diff --check` 通过。
- [verify_search_launch_on_device.py](../tools/verify_search_launch_on_device.py) 提供 9 项真实 ADB/UI 入口检查，必须显式传设备序列号；本环境没有设备，**这些运行检查未执行**。脚本不安装 APK、不清数据、不改权限、不向外部来源提交查询。
- 本地构建脚本已实际调用，在预检报 `Missing Gradle 8.13; install Gradle or set GRADLE_BIN`；当前环境也没有已配置 Android SDK。因此 **Gradle/JUnit/Lint/APK 未运行或生成**。
- 未连接手机或模拟器；本地浏览器也没有可用渲染引擎；没有本次原生或 HTML 的视觉截图验收。
- 仓库工作流仍只有手动 `workflow_dispatch`。本次不启动 GitHub Actions，不合并 main。

下一次具备本地 Android 构建环境时，先运行 `scripts/build_search.ps1` 或 `scripts/build_search.sh`，再对同一 APK 验收：

| 验收组 | 必查行为 |
| --- | --- |
| 新入口 | 冷启动；设置/目录/权限页 Home 后点图标；助手唤起；分享/PROCESS_TEXT 预填 |
| 最近任务 | 搜索页、设置页、目录页和覆盖升级后的旧任务都不出现 Search 最近任务卡 |
| 外部回调 | 联系人/日程授权、默认助手选择、导入导出文件选择、创建快捷方式返回/取消 |
| 状态与输入法 | 横竖屏、软键盘显示/隐藏、锁屏解锁、重复点击入口、关闭菜单后输入框可编辑 |
| 视觉 | 同一壁纸、同一主题、同一字体缩放下检查搜索框/卡片/Dock；确认组件间空白透明 |
| 长页面 | 来源管理和目录安全窗口不闪退；24 条来源分页与 40 条快捷目录分页可达 |
| 不支持模糊 | 关闭系统模糊或低版本设备，回退后文字可读、按钮能点、输入法不受阻 |

剩余 UI 调整优先级：先完成同机截图核对玻璃厚度与系统栏；再统一设置层级和返回控件；最后细调卡片、Dock 和弹层比例。新增搜索协议不属于本轮对齐工作。
