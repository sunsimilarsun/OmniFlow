# B10 D1c - 受控 YAML 元数据与逐行人工合并 (2026-10-28)

## 1. 实际基线与独立分支

- 本轮从 PR #116 的 head 9a41b353a6f52d8be5fa17239a68ca0643443541 开始，分支 codex/b10-d1c-safe-frontmatter-manual-merge-20261028，后续应独立 Draft PR 基于 PR #116 的分支进行审核。
- 仍依赖 PR #114 generation2+、PR #115 外部原始快照/独立导入、PR #116 编辑前可信基准及三方有界差异。只允许更新这一开发分支，不直接合入 B10、main 或覆盖 S00/S01 的并行所有权。
- 本轮仅实现“人工可核对的新笔记草稿”，旧 B05 Room 仍是原笔记唯一业务权威，稳定外部 Markdown、快照与基准校验清单不被改写。文件 IO 只通过原有 DocumentsWorkspace；唯一业务写入使用现有 ContentClient/ContentRepository 的 create 新实体。

## 2. 受控 YAML 白名单

新增 ExternalNoteSafeFrontmatter.kt，检测原始外部 Markdown 顶部狭义 JSON 兼容 YAML 子集，不新建通用 YAML 引擎，也不修改原文字节。只可审阅并在用户单独勾选后用于新笔记的 title（JSON 双引号字符串）与 tags（JSON 字符串数组），body_format 只允许固定 markdown。总 header 不超过 8192 字节对应字符界限，字段数最多40，标签最多32条；标题、标签按既有 ContentContract 校验，重复、大小写/Unicode NFKC 归一化冲突均拒绝。复杂 YAML、锚点、块标量、重复字段或错误编码不作为可信元数据，原始内容仍按正文保存。

原 ID/revision、source_links、relations、source_label、origin_url、时间、收藏、权限等敏感字段只能作为原始文件内容展示，不会被写入新实体的身份或来源图谱。外部 id 与真实原笔记不一致时禁止元数据 opt-in，但用户仍可按原字节另存新笔记正文。未知字段不会丢弃/重写：仍完整存在新笔记原文。

新的 opt-in 组合拥有不同的稳定幂等 key，避免来源相同但标题标签选择不同被错误当作同一 create。未知回执沿用原 ContentClient.receipt 查询而不随机重试。

## 3. 人工合并的真实边界

新增 ExternalNoteManualMerge.kt：只有存在 PR #116 可信基准，并且基准、当前 Room 和外部快照各自不超过 12000 字符、各不超过80行、总行数相等、变化行最多40时，才允许开启“逐行人工选择”。每一个变化行必须明确选择 BASE、ROOM 或 EXTERNAL，任何行数不符、漏选、无效选项均 fail closed。不尝试推断复杂插入/删除区块、无冲突区域，也不自作自动三方合并。

原生 DocumentsWorkspace.externalNoteReviewInternal 在真实 SAF + Room 回读、sourceFingerprint 和 reviewToken 复核完成后生成可审阅的 YAML 安全字段和逐行计划。新增 composeReviewedExternalManualMerge，按用户选择从经过重新验证的三份内容在原生重新构建候选。第一次请求只是只读预览；再次确认后仍是只读重算，UI 要求正文和 SHA 与预览一致，随后才通过 ContentClient.create 以新 UUID 创建“合并草稿”。原始笔记、用户稳定 .md、快照、基准文件一律不写、不删除。SHA 与固定 key 不提供跨进程 CAS、源冻结或业务切源证明。

Flutter external_note_review_page.dart 已增加独立的安全 YAML 复选框、保护字段/未知字段提示、逐行选择、二次核验预览及明确“另存独立合并草稿”入口。DocumentsWorkspaceBridge 和 DocumentsWorkspaceClient 仅接线已有 Documents 专用 worker，新 UI 不影响 Router/Home 首帧。

## 4. 实际测试记录

- **执行并通过**：本轮两份实际 Kotlin 源码从 GitHub 取回，git hash-object 分别为 ExternalNoteSafeFrontmatter.kt = ffebadfd674015a0b0b87e48b9b2e6d2a58dc559，ExternalNoteManualMerge.kt = b19bd5bd70bf51b12332eabcaa3b4c11249a0566；在 JDK21 + kotlinc-jvm 1.9.0 上用最小 ContentContract 同形桩编译，执行 27/27 条单元断言通过。覆盖保护/未知字段、外部 ID、CRLF、重复/NFKC 标签、复杂 YAML 拒绝、逐行选择/漏选、相同行数与结构变化拒绝。隔离桩没有 Android SAF/Room/Flutter，不能代替整套工程测试。
- **已提交测试源码，尚未执行**：native/android/test/OpenFileRevisionPolicyTest.kt 新增 YAML/人工合并规则 JUnit；WorkspaceGroupIoTest.kt 新增真实 Room + 模拟 DocumentsProvider 两组集成路径；test/external_note_review_page_test.dart 新增 YAML opt-in、身份冲突、手动选行、预览后源漂移、结构不支持五项 Widget 测试源码。
- **NOT_RUN**：Android Gradle/KAPT/JUnit/Robolectric、Flutter analyze/test、Python/守卫、APK签名、真实 Android SAF Provider、进程结束/权限撤销、覆盖升级及完整恢复。此前 PR #113 的 Flutter714/Android462 以及 PR #116 的 Kotlin14/14 等计数均不能作为本轮全量编译证明。GitHub Actions 的新 run 状态以最新 head 独立复核为准。

## 5. 风险与下一轮第一步

1. 当前只能对行数相等的变更逐项选择，即使两次增删行数相等也不保证语义一致；必须由用户核对每一行。对行数不同的笔记只保全原文并提供新笔记副本导入；不声称合并成功。
2. 狭义 JSON 风格 frontmatter 并非通用 Obsidian/YAML 解析；任何未识别 metadata 留在原始正文，不会隐式改变身份/标签/关系。当前没有写回源笔记。
3. 若历史原笔记没有预编辑基准，手动合并不可用；不得用外部快照或旧哈希伪造基准。可信基准和手动选项不提供 Provider 可移植 CAS/强一致源冻结。
4. 手动合并草稿目前是新 B05 实体，不是旧笔记 D2 文件主权威；完整父链、附件/关系、空工作区恢复与旧 writer 冻结仍未完成，不能切源。
5. 下一轮第一步：在 Flutter3.35.7/Dart3.9.2、JDK17、Android SDK 的环境检出此 Draft PR 的准确 SHA，先跑新增 YAML/merge 定向测试，再跑全量 Flutter/Android/Python/守卫及 APK 同签名检查。修复任何实际失败后按 PR #114 → #115 → #116 → 本 PR 的依赖顺序审阅/合并。其后单独推进复杂插入/删除的可操作差异审阅，以及真实 SAF Provider/覆盖升级门禁。
