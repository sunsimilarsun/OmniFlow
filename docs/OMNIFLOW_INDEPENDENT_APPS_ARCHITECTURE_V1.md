# OmniFlow Independent Apps 架构规范 v1.0（设计草案）

**日期**：2026-10-30  
**代码核查基线**：`sunsimilarsun/OmniFlow`，`main` = `44bedd802663dfa4af48752bff594ad051cf113e`（Core 14）  
**状态**：设计规范；Search 首批独立工程的实际实现与本地编译结果见 [Search 本地构建报告](SEARCH_LOCAL_BUILD_20261030.md)。其余八个独立 APK 和完整 IPC 仍未交付；禁止把本规范理解为全部已实现。
**新路线**：九个独立 APK、单仓库、共享编译时库、Android 标准 IPC、各自拥有数据和生命周期，放弃旧版业务数据迁移。

## 0. 冻结的架构决策（ADR-001）

1. 九个 APK 全部可以单独安装、启动、更新与卸载；**没有任何必装 Core/Search APK**。
2. `Search` 是一个完整应用，不是其他应用的运行宿主、注册中心、后台服务或数据库所有者。
3. 应用间协作属于可选能力：对方不存在/版本不兼容/权限拒绝/调用超时，不影响自身核心业务。
4. 只共享编译时的**无状态工具、合同、DTO、设计规范**；不得共享运行时进程、数据库、应用私有目录、账号密钥、FlutterEngine 或服务实例。
5. 业务应用自己的 Activity、Service、Receiver、Provider、通知、权限、文件和后台调度全由自己负责。
6. 不再分发 ZIP 业务插件，也不继续扩展 `ZipProbeRuntime`、Core HostedModule ABI、旧 WorkspaceFeatureHost。
7. 采用新包名建立独立安装身份，旧版数据不读取、不自动迁移、不自动清理；旧 Core 是否卸载由用户自行决定。
8. 保留 GitHub 单仓库和现有业务源文件，在新构建链验证之前不批量搬动/重写源码。
9. GitHub Actions、PR/merge/push 受仓库 `AGENTS.md` 限制；未经每次明确授权不触发。

## 1. 应用边界与交付身份

| ID | 显示名称 | `applicationId`（冻结候选） | UI/引擎 | 数据所有者 | 是否要求其他 APK |
|---|---|---|---|---|---|
| search | OmniFlow Search | `dev.omniflow.search` | Kotlin 原生优先；旧 Flutter 设置迁移后移除 Flutter | Search | 否 |
| browser | OmniFlow Browser | `dev.omniflow.browser` | Kotlin + Android WebView | Browser | 否 |
| media | OmniFlow Media | `dev.omniflow.media` | Kotlin + Media3 | Media | 否 |
| notes | OmniFlow Notes | `dev.omniflow.notes` | Flutter UI + Kotlin 文件引擎 | Notes | 否 |
| todo | OmniFlow Todo | `dev.omniflow.todo` | Flutter UI + Kotlin 提醒引擎 | Todo | 否 |
| rss | OmniFlow RSS | `dev.omniflow.rss` | Flutter UI + RSS 引擎 | RSS | 否 |
| ai | OmniFlow AI | `dev.omniflow.ai` | Flutter UI + API 客户端 | AI | 否 |
| home | OmniFlow Home | `dev.omniflow.home` | Kotlin Launcher/Widgets | Home | 否 |
| actions | OmniFlow Actions | `dev.omniflow.actions` | Flutter UI + 原生执行适配 | Actions | 否 |

**注意**：`applicationId` 是安装身份；Kotlin `package`、Gradle `namespace` 与之不是同一个字段。现有大量 Kotlin 源码在 `dev.omniflow.omniflow` 下，可先保持源码包名、通过显式注册入口完成拆分，再在独立测试下逐步更名。每个 APK 的 `applicationId` 必须唯一。Android 组件和 provider authority 明确绑定目标应用的新身份。

**技术选择**：Search/Browser/Media/Home 原生优先，以免不必要地搭载 Flutter AOT 引擎；Notes/Todo/RSS/AI/Actions 保留 Flutter 各自独立打包。独立 Flutter APK 的体积会重复含有 Flutter Runtime，这不是跨 App 可共用的运行时。

## 2. 单仓库的推荐物理布局（目标，不是当前目录）

