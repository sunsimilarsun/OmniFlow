# 03 · B09 Context Actions R2 接续记录

更新时间：2026-10-27 05:16 UTC（13:16 UTC+08:00）
模块：B09 浏览器 / RSS / 内容上下文快捷动作
本轮状态：**代码已推送 / 内容库详情真实入口已接线 / 静态与 Kotlin/JVM 子集已执行 / Flutter、Android 构建与真机未验证**

## GitHub 事实基线

- 本轮采用 `main`：`76fd7bce232cd368e1d223a244f20cdaa72783ac`。
- 开发分支：`feature/r2-b09-context-entry-20261027`，从该 `main` 创建并独立提交，不覆盖其他分支。
- Draft PR：<https://github.com/sunsimilarsun/OmniFlow/pull/76>，base = `main`，未自行合并。
- 本轮功能 + 测试提交：`e32f25c07f4165f668251f373d5358e7cf3cbeac`（已检查远端分支 HEAD 为该 SHA）。
- R1 B09 原 PR #67 已关闭、PR #71 已将既有有效代码合入 main；本轮复用其 Action Hub / ActionRegistry / 审计 / ActionBridge / PROCESS_TEXT，没有复制第二套引擎。
- 现有历史文档：`docs/B09_CONTEXT_ACTIONS_R1_20261027.md`。本轮开始时不存在 `docs/dev_handoffs/`；此文件为新建的增量交接。
- 本轮开始时 GitHub 没有开放中的 Draft PR；当前 #76 是本模块新开、保持 Draft 的接续 PR。

## 第一可用切片：内容库详情 → Action Hub

真实用户路径：
1. 用户进入已有 B05 内容库详情，显式点击 **操作这段内容**。
2. 详情页在跳转前再执行一次现有 ContentClient `get(itemId)`，检查 ID、修订版本、正文、正文状态/保存范围、来源 URL 以及当前页面载入代际；若版本/内容已变化，拒绝送出旧快照并提示重新读取。
3. `ActionContextAdapter.fromContentDetail` 只捕获用户明确当前查看的正文（最多 60,000 Dart code units）或 `http(s)` 来源链接（最多 8,000）；不静默截断超长内容，不将 `link_only` / `unavailable` / `none` 伪装成已保存正文。无可用数据明确报错。
4. 上下文携带来源 `content_library`、稳定 `itemId`、内容 `revision`、页面 `navigationGeneration` 与只读位。跳转前用 `isCurrent` 复核；后续浏览器适配已有独立显式选区/URL 构造器和同代际判断接口，**尚未接 B08 原生浏览器**。
5. 详情页通过普通 Flutter `Navigator` 打开原有 `ActionHubPage(initialContext: ...)`，不消费另一来源的 `takeContext` 原生信箱。
6. 可在原动作引擎中查看上下文、复制、生成可编辑的日历草稿，仍需手动核对目标/参数、生成预览、确认后执行。未引入新权限。内容库本来已保存，不再推荐重复 B05 保存；引用材料不自动作为 AI 指令。原有 B07 独立正文处理入口仍保留。

边界：本轮不接线浏览器选区、RSS 列表或分享预览；没有创建 URL 打开/提取、翻译、定时跟踪、任意 Intent 或脚本授权动作。普通 AI 聊天不自动执行系统动作。

## 代码与测试文件

- `lib/src/actions/action_context.dart`：在原 schema-v1 模型增加可选 `sourceId`、`sourceRevision`、`navigationGeneration`，旧 PROCESS_TEXT 上下文仍能解析；明确来源时检查身份/代际。内容来源不重复提供保存或隐式 AI 草稿。
- `lib/src/actions/action_context_adapter.dart`：新建有边界的内容快照/浏览器显式选区转换与代际核对。仅构造值，不自行读 B05/屏幕/剪贴板。
- `lib/src/pages/action_hub_page.dart`：接受可选的 in-app `initialContext`，显示来源身份/版本与只读快照，复用现有本地建议、可编辑日期时间和目标选择、确认与审计。未改变默认 Android PROCESS_TEXT 流程。
- `lib/src/content/content_library_page.dart`：共享 B05 文件，新增详情按钮、重复点击保护、跳转前异步重新读取和过期结果拒绝。此文件应由 B05 所有者特别复审。
- `test/action_context_entry_test.dart`：新增 5 个纯逻辑测试与 2 个 Widget 测试（涵盖身份/版本/代际、link-only、限制、旧 native 兼容、内容按钮、二次读取、修订版本变化、不消费 native seed）。

接口与存储：未改 ActionBridge MethodChannel 名称、现有 `dispatch` 计划信封、Room schema、ContentBridge schema、SharedPreferences/audit schema、Router/Home 启动路径或 Media3。

## 实际验证（仅报告真实执行）

