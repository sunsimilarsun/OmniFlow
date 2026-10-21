# OmniFlow P0.6 · 点击图标到搜索窗口首次显示

基线：`perf/native-router-startup-p05`（PR #10）。新分支：`perf/router-first-frame-p06`。目标是修复用户反馈的“图标已点，搜索界面久久不出现”，**不是**先优化规则解析、搜索速度或浏览器。

## 已确认事实与尚未验证的假设

- 已确认：桌面 Launcher 是 Kotlin `RouterEntryActivity`，不创建 FlutterEngine/WebView。
- 已确认：P0.5 在 `onCreate` 中立即发起后台线程解析规则，即使界面尚未第一次绘制。这可能与首帧调度竞争，但**尚无设备证据表明它是主因**。
- 已确认：已有 APK 为 `flutter build apk --debug`，无法据此判断生产构建的冷启动时间。
- 已确认：搜索窗口使用 `windowIsTranslucent=true` 的真实透明 Activity；某些系统版本/ROM 对透明窗口的启动预览和合成有特殊行为，尚无同机对照实验。
- 未知：用户点击到 Android 进程创建的间隔、首次窗口获得焦点耗时、ROM 的启动动画影响、Android 版本及此前安装 APK 的构建/签名。

## 本轮实际改动

1. `RouterEntryActivity` 首次 `setContentView` 后向**已挂载**的 `ViewTreeObserver` 注册首个 `onPreDraw` 回调。它记录 `first_predraw` 并 `root.post` 调度规则刷新，避免在 UI 首次 traversal 前创建规则加载线程；`root.post` 时间记为 `first_frame_posted`，不冒充屏幕实际呈现时间。
2. `onNewIntent` 在尚未完成首帧时不抢跑规则刷新；`onResume` 也沿用同样的初始化屏障。后续路由和规则加载行为保持。
3. 加入首次窗口焦点时间 `first_window_focus`，保留 `on_create`、`view_attached`、`rules_ready` / `rules_error`。
4. 在同一 CI 运行中生成 Debug APK 和 Profile APK（Artifacts 为 `OmniFlow-v0.3.0-debug-apk` / `OmniFlow-P06-profile-apk`）；所有原有静态检查与 Flutter 测试仍执行。
5. 新增 `tools/diagnose_cold_start.py`，自动收集多次 Android `am start -S -W` 的 `ThisTime/TotalTime`，以及唯一日志标记之后的首帧/规则阶段；生成每次记录和 median/P90。新增不连接设备的解析器单元测试。

没有增加常驻前台服务，没有在开机时预热 Flutter/WebView，也没有改为不透明主题、强行启动系统悬浮窗、修改规则数据或引入新权限。

## 不连接电脑也能反馈启动数据

CI 的 Profile 包会使用独立的测试包名 `dev.omniflow.omniflow.startupprobe`，手机上显示为**「OmniFlow 启动测试」**，可与原 OmniFlow 并存、使用单独的数据目录；**不要求卸载原 App，也不会复制或修改原规则**。该测试版会显示默认规则，专门用于首帧性能而非配置迁移。

手机安装 P0.6 Profile 测试 APK 后，点击「OmniFlow 启动测试」图标，等搜索界面出现，**长按搜索框旁的「设置」**，会显示「启动诊断」弹窗；点击「复制报告」，把完整文本发回来即可。这里的时间从 Activity 对象创建开始，**不包括进程启动前的等待和桌面动画**。它适合判断原生布局是否慢，而不能单独解释全部图标点击延迟。

建议分别记录两次：重启手机后首次打开，以及连续打开第二次。**不要卸载应用或清除数据来制造冷启动**。安装或覆盖之前导出规则，避免不同构建签名导致升级失败。

## 真机验证流程

1. **保存原配置**。不要为解决 APK 签名不匹配而卸载或清除用户数据。GitHub 不同 Run 的 Debug APK 可能采用不同签名。安装前先核实签名一致性；必要时先导出规则，并使用一致签名构建对比版本。
2. 从同一次 P0.6 CI 取测试 APK。先用 Profile 包判断发布近似环境下的实际首帧；Debug 只用于同条件诊断。记录完整 commit SHA。长按「设置」得到的内置诊断报告也应一并保存。
3. 开启 USB 调试，设备解锁，`adb devices` 确保连接；正常桌面启动数次并检查任务栈/透明效果。
4. 冷启动 10 次（以下是独立 Profile 测试包；若测试 Debug 包则使用默认主包名）：

```sh
python3 tools/diagnose_cold_start.py \
  --component dev.omniflow.omniflow.startupprobe/dev.omniflow.omniflow.RouterEntryActivity \
  --samples 10 --settle 1.5 --output measurements/p06-profile-cold.csv
```

5. 查看 `measurements/p06-profile-cold.csv` 和对应 JSON。**不要误把首次触发命令、系统从关屏到解锁的耗时当成 ActivityManager TotalTime**。
6. 继续测温/热启动及内存：

```sh
python3 tools/benchmark_router_startup.py \
  --component dev.omniflow.omniflow.startupprobe/dev.omniflow.omniflow.RouterEntryActivity \
  --samples 10 --output measurements/p06-profile-all.csv
adb shell dumpsys meminfo dev.omniflow.omniflow.startupprobe
```

若需要直接看打点：

```sh
adb logcat -d -s OmniFlowStartup:I '*:S'
```

脚本不卸载 App、不清空数据。它会使用 `am start -S` 强制停止进程以测冷启动，**只用于测试期间**，不要在依赖其他功能常驻运行时执行。

## 如何判断瓶颈

| 证据 | 后续决策 |
| --- | --- |
| Profile 明显快于 Debug | 优先用 Profile/Release 候选包进行性能验收，不继续盲目优化 Dart/规则仓库 |
| ActivityManager TotalTime 很高，而首个 Activity 内部预绘制耗时很短 | 重点查进程创建、包加载、系统透明窗口策略、ROM 动画；先抓 Perfetto |
| `view_attached` 到 `first_predraw` 很慢 | 优化原生 UI 结构、主题和布局/首次窗口 traversal；做主题 A/B |
| 首次界面出现正常，`rules_ready` 很晚 | 另立规则加载问题，不再混为启动首帧问题 |
| 仍慢且后台浏览器运行影响明显 | 才做同机不同进程 A/B，评估独立 `:router` 进程的额外代价 |

`elapsed_ms` 从 Activity 构造时间计算，`am start -W` 从 Android 系统层报告。**两种时钟起点不同，不能简单相减来精确推导进程创建开销**；日志不完整也不能视为耗时零。若需精确分解使用 Perfetto/Android Studio System Trace + Macrobenchmark。

## 验收和下一阶段

- 最新 CI Debug 和独立包名的 Profile 测试包均编译通过且检查全部通过。独立 Profile 测试包不用于验证旧规则迁移或直接比较相同数据体量下的 TTFD。
- 同设备/相同构建模式的 P0.5 与 P0.6 对照数据（至少 10 次冷启动）的中位数及 P90 有可核实改善，且规则可用时间没有无法接受的退化；性能阈值在取得真实基线后再确定。
- 真机无闪白、黑屏、错误任务卡片，搜索/指定 App 错误无兜底、旧规则不丢失。
- 未达标则按上表逐项实验，**不在没有证据时直接牺牲透明窗口**。
- 收口后再推进 Kotlin `BrowserActivity`；浏览器与 Router 冷启动严格隔离。

此分支及上游 PR #9、#10 都保持 Draft，不自动合并 `main`。
