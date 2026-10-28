# OmniFlow · Batch B S07 AI/Workflows 交接记录

**状态：B1_CODE_CANDIDATE；未接入 Android/SAF；运行验收 NOT RUN。**
**固定负责人：S07 维护独立 AI codec / DTO / 工作流指针；B10 唯一负责 Router、导航、Chat 和 Action Hub 入口。**

## 1. 实际 GitHub 基线和交付定位

- main SHA：ad958d2057d249be4ba738ac8f72ac4609b65bfb。
- AGENTS.md 已核对：APK 交付必须核对 Actions 工件；本轮未请求也未制作 APK。
- S00 PR #92，head 11847d45a1a4201cd6adee4d9385c1fbf640ba25；S01 PR #93，head 424de40f8c669c5c9e4f885c0d1b7c85f6b6e346；两者均为 Draft，非完整权威迁移。
- Batch B 前置契约 PR #95，head a46894a83b364cd4255e5d08376c0ce1833efa88；已阅读 README、STORAGE_CONTRACT、MODULE_OWNERSHIP、UI_PARITY_v0171、MIGRATION_ACCEPTANCE、START_TASKS、task_manifest.v1.json。
- Demo PR #94 仅含交互规格，不代表真实 Android AI fallback。
- 本模块分支：feature/batch-b-s07-ai-workflows-20261027，从以上 main 独立创建。
- 独立 Draft PR：https://github.com/sunsimilarsun/OmniFlow/pull/101 （base=main）。
- 本交接落库前最后一个 S07 源码/测试提交：8ad7fd9797d81d7fd26a33a9a0a5c54773473225。后续应读取 PR 的最新 HEAD，不能锁死此 SHA。

## 2. 已有实现复用，不再复制引擎

- 现有 B07：lib/src/ai/ai_models.dart、ai_history_store.dart、ai_chat_controller.dart、ai_source_purge_guard.dart；当前会话仍由私有 SharedPreferences 保存，B07 已有流式、取消与失败逻辑。
- 现有 B09：lib/src/actions/action_core.dart 中的 DeterministicActionParser、ActionRegistry、ActionCoordinator；唯一负责动作解析后绑定设备/规则、要求审批、发起执行。
- 现有 B11：lib/src/workflows/operation_checkpoint.dart，保留原始 OperationCheckpoint ID、来源版本/指纹、运行阶段、最多有界引用与“不可自动重放”策略。
- S00 SAF writer 和外部可编辑稳定文件权威协议尚未冻结；本轮既没有重写 B07/B09/B11，也没有创建第二套数据库、SAF writer 或 Android 执行器。

## 3. 本轮有效源码/测试源码

| 文件 | 已提交内容 |
| --- | --- |
| lib/src/ai/portable_ai_archive.dart | omniflow.ai.conversations.v1 JSON 白名单 codec；稳定消息/会话/来源身份、role/state、可选 UTC 时间及模型标识；敏感配置不在格式内；旧 B07 选中内容快照不作静默丢失，标记 blocked；decodeForRestore 应用删除来源集合。 |
| lib/src/ai/portable_ai_draft.dart | omniflow.ai-draft.v1 Markdown；保留原始 Unicode 输入、request ID、来源和错误码；重启把 dispatchReserved 解释为 deliveryUnknown；源被撤回时 restoreFromMarkdown 拒绝恢复。 |
| lib/src/ai/portable_router_ai_handoff.dart | RouterAiHandoff knownCommand/ordinaryQuestion/needsClarification 分类，复用 B09 有限语法，阻止伪造审批/参数；普通问题生成原始 Chat 草稿；RouterChatSendGate 基于注入的持久存储实行单 Dart isolate 的串行预留，落盘成功才允许调用 B07。 |
| lib/src/workflows/portable_workflow_codec.dart | omniflow.ai.workflow-checkpoint.v1 指针型 JSON，复用 B11 解析器，running→interrupted，要求删除来源集合，不保留审批、签名或正文快照。 |
| test/portable_ai_archive_test.dart | Unicode、格式/重复 ID、流式中断、完整对话删源清理、旧正文快照阻断、草稿回读/恢复拒绝。 |
| test/portable_router_ai_handoff_test.dart | 已知/未知/不完整指令、prompt 注入、伪造动作字段、快速双击、未配置模型/密钥、离线、写入失败、超时取消和回执。 |
| test/portable_workflow_codec_test.dart | 删除来源阻断、未知字段/权限伪造拒绝、B11 阶段恢复与绝不自动重放。 |

逻辑路径提案：AI/conversations.json、AI/drafts/<requestId>.md、AI/workflows/<operationId>.json。**本 PR 没有向真实 Documents/OmniFlow 写入上述文件**。真实目录、文件出版原子性和冲突策略归 S00 所有。

## 4. B10 的最小接线契约

