# OmniFlow 后续功能规划（2026-10-22）

> 本文件是**后续开发与验收入口**，并非已实现清单。当前基线与未完成 PR：[CURRENT_STATUS_20261022.md](CURRENT_STATUS_20261022.md)；旧路线图移至 [history/ROADMAP_PRE_CONSOLIDATION_20261022.md](history/ROADMAP_PRE_CONSOLIDATION_20261022.md)。遵守 [总体设计](OMNIFLOW_MASTER_DESIGN_20261022.md) 的单 APK、原生 Router 及权限边界。

## 原则与优先顺序

1. **先修缺陷再扩功能**：用户已报告“已下载视频重开仍重新下载”，优先解决精确 URL 去重、旧签名识别、连续点击重复入队、主包升级数据复用。
2. **把功能和验收分开**：Draft/CI 绿/用户已测/正式发布不是同一个状态；Debug/Profile 测试包可能使用不同包名，不能共享旧媒体库。
3. **媒体播放器不牺牲流畅度**：不得一律 BLOCK_ON_CACHE 无限等待。是否降低重复网络流量以可复现数据为准。
4. **Router 不变慢**：WebView、Media3、下载、规则大索引、AI 必须懒加载；维持指定 App 路由失败明确报错，且不自动兜底。
5. **旧数据安全优先**：不清除永久下载 Cache / DownloadIndex / SharedPreferences、不更换稳定 ID 或包名；不得自动移除用户保存的视频。

## 信息中心后续候选（RSS R1 / Mail M1 / Home）
- 分支 `feat/info-center-rss-mail-readonly-20261025` 基于 PR #38，增加 RSS 文件夹、批量已读、关键词过滤和借用现有 Browser Reader 的正文提取；OPML 文件夹导入导出。
- 新 Gmail/Outlook 只读 OAuth 候选，限邮件元数据与未读数；Google 的 restricted scope 以及微软客户端注册、真实登录尚未验收，发送/回复/附件没有实现。
- Home 显示两条本地 RSS 标题缓存、邮箱未读数和状态快照，不联网、不初始化 Flutter。
- 详细开发/风险/验证见 [信息中心增量规格](INFO_CENTER_MAIL_RSS_HOME_20261025.md)。不得将 Draft 当成已发布。

## 邮件与 RSS 信息入口（分阶段实施）
- 新通信分支：`feat/home-mail-rss-20261025`，从 Home H0 分支衍生；保留 Home 独立于 Router 的生命周期。
- 邮件首期仅通过 Android 系统邮件 Intent 打开已安装客户端及撰写邮件；**不读取邮件账户、未读数或自动发送**。
- RSS 复用 #36 中的 Info Cards RSS/Atom 解析、HTTPS 安全限制、用户按需刷新/本地缓存，不引入第二套 RSS 库。通信分支后续已新增每源已读/未读、OPML 导入导出及独立测试，仍待 Flutter/设备验收。
- Home 提供邮件与 RSS 快捷入口；Flutter 设置提供入口；Router 保持原行为、首帧不初始化 Flutter/HTTP 客户端。
- 后续账户授权、聚合收件箱、邮件卡片、RSS 未读/OPML/后台刷新须分阶段审核，详见 [通信中心规格](COMMUNICATIONS_MAIL_RSS_20261025.md)。

## 可选 Android 系统桌面（Home H0 开发候选）
- `feat/omniflow-home-h0-20261025` 基于 main 单独开发，不依赖未合并的 PR #36。
- 原生 HomeActivity 采用 Android HOME 角色，只有用户主动选择才替换默认桌面；原 Router 的唯一 LAUNCHER 不变。
- H0 含异步应用抽屉、固定应用、独立页面、网格列数和受系统授权的 AppWidgetHost；不在 Home 首帧加载 Flutter/WebView/Media3。
- 限制与测试用例参见 [HOME H0](HOME_H0_20261025.md)。

## 最近两个开发周期

