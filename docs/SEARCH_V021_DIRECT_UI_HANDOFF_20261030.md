# Search v0.21：直接搜索 Dock 与统一来源管理源码交接

日期：2026-10-30  
应用：独立 Android APK `dev.omniflow.search`  
源码基线：main `68372262d2aa4b8ad1d20657db3f138ad93e60b2`  
开发分支：`feature/search-v021-direct-sources-ui-20261030`

## 用户确认的行为

1. 搜索框左侧始终显示持久化**默认搜索方式**图标；点击它立即使用默认方式搜索当前输入，不弹来源选择。
2. 底部悬浮栏仅容纳**能够接收搜索词**的来源（网页、公开应用搜索）；点击按钮直接提交关键词，**不存在选中态**。
3. 快捷入口/Android App Shortcuts/`open_only` 属于执行动作，保留在结果或统一管理页；不进入悬浮搜索栏。
4. 搜索来源、应用内部搜索、一键快捷入口在同一个管理列表中新增、编辑、启停、排序。只有关键词来源可被设为默认、可显示在悬浮搜索栏。
5. 管理菜单移至搜索框右侧；银灰/冷白玻璃背景代替旧绿色底色，主题仍支持浅色、深色、自动。
6. 旧 `schemaVersion:1` 来源 JSON 可读取；存储/导出 `schemaVersion:2` 包含 `entryType`、`intentAction`、`queryKey`、`showInDock`。保留既有规则身份和顺序，不自动导入旧 Core 数据。

## 实际代码

- `FloatingSearchPanel`：输入框、清除图标、默认来源点击、搜索专用 Dock 和独立菜单；无高亮选中状态。
- `SearchMainActivity`：直接提交目标、默认来源独立、来源别名、无输入提示、原生搜索结果。
- `SearchSourcePolicy`：纯 Kotlin 的关键词来源识别、Dock 显示条件、严格默认语义。
- `NativeRouteStore`：三类来源统一数据模型，安全校验、v1/v2 JSON 和别名路由。
- `NativeRouteDispatch`：目标包确认后的公开 Intent、Deep Link、exported Activity、公开网页交接、仅打开 App；不模拟点击。
- `SearchSettingsActivity`：统一列表与编辑器、顺序移动、默认/显示开关、已安装应用选择、参数预览、JSON 备份。
- `OmniNativeUi`、`SearchUiContract`：中性玻璃配色与内置搜索来源图标；`AndroidManifest.xml` 增加公开 ACTION_SEARCH 可见性声明。
- 新增 `SearchSourcePolicyTest`、`SearchAppSourceValidationTest`。

## 能力说明

- 配置 App Search 不意味着目标 App 已经公开该接口。执行时必须能够解析到指定 App / exported Activity，否则显示不可用，不自动切换到其他 App。
- 目标 App 无搜索入口时可配置 `open_only`，但不传搜索词且不出现在搜索 Dock。
- 电话、短信、邮件、geo、market 和非搜索危险 URI 不接受为应用内部搜索；禁止 Token 等敏感 URL 字段。
- 普通快捷入口可从已安装应用列表自动填写**公开 Launcher Activity**。这不是读取所有动态或固定 Android App Shortcuts 的替代品；Shortcut Host 资格限制保持。

## 本轮验证（严格区分）

| 项目 | 证据 | 状态 |
| --- | --- | --- |
| 原生源码引用/交互静态检查 | 18 条源码静态条件 | PASS |
| Kotlin 纯策略 smoke 检查 | 系统自带 `kotlinc` 本地检查 17 条 | PASS |
| HTML v0.21 交互回归 | Chromium 360/390/430/1280 px，直接提交、不改默认、无选中态/运行时错误 | PASS |
| 原生新增 JUnit 测试源码 | `SearchSourcePolicyTest`、`SearchAppSourceValidationTest` | 已提交，未执行 |
| Android Gradle/JUnit/Lint | 当前执行容器无 Android SDK、Gradle | NOT RUN |
| ARM64 APK / 安装 / 签名 | 无本轮新 APK | NOT RUN |
| Android API 24–36 真机 | 无连接设备 | NOT RUN |
| GitHub Actions | 用户未单次授权 | 未执行 |

**代码合并与可安装发行是两套验收。** 本文只报告源码完成和能执行的本地 smoke 检查，不能推断实际 APK 已经编译或 App Search 在所有目标应用可用。

## Windows 本地构建检查

在配置好的 JDK 17、Android SDK API 36、Gradle 8.13 环境，仓库根目录运行：

```powershell
powershell -File scripts/build_search.ps1
```

脚本包含 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。编译后仍需真机验收：默认图标保持、Dock 即点即搜、联系人与 Shortcut Host 权限差异、规则启停/删除/恢复、公开 App Search 成功/失败、安装与升级。
