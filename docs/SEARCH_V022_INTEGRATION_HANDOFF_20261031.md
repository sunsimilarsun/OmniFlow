# OmniFlow Search v0.22-dev · 功能集成交接（2026-10-31）

> 本文保留提交源码时的 NOT RUN 状态。后续已完成的本地 APK/JUnit/Lint、签名与交付证据见 [v0.22 本地构建报告](SEARCH_V022_LOCAL_BUILD_20261031.md)；设备验收仍未执行。

## 基线与范围

- 仓库：`sunsimilarsun/OmniFlow`
- 独立集成分支：`integration/search-v021-unified-20261031`
- 基线：已本地构建的 `codex/search-v021-build-20261031` @ `f87a1adc629adf045ba69ab5eec99c3c8af02075`（v0.21.0）。
- 集成来源：`feature/search-app-protocol-discovery-20261030`，包含之前的联系人/快捷方式选择器/一键目录成果。代码经过逐项适配，不直接覆盖旧整棵分支。
- 当前候选：`0.22.0-dev` / versionCode 5，applicationId `dev.omniflow.search`。
- 不读取或迁移旧 Core 私有数据；不依赖其他八个 OmniFlow APK。
- 未调用 GitHub Actions；未修改或合入 main；没有本轮 APK 产物或真机完成声明。

## 已提交的实际改动

1. **公开应用搜索协议自动发现**：`NativeAppSearchDiscovery` 通过公开 SearchManager/SearchableInfo 与 ACTION_SEARCH 查询，有限量扫描、去重、可见性和权限判断；仅检测到过滤器时要求用户试运行并确认。
2. **一键入口目录**：`SearchEntryCatalog` 与 `SearchCatalogActivity` 统一展示网页搜索、公开 App 搜索、已安装应用的 Launcher Activity 与需试运行的可选 App 功能候选。目录界面采用 v0.21 中性毛玻璃配色，不使用旧绿色背景。
3. **规则统一**：目录新增 App 搜索源写入 v0.21 的 `actionType=app_search` / `entryType=public_activity`、`intentAction=android.intent.action.SEARCH`、`queryKey=query`，写入 schemaVersion 2；不再写入旧 `appSearch`。App 启动/固定 Deep Link 不进入悬浮搜索栏。新增同步 `NativeRouteStore.update` 防止目录重读—追加—写入竞态。保留已有 v1 解码及 v0.21 兼容策略。
4. **应用提供的快捷方式选择**：使用公开 `ACTION_CREATE_SHORTCUT`；`NativeShortcutPicker` 检测公开创建入口；选择后用户确认名称再通过 `NativePickedShortcutStore` 单独保存安全 Intent。该存储不参与规则 JSON 导出，避免泄露受限快捷方式内容。Shortcut Host 无资格时仍可通过公开创建器选择，不能保证任意 App 提供。
5. **本机检索与打开**：选定的快捷入口纳入 `NativeLocalSearch`，支持中文名称/应用名查询，执行前按 ID+名称+包名重新验证，修改/删除后不能被旧卡片重新指向。系统动态/固定快捷方式仍只在 Shortcut Host 资格允许时查询。
6. **中文联系人**：允许单汉字查询、优先姓名、后查号码，有界读取、ID 去重；在可支持的 Provider 上增加带转义 `LIKE` 汉字子串回退。权限拒绝和撤权仍以系统授权为准；并非离线拼音通讯录索引。
7. **统一入口管理**：设置页把网页搜索、应用内部搜索、公开快捷动作和用户从应用选择的快捷方式放在同一管理区域；底部 Dock 仍仅显示接收关键词的来源，点击即搜索，默认来源不随 Dock 点击改变。
8. **门禁源码**：引入协议发现、一键目录、已选快捷方式 JUnit 测试与 v0.22 直接来源测试，并更新独立 Manifest 边界断言为三个 Activity（仅 SearchMainActivity exported）。

## 真实验收状态

| 验收 | 状态 | 说明 |
| --- | --- | --- |
| 分支与源码提交 | 已完成 | GitHub 上可核查 |
| v0.21 已有 APK/JUnit/Lint | 历史 PASS | 仅适用于输入基线 f87a1adc；不能外推到 v0.22 |
| 集成后的 Gradle/JUnit/Lint | **NOT RUN** | 当前执行环境无 Android SDK/Gradle；测试源已提交但未执行 |
| 本轮 APK 打包、签名、安装 | **NOT RUN** | 没有新的 v0.22 APK |
| System Shortcut、联系人、公开 App Search 真机 | **NOT RUN** | 需系统权限和不同 ROM/目标 App 进行检查 |
| GitHub Actions | 未调用 | 仍要求用户针对每次调用明确授权 |

## 后续本地构建/验收

Windows 开发环境在仓库根目录执行：

```powershell
git switch integration/search-v021-unified-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration
powershell -File scripts/build_search.ps1
```

脚本运行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。门禁通过后，ADB 真机分别验证：① v0.21→v0.22 覆盖升级及旧规则保留；② 搜索框左默认图标与 Dock 即点即搜；③ 目录一键添加、重复阻断、排序、删除与回读；④ ACTION_SEARCH 成功、仅探测到过滤器的试运行、协议变更/卸载失败；⑤ ACTION_CREATE_SHORTCUT 返回旧式/不支持结果、取消/重启/旋转、保存/检索/删除；⑥ 中文单姓、无号码联系人、ROM Provider 差异、撤权；⑦ 暗色/浅色/输入法/毛玻璃/大字体；⑧ 无其他八个 APK 的独立运行。

**禁止宣称发现目标 Activity 就证明功能可用。** 社区功能候选在每个 App 版本上由用户实际试运行确认。没有新 APK 发布、没有生产 Release 签名或设备验收。下一阶段才进入正式集成发行和 P1/P2 的跨 App/QR/OCR。
