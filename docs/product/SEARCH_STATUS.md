# Search 功能状态与证据台账

**核查日期：2026-11-03｜源码：e8124b2abdf18abe6072d6a66773807f7c9e5b9c｜0.25.4-dev / versionCode 18**  
[总入口](README.md) · [PRD](SEARCH_PRD.md) · [验收](SEARCH_ACCEPTANCE.md)

## 1. 证据口径

SRC：本轮直接读取对应源码；DOC：当前工程说明或阶段报告记载，本轮未逐项运行；PR：合并记录中的测试/产物声明，本轮未复跑或下载验证。三种标签都不自动等于真机通过。

“已接线”表示存在链路记录；“条件接入”依赖权限/目标；“部分”仍有子项未确认；“未交付”仍在范围；“待复核”证据不足。下表是定向审查与文档整合，不是全仓逐行代码审计。

## 2. 原有 SR 编号保留

| ID | 功能 | 当前结论 | 证据/缺口 |
|---|---|---|---|
| SR-001 | 独立搜索主页/APK | 已有工程与主页记录 | SRC E01、DOC E02；运行验收单独记录 |
| SR-002 | 玻璃主页与输入 | 已接线 | DOC E02/E03；设备效果待验 |
| SR-003 | 搜索输入与键盘 | 已接线/部分 | DOC E03/E06；全部边界待验 |
| SR-004 | 来源 Dock | 已接线 | DOC E03；点击即搜，无选中态 |
| SR-005 | 应用名称/包名搜索 | 已接线 | DOC E02 |
| SR-006 | 应用别名/置顶/隐藏 | 部分/待复核 | 不由来源别名推断应用三项齐全 |
| SR-007 | 应用准确启动 | 已接线 | DOC E02；卸载/停用待设备验收 |
| SR-008 | Android App Shortcuts | 条件接入 | SRC E07；依赖实际宿主资格 |
| SR-009 | 自定义快捷入口 | 已接线/部分 | DOC E02；Activity/Deep Link及管理逐项验收 |
| SR-010 | 联系人搜索 | 条件接入 | DOC E02；中文、无号码、撤权待验 |
| SR-011 | 日程搜索 | 条件接入 | DOC E02；准确事件与撤权待验 |
| SR-012 | 搜索引擎 CRUD | 已接线 | DOC E02/E04；默认保护与写入失败待验 |
| SR-013 | URL 模板/安全编码 | 已接线 | DOC E04；危险输入回归需同版执行 |
| SR-014 | 搜索来源导入导出 | 基础接入 | DOC E02/E04；差异预览/合并未完整交付 |
| SR-015 | 快速选择搜索来源 | 已接线 | DOC E03；即时执行取代临时选中 |
| SR-016 | URL 打开 | 已接线 | DOC E02；按明确目标交接 |
| SR-017 | 应用内部搜索 | 部分/条件接入 | DOC E02；逐目标App/版本验证关键词 |
| SR-018 | 中文规范化 | 已有基础记录 | DOC E02/原规格；完整用例待复核 |
| SR-019 | 中文分词 | 部分/待复核 | 不将拼音改进写成完整分词引擎 |
| SR-020 | 拼音全拼/首字母 | 已有改进 | DOC E02；多词应用名匹配 |
| SR-021 | 多关键词/引号语法 | 部分/待复核 | 已有@来源；引号/AND等不宣称全量完成 |
| SR-022 | 统一结果模型 | 已有基础 | DOC E03/E04；完整字段与来源待复核 |
| SR-023 | 排序与去重 | 部分 | DOC E02/E03；完整权重/资料身份待复核 |
| SR-024 | 并发取消/错误隔离 | 已有机制 | DOC E03/E05；需设备竞态回归 |
| SR-025 | 系统设置搜索 | 已接线 | DOC E02；公开页面存在性待验 |
| SR-026 | 即时计算 | 已接线 | DOC E02；表达式边界待验 |
| SR-027 | 搜索历史 | 未交付 | DOC E04；原P0保留，不擅自降级 |
| SR-028 | 范围与权限管理 | 已接线/部分 | DOC E02/E04；高权限执行未齐 |
| SR-029 | PROCESS_TEXT | 已接线 | DOC E06；仅预填、不自动提交 |
| SR-030 | Notes 查询 | 未交付 | 仅接口目标；不开发对端业务 |
| SR-031 | Todo 查询 | 未交付 | 同上 |
| SR-032 | RSS 查询 | 未交付 | 同上 |
| SR-033 | Browser 网页交接 | 部分 | 系统/指定App网页路由已有；独立Browser协议待验 |
| SR-034 | Media/第三方媒体交接 | 待实现/复核 | 不由普通URL跳转推断完整媒体合同 |
| SR-035 | AI 文本交接 | 未交付 | DOC E04；不显示假可用按钮 |
| SR-036 | 屏幕节点文字提取 | 未交付完整功能 | 声明服务不等于有提取/选择引擎 |
| SR-037 | OCR/区域选择 | 未交付 | DOC E04 |
| SR-038 | QR/条码扫描 | 未交付 | DOC E04；外部相机动作不算内置扫码 |

