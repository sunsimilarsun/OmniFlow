# Search P0：中文联系人与应用快捷入口修复交接（2026-10-30）

## 基线与变更

- 仓库：`sunsimilarsun/OmniFlow`，从已合入 PR #129 的 `main` 新建分支 `fix/search-contact-hanzi-shortcuts-20261030`。
- 只涉及 `apps/search/` Kotlin 源码、测试和本文件；不恢复旧 Core/ZIP 耦合，不触及其他八个 APK。
- 参考 SearchEVO 的功能体验：同一搜索框检索联系人、快捷入口、应用和网页；**不使用其闭源配置或猜测微信/支付宝内部 URI**。

## 缺陷 1：中文联系人

原始源码：`SearchScopes.contacts=false` 是隐私默认值；只有用户在 Search 设置明确开启并授权 `READ_CONTACTS` 才可查询。同时 `providerState()` 对所有单字查询返回 `short_query`，因此常见单字姓氏直接失效。原 `searchContacts()` 电话记录优先，可能挤占无号码联系人，且依赖 ROM 的筛选实现。

修复：
1. 用户明确开启后单字汉字可查；单字符 Latin/数字仍被限流。
2. 联系人姓名过滤优先，再补充电话号码过滤，按联系人 ID 去重，最多展示 8 个结果；姓名精确、前缀、包含匹配按相关性排序。
3. 对汉字查询增加限定的 SQL `LIKE` 名称子串回退，匹配参数已转义、服务端执行，最多遍历 32 条命中记录；不能从全量无界通讯录建立本地索引。
4. OEM 不支持可选子串回退时保留前置过滤结果；撤销权限时不得继续查询；查询执行在后台线程，支持取消。
5. 搜索没有匹配结果、联系人来源关闭且输入汉字时显示进入 Search 设置的开关入口。

暂未实现：离线拼音全拼/首字母通讯录索引，个别 ROM 上任意位置的全拼匹配；需另设 P1 及授权、缓存、更新、性能策略。

## 缺陷 2：系统快捷方式与独立 APK

系统 `LauncherApps.getShortcuts` / `startShortcut` 受 `hasShortcutHostPermission()` 约束，普通搜索应用不能通过 `READ_CONTACTS`、`QUERY_ALL_PACKAGES` 或普通运行时权限获得 Shortcut Host 资格。根据 Android 文档，该资格主要归当前桌面启动器或活动语音交互服务。因此不把“没有宿主资格”误判为“没有快捷方式”。

修复：
1. 保留有资格时的原生动态/预设/已固定快捷方式检索、启动和缓存失效机制。
2. 在已存在的 Search 规则存储中增加 `actionType=deepLink`，用户手动指定目标包名和该 App 公开的固定 URI；支持 HTTP(S) App Link 和可解析的自定义 scheme。与 `activity` 一样参与中文搜索和首页快捷入口展示。
3. `deepLink` 强制 `specifiedApp` 且目标包非空，不允许目标 Activity、`{query}` 占位符、`file:` / `content:` / `javascript:` / `intent:` 等危险 URI，以及敏感凭据参数。分发采用现有 `Intent.ACTION_VIEW` + `setPackage`，仅打开对外公开且匹配的 Activity，不借助无障碍模拟点击，也不承诺内置微信/支付宝入口必定有效。
4. 配置变更后旧搜索卡片不得悄悄重定向到新 URI、包名或动作类型。保留规则 JSON v1 字段结构，不在导入时执行操作。

暂未实现：在未获得 Launcher Shortcut Host 资格时自动枚举其他 App 的动态/固定快捷方式；也未接入 Android `ACTION_CREATE_SHORTCUT` 用户选择器。这两项不能作为已修复或已测试能力。

## 需要在本地 Windows 开发环境执行的门禁

```powershell
cd apps/search
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --no-daemon
```

如果使用仓库现有脚本，应从根目录运行 `scripts/build_search.ps1`，并使用本机已配置的 JDK 17 / Android SDK API 36 / Gradle 8.13。

## 设备验收矩阵

| 场景 | 预期 |
| --- | --- |
| 未开启联系人来源 | 不查询通讯录，出现清楚的启用提示 |
| 未授权/拒绝/撤销 `READ_CONTACTS` | 不泄露结果，提示授权和重新进入设置 |
| 联系人“张三”，查询“张”“张三”“三” | 在支持目标 Provider 选择条件的 ROM 上找到该联系人 |
| 联系人无号码、同一联系人多号码 | 仍可检索，且每个 ID 最多一条结果 |
| 搜索联系人电话号码 | 由 Android Phone Provider 正常返回命中 |
| Search 不是默认桌面 | 系统快捷方式提示宿主资格受限，已配置 Activity/Deep Link 仍可查 |
| 新增 `demoapp://open/scan` 绑定 `example.scan` | 可搜索该规则，目标 App 有公开匹配入口时才可实际启动 |
| 删除、关闭或修改规则后旧卡片点击 | 不启动旧目标或新目标，提示刷新 |
| 导入危险 URI、改变目标包、覆盖规则 | 拒绝无效/危险配置，不隐式执行 |
| Android 7.0 / 8 / 12 / 14 / 16 不同 ROM | 重新验收权限、联系人 Provider、直达链接、IME 和生命周期 |

## 证据与限制

- 已实际更改 GitHub 独立修复分支上的 Kotlin 源码和新增/扩展 JUnit 测试源码。
- **尚未执行 Android Gradle/JUnit/Lint、重新编译 APK、设备安装与真机验收**：当前执行环境没有 Android SDK，不把源码提交等同验证通过。
- **未运行 GitHub Actions**。本仓库的 Actions 仍必须由用户单次明确批准才允许运行。
- 后续仅在本地构建和真机通过后，将本分支作为下一轮独立 Search 修复合入主线。
