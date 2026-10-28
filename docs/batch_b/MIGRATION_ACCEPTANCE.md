# Batch B · 迁移完成度、恢复顺序与最终集中验收矩阵

状态更新（2026-10-28，B10 `7018c90`）：已有Flutter666、JUnit387、Python354通过/8平台权限跳过及15守卫的自动基线，见[B2验证记录](../B10_B2_INTEGRATION_AND_TESTING_20261028.md)。本文件是后续迁移的验收要求，不代表新迁移已经运行。切片执行定向自动测试，集成执行全套；真机按用户安排稍后集中进行。当前工作包与顺序见[ROADMAP](../ROADMAP.md)。

## I. 每模块的门禁（不得混称完成）

| 等级 | 明确证据 | 是否可宣称模块迁移完成 |
| --- | --- | --- |
| G0 · 源码清单 | main / 相关 Draft PR / 实际持久路径、旧 ID/版本/关系、密钥边界和 owner 已核对 | 否 |
| G1 · 独立 codec | schema version、encode/decode、invalid/unknown schema 拒绝，正反测试**源码**，不改旧业务 writer | 否 |
| G2 · SAF staging | 授权树真实写入、hash readback、source snapshot/version 对账、文件异常/取消恢复，报告完整与部分计数 | 否 |
| G3 · Authority activation | 文件重启可独立读取、声明范围内旧业务源记录已闭包迁移（单实体、子集或全域必须明确）、旧写入冻结、实际业务读写使用文件、衍生索引重建与可回退 | **需之后集中验证**，未验收仍为候选 |
| G4 · 真实 UI 接线 | 同一 Notes/Content/Todo/Router/Home 入口、状态刷新、精确引用、删除/撤权清理和无模拟成功 | 仍需测试 |
| G5 · 集中执行验收 | 候选声明范围及必要受影响模块的 API、Flutter、Gradle/Room、同签名安装、SAF Provider 和真实设备用例有真实日志，回归无重大失败 | 可在客观证据满足后标记通过 |

G0–G5是证据维度，不是“先激活后接UI”的执行顺序；激活前必须已具备统一仓库入口、精确打开、失效和恢复判定所需接线，且恢复证明绑定实际激活版本。源码实现的G3候选与真实数据已验收激活必须分别记录。

必须在本模块交接文档记录每一门禁 `PASS (executed) / SOURCE_ONLY / BLOCKED / NOT_RUN`，不得对 G3 仅凭源码静态阅读给 PASS。

## II. 全量迁移审计字段

全局 manifest 记录 `formatVersion, workspaceId, capturedAt, modules[], partialReasons[]`；每个模块至少包括：

- `sourceRecordCount`、`eligibleCount`、`stagedCount`、`verifiedCount`、`activatedCount`、`skippedCount`、`conflictedCount`、`tombstoneCount`、`relationCount`、`sourceSnapshotRevision / watermark`（要能证明稳定视图，不能凭时间猜）；完整数字只能从实际业务源一致性扫描产生。
- 每个实体使用原身份、原修订、内容 hash、开放格式版本、目标逻辑路径与最终 hash、关系/附件闭包、当前 authority 状态、失败原因。不要把仅有源 URL 的链接当“完整离线正文”。
- 文件总数、同代冲突、私有偏好丢失/重建状态、Provider 变更与用户明确同意。
- 任何一个子模块失败均让整个快照报告 `partial`；用户可以选择只迁移安全子集，但 UI **不能写全量成功**。

### 快照与恢复顺序（建议，须在 B2 真实校验）

1. 恢复前`dry-run`：ZIP/manifest 版本、路径归一化防 Zip Slip、各字节长度/完整 SHA-256、额度/安全白名单、关系端点、未知模块/schema、ID 冲突和删除墓碑。
2. 恢复`S00` 工作区/权限上下文（**绝不**自动重新授予 SAF 权限）；创建可恢复的导入计划与只追加 staging。
3. `S01+S02` 内容实体及来源映射 → `S04` Todo/Calendar（引用未就绪则延迟确认）→ `S05` RSS/Router/Info 配置（凭据保持未绑定）→ `S06` Browser 脚本（默认禁用）→ `S07` AI 会话/工作流（不恢复批准/自动重放）→ `S08` Home/Media portable metadata（不恢复 Widget 本机 ID / Media3 cache）。
4. 关系/链接闭包检查，重建 `B05/file FTS` 与 Todo/Router 有界标题搜索私有投影，刷新 Home 只读摘要、失效 AI 引用；再由 S09 展示每模块实际恢复结果。
5. 若有意外失败则保留旧业务数据、备份包、候选文件与冲突双方。必须可 `retry / dry-run`，不得自动删旧数据库。不能自动恢复已授权动作、网络请求或脚本运行。

