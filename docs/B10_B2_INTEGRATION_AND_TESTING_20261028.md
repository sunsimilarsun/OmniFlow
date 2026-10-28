# B10 B2 首轮集成与测试修复 · 2026-10-28

**基线**：B10 `839af0361eb40c28dca731efe4daf73f26a6de34`。**本轮分支**：`integration/b10-b2-verified-candidate-20261028`，待 B10 总控验收，绝不直接修改 `main` 或原本地未提交 `docs/ROADMAP.md`。本报告内容均以对应 GitHub 已提交代码为准。

## 已提交实际修改

| 来源／问题 | 代码接线／修复 | 重要边界 |
| --- | --- | --- |
| PR #110 | Flutter 已有 `showSourceLabels` 选项落入设置；原生 Router + Browser 实际按同一持久偏好渲染来源文字或纯图标，并保留无障碍描述和目标 ID | 不另建浏览器偏好，不更改指定 App 失败行为 |
| PR #111 | 原生 Router AI 按钮从占位提示改为已存在 Flutter Host `ai_handoff`；复用 S07 `RouterAiHandoff` 分类、B09 动作审阅页及 B07 聊天预填 | 不自动发送聊天、不自动解析执行动作；Intent 不存储持久草稿 |
| B10 手工合流 | 处理两条来源 PR 唯一共享冲突 `native/android/RouterEntryActivity.kt`，保留两者功能 | 不把两份 Source PR 直接合进 `main` |
| P0 静态守卫 | 修正 5 个过时 Python 断言（B3.2b、M01、SavedReuse、NativeHost、static_check）。逐条定位到当前 `PlaybackSessionOwner`、PROCESS_TEXT Host 和已退出邮箱的实际工作区 | 依然严格检查严格离线无网络回退、下载不重复入队、只暴露 PROCESS_TEXT、单原生 Router |
| P0 AI widget 测试 | 用最多 30 次有限 Flutter fake-async pump 替换流式启动 `await api.started.future` 的无限等待，缺失事件会产生直接断言失败 | 不是伪造流式成功，也没有删除断言 |

## 当前可信证据

- Kotlin 1.9 / JDK21：与 GitHub blob SHA 完全一致的独立 `SearchUiContract.kt` + `SearchUiContractChecks.kt` **32/32 实际编译执行通过**；`WorkspaceContract.kt` + `WorkspaceContractChecks.kt` **18/18 实际编译执行通过**。这个证据仅涵盖无 Android SDK 依赖的纯 Kotlin 契约。
- 对新旧媒体、Flutter Host、输入路由和 5 个守卫的 **16/16 定向源码语义/标记检查匹配**。这些是静态核对，并非执行原有 Python 脚本。
- 先前 PR #110/#111 自动 Actions run 分别为 `40623916769` / `40623926902`，android job 返回 **steps=[]**，无 Android 编译或测试开始的证据。合流分支不能沿用这些运行记录当作成功验收。

**仍未运行**：Flutter `analyze` 和全量 `flutter test`（历史 B10 为 627 pass / 25 fail）；五个改过的 Python 守卫实际脚本；Android Gradle / Robolectric（历史缺 `android-all-instrumented-15-robolectric-12650502-i7.jar`）；完整 Debug APK、SAF Provider/外部修改、真机输入法/旋转/后台通知/升级测试。

## 总控下一次执行关卡

1. 对此 **同一候选 commit** 先运行 `python3 tools/static_check.py` 和修复的四个 `tools/verify_*.py`，出现真实失败按首个断言修复，不屏蔽检查。
2. `flutter analyze --no-pub --no-fatal-infos`；定向 `flutter test test/search_ui_preferences_test.dart test/workspace_launch_test.dart test/router_ai_entry_test.dart test/ai_chat_page_test.dart`；随后完整 `flutter test`。严格记录新通过/失败数量，不把 B10 历史失败当作新候选的结果。
3. `./gradlew :app:testDebugUnitTest`；核验真实 Robolectric 依赖已下载且业务断言进入。缺依赖时只报阻断。
4. 原生 Host/bootstrap 双平台、APK、Router→AI（空输入/问题/完整和不完整指令/双击/IME）、Browser/Router 共享来源显示和无障碍。
5. 旧 B05 Room / Todo SQLite 仍为权威；单实体文件迁移必须通过完整恢复链再切换写入主源。备份、Storage Manager、Home 真实数据仍未验收，不应因本轮 UI 接线宣称完成。

## 关联

- 原 B10 审计：`docs/B10_SYSTEM_AUDIT_20261028.md`
- 来源交接：`docs/dev_handoffs/27_b10_source_dock_labels.md`、`docs/dev_handoffs/28_b10_router_ai_entry.md`
- 来源 Draft：PR #110、PR #111，保留待 B10 合并后的回归判断。

