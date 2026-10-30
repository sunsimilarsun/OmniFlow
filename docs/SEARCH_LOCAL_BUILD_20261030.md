# Search 独立 APK 本地编译与修复（2026-10-30）

本轮只编译 `apps/search/`，依据九独立 APK 新架构集成 Search 首批实现；没有构建其余八个独立应用，也没有将旧 Core/ZIP 当作 Search 依赖。**本地 Debug 构建和自动检查通过，设备验收 NOT RUN。** 未触发 GitHub Actions。

## 集成范围

- 独立 Search 实现：`feature/search-independent-apk-p0-20261030`，`6b212d93`。
- 九应用架构：`architecture/independent-apps-v1-20261030`，`83263c54`。
- Search 阶段对齐规格、执行计划与统一功能台账：`docs/search-s0-aligned-v1-20261030`，`7fb99b70`。
- 保留原始 `docs/search-product-spec-v1-20261030` 的提交历史；唯一规格文件冲突保留更新的 v1.0-rc2 阶段对齐正文。
- 生产源码修复提交 `daaed78a`，规格历史合并后的受测提交 `a72c28c37d028e311a07fd4205c31540aee09947`。其后仅更新构建入口和本轮记录；交付目录 `build-info.json` 另绑定最终提交与逐文件构建输入 SHA-256。

README、ARCHITECTURE 和 ROADMAP 入口已改为九独立应用/Search 优先，旧 Core+ZIP 正文保留为历史或过渡记录。旧 Core14 Search 候选未整支回灌；本地 Core15/八模块 ZIP 成果及未合入的功能源码保留。

## 修复

1. 首轮 APK/JUnit 构建通过，随后 Lint 实际报出 3 处 `NewApi` 错误：ICU 拼音转换和快捷方式访问/启动。为调用路径增加明确 API 29/API 25 分支，保留 minSdk 24；没有提高最低系统版本、关闭检查或添加错误基线。
2. 来源保存期间锁定规则变更，回读完成才重新允许修改，避免连续操作按旧整表快照覆盖前一笔修改；导入复用同一流程，销毁的设置页不会再接收完成回调并重新调用已关闭执行器。
3. 硬件回车只在首次按下时提交，消费抬起和长按重复事件，避免重复外部跳转。
4. 仅输入来源别名时，提交只选择本次来源并等待关键词，不把别名本身发送给网页引擎。
5. 两个本地构建脚本加入 `:app:lintDebug`；Search 的 Gradle/Kotlin 本地缓存与 SDK 路径配置不进入 Git。

UI 异步和提交修复经过源码审阅与实际编译；现有 25 项 JUnit 为查询、匹配、快捷方式缓存及 Insets 策略测试，**不代表这些 Activity 操作已经过真机或仪器化回归**。

## 实际验证

环境：JDK 17.0.20.1、Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0、Android SDK API 36 / Build Tools 35.0.0。

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.20.101-hotspot'
$env:GRADLE_BIN = 'D:\Android\Gradle\gradle-8.13\bin\gradle.bat'
.\scripts\build_search.ps1
```

脚本执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug --no-daemon`。

| 检查 | 结果 |
| --- | --- |
| 最终 Gradle Debug APK/JUnit/Lint | PASS |
| 原生 JUnit | 25/25，0 失败/错误/跳过 |
| Python 独立 Search 边界 | 6/6 |
| Android Lint | 0 错误、11 警告；未屏蔽 |
| APK 安装身份、版本、min/target SDK | PASS |
| APK v2 签名 | PASS，本地 Debug 测试证书 |
| DEX/资源隔离 | 1297 个定义类；无 Flutter 引擎、旧 Core 入口/ZIP 宿主或其他业务模块实现 |
| Android 真机/模拟器安装与功能 | NOT RUN；`adb devices -l` 没有设备 |
| 根 Flutter/其他八个独立应用构建与测试 | NOT RUN；不属于本轮构建 |
| GitHub Actions | 未调用 |

11 条 Lint 警告涉及图标包资源名称查询、数据提取规则、应用图标、布局工具构造器及字符串国际化，详情保留在交付目录的 Lint 报告中。没有把警告说成零问题。

## APK

- 文件：`OmniFlow-Search-0.1.0-p0-debug.apk`。
- 大小：1,190,869 字节。
- SHA-256：`d1e1894b4113c9b6ac02789a5e2da190ebfda87edb6313e9335ec9c6cdc3b044`。
- 包名：`dev.omniflow.search`；版本 `0.1.0-p0` / versionCode `1`；minSdk `24` / targetSdk `36`。
- 证书 SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。仅为本地测试签名，不是生产签名发行。
- 本地交付与证据：`D:/Android/Builds/OmniFlow-search-independent-20261030/`。原始 APK 同时保留在 `apps/search/app/build/outputs/apk/debug/app-debug.apk`。

新包名与旧 Core 的安装身份不同，未读取、迁移或清理旧 Core 数据；实际并存安装、卸载 Core 后启动仍需设备验收。GitHub 测试预发布附件来自本地构建，不是 Actions 工件，不适用 Actions 工件保留期。

## 未验收范围

尚未进行真实应用/快捷方式启动、联系人和日程 Provider、授权/拒绝/撤权、Shortcut Host 资格、IME/模糊/大字体、冷启动和性能、升级/进程恢复及不同 ROM/API 兼容性验收。跨 APK Notes/Todo/RSS 搜索、AI 交接、二维码、OCR、完整查询语法和完整 S0—S6 范围不因本轮编译通过而完成。

分支清理仅针对已成为合并主线祖先、且不承担仍有效 PR 基线的分支；未合入功能和本地 Core15 工作树继续保留，具体远端 SHA、工作流预检、清理清单和合并回执存于交付目录。
