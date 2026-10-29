# OmniFlow 独立模块编译验证（2026-10-29）

本轮目标是分别编译 Core 及八个可选业务模块。每个可选模块只依赖 Core，由独立的 Android Library 编译，再装配一个 Core + 单模块的验证 APK。**这些产物不是可在已安装 Core 上动态追加的 Split APK，也不代表功能或真机验收完成。**

## 1. 编译边界

- `modules/source_owners.json` 是 Kotlin/Dart 生产源码的唯一归属清单；`modules/catalog.json` 登记模块与能力。
- `tools/stage_module_profile.py` 为每个 profile 创建独立生成目录，先执行源码闭包检查，只复制 Core 和选中模块的源文件。不能通过复制其他业务实现、测试桩或 friend-path 绕过依赖隔离。
- 原生 Core 放入 `:core` Android Library，选中业务放入 `:feature` Android Library；`:feature` 仅声明对 `:core` 的项目依赖。Flutter `:app` 装配两者并提供 Flutter 运行时、插件注册、共享基础资源及安装入口。
- `:core` 与 `:feature` 分别执行 Kotlin 编译。跨边界使用的契约和数据类型必须是公共 API，不能依赖 Kotlin `internal` 的同模块可见性。
- Flutter 的入口模板位于 `modules/flutter_entries/`。每个生成项目分析全部选中 `lib/`，再以 `lib/main_module.dart` 编译验证 APK；不导入完整版的组合入口。
- 模块自有 Manifest 位于 `modules/android_manifests/`。Media3 仅由 Media 声明；Browser 的网络探测保留自己的 OkHttp 依赖；Flutter embedding 编译接口版本与既有 SDK 的 engine 匹配。
- `modules/build_profiles/<module>.json` 写入 APK 的构建期成员清单。Core profile 没有可选模块，其他独立 profile 只包含一个模块。`full` 仍表示完整内置组合。

## 2. 每个验证项目的入口

| Profile | 验证入口 | 缺少其他业务模块时的边界 |
| --- | --- | --- |
| `core` | 原生 Router / Core 设置 | 不加载可选业务实现 |
| `browser` | 用户点击打开原生 Browser | 媒体发现可用；内置播放/保存依赖的模块缺失时明确提示，外部分享仍由用户选择 |
| `media` | 用户点击打开 Media 下载库与媒体 URL 输入 | 不需要 Browser 的发现类型或请求模型；保留原播放、下载和缓存引擎 |
| `notes` | Markdown 文件笔记页面 | 继续经已授权的文件工作区保存，保留写入不确定状态与恢复身份 |
| `todo` | 待办页面 | 自有任务存储与调度；Home 仅为可选显示投影 |
| `rss` | RSS / 信息卡片页面 | 缺少 Notes 时不进入笔记页面或声称已保存 |
| `ai` | AI 聊天页面 | 缺少 Actions 时不进入动作审阅或执行 |
| `home` | 用户点击打开原生 Home 预览 | 通过 Core 契约读取可选的 Todo 来源，不直接包含 Todo 数据库实现 |
| `actions` | 动作中心 | 保留确定性动作；AI 规划服务未注册时明确不可用 |

这些验证 APK 使用既有包名和版本方案，安装到同一设备会相互覆盖。AAR 是供匹配 Core/Flutter Host 组合使用的编译产物，不是无需 Core 即可启动的独立应用。

## 3. 本轮依赖拆分

Browser 吸收 R6 的媒体与文件笔记交接：不再直接编译引用 Media3、下载库或 Notes 文件写入器。内部播放使用显式同包组件与限定参数；外部播放/分享仍单独确认。Browser 内部的 Media Intent 不使用 `ACTION_VIEW`，避免被 Media 的外部分享入口丢弃私有参数。

Media 吸收 R6 的独立 URL/请求头校验、媒体库 URL 输入、外部 URL 分享入口及完成缓存证据检查。`MediaSourcePolicy` 和缓存证据类型由 Media 拥有，不引用 Browser。HTTP(S) URL 的最大长度与公共协议统一为 8192；原始签名 Query 保持不变，不跨签名自动复用。私有播放器、下载库、下载/播放服务及 PiP 接收器继续为非导出组件；对外分享 Activity 仅把验证后的 URL 交给私有播放器。

Media 的旧工作区桥接构造器使用公共 Android `Activity` ABI，Core 以相同参数类型延迟创建。Notes、Todo、Home、RSS、AI、Actions 通过公共契约或由完整版组合入口注入页面导航，避免互相直接导入业务实现。

## 4. M1 协议的实现边界

M1 的 `MediaCapabilityProtocolV1`、`MediaCapabilityRouter` 和 `MediaCapabilityPort` 属于 Core 公共 ABI。本轮将保存候选能力 ID 统一为符合既有命名规则的 `media.saved_candidates`，并保持 catalog、协议和源码守卫一致。

**`MediaCapabilityPortAdapter` 仍未实现。** 因而新的 `invokeMediaCapability` 入口在 Media 已编入但适配器缺失时返回 `MODULE_INCOMPATIBLE`；Core 不会冒充执行成功或自动改用外部应用。协议字段、错误回执和公共 API 能独立编译，不等于四个新能力已端到端接线。

既有 Media 工作区桥、原生播放/下载页面及媒体库入口继续使用原引擎。持久幂等记录、新协议的下载任务回执和候选查询适配属于后续 Media 实现，不在本轮编译验证中补造。

