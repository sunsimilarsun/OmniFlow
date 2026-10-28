# B10 D1c 后续切片：可核验导出基准与三方差异审阅（2026-10-28）

## 基线与职责

- 父分支：`codex/b10-d1c-external-markdown-review-20261028`，审查基线 `75d7b07117570fe23e22f19adec1de696790f532`（PR #115）；依赖 PR #114 → PR #115。当前功能分支：`codex/b10-d1c-trusted-base-diff-20261028`。
- 单 APK、现有 DocumentsWorkspace SAF owner、B05 Room 权威、原文件和旧索引均不变；不修改 `main`、B10 集成分支、PR #114/#115 的源码。
- 只处理**已经登记的普通旧 Markdown 导出**。先明确用户点击，在外部编辑发生之前记录基准正文。已经外部修改、Room 已变化或找不到映射的历史记录，不能反向伪造基准全文。

## 功能与文件格式

1. 新增 `ExternalNoteBaselinePolicy.kt`：固定 `omniflow.external-baseline.v1` 校验清单格式，完整 UUID、原导出 revision、body SHA-256、字节数、领域源指纹；规范编码严格拒绝未知、重复、非规范数字和损坏输入。对应不可变文件为 `Notes/note-<UUID>-base-<SHA>.md` 与 `Notes/note-<UUID>-base-<SHA>.json`。两文件是**供比对的证据**，不是新的旧 NOTE 业务存储。
2. `captureExternalNoteBaseline` 在显式确认后检查：真实 SAF 映射、原文档 ID/同名唯一、导出哈希、当前 Room 事务 NOTE 原 UUID/revision/正文完全匹配。复用现有 `DocumentsWorkspace.groupWriteNew` 写入并回读正文，确认前后源快照及稳定文件未变化，最后写入校验清单（manifest-last）。保存 `external_base_pending:<id>`，中断或数据漂移时保留原字节/日志，绝不覆盖原文件或损坏证明。
3. `externalNoteReviewInternal` 读取原始外部 SHA 快照时，按原导出映射唯一定位基准双文件并分别回读，验证字节长度、哈希、规范证明、原 revision 和身份。只有完整可验证的基准才标记 `threeWayBaseContentAvailable=true`；旧文件缺基准仍延用以前的哈希级冲突审阅，基准损坏/半写入则拒绝冒充可信。
4. `ExternalNoteThreeWayDiff` 对「基准→当前数据库」和「基准→外部快照」各生成有限的 LCS 行差异；最多100行/12,000字符/24段，每段前后最多8行；超限显式 `complete=false`，不能据部分预览判断无其他修改。**不做区域无冲突证明、不应用自动合并**。
5. Flutter 旧审阅页增加「外部编辑前：保存三方对照基准」入口、两端差异展示；Dart 原生回执必须保留 `authorityActivated=false`、`providerCasGuaranteed=false`、`canAutoMerge=false`。真正导入仍复用原 PR #115 的新 B05 NOTE 幂等创建；绝不写回原稳定 Markdown 或 Room 原 NOTE。

## 验证（按实际执行区分）

- GitHub 源码/方法/桥接、数据安全标志与新增测试文件均可逐项回读；结构核对不是编译。
- **本轮确实执行**：`ExternalNoteBaselinePolicy.kt` 从 GitHub blob `e78af3638438d4daa4ef3be898139248120f1cd3` 复制到本地后，`git hash-object` 完全一致；本地 JDK21 + `kotlinc-jvm 1.9.0` 使用与 `ContentContract`、`WorkspaceGroupProtocol` 同形的最小桩编译此**真实业务策略源码**，运行规范格式、SHA/revision漂移、未授权ID、行差异与有界截断共 **14/14** 检查通过。该测试不包含 Android Room/SAF/Flutter，不能用作整套编译验收。
- 已提交 Kotlin `OpenFileRevisionPolicyTest.kt` 规则测试和 `WorkspaceGroupIoTest.kt` 实际模拟 Provider/Room 的基准保存、重启/幂等、源变化拒绝、写中断、篡改证明拒绝测试源码，以及 Flutter `external_note_review_page_test.dart` 的显式基准保存、预览和错误回执测试源码。**这些测试尚未在完整工程执行。**
- **NOT_RUN**：Android Gradle/KAPT/JUnit/Robolectric、Flutter analyze/test、Python/静态守卫全套、Actions APK工件上传、同签名覆盖安装、真实 SAF Provider/外部编辑器、撤权、进程被杀、低存储。不得借用 PR #113 的714/462成绩当作本提交结果。

## 风险与未完成

- Provider 未承诺物理多文件事务/rename/CAS/fsync。校验清单最后写入只证明逻辑上可读，不能证明不存在外部并发。成功回执仍是候选证据，而不是有权切源的 D2 migration receipt。
- 原基准不是加密签名；外部实体同时控制基准文件和 proof 时不能宣称防恶意篡改，仍以内部旧导出映射和完整 hash/唯一文件身份为比较锚点。私有映射丢失不能自行认领旧源。
- 缺少基准 proof、被撤权或一半文件写入时应保留原文件/待恢复意图而不是清理或自动恢复。未来需统一用户可操作的孤儿/失败证据列表和版本历史归档。
- 与已批准的文件优先 NOTE、Group候选、普通 Obsidian frontmatter 等语义尚未统一。真正的 YAML 受限字段导入、身份保护与有基准的交互式人工合并属于后续独立包；不能把行差异预览称为已实现任意 Markdown 自动合并。
- B10/Main 的权威切换仍受 D2 空工作区真实恢复、旧writer事务冻结、统一 Notes/搜索/AI/Home 入口及真机 Provider 验收阻塞。

## 下轮第一步

在受控 Flutter3.35.7 / Dart3.9.2 / JDK17 / Android SDK 环境，检出 Draft PR **准确 head SHA**，先执行本轮新增 Flutter/Room/Provider定向用例，再运行全量 Flutter、Android、Python/守卫、analyze 与签名 APK 检查。修复实际失败后按依赖顺序评审 PR #114→#115→本PR。随后单独完成外部 YAML 安全导入和人工合并，以及SAF真实设备矩阵；测试未执行一律标为 NOT_RUN。
