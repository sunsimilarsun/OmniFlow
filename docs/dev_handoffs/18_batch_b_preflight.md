# 18 · Batch B v0.17.1 前置准备与任务分工交接

- 日期：2026-10-27
- 仓库：`sunsimilarsun/OmniFlow`
- 准备分支：`docs/batch-b-preflight-v0171-20261027`（只含协调/契约/任务文档；基于 `main ad958d2057d249be4ba738ac8f72ac4609b65bfb`）
- 同时存在 Draft：S00 #92 `11847d45...` → main；S01 #93 `424de40...` → S00；v0.17.1 Demo #94 → main。
- 本文记录的是**开发前置**，不是 S01–S09 功能完成或 Android 已验收。

## 已实际提交的前置资产

1. `docs/batch_b/task_manifest.v1.json`：12 个 B1/B10 子任务 ID、正确基线/依赖、文件 owners、共享写锁、状态为 PREPARATION_ONLY。为防止同一仓库被多对话争写 shared files，S05 拆为 R/I、S08 拆为 H/M。
2. `docs/batch_b/README.md`：以当前 GitHub SHA 为事实快照的批次 B 启动次序，B1/B2/B10 的退出条件和后续新对话入口。
3. `docs/batch_b/STORAGE_CONTRACT.md`：业务权威状态、多模块引用/删除、未解决的稳定可编辑 Markdown 与 SAF provider CAS、源数据不破坏/隐私边界。所有新建议 Port 名称均标为**未实现的目标契约**。
4. `docs/batch_b/MODULE_OWNERSHIP.md`：各模块可独立编辑的新增 adapter/codec 范围；S00 独占 SAF Writer，B05/集成 owner 管理旧 Room，B10 单 owner 修改共用入口和构建脚本。
5. `docs/batch_b/UI_PARITY_v0171.md`：v0.17.1 48px 紧凑搜索、44dp minimum target、共享来源图标-only 偏好、Router AI 已知命令审阅和未知问题 B07 chat fallback，以及 Home/TaskCenter/Notes 一致性门槛。
6. `docs/batch_b/MIGRATION_ACCEPTANCE.md`：G0 源事实→G1 codec→G2 staged→G3 authority→G4 UI→G5 最终运行验收分级、ZIP dry-run 及恢复依赖顺序、集中测试矩阵。
7. `docs/batch_b/START_TASKS.md`：可以粘贴到新开发对话的公共提示词和逐模块 B1 附加要求。该文件不代替用户提供的完整版 v0.17.1 ZIP。

## 核对来源及重要修正

- 已通过 GitHub Connector 读取最新 `main`、`AGENTS.md`、Draft PR/branches，检查内容、Todo、Router、Browser、Home、AI 与 Media 实际持久化路径。
- 实际 `ContentKind` 没有 ARTICLE，S02 必须保留 `WEB/RSS` 等真实源类型；不能新增假的 B05 schema 类型。
- 不能把 S00/S01 当前 immutable `note-UUID-vN-HASH.md` 候选家族直接当作稳定外部 Obsidian Markdown 主文件方案。物理发布策略仍等待 S00 P0-01 至 P0-08 处理。
- 主线已存在 Todo/拼音 Router/Markdown Preview/Browser scripts/Info Card/Media3：Batch B 不能重复造轮子。
- 当前 `DocumentsWorkspace` 仅有 Notes/Tasks/Exports/Attachments/Backups 目录，后续其他模块目录需要由 S00 明确开通和维护，不可每模块自行创建不同版本的 SAF writer。
- v0.17.1 HTML 是交互原型，不是本次要导入项目代码的 API、APK 或运行测试证据；正在独立 Draft PR #94。
- Gmail/Outlook OAuth 邮箱功能已按用户决定取消，不得重新纳入。

## 本轮真实检查、未执行项目与风险

- **已执行**：GitHub 读/branch/PR/source/handoff 路径核对；后续还需从分支重新读取新文档并做 machine manifest 的语义一致性静态校验。
- **未执行 NOT_RUN**：Flutter analyze/test、Kotlin/JUnit、Room/Gradle、SAF 设备、Debug APK、同签名覆盖升级、真实用户数据迁移、所有 S01–S09 业务功能测试。
- 本次不接管 S00 PR #92、S01 PR #93、Demo PR #94 的写入；不删除/清理/备份恢复任何用户数据，不修改 main。
- 仍存在 P0：稳定可外部编辑业务文件和只追加版本历史的 Authority 协议、Provider 能力/并发/CAS、crash recovery、跨模块目录规模、旧 Room 全量迁移闭包。B1 只开发独立 codec/adapter，B2 真正激活等待 S00 owner 交付。
- S03/S09 需二次接线，不应把仅有格式/dry-run 或 UI shell 误报为全部迁移完成。

## 下一轮第一步（明确可执行）

1. S00 owner 在原 `feature/s00-open-file-core-20261027` 上处理 `STORAGE_CONTRACT.md` 的 P0；更新对应 handoff 与 Draft PR #92，先给出真实接口及 unsupported Provider 失败语义。
2. 并行启动 S01（续 #93）和 S02/S03-schema/S04/S05-R/S05-I/S06/S07/S08-H/S08-M/S09-status 的**独立新文件**开发，每个任务都先读本仓库任务文档和模块已存在代码，遵守锁表。
3. B1 的新 commit 与 PR 出现之后，由 B10 唯一 owner 排序 B2 接线，不抢先跨文件集成；所有迁移代码完成后再最终集中测试。
4. 本文不提前填写自身 commit SHA 或 Draft PR 号，以执行结束 GitHub 结果和正式报告为准；不声明未经验证的功能成功。

## GitHub preflight PR and static consistency checkpoint

- Created Draft PR **[#95](https://github.com/sunsimilarsun/OmniFlow/pull/95)** from `docs/batch-b-preflight-v0171-20261027` to `main`.
- GitHub remote-read static inspection confirmed 8 committed preflight source files; the machine task manifest JSON parsed, contained 12 unique B1/B10 workstreams, retained S01 #93 as existing branch, and had no cyclic dependency among declared tasks. An initial check had 2 *checker-definition* mismatches (AI keyword wording and counting virtual S00 as a listed task), then corrected the checker; the corrected focused verification reported **6/6 consistent**. **No Kotlin/Flutter runtime test was executed.**
- Current deliverable is documentation and scheduling only. No S02–S09 worktrees/feature branches or tests were started merely by creating this preparation PR.
- Workstream prompts in the prior user-supplied v0.17.1 ZIP remain distinct task artifacts; the `START_TASKS.md` dispatch page provides stable GitHub-accessible conversation openers.