## 3. 新增/细化需求

| ID | 功能 | 当前结论 | 下一验收条件 |
|---|---|---|---|
| SR-039 | 系统快捷方式加入清单 | 已接线 | SRC E08；保存、重启、去重、移除、失效 |
| SR-040 | 助手撤权后继续用已保存项 | 未满足 | SRC E07/E08仍强制资格；需合法生命周期与设备矩阵 |
| SR-041 | 多权限工作模式 | 部分 | 普通/助手诊断已有；Root/Shizuku执行不得冒充完成 |
| SR-042 | 发现目录类型与试运行确认 | 已有分层链路 | DOC E02/E03/E04；完整合并所有扫描器未交付 |
| SR-043 | 紧凑横线分类/左右滑动 | 已接线 | DOC E02/E03；0.25.4分类共用玻璃，设备待验 |
| SR-044 | 最近任务隐藏/重进首页 | 已接线 | DOC E06；外部回调和配置恢复不得破坏 |
| SR-045 | 启动/帧时序/包体优化 | 有实现与构建记录 | SRC E01、DOC E05、PR E10；暂无同机前后测量 |
| SR-046 | 快捷入口前台误判修正 | 源码已调整，故障待复测 | SRC E09；不凭代码修改关闭用户问题 |

## 4. 当前构建与测试证据

PR #136 已合并，头提交 `4f35a5ea4431438e71f39e129e9b7107ef4e58e4`，合并提交为本表基线。PR 正文记录：115 项 Android 单元测试、162 项 Python 检查、16 项 Android 13 Robolectric 场景；两种 APK 的 Lint 各有 38 个警告、无错误。计数按原记录分别列出，不相加为独立覆盖率。

PR 记录的 benchmark APK SHA-256：
`22c1e610044dbea812d8d360cc693ad3bdd50077533603c0ff88b0ab3c904fc1`

以上为 **PR 记载**：本轮没有取得原始日志/安装包进行独立复验，也没有复跑 Android 测试。Robolectric 不是物理设备验收。benchmark 配置为不可调试但使用本地 debug 签名，不等于生产签名 Release。不能从旧 0.25.0/0.25.2 报告的 NOT RUN 推出最新版本未构建；也不能从最新 PR 通过推出所有设备/全部功能已验收。

## 5. 仍未建立的交付证据

同一 APK 的用户设备入口复测、撤权保留使用、静态多 Intent/目标更新、输入法与局部模糊、覆盖升级保数据、同机冷启动/帧时序/内存测量、生产签名发行均未由本轮确认。性能改善百分比、统一120/144fps或确定最终包体均不得编造。

## 6. 证据索引（均固定到本次源码快照）

- E01：[Search 构建配置](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/apps/search/app/build.gradle.kts)。SRC；minSdk24、target/compile36、版本18、R8及benchmark签名。
- E02：[Search 工程说明快照](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/apps/search/README.md)。DOC。
- E03：[紧凑UI报告](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/docs/SEARCH_COMPACT_UI_20261103.md)。DOC；0.25.4差异补以E02。
- E04：[Product UI批次报告](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/docs/SEARCH_V025_PRODUCT_UI_20261103.md)。DOC；历史缺项需结合新版，不一律继承。
- E05：[性能批次报告](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/docs/SEARCH_PERFORMANCE_P1_20261103.md)。DOC。
- E06：[入口与生命周期报告](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/docs/SEARCH_V0231_ENTRY_UI_REVIEW_20261103.md)。DOC。
- E07：[系统快捷方式查询/执行](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/apps/search/app/src/main/java/dev/omniflow/omniflow/NativeShortcutSearch.kt)。SRC。
- E08：[系统快捷方式保存](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/apps/search/app/src/main/java/dev/omniflow/omniflow/NativeSystemShortcutStore.kt)。SRC。
- E09：[前台可见性策略](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/apps/search/app/src/main/java/dev/omniflow/omniflow/SearchShortcutHost.kt)。SRC。
- E10：[PR #136](https://github.com/sunsimilarsun/OmniFlow/pull/136)。PR；正文测试与产物声明，不是本轮复验。
