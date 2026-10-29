# OmniFlow

Android 本地优先的信息助手，围绕“搜索 → 阅读/播放 → 保存 → 检索 → AI 辅助 → 确认行动 → 备份恢复”组织功能。Core 提供入口和模块装配，Browser、Media、Notes、Todo、RSS、AI、Actions 与可选 Home 各自拥有业务能力。

当前工作基于 ZIP 修复分支 `a57d0a5`，先完成 ZIP 操作反馈与验证闭环。功能边界、当前源码事实、后续负责人和验收标准统一见 **[功能设计与实施路线](docs/PRODUCT_IMPLEMENTATION_PLAN_20261029.md)**。

| 入口 | 用途 |
| --- | --- |
| [功能设计与实施路线](docs/PRODUCT_IMPLEMENTATION_PLAN_20261029.md) | 当前产品范围、问题、P0–P4 顺序与本轮验证记录 |
| [当前架构](docs/ARCHITECTURE.md) | Core、业务模块和两种安装链路的真实关系 |
| [路线导航](docs/ROADMAP.md) | 当前计划入口及隔离保存的历史路线 |
| [Z1 ZIP 格式](docs/ZIP_MODULE_Z1_20261029.md) | 签名测试包机制；其中阶段环境/验证结论按对应提交理解 |
| [工程操作约定](AGENTS.md) | GitHub Actions 逐次授权、构建与交付边界 |

**当前 ZIP 只接受 `z1_probe` 测试模块。** 它通过自检后，也不会把 Browser、Media 等业务模块标为已安装。业务 Split 与 Z1 ZIP 使用各自的状态源；Core-only 最小工作区不包含完整 Flutter 业务页面。实际编译成功、ZIP 验签成功、设备加载成功与业务可用分别记录。

源码入口为 `lib/`、`native/android/`、`modules/` 和 `scripts/`；生成的 `android/` 不是独立源码。新增数据采用文件优先路线，不进行旧业务记录迁移。当前修复只做本地工作，不触发 GitHub Actions。

<details>
<summary>历史阶段记录（不作为当前架构、任务顺序或验证结论）</summary>

以下保留原 README，记录 B10、R0–R6、Split 与 Z1 各阶段。文中的“当前”“尚未”“已完成”均指对应阶段和提交；与上方现行入口冲突时，以当前源码及本轮实际验证为准。

> **Z1 应用内 ZIP 动态代码实验（2026-10-29，独立分支）**：Core 新增非导出 ZIP 实验安装页、同 Core APK 签名证书的 JAR 验证、SAF 私有只读文件暂存、固定探针 DEX 动态加载及版本回退。只允许 `z1_probe` 测试包，不是 Media/Browser/Flutter 模块的真实 ZIP 安装交付；旧 Split APK 方案保留。Android/Flutter 编译与真机加载尚未验收，不触发 GitHub Actions。见 [Z1 实验与验收说明](docs/ZIP_MODULE_Z1_20261029.md)。

> **本地动态 Split 交付（2026-10-29）**：已实际编译并验证 Core、Media、Browser、Home 四份同版本同签名 APK，Core 无可选业务实现。无需额外配置 Split；五个 Dart 模块仍缺 deferred 编译/加载路径。设备安装验收 NOT_RUN（无连接手机，模拟器未启动）。[产物、验证与阻塞](docs/LOCAL_DYNAMIC_SPLIT_BUILD_20261029.md)。未触发 Actions，未改 main。

> **Core 通用模块安装器 M3（2026-10-29，独立候选）**：Core 新增本地 Split APK 选择/预检、显式确认、PackageInstaller MODE_INHERIT_EXISTING 提交与系统回执、单会话持久守卫；模块中心接入本地安装并区分 dynamic_split。纯 Kotlin AXML/模块身份测试 8 项与 Android API 轻量桩编译通过；远端源码与 Manifest/入口静态核对 15/15。**尚未运行真实 Flutter/Gradle、签名 APK、Android 真机 PackageInstaller，不可宣称动态安装已通过设备验收。** 见 [M3 交接](docs/GENERAL_MODULE_INSTALLER_M3_20261029.md)。未触发 GitHub Actions、未合入 main。

