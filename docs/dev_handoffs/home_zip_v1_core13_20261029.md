# OmniFlow · Home ZIP v1 / Core 13 独立开发交接

- **固定代码基线**：`8a1781ce74066f1f2d061462d41196d21b39eaa6`
- **开发分支**：`feature/home-zip-v1-20261029`
- **Core 版本**：`0.3.4+13`（Android `versionCode=13`）
- **当前状态**：Home ZIP 源码和本地构建/验签脚本已提交；**未完成真实 Android 构建、签名 ZIP 产出或设备验收，禁止标注 Release-ready**。
- **Core 端安全需求**：GitHub Issue [#127](https://github.com/sunsimilarsun/OmniFlow/issues/127)；Home 不修改 Core-own 文件。
- **GitHub Actions**：本轮未触发、未授权；main 未合并。签名密钥不写入仓库。

## 1. 实际源码检查结论

从固定 SHA 核对 `AGENTS.md`、`modules/source_owners.json`、`modules/catalog.json`、`modules/build_profiles/home.json`、Core ZIP 与组件工厂、Home 全套原生布局/Widgets/快照源码、Home 既有测试。

以下现有实现予以保留，没有重新设计第二套数据仓库：

- `OmniHomeActivity`：Android 原生多页面 launcher、快速搜索、应用固定/排序、页面手势、系统 HOME 角色请求/预览；
- `HomeLayoutModel/Store`：1–5 页、3–6 列、AtomicFile、revision CAS、应用与卡片位置、重启恢复和旧布局保留；
- `HomeWidgetCoordinator/State`：真实 `AppWidgetHost(41201)`、持久绑定事务、系统授权/配置、尺寸变动、重启恢复、准确释放 ID；绝不捏造 WidgetId；
- `HomeProjectionPortAdapter/HomeSnapshotStore`：可选生产者推送的有界只读 RSS/信息卡/Todo 投影，Home 不持有任务/笔记/RSS 真相；
- `HomePortableLayout/Json/StoragePlan`：可移植布局的 DTO/编码、严格预检（**并非已接 SAF 文件读写的导入导出**）。

## 2. 本分支实际提交的功能

### Home ZIP 宿主

新增 `HomeZipEntry`，放在 Home 拥有的 `native/android/HomeProjectionPortAdapter.kt`，确保模块源码分组及 `stage_module_profile.py` 能将其编译进 Home DEX，无需修改 Core 文件。

- 实现 `ZipSystemHostedModuleEntrypointV1` 与 `ZipModuleProviderEntrypointV1`；
- `moduleId=home`、`selfTest()=OMNIFLOW_HOME_ABI_V1`、`createHomeProjectionPort()`；
- 唯一允许的系统类为 `dev.omniflow.omniflow.OmniHomeActivity`，且必须与入口位于同一 ZIP ClassLoader；
- `hostReady(context)` 是只读预检：Android API≥28、Core-only 配置、Core 固定 AppComponentFactory、预声明且 exported 的 HOME Activity、HOME/DEFAULT 匹配、主题可解析、存在另一可用 HOME 应用；
- 任一条件不可验证均返回 false，不自动申请 HOME 角色、不调用 Widget 绑定、不改变组件开关；
- Android API 24–27 不支持特殊 HOME ZIP（不能退化成 `ModuleHostActivity` 冒充 Launcher）。

**特别警示**：`hostReady` 的结构检查不是系统实际启动/系统 HOME 角色/签名升级/Widget 真机证明。Core 能否在默认桌面失效时安全恢复以及 AppComponentFactory 性能仍需 M00 解决；本分支在真机验收前**不应部署或让用户选为默认 Launcher**。

### UI、协作与资源释放

- RSS 未安装/不可用时不显示旧 RSS 和信息卡快照，防止展示不属于当前模块状态的缓存；
- RSS、Notes、Todo、AI、Actions 使用 Core 的固定能力 ID 和屏幕路由；仅在模块状态可用时打开，失败明确提示，不读取它们的业务数据库；
- 固定 App 新增显示名称修改，清空恢复 App 来源名称；不更换 package/component/userSerial/shortcut 身份；
- 在桌面定制页增加长按拖动排序（同页准确放置到目标图标之前），通过现有 revision CAS 保存；跨页面保留已有项目管理移动；
- Activity 销毁时按 WidgetId 移除已注册的布局尺寸监听器、视图，然后清除缓存，避免持有失效 Window；
- 保留 Android 标准 Widget 授权、Provider 不可用占位、手势优先级及已有跨页面移动操作。

### 构建/校验工具

- `tools/package_home_zip.py`：从真实 `:feature` AAR 编译 Home-only DEX，Core AAR 只作为 classpath；验证入口、Launcher、布局、Widget 类包含且 Core 宿主 ABI 未复制；通过 `zip_probe_bundle.py` 生成 **未签名** ZIP，`minCoreVersionCode=13`。
- `tools/verify_home_zip_release_pair.py`：对照**实际** Core13 ARM64 Release APK，检查固定 manifest 标签、ZIP schema/entry、Core versionCode=13、签名证书 SHA256 完全相同、JAR 签名。输出仍明确 `deviceTested=false`。
- `scripts/build_home_zip_release.ps1`：本地、显式执行；以开发者提供的 Core13 APK、Flutter/Android SDK 36、D8、正式 keystore 构建/签名/校验，生成 SHA-256 与 provenance 文件。**不会运行 GitHub Actions**。
- `native/android/test/HomeContractChecks.kt`：新名称不影响 Component/User/Widget 引用，异常名称拒绝，以及拖动排序身份/跨页边界；
- `native/android/test/HomeContractTest.kt`：Home ZIP ABI / API28 / Core-only / 预声明组件 / factory / fallback 等拒绝策略；
- `tools/test_home_zip_bundle.py`：Home-only DEX 类集、Core13 manifest 与错误输入的 source unit 测试。

## 3. 实际执行的验收与证据

| 项目 | 状态 | 说明 |
| --- | --- | --- |
| 固定基线/源归属/接口核对 | **已核对** | Home 没有修改 Core 接口源码或原生宿主 |
| 已有 Launcher/Widget 实现保留 | **源码核对** | 未重建持久数据、未修改 WidgetId/绑定日志 |
| ZIP 入口/安全门禁/单测源码 | **已提交** | 不等于 Android JUnit 运行通过 |
| Python 打包器/静态签名配对源码 | **已提交** | 未拿到 D8/Jarsigner 的真实产物 |
| Flutter / Android SDK / D8 本地构建 | **NOT RUN** | 当前远端作业环境未提供完整工具链 |
| Home DEX / Signed ZIP / SHA 实物 | **NOT PRODUCED** | 不能伪造文件哈希或下载链接 |
| Android 28+ HOME 生命周期与角色 | **NOT RUN** | 不可用 JVM ClassLoader 测试冒充 |
| AppWidgetHost Provider 授权/重启 | **NOT RUN** | 必须在实际 Android 设备上执行 |
| Home ZIP 升级/停用/卸载/回退 | **NOT RUN** | M00 必须先实现 role-safe 保护 |
| GitHub Actions / main 合并 | **未操作** | 按用户要求保留审批门禁 |

## 4. Windows 本地构建（显式运行，绝不自动触发 Actions）

在指定分支的完整本地检出中，准备与目标 Core13 APK **完全同一签名身份**的 Release keystore，设置以下四个环境变量：`OMNIFLOW_RELEASE_KEYSTORE`、`OMNIFLOW_RELEASE_KEY_ALIAS`、`OMNIFLOW_RELEASE_STORE_PASSWORD`、`OMNIFLOW_RELEASE_KEY_PASSWORD`。不得提交密钥或在日志里输出密码。

```powershell
.\scripts\build_home_zip_release.ps1 -CoreApk 'D:\OmniFlow\OmniFlow-Core13-arm64-release.apk' -D8Jar 'D:\Android\Sdk\build-tools\36.0.0\lib\d8.jar' -Output 'D:\OmniFlow\build\home-zip-v1-acceptance' -ModuleVersion 1 -RunUnitTests
```

注意：上例是**参数说明示例，不代表路径存在，也不代表命令已执行**。示例已写成 PowerShell 单行命令；真实路径与环境变量必须按本机配置调整。

预期只有通过全套本地构建、签名匹配、DEX 兼容验证后才生成：

- `artifacts/OmniFlow-Home-Core13.zip`
- `artifacts/OmniFlow-Home-Core13.zip.sha256`
- `home-build.log`
- `home-pair-verification.json`
- `home-binary-compatibility.json`
- `home-build-provenance.json`

这些**目前不存在于交付结果中**，不得链接或宣传为已构建。

## 5. 真机验收矩阵（尚未执行）

1. **安装之前**：Core13 HOME 组件 disabled；设备默认桌面仍为另一 Launcher；用户可正常返回系统 HOME。
2. **错误安装**：签名不一致、缺少 ZIP DEX/entry、Core 版本不符、API 24–27、无其他可用 Launcher、factory/theme 不可用，全部拒绝激活且保留旧可用版本。
3. **首次安装与预览**：验签和 ABI 通过后只进入可控预览/设置引导；用户明确请求 Android `ROLE_HOME` 后才可成为默认桌面；不能因 ZIP 存在自动抢默认。
4. **Launcher 生命周期**：系统 HOME 键启动、冷启动、横竖屏、低内存回收、进程杀死、重启后布局与快捷方式恢复；首帧不加载全模块、长签名检查不能造成 ANR。
5. **Widgets**：第三方 Widget 选择→系统绑定授权→配置→放置→更新尺寸→移动→重启；Provider 卸载、工作资料空间不可用、取消授权及释放；WidgetId 永不跨设备导出/伪造。
6. **可选卡片**：关闭 Todo/RSS/Notes/Media 后不暴露旧敏感快照，旧卡有明确空/失效状态；来源恢复后只能通过真实来源数据重建。
7. **回退**：从系统默认 OmniFlow Home 状态进行 ZIP 更新失败、旧版本回退、禁用、卸载、Core 覆盖升级，确保备用 Launcher 能启动且无系统 HOME 死路；**M00 完成角色安全禁用守卫之前不得进行有风险的默认桌面卸载试验**。

## 6. M00 最小需求（已建立 Issue #127）

Core 拥有并决定如下事项，不得由 Home 分支越权修改：

1. Core fixed HOME manifest 属性与全版一致（taskAffinity、launchMode、主题、系统角色设置）。
2. API 30+ 可验证替代 Launcher 的 scoped package visibility。
3. 禁用、卸载、升级、回退前检查当前默认 HOME 角色，并安全要求用户转到备用 Launcher。
4. `OmniHostComponentFactory.UnavailableActivity` 在 HOME 验证失败时提供可操作恢复入口；不能只有文字。
5. ZIP 每次组件创建重复验签不能阻塞 HOME 首帧；需 Core 提供兼顾可信性的生命周期优化。
6. 完整 API 28+ 真实 Android Launcher 验收；API 24–27 保持明确拒绝。

## 7. 未完成 / 风险与下一步

Home 已增加**桌面定制界面中的固定应用长按拖动排序**（Android UI 事件与布局排序策略仍未真机验证），保留原有长按管理及跨页面菜单移动。但主桌面直接拖拽、拖拽 Widget 任意网格定位、自定义图标/逐项密度、文件夹分组、与 SAF 全流程连接的可移植布局导入导出、Media 信息卡、Notes 文件卡精确跳转仍未完成；已有整体列数/显示名称与 HomePortable codec 不得替代这些功能的交付。

**P0**：M00 角色安全交接与独立 Home 的 Android 编译/D8 ABI。**P1**：首个 Android 28+ 与 Android 33/35 真机 Home+Widget 启停/回退链路。**P2**：按产品体验补真实拖放、App 分组、图标与可移植配置联动。不得在 P0/P1 未经验证时把 Home 设置为用户唯一可用桌面。
