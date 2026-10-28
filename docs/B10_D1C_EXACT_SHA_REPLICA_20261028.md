# B10 D1c · 同SHA应急副本与损坏快照的二次安全恢复（2026-10-28）

## 1. 实际基线、纠偏与范围

- 本轮从 PR #119 确认的 HEAD `eaa885a9c851e5e9942f0d133315b8cfd1119662` 建立独立分支 `codex/b10-d1c-baseline-recovery-20261028`，此分支不直接改动 B10 集成分支、main、上游 PR #114–#119。
- 审查时发现一个不可放宽的身份约束：**原始导出的 pre-edit baseline SHA 与后来的外部编辑快照 SHA 不同。** 不能用更早的完整基准替代损坏的较新快照。因此曾尝试的“从旧基准恢复”在本轮中被撤回，并明确更正为：只从**相同完整 SHA**、在原快照完好时提前创建的独立冗余副本恢复。绝不因两个文件属于同一笔记而猜测它们字节相同。
- 业务权威仍是旧 B05 Room；外部编辑主文件、受损快照、历史副本、附件关系均不自动覆盖或删除。文件IO唯一入口保持 DocumentsWorkspace，未引入另一个写入器。

## 2. 用户实际操作流程

1. **快照仍完好时**：在“已保全的外部快照与中断记录”历史清单中找到 SHA 校验为 `verified_snapshot` 的版本，点击「保全同SHA应急副本」，明确确认后调用 `preserveVerifiedExternalSnapshotReplica`。原生从实际 SAF 文档 ID 重新读取字节，强制 `SHA256(bytes)==filename expectedSHA`，然后在用户授权目录下单独创建：
   `Notes/ExternalRecovery/<UUID>/<expected SHA>/a-<new UUID>/replica-<same SHA>.md`
   以及正文读回校验后**最后写入**的 `replica-<same SHA>.json`。禁止 Provider 将新建 doc ID 别名映射到原稳定文件/原快照/已写成员。任何中断 attempt 原样保留，显式重试使用新 UUID attempt；已有核验版本幂等读取不再写文件。
2. **原 SHA 快照以后损坏时**：调用已有 `inspectExternalSnapshotRecovery`，除 stable 当前真实内容外独立核验上述 proof-last replica 实体是否仍存在且 SHA、proof、identity 等完全一致。结果分别表示 `canReconstructFromStable` 与 `canReconstructFromReplica`，仅在前置 `quarantineVerified` 完整后允许使用；未保存同SHA副本时不会把旧导出 baseline 算成可恢复来源。
3. **先隔离受损原字节**：用户点击并确认上一轮已实现的 `preserveDamagedExternalSnapshot`，在独立 attempt 中另存坏字节及校验清单，原损坏快照不删除、不截断、不更名。
4. **选择来源生成恢复副本**：用户明确选择「从完整稳定文件」或「从同SHA应急副本」。原生 `reconstructExternalSnapshotCopy(sourceKind='stable'|'replica')` 再次回读被选来源、检查完整 SHA、已有损坏字节保全证明，并新建 `reconstructed-<expected SHA>.md`/proof 的隔离文件；创建后**再次复读所选来源与损坏原件**确认未变化。失败时原源文件和不完整 attempts 全部保留。恢复回执包含 `sourceKind` 与 `sourceReadbackVerified=true`，前端必须检查。
5. **审阅结果**：恢复副本不修改原 SHA 命名快照，不回写稳定 Markdown，也不调用 ContentClient.update / ContentRepository 写入旧业务实体。用户可在文件管理器中独立查看/另行备份这份恢复文件；它不是完整文件夹恢复、签名可信来源或 D2 迁移验收。

## 3. 修改源码

