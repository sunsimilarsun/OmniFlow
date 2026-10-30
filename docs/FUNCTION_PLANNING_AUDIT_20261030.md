# OmniFlow 功能规划文档全库盘点与归口审计（2026-10-30）

**文档性质：** 全库资料盘点、功能需求保留清单和过时方案清理建议；不是新功能已实现的证明。  
**审计基线：** main = 44bedd802663dfa4af48752bff594ad051cf113e（Core 14）；另核对仓库当前活跃分支 HEAD。  
**用户最新架构决议：** 九个独立 APK（Search、Browser、Media、Notes、Todo、RSS、AI、Home、Actions），无需必装 Core；独立生命周期与数据，编译期可共享无状态工具/协议，运行时使用 Android 标准 IPC。  
**GitHub Actions：** 未经用户对具体 workflow/commit 的逐次授权，不触发。  
**盘点边界：** 清点 main 全部 Markdown 文档及活动分支中独有的 Markdown 文档；HTML Demo 和 JSON/YAML 只作为辅助原型或机器可读合同，不代表已完成 APK 功能。

## 一、结论（权威关系与处理原则）

1. 当前 main README、ROADMAP、ARCHITECTURE、PRODUCT_IMPLEMENTATION_PLAN 仍将 Core + 签名 ZIP 当作正式交付路线。**这与 2026-10-30 的九独立 APK 决议相冲突。**不能以旧路线派发新任务。
2. 九独立 APK 的设计源目前在 architecture/independent-apps-v1-20261030 分支，Search 15 功能域规格位于 docs/search-product-spec-v1-20261030 分支，两者**尚未合入 main，尚未构建新架构 APK**。
3. 旧文档中关于功能行为、UI、运行可靠性、用户权限和安全的要求可保留；但“同一 APK”、Core 宿主、ZIP、Split、工作区桥和跨模块直接 import 等交付手段必须重新设计。
4. 旧业务数据全部放弃，不进行原 Room/SQLite 迁移；**不代表允许删除旧文件或放弃新数据的文件安全**。原子写入、外部编辑冲突、撤权、备份恢复属于可继承的约束。
5. 邮箱产品已在 R00 取消。Gmail/Outlook OAuth、收件、发送等历史文档不得恢复为开发任务。
6. v0.12 功能对照 71 项、v0.17.1 产品/UI 原型是保留完整用户功能需求的主要查漏来源。演示数据不能被当作 Android 功能。
7. 实际代码存在与否、是否在 main、是否已构建、是否在真机验证，必须独立判断。文档或 PR 声称“已实现”不能自动继承到九 APK。

## 二、建议的文档权威顺序

