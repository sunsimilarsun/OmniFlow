# R2 · 原生应用搜索与中文拼音匹配交接

更新：2026-10-27；独立分支 `feature/r2-native-app-hanzi-pinyin-search-20261027`，首个代码提交 `bacdd208543b02daa9969214812fbf8de30a1b6a`。从 main `3d148fadb9180a22b9fbe38c5f5661cfd6a789e9` 派生，未经完整 Android 编译验收，仍为 Draft。

## 已核对主线真实行为

- 唯一快捷搜索 UI 为 `RouterEntryActivity`；真实搜索在输入后调用 `NativeLocalSearch.search`，应用范围默认开启，不读取 Flutter 模拟搜索页。
- 原实现仅 `label.lowercase().contains(query)` 或 `packageName.lowercase().contains(query)`；已支持直接汉字子串，但**没有**拼音全拼/首字母、评分排序或设备无应用可见时的专门诊断。
- 原 `queryIntentActivities(ACTION_MAIN+CATEGORY_LAUNCHER)` 依赖 Android 11+ 的可见性声明；两平台 bootstrap 已声明 scoped `<queries>`，**不能仅凭源码证明某台设备枚举正常**。
- `SearchScopes.apps=true` 是默认，但旧配置可以关闭它，因此现场也须检查用户配置。

## 本轮实施

1. 新增纯 Kotlin `NativeAppNameMatcher.kt`，对输入做 NFKC、ROOT casefold；按汉字/名称精确、前缀、包含优先，再匹配包名、拼音全拼、拼音首字母和音节间空格，固定排序、上限 12 条。
2. `NativeLocalSearch.kt` 在真实应用枚举 worker 中使用 Android ICU Transliterator，按设备实际提供的 Han-Latin 和 Latin-ASCII ID 动态启用；仅 Android API >=29 可用，且 ROM 无相关 ID 时安全降级为原生汉字/包名匹配。**不宣称所有系统版本或多音字都已完美支持**。应用名单/转写每 60 秒缓存，不在 Router 首帧执行。
3. PackageManager 未返回可启动应用时，使用当前用户范围的 `LauncherApps.getActivityList` 作辅助枚举。启动先尝试用户选择包的正式 launch Intent；它不可用且具有效组件身份时，仅尝试原选中应用的 LauncherApps 启动，不跨应用自动切换。
4. 原生结果中增加仅用于诊断的 `appsDiscovered/appsEnabled`；Router 显示应用范围关闭或系统无可枚举应用，避免用“没有匹配”掩盖可见性问题。
5. `scripts/bootstrap.sh` 与 `scripts/bootstrap.ps1` 均同步新 Kotlin 源文件；在已有 `NativeLocalSearchInputTest.kt` 追加汉字/全拼/首字母/大小写/NFKC/范围默认的测试源码。不索取 QUERY_ALL_PACKAGES。

## 已执行检查

- 在独立 JDK21/Kotlin/JVM 1.9 环境，使用**与已提交 Git blob 完全一致的** `NativeAppNameMatcher.kt`（Git blob SHA `4321071b4539a25d42f4ac86e593de8e651a65cd`）与本地 smoke harness 编译并运行：**15/15 断言通过**。该 smoke 测试没有 Android SDK，不涵盖 PackageManager/LauncherApps/Android ICU。
- 当前执行环境没有 flutter、Android SDK 或 ADB，仓库私有 Git clone 因 github.com DNS 不可用。本轮未运行 Flutter analyze/test、Gradle、Android JUnit、Debug APK、真机；新增 JUnit 测试**不是**实际运行通过的证据。
- 当前 R2 其他模块均还有开放 Draft PR，未合入本功能分支或覆写它们；启动与媒体模块未改动。

## 验收与遗留

1. 在 Android 10+ 不同厂商真机输入：`微信`、`微`、`weixin`、`wei xin`、`wx`、`ｑｑ`、包名、无结果词；确认包名和点击目标一致。切换 SearchScopes.apps=false 再打开，验证状态提示。
2. 检查系统 scoped 查询实际返回量与 LauncherApps 兜底；检查普通 app、工作资料隔离、已卸载、停用及不可启动目标。不得为搜索应用申请无理由的 QUERY_ALL_PACKAGES。
3. Android API24—28 **目前只保证原汉字/包名匹配，不保证拼音**。下一轮如需全版本拼音，先评估授权、体积可控的 Unicode 拼音数据或小字典，避免引入大型库或 GPL 数据。
4. 多音字（重庆/银行/长安）、名称异体/繁简、别名、联系人拼音、B05 内容拼音均为后续精度任务，不得将第一切片宣称为通用中文搜索引擎。
5. 合并前运行 Host bootstrap 双平台复制、`./gradlew :app:testDebugUnitTest`、`flutter build apk --debug`、真机冷启动/键盘/路由回归；若失败优先修根因。

## 下一轮第一步

先取得可用 Android SDK 工具链，对原生应用枚举和点击进行带真实 Installed Apps 的设备验收；在此基础上审查轻量 API24—28 汉字拼音覆盖策略，以及 B05 中文内容检索是否需要拼音入口。明确结果后再变更主线。
