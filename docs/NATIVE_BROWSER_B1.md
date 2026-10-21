# OmniFlow B1：原生 BrowserActivity（首批功能）

## 定位与原则

OmniFlow 仍为 **一个 APK**：`RouterEntryActivity` 是唯一桌面搜索入口，`BrowserActivity` 是用户选中“内置浏览器”后按需创建的独立 WebView 工作空间，`MainActivity` 只托管过渡阶段的 Flutter 设置。**不在 Router 冷启动期间创建 WebView、Flutter Engine、浏览器数据库或网络请求**。

Browser 使用 Android 系统 WebView，无额外 Chromium/Gecko 运行时。为消除双实现，本分支删除旧 `BrowserPage` 和 `flutter_inappwebview` 依赖。此前已经删除的 Flutter Router `HomePage` 不恢复。

## 第一批已实现（B1）

| 需求 | 当前实现 | 限制 |
| --- | --- | --- |
| 独立浏览器工作空间 | `BrowserActivity` / Manifest `documentLaunchMode=always`，独立 `taskAffinity`；每次 Router 明确打开内置浏览器，或在「OmniFlow 设置 → 打开内置浏览器」主动点击时，新建浏览器文档 | Android 系统/ROM 最近任务表现待真机验收 |
| 地址栏 | 输入 HTTP/HTTPS 网址，自动补全无 scheme 的域名，回车或「前往」打开 | 暂不把任意普通关键词默认送到外部搜索引擎 |
| 导航 | 后退、前进、刷新，返回键优先遍历当前 WebView 历史 | 跨进程销毁恢复只保存每个标签当前 URL，不承诺恢复完整 WebView back stack |
| 多标签 | 每工作空间最多 8 个；按需创建标签 WebView；可切换、关闭；保留后台标签的当前状态直到工作空间销毁 | 后台活跃标签有额外内存成本，后续做标签冻结 |
| 页面持久化 | 系统重建工作空间时从 `savedInstanceState` 恢复各标签 URL、标题和选中状态 | Android 完全移除任务后无法保证恢复；未实现跨任务长期会话库 |
| 浏览历史 | Browser 专用 `SharedPreferences` 存储最近 100 条 URL/标题，允许清空 | 未提供无痕模式与 Cookie 清理；历史功能只在浏览器启动后使用 |
| HTML5 媒体 | WebChromeClient 支持网页自带视频全屏界面 | 暂无独立播放器或 HLS 嗅探 |
| 下载 | `DownloadListener` → **确认对话框** → 系统 DownloadManager；限制 HTTP/HTTPS，净化文件名 | 登录 Cookie 不自动添加；需要鉴权的文件可能无法下载；不支持边下边播 |
| 网页安全 | 拒绝 file/content/intent/javascript/custom scheme，禁用 file/content access、混合内容、JS 自动开窗、第三方 Cookie；允许正常网页 JS 与 DOM 存储；显示 HTTP 明文警告 | 应用级允许由用户主动打开的 HTTP 明文网站（Android 9+），但 HTTP 传输没有加密，不能保护站点隐私数据；不承诺拦截广告 |
| 任务与数据隔离 | Router 最近任务隐藏、Browser 显示；Flutter 设置不参与浏览器导航 | 单 APK，同进程，不代表不同浏览器标签是独立进程 |

## 主入口与路由行为

当规则 `mode=internalBrowser` 且 `actionType=url` 时：

`RouterEntryActivity` → `BrowserUrlPolicy.normalize(url)`（HTTP/HTTPS）→ 显式 `Intent(BrowserActivity)`，携带 URL、`FLAG_ACTIVITY_NEW_DOCUMENT | FLAG_ACTIVITY_MULTIPLE_TASK`。

拒绝不受支持的 Scheme 时**显示错误并保持 Router**，不能自动改用系统浏览器或其他 App。用户选定的其他路由模式（系统默认/指定 App/显式 Activity）保持原有“只尝试指定目标、失败不自动兜底”的逻辑。

