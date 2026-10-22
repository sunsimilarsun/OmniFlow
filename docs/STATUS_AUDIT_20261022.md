# OmniFlow 主线审查与清理记录（2026-10-22）

## 1. 审查范围与证据

仓库 `sunsimilarsun/OmniFlow`，默认分支 `main`，审查时 HEAD 为 `00bed2cdc86d11cb51b2c0f5c9f8c18361c4beb3`（合并 [PR #25](https://github.com/sunsimilarsun/OmniFlow/pull/25)）。读取主线目录结构、README、ROADMAP、CI、Flutter 引用、已开启 PR 和最近 Actions；**未在本轮设备上安装或播放视频**。

| 证据 | 结论 |
| --- | --- |
| [main Actions #185](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39721235963) | `main` HEAD 对应构建成功；不等于真机全功能验收 |
| [PR #26](https://github.com/sunsimilarsun/OmniFlow/pull/26) | B4.2a 容量、HLS 同源头传递、匿名网络计数；未合并 |
| [PR #27](https://github.com/sunsimilarsun/OmniFlow/pull/27) | 基于 #26 的匿名重叠 Range 测量；未合并、未宣称消除流量重复 |
| [PR #28](https://github.com/sunsimilarsun/OmniFlow/pull/28) | 基于 #27 的精确 URL 任务复用、签名变化人工候选、30s 快速重复点击去重；未合并 |
| [PR #28 Actions #227](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39784168218) | Android job 在 `steps=[]` 时失败、Profile skipped；无法得出编译失败/测试通过结论 |
| [旧 PR #19](https://github.com/sunsimilarsun/OmniFlow/pull/19) | 旧版持久下载实现，与已合并 #22 重叠且已大幅落后 main；不应再作为合并入口 |

## 2. 功能成熟度判定

- **代码已集成 main：** Kotlin 单 Router UI、Flutter 设置、WebView 浏览器、Adblock 订阅、媒体嗅探和播放、B4.0b/B4.1 下载管理与 M0.1 离线缓存只读播放。
- **开发候选：** B4.2a/B4.2b/重复打开旧视频去重，均位于 #26 → #27 → #28 的顺序分支。
- **真机证据不足：** 全长 MP4/HLS 在飞行模式离线、相同 URL 不重新下载、Android 15+ FGS 限时、低存储、持久索引迁移、不同 ROM 冷启动 UI。
- **规划尚未实现：** 网站规则 DSL、图文音视频与对话的全面结构化处理、Action Hub、AI 辅助跨 App 操作。

## 3. 本次低风险清理

1. 将 README / ROADMAP / RELEASE_NOTES 与当前 `main`、PR 和 CI 对齐，压缩 README 历史快照，历史保留在 `CHANGELOG.md` / `docs/`。
2. 修复旧版 `tools/static_check.py` 仍要求不存在的 `searchevo_import_page.dart` 的错误，并将它纳入 CI 结构核验。
3. 删除已从设置 UI 下线、没有生产调用者的 SearchEvo ZIP 解析器及专用测试，并去除只为此功能引入的 Dart `archive` 直接依赖。保留 OmniFlow JSON 导入导出与源规则数据。
4. 删除仅属于废弃 Flutter Router 界面且无生产调用者的四个组件及其专用测试：`GlassSurface`、`KeyboardDock`、`LocalResultsPanel`、`SearchSourceTile`。保留设置页实际使用的 `rule_icon.dart`。
5. 删除误提交的 `tools/__pycache__/*.pyc`，忽略 Python 缓存、Flutter 生成的 Android Host 等本地构建内容。
6. 修复 `CHANGELOG.md` 中 B2.1 段落的重复标题/断裂条目。

本批**未删除** `native/android/`、Media3 缓存逻辑、下载数据库、用户规则、`source/` 历史源码片段、原始实验文档或需要测试证据才能判定是否可移除的内容。清理源文件不删除手机已安装应用或其数据。

## 4. 本轮质量边界和验证要求

- 清理基于 Dart import 依赖核对；**没有 Flutter SDK / Android 真机运行结果，不得声称 Flutter/Kotlin 完整测试已通过**。
- PR 合并前需要 `python3 tools/static_check.py`、`flutter analyze`、`flutter test`、`./gradlew :app:testDebugUnitTest`、Debug/Profile APK 构建。
- 设备最小矩阵：公开 MP4 保存→暂停→恢复→完成→飞行模式全长播放；同 URL 从 Browser 再开及重复点击仅 1 个任务；签名 URL 变化只显示人工候选；HLS 公开 VOD 主/子清单；退出播放器后下载状态可观察；指定 App 失败只报错。
- 记录设备/Android 版本/WebView/应用 commit+包哈希/实际结果和去敏错误。无真实验收证据不得创建“正式稳定版”标识。

## 5. 遗留问题及下一步

1. **P0：** 排查 GitHub Actions 无 steps 的 runner 启动失败，恢复 #26/#27/#28 完整 CI。
2. **P0：** 按 #26→#27→#28 的依赖顺序评审、合并、回归；优先解决同视频重复下载问题。
3. **P0：** 真机完成 MP4/HLS 下载与离线测试，保留日志并核对不重复入队。
4. **P1：** 浏览器可靠性、站点过滤误拦截、媒体候选质量、低存储和升级兼容。
5. **P2：** 站点规则、结构化清洗及用户明确授权的 Action/AI。

注意：旧 PR #19 与 #22 的实现并非逐字相同，本报告仅判定它作为“待合并开发入口”已被后续集成替代，不通过强制合并旧分支找回历史代码；有价值的旧想法可单独提取。
