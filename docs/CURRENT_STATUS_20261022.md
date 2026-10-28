# OmniFlow 当前状态与维护收口（2026-10-22）

> **历史范围说明（2026-10-28）**：以下保留对应日期/版本的设计或状态，不作为当前功能、基线与排期。当前B10 `7018c90` 的全工程规划见[ROADMAP](ROADMAP.md)，现有架构及目标契约见[ARCHITECTURE](ARCHITECTURE.md)。若与旧文中的“当前/未来/未实现”或旧分支顺序冲突，以实际源码和当前路线为准。

> 资料来源：GitHub main、开放 PR、Actions run 列表与仓库源码。本文记录**当次快照**，后续以对应 SHA 和 CI 为准。用户的基本媒体下载/播放“测试可用”反馈，不能自动覆盖新出现的“同一视频再次下载”缺陷。

## 1. 主线基线

- 当前核查 `main`: `00bed2cdc86d11cb51b2c0f5c9f8c18361c4beb3`。
- Router（唯一 Kotlin 原生搜索 UI、指定 App 严格路由）/Flutter 按需设置、Kotlin Browser/WebView、Adblock/正文阅读、B3 嗅探、受控深度验证和 Media3 播放均在 main。
- B4.0b 下载与离线库（合并 [PR #22](https://github.com/sunsimilarsun/OmniFlow/pull/22)）、B4.1 进度通知与控制（[PR #23](https://github.com/sunsimilarsun/OmniFlow/pull/23)）、M0.1 已完成任务严格离线读取（[PR #25](https://github.com/sunsimilarsun/OmniFlow/pull/25)）已合并。
- Android Debug/Profile 成功代表可编译的测试候选；真实设备仍需针对设备/资源来源逐项验收。应用版本字段仍是 `0.3.0+9`，不宣称正式稳定发布。

## 2. 仍未合并的工作

| PR | 依赖 | 当次结论 | 处置 |
| --- | --- | --- | --- |
| [#26](https://github.com/sunsimilarsun/OmniFlow/pull/26) B4.2a | main | CI #193 Debug/Profile 通过；容量限制是周期监测而非精确逐字节硬配额；HLS 同目录头需要实机验证 | 保留 Draft，验收后先合并 |
| [#27](https://github.com/sunsimilarsun/OmniFlow/pull/27) B4.2b | #26 | CI #203 Debug/Profile 通过；Range 重叠字节是有限窗口**估算**，尚未实现去重调度 | 保留 Draft，#26 后再合并 |
| [#28](https://github.com/sunsimilarsun/OmniFlow/pull/28) 已保存媒体重开 | #27 | 已有完整 URL 对应任务复用、暂停/失败分流、签名变化旧版本人工选择、短时重复入队防护和 Kotlin 测试；最新 #227 为 failure，数次快速失败未返回可用构建步骤/日志 | **最高优先阻塞**，不可把代码存在视为 CI/真机完成；先恢复 CI，再做复现验收 |
| [#19](https://github.com/sunsimilarsun/OmniFlow/pull/19) 早期持久下载方案 | main | 已被后续合并到 main 的 #22 覆盖 | **已关闭（未合并）**，保留历史讨论/commit |

## 3. 当前最高风险

1. **精确 URL 重复入队**：此前 Browser「保存并播放」未检查现有 Media3 任务，即使完成仍可能新增下载。#28 在首次调用 `sendAddDownload` 之前增加检查；需要同一个原安装包的下载库现场验证。
2. **签名 URL 刷新**：完整 URL 的 SHA-256 是任务/缓存身份，Query 不同往往产生新的任务与缓存键；同 host/path 不代表内容相同或授权相同。#28 选择人工提示，不自动改键或共享缓存。
3. **普通独立播放缓存隔离**：已有持久下载时不能无条件回到 128 MiB 临时缓存重复请求。#28 在显式播放入口查持久下载，完成任务强制缓存只读。
4. **CI 诊断受限**：#28 当前动作运行多次 failure 且 Job 未返回步骤细节，有些日志跳转临时 Blob 不可读。缺少有效 Kotlin/Gradle 错误证据，不能推断哪个测试失败，更不能合并。
5. **测试包不共享用户数据**：`b4probe` 独立包名的 Profile APK 与正式应用存储隔离；用它无法测试已经在其它包名中下载过的视频是否复用。不要通过清除应用数据回避重复下载。
6. **在线播放仍可能双线**：持久缓存共用不等于下载器和播放器只用一个 HTTP 请求。#27 仅统计重复区间，B4.2c 才计划安全协同。
7. **下载容量保护只是周期轮询**：不能宣传绝对硬限制；后台系统强制停止也可能中断，需处理恢复和可见错误状态。

## 4. 小任务完成/保留清单

| 项目 | 处理 | 说明 |
| --- | --- | --- |
| README/ROADMAP 现状与旧 PR 描述错位 | **已更新**（本维护 PR） | README 改为短的当前介绍；路线图按阻塞优先级重排 |
| 旧的长篇版本记录 | **已归档**（本维护 PR） | `docs/history/README_PRE_CONSOLIDATION_20261022.md`、`docs/history/ROADMAP_PRE_CONSOLIDATION_20261022.md`，不再与实时进度混排 |
| 已提交的 Python 字节码 | **清理**（本维护 PR） | 删除仅 `tools/__pycache__/*.pyc`，更新忽略规则，避免 CI 和源码树混杂 |
| 旧 PR #19 | **已关闭（由 #22 取代）** | 不删除代码分支/历史讨论 |
| 未合并 #26/#27/#28 | **保留** | 与 main 的功能差异尚存在，不能当作垃圾删除 |
| 旧史料与已合并特性分支 | **保留** | 不在未核清签名包/规则兼容性前批量删分支或文档 |
| PR #28 CI failure | **未完成** | 先获得日志/Runner 诊断，确保 Kotlin/Flutter/Debug/Profile 全绿。纯文档维护 PR #29 的 CI #228 也发生无步骤快速失败，增强对运行环境问题的怀疑，但根因未确认 |
| MP4/HLS 重复下载复现 | **未完成** | 需要同包名设备对相同完整 URL、签名变化两种场景分别验收 |
| Android 冷启动量化 | **后续** | 尚没有同设备可靠 median/P90 基线，不凭主观估时造指标 |

## 5. 下一次开发会话必须先做的事

1. 从 PR #28 的 GitHub Actions 启动日志判断是否属于 Runner/账号配额/工作流错误，必要时检查 Actions 设置/账单/并发；只有拿到实际构建步骤才能归因应用源码。
2. 验证 B4.2a→B4.2b→#28 的 stacked PR 基线，不让主线 README 清理 PR 与下载分支发生相互覆盖。
3. 验证主包升级：相同 URL 的「独立播放」「保存并播放」不新建任务；不同签名只建议旧下载并经用户确认；暂停/失败/快速重复点击不重复 AddDownload。
4. 在 main 或最终集成分支跑 Kotlin/JVM + Flutter + Debug/Profile，证据写回 PR，再合并；发布新测试 APK 时标清包名和 commit。
5. 之后推进 B4.2c Range 协同、B4.2d HLS 多轨，再进入 B4.3 和 B5。

## 6. CI 资源清理与当前限制

- 维护 PR #29 为工作流添加按 PR/ref 的 `concurrency` 分组与 `cancel-in-progress: true`，减少连续改动时并发/过期 Runner 对资源的占用。它**不能修复** GitHub Actions 权限、计费或 Runner 本身的问题。
- [CI #228](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39807707018) 对此维护 PR 数秒内失败、Android Job 无步骤；[CI #227](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39784168218) 在 #28 上有同类表现。对比 [CI #203](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39725812945) 正常跑完 Kotlin/Flutter/Debug/Profile，可明确**尚无 Android/Kotlin 编译错误证据**。具体根因需管理员检查 Actions 运行详情、可用 Runner、账单额度与仓库工作流权限。

## 6. 垃圾清理安全边界

本次只删除 Git 历史中明显由 Python 自动生成、可再生的 **9 个 `tools/__pycache__/*.pyc` 文件**，并在 `.gitignore` 排除之后的类似内容。**不清理 Android 应用运行时下载缓存、DownloadIndex、用户规则/偏好、原有 APK 发布工件、GitHub PR 分支及历史研究文档**。部署环境现存构建缓存与 Git 仓库跟踪文件不同，未授权全局磁盘删除。