**当前状态：INTEGRATED_SOURCE_CANDIDATE / G5 NOT RUN / legacy authority retained。**


## P0 后续测试隔离修复（同一集成候选分支）

以下为源测试夹具修复，并**未运行 Flutter**，不能计为解决了多少项全仓失败：

| 测试源文件 | 原因与修复 | 影响边界 |
| --- | --- | --- |
| `test/ai_trace_privacy_test.dart` | 测试只有旧版 `SharedPreferences.setMockInitialValues`，而 B07 存储使用 `SharedPreferencesAsync`。改为每例独立的 `InMemorySharedPreferencesAsync.empty()`、恢复之前平台实现，并新增隔离回归。 | 保留删除源、拒绝旧引用复活和坏记录预检断言 |
| `test/action_context_entry_test.dart` | `ContentDetailPage.initState` 创建 `AiTracePrivacyService()`，间接使用异步平台；增加同一异步内存存储夹具。 | 保留准确内容身份和版本变更阻断动作测试 |
| `test/ai_content_process_page_test.dart` | 跳至 `AiTraceSnapshotPage` 时默认 `OperationCheckpointStore()` 使用异步平台；增加隔离夹具。另将 `await api.emitted.future` 在 Widget fake-async 中改为有限 30 帧 pump，未启动会直接断言失败。 | 保留 AI 外发授权、源变化阻断和中断处理测试 |
| `test/ai_r3_draft_review_test.dart` | 同一 AI 历史/快照 UI 路径可能初始化异步 B11 检查点；增加隔离夹具。 | 保留外发审批与单独 B05 保存审阅 |

工程已经声明 `shared_preferences_platform_interface: ^2.4.2` 为 dev dependency，`pubspec.lock` 锁定 2.4.2；无需引入新依赖或手改 lock。本轮沿用现有 `test/ai_trace_privacy_ui_test.dart` 的异步 mock 模式，不修改生产持久化层，不更改安全策略。

相应源提交：`ecf077d`、`d49f4c5`、`f2e92ba`、`eeb23e0`。远端四个测试文件回读，19/19 针对新增夹具和旧断言的标记检查匹配，**仅为静态核对**。Kotlin 50/50 SDK-independent 契约已在本轮 Linux/JDK21 环境重新实际编译运行；与 Android 设备运行无关。

**验收优先顺序**：在 Flutter 3.35.7、Dart 3.9.2 与现有 lock 下先跑
`flutter test test/ai_trace_privacy_test.dart test/action_context_entry_test.dart test/ai_content_process_page_test.dart test/ai_r3_draft_review_test.dart test/ai_chat_page_test.dart`；失败逐条保留堆栈，不能将其全部归入偏好 mock；随后跑 `flutter test` 全量对照原 25 项清单。

## Windows 本地自动验证收口（后于上述源码交接）

续接基线为`c9d8babbffbac05b5e0d53862b25d0d2a1f25756`；受测代码和测试树已提交为`0e049cbf59de028524cd03a77eeb3c22549ee8b6`（包含前一修复`f905979`），之后仅更新验证文档。本节记录实际执行，前文SOURCE_ONLY/NOT_RUN保留为当时交接快照。main与真实旧业务数据未修改；用户明确选择本轮先完成自动验证、真机验收稍后进行。

### 实际修复及根因

- Kotlin完整编译发现`BrowserChromePanel.kt`两处`"使用$name搜索"`将中文后缀并入变量标识符；改为`"使用${name}搜索"`，保留原来源ID与无障碍说明。
- `OperationCheckpointStore`的静态写入队列在空闲时仍保留已完成Future及旧异步Zone，导致后续独立Widget上下文中的保存无法继续。新增连续两个Widget Zone的回归先复现1通过/1失败，再以空闲时按identity释放队尾修复；失败仍返回原调用者，后继写入保持顺序。新增首写失败后继成功回归，没有reset测试后门。
- 修正AI/Action/Storage小屏测试中未重建启用状态、惰性控件未构建、焦点抢滚、未指定滚动容器、过宽弹窗Finder等夹具；修正异步偏好初始化、毫秒时间契约、不可变集合及Home批次时间。隐私测试将关联/独立会话的样本输出区分，并加强独立数据保留断言。
- Windows Python默认GBK解码Node的UTF-8中文输出会令读取线程异常、`stdout=None`；JS测试进程显式UTF-8并有界超时。实际JavaScript及原正文断言仍执行，没有吞异常或跳过。
- S09证据保全结果补充“未切换业务权威”，明确原件保留、冲突仍待人工审阅。
- 真正执行Android测试后，修复DocumentsProvider夹具的旧query传输适配、调用Android JSON的JUnit类缺少Robolectric runner，以及Room夹具错误地在主线程运行。Provider测试使用局部resolver shadow转发真实Bundle入口，仍执行Provider校验和真实文件IO；Room测试在后台worker运行整个Before/test/After，不启用`allowMainThreadQueries`或默认返回值。

