# S05R · Router 规则、搜索与共享偏好交接（Batch B / B1）

**状态：B1 codec/DTO + 现有偏好字段源码已提交；没有 SAF authority 切换或 UI 完成证据。**
2026-10-27。继续之前必须重新核对远端 HEAD。

## GitHub 基线、责任和 PR

- 仓库：sunsimilarsun/OmniFlow
- 本轮 main：ad958d2057d249be4ba738ac8f72ac4609b65bfb
- 本模块分支：feature/batch-b-s05r-router-preferences-20261027
- Draft PR：[S05R #98](https://github.com/sunsimilarsun/OmniFlow/pull/98)，base = main；不要直接合并。
- 本轮依赖/参考：S00 #92（11847d45a1a4201cd6adee4d9385c1fbf640ba25）、S01 #93（424de40f8c669c5c9e4f885c0d1b7c85f6b6e346）、Demo #94、前置契约 #95（a46894a83b364cd4255e5d08376c0ce1833efa88）。
- 已阅读 AGENTS.md 和 docs/batch_b 下 README、STORAGE_CONTRACT、MODULE_OWNERSHIP、UI_PARITY_v0171、MIGRATION_ACCEPTANCE、START_TASKS、task_manifest.v1.json。
- S05R 唯一 owner：搜索来源 dock 的 showSourceLabels 逻辑及旧 native prefs 持久化、Router 规则开放格式。S06 只读消费，B10 唯一修改 RouterEntryActivity、NativeRouteStore、MainActivity、BrowserActivity、共享导航、bootstrap/Manifest。S00 唯一 SAF writer。

## 当前旧源

- 规则权威：Flutter RouteRepository + SharedPreferencesAsync，键 omniflow.router.rules.v1，支持 schemaVersion 1/2，含 id/name/alias/urlTemplate/mode/actionType/packageName/targetClass/enabled/iconKey。
- NativeRouteStore 只读 Flutter 的 DataStore 配置且 load() 会过滤 disabled。完整导出必须使用 RouteRepository.load() 的全量规则，不能用 NativeRouteStore.load() 代替。
- 当前外观权威：原生 OmniUiPreferences，存储 omniflow_ui_preferences_v1 / search_surface，经 dev.omniflow/router MethodChannel 被 Flutter SearchAppearance 使用。
- 本轮在该**同一个**偏好新增可选 showSourceLabels: boolean；默认 true。false 只隐藏 dock 可视文字，不应更改 icon、规则 ID、排序、点击目标、Browser 当前选中、语义标签或 44dp 触控区域。
- 默认规则失效时保持显式失效提示，不自动切换其他 App。现有 NativeLocalSearch 汉字/拼音/首字母、IME composing 与搜索 generation 方案应复用。

## 已提交源码 / 测试源码

| 文件 | 真实变化 |
| --- | --- |
| lib/src/services/search_ui_preferences.dart | 新字段、copyWith/native wire、旧版无字段默认 true、非法字段报错 |
| native/android/SearchUiContract.kt | 对等新字段与校验，旧 schemaVersion=1 兼容 |
| native/android/OmniUiPreferences.kt | 原原生 search_surface 持久化新增字段；不创建第二库 |
| lib/src/services/search_portable_config.dart | Config/search-rules.json 候选开放格式，规则及 searchUi schemaVersion=1 codec；旧 v1/v2 读取要求注入现有偏好，保留所有规则及 disabled、ID、排序；拒绝未知字段、错误版本、非法路由/URL/重复项、常见凭据查询键和超过 524288 UTF-8 字节 |
| native/android/RouterOpenConfig.kt | 不包含 Context/SAF/UI 的 native Map DTO/codec；供 B10 经过验证的开放 JSON 后续转换 |
| lib/src/services/search_portable_handoff.dart | 仅数据的 RouterAiHandoff，含 requestId/input/sourceRuleId 和显式 AI tap 标记，不分类、不批准、不执行、不自动发送 |
| test/search_portable_config_test.dart | 待执行 Dart 用例：旧规则、禁用保留、icon-only、默认显示、URL 编码、无效 scheme、重复、敏感 URL、AI handoff |
| native/android/test/RouterOpenConfigChecks.kt | 11 项待执行 Kotlin 纯契约场景 |
| native/android/test/RouterOpenConfigTest.kt | Gradle JUnit wrapper；需要 B10 按所有权同步进生成的 Android host |

源代码首个提交：7dec2a0e9a8ae20b518ff1b9b02dadeed75a98c2。
本轮最后 codec 修订提交：8617f509972c294594ef23b8fe67a725da90c4d8。
本交接文档创建后的最终 SHA 以 PR #98 HEAD 为准。

开放文件**只是目标格式**，本轮不向 Documents/OmniFlow/Config 写入，不启用 import/export 命令，不改变旧规则与旧 native preference 的 authority。没有新建第二个 Router rule writer 或 Browser 偏好库。

## 验收状态（必须严格区分源码与运行）

| 门禁 | 状态 | 说明 |
| --- | --- | --- |
| G0 旧源清单 | SOURCE_ONLY | 已核对实际旧权威及字段；尚无一致性全量源快照 |
| G1 codec | SOURCE_ONLY | Codec + 正反测试源码已提交；Dart/Kotlin 测试未执行 |
| G2 SAF staging | BLOCKED | S00 Provider/稳定文件 writer 和 hash readback 尚未冻结 |
| G3 file authority | BLOCKED | 旧写冻结、新索引重建、reboot 后独立文件读取、回滚和 external edit CAS 尚未实现；当前仍是 legacy_authority |
| G4 Router+Browser/AI UI | BLOCKED | B10 尚未做原生来源 dock 与 AI handoff 接线，48dp/44dp、输入法与真实无障碍标签未验收 |
| G5 集中验收 | NOT_RUN | Flutter analyze/test、Kotlin/Gradle/JUnit、APK、真机/SAF/用户偏好跨应用交互全部未执行 |

**实际执行**：通过 GitHub 查询最新 main、AGENTS、PR、对应源码/前置契约；创建独立 branch 并提交代码；GitHub 回读文件字段和 main→branch 变更清单；检查测试源码文件存在和标识。没有声称任何 Flutter/Kotlin 构建通过。

## 风险和 B10 接线申请

1. **旧源一致性**：规则 Flutter DataStore 与外观 native SharedPreferences 位于两个不同持久库，无一次原子快照接口；B2 需要写入冻结或两次版本读校验，否则保留旧源并标 partial/conflict。保留原 ID、来源、默认配置、外部修改双方；没有任何真实 sourceRevision/sourceHash/destinationHash 数据，因此这些栏不得填写虚假值。
2. **敏感 URL**：规则以独立字段白名单导出，codec 拒绝常见 api_key/access_token/signature 等 query/fragment 参数名且异常不打印值；秘密仍可能存在自定义 URL 路径或非典型参数。B2 需要额外人工/策略预检，绝不可声称完整识别一切凭据。
3. **B10 native 构建所有权**：增加 RouterOpenConfig.kt 与两个 Kotlin test 文件到 scripts/bootstrap.sh、scripts/bootstrap.ps1 和 generated host 的拷贝清单；本 PR 不修改共享构建脚本，现阶段不能报告 Android 新 codec/JUnit 被完整编译。
4. **B10 UI**：让 RouterEntryActivity 与 BrowserActivity 只消费 OmniUiPreferences 的 showSourceLabels；Renderer 按 Android dp、字体 200%、横屏、IME inset 与最小点击目标 44dp 验证，视觉搜索栏约 48dp。当前 source 只显示左侧图标但始终保留 accessibility label；不在 Router/Home 冷启动读取 SAF。
5. **失败语义**：指定目标 package 未安装或不接受 URL 必须报错，不自动切浏览器/别的 App。新规则 codec 从未加入 fallback chain。
6. **Router AI**：B10 点击时生成唯一 requestId，交 S07/B09 识别和确认已知命令，否则用同一原输入打开 B07 Chat 待发送草稿；恰好一次发送/失败保留草稿/取消恢复由 B10/S07 负责，本轮 DTO 不模拟 AI。
7. **S00 gate**：S00 冻结 Config 文件策略和权限、external edits/concurrency 后，才允许 B2 使用 verified 文件配置新权威；旧库不得删除。

## 下一轮第一步

先核对 PR #98 最新 HEAD 和 S00 P0 契约是否冻结。未冻结时优先统一 Dart/Kotlin codec 的跨语言 fixture、未知 URL credential 预检和 Native build 同步需求；待 B10 统一接线。**不要在本 S05R branch 直接修改受写锁保护的 RouterEntryActivity、NativeRouteStore、BrowserActivity 或 bootstrap 文件。**


---

## Slice 2 · S07 接口去重、旧源防漂移、开放格式互操作与隐私校验（2026-10-28）

**本节以 2026-10-28 重新获取的 GitHub 状态为准；若与前文旧日期的进度描述冲突，以本节最新事实为准。**

### 新核对的依赖

- 执行时 main 仍为 ad958d2057d249be4ba738ac8f72ac4609b65bfb；本模块 PR #98 仍为 Draft→main，持续在同一独立分支推进。
- S00 PR #92 已推进到 256a61feb27a12c46034a3d8dad30d9c5b767574：WorkspaceFilePort 有六个源级方法，能允许**显式用户发起的 B2 适配器 staging**，但尚无冻结的 Provider CAS、完整 legacy writer freeze 或 G3 权威切换许可。
- S07 PR #101 已提供 lib/src/ai/portable_router_ai_handoff.dart，内有**正式** RouterAiHandoff.classify()、已知指令/普通问答/待澄清分类与 RouterChatSendGate 单次发送保留协议。S05R 的输入侧类已改名为 RouterAiLaunchRequest，避免与 S07 的同名类产生双实现。输入模型不再预分类、批准或发送；B10 将 requestId/rawInput + 显式 UTC time/sourceScreen/searchScope 转成 S07 分类对象，sourceRuleId 保留为 Router 来源身份，不等于 searchScope。
- S06 PR #105 已重申 Browser 仅读消费 S05R 唯一 showSourceLabels；不再创建 Browser 专属写入口。

### 本轮新增/修改的功能与测试源码

- lib/src/services/search_portable_handoff.dart：将旧 S05R RouterAiHandoff 更名为 **RouterAiLaunchRequest**；使用明确的 format=omniflow.router-ai-launch.v1、requestId、rawInput、sourceRuleId、sourceScreen=router、trigger=explicit_ai_tap。总输入上限与 S07 对齐为 16000 UTF-16 code units（不是系统动作授权）。
- lib/src/services/search_ui_preferences.dart：与 native SearchUiContract 严格一致，直接拒绝未知顶层偏好和未知 scope 键；不再让 Flutter 默默接受 native 应当拒绝的配置字段。
- lib/src/services/search_portable_capture.dart：**B2 前置的只读旧源 adapter**，使用现存 RuleStore.load() 和 SearchUiTransport.read() 分别两次读完整原始规则与唯一偏好，比较独立候选 JSON；规则/偏好发生变化时按 changedDuringRead 明确中断。紧贴 staging 前可调用 recheckBeforeStage，否则 changedBeforeStage 拒绝；不调用 save、不写 Documents、不假设两个 SharedPreferences 来源有原子事务。
- lib/src/services/search_portable_config.dart 与 native/android/RouterOpenConfig.kt：敏感 URL 名称识别支持 camelCase、点、横线、编码的 query/fragment 键；增加高置信度的 sk-、GitHub token、github_pat_、AIza、Bearer 等令牌形态拦截，即使它们出现在 URI 路径或非标准字段中也 fail-closed（误伤或不确定源需人工审查，不能静默删规则）。
- test/search_portable_config_test.dart：同步修改 AI 启动 DTO 与新隐私/未知偏好字段反例。
- test/search_portable_capture_test.dart：保存旧 ID/disabled、原偏好、跨源修改、stage 前漂移、凭据 URL 拒绝、旧偏好读取失败时不提交候选等待执行测试源码。
- test/fixtures/s05r_portable_router_v1.json 和 test/fixtures/s05r_legacy_router_v2.json：将 activity 指定 package/class、自定义 scheme、停用规则、中文来源、来源 labels/旧缺省字段落为可复核 JSON fixture。
- test/search_portable_interop_test.dart：Dart 消费上述两个 JSON fixture，往返核对完整 ID/目标/禁用状态/偏好。Kotlin native/android/test/RouterOpenConfigChecks.kt 添加**对应语义的镜像场景**，并将 JUnit wrapper 预期由 11 个场景调整到 12 个。注意：**Kotlin 没有在本轮实际读取该 JSON fixture 文件，也未执行真正跨运行时比对**。B10 最终同步 generated Host 时要跑统一 fixtures。
- native/android/test/RouterOpenConfigTest.kt：JUnit 包装器新增场景计数，仍待 B10 bootstrap 同步和运行。

**实际源级静态核对**：GitHub 重新读取 fixture/新增源码/测试后执行了 9 个不依赖构建工具的结构断言，9/9 满足；包括 JSON schema/唯一 ID/禁用与 Activity 字段、S07 类型不重名、只读旧源依赖、Kotlin 场景计数与 JUnit 预期、偏好同字段以及 native URL gate 存在。此数字**不是 Dart test、Kotlin JUnit 或 Android build 通过率**。

### S00 B2 staging 适配输入（须由 B10/S00 实际接线）

唯一 S05R 源候选入口字段：
- module=router
- nativeId=search-rules
- logicalPath=Config/search-rules.json
- formatVersion=router.search-rules.v1
- content = RouterCaptureCandidate.json 的 UTF-8 原始字节

以上字段符合 S00 WorkspaceFileLedger.Target 的模块/root/ID/path/formatVersion 形状。但其余两个必需参数仍**没有安全的自动产生机制**：sourceRevision（必须是大于 0、相对已观察前代单调递增的 Long）和 sourceHash（完整 SHA-256）；不能把墙上时钟、随机 UUID 或不安全 hash 当作旧 source 的业务修订。旧 Router 规则 DataStore 和原生偏好 SharedPreferences 没有共同事务或同一 sourceRevision，双次相同观察只是 **candidate**，不证明源快照原子一致，也不证明采集后不会被改。

集成前需由 B10/各源 owner 协调：冻结旧写入或提供可重试的源 generation/版本戳、定义 router observed revision 的持久单调序列、以完整候选 UTF-8 计算 sourceHash 并在 stage/readback 前后重验旧源；S00 按 WorkspaceFilePort.receipt 返回 sourceRevisionChecked=false/authorityActivated=false/providerCasGuaranteed=false，直至真实源闭包和设备检验证明。若失败按 partial/conflict/permission_lost 明确返回，保留旧配置及所有候选，不标为已迁移或发布新 UI 数据源。

B10 还须负责 RouterOpenConfig.kt 及其两份 native test 文件同步到 generated host 的 Bash/PowerShell 构建输入。只修改测试源码没有 Kotlin compiled or JUnit verified 的证据。

### 2026-10-28 更新后的验收状态

| 阶段 | 状态 |
| --- | --- |
| G0 源头事实 | SOURCE_ONLY：旧规则与偏好两份持久源已审计，S00/S06/S07 新 PR 兼容关系已复核；仍无事务性全量源快照 |
| G1 独立 codec | SOURCE_ONLY：规则/偏好 codec、跨语言语义 fixture、只读 capture 和测试源码已提交；没有运行 Dart/Flutter/JUnit |
| G2 SAF stage | PREPARED_ONLY：已准备与 S00 字段同型的 candidate，但无 sourceRevision 原子保证和真实 SAF stage/readback；**本轮没有调用 S00 stage** |
| G3 文件权威 | BLOCKED：没有旧写冻结、索引切换/重启恢复/提供方原子性证据 |
| G4 真实 Router/Browser/AI UI | BLOCKED：B10 owner 未接线原生 48dp search box、44dp touch、label-only icon、S07 分类/发送 |
| G5 整体运行验收 | NOT_RUN：Flutter analyze/test、Kotlin/Gradle/JUnit、APK、实际设备/SAF/200% font/IME 均未运行 |

### 下一轮第一步

继续检查 S00 的 source revision/conditional staging 端口是否支持 Router 两旧源的一致性证明；先在 S05R 独立 adapter 上完善显式用户 staging 参数核对/迁移收据，而不修改 RouterEntryActivity、BrowserActivity、NativeRouteStore、bootstrap 或 S00 writer。由 B10 串行接线 S07 AI 点击分类与 S06 icon-only Browser 消费，并在 Batch B 完成后统一运行工程测试。
