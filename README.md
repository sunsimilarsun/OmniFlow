# OmniFlow

**Android 轻量交互助手**：用原生搜索/路由入口连接其它 App，以按需内置浏览器实现网页净化、媒体嗅探、播放与保存。长期扩展站点规则和经用户授权的跨 App 动作。

> **状态日期：2026-10-22。** 目前仍是开发/测试项目，`0.3.0+9` 是工程版本字段，**不是正式稳定版号**。最新代码事实以 [main](https://github.com/sunsimilarsun/OmniFlow/tree/main)、PR 和 GitHub Actions 为准。PR 编译成功不等于用户设备上已验证。

## 当前已合并 main

| 模块 | 能力与边界 |
| --- | --- |
| 原生 Router | Kotlin `RouterEntryActivity` 为唯一桌面搜索界面；输入法搜索、来源快捷入口、本地应用/联系人/日历查询（按需授权）、分享/选中文字入口 |
| 路由规则 | 按用户配置的 URL 模板/别名/指定 App 执行；指定 App 处理失败**明确报错，不自动回退其它 App**；保留 OmniFlow JSON 规则导入导出 |
| 交互 UI | 轻量透明 Router 与输入法上方快捷栏；**没有第二套 Flutter Router**；Flutter 设置和浏览器等重模块按需启动 |
| 内置浏览器 | Kotlin WebView 多标签、导航、历史、HTML5 全屏、用户确认的网页下载 |
| 去广告与阅读 | 基础域名/元素拦截、按站开关；最多 5 个 HTTPS/TXT Adblock 订阅，支持部分 ABP 语法；提取正文/对话为阅读文本 |
| 媒体 B3 | 每标签媒体候选、有限用户主动深度识别、HLS/DASH/MP4/音频等资源的独立 Media3 播放、手动换源 |
| B4.0a/0b | 普通播放 128 MiB LRU 临时缓存；用户确认的持久媒体下载、DownloadManager/前台 DownloadService/管理页、暂停/恢复/重试/删除 |
| B4.1 + M0.1 | 播放器内下载进度、下载与播放各自暂停、退出播放不主动停止下载；已完成任务从下载管理打开时启用**严格只读离线缓存模式** |

**主线最近媒体合并**：[#22](https://github.com/sunsimilarsun/OmniFlow/pull/22)（B4.0b）、[#23](https://github.com/sunsimilarsun/OmniFlow/pull/23)（B4.1）、[#25](https://github.com/sunsimilarsun/OmniFlow/pull/25)（M0.1），这三项功能集成后的主线基线提交为 `00bed2cdc86d11cb51b2c0f5c9f8c18361c4beb3`；**当前 main HEAD 请以 GitHub 仓库为准**。用户曾反馈基础嗅探/播放/下载链路可用；尚不能视为所有 HLS/签名 URL/后台系统限制均验收通过。

## 正在开发，尚未进入 main

| PR | 范围 | CI/验收 |
| --- | --- | --- |
| [#26 B4.2a](https://github.com/sunsimilarsun/OmniFlow/pull/26) | 可调下载库上限、512 MiB 剩余空间保护、有限同源 HLS 安全头继承、联网字节统计 | 最新 Debug/Profile CI #193 通过；真机空间/HLS 待验证 |
| [#27 B4.2b](https://github.com/sunsimilarsun/OmniFlow/pull/27) | 匿名资源的播放/下载重复 Range 区间观测、清零计数 | 最新 Debug/Profile CI #203 通过；真机性能和统计准确性待验证 |
| [#28 已保存资源重开修复](https://github.com/sunsimilarsun/OmniFlow/pull/28) | 完全相同 URL 的完成/进行中任务复用；不同签名但同路径的离线版本仅**提示用户确认**；快速重复提交保护 | **阻塞：近期 Actions 多轮失败且未返回可解析的构建步骤/日志。尚未编译验收、未合并** |

特别注意：**从网页再次点「保存并播放」可能重新下载已保存的视频**是已报告缺陷；#28 正在修复，但**目前安装的主线/较旧 B4 测试包未包含这项修复**。网站重新签发的 URL 不可仅凭相同路径就自动复用，否则可能播错资源。

### P0 集成审查快照（2026-10-23，未合并）

[#34 集成 Draft PR](https://github.com/sunsimilarsun/OmniFlow/pull/34) 已把 #26/#27/#28 的媒体改动与 main 的 Actions 存储策略一起集成审查。新增 HLS 分片请求头惰性索引、Windows PowerShell 5.1 UTF-8 BOM 修复、保存任务重复入队防护，以及本轮 **100 条下载库截断问题修复**：UI 列表选择最新 100 条，签名变更时从完整的已完成下载索引挑选最多 6 条候选。完整 URL 不变时仍沿用旧持久 ID；不同签名不自动合并媒体身份。

**状态不是已交付 APK**：GitHub Actions 仍在 Runner 分配前失败，Android Gradle / Flutter 与真机覆盖安装未验收；本地 Windows 还需 Android SDK。纯 Kotlin 的有界最近记录选择器已经过独立 JVM 冒烟测试。详见 [P0 代码审查与风险](docs/P0_CODE_REVIEW_20261023.md)、[Windows 本地执行](docs/P0_LOCAL_WINDOWS_20261023.md) 和 [Issue #31](https://github.com/sunsimilarsun/OmniFlow/issues/31)。**不要卸载旧 App 来绕过签名不匹配**。

## 架构与使用边界

```text
系统触发 → Kotlin Router（首帧零媒体/WebView/Flutter 初始化）
                    ├─ 指定 App / URL 路由（失败不隐式回退）
                    ├─ 按需 Flutter 设置
                    └─ 按需 Kotlin Browser → MediaSniffer/Probe → Media3 Player
                                                        └─ DownloadService / 持久缓存 / 下载管理
未来：Action Hub → 可选的受权限约束 AI 动作规划
```

普通「独立播放」只使用可能被淘汰的**临时缓存**；用户明确「保存并播放」才创建永久下载任务；已完成任务从下载管理中「播放」为严格缓存模式。平台强制停止、省电策略或 Android 前台服务限时下，后台下载不保证无限持续。

## 开发与构建

需要 Flutter SDK（仓库 CI 使用 `3.35.7`）、JDK 17、Android SDK。仓库保留跨平台 bootstrap 脚本，用于生成本地 Android Host 并同步已提交的 Kotlin 源码。

```bash
bash scripts/bootstrap.sh        # Linux/macOS
flutter analyze --no-fatal-infos
flutter test
cd android && ./gradlew :app:testDebugUnitTest --no-daemon && cd ..
flutter build apk --debug
```

Windows 使用 PowerShell：`powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1`。每次 main / PR / 手动构建成功后，Debug APK 会自动上传到 [GitHub Actions](https://github.com/sunsimilarsun/OmniFlow/actions) 的 **Artifacts**；手动选择构建的 Profile APK 也会在编译成功后自动上传。每份工件包含 APK 和 SHA-256 校验文件，保留 **3 天**，运行摘要提供直接下载链接及提交 SHA；上传失败会让工作流失败。工件名称包含运行编号和重跑次数。

编译交付时应确认 Actions 工件已上传并提供下载链接。**确认构建所在 commit/PR**，不要仅根据相同压缩包名字判断功能是否已更新。Profile 测试包与普通 App 的包名/数据空间可能不同，不能证明对主包旧下载记录的升级复用。完整策略见 [APK 存储与交付说明](docs/ACTIONS_STORAGE_POLICY_20261022.md)。

## Launcher / 设置 / 邮件（2026-10-26 开发候选）

- 可选 Launcher 删除顶部“OmniFlow Home / 返回 / 选项”栏；底部“设置”进入桌面选项，保留 Widget、布局和默认桌面操作，并提供通向完整设置的入口。预览退出仍可使用系统返回。
- 搜索设置增加“打开搜索时自动唤起输入法”（默认开启，可关闭）；原生 Router 首帧绘制后再读取配置，不启动 Flutter 或浏览器。外部 URL 自动路由不触发主动弹键盘。
- 主设置的权限操作收纳至“高级设置 → 权限与系统交互”；规则 JSON 导入、复制备份、恢复样例移至“搜索来源”管理页，导入仍需校验和覆盖确认；删除底部“第二套搜索入口”说明。
- 邮件：OmniFlow 内置 Gmail / Outlook 收件箱、未读缓存及新建纯文本邮件；发送通过用户主动申请的 Gmail `gmail.send` / Graph `Mail.Send` 权限完成，逐封确认，不依赖外部邮件客户端，不后台自动发送/重试。当前为**未通过编译、OAuth 实号及真机验收的代码候选**；附件、回复/转发仍待后续。参见 `docs/MAIL_SEND_MVP_20261026.md`。RSS 继续沿用独立阅读功能。

这些改动在独立分支，尚未证明通过 Flutter/Android 构建与真机验收；不应描述为已合并主线。参见 [通信功能历史与后续](docs/COMMUNICATIONS_MAIL_RSS_20261025.md)。

## 可选系统桌面（H0 候选）

独立开发分支包含原生 Android HOME 入口、应用列表、基础多页面与第三方 Widget 宿主。用户不主动选择 HOME 角色时，不更改原来的系统桌面。当前未编译或真机验收；详见 [Home H0 说明](docs/HOME_H0_20261025.md)。

## 文档入口

- [最新状态、未完成事项与清理记录](docs/CURRENT_STATUS_20261022.md)
- [近期开发顺序与验收标准](docs/ROADMAP.md)
- [统一产品/技术设计](docs/OMNIFLOW_MASTER_DESIGN_20261022.md)
- [媒体交付及 25 项验收矩阵](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)
- [旧 README 归档](docs/history/README_PRE_CONSOLIDATION_20261022.md)；旧路线图也在 `docs/history/`。归档仅用于溯源，**不代表当前版本**。

## 安全与数据约束

仅处理用户有权使用的内容，不绕过 DRM 或网站授权；不在普通日志/通知中暴露 Cookie、Authorization 或带签名的媒体 URL。下载服务与 Router 分离；下载内容保存在应用私有目录，**不要通过卸载/清除数据排查故障**，否则下载索引与缓存可能丢失。SearchEvo 备份 ZIP 导入入口已移除，保留 OmniFlow 自身规则 JSON 导入/导出；以后是否重新设计迁移工具另行评估。
