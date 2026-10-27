# B06 统一卡片、精确深链与刷新变化 · 接续记录

更新时间：2026-10-27 13:20（UTC+08:00）
模块：06 · B06 · U1 第一功能切片：统一清单与跨类型排序
本轮采用 main HEAD：76fd7bce232cd368e1d223a244f20cdaa72783ac
开发分支：feature/r2-b06-cards-changes-20261027
Draft PR：https://github.com/sunsimilarsun/OmniFlow/pull/74
最近已推送功能代码提交：8795b1ce3ddd4f9bcf1c75fb2bdf6e6af755cfd1
此前功能提交：21d9210f96165e66c2caefaed913613ffc96a56b；7f8683f7b3a3d12010ef466da4483ec39abf1a84

## 1. 事实基线与协作

- main 已有 B06 Source/Metric/Card v2、HTTPS 客户端、隔离凭据、单源请求合并、刷新/版本守卫和 Home 本地有界快照；本轮仅补 U1 缺口。
- 旧 B06 PR #65 关闭但非直接 merge；其有效代码经汇总 PR #71 进入 main。main 最新包含 76fd7bc 的本地编译修复提交，不锁定旧历史 SHA。
- 开工时仅发现 main、integration/replan-r1-20261027 两远端分支；没有开放 B06 Draft PR，也没有 docs/dev_handoffs 目录。此轮专属新分支和 PR #74 不覆盖已有分支或 main。
- 不修改 Native Router 首帧、MainActivity、Manifest、Home 公共 Host、Room、B05 ContentBridge、Media3、B07、B09 或已取消的邮件/OAuth 客户端。

## 2. 独立验收状态

| 层级 | 状态 | 事实 |
| --- | --- | --- |
| 已有 B06 核心源码 | 已存在 | 继承 main 中经审查的 v1/v2/HTTPS/凭据/Home 实现 |
| U1 混合清单、排序代码 | 已推送 | 三笔功能提交，分支包含可读取缓存与排序入口 |
| 真实 UI 入口 | 已接入源码 | 信息面板 AppBar 可打开统一卡片页；未进行真机点击 |
| 静态源码核对 | 已实际执行 | 远端 main/branch 对照，23/23 结构与保护断言通过 |
| Dart/Flutter 单元及 Widget 测试 | 未执行 | 已提交测试源码，但环境没有 Flutter/Dart |
| Android/JVM/Debug APK | 未执行 | 环境无 Android SDK，Actions 在步骤执行前失败 |
| 设备 HTTPS/Keystore/升级安装 | 未执行 | 无实机验证 |

## 3. 修改文件与用户可见流程

1. lib/src/info_sources/info_hub_repository.dart
   - 使用既有 InfoHubData.cards 数组次序作为混合卡片顺序，不增加并行 order 字段、不覆盖旧 RSS/OPML/已读配置。
   - _retainOrder 在 v1 指纹变化重投影、API 编辑保存后继续按稳定 cardId 保持顺序；新卡追加，删卡剔除，v1 内容仍从旧仓库读取。
   - reorderCards(List<String>) 重读最新配置，拒绝重复、丢失、陌生 ID 的排序，失败不写旧配置；legacyCardId 使用原 v1 映射规则。
   - 兼容 v1 满 12 卡与 API 满 12 卡共存：v2 总计上限 24，每类独立 ≤12；schemaVersion 保持 2，不改变数据 key。
2. lib/src/info_sources/info_unified_cards_page.dart（新）
   - 统一列出旧 RSS/热榜/手动额度/文字卡片和 API 卡片，读取现成 V1/V2 缓存显示摘要，不创建新网络请求器或凭据副本。
   - 每张卡可跨类型上移、下移；写入后重读仓库，保存中禁止重复排序。
   - 对 API 缓存核对 sourceVersion；来源/账号代际改变时不显示旧数值。同代失败/超时缓存标为过期，不将失败解释成零。
   - 点击旧卡返回现有旧卡管理页；点击 API 卡进入现有 API 源管理页并在返回时重载。本轮未实现指定 cardId 的精确跳转。
