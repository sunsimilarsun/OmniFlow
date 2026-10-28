# OmniFlow 当前架构与目标设计 · B10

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

以下是目标分类，迁移逐域实施；现有数据不因文档改变而移动。

| 类别 | 目标持久位置/责任 | 恢复原则 |
| --- | --- | --- |
| 用户业务数据 | 明确授权的开放工作区：Notes、内容/摘录、Todo、订阅/配置、用户选择的AI记录和媒体元数据 | 有版本的领域格式；原ID/关系/元数据保持；单域真实恢复成功后才切权威 |
| 迁移过渡数据 | 当前Room/SQLite/偏好 | 切换前保持权威；切换后保留可审计旧源但拒绝该实体旧写入；不能自动清库 |
| 搜索/展示投影 | 私有FTS、标题索引、Home快照 | 可丢弃重建，携带源版本与失效状态，不成为另一业务权威 |
| 系统运行状态 | Alarm/通知、Media3 DownloadIndex/缓存、在途网络与执行记录 | 由原模块拥有；恢复业务数据后按规则重建，不从备份重放副作用 |
| 秘密与授权 | Android安全存储/系统权限/SAF grant | 不进入开放文件或普通备份；重新绑定，不能恢复旧批准、Cookie或密钥引用 |
| 用户明确选择的附件/媒体文件 | S00管理的实际字节对象或用户授权导出目标 | 独立hash/长度/来源/容量校验；仅保存URL不等于备份正文或媒体 |

`Documents/OmniFlow`是用户选择目录的产品建议，不能当作未经授权可直接访问的裸路径；工作区根、Provider与授权状态都是显式输入。

## 4. 身份、唯一写入与衍生状态

### 4.1 身份与领域归属

目标引用采用现有稳定身份 `{module, nativeId, kind?, revision?, contentHash?}`；名称示意，不声明新API已实现。B05仍使用原UUID，其他域保留原ID。禁止靠文件名/标题重新生成身份。

B05没有ARTICLE枚举；WEB/RSS/AI_SUMMARY及NOTE摘录按真实类型与来源映射。S01“全部NOTE”和S02“b10_excerpt NOTE”的集合重叠必须由唯一分类器消解。一个UUID可以有多个UI视图/引用，但只允许一个活跃领域owner与权威记录；source(owner,sourceKey)唯一约束继续成立。分类结果随迁移记录持久化并参与源复核，不能因来源解绑、删除或恢复重新推导出第二个活跃owner；无法确认的旧墓碑归属登记partial并阻止该记录激活。

### 4.2 业务变更协调器

目标是在现有领域repository前收敛读写路由，不另造平行数据库：

```text
页面 / 分享 / Browser / AI / 深链
                 ↓
       领域变更协调器（身份、权威、版本、幂等）
          ├─ legacy → 现有Room/SQLite/配置写入
          ├─ migration_pending → 按规则拒绝或保留待处理变更
          └─ file_primary → S00已核验文件提交
                 ↓
       持久变更回执 / 失效意图 / 可重复对账
                 ↓
       搜索投影 / Home快照 / AI引用 / 系统调度
```

协调器需覆盖所有变更入口以及linkSource/relate两端；只禁用页面按钮不能冻结旧writer。SAF IO不能在长时间Room事务内完成；使用持久状态与最后源指纹复核衔接。

### 4.3 三种版本不可混用

- **业务row revision**：保留旧字段及原有并发语义。
- **完整源指纹/图水位**：覆盖正文、元数据、标签、来源、入向/出向关系及其快照范围。
- **文件commit generation**：描述同一文件提交链的逻辑发布次序，与格式版本、父提交绑定。

当前关系变更可只增加起点revision，而终点完整指纹已变。D1必须明确如何接受同row revision的新完整图快照，同时拒绝旧快照。可选独立提交代数＋源指纹，或真正覆盖图变更的领域revision；需经协议评审，不用时间戳拼造“更大版本”。hash只能判等，文件generation不证明源的新鲜度；旧writer须在同一短业务事务中检查持久冻结状态，冻结与最终一致性重采受该协调器约束。最终重采必须与候选指纹相等；任一源/图变化均拒绝候选，不能仅增加generation继续激活或沿用旧版本备份证明。

### 4.4 失效与重建

最小共同信封应包含稳定ID、领域/源代数、操作类型、版本和结果状态；不要求把所有数据塞进通用事件模型。领域只发布可证实的变更。崩溃导致遗漏时，通过持久待处理意图和版本对账修复。

TTL只决定“陈旧”展示；已获知删除/撤权或读取验证失败时立即遮蔽敏感摘要，并明确Provider外部撤权的检测时机。恢复、切源、来源变化触发搜索/Home重建和AI引用重新核验；当次外发输入快照保持历史原样，并按删除/隐私策略保留或清除，不能用当前正文重建。撤权不能静默重启旧Room写入，也不等于删除原文件。

## 5. 开放文件写入与外部编辑（D1待冻结）

### 5.1 成组逻辑提交

最小普通NOTE由Markdown正文和完整元数据成员组成。目标协议：
1. 检查工作区、唯一身份、父提交、完整源快照及权限。
2. 写不可变候选成员，逐个回读并核对字节长度/hash/解码后的业务身份。
3. 最后发布包含成员hash/长度/父版本/格式版本/范围的manifest。
4. 只有完整、唯一、可独立验证的提交对读端可见；部分写入、分叉、缺成员保留并报待恢复/冲突。
5. 重启从文件与持久标记恢复，私有prefs只作索引或提示。

这提供逻辑可见性，**不能推导SAF具备物理多文件事务、CAS或原子rename**。新的API/格式需显式版本化；旧v1语义不能静默扩张。成员“已写入”不等于旧业务源“已冻结/已切换”。

### 5.2 可编辑Markdown与可信提交

内部规范化文件可严格验证；普通外部编辑器不会重算body hash，也可能重排frontmatter/换行。必须另设外部变更流程：
- 保留原始字节和原版本，解析为未提交候选。
- 区分可编辑正文/允许字段与受保护ID/迁移元数据；保留未知字段，歧义或身份变更要求处理。
- 与当前完整提交比较，明确三方差异或冲突；用户确认后产生新提交，不直接放宽可信reader。
- 业务时间与提交时间分开；外部文件mtime不决定谁覆盖谁。

稳定.md更新是独立难点。前后hash检查不能排除读写窗口内的外部编辑；Provider flag不足以证明安全。默认不在无法证明保护的路径覆盖稳定文件，而发布新候选并报告需处理。自动同步仅在经过验证的Provider/写入模式及明确并发边界内启用，不能承诺通用外部编辑永不冲突。

D1必须给出模式选择、失败语义、用户可理解的状态及受支持范围；不能为完成“单个普通.md”的外观而损失外部修改。

### 5.3 生命周期与恢复

目标状态沿用现有概念：`legacy_authority → staged → verified → activation_pending → file_primary`，另有conflict/missing/permission_lost/partial。状态名称只是必要区分，最终wire契约以实现为准。

激活需有：绑定目标版本的该范围真实恢复证明、完整源复核、旧writer冻结、文件可重启独立读取、已验证的业务路由/投影接线及回退方案。先准备门面和恢复判定，再发布激活标记；标记与私有状态不一致时可重入对账且不放行双writer。冻结与激活之间失败可重入，文件已激活但派生索引落后可重建。切源后有新编辑时不得用旧Room回退覆盖新文件。

历史上限、版本归档、候选孤儿、删除墓碑需纳入可恢复策略；不能为消除256次/2000项限制无限增长或自动删历史。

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
