# OmniFlow 最终分支审计（2026-10-26）

> **固定基线审计。** 本文记录本轮首次 fetch 后的全部 48 个远端分支快照及其处置依据，随后补充验收提交的实际修复。源码被包含、测试结果和 GitHub 合并状态分别核对；后续验收见[最终记录](FINAL_ACCEPTANCE_20261026.md)，实际合并状态见对应 PR。所有历史分支均保留，不在本轮删除。

## 基线与审计口径

| 对象 | 已核对提交 | 含义 |
| --- | --- | --- |
| PR #46 原候选 | `cd15dddc769ac4611a85aeb01ddef6f8097dcb4c` | `feat/mail-compose-send-20261026`，48 分支祖先关系比较基准 |
| PR #45 整合分支 | `2c6f0da7138cefbf8ccb64d81580dccab2091341` | `integration/consolidate-and-mail-login-20261026`，已在 cd15 历史内 |
| PR #47 设计分支 | `3ab215b83608c24cea38ebd8a13475faef28a240` | 已合入 #45，继而被 #46 包含；仅信息卡片 2.0/Codex 设计 |
| 原 main | `024f9be592b02a5307d39f4e8fad547da921857b` | 初始不在 cd15 历史内；现已通过正常 merge 纳入最终候选 |
| main 合并节点 | `3b3020d3b27f3fadefa0963eefcebd5a46536caf` | 双亲为 cd15 与原 main 024，保留双方历史 |
| 本轮验收修复 | `38c5197997ee79c8fc69c6c7f5681d1afa660598` | 独立最终验收分支的修复提交，对应 Draft PR #48 |

“已纳入”按提交祖先关系判断；“语义替代”同时检查 squash 合并记录、实际文件差异及后续实现；“暂缓独立”保留仍不适合整支合并的分支；“无共同历史”单列下载工件。不能把 `git log` 中仍有独有 SHA 直接当成遗漏功能，也不能把祖先关系当成合并结果一定正确：cd15 内仍存在本轮修复的重复定义。

本表列出的是固定快照，不会把后续新增的 `integration/final-acceptance-20261026` 混入原 48 个分支统计。该新增分支承载 #48，属于本轮验收载体。

## 一、已纳入最终候选（33 个）

其中 32 个在初始 cd15 历史内；另 1 个是经 3b3020d 正常合并进入的原 main。最初已在 main 的 17 个分支与仅在候选的 15 个分支分开标注，避免把“候选包含”写成“主线已经收口”。

| 远端分支 | 快照 HEAD | 关系与处置 |
| --- | --- | --- |
| `origin/chore/repo-consolidation-20261022` | `2718a8365044cb2dba9a2ff504a1a2c25818f1be` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/ci/stabilize-mainline-build-20261021` | `d7766a8dfa4ca1462f541d14b17f4afb8acba9aa` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/docs/info-sources-codex-design-20261026` | `3ab215b83608c24cea38ebd8a13475faef28a240` | cd15 祖先；PR #47 纯设计文档，未实现通用 API/Codex Provider。 |
| `origin/docs/omniflow-master-plan-20261022` | `ec426aa4f6bb19c0eb936da10799c7346c7458aa` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/home-mail-rss-20261025` | `073970013caf3b6fa9d464f812d08aeba9d59d27` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/feat/info-center-rss-mail-readonly-20261025` | `1e77b7faf53dac90209998f2ff7790780d1d8fbb` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/feat/launcher-settings-mail-ui-20261026` | `63a08f4310579462aea452c17f69bf787e098b04` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/feat/mail-compose-send-20261026` | `cd15dddc769ac4611a85aeb01ddef6f8097dcb4c` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/feat/media-b42-storage-and-hls` | `1556d9fa6120eab9dcc7befdcc2b4904bf997a47` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/feat/media-b42b-range-overlap` | `26807fd77dcff6bace90ce3347991bdb8fe8d2f6` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/feat/media-cache-b40` | `33cb11376e5e26bc5cca9d94f74444bab0534e3d` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/media-deep-probe-b32b` | `01f9924cf33dc1ea1a5d5e234fd8c079aa8000c7` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/media-download-controls-b41` | `9b73ae053ef09e3062f28b9993451670cde9d5ba` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/media-download-integration-b40b` | `2d0cde829643593b47454c5dbecc30d13f95dc9d` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/media-offline-integrity-m01` | `02b09ce0289b8ecfee6872a131b70afec06f2c46` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/media-sniff-context-b32a` | `322f76bd66c1bdffd7e30c74d0cc4c0178b7e81e` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/media-sniff-player-b3` | `8acfbc0b549ac51ece229c05594cc4445bcf55b7` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/native-browser-b1` | `ea100346a5091c01b70c5efffdc83c2959ec87fb` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/native-browser-b2-ad-reader` | `d0dbad307101ce20abc7395d7dfbe881a8361bad` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/feat/native-browser-b21-subscriptions` | `5d9b613476376a4982bd46b241100d9216ceb84d` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/fix/flutter-dialog-lifecycle-20261026` | `6dc0cd07465634c592821517ea2b577447426b85` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/fix/mail-oauth-login-20261026` | `257e974d71476f3057041c711242aa586ca8ef35` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/fix/media-reopen-saved-cache-b42` | `e2953b52e04fd147201917a8cfd4b6765cc52ab1` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/fix/quality-pass-20261025` | `638c03147dbe3cf3b6e4edbb171f78b34e964bf0` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/fix/rss-initial-widget-lifecycle-20261026` | `6caf54da9e61485162967dfe189226e2786cfdbc` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/integration/consolidate-and-mail-login-20261026` | `2c6f0da7138cefbf8ccb64d81580dccab2091341` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/integration/p0-b42-media-reuse-20261023` | `62d8b79d9018e7a959ac74275ceda1bae86b74b0` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |
| `origin/main` | `024f9be592b02a5307d39f4e8fad547da921857b` | 原 main 024 已经 3b3020d 纳入候选；不表示反向合回 main 已完成。 |
| `origin/perf/native-router-startup-p05` | `f9170b2a49a638e31894bb75317a6e2b1dcc1c0a` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/perf/router-first-frame-p06` | `c2076b97a23fc098959eb6a5f46be60bda5d6e3c` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/refactor/native-router-host-p0` | `f83ea2f28552680a79ad66f6db6838acf1e80fc3` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/refactor/one-router-ui-p07` | `2857f70fc348a15d24c9a5cd112e964a8b240699` | 初始 main 与 cd15 的共同祖先；保留。 |
| `origin/test/pr42-rss-debug-20261026` | `8bb14fd5438d64a8ad5eabb7f0cea6df1ee5d0f4` | cd15 祖先；已在最终候选，尚待主线合并门槛。 |

