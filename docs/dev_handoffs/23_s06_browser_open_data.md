# S06 · Browser 开放书签、用户脚本与过滤规则 — B1 交接（2026-10-27）

## 0. 权威声明与可追溯基线

- Repo: sunsimilarsun/OmniFlow
- 执行时远端 main: ad958d2057d249be4ba738ac8f72ac4609b65bfb
- S06 独立分支: feature/batch-b-s06-browser-open-data-20261027
- 此分支从 main 创建；不依赖未合并 S00 代码。后续 B2 仍受 S00 SAF writer freeze / S05-R 偏好端口约束。
- 相关 Draft: S00 #92 (head 11847d45a1a4201cd6adee4d9385c1fbf640ba25)、S01 #93 (head 424de40f8c669c5c9e4f885c0d1b7c85f6b6e346)、UI #94 (head 463db9f9e3f6d1fbbe4bbb258a9d50ddd780feeb)、Batch B #95 (head a46894a83b364cd4255e5d08376c0ce1833efa88)；检查时均 Draft/未合并。
- 已读 AGENTS.md 与 PR #95 docs/batch_b 全部前置契约（README、STORAGE_CONTRACT、MODULE_OWNERSHIP、UI_PARITY、MIGRATION_ACCEPTANCE、START_TASKS、task_manifest）。
- S06 独立 Draft PR: https://github.com/sunsimilarsun/OmniFlow/pull/105 （base main，源码与测试均在独立功能分支）。
- 首轮五个 Kotlin 源码/测试源码最后提交：98af8ce25afebed1c0231db3dbe8b9089f07bb73；首次交接提交：7f1bf5c4400daf92fbb953ae735e3d36b2f7beda；后续交接文档修订与最终实际 HEAD 以 PR #105 为准。
- 真实静态核对：GitHub 回读 6 个目标文件、15/15 条源结构断言符合预期、18 条 JUnit @Test **仅源码**；没有运行 Android/Kotlin 测试。
- 历史基线不是自动通过证据。

## 1. G0 — 源事实审计

1. BrowserBookmarkStore.kt: SharedPreferences omniflow_browser_bookmarks_v1，只存 URL/title，最多 300 条；不存在旧 ID、folder、tags。当前仍是 bookmark 业务权威。
2. BrowserSitePreferences.kt: 独立的过滤关闭网站列表 omniflow_browser_site_settings_b2；BrowserUserScriptStore 是 omniflow_browser_user_scripts_b08/state_v1，已有 id/backup/disabledHosts、版本和强制同步提交。
3. BrowserContentScripts.kt: B08 UserScriptRules/Import/Export/Injection 已存在；当前 @grant 仅 GM_addStyle / GM_info，默认不执行 iframe，运行时强制 HTTPS；@require/@connect 等明确不支持。禁止重建第二套注入器。
4. BrowserSubscriptionManager.kt: 订阅元数据本地存储与原始订阅内容/编译缓存是不同角色；运行时更新/网络抓取仍由原 manager 唯一负责。
5. BrowserActivity.kt 及 host bootstrap 为共管路径；本分支不修改。原 UI 本地导入/导出仍是旧 B08 流程，不能误以为已接新的 B1 codec。
6. 旧用户数据未读取、更改、迁移、删除或清空；S00 SAF Workspace 尚未冻结通用写入及外部编辑 CAS。

## 2. G1 — 本轮新增独立源码

