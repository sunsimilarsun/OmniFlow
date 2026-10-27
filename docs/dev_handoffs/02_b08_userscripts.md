# B08 · Via / Greasemonkey 常用能力增量接续记录

更新时间：2026-10-27 13:12（Asia/Shanghai, UTC+08:00）
任务：附件「02 · B08 Via 风格油猴脚本兼容增量」的**第一可交付切片**，不是完整 Tampermonkey / Via 兼容。

## 事实基线、分支与 PR

- 本轮采用 `main` HEAD：`76fd7bce232cd368e1d223a244f20cdaa72783ac`。
- 独立分支：`feature/r2-b08-gm-compat-20261027`（直接从上述 main 创建；不改动 main 或其他分支）。
- Draft PR：[ #72 · feat(b08): first scoped GM_addStyle / GM_info compatibility slice ](https://github.com/sunsimilarsun/OmniFlow/pull/72)。
- 本轮**已推送功能及测试**提交：`26463b60f91faa3c2d5e42271376d481e8196211`。
- 原 #56、#62 的有效 B08 源码已随 #71 合入 main；本轮未 cherry-pick 或复制旧实现。
- `AGENTS.md` 已核对；此轮未申请 APK 交付。此前 `docs/dev_handoffs/02_b08_userscripts.md` **不存在**，本文件为首次创建。
- 交接文档 HEAD 提交 SHA：在本轮最终 PR/对话回复中记录，避免文件自引用。

## 四类状态（禁止混淆）

| 状态 | 当前事实 |
| --- | --- |
| 已有源码 | 是。B08 导入、人工 HTTPS 安装、匹配、站点关闭、JS 注入、复制、导出、回退均来自 main |
| 已接入真实入口 | 是。复用 `BrowserUserScriptRules` → `BrowserUserScriptStore` → `BrowserUserScriptInjection.wrap`；document-start 与 onPageFinished 两条原有路径均调用同一 wrap |
| 已运行自动测试/构建 | **130/130 GitHub 分支源码结构断言通过**；隔离复制的纯 Kotlin 规则经 JDK 21 / Kotlin 1.9 编译并运行 **16/16 烟测通过**（均非仓库 JUnit/Android 编译）。Android Actions 本轮执行前失败，见下文 |
| Android 实机通过 | 否。无本轮真实 WebView/设备验证 |

## 本轮代码切片

### 已实现

1. `native/android/BrowserContentScripts.kt`：
   - 解析、显式允许 `@grant GM_addStyle`、`@grant GM_info`；无 `@grant` 或 `@grant none` 时 **不注入** GM API。
   - 未实现的 `@grant`（包括 `GM_getValue`、`GM_xmlhttpRequest`、`GM.addStyle`）、空授权和 `@grant none` 与其他授权混用时报告不兼容。既有 Store 拒绝新保存，运行时检查阻止旧的不兼容脚本执行，不删除旧数据。
   - `GM_addStyle(css)` 只创建当前页面 `<style>` 并插入 head/documentElement；极早注入时 DOM 根尚不存在则在 DOMContentLoaded 后尝试插入。返回 HTMLStyleElement，不提供原生能力。
   - `GM_info` 是只读顶层对象，包含 `scriptHandler=OmniFlow` 与脚本元数据（name/version/namespace/author/description、实际已保存 matches/excludes/runAt、noframes、grants）。没有 Token、API Key 或 Android DB。
   - 两个 API 只声明在**单个已匹配脚本的调用函数作用域**，不主动挂到 `window`，不构建新的 `JavascriptInterface`。**并非安全沙箱**：用户 JS 仍可读取/修改当前网页。
   - 导出兼容 `.user.js` 的头部保留有效 GM 授权，不再一律替换为 `@grant none`；`state_v1` schema 不变，无迁移。
   - 运行路径收紧为 HTTPS-only，`@match http://` 的旧配置仍可读取/导出，但 HTTP 页面不执行；document-start 只注册 HTTPS origin。
2. `native/android/BrowserActivity.kt`：只调整安装预览说明，解释 GM 能力范围、无授权时不注入、HTTP 匹配不会运行；保留 B05 内容采集原有代码。
3. `native/android/test/BrowserAbpRulesTest.kt`：在既有 `BrowserUserScriptsTest` 中追加许可集、冲突授权、按授权生成词法 JS、导出保留授权，以及 HTTPS 匹配回归测试；未建立并行脚本引擎或新 Host 映射。
4. `tools/test_browser_userscripts.py`：追加接线与静态安全守卫；已有 CI 命令会发现该 test case，但本轮 CI **尚未运行到步骤**。

### 当前兼容契约

- `@match`、`@exclude`、`@run-at`、`@noframes`、`@grant none` 按现有约束；新支持 `@grant GM_addStyle`、`@grant GM_info`。
- **未支持**：`@require/@resource/@connect/@include`，其余 `GM_*` 或 `GM.*`、iframe 运行、存储、菜单、跨域代理、远程依赖、静默更新。
- `document-start` 在部分 WebView/AndroidX 缺失时仍沿用原有页面完成回退；**不声称一定在 DOM 创建前执行**。
- 在只定义 `@grant GM_info` 的脚本中不存在本工具提供的 `GM_addStyle`；反之亦然。网页自身定义的同名全局与本子集无关。
- 导出保留 `@grant` 并不意味着跨脚本管理器功能完全兼容；本版没有 Greasemonkey sandbox API 和权限隔离。

## 已实际执行的验证

1. GitHub 直接获取功能提交 `26463b60…` 的 diff：确认仅改动以上 4 个文件，未改 Host/Router/Flutter/Room 等。
2. 针对 **PR #72 功能提交上的真实 GitHub 源码**，执行内存中 130 项可重复的字符串/结构断言：`130 passed / 0 failed`。覆盖 Bootstrap 映射仍可读、无 JavascriptInterface、安装与下载守卫、原有导航隔离、存储/回退、GM 限权、HTTPS guard、双注入入口、Kotlin 回归用例存在等。**这是静态校验，不是执行 Python unittest/真实 JS 或 Kotlin 编译。**
3. 额外将当前分支 `BrowserUserScriptRules` 的纯 Kotlin 策略片段复制到独立临时 JVM harness（`/tmp/omniflow_b08_rules_smoke.kt`，未提交、不是项目源码树），执行 `kotlinc /tmp/omniflow_b08_rules_smoke.kt -include-runtime -d /tmp/omniflow_b08_rules_smoke.jar && java -jar /tmp/omniflow_b08_rules_smoke.jar`：**16/16 PASS**，覆盖 GM grant 白名单/冲突/未知授权、HTTPS 运行、站点关闭、文档启动 origin 限制。初次仅该临时 harness 使用 `r.Entry` 非法类型引用导致编译失败；改为 `BrowserUserScriptRules.Entry` 后重新编译及运行通过（编译器另有 1 条原有冗余 Elvis 表达式警告）。**不等于 Android Host 源码/JUnit 编译或运行通过**。
4. GitHub Actions 本轮实际运行：[run #40453659263](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40453659263)，head 为 `26463b60…`，结论 failure。其 android job `122021895533` 的 `steps=[]`，profile job skipped；属于 Runner/环境在测试执行前的阻塞，**不是代码编译失败，也不是测试通过**。
5. 本会话容器有 Kotlin/JVM 1.9、Java 21、Python、Node，但无 repo checkout（私有仓库、容器网络 DNS 不可用），无 Flutter、ADB、Gradle/Android SDK；无法在这里执行仓库的 `python3 -m unittest ...`、`:app:testDebugUnitTest`、Flutter analyze/test 或 Debug APK。

## 未验证与风险

- Kotlin/JUnit 及原 Python guard **尚未真实运行**；Android WebView 的 GM_addStyle/GM_info 行为、document-start 能力探测、跨标签/导航/iframe、JS 语法及运行时异常反馈待真机证实。
- JS 注入属于当前页面上下文；CSS 可能受网页 Content Security Policy 或页面 DOM 生命周期影响。禁止宣称脚本隔离或突破站点 CSP。
- HTTP-only 旧脚本会保留数据但停止运行；属于可见的兼容变化，集成评审须确认这一 HTTPS-only 安全要求。
- 与其他模块的共享文件只有 `native/android/BrowserActivity.kt` 安装预览附近；集成前对 B05 BrowserActivity 的后续改动进行三方 diff 审查，不整文件覆盖。
- 单页应用 history/hash 地址变化暂未处理；旧 `window.__omniflowB08Executed` 去重按文档有效，不能无界重复注入。
- 目前无原生 JS bridge 通道安全审计/设备隔离实测；**不要**直接实施 GM_getValue/GM_setValue 或菜单命令的 native 接口。

## 下一轮第一步（精确动作）

先对 `BrowserContentScripts.kt::BrowserUserScriptInjection.wrap`、`BrowserSitePreferences.kt::BrowserUserScriptStore` 与 `BrowserActivity.kt` 的页面/iframe 导航及 JSBridge 暴露面做安全核对；使用可执行 Android WebView 测试设备验证「匹配脚本有 GM API、未授权脚本无 GM API、网页/iframe JS 不能读原生 Content DB/API Key/Action Hub」。若无法证明受限桥接来源和隔离，暂停私有存储/菜单命令方案，先补 SPA URL 变化检测、去重策略的独立测试。

总控集成前：优先在可用 Android 构建环境执行 `python3 -m unittest discover -s tools -p test_browser_userscripts.py -v`、`cd android && ./gradlew :app:testDebugUnitTest --no-daemon`、`flutter analyze --no-fatal-infos`、`flutter test`、`flutter build apk --debug`，并在真实 WebView 验收授权子集。
