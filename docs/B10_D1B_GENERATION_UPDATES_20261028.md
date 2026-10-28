# B10 D1b · 普通 NOTE generation 2+ 成组更新候选（2026-10-28）

## 1. 基线和权威边界

目标分支：integration/batch-b-b10-20261028。已审阅并合入 PR #113，对应 merge SHA 62f0dd1265c19d3543b972706eea4e1480468060。
本轮独立开发分支：codex/b10-d1b-generation-updates-20261028；未修改 main 或 S00/S01 Draft PR 分支。

旧 B05 Room 继续是旧 NOTE 的唯一业务权威；S01 独立新建文件笔记仍按其原机制工作。本切片只扩展无关系的普通 NOTE 不可变候选副本；不冻结旧 writer，不切换 Notes、搜索、AI、Home 权威，不覆盖用户稳定 Markdown 文件。

保留 gen1 的旧 scope single-note-gen1-candidate-copy、原 manifest 候选格式、路径、ZIP 及读取行为。新增 gen2+ scope single-note-versioned-update-candidate；每份 receipt 带准确 generation，且继续将 authorityActivated、oldWriterFrozen、sourceFreshnessChecked、providerCasGuaranteed、d2RestoreProof、wholeWorkspaceRestored 显式置为 false。

## 2. 实际代码

| 范围 | 变化 |
| --- | --- |
| WorkspaceGroupHistory.kt | 从真实 SAF 已完整回读的 Manifest 验证唯一线性链：gen1起点、后继父 SHA、实体身份、无缺代或分叉，明确重复重试；256次上限拒绝且不删除旧文件 |
| WorkspaceGroupCandidate.kt | 增加 prepareUpdate；保留 UUID、row revision、双成员hash/元数据；拒绝没有实际源变化的新版本，保留 gen1 兼容 |
| DocumentsWorkspace.kt | groupHistory 枚举实际候选目录、逐项回读成员后才接受祖先；写前核对最新父链及 Room 当前源指纹，双成员→回读→manifest-last，再验证历史及源观察 |
| DocumentsWorkspaceBridge.kt | 增加 groupPrepareNoteUpdateFromNote 方法，复用现有单 worker 的 Flutter MethodChannel |
| workspace_group_page.dart | 已发布初始副本后手动读取最新 Room NOTE 并准备下一代，用户确认后追加；成功核验后才更新私有 locator，所有按钮依旧仅限高级试点 |
| 测试源码 | 原 WorkspaceGroupProtocolTest 和 WorkspaceGroupIoTest 增加连续 gen2/gen3、父版本错误、分叉、源变化、幂等、写中断和重试；Flutter Widget 测试加 gen2 入口及重启 locator |

实际候选路径仍在 .omniflow/Groups/b05 下，单一物理写者 DocumentsWorkspace 仍负责 SAF tree 授权、create-only、逐成员回读、最后 manifest 及本进程锁。失败文件原样保留，不会因为重试截断或删除旧 attempt。

## 3. 安全限制与未完成工作

1. Room 写前、写后的两次成功观察不是全程冻结或 Provider CAS。两次观察期间或之后仍可能有新的变更；本轮 receipt 即使 sourceObservationStable=true 也不具 D2 authority 权限。
2. 仅普通无关系 NOTE 的正文与 legacy metadata；不包含实际附件、来源关系闭包、被删除的历史信息、全工作区恢复。
3. 不自动导入外部编辑器的普通 Markdown；原始字节保留、未知字段与身份保护、三方冲突审阅属于 D1c。任何没有验证支持的 Provider 均不得静默覆盖 stable .md。
4. 本候选链限制每实体256份完整候选，达到上限即拒绝。S00 generic epoch 的 512×256 历史不代表本链或 S01 primary 的安全归档已经完成；归档与并轨仍待开发。
5. ZIP 只含用户选定的单代双成员。即使 gen2 隔离恢复成功，也不包含父链历史/业务索引，不能证明另一个空工作区中的旧笔记权威恢复，不得用于 D2。
6. 真实 Android DocumentsProvider 不具通用原子 rename / CAS；当前进程锁并不覆盖其他应用或跨进程写入。若来源在中断后变化，同一候选最多作为 stale copy 保留，不能声称当前最新。
7. Room4/Todo2 不允许旧schema APK直接降级开库；保留兼容修复构建与覆盖升级验收门禁。

## 4. 实际测试证据

- 代码提交：26f1c10（纯历史规则与候选）、156d186（DocumentsWorkspace/桥接）、0da3455（Flutter入口）、63d528c（实际 Room/Provider fixture 测试源码）。
- GitHub远端8个源码/测试文件逐项读回，12/12静态接线与安全标记核对通过。这只是源码核对，不是运行时测试。
- 本地 Kotlin 运行：WorkspaceGroupHistory 通过隔离协议桩编译，10/10条连续版本、分叉、缺代、重复与上限检查通过；并非真实 Android/Room/Kotlin 全量编译。
- NOT_RUN：完整 JUnit/Robolectric/Room、Flutter test/analyze、Python全套、守卫全套、Android APK 构建与签名、Actions、真机/真实 Provider、外部编辑冲突、杀进程、覆盖升级。此容器缺少 Flutter 与 Android SDK，Actions 账户支出限制未解决。
- PR #113 之前的 Flutter 714/714、JUnit 462/462、Python 354通过+8平台跳过、守卫15/15属于旧 SHA，不能当作本轮代码测试通过。

