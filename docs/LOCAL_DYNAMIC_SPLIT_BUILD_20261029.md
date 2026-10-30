# Core 与动态 Split 本地交付（2026-10-29）

基线：远程 `refactor/core-general-module-installer-20261029` 的 `151fd34014f4de50164a8efca8b3897f9316182a`。独立分支 `codex/local-dynamic-split-apks-20261029`；未修改 main、未创建 PR、未触发 Actions。

## 实际 APK

目录：`D:/Android/Builds/OmniFlow-dynamic-splits-20261029/artifacts/`。

| 文件 | 字节数 | Split 身份 |
| --- | ---: | --- |
| OmniFlow-Core.apk | 147916642 | base，无 split 名 |
| OmniFlow-Media.apk | 2971575 | media |
| OmniFlow-Browser.apk | 250118 | browser |
| OmniFlow-Home.apk | 192774 | home |

四份 Debug APK 来自同一个实际编译的 AAB；包名 `dev.omniflow.omniflow`、版本 `0.3.0+9`。共同证书 SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。逐包 SHA-256 见相邻 `.sha256` 文件及上级目录 `verification.json`。

Core 只 staging Core 所有者的 Dart 源，入口为 `main_core.dart`。原生业务分别在 `:media`、`:browser`、`:home` 编译。源码逐文件哈希与实际 DEX 核对通过：无其他业务实现、无跨包重复类、Core 无 Media3/Room 实现。共用第三方 OkHttp/Guava 在 base，解决 Media/Browser 及独立 ListenableFuture 的重复类；它们不包含业务模块实现。

ABI、密度、语言 Split 已关闭，支持的 arm64-v8a、armeabi-v7a、x86_64 库和资源保留在各包内，无需额外设备配置 Split。Bundletool APK set 含多个 SDK 优化变体，使用 SDK24 spec 和 `--modules=_ALL_` 提取同一变体四包，保留 `selected-apks-final/metadata.json`。该 spec 仅用于构建选择，不是实测设备。Core minSdk24/targetSdk36，Manifest requiredSplitTypes 为空，没有 isSplitRequired=true。

## 安装与验收边界

先安装此 Core，再从设置的模块中心选择同批模块 Split。安装器使用 `MODE_INHERIT_EXISTING`；安装后重启应用核对状态。模块中心已补上已安装且启用的 Media/Browser 打开入口及 Home 预览。没有交付 Core+Media 合并 APK。

**设备安装验收 NOT_RUN。** adb 无真机连接；BIOS 硬件虚拟化关闭，无可用 Hypervisor。现有 API37 和新建 API24 软件模拟器均未成功启动。没有执行 Core 安装、模块中心 Media 安装、base 保留、Media 启动或播放/下载验收。详见 `validation/device-validation-result.json`；仅停止本轮测试模拟器，未修改用户 AVD 或应用数据。

## 五个完整功能 Split 的阻塞

| 模块 | 缺失的 Dart 交付内容 |
| --- | --- |
| Notes | PrimaryMarkdownNotesPage；原生文档引擎不足以提供完整页面 |
| Todo | TodosPage；原生存储与提醒不足以提供完整页面 |
| RSS | InfoCardsPage 与订阅逻辑；原生业务源为零 |
| AI | AiChatPage、控制器、API 逻辑 |
| Actions | ActionHubPage、动作引擎 |

Core 尚无上述模块的 deferred Dart import、编译加载单元映射及运行时加载入口。空 Split 或仅原生后端的 Split 不满足完整功能要求，因此构建器拒绝这些目标。此前九个 Core+单模块验证 APK 不是本次独立安装交付。

## 构建与测试

工具链：Flutter3.35.7/Dart3.9.2、既有 Android SDK、AGP8.9.1/Gradle8.12，实际 Gradle JVM 为 JAVA_HOME 的 JDK21.0.12.1；Bundletool1.18.3。未升级 Flutter，未修改根 pubspec.lock。

新增入口示例（输出目录必须不存在）：

```powershell
.\scripts\build_dynamic_splits.ps1 `
  -Output D:\Android\Builds\OmniFlow-dynamic-splits-new `
  -Bundletool D:\Android\Builds\OmniFlow-dynamic-splits-20261029\bundletool-all-1.18.3.jar `
  -FlutterSdk D:\Android\Flutter\flutter-3.35.7 `
  -Python C:\Users\sun\AppData\Local\Python\pythoncore-3.14-64\python.exe
```

入口依次 staging、Core APK 编译、三原生模块 AAB 编译、同密钥 APK set 签名、SDK 变体提取、实际四包身份/签名/源码/DEX 核验。本轮逐步执行等价命令，保留首次失败和最终成功日志。

- 最终 Core APK/AAB Gradle 编译成功，实际四包 `verification.json` 为 verified=true。
- Python 全套434项：422通过、12平台/权限条件跳过，0失败。
- Core-only及模块中心Flutter定向8/8通过；模块中心分析无问题。
- Android/JUnit/Robolectric定向19/19通过，8类，零错误/跳过。修复矛盾Core profile的fail-closed行为，保留真实平台Split发现。

上级目录 `build-info.json` 绑定最终源码提交、APK哈希与测试/设备边界；`validation/` 保存构建、测试与设备证据。
