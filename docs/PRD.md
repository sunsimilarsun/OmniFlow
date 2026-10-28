# OmniFlow Router v0.1 · PRD

> **历史范围说明（2026-10-28）**：以下保留对应日期/版本的设计或状态，不作为当前功能、基线与排期。当前B10 `7018c90` 的全工程规划见[ROADMAP](ROADMAP.md)，现有架构及目标契约见[ARCHITECTURE](ARCHITECTURE.md)。若与旧文中的“当前/未来/未实现”或旧分支顺序冲突，以实际源码和当前路线为准。

版本：0.1.0-draft　日期：2026-10-20　平台：Android 首发。

## 1. 产品目标

从用户的输入开始，将关键词或 URL 通过可配置的快捷入口发送给指定系统应用/第三方 App 或 OmniFlow 自身 WebView。未来同一规则可以由经过授权的 AI 调用；**首版所有操作由用户主动触发**。

## 2. 本期界面

首页只有统一搜索栏与横向快捷键、当前规则预览、快捷键管理菜单。不引入桌面启动器模式、联系人搜索和 AI Chat 模块。

### 核心行为

1. 用户输入内容。点击某个快捷按钮，会用该按钮自身规则生成 URL 并立即执行。
2. 用户在搜索框按回车/点击箭头，若存在 `alias + 空白 + 查询词` 的规则，则采用匹配规则；否则采用当前选中快捷键规则。
3. 用户直接输入 `http://` 或 `https://` URL，跳过模板，但**保留当前目标应用/打开方式**。
4. 每条快捷键指定：`name`、`alias`、`iconKey`、`urlTemplate`、`openMode`、（指定 App 模式的）`packageName`、`enabled`。
5. `urlTemplate` 必须含 `{query}`；用 `Uri.encodeComponent` 替换关键词。
6. 用户从 Android `ACTION_MAIN + CATEGORY_LAUNCHER` 可发现的 App 中选取包名。未找到 URL Handler 时不自动换 App。
7. `system` 模式交给系统处理；系统可能展示选择器。`internalBrowser` 模式在简易 WebView 中打开。
8. 若系统 `startActivity` 抛出异常，界面显示明确错误、URL、复制按钮。不会修改规则、不自动退回网页。
9. 配置持久化。JSON 导入需校验与二次确认替换。

## 3. 异常与边界

- 空查询：提示错误；非法模板：保存前拒绝；重复前缀：拒绝。
- 未找到目标 Activity：`NO_HANDLER`，可能为 App 未安装、不支持 URL 或设备可见性/导出限制。
- Android 同意启动 ≠ App 内页面搜索成功。不声称检测 App 内部结果页是否加载成功。
- 应用选择器不是全量应用枚举；Android 11+ 可能过滤不可见应用。
- `http(s)` 之外的自定义 Scheme 暂不支持；后期作为高级 Intent 规则增加。
- 配置读取错误时不自动覆盖原数据；可由用户确认重置。
- 已编写但未真机验证，UI 性能与 SDK 适配情况待构建验收。

## 4. 验收优先级

P0: 关键词/前缀/URL 解析、URL 编码、快捷键点击直达、包名手动选取、明确报错、规则持久化。

P1: 编辑/排序/删除/停用规则、JSON 导入导出、内置简易 WebView。

## 5. 非本期事项

Launcher / Widget / 无障碍 / 系统信息读取 / 媒体嗅探 / AI Chat / Agent Tool / WebDAV。后续扩展保留接口，但不让第一版依赖它们。


## Router v0.2：SearchEvo 搜索备份迁移

1. 在「管理搜索快捷方式」右上角点击「导入 SearchEvo ZIP」。
2. 本地读取 ZIP 中 `info.json` 的 `search` 数组，仅迁移搜索配置；不迁移应用清单、联系人、快捷动作、Corner 设置或原始图标文件。
3. `%s` / `%q` 转为 `{query}`；允许自定义 URI Scheme、空别名、指定 App 和显式 Activity。
4. 导入前展示预览、重复项及风险提示；显式 Activity 和包含 `externUrl` 的条目默认不选中。原始 `externUrl` 暂不执行。
5. 点击确认后合并到已有配置；原有规则不删除，不进行网络上传。
6. 用户选择的目标启动失败直接报错；不执行自动改用其他 App 的回退逻辑。
7. 对只有 Activity 的入口仅尝试打开对应页面，不谎称搜索词已传入。

**暂不支持**：原备份图标迁移、Intent URI Extras、Shell、Tasker、415 条快捷动作，以及 AI 自主执行。