## 5. 下一轮第一步和合并门禁

在具有 Flutter3.35.7 / Dart3.9.2 / JDK17 / Android SDK 的环境检出本 Draft PR 的准确 head SHA，运行 Windows/Bash Host 同步、Flutter analyze 与全量test、Kotlin/JUnit/Robolectric含新增三组IO故障测试、Python/守卫、APK同签名核验。逐项登记原始命令/日志/结果/工具链、任何失败及修复后的重新验证。

通过适用自动回归和 B10 集成审阅后才合入；设备与 Provider 门禁继续另列，在此之前不启动真实 D2 单NOTE权威切换。接续优先 D1c 外部Markdown冲突审阅，以及本候选链256+非破坏性归档、与 S01 primary/v1 语义收敛。

## 6. 后续修复：写入回执/locator 崩溃窗口（2026-10-28）

发现并修正 PR #114 初稿中的可恢复性缺口：如果 gen2+ 成组文件在 SAF 已经写入完成，而应用在“读取成功→保存新 locator”之间退出，旧私有 locator 会继续指向父版本，新副本只能手工定位。

- `workspace_group_page.dart` 现在先持久写入 `pendingCommit`（仅完整 SHA，不含正文），保留 `commit` 父版本且不将 pending 当业务权威；**只有**显式调用原 `groupWriteNoteCandidate` 写入后再以实际 `groupReadNoteCandidate` 验证全套文件，才提升 active locator。
- 重启读取 pending 时**只有读操作，没有自动写/重试**；成员/manifest 完整时才清 pending 并提升索引。不完整、损坏或权限失败时保留 parent 和 pending，用户可见“待恢复”，不丢弃失败证据。
- 把 prefs 落盘失败和 SAF 候选读回失败分开报告：前者不允许被吞没并伪装成“候选不完整”。
- 在已有 Flutter widget 测试文件增加回执未知后恢复完整候选、候选缺失时旧版本不晋升/不写入、伪造 pending hash 拒绝三组测试**源码**。
- 与原来的 64 个私有 locator 上限保持一致；此索引只是发现提示，不能证明事务提交或无损迁移，不能替代根目录中的实际文件检查。

**新测试情况：**对 GitHub 实际 `WorkspaceGroupHistory.kt` blob `04548977660299d972a3650b5e7f3f1bd5e2ae66` 做本地 Git hash 对照一致，并在隔离、协议同形桩中用 `kotlinc-jvm 1.9.0` 编译执行了 10 项测试，10/10 PASS。此执行只验证该历史规则文件的 Kotlin 源码与同形桩行为，**不验证生产 Protocol、Android/Room、MethodChannel、Dart Widget 或真机**。其余全量门禁仍 NOT_RUN；不把 PR #113 的旧版全量通过计为当前 PR #114 通过。

**下一步门槛仍未改变：**先在具有 Flutter/Android SDK 的受控环境重新运行同 SHA 全量回归，特别是新增 Widget 三组恢复用例与 gen2/gen3 Room/Provider 注入测试；之后才评审合入 B10。D1c 外部 Markdown 字节保全及显式冲突导入仍为独立后续切片，不能用 pending locator 冒充外部编辑恢复。

### 首代恢复与未决候选保护（续）

- 补齐**首次 gen1** 成组副本没有已确认父SHA的情况：允许 locator `commit=null, pendingCommit=<64hex>`，只有真实回读完整后才写入已确认 `commit`；不完整则保留未决SHA，且不会伪造父版本。提交 `5578522`，对应两个新 Widget 测试源码。
- 当已有待恢复候选 A 时，如果重新准备出的候选 B 不同，拒绝将 pending 指针替换为 B，避免私有发现线索被覆盖。提交 `48d548d`，新增对应拒绝测试源码 `af6029d`。
- 正确区分prefs保存失败与文件不完整的错误，提交 `27283d5`；与初次 `bae48e6` 一起修复“成功的 manifest 已发布但 active locator 未提交”崩溃窗口。
- 以上新增的 Flutter 用例都是**测试源码，未运行**；本次没有 Flutter SDK，不声明构建成功。任何未完成的真实候选文件都不删除；私有 locator 只辅助发现。外部来源归一化/三方合并仍属 D1c，不在本轮模拟。
- 最新新 SHA `af6029d021f6d7b19381b8933688873628e7af9d` 的 Actions [#40661784619](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40661784619) 已查询：Android Job 0 steps/failure、Profile skipped，未执行编译。不可将其标注为测试失败的源码缺陷，也不得当作 CI 通过。
