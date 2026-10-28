# B10 D1c · 外部 Markdown 冲突审阅与保全 · 2026-10-28

## 基线与交付范围

- 本切片基于 PR #114 head 10574666481416fd774fe266a24a1d6a5c9948b3，独立分支为 codex/b10-d1c-external-markdown-review-20261028。该分支只合并到 PR #114 的开发分支，不修改 B10/main 和旧数据。
- 处理已由旧 B05 Room 笔记导出并登记的 Markdown 文件。旧数据库仍是业务权威，旧稳定 .md 从不被自动覆盖。
- 复用原有 S00 的 inspectStableExportRecovery、captureExternalNoteSnapshot。用户点击确认后按原始字节及完整 SHA 保全外部文件，copy-only、回读校验、保留中断 pending 和旧版本。
- 新增 inspectExternalNoteImport 与 openReviewedExternalNoteImport：通过实际文件名、完整 SHA、原文档身份和当前 Room 事务快照复核，绑定两侧状态及审阅 token。用户二次确认时再次核验，不依靠文件 mtime 或 Provider CAS。
- Flutter 文件工作区新增“审阅外部 Markdown 编辑与冲突”入口及独立页面；旧版“从活动的可变文件直接导入新笔记”被替换。展示外部文本与当前 Room 正文预览，明确冲突，允许用户取消。
- 确认导入只调用原 ContentClient.create 创建**独立新笔记**，固定幂等键 external-import:<原UUID>:<snapshotSHA>，未知网络结果通过原 Content receipt 查询。外部 YAML 和未知字段保留为新笔记正文，不被解析为原 UUID、标签、来源、关系、权限或文件主权威。

## 已修改的实际源码

- native/android/content/ExternalNoteImportPolicy.kt：哈希与 Room 版本分类，UTF-8/大小/控制字符校验；只提供 read-only review，不提供自动合并。
- native/android/content/DocumentsWorkspace.kt 与 DocumentsWorkspaceBridge.kt：调用既有 SAF Provider 和 Room 快照，保留原始字节副本；绑定和二次验证快照/原始文档/源完整指纹。
- lib/src/content/documents_workspace_client.dart：封装已有及新增的观察/保全/核验接口。
- lib/src/content/documents_workspace_page.dart、external_note_review_page.dart：原用户入口、安全审阅页面、明确双重确认、新身份复制与状态提示。
- native/android/test/OpenFileRevisionPolicyTest.kt、WorkspaceGroupIoTest.kt、test/external_note_review_page_test.dart：策略、模拟 Provider/Room 和 Flutter UI 的测试源码；本次未新增独立 Kotlin 测试文件名，Host sync 的 TEST_FILES 无需变更。

## 边界（严格保持）

- 历史导出映射只有基准完整 SHA，不一定保留当年的基准正文。当前两侧比较是“外部变化/Room变化/两侧变化/正文一致/不可解析”的哈希级判断，**不是**三方正文自动合并。receipt 明确 canAutoMerge=false、threeWayBaseContentAvailable=false、providerCasGuaranteed=false、sourceFreshnessChecked=false、authorityActivated=false。
- 导入为新 B05 NOTE，不更新原 note，不迁移旧来源/附件或关系；不把 Markdown frontmatter 字段当作原身份。仅支持已经登记的旧 Markdown 导出；任意未跟踪文件、TXT、独立 S01 primary Notes 及 Group 候选文件仍待后续接口接线。
- snapshot 每实体最多16份，异常目录、同名/损坏、撤权、原稳定文件再次变化时拒绝导入并保留证据。二次确认到 Content create 之间仍可能有外部并发，但导入内容固定为用户已审阅的 SHA 匹配快照，不声称“最新外部版本”或跨进程独占。
- 不切换旧 Room 数据权威，不启动 D2 全迁移、Provider 安全并发写入或完整工作区恢复。真实外部编辑器/SAF/同签名升级门禁继续 BLOCKED。

## 测试记录

- 已从 GitHub 检索纯策略实际 blob：8952deb3dc27efa6164e7ba28ac77437800144fa，本地文件 git hash-object 完全一致。
- Kotlin 1.9 + JDK 环境对该**实际策略源码**以同形 ContentContract/WorkspaceGroupProtocol 桩隔离编译运行，状态、HASH、原文字节、不可覆盖等15项行为断言全部通过（15/15）。这不是生产 Android/JUnit/Room 编译证明。
- Kotlin 原生 Provider/Room 用例和 Flutter Widget 用例仅**提交测试源码**；完整 Flutter/analyze、Android Gradle/JUnit、Python/守卫、APK 签名、真机、Provider 与覆盖升级均 NOT_RUN。以前 714/462 等计数属于更早提交，不计入本轮。

## 下一步

先在具备 Flutter 3.35.7 / Dart 3.9.2 / JDK17 / Android SDK 的环境检出本 PR 的准确 HEAD 完成定向与全量回归，修复实际失败后才能考虑集成。随后补可信基准全文、可操作的三方差异审阅、外部 YAML 安全字段解析、S09 异常快照索引与恢复、真机 Provider 授权/撤销/并发写入边界。任何旧 NOTE 主文件权威切换仍需单独 D2 恢复/冻结/设备门禁。
