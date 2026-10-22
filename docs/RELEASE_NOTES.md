# OmniFlow 版本与测试说明

> **当前仓库开发版本**：`0.3.0+9`。这只是构建版本字段，不意味着 B4.2 已正式发布。GitHub Actions 输出 Debug/Profile 测试安装包，并不代表应用商店签名或全设备稳定发布。

## 2026-10-22 · 主线功能快照（未单独标正式 Release）

已合入 `main`：Kotlin 原生 Router 与指定 App 路由、原生 WebView 浏览器、多标签/广告订阅/基础正文净化、媒体嗅探/深度识别、Media3 独立播放、128 MiB 临时播放缓存、用户主动持久下载、独立进度控制、已完成任务严格离线播放。

已知限制：登录态、DRM、部分 HLS/DASH 轨道和不同域名的分片不能保证下载；后台运行受 Android 系统限制；**重复进入“保存并播放”可能重新下载同一资源**，修复在 [PR #28](https://github.com/sunsimilarsun/OmniFlow/pull/28) 尚未完成合并。B4.2a/b 的容量管理和疑似重复联网统计仍是 [PR #26](https://github.com/sunsimilarsun/OmniFlow/pull/26) / [PR #27](https://github.com/sunsimilarsun/OmniFlow/pull/27) 测试功能。

**验证分层**：旧主线媒体用户已有真机成功反馈；B4.2a 的 CI #193 / B4.2b 的 CI #203 Debug/Profile 通过，但不替代容量告警、HLS 跨站或重复下载修复的真机验收。PR #28 近期运行在 Job 尚无 steps 时失败，原因待核实，不把它称为已通过 CI。

### 测试包说明

- 从对应 [Actions workflow run](https://github.com/sunsimilarsun/OmniFlow/actions) 的 Artifacts 下载；直链带临时签名，可能过期。
- B4 Profile 使用独立的测试包名，**与正式 APK 不能直接共享**应用私有下载缓存与持久索引。
- 不建议卸载、清除 App 数据来验证升级或尝试修复重复下载问题。先备份规则 JSON，并使用原包名/兼容签名验证升级。
- 对已完成资源优先在「净化 → 媒体下载管理」点击播放，完成态应以离线缓存为准。

## v0.1 Router 原型（历史记录）

此前最小原型仅提供关键词 URL 模板、前缀别名、用户选择指定 App 和无法启动时的显式错误，无自动跨 App 回退。以下能力当时尚未实现，**但现已逐阶段进入主线**：独立原生浏览器、媒体嗅探、播放与持久下载。请勿将 v0.1 的范围作为目前功能清单。

最新进度见 [README](../README.md) 与 [ROADMAP](ROADMAP.md)。