B1 的 S03 可以先实现 `manifest/codec/preflight`，不能在其他模块仍未完成时对“全模块备份”出完成回执。

## III. 迁移与集中设备验收矩阵（按目标提交逐项记录）

| 领域 | 必备真实用例 | 证据形态 |
| --- | --- | --- |
| Android 编译/升级 | bootstrap 跨 Windows/Bash、Room v1→v2→v3 以及后续新 schema、Dart analyze、Flutter test、Gradle Kotlin/JUnit、签名 APK、同签名覆盖安装 | 完整命令、exit code、日志、SHA |
| SAF 数据层 | 授权/撤销/重授、目录切换、同名不同内容、外部编辑、rename/move/delete、UTF-8/非法字符、非原子 Provider、写到一半进程死亡、读回重启 | 设备/Provider、前后文件 hash、日志 |
| B05 Notes/Articles | Room/文件全量 ID/正文/标签/归档/来源/关系比对，文件原文编辑、Markdown roundtrip、索引损坏→重建、旧 writer 禁止、新 writer 不双写 | 每条审计与总数、检索命中、恢复包 |
| Todo/Calendar | 子任务引用、不同重复规则、完成后下一次、无日期事项、时区/DST、ICS 损失、通知/Alarm 重建、设备重启 | 业务与系统调度状态分开 |
| Router/UI v0.17.1 | 中文/拼音/首字母、实际输入法 composer、48dp 可见栏/44dp 触点、来源 dock 隐藏名称、Router+Browser 同一偏好、指定 App 失败不兜底 | 屏幕录制/布局检查与日志 |
| AI & B09 | 已知命令预览/确认，未知普通问句→Chat、一次点击不重复发送、取消/超时草稿保留、源删除后隐私清理、授权不能重放 | 流式请求记录、审计、用户确认 |
| RSS/Info/Browser | OPML 文件夹/过滤/已读 roundtrip、失败保留旧快照、Provider 凭据缺失提示；脚本导入默认关闭、匹配域无敏感泄露 | 已保存文件内容+实际 UI 状态 |
| Home/Media/任务中心 | Home 首帧耗时、真实 Memo/Todo/Info 摘要撤销；Widget 状态/授权；DownloadIndex 不能伪备份、播放/下载状态独立、系统任务类型正确 | 冷启动基准、Android 服务/下载日志 |
| 备份恢复 | 完整与 partial ZIP、故意损坏文件、路径注入、未知 schema、空仓导入、二次导入幂等、部分失败回退、密钥字段排除 | 预检列表+恢复结果计数 |
| 数据隐私 | API Key/Cookie/签名 URL 不进入明文备份；脚本/操作队列默认不执行；外部编辑冲突两侧都存活 | 导出内容白名单与设备重启结果 |

## IV. 发布条件

- 每个切片执行定向行为回归，集成候选执行全套自动检查；G5设备验收按该候选声明范围集中执行，不要求先完成所有远期模块。每个实体/领域的真实备份→空工作区恢复必须在其authority激活前通过；单NOTE通过不能报告全域迁移完成。尚未执行的目标用例明确记为 `NOT_RUN`，不能借用旧计数。
- 最终 CI/APK 需以目标提交 SHA 为唯一证据，不可引用之前 R3 APK 证明新 S00/S01 已通过。若用户要求 APK 交付，遵守仓库 `AGENTS.md` 的 Actions 工件验证规则。
- 不直接将 Draft PR 合到 main；若部分模块真实测试失败，应保留 Draft、旧数据和已确认完成的其他模块，明确阻塞，不能以清库或删测试绕过。
- 所有任务的 handoff 必须包括 `base SHA / commit SHA / PR / changed files / real checks / NOT_RUN / risks / unfinished / next one step`。