1. 通过 GitHub Blob SHA 获取精确的拟提交代码并执行 13 项源码契约静态断言：**13/13 通过**。检查显式入口、B05 二次读、旧版本拒绝、初始上下文隔离、尺寸限制、无隐式重复保存与 AI 建议、测试覆盖等。**这是静态检查，不是 Dart/Flutter 编译或测试。**
2. 从本轮 main 读取的 `native/android/ActionRequestPolicy.kt` 通过 `git hash-object` 核对 Blob SHA 为 `a1d0dece9d2b0509db04b6bd99246134496e8e49`；在可用 Java/Kotlin 环境实际执行 `kotlinc ActionRequestPolicy.kt B09PolicySmoke.kt -include-runtime -d policy.jar` 和 `java -jar policy.jar`：**25/25 JVM 断言通过**（计划 ID、修订版本、native allowlist、闹钟时间的原有防护）。Smoke 文件仅临时运行，不是本轮新增的仓库 Dart 测试。
3. Draft PR #76 首次 CI：<https://github.com/sunsimilarsun/OmniFlow/actions/runs/40454222362>。GitHub 报告 `failure`，但 `android` job 的 `steps=[]`，`profile` skipped。**没有执行任何测试或构建步骤**，归类为执行前 runner/workflow 阻塞，不应推断源码已编译失败，也不应宣称编译通过。
4. GitHub 远端：已核验 PR #76 为 Draft、HEAD 对应功能 SHA、PR diff 仅有上述五个文件。

## 尚未执行 / 需要验证

- 本运行环境无 `flutter` / `dart` CLI 和 Android SDK；**没有运行** `flutter analyze --no-fatal-infos`、`flutter test test/action_context_entry_test.dart test/action_context_test.dart test/action_hub_page_test.dart test/content_library_ui_test.dart`、Android Unit Tests、`flutter build apk --debug`、安装 APK 或真机端到端操作。
- 需要功能可运行的 GitHub Actions runner 或安装匹配仓库的 Flutter 3.35.7 / Dart 3.9.2 / Java 17 / Android SDK 环境。
- 静态快照在首次跳转前复核；**进入 Action Hub 之后**若原内容被别处修改，当前动作针对用户已看过的显式快照，不再次自动切换来源。后续可增加终确认前的来源可选再验证，但不可偷偷替换已批准内容。
- 浏览器页面导航导致旧选区失效、RSS 文章内容同步、指定来源搜索/目标 App、两次确认与外部实际完成结果、权限拒绝、进程恢复不重发 Intent、真机日历目标未安装后的失败路径，仍需端到端验收。
- `ActionHubPage` 和 `content_library_page.dart` 是跨模块共享 UI；总控集成前对照最新 B05/B07 工作核查交叉变更。不得整文件覆盖他人开发。
- 本轮没有 Android 实机成功证据，`startActivity` 发起依然只能标记外部交接，不能标记外部操作完成。

## 下一轮第一步（明确动作）

在具备 Flutter SDK 的同一分支最新 HEAD 上，**先执行**
`flutter test test/action_context_entry_test.dart test/action_context_test.dart test/action_hub_page_test.dart test/content_library_ui_test.dart`，
修正任何实际 Dart 编译、Widget fixture 或生命周期问题并提交（保留失败日志）；随后 `flutter analyze --no-fatal-infos`，再检查 CI runner 及 Android build。只有这些验证成功后，才继续串行 B08 浏览器显式选区的真实入口接线并进行 Android 设备验收。

本次交接文档最终提交 SHA 在 Draft PR 与对话回复中记录，本文件不自引用。


## 新发现的同范围并行开发与第二次 CI

- Draft PR [#75](https://github.com/sunsimilarsun/OmniFlow/pull/75)（B05 Inbox）也修改 `lib/src/content/content_library_page.dart`：筛选器、列表摘要、详情待整理标记和 `_flag` 参数。
- Draft PR [#78](https://github.com/sunsimilarsun/OmniFlow/pull/78)（B07 Trace Privacy）也修改该文件：详情构造器、`_mutate`、删除流程及关联 AI 数据清理。
- B09 R2 与两者**确有文件级重叠**；各 PR 从共同 `main` 独立起步，不能把任一版本整文件覆盖其他版本。总控应保留 #75/#78 的各自功能并逐处整合 B09 `_load` 代际守卫、`_actOnContent` 与详情快捷按钮，然后运行 B05/B07/B09 联合回归测试。
- Draft PR #72（B08）本轮核对的变更文件不与 B09 R2 五个文件重合，仍需等待浏览器入口所有者后续串行接线。
- 本交接文档提交对应的另一轮 GitHub Actions [#40454603957](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40454603957) 为 `failure`；`android` job `steps=[]`、`profile` skipped：依然是步骤执行前阻塞，不是 Dart/Android 实际编译结果。
