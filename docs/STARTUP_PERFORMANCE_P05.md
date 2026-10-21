# OmniFlow P0.5 · 启动性能专项与实机测试

日期：2026-10-21。基于 `refactor/native-router-host-p0`，**单 APK、原生路由入口、Flutter/浏览器按需加载**。此阶段不开发新浏览器功能。

## 当前代码变更

- `RouterEntryActivity` 的首帧不再同步调用 `getSharedPreferences` 读取已选规则：冷启动中的选中状态、规则读取一起迁移到后台线程。热进程可以直接使用内存选中状态。
- `NativeRouteStore.peekCached()` 只读内存快照，用于在窗口绘制前复用已验证规则；`loadCached()` 在后台根据 DataStore 文件大小和修改时间判断是否需要重新解析。
- 文件有变化时重新读取原 `SharedPreferencesAsync` DataStore；读取损坏配置时清空进程快照并明确报错，**绝不写入、删除、自动重置配置**。
- 消除 `onCreate` / `onResume` / `onNewIntent` 之间的重复并发读取。
- Android 原生入口记录 `OmniFlowStartup` 三个事件：`on_create`、`first_predraw`、`rules_ready`。调用 `Activity.reportFullyDrawn()` 标记规则可用，而不是仅显示一个透明空壳。

## 连接 Android 真机测试

需要 Android SDK Platform Tools（`adb`）、USB 调试、已安装与分支匹配的 APK。建议测试时关闭省电限制并保证屏幕解锁；不修改系统动画或 CPU 频率；记录机型、Android 版本、系统 WebView 版本和构建 SHA。

**基线版本：** 先测试 v0.3.0 旧 Flutter 入口（如果可安装）。

```bash
python3 tools/benchmark_router_startup.py \
  --component dev.omniflow.omniflow/.MainActivity \
  --samples 10 --output measurements/old-flutter.csv
```

**目标版本：** 安装 P0.5 新 APK 后测试原生入口。

```bash
python3 tools/benchmark_router_startup.py \
  --component dev.omniflow.omniflow/.RouterEntryActivity \
  --samples 10 --output measurements/native-router.csv
```

多台设备连接时传入 `--serial <adb-serial>`。脚本输出逐次 `ThisTime/TotalTime/WaitTime`、CSV 和同名 JSON 中位数/P90；不能把脚本运行总耗时当作 Android 启动耗时。

> **签名与数据安全**：不同 GitHub Actions Run 的 Debug APK 可能用不同签名密钥，不能假设能覆盖安装。做跨版本对比之前，务必先在 App 内导出并妥善保存规则 JSON。**不要为实现覆盖安装而清除用户数据**。如需验证升级后的原规则，应使用相同签名密钥构建前后两个版本。

### 测试定义与指标

| 指标 | 测试方法 | 判定 |
| --- | --- | --- |
| Cold TTID | 每轮 `adb shell am start -S -W` | 报告中位数/P90，跟旧版相同设备对比 |
| Warm TTID | 从 Router Entry 按返回键，进程保留后再次启动 | 报告中位数/P90，实际是否存活需用 PID 核实 |
| Hot resume | Router Entry 按 Home，再启动同一 Activity | 不应新建 Flutter Engine 或 WebView |
| First PreDraw | `OmniFlowStartup stage=first_predraw` | 记录相对 `onCreate` 的耗时 |
| Rules Ready / TTFD | `OmniFlowStartup stage=rules_ready` 与 `reportFullyDrawn()` | 显示原规则、搜索快捷来源可用 |
| 内存 | `adb shell dumpsys meminfo dev.omniflow.omniflow` | 与旧版同条件比较 |
| 数据完整性 | 修改规则 → 退出设置 → 再次打开入口 | 不读取过期规则、不自动重置 |

```bash
adb logcat -d -s OmniFlowStartup:I '*:S'
adb shell dumpsys meminfo dev.omniflow.omniflow
```

Android TTID（Activity 首帧）不等于应用可用时间；本轮把规则快照可操作作为 TTFD 的近似标记。要正式测试稳定性能，应进一步增加 Android Macrobenchmark，使用 **Release/Profile 构建**，且分析启动帧、线程调度和磁盘 IO。Debug APK 仅作为冒烟与兼容检查，不作为绝对速度的最终依据。

### 初步目标（需要真机实测修订）

建议目标：冷启动 TTID 中位数 ≤500ms、温启动 ≤200ms、热恢复 ≤150ms；这些是设计目标，不是已经取得的测量数据。若设备性能不满足，用旧版与新版的相对改善率、P90 与真实可用时间共同决定验收。

## 为什么当前仍不能直接标记速度优化成功

GitHub CI 可验证 Kotlin/Flutter 编译、Manifest、34 项 Flutter 单元测试和 Python 脚本解析，但云端 Linux Runner 没有用户手机；无法由 CI 自动得出手机启动时间。应当在目标机型和对应 APK 上执行上述脚本，才能判定性能是否达到目标。

## 进入浏览器 B1 的门槛

- 原生路由入口没有 Flutter/WebView 的初始化路径。
- 冷/温/热启动测试可重复且不出现异常。
- 规则与旧版本保持一致，指定 App 失败不发生隐式兜底。
- Router Entry 最近任务/返回/透明窗口/输入法完成真机验收。
- 然后新建 Kotlin `BrowserActivity` 工作空间。浏览器 WebView 必须按需初始化，不在 Router 启动时预热。
