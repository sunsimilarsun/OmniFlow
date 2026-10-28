# S06 · Browser 开放书签、用户脚本与过滤规则 — B1 交接（2026-10-27）

## 0. 权威声明与可追溯基线

- Repo: sunsimilarsun/OmniFlow
- 执行时远端 main: ad958d2057d249be4ba738ac8f72ac4609b65bfb
- S06 独立分支: feature/batch-b-s06-browser-open-data-20261027
- 此分支从 main 创建；不依赖未合并 S00 代码。后续 B2 仍受 S00 SAF writer freeze / S05-R 偏好端口约束。
- 相关 Draft: S00 #92 (head 11847d45a1a4201cd6adee4d9385c1fbf640ba25)、S01 #93 (head 424de40f8c669c5c9e4f885c0d1b7c85f6b6e346)、UI #94 (head 463db9f9e3f6d1fbbe4bbb258a9d50ddd780feeb)、Batch B #95 (head a46894a83b364cd4255e5d08376c0ce1833efa88)；检查时均 Draft/未合并。
- 已读 AGENTS.md 与 PR #95 docs/batch_b 全部前置契约（README、STORAGE_CONTRACT、MODULE_OWNERSHIP、UI_PARITY、MIGRATION_ACCEPTANCE、START_TASKS、task_manifest）。
- S06 独立 Draft PR: https://github.com/sunsimilarsun/OmniFlow/pull/105 （base main，源码与测试均在独立功能分支）。
- 首轮五个 Kotlin 源码/测试源码最后提交：98af8ce25afebed1c0231db3dbe8b9089f07bb73；首次交接提交：7f1bf5c4400daf92fbb953ae735e3d36b2f7beda；后续交接文档修订与最终实际 HEAD 以 PR #105 为准。
- 真实静态核对：GitHub 回读 6 个目标文件、15/15 条源结构断言符合预期、18 条 JUnit @Test **仅源码**；没有运行 Android/Kotlin 测试。
- 历史基线不是自动通过证据。

## 1. G0 — 源事实审计

1. BrowserBookmarkStore.kt: SharedPreferences omniflow_browser_bookmarks_v1，只存 URL/title，最多 300 条；不存在旧 ID、folder、tags。当前仍是 bookmark 业务权威。
2. BrowserSitePreferences.kt: 独立的过滤关闭网站列表 omniflow_browser_site_settings_b2；BrowserUserScriptStore 是 omniflow_browser_user_scripts_b08/state_v1，已有 id/backup/disabledHosts、版本和强制同步提交。
3. BrowserContentScripts.kt: B08 UserScriptRules/Import/Export/Injection 已存在；当前 @grant 仅 GM_addStyle / GM_info，默认不执行 iframe，运行时强制 HTTPS；@require/@connect 等明确不支持。禁止重建第二套注入器。
4. BrowserSubscriptionManager.kt: 订阅元数据本地存储与原始订阅内容/编译缓存是不同角色；运行时更新/网络抓取仍由原 manager 唯一负责。
5. BrowserActivity.kt 及 host bootstrap 为共管路径；本分支不修改。原 UI 本地导入/导出仍是旧 B08 流程，不能误以为已接新的 B1 codec。
6. 旧用户数据未读取、更改、迁移、删除或清空；S00 SAF Workspace 尚未冻结通用写入及外部编辑 CAS。

## 2. G1 — 本轮新增独立源码

