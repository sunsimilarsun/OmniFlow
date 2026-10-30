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

优先级是建议实施顺序，不表示用户已经逐项冻结。每个 App 的 P0 需要由对应详细规格进一步拆成开发批次。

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
| SR-008 | Android App Shortcuts | P1/C | 查询并启动系统允许当前宿主访问的快捷方式；无 Shortcut Host 资格时如实降级 | D12-007、Home H0 |
| SR-009 | 用户自定义快捷入口 | P0 | 用户可配置名称、别名、目标 App 和公开 Intent/Deep Link；启动目标必须合法且可验证 | NativeRouteStore、D12-007 |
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