| 次序 | 版本/工单 | 实施/修复 | 当前进度 | 完成门槛 |
| --- | --- | --- | --- | --- |
| **P0** | **B4.2x 再次打开已存资源** | 同 URL 的 COMPLETED/下载中/暂停/失败任务复用；“独立播放”优先持久缓存；短时重复入队保护；签名 URL 改变时先建议旧版本**由用户确认** | [PR #28](https://github.com/sunsimilarsun/OmniFlow/pull/28)，Draft；CI 多次异常，**阻塞** | CI 获取可用步骤并 Debug/Profile 通过；同包名升级、真实 MP4/HLS 重开后不重复下载 |
| P0 | B4.2a 下载库保护 | 1/2/4/8/16 GiB 上限、定时剩余空间检测和保护性暂停；HLS 同源同目录安全头；匿名流量计数 | [PR #26](https://github.com/sunsimilarsun/OmniFlow/pull/26)，CI #193 全绿，Draft | 空间到阈值/恢复和 HLS 分片真机回归，旧数据不丢 |
| P0 | B4.2b 重复流量定位 | 匿名 Range 重叠字节数、清零对照，界面显示统计；不提前强制去重 | [PR #27](https://github.com/sunsimilarsun/OmniFlow/pull/27)，CI #203 全绿，Draft | 同一 MP4 不同缓存位置、Seek/HLS 统计的真机复核 |
| P0 | **集成收口与发布** | 按顺序审查 #26→#27→#28，解决 #28 CI 阻塞、冲突及回归 | 待办 | main 独立 Debug/Profile 绿，同包名升级验证，保留可回退 APK |
| P1 | B4.2c MP4 协同 | 通过实际重叠 Range 统计设计有界等待/播放器优先、超时网络兜底 | 尚未开始 | 同资源对照组重复网络字节降低且首帧时间/缓冲不恶化 |
| P1 | B4.2d HLS/DASH | master/media playlist、分片/清晰度/音轨映射、签名过期处理、恢复后可继续 | 尚未开始 | 公开可保存 HLS 点播/MP4 完整离线、断网播放、跨目录分片失败有解释 |

**下一步不新增第三套媒体缓存/播放器，也不回退到两 App 方案。** 先使现有 B4 支持“保存一次，重复播放复用”的可靠闭环。

## 后续里程碑

| 阶段 | 重要功能 | 前置验收 |
| --- | --- | --- |
| B4.3 播放器体验 | 横屏与手势、画中画、倍速记忆、字幕/音轨、播放断点与下载历史 | B4.2 正确复用缓存且无不可恢复丢数据缺陷 |
| B5 浏览器内容操作 | 网页清洗扩展至图片/音频/视频/对话，站点声明式规则、选集/线路、小程序；Adblock 复杂语法按兼容性逐项扩展 | WebView、媒体资源身份、站点作用域安全 |
| C1 Action Hub | 选中文本/分享/快捷方式→可审计本地动作、指定 App 调用及结果恢复 | 动作白名单、用户权限、错误不暗中兜底 |
| C2 AI 助手 | 可选 AI 把用户需求拆成显式 Action，逐步确认、可打断/回滚 | C1 权限与日志/数据保护通过 |
| 独立性能专项 | Router 冷启动、首帧、P90、不同输入法/ROM；保留既有轻量设计 | 取得同一真实设备的可重复测试数据 |

**低优先级/暂缓**：SearchEvo ZIP 备份导入（如恢复，应是独立确认式迁移工具）；加入多个播放器内核；未经授权的无障碍自动操作；无权限的远程脚本；默认自动订阅及大规模扫描。

## 质量验收与证据

- **必须通过**：Kotlin/JVM、Flutter analyze/test、Python guard、Android Debug/Profile 双构建；PR 审查分支基线及本次改动。
- **下载**：同一完整 URL，完成后从网页再次「独立播放」「保存并播放」均应命中已存内容且不会发出新的 AddDownload；任务总数和已存大小不变。
- **短时签名**：不同 Query/资源可能不同，界面提示旧缓存候选并要求手动确认，不能自动抹除 token 合并。
- **兼容**：测试 APK 包名和目标应用原安装包名须记录。同包名升级必须保留全部实际下载和规则；另包名 Profile 用于隔离性验证，不代替升级测试。
- **存储与 HLS**：已完成的媒体离线无网络；下载中断保留字节与索引，磁盘不足时保护性暂停，不能静默删除。
- **跨功能**：Router 首帧、搜索框右侧无独立搜索按钮、IME 快捷入口、Adblock/正文、媒体嗅探/独立播放，全部不回归。
- 发布说明明确设备、Android SDK、APK commit SHA、测试步骤与观察结果。**无实测不写“已解决所有站点重复下载”。**

## 已完成主线

截至 2026-10-22 `main` 已合并 #22/#23/#25：B4.0b 持久下载、B4.1 下载状态控制、M0.1 严格离线播放。历史 PR 及各阶段要求详见 GitHub 合并记录和 [产品总体设计](OMNIFLOW_MASTER_DESIGN_20261022.md)。