Browser 打开网页之后，网页自身跟随普通 HTTP(S) 链接仍在当前 WebView 中。Android 9+ 上 B1 为了兼容用户主动打开的 HTTP 网站，明确启用应用级明文传输许可，并在浏览器地址栏下显示 HTTP 未加密提醒；请勿在此类页面输入密码或敏感信息。浏览器遇到非 HTTP(S) 导航时中止，不自动拉起其他应用。以后如要打开 `mailto:`、`tel:` 或其他 App，必须做显式的用户确认与权限控制。

## Android 真机验收

在 CI 全部通过后，优先到相应 Actions Run 的 Artifacts 下载 **`OmniFlow-B1-browser-profile-apk`**，解压后安装 `app-profile.apk`。该测试版的应用名为**「OmniFlow 浏览器测试」**，应用包名 `dev.omniflow.omniflow.b1probe`，可以和正式 OmniFlow 以及旧 P0.6 启动测速包同时安装。不要卸载或清空原软件数据。需要使用旧配置验证迁移时，再通过同签名的常规 APK 进行。

1. 打开 Router，确认首帧没有 WebView 或 Flutter 初始化。长按「设置」获取 P0.6 启动诊断报告，与上游版本在同设备对比。
2. 在「OmniFlow 设置 → 打开内置浏览器」主动点击进入空白浏览器，测试地址栏；随后在 **测试包内** 设置一个 HTTP(S) 网址规则，模式“内置浏览器”，执行。应打开另一个网页工作空间，Router 自身不加入最近任务。
3. 在浏览器点击链接，检查后退、前进、刷新、系统返回键；首次页面停止导航后，按返回应关闭浏览器文档，而非跳回 Flutter Router。
4. 地址栏输入 `example.org`、`https://example.org`、`file:///etc/passwd`、`intent://test` 等，后两者必须显式拒绝，不能跳转其他 App。
5. 新建三个标签、切换、关闭，网页状态合理，标签数量上限保护有效；浏览器在 Android 最近任务中显示独立工作空间。
6. 从 Router 再次打开第二个内置浏览器链接，Android 最近任务中应能分别返回两个网页工作空间。
7. 点击“历史”后打开一条记录、主动清空并检查仍能浏览。
8. 打开允许全屏的 HTML5 视频检查全屏进入/退出；尝试公开 HTTP(S) 文件下载，必须确认才提交 DownloadManager。
9. 退到桌面再次点击 OmniFlow 图标，仍然只显示 Kotlin Router 搜索框，不唤起此前任何浏览器标签。
10. 横竖屏、Android 12/13/14/15、不同 WebView 版本、下载通知权限状态和系统后台杀进程等场景需再复核。

**本阶段不能仅凭 CI 成功宣布真机通过。**

## 后续浏览器迭代（不混入 B1）

- **B1.1：** 标签冻结、持久化会话与崩溃恢复、书签、下载列表/取消、页面查找、桌面模式、网页权限管理。
- **B2：** 基于网络请求与网页元素的广告拦截、白名单与站点兼容；正文/图片/音频/对话清洗及阅读模式。
- **B3：** 以允许访问的媒体资源为范围，实现 MP4/MP3/HLS 等嗅探、独立播放、站点规则。不能绕过 DRM 或访问控制；WebView 无法保证拦截 `blob:` 等所有资源。
- **B4：** Android Media3 播放与缓存，下载任务队列、断点续传、边下边播以及后台任务生命周期。
- **B5：** 站点适配器/小程序、经过授权的脚本与操作工具；再评估 AI 交互。

已有裁决：SearchEvo ZIP 导入仍是低优先级后续兼容功能；**不随本次 B1 恢复**。

## 编译与回归

```bash
bash scripts/bootstrap.sh
python3 tools/verify_native_host.py
python3 tools/verify_native_browser.py
python3 -m unittest discover -s tools -p test_browser_manifest_patch.py -v
python3 -m unittest discover -s tools -p test_prepare_startup_probe.py -v
flutter analyze --no-fatal-infos
flutter test
flutter build apk --debug
```

CI 还会在独立 Runner 生成可并存安装的 Profile APK，检查同一个 Router/Browser 工作空间行为。所有子 PR 均保持 Draft，不能在真机验收前直接合并主分支。
