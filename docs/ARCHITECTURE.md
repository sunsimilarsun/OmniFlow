# OmniFlow 当前架构 · 2026-10-29

核查基线为 `a57d0a5`。产品边界和实施顺序见 **[功能设计与实施路线](PRODUCT_IMPLEMENTATION_PLAN_20261029.md)**；本节描述已有源码，后续通用 ZIP 模块与动态 Flutter 页面均为待实现目标。

```mermaid
flowchart TD
    Router[原生 Router] --> External[用户指定 App]
    Router --> Ports[Core 可选能力 Port]
    Core[Core 设置与模块中心] --> Catalog[签名 base profile + Android splitNames]
    Core --> Split[ModuleInstallActivity / 系统 Split 安装]
    Split --> Catalog
    Core --> Zip[Z1 ZIP 测试页]
    Zip --> Operation[应用级单任务 / 持久回执]
    Core --> Receipt[getZipProbeState 只读诊断]
    Receipt --> Operation
    Operation --> Probe[验签 / 固定 probe DEX 自检]
    Probe --> Registry[Z1 active / previous 登记]
    Ports --> Native[已安装原生业务模块]
    Full[完整包 Flutter 工作区] --> Host[按需 WorkspaceFeatureHost]
    Host --> Native
    Native --> Stores[各领域 Repository / S00 / 系统任务]
```

图中 Z1 登记与业务模块目录相互独立。Z1 不注册 Browser/Media 能力；完整包 Flutter 工作区也不会因追加原生 Split 自动出现在 Core-only 中。

| 责任 | 当前源码 | 实际边界 |
| --- | --- | --- |
| Core UI | `lib/main_core.dart`、`lib/src/core/core_settings_page.dart` | 最小设置/搜索/模块入口，不导入完整业务页面 |
| 业务 UI 组合 | `lib/main.dart`、`lib/src/workspace/full_workspace_pages.dart` | 完整包静态组合 Notes/Todo/RSS/AI/Actions；尚无 Core-only 动态 Dart 加载路径 |
| 模块发现 | `ModuleCatalog`、`ModuleBuildProfile`、`ModulePreferences` | 八业务模块；安装由 base profile 和系统 splitNames 决定，只有 Browser 开放停用 |
| 能力桥接 | `WorkspaceFeatureHost`、`WorkspaceFeatureContracts`、`OptionalFeaturePorts` | 用户显式调用后按允许列表装配已安装模块；Core 不接收任意类名 |
| 系统 Split | `ModuleInstallActivity`、`ModuleSplitInstallPolicy` | 经系统 PackageInstaller 安装；系统回执与重新发现共同核对结果 |
| Z1 ZIP | `ZipProbeInstallActivity`、`ZipProbeOperation`、`ZipProbeRuntime`、`ZipProbePolicy` | 应用级单任务与可回读诊断；仅同 Core 签名的固定 z1_probe，私有只读文件、验签、自检、登记/回退；没有通用业务模块宿主 |
| 文件笔记 | `DocumentsWorkspaceBridge`、新 Markdown Notes/S00 路径 | 不再经过旧 ContentBridge/Room；完整检索/引用/恢复仍按域验收 |
| 其他业务状态 | Todo SQLite、媒体 DownloadIndex/缓存、AI/RSS 各自仓库 | 当前事实与未来文件优先目标分别描述，不宣称所有领域已完成切换 |

目标保持领域唯一写入者、内部可重建投影、秘密/授权与业务文件分离；Home 是可选摘要和入口。新记录逐域实现文件优先，不迁移旧业务数据。停用不删数据、导航成功不等于业务成功、安装结果不等于完整功能验收。

<details>
<summary>历史 B10 架构及阶段目标（非当前实现图）</summary>

以下保留原 B10 正文供追溯，其中 Room、ContentRepository、迁移和“单 APK 不拆独立包”等说明对应旧阶段。旧图不代表当前源码，未实现目标也不能作为已存在的接口使用。

# OmniFlow 当前架构与目标设计 · B10

> **R2 候选事实（尚未集成）**：`MainActivity → DocumentsWorkspaceBridge → SAF` 已取代 `MainActivity → ContentBridge/Room → SAF`；旧 Room 生产源码与构建插件退出，Home/Todo 用独立 SQLite，Media3 独立运行。残余纯迁移工具尚待清理。详见 [R2 交接](MODULE_REFACTOR_R2_ROOM_DECOUPLING_20261028.md)；本次不运行 GitHub Actions。