```text
OmniFlow/
├── apps/
│   ├── search/             # Android Application：路由/搜索/自己的设置
│   ├── browser/            # Android Application：WebView、历史、嗅探
│   ├── media/              # Android Application：Media3 会话/下载/媒体库
│   ├── home/               # Android Application：Launcher、Widgets
│   ├── notes/              # Flutter Application + Kotlin 宿主
│   ├── todo/               # Flutter Application + Kotlin 宿主
│   ├── rss/                # Flutter Application
│   ├── ai/                 # Flutter Application
│   └── actions/            # Flutter Application + Kotlin 受控动作
├── shared/
│   ├── android-contracts/ # capability ID、Intent action、authority、DTO、错误码
│   ├── android-common/    # 无状态校验/序列化与小型通用组件
│   ├── flutter-common/    # 无状态主题/组件/通用模型，path dependency
│   └── ui-tokens/         # 设计系统 tokens
├── domains/               # 待逐步归位的业务源，不参与别的 APK 的编译
│   ├── search/ browser/ media/ notes/ todo/ rss/ ai/ home/ actions/
├── interop/
│   ├── apps.json           # 九个已知包名、能力端点、协议主版本的静态登记
│   └── contracts/          # 结构化请求/响应示例与兼容测试样例
├── tools/
│   ├── stage_independent_app.py   # 新工具，最初允许从旧目录按 owner 拷贝
│   ├── check_app_boundaries.py    # 新工具，禁止业务 APK 相互编译依赖
│   ├── verify_apk_identity.py     # 新工具，检查安装身份、签名、Manifest
│   └── test_interop_contracts.py  # 新工具，检查固定契约
├── scripts/
│   └── build_app.ps1              # 新入口：-App search|... -Mode Debug|Release
├── native/android/          # 原 Kotlin 源码：过渡期保持不动
├── lib/                     # 原 Dart 源码：过渡期保持不动
├── modules/source_owners.json
├── docs/
└── AGENTS.md
```

- **原生 APK**：可在同一 Gradle 构建工程复用 `shared/android-contracts`、`shared/android-common`。各 App 自己使用 `com.android.application`。不允许 `implementation(project(":apps:other-app"))`。
- **Flutter APK**：每个拥有自己的 `pubspec.yaml`、入口及 `android/` 宿主；通过本地 Dart package 复用 Flutter 组件，Android 宿主从共享 Gradle 代码引入合同库，不能借用原 `MainActivity` 与整套 Core。
- **构建迁移策略**：最初延用 `source_owners.json` 做源码筛选，替换现有 `stage_module_profile.py` 中 `core+feature` 的硬绑定；形成九个最小可安装骨架后再逐步移动物理文件。
- 严禁生成 APK 时拷贝整套旧 Core 到每个业务 APK。如果某文件被多 App 需要：先判定它是无状态通用库、还是某业务 App 的私有逻辑；后者通过 IPC 调用，不以复制解决。

## 3. 依赖准则与层次

```text
[Search App]  [Browser App]  [Media App] ... [Actions App]
      \            |             /               /
       +----- Android Contracts / Stateless Common -----+
                  (compiled into each consumer)

runtime cooperation:  Intent / ContentProvider / (later) AIDL
no runtime Search server, no hidden full-shell, no central mutable DB
```

依赖约束：
- `apps/<x>` → 自有 `domains/<x>` + 允许的 `shared/*`。
- `shared/*` 不可 import `apps/*` 或业务实现；Shared 不得引用具体 SQLite 数据库、SAF 授权目录、FlutterEngine 或 Media3 服务。
- Search 不 import Browser/Media/Notes/Todo 的 Activity、Repository、Bridge、Service 类型。
- Browser 不 import Media3、Notes 写入仓库；Media 不 import WebView、BrowserSniffer。
- 必须在构建时检测跨 owner 类型引用、业务组件是否错误混入目标 DEX，以及模块依赖闭包；不同 App 的 `applicationId` 不能相同。

**历史 Core 109 个源码的逐文件处理**：Search 专属的 Router/搜索/快捷方式归 Search；原“通用文件/存储管理 UI”不得整体塞入 Shared：有业务状态或文件管理的部分移交其真正所有者（优先 Notes），纯校验与协议才进入 Shared；宿主/ZIP/旧全局工作区标为 legacy，最终不进入发行构建。

## 4. IPC 规范（IPC v1）

### 4.1 不设万能总线