| 范围 | 变更 |
| --- | --- |
| `ExternalSnapshotHistoryPolicy.kt` | 在不破坏现有 DAMAGED/RECONSTRUCTED proof 格式的前提下新增 Kind.REPLICA，使用独立 `replica-<full SHA>.md/.json`，与其对应的 exact SHA 校验 |
| `DocumentsWorkspace.kt` | 同SHA复制、校验、恢复 attempt 清单增加 replica 类型与状态；使用 `verifiedExternalSnapshotReplica` 重复 readback；恢复来源严格白名单 stable/replica，排除旧导出 baseline；补充异常 Provider doc-ID alias 保护 |
| `DocumentsWorkspaceBridge.kt` | 只向原 Documents worker 增加 `preserveVerifiedExternalSnapshotReplica` 及恢复 `sourceKind` 参数（保留旧调用默认 stable） |
| `documents_workspace_client.dart` | 显式完整快照冗余保护API与按源恢复API |
| `external_note_review_page.dart` | 已核验历史快照新建应急副本按钮、受损快照 stable/replica 两种来源提示和独立确认按钮、回执检查 |
| `WorkspaceGroupIoTest.kt` | 新增真实 Room + 模拟 DocumentsProvider 的完好快照副本、稳定文件变化后重新恢复、旧版本禁用误恢复、proof写中断重试及无原件覆盖的回归测试源码 |
| `OpenFileRevisionPolicyTest.kt` | exact SHA副本kind、规范proof及错误来源断言 |
| `external_note_review_page_test.dart` | 新增明确副本确认、没有同SHA副本无法恢复、稳定文件变化仍能选择已核验副本、伪造/损坏回执拒绝及不修改旧NOTE的Widget测试源码 |

## 4. 测试真实性

- 本轮**已执行**：GitHub 生产 `ExternalSnapshotHistoryPolicy.kt` 完整文件通过本地 `git hash-object` 校验，与 blob SHA `08dd3f63f2b0c1a0733cc5a2c7001812c9ebdcf3` 一致。JDK21 + `kotlinc-jvm 1.9.0` 使用最小 ContentContract 与 snapshotPrefix 同形桩，**实际编译精确源码并执行 9234/9234 条检查通过**，覆盖150轮固定种子历史分页、不丢版本、游标过期、非法ID、zero byte损坏proof、同SHA replica proof绑定和拒绝错误版本。这是纯策略独立验证，不包含 Android、Room、SAF Provider、Flutter 编译。
- 源码/桥接/接口/资料的静态核对按本 PR 最终 HEAD 再执行；静态检查不代表业务运行。
- **新增 Kotlin Room/Provider集成测试与 Flutter Widget 测试已经提交源码但未执行。** 当前容器无 Android SDK/Flutter/Dart，因此 Android Gradle/KAPT/JUnit/Robolectric、Flutter analyze/test、Python全量守卫、APK生成与签名/覆盖安装、真机多Provider、进程中断与撤权仍为 NOT_RUN；不得借用之前PR的测试计数当作这次通过。
- Actions runner/account计费限制如仍存在，应读取此 PR **最终 SHA** 的 steps/artifacts；只有成功实际上传的工件才能称为 APK 交付。

## 5. 风险与后续

- 这只是用户自愿的**同SHA额外冗余文件**，增加用户自选存储开销，不自动为所有快照双份保存或隐式扫描后台。旧历史快照如果此前未建立冗余副本，而原 stable 也已变化、完整来源不存在，则不能“恢复”丢失字节；软件仅保全坏原文。
- `ExternalRecovery` 原有限制：最多64个证据 attempts/expectedSHA，SAF Notes主目录仍有2000项统一枚举上限；未自动搬移或删除旧文件。要扩到2000+必须先设计带双向校验和跨卷分页的新格式，不能靠危险移动。
- SHA+proof 证明只针对实际可见字节，未提供签名、跨进程 CAS 或fsync，也不保证多文件原子提交；所有中断尝试仍可见、证据最后写入、失败后不覆盖旧数据。
- 下一步：在有 Flutter3.35.7、Dart3.9.2、JDK17、Android SDK 的环境检出本 PR 的准确HEAD，先跑相关 Flutter/Room/Provider/Mock定向测试并修实际报错，再跑全量/守卫和APK同签名构建。需按 PR #114→#115→#116→#117→#118→#119→本 PR 的依赖序列审阅合入 B10。D2旧Room权威切源仍BLOCKED。