> **R1 候选架构边界**：工作区只保留 `getWorkspaceLaunch`/`ackWorkspaceLaunch` 与无载荷 `workspaceLaunchUpdated`；不再兼容旧回调、独立邮箱与旧 B05 详情路由。Todo 的精确目标只走同一信箱。**旧 `ContentBridge` 仍承载 `DocumentsWorkspaceBridge`，未解除嵌套前不能直接删除。** 见 [R1 交接](MODULE_REFACTOR_R1_LEGACY_REMOVAL_20261028.md)。


> **模块架构 R0 候选**：单 APK 先建立 [模块目录、Browser完整入口守卫和按需状态存储](MODULE_REFACTOR_R0_20261028.md)。Core Router/文件与设置始终可用，其他模块只有完成生命周期审计才开放开关；单独下载安装尚未实现。此候选独立 Draft，不取代下面的 B10 事实审计。

**新版数据架构决议（2026-10-28）**：用户已放弃所有旧版业务记录，后续只为全新创建的数据实现文件优先。旧Room/SQLite作为当前B10源码事实保留在下述“当前实现”中，但旧数据迁移、D2、旧实体cutover不属于新路线。见[全新数据决议](batch_b/FRESH_DATA_DECISION_20261028.md)。

核查基线：`7018c90c62d3969cb0026c6b5e35f27f68308afc`（2026-10-28）；后续 I1a/I2a/D1a、I1b/I2b及D1b首子切片候选实现位于 `codex/b10-first-functional-slices-20261028`。本文件描述**当前实现、目标边界和待冻结的设计**；实施顺序、功能盘点、owner与验收统一见[ROADMAP.md](ROADMAP.md)。旧v0.1架构可从Git历史查询，不再作为当前Host或存储说明。

## 1. 当前实现

一个Android APK采用模块化单体。原生Kotlin负责轻量Router、Browser、Home、Media3、系统接口及主要持久业务仓库；Flutter按需承载业务工作区、编辑、AI、信息卡和设置。现阶段不拆独立App或独立发布包。

```mermaid
flowchart TD
    Entry["搜索 / 路由入口"] --> Router["原生 RouterEntryActivity"]
    Router --> Search["本机搜索 + B05 / Todo"]
    Router --> External["用户指定 App"]
    Router --> Browser["按需 BrowserActivity / WebView"]
    Router --> Workspace["按需 MainActivity / Flutter 工作区"]
    Browser --> Media["Media3 播放 / 持久下载"]
    Browser --> Content["B05 ContentRepository / Room"]
    Share["保存分享 ACTION_SEND"] --> ShareHost["ContentShareActivity"]
    ShareHost --> Content
    Text["B09 PROCESS_TEXT"] --> Workspace
    Workspace --> Content
    Workspace --> Todo["TodoStore / SQLite + 系统提醒"]
    Workspace --> Info["RSS / Info 当前仓库"]
    Workspace --> AI["B07 / B09 + CredentialStore"]
    Workspace --> Files["S00 / 独立文件 Notes 候选"]
    Info --> Snapshot["Home 本地轻量快照"]
    Todo --> Snapshot
    Content --> Snapshot
    Snapshot --> Home["可选原生 Home"]
```

图中的实线表示现有主要调用关系，不代表该模块所有功能已验收。I2b在I2a基础上接源事务generation/ACK、重启核验及具体摘要绑定的可见性许可；未核验摘要先遮蔽。统一文件权威仓库、Storage Manager总入口和统一任务中心仍待实施。

