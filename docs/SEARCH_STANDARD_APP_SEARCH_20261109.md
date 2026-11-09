# Search 0.26.9：标准应用搜索与外部方案导入

日期：2026-11-09。基于 `47bb3f17821f74e55eedbd358a36f146cab08bea`，版本 `0.26.9-dev / versionCode 28`，分支 `codex/search-app-search-20261109`。

## 最终范围

用户明确要求：软件内直接搜索其他 App 发布的标准快捷方式和应用内搜索；特殊方案提供导入接口即可，不做城市、地图 Key 等精细配置页面。原有快捷方式、已保存来源和试运行机制保留。

## 标准接口

原实现已有公开 `ACTION_SEARCH` 和同包 `SearchableInfo` 发现与启动能力，但只有目录的“实验发现”调用它，未保存入口不会出现在主搜索。

本轮将标准应用搜索作为首批本地结果之后的独立来源。查询只在本机用于展示，选择目标前不发送给其他 App；“在应用中搜索”列出实际发现的公开接口，点击后才按当前关键词、目标包和标准组件调用。它是外部搜索动作，不是跨应用读取内容，也不表示 Search 已取得其他 App 的搜索结果。

标准快照采用进程内缓存，短时间内连续输入不重复扫描；更新、移除应用和刷新会使旧缓存失效。扫描有输入/输出边界、取消与代次保护；慢来源失败不会挡住本地应用结果。派发前重新检查目标公开性、应用状态、权限、隐藏偏好及查询会话，失效不切换其他目标。

目录默认读取标准搜索接口，保存为常用来源仍需试运行确认。普通网页接管候选转入实验发现；已经保存的相关来源继续保留并可复测。系统快捷方式继续使用已有 `LauncherApps` 路径和实际 Shortcut Host 资格，未授权时不假装已取得访问权；不增加搜索页授权按钮。

Android 标准搜索只覆盖应用主动声明的公开接口，不是扫描任意私有页面的通用协议。[Android 搜索框架](https://developer.android.com/develop/ui/views/search/search-dialog)和 [LauncherApps](https://developer.android.com/reference/android/content/pm/LauncherApps#hasShortcutHostPermission())分别定义搜索提交和快捷方式访问边界。

## 特殊 URI 导入

现有候选 JSON 接口从 HTTPS 扩展到明确标为 `user_supplied` 的公开应用搜索 URI；仍按指定包派发、一个查询参数占位符、试运行后确认保存。导入不能声明自己已验证，也不自动修改现有搜索来源。非搜索协议、本地数据或 Intent 指令不在该接口范围内。

没有新增地图参数设置或内置百度/腾讯自动启用项。外部模板、字段说明和地图官方协议依据见 [导入接口](SEARCH_APP_SEARCH_IMPORT.md)。高德已有模板继续保留。百度城市范围是一种明确的模板选择；腾讯 `referer` 需要自己的有效开发者 Key，导入不负责申请或验证服务授权。

## 验证与交付

本地离线 Gradle 完整检查通过，构建输入指纹在验证前后保持一致：`18e9c7b7d4d0af3eb7705abcb41a1581982ecbb00330408834689de096f38ff1`。测试区分纯策略、Robolectric 合成 Android 交互和真实设备；平台模拟不代表用户手机第三方 App 已兼容。

| 检查 | 结果 |
| --- | --- |
| Python 回归 | 312 项通过 |
| Debug / Benchmark 单元与 Robolectric 测试 | 各 236 项通过，0 失败、0 错误、0 跳过 |
| Debug / Benchmark APK | 均构建成功；Benchmark 使用 R8 与资源压缩 |
| Debug / Benchmark Lint | 各 0 错误、39 警告 |
| APK 身份与签名 | `dev.omniflow.search`，`0.26.9-dev / 28`，minSdk 24 / targetSdk 36；v2 签名有效，与 0.26.8 本地包使用同一证书 |
| 源码差异检查 | `git diff --check` 通过 |

新增测试覆盖标准入口在主搜索直接提交、慢来源与取消、旧查询及隐藏偏好失效、应用权限变化、缓存代次与并发、公开搜索声明复验、手工 Activity 兼容，以及 URI 导入后的查询编码、指定包派发和高德试运行到保存链路。首次构建遇到 Robolectric 测试重载声明编译错误，修复后完整重跑成功，失败日志保留。

工件与证据目录：`D:\Android\Builds\OmniFlow-search-standard-search-20261109`。包含构建日志、JUnit、Lint、签名、APK 元数据、源码指纹与 `build-info.json`；两包均为本地测试签名，非生产发布。

| APK | 大小（字节） | SHA-256 |
| --- | ---: | --- |
| `OmniFlow-Search-0.26.9-dev-debug.apk` | 1,656,639 | `361e5ac9ed892139e03a4acf2776788597e59b657fb953cf4a140d3beccec5b5` |
| `OmniFlow-Search-0.26.9-dev-benchmark.apk` | 347,560 | `98e31a770c20c295d36c8d66a2f31cfcca1769a3b8e53d3385dbba11c0064b2e` |

## 手机验收

1. 输入普通关键词，已有应用与快捷方式先显示；有公开标准搜索接口时出现“在应用中搜索”。
2. 选择目标，确认收到完整关键词；改变查询或隐藏目标后，旧选择不可继续发送。
3. 从目录试运行标准搜索，确认结果后可保存到原有搜索来源；保留自定义名称和别名。
4. 特殊方案在外部填好 JSON 后导入候选，再试运行；只打开首页或空搜索框不算成功。

未连接手机，尚未进行真实地图、第三方标准接口、覆盖安装或搜索延迟验收。未运行 GitHub Actions，未推送、发布或合并主线。