- 对外固定包名、明确 exported 组件、有限的能力 ID、逐项版本协商。
- `interop/apps.json` 是编译/文档期的**静态已知应用目录**，不是运行时注册中心。
- 接收方自己验证 `schemaVersion`、长度、MIME/URI 类型、签名/权限、调用上下文、用户授权和业务幂等性。
- 统一状态：`OK`、`APP_NOT_INSTALLED`、`UNSUPPORTED_VERSION`、`PERMISSION_DENIED`、`INVALID_REQUEST`、`USER_CANCELLED`、`UNAVAILABLE`、`UNKNOWN_RESULT`；每个业务可以扩展错误码。
- 所有修改请求带 `requestId` 与稳定的 `idempotencyKey`；在持久化结果不明时返回 `UNKNOWN_RESULT`，调用方先查结果，不自动重复执行。
- 对 URI/大内容使用受限 `content://` 和 Android URI 授权，**不使用跨 App 私有文件绝对路径**；禁止直接透传 Cookie、Authorization、API Key。

### 4.2 三种通信等级

| 类别 | 推荐方式 | 用途 | 权限与用户确认 |
|---|---|---|---|
| A：启动/用户操作 | Explicit Intent、ACTION_VIEW、ACTION_SEND | 打开 Browser/Media/Notes，分享/预填内容 | 对外安全入口；敏感写入在目标 UI 确认 |
| B：有界数据查询 | `ContentProvider.query()` | Search 查询 Notes/Todo/RSS 摘要、Home 查询卡片 | `signature` 只读权限 + App 内单独允许开关 |
| C：可回执操作 | `ContentProvider.insert()` 或受保护 Bound Service | 用户批准的快速新建、动作提交、复杂异步状态 | 独立 `signature` 写权限、调用者校验、幂等账本；需要强双向会话时再用 AIDL |

不用 `ContentProvider.call()` 绕开权限检查；若以后使用，必须在每个方法内手动检查调用者及许可。Android 11+ 的 `<queries>` 仅声明九个已知包名/必要 Provider authority，不使用 `QUERY_ALL_PACKAGES` 作为默认方案。

### 4.3 搜索接口与隐私

- Notes：`notes.search.v1`、`notes.open.v1`、`notes.create.v1`。Todo：`tasks.search.v1`。RSS：`feeds.search.v1`。先只实现 Notes 搜索和快速新增，其他跟进。
- 查询由目标 App 持有的数据索引处理，Search 只取 `id/title/snippet/updatedAt/type` 等最小字段，不缓存笔记正文，不建立跨 App 全文数据库。
- Search 首帧只显示本地搜索；输入防抖、选择来源、请求次数/条数/字符数限制、异步 IO、取消旧请求、每来源超时/失败隔离，不阻塞输入。
- Notes 默认不向外开放私人全文；用户首次授权“允许 OmniFlow Search 检索笔记”后暴露标题和短摘要；对 AI 全文处理应单独经用户指定范围授权。
- `notes.create.v1` 最初使用显式 Intent 打开预填的新建 UI，完成后回执笔记 ID；用户单独启用“允许快速直接创建”后，才开放 signature 保护的无 UI 写入，且写入时保留幂等标识。

**建议的 URI/权限名字（均为新接口，非现存接口）**：

```text
Notes Search: content://dev.omniflow.notes.index/v1/search
Notes Item:   content://dev.omniflow.notes.index/v1/items/{id}
READ:         dev.omniflow.notes.permission.READ_INDEX
WRITE:        dev.omniflow.notes.permission.WRITE_NOTES
```

写入最好使用单独 authority 的 Provider/受保护业务入口，而不是让查询 Provider 同时暴露随意的更新删除能力。只允许明确定义的操作和投影。

### 4.4 Browser → Media

- Browser：WebView/媒体发现/提取候选；**不负责 Media 后台播放或下载**。
- Media：可以直接接收 `https://` 链接、自己播放 URL、自己缓存/下载，并独立实现媒体库。
- 一次性传输 `requestId`、规范化 URI、可选 title、MIME、受控 Referer Origin 和 User-Agent；严格按现有 MediaSourcePolicy/MediaRequestContext 的安全边界校验。
- **不透传 WebView Cookie、Authorization、任意 Header 或网页私有会话。** 对只能在 WebView 会话中播放的媒体（blob/MSE/DRM/过期 token）明确告知“无法独立播放”，Browser 自己可在前台支持原页面播放；不得默认后台常驻 Browser 作为代理。
- `MediaPlaybackService : MediaSessionService`、`MediaDownloadService : DownloadService` 由 Media APK 声明。退出/关闭 Browser 后，符合 Android 后台规则的 Media 播放/下载应继续；用户在系统中强行停止 Media 或后台任务受系统限制时不承诺继续。
- Android 15+ 对 `dataSync` 前台服务有累计时限，Android 16+ Job 配额需单独验证；Media 下载必须有系统限制处理、通知与任务恢复策略。

