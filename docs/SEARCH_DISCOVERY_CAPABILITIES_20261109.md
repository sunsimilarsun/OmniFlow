# Search 应用内搜索与快捷方式现状及目标

审计日期：2026-11-09。现状基线：`a83851e3`，Search `0.26.12-dev / 31`。本轮 `0.26.13-dev / 32` 修复诊断页的窗口初始化问题，未改变发现规则；下文的目标与优先级是后续实施建议，不代表已完成。

产品方向保持：应用结果旁有统一的“快捷入口”按钮，点开后显示该应用可取得的入口；单击触发，长按收藏。应用主动公开的标准能力自动发现，特殊协议通过导入补充。Search 负责通用发现、派发和收藏，不继续增加每个应用专用的城市、Key、页面参数设置。

当前的主要问题是各条途径没有统一：应用菜单、主搜索、添加目录和诊断目录的覆盖范围不同；“找到声明”“系统接受打开请求”“目标页面实际可用”也缺少清楚区分。现有接口不等于已经完成用户手机上的兼容验收。

## 需要区分的三种效果

| 用户想做的事 | 应有结果 | 不能作为成功依据的现象 |
| --- | --- | --- |
| 打开扫一扫、付款码等快捷入口 | 进入选定应用的对应功能页 | 仅打开应用首页、返回 Search、发出 Intent 没报错 |
| 在地图等应用中搜索关键词 | 选定应用收到当前完整关键词并展示相应搜索结果 | 仅进入空搜索框、关键词丢失、打开浏览器 |
| 在 Search 内直接查看其他应用的内容 | 需要对方提供可访问的数据接口或共享索引 | 当前的“在应用中搜索”只是跳转，不提供这种内容检索 |

## 应用内搜索的获取途径

| 途径 | 当前实现效果 | 当前限制或差距 | 目标效果 |
| --- | --- | --- | --- |
| Android `ACTION_SEARCH` | 自动解析公开搜索接收组件；主搜索提供“在应用中搜索”，选中应用后发送关键词 | 只覆盖应用主动公开的组件；尚无第三方真机有效性验收 | 作为默认自动发现来源；关键词完整透传，目标失效时说明原因 |
| `SearchManager` / `SearchableInfo` | 与上一途径合并去重；支持同包 `default_searchable` 映射到真正接收页 | 全局列表只包含声明参与全局搜索的应用，并非所有已安装应用 | 作为标准发现的补充证据，避免把“未列出”误报成应用没有搜索能力 |
| 带 `{query}` 的 URI / Deep Link | 导入搜索候选，按指定包用 `ACTION_VIEW` 派发；关键词编码一次；目录试运行后确认保存 | URI 可解析只证明可能接收；不能确认打开了正确搜索结果 | 特殊搜索的主要补充途径；外部定义模板，Search 只处理导入、校验、试用与保存 |
| HTTPS / 网页搜索模板 | 可作为网页搜索，或尝试指定应用接管；已有搜索引擎和 `public_web` 来源 | 网页能搜索不代表 App 能接管并处理关键词 | 清楚显示网页去向与应用去向；目标失败时不悄悄换应用 |
| 内置应用搜索适配器 | 仍有高德、Google Play、Google Maps、YouTube、B站、知乎六条；默认目录过滤后三条未保存的 `web_template_only` 候选，已保存同包同 URI 项保留，实验目录仍可加载全部 | 与“特殊方案由外部导入”的方向未完全统一；高德精确协议特判仍在运行 | 后续把特殊适配转为可导入方案包；迁移保留用户已有来源，不继续扩大内置库 |
| 手动配置 / 完整规则 JSON | 可配置 `public_intent`、`public_activity`、`public_deeplink`、`public_web`、`open_only`，或直接导入已保存规则 | 高级字段多；结构校验后可直接保存，与候选目录的试运行要求不同；`open_only` 本来就不传关键词 | 普通流程聚焦标准发现与候选导入；高级兼容入口收起，统一展示验证状态 |
| `ACTION_WEB_SEARCH` | 未实现自动发现与派发 | 它和当前标准 `ACTION_SEARCH` 是不同协议 | 暂不把它当成“已支持应用内搜索”；有明确目标应用需求再评估 |