| 文件 | 已提供、待运行验收的功能 |
| --- | --- |
| native/android/BrowserOpenDataBookmarks.kt | bounded Netscape bookmarks.html 编解码/预检：原 ID 与便携 ID、title/url/folder/order/tags、Unicode IDN、HTML entity 和输出转义；拒绝非 HTTP(S)、userinfo、敏感 query、主动 HTML、损坏/重复/旧收藏冲突；无自动同名覆盖 |
| native/android/BrowserOpenDataScripts.kt | 复用 B08 Imported/Entry/Export，按现有 @grant/@match/@exclude/@run-at/@noframes 范围校验；源文件哈希、同 ID/namespace+name 冲突、未知 meta/GM 拒绝；恢复候选始终 enabled=false / PENDING_REVIEW、需信任和站点权限的显式复审 |
| native/android/BrowserOpenDataFilters.kt | Browser/filters/config.json (subscriptions、过滤例外站点与脚本关闭站点) 与 user-rules.txt 的白名单 codec/预检；只有用户配置，绝不带入下载订阅副本、Provider 编译结果、更新时间/统计、浏览器会话 |
| native/android/BrowserOpenDataChanges.kt | 文件不存在/SAF 撤权/外部编辑哈希冲突、显式删除确认与 tombstone intent DTO；全部 canWrite=false，只是预检，不冒充 SAF 事务 |
| native/android/test/BrowserOpenDataTest.kt | HTML/XSS、unsafe URL、实体、目录/tag 顺序/ID、重复、IDN、格式损坏、外部冲突，B08 meta/GM、HTTPS/frame、默认禁用、敏感字串、Filter JSON/规则、授权撤销及 tombstone 测试源码 |

