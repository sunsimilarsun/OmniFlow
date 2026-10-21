# OmniFlow 主线集成记录（2026-10-21）

## 集成结果

2026-10-21 将连续 Draft PR 按依赖顺序 **逐一调整 base 至 main、转为 Ready、以 merge commit 合并**，没有 squash 或强制覆盖：

| 次序 | PR | 功能 | main 合并提交 |
|---|---|---|---|
| 1 | #9 | P0 原生 Router Entry + 按需 Flutter Host | `c6ce61c91eb8c5c6a04e87bddeef6af80e6e01d9` |
| 2 | #10 | P0.5 规则快照、冷启动基准脚本 | `3ded76849987e217a4ab8edb499f9eaad975a67b` |
| 3 | #11 | P0.6 首帧优先与启动诊断 | `371ea7eaca9980dbea90ff5bf67a89522b53acce` |
| 4 | #12 | P0.7 唯一原生 Router UI | `0204b493bf7287f05050be6356939aba133eebd3` |
| 5 | #13 | B1 原生 BrowserActivity | `4c9c31210cee2fa2ac5b4443c70891435c346721` |
| 6 | #14 | B2.0 离线广告过滤 + 文本阅读 | `b2090ce46258b886371a1b9a02b0f7c64390184f` |
| 7 | #15 | B2.1 Adblock HTTPS/TXT 规则订阅 | `db2552014eb98e963e42a9359aadfd633c189dad` |

以上 PR 在合并前的 GitHub Actions 均有成功记录，B2.1 PR head `5d9b613476376a4982bd46b241100d9216ceb84d` 的 Debug/Profile 构建与规则测试通过。**合并后的 main 独立 CI 和真机验收仍须再次确认**，不能仅凭 PR 成功宣称已正式发布或性能达标。

### 主线 CI 复核（2026-10-21）