| 层/领域 | 当前事实源 | 当前责任与限制 |
| --- | --- | --- |
| 入口 | `RouterEntryActivity`、`WorkspaceContract`、`lib/main.dart` | Router唯一搜索UI；工作区按目标加载。导航邮箱是临时状态，不是持久业务队列 |
| 搜索/路由配置 | `NativeLocalSearch`、`NativeRouteStore`、`SearchUiPreferences` | 已接B05/Todo与系统查询；Router/Browser共享偏好；新文件Notes未纳入 |
| 内容 | `ContentRepository/Dao/Database` | Room schema4（3→4仅新增私有Home journal）、B05 UUID、来源/标签/关系/FTS。普通Notes、WEB/RSS、AI_SUMMARY等共享内容模型 |
| Todo/提醒 | `TodoStore`、`TodoReminders` | SQLite schema2（1→2仅新增私有Home journal）；Alarm/通知是派生调度。已有重启/时区/升级重建逻辑，真实生命周期待验 |
| RSS/API | `FeedReaderRepository`、`InfoHubRepository`等 | 当前仓库仍是权威；开页/手动刷新。V1/V2入口未统一，API凭据另存 |
| AI | B07 history/controller、B09 coordinator、`CredentialStore` | I1b原生草稿journal负责CAS/原文，B07 schema3 history负责消息/attempt/退休ID；仅进程内鲜活一次许可可触发自动尝试，冷恢复不重放 |
| 媒体 | Media3 Session、DownloadIndex、缓存管理 | 播放、下载、临时缓存不同生命周期；portable DTO不替代这些状态源 |
| 文件 | `DocumentsWorkspace`、generic ledger/epoch、独立primary Notes链 | 已有真实SAF；新增普通NOTE gen1双成员候选、manifest-last发布、ZIP及隔离恢复；日常更新writer未完成，旧B05未切源 |
| 备份/管理 | `backup_*`、`storage_manager_*` | 预检/codec/状态组件存在；实际跨域导出恢复执行器与聚合入口不完整 |
| 构建 | `native/android/`、`lib/`、`scripts/` | Android Host生成；生产和测试源都需由两平台bootstrap同步，不能仅修改生成目录 |

### 本轮恢复边界

- Router草稿先原生持久化再导航，导航requestId与业务aiRequestId分离。一次许可不进入Intent/Bundle/备份；恢复列表只查回执。动作进入B09人工审阅。草稿最多64份保留正文，终态保留不含正文的ID；容量封闭拒绝而不丢弃防重证据。
- Home journal与领域写入同事务提交；cache落盘成功后才CAS确认源版本。进程内许可同时绑定DB实例、epoch、源UUID/generation与具体摘要，防止旧Data在同版本恢复后重新显示。首帧不打开业务库，首帧后只核验已存在的库。
- 单NOTE复制使用既有S01事务快照，但发布时不保证源仍未变化；`sourceFreshnessChecked=false`。ZIP仅含正文、元数据、清单，不含附件。恢复到`.omniflow/Restores/r-<archiveSha256>`的独立目录，`wholeWorkspaceRestored=false`、`d2RestoreProof=false`。
- Room4/Todo2采用显式无损升级。旧schema APK不具备直接降级开库能力；回退需要兼容schema的修复构建，不降低user_version或删除数据库。

实现与本轮验证边界见[B10下一批交接](B10_NEXT_FUNCTIONAL_SLICES_20261028.md)。

## 2. 目标信息架构

- **Router**：输入、来源、结果、显式AI；首帧不初始化Flutter、WebView、Media3、业务全库或SAF遍历。
- **业务工作区**：在已有按需Flutter宿主内组织内容/Notes、Todo、Info、AI与动作入口；避免用户从设置层层寻找日常业务。不新建第二套Router。
- **Browser/Media**：保留原生窗口和独立生命周期；采集后的同一内容ID可在工作区打开。
- **管理区**：用户文件/备份恢复、系统任务、模块、权限和诊断。可用能力由真实状态驱动。
- **Home**：可选入口和只读摘要。布局编辑与卡片正文点击分开，Widget通过系统重新授权/绑定。

共享UI约束来自[v0.17.1验收规格](batch_b/UI_PARITY_v0171.md)：视觉栏约48dp、现行最小交互目标44dp、字体/insets/IME适配、隐藏名称仍保留可访问标签。顶部仅图标的要求也要覆盖宽屏分支；不能只改紧凑布局。

## 3. 目标数据分层

以下是**全新记录**的目标分类。目标并非对旧数据逐域迁移；现有B10读写路径不会因文档更新自动改变。