> **Media M2 原生动态 Split 实验（2026-10-29，独立分支）**：新增 Core-only base + on-demand Media 的构建配置转换、同版本/签名的 APK 证据校验入口，以及 Android PackageManager 对真实 media splitNames 的只读发现。离线 Kotlin 模拟重复下载 13 项检查、Split Gradle 模板 5 项检查通过。**本次环境缺 Flutter/Android SDK/ADB，实际 Core+Media / AAB / Split APK 构建和设备安装 NOT_RUN；仍无 PackageInstaller UI。** 未触发 GitHub Actions。见 [M2 交接](docs/MEDIA_M2_BUILD_AND_SPLIT_20261029.md)。

> **独立模块编译已完成（2026-10-29，本地候选）**：Core、Browser、Media、Notes、Todo、RSS、AI、Home、Actions 九个组合均已实际生成独立 Android Library AAR 和 Core＋单模块验证 APK。跨模块 Kotlin 编译、逐文件源码一致性、AAR/DEX 隔离及九份 APK 签名核验通过；九个项目使用字节相同的 Core AAR。Flutter 675/675、Android/JUnit 449/449、Python 388 通过/12 平台权限跳过。构建入口为 `scripts/build_modules.ps1`，详见[独立编译与产物边界](docs/INDEPENDENT_MODULE_BUILD_20261029.md)。验证 APK 同包名、安装时相互覆盖；尚非可动态安装的 Split。未合并 main、未触发 Actions、未做真机验收。下方保留此前各阶段记录。

> **R6 Core 总控能力协议 v1（2026-10-29，独立分支）**：从已实际本地编译 Core-only 的 `codex/r5-build-review-20261029` 派生；补齐 Native/JSON 21 项能力一致性、按签名内置状态和协议版本发现能力的 Router RPC，以及统一请求/回执结构。纯 Kotlin 定向 85 项、GitHub 跨文件静态核对 7 项通过。**新增 R6 代码尚未重跑 Flutter/Android 编译与设备验收，且未实现动态下载安装。** 见 [R6 Core 协议交接](docs/MODULE_CORE_CAPABILITY_V1_20261029.md)。未触发 GitHub Actions。

> **R5 本地编译验证（2026-10-29，独立测试候选）**：基于 `b4b4d78` 完成实际 Core-only APK 编译及完整版原生编译；Flutter **669/669**、Android/JUnit **427/427**、Python **340 通过/12 平台跳过**、静态守卫 **15/15**。修复 Windows Core 构建脚本、基础依赖与 Manifest 配置、遗留测试接线。Core 的 76 份源码与工作区一致，实际 DEX 未混入可选业务模块、Media3、Room、OkHttp。**尚未真机验收，Split 模块安装仍未实现；没有触发 Actions 或合入 main/B10。** 安装包与完整校验记录见 [R5 第二阶段交接](docs/MODULE_REFACTOR_R5_PORTS_20261029.md)。

> **历史 R5 第一阶段（2026-10-29）**：四个业务 MethodChannel 改成 Core 轻量 handler + 首次调用才创建的 Notes/Todo/AI/Actions 桥；Media3 会话从 MainActivity 移至 MediaWorkspaceBridge；Flutter 新增 main_core.dart 与独立 full UI 组合层。该阶段的 Core 直接依赖阻塞和“尚无 APK”结论已由上方后续验证补充；原始过程见 [R5 开发交接](docs/MODULE_REFACTOR_R5_CORE_20261029.md)。

> **R4 模块边界（2026-10-29，独立分支，仍非独立 APK）**：为 Core + Browser/Media/RSS/Notes/Todo/AI/Home/Actions 明确 250 份源文件唯一归属；Core 打开 Browser/Media/Home 改为可缺失的组件契约；Browser 增加经确认的第三方播放器选择（无需通过内部 Media）。已运行纯 Kotlin 19/19、Python 10/10、GitHub 源归属 250/250；完整 Flutter/Android APK 和 Split 安装尚未验收。见 [R4 交接](docs/MODULE_BOUNDARIES_R4_20261029.md)。

> **Browser 可安装模块 P0（2026-10-29，独立候选）**：已提交本地/网络共用 Split APK 预检（Kotlin 40/40）与签名发行描述生成器（Python 8/8）。现有浏览器仍编入 base APK，尚无 Split 工件、模块安装器或可使用的本地/网络安装 UI。详见 [P0 交接](docs/BROWSER_SPLIT_INSTALL_P0_20261029.md)。

> **R3a 已退出 UI 清理（2026-10-28，独立分支，未验收）**：删除不可达的 B05 旧内容 UI；Action Hub 保存改接新的 Notes/Fresh Markdown，核对原文件回执。尚未运行 Flutter/Android 全量测试。见 [R3a 交接](docs/MODULE_REFACTOR_R3A_PRUNE_20261028.md)。

