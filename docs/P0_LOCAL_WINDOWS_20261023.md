# OmniFlow P0 — Windows 本地测试与打包（2026-10-23）

目标：在 GitHub Actions 尚未分配 Runner 的情况下，于 Windows PC 检查集成 PR #34 的 B4.2 代码、执行测试、构建 Debug APK。脚本存在并不等于测试已经通过；只有本地执行结果可作为证据。

## 需要安装的工具

Windows PowerShell 5.1+、Git、GitHub CLI（首次克隆可用）、Flutter SDK 3.35.7 / Dart 3.9、JDK 17、Android SDK 与 licenses、Python 3 和 Node.js。

先运行 flutter doctor -v 检查 Android toolchain。Android APK 不需要 Visual Studio 的 Windows 桌面 C++ 环境。把项目放在英文短路径，例如 C:\dev\OmniFlow，不要在 C:\Windows\system32 目录工作。

## 第一次获取 P0 分支

在新的 PowerShell 窗口执行：

~~~powershell
New-Item -ItemType Directory -Force C:\dev | Out-Null
Set-Location C:\dev
gh repo clone sunsimilarsun/OmniFlow
Set-Location C:\dev\OmniFlow
git fetch origin
git switch --track origin/integration/p0-b42-media-reuse-20261023
flutter doctor -v
~~~

如果本地已经有此分支，使用 git switch integration/p0-b42-media-reuse-20261023 和 git pull --ff-only；不执行会丢失本地改动的 git reset --hard。

## 一键 P0 验收与 Debug APK

~~~powershell
Set-Location C:\dev\OmniFlow
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify_p0_local.ps1
~~~

脚本顺序：Flutter/Java/Python/Node 版本检查 → scripts/bootstrap.ps1 物化 Android Host → B4.2 空间/HLS、Range 观测与已保存媒体复用 guard → Python unittest → Gradle Kotlin/JVM 单测 → Flutter analyze/test → Debug APK。任一步失败即停止，不安装 APK、不发布 Release、不碰手机数据。

仅运行测试、暂不生成 APK：

~~~powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify_p0_local.ps1 -SkipBuild
~~~

成功输出位置：
- build\app\outputs\flutter-apk\app-debug.apk
- measurements\p0-local\verification.log
- measurements\p0-local\build-result.txt（分支 SHA、APK SHA-256、设备验收仍未完成的声明）

输出完成后保留第一条实际编译/测试错误，不要把 Github Runner 的零步骤失败解释成 Android 编译错误。

## 独立 Profile APK（可选）

Profile 测试必须使用不同的 applicationId，不允许改掉 Debug 项目的 Android Host 后不知情地覆盖主 App。使用 Git detached worktree 复制同一 P0 commit：

~~~powershell
Set-Location C:\dev\OmniFlow
git worktree add --detach C:\dev\OmniFlow-p0-profile HEAD
Set-Location C:\dev\OmniFlow-p0-profile
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1
py -3 .\tools\prepare_startup_probe.py
flutter build apk --profile
~~~

如果没有 py 启动器，替换为 python .\tools\prepare_startup_probe.py。生成 APK 在 C:\dev\OmniFlow-p0-profile\build\app\outputs\flutter-apk\app-profile.apk，applicationId 为 dev.omniflow.omniflow.b4probe。这是独立测试 App，**不能验证原包的旧下载数据升级兼容性**。如果 worktree 目录已存在，不要覆盖，换新目录。

## 真机旧数据保护及 B4.2 验收

1. **同包名、同签名原位升级**：检查手机上原应用的安装来源、签名及本地 APK applicationId，只有一致时才尝试 adb install -r。不同 debug keystore 会导致 INSTALL_FAILED_UPDATE_INCOMPATIBLE，不能为解决此错误执行卸载或清除数据。保留旧包及已下载资源。
2. 同一完整 URL：已有 COMPLETED 下载后再次点击“独立播放”和“保存并播放”，确认不会新建下载任务、持久缓存命中，断网状态不重新联网；下载中/暂停/失败时也不重复入队。
3. URL 的 Query/签名变化：仅列出候选供用户明确确认，不能自动把同 host/path 当作同一文件。
4. 连续点击保护、512 MiB 低空间保护、部分 HLS 同源同目录安全头、Range 重叠统计，以及冷启动 Router 不回归，都需要 Android 真机复现。
5. 记录测试包 commit/SHA-256、设备型号、Android 版本及结果；日志不要泄露 Cookie、Authorization 或含令牌的媒体 URL。

脚本保证 PC 上不执行 adb install；真机验收必须另行明确操作。完成本地构建不等于 GitHub Actions 的余额、账户权限、Runner 问题已经修复。

## Windows PowerShell 5.1 encoding and Android SDK (2026-10-23)

If scripts/bootstrap.ps1 fails with gibberish Chinese literals, UnexpectedToken,
or a missing string terminator, pull the updated P0 branch. Windows PowerShell 5.1
interprets non-BOM UTF-8 source through the system ANSI codepage. The bootstrap
script now carries a UTF-8 BOM and the verifier checks parsing before execution;
do not resave it as ANSI or strip the BOM.

Run in PowerShell:

~~~powershell
Set-Location "D:\Documents\git\OmniFlow"
git pull --ff-only
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify_p0_local.ps1
~~~

The previous flutter doctor output also reported "Unable to locate Android SDK."
That is a separate build prerequisite. Install Android Studio and Android SDK
platforms/platform-tools/command-line tools, then configure the actual SDK path:

~~~powershell
flutter config --android-sdk "$env:LOCALAPPDATA\Android\Sdk"
flutter doctor --android-licenses
flutter doctor -v
~~~

Change the SDK path if you installed it elsewhere. Missing Visual Studio for Windows
desktop development does not block an Android APK build.

## Python GBK decode errors on Windows (2026-10-23)

If a Python P0 source check raises UnicodeDecodeError: 'gbk' codec can't decode byte, the Kotlin source is not necessarily corrupt. In Chinese Windows locales, Python 3.14 can read UTF-8 Kotlin using the local GBK code page when Path.read_text() has no encoding argument.

The P0 Python source verifier scripts now pass encoding='utf-8' for project files; reading a PowerShell script while stripping its BOM may instead use encoding='utf-8-sig'. The Windows verifier also sets PYTHONUTF8=1 for its Python child processes. An AST regression test guards new source reads and writes.

~~~powershell
Set-Location "D:\Documents\git\OmniFlow"
git pull --ff-only
py -3 -m unittest discover -s tools -p test_explicit_utf8_source_io.py -v
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify_p0_local.ps1
~~~

Immediate workaround without pulling: set $env:PYTHONUTF8 = '1' in the same PowerShell window before running Python. Do not convert Kotlin files to GBK. The error occurs before Gradle/Kotlin compilation.
