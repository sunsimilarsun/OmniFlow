# R3 · B07 行动项与日程草稿（首个可交付切片）

更新时间：2026-10-27（UTC+08:00）
状态：**功能代码已提交至独立远端分支；真实运行、自动测试、编译、设备验收全部待总控集中执行。**

## 事实基线与隔离

- 任务源：`06_AI_Flows_Monitoring.md`，目标是复用 B07 / B09 / B11，逐步实现内容处理、固定流程与变化关注。
- 核对时 main HEAD：`3d148fadb9180a22b9fbe38c5f5661cfd6a789e9`。
- R2 集成候选：Draft [PR #83](https://github.com/sunsimilarsun/OmniFlow/pull/83)，本分支以其 HEAD `220ce70d75e784f5b79a9e32aeacfa6168f3686c` 作为父提交。旧 R2 分支均未改动。
- 本模块分支：`feature/r3-b07-action-calendar-drafts-20261027`。
- 本模块 Draft [PR #85](https://github.com/sunsimilarsun/OmniFlow/pull/85)，base：`integration/r2-functional-acceptance-20261027`；未合入主线或公共集成。
- R3 并行备忘录 Markdown [PR #84](https://github.com/sunsimilarsun/OmniFlow/pull/84) 仍独立；本轮没有修改其 B05 编辑代码。
- 代码提交：`23c53a7af05dc5eac02050d380f2d0218d7ef0cb`；UI 测试源码提交：`189f5c854c199e3e073310772394ece5447f0e3f`；可编辑备忘录兼容修正：`0cf04868480b85f47a90a48a9ff0268d1d27a2a0`。

## 已提交并接线的真实功能

1. `AiContentTemplate` 新增：
   - `action_items` / **生成行动项草稿**：Markdown 待办清单，事项/负责人/截止时间/原文依据；不完整信息写“待确认”。
   - `schedule_draft` / **生成日程草稿**：日程标题、日期、起止时间、时区、地点、原文依据；不确定/相对日期不自行猜测。
   - 两新模板标记版本 `r3-draft-v1`；`summary` 和 `translate` 继续使用 `b07-p1-v1`，不修改历史模板解释。
2. 既有真实入口 `ContentDetailPage`（B05 文稿/备忘录）→ `AiContentProcessPage` 下拉选择，沿用既有 SSE 模型客户端、B07 引用快照、实际发送消息预览、正文 hash 二次复核与 B11 检查点。在 Router/Home 首帧不初始化新网络、Room 或 JavaScript。
3. 模型输出仅是文字 **草稿**。生成页和历史追溯页另存新模板前，展示其真正的输出文本、来源及模板；用户必须点击“确认另存草稿”，取消不会发出 B05 写入。
4. 保存使用现有 `AiTraceArtifactWriter` → B05 `ContentWriteService`，保留原文的 `derived_from` 关系、幂等键/原回执恢复、模板与 run 标签；规划草稿额外标记 `ai-draft`，并保存为 B05 **可编辑的 `note`**；使用符合现有 Kotlin `ContentContract` 的 `bodyState=user_authored` + `bodyCoverage=full` 组合。原始模型生成文本仍在 B07 run 中，B05 产物通过 `ai`/`ai-draft`、模型来源标签、run 标签和 `derived_from` 关系标注其 AI 来源。旧摘要/翻译继续使用 `ai_summary` + `generated`。
5. **不会**自动创建/修改 Android 日历、系统闹钟、OmniFlow ReminderTask、B09 ActionHub 动作；用户后续仍可在 B05 手动编辑文稿。本轮也不引入第二套数据库、Agent、模型凭据或任务引擎。

## 代码/待测源码范围

| 文件 | 作用 |
|---|---|
| `lib/src/ai/ai_trace_run.dart` | 新模板元数据、稳定 ID/version、来源约束提示词、草稿标题 |
| `lib/src/ai/ai_trace_artifact_writer.dart` | 新规划文稿另存为可编辑 B05 `note` + `ai-draft`，旧摘要/翻译类型不变 |
| `lib/src/pages/ai_content_process_page.dart` | 模板下拉、结果提示、两个另存入口共享人工核对弹窗 |
| `test/ai_r3_draft_templates_test.dart` | 模板身份、历史版本兼容、B05 文稿/源关系/标签及无系统动作测试源码 |
| `test/ai_r3_draft_review_test.dart` | Widget 源码用例：发送前预览确认、取消不发送、另存取消不写入、确认后写入 |

没有修改 `content_library_page.dart`、B05 Room/schema、B09 引擎、B11 存储 schema、B06 来源调度、Android Host、Media3、B08 WebView 或已取消的邮箱功能。

## 验收边界与已知风险

- **本轮未执行测试**：Python/Flutter/Dart/Kotlin/Gradle/Android、真实 API、APK 构建、真机/升级安装均未运行。新测试只提交了源码，不能报告 PASS。
- 本轮使用有写入权限的 GitHub 连接器在独立远端分支提交；没有本地可用的私库 checkout/worktree。未强推、reset --hard、清用户数据或修改 main。
- 模型仍可能产生错误日期、负责人、提醒内容；“草稿”提示与确认只能减少误操作，不能替代人工核实。
- 草稿另存为 B05 `note` 可编辑，但在 **当前 R2 基线中仍是纯文本格式**；Markdown 内容目前是可编辑的 Markdown 语法文本，不应宣称已有富 Markdown 预览。PR #84 的 Markdown 格式将与本 PR 在集成时验收；另外 `note` 的 native 状态字段按现有契约标为 `user_authored`（表示用户确认保存的可编辑笔记），必须依靠 AI 标签、模型来源及 B07 原始输出追溯正确辨识生成来源。
- B07 已有源删除隐私清理、B11 手动接续均来自 R2 候选；本轮没有做进程终止/源删除竞态或真实模型验证。不要把 R2 已有静态源码当成整体验收。

## 总控跨模块回归矩阵（**待执行**）

| 模块 | 待执行的用例 |
|---|---|
| B07 新模板 | 新模板可见；发送前显示**实际**引用与正文；确认前零 API；原文变化阻止发送；输出仅作草稿 |
| B07 另存与隐私 | 生成页+历史页独立确认；取消零 B05 `create`；原幂等键回执恢复；来源删除关联 AI 的处理；部分产物不冒充完整 |
| B05 / v0.16 | AI `ai-draft` note 带 `derived_from`，能打开并编辑；来源/AI 标签持续保留；PR #84 Markdown 格式兼容；Room v1→v2→v3 数据迁移与同签名升级 |
| B11 | 中断继续必须再次确认外发；错误/未知外部操作不自动重放；检查点指纹与产物引用一致 |
| B09 / ReminderTask | 无未经批准的 ActionHub 系统动作；没有虚假的日历/系统闹钟；以后草稿入 ReminderTask 的字段编辑、人工确认与真实到期调度 |
| B06 / RSS / Home | 失败缓存不算新成功；两次成功快照差量/阈值/文章去重（**功能尚未实现**） |
| Android / 其余 | Router 首帧隔离；WebView 脚本、Media3、旧配置/下载/Widget 的升级回归 |

建议总控集中执行（本轮**未执行**）：
```bash
flutter test test/ai_r3_draft_templates_test.dart test/ai_r3_draft_review_test.dart
flutter test test/ai_trace_run_test.dart test/ai_trace_artifact_writer_test.dart test/ai_content_process_page_test.dart test/ai_manual_resume_test.dart test/ai_trace_privacy_test.dart
flutter analyze --no-fatal-infos
flutter test
flutter build apk --debug
```
Android、Room、设备矩阵按 [R2 验收候选](../R2_ACCEPTANCE_CANDIDATE_20261027.md) 同时安排，不能只靠上面的 Flutter 命令认定完成。

## 仍需开发与下一轮首步

1. **B11**：复用 `OperationCheckpointStore` 设计并接线三个**有限**流程模板——资料整理、通知处理、输出 Markdown 笔记；逐步保存输入指纹/阶段/产物引用，崩溃后人工接续，不重新执行状态未知的外部动作。
2. **B06 M1**：连续成功快照比较、阈值越界、RSS 新文章与去重状态；Opt-in OS 调度是后续切片。确保“上次检查”和“上次成功”分别显示。
3. **ReminderTask**：独立于系统闹钟 Intent，未来把 AI 草稿转为真实提醒必须有可编辑字段+显式确认+原生可靠调度，不能把文字草稿等同任务。
4. **外部采集**：通知、语音、OCR 仅用户明确触发并授权，逐个走输入→预览→编辑→保存或执行；不得自行后台读取短信、联系人、通知或相册。
5. 邮箱/OAuth 项目已取消，不再开发。

**下一轮第一步**：在新独立分支从 R2/R3 实际包含依赖的最新代码建立 B11 三有限模板切片；继续保留各并行 Draft PR。全部模块完成后交由 00 总控集中构建、迁移与实机回归。交接文档最终 SHA 以本次提交回复为准，不在文件中自引用。