## 二、语义已替代或已 squash 合并（13 个）

这些 HEAD 不全是 cd15 的祖先，但实际有效工作已通过 squash、后继分支或等价修复保留。整支再次合并可能恢复旧 UI、覆盖修复或降级依赖；本轮不机械合并，也不删除原分支。

| 远端分支 | 快照 HEAD | 证据与处置 |
| --- | --- | --- |
| `origin/chore/actions-artifact-quota-20261022` | `eb332e4a6b131244002849f453ced874a41da885` | PR #33 已 squash 合并；清理脚本、测试和清理 workflow 与候选相同。旧手动上传政策由 main 的自动上传、3 天保留政策替代。 |
| `origin/chore/repo-triage-20261022` | `66c2ac8e86c6af7486fe82d6b05200743e9ef3cf` | PR #32 已关闭且未合并，明确由 #29 替代；仓库整理主体已纳入，不恢复旧状态文档。 |
| `origin/feat/accessibility-v0.2.1` | `0ebc3759f578330a1290074a9e6c52d99f54b442` | PR #2 已 squash 合并；当前服务注册与权限约束继续保留，不整支回合旧 UI。 |
| `origin/feat/glass-keyboard-dock-v0.2.3` | `2847422d2a0c859f97e998c188076a805ec807e3` | PR #4 已 squash 合并；旧玻璃/键盘组件仅保留为测试夹具。 |
| `origin/feat/info-cards-mvp-20261025` | `5b1113278006a8d09f0b4d6cd999b2d1c1f286a5` | PR #35 基础卡片、HTTPS/地址安全、解析与缓存能力已被质量分支及 8bb RSS 实现吸收；整支合并会回退较新 RSS/依赖。 |
| `origin/feat/media-offline-download-b40b` | `8aa935f4feba7785f156da1d96290678df71213f` | PR #19 已关闭且未合并，由 #22/#23/#25 与后续 B4.2 替代；候选包含持久下载、失败重试、严格缓存模式和后续 HLS 保护。 |
| `origin/feat/omniflow-home-h0-20261025` | `d06686d4f14ae90dec45ee15ab99b0b5e2c2e840` | PR #37 独有 d06686d 的单 companion object 修复已在候选等价实现；整支回合会覆盖较新 RSS/邮箱/缓存卡片。 |
| `origin/feat/searchevo-inspired-ui-v0.2.2` | `e66f8f3b1b2bebed8ea118a1ef7c6975df2901a8` | PR #3 已 squash 合并；旧 Flutter UI 已被唯一原生 Router 替代。 |
| `origin/feat/unified-search-home-v0.3.0` | `764c9bd44411d348a5adf0935692e73cff5ec23f` | PR #8 已 squash 合并；随后由单一原生 Router 收口，禁止将旧 Flutter 搜索入口重新引入。 |
| `origin/feature/router-v0.2-searchevo` | `bfd647804452186ef17c6dd56c66ab5f923f6ce0` | PR #1 已 squash 合并；后续原生 Router 已替代旧 Flutter 搜索入口，不重新引入旧页面。 |
| `origin/fix/flush-bottom-dock-v0.2.5` | `7e3c1a44d7c14148f3328cbe1159790236b94ade` | PR #6 已 squash 合并；历史断言继续保留，不恢复旧 Router 页面。 |
| `origin/fix/keyboard-dock-viewport-v0.2.4` | `d68d9b977f095a712775b1fb72a4e2e44b18e6c7` | PR #5 已 squash 合并；旧键盘布局测试保留，运行入口使用后续原生实现。 |
| `origin/fix/transparent-window-ime-layout-v0.2.6` | `1151da206a2e7e9e1ba0925c60188917d314d35c` | PR #7 已 squash 合并；透明主题与 IME 边界已有后续原生实现，旧组件仅用于测试。 |

