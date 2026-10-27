# R3 · 原生统一搜索：汉字/拼音、B05 内容、备忘录及待办依赖交接

更新：2026-10-27；维护分支 `feature/r3-local-unified-hanzi-pinyin-20261027`。
**状态：源码已提交并推送，未构建、未运行测试、未做实机验收。Draft PR 审核前不可标记完成。**

## 1. 事实基线、归属和依赖

- 核对主线：`main 3d148fadb9180a22b9fbe38c5f5661cfd6a789e9`；依赖 `integration/r2-functional-acceptance-20261027 220ce70d75e784f5b79a9e32aeacfa6168f3686c`，对应 [PR #83](https://github.com/sunsimilarsun/OmniFlow/pull/83)，仍为 Draft。R2 原生应用搜索 [PR #82](https://github.com/sunsimilarsun/OmniFlow/pull/82) 已纳入依赖树。
- 读取 `AGENTS.md`、`docs/dev_handoffs/INDEX.md`、`11_native_app_search.md` 及原生 Router、Flutter 工作区、B05 Room/FTS4 实现。没有使用历史聊天假定功能存在。
- [PR #84](https://github.com/sunsimilarsun/OmniFlow/pull/84) 是并行 Markdown 备忘录分支；本分支不覆盖其编辑器。独立 `feature/r3-v016-todos-reminders-20261027` 分支已出现 `TodoStore.kt`/`TodoBridge.kt`，但不在 PR #83 基线上，故本轮**没有复制或假冒** TodoStore，也未建立第二套任务数据。
- `docs/dev_handoffs/INDEX.md` 按原文由 R2 集成总控独占维护，本模块未擅改。

## 2. 已提交源码（不是测试通过的声明）

代码及测试源码 HEAD：`2e198bd00af53f1957693af1f27f833ccc70613a`。

1. **单原生搜索框**：`NativeLocalSearch.kt` 沿用 `NativeAppNameMatcher`，对真实包/可启动 Activity 名单排序，带匹配种类标记；PackageManager 空结果同用户范围 LauncherApps 辅助查询，明确区分范围关闭、拒绝、查询失败和空枚举。没有新增 `QUERY_ALL_PACKAGES`，不虚构已安装应用。
2. **唯一 B05 索引**：`NativeContentSuggestions.kt` 调用现有 `ContentRepository.execute("search")`、`CjkTokenCodec`/FTS4；`ContentDao` 支持排除 note 的索引检索。不进行逐条正文扫描；查询过程在 Router 输入后后台工作线程，索引不可用/构建中有明确状态。
3. **备忘录有限拼音候选**：附加查询只投影最近最多 120 条 B05 note 的 `itemId/title/tags`，利用已有匹配器识别全拼/首字母；不读原文正文/第三方私有数据，不承诺覆盖超过上限的所有笔记或复杂多音字。与全文命中按 itemId 去重。
4. **精确打开**：点击内容或备忘录卡片通过 `MainActivity.EXTRA_CONTENT_ITEM_ID`、`WorkspaceLaunchMailbox` 的一次性请求传递 UUID；Flutter `WorkspaceLaunchPump` 以完整信封导航到 `ContentSearchTargetPage`（既有 B05 `ContentDetailPage`），不转而猜测目标/重新全文搜索；无效引用拒绝。冷启动与已有工作区 `onNewIntent` 都有接线源码。
5. **UI 和旧接口**：`RouterEntryActivity` 按应用/备忘录/内容/联系人/日历分组；修复搜索结果层提示不可见、未初始化的快捷入口容器风险；220ms 防抖和结果代际取消保留。`SystemSearchBridge.searchLocalContent` 改为在后台线程共用 `NativeLocalSearch`，只将旧客户端支持的应用/联系人/日历字段回传，不建立 Flutter 第二搜索框。
6. **独立范围开关**：`SearchScopes`、`OmniUiPreferences`、Dart 设置页和序列化增加内容、备忘录、待办布尔值；旧 schema-v1 的应用/联系人/日历关闭状态原样保留。新待办来源在真实数据接入前默认关闭；用户自行开启时明确提示暂不可用，不返回伪记录。
7. **构建源码同步与用例**：Bash/PowerShell bootstrap 均同步新 Kotlin 文件；为范围迁移、汉字/拼音、内容 UUID 导航、真实 Room note 排除过滤、有限 title/tag 投影补充 Kotlin/Dart 测试源码。

主要更改：`native/android/{NativeLocalSearch,NativeContentSuggestions,RouterEntryActivity,SystemSearchBridge,WorkspaceContract,MainActivity,FloatingSearchPanel,SearchUiContract,OmniUiPreferences}.kt`，`native/android/content/{ContentDao,ContentEntities,ContentRepository}.kt`，`lib/{main.dart,src/workspace/*,src/content/content_search_target_page.dart,src/services/search_ui_preferences.dart,src/pages/search_configuration_surface.dart}`，双平台 bootstrap 和测试文件。

## 3. 明确未完成与风险

- **待办尚未真正加入 Router 搜索**：其真实 `TodoStore.listItems(filter,search,listId,limit)` 位于并行分支，当前基线不包含。合并其依赖后仅接线既有仓库的受限标题搜索和 ID 打开目标，不复制任务存储；当前仅有独立范围设置及“未接入”状态。
- **Android 24—28**：R2 Android ICU 拼音转换基于 API29+，旧系统和缺少 Han-Latin 的 ROM 按真实汉字/包名匹配降级；繁简转换、多音字、同音消歧不是完整实现。
- **备忘录索引覆盖率**：仅最近 120 条 note 的标题/标签进入拼音候选；其余笔记由 B05 FTS 中文/全文检索；此界限可能遗漏旧备忘录拼音命中，界面不得宣称全库拼音。
- **初始化和延迟**：Room 在输入后搜索线程按需打开，未在 Router/Home 首帧初始化。索引回填可能造成较慢查询；取消信号可阻止陈旧结果上屏，但不能保证取消已在 Room 中执行的整个索引事务。需测长正文、迁移中状态与快速连续输入。
- **旧接口**：兼容通道继续使用旧结果模型，不能通过它打开 B05 内容；旧包名启动查询仍受 PackageManager 可见范围约束。Flutter 搜索 UI 不再是产品入口。
- **数据迁移与正确性**：新增范围开关保留 schema-v1 兼容解析，未做迁移执行/双平台持久化回归；Room `@Query` 修改未通过注解处理器编译验证。

## 4. 最终统一验收清单（本轮未执行）

- Android API24、28、29、33、35 和不同厂商 ROM：安装的微信等真实 App，用 `微信`、`微`、`weixin`、`wei xin`、`wx`、`ｑｑ`、包名查询；缺/卸载/工作资料/可见性受限必须给真实状态，不能展示假应用；检查拼音、多音字、繁简的实际降级。
- 快速输入、删除、中文拼音组合输入法（composing → commit）、反复切换搜索范围、旋转与返回：不重复卡片、不显示过时代际命中、输入法上方不遮挡、一键点击仅打开对应包/UUID。
- B05：创建/编辑/删除 Markdown 和纯文本 note、采集内容、标题/正文/标签不同匹配；内容与 note 开关独立；FTS4 真实分词、索引修复/部分失败、超过 120 条备忘录的覆盖边界；打开精确详情的冷/热工作区、无效 UUID 与删除后的错误状态。
- TodoStore 合入后：至少三种待办标题、完成/删除/归档、数据清单隔离、按任务 UUID 打开原目标；关闭待办范围时禁止查询 TodoStore；独立保存/恢复开关。
- 权限：联系人、日历无权限时绝不读取 provider；关闭各来源后不再发起该来源查询；scope-v1 旧配置保留原有选择，保存失败不能回显成功。
- 完整构建：`flutter analyze`、`flutter test`、Kotlin/JUnit、Room Robolectric、双平台 bootstrap、Gradle Debug APK、真实设备冷启动/内存/IME/同签名升级。**本阶段一项也未运行，不存在通过结论**。

## 5. 下一轮第一步

先由总控将待办分支真实 `TodoStore/TodoBridge` 纳入包含 PR #83 的依赖集成基线，确认唯一任务 ID、查询上限、数据来源与 Flutter 指定详情入口；本分支再只补 `NativeTodoSuggestions` 和精确待办导航，不添加平行 SQLite。随后在 00 总控组织的最终统一测试中先确认 Room 注解生成、双平台 bootstrap 与中文输入法结果代际。


## R3 PR #91 集成候选补充（2026-10-27）

以上“Todo 未接入”描述仅适用于原独立 PR #89 的历史工作分支，不代表最新 R3 集成状态。
- [R3 Draft PR #91](https://github.com/sunsimilarsun/OmniFlow/pull/91) 已保留 #89、#90 及其他 R3 来源祖先，真正接入 `TodoStore` 标题 SQL 查询 + 最多 160 条拼音候选、任务 UUID → `TodoBridge` → `TodosPage`。
- 真实待办提供者接入后，新安装默认待办搜索开启；先前用户手动设为 false 的配置保持关闭，不在后台私自改动。
- 此处只是源码已合并，不能替代构建或 Android 实测。完整记录：[`15_r3_integration.md`](15_r3_integration.md)。