说明：
- 逻辑用户文件目标为 Browser/bookmarks.html、Browser/userscripts/*.user.js、Browser/filters/config.json、Browser/filters/local/<subscription-id>.txt（v1 单文件仅入站升级）；实际可见目录与 SAF 写入必须由 S00 完成和 B10 接线。
- 对旧 URL/title 书签 ID 采用基于原 URL 的 deterministic UUID，原有目录/标签本就不存在，不能假称无损恢复不存在的旧字段。后续 URL 改动必须保留已赋的 stable ID，不应再用 URL 重算。
- 对已有脚本 ID，B2 必须建立经 S00 验证的独立 fileName -> B08 ID 映射/manifest；不能以 .user.js 文件名、SAF documentId 或 hash 覆盖旧 ID。恢复脚本全部待复审、默认停用。
- BrowserOpenDataBookmarks.revisionMatches / BrowserOpenDataChanges.inspect 只校验当前读到的哈希，不等于 Provider 级原子 CAS；不依赖时间戳选择版本。
- 脚本敏感字面量扫描是保守启发式，不可当作检测所有秘密的证明。必须在 UI 显示源代码与导出范围、默认关闭，敏感数据需以 S00/S03 白名单二次审计。任意受信任脚本仍可读取其匹配页面 DOM，用户启用前要清楚显示风险。
- HTML 支持常见 Netscape DL/H3/A 子集，而非浏览器 HTML/DOM 任意格式；超出范围返回错误、保留原文件。
- Filter 的 config.json 是一个**逻辑配置文件**，内部字段严格区分过滤例外与脚本关闭站点；不创建另一套 Browser source dock showSourceLabels 偏好。该开关唯一 owner 为 S05-R，Browser 是 B10 阶段的只读消费者。

## 3. G2–G5 验收状态

| Gate | 当前状态 | 证据/未完成项 |
| --- | --- | --- |
| G0 源事实 | INSPECTED | 本轮通过 GitHub 读取当前主线 B08 相关实现与约束 |
| G1 业务编解码 | SOURCE_COMMITTED / UNEXECUTED | 独立 Kotlin codec + 回归测试源码已提交；尚无 Kotlin/Gradle 真实编译 |
| G2 SAF staging | BLOCKED | 等待 S00 P0 provider capability / file writer freeze |
| G3 authority | LEGACY_AUTHORITY | 旧 SharedPreferences 仍是唯一线上业务权威，无文件 cutover、无旧 writer freeze |
| G4 App UI / Router-Browser | NOT_CONNECTED | B10 才能串行改 BrowserActivity、Search dock 与共享导航 |
| G5 JUnit/Flutter/APK/设备 | NOT RUN | 根据用户决定，待 S00–S09/B10 代码完成后集中验收 |

本阶段绝不报告“存储已迁移”或“脚本已从开放文件恢复”。源文件还未纳入生成 Android Host 的显式复制列表，不能把源码存在作为编译通过证据。

## 4. 共享文件的最小集成需求（交 B10，禁止 S06 私改）

1. scripts/bootstrap.sh 与 scripts/bootstrap.ps1 的 Android Kotlin 主源码复制列表增加 **七个**新的 BrowserOpenData*.kt；测试复制列表增加 BrowserOpenDataTest.kt 与 BrowserOpenDataB1ContractTest.kt。若有新的 Host 同步脚本/构建矩阵，须同步；不新增依赖或浏览器执行引擎。
2. B10 在 BrowserActivity 用户主动点击导入/导出入口时调用预检，展示 ready/unchanged/conflict/fatalError、源文件完整 SHA-256；用户修改后重读并比较 hash。已有书签/脚本 Store 的写入/启用操作必须在用户明确确认、权限审查后才发生。
3. SAF/外部编辑与 tombstone 真正的持久写入由 S00 接口提供，所有错误状态保留用户草稿及旧 SharedPreferences/数据。不得在启动时扫描完整 Browser 目录或初始化 WebView/SAF。
4. 来自 S05-R 的 showSourceLabels 应仅作只读输入；Browser 不得另建同名 key，也不得把此偏好写进 Browser/filters/config.json。
5. 脚本站点信任、grant 展示与启用操作沿用 B08 setEnabled/siteEnabled 流程，不能把预览 PENDING_REVIEW 当作启用许可。下载规则的 Provider 缓存要能失效重建，不迁入备份。
6. B2 全量迁移前实现旧 SharedPreferences 一致性快照、每条 ID/来源/哈希清单、可重入重启回读、逐条对账，失败保留旧源与目标候选；不允许 destructive migration。

## 5. 风险 / 已知缺口

- **未编译/未运行**：Kotlin/JUnit、Android Gradle、Flutter/Dart、APK、真机 SAF/WebView、外部文件并发与恢复均 NOT RUN，静态文件存在检查不等于测试成功。
- 旧 bookmarks URL/title 没有 ID，deterministic UUID 只是 B1 迁移建议，外部改 URL/多个相同 URL 时必须冲突审查，不能静默合并。
- XML/HTML 浏览器格式有差异；导入只支持安全 Netscape 子集，其他数据返回预检失败。不使用 HTML WebView 渲染。
- UTF-8 与非标准 Providers/文件编辑并发的物理行为没有设备证据；fileSha256 相等不是跨进程写锁。
- filter config 不包括远端实际下载后的规则文本和历史缓存；有无法表示的自定义订阅状态时应报告 PARTIAL，不能声明 full export。
- 本地 TXT 过滤规则兼容既有单文件 32 MiB 上限，旧订阅缓存最多 32 MiB，不允许把缓存当本地规则绕过预算。
- 导入脚本需要同时审查权限、目标站点、源代码和启停权限；B08 原版本部分授权行为及 SPA 导航风险需在 G5 真机复核。
- 外部编辑的标签/目录/站点命名边界及 Provider 不支持场景均需测试。导入/导出前必须保护 URL query 和 JS 中的敏感字段。

## 6. 下一轮第一步

**S06 B1 后续 / B2 前置**：核查本 PR 源码 diff 与 Kotlin/JVM 类型诊断（测试集中执行前只做可行静态检查），待 S00 公布实际 Workspace SAF writer/manifest 契约后，设计 Browser 业务快照与 fileName -> stable ID manifest；然后由 B10 串行注册 host 编译清单与实际 Browser 导入/导出入口。只在模块所有权允许且有证据时扩展，不修改其他线程 PR。

交付纪律：此 PR 保持 Draft；无 Kotlin/JUnit/Flutter/Gradle/设备日志不得写 PASS；PR 和本文件保存实际 HEAD、基线、受保护路径、失败语义、后续负责人。

---

## 7. B1 第二轮补齐与 S00 对接（2026-10-28）

本节更新并覆盖以上首轮旧的文件格式/限制描述。已重新核对远端 main ad958d2057d249be4ba738ac8f72ac4609b65bfb、AGENTS.md、本 S06 PR #105、S00 PR #92（当时 HEAD 1a673d93d9ead43de9cbfed732804cebe72c2a65）、Batch B PR #95 的全部前置契约及受保护文件所有权表。原分支持续增量更新，不修改主线及其他 PR。S00 已新增外部编辑证据快照，但通用 Provider 级安全写入、稳定主文件与跨进程 CAS 并未冻结。

### 7.1 B1 本轮实际实现

| S06 文件 | 增量功能、数据保留边界 |
| --- | --- |
| BrowserOpenDataBookmarks.kt（修订） | 保留旧 BrowserBookmarkStore 允许的空 title；已有 Netscape HTML 子集、URL/ID、目录/排序/标签与实体安全转义。旧数据只有 URL/title，无原始 UUID 或目录/标签，迁移初次分配确定性 ID，后续 URL 更新不能再重分配 |
| BrowserOpenDataFilters.kt（修订） | config.json schema 2；每一个本地 TXT 订阅独立 ID/title/enabled、local/<subscription-id>.txt 与 SHA-256；拒绝文件缺失、多余、哈希变化、重复 JSON key/字段/不支持 schema；远程 HTTPS URL 合法 query 原文保留，含凭据/签名的 query 拒绝。v1 无 local 直接兼容；v1 仅一份 local 有可信原单文件时可映射升级；v1 多份 local 却只有一份 TXT 时 fail-closed。兼容既有每份 local 最大 32 MiB，禁止当作远程缓存 |
| BrowserOpenDataScripts.kt（修订） | 兼容非 UUID 的旧 B08 scriptId，不用脚本标题命名用户文件；SHA-256(scriptId) 文件名；有效 metadata 复用 B08 UserScriptExport，源头被 exporter 重写时输出 exact 原源码和哈希，交给 sidecar 保留；所有导入候选 enabled=false |
| BrowserOpenDataScriptIndex.kt（新） | Browser/userscripts/index.json schema 1：原始 scriptId、稳定文件名、有效 name/version/matches/excludes/runAt、旧 enabled（只记录不恢复执行）、.user.js 全哈希、必要的 original/<id-hash>.js.txt 原文及全哈希。检查文件集合、ID、metadata、原文/导出文本哈希；恢复只能生成禁用候选，不可自动执行 |
| BrowserOpenDataChanges.kt（修订） | 白名单覆盖书签、脚本索引/.user.js/原文、filter config/local TXT 的受限逻辑路径；撤权、外部编辑、丢失、删除墓碑仅生成失败状态/意图，没有 SAF 写入 |
| BrowserOpenDataStorageContract.kt（新） | 本模块只读的 SourceSnapshot、Entity、DomainFile、FileOperation、StorageReceipt、Audit DTO。严格检查数据完整性、路径/ID 唯一、源版本/哈希、目标哈希、独立读回；禁止空计划和仅凭文件 verified 宣告 file_primary。没有自建文件引擎 |
| BrowserOpenDataBatchPreflight.kt（新） | 接受 BookmarkStore.Entry、B08 Entry、Filter Config、所有本地过滤 TXT 与外部提供的源快照证据，组合完整候选文件及 S00 提交计划；单条失败则阻止全部 staging，候选文件列表对外置空。默认 consistentCaptureConfirmed=false，绝不把 UI 多次 list/read 当原子快照 |
| BrowserOpenDataB1ContractTest.kt（新） | 25 项 Kotlin/JUnit 测试源码：v1/v2/filter 多本地文件、重复键/尾随 JSON/损坏/权限失效、原版非 UUID Script ID、原始 CRLF 恢复、相同名称路径隔离、恶意 GM/凭据、文件篡改、批量快照/回执核对及空计划假成功。另保留 BrowserOpenDataTest.kt 原有 18 项源码 |

现在目标逻辑路径：
- Browser/bookmarks.html；
- Browser/userscripts/index.json、Browser/userscripts/<SHA256(nativeId)>.user.js，必要时 Browser/userscripts/original/<SHA256(nativeId)>.js.txt；
- Browser/filters/config.json、每个本地订阅 Browser/filters/local/<legacy-subscription-UUID>.txt。
旧提案 Browser/filters/user-rules.txt 仅在 v1 且可以证明是唯一 local 项时作为入站升级来源，不作为 v2 可移植单独主文件。用户脚本可见文件与索引必须同批验证，否则部分恢复不可执行。当前未通过 S00 真正写入用户 Documents。

### 7.2 B1 版本与保真门槛

- v1 filter 远程配置：兼容读取、升级为 v2 不改变 ID/title/url/enabled。v1 local 单文件：只有外部源 TXT 完整验证才能以原 ID 迁入 v2；多 local 来源不明拒绝自行关联。v2 local：每份原文 SHA 强绑定 ID 与完整路径，不从编译缓存推断。
- B08 Entry：旧 ID、有效字段、完整 raw source 保留；如 B08 exporter 为生成 .user.js 重写换行/头部，单独原文 sidecar 必须和索引一起导出，否则不得称无损。wasEnabledInLegacy 只作为审查信息，不得触发启用。
- BrowserStore 旧书签没有 ID/folder/tags；新 ID 仅作首迁稳定身份。空 title 必须保留原样；非法 URL/损坏文本直接报告 partial/conflict，不自动修改源数据。
- 旧用户脚本 previous-version rollback backups 当前不纳入可执行配置导出；旧 SharedPreferences 内容保留不删。若用户要求所有历史版本也移植，S03 必须将该项列作 partial，而不是声称完整历史备份。远程 ABP 下载文本/可重建 cache 不随开放设置导出，恢复时须校验网络来源后单独启用。

### 7.3 S00 接口边界：仅为预期 DTO，不是已实现 API

业务快照必须由 S00/B10 在冻结或可核验所有旧 writer 的条件下采集。至少包含 legacy bookmark SharedPreferences、B08 state_v1（原 scriptId、有效 metadata、原文与禁用站点）、网站过滤例外、所有订阅元数据和每份 abp_<id>.txt 本地内容。现有 BrowserSubscriptionManager.summaries() 是异步发布投影，不能与独立 BookmarkStore.list() 组合声称原子一致；应由 owner 提供 source revision/complete/verified capture 凭据，变化时重新预检。

S06 -> S00 请求（FileOperation）：module=browser, nativeId, kind, destinationLogicalPath, fileFormatVersion, expectedSourceRevision, expectedSourceSha256, expectedDestinationSha256, expectedDestinationByteLength, expectedExistingHeadSha256?, expectedProviderIdentity?, allowOverwrite=false。上层 SourceSnapshot 必须含 sourceRevision, sourceSha256, complete, consistentCaptureConfirmed, capturedCount。具体安全 SAF Provider write 方法、immutable staging/commit 事务、grant/跨进程并发能力由 S00 最终 API 冻结，S06 不自行实现。

S00 -> S06/S09 回执（StorageReceipt）：module, nativeId, sourceRevision, sourceHash, destinationLogicalPath, destinationHash, fileFormatVersion, authorityState, checkedAt, lastErrorCode, readBackVerified, writerFrozen, independentlyReopened。未能真正重开文件校验的结果、旧 writer 未冻结、回执没有覆盖所有预期路径，均只能维持 legacy_authority/partial/conflict，不能标成 file_primary。S06 的请求和回执类仅做结构/哈希审计，不证明系统事务已发生。

需明确映射的失败码：SNAPSHOT_NOT_ATOMIC、SOURCE_CHANGED、SOURCE_INCOMPLETE、DUPLICATE_ENTITY/PATH、INVALID_SOURCE_ID、UNSAFE_LOGICAL_PATH、FILE_SET_INCOMPLETE、DESTINATION_HASH_CONFLICT、SAF_PERMISSION_LOST、SAF_UNSUPPORTED、PROVIDER_WRITE_FAILED、EXTERNAL_FILE_EDIT、UNVERIFIED_OR_MISSING_FILE、ACTIVATION_NOT_VERIFIED、TOMBSTONE_PENDING。遇到 S00 未知码应 fail closed，不得吞掉并标记成功。

B2 预期调用：用户主动操作 → 唯一源快照 → BatchPreflight.prepare() 全量预检 → S00 SAF grant/capability + immutable stage → readback 与独立重开 → audit(plan, receipts) → 旧写入冻结、路由/Browser 业务读写切换、重启重建验证后才申请 file_primary；任何阶段失败保留源数据、候选与草稿。B08 脚本还必须逐个查看站点匹配/GM 权限/来源并明确确认，所有恢复默认为禁用。S05-R showSourceLabels 仍是唯一偏好，Browser 只读消费。

### 7.4 真实核查、运行门禁、B2 遗留问题

GitHub 新增/修改文件已回读；本轮执行 18/18 个独立的源码结构断言（并非 Kotlin 解析器），当前两份测试文件合计 43 个 @Test 方法，仅为可执行测试的源码。Kotlin/JUnit、Android Gradle、Flutter、APK、WebView/iframe/SPA、SAF Provider、数据迁移与真机运行均为 NOT RUN，按照统一计划在 S00–S09 与 B10 代码完成后集中执行。

- G0：INSPECTED；G1：SOURCE_COMMITTED，Kotlin 编译 NOT RUN；G2：BLOCKED（S00 通用 Provider port 未冻结）；G3：LEGACY_AUTHORITY；G4：NOT_CONNECTED（B10 共管 UI）；G5：NOT RUN。
- B10 的 Bash 与 PowerShell Android Host 显式复制清单需新增共 7 个 S06 生产源码文件及 2 个测试源码文件。由 B10 串行负责，不在本分支改动构建脚本/Manifest/MainActivity/BrowserActivity/Router。
- S00 应对稳定人类可编辑文件、外部编辑冲突、跨进程并发、grants、撤权、删除墓碑、失败回滚和持久 receipt 给出最终支持矩阵。此前 S00 #92 的外部编辑 evidence snapshot 尚不能替代这些门禁。
- 本地 ABP 最多 5 份、每份可达 32 MiB；B2 必须后台流式读取，控制总内存与超时；目前只有有界字符串 codec，无设备性能证据。
- 对用户脚本的敏感字面量、订阅 URL/query 的安全检查是保守启发式，并非证明没有隐藏凭据；用户可读文件需要导出范围复核、S03 白名单审计及显式授权。不得带出 Cookie、认证 Header、Media3 缓存或其他模块凭据。
- 本次未迁出旧数据、未删除旧库/历史、未改旧 BrowserActivity、未执行网络请求。B08 原有用户脚本引擎、ABP Runtime 及 S05-R 来源栏偏好均复用，未建立第二套执行器或存储 writer。

**下一轮第一步**：S00 Port 冻结后由 B10 审查旧 Browser 各存储的一致性快照捕获，再将本模块的 FileOperation / Receipt 映射到 S00 SAF writer；B10 注册生成 Host 的 7+2 个文件，并串行实现 Browser 导入/导出及审查 UI。没有外部读回和设备测试的本 PR 继续保持 Draft。

**本轮可追溯提交与读回（2026-10-28）**：最后一个 B1 代码/测试提交为 27aee663017958e441cc97496ce04e735d605534；上述本轮交接修订提交为 0d37b6c6d3c1271832d2dd040a31a3efd8cce612。已从 GitHub 回读全部 10 个 S06 文件，18/18 条源结构规则符合预期；另对 9 份 Kotlin 文件进行括号/字符串/注释边界的只读文本配平诊断，9/9 没发现不平衡（均**不是 Kotlin 编译或测试执行**）。最终最新 PR HEAD 请以 PR #105 页面及运行时查询为准；本段再次提交自然会生成更新的 SHA。