### 4.5 其他协议（后续）

| 发起方 | 目标方 | 操作 | MVP |
|---|---|---|---|
| Search | Browser | web.open(url) | 必要 |
| Search | Notes | notes.search / notes.create / notes.open | 必要 |
| Browser | Media | media.play / media.download | 必要 |
| Browser/RSS | Notes | share / save | 后续 |
| Search | Todo | search / create | 后续 |
| RSS/Todo/Media | Home | 只读摘要投影 | 后续 |
| AI | Notes/Actions | 用户授权的读取/审阅动作 | 后续 |
| Actions | Todo/Notes/Media 等 | 明确审阅后的受控动作 | 后续 |

不为以后可能用到的接口预先建立大量 Port、宿主 Activity 或万能消息路由。每个真正的交互闭环完成时再冻结该接口。

## 5. 安全边界

1. 各 APK 默认独立 UID、独立私有沙盒；不使用 `sharedUserId`，不借助无障碍服务偷偷读取其他应用数据。
2. 九个官方 APK 使用**同一受控生产签名身份**以支持 Android `signature` 保护的内部接口；包各自拥有独立 `versionCode`、版本发布及回滚策略。调试签名与生产签名隔离。
3. 具体权限由能力所有者声明：Notes 声明 READ/WRITE；Search 只请求需要的权限；第三方 App 走 Android 分享/用户确认，不暴露私有索引。
4. 显式约束每个 `exported=true` 的 Activity/Provider/Service/Receiver；所有对外输入均视为不可信。
5. 用 `ContentResolver.query()` 且设限；App 关闭 UI 后允许系统按需创建 Provider 进程，不主动要求目标 App 长驻。
6. Intent、Content URI 不包含密钥、Cookie、Authorization 等秘密。可授予的数据只允许最小字段与合理范围。
7. Search 只检索用户允许的来源；Home 不直接持有其他 App 的业务数据库，缓存卡片应有失效与撤权处理。
8. 部分 Android 组件服务可能需要提供 `exported=true` 才能供系统/受信客户端连接，必须按具体组件逐一审查权限，不一概设为 false 或 true。

## 6. 数据所有权（全新安装身份）

| App | 数据权威 | 衍生/缓存 |
|---|---|---|
| Search | 搜索引擎、路由和展示偏好 | 应用列表/图标/快捷方式缓存 |
| Browser | 历史、书签、订阅、脚本、站点设置 | WebView 数据/缓存 |
| Media | 媒体库、下载任务和播放列表 | DownloadIndex/Cache/媒体会话 |
| Notes | Markdown 文件与元数据（SAF 授权或内置工作区） | 搜索索引/摘要 |
| Todo | 清单、任务、重复规则 | 查询索引、提醒调度 |
| RSS | 订阅、阅读状态、信息卡配置 | 拉取缓存/全文索引 |
| AI | 历史、模型配置与凭据 | 草稿和任务回执 |
| Home | 桌面布局、Widgets 配置 | 他 App 的有限摘要投影 |
| Actions | 动作定义、受控执行记录 | 可恢复的动作状态 |

- 旧版 `dev.omniflow.omniflow` 不迁移：新 Search 使用 `dev.omniflow.search`，新八个包独立首次创建存储。
- 不需要旧数据库 schema 转换、数据迁移脚本、ZIP 恢复器。不要把“放弃迁移”解释成允许新 App 自动删除旧 App 数据；旧 APK 在用户自行卸载前原样保留。
- 本轮设计仅规定应用沙盒归属；具体文件优先策略在各域内实施，不能为减轻 Shared 而重建另一套共用存储服务。

## 7. 当前源码适配清单（2026-10-30 main）

