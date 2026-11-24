# Search 0.26.7：权限页合并与状态同步

日期：2026-11-09。基于 `fb504c56`，候选版本 `0.26.7-dev / versionCode 26`，分支 `codex/search-permission-sync-20261109`。

## 用户反馈与已核实原因

用户反馈权限页像有两层 UI，并明确未及时识别的是默认助手和 Root；未提供手机运行日志，本轮也没有已连接的 ADB 设备。

- 原 `SearchProductActivity` 和 `SearchAccessActivity` 同时绘制“权限与能力”，产品页又跳到助手说明页，入口重复。
- 原 Access 使用透明窗口且根视图透明，可能透出下层设置页；这是可确认的代码配置，尚未在用户手机复现具体画面。
- 原助手返回只进行立即检查和 700ms 后一次检查。独立 `:assistant` 进程的服务激活只失效本进程缓存，不能通知主 UI 进程。
- 原 Root 按钮始终显示“获取 / 验证”，最近检查结果仅作为文字；页面销毁及配置变化会结束任务。原 `onPause` 本身没有取消 Root 请求，不能把它当作已证实原因。

## 本次修复范围

权限管理统一进入 Access；Product 的旧 `permissions` 导航只转发并结束。设置首页保留一个权限入口，Access 使用不透明的设置窗口。联系人、日程、搜索范围、助手状态和 Root 诊断在同一页管理。

助手状态分别显示角色、服务和系统快捷方式访问资格；系统返回与服务变化触发真实状态重读，角色选择本身不作为快捷方式授权成功的证据。前台监听系统设置及本应用助手进程事件，返回后有限重试；离开后注销，迟到结果不能覆盖恢复后的状态。检查异常明确显示失败并允许重试，广播不携带授权事实。

已选中助手时显示“更改默认助手”。Root 进行中的显式检查保留到配置重建后的同一会话，最近结果与时间保存在进程内，重新进入显示“重新验证 Root”。最近成功结果不代表永久授权，也不会因打开页面而自动执行 `su`；进程死亡不重放检查。

## 快捷方式与应用内方案调研

本次检索未找到可可靠发现所有应用内部功能并持续保证可用的通用库。现成项目更适合提供以下实现参考，目录中的具体功能仍需验证目标应用版本。

| 来源 | 值得采用的部分 | 适用边界 |
| --- | --- | --- |
| [Android LauncherApps](https://developer.android.com/reference/android/content/pm/LauncherApps#hasShortcutHostPermission()) | 通过标准接口读取和启动目标应用主动发布的系统快捷方式 | 当前桌面或生效的语音交互服务具备资格；应实际查询 host 权限，只能覆盖已发布入口 |
| [Kvaesitso Quick Actions](https://kvaesitso.mm20.de/docs/user-guide/search/quickactions.html) | 将网页模板、应用搜索、参数化 Intent 分开管理，保存后参与搜索 | 官方也将应用搜索标为实验功能，部分动作可能失效 |
| [Activity Launcher](https://github.com/ActivityLauncher/ActivityLauncher) | 高级用户选择 Activity、试运行、命名和保存的交互 | 发现组件不等于可外部启动；非导出组件和受保护组件仍有访问限制 |
| [Android 快捷方式创建器协议](https://developer.android.com/reference/android/content/Intent#ACTION_CREATE_SHORTCUT) | 由目标应用配置并返回快捷入口 | 只适用于提供该创建器的应用，不会枚举全部内部功能 |
| [高德官方地点搜索 URI](https://developer.amap.com/api/amap-mobile/guide/android/search) | 有正式文档的逐应用参数模板，可作为适配样板 | 需按目标应用的协议、参数和版本验证，不能外推到其他应用 |

建议继续“快速搜索 + 已保存入口 + 精选功能目录”，保留系统快捷方式和创建器，广泛扫描留在实验入口。支付宝扫一扫仍是社区候选，试运行确认后保存；本轮没有新增或声称验证支付宝内部页面。

源码复用需按具体文件的许可处理；本轮仅研究设计，没有复制外部项目源码或引入这些项目作为运行依赖。[Kvaesitso 原仓库](https://github.com/MM2-0/Kvaesitso)说明主项目与其 SDK 的许可证不同，不能因 SDK 使用 Apache-2.0 就推断整库可以同样复用。

## 验证与交付

| 检查 | 结果 |
| --- | --- |
| Search Python 源码检查 | 312/312 通过 |
| Debug Android/JUnit | 167/167 通过，无跳过 |
| Benchmark Android/JUnit | 同一套 167/167 通过，无跳过 |
| Debug / Benchmark Lint | 各 0 错误、39 警告 |
| Debug / R8 Benchmark APK | 均编译成功，v2 签名验证通过 |

JUnit 包含 API 33 Robolectric 的唯一入口、旧页面转发/恢复与不透明窗口、授权延迟生效、通知重读、撤权、停止恢复、读取失败，以及 Root 会话重挂接和显式复验测试。Root 使用合成验证函数，不调用真实 `su`；这些测试不等价于厂商授权管理器或真实跨进程验收。

构建前后源码指纹一致：`e9802f444e7e04a4559189bb9df5f74232b546d22a368609c14c3d1a1c88ad09`。

安装包及完整证据位于 `D:/Android/Builds/OmniFlow-search-permissions-20261109/`：

- 优化包 `OmniFlow-Search-0.26.7-dev-benchmark.apk`，337476 字节，SHA-256 `bf08af91692579776eaa816c7d4f2245f199a7c42f34d8758873dbd8bb25cbbf`。
- Debug 包 `OmniFlow-Search-0.26.7-dev-debug.apk`，1628763 字节，SHA-256 `c75b1b4c31288fa4b4cd1f64f5d8afdf076931ed56d48316875addaf8506147e`。
- 包名 `dev.omniflow.search`，minSdk 24 / targetSdk 36，versionCode 26，签名证书与 0.26.6 相同；未验证手机实际覆盖升级。

未运行 GitHub Actions，未推送、发布或合并主线；未安装到手机，未进行真实默认助手、Root 管理器或第三方应用验收。
