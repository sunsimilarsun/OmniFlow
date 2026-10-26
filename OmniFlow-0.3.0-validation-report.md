# OmniFlow APK 编译与检测报告

日期：2026-10-25（UTC）

已生成可供安装测试的 Debug APK。自动化测试及 APK 文件检查通过，Android Lint 无错误，保留 41 条警告。设备安装和运行验证受当前模拟器环境阻塞，尚未完成。

## 安装包

| 项目 | 结果 |
| --- | --- |
| 文件 | `OmniFlow-0.3.0-debug.apk` |
| 包名 | `dev.omniflow.omniflow` |
| 版本 | `0.3.0`，versionCode `9` |
| 文件大小 | 147,338,801 字节，约 140.5 MiB |
| 最低系统 / 目标 SDK | Android 7.0（API 24）/ API 36 |
| 架构 | arm64-v8a、armeabi-v7a、x86_64 |
| 签名 | Android Debug，RSA 2048，APK Signature Scheme v2 验证通过 |
| SHA-256 | `602bea27913e586fc59b31378fe9a179f54e33bf06de99072b4c3a1816042977` |

这是使用本次环境生成的 Debug 密钥签名的测试包。更新已有安装需要签名一致；若系统提示签名冲突，应使用原签名重新构建并保留原应用数据。仓库中的规则和已下载媒体不应通过卸载或清除数据处理。

## 源码与构建

- 仓库：`sunsimilarsun/OmniFlow`，主线基线提交：`f5e931257c23a89f45ca683e3541219c6e3f4e41`。
- 已核验全部 131 个原始文件的 Git blob 哈希，本地原始源码树与该提交的 tree `80000dab2a0fd426bc83734489ccbbf3a778dbba` 一致。
- 本地修复三处问题：结构检查引用已删除页面；原生入口检查绑定旧文档标题；`RouterEntryActivity.kt` 一行多余缩进。
- 修复补丁：`OmniFlow-validation-fixes.patch`。本次未向远程仓库提交改动。
- Flutter `3.35.7`、Dart `3.9.2`、Temurin JDK `17.0.21`、Gradle `8.12`、AGP `8.9.1`、Kotlin `2.1.0`、Android compile SDK `36`、NDK `27.0.12077973`。
- 实际解析的 Dart 依赖版本见随附 `pubspec.lock`。

首次 Lint 在旧 Jetifier 转换测试依赖 `byte-buddy:1.18.2` 时失败：`Unsupported class file major version 68`。本次构建设置 `android.enableJetifier=false` 后完成检查；该设置保存在本地 Gradle 构建环境中。未关闭 Lint 错误检测或添加问题忽略项。

## 检测结果

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| Debug APK 编译 | 通过 | `build-debug-final.log` |
| Flutter 分析 | 通过，4 条 info | `flutter-analyze.log` |
| Flutter 单元 / 界面测试 | 37 项通过 | `flutter-tests.log` |
| Python 测试 | 33 项通过 | `python-tests.log` |
| Kotlin / JVM 测试 | 33 项通过，无跳过 | `test-results/`、`android-checks-final.log` |
| 项目结构与边界校验 | 11 项通过；额外静态检查通过 | `structural-checks-final.json`、`static-check.log` |
| Android Lint | 0 错误，41 警告 | `android-lint-final.html`、`android-lint-final.xml` |
| APK 签名 | 通过 | `apk-signature-final.txt` |
| ZIP CRC 完整性 | 通过 | `apk-integrity-final.txt` |
| ZIP / 原生库 16 KB 对齐 | 通过 | `apk-alignment-final.txt` |
| Android 11 模拟器安装及运行 | 阻塞，未完成 | `apk-install.log`、`apk-install-final.log` |

共 103 项自动化测试通过，按三类测试的独立用例计数。

Flutter 的 4 条提示为：表单 `value` 弃用提示 3 条、测试代码的 `const` 建议 1 条。Android Lint 的 41 条警告包括 KTX 建议 21 条、字符串国际化提示 10 条、Media3 依赖更新提示 6 条、过期版本检查 2 条、WebView JavaScript 启用提示 1 条、静态 Context 持有提示 1 条。完整位置和说明已保留在 Lint 报告中。

APK 声明网络、联系人、日历、前台下载、通知及唤醒锁等权限；无障碍服务由系统的 `BIND_ACCESSIBILITY_SERVICE` 权限保护。浏览器启用 JavaScript 和 HTTP 网页支持，源码禁用 WebView 文件与内容访问及混合内容加载。这些是本次核对的配置事实，不等同于完整安全审计结论。

## 设备验证与已知问题

当前云环境没有 `/dev/kvm`。使用 Android 11 / API 30 x86_64 软件模拟器尝试安装，系统未完成稳定启动：首次流式安装遇到 Package Manager `Broken pipe (32)`，非流式重试已传输完整 APK，但安装命令在 120 秒后超时。未取得安装成功及界面运行证据，不能据此判断应用的真机启动、播放性能或完整下载流程。

主线文档仍记录“已保存视频再次打开可能重新下载”的已知缺陷；相关 PR #28 不包含在本次主线基线中。实际站点的 MP4/HLS、断网播放、后台下载、原签名升级及旧媒体数据复用仍需设备验收。

## 复现命令

在具备以上 Flutter/JDK/Android 工具及网络环境的项目目录执行；先应用附带补丁。

```bash
bash scripts/bootstrap.sh
flutter analyze --no-fatal-infos
flutter test
python3 -m unittest discover -s tools -p 'test_*.py' -v
python3 tools/static_check.py
for script in tools/verify_*.py; do python3 "$script" || exit; done
(cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug -Pandroid.enableJetifier=false)
# 本次环境同时在 Gradle 用户配置中设置了 android.enableJetifier=false。
flutter build apk --debug --no-pub
```

构建得到的 APK 位于 `build/app/outputs/flutter-apk/app-debug.apk`。