- [GitHub Actions #138](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39597412535) 已完成且**整体成功**，所测 main 提交为 `e1be8dbc0b8877b80ded7ffda01c540c59b00e57`；Flutter analyze/test、Kotlin ABP JVM 测试、Manifest/Browser guard、Debug APK 构建、独立 Profile APK 构建均成功。
- #138 提供 `OmniFlow-v0.3.0-debug-apk` 和 `OmniFlow-B21-adblock-subscriptions-profile-apk` 两个 Artifact；[预览发布 #138](https://github.com/sunsimilarsun/OmniFlow/releases/tag/omniflow-v0.3.0-preview-138) 已生成 Debug APK。构建脚本在作业中提交 v0.2 物化源码，随后 `main` 成为 `22b2382e2ac012063c4e43a83a01bbeb3f59227f`（`[skip ci]`）。
- 同时间的 #130—#137（除 #129）多次构建在 `Persist v0.2 sources in Git` 自动回写阶段失败；这些运行中的编译与单元测试步骤是成功的。属于并行 CI 自修改主分支冲突，不是已证实的应用编译失败。
- 后续 CI 修正：源码既已提交，移除构建时动态补丁及回写主分支，改为检验已提交的文件存在。CI 是只读构建/发布；修正是否通过须以新工作流独立结果为准。
- **未完成的验证**：对应实机的冷/温/热启动、页面绘制时间、浏览器/WebView 行为、升级兼容性与广告订阅效果。CI 成功不代表用户设备上的启动速度已解决。


## 当前代码事实

- **一个 APK**，原生 Kotlin `RouterEntryActivity` 是唯一桌面搜索/路由入口。
- `MainActivity` / Flutter 按需用于设置；`lib/main.dart` 默认呈现 `RouterSettingsPage`；旧 `lib/src/pages/home_page.dart` 已删除。
- Browser 使用独立 Kotlin `BrowserActivity` 与 WebView；只有进入浏览器时初始化浏览器，与 Router 冷启动路径隔离。
- 搜索框右侧独立搜索按钮已取消，IME 搜索键与来源快捷入口保留。
- **SearchEvo 备份 ZIP 导入入口与页面已移除**；已有 OmniFlow JSON 规则导入/导出与持久化键保留。不自动清空、替换、迁移用户既有规则。历史解析器如仍在源码中仅供后续评审，不对用户开放。
- 浏览器 B2.1 是 ABP 语法**子集**，不等于完整 Adblock 引擎；尚未实现 B3 媒体嗅探、B4 边下边播或 AI 控制。

## 集成后验收（待执行）

1. main 分支跑通 Android Debug APK、隔离的 Profile APK、Flutter analyze/test、Python guard 和 Kotlin ABP 解析器测试，并核对最新 Artifact 与分支 SHA。
2. 同一实机对比旧 v0.3.0 和主线 Profile APK：冷/温/热启动各重复测试，记录首帧、规则就绪、median/P90；不能以首次 Activity 回调代替屏幕真实呈现时间。
3. 检查 `Launcher → Router`、文本选中/分享、别名与快捷搜索、指定 App 错误不回退、应用/联系人/日历搜索、无障碍授权状态。
4. 检查透明窗口、IME 快捷栏位置、横竖屏、手势导航、后台返回、浏览器最近任务中独立恢复；确认 Flutter 设置页不出现第二套 Router。
5. 检查浏览器标签、地址栏、历史、HTML5 视频全屏、下载二次确认和非 HTTP(S) 拦截。
6. 检查 Adblock HTTPS/TXT 订阅、更新失败回滚、白名单/例外、按站关闭、正文阅读及主流站点误拦截，重点测大型订阅内存和 CPU。
7. 数据升级检查：从已安装 v0.3.0 更新而不是直接清除数据，验证已有规则、App 路由与偏好项完整保留。

## 仍未收口

- **真机冷启动速度问题**：已有诊断脚本，但未取得同一实际设备的有效统计数据。
- **实机浏览器和订阅兼容性**：CI 不能代替网页行为、下载与视频实测。
- **版本与发布**：开发主线的 `pubspec.yaml` 当前仍标记 `0.3.0+9`；是否升版本号并发布正式包，应以集成验收结果为依据。
- **历史文档/解析器清理**：旧版本 README 段落仅供历史参考；今后可独立审计死代码与未使用依赖，不得破坏用户规则数据。

## 下一阶段顺序

优先完成 main 集成 CI 与 Android 真机启动基准 → 修复主要回归 → B1.1 浏览器可靠性与 B2.2 净化改进 → B3 媒体嗅探 → B4 缓存播放。SearchEvo 备份导入如要恢复，必须重新评估并作为独立迁移工具，而不是回到 Router 首帧入口。


## 本次主线 Profile 的真机启动测速命令

在 [GitHub Actions #138](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39597412535) 的 Artifacts 下载 `OmniFlow-B21-adblock-subscriptions-profile-apk`，解压得到 `app-profile.apk`。此包是**独立测试应用**：`dev.omniflow.omniflow.b21probe`（显示「OmniFlow 订阅测试」），不会覆盖现有正式应用的数据。

电脑安装 Android Platform Tools / Python 3，手机解锁并启用 USB 调试，在项目根目录执行：

```sh
adb devices
adb install -r app-profile.apk
adb shell pm path dev.omniflow.omniflow.b21probe
python3 tools/diagnose_cold_start.py \
  --component dev.omniflow.omniflow.b21probe/dev.omniflow.omniflow.RouterEntryActivity \
  --samples 10 --settle 1.5 --output measurements/b21-profile-cold.csv
python3 tools/benchmark_router_startup.py \
  --component dev.omniflow.omniflow.b21probe/dev.omniflow.omniflow.RouterEntryActivity \
  --samples 10 --output measurements/b21-profile-all.csv
```

运行时避免手动触屏、锁屏或频繁切换应用。保存生成的 CSV/JSON 以及设备型号、Android 版本、安装包 SHA、测试前规则数量。报告至少核查 `activity_total_ms`、`first_predraw_ms`、`rules_ready_ms` 的 median/P90，并与主观图标点击延迟分开分析。

**局限**：Profile 的独立包仅载入自己的默认规则，不能代替主包旧数据升级测试，也不能直接说明包含大量自定义规则时的 TTFD；`am start -W` 不包含用户点击图标前后的全部体感时间，首帧预绘制回调亦不等于实际合成/呈现帧。若 `adb install -r` 因测试包签名不同失败，不要卸载或清除现有主应用，先区分包名和测试数据再处理。
