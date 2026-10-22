# OmniFlow

**Android 本地优先的交互助手**：使用轻量 Kotlin 搜索路由入口，按需启动原生浏览器、网页净化与媒体识别、Media3 播放及持久下载；后续以明确授权的 Action 接口支持跨 App 辅助操作。

> **状态（2026-10-22）：集成测试版，不是正式发布版。** 当前 `main` 包含 B4.1 下载控制及 M0.1 严格离线播放（合并至 PR #25，提交 `00bed2c`）。`main` 对应 [Actions #185](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39721235963) 成功；**B4.2a / B4.2b / 重开已保存视频修复仍在 PR #26 / #27 / #28**，不可当作已发布。最终 MP4/HLS 真机离线验收未全部完成。
>
> 详细状态与清理记录：[2026-10-22 主线审查](docs/STATUS_AUDIT_20261022.md) · [后续路线图](docs/ROADMAP.md)。

## 当前已进入 main 的功能

| 模块 | 已集成能力 | 仍需确认 |
| --- | --- | --- |
| Router（Kotlin） | 唯一桌面搜索入口；来源快捷键/别名；URL、指定 App 严格路由；有限本机应用、联系人、日历搜索 | 多 ROM 首帧与 IME 贴边表现、不同入口实际可用性 |
| 设置（Flutter，按需） | 来源管理、配置 JSON 导入导出、显式授权入口 | 旧版本升级兼容 |
| Browser（Kotlin WebView） | 导航、标签、历史、HTML5 全屏、站点过滤、部分 ABP 规则、HTTPS/TXT 订阅、正文/对话文字提取 | 网站兼容、过滤误伤、内存占用 |
| Media B3/B4.0a | 网页/请求媒体候选、手动深度验证、Media3 独立播放、128 MiB 可淘汰临时缓存 | 网站适配和候选准确率 |
| Media B4.0b/B4.1/M0.1 | 用户确认后持久下载、独立下载状态/暂停恢复/进度、下载中播放、完成任务严格离线缓存读取 | 真机 MP4/HLS 全长断网、切应用和 Android 15+ 后台限制 |

“功能已合并”不等于“真机验收通过”。既有用户真机成功播放案例不能替代不同网站和格式的回归测试。

## 当前重点：相同视频重复下载

用户发现：重新打开已下载资源时，可能再次从网络读取或再次入队。这不是已经在 `main` 完成修复的问题。

- [PR #26](https://github.com/sunsimilarsun/OmniFlow/pull/26)：B4.2a 存储限额、HLS 安全请求头与流量计数。
- [PR #27](https://github.com/sunsimilarsun/OmniFlow/pull/27)：B4.2b 播放/下载重叠请求的匿名测量（基于 #26）。
- [PR #28](https://github.com/sunsimilarsun/OmniFlow/pull/28)：基于 #27 的相同原始 URL 已保存任务复用、防止快速重复入队；对变化的签名 URL 只提供人工确认候选，不会擅自合并地址。

**合并顺序：#26 → #27 → #28。** 最近 #28 的 [Actions #227](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39784168218) 中 Android job 在没有执行任何 steps 的情况下失败、Profile 被跳过；不能认定为代码编译失败，也不能认定为通过。需恢复完整 CI，并在真机验证“重复点击不重复下载／已完成视频飞行模式复播／新签名 URL 人工确认复用”。

## 架构底线

1. **单一 APK、唯一 Kotlin Router UI**。点击桌面图标不得为了搜索首帧创建 Flutter Engine、WebView、Media3、订阅解析器或下载索引。Flutter 仅用于设置。
2. **用户指定目标失败只报错，不自动转给别的 App。** 支持来源 URL 模板和明确选择的目标应用。
3. 下载和播放生命周期分离：播放暂停不是下载暂停，播放器退出不是删除下载任务；临时 128 MiB 缓存不等于离线下载。
4. 浏览器／媒体不自动读取或转发 Cookie、Authorization，不绕过 DRM；签名 URL 不作为可以忽略的“普通参数”。
5. 当前**没有 SearchEvo ZIP 备份导入入口**。OmniFlow 规则 JSON 导入/导出仍在；未来迁移功能详见路线图。

## 开发与测试

需要 Flutter / Android SDK（参照 Flutter `3.35.7`、JDK 17 的现有 CI）：

```bash
# Linux / macOS
bash scripts/bootstrap.sh
python3 tools/static_check.py
flutter analyze --no-fatal-infos
flutter test
cd android && ./gradlew :app:testDebugUnitTest --no-daemon
cd ..
flutter build apk --debug
```

Windows 用 `powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1` 初始化。Android Host 在本地生成于 `android/`；真正需要维护的 Kotlin 源文件在 `native/android/`。发布前还需运行 GitHub Actions、安装 Debug/Profile APK，并按 [验收矩阵](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md) 留存设备、Android 版本、commit SHA 和去敏测试结果。

**注意：** `pubspec.yaml` 当前版本是 `0.3.0+9`，是工程版本字段，不表示 B4.2 或稳定版已发布。更新代码或文档不会自动产生新的经过实测的 APK。

## 项目文档

- [产品与架构总设计](docs/OMNIFLOW_MASTER_DESIGN_20261022.md)
- [阶段计划及优先级](docs/ROADMAP.md)
- [媒体交付规格和真机验收](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)
- [主线审查、未完成事项和清理记录](docs/STATUS_AUDIT_20261022.md)
- [完整变更历史](CHANGELOG.md) · [测试版说明](docs/RELEASE_NOTES.md)