| 层级 | 文档/依据 | 使用方式 |
|---|---|---|
| T0 用户最新产品决策 | 九独立 APK、放弃旧数据、GitHub Actions 逐次批准 | 决定方向，优先于历史规划 |
| T1 当前架构目标 | [九 APK 架构规范](https://github.com/sunsimilarsun/OmniFlow/blob/83263c542c9062137a197d445fd8c12ad668d7a8/docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md) | 新包名、IPC、业务所有权；目前设计稿 |
| T1 当前 Search 产品设计 | [Search 功能规格 v1.0-rc1](https://github.com/sunsimilarsun/OmniFlow/blob/465a37d75edd9e8d5123c8622d6ffaf92a7d1d9c/docs/SEARCH_PRODUCT_SPEC_V1_20261030.md) | Search 产品功能边界与 15 功能域；待评审 |
| T2 产品功能来源 | [v0.12 的 71 项清单](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/DEMO_V012_FEATURE_PARITY.md)；[v0.17.1 产品原型说明](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/product/OMNIFLOW_PRODUCT_AND_UI_DEMO_V0.17.1.md) | 查漏、功能验收目标、UI 取舍 |
| T3 专项设计 | Browser/Media/Info/AI/Home/Notes/Storage 等历史规格 | 提取领域规则，重写独立 APK 交付边界 |
| T4 技术交接和旧架构 | B10、S00–S09、R0–R5、ZIP/Split、dev_handoffs | 追踪真实代码与既有测试，不再作为新产品计划 |
| 实现事实 | 目标分支的源码、测试、构建 SHA、设备记录 | 判定真正完成程度；不可由计划推断 |

**注意：** 本审计不直接重写 README、ROADMAP、ARCHITECTURE，不搬移/删除旧文档。用户确认归口方案后再更新主线文档。

## 三、九个 APK 的功能需求归口

| 应用 | 必须保留的主要功能 | 优先规划来源 | 主要需要删除的旧依赖 |
|---|---|---|---|
| **Search** | 原生玻璃搜索、应用名称/包名/拼音、快捷方式与手动入口、联系人/日程、引擎 CRUD、来源 Dock、URL 与应用内搜索、多关键词、系统设置/计算、统一排序、扫码、屏幕 OCR、Notes/Todo/RSS 授权查询、历史 | Search 新规格；SEARCH_SURFACE；R3_NATIVE_SEARCH_CHINESE_PLAN；D12-001~012 | Core Launcher/Flutter Settings 宿主、ZIP 模块中心、OptionalFeaturePorts |
| **Browser** | WebView、多标签/历史/书签、地址栏、手势、网页净化与阅读、Adblock 订阅/站点例外、用户脚本、网页媒体发现、网页分享至 Notes、可选 Media 交接 | NATIVE_BROWSER_B1/B2/B21；B08_BROWSER_USERSCRIPTS；D12-013~022 | Core BrowserHostActivity、Browser ZIP ABI、直接引用 Media/Notes |
| **Media** | 独立 Media3 播放、全屏/倍速/进度、音频后台 MediaSession、PiP、播放列表、缓存、持久下载/恢复、下载管理、去重、严格离线、HLS/DASH、安全请求头、容量保护 | OMNIFLOW_MEDIA_DELIVERY_SPEC；MEDIA_B3/B4/B41/B42；MEDIA_A2；D12-023~029 | Browser 进程常驻、Core Media 服务声明、ZIP 媒体 ClassLoader |
| **Notes** | Markdown 创建/编辑/搜索、标签/分类/置顶/归档、文件优先、网页/文章摘录与来源、引用、用户文件导入导出、外部编辑冲突、备份恢复、只读搜索 Provider | v0.17.1 产品说明；B05 与 S01/S02/S00；F0/F1 新文件笔记；D12-043~046 | Room 旧内容权威、旧内容迁移、Core DocumentsWorkspaceBridge |
| **Todo** | 多清单、子任务、优先级、标签、无日期任务、重复规则、时区、提醒、搜索、JSON/ICS、可选 Home 摘要、公开查询 | v0.17.1 产品说明；S04 Todo/Calendar 交接 | Core MainActivity/TodoBridge 依赖、ZIP 宿主 |
| **RSS** | RSS/Atom 订阅、文件夹、过滤、批量已读、OPML、文章打开/Reader、信息源/卡片、受限 HTTPS JSON、指标抽取、缓存和按需刷新 | INFO_CARDS_MVP；INFO_SOURCES_CODEX_DESIGN；INFO_CENTER_MAIL_RSS_HOME 的 RSS 部分；D12-030~042 | 邮箱账户/OAuth、Core InfoHub/ZIP 宿主 |
| **AI** | 多模型兼容 API、流式会话、模型凭据、历史/草稿、停止与重试、上下文选择与隐私预览、摘要/翻译/可追溯来源、与 Actions 的明确交接 | B07_AI_CHAT_MVP；B07_TRACEABLE_CONTENT；v0.17.1；D12-047~052 | Core RouterAiDraftBridge、Core FlutterEngine、AI ZIP 双套运行时 |
| **Home** | 独立 Launcher、桌面多页/网格/图标、Widgets、手势、时钟、RSS/Todo/Notes 信息投影、默认 HOME 角色可选 | HOME_H0；BATCH04_HOME；B06；D12-058~064 | Core HOME 宿主、Core 私有存储和运行时注册 |
| **Actions** | 独立动作中心、不依赖 AI、动作草稿、参数/权限审阅、用户确认、白名单执行、幂等回执、运行历史、失败恢复 | B09_CONTEXT_ACTIONS_R1；v0.17.1；D12-010/011/050/051 | Core ActionBridge/HostedModuleEntry、AI 作为必装前置 |

### 跨域通用需求归口

| 功能族 | 新归属规则 |
|---|---|
| 数据备份恢复 | 每个 App 是其数据所有者；可复用无状态数据格式与校验库，但没有第十个常驻 Storage 宿主 |
| Storage Manager / S09 | 它是文件管理 UI/状态能力，不自动等于第十个 APK。优先在 Notes 文件管理与每个 App 自己的设置中落地，跨 App 文件操作需用户明确授权 |
| 全局任务中心 | 不新建跨 App 业务数据库。各 App 自有任务、通知和回执，统一观察面板仅消费有限只读投影（后续） |
| 主题/UI Tokens | 可编译期共享颜色/尺寸规范，不共享运行时 SharedPreferences；各 App 自己持久化偏好 |
| 应用图标/Shortcut | Search 为搜索索引所有者；Home 为桌面布局所有者；共用无状态匹配方法可以，不能共用应用业务服务 |
| API/凭据 | 各 App 自己拥有私有密钥和账户；不能建立万能凭据库或将邮件 OAuth 恢复 |
| GitHub Actions/Release | 属于仓库工程治理，不属于 Actions APK；所有工作流逐次明确授权 |

## 四、优先解决的文档冲突

| 冲突编号 | 当前仓库中相互冲突的说法 | 新方向的裁决 |
|---|---|---|
| C-01 | OMNIFLOW_MASTER_DESIGN 强调单 APK；README/ROADMAP/ARCHITECTURE 使用 Core+ZIP；另有 Split 技术文档 | 全部归历史；最新九独立 APK 为开发目标 |
| C-02 | PRODUCT_IMPLEMENTATION_PLAN 指定 Core 模块中心和 ZIP 交付 | 保留九业务功能和用户流程，替换安装/生命周期方案 |
| C-03 | Batch B 大量 Room→文件的迁移验收；FRESH_DATA_DECISION 放弃历史数据 | 取消旧数据迁移；保留新数据的 SAF/冲突/备份安全约束 |
| C-04 | Mail OAuth/Send 文档仍有完整实现路线；R00 邮箱退出 | 邮箱取消；不加入九 APP |
| C-05 | v0.17.1 所谓跨模块共享 Search 外观偏好 | 九 APK 只共享编译期 tokens；运行时独立设置或显式同步合同 |
| C-06 | Todo/Notes/RSS 通过 OptionalFeaturePorts 或同进程 Bridge 搜索 | 改为权限受控的跨 APK IPC，不拷贝业务存储 |
| C-07 | Media 在 Browser 中播放/下载并共享缓存 | Browser 只发现媒体，Media 独立拥有播放、下载、缓存与后台服务 |
| C-08 | D12-055/056 旧 Core 模块启停、插件安装 | 不再开发 ZIP 模块中心；独立 App 的安装/卸载由 Android 系统管理 |
| C-09 | Search 的系统快捷方式被描述为普遍可用 | 受 LauncherApps Shortcut Host 资格约束；无资格时使用手动配置入口 |
| C-10 | UI Demo 的演示成功/示例数据与生产功能混列 | 原型仅为交互设计；真实状态以实际 Android 测试为准 |
| C-11 | Search 默认联系人/日程范围开关与权限状态在不同版本的默认值不一致 | 在独立 Search 的设置规格中明确“默认是否查询”和“首次权限申请”两个独立状态 |
| C-12 | INFO_SOURCES_CODEX_DESIGN 把 Codex 额度列为候选能力 | 官方授权/额度 API 未核实时只能保留研究项，不能承诺可用 |

## 五、建议的文档重组（本轮仅建议，不实际搬动）

- docs/product/VISION.md：九 App 的产品愿景和用户工作流。
- docs/architecture/INDEPENDENT_APPS_V1.md：唯一当前架构及 IPC 入口。
- docs/specs/SEARCH.md、BROWSER.md、MEDIA.md、NOTES.md、TODO.md、RSS.md、AI.md、HOME.md、ACTIONS.md：九份独立功能规格。
- docs/backlog/FUNCTIONAL_PARITY.md：从 D12-001~071 和 v0.17.1 产品说明逐条归口、补充新功能、标注优先级与证据。
- docs/engineering/：编译、设备验收、签名、Actions 授权和安全规则。
- docs/history/：旧 Core/ZIP/Split、旧邮件、B10/Rx/Sxx 交接和旧数据迁移证据；原文件可先保留路径，只加历史标记。

**避免一次性全量搬目录**：先建立索引和九份正式规格，再以重定向索引/历史头信息标识旧文档；下一轮确认没有脚本/测试依赖旧路径后才迁移。

## 六、执行优先级

1. 先确认九独立 APK 架构和 Search v1.0 产品规格，解除 main 旧 ZIP-only 文档的事实矛盾。
2. 建立九 App 需求台账，每一需求记录来源文档、对应源码、缺口、验收和 owner。
3. Search 独立 APK P0：原生搜索 UI、应用/快捷入口、联系人日程、引擎、来源、分词排序、配置。
4. Search P1：公开应用内搜索、Notes/Todo/RSS IPC、扫码。
5. 后续逐 App 形成独立构建与验收，不再从旧 Core+ZIP 计划直接派工。
6. OCR、屏幕多级选择、Codex 额度研究等按正式优先级推进，不能阻塞基础 Search 首发。

## 七、审计方法与阅读边界

- **全量枚举**：读取 main 的 Git Tree，逐路径列出所有 Markdown 文件；按目录和文件名分类以确保无遗漏。
- **内容核查**：重点阅读了现行 README、ROADMAP、ARCHITECTURE、PRODUCT_IMPLEMENTATION_PLAN、PRD、v0.12 71 项清单、v0.17.1 产品原型说明，以及 Search、Browser、Media、Notes、Todo、RSS、AI、Home、Actions、Batch B/S00 等关键文件。其他文件若标注为“归档/交接”，仅表示其使用目的，不等于逐段复核其全部代码和测试事实。
- **分支盘点**：对当前仓库列出的活跃分支 HEAD 与 main Tree 对比，提取仅存在于分支中的新增 Markdown 路径。
- **HTML/结构化文档**：main 有 2 份 HTML 原型；docs/batch_b/task_manifest.v1.json、modules/catalog.json、modules/source_owners.json 属机器可读合同/旧任务快照，另列为关联材料。Core 14 资料所指 v0.18.3 HTML 未在此 main 的文件树中发现，不能视为已入库。
- 本报告的“现行”是产品路线，不是 GitHub main 已采用该架构的代码状态。


## 附录 A：main 全量 Markdown 文档索引（153 份）

此表完整列出 main 的 Markdown 路径。**“分类”用于资料检索，不代表当前代码实现状态或全文审计结论。**

| 编号 | 文档 | 资料归类 | 处理口径 |
|---:|---|---|---|
| 1 | [AGENTS.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/AGENTS.md) | 治理/构建/发布 | 按功能域审阅后迁入新规格 |
| 2 | [CHANGELOG.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/CHANGELOG.md) | 产品总体/旧路线 | 按功能域审阅后迁入新规格 |
| 3 | [docs/ACCEPTANCE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ACCEPTANCE.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 4 | [docs/ACTIONS_STORAGE_POLICY_20261022.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ACTIONS_STORAGE_POLICY_20261022.md) | 治理/构建/发布 | 按功能域审阅后迁入新规格 |
| 5 | [docs/ALL_ACTIVE_FEATURES_MERGE_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ALL_ACTIVE_FEATURES_MERGE_20261027.md) | 产品总体/旧路线 | 按功能域审阅后迁入新规格 |
| 6 | [docs/API_SPEC.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/API_SPEC.md) | 其他参考 | 按功能域审阅后迁入新规格 |
| 7 | [docs/ARCHITECTURE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ARCHITECTURE.md) | 产品总体/旧路线 | 旧路线，不再直接派工 |
| 8 | [docs/B05_01B_CONTENT_BRIDGE_V1.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B05_01B_CONTENT_BRIDGE_V1.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 9 | [docs/B05_01B_EXECUTION_TASK_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B05_01B_EXECUTION_TASK_20261026.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 10 | [docs/B05_CAPTURE_SEARCH_R1_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B05_CAPTURE_SEARCH_R1_20261027.md) | Search/Router | 按功能域审阅后迁入新规格 |
| 11 | [docs/B05_CAPTURE_SEARCH_R2_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B05_CAPTURE_SEARCH_R2_20261027.md) | Search/Router | 按功能域审阅后迁入新规格 |
| 12 | [docs/B05_CONTENT_HOST_SYNC_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B05_CONTENT_HOST_SYNC_20261026.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 13 | [docs/B05_CONTENT_UI_CAPTURE_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B05_CONTENT_UI_CAPTURE_20261027.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 14 | [docs/B06_UNIFIED_HOME_CONTINUATION_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B06_UNIFIED_HOME_CONTINUATION_20261027.md) | Home | 按功能域审阅后迁入新规格 |
| 15 | [docs/B07_AI_CHAT_MVP_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B07_AI_CHAT_MVP_20261027.md) | AI | 保留功能行为，重审 App 边界 |
| 16 | [docs/B07_TRACEABLE_CONTENT_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B07_TRACEABLE_CONTENT_20261027.md) | Notes/内容与采集 | 保留功能行为，重审 App 边界 |
| 17 | [docs/B08_BROWSER_USERSCRIPTS_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B08_BROWSER_USERSCRIPTS_20261027.md) | Browser | 保留功能行为，重审 App 边界 |
| 18 | [docs/B09_CONTEXT_ACTIONS_R1_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B09_CONTEXT_ACTIONS_R1_20261027.md) | Actions | 保留功能行为，重审 App 边界 |
| 19 | [docs/B10_B2_INTEGRATION_AND_TESTING_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B10_B2_INTEGRATION_AND_TESTING_20261028.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 20 | [docs/B10_FIRST_FUNCTIONAL_SLICES_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B10_FIRST_FUNCTIONAL_SLICES_20261028.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 21 | [docs/B10_NEXT_FUNCTIONAL_SLICES_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B10_NEXT_FUNCTIONAL_SLICES_20261028.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 22 | [docs/B10_SYSTEM_AUDIT_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/B10_SYSTEM_AUDIT_20261028.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 23 | [docs/batch_b/FRESH_DATA_DECISION_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/FRESH_DATA_DECISION_20261028.md) | 数据存储与迁移 | 保留新数据安全，旧迁移停用 |
| 24 | [docs/batch_b/MIGRATION_ACCEPTANCE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/MIGRATION_ACCEPTANCE.md) | 数据存储与迁移 | 保留新数据安全，旧迁移停用 |
| 25 | [docs/batch_b/MODULE_OWNERSHIP.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/MODULE_OWNERSHIP.md) | 数据存储与迁移 | 保留新数据安全，旧迁移停用 |
| 26 | [docs/batch_b/README.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/README.md) | 数据存储与迁移 | 保留新数据安全，旧迁移停用 |
| 27 | [docs/batch_b/START_TASKS.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/START_TASKS.md) | 数据存储与迁移 | 保留新数据安全，旧迁移停用 |
| 28 | [docs/batch_b/STORAGE_CONTRACT.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/STORAGE_CONTRACT.md) | 数据存储与迁移 | 保留新数据安全，旧迁移停用 |
| 29 | [docs/batch_b/UI_PARITY_v0171.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/UI_PARITY_v0171.md) | 数据存储与迁移 | 保留新数据安全，旧迁移停用 |
| 30 | [docs/BATCH01_ROUTER_WORKSPACE_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BATCH01_ROUTER_WORKSPACE_20261026.md) | Search/Router | 按功能域审阅后迁入新规格 |
| 31 | [docs/BATCH02_V012_ALIGNMENT_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BATCH02_V012_ALIGNMENT_20261026.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 32 | [docs/BATCH03_04_INTEGRATION_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BATCH03_04_INTEGRATION_20261026.md) | Media | 按功能域审阅后迁入新规格 |
| 33 | [docs/BATCH03_PLAYER_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BATCH03_PLAYER_20261026.md) | Media | 按功能域审阅后迁入新规格 |
| 34 | [docs/BATCH04_HOME_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BATCH04_HOME_20261026.md) | Home | 保留功能行为，重审 App 边界 |
| 35 | [docs/BATCH05_CONTENT_CONTRACT_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BATCH05_CONTENT_CONTRACT_20261026.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 36 | [docs/BRANCH_CONSOLIDATION_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BRANCH_CONSOLIDATION_20261026.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 37 | [docs/BROWSER_SPLIT_INSTALL_P0_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/BROWSER_SPLIT_INSTALL_P0_20261029.md) | Browser | 旧架构事实，接口需重审 |
| 38 | [docs/COLD_FIRST_FRAME_P06.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/COLD_FIRST_FRAME_P06.md) | Search/Router | 按功能域审阅后迁入新规格 |
| 39 | [docs/COMMUNICATIONS_MAIL_RSS_20261025.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/COMMUNICATIONS_MAIL_RSS_20261025.md) | 已取消邮箱 | 邮箱方向取消 |
| 40 | [docs/CORE_BASELINE_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/CORE_BASELINE_20261029.md) | 旧模块架构 | 按功能域审阅后迁入新规格 |
| 41 | [docs/CORE_BROWSER_COMPATIBILITY_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/CORE_BROWSER_COMPATIBILITY_20261029.md) | Browser | 按功能域审阅后迁入新规格 |
| 42 | [docs/CURRENT_STATUS_20261022.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/CURRENT_STATUS_20261022.md) | 其他参考 | 按功能域审阅后迁入新规格 |
| 43 | [docs/DEMO_V012_FEATURE_PARITY.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/DEMO_V012_FEATURE_PARITY.md) | 产品总体/旧路线 | 功能查漏/UI 参考，非实现证据 |
| 44 | [docs/dev_handoffs/00_integration.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/00_integration.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 45 | [docs/dev_handoffs/01_b05_inbox_search.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/01_b05_inbox_search.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 46 | [docs/dev_handoffs/02_b08_userscripts.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/02_b08_userscripts.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 47 | [docs/dev_handoffs/03_b09_context_actions.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/03_b09_context_actions.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 48 | [docs/dev_handoffs/04_b07_trace.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/04_b07_trace.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 49 | [docs/dev_handoffs/05_media_background.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/05_media_background.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 50 | [docs/dev_handoffs/06_b06_infohub.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/06_b06_infohub.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 51 | [docs/dev_handoffs/07_b11_resume.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/07_b11_resume.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 52 | [docs/dev_handoffs/08_b10_packs.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/08_b10_packs.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 53 | [docs/dev_handoffs/09_backup_restore.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/09_backup_restore.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 54 | [docs/dev_handoffs/11_native_app_search.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/11_native_app_search.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 55 | [docs/dev_handoffs/12_r3_ai_drafts.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/12_r3_ai_drafts.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 56 | [docs/dev_handoffs/12_r3_local_unified_search.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/12_r3_local_unified_search.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 57 | [docs/dev_handoffs/12_v016_memos_markdown.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/12_v016_memos_markdown.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 58 | [docs/dev_handoffs/13_r3_home_tasks_integration.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/13_r3_home_tasks_integration.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 59 | [docs/dev_handoffs/13_v016_notes_list_archive.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/13_v016_notes_list_archive.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 60 | [docs/dev_handoffs/14_r3_documents_storage.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/14_r3_documents_storage.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 61 | [docs/dev_handoffs/15_r3_integration.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/15_r3_integration.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 62 | [docs/dev_handoffs/16_s00_open_file_storage.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/16_s00_open_file_storage.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 63 | [docs/dev_handoffs/17_s01_markdown_catalog.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/17_s01_markdown_catalog.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 64 | [docs/dev_handoffs/18_batch_b_preflight.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/18_batch_b_preflight.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 65 | [docs/dev_handoffs/19_s02_articles_excerpts.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/19_s02_articles_excerpts.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 66 | [docs/dev_handoffs/20_s04_todo_calendar.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/20_s04_todo_calendar.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 67 | [docs/dev_handoffs/21_s05r_router_search.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/21_s05r_router_search.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 68 | [docs/dev_handoffs/22_s05i_info_rss.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/22_s05i_info_rss.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 69 | [docs/dev_handoffs/23_s06_browser_open_data.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/23_s06_browser_open_data.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 70 | [docs/dev_handoffs/24_s07_ai_workflows.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/24_s07_ai_workflows.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 71 | [docs/dev_handoffs/25_s08h_home_layout.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/25_s08h_home_layout.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 72 | [docs/dev_handoffs/25_s08m_media.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/25_s08m_media.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 73 | [docs/dev_handoffs/26_s00_recovery_ui.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/26_s00_recovery_ui.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 74 | [docs/dev_handoffs/27_b10_source_dock_labels.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/27_b10_source_dock_labels.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 75 | [docs/dev_handoffs/27_s09_storage_manager.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/27_s09_storage_manager.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 76 | [docs/dev_handoffs/28_b10_router_ai_entry.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/28_b10_router_ai_entry.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 77 | [docs/dev_handoffs/INDEX.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/dev_handoffs/INDEX.md) | 历史交接与分支记录 | 实现交接，核实源码后继承 |
| 78 | [docs/F0_F1_FRESH_PRIMARY_NOTES_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/F0_F1_FRESH_PRIMARY_NOTES_20261028.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 79 | [docs/F0_LEGACY_DATA_ENTRY_RETIREMENT_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/F0_LEGACY_DATA_ENTRY_RETIREMENT_20261028.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 80 | [docs/FINAL_ACCEPTANCE_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/FINAL_ACCEPTANCE_20261026.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 81 | [docs/FINAL_BRANCH_AUDIT_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/FINAL_BRANCH_AUDIT_20261026.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 82 | [docs/GENERAL_MODULE_INSTALLER_M3_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/GENERAL_MODULE_INSTALLER_M3_20261029.md) | 旧模块架构 | 按功能域审阅后迁入新规格 |
| 83 | [docs/GITHUB_DELIVERY_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/GITHUB_DELIVERY_20261026.md) | 治理/构建/发布 | 按功能域审阅后迁入新规格 |
| 84 | [docs/HIKERVIEW_SNIFF_REFERENCE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/HIKERVIEW_SNIFF_REFERENCE.md) | Browser | 按功能域审阅后迁入新规格 |
| 85 | [docs/history/README_PRE_CONSOLIDATION_20261022.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/history/README_PRE_CONSOLIDATION_20261022.md) | 历史存档 | 历史，不作为现行需求 |
| 86 | [docs/history/ROADMAP_PRE_CONSOLIDATION_20261022.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/history/ROADMAP_PRE_CONSOLIDATION_20261022.md) | 历史存档 | 历史，不作为现行需求 |
| 87 | [docs/HOME_H0_20261025.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/HOME_H0_20261025.md) | Home | 按功能域审阅后迁入新规格 |
| 88 | [docs/HOST_REFACTOR_P0.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/HOST_REFACTOR_P0.md) | 旧模块架构 | 按功能域审阅后迁入新规格 |
| 89 | [docs/INDEPENDENT_MODULE_BUILD_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/INDEPENDENT_MODULE_BUILD_20261029.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 90 | [docs/INFO_CARDS_MVP_20261025.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/INFO_CARDS_MVP_20261025.md) | RSS/信息卡 | 按功能域审阅后迁入新规格 |
| 91 | [docs/INFO_CENTER_MAIL_RSS_HOME_20261025.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/INFO_CENTER_MAIL_RSS_HOME_20261025.md) | 已取消邮箱 | 邮箱方向取消 |
| 92 | [docs/INFO_SOURCES_CODEX_DESIGN_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/INFO_SOURCES_CODEX_DESIGN_20261026.md) | RSS/信息卡 | 按功能域审阅后迁入新规格 |
| 93 | [docs/LOCAL_BUILD_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/LOCAL_BUILD_20261027.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 94 | [docs/LOCAL_DYNAMIC_SPLIT_BUILD_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/LOCAL_DYNAMIC_SPLIT_BUILD_20261029.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 95 | [docs/MAIL_OAUTH_SETUP_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MAIL_OAUTH_SETUP_20261026.md) | 已取消邮箱 | 邮箱方向取消 |
| 96 | [docs/MAIL_SEND_MVP_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MAIL_SEND_MVP_20261026.md) | 已取消邮箱 | 邮箱方向取消 |
| 97 | [docs/MAINLINE_INTEGRATION_20261021.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MAINLINE_INTEGRATION_20261021.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 98 | [docs/MEDIA_A2_BACKGROUND_SESSION_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_A2_BACKGROUND_SESSION_20261027.md) | Media | 保留功能行为，重审 App 边界 |
| 99 | [docs/MEDIA_B3_MINIMAL.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B3_MINIMAL.md) | Media | 保留功能行为，重审 App 边界 |
| 100 | [docs/MEDIA_B32_CONTEXT.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B32_CONTEXT.md) | Media | 保留功能行为，重审 App 边界 |
| 101 | [docs/MEDIA_B32B_DEEP_PROBE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B32B_DEEP_PROBE.md) | Media | 保留功能行为，重审 App 边界 |
| 102 | [docs/MEDIA_B4_CACHE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B4_CACHE.md) | Media | 保留功能行为，重审 App 边界 |
| 103 | [docs/MEDIA_B40B_INTEGRATION.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B40B_INTEGRATION.md) | Media | 保留功能行为，重审 App 边界 |
| 104 | [docs/MEDIA_B41_DOWNLOAD_CONTROLS.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B41_DOWNLOAD_CONTROLS.md) | Media | 保留功能行为，重审 App 边界 |
| 105 | [docs/MEDIA_B42_STORAGE_HLS.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B42_STORAGE_HLS.md) | Media | 保留功能行为，重审 App 边界 |
| 106 | [docs/MEDIA_B42B_RANGE_OVERLAP.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_B42B_RANGE_OVERLAP.md) | Media | 保留功能行为，重审 App 边界 |
| 107 | [docs/MEDIA_CAPABILITY_PORT_ADAPTER_M1_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_CAPABILITY_PORT_ADAPTER_M1_20261029.md) | Media | 保留功能行为，重审 App 边界 |
| 108 | [docs/MEDIA_M01_STRICT_OFFLINE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_M01_STRICT_OFFLINE.md) | Media | 保留功能行为，重审 App 边界 |
| 109 | [docs/MEDIA_M2_BUILD_AND_SPLIT_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_M2_BUILD_AND_SPLIT_20261029.md) | Media | 旧架构事实，接口需重审 |
| 110 | [docs/MEDIA_REOPEN_SAVED_CACHE_FIX.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_REOPEN_SAVED_CACHE_FIX.md) | Media | 保留功能行为，重审 App 边界 |
| 111 | [docs/MEDIA_ZIP_STAGE_M0_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MEDIA_ZIP_STAGE_M0_20261029.md) | Media | 旧架构事实，接口需重审 |
| 112 | [docs/MODULE_BOUNDARIES_R4_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_BOUNDARIES_R4_20261029.md) | 旧模块架构 | 按功能域审阅后迁入新规格 |
| 113 | [docs/MODULE_CORE_CAPABILITY_V1_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_CORE_CAPABILITY_V1_20261029.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 114 | [docs/MODULE_REFACTOR_R0_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_REFACTOR_R0_20261028.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 115 | [docs/MODULE_REFACTOR_R1_LEGACY_REMOVAL_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_REFACTOR_R1_LEGACY_REMOVAL_20261028.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 116 | [docs/MODULE_REFACTOR_R2_ROOM_DECOUPLING_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_REFACTOR_R2_ROOM_DECOUPLING_20261028.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 117 | [docs/MODULE_REFACTOR_R3A_PRUNE_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_REFACTOR_R3A_PRUNE_20261028.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 118 | [docs/MODULE_REFACTOR_R5_CORE_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_REFACTOR_R5_CORE_20261029.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 119 | [docs/MODULE_REFACTOR_R5_PORTS_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/MODULE_REFACTOR_R5_PORTS_20261029.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 120 | [docs/NATIVE_BROWSER_B1.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/NATIVE_BROWSER_B1.md) | Browser | 保留功能行为，重审 App 边界 |
| 121 | [docs/NATIVE_BROWSER_B2.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/NATIVE_BROWSER_B2.md) | Browser | 保留功能行为，重审 App 边界 |
| 122 | [docs/NATIVE_BROWSER_B21.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/NATIVE_BROWSER_B21.md) | Browser | 保留功能行为，重审 App 边界 |
| 123 | [docs/NEXT_WORK_PLAN_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/NEXT_WORK_PLAN_20261026.md) | 产品总体/旧路线 | 按功能域审阅后迁入新规格 |
| 124 | [docs/OMNIFLOW_MASTER_DESIGN_20261022.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/OMNIFLOW_MASTER_DESIGN_20261022.md) | 产品总体/旧路线 | 旧路线，不再直接派工 |
| 125 | [docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md) | Media | 保留功能行为，重审 App 边界 |
| 126 | [docs/ONE_ROUTER_UI_P07.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ONE_ROUTER_UI_P07.md) | Search/Router | 按功能域审阅后迁入新规格 |
| 127 | [docs/P0_B42_INTEGRATION_GATE_20261023.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/P0_B42_INTEGRATION_GATE_20261023.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 128 | [docs/P0_CODE_REVIEW_20261023.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/P0_CODE_REVIEW_20261023.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 129 | [docs/P0_LOCAL_WINDOWS_20261023.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/P0_LOCAL_WINDOWS_20261023.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 130 | [docs/PRD.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/PRD.md) | 产品总体/旧路线 | 旧路线，不再直接派工 |
| 131 | [docs/PRODUCT_IMPLEMENTATION_PLAN_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/PRODUCT_IMPLEMENTATION_PLAN_20261029.md) | 产品总体/旧路线 | 旧路线，不再直接派工 |
| 132 | [docs/product/OMNIFLOW_PRODUCT_AND_UI_DEMO_V0.17.1.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/product/OMNIFLOW_PRODUCT_AND_UI_DEMO_V0.17.1.md) | 产品总体/旧路线 | 功能查漏/UI 参考，非实现证据 |
| 133 | [docs/QUALITY_PASS_20261025.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/QUALITY_PASS_20261025.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 134 | [docs/R00_MAIL_RETIREMENT_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/R00_MAIL_RETIREMENT_20261026.md) | 已取消邮箱 | 邮箱方向取消 |
| 135 | [docs/R2_ACCEPTANCE_CANDIDATE_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/R2_ACCEPTANCE_CANDIDATE_20261027.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 136 | [docs/R3_INTEGRATION_CANDIDATE_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/R3_INTEGRATION_CANDIDATE_20261027.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 137 | [docs/R3_LOCAL_BUILD_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/R3_LOCAL_BUILD_20261027.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 138 | [docs/R3_NATIVE_SEARCH_CHINESE_PLAN_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/R3_NATIVE_SEARCH_CHINESE_PLAN_20261027.md) | Search/Router | 按功能域审阅后迁入新规格 |
| 139 | [docs/RELEASE_NOTES.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/RELEASE_NOTES.md) | 产品总体/旧路线 | 按功能域审阅后迁入新规格 |
| 140 | [docs/ROADMAP.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ROADMAP.md) | 产品总体/旧路线 | 旧路线，不再直接派工 |
| 141 | [docs/RSS_INITIAL_WIDGET_LIFECYCLE_20261026.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/RSS_INITIAL_WIDGET_LIFECYCLE_20261026.md) | RSS/信息卡 | 按功能域审阅后迁入新规格 |
| 142 | [docs/SEARCH_SURFACE_20261030.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/SEARCH_SURFACE_20261030.md) | Search/Router | 保留功能行为，重审 App 边界 |
| 143 | [docs/SOURCES_AND_LICENSE.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/SOURCES_AND_LICENSE.md) | 治理/构建/发布 | 按功能域审阅后迁入新规格 |
| 144 | [docs/STARTUP_PERFORMANCE_P05.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/STARTUP_PERFORMANCE_P05.md) | Search/Router | 按功能域审阅后迁入新规格 |
| 145 | [docs/storage/S00_WORKSPACE_PORT_V1.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/storage/S00_WORKSPACE_PORT_V1.md) | 数据存储与迁移 | 按功能域审阅后迁入新规格 |
| 146 | [docs/TASK00_B05_FTS_PAGINATION_REVIEW_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/TASK00_B05_FTS_PAGINATION_REVIEW_20261027.md) | Notes/内容与采集 | 按功能域审阅后迁入新规格 |
| 147 | [docs/TASK00_INTEGRATION_CONTINUATION_20261027.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/TASK00_INTEGRATION_CONTINUATION_20261027.md) | 集成/验收/阶段记录 | 按功能域审阅后迁入新规格 |
| 148 | [docs/UI_V0_2_3.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/UI_V0_2_3.md) | 产品总体/旧路线 | 按功能域审阅后迁入新规格 |
| 149 | [docs/ZIP_MODULE_Z1_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ZIP_MODULE_Z1_20261029.md) | 旧模块架构 | 旧架构事实，接口需重审 |
| 150 | [docs/ZIP_ONLY_BROWSER_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/ZIP_ONLY_BROWSER_20261029.md) | Browser | 旧架构事实，接口需重审 |
| 151 | [lib/src/security/CREDENTIAL_STORE_CONTRACT.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/lib/src/security/CREDENTIAL_STORE_CONTRACT.md) | 其他参考 | 按功能域审阅后迁入新规格 |
| 152 | [native/android/content/schema/room/README.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/native/android/content/schema/room/README.md) | 产品总体/旧路线 | 按功能域审阅后迁入新规格 |
| 153 | [README.md](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/README.md) | 产品总体/旧路线 | 按功能域审阅后迁入新规格 |

### 附录 A 分类计数

| 分类 | 文件数 |
|---|---:|
| 历史交接与分支记录 | 34 |
| 集成/验收/阶段记录 | 19 |
| Media | 17 |
| 产品总体/旧路线 | 14 |
| 旧模块架构 | 14 |
| Notes/内容与采集 | 9 |
| Search/Router | 8 |
| Browser | 8 |
| 数据存储与迁移 | 8 |
| 已取消邮箱 | 5 |
| 治理/构建/发布 | 4 |
| 其他参考 | 3 |
| Home | 3 |
| RSS/信息卡 | 3 |
| 历史存档 | 2 |
| AI | 1 |
| Actions | 1 |

## 附录 B：仅存在于当前分支头的独有 Markdown 文档（19 份）

这些文档不在当前 main 文件树中；它们的存在不能证明功能已合入 main。

| 序号 | 分支专有文档（固定提交链接） | 用途 |
|---:|---|---|
| 1 | [docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md](https://github.com/sunsimilarsun/OmniFlow/blob/83263c542c9062137a197d445fd8c12ad668d7a8/docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md) | 现行九 APK 目标架构（尚未合 main） |
| 2 | [docs/SEARCH_PRODUCT_SPEC_V1_20261030.md](https://github.com/sunsimilarsun/OmniFlow/blob/465a37d75edd9e8d5123c8622d6ffaf92a7d1d9c/docs/SEARCH_PRODUCT_SPEC_V1_20261030.md) | Search 15 功能域规格评审稿（尚未合 main） |
| 3 | [docs/dev_handoffs/Browser_Core13_ZIP_V2_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/759bc70c4892349c81f1519c40ffd950e1a80fc7/docs/dev_handoffs/Browser_Core13_ZIP_V2_20261029.md) | Browser ZIP 历史交接 |
| 4 | [docs/dev_handoffs/29_media_zip_v1_core13_m00.md](https://github.com/sunsimilarsun/OmniFlow/blob/a2e28fbae51d6fac64504a45d1a82d4c6bb9b185/docs/dev_handoffs/29_media_zip_v1_core13_m00.md) | Media ZIP 历史交接 |
| 5 | [docs/NOTES_ZIP_V1_HANDOFF_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/5fd6e94eaa65db95aad812fae24f55a685174313/docs/NOTES_ZIP_V1_HANDOFF_20261029.md) | Notes ZIP 历史交接 |
| 6 | [docs/dev_handoffs/TODO_CORE13_ZIP_HANDOFF_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/020300236a6dac82adc2a3190d9be4d282bbd34f/docs/dev_handoffs/TODO_CORE13_ZIP_HANDOFF_20261029.md) | Todo ZIP 历史交接 |
| 7 | [docs/dev_handoffs/rss_core13_m00_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/35ff3d37f2d2def38f4e9e036328f0f9e11f25cc/docs/dev_handoffs/rss_core13_m00_20261029.md) | RSS ZIP 历史交接 |
| 8 | [docs/AI_ZIP_V1_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/2f97b387e03d21621c7ce15393ebcb41afa6c2ed/docs/AI_ZIP_V1_20261029.md) | AI ZIP 历史交接 |
| 9 | [docs/dev_handoffs/29_ai_zip_v1_core13.md](https://github.com/sunsimilarsun/OmniFlow/blob/2f97b387e03d21621c7ce15393ebcb41afa6c2ed/docs/dev_handoffs/29_ai_zip_v1_core13.md) | AI ZIP 历史交接 |
| 10 | [docs/dev_handoffs/home_zip_v1_core13_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/89e0268d1f640df27575095ec70b09f771791278/docs/dev_handoffs/home_zip_v1_core13_20261029.md) | Home ZIP 历史交接 |
| 11 | [docs/dev_handoffs/29_actions_zip_v1_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/d9b34eef9c9b7c3aaba4640ed1336e46ab2dea10/docs/dev_handoffs/29_actions_zip_v1_20261029.md) | Actions ZIP 历史交接 |
| 12 | [docs/MODULE_REFACTOR_R2_CAPABILITY_HANDOFF_20261029.md](https://github.com/sunsimilarsun/OmniFlow/blob/eaf65dc2a243df4bbeff0019e0f9514a3c49d6f2/docs/MODULE_REFACTOR_R2_CAPABILITY_HANDOFF_20261029.md) | 旧模块能力/接口交接 |
| 13 | [docs/B10_D1B_GENERATION_UPDATES_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/a1caa60a7ba05b6a51ef67a14802ffb6e67ea764/docs/B10_D1B_GENERATION_UPDATES_20261028.md) | 旧数据恢复阶段证据 |
| 14 | [docs/B10_D1C_EXACT_SHA_REPLICA_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/a1caa60a7ba05b6a51ef67a14802ffb6e67ea764/docs/B10_D1C_EXACT_SHA_REPLICA_20261028.md) | 旧数据恢复阶段证据 |
| 15 | [docs/B10_D1C_EXTERNAL_MARKDOWN_REVIEW_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/a1caa60a7ba05b6a51ef67a14802ffb6e67ea764/docs/B10_D1C_EXTERNAL_MARKDOWN_REVIEW_20261028.md) | 旧数据恢复阶段证据 |
| 16 | [docs/B10_D1C_HUNK_MERGE_EVIDENCE_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/a1caa60a7ba05b6a51ef67a14802ffb6e67ea764/docs/B10_D1C_HUNK_MERGE_EVIDENCE_20261028.md) | 旧数据恢复阶段证据 |
| 17 | [docs/B10_D1C_SAFE_FRONTMATTER_MANUAL_MERGE_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/a1caa60a7ba05b6a51ef67a14802ffb6e67ea764/docs/B10_D1C_SAFE_FRONTMATTER_MANUAL_MERGE_20261028.md) | 旧数据恢复阶段证据 |
| 18 | [docs/B10_D1C_SNAPSHOT_RECOVERY_HISTORY_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/a1caa60a7ba05b6a51ef67a14802ffb6e67ea764/docs/B10_D1C_SNAPSHOT_RECOVERY_HISTORY_20261028.md) | 旧数据恢复阶段证据 |
| 19 | [docs/B10_D1C_TRUSTED_BASE_DIFF_20261028.md](https://github.com/sunsimilarsun/OmniFlow/blob/a1caa60a7ba05b6a51ef67a14802ffb6e67ea764/docs/B10_D1C_TRUSTED_BASE_DIFF_20261028.md) | 旧数据恢复阶段证据 |

## 附录 C：非 Markdown 但与功能规划有关的文件

- [v0.17.1 UI HTML 原型](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/demos/OmniFlow_UI_Demo_v0.17.1_Compact_Search_AI_Fallback.html)：静态交互和示例数据，不是 Android 运行实现。
- [v0.13 音频 UI HTML](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/Demo/OmniFlow_UI_Demo_v0.13_Audio_Player.html)：媒体视觉参考。
- [Batch B 旧任务清单 JSON](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/docs/batch_b/task_manifest.v1.json)：历史批次快照，不直接派工。
- [modules/catalog.json](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/modules/catalog.json)：旧 Core/ZIP 模块能力目录，不是九 APK 当前运行状态。
- [modules/source_owners.json](https://github.com/sunsimilarsun/OmniFlow/blob/44bedd802663dfa4af48752bff594ad051cf113e/modules/source_owners.json)：现有源码所有权线索，不等于已拆成九个可安装包。

## 附录 D：变更记录

| 日期 | 状态 | 操作 |
|---|---|---|
| 2026-10-30 | v1 审计初稿 | 枚举 main 153 份 Markdown；提取活跃分支 19 份独有文档；整理九 App 功能、冲突及归口建议；未清理/移动原文件；未启动 CI |


---

## 后续整理产物：九独立 APK 统一功能台账

在本次全库审计基础上，已建立 [OmniFlow 九独立 APK 统一功能台账 v1.0-rc1](FUNCTIONAL_BACKLOG_V1_20261030.md)。

台账把旧 D12-001～D12-071、v0.17.1 产品原型和各专项功能规格归并为：

- 九个 App 各自唯一拥有的业务功能；
- 180 条带稳定 ID 的功能需求；
- 20 条跨 App 协作能力；
- 20 条全局工程与质量要求；
- 旧功能归属映射和明确取消项；
- 从独立 APK 骨架到 P0、IPC、P1/P2 的实施顺序。

该台账仍是 v1.0-rc1 评审稿；用户确认前不视为最终冻结，不据此自动启动 GitHub Actions 或合并 main。
