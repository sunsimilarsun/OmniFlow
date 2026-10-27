# OmniFlow R2 统一验收候选与下一轮入口

- 日期：2026-10-27
- 最新已核对 main（功能合入前）：`3d148fadb9180a22b9fbe38c5f5661cfd6a789e9`。
- 总集成 Draft：[PR #83](https://github.com/sunsimilarsun/OmniFlow/pull/83)。
- 首个聚合代码提交：`2b2799d566d8f9de210080fd3c4ee928ec725307`。
- 当前事实：**源码已汇合；R2 自动测试、Android Debug、Room v3 和设备验收未完成，不能宣称此 PR 已验收或直接发布。**

## 1. 已合并主分支的低风险 R2 切片

- [PR #73](https://github.com/sunsimilarsun/OmniFlow/pull/73)：只读 CI 证据审计、测试和总控交接 INDEX；在原 PR 有隔离 Python 11 项实际执行通过记录，无 Android 运行时修改。合并到 main。
- [PR #79](https://github.com/sunsimilarsun/OmniFlow/pull/79)：B05 备份数据边界交接文档；尚无备份导出/恢复业务代码，不得宣传用户可用。合并到 main。

## 2. 汇合的功能候选（全部保留源 HEAD）

| 来源 | 实现范围 | 本次尚未完成的验收 |
|---|---|---|
| #75 B05 | Room v3 的独立待整理与检索过滤 | 实际 Room 1→2→3、编译生成 3.json、旧库升级 |
| #76 B09 | 内容库详情→Action Hub | Flutter Widget、来源变更竞态、Intent 交接 |
| #78 B07 | 来源删除后 AI 快照/关联聊天清理 | Flutter/Room 删除回执、进程中断窗口与恢复 |
| #81 B10 | 精确文本摘录、批注和回跳 | Flutter 选择范围、UTF-16、已删原文 |
| #80 B11 | AI 检查点、显式继续与再确认 | Flutter 持久化/中断/人工外发测试 |
| #74 B06 | 旧卡＋API 卡混排、持久排序 | Flutter 页面与旧配置升级 |
| #77 Media | 同媒体代际/位置鉴权的时间点 seek | Media3/播放队列/设备 |
| #72 B08 | GM_addStyle/GM_info 首个隔离子集 | WebView 真实运行、document-start |
| #82 Router | 应用枚举兜底、汉字/拼音/首字母排序 | Android API29+/API24–28、系统可见性及用户所述“完全搜不到应用”问题 |

- #73/#79 已入主线，未重复叠加文件。
- R2 来源 #72/#74/#75/#76/#77/#78/#80/#81 与 #82 的源 HEAD 均为本候选 Git 祖先（compare behind=0）。
- 共享 `lib/src/content/content_library_page.dart`：逐行三方合并了 B05 Inbox、B09 动作按钮、B07 来源删除清理、B10 摘录按钮；`test/content_library_ui_test.dart` 也保留了并行增量。关键标记检查 18/18 通过，属于**静态存在性检查**而非 Dart 构建。
- 原模块分支及交接记录继续保留，不覆盖其 HEAD、不强推。

## 3. 明确验收红线

1. **完整代码可编译**：在 Windows Flutter 3.35.7 / Dart 3.9.2 / JDK17 / Android SDK 的独立工作树，对本候选运行 `flutter analyze --no-fatal-infos`、`flutter test`、`./gradlew :app:testDebugUnitTest`、`flutter build apk --debug`，并保留真实执行日志。
2. **Room v3**：从 main 编译导出的 v2 schema 出发，审查 #75 v2→v3 migration 和真实生成的 3.json；先测试 v1→v2→v3，禁止 destructive migration 和伪造 identityHash。
3. **Host 幂等**：Bash/PowerShell bootstrap 都复制新的 `NativeAppNameMatcher.kt`，同时验证 Action、Media、B05 Room patcher 幂等；Android 11+ 的 scoped package visibility 必须有效。
4. **关键设备矩阵**：外部分享→Inbox→全文搜索；来源删除→AI 残留清理；内容详情→动作确认；摘录定位；信息卡片跨类型排序；GM 样式注入；同媒体时间点 seek；汉字/拼音输入→正确应用、按指定应用打开。
5. **旧数据保留**：同签名 `adb install -r`，确认 Router 规则、RSS/OPML/已读、内容库 Room、Home Widget、媒体下载索引、脚本状态均不丢失。不得卸载清数据绕过失败。
6. CI `steps=[]` 或没有 artifact 时不可称为编译通过或 APK 交付。历史 main `76fd7bc` 的 Debug APK 构建成功**不覆盖本 R2 候选**。
7. 安装包上传成功后按 AGENTS.md 给出**本次确切 SHA 的** Actions artifact 链接和三天保留期；本次当前无已核实的 R2 工件。

## 4. 搜索问题的实际判断

- 主线已有 `NativeLocalSearch.launcherApps`，使用 `queryIntentActivities(MAIN+LAUNCHER)`，并且 `SearchScopes.apps` 默认 true。**无法凭源码证明用户设备当前返回了哪些应用**。
- 旧搜索按应用名/包名 contains；直输“微信”理论上可命中，输入 `weixin`／`wx` 不支持。应用完全搜不到须核对设备枚举、Manifest <queries> 和用户设置。
- 新 #82 使用 Android ICU Han-Latin/Latin-ASCII（API29+且设备支持对应 ID）并添加 LauncherApps 同用户兜底；API24–28 拼音尚未全面实现。原生匹配器在独立 Kotlin/JVM 1.9 环境用完全一致的 blob 15/15 断言通过；真实 Android 构建、ROM ICU、多音字和真机启动未验收。
- 另外 `SystemSearchBridge.kt` 仍保留独立的旧应用 label contains 匹配，需要后续与 Router 的策略统一；联系人/日历与 B05 中文全文检索不能直接视为已支持拼音。

## 5. 下一轮第一步（交接）

1. 总控：先在实际 Windows Flutter/SDK 工作树从 PR #83 HEAD 完整构建，定位首个真实编译错误和 Room v3 migration，再做定向修复；保持 Draft 直到能提供完整编译和设备证据。
2. Router 搜索负责对 #82 做 Android 真机 App 枚举、点击、汉字和拼音测试；优先解决“汉字搜不到应用”的具体原因。不要新增全包扫描权限。
3. 其它模块暂停重复修改 `content_library_page.dart`、Room schema，直到 PR #83 的共享合并和版本迁移真实验收；独立功能后续分支可先在不重叠文件中继续。
4. 全部验证通过后再由总控合并 PR #83 到 main，并更新本 INDEX／验收报告；不要将用户的“验收合并”理解为“允许宣称未运行的测试已通过”。