## 三、暂缓整支合并，独立保留（1 个）

| 远端分支 | 快照 HEAD | 证据与处置 |
| --- | --- | --- |
| `origin/chore/mainline-audit-cleanup-20261022` | `765e193cd32fdf55dc2e09e59d532f93d4f7b9cc` | PR #30 有 3 个原始独有提交。可用清理子集已在 38c5197 有针对性实施；整支旧补丁会丢失 xml/OAuth/安全存储等较新依赖并回退文档，故不直接 merge。其余历史差异独立保留供溯源。 |

PR #30 的可用清理没有通过删除测试实现：五份不再被产品入口引用的源码移入测试目录；旧 `archive` 依赖转到开发依赖，现有入口检查随当前生产结构更新。未发现此分支仍独有、必须恢复到产品入口的有效媒体/RSS/Router 修复。

## 四、无共同历史的下载工件（1 个）

| 远端分支 | 快照 HEAD | 证据与处置 |
| --- | --- | --- |
| `origin/downloads/omniflow-0.3.0-20261026` | `389febf05d247c6c7478d343187a219b626bb23c` | 与源码候选无 merge-base；内容为 APK/ZIP、校验值及交付报告。保留为工件分支，不使用 `--allow-unrelated-histories` 或 cherry-pick 强行并入源码。 |

以上合计 **33 + 13 + 1 + 1 = 48** 个原始远端分支；每个分支仅归入一类。

## cd15 到 38c5197 的修复与保留证据

1. **RSS 与卡片单一实现**：cd15 将两份完整 `info_cards_repository.dart`、`info_cards_page.dart` 拼接，造成重复类和顶层定义。以 #36 质量提交 `638c03147dbe3cf3b6e4edbb171f78b34e964bf0`、本地 RSS 提交 `8bb14fd5438d64a8ad5eabb7f0cea6df1ee5d0f4` 和 cd15 三方对比后，保留完整单一实现。安全地址、DNS 校验后固定连接、TLS、禁代理/重定向、响应与缓存上限仍在；RSS 文件夹、OPML、过滤、已读/批量已读、Browser Reader、Home 快照及 `DialogRoute.completed` 生命周期保留，v1 存储键格式未变。
2. **测试同样合并**：`test/info_cards_test.dart` 原有 2 个 main、29 次重复登记。对比证明 8bb 包含质量分支 14 项的全部有效断言并新增 1 项文件夹测试；现归并为 15 个唯一用例，将无效 Dart 字符串乘法换成等价合法构造，保留长 URL 拒绝断言。
3. **邮件边界**：保留 Gmail/Outlook 读取与独立发送权限、内置纯文本编辑、逐封确认；修复确认阶段重复提交、异步账户/发送权限状态与页面生命周期相关问题，增加对应模拟测试。源码/模拟验证不能当成真实 OAuth 登录和邮件投递通过。
4. **Windows Host 与原生构建**：修复 Windows bootstrap 遗漏的 Router HTTP(S) VIEW 入口、Media3 Scheduler 的 `BIND_JOB_SERVICE`/导出声明及 `RECEIVE_BOOT_COMPLETED`；加入既有 Host 迁移、拒绝危险声明和稳定重复运行。新增 `tools/test_windows_native_manifest.py` 实际调用 PowerShell，并与 Python Host 的原生 Manifest 语义对照，不依赖 Flutter。
5. **既有功能与工具**：保留唯一原生 Router、浏览器/Adblock、媒体嗅探/播放/HLS/持久缓存与下载、RSS、原生 Home 与已有信息卡片；修复构建相关类型问题和过时检查入口。此次没有新增产品功能或另建 Router。
6. **原 main 政策**：024 中的工作流、AGENTS、交付文档与校验改动通过 3b3020d 合并保留。成功构建后自动上传 APK/SHA-256，工件保留 3 天；实际 Actions 仍受账户付款或支出限制阻塞，配置已纳入不代表已有成功上传的下载交付。

