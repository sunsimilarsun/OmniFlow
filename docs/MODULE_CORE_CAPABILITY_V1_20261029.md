# R6 Core 集成总控：能力协议 v1 与 Core-only 验收边界（2026-10-29）

> **工作分支**：`refactor/r6-core-integrator-20261029`，从 `codex/r5-build-review-20261029`（原头 `78225b0`）创建。此前指定的 R5 closure 分支核对时已不再存在。没有修改 main、其他模块分支、PR 或执行 GitHub Actions。

## 1. 已完成的代码改动

- `native/android/ModuleCapabilityProtocolV1.kt`：由 Core 独占的 v1 能力发现、版本协商、请求和回执 DTO。只能解析已有签名构建目录，不下载或加载代码。API 定义对所有模块开放，但实际执行仍必须由各业务模块的类型化 Port / Android Intent 处理。
- `ModuleCatalog.kt` 与 `modules/catalog.json`：8 个可选模块、17 个可选能力和 4 个 Core 能力完全一致；此前 Native 目录遗漏的 media.sniff、media.download、media.library、notes.search、tasks.remind、ai.process、widgets.host 已补齐。
- `ModulePreferences.kt`：新增 read-only `capabilities` 和 `resolveCapability`，真实安装状态仅依据当前 APK 签名构建资产 `ModuleBuildProfile.installedIds`；用户停用状态仅来自既有 SharedPreferences，不因发现调用而初始化或开启业务模块。
- `MainActivity.kt`：既有 `dev.omniflow/router` MethodChannel 新增 `getModuleCapabilities`、`resolveModuleCapability`；**不提供任意类名、任意 Intent 或通用脚本执行接口**。
- `ModulePreferencesTest.kt`、`ModuleCapabilityProtocolChecks.kt`、`ModuleCapabilityProtocolTest.kt` 与 `tools/test_module_capability_contract.py`：增加解析、版本、停用、未安装、回执清理和跨语言目录一致性验证。
- `source_owners.json` 统一归属为 264 份生产源（原 263 + Core 新增 1），`scripts/bootstrap.sh` / `bootstrap.ps1` 同步注册新生产源和测试；Core staging 按 source owner 自动复制新 Core 类。

## 2. 可供 Browser / Media / Notes 使用的 v1 发现协议

通道：`dev.omniflow/router`（当前同一 Android App 内）；`getModuleCapabilities` 无参数，返回排序后的能力记录数组。单项查询：

```json
{
  "method": "resolveModuleCapability",
  "arguments": {
    "capabilityId": "media.play",
    "interfaceVersion": 1
  }
}
```

回执示意（Core-only 实际返回应为未安装）：

```json
{
  "schemaVersion": 1,
  "capabilityId": "media.play",
  "moduleId": "media",
  "interfaceVersion": 1,
  "available": false,
  "code": "MODULE_NOT_INSTALLED"
}
```

- 能力归属唯一：`browser` = web.open / web.reader / media.sniff；`media` = media.play / media.download / media.library；`notes` = notes.edit / notes.search。其余能力以 `modules/catalog.json` 为唯一目录。
- `core` = router.open / module.catalog / storage.saf / system.external_media_open。Core 不可禁用或卸载。
- 状态处理顺序：未知能力 → UNKNOWN_CAPABILITY；缺失构建成员 → MODULE_NOT_INSTALLED；已停用且允许停用 → MODULE_DISABLED；协议主版本不等于 1 → MODULE_INCOMPATIBLE；否则 AVAILABLE。**AVAILABLE 表示签名构建目录声明可用，而非保证具体业务调用执行成功**；调用前业务 Port / Activity 仍须校验实现、权限、请求参数与生命周期。
- 通用调用 envelope：`Request(requestId, capabilityId, interfaceVersion, arguments)`。requestId 限 1–96 个字母数字、下划线或连字符，参数名采用标识符格式且最多 32 项；具体参数 schema 由能力 owner 冻结，处理器不能信任客户端数据。当前 **没有开放泛用 `invokeCapability` RPC**。
- 回执：`Receipt(requestId, capabilityId, code, data)`，只有 code=AVAILABLE 才有 `ok=true` 且保留 data，错误回执清空 data 以防误泄漏部分结果。标准码包括 PERMISSION_DENIED、USER_CANCELLED、INVALID_ARGUMENTS、EXECUTION_FAILED、HOST_DETACHED。旧的 MethodChannel 错误如 MODULE_OPERATION_FAILED / MODULE_INIT_FAILED 仍需后续 adapter 规范化，不将它们误称为已经统一。
- **禁止模块间直接引用业务实现**。当前支持的真实调用链仍为 `OptionalFeaturePorts`、`WorkspaceFeatureHost` 固定白名单和 `FeatureEntryPoints` 已知 Activity；没有 DexClassLoader、网络类名注册表、任意动态加载，Router 指定 App 失败仍直接报错。

