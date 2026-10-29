# Core 12：职责、交付与验收

> Core 12 的 Release 压缩把开放宿主方法变成了 `final`，用户安装后发现 Browser ZIP 无法打开。此处保留当时的测试与构建记录；其中“静态成员未缺失”不足以证明可继承。当前使用 [Core 13 兼容修复](CORE_BROWSER_COMPATIBILITY_20261029.md)。

本轮按“先做好 Core：完整、简洁、小、高效、快”收口，基于 `69b53262` 的通用宿主候选开发，版本为 `0.3.3+12`。业务模块仍只通过同签名 ZIP 安装。Core 自身是 Android APK。

## Core 必须提供的能力

| 职责 | 当前实现 |
| --- | --- |
| 搜索入口及配置 | 原生 Router、路由规则、来源管理、规则备份、搜索偏好、系统权限；Core-only 可编辑，不需要完整工作区 |
| 模块管理 | 选择签名 ZIP、进度与持久回执、版本登记、重新验证、升级、回退、停用/启用及卸载；不删除用户业务数据 |
| 执行前检查 | 文件哈希、归档边界、所有 payload 签名、Core 版本、固定入口、接口及模块身份；特殊系统宿主另有 readiness 检查 |
| 页面与任务宿主 | 固定原生页面 delegate、有界短任务、Media/Home/Todo 系统组件身份与启停门禁 |
| 模块能力桥 | 从已验证入口取得 typed provider，提供 Media、AI 草稿、笔记采集、Home 投影、Todo 查询及工作区桥；旧内置开发包保留独立路径 |
| 生命周期 | 停用/更新使旧页面与桥失效，取消排队任务；验签、能力解析与设置写入放到后台 |

“Core 接口完整”不等于八个业务 ZIP 都已实现。当前已发布业务 ZIP 仍只有 Browser；Media 保持 `hostReady=false`，不会把未完成的业务包登记为可用。原 Flutter 业务页面需要模块适配，不能把 Dart 页面直接当 DEX 安装。

## 加载、线程及数据边界

- Core 的签名成员清单只解析一次；安装版本是可变化元数据，不缓存为可信执行结果。单模块判断不枚举全部模块。
- 每次执行仍重新验签。ClassLoader 只在同一存储身份和最终代码路径下复用，不复用旧验签结论。
- 普通查询不等待安装的长任务锁。安装、回退、卸载按模块互斥；系统组件的激活/停用也串行，避免停用后被旧激活重新打开。
- Core I/O、能力解析及模块短任务使用有界队列。超时后不会迟发新的修改请求；已经交给业务模块的副作用不能由 Core 冒称撤销。
- 卸载先确认登记持久化，再失效缓存与入口，只清理本安装器的私有文件。登记保存结果不确定时保留代码。成功升级保留 active/previous，其余私有旧版本在显式操作中清理；启动时不扫描目录。
- 原生搜索入口的首帧不初始化业务模块、WebView、FlutterEngine 或后台服务。Flutter 设置工作区按用户请求打开，首帧后才读取导航邮箱。
- 业务导航只按原生邮箱的当前编号与固定路由转交，模块不可用不确认消费，丢回执不重复启动。新请求验证期间撤销旧邮箱；宿主恢复保留 AI 草稿，但撤销旧自动发送许可。
- Core-only 提供 ZIP 的真实开关；完整内置开发包仍只开放已有完整守卫的 Browser 开关。

新 typed provider 需要 Core 12，版本门禁在入口构造前完成。旧 Browser v1（最低 Core 10）和 Z1 诊断包继续使用旧接口。共享 Core/Kotlin/Flutter 公共二进制 API 由可审计的 R8 keep 清单保留，私有实现仍可优化。

Android 最低版本保持 API 24。通用页面/短任务和 Browser 可在此边界使用；Media/Home/Todo 的独立系统组件 ZIP 宿主需要 API 28+，较早系统明确拒绝激活。业务模块仍须验证自己的服务、资源与设备行为。

## 精简构建

默认构建 ARM64 Release：Dart AOT、R8、资源和图标裁剪。没有把 Browser、Media3、Room 或其他业务实现塞回 Core 来绕过加载边界。

```powershell
.\scripts\build_core_only.ps1 -Output D:\Android\Builds\OmniFlow-core-new `
  -Python C:\Users\sun\AppData\Local\Python\pythoncore-3.14-64\python.exe `
  -Flutter D:\Android\Flutter\flutter-3.35.7\bin\flutter.bat `
  -AndroidSdk D:\Android\Sdk -BuildToolsVersion 35.0.0 `
  -TestKeystore D:\Android\User\debug.keystore `
  -BrowserZip D:\Android\Builds\OmniFlow-browser-zip-20261029\artifacts\OmniFlow-Browser.zip
```

默认 `local-test` 使用已有测试签名，保持与已发布 Browser ZIP 的证书一致；这是优化后的测试 APK，不是生产签名发行。正式签名采用显式 `production` 模式，脚本不会创建或泄露签名密钥。

`verify_core_release.py` 检查实际版本、签名、ARM64/AOT、体积分解、源码一致性、R8 映射后的业务隔离及公共 ABI 名称。源码、staging 和实际 APK 版本必须一致。

## 本轮证据与限制

本地证据目录为 `D:/Android/Builds/OmniFlow-core-consolidation-20261029/`，最终源码提交、APK 字节数/SHA-256、测试计数及签名见 `build-info.json`。首次编译、失败定位和最后通过日志保留在 `validation/`。

最终本地交付为 `artifacts/OmniFlow-Core-0.3.3+12-arm64-test.apk`，17,323,818 字节（16.52 MiB），最低 API 24，测试签名。SHA-256：`b033744700645b9fbe01c6ee18ab33476838fd4d1aa236646d4ebb350e57a87b`。ARM64 过滤在构建类型上明确覆盖 Flutter 默认值，插件 JNI 也只保留 ARM64。

- Flutter 完整测试 695 项通过；Android Core 宿主测试 59 项通过、无跳过，包含 4 项真实签名 JAR 验证；Python 448 项中 434 项通过、14 项按环境跳过。最后构建配置调整的 9 项定向测试另行通过。
- Core 源码隔离通过：104 份 Core 源码、182 份排除源码，无隔离阻塞。实际 APK 的版本、签名、AOT、R8、业务隔离和 68 个公共 ABI 类型名验证通过。
- 配套 Browser ZIP v1 同证书验证通过；静态检查解析 351 个共享成员引用，另 9 个由 Android/Java 继承提供，没有发现缺失；新 provider 的 14 个接口/DefaultImpls 方法签名保留。这些检查不执行 ART。
- Core Dart 分析没有 error 或 warning，保留 6 项既有 info（冗余 import、表单 API 弃用）。

体积比较必须区分构建模式：此前 Core 10 多 ABI Debug 为 168,758,524 字节，包含 Flutter JIT kernel、验证库和三种 ABI。新的单 ABI Release 与它的差值主要来自交付模式，不能全称为业务代码瘦身。

真实 JAR 验签测试不执行 ART；Robolectric 和 Flutter 测试不能替代手机。没有连接设备，未记录真实冷/热启动、内存、ART 动态加载及业务模块设备验收。已有 `benchmark_router_startup.py`、`diagnose_cold_start.py` 可在解锁设备上报告 ActivityManager 时间及应用阶段，不能用本机编译时间冒充启动时间。

本轮不触发 GitHub Actions、不自动发布或合并 main。Core 后续接入业务时，应先完成模块自己的入口、资源及行为，再进行配对和设备验收。
