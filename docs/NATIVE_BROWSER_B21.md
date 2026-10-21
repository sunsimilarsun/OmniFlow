# OmniFlow B2.1 · Adblock 过滤订阅（Draft）

## 当前实现

B2.1 在 B2.0 的 Kotlin `BrowserActivity` 中新增 **「净化 → 管理 Adblock 订阅」**。同一正式 APK，Android System WebView 不变。订阅功能仅在打开浏览器后初始化，不在 `RouterEntryActivity` 中加载。

| 功能 | B2.1 行为 |
| --- | --- |
| 添加远程订阅 | 仅接受 HTTPS URL，无用户名密码，最多跟随 3 次 HTTPS 重定向 |
| 推荐订阅入口 | 仅在用户主动选择并二次确认下载时，提供 EasyList 和 AdGuard 中文过滤规则示例；**不会后台自动订阅** |
| 导入本地文本 | Android 系统文件选择器 ACTION_OPEN_DOCUMENT，读取 TXT 文本 |
| 订阅数量 | 最多 5 条，独立启停和确认删除 |
| 更新 | 单项手动更新、更新全部；浏览器进入前台时按 24 小时到期机会检查，无常驻后台服务 |
| 规则统计 | 每份订阅展示已解析可用数量、跳过数量、最近成功时间、最近错误 |
| 规则执行 | WebView `shouldInterceptRequest` 使用已编译内存快照；先应用例外规则，再应用阻断规则，内置 B2 列表作为无匹配时兜底 |
| 元素隐藏 | 仅支持基础的选择器，跨订阅 `#@#` 元素例外优先；通过 JSON 转义后设置 CSS `textContent` |
| 故障恢复 | 下载/解析失败不替换上次成功的内存规则；缓存由 `AtomicFile` 写入和恢复 |

## 支持的 ABP 语法子集

可执行示例：

```adblock
! 注释
||ads.example.com^
||cdn.example.com/banner*
@@||cdn.example.com/needed.js
||adserver.example.net^$third-party
||adserver.example.net^$~third-party
||ads.example.com^$domain=news.example.org|~shop.news.example.org
##.sponsored
news.example.org##div.ad-banner
news.example.org#@#div.ad-banner
```

当前提供的可选推荐列表：

- **EasyList**：`https://easylist.to/easylist/easylist.txt`
- **AdGuard 中文过滤**：`https://filters.adtidy.org/extension/chromium/filters/224.txt`

这些地址仅预置为添加界面的可选操作，不会随安装自动下载。列表在未来可能更新、变更大小或重定向；如果超出资源预算，浏览器会明确拒绝并保留已有订阅。**推荐列表的名称不意味着浏览器支持其中所有规则。** 对网站的 `$third-party` 判断采用保守的同站近似算法，针对常见 `.co.uk`、`.com.cn` 等复合公共后缀已避免明显误判；要实现完整准确性仍需后续引入公共后缀数据库。

目前**不支持**正则 URL 规则、资源类型选项（如 `$script`、`$image`）、`$redirect`、`$removeparam`、`$csp`、复杂高级 ABP/AdGuard 脚本、扩展 CSS `:has()`、过程型元素过滤、JavaScript 规则及 Scriptlet。解析器遇到这些规则时明确跳过，避免错将高级规则解释成过宽拦截。已有的 B2 内置广告域名表仍继续启用。

**注意**：即使添加 EasyList、AdGuard 等现成列表，App 也只会执行其中被本解析器识别的部分。管理页显示“可用 / 跳过”数量；不能把成功下载误当成全量兼容。WebView 本身也不能完整观察所有 Service Worker、blob、重定向和浏览器资源类型。

## 资源和安全预算

