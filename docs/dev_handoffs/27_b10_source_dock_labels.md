# B10 P1: Router / Browser 共享来源名称显示（2026-10-28）

## 基线、范围与事实
- 原始 B10 审计提交：`839af0361eb40c28dca731efe4daf73f26a6de34`。
- 本隔离分支：`fix/b10-source-dock-labels-20261028`，Draft PR #110，合并目标仅为 `integration/batch-b-b10-20261028`。
- **仅修复来源名称显示**；不修改原生 Router 指定应用失败策略、不增加浏览器或 SAF writer、不迁移旧数据、不覆盖本地未提交 ROADMAP。

## 已提交接线
1. 复用原生 `OmniUiPreferences` 中 v1 `showSourceLabels`，Flutter `AppearancePreference` 新增可切换 UI。
2. Router 每次按现有偏好刷新时更新 `FloatingSearchPanel`：纯图标与名称两种模式，来源行缩短，顶部来源名称在窄屏/隐藏状态不显示；选中来源 ID、图标及 TalkBack 文案不变。
3. Browser `BrowserChromePanel.setSources` 按同一偏好显示文字单元或 48dp 图标单元，保留点击原始 source ID、TalkBack 文案；恢复浏览器时重新从原生 prefs 读取。
4. 复用现有偏好 schema（可选字段缺失默认 true）；增加 Kotlin/Flutter 往返、非法类型、保存失败、展示尺寸的测试源码。

## 验证
- **SDK-independent Kotlin 已实际执行**：直接从本分支下载 `native/android/SearchUiContract.kt` 与 `native/android/test/SearchUiContractChecks.kt` 的精确内容，本地 `git hash-object` 分别为 `b805b896762562266608b09a5308fc9c18481a7e`、`f1330c491b641714c5a1a6e8554ffa1e9ba29093`，与 GitHub blob SHA 完全一致。Kotlin 1.9/JDK21 编译运行 `SearchUiContractChecks.runAll()`，**32/32 PASS**；包括新增开关兼容和布局尺寸检查。这不是 Android 视图、Gradle/JUnit 或 Flutter 运行测试。
- GitHub 改后 9 文件 SHA 回读，11/11 结构与关键接线条件匹配。这是**静态检查，不是 Flutter/JUnit/Android 测试通过**。
- 当前环境无法进行 Android SDK/Flutter Gradle 构建；未运行 Dart 测试、JUnit/设备测试。B10 既有全套 25 Flutter 失败未因此改变。
- 待 B10 在真实开发环境执行：`flutter test test/search_ui_preferences_test.dart`、`./gradlew :app:testDebugUnitTest --tests '*SearchUiContractTest*'`、`flutter analyze`、本地 APK 与两种 UI 真机（IME/返回/旋转/TalkBack）检查。

- 自动触发的 Actions run `40623916769`：android job `122604195781` 为 failure，检查 job steps 返回空数组，profile skipped；尚未进入任何编译/测试步骤，属于 Runner/启动侧阻塞，**不能推断代码失败或成功**。

## 遗留与交接
- 用户可能设置 `sourceIcons[id]="app"`，浏览器纯图标时使用通用搜索图标；不是业务路由变化。后续可由 B10 单独考虑使用对应应用图标。
- 同时编辑 `RouterEntryActivity.kt` 的 PR #111 应由 B10 串行合入并复测。
- 无旧数据权威切换；保持 Draft 直到实际验证。
