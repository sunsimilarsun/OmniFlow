# OmniFlow R2 · 可选模块能力协作与外部 App 交接（2026-10-29）

> Draft、未合入 B10/main。以 R1 PR #125 的精确提交 `7d3a54d` 为基线；当前仍是打包所有业务代码的单 APK，并非完成物理拆包或在 App 内安装。
>
> 此切片引入可验证的**能力决策**和**真实 Android Chooser**。不运行 GitHub Actions（须用户另行批准），未执行 Flutter / Android SDK / APK / 真机验收。

## 必须遵守的职责边界

- Core：Router、模块发现与协议协商、Android Intent/SAF 分发、权限与用户确认、通用文件访问接口。Core 不承载业务数据所有权、Media3、WebView、RSS 拉取、Todo/AI 业务实现。
- 可选模块：Browser、Media、Notes、RSS、Todo、AI、Actions、Home。Browser 媒体嗅探归 Browser，Media 专司播放/下载/任务索引。Router 主持入口但不直接加载所有模块；Home 由系统角色决定，可不安装。
- 规范调用：`capability + version + input URI/text + caller + user approval`，结果明确返回成功、未安装、不支持、取消、受限和错误。**调用者不能直接依赖被调用者的 Kotlin/Dart 业务类。**
- 当前 `ModuleCapabilityPolicy.resolve()` 传入 `installed` 的真实来源尚未实现；单体版本只可传 `bundledModuleIds()`。绝不可把本结果当作 Android 安装发现。
- 禁止随模块停用/卸载删除用户 Notes、下载文件或其他模块数据。拒绝未知能力与非授权动作。

## 协作决策矩阵

| 发起者 | 能力/目标模块 | 内部执行 | 未安装时可选外部行为 | 边界 |
| --- | --- | --- | --- | --- |
| Browser | `media.play` / Media | 播放与会话 | `ACTION_VIEW` 选择 MX Player 等兼容 App | 只交媒体 URL，不交 Cookie、请求头、离线缓存；不保证可播 |
| Browser | `media.download` / Media | 保存、续传、复用 | `ACTION_SEND` 分享链接 | **不是下载成功**，不能创建虚假的下载任务 |
| Browser | `notes.save` / Notes | Markdown、Reader 正文与来源 | 分享选中正文/URL 到用户选的笔记 App | 不等价于 OmniFlow Notes 持久化 |
| RSS | `web.reader` / Browser | Reader | `ACTION_VIEW` 让用户选择浏览器 | 外部浏览器未必有 Reader 模式 |
| RSS | `notes.save` / Notes | 保存文章/链接 | 分享文章文本/链接 | 不保证对方保存 |
| AI | `notes.read` / Notes | 明确授权后读取指定材料 | 无通用自动读取替代 | 必须由用户选择内容后才可分享 |
| AI | `tasks.create` / Todo | 创建待办 | 分享任务文字 | 不代表提醒已建立 |
| Actions | `actions.execute` / 多模块 | 按项预览、授权、提交 | 无通用替代；逐项阻断 | 不能部分静默执行 |
| Home | `home.cards` / 多模块 | 按已安装提供者显示 | 隐藏不可用卡片、显示安装入口 | 无模块时不触发其后台服务 |
| Router | `web.open` 等 / 多模块 | 按能力查找 | 显式供选择已安装处理器 | 已指定 App 的规则失败仍直接报错 |

## 本轮实际接线

1. `ModuleCatalog` 声明八模块细化能力；`ModuleCapabilityPolicy` 作为纯 Kotlin 请求解析器，接受 **显式**已安装集合、停用集合。`ModulePreferences.resolve` 接到原生 RSS Reader 的实际缺模块判断。未知能力与无等价外部行为返回 NONE。
2. `ExternalAppHandoff` 实际使用 Android `ACTION_VIEW`/`ACTION_SEND` 和系统 Chooser；校验 HTTP/HTTPS URL、拒绝带 userinfo 的链接。选择前提示完整 URL 可能含签名，**不传递网页 Cookie、Authorization、内网私有文件**。
3. Browser 嗅探列表增添「使用第三方播放器」「分享给其他下载 App」，即使内置 Media 存在也允许主动选择。不会改变既有下载去重与已有缓存播放链。
4. RSS 打开 Reader 时如 Browser 被关闭，先验证 HTTPS URL，再显示外部浏览器确认/选择流程；不自动改掉 Router 已指定的 App。
5. Windows/Linux Bootstrap 同步新增 Kotlin 生产文件和 JUnit/纯 Kotlin 测试文件；Flutter 模块中心说明同步。

## 分包路线与依赖切除

R3 至少应有：
```
core/                 # 路由、模块注册、协议、安全、能力/Intent 分发
features/browser/     # WebView、嗅探、网页脚本、Reader；不 import Media/Notes
features/media/       # Media3、播放器、离线任务及通知
features/notes/       # 文件笔记、Markdown、SAF 文件逻辑
features/rss/         # Feed、信息源/聚合卡片
features/todo/        # Todo、重复规则、通知与 Alarm
features/ai/          # AI、隐私、上下文授权
features/actions/     # 审批、操作计划、动作回执
features/home/        # 桌面角色与卡片容器
```

**代码搬入目录不等于拆包。** 每个模块必须能在构建图中排除，Core 仍可单独编译，其他模块正常启动。审计现有 `BrowserActivity` 对 `MediaOfflineDownloads`、`MediaPlayerActivity`、`MediaPlaylistStore` 的直接引用，以及 `MainActivity` 对业务模块 Activity 的静态引用，改为协议客户端。新数据以文件为权威；放弃旧 Room 迁移。

模块下载安装选择：不采用热加载任意 DEX/SO/脚本执行原生权限。目标为由 OmniFlow 模块中心发起、Android `PackageInstaller` 需用户确认的**签名扩展 APK**，不暴露独立桌面入口；模块使用独立包名，通过显式 Binder/Intent 协议协作，安装/卸载由系统控制。仅从被信任分发地址/用户选择文件验证模块签名、SHA-256、版本和能力清单；校验实际签名者，不依赖仅有 manifest 字段的自报身份。该设计允许网络下载或本地导入，但本 R2 **尚未实现安装器**。

## 测试与下一步验收

- 本轮本地用 JDK/Kotlin 编译了独立纯策略源：模块目录检查 11 项、能力决策检查 15 项，均通过。**这不是提交后完整 APK 的构建验证**。
- 新增 JUnit 源码（尚未运行 Android Gradle）；仍需在配置有 Android SDK 和 Flutter 的设备执行构建、全量测试、Browser/RSS/外部播放器 chooser/返回、拒绝失效 URL，以及 Home/下载后台服务卸载场景。
- 下一实际代码切片：`BrowserMediaPort` 移走 Browser 对 Media3 的全部静态依赖；`NotesPort` 移走 `FreshNoteCapture` 直接依赖；随后按模块进行可排除构建验证。持续把单体服务与业务功能从 Core 中迁出。
