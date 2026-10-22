# OmniFlow

**Android 原生优先的轻量交互助手**：以快速搜索与指定 App 路由为入口，按需使用 WebView 浏览器、网页净化、媒体嗅探、Media3 播放及离线保存。保持 **一个 APK、一套 Router UI**；Flutter 主要用于设置工作区，不进入 Router 首帧。

> **开发阶段** · 2026-10-22 仓库状态快照：`main` 已完成至 **B4.1 + M0.1**，包括基本持久下载、进度控制、退出播放器继续下载、已完成任务严格离线播放。B4.2a/b 和修复重复下载仍在独立 PR 中，**不是当前主线已交付功能**。仓库版本 `0.3.0+9` 不等于已完成 B4.2。最新动态以 [ROADMAP](docs/ROADMAP.md) / [Actions](https://github.com/sunsimilarsun/OmniFlow/actions) 为准。

## 已进入 `main`

| 模块 | 当前能力 | 主要边界 |
|---|---|---|
| **Router Entry** | Kotlin 原生透明搜索入口；输入法搜索、搜索别名/来源快捷动作、文本分享、指定目标 App | 指定 App 失败仅提示错误，**不自动替换浏览器或其它 App** |
| **Browser** | 按需原生 WebView、多标签、历史、HTML5 全屏、基础网页净化/正文提取 | 不等于完整浏览器扩展或万能网页脚本环境 |
| **Adblock** | HTTPS/TXT 订阅、部分 ABP 网络/元素规则、站点级启停 | 不承诺支持所有 EasyList/AdGuard 语法 |
| **Media** | HTML5/网络媒体嗅探、用户主动深度识别、MP4/HLS/DASH/音频独立 Media3 播放 | 签名 URL、登录态及 DRM 资源可能失败；不绕过付费/DRM |
| **普通播放缓存** | 128 MiB LRU 临时缓存 | **不会**自动保存为离线媒体 |
| **主动保存** | 显式「保存并播放」、独立 DownloadService、任务列表、暂停/恢复、进度与前台通知 | Android 电池/网络/前台服务限制仍适用 |
| **严格离线** | 仅已完成下载任务可选择“只从下载缓存读”，缺失数据不静默联网 | HLS 主子清单、复杂轨道仍需设备与站点实测 |

**已知待修复问题**：在某些测试版重新点击已存视频「保存并播放」会产生新任务/网络流量。原因涉及精确 URL 任务识别与签名查询参数变化。修复位于 [PR #28](https://github.com/sunsimilarsun/OmniFlow/pull/28)，**尚未完成成功 CI/正式合并**。暂时建议从「净化 → 媒体下载管理」点击已完成任务「播放」，避免重复提交保存任务；不要为此卸载或清除应用数据。

## 开发中：B4.2

- [PR #26 · B4.2a](https://github.com/sunsimilarsun/OmniFlow/pull/26)：持久媒体库空间阈值/可调容量、同源同目录 HLS 安全请求头、匿名流量字节计数；自动化 Debug/Profile 已通过，仍待实机验收。
- [PR #27 · B4.2b](https://github.com/sunsimilarsun/OmniFlow/pull/27)：匿名记录播放/下载联网字节区间、疑似重复请求统计、清零本次流量计数；自动化 Debug/Profile 已通过，仍待实机验收。
- [PR #28 · 下载复用修复](https://github.com/sunsimilarsun/OmniFlow/pull/28)：完整 URL 相同优先复用已有下载/缓存；查询参数变化只提示可能匹配，用户自行决定是否打开旧离线资源或开始新下载。目前为 **Draft / CI 未通过**，不得宣称已正式修复。

上述 PR 顺序依赖为 `main → #26 → #27 → #28`。合并时必须按顺序保留完整 CI、数据升级与真机回归证据。**播放缓存与下载缓存共享不代表所有未缓存数据只会请求一次**；当前仍可能有双线请求，B4.2c 才进行有界协调优化。

## 安装和本地构建

> 项目目前面向 **Android**；CI 构建的 Debug/Profile APK 仅供测试，不应当作正式签名的生产发布。请优先从 PR 对应的 [GitHub Actions](https://github.com/sunsimilarsun/OmniFlow/actions) 页面下载本次运行的 Artifacts；Azure 临时签名 ZIP 地址会过期。

要求：Flutter 3.35.7（与 CI 一致）、JDK 17、Android SDK。

```bash
# Linux/macOS：按需创建/同步 Android Host
bash scripts/bootstrap.sh
flutter pub get
flutter analyze --no-fatal-infos
flutter test
flutter build apk --debug
```

Windows PowerShell：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1
flutter pub get
flutter analyze --no-fatal-infos
flutter test
flutter build apk --debug
```

默认调试输出为 `build/app/outputs/flutter-apk/app-debug.apk`。B4 专用 Profile 测试包会使用独立包名，不自动继承正式 App 的下载索引/媒体缓存。**不要为了测试清理数据或卸载已安装的旧版本**；升级时应确认包名与签名一致。

## 基本使用路径

- **搜索/路由**：桌面 OmniFlow → 原生搜索框 → 输入关键词/别名 → 输入法搜索或底部快捷来源。指定 App 不支持时显示明确错误。
- **过滤/阅读**：打开内置浏览器 → 「净化」→ 广告订阅、逐站开关或提取正文/对话。
- **媒体发现**：浏览网页 → 「媒体」→ 选择资源 → 「独立播放」（临时缓存）或「保存并播放」（主动永久下载）。
- **下载任务**：「净化 → 媒体下载管理」。暂停视频**不**等于暂停下载；退出播放器通常不取消下载，系统可能因后台限制停止服务。
- **离线回看**：「媒体下载管理」选择已完成任务 → 「播放」，并在飞行模式下验证；普通播放时的缓冲并不等于已保存完成。

## 数据与权限原则

- 规则 JSON 导入/导出保留；**SearchEvo ZIP 备份导入入口已从现行 UI 移除**。
- 不默认上传搜索内容，不自动读取剪贴板、短信或第三方 App 私有数据。联系人/日历、通知、无障碍只在相应动作需要时授权。
- 媒体下载保存在 App 私有目录；清除 App 数据、卸载、修改包名或重签名可能导致下载不可访问。用户明确保存的数据不应被自动 LRU 清理。
- 网页媒体仅保存用户有权访问和保存的资源；不转发 Cookie/Authorization、不绕过 DRM，签名 Query 不显示在正常 UI 日志/通知。

## 设计、路线图与历史

- [当前路线图及验收门槛](docs/ROADMAP.md)
- [产品与架构总体设计](docs/OMNIFLOW_MASTER_DESIGN_20261022.md) · [媒体交付规格与测试矩阵](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)
- [B4.2a 存储保护/HLS（PR #26）](https://github.com/sunsimilarsun/OmniFlow/blob/feat/media-b42-storage-and-hls/docs/MEDIA_B42_STORAGE_HLS.md) · [B4.2b 重复区间观测（PR #27）](https://github.com/sunsimilarsun/OmniFlow/blob/feat/media-b42b-range-overlap/docs/MEDIA_B42B_RANGE_OVERLAP.md)
- [历史 README 快照](docs/archive/README_PRE_B42_20261022.md) · [历史路线图快照](docs/archive/ROADMAP_PRE_B42_20261022.md)

**开发原则：** 先修复已知可靠性问题，保持 Router 首帧轻量与现有用户数据，再逐步扩展媒体、站点规则和可审计的跨 App Action/AI。