| 类别 | 目标持久位置/责任 | 恢复原则 |
| --- | --- | --- |
| 新版用户业务数据 | 用户显式授权的开放工作区：新Notes/内容、Todo、RSS/配置及可移植AI/布局元数据 | 新ID、新schema、新建即文件权威；单域按新数据真实备份并在空目录恢复 |
| 旧版历史业务数据 | 当前旧Room/SQLite/偏好中的旧记录 | **不导入、不作为新版搜索或列表来源、不迁移身份/关系**；不在升级时无提示物理清除 |
| 搜索/展示投影 | 私有FTS、标题索引、Home快照 | 可丢弃重建，携带源版本与失效状态，不成为另一业务权威 |
| 系统运行状态 | Alarm/通知、Media3 DownloadIndex/缓存、在途网络与执行记录 | 由原模块拥有；恢复业务数据后按规则重建，不从备份重放副作用 |
| 秘密与授权 | Android安全存储/系统权限/SAF grant | 不进入开放文件或普通备份；重新绑定，不能恢复旧批准、Cookie或密钥引用 |
| 用户明确选择的附件/媒体文件 | S00管理的实际字节对象或用户授权导出目标 | 独立hash/长度/来源/容量校验；仅保存URL不等于备份正文或媒体 |

`Documents/OmniFlow`是用户选择目录的产品建议，不能当作未经授权可直接访问的裸路径；工作区根、Provider与授权状态都是显式输入。

## 4. 全新数据的身份、唯一写入与派生状态

### 4.1 新记录从空白创建

- 对新 NOTE、Todo、RSS 等，业务ID由新版领域 Repository **首次创建**，不复用旧Room的UUID、旧row revision、旧来源映射或旧关系图。跨域引用仍包含 module、nativeId、kind、revision/hash 等必要字段，但只引用新版创建的有效实体。
- 用户指定合法的SAF工作区并授权后，领域唯一文件 writer负责一次变更的提交和回读；旧Room/SQLite不得对**同一条新版业务记录**形成第二业务权威。旧B05/其他已有仓库仍可能服务当前APK已发布功能，在B10接入新路径之前不得伪称已停用或清库。
- 新版 Notes 首选直接可编辑Markdown，Todo/订阅/规则采用按域schema；不需要 legacy export 中间件、迁移pending、旧writer冻结或D2 activation marker。

### 4.2 最小写入和派生模型

```text
工作区/分享/Browser/AI/深链
             ↓
    各领域唯一 Repository
             ↓
     S00 SAF 单一读写通道
       ├─ 可读新业务文件/版本/回执
       └─ 必要的错误/冲突保全
             ↓
内部可重建搜索索引 / Home快照 / Todo提醒 / AI引用
```

- 单个新实体同一时刻只有一个业务写入者；文件提交成功不等于索引同步完成。服务层记录源generation、内容hash和失效意图，进程重启后可以按源重新对账。
- Router/Home首帧不能枚举SAF或加载全量Room；轻量投影须带来源/版本/撤权状态，删除或权限失效后屏蔽过期敏感摘要。用户文件本身为新业务权威，索引丢失后可重建。
- 凭据、Token、Cookie、批准和签名URL仍留在安全的内部存储；Media3缓存、DownloadIndex、系统通知和在途执行仍由原生模块维护，不进入普通用户数据ZIP。

### 4.3 版本与外部编辑

- 新文件commit generation描述用户业务文件版本链，禁止把文件mtime当作优先级；外部编辑器可能改变正文却不更新内部hash，必须保护双方字节并明确冲突处理。
- S00的哈希/manifest/恢复机制仍有价值，但任何Provider前后SHA检查均不足以证明跨进程CAS。未知Provider不静默覆盖稳定Markdown，允许用户明确另存候选并回读。
- **旧版迁移状态和旧源指纹只作历史代码参考**，不作为新用户文件首次写入或正常编辑的前置条件。

### 4.4 新版备份与删除

- 新建笔记最小验收顺序：首次文件保存→重启独立读回→编辑→统一列表与中文检索→Home/AI引用→新版ZIP备份→新空工作区恢复→索引/提醒重建。
- 快照缺成员、权限撤销、Provider无原子写、外部变更、崩溃或低空间时明确失败并保留双方。备份报告明确本次覆盖的**新业务模块**，不得拿旧数据库“补齐”缺失记录。
- 舍弃旧数据只是新版业务范围决定；旧App遗留文件或数据库不经专门范围确认直接物理删除。删除新版业务记录必须同步处理衍生投影和引用失效。