标准搜索选择前不会把关键词广播给候选应用。当前派发使用显式组件或明确包名，标准 `ACTION_SEARCH` 同时携带 `QUERY`、`USER_QUERY`，并在派发前重验组件、权限、隐藏偏好与当前查询。

Android 官方说明了 [搜索请求的关键词传递](https://developer.android.com/develop/ui/views/search/search-dialog)，以及 [全局可搜索活动列表的声明范围](https://developer.android.com/reference/android/app/SearchManager#getSearchablesInGlobalSearch())。这些机制都不保证任意 App 自动提供对外搜索能力。

地图现状：高德仍有内置候选；百度、腾讯走外部模板导入，未内置自动启用。模板和各自必要参数见 [应用搜索导入接口](SEARCH_APP_SEARCH_IMPORT.md)。三者都没有本次用户手机上的“收到关键词并产生正确结果”验收证据。

## 快捷方式的获取途径

| 途径 | 当前实现效果 | 当前限制或差距 | 目标效果 |
| --- | --- | --- | --- |
| 系统 `LauncherApps` / `ShortcutInfo` | 按系统版本及资格尝试查询动态、应用预设、固定、缓存类型，扩展查询受拒时回退基础类型；按应用组成菜单，用 `startShortcut` 启动，可保存引用 | 需要实际 Shortcut Host 资格；仅当前用户资料；桌面可见不保证 Search 得到相同集合 | 作为快捷入口主来源，完整呈现本次可读范围，保留系统启动语义 |
| APK 中的 `android.app.shortcuts` 静态 XML | 读取 Launcher 组件元数据，解析入口与 Intent 栈；只列为可执行新入口的项进入菜单 | 无法发现动态项；直接启动要求目标公开且权限允许；缺元数据可静默空；不能等同系统启动权限 | 无 Host 时提供公开静态补充；区分未声明、解析失败与目标受限 |
| 应用创建器 `ACTION_CREATE_SHORTCUT` | 用户打开目标创建器，选择后保存它返回的入口；保存后可搜索和在所属应用菜单显示 | 需用户操作；未选择的创建器不自动列入应用菜单；创建器数量不是快捷方式数量 | 保留显式“从应用选择”补充路径，说明尚未选择，而不是自动生成不存在的入口 |
| 固定 URI 快捷入口 JSON | `{schemaVersion, shortcuts}` 独立候选库；导入后进入所属应用菜单，点击尝试，长按收藏后进入主搜索 | 与搜索模板是不同接口；不支持 `{query}`；导入不会证明目标功能可用 | 作为特殊功能的主要补充；按包归属、来源清楚、更新候选不覆盖收藏 |
| 手动 Activity / Deep Link 与已保存规则 | 读取原规则库，保留名称、别名、图标、顺序和 Dock；匹配所属应用后补入菜单 | 容易因应用更新失效；公开组件存在不等于功能可用 | 保留兼容与复测能力；原数据不被迁移或候选更新清除 |
| 旧内置／社区候选 | 添加目录和主搜索添加建议仍有支付宝扫一扫、付款码、微信扫一扫；0.26.12 只移除了应用菜单里的自动注入 | 同一应用在不同页面出现不同结果；这些 URI 不能当作系统发现证据 | 与特殊搜索一起转成可导入方案；显示来源，不伪装标准入口 |
| 已保存的系统／静态／选择器引用 | 主搜索与应用菜单可复用；失去系统访问或目标变更时执行前复核 | 保存不是复制目标功能，收藏不保证永久可用 | 收藏状态可见、失效可解释、可重新发现或移除 |
| 系统 Pin 与桌面固定记录 | 维护本宿主的部分系统固定记录／回执，辅助已保存系统入口执行 | 不等于读取手机桌面全部图标；固定与添加到 Search 清单也不是同一件事 | 产品中分别命名“收藏到 Search”和系统固定，避免混淆 |
| 备份恢复 | 可恢复规则及系统快捷方式引用，恢复后仍需实际系统访问与目标复验 | 当前备份分区不包含应用创建器保存项、静态声明引用和两种候选库；候选库需分别导出；恢复引用不恢复系统授权 | 明确备份覆盖范围；后续补齐时保留来源身份，恢复后分别标注可用与待复验 |
| 实验公开动作发现 | 可探测相机拍照／录像、闹钟等公开动作及 Launcher、标准搜索、静态入口、创建器 | 是有限公开协议探测，不是任意私有 Activity 扫描 | 保留为明确的实验补充，候选先试用，不自动加入收藏 |

系统读取资格由 Android 实际授予，当前桌面和当前活动的语音交互服务是官方列出的可访问主体。Search 未声明 HOME 角色，不能把“设置为助手”这一 UI 状态直接当作实际读取成功。[LauncherApps 官方接口](https://developer.android.com/reference/android/content/pm/LauncherApps#hasShortcutHostPermission())

静态声明、动态快捷方式和桌面固定的生命周期不同；静态 XML 补读不是系统 Shortcut API 的等价替代。[Android 快捷方式说明](https://developer.android.com/develop/ui/compose/system/shortcuts/creating-shortcuts)

## 目前没有接入的能力

| 能力 | 当前状态 | 本轮目标边界 |
| --- | --- | --- |
| Root | 仅显式执行身份检查并显示授权状态，没有快捷方式或搜索发现后端 | 不把 Root 已授权当作发现能力；此次不扩展 Root 扫描 |
| Shizuku / ADB、无障碍、OCR | 没有对应发现或执行后端 | 不作为解决标准入口漏读的默认方案 |
| Android AppSearch / 其他 App 私有内容索引 | 未接入 | AppSearch 也受共享可见性限制；本轮先做好跳转与关键词派发，不承诺读取任意应用内容 |
| 工作资料、分身、私密空间 | 系统快捷查询固定为当前 `UserHandle`，没有完整跨资料身份链路 | 明确当前范围；需要时单独设计资料身份、图标、缓存与执行归属 |
| 外部 App 向 Search 推送入口 | 当前补充接口是 JSON 导入，没有对外 SDK、Provider 或通用注册服务 | 当前导入先稳定；不把“可导入”宣传成任意 App 已可自动注册 |

Android [GlobalSearchSession](https://developer.android.com/reference/android/app/appsearch/GlobalSearchSession) 只处理调用方可见的数据；它不是绕过应用数据边界的通用搜索接口。

## 各页面当前覆盖范围

| 页面 | 当前内容 | 与目标的关系 |
| --- | --- | --- |
| 主搜索 | 应用、已保存入口、可匹配的系统标准入口、已保存静态入口、标准应用搜索选择，以及部分添加建议 | 未收藏的系统标准项也可能被搜到；长按的意义是持久收藏，不是所有来源首次变得可搜。静态 XML 引用和导入固定 URI 候选需保存后才成为直接搜索结果 |
| 应用旁“快捷入口” | 所选应用的系统、可执行静态声明、已选择／已保存项、固定 URI 导入候选 | 已符合按应用归属的基本交互；缺少足够的分来源诊断，未保证设备实际覆盖率 |
| 添加目录／实验发现 | 默认已有标准应用搜索、已保存来源、旧候选和搜索导入候选；创建器、公开动作及广泛系统／静态扫描需“实验发现” | 固定 URI 快捷入口导入候选不进此目录；与应用菜单还未使用统一来源范围，特殊方案与高级操作较分散 |
| “全部快捷方式与诊断” | 有界系统快照及已保存来源，包含原始系统计数 | 不是每个 App 全部静态声明和全部未收藏导入候选的总览；名称容易造成误解；本轮修复其启动问题 |

目标交互仍是：搜索应用 → 打开该应用的快捷入口 → 点击执行／长按收藏。列表应显示“当前可取得的入口”；无法读取时给原因，不能声称已经枚举该应用内部所有功能。

## 支付宝反馈定位

用户报告：桌面长按支付宝能看到扫一扫、付款码；Search 只显示空提示，没有权限附加行；进入诊断页闪退或退回上一页。这些是用户观察，本地尚未接入其手机复现。

已确认的实现问题：

1. 0.26.11 应用菜单曾自动补入社区 URI；0.26.12 移除该补充后，未收藏、未导入且标准读取为空的场景会空。旧目录中的候选仍在，不能说全项目删掉了这些入口。
2. `getShortcuts` 的 `null`、真正空列表和过滤后为空共用空态；静态 XML 缺少元数据也可能没有附加原因。“尚未找到”没有解释是从哪里、以何种资格得到的结果。
3. 诊断页在内容视图安装前调用系统栏控制器；公共 helper 没先初始化 DecorView。本轮修复此问题，并覆盖其他同类早调用页面。

第 3 项发生在查询之前，不能用它解释应用菜单为何为空。仍需诊断页实际系统状态、返回计数及支付宝条目，才能区分系统未返回与 Search 后续筛选漏掉。桌面可见也不能据此断言这些项一定来自同一标准接口或同一用户资料。

## 优化顺序与验收效果

| 顺序 | 优化内容 | 验收效果 |
| --- | --- | --- |
| P0 本轮 | 修复诊断页及共用系统栏 helper 的启动顺序 | 无 Shortcut Host 资格也能进入诊断；旋转／重建／返回／刷新仍可用，显示状态而非崩溃 |
| P0 下一步 | 分来源诊断：资格、资料范围、原始返回数、禁用／无效／去重数、静态声明数、受限数、超时与异常 | 支付宝空列表能定位到具体阶段；读取异常不再等同“应用没有入口” |
| P1 | 应用菜单、添加目录、主搜索共享来源身份与收藏状态；诊断页明确覆盖范围 | 同一入口来源一致，已收藏标识一致；同包同 ID 去重，其他应用入口不串入 |
| P1 | 特殊方案统一外部导入，清理普通流程中的旧内置／细字段配置 | 不新增应用专用配置页；候选更新保留现有收藏和搜索来源，旧条目可复测 |
| P1 | 明确“接口可调用／已试运行／用户确认有效”状态 | 只打开首页、丢关键词、取消返回都不能计为有效功能；失败保留入口供修正，不自动换目标 |
| P2 | 在上述链路可诊断后优化缓存、刷新和延迟 | 首批应用结果不等待慢来源；保存、授权变化和应用更新后及时更新；以真机耗时验证 |

现有性能约束：标准应用搜索为独立慢来源，预算 1200ms、元数据缓存 60s、输入上限 256 个组件、输出上限 120 个入口；应用快捷菜单的系统和静态来源独立执行，总发现预算 1500ms。系统快照有 512 项上限，诊断目录每页 40 项。这些是代码边界，不是实测延迟或全量覆盖承诺。

真机验收按“发现→展示→触发→收藏→再次搜索”逐步记录，先覆盖支付宝扫一扫／付款码和另一个确有桌面标准入口的应用，再覆盖高德／百度／腾讯的关键词搜索；使用两个不同且可识别的关键词。同时检查无资格、返回空、目标禁用、超时、应用更新、隐藏和撤销资格等场景。没有这一步，不能把本地测试通过写成常用应用已稳定支持。

## 代码与验证入口

- 标准系统快捷方式：[NativeShortcutSearch.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/NativeShortcutSearch.kt)、[NativeSystemShortcutStore.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/NativeSystemShortcutStore.kt)。
- 静态声明与应用菜单：[NativeStaticShortcuts.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/NativeStaticShortcuts.kt)、[SearchAppShortcuts.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchAppShortcuts.kt)、[SearchAppShortcutsDialog.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchAppShortcutsDialog.kt)。
- 标准应用搜索：[NativeAppSearchDiscovery.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/NativeAppSearchDiscovery.kt)、[NativeRouteDispatch.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/NativeRouteDispatch.kt)。
- 目录与旧候选：[SearchEntryCatalog.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchEntryCatalog.kt)、[SearchAppAdapterRegistry.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchAppAdapterRegistry.kt)、[搜索导入](SEARCH_APP_SEARCH_IMPORT.md)、[快捷入口导入](SEARCH_APP_SHORTCUT_IMPORT.md)。
- 诊断与启动回归：[SearchShortcutsActivity.kt](../apps/search/app/src/main/java/dev/omniflow/omniflow/SearchShortcutsActivity.kt)、[SearchShortcutPageStartupTest.kt](../apps/search/app/src/test/java/dev/omniflow/omniflow/SearchShortcutPageStartupTest.kt)。

0.26.12 历史证据为 Debug／Benchmark 各 278 项本地 JUnit 通过，Python 312 项通过；见 [对应版本记录](SEARCH_STANDARD_SHORTCUT_LIST_20261109.md)。这些没有覆盖本次诊断页实际启动缺陷，也不是第三方真机验收。本轮修复的红绿回归、本地构建与剩余限制另行记录，不沿用历史测试冒充本轮结果。

## 本轮修复与实际验证

`OmniNativeUi.applySystemBarContrast` 现在先获取 `window.decorView`，确保原生窗口完成初始化，再读取系统栏控制器。诊断页、备份页、个人设置页和来源管理页共用这项修复；没有用忽略异常的方式绕过问题。

新回归使用 Android 13 平台运行库及实际 Activity 生命周期。旧代码在三个页面用例中出现 `PhoneWindow.mDecor` 空指针，包含权限页按钮进入诊断的流程；首次另有一个测试自身把生命周期检查放得过晚，已调整到测试 Activity 的 `onCreate` 内。修复后四项全部通过，覆盖无 Host 进入诊断、页面重建及返回刷新、系统栏明暗模式、其他早调用页面。

| 本轮检查 | 实际结果 |
| --- | --- |
| Python Search 回归 | 312 项通过 |
| Debug／Benchmark JUnit | 各 282 项通过，0 失败、0 错误、0 跳过 |
| Debug／Benchmark APK | 本地离线编译成功，`dev.omniflow.search`，`0.26.13-dev / 32` |
| Debug／Benchmark Lint | 各 0 错误、42 警告；与 0.26.12 按规则、消息、文件比较无增减 |
| 构建身份 | 验证前后源码指纹一致；两包签名校验通过，与 0.26.12 候选同证书 |
| 手机验收 | ADB 无设备；用户手机崩溃消除、支付宝入口返回情况和真实跳转仍待验证 |

本地工件与完整证据：`D:\Android\Builds\OmniFlow-search-discovery-audit-20261109`，包含红测和绿测 XML、两版最终 JUnit、Lint、签名、APK 元数据、源码指纹及 `build-info.json`。优化候选 `OmniFlow-Search-0.26.13-dev-benchmark.apk` 为 363988 字节，SHA-256 为 `67cc4596fe87d25d2903cec72547aa54236f8850a5149f61b014852cb8e304ea`。

此次交付为本地测试签名候选，不是生产签名发布；未触发 GitHub Actions，未推送、发布或合并主线。下一轮首先补齐分来源诊断，继续查明支付宝空结果，而非据此次启动修复宣称它已可读取。