# OmniFlow

> **R2 文件优先去 Room（2026-10-28，独立分支、未验收）**：新 Notes/S00 SAF 工作区已直接接入 MainActivity，删除旧 ContentBridge/Room DAO/Database/Repository 与旧快照代码；Gradle 不再注入 Room/KAPT，Home 仍保留 Todo SQLite。见 [R2 代码与验证](docs/MODULE_REFACTOR_R2_ROOM_DECOUPLING_20261028.md)。**未经用户批准不触发 GitHub Actions，也不创建自动触发 Actions 的 PR。**

> **R1 去兼容切片（独立 Draft）**：已删除退出的邮箱页面/清理脚本及旧工作区回调，统一原生→Flutter 信箱，Todo 精确跳转不再通过第二 MethodChannel；核心 Room 旧代码尚未物理清除。详见 [R1 实际交付](docs/MODULE_REFACTOR_R1_LEGACY_REMOVAL_20261028.md)。R0/R1 均未完成全量 Flutter/Android 验收。


> **模块化重构 R0（2026-10-28，独立 Draft）**：引入原生模块目录、持久开关及 Flutter「模块中心」，第一批只有 Browser 完整接入禁用守卫；AI/RSS/Notes/Todo/Media/Home/Actions 暂不允许假停用。尚无动态下载安装、全量 Android/Flutter 编译或 APK。参见 [R0 交付与验证](docs/MODULE_REFACTOR_R0_20261028.md)。

**数据存储范围已调整（2026-10-28）**：用户明确放弃全部旧版笔记及其他旧业务记录，后续仅为**全新创建的数据**实现文件优先存储、搜索和备份恢复。取消旧 Room/SQLite 业务数据迁移、旧 ID/关系兼容和 D2 旧 NOTE 试点。现有 B10 APK 仍按当前源码使用旧仓库，代码未因本声明自动完成切换；详见[全新数据决议](docs/batch_b/FRESH_DATA_DECISION_20261028.md)。

Android 本地优先的信息与交互助手：原生快速搜索连接指定App、浏览器与媒体；按需工作区提供内容、笔记、待办、信息卡、AI和动作审阅；可选Home展示应用、Widget及轻量摘要。

## 当前工程入口