1. 仅在用户主动点击 AI 时分流。由 Router 调用 RouterAiHandoff.classify，传入原文、来源界面、searchScope、UTC 创建时间和一次用户意图的稳定 requestId。**重复触摸回调必须复用同一 requestId**；另一次有意识的问题才生成新 ID。
2. knownCommand：使用现有 ActionCoordinator.propose 接收 ActionDraft，实时绑定设备中真实 App/Router 规则、核对目标参数权限风险，再由用户新一次确认产生实际 ActionApproval。不能恢复历史审批/过时目标，也不能直接执行 Intent。
3. needsClarification：显示缺失字段，不偷换成危险设备动作；ordinaryQuestion：产生 toChatDraft 并通过现有 B07 对话入口保留原文。
4. 普通问题先持久保存草稿，读取最新删除/撤权 source tombstone，再通过 RouterChatSendGate.claim 检查 online/model/key、确保“唯一成功预留”持久返回后，才允许调用一次 B07 send。写失败不得发送，双击同一 ID 不得重复 claim。
5. 只有得到**已持久化的 B07 用户消息 ID**才能调用 acknowledge；HTTP 成功或流式收到 token 不等于保存成功。当前 AiChatController.send 没有暴露 requestId/持久消息回执，B10 必须协调最小接口接线。
6. 如果崩溃、超时、取消、进程恢复或响应未知，原始草稿保留为 deliveryUnknown，禁止自动再次发送；需用户明确检查后以新请求重试。真实 Task Center 仅消费 B07/B11 可信状态。

**保证范围限定：**本轮静态队列只覆盖同一 Dart isolate 内、相同 requestId 的回调。多进程/SAF Provider 的原子条件写、跨设备同 ID 并发控制和 B07 发送回执一致性尚未实现，绝不能据此宣称全局 exactly-once。

## 5. 隐私、身份与保留政策

- PortableAiArchive.decodeForRestore 必须提供 sourceKeys；关联源删除时整个会话（含可能复制来源内容的后续回复）被排除。
- PortableAiDraft.restoreFromMarkdown 必须提供 sourceKeys；PortableWorkflowCodec.decode 必须提供 source IDs。现有 AiSourcePurgeGuard 只覆盖已知形式的 B07 content_snapshot，无法从任意自然语言证明没有粘贴敏感信息。
- 用户自己输入的消息文本可能包含令牌或个人信息，开放文件只能在获得明确用户授权并可审阅范围后发布；严格字段白名单无法自动识别任意自由文本中的秘密。
- 物理存储历史/缓存、备份、trace、旧快照的删除和禁止恢复需要 S00/S03/B07 协调。现有旧会话 SharedPreferences、B09 审批审计和 B11 私有 checkpoint 均保留。
- 会话旧身份、sourceRef nativeId/revision/hash 不以 Room local_id 或 SAF documentId 替代；旧引用内容快照未取得跨模块合法恢复协议时保持 blocked，不报告无损切换。

## 6. 证据矩阵

| 关卡 | 真实状态 |
| --- | --- |
| G0 源码/契约 | CHECKED：main/PR/AGENTS、B07/B09/B11 核心源；不等于旧库全量事务快照 |
| G1 codec | CANDIDATE：真实代码与测试源码已提交、GitHub 回读，尚未编译 |
| G2 SAF staging/read-back | NOT DONE（等待 S00） |
| G3 file-primary/旧 writer 冻结 | NOT DONE |
| G4 Router/Chat/Action 接线 | NOT DONE（B10 owner） |
| G5 编译、Flutter、JUnit、APK、SAF 真机验收 | NOT RUN |

**实际执行的检查：**GitHub 新增 7 文件逐份回读、7 文件的 diff 与 ownership 检查、18/18 明确模式的静态源码存在性核对；这些不证明 Dart 语法、逻辑正确性或真机通过。

**未执行：**dart analyze、flutter analyze/test、Gradle、JUnit、Room 升级、APK、SAF Provider、真实 B07 网络交接。此环境无 dart/flutter 命令；用户要求 Batch B 完成后集中测试，绝不将 NOT RUN 标作 PASS。

## 7. 阻塞、风险和下一步

- S00 的稳定 Markdown、人类可编辑文件、Provider CAS、冲突与读写 receipt 未冻结；S01/S02 内容引用身份/删除事件还未最终接线。
- 旧 B07 context excerpt 可能含原文，安全候选只能阻断而非静默丢弃；不能发布全量恢复成功。
- 没有跨进程租约与实际 B07 message receipt，故还无法满足整 App 严格一次交接验收；必须避免自动网络重试。
- 数据已删/权限撤销后还要让开放文件旧版本、备份和索引失效，不能用普通 TTL 代替立即清理。

**下一轮第一步：**重新核对 S00/Batch B 实际最新 HEAD 和接口冻结状态；若 S00 发布经证明可持久提交的文件端口，则在 S07 自有新 adapter 文件中接真实草稿和检查点保存/回读及删除源隔离；向 B10 提供 B07 消息 ID 回执最小补丁需求。不要修改 native RouterEntryActivity 或任何其他 owner 文件。PR #101 保持 Draft，直到集中 G5。