| 文件 | 已提供、待运行验收的功能 |
| --- | --- |
| native/android/BrowserOpenDataBookmarks.kt | bounded Netscape bookmarks.html 编解码/预检：原 ID 与便携 ID、title/url/folder/order/tags、Unicode IDN、HTML entity 和输出转义；拒绝非 HTTP(S)、userinfo、敏感 query、主动 HTML、损坏/重复/旧收藏冲突；无自动同名覆盖 |
| native/android/BrowserOpenDataScripts.kt | 复用 B08 Imported/Entry/Export，按现有 @grant/@match/@exclude/@run-at/@noframes 范围校验；源文件哈希、同 ID/namespace+name 冲突、未知 meta/GM 拒绝；恢复候选始终 enabled=false / PENDING_REVIEW、需信任和站点权限的显式复审 |
| native/android/BrowserOpenDataFilters.kt | Browser/filters/config.json (subscriptions、过滤例外站点与脚本关闭站点) 与 user-rules.txt 的白名单 codec/预检；只有用户配置，绝不带入下载订阅副本、Provider 编译结果、更新时间/统计、浏览器会话 |
| native/android/BrowserOpenDataChanges.kt | 文件不存在/SAF 撤权/外部编辑哈希冲突、显式删除确认与 tombstone intent DTO；全部 canWrite=false，只是预检，不冒充 SAF 事务 |
| native/android/test/BrowserOpenDataTest.kt | HTML/XSS、unsafe URL、实体、目录/tag 顺序/ID、重复、IDN、格式损坏、外部冲突，B08 meta/GM、HTTPS/frame、默认禁用、敏感字串、Filter JSON/规则、授权撤销及 tombstone 测试源码 |