**B10基线：`7018c90c62d3969cb0026c6b5e35f27f68308afc`，2026-10-28。** [PR #112](https://github.com/sunsimilarsun/OmniFlow/pull/112)已合入 `integration/batch-b-b10-20261028`，尚未合入main。

- [全工程功能盘点与实施路线](docs/ROADMAP.md)：已实现、部分接线、待开发、工作包、依赖与验收；后续开发从此开始。
- [当前架构与目标契约](docs/ARCHITECTURE.md)：领域权威、开放文件、AI回执、投影、备份与模块边界。
- [产品与v0.17.1交互说明](docs/product/OMNIFLOW_PRODUCT_AND_UI_DEMO_V0.17.1.md)：HTML原型意图；原型不等于Android实现。
- [B10自动验证记录](docs/B10_B2_INTEGRATION_AND_TESTING_20261028.md)：对应提交的真实测试证据。
- [Batch B协作入口](docs/batch_b/README.md)：数据约束、文件owner和历史前置记录。
- [全新数据决议](docs/batch_b/FRESH_DATA_DECISION_20261028.md)：取消一切旧业务数据迁移；新 Notes/Todo/RSS等从空白数据集直接文件优先。
- [F0/F1新Notes首批接线](docs/F0_F1_FRESH_PRIMARY_NOTES_20261028.md)：常用备忘录→`Notes/Fresh`文件权威、明确SAF授权、每批10条按需标题/正文/标签搜索；其它旧业务入口、Router拼音搜索及完整备份恢复仍待接线/执行验证。
- [F0旧业务入口与迁移退出](docs/F0_LEGACY_DATA_ENTRY_RETIREMENT_20261028.md)：关闭B05入口/搜索/详情/旧迁移RPC、隐藏Home旧备忘录卡，外部文本、Browser Reader、RSS保存和Todo笔记关联改用新文件笔记；全部仅在独立Draft，尚未完成全App领域切换或运行验收。

## 已有能力与主要缺口

| 范围 | 当前能力 | 重点缺口 |
| --- | --- | --- |
| Router / Browser | 唯一原生搜索、指定App、中文/拼音、本机与B05/Todo搜索、共享来源标签；多标签/Reader/采集/脚本/过滤 | 新文件Notes搜索、入口一致性、站点与设备兼容 |
| 内容 / Notes / Todo | Room内容与Markdown笔记、摘录/来源/标签/FTS；SQLite待办、重复/子任务/提醒 | 新建Notes直接文件权威、新记录备份恢复、文件JSON/ICS业务接线 |
| RSS / Info / Home | RSS/API真实业务、Home信息卡与可选桌面/Widgets | Todo/提醒/Memo真实producer与精确跳转、统一Info入口 |
| AI / 动作 | 真实聊天/SSE、外发审阅、保存追溯、有限动作确认；Router已分流并预填 | Router凭据注入、可靠消息回执/持久草稿、单次发送与全入口隐私清理 |
| Media | Media3后台播放/PiP/持久下载/暂停恢复/离线复用 | 真机后台/离线验收、持久媒体库、系统任务聚合 |
| 用户文件 / 备份 | SAF、候选/历史/保全、独立文件笔记；备份预检与状态组件 | 成组日常写入、外部编辑协议、真实备份恢复、Storage Manager总入口 |

当前B10已有旧业务数据仍由原Room/SQLite/配置仓库管理，不能因为出现.md或codec就视为文件主链已实现。新路线**完全舍弃旧记录的迁移和兼容**：优先建立新建Markdown笔记的统一入口、独立读写与搜索、可恢复备份；再按新记录扩展Todo、RSS等领域。不会在安装升级时无提示物理删除设备上的旧数据。

## 验证与APK

已有受测源 `0e049cb` 的Flutter **668/866**、Android/JUnit **387/387**、Python **354通过/8平台权限跳过**、静态守卫 **15/15**；Analyze **0 error、0 warning、62 info**。合并树与候选一致；`7018c90`本地重新构建及同证书签名校验通过。本轮规划审计没有重跑全套，亦发现了现有测试未覆盖的入口/持久回执问题，见路线图。

[下载B10本地构建测试预发布](https://github.com/sunsimilarsun/OmniFlow/releases/tag/omniflow-b10-debug-20261028-7018c90)。Actions [#40631869438](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40631869438)受账户付款/限额阻塞，零步骤、零工件；Release附件不代表CI通过。真机、覆盖升级和真实SAF仍待验收；**旧数据迁移已取消，不列为新版本门禁**。

工具链沿用Flutter **3.35.7** / Dart **3.9.2**、JDK17及既有Android SDK；`pubspec.lock`已经跟踪。先验证实际PATH版本，使用项目既有bootstrap；编辑 `native/android/` 与脚本，不能仅改生成 `android/`。

```powershell
flutter --version
flutter pub get
powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1
flutter analyze --no-fatal-infos
flutter test
python -m unittest discover -s tools -p 'test_*.py' -v
Push-Location android
.\gradlew.bat :app:testDebugUnitTest --no-daemon
Pop-Location
flutter build apk --debug
```

以上是验证命令，不是已执行声明；Python/Flutter须指向已配置的真实运行时。另运行本次变更所需守卫和Host同步检查。Linux/macOS使用 `bash scripts/bootstrap.sh` 和 `./gradlew`。

APK交付默认遵循[AGENTS.md](AGENTS.md)：对应SHA的Actions构建并成功上传工件，确认下载链接及3天保留期；受阻时准确报告，不能把本地路径当作下载交付。

## 文档和范围

- [新数据范围](docs/batch_b/FRESH_DATA_DECISION_20261028.md)、[存储与身份约束](docs/batch_b/STORAGE_CONTRACT.md)、[新数据验收](docs/batch_b/MIGRATION_ACCEPTANCE.md)、[公共文件归属](docs/batch_b/MODULE_OWNERSHIP.md)。
- [媒体规格](docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md)、[信息源设计](docs/INFO_SOURCES_CODEX_DESIGN_20261026.md)、[凭据约束](lib/src/security/CREDENTIAL_STORE_CONTRACT.md)。
- [历史B10审计](docs/B10_SYSTEM_AUDIT_20261028.md)、[历史R3构建](docs/R3_LOCAL_BUILD_20261027.md)、[邮箱退出边界](docs/R00_MAIL_RETIREMENT_20261026.md)。

邮箱 OAuth/客户端已退出产品范围。R1 分支还物理删除旧 `/mail` 停用页与启动凭据清理，旧 `mail`/B05 内容导航统一为不可用；不读取/擦除其他用户密钥或文件。旧 PRD/API 和历史 handoff 只作为事实存档，当前开发以实际分支代码为准。

</details>