## 3. Core-only / Full 构建与安装真实性

- 基线 `codex/r5-build-review-20261029` **已有真实本地构建证据**：Flutter 669/669、Android 427/427、Python 340 通过/12 平台跳过、静态守卫 15/15；Core Debug APK 编译、DEX/Manifest 隔离与 v2 签名检查通过。见 `docs/MODULE_REFACTOR_R5_PORTS_20261029.md`。
- **本分支新增协议源码后**：已在本次执行环境用 `kotlinc` / `java` 运行协议定向 85 个断言；Core 协议源的本地 blob SHA 与远端一致。另直接复核 GitHub 最新目录/Native 能力 8 模块、17 可选能力、4 Core 能力完全一致，构建脚本引用与归属共 7 项静态检查通过。
- 本次执行环境**没有 Flutter SDK、Android SDK、aapt、apksigner 或 adb**；因此当前 R6 SHA 的 Flutter analyze / build、Android Gradle/JUnit、APK 体积与签名复核、模拟器和真机全部为 **NOT_RUN**。不能将继承的 R5 成功推广为新增源码已成功出 APK。
- 执行带工具链的复验：`python3 tools/module_boundary_guard.py --profile core --require-isolated`，`python3 -m unittest discover -s tools -p test_module_capability_contract.py -v`，`bash scripts/build_core_only.sh`（Windows 用 `scripts/build_core_only.ps1`），再对 FULL `scripts/bootstrap.*` 和 Flutter/Gradle 测试回归。不可绕过 preflight。
- `modules/build_profiles/core.json` 仍为 `installedModules=[]`；`full.json` 为 8 个内置模块；两者都不是已动态安装的证据。

## 4. 安装器 / 其他模块交接

当前 `BrowserSplitInstallPolicy` 与 `tools/browser_split_release.py` 已有安全预检源码，但还没有 Browser Split APK、`PackageInstaller` session 或用户操作 UI。**禁止**把这些预检或 `getModuleCapabilities` 的 `AVAILABLE` 等同于安装成功。

Android 官方 `PackageInstaller.SessionParams.MODE_INHERIT_EXISTING` 支持在系统签名/版本等条件一致时向已安装应用增加 Split APK（[Android API](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams)）；但这不等于 Flutter 页面可以独立分发。Flutter 官方说明 Android deferred component 必须以完整 AAB 编译和提交，调试版把 deferred imports 当普通 imports，且不支持只上传一部分 Dart 更新（[Flutter deferred components](https://docs.flutter.dev/perf/deferred-components)）。因此 **“可安装 Kotlin/Android Split”与“可安装全新 Flutter 页面”须独立验收**，不得因前者成功便宣布后者成功。

安装器下一步必须先使用真实匹配包名、versionCode、签名的 base+split 验证 `PackageInstaller.MODE_INHERIT_EXISTING`；确认非 Play 分发的 Flutter Dart 代码能力边界。如果无法可靠安装 Flutter UI，转向经签名验证的独立扩展 APK + 显式 IPC，禁止任意 DEX/SO 热加载。在 PackageManager 真实 splitNames、完成回执和必要重启确认前，模块中心不能展示动态安装成功。停用/安装/卸载不删除用户文件。

Browser、Media、Notes 本轮无需改业务代码：按上述能力 ID、v1 主版本和明确错误码实现各自 Adapter；已有 Port 不要并行造第二套 Router/存储/播放器。涉及公共协议的变动回到 Core 总控分支集成。

## 5. 本轮限制与后续验收

优先完成当前 R6 SHA 的 Android/Flutter 编译、Core-only APK 离线签名/启动/重启，再进行 PackageInstaller 实验。严禁无用户单次授权触发 GitHub Actions，也不创建可能触发工作流的 PR。任何本地 Debug APK 只能称测试候选，不等于设备验收。