说明：
- 逻辑用户文件目标为 Browser/bookmarks.html、Browser/userscripts/*.user.js、Browser/filters/config.json、Browser/filters/user-rules.txt；实际可见目录与 SAF 写入必须由 S00 完成和 B10 接线。
- 对旧 URL/title 书签 ID 采用基于原 URL 的 deterministic UUID，原有目录/标签本就不存在，不能假称无损恢复不存在的旧字段。后续 URL 改动必须保留已赋的 stable ID，不应再用 URL 重算。
- 对已有脚本 ID，B2 必须建立经 S00 验证的独立 fileName -> B08 ID 映射/manifest；不能以 .user.js 文件名、SAF documentId 或 hash 覆盖旧 ID。恢复脚本全部待复审、默认停用。
- BrowserOpenDataBookmarks.revisionMatches / BrowserOpenDataChanges.inspect 只校验当前读到的哈希，不等于 Provider 级原子 CAS；不依赖时间戳选择版本。
- 脚本敏感字面量扫描是保守启发式，不可当作检测所有秘密的证明。必须在 UI 显示源代码与导出范围、默认关闭，敏感数据需以 S00/S03 白名单二次审计。任意受信任脚本仍可读取其匹配页面 DOM，用户启用前要清楚显示风险。
- HTML 支持常见 Netscape DL/H3/A 子集，而非浏览器 HTML/DOM 任意格式；超出范围返回错误、保留原文件。
- Filter 的 config.json 是一个**逻辑配置文件**，内部字段严格区分过滤例外与脚本关闭站点；不创建另一套 Browser source dock showSourceLabels 偏好。该开关唯一 owner 为 S05-R，Browser 是 B10 阶段的只读消费者。

## 3. G2–G5 验收状态

| Gate | 当前状态 | 证据/未完成项 |
| --- | --- | --- |
| G0 源事实 | INSPECTED | 本轮通过 GitHub 读取当前主线 B08 相关实现与约束 |
| G1 业务编解码 | SOURCE_COMMITTED / UNEXECUTED | 独立 Kotlin codec + 回归测试源码已提交；尚无 Kotlin/Gradle 真实编译 |
| G2 SAF staging | BLOCKED | 等待 S00 P0 provider capability / file writer freeze |
| G3 authority | LEGACY_AUTHORITY | 旧 SharedPreferences 仍是唯一线上业务权威，无文件 cutover、无旧 writer freeze |
| G4 App UI / Router-Browser | NOT_CONNECTED | B10 才能串行改 BrowserActivity、Search dock 与共享导航 |
| G5 JUnit/Flutter/APK/设备 | NOT RUN | 根据用户决定，待 S00–S09/B10 代码完成后集中验收 |

本阶段绝不报告“存储已迁移”或“脚本已从开放文件恢复”。源文件还未纳入生成 Android Host 的显式复制列表，不能把源码存在作为编译通过证据。

## 4. 共享文件的最小集成需求（交 B10，禁止 S06 私改）

1. scripts/bootstrap.sh 与 scripts/bootstrap.ps1 的 Android Kotlin 主源码复制列表增加 **四个**新的 BrowserOpenData*.kt；测试复制列表增加 BrowserOpenDataTest.kt。若有新的 Host 同步脚本/构建矩阵，须同步；不新增依赖或浏览器执行引擎。
2. B10 在 BrowserActivity 用户主动点击导入/导出入口时调用预检，展示 ready/unchanged/conflict/fatalError、源文件完整 SHA-256；用户修改后重读并比较 hash。已有书签/脚本 Store 的写入/启用操作必须在用户明确确认、权限审查后才发生。
3. SAF/外部编辑与 tombstone 真正的持久写入由 S00 接口提供，所有错误状态保留用户草稿及旧 SharedPreferences/数据。不得在启动时扫描完整 Browser 目录或初始化 WebView/SAF。
4. 来自 S05-R 的 showSourceLabels 应仅作只读输入；Browser 不得另建同名 key，也不得把此偏好写进 Browser/filters/config.json。
5. 脚本站点信任、grant 展示与启用操作沿用 B08 setEnabled/siteEnabled 流程，不能把预览 PENDING_REVIEW 当作启用许可。下载规则的 Provider 缓存要能失效重建，不迁入备份。
6. B2 全量迁移前实现旧 SharedPreferences 一致性快照、每条 ID/来源/哈希清单、可重入重启回读、逐条对账，失败保留旧源与目标候选；不允许 destructive migration。

## 5. 风险 / 已知缺口

- **未编译/未运行**：Kotlin/JUnit、Android Gradle、Flutter/Dart、APK、真机 SAF/WebView、外部文件并发与恢复均 NOT RUN，静态文件存在检查不等于测试成功。
- 旧 bookmarks URL/title 没有 ID，deterministic UUID 只是 B1 迁移建议，外部改 URL/多个相同 URL 时必须冲突审查，不能静默合并。
- XML/HTML 浏览器格式有差异；导入只支持安全 Netscape 子集，其他数据返回预检失败。不使用 HTML WebView 渲染。
- UTF-8 与非标准 Providers/文件编辑并发的物理行为没有设备证据；fileSha256 相等不是跨进程写锁。
- filter config 不包括远端实际下载后的规则文本和历史缓存；有无法表示的自定义订阅状态时应报告 PARTIAL，不能声明 full export。
- local user rules 大小安全预算 512 KiB，旧订阅缓存最多 32 MiB，不允许把缓存当本地规则绕过预算。
- 导入脚本需要同时审查权限、目标站点、源代码和启停权限；B08 原版本部分授权行为及 SPA 导航风险需在 G5 真机复核。
- 外部编辑的标签/目录/站点命名边界及 Provider 不支持场景均需测试。导入/导出前必须保护 URL query 和 JS 中的敏感字段。

## 6. 下一轮第一步

**S06 B1 后续 / B2 前置**：核查本 PR 源码 diff 与 Kotlin/JVM 类型诊断（测试集中执行前只做可行静态检查），待 S00 公布实际 Workspace SAF writer/manifest 契约后，设计 Browser 业务快照与 fileName -> stable ID manifest；然后由 B10 串行注册 host 编译清单与实际 Browser 导入/导出入口。只在模块所有权允许且有证据时扩展，不修改其他线程 PR。

交付纪律：此 PR 保持 Draft；无 Kotlin/JUnit/Flutter/Gradle/设备日志不得写 PASS；PR 和本文件保存实际 HEAD、基线、受保护路径、失败语义、后续负责人。