## 5. 本地命令与证据

在仓库根目录使用既有 Flutter、JDK 17、Android SDK 和可用的 Python 3。Windows 的商店 `python` 占位程序不可用时，通过 `-Python` 指定实际解释器路径。

```powershell
# 全部九个独立 profile，结果及日志保存在生成目录。
.\scripts\build_modules.ps1 -Output .\build\independent-modules

# 只验证指定模块。
.\scripts\build_modules.ps1 -Modules @('core', 'browser', 'media') `
  -Output .\build\independent-media

# 单独查看源码依赖闭包，不执行 Flutter 或 Gradle。
python .\tools\stage_module_profile.py --module browser --preflight
```

单个模块的等价步骤：

```powershell
python .\tools\stage_module_profile.py --module browser --output .\build\browser-independent
Push-Location .\build\browser-independent
flutter pub get --offline
flutter analyze --no-fatal-infos --no-pub lib
Push-Location android
.\gradlew.bat :app:assembleDebug :core:assembleDebug :feature:assembleDebug `
  -Ptarget=lib/main_module.dart --offline --console=plain
Pop-Location
Pop-Location
```

输出目录已存在时生成器拒绝覆盖。`build-results.json` 分别记录源码准备、Dart 分析、APK 和 AAR 编译状态；不能把仅源码检查通过写成 APK 编译通过。签名、APK/AAR 哈希及源码绑定证据由本轮最终验证记录补充。

## 6. 验证状态

以下已在本轮实际执行，范围仅限相应检查：

- Core + Browser、Core + Media 的源码闭包检查通过。
- Browser 的 R6 业务边界源码测试 14/14 通过；此结果不等于 WebView 生命周期或外部应用验收。
- 实际独立编译 Media URL、请求头、签名候选和缓存证据纯 Kotlin 文件，JUnit 7/7 通过，包括 8192 字符边界。
- 已修复 R6 合并时出现的 Browser 内部 Intent 与 Media 外部分享识别冲突，以及跨 Kotlin 编译单元的公共 ABI 可见性。

九个 profile 已实际通过各自的 Dart 分析、`:core` / `:feature` 编译、AAR 组装、APK 组装和外部 `apksigner` v2 签名核验。Core 以外的每份 APK 仅声明当前选中模块；逐文件 SHA-256 一致，AAR/DEX 未混入其他业务实现。九个项目的 Core AAR SHA-256 完全相同：`d46a3ddc64ad2a12a407f6ffb52268769cc38aaaf8545a3f27fde9bd7adbde35`。

| Profile | 编译 | 产物隔离 | APK v2 签名 |
| --- | --- | --- | --- |
| Core | 通过 | 通过 | 通过 |
| Browser | 通过 | 通过 | 通过 |
| Media | 通过 | 通过 | 通过 |
| Notes | 通过 | 通过 | 通过 |
| Todo | 通过 | 通过 | 通过 |
| RSS | 通过 | 通过 | 通过 |
| AI | 通过 | 通过 | 通过 |
| Home | 通过 | 通过 | 通过 |
| Actions | 通过 | 通过 | 通过 |

RSS 是纯 Dart 业务，原生 feature AAR 无业务类；其 Flutter 实现由该 profile 的验证 APK 单独编译。AAR 只承载原生库，不包含可独立热装载的 Flutter 页面。

本轮全量 Flutter 675/675；后续 Notes 分析警告修正后定向 9/9；最终 Android/JUnit 449/449（79 类、零跳过/错误）；Python 400 项登记，388 通过、12 项平台/符号链接权限跳过；15 个静态守卫通过；最终静态分析无 error、无 warning，保留 66 项 info。

独立编译额外发现并处理了两个问题：Notes 归属清单仍包含已退出 Room 的 `NativeContentSuggestions.kt`，现移出生产目录、仅在 `scripts/retired/` 保留用于安全清理旧 Host 的字节参照；Media 单库的 `annotation-experimental` 解析版本与完整 Host 不同，已对齐既有完整 Host 的 1.4.0。没有重新引入 Room 或升级根锁文件。

回归中的测试夹具已修正：SAF 测试 Provider 的文档 ID 改为单调编号，避免删除笔记后覆盖备份 ZIP 的身份；Todo/Home 用安装成员缓存模拟另一个签名构建的模块缺失，而非调用尚未开放的停用开关。保留原数据、发布版本和回执断言，没有扩大模块停用权限。

证据目录：`D:/Android/Builds/OmniFlow-independent-modules-20261029/`。`validation/` 保存各模块源码、AAR/DEX 和签名报告、完整测试日志；`artifacts/` 汇总九份 APK、一个公共 Core AAR、八份业务 AAR及 SHA-256。最早的依赖缺缓存和编译失败日志保留于 `attempt01`～`attempt03`；最终有效构建分别来自 `attempt02`、`attempt03`、`attempt04`，对应关系及哈希由最终 `build-info.json` 固定。未选模块的源码数量仅作构建时历史统计；所选源码哈希与实际二进制定义始终严格核验。

未执行设备安装、运行时权限、后台媒体、真实网络/AI API、SAF Provider、覆盖升级或动态 Split 安装验收。本轮不触发 GitHub Actions，也不把本地验证 APK 当作已经核验的云端下载交付。
