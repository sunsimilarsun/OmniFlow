# Batch01：工作区入口契约与 Router 搜索配置候选

日期：2026-10-26。源码基线：`66184c2f1b784e837ea35faacae021dffb455ece`。

状态：**已写源码候选，未通过完整 Flutter/Android 集成与设备验收**。本批叠加 R00 去邮箱代码，但没有把 R00 视为已正式验收。

## 范围

- R00：沿用定向邮箱退出、旧入口移除提示、已知本地键清理、Host 去回调、共享数据保护。
- R01 的一个小切片：统一 Settings / Search Config / InfoHub / Retired Mail / Unsupported 工作区目的地，提供有界请求暂存和确认。不是完整 Feature Registry、模块开关或 Action Gateway。
- R02-A 的一个小切片：Router 搜索框左侧可点击进入搜索配置；长按来源进入同一配置；配置只显示来源管理、键盘选项与显式“全部设置”。
- Browser 底部栏、浏览器搜索态、Player 五按钮、IME Insets 重做、Room、AI、Host 整体重构均不在本批。

## 真实调用链

```text
Router 左侧按钮 / 长按来源
  → MainActivity(EXTRA_DESTINATION=search_config)
  → WorkspaceLaunchMailbox.offer（保留最后一次导航意图）
  → Flutter main.bootstrap 读取 envelope
  → 唯一初始根页面 RouterSettingsPage(searchOnly: true)
  → 首帧后按 requestId 确认接收

已有 Flutter 工作区收到 onNewIntent
  → 原生 offer 新请求 → callback 仅唤醒
  → Dart 串行读取 → 导航替换根页面 → 下一帧确认
  → 旧回执不能清除新请求
```

`WorkspaceDestination` 的 Kotlin 与 Dart wire 值必须一致：`settings / search_config / info_hub / mail / unsupported`。`mail` 只有停用提示，不得重新创建业务。

## 请求契约

```json
{"schemaVersion":1,"requestId":"session-id:1","destination":"search_config"}
```

- 一个原生 MainActivity 实例有独立 session；序号递增；暂存仅一项，导航是 latest-wins。
- `getWorkspaceLaunch` 不消费请求；`ackWorkspaceLaunch(requestId)` 仅清除相同 id。
- Dart 先应用页面再 ACK。冷启动用读取到的请求构造唯一根页面，不先挂载隐藏设置页。
- 渲染过的相同 id 在 ACK 失败后只重试回执，不再次跳转。同一目的地的新 id 是新请求。
- 每轮 drain 最多处理 16 次；错误停止，恢复前台或显式点击重试，不轮询、不无限重试。
- 旧 host 不支持新方法时保留旧通知适配；此路径不具备新 mailbox 的完整原生确认能力，仍需单独验证。
- 进程死亡后不持久化导航队列；依赖系统恢复的 Intent，不承诺恢复未保存输入。此契约不可用于下载、发信、保存或其他必须持久执行的动作。
- MethodChannel 名称和 requestId 只是内部协议，不是安全沙箱或通用幂等执行保证。

## 搜索配置复用

`RouterSettingsPage(searchOnly: true)` 继续调用已有 `_manageRules`、`RuleManagerPage` 和 `RuleStore`；不复制来源编辑器，不新建规则存储键，不改变 JSON schema。来源加载失败仍不覆盖原规则。防止重复点击重复压入来源管理页。

左侧按钮使用 48dp 布局与点击区，并设置 `contentDescription=搜索配置`。普通返回不主动 finish 原生 Router，保留仍存活 Activity 的输入状态；这不等于已经验证进程回收、旋转或各 ROM 的输入法恢复。

打开配置是用户新的明确意图，会取消当前 Router 尚未执行的 VIEW/提交暂存，避免配置页在前台时又自动路由。输入文本不清空。原有指定 App 路由、失败不隐式兜底、右侧完整设置与长按诊断仍在。

## 启动与依赖

- 新 Kotlin 契约是纯对象；只在按需 Flutter Host 创建导航暂存。Router 没有创建 FlutterEngine/WebView/媒体/数据库。
- 本批保留原 adjustResize、IME 搜索键、异步规则读取和来源栏，不声明已完成新的 Insets 适配。
- 两套 bootstrap 同步新契约与测试；原生实际 Gradle 测试使用 JUnit wrapper。轻量 smoke 使用同一份 Kotlin 断言逻辑，而不是 Python 重写行为。
- CI 增加工作区源码连线守卫，保持既有 APK/SHA 上传政策不变。

## 测试与边界

沙盒已执行：32 个包工具/契约测试、18 个 Python Host 清理测试、14 个纯 Kotlin 场景。Kotlin 使用本环境 1.9.0 / Java 21，不替代项目 JDK 17 的 Android Gradle 结果。

新增未运行：12 个 Dart 协议测试、7 个搜索配置 Widget 测试、5 个工作区导航 Widget 测试；另保留 R00 的10个清理测试。仓库源码守卫和 JUnit wrapper 均需在完整工作区执行。未运行 Flutter analyze/test、PowerShell、Android 构建或真机。

完整本地检查统一放在批次末尾，不要求用户现在逐项测试。检查失败不得继续合并或标记完成。
