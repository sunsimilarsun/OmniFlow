# Core + Media 编译、重复下载与动态 Split M2（2026-10-29）

## 基线和执行状态

工作分支：refactor/media-m2-split-stage-20261029，基于 M1 适配器提交 6f5968b。

本轮运行环境没有 Android SDK、Flutter SDK、adb，也不能联网下载工具链。因此无法在当前容器真实构建或签名 Core+Media Android AAR、Debug APK、动态 Split APK。Android Gradle、真实签名、PackageInstaller、真机测试均为 NOT_RUN。之前 main 的九模块编译成功不能直接推广到 M1/M2 新源码。

M1 已有公共 MediaCapabilityPort、MediaCapabilityProtocolV1、MediaCapabilityRouter 与 Media 私有 MediaCapabilityPortAdapter，复用 Media3 原播放下载与缓存索引，写入幂等 tombstone，不自动二次提交相同 URL 的持久任务。

## 本轮已运行的检查

- Kotlin Adapter 在轻量 Android/Media3 API stub 下编译成功。仅为桩编译，不等于 Gradle。
- 模拟 Media3 Index/SharedPreferences 的 JVM 重复下载流程通过 13 项断言：相同幂等键、不同键同 URL、签名冲突、崩溃 UNKNOWN、完成态不再 enqueue。mock-based 检查并不证明 Media3 服务真机表现。
- 动态 Split 转换脚本在模拟 Gradle 项目上通过 5/5 Python 单测。用于测试的 staging Python 源码与远程 Git blob SHA 一致。
- 已提交 signed APK offer 的 Python 测试源码；因没有真实 APK/aapt/apksigner，APK 身份与签名测试 NOT_RUN。

## 常规 Core + Media 组合 APK

在原 Windows 开发机上安装 Flutter 3.35.7、JDK17、Android SDK、Python 3 后执行：

    .\scripts\build_modules.ps1 -Modules @('core','media') -Output .\build\m2-core-media

该命令应生成 Core-only、Core+Media 两份组合 APK 和各自 AAR；不是向已安装 Core 动态追加的 Split。必须检查 build-results.json、Gradle/JUnit 与 apksigner 的真实结果。

## Android 原生动态 Split 实验

1. 运行：

    python tools/stage_media_split_experiment.py --root . --output build/media-split-m2 --build-aab

脚本复用原 Core+Media source-owner 隔离，生成 Android :media dynamic-feature（同版本 AGP），把 :app 的内置 Media 成员移除；Manifest 增加 on-demand 模块，Core asset 的 installedModules 设为 []。Flutter base 入口编译 main_core.dart；不承诺 Media Dart 页面能动态热装载。脚本仅生成实验 AAB，不是 APK。

2. 使用同一签名证书的 bundletool，从实验 AAB 生成 APK set，提取 base-master.apk 与 media-master.apk，且由 aapt 和 apksigner 实证确认身份、签名与版本一致。

3. 验证 APK：

    python tools/media_split_release.py --base path/to/base-master.apk --split path/to/media-master.apk --aapt path/to/aapt --apksigner path/to/apksigner --output path/to/media-offer.json

签名证书、versionCode、包名 dev.omniflow.omniflow、media split 名、文件 SHA-256 必须一致且文件未被替换。offer JSON 不执行安装，不自动授权远程索引。

4. 只有生成并验证真正 Split 后，才可实施用户确认的 PackageInstaller.SessionParams.MODE_INHERIT_EXISTING 会话，处理 STATUS_PENDING_USER_ACTION、STATUS_SUCCESS/FAILURE，重启后查询 PackageManager.splitNames 及四项能力的实际调用。

## Core 模块发现更新

ModuleBuildProfile 仅对 profile=core 的签名基础包读取 Android PackageManager 的 splitNames；只有确切名为 media 的已安装系统 Split 可以追加到已安装模块集合。其他 Split 或人为状态不算。设置读取能力时刷新缓存；Router 首帧不扫描媒体业务，安装后冷启动仍需实测。

## 尚未完成

- M1/M2 精确提交的真实 Flutter/Gradle/JUnit 构建和 Media3 集成。
- Bundletool 签名 APK set 与 Core 已安装状态匹配、签名/versionCode/API 兼容验证。
- 真实 PackageInstaller 安装器和明确的安装确认 UI。
- Browser 调用 Media 四能力的端到端、后台下载/重启/断网/缓存完整性真机回归。

未触发 GitHub Actions，未修改 main，也未创建可能自动触发 CI 的 PR。
