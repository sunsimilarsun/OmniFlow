# OmniFlow B08 · 浏览器用户脚本 MVP（Draft）

代码基线：main `58b453b263e39fb4abd04455c51e6a59cf858136`，分支 `feature/b08-browser-userscripts-20261027`。

## 使用入口

原生浏览器 → 「净化/广告拦截」菜单 → 「管理用户脚本」。

- 「新建脚本」：填写名称、版本、匹配规则、排除规则、运行时机和 JavaScript 代码。
- 「导入本地 .js」：调用 Android ACTION_OPEN_DOCUMENT 读取本地 UTF-8 文件；识别文件头部 `// ==UserScript==` / `// ==/UserScript==` 之间的 `@name`、`@version`、`@match`、`@exclude`、`@run-at`。导入后进入同一个编辑器，先验证再保存。
- 新脚本默认**关闭**；须手动勾选启用。可编辑、关闭、二次确认删除；原生浏览器菜单也能为**当前主机名**暂停/恢复全部用户脚本。
- 设置存在浏览器专用的 SharedPreferences 中，使用同步 `.commit()` 确认持久化；遇到不可识别的旧数据/损坏数据禁止写入，避免覆盖原脚本。
- 编辑、启停、删除或切换站点状态会更新 document-start 处理器并重载当前网络页面。**此前执行过的 JS 无法逆向撤销**，重载是使状态生效的必要步骤。

## 语法（刻意的 Tampermonkey 子集）

支持 `@match`、`@exclude` 的 `scheme://host/path`：

```javascript
 // ==UserScript==
 // @name Demo
 // @version 1.0
 // @match https://example.org/*
 // @exclude https://example.org/private/*
 // @run-at document-end
 // ==/UserScript==
 document.documentElement.dataset.omniflowScript = 'on';
```

- scheme：`http`、`https` 或 `*`（仅二者）；host：精确主机、`*.example.org` 或 `*`；path：带 `*`NaN`<all_urls>`、IPv6/IDN 原文、URL 正则或带端口的元规则。
- 无有效 `@match` 拒绝保存，而不是假设全部网站。`@exclude` 始终优先。
- `document-end`：`onPageFinished` 时注入；`document-idle`：完成后约 350 毫秒，重新检查页面代际；`document-start`：只有当运行环境已有 AndroidX WebKit 1.9+ 且 WebView 内核支持 `DOCUMENT_START_SCRIPT`、`@match` 使用精确主机时，才通过 WebViewCompat 的文档启动钩子执行。否则降级至页面完成；因此**当前生成式 Host 不保证 document-start 发生在 DOM 构造前**。
- 该独立分支不修改 Gradle/bootstrap。如后续集成要正式启用文档启动注入，集成负责人需统一评估并添加 AndroidX WebKit 依赖，复查兼容性及真实设备；当前 B08 源码不需要添加新的 Kotlin Host 映射。

## 边界和运行时隔离

- 仅在用户显式启动的 BrowserActivity 中实例化、加载，不修改 RouterEntry、Flutter、播放器、内容库、媒体嗅探/下载、Adblock 订阅管理和共享 bootstrap。
- 仅在 HTTP/HTTPS 顶层页面执行。每个 WebView 的 document-start 处理器单独注册/释放。`onPageFinished`、延时回调和 JS 回复均校验 WebView 实例、导航代际、当前页面 URL（及错误消息的当前选中标签），JS 侧再次核验网址、匹配规则、排除规则和站点黑名单，以减少跨页面串执行。
- 只允许本地文件和用户手工编辑；**没有**远程脚本自动更新、脚本商店、`@require` 下载、GM 高权限 API、跨域代理、Android 文件读写或 JSBridge。网页 JavaScript 仍受 WebView 原有同源/CORS 策略，不新增特权。
- 这不是隔离沙箱：用户脚本可以像普通页面 JavaScript 一样读取当前匹配网站上的页面信息、Cookie 可访问部分或修改网页交互。不要在登录/支付页面启用不可信脚本。
- 容量限制：最多 30 份；单份 UTF-8 ≤64 KiB、合计 ≤256 KiB；每份最多 20 条 match 与 20 条 exclude，每条不超过 250 字；站点暂停记录最多 200 个。

## 检验与遗留事项

代码覆盖的自动测试：

- Kotlin/JUnit：`BrowserUserScriptsTest`（承载于已复制的 `native/android/test/BrowserAbpRulesTest.kt`）测试导入元数据、`@match`、`@exclude`、主机边界、禁用状态、非法 URL、错误规则、启动注入域限制。
- Python：`python3 -m unittest discover -s tools -p test_browser_userscripts.py -v` 验证 Router 隔离、Host 已复制源文件、脚本上限、导航回调及无原生 JS 对象桥接。
- Android CI：合并前须检查 PR 的 `:app:testDebugUnitTest`、`flutter analyze`、`flutter test` 和 Debug APK 构建/工件。

仍须 **Android 真机 WebView** 逐项验证：新建并启用、保存重启后生效、暂停与删除、两标签不同网站互不串台、前后导航与刷新、重定向及排除规则、脚本同步异常的提示、返回键、Adblock/正文抽取/嗅探/媒体下载回归；另需测试 document-start 特性在不同系统 WebView 版本的降级效果、跨进程恢复、单页应用的 History API 导航（v1 不对 SPA 无刷新路由重跑）、JS 异步异常（v1 无 JSBridge 无法可靠捕捉）。

不应将静态/JVM 测试通过等同于真实站点兼容性通过，也不应合并至 main，直至对应验收完成。


## 2026-10-27 Via 风格接续 R1

本切片从集成分支 `integration/b05-b08-audio-20261027` 接续，不建立第二套脚本引擎。