### 本轮执行结果

| 项目 | 本轮真实结果 |
| --- | --- |
| Flutter候选基线 | 641通过、22失败，80秒；与历史25项的测试总数不同 |
| Flutter修复后全套 | **666项全部通过**，87秒；包括新增3项checkpoint回归，无新增skip |
| Flutter analyze | 0 error、0 warning、62项info |
| Python全套 | **362项：354通过、8平台/权限跳过，0失败/错误** |
| 15个静态守卫 | 实际脚本全部通过 |
| Android运行库 | 13与15真实jar均通过官方SHA-512及jar目录检查；标准Android资源测试保持开启 |
| 原先阻塞的22项JVM回归 | **存储7项+Todo15项全部通过**，0失败/跳过/初始化错误；已执行生产API业务断言 |
| 全套JVM | **387/387通过**，0失败/跳过/初始化错误，75秒；含31项真实Room数据层回归 |
| Host最终同步 | 根包生产/测试162个文件逐一SHA-256一致；content递归同步检查通过 |
| 最终源码Debug APK与签名 | **通过**，assembleDebug 49.9秒；APK v2签名校验通过，证书与旧R3构建一致 |
| 真机/覆盖安装/实际Provider/断电与外部编辑 | **NOT_RUN，按用户明确要求稍后进行** |

原始JVM尝试中的编译、夹具初始化失败单独保留；汇总按每轮真实新XML与开始时间过滤，不混入历史报告。Robolectric只固定官方校验的本地依赖解析，不关闭资源测试、降低Android检查或冒充手机验收。

本地APK源提交`0e049cbf59de028524cd03a77eeb3c22549ee8b6`；包名`dev.omniflow.omniflow`、版本`0.3.0+9`、minSdk24/targetSdk36，含arm64-v8a/armeabi-v7a/x86_64；177,330,955字节，SHA-256为`a05385e8cc38047015e1045348f13b3c60b8f9f1e47357ca39c8c93a6fdf6621`。这份记录是本地编译与产物核验，不是已完成Actions下载交付或实机覆盖升级。

### CI与交付边界

[Actions #40626719536](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40626719536)对应续接基线`c9d8bab`。GitHub API确认android步骤为空、工件0个；失败注释明确是近期账户付款失败或支出限额。它不能作为新源码编译失败或成功的证据。最终源码的CI/工件情况应重新按精确SHA核对，不以本地APK冒充Actions下载交付；工件成功上传后的既有保留期为3天。

证据目录：`D:/Android/Builds/OmniFlow-b10-validation-20261028/`，含基线/最终全套日志、红测、完整JUnit XML、每轮命令与结果JSON、运行库官方校验、初始Actions元数据/注释/工件清单及最终构建记录。

### 下一次真实设备验收

本轮未执行安装、卸载、清数据或真实迁移。设备连接后，以同一受测SHA和同签名APK执行以下清单；涉及SAF撤权/外部编辑/迁移的场景使用专门测试工作区和样本，不以用户原始资料试错。

| 场景 | 必须核对 |
| --- | --- |
| 覆盖升级 | 安装前核验现有包与签名；同签名覆盖后旧规则、内容、待办、订阅及下载保留，不卸载或清数据 |
| Router/Browser | 中文IME、返回/旋转/字体缩放；同一来源标签偏好立即生效且图标可访问；指定App失败不自动换目标 |
| Router→AI/B09 | 空输入、普通问题预填、已知/不完整指令审阅、手动发送/取消/双击；无API Key/网络错误时输入可找回，无自动动作或审批重放 |
| 内容/Todo | 新增独立测试样本后重启、搜索、原ID跳转、归档/重复事项/提醒；实机通知和系统调度与业务状态分别核对 |
| SAF/隐私恢复 | 测试树撤权、外部修改、部分文件/进程中断；保留双方证据，不误报权威切换；删除清理跨进程恢复仍是待完成边界 |
| Media/Home | 后台音频/焦点/通知/离线不回网；Home真实RSS/API快照及跳转；未接通的Todo/Memo摘要、统一任务中心不标为完成 |

本轮自动回归不表示全模块文件迁移、完整备份恢复、持久Router AI草稿/自动单次发送、Home事项producer或统一任务中心已完成。PR继续保持Draft，等待后续范围与实机验收。
