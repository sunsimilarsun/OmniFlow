> **后续更新**：Z1 继续作为诊断包；当前运行时另支持 browser ZIP，按模块独立登记。旧 Split 回退方案已删除。见 [ZIP-only 浏览器](ZIP_ONLY_BROWSER_20261029.md)。

# ZIP 测试模块安装与反馈

当前功能设计、实施路线与本轮验证统一见 [现行计划](PRODUCT_IMPLEMENTATION_PLAN_20261029.md)。下面保留 Z1/Z1b 的机制和历史记录；旧“本环境缺工具”“尚未编译”仅描述原提交时的环境。

本轮修复基于 `a57d0a5`：将任务移到应用级单任务协调器 `ZipProbeOperation`，页面重建后重新订阅；模块中心通过只读 `getZipProbeState` 显示当前阶段、最后结果及登记版本。在途任务禁止重复提交；进程退出后的未完成操作报告 `OPERATION_INTERRUPTED`，不会自动重新执行代码。登记版本只是元数据，仍需显式重新验签自检。

用户操作：模块中心 → ZIP 模块安装实验（Z1） → 选择同签名的 `OmniFlow-Z1-probe-v1.zip`。页面依次反馈读取、验签、加载自检和登记阶段；`PROBE_OK` 表示测试模块当次自检通过，Browser/Media 等业务模块不会因此被安装。返回模块中心仍可查看结果；失败码和说明应保持可见。无需为 ZIP 流程开启“安装未知应用”。

设备验收仍需覆盖实际文件提供器、签名 DEX 加载、后台切换和进程被终止。Robolectric 生命周期测试与本地 APK 编译不替代设备验收。

## 历史 Z1b · 文件选择无反馈 / INCOMPATIBLE_CORE 修复候选

用户在 Android 设备选择 ZIP 后报告没有明显反馈，先前也曾收到 INCOMPATIBLE_CORE。此分支补齐了以下代码路径（尚未编译或真机验收）：

- ZIP 文件选择器回传后立即显示 FILE_SELECTED；取消、空 URI、没有收到 Activity 结果分别显示 PICK_CANCELLED、PICKER_NO_CONTENT_URI、PICKER_NO_RESULT。
- 验证期间显示进度条和超时提醒（超时提醒并不取消安全验证），所有最终结果附 Toast；核心步骤只记录错误码，不记录文件 URI 或签名查询参数。
- 运行结果存到应用私有偏好供页面重建后查看；这只是诊断 UI 状态，不能代替 ZIP 信任或已安装证明。
- 显示 Android PackageManager 实际 Core versionCode；当 ZIP 的 minCoreVersionCode 不满足时明确显示当前值和需求值。
- 修复 Core-only staging：直接 Gradle 构建读取 android/local.properties。以前可能遗留 Flutter 模板版本 code=1；现在从 pubspec 0.3.0+9 同步为 versionCode=9、versionName=0.3.0，并在 CORE_STAGE_STATUS.json 记录。

### Windows 编译与真机验证门槛

1. 在本分支使用新生成目录执行 Core-only staging/构建；旧 Release APK 不会自动包含补丁。
2. 确认生成的 android/local.properties 具有 flutter.versionCode=9 和 flutter.versionName=0.3.0。
3. **从实际 APK** 用 aapt dump badging 检查 versionCode=9（不能只看 pubspec 或 staging 状态）。
4. 使用签署该 APK 的同一密钥，对 Z1 probe ZIP 进行 jarsigner 签名并验证，确认 ZIP 内 minCoreVersionCode 不高于 Core versionCode。
5. 在手机选择 ZIP，必须出现 FILE_SELECTED → INSTALL → PROBE_OK 或明确错误码；同时用 adb logcat -s OmniFlowZipProbe:I 收集无敏感路径的状态转换。
6. 验证签名不匹配、Core 版本不足、选择取消、空 URI、进程重新创建，以及旧版本回退。

### 当前阻塞

本环境缺少 Flutter/Android SDK 和已连接的设备；修复提交尚无新 APK，不应重复下载旧 Z1 Release 并认为修复已生效。GitHub Actions 仍需用户逐次批准，当前不触发。

# Z1 · OmniFlow 应用内 ZIP 模块实验（2026-10-29）

基线：动态 Split 分支提交 `739c20a8`；开发分支：`experiment/z1-inapp-zip-probe-20261029`。不修改 main、不触发 GitHub Actions，保留现有 Split APK 构建及安装器作为回退方案。

## 范围与用户操作

Core-only → 模块中心 → ZIP 模块安装实验（Z1） → 系统文件选择器 → 验签 → 私有目录保存 → 动态 DEX 自检。提供“验证当前 ZIP”和“回退上一版”。

Z1 **仅接受 z1_probe 测试模块**，不接受任意脚本或任意类名，不能宣称 Browser、Media、Notes 等八个业务模块已支持 ZIP。