[38c5197 修复提交](https://github.com/sunsimilarsun/OmniFlow/commit/38c5197997ee79c8fc69c6c7f5681d1afa660598)包含完整文件差异，可用于复查上述变更。该提交保留 Router、浏览器/媒体、RSS、Home、邮箱及旧数据边界；设备上的 RSS 首次异常是否消失仍须实际验收，不作彻底解决声明。

### 旧 Flutter Router 工具仅保留为测试夹具

移动前全仓文件名/类名与 Dart 导入解析确认：除 `LocalResultsPanel → GlassSurface` 这一待移集合内部依赖外，无生产源码引用下列五文件。移动使用已校验位于验收工作树内的绝对路径，目标不存在时执行，未覆盖已有文件。

| 原生产位置 | 现有测试夹具 |
| --- | --- |
| `lib/src/import/searchevo_importer.dart` | [test/support/legacy_router/searchevo_importer.dart](../test/support/legacy_router/searchevo_importer.dart) |
| `lib/src/widgets/glass_surface.dart` | [test/support/legacy_router/glass_surface.dart](../test/support/legacy_router/glass_surface.dart) |
| `lib/src/widgets/keyboard_dock.dart` | [test/support/legacy_router/keyboard_dock.dart](../test/support/legacy_router/keyboard_dock.dart) |
| `lib/src/widgets/local_results_panel.dart` | [test/support/legacy_router/local_results_panel.dart](../test/support/legacy_router/local_results_panel.dart) |
| `lib/src/widgets/search_source_tile.dart` | [test/support/legacy_router/search_source_tile.dart](../test/support/legacy_router/search_source_tile.dart) |

原有 [searchevo_importer_test](../test/searchevo_importer_test.dart)、[keyboard_dock_test](../test/keyboard_dock_test.dart)、[search_source_tile_test](../test/search_source_tile_test.dart)均保留，只改 import；夹具内部仍需使用的 RouteRule、local_search 和 rule_icon 改为正确包导入。移动前后五份实现及三份测试去掉 import/export/part 指令行后的 SHA-256 全部一致，原功能和所有断言未改。移动后 `lib/`、`native/` 对这些文件名及旧类名的引用为 0，相关导入解析均有效。38c5197 的 rename 与测试 import 差异提供仓库内可复核证据。

## PR 收口顺序与验收边界

- **PR #48 → PR #46 → PR #45 → main**：按最终验收记录的回归范围以正常 merge 逐级纳入，检查每级实际 HEAD、差异和验证结果；不强推、不改写 main 历史，不把本文件当成实时合并状态证明。
- #48 是最终验收修复候选；#46 包含邮箱发送与本地 RSS 修复；#45 是最终向 main 收口的整合线。#47 已作为设计文档进入 #45/#46，不代表通用 API 或 Codex 实现已完成。
- 主线门槛仍是 Flutter 静态分析、自动测试、Android Debug APK、关键必要回归及无阻断性 P0。设备覆盖安装、旧数据保留、RSS 首次与反复导航、Router/IME、Home、浏览器和媒体回归须记录实际结果。真实 OAuth/发送没有账号配置和实测时继续标记未验证。
- 云端账务阻塞与源码验证分开记录。只有确认最终提交的构建、上传成功且工件存在后，才提供对应 Actions 下载交付；本地 APK 不能冒充云端工件。
- [信息卡片 2.0 / Codex 设计](INFO_SOURCES_CODEX_DESIGN_20261026.md)继续按 PR-A 模型兼容 → PR-B 安全 HTTP/映射 → PR-C 来源与卡片 UI 分段；Codex 先做官方可行性 Spike，成功后再做 Provider。本轮不实现或展示虚构额度。

分类审计采用 `git branch -r`、`git merge-base --is-ancestor`、`git log`、文件/patch 差异、PR 合并元数据与生产引用检查交叉验证。遇到后续远端更新，应重新核对对应 SHA 和差异，保持有效独立工作，不按分支名称或年龄直接合并或删除。