| 当前路径/类型 | 现状 | 设计动作 |
|---|---|---|
| `native/android/RouterEntryActivity.kt` 等 | Core-owned Search/Router | 转移至 Search，保持原生首帧轻量 |
| `native/android/BrowserActivity.kt` / `MediaSniffer.kt` | Browser-owned | 转入 Browser APK，提供独立启动和公开 web.open |
| `native/android/MediaPlaybackService.kt` / `MediaDownloadService.kt` | Media-owned，已是 Media3 Service | Media APK 自己声明组件、权限、通知、持久下载 |
| `native/android/MediaCapabilityPortAdapter.kt` | Media-owned，仍在旧 Core ABI 合同中 | 复用业务校验和幂等逻辑，重新适配 Intent/Provider；不移入 Search |
| `native/android/content/DocumentsWorkspaceBridge.kt` | Notes-owned，引用旧 `WorkspaceFeatureBridge` | 改成 Notes 自己的 Flutter MethodChannel 注册，桥不依赖 Core |
| `native/android/TodoBridge.kt` | Todo-owned，构造器依赖旧 `MainActivity` | 改为 Todo 自己的 Activity/Plugin 管理、提醒权限接线 |
| `lib/src/pages/info_cards_page.dart` 等 | RSS-owned | 独立 Flutter 入口 |
| `lib/src/pages/ai_chat_page.dart` | AI-owned | 独立 Flutter 入口，不再要求 Core WorkspaceLaunch |
| `native/android/OmniHomeActivity.kt` | Home-owned | 注册独立 HOME 角色及 Widget Host |
| `lib/src/pages/action_hub_page.dart` | Actions-owned | 独立 Flutter 入口，保留无 AI 的确定性执行 |
| `lib/main_core.dart` | 旧 Core Flutter 设置与模块中心入口 | Search 过渡复用；逐步原生化设置并删除 ZIP 模块中心 |
| `WorkspaceFeatureHost`/`OptionalFeaturePorts`/`ZipProbeRuntime` | 旧宿主/ZIP 主体 | 不纳入新应用业务依赖；只保留旧分支和归档以供历史回滚 |

`source_owners.json` 当前统计：291 份生产源，Core 109，其他 182（含 full_shell）。它代表源码所有权，不等于已经出现九个独立 APK。原 `stage_module_profile.py` 生成的仍是 Core+模块验证 APK，且使用旧应用包名，因此需要替代。

## 8. 构建、签名及交付

- 所有 APK 在 `apps/<id>` 定义自己的入口、Manifest、应用名称/图标、权限、`applicationId`、`versionCode`/`versionName`；先按现有最低 API 24 的目标做编译和设备兼容核查，不能因复用历史配置而推断所有组件支持。
- 九个应用可使用统一签名身份，但是各 App 版本独立前进。签名文件和口令由开发机器环境变量提供，不进入仓库。
- 开发配置 Debug 也须具备一组相互匹配的证书，保证 `signature` 内部权限能在设备上验证。
- 每个应用只编译自己与 Shared，支持单 App 构建与全仓批量构建；首次可先构建 Debug，生产 Release/ARM64 另行验证。
- `build_app.ps1 -App media -Mode Debug` 是**规划中的新命令**，当前仓库不存在，不应直接运行；后续以真实脚本参数为准。
- 每个构建输出独立文件，建议：`OmniFlow-Media-<version>-arm64.apk`、`build-info.json`（包名、版本、Git SHA、签名证书摘要、文件 SHA-256、ABI、所含业务 owner、测试状态）。
- 支持官方 Android 安装/更新流程；Search 应用列表识别已安装关联 App，不再动态加载业务 DEX。绝不静默安装，系统确认由 Android 控制。

## 9. 分阶段开发及每个阶段的退出门槛

### F0：架构锁定、构建骨架（第一轮）

1. 从 `44bedd8` 建迁移专用工作树/分支；**不修改 main，不触发 Actions**。
2. 制作应用包名/签名方案、Shared Kotlin/Dart 模板、9 个应用入口、Gradle/Flutter 构建配置和依赖白名单。
3. 编译 9 个最小可启动 APK，至少 Search、Browser、Media 应是真正原生入口；Flutter 应用具备自身 Application/FlutterActivity/插件注册基础。
4. 实机安装同一台 Android 设备，九个包同时共存；逐一验证只安装该 App 也能启动。
5. 编译检查必须禁止业务 App 依赖整套旧 Core；记录 `build-info.json`。目前 **全部未执行**。

