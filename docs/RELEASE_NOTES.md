# OmniFlow v0.3.0+9 · Android 集成测试说明

更新时间：2026-10-22。**此文件说明当前 `main` 的功能，不宣称已发布稳定版。**

## 已进入主线

- 唯一 Kotlin Router 搜索入口，按需 Flutter 设置和原生 Browser。
- 用户配置的搜索 URL / 指定 App；失败显示错误，不自动切换目标。
- Browser 标签、历史、保守的广告拦截与部分 ABP 订阅、文字阅读、媒体候选与受控格式探测。
- Media3 播放器、128 MiB 可淘汰临时缓存、明确确认的持久下载、暂停恢复和进度管理。
- Media3 标记完成的下载可使用禁止网络回退的严格离线缓存播放（**仍需完整真机验证**）。

## 暂未进入 main

B4.2a 存储配额/HLS 请求头与统计（[#26](https://github.com/sunsimilarsun/OmniFlow/pull/26)）、B4.2b 重叠网络请求测量（[#27](https://github.com/sunsimilarsun/OmniFlow/pull/27)）及重新打开已保存媒体防重复下载（[#28](https://github.com/sunsimilarsun/OmniFlow/pull/28)）。当前版本仍可能重复创建任务或从网络读取相同视频。

## 已知限制

- 媒体候选不保证每个网站可播放；登录态、签名过期、复杂 HLS/DASH、DRM 有适配限制。
- 持久缓存不是可直接导出的 MP4 文件。后台下载还受 Android 通知、服务时限和存储空间限制。
- SearchEvo ZIP 迁移入口已移除，OmniFlow JSON 规则仍可导入/导出。
- 真实设备首帧 median/P90、断网 MP4/HLS 全长播放、多系统升级兼容尚需证据。
- `main` 对应 [CI #185](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39721235963) 成功；B4.2 PR 后续 CI 的 runner 在零 steps 时失败，不属于已定位的编译错误。

[README](../README.md) · [主线审查](STATUS_AUDIT_20261022.md) · [路线图](ROADMAP.md) · [媒体验收矩阵](OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)
