# OmniFlow 仓库审计与清理记录 · 2026-10-22

## 当前执行结果

- [x] 从 Git 跟踪中移除 **9 个** `tools/__pycache__/*.pyc` 编译产物，仓库不再跟踪该目录。
- [x] `.gitignore` 追加 Python 缓存、临时日志和 APK/AAB 的忽略规则。**不清除手机 App 私有下载文件，不删除源码/测试**。
- [x] README 重写为 B4.1/M0.1 已合并、B4.2a/b 和重复下载缺陷仍待收口的**当前事实**；原 README 完整归档在 `docs/archive/README_PRE_B42_20261022.md`。
- [x] ROADMAP 按 M0 / B4.2a / B4.2b / #28 / B4.2c / B5 / C1/C2 明确依赖、优先级和验收门槛；原路线图归档。
- [x] 总体设计与媒体交付规格在顶部加入“当时状态可能过期”提示；Release Notes 不再只描述 v0.1 原型。
- [x] 修正 `pubspec.yaml` 的过时 prototype 描述，**不更改 `0.3.0+9`**。
- [x] GitHub Actions 增加 **PR 过时构建取消**（`cancel-in-progress` 仅针对 pull_request），不会因为新 push 中断 main 的预览发布；更改工作流显示名称。
- [x] 历史 PR #19 已核对为 B4.0b 早期方案，已由合并 #22/#23/#25 取代，**关闭但保留 Git 历史供溯源**。

## 独立于此 PR 的代码工作

| 功能 | PR | 真实状态 | 本次处理策略 |
|---|---|---|---|
| B4.2a 空间保护 / HLS 子资源最小请求上下文 | [#26](https://github.com/sunsimilarsun/OmniFlow/pull/26) | Debug/Profile 成功；设备验收待补 | 保持独立 Draft |
| B4.2b 播放下载双线流量匿名区间观测 | [#27](https://github.com/sunsimilarsun/OmniFlow/pull/27) | Debug/Profile 成功；重叠区间真实测量待补 | 保持独立 Draft |
| 重新点「保存并播放」重复下载 | [#28](https://github.com/sunsimilarsun/OmniFlow/pull/28) | 代码已添加完整 URL 状态复用、短窗口重复入队保护、签名 URL 变化时人工选择旧版本，**但是尚无成功 CI** | 继续独立修复并补 CI/真机复验，不自动合并 |

### #28 CI 阻塞辨析

2026-10-22 最近的 GitHub Actions #227 显示 Android Job failure、Profile skipped，但提供给连接器的 Job **步骤列表为空**，直接下载构建日志时遇到远端 BlobNotFound。这种证据**不足以断言 Kotlin 编译失败、下载修复逻辑失败或“代码已经验收通过”**。应该先核查工作流 Job 实际失败步骤、GitHub Actions 运行额度/并发/Runner 排队状态等平台诊断，再发起一次可取得完整日志的检查。

不能将 PR #28 的失败归咎于本次 README 清理，也不得因为“该 PR 修复了已知缺陷”就跳过 CI 合并主线。

## 风险与安全清理边界

- **保留** `native/android/*` 媒体源码、`tools/test_*.py`、既有规范与所有源文档历史。兼容 API、URL 缓存 ID、任务索引和包名均不更改。
- **不动** 手机用户已经保存的资源、App 数据、Media3 下载 Index/持久缓存目录、规则 JSON、Adblock 订阅。
- 不对历史源码文件进行盲删；早期规格如 B1/B2/B3 仍可能服务于开发回归，保留但在首页指向统一入口。
- 不对未经证明为同一视频的两个不同签名 URL 自动合并缓存或下载任务。

## 接续工单（剩余未完成，按优先级）

1. **立即**：解决 #28 的 CI 无步骤/无日志问题或取得一次可诊断的完整 Android Debug/Profile 日志；保持 Draft。
2. **立即**：同一视频完整 URL 重开“保存并播放”不新增任务；从已完成下载直接缓存离线播放；不同签名 URL 用户自主打开已保存版本；重复点击只创建一次任务。
3. **下一轮**：#26/#27 实机低空间、HLS 同目录/跨 CDN、安全头、疑似重复请求基线测试；按 PR 依赖顺序合并。
4. **B4.2c**：按真实重叠 Range 调整下载/播放协调与有界等待；必须同时验证不会增加卡顿。
5. **B5 → C**：声明式网站规则/内容提取，再开发可审计 Action Hub 与权限边界明确的 AI 辅助操作。
6. **专项**：真实设备冷启动到 Router 首帧测量，不引入 Media3/WebView/Flutter 预热拖慢入口。

> CI success 是编译/静态测试证据；Android 系统前台服务、实际站点下载与飞行模式完整播放仍须手机实测。