已补齐首个本地安装流程：

1. 用户通过“导入本地 .js”主动选择 `.js/.user.js`。
2. UTF-8 与 64 KiB 上限检查后解析元数据；安装前展示来源、名称、namespace、作者、版本、说明、站点范围、排除范围、运行时机、frame 约束与 grant。
3. `@grant none` 可继续；`@require/@resource/@connect/@include` 及其他 `@grant` 当前明确显示为不兼容并阻止新安装，不再静默忽略。
4. 用户点击“安装并启用”后才写入既有 B08 存储；匹配页面重载后仍使用原有 URL / WebView / navigationGeneration 防串页逻辑。
5. “本页脚本”显示已关闭、本站禁用、不匹配、不兼容、等待执行、已执行或执行错误；站点暂停仍会触发重载，因为既有 DOM 修改无法逆向撤销。

兼容旧数据：没有提高 SharedPreferences schema 版本。旧记录继续读取；若其源码包含本轮判定为不兼容的能力，则停止后续注入并在本页状态中标注，不把整个旧存储判为损坏，也不清空用户脚本。

R1 本地安装之后继续完成了下述 R1.1 HTTPS 安装链路。当前仍**尚未**实现：复制/导出、最近有效版本回退、SPA History API 重新匹配、iframe 执行、GM_addStyle/GM_info、脚本私有存储、受控远端更新。document-start 的设备支持边界仍须实机验证。


### R1.1 · HTTPS `.user.js` 主动安装

- 只拦截顶层页面、GET、带用户手势的 HTTPS `.user.js` 导航；普通 `.js` 子资源、iframe、无手势自动跳转不会触发安装。
- 地址栏手工输入 HTTPS `.user.js` 也进入同一安装流程，不先让 WebView 渲染脚本源码。
- 第一次确认只授权“获取并检查”；下载完成后仍进入 R1 安装预览，第二次确认才保存并启用。
- 独立 HTTPS GET 不读取或转发 WebView Cookie / Authorization；关闭自动重定向，最多手工跟随 3 次 HTTPS 重定向，拒绝 userinfo、非 443 显式端口和 fragment。
- 远程脚本限制 64 KiB；只接受明确的 JavaScript/text MIME 与 UTF-8（或未声明 charset），请求 `Accept-Encoding: identity`，不接受 HTML、GBK 或其他传输编码。
- 新远程请求会取消上一条仍在进行的脚本下载；Activity 销毁时取消任务并关闭专用 worker。
- 安装预览显式提示当前 WebView 的 document-start 能力；不支持时用户确认代表接受降级到页面完成阶段。当前 S1 仍只执行顶层页面，未声明 `@noframes` 时会显示有限兼容提示。

CI 已新增 `test_browser_userscripts.py` 的独立步骤；若 GitHub Actions 在任何 step 创建前失败，仍按执行环境阻塞记录，不能把它算作测试通过或源码测试失败。


### R1.2 · 复制、导出与最近有效版本回退

在“用户脚本管理”单项的“更多”菜单中：

- **复制为新脚本**：生成新 scriptId；沿用当前源码、站点范围与运行时机，但副本默认关闭，且不复制旧脚本的回退历史。
- **导出 .user.js**：用户明确选择 Android 系统文档保存器（ACTION_CREATE_DOCUMENT）后写出 UTF-8 文件。对兼容脚本重新生成头部，使 @name/@version/@match/@exclude/@run-at 与实际保存的配置一致，并保留可支持的作者/说明等字段。旧的不兼容脚本仅能原样导出备份，不会被宣称兼容。
- **回退上一有效版本**：编辑并保存*有实质差异*的代码或规则时，将当前静态校验合格版本保存为一份回退快照；纯启停不改变快照。回退需展示当前/备份站点范围并再次确认，恢复代码、匹配、排除、运行时机、名称与版本，**保持用户当前的启停状态**，并重载当前页面。再次回退可以切回先前状态。
- **删除**：删除主脚本时同步删除回退快照；保留既有二次确认。

数据约束：复用原有 SharedPreferences \`state_v1\`（schema=1），只增加可选的根字段 \`backups\`。旧配置缺少它时视为无备份；不迁移 Room，不另建数据库或事实源。当前所有源码与回退源码**合计**仍不超过 256 KiB；不足时拒绝本次保存，不会以丢弃历史掩盖容量问题。损坏配置仍禁止写入和清空。历史脚本若包含不兼容能力，不能替换一个可恢复版本。

导出生命周期：只缓存待导出脚本的 ID 与文件内容 SHA-256；Activity 重建后可以校验，若选择文件期间脚本内容已变化或被删除则拒绝写入。写出仅接受 SAF 返回的 **content URI**，不读取敏感 Key，也不请求任意文件路径权限。系统提供者写入异常时明确提示目标文件**可能不完整**，不宣称成功。

“有效版本”的范围仅为**静态规则校验和 B08 兼容性检查通过**，不是已经证实目标网站真实执行成功。运行时与真机检查继续留为 Draft 门禁。

自动化检查代码新增：\`oneStepRevisionKeepsPreviousValidContentOnly\`、\`exportingPreservesEffectiveRulesAndIsRoundTrippable\`、Python guard 的存储及 SAF 接线断言。测试文件已提交，不代表在 Android/Flutter 环境实际通过。


验证补充：会话容器仅提供 Kotlin/JVM 1.9 / JDK 21。用纯策略实现与简化的 UserScriptRules 桩做了 6 项独立烟测（复制/恢复的内容语义、启停保留、导出匹配同步、header 单一性、文件名净化），通过；该独立烟测**不是**项目原始源码的 JUnit 执行、Android Host 编译或真机运行。
