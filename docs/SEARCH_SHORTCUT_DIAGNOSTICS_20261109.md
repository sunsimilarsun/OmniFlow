# Search 0.26.14 分来源快捷入口诊断

基线：`e37f77053c2a6f93b5001c20097ade20cf986281`（0.26.13）。本轮版本 `0.26.14-dev / 33`，本地分支 `codex/search-shortcut-diagnostics-20261109`。

## 支付宝已确认的阻断与未确认部分

用户提供的 2026-11-09 15:34 截图中，诊断页可打开，系统状态与资格均为 `host_permission_required`。结合实际源码路径，此时 Search 没有取得系统快捷方式读取资格，`getShortcuts` 不会执行；旧页面的“系统返回 0”是默认计数，不能作为支付宝返回空列表的证据。

这修正了此前仅依据“应用菜单没有权限附加提示”优先猜测查询空结果的判断。用户随后补充“助手角色：已选择，交互服务：未激活”。但源码复核发现旧版 `active()` 将查询异常折叠为 false，因此该阶段只能说明未确认匹配，尚不能排除查询失败。后续新版报告与已连接手机的只读复核见下一节。

系统 Host 资格、已选默认助手、语音服务组件匹配分别核对。Android 官方将当前桌面及当前活动语音交互服务列为可访问主体；“默认助手已选中”不能单独证明 Host 已授予。[LauncherApps](https://developer.android.com/reference/android/content/pm/LauncherApps#hasShortcutHostPermission())

`VoiceInteractionService.isActiveService` 在 Android 13 源码中比较系统配置的组件，不能把该布尔值表述为服务已绑定或已执行 `onReady`；新版诊断使用“系统语音服务匹配”。[AOSP 实现](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android-13.0.0_r1/core/java/android/service/voice/VoiceInteractionService.java)

新增 nullable 服务匹配查询与 `voiceQueryFailed`，权限页分别显示“已匹配／未匹配／查询失败（状态未知）”；状态监视器整体读取失败及全局复制报告也保留未知。兼容原有 Boolean 能力门禁，未知时不视为已授权，不自动重新请求角色。

只读核对未发现支付宝包名可见性漏声明、先截断全局快照再筛包、快捷方式查询 flags 缺失、助手服务 Manifest/XML 配置缺项。另核对 0.26.13 benchmark APK 的实际打包 Manifest 与经资源表映射的 `res/Ix.xml`：服务名、绑定权限、session/recognition 名称、`supportsAssist=true` 均保留，资源路径压缩不代表 XML 缺失。不凭该截图归因为特定 ROM。

## 后续真机复核：用户重新选择助手后确认恢复

2026-11-09 用户提供 16:50:47 的新版报告：API 31、当前资料序号 0、Host `denied`、`permission_before_query`、语音服务明确不匹配；静态启动组件返回 1、过滤 0、可读 1、缺元数据 1、文件尝试 0；五类本地补充来源均 0。静态查询代码已传 `GET_META_DATA`，本次停在该启动组件没有可用的 `android.app.shortcuts` 资源 ID，未进入 XML 解析或执行权限检查。

随后设备已连接 ADB，只读确认实际安装 `dev.omniflow.search / 0.26.14-dev / 33`、Android API 31、当前用户 0。本轮没有安装应用或写系统设置；助手重选由用户在系统设置中完成。

| 实机证据 | 重新选择前 | 用户先切换再选 Search 后 |
| --- | --- | --- |
| 当前用户的 ASSISTANT 角色 | `dev.omniflow.search` | `dev.omniflow.search` |
| secure `assistant` | SearchVoiceInteractionService | SearchVoiceInteractionService |
| secure `voice_interaction_service` | 小爱 `com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService` | `dev.omniflow.search/dev.omniflow.omniflow.SearchVoiceInteractionService` |
| `dumpsys voiceinteraction` 实际组件 | 小爱，`mBound=true` | Search，`mBound=true` |
| 用户反馈 | Search 读不到支付宝入口 | “是的现在可以了” |

由此确认这次直接阻断是默认助手选择与实际语音交互服务配置未同步。重新选择后两个组件配置与实际绑定一致，用户确认恢复。尚未确定最初是哪一系统流程使配置分离；不能把本次恢复泛化为所有 ROM 的解决保证，也没有逐项启动扫一扫、收付款或完成付款的测试。

只读 shell 查询支付宝系统快捷方式（用户 0，flags 15）确认 4 个已启用的动态项，flags 均 `0x89 [DynIc-fStr]`、`Not disabled`：

| ID | 系统名称 |
| --- | --- |
| 1001 | 扫一扫 |
| 1002 | 收付款 |
| 1003 | 收钱 |
| 1000 | 更多设置 |

因此桌面可见而静态 XML 读取无结果并不矛盾；这些入口已由支付宝通过动态快捷方式发布，不需要用社区 URI 解释其存在。上述 shell 读取仅用于诊断，没有向 Search 注入结果，未保留 Intent、URI 或参数。

复核注意：API 31 的 `cmd shortcut has-shortcut-access` 前后均返回 false，不能拿它否定本次恢复。该 shell 命令直接调用仅检查默认 HOME 的 `hasShortcutHostPermissionInner`；应用 `LauncherApps.hasShortcutHostPermission()` 还会先检查额外 Host 名单。非桌面助手可出现 shell false、应用可用的正常组合。[Android 12 ShortcutService](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android-12.0.0_r1/services/core/java/com/android/server/pm/ShortcutService.java)

后续产品改进应在“角色已选、服务未匹配、Host 拒绝”时解释配置尚未同步并引导系统重选，回来复核真实状态；保持标准快捷方式优先、特殊方案导入补充，不恢复品牌入口自动注入。此项提示改进尚未新增实现，本次后续仅更新实机结论，没有新 APK。

## 本轮实现

应用旁“快捷入口”菜单新增“读取诊断”“重新读取”，诊断内容在同一个弹窗内切换，并可“复制诊断”。每次重新读取取消旧任务、清除系统快照缓存、使用新的取消信号；旧请求晚到不能覆盖新结果。诊断与复制不会执行目标入口、请求权限或写收藏。

复制报告仅包含当前应用包名、系统版本、读取阶段、计数和有限静态受限声明名称／ID，不复制搜索关键词、配置 URI、Intent 参数、其他应用列表或异常正文。尚未开始、读取失败、超时与来源繁忙都保留未知状态。

| 来源 | 新诊断内容 | 明确区分 |
| --- | --- | --- |
| 系统快捷方式 | 真实 Host 结果、资料序号、语音服务匹配、请求 flags、缓存命中、降级说明、停止阶段 | 未查询／无响应、返回 null、成功返回空列表、过滤后为空、查询后撤权 |
| 系统过滤 | 原始返回数、其他包、禁用、无效、重复、有效去重与实际载入数 | 平台未返回与 Search 过滤，不把截断说成全量 |
| 静态声明 | 原始启动组件、过滤数、元数据缺失、文件尝试数、声明数、解析拒绝、重复、资源失败 | 没有可见启动组件、组件被过滤、没有元数据、XML 无声明、解析／资源失败 |
| 静态目标 | 可执行候选数、受限候选数，最多 12 条固定原因明细 | 未导出、目标权限不足、停用、目标缺失／不可见、歧义、无效声明、重复 ID |
| 本地补充 | 系统收藏、静态收藏、应用创建器保存、手动／目录规则、固定 URI 导入候选的当前应用计数 | 真正零项与存储读取失败；规则库损坏时暂不合并导入候选；停用／重合不重复加入 |

各来源在跨来源合并前分别计数，不能简单相加为菜单行数；重复声明与受限计数可能重叠。静态文件到达上限时只计已处理范围；资源或签名检查失败不伪装成无声明。

全局诊断目录同步改为：无查询响应时显示“返回数量未知”，显示助手角色、语音服务匹配与实际资格，并提供系统诊断复制。该页只覆盖有界系统快照与已保存项，未保存的静态声明和固定 URI 候选仍在所属应用菜单诊断。

截图还直接显示诊断页透出了底层权限页。现改用与其他管理页一致的 `SafePage` 不透明窗口和稳定背景，移除该页的跨窗口模糊子窗口，保留页面内卡片样式。

本轮没有恢复品牌 URI 自动注入，也没有扩大静态执行权限、加入 Root 扫描或跨用户资料访问。静态目标不存在时，改为该候选的固定受限原因，避免误记成整个资源文件失败；仍不能执行该目标，其他同文件声明继续处理。

## 手机诊断操作

1. 更新到 0.26.14，搜索支付宝，点击该应用的“快捷入口”。
2. 点击“重新读取”，等读取结束，再点“读取诊断 → 复制诊断”。
3. 同时保留权限页的助手角色、语音服务匹配与实际资格。如果原截图中的 Host 拒绝仍存在，系统来源应明确显示未查询；无需靠反复收藏来改变资格。

如新版确认为“助手已选择、服务未匹配”，可在系统数字助理设置先切换到“无”或原助手，再选择 Search，返回重新核对三项状态。这可能促使系统重新同步，不能保证恢复；已持有角色时重复角色申请可能直接返回成功，不能当成服务已重新生效。应用没有通过公开 API 强制修改该系统配置或授予 Host。[AOSP 角色申请实现](https://android.googlesource.com/platform/packages/modules/Permission/+/5e9f18aad4fd5167abadffd9d67fb90f90d45b3c/PermissionController/src/com/android/permissioncontroller/role/ui/RequestRoleActivity.java)

后续按报告判断：

| 结果 | 下一步定位 |
| --- | --- |
| Host 拒绝、语音服务不匹配 | 核对默认助手实际选择了什么服务，以及服务选择是否生效 |
| Host 拒绝、语音服务已匹配 | 检查系统授予／用户资料状态；没有日志前不认定 ROM 或应用配置根因 |
| 语音服务查询失败 | 保持未知，先复查系统状态，不把查询失败判断成服务未配置 |
| Host 已授予，系统返回 0 或 null | 核对该包与当前资料的系统发布范围，不把桌面菜单当作同一 API 的返回证据 |
| 系统返回大于 0、有效项为 0 | 按禁用／错包／无效／重复计数定位过滤阶段 |
| 静态启动组件可读但缺元数据 | 这条静态补充路径未取得声明，优先继续核对系统路径 |
| 静态声明存在但目标受限 | 看具体原因；普通静态直接启动与系统快捷方式启动权限不同 |

## 验证与交付

本地离线验证通过：Debug 与 Benchmark 各 314 项 JUnit，无失败、错误或跳过；Python 312 项通过。新增 32 项覆盖系统过滤与资格变化、静态声明分阶段计数、诊断文本、真实页面刷新／复制／关闭隔离，以及服务查询失败后的状态恢复。双 APK 构建及 lint 完成，lint 各 0 错误、41 警告（上一版 42）。未执行 GitHub Actions，未推送、发布或合并主线。

版本元数据核对为 `dev.omniflow.search / 0.26.14-dev / 33`，minSdk 24、targetSdk 36；双包签名校验通过，与 0.26.13 证书一致。构建前后源码输入指纹一致：`4bd390a217cd8660c9a3e7690a2ae4a65e6db0a2c916dcc00c7d2490049dc98c`。

工件与完整证据目录：`D:/Android/Builds/OmniFlow-search-shortcut-diagnostics-20261109`。

| APK | 字节数 | SHA-256 |
| --- | ---: | --- |
| `OmniFlow-Search-0.26.14-dev-benchmark.apk` | 374712 | `2679164c8a56a4c37152561025757f6b5b6c7a9b70a43591f14981d7f2279462` |
| `OmniFlow-Search-0.26.14-dev-debug.apk` | 2565165 | `5c289c4f8c2c5dc2568aad21b5e97b97bf2556a7d670fa56147a0acf5795b8fb` |

证据包含最终 JUnit XML、lint XML、完整构建日志、Python 日志、APK 元数据与签名、`build-info.json`。首次编译的非公开 UserHandle 属性访问及测试 shadow 的继承静态重名问题已修正，失败日志保留；新增语音未知态修复前的通过记录单独归档，最终结果以本节输入指纹为准。

构建验收阶段没有 ADB 设备，以上自动检查不包含真机测试。后续设备接入的配置复核与用户恢复反馈单列于“后续真机复核”一节；未逐项验证入口执行。原 APK 与构建输入保持不变。