3. lib/src/pages/info_cards_page.dart
   - 增加统一清单入口 import 和 AppBar 图标 11 行；去掉新增部分后与 main 文件字节一致。B05 RSS 保存到内容库及已读/OPML 等旧入口保留。
4. test/info_sources_v2_test.dart
   - 修正以前“v1 更新必然强制排到 API 前”的旧断言；新增混合排序持久化与 v1 回投、拒绝过期/缺失排列、12+12 上限回归测试。
5. test/info_unified_cards_page_test.dart（新）
   - Widget 用例：混合展示/跨类型移动并持久化、旧文字不丢失；新账号数据版本不得显示旧账户快照。

## 4. 本轮实际验证命令与证据

- GitHub API branch、compare(main, HEAD) 已执行：branch HEAD 为 8795b1ce3ddd4f9bcf1c75fb2bdf6e6af755cfd1，相对 main ahead=3、behind=0，修改仅以上五个源码/测试文件。
- 使用连接器重新获取分支和 main 共 8 个文件，执行 23 项静态一致性断言：23/23 PASS。断言覆盖持久顺序与迁移、ID 排列验证、容量限制、入口、来源代际、回归测试存在、旧信息面板仅小幅入口变更、HomeSnapshotStore.kt 与 restricted_http_client.dart blob SHA 不变。这不是 Dart 运行测试。
- 工具链检查：command -v flutter / dart / gradle 均未找到；git ls-remote https://github.com/sunsimilarsun/OmniFlow.git HEAD 因 DNS 无法解析 github.com 而失败。故本地不可生成 checkout/worktree，使用受保护的专属远端功能分支及 GitHub API 原子提交，没有覆盖其它远端代码。
- Github Actions run 40454259883（https://github.com/sunsimilarsun/OmniFlow/actions/runs/40454259883）：android job 为 failure 且 steps=[]，profile job skipped；无 checkout、测试、Gradle、Flutter 或 APK 步骤，也无有效编译日志。属于执行前阻塞，不构成源码测试通过或失败。
- 未执行：flutter analyze --no-fatal-infos；flutter test test/info_sources_v2_test.dart test/info_unified_cards_page_test.dart；Android testDebugUnitTest；Debug APK；实机 HTTPS/Keystore、覆盖安装升级与冷启动。

## 5. 风险/共享文件/遗留项

- 旧信息面板保留原 v1 展示顺序及旧排序按钮，统一清单有自己的 v2 混合展示顺序；两处顺序可能不同。把旧排序入口收敛到统一清单并逐步做成单一主列表，属于后续 UI 工作；本轮不贸然删除旧操作。
- SharedPreferences 跨旧卡配置与 v2 配置没有事务锁。reorderCards 可拒绝 ID 集合发生变化的陈旧编辑，但同 ID 并行写入/进程中断仍需设备竞态测试。
- 历史空 v1 ID 继续使用原索引回退身份；空 ID 被重新排序时其身份不保证稳定，非空 ID 保持稳定。
- lib/src/pages/info_cards_page.dart 是 B05 共用文件，后续集成必须保留 B05 RSS 保存入口并核对本轮仅增加的 11 行。
- Home 精确 cardId/sourceId 深链和状态投影仍待做；M1 两次连续成功快照、数值 delta、阈值越界、RSS 关键词新增、冷却去重，以及 M2 后台定时仍未开发。Codex 套餐余额在无可靠授权 API 时不能标记为自动可用。

## 6. 下一轮第一步

在 Flutter 3.35.7 / Dart 3.9.2 / Android SDK 已就绪的独立 checkout 首先执行：
  flutter analyze --no-fatal-infos
  flutter test test/info_sources_v2_test.dart test/info_unified_cards_page_test.dart

失败先修根因并更新同一 Draft PR；完成 V1/V2 排序、RSS/OPML/已读/保存入口的实机回归后，审查 OmniHomeActivity.kt 与 Flutter workspace 导航契约，开始 U1 第二切片 Home cardId/sourceId 精确深链，继续隔离 Router 首帧。

本交接文件不自引用自己的最终提交 SHA；最终 HEAD 应以 PR/本轮回复为准。
