# OmniFlow 九独立 APK 统一功能台账 v1.0-rc1

**文档状态：** 统一功能规划初稿，待产品评审；不是实现完成报告。  
**日期：** 2026-10-30  
**仓库：** sunsimilarsun/OmniFlow  
**规划基线：** Core 14 main = 44bedd802663dfa4af48752bff594ad051cf113e  
**架构依据：** [OmniFlow Independent Apps 架构规范 v1.0（设计草案）](https://github.com/sunsimilarsun/OmniFlow/blob/83263c542c9062137a197d445fd8c12ad668d7a8/docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md)  
**Search 依据：** [Search 产品功能规格 v1.0-rc1](https://github.com/sunsimilarsun/OmniFlow/blob/465a37d75edd9e8d5123c8622d6ffaf92a7d1d9c/docs/SEARCH_PRODUCT_SPEC_V1_20261030.md)  
**全库审计：** [功能规划文档全库盘点与归口审计](FUNCTION_PLANNING_AUDIT_20261030.md)

---

## 0. 台账目的与规则

本台账将历史产品规划、UI 原型、专项功能规格和开发交接中的用户需求统一到九个独立 APK。它用于回答四个问题：

1. 产品最终要有哪些功能？
2. 每项功能由哪个 APK 唯一负责？
3. 哪些跨 App 流程通过什么公开接口协作？
4. 每项功能达到什么可观察结果才算完成？

本台账是需求来源与归属的统一索引，不是将旧项目中的实现状态直接复制为当前完成度。

### 0.1 九个独立应用

| App ID | 应用 | applicationId（架构候选） | 唯一业务所有权 |
|---|---|---|---|
| APP-01 | Search | dev.omniflow.search | 搜索输入、来源、检索调度、排序和跳转决策 |
| APP-02 | Browser | dev.omniflow.browser | 网页浏览、标签、历史、书签、Reader、站点规则 |
| APP-03 | Media | dev.omniflow.media | 播放会话、播放列表、媒体缓存、下载和媒体库 |
| APP-04 | Notes | dev.omniflow.notes | Markdown 笔记、文章摘录、内容库、引用和文件工作区 |
| APP-05 | Todo | dev.omniflow.todo | 任务、清单、子任务、重复规则和提醒 |
| APP-06 | RSS | dev.omniflow.rss | RSS/Atom 订阅、阅读状态、信息源和信息卡片 |
| APP-07 | AI | dev.omniflow.ai | 模型配置、凭据、对话、上下文处理和生成记录 |
| APP-08 | Home | dev.omniflow.home | 桌面、Launcher、布局、Widgets 和只读摘要投影 |
| APP-09 | Actions | dev.omniflow.actions | 动作定义、审阅、批准、受控执行和执行回执 |

九个 APK 都必须能单独安装、启动、升级和卸载；没有必装 Core，也没有一个 App 充当其他 App 的运行宿主。

### 0.2 优先级定义

| 级别 | 含义 | 完成要求 |
|---|---|---|
| P0 | 单 App 独立可用的首发能力 | 不安装其他 OmniFlow APK 仍可完成该 App 的核心用户闭环 |
| P1 | 跨 App 协作与完整体验 | 通过版本化 IPC 与其他已安装 App 协作；缺少协作方时有明确降级 |
| P2 | 高级增强、可选入口或研究项 | 不阻塞 P0/P1；权限、设备支持和真实可行性先验证 |
| R | 研究/外部条件 | 不承诺排期或可用性，先核验官方接口、政策、授权和技术可行性 |

优先级是建议实施顺序，不表示用户已经逐项冻结。每个 App 的 P0 需要由对应详细规格进一步拆成开发批次。表中 P0/C、P1/C 表示该优先级的能力受系统资格或用户运行时授权约束；无授权时必须有降级，不能阻塞其他功能。

### 0.3 需求与实现状态必须分开

需求状态：

- **IN_SCOPE**：纳入本产品范围。
- **REVIEW**：需求已登记，交互或规则待产品确认。
- **CONDITIONAL**：依赖 Android 系统资格、用户授权或目标 App 公开能力。
- **RESEARCH**：尚不能承诺，先做可行性核查。
- **RETIRED**：明确取消，不进入新开发。

实现证据状态（另行维护，不得与需求状态混写）：

- **MAIN_SOURCE**：当前 main 可定位到相关源码，但尚不等于独立 APK 已完成。
- **PARTIAL**：只有部分流程或候选实现。
- **BRANCH_ONLY**：仅存在于未合并分支。
- **SPEC_ONLY**：只有设计/原型/规格。
- **DEVICE_VERIFIED**：指定 APK SHA、设备型号、Android API 和测试步骤均有可追溯通过证据。
- **RELEASED**：正式签名产物已发布。

本版不逐项伪造实现状态。实施阶段须补充源文件、测试文件、提交 SHA、构建产物 SHA-256 和设备验收证据。

### 0.4 统一验收原则

- 结果必须是真实数据和真实系统能力，不得用 Demo 假数据代替。
- “源码存在”“测试源码存在”“自动化通过”“APK 构建成功”“真机验收通过”是不同证据等级。
- 失败、无权限、未安装、不支持、空结果、超时必须分别表达。
- 用户可见的写入、删除、发送、支付、拨号、安装和系统设置变更均不得因搜索命中或 AI 建议而静默执行。
- 各 App 的业务数据只有一个权威所有者；缓存和索引可重建，不得成为第二份业务真相。
- 新产品从空数据空间开始；不迁移旧 Room/SQLite/旧 SharedPreferences 业务记录，也不自动删除旧文件。

---

## 0.5 当前执行范围（2026-10-30）

当前唯一优先开发应用为 APP-01 Search。Browser、Media、Notes、Todo、RSS、AI、Home、Actions 暂停业务功能开发，只保留必要的跨 App 接口约定；其他八个 APK 不进入本轮并行开发。

Search 按 S0—S6 单线推进。Android App Shortcuts（SR-008）按本轮用户决定由 P1/C 提升为 P0/C：必须实现资格检测、状态说明和无资格降级；不承诺普通应用可读取全部系统快捷方式。

## 1. APP-01 Search 功能台账

**定位：** Android 统一搜索、应用启动和跨 App 内容入口。  
**唯一所有者：** Search。  
**首发目标：** 独立完成本机搜索、应用启动、网页搜索、搜索引擎配置和基础查询解析。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| SR-001 | 独立搜索主页 | P0 | 独立 Launcher Activity；不依赖 Core/FlutterEngine；冷启动先显示可交互搜索框 | SEARCH_SURFACE、D12-001 |
| SR-002 | 玻璃/毛玻璃界面 | P0 | Android 12+ 支持系统模糊时启用；不支持时回退半透明背景；浅色/深色/跟随系统 | SEARCH_SURFACE、v0.18 UI |
| SR-003 | 搜索输入与键盘 | P0 | 自动聚焦/键盘弹出可配置；支持粘贴、全选、清空、Enter；输入防抖和取消旧请求 | SEARCH_SURFACE、D12-012 |
| SR-004 | 来源 Dock | P0 | 图标快速切换来源；名称可隐藏；当前来源高亮；来源顺序可调整 | D12-002、D12-003 |
| SR-005 | 已安装应用搜索 | P0 | 按显示名称、包名查找当前用户可见且可启动的应用 | Native Search、D12-006 |
| SR-006 | 应用别名/置顶/隐藏 | P0 | 用户可给应用配置别名、置顶或排除搜索；重启后保持 | D12-006、D12-007 |
| SR-007 | 应用启动 | P0 | 点击结果启动准确 package；卸载、停用或入口失效时提示，不静默启动其他 App | Native Search |
| SR-008 | Android App Shortcuts | P0/C | 查询并启动系统允许当前宿主访问的快捷方式；无 Shortcut Host 资格时如实降级 | D12-007、Home H0 |
| SR-009 | 用户自定义快捷入口 | P0 | 支持 Activity 和 Deep Link 两种自定义动作：名称/别名/目标包名、固定 URI 或 {query} 模板、已安装应用包名选择、首页与搜索结果中的快捷入口、启停、导入导出、旧结果重验；严格限定目标且禁危险 Scheme | NativeRouteStore、D12-007 |
| SR-010 | 联系人搜索 | P0/C | 获得 READ_CONTACTS 后按姓名/号码查询；撤权立即停止查询；最小化展示个人信息 | Native Search、D12-006 |
| SR-011 | 日程搜索 | P0/C | 获得 READ_CALENDAR 后按事件标题查询并打开准确事件；撤权和 Provider 失败有状态 | Native Search、D12-006 |
| SR-012 | 自定义搜索引擎 CRUD | P0 | 新增、编辑、删除、启停、排序、图标、别名和默认引擎设置 | D12-005、PRD |
| SR-013 | URL 模板与安全编码 | P0 | GET 模板；查询 UTF-8 编码；拒绝危险 Scheme、凭据参数和无效模板 | PRD、SEARCH_SURFACE |
| SR-014 | 搜索引擎导入/导出 | P1 | 用户主动导入/导出版本化 JSON；重复 ID/别名和危险 URL 校验 | D12-005 |
| SR-015 | 搜索来源快速切换 | P0 | 临时选择不覆盖默认来源；目标缺失时不自动切换其他来源 | D12-002、D12-003 |
| SR-016 | 直接 URL 搜索/打开 | P0 | 识别 HTTP/HTTPS；用户明确提交后交给 Browser 或系统浏览器 | SEARCH_SURFACE |
| SR-017 | 应用内部搜索 | P1 | 只使用目标 App 公开 Intent、Deep Link 或用户配置的合法入口；关键词正确传递 | 用户新增需求、Search 规格 |
| SR-018 | 中文规范化 | P0 | Unicode NFKC、大小写、全半角、空白和常见标点统一；原文保留用于展示/外部查询 | R3 Native Search |
| SR-019 | 中文分词 | P0 | ICU 基础切分 + CJK n-gram/受控词典；避免只按单字拆分；词典体积和许可证受控 | 用户新增需求、R3 |
| SR-020 | 拼音全拼/首字母 | P0 | 对应用名、快捷方式和短标题支持全拼/首字母；多音字和旧系统降级明确 | R3、D12-006 |
| SR-021 | 多关键词解析 | P0 | 空格、Tab、换行、中英文逗号/分号、顿号分词；本地默认 AND；引号短语 | 用户新增需求 |
| SR-022 | 统一结果模型 | P0 | 统一标题、摘要、来源、类型、匹配原因、稳定目标引用和允许动作 | Search 规格 |
| SR-023 | 相关性排序与去重 | P0 | 精确/前缀/包含/拼音/别名/摘要分层排序；同一对象跨 Provider 去重 | Search 规格 |
| SR-024 | 并发、取消和错误隔离 | P0 | 每个请求有 generation/requestId；旧结果丢弃；单一来源超时不阻塞其他来源 | Search 规格 |
| SR-025 | 系统设置搜索 | P0 | 只使用公开 Settings Action；目标页面不存在时显示不可用 | NativeSearchUtilities |
| SR-026 | 即时计算 | P0 | 安全受限解析器支持四则、括号、百分比；拒绝任意脚本/eval | NativeSearchUtilities |
| SR-027 | 搜索历史 | P0 | 本机存储，可关闭/删除；敏感查询默认排除；不云同步 | Search 规格 |
| SR-028 | 搜索范围和权限管理 | P0 | 每个来源独立启停；权限状态与 Android 实际授权同步 | SEARCH_SURFACE |
| SR-029 | ACTION_PROCESS_TEXT | P1 | 接收其他 App 明确分享的文本，只填入输入框；默认不自动执行 | Android 标准入口 |
| SR-030 | Notes 搜索 | P1 | 经 Notes 授权查询标题/摘要，返回稳定 noteId 并打开 Notes 详情 | Search/IPC 规格 |
| SR-031 | Todo 搜索 | P1 | 经 Todo 授权查询任务标题/状态，打开准确 taskId；Todo 未安装时不伪造结果 | Search/IPC 规格 |
| SR-032 | RSS 搜索 | P1 | 经 RSS 授权查询订阅/文章标题和有限摘要，打开准确文章 | Search/IPC 规格 |
| SR-033 | Browser 网页交接 | P1 | Search 发送经过校验的 URL；Browser 未安装时系统浏览器处理 | Search/IPC 规格 |
| SR-034 | Media/第三方播放器交接 | P1 | 只在用户选择媒体结果后交接 URI；Media 未安装时由用户选择系统/第三方处理程序 | 产品跨 App 需求 |
| SR-035 | AI 入口交接 | P1 | 用户明确点击后把当前查询作为文本交给 AI；不在 Search 中执行 AI 规划 | D12-010 |
| SR-036 | 屏幕文字提取 | P2/C | 用户主动触发无障碍会话，只读当前窗口公开可访问节点；不持续记录屏幕 | 用户新增需求 |
| SR-037 | 屏幕 OCR 与区域选择 | P2/C | MediaProjection 系统授权后本地 OCR；用户选择区域/行/词并确认后搜索 | 用户新增需求 |
| SR-038 | QR/条码扫描 | P1/C | 相机或用户选图识别；展示预览，不自动打开 URL、支付、登录或配对 | 用户新增需求 |

**Search 明确不负责：** 网页渲染、浏览器历史、媒体播放/下载、Notes/Todo/RSS 业务数据、AI 自主规划、Actions 执行、默认桌面布局。Search 只负责检索、排序、展示和把用户选中的操作交给所有者。


---

## 2. APP-02 Browser 功能台账

**定位：** 独立网页浏览器和网页处理工作区。  
**唯一所有者：** Browser。  
**首发目标：** 不依赖 Search、Media 或其他 OmniFlow APK，完成网页浏览、标签管理、历史和书签。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| BR-001 | 独立浏览器入口 | P0 | 独立 applicationId、Activity、Manifest 和数据；单独安装可启动，不依赖 Search/Core | NATIVE_BROWSER_B1、B1 |
| BR-002 | 地址栏与网页搜索 | P0 | 输入 URL 或关键词；HTTPS/HTTP 地址规范化；浏览器自己的默认搜索引擎设置，不依赖 Search 安装 | NATIVE_BROWSER_B1 |
| BR-003 | 页面导航 | P0 | 前进、后退、刷新、停止、主页；导航状态与 WebView 实际状态一致 | NATIVE_BROWSER_B1、D12-019 |
| BR-004 | 多标签 | P0 | 新建、切换、关闭、恢复当前会话；标签隔离和资源释放可验证 | NATIVE_BROWSER_B1 |
| BR-005 | 浏览历史 | P0 | 本机记录 URL/标题/时间；用户可删除单条、清空和关闭历史记录 | NATIVE_BROWSER_B1 |
| BR-006 | 书签 | P0 | 新增、编辑、删除、排序、文件夹和快速打开；数据由 Browser 自己拥有 | NATIVE_BROWSER_B1、D12-020 |
| BR-007 | 阅读模式 Reader | P1 | 用户主动提取正文；限制字符数；过滤导航/脚本/表单；失败时回到原网页 | NATIVE_BROWSER_B2 |
| BR-008 | 基础广告拦截 | P1 | 离线高置信规则；仅阻断明确第三方资源；网站例外可关闭并重载 | NATIVE_BROWSER_B2 |
| BR-009 | Adblock 订阅 | P1 | HTTPS 订阅、本地 TXT 导入、手动更新、独立启停、删除确认、规则统计和大小限制 | NATIVE_BROWSER_B21 |
| BR-010 | 站点偏好 | P1 | 每个 host 独立管理净化、脚本和规则启停；限制条数并支持恢复默认 | NATIVE_BROWSER_B2/B21 |
| BR-011 | 用户脚本管理 | P1 | 新建、导入 .user.js、编辑、启停、删除、导出和最近有效版本回退；脚本默认关闭 | B08_BROWSER_USERSCRIPTS |
| BR-012 | 用户脚本安全边界 | P1 | 支持受限 @match/@exclude/@run-at；禁止任意 GM/本地文件/跨站权限；按站点隔离 | B08_BROWSER_USERSCRIPTS |
| BR-013 | 媒体发现与候选列表 | P1 | 仅收集有格式证据的 HTTP(S) 候选；域名/路径去敏；候选去重；用户选择后才交接 | MEDIA_B3_MINIMAL |
| BR-014 | Media 播放/下载交接 | P1 | 通过公开 IPC 交给 Media；不在 Browser 内嵌第二套 Media3；Media 未安装时可选第三方播放器 | Media 架构/媒体规格 |
| BR-015 | 网页保存到 Notes | P1 | 显式分享 URL、标题和可用正文；Notes 返回保存回执；未安装时可复制/系统分享 | D12-022、v0.17.1 |
| BR-016 | 网页文本/链接分享 | P1 | 使用 Android 标准 ACTION_SEND；只传用户选中的文本和公开 URL；不泄漏 Cookie/会话头 | Browser 产品流程 |
| BR-017 | 手势操作 | P1 | 四向手势、触发区域和距离可配置；不得抢占输入框、滚动内容和系统边缘手势 | D12-016、D12-017 |
| BR-018 | 页面权限和隐私 | P0 | 摄像头、麦克风、定位等按站点/本次请求授权；用户可撤销；下载和外部跳转有明确提示 | NATIVE_BROWSER_B1/B2 |
| BR-019 | 下载行为 | P0 | 普通文件下载有进度、失败和目标位置反馈；媒体资源下载转 Media，不创建双重下载引擎 | Browser/Media 交接 |
| BR-020 | 崩溃恢复和资源释放 | P1 | 进程重建、标签恢复、WebView 销毁、订阅更新和脚本重载不泄漏 Activity/Context | NATIVE_BROWSER_B1/B2 |
| BR-021 | 浏览器设置 | P0 | 首页、默认搜索引擎、主题、下载位置、隐私和站点设置持久化于 Browser 自己的存储 | v0.17.1、Browser specs |

**Browser 不负责：** 媒体后台播放/下载服务、Notes 正文/摘录权威数据、RSS 订阅阅读状态、Search 的系统应用索引。Browser 地址栏可有自己的搜索引擎配置，但不共享 Search 的运行时设置仓库。

---

## 3. APP-03 Media 功能台账

**定位：** 独立播放器、后台媒体会话、下载管理器和媒体库。  
**唯一所有者：** Media。  
**首发目标：** Media 未安装 Browser 时仍能通过 URL、文件或系统分享入口播放/管理媒体。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| MD-001 | 独立播放器入口 | P0 | 独立 APK；支持从 URL、文件 URI、Browser/Search 交接进入；不要求 Browser 常驻 | OMNIFLOW_MEDIA_DELIVERY_SPEC |
| MD-002 | 常见媒体格式播放 | P0 | MP4/WebM、MP3/M4A/AAC/OGG/WAV 和受支持 HLS/DASH；不支持格式明确提示 | MEDIA_B3/B4 |
| MD-003 | 播放控制 | P0 | 播放/暂停、进度、拖动、前后跳转、倍速、音量/方向适配 | D12-023 |
| MD-004 | 全屏和方向 | P0 | 横屏/竖屏全屏、系统栏显示隐藏、旋转恢复；退出全屏不丢播放位置 | D12-024/025 |
| MD-005 | 播放队列/播放列表 | P1 | 添加、移除、排序、下一首/上一首、恢复队列；队列由 Media 持有 | D12-026 |
| MD-006 | 后台音频会话 | P0 | MediaSessionService 持有唯一播放会话；离开界面后音频按系统规则继续 | MEDIA_A2 |
| MD-007 | 系统媒体通知 | P0 | 通知显示标题、播放状态和系统控制；权限拒绝/系统限制状态明确 | MEDIA_A2、D12-028 |
| MD-008 | 画中画 PiP | P1 | 用户主动进入/退出；状态和播放会话一致；系统不支持时隐藏入口 | D12-028 |
| MD-009 | 临时播放缓存 | P0 | 有界 LRU 缓存；仅服务普通播放；可淘汰且不伪装成永久离线文件 | MEDIA_B4_CACHE |
| MD-010 | 持久下载任务 | P0 | 用户明确确认后创建；后台服务独立于播放器 Activity；任务重启后可恢复状态 | MEDIA_B41/B42 |
| MD-011 | 下载进度与控制 | P0 | 展示真实 bytes/percent；总量未知时不伪造百分比；暂停/继续/重试只影响下载 | MEDIA_B41 |
| MD-012 | 播放与下载状态分离 | P0 | 暂停播放不暂停下载；暂停下载不暂停播放器；退出播放器不删除下载任务 | MEDIA_B41 |
| MD-013 | 已下载媒体复用/防重复下载 | P0 | 再次打开相同资源先检查持久 DownloadIndex；完成/进行中/暂停任务不得无提示重复创建 | MEDIA_REOPEN_SAVED_CACHE_FIX |
| MD-014 | 严格离线播放 | P0 | 完成任务可在飞行模式播放；离线模式禁止 upstream 网络回退 | MEDIA_B42 |
| MD-015 | HLS/DASH 处理 | P1 | 明确主清单、媒体清单、轨道/清晰度和分片；支持范围外 DRM/直播明确提示 | OMNIFLOW_MEDIA_DELIVERY_SPEC |
| MD-016 | 安全请求上下文 | P0 | 只传必要 Origin/受限 Referer/UA；禁止任意 Cookie、Authorization 和跨域 Header 透传 | MEDIA_B42、IPC |
| MD-017 | 存储容量与低空间保护 | P0 | 可配置用户下载预算；硬余量阈值触发安全暂停；不自动删除用户保存数据 | MEDIA_B42 |
| MD-018 | 断点续传与故障恢复 | P1 | 网络断开、403、URL 过期、进程杀死、OS 前台服务限制分开显示；保留有效部分数据 | MEDIA_B42 |
| MD-019 | 媒体库 | P1 | 列表、来源、文件状态、播放/删除/整理；缓存和持久下载分开管理 | D12-027 |
| MD-020 | 第三方播放器回退 | P0 | Media 无法处理时允许用户选择系统/第三方处理程序；不静默改目标 | 用户明确要求、架构规范 |
| MD-021 | 下载通知与任务列表 | P0 | 通知和下载页来自同一状态模型；不泄露完整签名 URL、Token 或隐私文件名 | MEDIA_B41 |

**Media 不负责：** WebView 媒体嗅探、网页标签、Search 路由、Notes 文件保存。Browser 可以发现资源，但播放/下载、缓存、通知和后台生命周期只能由 Media 拥有。

---

## 4. APP-04 Notes 功能台账

**定位：** Markdown 笔记、文章收藏、摘录和个人内容库。  
**唯一所有者：** Notes。  
**首发目标：** 从全新数据空间开始，完成创建、编辑、检索、文件读写和备份恢复；不迁移旧 Room/SQLite 记录。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| NT-001 | 新建 Markdown 笔记 | P0 | 新 ID、新文件和版本证据；保存回读一致；不先写旧 Room | F0/F1、v0.17.1 |
| NT-002 | 编辑器 | P0 | Markdown 编辑、预览、标题/正文编辑；保存失败保留草稿 | v0.17.1 |
| NT-003 | 笔记列表与详情 | P0 | 列表分页、详情、最近修改、空状态和错误状态；不加载不必要的全文 | D12-044/045 |
| NT-004 | 文件夹/分类 | P1 | 新建、重命名、排序和归档；分类元数据由 Notes 管理 | v0.17.1 |
| NT-005 | 标签 | P0 | 添加、移除、筛选、标签检索；重命名时不丢失关联 | D12-044/045 |
| NT-006 | 收藏/置顶/归档 | P0 | 状态操作可恢复；归档不等于删除；列表过滤准确 | v0.17.1 |
| NT-007 | 软删除/回收站 | P1 | 用户确认后进入可恢复删除状态；彻底删除范围和副本处理明确 | 新 Notes 规划 |
| NT-008 | 全文搜索 | P0 | 搜索标题、正文、标签；索引可重建；索引失败不伪造无结果 | F0/F1、D12-044 |
| NT-009 | 中文/拼音检索 | P1 | CJK 分词、拼音全拼/首字母和片段定位；明确旧系统能力差异 | R3、内容库契约 |
| NT-010 | 网页/链接保存 | P1 | 从 Browser/分享入口接收 URL、标题和用户确认的正文；保留来源 URL 与抓取状态 | D12-043 |
| NT-011 | RSS 文章保存 | P1 | 从 RSS 接收文章标题、来源、摘要/正文状态；不把 link-only 误标全文 | D12-041/043 |
| NT-012 | 摘录与原文锚点 | P1 | 保存选区、quote、前后文和源 revision/hash；原文变化后提示无法定位或需复核 | S02、excerpt_anchor |
| NT-013 | 内容关系/反向引用 | P2 | 文章、摘录、笔记和 AI 产物可建立关系；关系断开和源删除状态可见 | S02、v0.17.1 |
| NT-014 | SAF 工作区授权 | P0 | 用户选择 Documents/OmniFlow 或其他目录；授权撤销/只读/不可用有明确恢复流程 | F0/F1、S00 |
| NT-015 | 外部编辑冲突保护 | P0 | 外部文件变更可检测；无可靠 CAS 时不静默覆盖；保留冲突副本和恢复入口 | S00、Batch B |
| NT-016 | 备份与恢复 | P0 | 只备份新版已创建数据；ZIP/JSON/Markdown 结构可验证；恢复到空工作区可回读 | D12-046、S00/S03 |
| NT-017 | 导入/导出 | P1 | 用户主动选择 Markdown/TXT/ZIP；校验路径、大小、格式和重复 ID；不自动导入旧库 | v0.17.1 |
| NT-018 | Search 查询 Provider | P1 | 只读暴露用户授权的标题/摘要/更新时间；撤权后 Search 不可继续查询 | Search IPC |
| NT-019 | AI 上下文与产物 | P1 | 用户选择笔记/摘录并预览外发范围；AI 产物经用户确认后另存 Notes | B07_TRACEABLE_CONTENT |
| NT-020 | 数据冲突、版本和孤儿文件 | P1 | 有可操作的冲突恢复、孤儿文件检查和非破坏性历史归档；不以清理为默认 | S00/S09 |

**Notes 边界：** Notes 拥有笔记/文章/摘录/内容库。Browser 拥有浏览历史和书签；RSS 拥有订阅和阅读状态；Search 只持有结果投影，不复制 Notes 全文索引或正文。



---

## 5. APP-05 Todo 功能台账

**定位：** 独立任务管理、计划和提醒应用。  
**唯一所有者：** Todo。  
**首发目标：** 不依赖 AI、Home 或 Search，完成任务创建、管理、重复规则、提醒和恢复。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| TD-001 | 任务 CRUD | P0 | 创建、查看、编辑、完成、恢复、删除；操作有持久回执 | Todo 既有实现、v0.17.1 |
| TD-002 | 多清单 | P0 | 创建、重命名、排序、归档清单；任务可在清单间移动 | v0.17.1 |
| TD-003 | 子任务 | P0 | 父子关系、完成状态、层级和删除规则明确；不产生孤儿任务 | v0.17.1 |
| TD-004 | 优先级和标签 | P0 | 任务可配置优先级、标签和筛选；默认排序稳定 | v0.17.1 |
| TD-005 | 无日期任务 | P0 | 未设置截止日期的任务可单独查看，不自动赋予虚假日期 | v0.17.1 |
| TD-006 | 到期日期/时间 | P0 | 日期、时间、本地时区和夏令时变化处理一致；不把日期任务误当精确提醒 | Todo 规格 |
| TD-007 | 重复规则 | P0 | 每日/每周/每月/自定义重复；跳过、完成和重新安排语义明确 | v0.17.1 |
| TD-008 | 提醒调度 | P0 | AlarmManager/系统通知按权限和系统限制调度；重启/时区变化后重建 | Todo 规格 |
| TD-009 | 提醒操作 | P0 | 通知打开准确任务；完成/稍后提醒/关闭行为明确且幂等 | Todo 规格 |
| TD-010 | 任务搜索 | P0 | 按标题、标签、清单、状态检索；分页和排序准确 | Todo 既有搜索端口 |
| TD-011 | 任务筛选/视图 | P1 | 今天、逾期、未来、无日期、已完成、清单和优先级视图 | v0.17.1 |
| TD-012 | JSON 导入/导出 | P1 | 版本化、校验 ID/重复/字段；导入前预览；不导入旧版业务库 | Todo ZIP/开放数据 |
| TD-013 | ICS 日历交换 | P1 | 受限 ICS 导入/导出；重复规则、时区、提醒的损失表清晰展示 | S04 Todo/Calendar |
| TD-014 | 重启/崩溃恢复 | P0 | 持久任务和通知回执可核对；UNKNOWN_RESULT 不自动重复创建任务 | Todo 规格 |
| TD-015 | Search 查询 Provider | P1 | 授权后只读返回 taskId/title/status/dueAt 等最小字段；Search 不持有 Todo 数据 | Search IPC |
| TD-016 | Home 只读摘要 | P1 | 提供今日/逾期/待办计数等有限投影；不把 Home 快照作为任务权威 | Home IPC |
| TD-017 | Actions 创建任务 | P1 | Actions 在用户审阅批准后调用 Todo 创建任务；Todo 自己校验和回执 | Actions IPC |

---

## 6. APP-06 RSS 功能台账

**定位：** 订阅阅读器、信息源管理和信息卡片应用。  
**唯一所有者：** RSS。  
**首发目标：** 独立管理订阅、刷新、阅读状态和文章打开；不依赖 Home 或 Browser 才能读取订阅列表。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| RS-001 | RSS/Atom 订阅 CRUD | P0 | 添加、编辑、删除、启停；只接受明确支持的订阅 URL 和安全网络策略 | INFO_CARDS_MVP、D12-040 |
| RS-002 | Feed 文件夹 | P0 | 创建、重命名、移动、排序和删除文件夹；删除文件夹不误删订阅 | D12-040 |
| RS-003 | 订阅解析 | P0 | RSS 2.0、Atom 1.0 和明确支持的 RSS 1.0；畸形 XML/DTD/ENTITY 拒绝 | INFO_CARDS_MVP |
| RS-004 | 手动刷新 | P0 | 单源刷新和全部刷新；展示请求状态、最近成功时间和错误 | RSS specs |
| RS-005 | 缓存与失败保留 | P0 | 刷新失败保留最近成功快照并标记 stale；不得把旧数据伪装成实时 | INFO_CARDS_MVP |
| RS-006 | 已读/未读 | P0 | 单篇标记、点击标记、未读过滤；阅读状态持久化且与订阅源隔离 | D12-040 |
| RS-007 | 批量已读 | P1 | 对当前筛选集合批量标记；操作范围预览、撤销/二次确认策略明确 | D12-040 |
| RS-008 | 关键词搜索/过滤 | P0 | 标题、来源和用户允许的摘要字段搜索；过滤不误改阅读状态 | D12-040 |
| RS-009 | OPML 导入/导出 | P1 | 支持嵌套文件夹、重复订阅检测、数量/大小限制；导入前预览 | D12-042 |
| RS-010 | 文章详情 | P0 | 标题、来源、时间、摘要和原文链接；缺失字段明确显示 | D12-041 |
| RS-011 | Browser 打开文章 | P1 | 用户点击后交给 Browser；Browser 未安装时系统浏览器处理 | RSS/Browser IPC |
| RS-012 | Reader 阅读模式 | P1 | 可调用 Browser Reader 或系统网页处理程序；RSS 不复制浏览器渲染引擎 | D12-041 |
| RS-013 | 保存文章到 Notes | P1 | 用户确认后传标题、链接、摘要/正文状态和来源；Notes 回执决定是否显示已保存 | D12-041/043 |
| RS-014 | 信息源与卡片分离 | P1 | 一个数据源可提供多个指标/卡片；一个源只请求一次并共享安全快照 | INFO_SOURCES_CODEX_DESIGN、D12-030/031 |
| RS-015 | 通用 HTTPS JSON 数据源 | P1 | 受限 GET、响应大小/超时/重定向/主机安全校验；不执行脚本 | INFO_SOURCES_CODEX_DESIGN |
| RS-016 | 字段映射与数据转换 | P1 | JSON 字段路径、类型校验、单位换算和缺失字段测试；不支持任意 JS | D12-034 |
| RS-017 | 信息卡片模板 | P1 | 数值、进度、文本、列表、组合指标；数据缺失时显示状态而非虚构值 | D12-035 |
| RS-018 | 手动信息卡 | P1 | 用户手工录入数值、总量、单位和文字；完全离线可用 | INFO_CARDS_MVP |
| RS-019 | 刷新策略 | P1 | 手动、打开页面时刷新和用户明确启用的周期刷新；默认不常驻轮询 | D12-037 |
| RS-020 | 信息卡片管理 | P1 | 预览、编辑、排序、删除、禁用；删除后异步结果不得重新显示旧卡 | D12-038 |
| RS-021 | Home 信息投影 | P1 | 提供只读摘要和快照时间；Home 不直接访问 RSS 私有数据库 | Home IPC |
| RS-022 | Codex/服务额度卡 | R | 只有官方允许的授权和额度读取 API 得到验证后才实现；否则仅手动值/官方页面入口 | INFO_SOURCES_CODEX_DESIGN |

---

## 7. APP-07 AI 功能台账

**定位：** 多模型 API 对话、用户选定上下文处理和可追溯生成工作区。  
**唯一所有者：** AI。  
**首发目标：** 不依赖 Search、Notes 或 Actions，完成真实 API 配置、聊天、历史和密钥安全管理。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| AI-001 | Provider 配置 | P0 | 配置服务商、HTTPS Base URL、模型和兼容协议；不同 origin 的凭据隔离 | B07_AI_CHAT_MVP |
| AI-002 | API Key 安全存储 | P0 | Android Keystore 支持的安全存储；不写普通偏好、日志或导出文件 | B07_AI_CHAT_MVP |
| AI-003 | 模型参数 | P0 | temperature、max tokens、超时等参数有范围校验；设置变更可追溯 | B07_AI_CHAT_MVP |
| AI-004 | 真实连接测试 | P0 | 发送真实最小请求并明确可能产生费用；不以 Mock 成功代替 | B07_AI_CHAT_MVP |
| AI-005 | 流式聊天 | P0 | SSE/流式增量解析、停止生成、连接错误、协议错误和部分文本保留 | B07_AI_CHAT_MVP |
| AI-006 | 多会话与历史 | P0 | 新建、切换、删除、重命名和历史恢复；写入串行化和损坏保护 | B07_AI_CHAT_MVP |
| AI-007 | 手动重试/中断恢复 | P0 | 失败不自动无限重试；重启后 running 转 interrupted；避免重复用户消息 | B07_AI_CHAT_MVP |
| AI-008 | 用户选择上下文 | P1 | 仅读取用户明确选择的 Notes/RSS/Browser 内容；显示来源和选取范围 | B07_TRACEABLE_CONTENT |
| AI-009 | 外发预览 | P1 | 发送前显示实际将发送的完整文本、Provider origin、模型和数据范围；用户确认 | B07_TRACEABLE_CONTENT |
| AI-010 | 摘要/翻译/整理 | P1 | 模板、语言和上下文范围可配置；超出预算不静默截断 | v0.17.1、B07 |
| AI-011 | 可追溯处理记录 | P1 | 保存输入来源、hash/revision、模型、模板、时间和结果状态；不保存凭据 | B07_TRACEABLE_CONTENT |
| AI-012 | 生成结果保存 Notes | P1 | 用户确认后通过 Notes 公开写入/预填入口保存；回执丢失时使用原幂等键恢复 | B07_TRACEABLE_CONTENT |
| AI-013 | Actions 草稿交接 | P1 | AI 只能建议动作草稿和参数；交给 Actions 审阅，AI 不直接执行系统动作 | B07/B09 |
| AI-014 | 上下文删除/隐私清理 | P1 | 删除对话、追溯快照和缓存有明确范围；备份排除策略一致 | B07_TRACEABLE_CONTENT |
| AI-015 | ChatGPT/Codex 登录与额度 | R | 不将内部 Cookie、非公开 backend API 或抓取会话令牌作为正式产品能力 | INFO_SOURCES_CODEX_DESIGN |


---

## 8. APP-08 Home 功能台账

**定位：** 可选 Android 桌面、应用入口和只读信息 Widgets。  
**唯一所有者：** Home。  
**首发目标：** 不要求用户设置为默认桌面；用户主动授予 HOME 角色后才接管桌面。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| HM-001 | 独立 Launcher | P0 | 独立 APK；系统 HOME 角色由用户主动选择；不替换 Search 的应用启动入口 | HOME_H0 |
| HM-002 | 多桌面页 | P0 | 1–5 页、翻页、空页规则和页面状态持久化 | D12-058/059、BATCH04_HOME |
| HM-003 | 网格与布局 | P0 | 3–6 列、图标排序、跨页移动、布局预览和保存回读 | D12-062 |
| HM-004 | 应用抽屉 | P0 | 当前用户可见应用枚举、搜索/筛选和启动；权限范围遵循 Android | HOME_H0 |
| HM-005 | 固定应用入口 | P0 | 添加、移除、移动、文件夹/常用区；目标包卸载时清理失效引用 | D12-061 |
| HM-006 | 桌面快捷方式 | P1/C | 只展示系统允许访问或用户合法固定的 App Shortcuts；资格不足时降级 | HOME_H0 |
| HM-007 | 手势导航 | P1 | 上滑搜索/打开抽屉、左右翻页等；手势区域可配置且不抢占 Widget 控件 | D12-058/059 |
| HM-008 | 第三方 Widgets | P1/C | AppWidgetHost 绑定、配置、更新、移除和 ID 回收；系统授权真实回执 | D12-063、BATCH04_HOME |
| HM-009 | 信息卡片/摘要 Widgets | P1 | 展示 RSS/Todo/Notes 的只读投影和更新时间；来源 App 未安装时不显示假数据 | D12-060 |
| HM-010 | 时钟和桌面组件 | P1 | 时钟显示/隐藏、尺寸/布局配置；系统时间和时区变化正确 | D12-062 |
| HM-011 | 主题和视觉 | P0 | 浅色/自动/深色、壁纸对比、图标与触控尺寸；不共享其他 App 的运行时偏好库 | D12-065/070 |
| HM-012 | 锁屏隐私 | P1 | 锁屏/敏感内容隐藏；不在锁屏展示笔记正文、联系人信息或任务敏感详情 | Home 规格 |
| HM-013 | 桌面备份/恢复 | P1 | 备份 Home 自己的布局和引用；恢复时重新校验 App、Widget 和权限状态 | Home/存储规格 |

---

## 9. APP-09 Actions 功能台账

**定位：** 独立的动作草稿、权限审阅和受控执行中心。  
**唯一所有者：** Actions。  
**首发目标：** 即使 AI 未安装，用户也能创建、审阅和执行允许的动作。

| ID | 功能 | 优先级 | 需求与验收要点 | 旧需求来源 |
|---|---|---:|---|---|
| AC-001 | 动作目录 | P0 | 展示受支持动作类型、能力说明、权限要求和不可用原因 | B09_CONTEXT_ACTIONS_R1 |
| AC-002 | 动作草稿 CRUD | P0 | 用户可创建、编辑、复制、保存和删除草稿；草稿不等于已执行 | B09 |
| AC-003 | 参数表单 | P0 | 按动作 schema 校验字段、长度、目标和必填项；拒绝任意 package/component | B09 |
| AC-004 | 目标能力发现 | P0 | 查询系统实际可处理的目标；用户选择目标 App；执行前重新验证 | B09 |
| AC-005 | 执行预览 | P0 | 展示动作、目标、参数、影响和权限；预览与最终执行绑定同一版本 | B09 |
| AC-006 | 人工批准 | P0 | 用户明确确认后产生一次性 approval；草稿变化使旧批准失效 | B09 |
| AC-007 | 白名单执行器 | P0 | 只执行明确注册的动作类型；不支持任意 Shell、任意 Intent URI 或代码执行 | B09 |
| AC-008 | 幂等执行 | P0 | requestId/idempotencyKey 持久化；未知回执不得自动重放 | B09 |
| AC-009 | 执行记录 | P0 | 记录 actionId、状态、目标、时间和回执；避免保存不必要的敏感上下文 | B09 |
| AC-010 | 失败与恢复 | P0 | 区分失败、取消、目标打开、待用户完成和已确认完成；不把“已打开”伪报“已保存” | B09 |
| AC-011 | 撤销/补偿 | P1 | 仅对动作本身支持的可逆操作提供撤销；不可逆动作明确标记不可撤销 | B09 |
| AC-012 | 不依赖 AI | P0 | 手动创建和执行动作不需要 AI APK；AI 仅是可选草稿提供者 | 用户明确要求 |
| AC-013 | 跨 App 动作适配 | P1 | 通过 Todo/Notes/Media 等公开接口执行受控动作；目标 App 自己校验权限并返回结果 | B09、IPC |

---

## 10. 跨 App 协作功能台账

跨 App 协作不是共享业务实现。发起方只传递最小请求，接收方始终拥有业务数据、权限检查和执行结果。每项接口需要独立版本号、错误码和兼容测试。

| ID | 发起 App | 提供 App | 协作能力 | 优先级 | 验收要求 |
|---|---|---|---|---:|---|
| XP-001 | Search | Browser | 打开用户选中的网页 URL | P1 | Browser 未安装时系统浏览器接管；URL 经校验 |
| XP-002 | Search | Notes | 搜索笔记、打开笔记、新建预填笔记 | P1 | Notes 自己检索和写入；Search 不复制正文/索引 |
| XP-003 | Search | Todo | 搜索任务并打开任务详情 | P1 | 只返回用户允许的最小字段；Todo 缺失时来源 unavailable |
| XP-004 | Search | RSS | 搜索订阅/文章并打开文章 | P1 | RSS 持有阅读状态；Search 不写入 RSS 数据 |
| XP-005 | Search | AI | 将用户当前查询交给 AI 页面 | P1 | 用户明确点击；不自动发送网络请求 |
| XP-006 | Search/Browser | Media | 把用户选定的媒体 URI 交给 Media 播放/下载 | P1 | Media 独立会话和下载；无 Media 时用户选择第三方播放器 |
| XP-007 | Browser | Notes | 保存网页、链接或用户确认的 Reader 正文 | P1 | Notes 回传稳定 noteId 和保存回执；不把 link-only 伪装全文 |
| XP-008 | RSS | Browser | 打开订阅文章原文或 Reader 页面 | P1 | Browser 未安装时系统浏览器处理 |
| XP-009 | RSS | Notes | 保存文章链接、摘要和来源 | P1 | 用户确认；保留 RSS 来源信息和正文覆盖状态 |
| XP-010 | AI | Notes | 读取用户明确选定的笔记/摘录上下文 | P1 | Notes 单独授权；只传本次选择范围 |
| XP-011 | AI | Notes | 将 AI 生成摘要/翻译另存为新笔记 | P1 | 用户确认；幂等回执；来源和模型处理记录可追溯 |
| XP-012 | AI | Actions | 提交动作草稿供审阅 | P1 | AI 不调用执行器；Actions 独立预览和批准 |
| XP-013 | Actions | Todo | 经用户批准创建/修改任务 | P1 | Todo 再次验证参数、权限和幂等键 |
| XP-014 | Actions | Notes | 经用户批准创建笔记或追加内容 | P1 | Notes 负责最终写入和文件冲突处理 |
| XP-015 | Home | RSS/Todo/Notes | 读取信息卡、任务计数和笔记摘要投影 | P1 | 只读最小数据；Home 不持有业务副本 |
| XP-016 | Home | 系统 Launcher API | 获取可见应用、快捷方式和 Widget 状态 | P0/C | 遵守 Android 当前用户、系统资格和权限 |
| XP-017 | 任意 App | 任意 App | 版本协商、签名校验、权限拒绝、超时和错误回执 | P0 | 未安装/不兼容/拒绝/超时分别表达；调用方不得崩溃 |
| XP-018 | 任意 App | 任意 App | URI grant 与大内容传输 | P0 | 不传私有绝对路径；临时授权可撤销；MIME 和大小受限 |
| XP-019 | 任意 App | 任意 App | 写操作幂等和 UNKNOWN_RESULT 恢复 | P0 | 回执未知先查询原 requestId，不自动重复执行 |
| XP-020 | 任意 App | 任意 App | 可选能力降级 | P0 | 缺少协作 App 不影响发起 App 的独立核心功能 |

### 10.1 首批接口候选

| Contract ID | 提供方 | 方式建议 | 最小能力 |
|---|---|---|---|
| search-to-browser.open.v1 | Browser | 显式 ACTION_VIEW/Intent | 打开校验后的 URL |
| notes.search.v1 | Notes | 受保护 ContentProvider.query | noteId/title/snippet/updatedAt/type |
| notes.open.v1 | Notes | 显式 Intent | 打开 noteId |
| notes.create.v1 | Notes | 显式 Intent | 打开预填笔记界面，由用户保存 |
| tasks.search.v1 | Todo | 受保护 ContentProvider.query | taskId/title/status/dueAt |
| feeds.search.v1 | RSS | 受保护 ContentProvider.query | feedItemId/title/snippet/updatedAt |
| feeds.open.v1 | RSS | 显式 Intent | 打开订阅文章 |
| media.play.v1 | Media | 显式 Intent/受保护服务 | 播放用户选定 URI |
| media.download.v1 | Media | 显式 Intent/受保护服务 | 创建用户确认的下载任务 |
| ai.open.v1 | AI | 显式 Intent | 打开 AI 并预填文本/上下文引用 |
| actions.draft.v1 | Actions | 显式 Intent/受保护 Provider | 创建待审阅草稿，不直接执行 |

以上为规划合同名称，不代表当前 main 已实现这些 IPC。实际 authority、权限名、DTO 和错误码应在架构规范中冻结后再编码。


---

## 11. 全局工程与质量要求

| ID | 约束 | 适用范围 | 优先级 | 验收要求 |
|---|---|---|---:|---|
| QL-001 | 独立安装身份 | 九 App | P0 | 每个 APK 唯一 applicationId、Manifest、启动入口、签名和版本 |
| QL-002 | 独立生命周期 | 九 App | P0 | 任意 App 安装/卸载/崩溃不导致其他 App 无法启动 |
| QL-003 | 依赖闭包 | 九 App | P0 | App 只能依赖自身业务和无状态 Shared；不得编译依赖其他 App 的业务实现 |
| QL-004 | Shared 限定 | Shared libraries | P0 | 只包含 DTO、协议、无状态工具和设计 tokens；不包含数据库、账户、Service 或业务仓库 |
| QL-005 | 独立数据所有权 | 九 App | P0 | 每类业务数据唯一写入者；跨 App 只读投影/显式命令 |
| QL-006 | 新数据起点 | 九 App | P0 | 不迁移旧业务记录；不自动删除旧文件；新数据能正常创建和恢复 |
| QL-007 | 存储与备份 | 各数据所有者 | P0 | 原子写入、读回校验、冲突保全、损坏恢复和用户可控备份 |
| QL-008 | 权限最小化 | 九 App | P0 | 首次使用时按功能解释并申请；拒绝权限不影响无关功能 |
| QL-009 | 签名与 IPC | 九 App | P0 | 官方 APK 使用受控一致签名身份；接收方校验调用者、权限、版本和参数 |
| QL-010 | 主题/设计 tokens | 九 App | P1 | 可共享编译期颜色、尺寸、排版 tokens；各 App 自己保存偏好 |
| QL-011 | 无障碍和可访问性 | 九 App | P1 | TalkBack、触控目标、大字体、对比度、键盘操作和焦点顺序可用 |
| QL-012 | 诊断和日志 | 九 App | P0 | 日志去敏；不记录 API Key、Cookie、Authorization、完整签名 URL 和个人正文 |
| QL-013 | 国际化/时间 | 九 App | P1 | 日期、时区、数字、语言和排序使用明确 Locale/ZoneId 策略 |
| QL-014 | 性能预算 | 九 App | P0 | 冷启动、首帧、输入延迟、后台任务和内存有可测量指标；不初始化未使用模块 |
| QL-015 | 设备兼容 | 九 App | P0 | API 24–36 分层测试；系统 API/厂商限制有真实降级 |
| QL-016 | 更新与恢复 | 九 App | P0 | 覆盖升级、签名不匹配、降级、卸载和权限撤销有明确结果 |
| QL-017 | 自动化/设备验收 | 九 App | P0 | 单测、集成测试、APK 身份/签名、真机测试分开记录 |
| QL-018 | Actions 授权 | 仓库工程 | P0 | GitHub Actions 每次由用户对具体 workflow/commit 明确批准；不得由 push/PR 隐式触发 |
| QL-019 | 无隐藏运行宿主 | 九 App | P0 | 不建立必装 Core、Search daemon、万能模块注册中心或共享后台服务 |
| QL-020 | 系统安装卸载 | 九 App | P0 | APK 安装、升级、卸载由 Android PackageInstaller/系统设置处理；不做静默安装 |

---

## 12. 旧版 D12-001～D12-071 功能对照归口

本表确保旧 v0.12 功能对照中的用户需求没有因架构改为九 APK 而被遗漏。旧表状态（候选已写/部分/待实现/外部前置/既有保留）只是当时的记录，不代表当前独立 APK 完成状态。

| 旧 ID 范围 | 新归属 | 处理 |
|---|---|---|
| D12-001～007 | Search | 搜索主页、来源栏、规则、应用/快捷入口映射 SR-001～SR-016 |
| D12-008～009 | Search + Notes/Todo/RSS | Search 负责查询入口和结果聚合（SR-030～SR-032）；Notes/Todo/RSS 分别拥有各自索引和内容 |
| D12-010 | Search + AI + Actions | Search 只提供 AI 入口（SR-035）；指令理解归 AI，动作审阅/执行归 Actions |
| D12-011 | Todo + Actions + Android 系统 | 闹钟/日程归 Todo 或系统 Intent；动作记录、批准和撤销归 Actions |
| D12-012 | Search | 输入法联动、首帧隔离映射 SR-003 |
| D12-013～022 | Browser + Notes + AI + Media | 浏览器 UI/导航/手势归 Browser；网页保存归 Notes；AI 处理归 AI；媒体交接归 Media |
| D12-023～029 | Media | 映射 MD-001～MD-021；播放器/下载状态统一归 Media |
| D12-030～039 | RSS | 映射 RS-014～RS-022；数据源、卡片、缓存和刷新由 RSS 管理 |
| D12-040～042 | RSS | 映射 RS-001～RS-013；订阅、阅读状态和 OPML 由 RSS 所有 |
| D12-043～046 | Notes | 映射 NT-001～NT-020；内容库/文章/摘录并入 Notes，不另设第十个 APK |
| D12-047～052 | AI + Notes + Actions | 对话/模型/上下文归 AI；产物保存归 Notes；动作执行归 Actions |
| D12-053～054 | 各任务所有者 | 下载状态归 Media、刷新归 RSS、AI 运行归 AI；后续如需聚合只读投影，不再造中心任务数据库 |
| D12-055～057 | 各 APK/Android 系统 | 旧 Core 插件/模块中心取消；阅读翻译归 Browser/AI，OCR 归 Search，APK 安装由 Android 系统负责 |
| D12-058～064 | Home | 映射 HM-001～HM-013 |
| D12-065～068 | 各 App 自己的设置 | 主题 tokens 可共享，运行时偏好不共享；权限设置由每个 App 自己管理 |
| D12-069 | 已取消邮箱 | RETIRED；不纳入九 APK，不保留 OAuth/收件/发送入口 |
| D12-070～071 | 全局质量 | 映射 QL-010/011/014/017 等；视觉/空态/加载态需九 App 分别验收 |

### 12.1 v0.17.1 产品原型补充归口

| 原型功能 | 唯一归属 | 说明 |
|---|---|---|
| 快速搜索 Router | Search | 搜索/路由，不是全局宿主 |
| 内置浏览器、Reader、用户脚本 | Browser | 页面和站点状态由 Browser 持有 |
| 媒体中心 | Media | 播放、下载、缓存和后台会话 |
| 信息中心、RSS、数据卡片 | RSS | 信息源和卡片配置归 RSS |
| 内容库、文章、摘录 | Notes | 不另设 Content Library APK |
| Markdown 备忘录 | Notes | 新数据文件优先 |
| 待办与提醒 | Todo | 提醒唯一调度者 |
| AI 助手 | AI | 不直接执行系统动作 |
| 动作中心 | Actions | 可不安装 AI 独立使用 |
| 桌面和 Widgets | Home | 只读投影来自数据所有者 |
| 用户文件/Storage Manager | 各数据所有者，Notes 优先承担通用工作区 UI | 不建立第十个 Storage APK；共享层只放无状态工具 |
| 任务/模块管理 | 各 App 自己管理任务；Android 系统管理 APK 安装 | 旧 Core 模块中心/ZIP 插件管理取消 |

---

## 13. 取消项与明确不做的事项

| 项目 | 决策 | 说明 |
|---|---|---|
| 必装 Core APK | RETIRED | 九个 APK 各自独立，不设全局运行宿主 |
| Core + ZIP 业务模块 | RETIRED | 不再扩展 ZIP 宿主、模块 ABI 或 ZIP 安装器 |
| Core + Dynamic Feature/Split APK | RETIRED | 不作为新架构交付方式；历史代码仅用于追溯 |
| 邮箱 APK/邮箱客户端 | RETIRED | Gmail/Outlook OAuth、收件、发送和未读卡不纳入新产品 |
| 旧 Room/SQLite 业务数据迁移 | RETIRED | 从新数据空间开始；旧数据不自动读取或清理 |
| 第十个 Storage Manager APK | RETIRED | 存储 UI/文件能力由各业务所有者承担 |
| Search 充当其他 App 后台服务 | RETIRED | Search 只做检索、展示和用户选择后的交接 |
| Browser 作为 Media 后台代理 | RETIRED | Media 自己持有播放/下载服务；不依赖 Browser 常驻 |
| 任意无障碍自动化/模拟点击 | RETIRED | 不用于绕过目标 App 的公开接口和系统权限 |
| 非公开 Codex/ChatGPT 内部额度接口 | RETIRED/RESEARCH | 不抓 Cookie、不依赖非公开 backend API；只保留官方能力研究 |
| 任意插件/脚本执行宿主 | OUT OF SCOPE | Browser 仅支持受限、用户管理的站点脚本；Actions 只执行白名单动作 |

---

## 14. 实施顺序建议

| 阶段 | 目标 | 交付物 | 退出条件 |
|---|---|---|---|
| G0 | 冻结产品总纲和九 APK 功能台账 | 产品边界、功能 ID、归属、优先级、需求来源 | 用户确认本台账；争议项明确标记 REVIEW/RESEARCH |
| G1 | 冻结独立 APK 架构和公共 IPC | 包名、Gradle 构建边界、签名、权限、首批 IPC | 九个空壳 APK 可独立构建/安装；不互相依赖 |
| G2 | Search 独立 APK P0 | 搜索主页、应用/快捷入口、联系人日程、引擎、中文解析、结果排序 | 不安装其他 OmniFlow APK，Search P0 真机闭环通过 |
| G3 | 其他原生 APK 独立化 | Browser、Media、Home | 独立构建、独立运行、无其他 App 业务依赖 |
| G4 | Flutter APK 独立化 | Notes、Todo、RSS、AI、Actions | 各自 Flutter Host、数据和生命周期独立 |
| G5 | 首批跨 App IPC | Search↔Browser/Notes/Todo/RSS；Browser↔Media/Notes | 目标缺失/权限拒绝/版本不兼容/超时均有正确降级 |
| G6 | 高级功能 | OCR、扫码增强、AI 内容流程、Home 投影、Actions 扩展 | 权限、隐私、设备能力和可恢复性验收通过 |
| G7 | 发布验收 | 九 APK Release、签名、安装/升级矩阵、文档 | 同一提交 SHA 的测试、APK、签名和设备证据完整 |

**关键顺序约束：** 先证明九个独立 APK 的构建边界，再并行推进各 App 的业务功能。不要先把旧 Core 复制九份，也不要在独立骨架完成前批量搬动生产源码。

---

## 15. 需求来源索引

本台账主要归并以下文档和原型。历史文档用于追溯功能来源，不自动成为当前实现规范：

### 产品与 UI
- docs/DEMO_V012_FEATURE_PARITY.md（D12-001～D12-071，71 项对照）
- docs/product/OMNIFLOW_PRODUCT_AND_UI_DEMO_V0.17.1.md
- docs/demos/OmniFlow_UI_Demo_v0.17.1_Compact_Search_AI_Fallback.html
- docs/SEARCH_SURFACE_20261030.md
- docs/SEARCH_PRODUCT_SPEC_V1_20261030.md（Search 独立规格，分支文档）

### Browser
- docs/NATIVE_BROWSER_B1.md
- docs/NATIVE_BROWSER_B2.md
- docs/NATIVE_BROWSER_B21.md
- docs/B08_BROWSER_USERSCRIPTS_20261027.md

### Media
- docs/OMNIFLOW_MEDIA_DELIVERY_SPEC_20261022.md
- docs/MEDIA_B3_MINIMAL.md
- docs/MEDIA_B4_CACHE.md
- docs/MEDIA_B41_DOWNLOAD_CONTROLS.md
- docs/MEDIA_B42_STORAGE_HLS.md
- docs/MEDIA_A2_BACKGROUND_SESSION_20261027.md
- docs/MEDIA_REOPEN_SAVED_CACHE_FIX.md

### Notes / Todo / RSS / AI / Home / Actions
- docs/F0_F1_FRESH_PRIMARY_NOTES_20261028.md
- docs/BATCH05_CONTENT_CONTRACT_20261026.md
- docs/dev_handoffs/17_s01_markdown_catalog.md
- docs/dev_handoffs/19_s02_articles_excerpts.md
- docs/dev_handoffs/20_s04_todo_calendar.md
- docs/INFO_CARDS_MVP_20261025.md
- docs/INFO_SOURCES_CODEX_DESIGN_20261026.md
- docs/B07_AI_CHAT_MVP_20261027.md
- docs/B07_TRACEABLE_CONTENT_20261027.md
- docs/HOME_H0_20261025.md
- docs/BATCH04_HOME_20261026.md
- docs/B09_CONTEXT_ACTIONS_R1_20261027.md

### 架构/数据/治理
- docs/OMNIFLOW_INDEPENDENT_APPS_ARCHITECTURE_V1.md（分支文档）
- docs/batch_b/FRESH_DATA_DECISION_20261028.md
- docs/batch_b/STORAGE_CONTRACT.md（只继承新数据安全约束，不恢复旧数据迁移）
- AGENTS.md（GitHub Actions 逐次授权）

---

## 16. 当前完成度与后续维护规则

### 当前 main 可复用基础（不是独立 APK 验收）

| App | main 中可核对的基础 | 独立 APK 状态 |
|---|---|---|
| Search | Core 14 原生搜索页、应用/联系人/日程、搜索引擎规则、系统设置和计算基础 | 仍属于旧 Core 工程；独立 Search 尚未构建/验收 |
| Browser | 原生 WebView、导航、Reader、广告规则/订阅及用户脚本相关实现 | 尚无独立 Browser APK 验收 |
| Media | Media3 播放、嗅探候选、缓存、持久下载、后台会话和下载控制基础 | 尚无独立 Media APK 验收 |
| Notes | 新 Markdown 文件优先笔记入口/检索已有首批实现；旧内容库相关代码仍需按新边界核查 | 尚无独立 Notes APK；不得把旧 Room 数据带入新空间 |
| Todo | 任务、清单、重复规则、提醒和搜索相关实现存在 | 尚无独立 Todo APK 验收 |
| RSS | Feed Reader、阅读状态、信息源和信息卡片相关实现存在 | 尚无独立 RSS APK 验收 |
| AI | API 聊天、流式响应、历史和可追溯内容处理相关实现存在 | 尚无独立 AI APK 验收 |
| Home | 原生 Home/Launcher、布局和 Widget 相关实现存在 | 尚无独立 Home APK 验收 |
| Actions | 动作策略、审阅、白名单执行和回执相关实现存在 | 尚无独立 Actions APK 验收 |

该表只说明 main 有可复用的代码基础，不对每项功能作完整性结论。真正迁移前仍需逐项检查源文件归属、业务依赖、权限、Manifest、测试和运行时入口。

### 16.1 本版完成情况

- 九个 App 的功能归属已建立。
- Search 38 项、Browser 21 项、Media 21 项、Notes 20 项、Todo 17 项、RSS 22 项、AI 15 项、Home 13 项、Actions 13 项已登记。
- 跨 App 协作 20 项已登记。
- 全局工程/质量约束 20 项已登记。
- 旧 D12-001～071 已建立新归属映射。
- v0.17.1 原型中的内容库、Storage、任务中心和模块管理等需求已重新归口。
- 邮箱、必装 Core、ZIP 模块和旧数据迁移明确标记为取消。

**上述数字是需求条目数量，不是已实现功能数量。** 所有功能的当前源码、测试、APK 和真机状态仍需按证据等级逐项审计。

### 16.2 每条需求后续必须补充的字段

| 字段 | 说明 |
|---|---|
| requirement_id | 本文稳定 ID；不得因重排而改变 |
| owner_app | 唯一业务所有者 |
| priority | P0/P1/P2/R |
| requirement_state | IN_SCOPE/REVIEW/CONDITIONAL/RESEARCH/RETIRED |
| source_documents | 原始需求来源 |
| source_files | 当前实现源码路径 |
| test_files | 自动化测试源码 |
| implementation_sha | 功能实现所在提交 SHA |
| apk_identity | applicationId/versionCode/build variant |
| artifact_sha256 | 实际 APK SHA-256 |
| device_evidence | 设备型号、Android API、操作步骤、结果 |
| dependency_contracts | 所需跨 App IPC 合同 |
| known_gaps | 未实现、未验证和系统限制 |

### 16.3 更新规则

1. 新需求先分配稳定 ID 和唯一 owner，再进入具体 App 规格。
2. 变更归属必须记录原因，不能让两个 App 同时成为同一业务数据的 owner。
3. 取消功能标记 RETIRED，不物理删除历史记录。
4. 每次功能验收更新证据字段；不能仅修改“已完成”文字。
5. 产品规格、工程实现、测试证据分开维护。
6. 本台账 v1.0-rc1 经用户确认后才冻结为 v1.0；冻结后变更通过版本记录进行。

---

## 17. 变更记录

| 版本 | 日期 | 内容 |
|---|---|---|
| v1.0-rc1 | 2026-10-30 | 首次统一九 APK 功能归属、跨 App 协作、工程质量要求、D12 旧需求映射和取消项；待用户评审 |