- 远程订阅通过 HTTPS 获取、10 秒连接/20 秒读取超时，不接受降级为 HTTP 的重定向，不下载或执行脚本；在浏览器私有文件中存储。
- 单文件最大 **32 MiB**，最多 **600,000 行**、**200,000 条可执行网络规则**和 **50,000 条元素规则**；所有已启用订阅合计最多 **400,000 条网络规则、100,000 条元素规则**。超过预算时拒绝新订阅、重新启用或更新，不截断后声称规则完整。
- 元素规则仅接受简单 id/class 选择器及最多四层后代关系；拒绝脚本、伪类及过复杂选择器。
- **性能策略**：下载/解析/编译仅在浏览器后台单线程进行；网络规则依域名索引，元素规则按适用网站索引，页面只注入至多 300 个元素选择器。容量数字不是已在所有手机上验证的性能指标；在低内存设备上应先启用 1—2 个订阅观察占用，再逐步增加。大列表的首次编译、内存占用与更新速度仍需真机基准确认。
- 仅自动更新已启用的 HTTPS 订阅；离线 TXT 内容只会在用户重新导入时更改。
- 不创建 VPN、系统代理、无障碍后台行为或远端内容清洗服务。订阅管理在独立单线程工作池运行，网页请求只使用 volatile 不可变快照。
- 站点级“关闭广告拦截”设置仍由 B2.0 管理：关闭后该网站**全部**过滤来源均暂停，既包含内置列表也包含订阅规则。
- 未引入默认启用的公共订阅 URL，用户可自行输入合适的 HTTPS 地址。列表订阅需要遵守提供方条款。

## 真机验收

通过 GitHub Actions 对应 B2.1 分支运行的 Artifacts 下载 **`OmniFlow-B21-adblock-subscriptions-profile-apk`**，解压安装 `app-profile.apk`。此测试版显示为 **「OmniFlow 订阅测试」**，包名 `dev.omniflow.omniflow.b21probe`，可以和之前的稳定版、B1、B2 测试版并存；**不需要卸载原应用或清空规则数据**。

建议按顺序验证：

1. 点击测试版图标，确认仍然只打开 Kotlin Router；进入「设置 → 打开内置浏览器」。
2. 浏览器「净化 → 管理 Adblock 订阅」，测试添加公开 HTTPS TXT 订阅，检查下载、成功/跳过数量；再次进入确认持久化。
3. 导入一个自编 TXT 含 `||ads.example.org^`、`@@||ads.example.org/allowed.js`、`example.org##.sponsored`，验证可用数量、白名单和元素规则。
4. 停用一份订阅后网页重载，预期该订阅不再参与阻断；启用后重新生效。删除必须二次确认。
5. 断网后尝试更新，必须显示失败并保留上次有效规则。测试超过大小/数量限制的文件必须拒绝。
6. 按网站关闭广告拦截，再次进入浏览器应保留该网站选择；普通购物、视频网站和登录页不得被不合理地破坏。
7. 检查网址拒绝不支持的 Scheme、下载需要确认、多标签/历史、视频全屏仍正常。
8. 比较同一手机 B2.0 与 B2.1 的 Router 冷启动报告，确认浏览器过滤订阅没有提前进入桌面启动链路。

自动化测试包含 Kotlin JUnit 真实解析器语义测试、Python Manifest/安全边界检查、Flutter 全量测试和 Android Debug/Profile APK 编译。**CI 通过不等于真实网站兼容性或手机性能验收通过。**

## B2.1 容量扩展（2026-10-21）

此前候选版本使用 4 MiB、4 万网络规则/份、1 万元素规则/份、6 万网络规则总预算，现已放宽至上表。新增跨越旧限额的 Kotlin/JUnit 大样本回归，并对站点级元素规则建立索引，避免随订阅容量扩大而对每个网站都全表扫描。这些调整不改变仅支持 ABP 语法子集的事实，也不能保证不同内存规格手机都能同时启用全部限额。

## B2.2 / B3 后续方向

B2.2 继续增强 ABP 常见路径/资源类型规则、元素过滤和图文清洗，逐步降低主流订阅的跳过比例；前提是 WebView 提供足够可靠的匹配上下文。B3 才做允许访问媒体的嗅探，B4 做独立播放器、缓存及支持的格式边下边播。不得因规则订阅引入 Router 冷启动前的网络请求。