ZIP 路径不调用 PackageInstaller，不要求 Root 或“安装未知应用”权限。注意：Core 仍因保留旧 Split APK 回退入口而声明 REQUEST_INSTALL_PACKAGES；Z1 ZIP 流程自身不使用这项权限。

## ZIP/JAR 签名格式

ZIP 必须为 jarsigner 签名的 JAR，包含以下条目：

```text
module.json
classes.dex
META-INF/MANIFEST.MF
META-INF/<SIGNER>.SF
META-INF/<SIGNER>.RSA  (或 .EC)
```

module.json 必须且只能包含：

```json
{"schemaVersion":1,"id":"z1_probe","versionCode":1,"minCoreVersionCode":9,"interfaceVersion":1,"entryClass":"dev.omniflow.z1.ProbeEntry"}
```

限制：最多 16 个条目、16 MiB 压缩包、32 MiB 解压总量、4 KiB JSON；不解压外部路径，不接受额外可执行文件、第二个 DEX、重复名、大小写混淆或路径穿越。

装入代码之前，Java JarFile 验证完整读入的 module.json 与 classes.dex 的 JAR 签名；两者必须由同一个签名者签署，且其 X.509 签名证书与 Android PackageManager 返回的当前 Core APK 证书完全一致。SHA-256 只用于存储完整性，不能代替信任校验。ZIP 动态代码拥有 Core 进程本身的权限，这不是沙盒。

## Windows 本地创建测试包

需要 JDK、Android SDK Build Tools（d8），以及实际用于签署本机 Core APK 的签名私钥。绝不能将密钥和口令提交到 GitHub。

```powershell
$z = "build/z1-probe"
New-Item -ItemType Directory -Force "$z/classes", "$z/dex" | Out-Null
javac -d "$z/classes" tools/z1_probe_fixture/dev/omniflow/omniflow/ZipProbeEntrypoint.java tools/z1_probe_fixture/dev/omniflow/z1/ProbeEntry.java
d8 --min-api 24 --lib "$env:ANDROID_HOME/platforms/android-36/android.jar" --output "$z/dex" "$z/classes/dev/omniflow/z1/ProbeEntry.class"
python tools/zip_probe_bundle.py --dex "$z/dex/classes.dex" --output "$z/z1-unsigned.jar" --version-code 1 --min-core-version-code 9
jarsigner -keystore "$env:USERPROFILE/.android/debug.keystore" -digestalg SHA-256 "$z/z1-unsigned.jar" androiddebugkey
jarsigner -verify "$z/z1-unsigned.jar"
```

只将 ProbeEntry.class 传给 d8；ZipProbeEntrypoint.java 是编译期 Core ABI stub，禁止一起打包。上面的 keystore 是调试签名示例；如果 Core 使用不同的证书，安装器必须拒绝该 ZIP。把签名后的 JAR/ZIP 复制到手机，通过 Core 内部文件选择器选择即可。

## 安装与失败回退

SAF 只接受 content URI。ZIP 复制到 noBackupFilesDir 下的随机暂存 JAR；打开文件句柄后先置为只读，再写入字节，以满足 Android 14+ 动态代码加载要求。预检后以 versionCode + SHA256 命名至私有版本目录，从最终只读路径再次验签，用 DexClassLoader 加载固定接口并运行自检。只有自检通过才 commit() 当前版本指针，同时保留 previous。

出现签名错误、接口不兼容、自检失败、无法写入账本或系统中断时，不覆盖旧 active 指针。用户可以再次验签当前版本、手动回退上一签名版本；中断留下的未登记孤儿文件不会被自动加载。生产前仍需完善孤儿清理、崩溃恢复、签名轮换和资源/后台服务宿主机制。

## 验证命令

```powershell
python -m unittest discover -s tools -p test_zip_probe_z1.py -v
flutter analyze --no-fatal-infos
flutter test test/module_center_page_test.dart
powershell -ExecutionPolicy Bypass -File scripts/bootstrap.ps1
Push-Location android
.\gradlew.bat :app:testDebugUnitTest --no-daemon
Pop-Location
```

当前分支代码已提交，但**Android SDK/Flutter 全量编译、真机 ZIP DEX 加载及签名匹配均未验证**，不可标记为完成。

后续验收顺序：Z1a 真机运行签名 probe/拒绝坏签名/恢复旧版；Z1b 模块通用 ABI；Z2 Browser ZIP；Z3 Media 的预声明后台服务宿主；Z4 Flutter Dart AOT 延迟交付可行性。Z4 未验证前，不将 Flutter 页面伪装成可以热加载的 ZIP。

参考官方资料：
- https://developer.android.com/about/versions/14/behavior-changes-14
- https://developer.android.com/privacy-and-security/risks/dynamic-code-loading