## 5. 新文件写入与可读Markdown（新路径待验收）

- 仍复用唯一 S00 DocumentsWorkspace，按需创建实际SAF目录，不增加第二套业务引擎。首次创建、更新、删除、版本回读/恢复必须具备真实回执；内部文件协议须清晰区分正文、元数据和不可变历史。
- 若采用多个成员（Markdown/sidecar/manifest），须校验全部成员、**最后发布manifest**，只让完整提交可见。不能据此宣称Provider具备物理事务或原子rename。
- 普通外部Markdown编辑不能被误认为“旧数据库回写”，也不能让无效frontmatter改写新业务身份。原始外部字节与当前已提交文件都应保全；用户明确选版后生成新的有效提交。
- 历史增长、版本归档和已损坏快照恢复可以按真实使用逐步实现；在安全门禁前不要把旧 Room 导出专用PR的所有代码整链引入新的Notes数据路径。
- 新数据恢复应先在隔离的全新工作区运行；证明绑定真实新文件版本和完整成员。撤权、变更或恢复中断均可重复检查，不能自动重放批准/脚本/网络请求。**无需任何旧NOTE迁移/cutover证明。**

## 6. AI请求与动作（I1目标）

I1b已接原生Router草稿、单次进程内许可和B07持久回执。沿用I1a安全凭据适配、外发前重新读取凭据、历史单写者读改写与回读核验；一次提交保存用户消息、requestId、attemptId和未知发送状态，失败不新增网络调用。history升级v3，沿用原preference key并兼容v1/v2，不另建聊天库。

同requestId映射同一用户消息；显式重试追加attempt，不重复插入用户消息。网络状态未知不自动重试；删除/隐私清理保留不含正文的退休ID，65536容量封闭拒绝，不淘汰旧ID以冒充新请求。原生草稿使用锁内expectedRevision条件提交，终态清正文且不复活。B07仍是同Flutter isolate内串行读改写，不宣称跨进程CAS。

当前接入的消息链：
```text
显式点击 → 原文持久草稿 → 分类
  ├─ 明确动作/歧义 → 现有B09审阅、确认、受控执行
  └─ 普通问题 → 持久消息预留 → 可查询本地回执 → 一次自动发送尝试
                         ├─ 明确未发送 → 可提示用户重试
                         ├─ 已开始/状态未知 → 保留原文与状态，不自动重放
                         └─ 响应/取消/失败 → 持久保存结果或可恢复状态
```

`requestId`与会话/用户消息ID具有稳定唯一映射；状态从领域存储查询，导航ACK不是消息ACK。落盘失败不新增外发；跨页面控制器不能各自覆盖整体history。生产store要有真实单写者/条件更新语义，静态Future队列不是跨进程锁。

先在当前聊天权威存储完成此契约，后续文件迁移复用相同身份和状态；不让I1不必要等待D1。当前无独立业务进程配置，进程死亡恢复与同时多进程竞争应分别测试；不额外引入多进程。

不宣称远端恰好执行一次。若服务端没有幂等/查询协议，本地只能阻止自动重复尝试；未知请求由用户决定是否发起新尝试。确认重试建立新attemptId并关联原用户消息，保留未知尝试记录，不重复插入消息、不重置旧预留为“从未发送”。普通聊天不因模型输出自动升级为设备操作。

B09已有持久预留、确认绑定、unknown不重放与外部launched语义，继续复用。新增动作按白名单逐项实现，恢复不携带旧批准；AI的任务/日程文字草稿不自动等同已创建业务实体。

## 7. Home、搜索与系统任务

Home只读有界摘要：稳定实体ID、类型、源版本、最小标题/摘要、状态和时间。Todo/Memo/Info由各自真实写入成功后发布；补偿机制处理进程死亡。固定Memo的选择规则必须有唯一业务字段或设置owner，不能从卡片位置推导。

I2a 当前实现：今日及逾期待办统计与最多3个原ID/标题；下一提醒仅显示当前 revision 匹配且已登记的未来调度；Memo 候选取既有收藏且未归档、未删除的 NOTE，包含符合条件的摘录 NOTE，最多12条且不复制正文。v2 缓存保留 Todo/Memo 独立时间和 Todo 本地日期/时区；旧 Flutter v1 发布不能清除 native IDs 或续新其他片。卡片点击在工作线程复核原实体，正文打开、长按布局。返回Home先遮蔽未核验摘要，首帧后对已存在业务库有界重采；不读取正文或扫描SAF。