**退出门槛**：九个不同包名的 APK、独立启动、独立 UID，未依赖 Search；不存在 `core+feature` 复制的假独立包。

### F1：Browser/Media 原生业务迁移

- Browser WebView/标签/书签/过滤/嗅探闭环。
- Media Media3 播放、后台、下载、媒体库闭环。
- Browser→Media 的一次性交接；关闭 Browser 后播放/下载按系统许可继续；Media 不装 Browser 也能打开链接。

**退出门槛**：独立业务 + 可选协作 + 不强制后台 Browser。

### F2：Search/Notes/Todo

- Search 原生快速搜索与设置逐步迁移，保留搜索来源与路由规则。
- Notes 独立 Markdown/SAF/全文检索；Todo 独立任务与提醒。
- `notes.search.v1` 查询及 `notes.create.v1` 用户确认创建，Search 异步聚合。其他 IPC 在此框架上扩展。

**退出门槛**：未安装 Notes 时 Search 正常；安装 Notes 后可搜索/打开/创建；没有 UI 时能按需查询，无数据泄露。

### F3：RSS/AI/Home/Actions

- 每 App 自有 Flutter/原生宿主和业务仓库，Home 系统桌面角色单独验收。
- AI 调用 Notes/Actions 必须有明确的用户授予/动作审阅；Actions 在 AI 未安装时依然可用。
- 完成跨 App 投影、安全性与全量性能回归。

**退出门槛**：九个 App 相互独立，权限安全测试通过；卸载任一 App 不破坏其他 App 自身数据。

## 10. 首轮测试矩阵

| 测试项 | 必须达到的结果 |
|---|---|
| 身份 | 9 个唯一 Application ID / UID，能同时安装，不互相覆盖 |
| 无 Search | 其他八 App 单独启动并执行本地核心功能 |
| 无 Browser | Media 可以从自身 UI 打开直接 URL、播放、下载 |
| Browser 退出 | Browser 活动结束后 Media 会话继续运行；不依赖 Browser Service |
| Notes 无界面 | Search 在用户许可下可查询 Notes 的受限索引 |
| Notes 未安装 | Search 其他来源正常；隐藏/报告缺失而不崩溃 |
| 权限 | 未签署或未获许可的 App 不能调用 Notes 内部搜索/静默写接口 |
| 错误与幂等 | 写入/下载网络或进程中断后结果可追踪，未知不自动重试 |
| 数据边界 | 每 App 数据在自身沙盒；卸载一个 APK 不删除其他 App 数据 |
| 构建隔离 | APK 不包含其他 App 的业务实现、旧 ZIP 宿主或旧 Core 全套桥接 |
| 性能 | Search 冷启动不启动 WebView、Media3、其他 App Provider；必要时异步调用 |
| 安装升级 | 每 App 自己签名/版本确认，覆盖升级不干扰其他 APK |

## 11. 设计明确排除的工作

- 旧 Core 用户数据和 ZIP 业务数据迁移；旧数据库恢复兼容；旧 ZIP 安装与打包。
- 将九个 APK 合并到一个 sharedUserId 或一个进程。
- 为了联动让 Browser、Media、Notes 等长期驻留或后台相互看护。
- 第一轮即实现全模块统一搜索、任意 AI 跨应用执行、统一账号和统一数据库。
- 未经过用户单次明确授权的 GitHub Actions、CI 构建、PR 合并或生产 APK 发布。

## 12. 参考规范（设计依据）

- Android package visibility：<https://developer.android.com/training/package-visibility/declaring>
- Android ContentProvider：<https://developer.android.com/guide/topics/providers/content-provider-basics>
- ContentProvider Manifest 权限：<https://developer.android.com/guide/topics/manifest/provider-element>
- Android 自定义签名权限：<https://developer.android.com/guide/topics/permissions/defining>
- Media3 后台播放：<https://developer.android.com/media/media3/session/background-playback>
- Media3 后台下载：<https://developer.android.com/media/media3/exoplayer/downloading-media>
- Android 前台服务限制：<https://developer.android.com/develop/background-work/services/fgs/changes>
- Flutter Add-to-app：<https://docs.flutter.dev/add-to-app>

---

**验收状态**：本规范是可实施的架构设计，不代表新架构已写入仓库、编译或通过测试。下一阶段只应做 F0：独立应用骨架和构建边界；不得将设计稿当成实施结果。
