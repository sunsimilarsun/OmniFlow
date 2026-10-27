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