I2b通过业务同事务journal记录待投影版本，成功cache提交后CAS确认，失败不改变业务保存回执。写前撤销摘要可见性，重启和resume重新核验具体payload；前台仅在午夜/下一提醒边界运行一次定时器，stop取消。现有源数据库保持权威，真实设备权限、调度和覆盖升级仍待验收。

搜索从已验证的索引读取，点击再次核验当前实体与authority；新文件Notes在切源前必须有索引/精确打开。重建应可增量/取消并报告范围，不能在Router/Home首帧扫描SAF。

系统任务中心聚合：
- 下载：Media3/DownloadIndex；
- 刷新：Info/RSS实际刷新状态；
- AI/动作：已持久检查点/回执；
- 文件/恢复：S00/S03实际执行状态。

统一展示信封可为 `type + stableId + source + state + progress + failure + allowedActions`，不是新权威任务数据库。取消/恢复命令回到领域owner；未知总量不造百分比。个人Todo是用户事项，不能混作下载/操作执行状态。

模块停用需明确入口、初始化、后台刷新、在途任务和依赖：不自动删除数据/密钥/下载；有运行任务时提示其处理状态。停用Home涉及系统默认桌面角色，不能仅隐藏入口让用户失去可用桌面。

## 8. 备份、删除、隐私与安全

### 8.1 备份恢复

S03先做单NOTE真实备份，再逐域加入reader/writer。每份manifest明确complete/partial、模块/实体范围、格式、字节hash、关系、未包含原因；只支持文本时必须明确附件未覆盖。

恢复顺序按实际依赖：预检 → 权限与workspace确认 → 只追加暂存 → 内容身份/来源 → 关联领域 → 关系核验 → 文件逻辑发布/领域激活 → 重建索引/Home/调度 → 逐项对账。重复导入幂等，坏包/未知schema/路径穿越/超限拒绝。

不恢复Key/Cookie/凭据引用、动作批准、自动网络请求、系统Widget ID或Media3缓存索引。脚本恢复后默认禁用，系统权限重新授予；提醒根据当前时间/业务状态去重重建，不批量补发过期通知。

S09消费真实执行器与领域状态，不另写SAF引擎。先只开放已有真实能力的按钮；用户从实体选择操作，不能以手填内部UUID/hash作为最终产品交互。

### 8.2 删除与隐私

当前AI清理已有marker/回读，仍缺全入口可靠删除协议。领域删除应有持久意图，覆盖数据库提交后、页面回调前的崩溃窗口，驱动引用/摘要/trace清理与重启重试。用户独立保存的AI产物与被删来源的隐私片段需明确区分。

恢复旧备份时重新执行墓碑/删除策略，避免复活已删除的私密摘要。无法重建的历史字段或已删NOTE子类型登记partial，不伪造源事实。

API凭据始终按origin隔离；诊断/通知/备份不含明文秘密和签名URL。网络/脚本复用当前受限实现，新增Provider/认证/动作单独定义边界。Android系统备份排除/解密失败处理需要与业务备份分别审查。

## 9. 工程与验证

- 不提前拆微服务/独立App/泛化插件平台；先在领域边界收敛重复读写路径。
- Host生成清单应统一到可校验来源，避免Bash/PowerShell手列遗漏；真实Android资源、Room约束和测试不可因过门禁关闭。
- Flutter/Java/Gradle/依赖版本与锁文件可复现；工具链升级单独提交。
- 发布源SHA、原型版本、应用versionCode、领域schema分别记录。CI需装配可追溯的稳定签名，不能依赖临时runner默认Debug keystore。
- 行为测试验证入口→真实store→回执/投影；codec测试不替代业务接线，Robolectric不替代真实Provider/Alarm/媒体后台与覆盖升级。
- 每个工作包的故障恢复测试与成功路径同批完成；真实旧数据authority切换受声明范围的恢复/设备门禁约束。
- 架构新契约由[路线图](ROADMAP.md)对应owner实现和验收后，才从“目标”更新为“当前”。

</details>
